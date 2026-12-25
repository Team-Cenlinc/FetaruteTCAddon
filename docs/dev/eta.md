# ETA 模块（ETA Service）

本模块用于给 HUD / 内部文本控件（未来 internal placeholder）提供结构化 ETA 结果。

## 目标
- **唯一入口**：`EtaService`（不做采样，只读快照 + 图/占用快照 + 缓存）
- **运行时采样**：挂到控车 scheduler 的采样阶段（只写快照，不做 ETA 计算）
- **安全性**：ETA 使用占用“只读预览”接口，避免触发排队与运行时状态变化
- **Arriving 语义**：Approaching = Arriving
- **Arriving 判定**：离目标不超过 2 条区间，且车头离站牌不超过 128 格，两个条件取晚的。一般线路进站前有节点，区间数说了算；一条区间很长时靠距离。
  列车仍在前站、停站计时未结束、被实际停车信号扣住，或者到目标前还要停车时，运行中列车不报目标站进站。中途通过与已下达越站令的站点不算必停。
  本站的停靠提示按列车名、交路和停靠序号核对到发事件。停站计时尚未注册、计时结束后仍在等发车许可时，本站都保持 `AT_STATION`。发车后撤下本次停靠。
- **车头领先**：从停站点出发时车中心对准站牌，车头已领先半个车长，这一段判 Arriving 时扣掉；经过节点后里程按车头算，不再扣。
- **未发车 ETA**：`getForTicket(ticketId)` 仅读取“已生成但未发车”的票据队列快照（不读 SpawnPlan）
- **Layover 修正**：若起点存在待命列车，未发车 ETA 会使用 `readyAt` 修正最早发车时间
- **站牌预测**：站牌会合并未出票服务的预测结果（基于 SpawnManager 的计划与状态）
- **回送参与**：RETURN 线路会进入 SpawnPlan 并参与站牌预测；TicketAssigner 对 RETURN 仅尝试 Layover 复用，不从 Depot 生成列车
- **站牌目的地展示**：优先解析站点名称并显示为 `name (operator:station)`，缺失时回退到原始 destination 文本
- **站牌调试字段**：每行会输出 RouteId，便于核对线路解析结果
- **站牌终点区分**：选站口径统一由 `RouteTerminals` 定义（HUD、站牌、公开 API、列车命名共用）。End of Route 为交路的最后一个节点（常为车库或折返线；车库显示为 `LWN Depot`，ID 为 `OP:D:LWN`，与同代码车站 `OP:LWN` 区分），End of Operation 为退出营运前的最后一个车站——最后停靠的车站（回库途中只通过的车站、折返线上的 TERM 都不算），空则回退到 End of Route
- **回送线路**：当 RouteOperationType=RETURN 时，列车**到达该站时**若已越过运营终点，End of Operation 显示为 `回库 / Not in Service`（ID=`OUT_OF_SERVICE`）；运营终点及之前的站显示终点站名——站台乘客与车上看到的是同一个终点
- **站牌查询输入**：`/fta eta board` 使用 `<operator> <stationCode>`（stationCode 允许跨 operator 重名，默认 horizon=10 分钟）

## 核心类
- `dispatcher/eta/EtaService`：对外查询入口（含 ticket/board 聚合）。
- `dispatcher/eta/EtaResult`：HUD/占位符输出结构。
- `dispatcher/eta/EtaTarget`：目标类型（下一站/指定站台/站点）。
- `dispatcher/eta/runtime/TrainRuntimeSnapshot`：运行时采样数据（包含 worldId + routeUuid，用于查询图快照与 RouteDefinition）。
- `dispatcher/eta/runtime/TrainSnapshotStore`：快照存储。
- `dispatcher/eta/runtime/EtaRuntimeSampler`：采样器（TrainCarts -> SnapshotStore）。
- `dispatcher/schedule/spawn/SpawnForecastSupport`：未出票服务预测（供站牌展示）。

## 等待与延误（扣停感知）

ETA 的等待只看运行时**真实**停车状态（`RuntimeDispatchService#getActiveStopState`），不再用占用预判（lookahead preview）——
那套预判与现行准入口径不一致，车被扣住时报“无需等待”，畅通时又会误报阻塞，让 HUD 在进站时丢掉“即将到站”。

| 情形 | 计入 ETA 的等待 | 状态文本 |
|---|---|---|
| 正常停站（停站计时未到期） | 停站剩余秒数（计入 dwell） | 正常 |
| 时刻表早到等点 | 计划发车 − 现在（与站内扣留同口径：早于计划超过扣留上限不等） | 正常，原因 `WAIT` |
| 扣停（信号、占用、授权、尾保等） | 已扣秒数，上限 300 秒（“扣多久估多久”，解除后回落） | 满 1 分钟 `Delayed N m`，原因 `HOLD` + 阻塞类别 |
| 停站超时（门控卡住） | 停站计时结束（按表早到则计划发车）后超过 5 秒仍未发车，从超时那一刻起按扣停处理 | 同上 |
| 票据已过计划发车仍未发出 | 已超秒数，上限同扣停 | 满 1 分钟 `Delayed N m`，原因 `OVERDUE` |

被扣停时不报 Arriving，置信度 LOW。阻塞类别沿用原净空模型标签：站台节点 `PLATFORM`、道岔冲突 `THROAT`、单线走廊 `SINGLELINE`。

“已扣多久”不能用运行时停车状态的 `enteredAt` 量：停车状态在原因、明细或阻挡者变化时整体替换、起点随之重置
（停站期间明细每秒都在变）。采样器另记两个跨替换连续成立的时刻（`TrainRuntimeSnapshot#holdTimeline`）：
连续非例行停车的开始时刻、本站停站计时结束的时刻。是否扣停由 `EtaService#currentHold` 统一判定，公开 API 的扣停事件读同一个结果。

`EtaReason.WAIT` 的含义随之收窄：1.4.0 起只表示可预知的等待（按表等点、票据尚未到点）；占用、信号造成的等待改报 `HOLD`。

## 边内进度

采样器按相邻两次采样的平均速度积分“自上一个经过节点起已行驶的距离”（`TrainRuntimeSnapshot#traveledSinceLastPassedBlocks`），
经过新节点即清零，单次积分间隔按最多 2 秒计。ETA 从剩余路径前端扣掉这段距离——否则列车在一条边上行驶时 ETA 基本不动，过节点时再突跳。

## 停站与途中停车

ETA = 行程 + 停站 + 等待。停站的口径与运行时实际怎么停一致（`RouteStopPlan`，按 `waypoints()` 下标对齐停靠配置）：

| 情形 | 计入 ETA |
|---|---|
| 途中 STOP / TERMINATE 节点 | 该点 `dwell`；没配时取 `RouteStop.DEFAULT_DWELL_SECONDS`（20 秒，与 AutoStation、区间点停车、终到折返同一个值）。此前没配按 0 秒、TERMINATE 不计 |
| 途中 PASS 节点 | 0 |
| 本站停站计时进行中 | 停站计时剩余秒数 |
| 已到站、停站计时尚未注册（停稳前约 3 秒） | 本站计划停站（靠 `StationPresenceTracker` 识别在站）。此前这几秒按 0 计，ETA 先提前一整段停站再跳回 |
| 本站停站计时已结束（关门、等发车许可） | 0，超时部分按扣停处理（见上节） |

途中车站的停站另加 `timetable.station-stop-overhead-seconds`（默认 1 秒：停稳后 AutoStation 再过 1 秒开门，dwell 从开门起算；
刹车在走行里算）；车库与区间停车点只有 dwell。与编表同一口径（`RouteStopPlan#stopSecondsBetween`）。

## 走行（与编表同一条运行曲线）

行程由 `TravelTimeModel` 按途中停车点**拆段**，每段交给 `RunCurveModel`——编表用的同一个模型（见 `timetable.md`「走行」）：

- 第一段从列车当前位置、当前速度出发（边内进度扣掉首边已走的部分）；之后每段从停车点静止起步。
- 每段以进站规则收尾：车站、区间停车点与车库咽喉沿自动运行曲线（车种减速度 × `train.ato-brake-fraction`）刹到牌子节点；车库本体在
  `runtime.approach-window-blocks` / `approach-window-edges` 窗口内按 `approach-depot-speed-bps` 行驶，
  触发节点与运行时 `resolveApproachControl` 同一规则（`StopApproach`）。目标不停车（PASS）时不减速。
- 是否停车只看 `passType`，不看 `dwell` 是否为 0。

与编表只差两处，都是有意的：

| 量 | 编表 | ETA |
|---|---|---|
| 边限速 | 图基础限速 + 永久覆盖（临时限速带截止时刻，进表会破坏确定性） | 运行时有效限速：再叠加当前生效的临时限速 |
| 加减速 | `train.default-type` 车种 | 运行中列车同编表；未发车票据按 Route 的出库车库推断车种（`SpawnTrainConfigResolver`），推断不出来用默认车种 |

此前 ETA 用逐边的 `DynamicTravelTimeModel`（每条边按限速"飞"过去，加减速 1.0/1.2 写死、不读配置、不做进站限速），与编表各算各的；
该类与 `ApproachingConfig` 已删除。

## DYNAMIC 站台

ETA 与控车读同一份有效节点（`RuntimeDispatchService#resolveEffectiveWaypointsForEvent`）：

- 已选台：按选中的股道估算。拿交路里声明的占位股道（`OP:S:CODE:fromTrack`）来问 `PlatformNode` 也能定位到这一站、按实际股道算。
- 尚未选台：车站级估算——该站在图上存在的每条候选股道（与选台共用 `DynamicStopMatcher#candidateNodes`）各算一遍取最早。
  占位股道只是范围里的第一条，未必是列车会去的那条，甚至未必存在。
- 已经知道下标时用 `EtaTarget.StopIndex`（交路 0 起下标，与公开 API 停靠序号同一口径），不必按节点反查；
  同一节点在交路里出现两次时，按节点反查只能找到第一次。
- 是否已选台看运行时的选台记录（`RuntimeDispatchService#hasEffectiveNode`，经 `EtaService#attachPlacedStops` 接入），
  不看实际节点与声明节点是否相同：选中的恰好是占位股道时两者相同，只有选台记录能把它与尚未选台分开。
  选台记录保留到列车越过该站；重载后记录清空、列车已停在站内时，站牌按列车最后经过的节点（在 DYNAMIC 范围内）认站台。

## 其它口径
- 票据（未发车）ETA 同样计入中途停站时间，并从静止起步、途中停车点同样拆段。
- 无限速边的默认速度取 `graph.default-speed-blocks-per-second`，与控车、编表同一个配置值；没有接入配置时（单测）按 6 格/秒、不做进站限速、不加停站开销。
- 实服第二十七轮 1067 段实测：站内“进站到发车”中位 24 秒（停站配置 20 秒），行车实测比旧逐边模型快约 13%，两者大致抵消；
  偏早与卡住的主因是扣停与票据超时未计入、以及边内进度缺失。
- 2026-09-26 实服校核（30 个站间区段、136 次停站）：运行曲线“发车→压牌”中位误差 0.0%、平均绝对误差 5.1%；
  停站“压牌→发车”中位 24 秒 = dwell 20 + 开销 4。

## 集成点（运行时）
建议在 `RuntimeSignalMonitor` 中，对每一辆列车：
1) `sampler.sample(...)` 写入快照
2) `dispatchService.handleSignalTick(...)` 执行控车

> 注意：采样频率建议 5~10 tick 一次；ETA 查询端本身还有 TTL 缓存，能进一步降低计算量。

## 站牌行
站牌（`EtaService#getBoard`）合并三类来源，每行带结构化字段（公开 API 1.9.0 起同样对外）：

| 字段 | 含义 |
|---|---|
| `eta` | 预计到达或通过本站的时刻；已在站为查询时刻 |
| `phase` | `FORECAST`（未出票预测）、`PENDING`（已出票未发车）、`EN_ROUTE`（运行中）、`ARRIVING`（即将到达/通过）、`AT_STATION`（停在本站） |
| `stopIndex` | 本站停靠序号（交路节点 0 起下标） |
| `passing` / `terminating` / `outOfService` | 本站通过不停 / 本站是运营终点 / 已越过运营终点在回库途中，均按 `RouteTerminals` 口径 |
| `trainName` | 运行中列车的列车名；票据与预测为空 |
| `delaySeconds` | 按表运行时相对计划的偏差（正数为晚点），不按表运行时为空 |
| `platform` / `platformPending` / `platformCandidates` | 站台号；DYNAMIC 尚未选台时站台号为 `-`、标出待定并给出图上存在的候选股道（只有一条候选时直接给它）。票据与预测没有选台，一律待定 |

- **在站列车**：列车到站后进度已推进到本站，本站不再是“下一个目标”。在站记录（`StationPresenceTracker`，到站事件到发车许可之间）表明列车停在本站时，单独列一行 `AT_STATION`，状态文本为 `Boarding`；否则列车一停稳就会从站牌上消失。通过不停的车站不列。
- **晚点口径**：运行中为预计到达减表定到达（`TimetableService#plannedArrivalOf`）；在站为预计发车（当前时刻 + 剩余停站 + 扣停估算）减表定发车；未发车的表定票据为 ETA 推算的起点发车减表定发车——走行与停站按编表同一条运行曲线估算，所以它就是到本站的偏差。按间隔发车的票据没有表定时刻，为空。
- **取消车次**：时刻表预测（`TimetableSpawnManager#snapshotForecast`）排除整趟取消的车次，站牌不再把它当作计划显示；需要显示“取消”的地方（站台屏）从 `TimetableApi#departuresAt` 的取消标记取。站台屏只在计划到达之前列出取消班次（过了就撤；与运行中列车的到站时刻同一口径），同一站台正在进站、停靠中的车排在它前面，行数不够时真会来的车优先；2×1 停站屏的车次与停站表只按真车画，下一班已在进站或停靠时终点下面一行不写取消。
- **票据与预测去重**：表定票据按车次去重（`serviceTripId`），已出票的车次不再以预测重复出现——出了票的发车时刻会被起点待命车的就绪时刻改写，按“交路 + 发车时刻”比对不上。
  间隔票据仍按交路与发车时刻。按间隔发车的回库交路每条只列最早的一班（间隔票据不对应具体车次）；表定的带客回库班各是一个车次，逐条列出。
- **终点上的下一趟**（按交路运行时，`DutyContinuitySupport`）：交路终点上的车接下来开哪一趟已经确定，站牌列那一趟代替“本站终到”——
  折返站的乘客等的就是这辆车接着开的那一趟。列车名为这辆车，晚点按发车计，同一车次的票据与预测不再另列。
  - 停在终点（停站中或已待命）：`AT_STATION` 行，站台是车停的股道，发车 = max(计划发车, 车就绪)。
  - 还在路上：`EN_ROUTE` / `ARRIVING` 行（进站中照旧显示进站），时刻是发车 = max(计划发车, 到站 ETA + 终点计划停站)；
    站台是它到终点要停的股道（已选台为实际股道，否则为计划或暂定站台）。
  - 不知道下一趟（间隔发车、交路跑完）或下一趟不从本站始发时，照旧列“本站终到”。
  - 下一趟取交路里**真会开的**那一班（`TimetableService#nextDepartureOf`），与派车同一口径：已取消的、过了发车容差且票也不在了的都跳过——
    开服或刚发布时表从半路生效，车按时间绑到的那一班之后常有几班早已过了时刻，不会再出票，车接的是后面那一班。
    票还在等这辆车时（续班票等本交路的车不按容差到期）晚过容差也照列那一班，车到终点确实接着开它；直到晚点上限把车换下（换下的车没有下一趟、列“本站终到”，
    那一班由替补接或已取消）。票不在、替补又能准点接后面某一班时，同一轮出票扫描就把车换下，不会出现站牌列着、车却不开的那一班。
    带客回库班同理；车停在它的起点站时回收会等它、回收也优先走它的线路（见 reclaim-policy.md），站牌写的终点与车实际开去的车库一致。
- **晚点穿过终点**：续班票（与带客回库票）要等本交路的车跑完上一趟。车已在终点待命按待命登记的就绪时刻，还在路上按到终点的 ETA 加终点计划停站，
  这一班的发车取 max(票面, 车就绪)，下游各站的预计与晚点随之推后。不知道是哪辆车时（间隔发车）仍按起点第一辆待命车估。

## PIDS 现场刷新

屏幕和站台广播共用同一份到发快照。`StationStopObserverHub` 收到通知时，PIDS 只把变化放进队列。下一次主线程任务按车站合并，每站只推进一次版本。有观众的屏幕发现本站版本变化就提前检查内容，无需等待 `render.check-interval-ticks`。地图后台绘制和分块发送仍需时间。过期的进站帧即使绘制较慢，也不能盖回停靠提示。

| 现场变化 | 屏幕行为 |
|---|---|
| 下一停车站进入进站范围 | 沿用控车已算出的车头剩余距离和进站触发点边数，用 ETA 的 128 格、最多两条边判据更新运行中列车。通过车沿用站牌判定 |
| 真实扣停、恢复 | 撤下进站高亮，恢复时重申仍在范围内的进站目标，即使扣停超过 30 秒也可立即恢复。停在前站等发车时也不报下一站。广播仍按配置提前提醒，扣停期间暂停进站和通过提醒 |
| 到站、发车 | 到站事件已确认交路进度，立即按实际站台显示停靠。仅到站比首份站牌更早时补查该车一行。关门等许可期间仍停靠，实际发车后撤行 |
| 选台、改台 | 在对应停靠上更新站台和变更信息，交给原来的单站台、岛式和车站屏过滤 |
| 卸载、销毁、改派 | 清除旧班的现场记录和显示，防止旧采样让已移除的车重现 |

现场变化按车站、列车名、交路和停靠下标匹配，环线重复经停互不覆盖。站牌原始快照和列车里程保持只读。`PidsLiveUpdates` 在同一份快照及到发版本下复用投影，现场记录保留 30 秒，每 5 秒清理过期项。每次事件记住首次观察到的更新采样时刻，站牌输入追上该时刻后，就不会因下一份采样先到而重新显示旧进站提示或隐藏同名新车。常规定时采样和原有站牌缓存继续校正时间、通过状态及漏收的变化。该功能不增加 CBTC 采样、寻路或全网站牌重算。

站牌查询失败时，缓存保留上次成功采集的时间，重试间隔从失败时刻算起。首次查询就失败的空站牌不能确认任何采样。这样即使列车采样已更新，旧站牌也不会提前撤下进站或停靠提示。

上机验收时在同一站同时打开单站台和双站台屏，依次观察进站、扣停、放行、停妥、关门待发、下一班递补。另在 DYNAMIC 站台验证改台和工程车禁乘提示，并比对广播有无重复。使用 `/fta eta stats` 区分周期查询与事件投影，后者不计为全网站牌计算。

## 站牌查询统计（`/fta eta stats`）
站牌查询（`EtaService#getBoard`）先给缓存，过期了在后台刷新（stale-while-revalidate）：

- 1.5 秒内的结果直接返回；1.5–15 秒的先返回旧值，同时交后台刷新（同一块站牌同一时刻只有一个刷新任务，交出去 15 秒还没跑完视为丢了、重新交）。
- 没有旧值、旧值超过 15 秒、调度图换过、或服务已 `close()` 时，在调用线程同步算，与以前一样。后台算到一半换了图，结果丢掉。
- 主线程只拷一份不可变输入（`EtaBoardInput`：各车快照、停车状态、实际节点、选台、计划站台、待命登记、待发票据与预测、涉及的交路与车站目录条目、票据车型），计算本体在 `EtaCalculator`，后台不碰任何钩子、TrainCarts 对象或发车管理器。新加站牌计算读取的钩子时，要同步加进 `EtaBoardInput`，否则那一项按“未接入”处理并打 `ETA_BOARD_INPUT_MISS`（`EtaBoardInputTest` 守着这一点）。
- `PidsSnapshotProvider` 从站牌输入的采集时刻计算有效期。`pids.yml` 的 `render.snapshot-ttl-seconds` 默认 5 秒。有列车正在进站、停靠，或运行中列车预计在 30 秒内到达或通过时，有效期最多 2 秒。空站和仅有远期班次、票据或预报的车站照常缓存。30 秒只影响查询频率，不决定进站提示。
- 后台返回过期结果时，同站屏幕和广播共用一次查询，最早 1 秒后追读。例如第 0 秒采集进站状态，第 2 秒取到旧值并启动后台刷新，刷新完成后第 3 秒就能读到停靠状态。现场还需计入列车采样、后台排队、屏幕检查周期与 TPS。取数异常时按配置周期重试，沿用上一份可用行。
- 越站令等操作显式作废站牌时，也会丢弃共享输入，已排队或计算中的旧任务不能写回作废的结果。
- 单车与票据 ETA（`getForTrain`、`getForTicket` 等）仍在主线程同步算：只算一列车，HUD 也要靠它及时报“即将到站”。
- 咽喉查询按（图实例，站台节点）缓存（`StationThroats`，图用弱引用持有）。
- 后台线程是自带的单线程守护线程（`FetaruteTCAddon-ETA-Board-N`，空闲 30 秒退出），插件停用时 `close()`。

站牌计算不读库：终点站名查车站目录（`StationDirectory`，经 `attachStationLookup` 接入），交路运营类型、交路实体与停靠表查交路缓存
（`RouteDefinitionCache#findRecord/findById/listStops`）。两份缓存随改库命令刷新（车站、运营商改库后 `refreshStationDirectory`，交路改库后刷新交路缓存）。
剩下的只有 CPU：遍历全网列车快照与待发票据、估算走行；待发票据队列、出车预测与车库牌子都在主线程拷进输入，后台只算。

- `/fta eta stats`：自上次清零以来的调用次数、缓存命中率、重算次数、重算平均/最长耗时。
- `/fta eta stats reset`：清零统计，起算时刻改为现在；权限同其它 ETA 诊断命令（`fetarute.eta`）。
- 缓存窗口内的重复查询记为命中，不计耗时；只有真正执行 `computeBoard` 的调用记为重算。
- 单次重算超过 5 ms 时，在 `debug.enabled=true` 下输出 `ETA_BOARD_SLOW station=… ms=… rows=…`，便于把慢查询对上具体车站。
- 统计只在内存中累积：`/fta reload` 不清零，插件重启后从零开始。

实测建议：高峰时段先 `reset`，运行 10~15 分钟后查看平均与最长重算耗时（后台刷新的耗时不在主线程上）。

## 站牌为空的常见原因
`/fta eta board` 会合并三类来源：运行中列车快照 + 已生成但未发车的票据 + 未出票服务预测。出现 “rows=0” 常见原因如下：

- **spawn 未启用/计划未刷新**：`spawnSettings.enabled=false` 或 SpawnMonitor 未运行时，SpawnPlan 与预测不会更新。
- **horizon 太短**：ETA 计算超出窗口会被过滤（默认 10 分钟）。
- **站点未映射到图节点**：RouteDefinition 只包含解析到的 nodeId；若站点未配置 `graphNodeId` 或解析失败，匹配会跳过。
- **线路/RouteDefinition 缺失**：route 未能解析到足够节点时会被跳过。
