# 运行时调度接入说明

## 目标
- 让占用/闭塞成为“真正会挡车、会放行”的运行时硬约束。
- Dispatcher 负责编排 route progress、出发/移动授权，并且只在授权成功后写普通下一跳 destination。
- SignalSystem 只回答信号、安全约束、blocker 与距离，不直接控车。
- RuntimeTrainController 负责把信号和速度包络落到 TrainCarts（限速/停车/发车）。

## 职责边界
- `SignalEvaluator` / SignalSystem：只产出 `SignalDecision`、`SignalAspect`、blocker、距离与原因；没有可靠只读 preview 时 fail-closed，不写 destination、不 launch、不 acquire。
- `RuntimeTrainController`：只执行 STOP/CAUTION/PROCEED_WITH_CAUTION/PROCEED 的控车动作与 approach envelope 计算；不选择 DYNAMIC 站台，不推进 routeIndex，不拥有占用资源。
- `RuntimeDispatchService`：作为调度编排器，负责 route progress、RouteStop action 意图、DYNAMIC materialize、Layover/Depot/Station 授权，以及授权成功后的 destination commit。
- `RouteStopActionResolver`：只解析 CHANGE/DYNAMIC/DSTY 等 notes/action 意图，不修改 TrainCarts、routeIndex 或 occupancy。
- `DynamicDestinationResolver` / `DynamicPlatformAllocator`：只选择 DYNAMIC effective node；不写 destination，不 launch，不 stop，不 acquire。
- `MovementAuthorizationCoordinator`：封装普通移动授权顺序，返回授权结果；不写 destination、不控车、不推进 routeIndex。

## 运行时流程
1) 推进点触发：解析当前节点与 RouteStop action → 提交已确认的到达索引与实际图节点 → 构建前向 `movementRequiredRequest` 与当前位置 `protectiveRetainRequest` → preview/canEnter。普通 PASS 后续选台、缺图或构建失败不能撤销已发生的到达事实。
2) 允许进入且通过 hard-blocker 抑制检查：acquire 前向必须资源 → 重新评估 acquire 结果 → 生成 pending movement authorization token → 提交下一跳 destination → 激活 token → 发车/限速；若 acquire 或 destination commit 阶段被同 tick 竞争抢占，会释放本轮前向资源并硬 STOP。
3) 不允许进入：保留当前位置保护资源 → 对 confirmed hard blocker 清空 TrainCarts destination route/destination → speedLimit=0 + hard stop → 清除 movement token；仅非物理 CONFLICT 的 protective-only retain 可进入同向/过期诊断，外车占用同一 EDGE/NODE 时仍按硬 blocker 处理
4) 出站门控（站台/TERM）会额外检查优先级让行：若单线/道岔冲突队列存在更高优先级列车，则保持停站等待；若占用层返回 `allowed=true` 但没有 `conflictRelease` 标记且 blockers 中仍有其他列车的 NODE/EDGE 硬占用，则先回退 STOP，不会写入前向占用窗口。
5) DYNAMIC 目标解析采用 `NOT_APPLICABLE / SELECTED / BLOCKED` 三态结果。`BLOCKED` 表示已经声明 DYNAMIC，但当前无法安全 materialize（例如容量耗尽、定义无效，或图、当前位置、占用证据缺失）：运行中列车保持 STOP、清除占位 destination，并撤回当前全部纯 queue entry；不得让声明占位节点进入可写的 `canEnter/acquire/queue` 链路。
   仅当远端选台明确返回 `no-available-platform`，且下一节点是固定车站的 STOP 时，信号前瞻可把选台延到该站。本次授权和方向窗口截至固定停车站，仍需通过全套进路、占用和限速检查。紧邻动态目标、PASS、已选站台失效、图或证据缺失都保持原阻断。

6) 所有运行时可写授权请求与 Depot spawn gate 共用 DYNAMIC materialization boundary：已选定的首个 DYNAMIC 目标是本轮授权终点；更远处尚未解析的 DYNAMIC 会在占位节点前截断；紧邻目标尚未解析时直接 fail-closed。普通 lookahead 与原子联锁扩展都不得越过该边界，spawn 成功后的首个 destination 也必须来自同一份实际节点序列。若紧邻 DYNAMIC 位于一条超过 `DynamicPlatformAllocator.ALLOCATION_EDGE_THRESHOLD` 的物理路径之后，分配器仍会在当前边界完成候选选择；否则 routeIndex 无法前进到预选窗口，会形成自锁。这项例外只创建站台预订，不能扩大硬授权、绕过占用判定或直接写入绿灯；未来 DYNAMIC 继续受预选距离限制。

## 出发授权入口
- `LaunchAuthorizationService` 是闭塞出发授权的统一入口，顺序固定为：构建请求 → preview/canEnter → hard blocker 抑制 → acquire → 写 destination/launch/refresh 或 hold STOP。
- 当前已接入：Station/TERM 出站门控、Layover 复用发车、Depot spawn 前 preview 与 spawn 后 acquire。
- 运行中 progress tick 的普通移动授权已由 `MovementAuthorizationCoordinator` 收敛顺序；signal tick 仍由 `RuntimeDispatchService` 编排请求与诊断，但控车落地委托 `RuntimeTrainController`。
- 后续 Linked-Route 只能在构建 `AuthorizationPlan` 前后挂接 route 切换上下文，不应绕过本服务直接 launch；本轮未实现 Linked-Route 解析或切换。

## Waypoint 停站
- waypoint 节点在 RouteStop 标记为 STOP/TERMINATE 时也会执行停站（PASS 则直接通过）。
- 停站时长优先使用 `dwell=<秒>`，缺失时回退为 20 秒默认值。
- Waypoint STOP/TERMINATE 停站仍只在 `GROUP_ENTER` 触发，避免过早点刹导致居中不稳；已声明的普通 transit/PASS Waypoint 会在车头 `MEMBER_ENTER` 立即推进，覆盖 TrainCarts 未送达 `GROUP_ENTER` 的 TCCoasters 事件边界。随后重复事件由同节点/同索引去重窗吸收。
- 停站期间会保持 STOP 信号；STOP waypoint dwell handoff 属于明确行为例外，可提前写入下一跳 destination，确保发车时直接走寻路方向，但不会在此处放行或发车。
- 停站期间保留“当前节点 + 尾部保护（车身 + 车尾之后 `runtime.rear-guard-edges` 段边）”的占用，并同步刷新前方冲突队列位次，避免后车在等待窗口内抢占发车顺序。
- 运行时只要检测到列车仍在 dwell 窗口，就会强制维持 STOP（不依赖当前 index 再次命中 RouteStop），避免”停站后被提前放行”。
- 信号 tick 中门控等待、dwell 窗口、waypoint 停站三种”保持 STOP”场景统一由 `holdStopAtCurrentNode` 处理，保留当前占用 + 下发 STOP 控车。
- 对 STOP/TERM waypoint 的进站控车采用 handoff：信号 tick 不强制 STOP，而是与车站一样沿自动运行曲线刹向牌子之后的停车点（车中心对牌子，约半个车长；`StationStopCoordinator#waypointTailBlocks`），压上牌子后由停车对位接着刹完；车库咽喉上的停车同样如此。关闭速度曲线时按 `runtime.approach-speed-bps` 进站。
- 仅当存在前方 blocker（红灯/占用阻塞）时，才使用“到 blocker 的距离”触发进一步减速/停车；不使用到下一节点距离，避免提前刹停在牌子前。
- 停车对位与 AutoStation 共用 `AutoStopAligner`（`dispatcher/runtime/control`）：触牌（`GROUP_ENTER`）时不先停在牌子处，而是沿自动运行制动曲线（`StopCurveAction`）一段刹到列车中心对准牌子，停稳后离停车点还差一个“停准”范围以上时再前移，最多 3 次；列车中心已过牌子时就地停住、不往回开；量不出距离时才交给 TrainCarts 居中。区间点不认停车位置标，也不加 AutoStation 的停车误差。
- 停妥判定与 AutoStation 同一套（`AutoStopAligner.Settle`）：连续 3 tick 静止且对位动作走完（静止 20 tick 但动作挂着也算），上限 200 tick 加对位预计时长。
- 与 AutoStation 一样，对位停妥才算停下：停妥后才收窄占用（只留当前节点与尾部保护）、记停车状态并转 STOP、启动 dwell 与 `addActionWaitState()`；TERM 此时才登记 Layover（`readyAt` = 停妥 + dwell）。对位途中照常持有原授权，`WaypointStopState#centering` 让信号 tick 不干预控车；提前登记 Layover 会被待命 tick 的停车当场刹住对位动作，车头停在牌子上、车尾压着身后道岔，折返出车时道岔不再翻动、车又开回原股道。
- 对位前把限速放到 0.4 格/tick 且不低于此刻车速（触牌前调度可能已把限速压低；TrainCarts 的限速是硬截速）。驾驶员控车时不对位，照常保持 STOP，等驾驶员停稳。

## 自动闭塞点（AUTO_BLOCK）

- 普通轨与 TCC 共用无牌自动闭塞点。普通轨通常跨格越点，TCC 还可能在同一条长连接内部越点。`AutoBlockCrossingDetector` 每 tick 比较受管列车车头（`RailTracker` 状态，与建图量距离的口径一致）上一 tick 与本 tick 的位置。
- 越过判定（`AutoBlockCrossing`）：将车头唯一投影到实际 `RailPath` 的里程。持久化只保存锚点方块，因此取整条路径与该方块相交的全部里程包络；正向走过最后出口、反向走过最早出口才判越过。同一路径多次穿过该方块或发卡弯接近方块时只会延迟，不能提前推进。单 tick 沿轨道距离超过 8 格时跳过，不能用两端直线距离替代。
- 连续路径证明（`AutoBlockTraversal`）：同轨道段必须保持路径一致；跨段时克隆上一采样的 `RailState`，分别尝试两个走向，只有一个走向能在 8 格、64 段预算内连续到达当前样本时才接受。只走已加载区块，不执行牌子或列车动作；证明失败时不回退为空间接近或最近轨道列表。
- 只认锚点所属的那段轨道：锚点方块反查必须得到唯一轨道段，并且出现在已经证实经过的路径中。查不到所属段（区块未加载、反查不唯一）时不缓存失败，下次靠近再查。路径投影不唯一时不触发。
- 按区块找闭塞点时，查询 tick 端点包围盒外扩轨道距离预算后的全部区块，涵盖跨区块边界与弯道中间的锚点；多个越点事件按实际经过距离排序。
- 每个采样绑定图代次和车头身份；换图、撤图、换车头后重新建立基线。新旧图的位置不会拼成一次越点，锚点里程缓存也不跨代次使用。
- 越过时用 `AutoBlockSign`（TrainCarts 的 `TrackedFakeSign`）先对车头发 `MEMBER_ENTER`、再对编组发 `GROUP_ENTER`，与真牌子一致（`GROUP_ENTER` 会在进度记录缺失时先按标签补建）：
  - 事件照常经过 Bukkit 分发；`FTA_BYPASS` 旁路照常生效；牌子文字没有对应的 SignAction，TrainCarts 只分发事件、不执行动作。
  - `RuntimeDispatchListener` 按 `AutoBlockSign` 类型认出节点，与未声明的中间区间点走同一路径：闭塞点不在交路里，只记作最后经过的图节点（`RearGuardWindow.tracksIntermediateNode` 认 `AUTO_BLOCK`），尾部保护、信号起点与航位推算从它往回量。
- 原子进路窗口里，闭塞点和路径点一样算作出联锁区后的普通区间节点。
- 自动点不能缩短车长要求：两组道岔之间容不下整列车时，原子窗口继续穿过下一组道岔；列尾保护按各子区间实际长度覆盖整列车身，车长未知时保留全部可证明的后向路径。
- 自动点不写入交路索引。冷启动通过完整足迹索引补入车体下的子区间与跨越节点，作为 `HOLD_ONLY` 保护，随后仅按完整实时足迹收缩。自动点图无法定位车体区间时保持 `STOP_FIRST`，重新建图或恢复完整现场证据后再重建占用。
- 对外 ETA 诊断隐藏匿名自动点（对应节点字段为空），内部采样、剩余距离和列尾保护仍使用真实自动点进度。
- 图里没有闭塞点时，检测器每 tick 只比较一下各世界的生效图，不遍历列车。

### 重启后恢复最近经过的区间点

长区间只在 Route 里声明两站时，车头已通过中间点，`FTA_ROUTE_INDEX` 仍指向上一站。此时重启若只从上一站起算，会把已经出清的站台再占一次，可能与进站后车互相等待。

1. 收到未在 Route 声明的普通 Waypoint 或自动点经过事件时，将最近一条记录写入编组的 `FTA_GRAPH_PASSAGE`。沿用 TrainCarts 标签去重，不在信号 tick 写入，不额外扫描区块或访问数据库。模板出库与拆分清理此记录。
2. 启动或迟加载时，先核对本服标识、世界、编组 UID、交路 UUID 与名称、索引、进度更新时间和下一目标。每节车厢都须持有一致且唯一的身份、进度和经过标签。已观察到的到达和中间点优先，新出库不恢复。
3. 全局重建先冻结所有车。只要受管列车所在世界还有轨道几何处于 `WAITING`，就记录 `geometry-pending`，沿用原来每 20 tick 的重试，不提前把临时封锁解释成无路径。每次尝试每个相关世界只查一次，核验仍按原预算执行。已判定失败的区间保留封锁，不妨碍其他区间完成恢复。
   - 已启用表定出票时，首次尝试重建现场快照前记录轮询起点。重试不移动起点，冻结期间不出票。恢复后的首次正常轮询只检查从该起点之后到本轮为止的班次与走行票，沿用追补上限、在途票与交路去重。已有轮询或重置游标保持原值，不追发停服期间的历史班次。
4. 复用有效图路径查询和联锁索引。两端必须固定，已经经过的中间节点须是度数二的普通区间点或自动点。存档点前方尚未走到的岔路交给下一轮授权。实占边须连续，最前一条为存档点的出边。车体跨两条边时允许牌下共用格，但必须另有独占出边的采样，两边实占都保留。
5. 先按核验位置申请冻结占用，整批提交成功后才更新 `lastPassedGraphNode` 并输出 `SMART_STARTUP_PASSAGE_RESTORED`。失败重试重新取证。经过点恢复不改变交路索引。通过 `SMART_STARTUP_PASSAGE_REJECTED` 和 `SMART_BLOCKING_SNAPSHOT` 对照进度、车体占用和阻塞者。

#### 本地旧车停在岔前

未配置服务器标识、没有经过存档的静止列车，仅在全列身份和运行 ID 一致、实际目的地仍是下一固定目标时核验。要求车体横跨首个道岔前的普通区间点，来向有独立采样，车头唯一落在岔前边，足迹同时覆盖区间点与岔心共用格。只恢复到岔前点，保留车身和道岔邻边占用，不猜测岔后进路，不据此补办停站。已有但失配的经过记录不走这条路径。

#### 漏记一个普通 PASS

- 行车时复用车头换轨监听和注册表。下一拍再次核对车头、当前交路、实际目标以及 TC 实体牌与轨道的绑定。只有下一跳为无动作区间 PASS 且原跟踪器漏掉牌子时才补车头 `MEMBER_ENTER`，记录 `FTA_WAYPOINT_RAIL_RECOVERY`。跳牌、正常触发、邻股道、停站和附加指令不补。实体站咽喉或库咽喉仅在它本身是已下发的无动作 PASS、实际压到牌子绑定轨道时允许补车头事件，禁止从附近位置推断已经过咽喉。候选查询不加载区块。
- 重启时若索引仍指向上游，TC 目标仍为漏记点，经过存档却已记录其紧邻下游的普通区间点，核查两段无折返、两点均无分岔、整列只跨下游点相邻两边且各有独立采样。仅允许补一个无动作、无停时、无重复声明的普通 PASS。提交后更新进度和经过标签，记录 `SMART_STARTUP_PASS_RESTORED`。不重播到站、排班或 PIDS 事件，不直接设置目的地或签发授权。
- 如果记录恰好是普通 PASS 前的直连普通区间点，整列实占已定位在最后一条边或跨在目标上，且有独立来向采样，可恢复到记录中的经过点。此前经过的岔路不作为当前授权依据，不代办目标 PASS。
- 如果交路仍指向 SCC，车体已越过下一声明站 WSD 进入 JBS 方向，不能用上述机制补办 WSD 停站或直接解锁。

### 到站索引防回写

`routeIndex` 是当前交路中最后已到达的声明点。站内停靠、推进点和启动冻结共用同一检查。解析器优先向前查找，回环线路可以命中后一次出现。如果只能匹配到已办理的旧下标，调度忽略这次回写并记录 `SMART_ROUTE_ARRIVAL_STALE`，可按 `committedIndex` 和 `eventIndex` 排查乱序。发车检查在申请占用和查询时刻表之前拒绝旧站，旧会话不能覆盖当前站的进路。保留既有反弹纠向逻辑。交路移交和人工重设仍走原初始化入口。

### 旧索引与车体跨站错位

例如交路依次停靠 SCC、WSD、JBS，保存的索引仍在 SCC，全车却已经在 WSD 至 JBS 区间。即便没有 `FTA_GRAPH_PASSAGE`，启动和迟加载也会核对下一站。判据如下。

- 当前点、下一站和再下一点均为固定节点，下一站是明确的 `STATION` 且计划 `STOP`。不对新出库与交路中途生成点套用这项判断。
- 每个观测格都能定位，车体不占来向路径的任何一条边，全部候选边在下一站出站路径上连续分布。允许区间点的格同时命中相邻两边，还须至少一个格唯一命中第一个普通区间点或自动点之后的边。只压着站台邻边、列尾还在来向、原路折返、经过道岔或咽喉都不足以判定。路径复用现有图缓存，正常信号 tick 只检查已核对身份的扣停状态。
- 如果实体保存晚于 TrainCarts 属性，已完成的停站可能只留在实体一侧。AutoStation 在停稳、提交到站前记住上一次索引与 `FTA_ROUTE_UPDATED_AT`，放行时再次核对已提交的到站节点和新版本，将最近一次变更存入每节车厢的 `fetarutetcaddon:station_departure_v1`。停稳和放行各读取一次全列标签，每次按车厢逐节一次核对所需字段，不在信号 tick 写入，不强制存盘。跳停、对位超时、会话取消或身份不完整均不会生成本次记录。
- 仅在上述位置矛盾成立、没有更新的现场到站或经过证据时，检查全列记录与属性。本服、世界、列车 UID、运行 ID、时刻表交路标记、编组节数、交路 UUID 与名称、相邻三点、旧索引和旧版号都须相符。仅允许无附加指令的普通 STOP，新版号必须晚于旧版且不在未来。只补一站，重建时先按候选位置申请实占，整批提交成功才恢复索引、原到站时间和实际节点，记录 `SMART_STARTUP_STATION_RESTORED`。失败重试从头核验。恢复不补发到发事件，不直接改写目的地或发车，仍须通过正常授权。
- 旧存档缺记录、部分车厢缺失或核验失败时，保留原停车窗口、实占边和端点，写入 `SMART_STARTUP_STATION_HOLD` 与停因 `startup-station-index-mismatch`。物理快照成功提交后仅扣停该车；其余列车按原授权和互斥规则运行，涉及相同资源的列车仍可能等待。重新提交快照不会解除本轮扣停或收缩已保护的实占。
- 用 `/fta train debug <train>` 与 `/fta occupancy dump` 对照车体位置、方向、车次和最后实际完成的停站。核实可恢复的索引与运行方向后，管理员可用 `/fta train debug set route <company> <operator> <line> <route> train <train> <index>` 重新登记，原命令会重写目的地并刷新信号。未确认前不要用释放资源代替纠正交路。
- 出错兜底：单列车出 `RuntimeException` 只跳过这一列，整体出错跳过这一 tick，同类告警 60 秒最多一次；`LinkageError`（与当前 TrainCarts 版本不兼容）则停用检测器并告警一次。停用或漏判时列车越过闭塞点不推进"最后经过的节点"，占用要到下一个有名节点才释放，偏保守。

## TCC 轨道上的牌子

TC 在第一节车厢的前轮进入轨道段时发牌子事件，而 TCC 的一段轨道从前一连接的中点延伸到后一连接的中点，所以事件来时离节点可能还有半条连接。调度按节点算区间，`RuntimeDispatchListener` 和 AutoStation 收到事件后先排着（`NodeArrivalWait`），车头走到节点才处理，进度、时刻表实际时刻和停站都与普通轨道一致。规则：

- 同一列车的事件按到达顺序处理，后到的不插队。
- 车已经停着时来的事件当场处理（拆挂后重新触发本站牌子）。
- 自动闭塞点和道岔当场处理：自动闭塞点按真实里程越点；道岔要赶在 TC 选路之前改好目的地。这列车前面排着的事件先处理。
- 限速放开却停着，停够 5 秒就地处理；被限速压住（信号、全网重建）是在等放行，等够 5 分钟才就地处理。
- 列车要卸载时排着的事件当场处理：TC 认为这些牌子已经激活过，重新加载后不再发事件。

车头在 TCC 上时，`TrainPositionResolver` 沿轨道向前量到有名节点或自动闭塞点的锚点方块入口。越点按出口判定，入口与出口间的距离取决于曲线，擦角时可能接近零。跨段最多走 256 段、2048 格，且不超过当前区间长度加 2 格，避免把明显绕行的里程当作剩余距离。遇到中间道岔、区块未加载或走行不连续时退回坐标估算。坐标估算与入口不一定重合，短环线仍需实车验证。

尾程按目标和出口缓存 2 秒，每世界最多保留 4096 条。改轨、拖动开始与结束、快照替换或移除都会立即丢弃该世界的尾程与锚点反查缓存，包括未命中结果。可量到目标道岔本身，但不缓存该次走行。车身切片失败时保留可用路径并合入轨道方块链，长 TCC 连接可能因此多占相邻咽喉。

## AutoStation PASS
- AutoStation 的 STOP/TERMINATE 仍由停稳后的 `handleStationArrival` 推进，避免提前推进导致列车跳站。
- AutoStation 持有 `DepartureGate` 的中间站只推进 routeIndex 与 DYNAMIC effective node，不在 dwell/WaitState 窗口提前写下一跳 TrainCarts destination；下一跳 destination 由门控释放后的 signal tick 在最终授权通过时提交，避免静止停站期间被 TrainCarts 按出口方向反向。
- DYNAMIC 尽头站优先把空闲站台分配给进站列车；站台全满时，等待列车撤回投机性前向排队，让已停靠列车优先取得出站进路。容量等待不会新建前向 claim；当前位置缺少保护时只补 `NODE/HOLD_ONLY`，已有 NODE、EDGE、CONFLICT、PHYSICAL_FOOTPRINT 等真实 claim 原样保留。
- AutoStation 的 PASS 不会进入停站/开门流程，因此运行时监听器会在牌子触发时确认当前 RouteStop 为 PASS，并立即执行普通推进，避免列车 destination 卡在被通过的站台。
- `[train]` AutoStation 使用 `GROUP_ENTER` 推进 PASS；`[cart]` AutoStation 仅处理车头 `MEMBER_ENTER`，避免长编组重复推进。

## 发车方向

区间生成与折返判断按快照和有向节点对缓存离开方向。首次查询只遍历目标边的不可变足迹，按三维距离选起点，排除附近不连通的其他层，再沿相邻足迹取样。相邻按周围 26 格判定，紧贴的轨道仍可能混淆。方向证据不足时沿用节点连线估算。

- 发车方向以 TrainCarts 的寻路结果为准（根据当前 destination 计算下一跳 junction）。
- 调度层不再写入 `FTA_LAUNCH_DIR` 等方向 tag，避免两套方向逻辑相互覆盖。
- TCC 的接口在连接中点，接口的方向是中点的切线，弯道上可能和车头方向相反。所以长段轨道上不直接用它：看 TC 选的接口是本段轨道路径的哪一头，再取车头朝那头的行进方向（日志 `junction=… along_rail`）。车已在目的地这段轨道上时没有路由可查，在本段内朝节点走（`on_destination_rail`）。都只在本段内计算。
- 车不在节点上时沿轨道找最近的节点（`track_search`）。长段轨道上从车的实际位置出发，不从轨道方块出发，否则走到的节点可能记在反方向名下。
- TC 的寻路表只在寻路走到牌子时才记下名字：放牌时只查重名，`/train reroute` 也只从已登记的节点出发。一条线上没有已登记的节点时（没有道岔牌子、也没连到已登记的线），TC 永远走不到它。所以由 `TrainCartsPathNodes` 调 `discoverFromRail` 通知 TC，只是排进 TC 自己的寻路队列（每 tick 限时）：
  - 放 TCC 节点牌子时；启动时对已放好的 TCC 节点牌子。
  - 建图后：图里 TC 不认识的节点，和 TC 记的位置已不对的节点。局部建图合并的旧快照可能覆盖整个世界，补查实体牌轨道只在已加载的区块进行，远端节点留待当地建图或发车兜底。TCC 节点一律重新寻路，因为接口名是连接的序号，改轨后旧路由可能指向别的接口。
  - 发车时 TC 给不出方向：对车下的轨道和目的地各问一次（每根轨道只问一次）。
- 实体牌子不在放牌时通知：TC 会沿连通的路网逐级重寻，每放一块来一遍太贵，建图后统一处理。
- TC 给不出方向且正在寻路时，发车命令先接受，在动作队列里等寻路完成再定方向（`WaitForRoutingAction`，上限 30 秒）。驾驶员列车这时不调头。
- 寻路完成后仍给不出方向才按两点连线（注册表 `fallback_registry` 或调度图 `fallback_graph`）猜测，轨道绕弯时可能开反，此时打 warn 日志。
- TC 对没有 switcher 牌子的节点只向两头寻路，经过分岔也只走当前扳向。TCC 分岔要按目的地选路，分岔节点仍要放 TC 的 switcher 牌子。

## 信号变化监测
- `RuntimeSignalMonitor` 每 tick 接收轻量 heartbeat；`runtime.dispatch-tick-interval-ticks` 只限制新一轮候选快照的开始频率。
- 一份候选快照的列车处理采用 5 ms 协作预算。预算耗尽时保留 FIFO 游标，下一 tick 继续处理同一快照；不会为追赶周期而重新扫描、插队或丢弃候选。
- 清车后，即使进度、占用和折返候选都已移除，迟到的信号回调仍可能留下阻塞快照、授权令牌、发车抑制和停车状态。
  完整周期收尾时复用规范车名集合清理这些派生缓存。仅有缓存的车名不会触发物理资源释放。现场重建期间跳过这一步，出库实体化、站停锁定和启动足迹保护中的车名也保留。
- 只有完整候选周期结束后才执行 orphan、ETA snapshot 与 dwell 收尾，且收尾前重新读取当前 FTA 编组 owner，避免 Depot materialization、改名或实体销毁期间误删新授权。
- `RuntimeSignalMonitor` 只负责巡检、异常清理与 ETA 采样，实际信号控制仍由 `RuntimeDispatchService.handleSignalTick(...)` 完成。
- 完整 `handleSignalTick(...)` 只在首次观测、列车正运动或物理运动状态发生变化时由周期巡检调用。稳定静止列车已经完成本轮 STOP/queue 决定，周期巡检不得把它重新送入方向解析、进路构建或占用触碰。资源释放会唤醒直接队首以及在该资源上显式登记的动态容量等待者；Gate Queue 资格变化仍只唤醒该队首。没有新资源事实的持续静止异常由 `TrainHealthMonitor` 的冷却恢复路径处理。
- 对运行中列车重新评估 canEnter，信号变化时会触发发车/限速。
- 即便信号未变化，也会刷新限速（用于边限速变化或阻塞解除后的速度恢复）；目标速度升高且列车身上没有别的 TrainCarts 动作时会补一次牵引，否则只调高 speedLimit 列车不会加速（规则见 `train-config.md`）。
- 同一 active Movement Authority 下，即使列车仍物理静止，信号重评估也不会重写 TrainCarts action queue、destination、token 或 occupancy。执行层只接受一次具有相同参数的 launch；物理推进、STOP/撤销或新授权才会消费该 pending command。静止故障恢复由独立的 `TrainHealthMonitor` 以阈值、阶段和冷却执行，周期信号检查绝不能充当重试计时器。
- 发车/加速动作会做节流（`runtime.launch-cooldown-ticks`），避免动作队列膨胀。
- 降低 `speedLimit` 属于安全上限，执行层不会再用速度命令限幅延迟它；列车仍在运动且目标速度下降时，会补发一次 TrainCarts launch 控速动作，让 approach/限速按加减速度平滑收敛。站间只写车站时，边限速基准是本段路径的限速包络（所在区间限速 + 刹得住前方更低限速的速度），不是整段最小限速。若 `/fta train debug` 显示 `edge_limit`、`edge_speed_lookahead`、`movement_authority` 或 approach limiter，写入的 cap 应立即反映该限制。
- 硬 STOP 下发 speedLimit=0、清动作队列、调用 TrainCarts hard stop，并撤销旧 destination 的运动授权；destination 的清除由具体停因和配置决定。普通占用等待与硬停车分别保留其恢复契约。非物理 CONFLICT 上的 protective-only retain 可在同一 single-corridor 方向已证明一致时降级为跟驰/过期诊断；外车持有同一 EDGE/NODE 时不适用该放宽。
- 到达入口与周期信号、出站门控共用安全状态停车规则：交路定义缺失时不猜测新索引，立即硬停车；普通 PASS 已确认到达但图快照缺失时，先提交到达事实再硬停车。原有 claim 与 destination 保留，恢复后必须重新通过 acquire、token 与最终信号发布门。
- STOP waypoint dwell handoff 与计划进站 approach 不走 hard STOP；它们可以继续使用 planned-stop 减速曲线，但 movement token 与 hard STOP 抑制状态会隔离闭塞红灯和计划停站语义。仅当当前 route index 后已证明存在非 `PASS` RouteStop 时，`ROUTE_STOP_OR_TERMINAL` 才会记录 `MOVEMENT_AUTHORITY_PLANNED_STOP_ADVISORY` 并交给 Smart Dispatcher→Signal 产生 approach/CAUTION；不得因制动距离在到站前变成 `STOP` 或写入 0 速度。裸 route 终点、真实 blocker、对向、UNKNOWN、路径/物理证据缺失仍保持 fail-closed STOP。
- Movement Authority 的 `authorityEnd` 会标记来源原因：`HARD_BLOCKER`、`ROUTE_STOP_OR_TERMINAL`、`DWELL_OR_STATION_STOP`、`SINGLE_EXIT_NOT_VERIFIED`、`MAX_AUTHORITY_CAP_REACHED` 属于物理边界；`ARTIFICIAL_WINDOW_LIMIT` 只表示当前 lookahead/授权窗口被截断。人工窗口边界只用于内部扩展与诊断，不得单独把可见信号降级为 PROCEED_WITH_CAUTION/STOP。
- 信号 tick 会为同一列车/routeIndex 构建 canonical `MovementPlanSnapshot`：包含 effective from/to、完整 expanded path、有向边、single conflict 方向、switcher path signature，以及 occupancy/progress 版本。物理 expanded path 可从已验证的中间 `lastPassedGraphNode` 起算；single 方向另用未裁掉 route-leg 起点的 canonical direction context 解析，该上下文不申请资源。Entry lookahead、canEnterPreview、Movement Authority 与最终发布门都必须复用该快照，不能各自重新猜测路径或方向。
- single 方向诊断只在实时窗口与 canonical direction context 完成合并、并过滤到本次实际申请的 `CONFLICT:single:*` 资源之后输出。短窗口暂时无法解析、但完整计划已经恢复方向的中间态不再记录为“方向判定失败”；真正最终 UNKNOWN 的资源仍以 `stage=FINAL`、train、route、purpose、window/plan 状态记录并 fail-closed。
- AutoStation 在 WaitState 期间会向运行时申请 `DepartureGate`（会话锁），信号 tick 会强制维持 STOP；仅在门控放行且会话匹配时释放，避免“停站后被信号 tick 提前发车”。中间站持锁期间不会提前写下一跳 destination，防止 TrainCarts 在静止停站窗口提前重算朝向。
- 出站门控、推进点、destination reissue 与周期信号 tick 统一采用“两层前瞻”：
  - `hardAuthorityWindow` 只覆盖当前 tick 真正要进入的短窗口，只有这里的 live hard blocker 才能直接 STOP 或触发 acquire failure。
  - `advisoryLookaheadWindow` 使用同一个 expanded path 的更远前瞻，只用于 station stop、真实 NODE/EDGE blocker、active opposite single conflict、switcher throat 等风险的 CAUTION / target speed 计算；其资源不得进入 `MOVEMENT_REQUIRED`。
- `BLOCKED_BY_OCCUPANCY`、`WAITING_FOR_SINGLE_ZONE` 与 protective retain 等可恢复 STOP 会保存当时的外部 blocker 快照。最终 Signal 发布除了核验本次 `hardAuthorityWindow` 外，还必须复核这些 blocker 是否仍以 `MOVEMENT_REQUIRED`、`PHYSICAL_FOOTPRINT`、`PROTECTIVE_RETAIN` 或 `HOLD_ONLY` 存在；只要其中任一项仍归外车，短窗口的新 token 不得清除 STOP 或发布行驶信号；运行中的车此时沿已持有授权刹车，闩锁随刹车停因延续（见“被拒时沿已持有授权刹车”）。只有 claim 已释放、原子转移给本车，或降级为纯 `QUEUE_POSITION` / preview 诊断后，才允许完整授权链恢复信号；快照不可读时按 fail-closed 保持 STOP。
- 排查“绿灯后速度突然归零”时，按同一列车时间线关联 `SMART_STOP_LIFECYCLE`、`SMART_SIGNAL_FINAL` 与 `DIRECT_SIGNAL_UPDATE_SUPPRESSED`。若仍见 `reason=active-occupancy-stop-blocker-still-held`，`hardBarrierReason` 会给出 `资源@claim:owner:role`；应等待真实资源释放事件触发完整重评估，禁止手工释放 claim、清库或用队列位次替代物理清空证明。
- `SMART_ROUTE_ARRIVAL`、`SMART_STOP_LIFECYCLE` 和 `SMART_RESOURCE_LIFECYCLE` 由生产端按实际变化去重后逐次保留，不消耗每分钟普通观察预算。稳定 STOP 与无语义变化的 claim refresh 不重复输出；blocker 按资源、owner 与角色去重排序，枚举顺序变化不算新停因。资源事件记录创建、释放与 owner/角色/方向变化；周期 signal/resource snapshot 仍受预算限制。账本事件不能单独证明现场车尾已清空。
- 手驾行驶时，上一轮获准的硬窗口要能容纳下一轮延伸被拒时的常用制动。用 `DriverSignalPreview` 已有的车辆参数和 `SpeedCurve` 估算一个调度周期后可达的速度，按该速度预留巡检期间的行程、B4 建压与停车距离、司机停车余量、一格测距误差和一物理拍。再加授权终点净空，与原硬窗口下限取大。前车在下一段时，列车能更早收到正式停车指令。是否显示预告、风险点位置、司机反应秒数均不参与硬窗口计算。
  - 例如车速 8.6 格/秒、牵引 1.1 格/秒²、B4 减速度 1.5 格/秒²、建压折算 1/3 秒、调度周期 20 tick，按默认余量算，硬窗口下限从 37 格增至 49 格。实际申请仍沿原有图边扩展，并受计划停车点、边数上限和共享准入约束。没有额外查图、排队或获取令牌。
- 周期信号 tick 与推进点的 `hardAuthorityWindow` 会在列车移动时按“当前制动距离 + 跟驰/authority 安全余量”扩展，最多保留 8 条展开图边。这样短咽喉、站前折返与 PWC 前的小段不会因为固定 1-edge 授权而漏看可制动距离内的真实冲突。停着的车同样要求“车头 + 安全余量”（制动距离为 0），见下一条。
- 这段距离从**车头**量起：窗口从当前图节点起算，行进中的列车要补上车头已驶过当前节点的那一段（`TrainPositionResolver` 按车头坐标插值；取不到车头位置时按 0 计，回到从节点起算）。否则车头在一条长边上越走越远，窗口却一直按“节点起算已够长”不往前伸，直到压过下一节点才发现前方拿不到——那时已在制动距离内。实服 2026-09-27：回库 MT 从 `MLU:2:001` 起的 47 格窗口一路“够长”，车头越过 `MLU:2:002` 后穿渡线的原子窗口才被拒，冲出 17 格停在渡线道岔尖轨上。代价：被拒时列车会在离被拒资源约“跟驰停车余量 + authority 注意余量”（实服 16 + 24 = 40 格）处开始停车，长边上比以前停得靠后；短边上本来就是这样。
- **停着时也保留余量**，要求才前后一致：刹车途中车头前进、制动距离缩短，两者之和不变，停稳后仍是“车头 + 余量”。以前停着只要一条边，被挡停下的车下一拍就按一条边放行，起步后按“制动距离 + 余量”又被挡——这就是“突然停下、下一拍又放行”和起步闪烁。实服 2026-09-27 四小时日志：3 秒内解除的停车 458 次，431 次解除时挡车资源仍在。例外（停着时仍用单边窗口）：
  - 停在 `SWITCHER` 节点上的车：道岔出清要能先动，不能因余量里更远的占用原地不动；
  - 余量会盖满整份行车计划时（离 route 终点、或未选站台的 `DYNAMIC` 不到一个余量）：那里本来就是真实停车点，盖满计划会把授权终点变成物理终点，可恢复的保持随之升级为作废授权的硬停车。

  健康恢复的“清理自持单线方向”预览与“重发 destination”也走同一口径：前者预览的就是信号 tick 会发的请求，后者若按单边窗口放行，下一拍信号 tick 按余量又会挡回。
- 停站（dwell）期间信号 tick 直接保持 STOP、不申请前向授权，所以停着的余量不会让停站的车提前多占前方资源。代价只落在“停着准备走”的车上：要等车头前方约 40 格都拿得到才起步，而不是先走一条边再被挡。
- **窗口不越过前方第一个计划停车点**（`capHardAuthorityAtPlannedStop`）：沿有效 route 节点往前找第一个 `RouteStop` 不是 `PASS`（STOP/TERMINATE）的节点，若它落在最小距离之内，最小距离封顶到它，窗口在站台节点收住。列车反正要在那里停，站台之后的资源发车前用不到；不封顶时，离站台不到一个余量的车会被前车留在站台**之后**的尾部保护挡在站外，站台明明空着。实服 2026-09-27：MT 进 SPB:1 前被前车留在 `PTK:SPB:1:002` 的尾部保护挡住，0245/8312/2989/4909 各等 29/26/22/143 秒，4909 那 143 秒把后车堵在汇合岔上，引出了 SPB 汇合岔互等。停稳时车头越过站台节点半个车长，与“停着只要一条边”时挪进站台相同，停车保持随后接管当前边。行进与静止、信号 tick 与推进点都走这一条；通过点（`PASS`）照旧伸过去。
- **前瞻测距同样不为停车点之后的远处道岔在站外停车**（`PlannedStopSwitcherClearance`）：凡一端连着道岔的区间都带这个道岔的冲突键，前瞻把冲突起点量在“通往道岔那条区间”的起点上；站台节点后面紧接一段长区间再到道岔时，这个起点就是站台节点，别的车经过道岔时，驶向站台的车会被移动授权按“站台节点处有硬约束”在制动距离内当拍降为 STOP（Smart 随后标成 `hold_at_signal:switcher_not_verified:braking:inside-stop-distance`），而它本来就要在站台停车。下一路径点是非 `PASS` 的计划停车点、道岔首次出现在它之后、且离它不小于“保守车长 + 移动授权停车余量”时，只在前瞻测距里去掉这把道岔冲突键：停站时车头越过站台节点也碰不到道岔。道岔节点、区间等物理占用照常计入；车长未知、道岔太近、下一点只是通过时都不放宽；准入不变，出站时硬授权窗口照样要取得这把冲突键。
- **CBTC 远端占用和当前黄灯**。同时启用速度曲线和移动授权时，若当前仍为通行、建议风险全部来自可定位的节点或边，复用 `SignalLookahead` 量到最近入口的沿轨距离，扣除车头进度。重复经过同一资源按首次进入计算。只有距离严格大于以下两项的较大者才推迟建议黄灯，诊断为 `ADVISORY_TRAFFIC_DISTANT`。
  - 智能调度使用的规划视野，即每条前瞻边 64 格，默认三条边共 192 格。
  - 取本边限速与实际车速较大者计算的硬授权制动距离和安全余量，再加一次调度间隔内的行程。
  - 司机预告区分预计转黄点与占用入口。仅推迟建议黄灯，原有前车限速、移动授权、进站曲线、独立慢速边、道岔和单线冲突继续生效。缺少定位依据或同批有其它类型的阻塞时沿用原判定。排查乘客页显示注意并限速 36 km/h 时，对照 `SIGNAL_ASPECT_STAGING` 的原因和实际占用入口，不能只看两车中心间距。
- **人工驾驶信号预告**。常规 `LOOKAHEAD_PREVIEW` 发现的风险可以直接导致「注意」和降速。人工驾驶获绿灯放行时，`DriverSignalPreview` 可以扩展只读前瞻。调度沿已展开的图边累计实际长度，扣除车头进度。前车取被占 EDGE 的入口或被占 NODE，已知计划停车点及之后的风险不提示。
  - 中途接管行驶中的调度列车时，先绑定人工控制权，按实测速度、当前 B4 制动力及建压时间准备取样范围，在第一次手动控车前刷新一次信号。ATO 转人工先清除旧许可。取样与后续物理拍共用运行曲线和前瞻，计入行驶补查的节流间隔。调度未给出有效许可时，仍按无许可防护。
  - 反应时间从可见预告到首次制动建议计算。接管时已经逼近制动点、前方刚出现新占用或授权突然收短时，物理上可能不足配置的 5 秒，此时立即提示并照常防护。
  - 绿灯下，变灯点和阻塞位置分开记录。前者决定下一信号和注意限速，后者来自同一次只读前瞻中已定位的占用或前车。即使有更近的限速，也保留实际阻塞。两者共用取样时刻、里程和有效期。驾驶引导仅在需要时多评估一次原有的停车曲线，选取更紧的约束。限速占据主提示时在 Boss 栏附上「可能停车」。
  - 黄灯下先取本轮 `SignalLookahead.distanceToBlocker` 与 `ForwardOccupancy.distanceFromHead` 中较近的有效风险。仅当已有风险且令牌证明存在物理授权边界时，`DriverPreviewSampler.stopRiskDistance` 才进一步限制提示距离。复用 `HeldAuthorityBraking.brakingEndIndex`，以硬授权终点和沿途更近的下一路由节点确定可用前缀，再逐边核对本次请求的方向路径和实际边，扣除车头进度。起终点、边或长度无法核对时保留原风险距离。
  - 黄灯下分别保存可用制动终点和实际阻塞。前者扣完余量或被越过后，不再展示过期距离。只要有效样本中的阻塞仍在前方，就保留零速建议。完整采样确认解除、样本过期或许可失效时撤销，简化许可不会延长样本寿命。
  - 预告继续沿用驾驶建议的 S 形曲线和牵引估计，停车余量在现有环节各扣一次。没有风险时，普通窗口末端和经过的节点均不产生停车提示。没有新增图搜索、占用申请或数据库查询。实际 STOP、授权与紧急制动仍按当拍状态处理。
  - 常规前瞻默认从 3 条边起算。额外查询覆盖 B4 制动距离、剩余响应距离、司机反应距离、线路余量和一秒取样行程，并尽量多看常规窗口外的第一条边。延伸路径必须与原路径前缀一致，沿用动态进路边界和最大边数，只读查险，不申请资源、不排队。即使长边使风险离车头很远，下一节点将把风险带入常规前瞻时，也按距该节点的剩余行程预告。
  - 行驶中的人工列车按许可年龄和完整前瞻样本年龄分别检查。任一达到半个许可过期周期（最多 20 tick），就通过现有重评队列申请下一 tick 重算。短边连续过牌的简化指令不替代完整测距。申请本身不续签许可，失败时仍执行过期防护。全网巡检间隔和 ATO 控车逻辑不变。
  - 计分板与 Boss 栏共用一份 `DriverGuidance.Advice`。HUD 刷新只扣除取样后的里程，沿用已有的前方限速边遍历。黄灯速度来自已有连通分量索引，只有前瞻存在风险时才读。下一边的放行必须同时满足请求资源中有该边、用途为 `MOVEMENT_REQUIRED`、已有对应限速样本、尚未到计划停车点。仅凭“没有查到风险”不显示下一绿灯。
  - 司机操作、配置和距离算例见[列车配置](train-config.md#先看到黄色预告时怎么开)。
- **区间跟车预减速**。周期信号沿本轮展开路径扫描前车，一次扫描同时给出原信号判定和提前减速所需的距离。信号判定保持原口径。自动列车的预减速以被占 EDGE 的入口或被占 NODE 为界，忽略排队、预览和解锁预约。仅当起点匹配时才减去车头进度，计划停车点及以后的占用不叠加此曲线。绿灯下按自动运行舒适减速度、跟车余量和剩余距离推算限速，最低只降到本区注意速度。这个下限只属于预减速曲线，不能抵消更低的边限速、黄灯、停车命令或移动授权。无需估计前车今后会走多远。诊断来源为 `following_curve`。
  - `SpeedLimitRamp` 用同一实体自取样起的受限位移逐 tick 重算，过节点的无上下文放行沿用保持上限。黄灯与移动授权上限即便高于当前慢边限速，进入快边时也要保留，直至完整重算或斜坡到期。同一周期连续经过几个节点时，获准提速后只保留能跨边生效的约束，舍弃已驶离边的旧命令，不重新开始计时。被挡后仍在同一交路恢复期的车过节点时最多给注意信号，完整信号链复核原速窗口后再恢复。常规巡航跳过这次恢复检查所需的额外边限速查询。
  - 这是对已知前车的提前收速。突然出现的黄灯和更严限速当拍执行。没有改变进路选择、所有权、发车门控、排班计算或同一 EDGE 的准入规则。
- **被拒时沿已持有授权刹车**（`HeldAuthorityBraking`）：运行中的车在信号 tick 延伸被拒（`BLOCKED_BY_OCCUPANCY`、`PROTECTIVE_RETAIN_HOLD`、`WAITING_FOR_SINGLE_ZONE`）时，不再当拍清零速度——`group.stop()` 是 `vel.setZero()`，就是瞬停——而是沿上一拍已授予、仍由本车以 `MOVEMENT_REQUIRED` 独占的那段授权，刹到“授权终点 − `movement-authority-stop-margin-blocks`”前。停车保持期间这段资源不释放；STOP 带上到停车点的距离落地，走与计划停车同一条制动曲线（`TrainLaunchManager#resolveStopSpeed`，限速不高于当前车速，离终点还远时只保持车速、不借 STOP 加速）。停稳后照旧收缩到当前位置。
  - `BRAKING_WITHIN_AUTHORITY` 只用于这类拒绝。物理曲线模式按已扣停车余量的距离再扣一次提前制动缓冲，复用现有斜坡逐 tick 降速，直到命令替换、停稳、外部接管或登记到期。斜坡不补牵引，零限速不受最小写入步长限制。重新取样时继承仍由本车斜坡持有的更低限速，包括 P3 已写入的上限。停车斜坡拒绝 P3 试验写入。其他曲线类型仍按原调度周期执行。
  - 推进点已重新获准但还没有完整速度上下文时，冻结当前上限并停止沿旧停车点继续减速。若 TrainCarts 的速度向量仍高于斜坡截速后的上限，先让原控车动作把向量降至已写入的上限。新的更严限速仍立即执行。外部写入或同步回调接管后，旧斜坡退出。
  - 跨 EDGE 只延续限速。每次制动决策仍需当前有效令牌、持有资源和车头定位，不能把逐 tick 位移累加当作授权凭证。车头插值越界或授权终点不在前方时仍即时停车。
  - 制动终点取有效令牌的 `authorityEndNode` 与下一个必须停车或选路的边界中更近的一处。只有令牌目的地和交路一致、明确为无动作 `PASS` 的站台或普通区间点才允许沿既有授权跨牌制动。只延续到下一声明点、道岔、咽喉或非普通中间点前。黄灯下的停车风险预告也使用这处边界。
  - 车头速度统一取 TrainCarts 的 `MinecartMember.getRealSpeed()`。高速过牌可能发生在物理子步内，直接读实体的位移向量会把子步速度误作整拍速度，导致制动距离与硬授权窗口偏短。
  - fail-closed，任一成立就当拍停车（与旧版相同）：列车静止；没有有效 token 或带 movement inhibitor；token 终点不在本拍行车计划前方；token 里前方任一资源不再以 `MOVEMENT_REQUIRED` 持有；车头到终点的路径不全在 token 内；边长或车头位置读不到（坐标插值被钳到边末端也算读不到）；车头已进停车余量。
  - 为什么安全：路径上的 NODE/EDGE 与冲突资源都由本车 `MOVEMENT_REQUIRED` 独占，别的车拿不到。TrainCarts 的限速是硬切（每个物理步把 maxSpeed 设为限速），每拍（实服 `dispatch-tick-interval-ticks: 20`，即 1 秒）把限速压在 √(2a·(d − `speed-curve-early-brake-blocks`)) 以下，两拍之间最多走一拍的距离，停车点前的剩余距离 d 不会穿过 0：early-brake 12、a ≤ 1 时至少还剩约 11.5 格；early-brake 为 0 时最多越过 a/2 格，由停车余量吸收。拍间隔拉长到 T 秒时下界变成 early-brake − aT²/2。
  - 停因明细：运行中被拒时追加 `:braking=held-authority` 或 `:braking=instant:<原因>`，写在必留的 `SMART_STOP_LIFECYCLE` 行里；停稳后明细不带后缀，算新的停车生命周期，所以一次运行中被拒会有两行 `event=enter`。
  - 可恢复保持与停车阻挡闩锁同样沿已持有授权刹车。两者都在 acquire 成功、签了新令牌之后才回滚：新令牌描述的窗口里本拍新拿的已被放掉，可恢复保持还会把它转成未激活的待定令牌，所以刹车的依据是本拍开始时那张令牌（`brakeAlongTickStartAuthority`），判据与上面相同；刹得住就把它放回作为生效的授权，下一拍才能接着刹，别的车读到的也是本车实际持有的授权。
    - 可恢复保持（`SMART_DISPATCH_RECOVERABLE_HOLD`）只判、不收缩，见“授权回滚”一条。以前这里当拍清零速度。
    - 最终校验因停车记下的阻挡仍被占（`active-occupancy-stop-blocker-still-held`）失败时，先放掉本拍新拿的（回滚基线不变），刹得住就按停车保持收缩但留下刹车段、不作废授权；停因沿用原停因代码，明细为 `final-authorization:active-occupancy-stop-blocker-still-held:<资源@角色>:braking=held-authority`，仍被占的阻挡照旧记着，下一拍闩锁继续生效，直到它们释放。以前这里作废授权、当拍硬停车，停因换成不带阻挡的 `AUTHORIZATION_FAILURE`，下一拍闩锁就没了——这一下急停什么也没换来。刹不住（含静止、本拍开始时的授权已不完整）仍走作废授权的硬停车。其余最终校验失败（单线硬屏障、快照过期、硬授权不在手、令牌失效等）说明本拍授权本身有问题，不在此列，照旧作废硬停（`HeldAuthorityBraking#appliesToFinalValidationFailure`）。
  - 过牌推进先合并仍持有的前方资源，再统一释放窗口外资源。无动作 PASS 过牌时若申请延伸被外车的 NODE 或 EDGE 拒绝，只有旧令牌有效、阻塞位于其外、原路径仍可核验时，才记录 `BLOCKED_BY_OCCUPANCY` 并沿旧授权制动。过牌、周期准入、取资源和放行前复核均检查外车硬占用是否落在旧授权内，若重叠则撤权硬停。周期判定仅遇保护保留时仍扣车，重叠时禁止沿旧授权滑行，但不清目的地或令牌。正常延伸被拒时已记录经过事实，仍保持 STOP，不能签发新许可或改写目的地。余量耗尽、轨道封锁、持有证据不足等继续即时停车。恢复须重新通过正常仲裁，计分沿用司机防护的连续合规判据。
- 若首个 `SWITCHER` 或显式咽喉已经进入普通 hard lookahead，`OccupancyRequestBuilder` 会把当前安全边界至冲突点、再到首个正常图边界/出清站点的 NODE、EDGE、CONFLICT 原子提升为硬进路窗口。更远的平交道口只保留在 advisory/完整 Movement Plan 中，不能从数百方块外提前锁闭；一旦联锁已进入硬窗口却找不到可证明出口，请求构造会失败，PERIODIC 与推进点入口都会立即撤销旧 Movement Authority、写入 movement inhibitor 并落地硬 STOP，禁止“入口已放行、列车却沿用上周期 PROCEED 停在道口中间”。
- 前向授权请求中只有下一跳 NODE/EDGE/必要冲突资源标记为 `MOVEMENT_REQUIRED`，当前位置、尾部保护与 hold-only single claim 只作为 `PROTECTIVE_RETAIN` / `HOLD_ONLY` 保留。前向授权不得把 rear guard 或 advisory blocker 混入 fail-closed 请求。
- 发车门控是 admission gate：它保留完整的选定前向路径与必要的原子联锁窗口来判断是否允许出发，但正式 acquire 只写 `MOVEMENT_REQUIRED` 资源，不覆盖 rear guard 或 hold retain claim。
- `canEnter` 的 hard-blocker fail-closed 只作用于 `MOVEMENT_REQUIRED`；保护性资源冲突不会阻止前车继续前进，只会保留本车保护窗口、约束后车，或作为 stale protective claim 的清理候选。
- 出站门控、推进点与周期信号 tick 统一采用“先 `canEnter` / `evaluateProceedDecision`，确认无未标记 hard-blocker bypass 后再 `acquire`，并把 acquire 返回值作为最终放行判定”的顺序；带 `conflictRelease` 标记的场景由占用层 partial acquire，避免死锁释放被误抑制，同时不污染 blocker 的 NODE/EDGE claim。
- 前方列车信号调整会按调度图展开后的 edge 扫描，而不是按 route waypoint 段计数。长单线中 `A -> D` 这种 route-defined segment 会先展开为 `A -> M1 -> M2 -> ... -> D`，再按实际 edge 数切分 hard authority 与 advisory horizon，避免把远端站点或远端列车作为当前 hard movement resource 直接打红灯。
- 前方列车 edge-count 跟驰扫描必须使用完整 advisory / expanded path，而不是 1-edge hard authority window；hard window 只决定当前 tick 是否能进入下一段，不能替代“前方几条 edge 内是否有列车”的黄灯/慢行判断。
- 同向单线的 `CONFLICT:single` claim 只表示走廊方向与入队/授权关系，不代表前车物理位置。跟驰距离必须来自前车真实 `NODE` / `EDGE` claim；否则 conflict entry 会被映射到单线入口距离 0，导致后车即使离前车很远也被误判为 STOP。
- 单线区入口到出口全是普通线路（没有道岔、咽喉）且路段上没有外车时，出口落在硬授权窗口外也算证明了能出区（`SMART_ADMISSION_EXIT_PROOF source=plain-corridor`）：这样的区内到处都能停车。硬窗口不扩张，对向、方向未知和前车的检查照旧；同向已有前车时仍要等前车的出口可见。
- 对向单线准入使用 section 级 `CONFLICT:single:section:bridge:<endA>~<endB>` token：固定命名空间与归一化边界端点使资源身份不受连通分量最小节点漂移影响。section 已被某方向占用/预留时，反向请求在入口前 STOP 并进入队列；同向请求不被 section token 串行化，仍由真实 `NODE` / `EDGE` claim、headway 与速度约束控制。section 方向缺失时按 `UNKNOWN` fail closed，不能绕过真实 hard blocker。
- section token 与旧 per-micro `CONFLICT:single:*` 迁移期并存时，未知方向不得单独制造 phantom STOP；只有同一 single/section 资源上存在外部占用或队列预留，且不能证明同向时才 fail closed。
- section claim 方向会从 committed movement plan 的等价 token 补齐：桥链 section 只接受完整 axis 精确相同且方向唯一的
  micro token；含冒号的 component 不参与字符串分段猜测。证据冲突或 axis 不一致时仍保持 `UNKNOWN` 并按 fail-closed 处理。
- section 索引只给轴线成员边生成 token；道岔分叉处 off-axis 支线不得挂在主线 section 下，保证任一 `sectionInfoForEdge(edge)` 返回的 edge 两端都出现在该 section 的有序轴线节点里。
- 同向 section 内的 `CONFLICT:switcher` 只作为咽喉路径诊断与对向/未知方向保护，不再额外串行化跟驰列车；如果 follower 与 leader 在同一个 `CONFLICT:single:section:*` 上方向一致，switcher claim、switcher queue 和 advisory switcher risk 都不会单独把 follower 压成 STOP/CAUTION。真实 `MOVEMENT_REQUIRED` 的 `NODE` / `EDGE` 仍按 hard blocker 处理。
- 同向跟驰只共享方向性的 single-section token，不共享同一物理 `NODE` / `EDGE`。前车的 `PROTECTIVE_RETAIN` / `HOLD_ONLY` 仍表示该物理窗口尚未释放，会阻止后车取得重叠授权；当前车推进并释放旧窗口后，后车才可在安全间隔证明成立时继续进入。
- 同向前车的 Route/expanded path 只用于定位方向和候选出口。`MovementAuthorizationToken` 分开保存远端 `destinationNode` 与本轮真实 `authorityEndNode/authorizedEdgeCount`：允许后车前进一步之前，出口必须落在真实授权边界内，授权前缀的每一条 NODE/EDGE 都必须属于 token，已提交 destination 必须匹配远端目标，且 token 硬资源仍由同一逻辑列车实时持有。缺 token、边界不完整、destination 不匹配、inhibitor 生效或任一 owner 丢失均 fail-closed。
- 同向前车最终停在死端 Station/Depot 时，不再天然要求后车等待前车完全出清；只要前车路径与本车 single window 重合、方向一致、出口/边界可见且后车有安全 hold point，仍按移动闭塞式跟驰放行。边界单边段、无安全 hold point 或对向/未知占用仍保持 STOP。
- 已经持有同一 single claim 的列车继续前进时，仍必须检查同向外部 leader 是否正停在终端/停站/折返陷阱中；若 leader 不能证明会真正排空本区间，`ALLOW_ALREADY_INSIDE_CONTINUE` 会被收紧为 local-only hold，并输出 `SMART_ALREADY_INSIDE_REGION_BLOCKED_BY_SAME_DIRECTION_LEADER`。该守卫只允许对“可证明在本车前方”的 leader 生效：优先比较同 route index，跨 route 时用本轮展开路径的共同下游锚点剩余图距离定序，只有两者都无法证明时才使用稳定 train key 指定一侧让行；若发现候选 leader 也正在等本车，则跳过守卫，避免同向列车互相把对方焊成 STOP。
- 自持 single continuation 被外部 owner 阻断时，拒绝结果会把外部 same-single claim 一并放入 blockers。这样 health monitor 的 live blocker cycle 可以看到真实 wait-for 边，而不是只看到 self claim 后退化为 snapshot missing / timeout destroy。
- 自持 stale-retain 候选会固化采样请求的完整 hard-authority scope；若当前判定已发现外部 NODE/EDGE/interlocking blocker，则清除旧候选。health 缩减复核仍复用这份 scope，最终 occupancy mutation 前再检查其中是否出现外车 claim，不能因只重建 single resource 而遗忘平交硬阻塞。
- 占用采用事件反射式：推进点会释放窗口外资源；普通列车卸载/移除事件会主动释放占用（**已知缺口**：卸载的车仍躺在 TrainCarts 离线存储里，占用却已释放，下一班可能在同一位置叠放；对策是让受管列车永远不被卸载——出库时强制 `keepChunksLoaded`，见 `spawn-scheduler.md`；出库后 60 秒内的卸载会留 `SMART_FTA_EARLY_UNLOAD`）；实体化回滚列车的 GroupUnload 只转入 TrainCarts offline 精确收容，不能提前释放 claims。信号 tick 仍会对“已不存在列车”的遗留占用做被动清理。
- TrainCarts 的 GroupCreate/GroupLink 会触发一次信号评估，用于覆盖 split/merge 后的状态重建（受管列车之间**跨属主**的联挂在 HIGH 优先级被否决，不进入该路径，见下文“联挂否决”）；但 `SpawnableGroup#spawn()` 会在 Depot 事务取得物理 group、写入正式 owner/route/index 与登记 provisional identity 之前同步触发 GroupCreate。因此 GroupCreate 当 tick 只同步收容持久 rollback tombstone、硬停继承 FTA 标签的模板编组，并把完整属性读取/信号评估推迟到下一 tick；不得把半初始化的新 Depot 车判成 late-load。列车改名依赖信号 tick 清理旧缓存。
- spawn/layover 发车成功后，运行时会按本次占用资源收集受影响列车（claim + queue），并请求下一 Bukkit tick 的完整重评估。新车自身的首次 expected-identity 硬停/水合刷新仍留在实体化提交器；其他列车不得在 acquire 或实体化调用栈内同步重入信号计算，避免绕过 Gate Queue 合并与产生嵌套授权。
- Depot 物理实体生成后不会立即完成 SpawnTicket。Spawner 在物理 group 创建后立即返回 `MaterializedSpawn`，调用方取得 identity 后才执行 tags/warm-up 等可失败初始化；owner tag 是第一项写入，确保其余初始化失败时残留实体仍可被启动恢复识别。调度器随后以同一 READY recovery epoch 登记 provisional physical identity，并保持硬停车；周期巡检取得完整实时 rail footprint、原子替换本车现场资源并 promotion 后，TicketAssigner 才提交票据与成功计数。等待超过 4 秒（小于 `SpawnControl` 的 5 秒租约 TTL）、物理 identity 丢失、刷新异常或 epoch 改变时，事务原子进入 `ROLLBACK_REQUIRED`，同时写入 runtime 物理 quarantine；硬停、销毁安排与账务重排完成后转入 `AWAITING_REMOVAL`，继续保留事务并重试销毁，直到 TrainCarts 精确发出 GroupRemove。`group.isValid()==false` 可能只是 GroupUnload，禁止把它合成为移除；卸载前的 quarantine 会通过持久化回滚标签转移到重载后的新物理身份。离线编组则只通过 TrainCarts `OfflineGroupManager.destroyGroupAsync` 的成功结果确认收容，启动恢复会从 `TrainPropertiesStore` 重新发现 tombstone，清理完成前保持 STOP_FIRST。外部 GroupCreate/周期信号入口在这两个阶段都只能保持硬停。收容或账务动作失败会保留记录；同 ticket 只允许一个活动实体化事务，额外 group 独立收容但不重复完成/重排票据；owner 先移除时，逻辑 claims 仍保留到同名额外 identity 全部精确移除。`destroy()` 已安排但精确 `GroupRemove` 尚未到达的窗口仍视为 live rollback identity，同名票据不得再次 spawn 或登记 provisional 身份。达到普通尝试上限或通用 queue age 的实体化失败会继续退避保留票据，不能把水合竞态记作班次完成。重载或停用前先把全部 pending identity 登记 quarantine，再逐一销毁；重载中止后现场恢复任务继续调用旧 assigner 推进收容。成功替换调度器时按 UUID 去重恢复 queue 与 layover pending，并原样迁移服务 `nextDueAt` 与全局 sequence。重试时间下限为 1 tick，避免回滚票据在同一 tick 再次实体化。持久化 `FTA_SPAWN_ORIGIN_PENDING` 仅用于生命周期恢复，不能单独充当 expected-spawn 授权。
- 常规 Depot 发车与 Layover fallback 在物理 group 出现前共用同一 `PreparedDepotSpawn` 预检：固定实际 depot、构造动态 authority 与 gate request、确认 smart-admission/preview、捕获 READY recovery epoch。预检失败必须在 `spawn()` 前撤销动态 authority、释放租约并保留各入口的重试原因；普通 due-ticket 会在预分配阶段记录 depot，超时回库 fallback 则在预检固化实际股道后写入同一 tick 的共享选择账本。待复用 fallback、普通 due-ticket 与其直接 fallback 共用该账本，避免同轮所有实际 Depot 发车连续压入同一短股道，同时避免普通票据在预检时重复计数。
- Depot 出车先把实际选择的 depot 固化为 MovementPlan 起点，并只沿选定路径持有到首个可证明清出点；该原子窗口保留路径内全部 switcher/单线冲突令牌。无向图上的支线 BFS 不属于列车 Movement Authority，分支回库或交叉进路必须通过双方共享的联锁令牌互斥，不能把整片邻域的物理边塞进出库请求。
- 正常回库销毁分两步。调度发出销毁指令时只结算一次班次并记录物理编组，仍保留占用。接下来的成员移除若属于同一已核实编组、同一恢复轮次且在 30 秒窗口内，跳过立即隔离，保留下一 tick 的残编检查。整组移除时确认没有新主人接管，才释放原车资源。超时只使销毁凭据失效，不释放占用。异组、真实拆编和跨轮次回调仍走原有保护。
- 全网重建恰逢进站时，核对 [AutoStation 对位会话](autostation.md#进站制动中断后的扣停)。`awaitingSettle=false` 表示不能靠后续停妥事件恢复，需核查实际车体和进度。
- 异常清理：`RuntimeSignalMonitor` 会检测所有 TrainCarts 编组的 `TrainStatus.Derailed` 并做安全销毁；`MemberRemoveEvent`（split/脱挂）默认只在源/目标编组携带 FTA runtime tag 时触发异常回收，但若事件编组本身已带 `Derailed` 状态，普通 TrainCarts 列车也会按安全兜底销毁。FTA member-remove 在事件当下先按物理实例硬停车、撤销旧 token 并安装临时 quarantine，原 claim 保持不释放；下一 tick 才分类异常，正常整组移除则由精确 GroupRemove/Unload 解除隔离并清理。
- stale/no-progress 清理只针对“无 progress entry 但仍携带 FTA route/operator 标签”的脱管列车；已有 progress entry 的列车即使 STOP 等待也不会进入该清理计数。
- 异常清理对同一列车启用短窗去重（默认 2 秒）：同一波 `member-remove` 事件风暴只执行一次清理，避免重复日志与重复 destroy。
- 异常销毁会优先按 trainName 获取当前 holder，再兜底销毁事件 group 与 properties holder，并扫描当前在线 group 中携带同一 `FTA_TRAIN_NAME` 或 split 临时别名的残余编组，避免脱轨/逐节删除后只清掉半列车。
- 每次异常清理都会输出 warning 级诊断日志，包含原因、逻辑列车名/raw TrainCarts 名、head/tail 位置、车厢数量，以及可用的 route/progress 信息；split 日志还会附带被拆出车厢的位置与源/目标编组名，便于排查 unexpected split。
- 单线走廊冲突会进入 Gate Queue，信号 tick 会尊重排队顺序与方向锁。
- 中间图节点（未写入 route 的 waypoint/switcher）触发会更新 `lastPassedGraphNode`，信号/占用评估会尽量贴合列车真实位置。
- “当前节点”取 `lastPassedGraphNode` 的条件（`resolveEffectiveCurrentNodeForSignal`，信号、停车保留占用、启动/重载重建、前车预测共用）：它在当前 route 节点到下一 route 节点的最短路上；或不在最短路上（并行进路、改轨后图里残留已拆除的道岔），但经它能无折返地接上前后两段（`passesThroughWithoutReversal`，两段最短路拼起来不重复经过节点）。都不满足才退回 route 节点。退回的代价是身后保护从 route 节点起算：列车已驶出很远时会把身后整段一直占着，停进那个站台的后车与前车互卡（交路在站台之后直接写车库、中间咽喉没写进交路时最明显）。
- 运行中当前位置保护只截取当前图节点与下一段实际图边作为资源窗口，但方向、完整 expanded path 与 switcher path signature 继承同一周期的 canonical `MovementPlanSnapshot`。缺少规范计划的兼容路径仍可沿最短路定位物理资源，但 single 方向保持未知，避免短路径反向解释出库授权。
- 当前位置保护与停车保持对当前边上的物理联锁区（`interlocking:*`）按 `PositionZoneEvidence` 取舍：列车停稳且整列足迹完整时只保持车体实际压到的联锁区，行进中或足迹读不到时按当前边整体保持。依据与背景见 `smart-dispatcher.md`「安全状态分层」。
- 成功授权后的 rear guard 与 STOP hold 使用相同的 canonical 计划派生保护资源；计划中的 single 方向缺失或为 `UNKNOWN` 时不按局部路径猜测。若该保护资源已经滑出当前前向计划，占用层只允许非硬请求继承同车既有 claim 中由上一份硬授权提交的已知方向，避免同向列车在平交道口边界被误判为 `UNKNOWN` 对向屏障。没有这两类证据时继续保持 fail-closed。
- Occupancy acquire/release 事件只表达“现场事实已变化”，不能携带或创造 signal / Movement Authority。事件桥只把受影响逻辑列车交给 `RuntimeSignalReevaluationScheduler`；同一 tick 内的大小写变体与 TrainCarts split 临时别名会合并，并在下一 Bukkit tick 进入完整 `handleSignalTick`，不等待默认 50 ticks 的周期巡检。
- 容量等待撤队前，`DynamicCapacityWaitRegistry` 登记实际受阻 DYNAMIC 目标的候选 NODE；已 materialize 时只登记该目标。提前选台的受阻目标索引由分配器通过 `DynamicResolution` 返回，与当前进度索引分开保存，覆盖中间还有 PASS 的场景。同步事件查询仅合并直接队首与该索引中的等待者，不扫描 RouteProgressRegistry 或轨道图、不寻路、不授予 winner。选台成功、推进、交路切换与列车移除会清理通知，改名在 owner 移交提交后迁移接收者。
- 下一 tick 重评估与周期巡检共用同一个 canonical Movement Plan、lookahead/min-clear/rear-guard/switcher-zone、`DispatchPriorityResolver`、Gate Queue、fresh acquire、token 激活和最终发布门。周期巡检仍是丢失事件与瞬时实体不可用的兜底，不再承担正常 release wake-up 的主要延迟。
- Smart wait-for planner 只选择 winner 并请求这条完整重评估链路。planner 记录的 blocker resources 不能构造占用请求或 token；winner 只获得有界 Gate Queue priority intent，人工 `FTA_PRIORITY` 不被覆盖，整数上溢按饱和处理。最终 acquire 仍必须包含规范硬窗口并重新通过方向、现场 owner 与 publication gate。
- 调度器 drain 期间产生的新 occupancy 事件进入下一批，禁止同步递归；同一列车同批最多执行一次，单列车 `RuntimeException`/`LinkageError` 不会中断同批其他列车。插件关闭或重新进入 `STOP_FIRST` 时会关闭调度器并丢弃 pending wake-up。
- `STOP` 是唯一不要求 active Movement Authority 的可见信号；`CAUTION`、`PROCEED_WITH_CAUTION` 与 `PROCEED` 都具有正速度目标，必须由同一轮 active token、已提交 destination 与 fresh hard authority 证明。`DeadlockResolvedEvent` 也只能请求完整重评估，不能再伪造 `STOP -> PROCEED` 事件。
- 最终发布会重新查询占用账本，确认 token 中每个硬资源仍归同一逻辑列车；若此前已经向物理层发布 CAUTION/PROCEED，但 owner 在本 tick 丢失，发布器必须主动写回 STOP，不能只拒绝新的绿灯而保留旧显示。
- Movement token 分为 pending 与 active：acquire 成功后只创建 pending token；只有 destination commit 成功且 claimVersion 匹配时才激活 token 并解除 `movementInhibited`。commit 失败会回滚 token 与本轮前向 claim，并保持 STOP。
- 触发“冲突区放行锁”时，`canEnter.allowed=true` 会同时携带 `conflictRelease=true`；该释放只能跳过抽象 `CONFLICT` 资源，不允许跳过真实 `NODE/EDGE` 硬占用。Depot spawn、station departure、layover reuse 不使用 conflictRelease。
- `withRuntimeConflictClearingEvidence()` 对 single conflict 仍只能附加 `TOPOLOGY_EXIT_HINT` 诊断证据，不改变 `requestPurpose`。普通 routeIndex=0 发车即使持有 single claim，也仍按 `FORWARD_MOVEMENT` 发布。
- switcher 有且只有“实体已在道岔节点内”的清空例外：运行时先给 builder 请求写入当前 occupancy/progress version，再计算证据；`MovementPlanSnapshot.currentNode/effectiveFromNode` 必须精确等于 switcher，路径签名与首条有向边必须证明下一段正在离开该节点，本车必须已持有 switcher NODE，且出口路径不得存在任何外车 NODE/EDGE、物理 footprint 或其他 switcher claim。该证明不要求竞争车已经在同一快照中写入 switcher claim，避免竞争 claim 在 Movement Plan 形成后、最终信号发布前才出现时把实体占用者重新压成零距离 STOP。满足后请求升级为带已验证 release hint 的 `CONFLICT_CLEARING`；Gate Queue 只给该道岔内列车写入 release lock，入口外列车继续被其 NODE/EDGE 硬占用保持 STOP。
- 实体 switcher 的出清路径只把外车 `MOVEMENT_REQUIRED`、`PHYSICAL_FOOTPRINT` 等实体 claim 视为硬 blocker；`UNLOCK_RESERVATION` 只表达尚未获权列车的软预约，不能反向阻止已经位于冲突区内的列车清空。该放宽不适用于 NODE/EDGE 实体占用、敌对 switcher 进路或未知 single 方向。
- switcher 清空请求只有在占用判定实际返回 `conflictRelease=true` 时才成为 drain leader；发布门会用 `MovementPlanSnapshot.switcherPathSignatures` 校验 zone。即使 routeIndex=0，只要列车已经真实经过首段中间 switcher，也按清空处理而非普通首发；普通站台/车库出发仍因缺少实体 switcher NODE 证明而不能冒充 drain。
- `SignalPublicationGate` 不再接收调用方声称的“hard blocker 已清除”布尔值，而是直接消费同轮 `OccupancyDecision`；任何候选 `CAUTION/PROCEED_WITH_CAUTION/PROCEED` 都必须先满足 `decision.allowed=true`，缺失或拒绝的占用裁定一律发布 STOP。`DRAIN_THROUGH` 的分类和放行白名单共用同一个带 drain evidence 的输入类型；不得在白名单中无上下文重算成较宽松的 `CONFLICT_CLEARING`。因此 drain 还必须额外满足 leader、fresh/zone/exit 证明，才可将候选信号发布为可移动 aspect。
- drain leader 的完整 advisory lookahead 只忽略“本次已获 release，或在 hard decision 前已验证实体 occupant 的同 key switcher”抽象 claim/queue risk，覆盖竞争 claim 在 `canEnter` 之后才写入的竞态，避免它在 SignalLookahead 中以 0 距离再次把 Movement Authority 压成 STOP。NODE、EDGE、single 与其他 switcher 风险全部保留；无真实 blocker 的普通通过也不会伪造 `DRAIN_THROUGH` 或触发 `DRAIN_AUTHORITY_INCONSISTENT`。
- 实体 switcher 出清由 `VerifiedSwitcherDrainClaims` 统一生成并消费证明，不按站名、坐标、route code 或 route index 分支。任何站咽喉、车库咽喉、交叉渡线或平交道口，只要规范请求证明 `currentNode == effectiveFromNode == switcher`、本车真实持有该硬 NODE、首条有向边驶向 `effectiveTo`、该边的 `EdgeId` 精确等于 switcher 到出口的规范无向边、请求也把该出口 EDGE 列为 hard authority，且路径上没有外车硬 blocker，即可生成同一类 `VERIFIED_SWITCHER_OCCUPANT`；SPB routeIndex=8 与 PPK routeIndex=0 只是两种端到端回归拓扑。
- live blocker 快照会保留同一进度窗口的完整不可变 `OccupancyRequest`。Health 确认 switcher mutual cycle 后，`SMART_DRAIN_UNLOCK` 可用这份请求更新 occupancy version，并再次经过 `VerifiedSwitcherDrainClaims`、Smart mode 的 `OCCUPANCY_MUTATION` gate 与 `SimpleOccupancyManager.acquire` 锁内复判；成功时只为已经实体占有 switcher 的稳定 winner 取得出口 NODE/EDGE authority，另一列车的抽象 conflict claim 不被删除，随后由正常信号刷新签发可见 PROCEED。请求过期、进度变化、实体 NODE/出口 EDGE 缺失或存在其他外车硬 blocker 时不执行 mutation。
- Smart single/throat admission 必须复用完成版本标记与清空证据计算后的同一份授权请求。咽喉原子检查只忽略 `VerifiedSwitcherDrainClaims` 返回的精确抽象 switcher claim；出口 NODE/EDGE、其他 switcher、single conflict、未知或陈旧证据仍按原规则 fail-closed。这样既避免“占用层允许实体出清，但外层 single admission 又把同一抽象 claim 压回 STOP”的组合门控死锁，也防止一条合法 hint 携带放宽未进入本次计划的其他 switcher。
- 咽喉原子准入不能用 advisory expanded path 替代 hard window。入口至首个 Station/Depot/Interval 清出点的全部 EDGE/NODE/CONFLICT 必须在同一个请求中标记为 `MOVEMENT_REQUIRED`，否则即使快照当前空闲也输出 `throat-hard-authority-incomplete` 并保持入口 STOP。
- 交路在站咽喉/车库咽喉（五段牌子）折返时，完整路径进入联锁后一路只有咽喉与道岔、终点就是折返咽喉，找不到 Station/Depot/Interval 清出点。此时以路径终点的折返咽喉为出口，入口到折返点的全部资源一次 `MOVEMENT_REQUIRED` 持有；列车本来就停在这里原路折回，车身压着的道岔仍由自己的占用挡住。规则集中在 `TurnbackThroatExit`，请求构建的原子窗口、精确 `interlocking:*` 冲突出口窗口（终点为折返咽喉时不再要求泊位）与运行时咽喉原子准入（`throatExitPointIndex`）共用同一条。只认完整路径终点、只认 `STATION_THROAT`/`DEPOT_THROAT`（道岔节点不算），走到终点时仍没有有效清出点（含夹缝清出点因泊位不足作废）才适用；路径被 DYNAMIC 边界截短、截短处又是 PASS 途经点时，运行时与 Depot spawn 都改用 `OccupancyRequestBuilder#withoutPathEndThroatExit` 照旧 fail-closed（截短处本身是停靠点，如咽喉 TERMINATE 后接 DSTY 回库，照常以它为出口）。缺这条时折返车会在站台记 `联锁路径缺少可见清出点` → `SINGLE_CORRIDOR_FAIL_CLOSED movement-plan-unresolvable` 永久扣车。
- 道岔到折返咽喉之间若是一段 `single:*` 单线区，入区前瞻（`EntryLookaheadEvaluator`）同样把计划终点的折返咽喉当作区界，与终到 Station/Depot 一样放行开进去；条件是计划终点在本交路里确是停车点（`RuntimeDispatchService#planEndsAtRouteStop`，与 DYNAMIC 授权窗口的 `endsAtStop` 同一口径），途经咽喉照旧 fail-closed。缺这条时车已在区内也会记 `ALREADY_INSIDE_CONTINUE_MISSING_EXIT_PROOF`，在授权末端急停、碰不到折返牌子。同方向后车的前车排空预测不套用这条，后车仍按原规则等。
- 清出点要给整列车留出泊位：清出点之后、累计不到出口泊位距离（车长 + 停车净空，信号 tick 的硬授权按实时车长配置）就又碰上道岔/咽喉，这个清出点作废，原子窗口继续穿过下一组道岔——两组道岔之间的直线段容不下整列车时，停在段内的车必然压着其中一组，它们对这列车就是同一组联锁。道岔后面接长直线时仍取首个清出点；疏通（drain）走同一条路径，因此也不会把车推进这种夹缝。背景：2026-09-27 实服 OFL 车库口，回库 MT 穿过剪刀渡线后停在 `MLU:1:003`（离渡线 17 格、离车库岔口 11 格），车尾压着渡线、车头对着 1 道下行 DS，两车顶牛到关服。实服图上受影响的夹缝只有 `OFL:MLU:1:003`、`HHU:LWN:1:001`（从 `502:74:996` 一侧来时）与 `ZKW:HHU:2:002`（车长加净空超过 32–37 格时）。
- 路线以车库终止时，联锁区之后的库线只要容得下整列车（保守车长）就算清出，不再要求"车长 + 停车净空"。列车在车库停下或到达即销毁，停车净空防的"越过泊位撞上下一处冲突"并不存在。只认完整路径终点、且终点是车库节点；中途车站仍按完整泊位（停站车尾可能压着进站咽喉）；车长未知不启用。背景：2026-09-27 18:43 实服 OFL，车库岔口联锁区之后到 `D:OFL:1` 只有 45 格，按 74 格判"物理联锁缺少可见清出边"，回库 MT 过了 `MLU:2:002` 硬授权就构建失败——而早一个节点时联锁区还不在窗口里，原子进路已经一直授予到车库。
- 已授予、仍在车前方的移动授权不许被本拍释放拆开（`HeldForwardAuthority`）。信号周期与推进点都按本拍请求释放多余占用；硬授权构建失败时退回的前瞻请求没配泊位距离，推进点更是直接拿前瞻请求当保留集，比上一拍授予的窗口短。上面那次 OFL 就是这样：退回的前瞻请求只到 `MLU:1:003`，车库岔口之后全部释放，对向 DS 随即排上岔口队首，MT 占着渡线、DS 要过渡线，互等 18 分钟。现在释放时保留"当前有效令牌授予的资源 ∩ 本车仍以 `MOVEMENT_REQUIRED` 持有 ∩ 沿本拍行车计划从当前节点到令牌授权终点这一段"。以令牌终点为界，环线计划绕回车后也不会把身后的占用留住；令牌终点不在本拍计划上（改道、换站台）或列车受限时不保留。保护真正挡下一次释放时输出必留诊断 `SMART_FORWARD_AUTHORITY_RETAINED train=… source=SIGNAL_TICK|PROGRESS_TRIGGER hardAuthority=built|fallback retained=N resources=[…]`，按车去重，只在内容变化时输出。
- 授权回滚只撤销这一拍新拿到的部分（`AuthorityRollbackBaseline`）。acquire 之后的最终校验、发布门、destination 提交、窗口越界、
  不可达切换等任一步失败都要回滚本拍授权，以前回滚把请求里的硬授权全部放掉；请求是从车头起算的整段窗口，里面有前几拍就授予、列车正压着
  或正沿着刹车驶入的资源。2026-09-28 实服 SPB 合流岔 `-566:77:1179` 一夜断车 5 次都是这样：WSD 来车沿已持有授权刹车，本拍因上一次
  停车记下的阻挡仍被别车占着（`final-authorization:active-occupancy-stop-blocker-still-held`）而回滚，把它正压着的合流岔节点与道岔冲突资源
  放掉、当拍授给 JBS 来车，后车开上岔把前车尾车撞断，每次还触发一次全网 STOP_FIRST 重建。现在信号 tick、推进点与健康重发在 acquire 前
  记下本车全部 claim，回滚只释放快照之外的；之前已持有的原样留下，回滚随即照 `applyUnresolvableMovementPlanStop` 的先例调用停车保持
  （`retainStopOccupancy`）收缩到当前位置与列尾防护——回滚之后通常当拍硬停车，不走制动曲线，所以不留刹车段；例外是运行中因停车记下的阻挡
  仍被占而回滚、且沿本拍开始时已持有的授权刹得住，收缩时留下刹车段（见“被拒时沿已持有授权刹车”）。列车压着的道岔因此没有任何
  一拍空档，停着的车前方多余的授权也照旧放掉（以前是回滚整段放掉顺带完成这件事）。可恢复回滚（`SMART_DISPATCH_RECOVERABLE_HOLD`）只加快照、
  不收缩：它按队列位次释放，再收缩会打乱合流岔的排队顺序；运行中照样沿已持有授权刹车，只判、不收缩，刹车段本来就留着。它在返回前照样补回车身与列尾防护（与正常路径末尾取回的是本拍同一份
  列尾防护请求 `RearGuardRequest`，只 acquire、不释放、不碰排队）：信号 tick 开头只按“硬窗口 + 当前位置”保留 claim，硬窗口不含车头身后的
  区段，不补的话车身压着的 NODE/EDGE 要到本车下一次完整 tick 才重新归本车，其间后车可以对它们取得硬授权（`RecoverableHoldBodyRetainTest`）。
  保下了资源时输出必留诊断
  `SMART_AUTHORITY_ROLLBACK_KEPT_HELD train=… reason=<HardStopReason|RECOVERABLE_HOLD> kept=N resources=[…]`，按车去重。
- 车身释放下限（`LiveBodyReleaseFloor`）：信号 tick、推进点、发车门控与停车保持按本拍请求收缩本车 claim 之后，本拍放掉的资源里凡是车体现场方块仍压着的
  （车体所在区间，加上至少两条已覆盖区间共用的节点），在同一次同步调用里立即以 `PROTECTIVE_RETAIN` 取回。它不依赖逻辑窗口——交路进度、估算车长、
  每条分支是否记得补回——是列尾防护之外的独立一层。之所以“放掉再取回”而不是“不许放”：同车以保护性意图刷新会保留已有的 `MOVEMENT_REQUIRED`，
  车身区段只有经这一放一取才降为保护性占用，后车的停因分类、前瞻风险与 Phase 4 回收都依赖这一降级。只取回本拍刚放掉的，从不新拿本车原本没有持有的
  资源；车头前方、车尾后方那条区间的另一端节点不算，停在道岔前的车不会因此攥住道岔节点。逐边足迹索引不可用或车体定位不到时下限为空，行为与没有下限时
  相同（不全量保留，以免一处证据缺失冻住全线）；图层面的可用性看 `SMART_INTERLOCKING_COVERAGE` 的 `cellCoverageAvailable`。Phase 4 与终点待命收窄
  判“车体是否已离开”用的是同一份覆盖（区间连同两端节点，只会更严）。
- 停着的车何时重评估（`RuntimeSignalMonitor#heldRecheckDue`）：占用变了，或兜底节拍 5 秒到期。“占用变了”看的是占用账本的**净变化版本**
  （`SimpleOccupancyManager#netChangeVersion`），不是原始版本：信号 tick 每拍先按硬窗口收缩、末尾再取回列尾防护（停车时以停车保持取回），这一放一取
  每拍都推进原始版本，于是只要有一辆车在跑——包括停着的车自己的每一拍——所有停着的车每个周期都要完整重算一次，兜底节拍形同虚设。每次信号 tick 与发车门控
  轮询（停站结束后每秒一次，被挡时同样按请求收缩再取回）各包在一个净变化窗口里，窗口结束时按语义指纹（占用的主人、角色、方向、交路；排队的方向、首次入队时间、优先级、次序与入队序号；道岔签名；冲突区放行锁）比对开窗时的
  状态，不同才前进一次；占用刷新时间与排队心跳不计。窗口外的任何改动照常计数。占用、事件与原始版本一律不变，终局校验的快照新鲜度仍看原始版本。
  排在冲突队列里的停车车例外，仍按原始版本：放行资格随首次入队时间与优先级变化，不随账本变化，要每拍重算。推进触发不包窗口：车头过节点时窗口必然前移，本来就是变化。
  这一放一取不能直接改成“保留”：周期 tick 开头那次收缩同时让停下的车只按停车保持占位，而停车保持的列尾范围可能比行驶时的列尾防护窄
  （多车骨架里保留后，停在会让站的车会一直攥着身后单线区间，后车被挡在起点）。
- Smart recovery 的 drain/forward unlock 仍默认尊重对向或未知方向 single barrier；只有当当前占用快照证明本车已持有 contested
  section、方向已知、下一跳朝出口前进、出口 edge/node 没有外部 claim，且 hard blocker 只对应同一 section 时，才允许进入最终 signal
  refresh 复判。该分支只输出 `SMART_*_UNLOCK_DRAIN_OUT_ALLOWED` 并触发既有复判，不创建 DRAIN_THROUGH authority、不 force-green、不改
  destination/token。
- `drain-authority-without-leader` / `DRAIN_AUTHORITY_INCONSISTENT` 只对真实 `DRAIN_THROUGH` candidate 生效；对 `FORWARD_MOVEMENT` 或普通 `CONFLICT_CLEARING` 来说只能作为 trace 诊断，不得清 destination、invalid token 或升级为 `authorization_failure` hard STOP。
- 单线走廊的冲突区放行候选仅在请求列车与 blocker 的方向都能判定且互为对向时成立；方向为 `UNKNOWN` 或队列中缺少方向信息时保持 STOP，避免把同向前后车误判为会车死锁。
- 已有 single conflict claim 的方向不会被后续当前位置 retain/hold 覆盖，无论后续请求是无方向还是给出了相反方向；已有 `MOVEMENT_REQUIRED` 角色也不会被保护请求降级。普通请求沿用原 claim 方向，终点折返则由原子 Authority Handoff 一次性替换为反向硬授权。同一条交路原路折返（进来的最后一条区间就是出去的第一条）也走这条路：车停在折返点、申请反向被自己的方向拒绝时做一次交接：停站的车在发车门控里做，不停站的在信号 tick 里做；外车挡着就留在原地，停因是挡路的真实原因。
- 自持 single claim 的 zone 不在本次 `MovementPlanSnapshot` 穿越路径上、且请求对该 zone 不要求 hard authority 时，该 claim 仅视为车尾/区域保护，不否决本车继续移动（trace `SMART_SELF_OWNED_CONTINUATION_ALLOWED reason=tail-protection-zone-not-on-plan`）。claim 与方向原样保留，外部对向/未知方向列车仍由 single-region barrier 拦截；对该 zone 仍要求 hard authority 的请求保持 fail-closed。这样折返后真正的 `self-owned-single-opposite-direction` 拒绝不会被车尾保护 zone 的 `direction-unknown` 拒绝掩盖，健康监控的 `clearSelfOwnedSingleDirectionMismatch` 才能识别并清理同 zone 反向残留；该恢复入口的方向解析与占用层一致（`corridorDirections` 缺失时回退 movement plan 的 `singleConflictDirections`）。
- 发车门控和周期信号 tick 在正式 `canEnter()` 前会清理后方列车留在当前授权资源上的前瞻 queue entry。相同 Route 使用 progress index 与当前段节点顺序；不同 Route 还必须在双方完整 effective canonical path 中唯一证明“后车节点 → 前车节点”，并对当前 soft resource 给出相同的有向证据：EDGE 必须是同一有向边、NODE 必须具有相同前驱/后继、single conflict 必须方向一致、switcher conflict 必须具有 exact `SAME_MOVEMENT` signature。缺 route UUID、动态 materialization、路径、资源级证据或唯一顺序时继续作为真实冲突阻塞。
- 该清理只涉及 `LOOKAHEAD_PREVIEW` 与纯 queue entry；`MOVEMENT_REQUIRED`、`PHYSICAL_FOOTPRINT`、对向、交叉、分歧/汇入签名、terminal throat mutex 与未知方向均保持原有 fail-closed 语义。
- 单线 `CONFLICT:single` 队列只在存在对向/未知方向竞争时串行化；队列中全是同向列车时，跟驰距离交给 NODE/EDGE 硬占用控制，不再由 conflict 队列额外互斥。
- 前向风险的同向跟驰判定会优先使用占用层的 section/queue 证明；当两车前后错开导致 claim 不在同一 section 实例时，运行时会用 `RouteProgressRegistry` 或资源级 canonical path 证明 blocker 位于前方，再交给占用层作为 `knownDirectedPathLeader` 证据。该证据可以补足 single-section 实例错位，但不能替代 switcher 的 exact movement signature；`CONFLICT:switcher` 只有双方都被分类为 `SAME_MOVEMENT` 才能按同向跟驰忽略，`MERGE / DIVERGE / HEAD_ON / CROSSING / UNKNOWN` 均继续交给道岔互斥与 Gate Queue。该证据不放宽物理 `NODE`/`EDGE` blocker；终端站台/Depot 相邻 switcher 仍由咽喉 mutex fail-closed。若任一进度缺失、不同 Route 的资源走向不能确认、blocker 不在前、route 定义无法确认或存在重复 waypoint 折返边界，则保持原有 STOP/CAUTION 行为。
- `SignalConstraintEnvelope` 是信号/速度约束的统一数据模型：同向前车、authority end、single conflict entry、station/depot approach、edge speed limit 等都归并为 constraint points；`SignalAspect` 只作为显示层，实际控车以 envelope 的目标速度与 STOP 模式为准。当前实现保留既有 `SignalLookahead` / movement authority 计算路径，并为后续 cache planner 提供稳定结构。
- 可用 `/fta occupancy stats` 观察自愈与出车重试统计，`/fta occupancy heal` 可手动触发清理。

## tags 与恢复
推进点依赖 TrainProperties tags：
- `FTA_ROUTE_ID`：线路 UUID（由 `/fta depot spawn` 写入）
- `FTA_OPERATOR_CODE`：运营商 code（出车时写入交路本身的运营商；直通运转 `CHANGE` 到站时改写为对乘客显示的运营商）
- `FTA_LINE_CODE`：线路 code（同上；`CHANGE` 后为对乘客显示的线路）

`CHANGE` 只是通知，管理归属不变：换线后 `FTA_OPERATOR_CODE`/`FTA_LINE_CODE` 表示的是对乘客显示的线路，
交路识别、回收、优先级等管理逻辑必须以 `FTA_ROUTE_ID` 的交路为准，不能拿这两个标签判断归属（HUD 与公开 API 的显示口径见 `RouteLineChanges`）。
- `FTA_ROUTE_CODE`：班次 code（由 `/fta depot spawn` 写入）
- `FTA_ROUTE_INDEX`：已抵达节点索引（运行时写回）
- `FTA_ROUTE_UPDATED_AT`：可选，调度更新时间（毫秒）
- `FTA_TRAIN_NAME`：上次记录的列车名（用于改名迁移）
- `FTA_DEPOT_ID`：本次新车实际生成的 Depot 股道；仅在 CRET 的 spawn-origin bootstrap 尚未结束时用于恢复首段真实图锚点，不是折返后的持久当前位置
- `FTA_SPAWN_ORIGIN_PENDING`：新车生成时写入 `true`。列车仍在 Depot→首个图节点之间时，即使 launch 已被接受也保持 pending，保证此时重启仍能恢复 DYNAMIC Depot；首次观测到非该 Depot 的真实图节点、推进到后续 index 或进入折返 ticket 后持久写为 `false`

未写入 `FTA_ROUTE_INDEX` 时视为“未激活”，信号 tick 不会构建占用；首次触发推进点后才会写入并进入占用/控车流程。
`TERMINATE` 表示结束载客：若线路在 TERM 后仍有节点（例如回库段/DSTY），继续按线路推进；仅当 TERM 位于线路尾节点时，才进入 Layover 等待调度分配新 ticket/线路。

`RouteProgressRegistry` 对列车名采用不区分大小写的键；即使 TrainCarts 发生大小写改名，也能命中同一进度记录，避免出现“信号/占用看似丢失后被误清理”的问题。

DYNAMIC/同站异台的 effective node 覆盖会同时绑定创建它的 routeId、该索引的声明节点与 RouteStop 定义证据。`/fta reload` 只保留定义未变化的合法 materialization；即使 routeId 相同，只要 waypoint 或 DYNAMIC/CRET 规则已经更新，旧覆盖也会立即丢弃。route handoff 会清空上一交路覆盖；真实节点观测回到 route 声明节点时会写入 declared marker，已结束的旧 `FTA_DEPOT_ID` 不会在下一 tick 重新复活。

线路定义查找顺序：
1) `FTA_ROUTE_ID`
2) `FTA_OPERATOR_CODE/FTA_LINE_CODE/FTA_ROUTE_CODE`：只在没有 UUID、或 UUID 不在缓存中（交路删后重建）时使用。
   不能先按它找：直通运转换线后三元组是（新运营商, 新线路, 原交路代码），新线路恰有同码交路时会解析成别的交路。

## 手动调试（debug set route）
在不重生列车的情况下，可用命令手动写入 route tags 并同步下一跳 destination：

```
/fta train debug set route <company> <operator> <line> <route> [index|nodeId]
/fta train debug set route <company> <operator> <line> <route> train <train|@train[...]> [index|nodeId]
```

说明：
- `index` 为“已抵达节点索引”（对应 `FTA_ROUTE_INDEX`）。
 - 若提供的是 `nodeId`（非数字），会在该 route 的 `waypoints` 中查找其索引并写入；`nodeId` 必须使用双引号包裹（例如 `"OP:S:PTK:1"`）。
- 若需要显式指定目标列车，可在 route 参数后追加 `train <train|@train[...]>`（注意该关键字必须在可选 `index|nodeId` 之前出现）。
- 命令会通过存储解析 company/operator/line/route 层级，并同步写入 `FTA_ROUTE_ID`（route UUID）与 code 三元组。
- 命令会清理运行时缓存/占用并尝试 `refreshSignal`（若能找到在线列车实例），便于立刻观察控车与闭塞行为。

## 待命与回收 (Layover & Reclaim)
- 列车抵达 `TERM` 站点且线路生命周期为 `REUSE_AT_TERM` 时，只有“当前索引已到线路尾节点”才会进入待命（Layover）状态并注册到 `LayoverRegistry`。
- 若 `TERM` 后仍有定义节点（回库/折返段），运行时会继续推进，不会在 TERM 站台永久拦停。
- Layover 注册时会触发一次即时复用尝试（不必等待下一轮 spawn tick）。
- 待命期间每拍的停车保持：列车停稳、整列车身区间覆盖完整（`livePhysicalEdgeCoverage`）时，只保持车身实际压着的区间、它们的两端节点与由此带出的
  冲突资源（`LayoverBodyRetain`），不再按尾部保护从站台节点往回盖一个车长再加 N 条边——列车以站牌为中心停车，车头越过站台节点约半个车长，
  从节点量会多盖半个车长，双站台终点的共用入口道岔正好落在里面，另一个站台就进不去（2026-09-27 实服 PPK：停 PPK:1 按表等约 5 分钟折返，
  分到 PPK:2 的后车在 RVS:1 一直等到它开走）。待命车只会原地等票或折返，身后的轨道对它没有用；车身区间的端点仍在保持范围内，同线开往同一站台的
  后车照样进不来。没停稳、覆盖不完整时保持原有的尾部保护；已有折返交接（dispatch attempt）时整条进路原样保持，不走这条收窄。
- 这条收窄要靠待命 tick 跑起来。巡检对静止的车只在“由动转停”那一拍跑一次完整 tick，之后只复查有停因的车；AutoStation 要稳定几拍才停妥、挂发车门控，门控常常晚于那一拍，车身上就没有停因，终到停站结束由出站门控登记成待命车后再也没人给它跑 tick，尾部保护一直留着。所以 AutoStation 挂上门控后下一拍补一次 `refreshSignal`，待命登记时车身上没有停因的补记与待命 tick 同样的 `LAYOVER_HOLD` 停因（已有停因的不动，由下一拍待命 tick 改写），见 `LayoverRegistrationRecheckTest`。
- 折返交接只被排队位挡住时（`LaunchAuthorizationService#authorizeHandoff` 的阻挡全是 `QUEUE_POSITION`），先按割排队边的同一套证据（`applySmartQueuePositionYield`：本车只被排队位挡、排队的车正被本车持有的资源挡着，两份阻挡快照都新鲜）割掉那辆车挡着本车的全部排队位（成环证明的是排队的车，不是某一条边；只割一条时本车还被它其余的排队位挡着，当场重试照样失败，它下一拍又排回来），割成了当场再交接一次。另一典型形态：站台上的车下一站是尽头折返咽喉，它在咽喉前的道岔与单线桥上都排了队，而折返咽喉上的待命车出站正要过这些地方。这一形态在仲裁时就避开：`SimpleOccupancyManager` 记下每列车最近一次 `canEnter` 被哪些车的前进授权（`MOVEMENT_REQUIRED`）挡着（被保护性持有挡着不算，持有者越过队头仍要出清证明）；某车申请时挡住它的排队位若属于正在等它让出占用的车，当场把那条排队位撤出队列（`yieldQueueEntryWaitingOnRequester`），等它的车下一拍重新排到后面。排队位不是占用，撤掉不会共占；被挡记录在下一次 `canEnter` 时刷新、车释放时清除，旧记录最多影响排队先后。见 `QueueWaitingOnClaimOwnerTest`。健康层不巡检待命车，这一步只能在交接里做；不当场重试，排队的车下一拍就重新排回来。典型形态：尽头式终点待命车身后的咽喉还占着，去另一个站台的后车先在出站渡线上排了队、又被这段占用挡在站外。见 `LayoverTurnbackQueueYieldTest`。
- 即时复用只有在 `readyAt` 已到、TrainCarts 句柄确认列车停稳、Waypoint 居中状态已结束且 `DwellRegistry` 不再有真实停站窗口时才进入折返授权；否则保留 Layover 候选，等待后续 spawn tick 重试。Waypoint TERM 的候选在对位停妥后才登记，与 dwell 同时开始，仍以真实停车状态为准，不只相信预估的 `readyAt`。
- 下一条交路的 DYNAMIC 站台没有空闲容量时，Layover 不领取 ticket、不执行 authority handoff，也不申请前向进路；候选保持可重试，待站台容量释放后再派发。
- 同一 `ticketId` 在 `LayoverRegistry` 内最多只有一个 dispatch attempt owner。handoff 前被拒绝会释放 attempt，分配器仍可尝试下一辆 READY 候选；一旦 handoff 留下 attempt，当前 tick 与后续 tick 都只重试该 owner，不能把同一票据同时交给第二辆折返车。pending 的超时、fallback 与人工清理也不能删除 active attempt 对应票据。
- Layover 出站不再执行“旧方向普通 acquire 后按旧名字全量 release”。运行时通过原子 Authority Handoff 检查外部 blocker、一次性换向，并把尚未证实清界的旧进站 footprint 以内部 `PHYSICAL_FOOTPRINT` 硬角色留作车尾保护；TrainCarts 改名时同时迁移占用 owner、DYNAMIC effective node 与带稳定 ticket attempt 的 Layover 重试候选。
- handoff 前的完整旧 footprint 由 transient guard 并入通用占用 shrink 与授权回滚的保护集，不使用 TTL；这同时覆盖“旧窗口独有、已转为 `PHYSICAL_FOOTPRINT`”和“与新窗口重叠、已成为反向 `MOVEMENT_REQUIRED`”的资源。释放阈值为“TrainCarts 编组几何得到的保守列车长度 + 从折返节点起至少 `max(1, rear-guard-edges)` 条边的实际方块距离”；只有列车真实图节点事件沿登记的折返后路径逐段连续推进并达到阈值，才解除 sidecar 保护并立即释放仍为 `PHYSICAL_FOOTPRINT` 的旧 claim，重叠 movement claim 随后由正常窗口收缩。重复节点不改变证据，倒退会回退净清界距离；跳点、路径外观测、周期 signal tick、静止重试和 TPS 波动都不能推进证据，列车长度或连续前向路径不足时 fail-retain。
- 同一列车连续折返时，每次 handoff 登记独立 traversal epoch，并封存此前尚未完成的 epoch；后续节点只推进最新方向，避免另一支路重新汇入同名节点后误用旧路径累计里程。完成后仅释放未被其他 epoch 引用的资源，跨路径共享的道口/咽喉仍保持硬保护。新 epoch 的快照不会再次收纳已由旧 guard 负责的 `PHYSICAL_FOOTPRINT`，避免后一次证据缺失反向污染旧资源。
- 周期巡检在 TrainCarts 改名迁移期间同时把当前实体名与 `FTA_TRAIN_NAME` 旧 owner 视为存活；若 owner 原子迁移失败，旧 claim、Layover 候选和 footprint guard 会保持硬停车，不会在同一 tick 被 orphan cleanup 当成幽灵状态释放。
- Waypoint 居中或 `DwellRegistry` 停站窗口仍由旧 owner 持有时，通用 TrainCarts 手动改名会延后运行时 owner 迁移；信号 tick 继续使用旧 owner 保持 STOP，待异步停站状态清理后再完成迁移，避免新名字绕过 dwell 提前出站。
- 只有最终授权、destination、token 已提交，而且 TrainCarts 确认 launch action 已接受、已有待执行 action 或列车已经移动后，才注销候选并联动刷新其它列车。拒绝时撤销 token/destination、设置 movement inhibitor 并硬停，但保留新方向 hard authority 与旧 footprint，供下一轮从同一事实状态重试。
- `ReclaimManager` 定期检查待命列车：
  - 若闲置超时或服务器车辆超限，会为其分配 `RETURN` 票据。
  - `RETURN` 票据优先级较低（-10），礼让正常客运列车。
- 详见 `docs/dev/reclaim-policy.md`。

## 发车票据公平性
- `StorageSpawnManager` 生成 due ticket 时按 SpawnService 轮转，而不是每 tick 从排序后的第一条 service 一直补 backlog。
- 这样在服务器长时间停顿、多个线路/交路组同时 overdue、且 `spawn.max-generate-per-tick` 较小时，前面的线路/组不会长期独占生成预算。
- Layover fallback 的 depot 补发共享本 tick 已选 depot 计数，避免 pending 刷新路径绕过常规 due ticket coordination 后连续压到同一短 depot。
- 不同 depot 的实际出车仍由 `SimpleTicketAssigner` 与 depot 门控决定；若某个 depot 持续出车少，先检查该 depot 是否被占用、是否存在 retry/backoff、以及 route 是否写死了 `CRET <depot>` 而不是使用线路 depot 池。

## 发车门控阻塞策略
- 出站门控在 `shouldYield/blocked` 时会把占用收缩为“停站保护窗口”（当前节点 + rear guard），同时保留前向冲突队列位次，避免列车在红灯等待期间被后车反超队头。
- 出站门控不会只信任 `canEnter()` 的候选结果：候选通过后仍要执行 `acquire()`，并对 acquire 返回值再次走 `evaluateProceedDecision()`；只有 acquire 也允许时才写入 destination/launch，冲突区释放则由占用层只写入未阻塞资源。
- 阻塞日志会输出 blocker 摘要（资源类型/键/持有列车），便于现场定位卡点。

## 控车重算与故障恢复
运行时控车每隔 `runtime.dispatch-tick-interval-ticks` 重新评估占用与信号，并重新下发速度控制。

周期信号重评估只负责当前授权的 idempotent 控制，不做“低速即重发”。旧的 `runtime.failover-stall-speed-bps` 与 `runtime.failover-stall-ticks` 仅为配置兼容保留，不再触发运行时动作；静止故障由健康监控的 `health.stall-threshold-seconds`、`health.recovery-cooldown-seconds` 和分级恢复链处理。不可达判定仍由 `runtime.failover-unreachable-stop` 执行强制停车。

移动授权（Movement Authority）：
- 启用 `runtime.movement-authority-enabled` 后，运行时会用“当前制动距离 + 安全余量”与前方可用距离做实时比对。
- 当授权不足时会把信号降级为更保守等级，并下压目标速度，防止冒进进入未清空区段。
- `PROCEED` 且前方无硬约束（无 blocker/caution）时，不再使用“到下一节点距离”触发授权降级。只有物理 `authorityEndReason` 才能参与可见信号降级；`ARTIFICIAL_WINDOW_LIMIT` 会尝试基于 canonical expanded path 延展授权窗口，不能直接变成黄灯/红灯。
- `/fta train debug` 会显示 `distanceToAuthorityEnd`、`authorityEndResource` 与 `authorizedEdgeCount`；SignalTrace 还会输出 `authorityEndReason`、`authorityWindowDerivedFromExpandedPath`、`authorityExtensionAttempted`、`authorityExtensionSucceeded` 与 `authorityEndIsPhysical`。
- 高频诊断 trace 会按“trace 类型 + 列车 + 去除 tick/requestId/version 后的稳定内容”去重；物理信号已经处于目标 aspect 且 `publishSuppressed=true` 的 no-op SignalTrace 不再输出。若需要确认长期卡住状态，优先看首次 blocker/authority trace 与后续内容变化行，而不是按 per-tick 行数判断。
- Entry lookahead 进入 single zone 且当前窗口看不到出口时，会先在 canonical expanded path 中扩展到 single exit；只有扩展后仍不可见出口，才允许产生 `ENTRY_LOOKAHEAD_BLOCKED`。相关 trace 字段包括 `lookaheadUsesExpandedPath`、`lookaheadWindowNodeCount`、`entryZoneId`、`entryZoneStartIndex`、`exitIndexBeforeExtension`、`extensionAttempted`、`exitIndexAfterExtension`、`exitFeasible` 与 `failureReason`。
- 授权失败或最终 STOP 时，诊断会记录 `destinationPresentWhileBlocked`、`retainedDestination` 与 `blockedReason`。运行时不会主动清空
  TrainCarts destination，避免目的地突然缺失带来不可预期的底层行为。
- 安全余量参数：
  - `runtime.movement-authority-stop-margin-blocks`
  - `runtime.movement-authority-caution-margin-blocks`

速度曲线：
- 若启用 `runtime.speed-curve-enabled`，将根据“剩余距离 + 制动能力”自动计算限速，提前减速而不是过点再减速。
- 当信号处于 PROCEED_WITH_CAUTION/CAUTION/STOP 时，会基于 lookahead 占用中的首个阻塞资源估算距离，提前下压速度；STOP 会额外用 TrainCarts railState 和图节点坐标估算剩余距离，避免固定节点距离导致红灯曲线长期保持非零。
- 当“下一站”为 STOP/TERM waypoint 时，信号 tick 的距离只看前方 blocker（不看下一节点距离/CAUTION 距离），避免提前刹停在牌子前。
- `runtime.speed-curve-type` 控制曲线形态（`physics/linear/quadratic/cubic`）。
- `runtime.speed-curve-factor` 用于调节阻塞/授权终点停车曲线的激进程度（>1 更激进，<1 更保守）；停车点、进站限速区与前方限速边的制动按自动运行曲线（车种减速度 × `train.ato-brake-fraction`）计算，不受它影响（与编表运行曲线同口径）。
- `runtime.speed-curve-early-brake-blocks` 用于提前开始减速的缓冲距离。
- `runtime.approach-depot-speed-bps` 用于进库前限速（只对车库本体；车站、区间停车点与车库咽喉不限速，`approach-speed-bps` 只在关闭速度曲线时用）。
- 进站限速区由 `StopApproach.zones` 划定，与编表/ETA 运行曲线（`RunCurveModel`）共用同一判据。
- 目标速度取速度天花板（`SpeedCeiling`，在 `resolveApproachControl` 里按到下一停车点的展开路径计算）：沿途各边限速、进站限速区与到站速度按自动运行的 S 形制动曲线（`SpeedCurve#ato`）往回推，与编表运行曲线同一个函数；天花板同时登记为逐 tick 斜坡的保持约束。SignalSystem 只提供信号、约束类型和距离。
- 移动授权终点正是下一处计划停车点、且进站控制已就绪（车站、区间停车点与车库咽喉：天花板算得出；车库本体：有进站限速与限速区）时，该终点不再按“刹到 0”参与移动授权、速度曲线与 Smart 前瞻，由进站控制按运行曲线接管（STOP 信号不变）。
- 到下一停车点整段展开路径上的各边限速都在天花板内，远处慢速边与编表一样提前制动，不受 `lookahead-edges` 窗口限制。
- 发车与调速用本插件的 `CurveLaunchAction`（S 形加速，每 tick 读当前限速），不用 TrainCarts 自带的 launch 曲线；详见 `docs/dev/train-config.md`。
- 最短路距离会通过缓存复用，并按 `runtime.distance-cache-refresh-seconds` 异步刷新，降低高密度咽喉区的重复计算开销。

重启后从数据库加载 RouteDefinition，再从 tags 恢复当前 index。
若运行时内存中缺少该列车的 RouteProgressEntry，将在首次信号 tick 基于 tags 自动初始化，避免“每 tick 反复发车动作”的异常。
插件启动与 `/fta reload` 都会同步关闭授权门并立即冻结全部受管列车，再延迟 1 tick 扫描 live group。只带 `FTA_TRAIN_NAME`、却没有 route identity 的编组视为实体化初始化未完成或 split 残余，先进入异常物理清理并保持 `STOP_FIRST`，不能作为普通列车静默跳过。每列车从 TrainCarts `TrackedRail` 链取得车头到列尾的实际 RailPath 足迹，栅格化后与停止态逻辑窗口合并，再由占用层一次性原子替换完整现场快照；相同资源上的多个现场车体会全部保留。Route/Graph/index/成员覆盖/实时轨迹/请求证据或提交失败时保持 STOP 并每 20 tick 重试。物理快照成功提交后仍保持 `HYDRATING`，先启动健康、周期/事件信号、自动发车与折返回收组件，再统一切换 `READY` 并逐车重新授权；组件启动失败或 READY 后首次刷新失败都会重新关闭全局门，不会产生 launch 窗口。恢复后新加载或重连的受管列车必须先做保留其他 owner/queue 的单列原子水合；水合 marker 同时校验 canonical owner 与 TrainCarts 编组对象身份，同名的第二个 live group 会直接触发全局 `STOP_FIRST`，不能以 SELF owner 覆盖前一组 footprint。GroupRemove/Unload 也校验该身份，旧 split group 的迟到移除事件不能按名字删除存活组 claim。证据不足同样会关闭全局授权门并触发完整恢复。启动现场保护以及正常运行中的 EDGE/联锁 claim，都只有在本轮实时 `TrackedRail` 证明列尾已经离开资源后才能缩减；任一现场 cell 无法映射时保留本车全部既有 claim，不能仅随 route index 推进清除。

TrainCarts 的 `GroupLinkEvent` 发生在成员搬移与旧组删除之前，事件内两个 group 不是稳定的联挂后快照。运行时因此在事件当下只做全局 `STOP_FIRST`、逐物理实例硬停、撤销旧 Movement Authority 并保留 claims；下一 tick 再从最终 RailTracker 状态执行同一套原子现场重建。周期巡检和事件重评估若遭遇 `RuntimeException` 或 TrainCarts ABI `LinkageError`，也会进入该 fail-closed 恢复边界，并跳过本轮 orphan cleanup，避免异常后错误释放现场资源。

联挂否决：TrainCarts 默认把相撞的两列车联挂成一个编组（列车碰撞模式默认 LINK），并把一方属性整个覆盖到另一方、对调列车名。受管列车之间由信号互斥，不存在需要联挂的场景，因此 `RuntimeDispatchListener#onGroupLinkVeto`（HIGH，先于上面的 MONITOR 恢复处理器，后者 `ignoreCancelled`）对**两侧都带 FTA 标签且逻辑属主不同**的联挂取消事件。判据：`FTA_TRAIN_NAME` 标签与 TrainCarts 名两个维度各自归一化（`~a` 拆分别名视为同名）后都相等才算同一列车——这里刻意不用 `resolveTrackedTrainName`，它在两者不一致时改以 TC 名为准，会把 tag=DS、名=MT~k 的车判成与 MT 同属主而放行。认不出属主同样否决；任一侧不是受管列车（玩家的车厢）保持 TrainCarts 原行为；判定本身抛异常时不取消。**否决的效果是穿模，不是停车**：取消后 TrainCarts 对朝向对方运动的车厢既不停车也不推挤。被否决的联挂不会“完成”，叠着的编组每个物理 tick 都会再撞一次，因此 `SMART_GROUP_LINK_VETOED` 按列车对限流（30 秒起，持续叠放每次放大 4 倍，封顶 1 小时），走 WARN 而不依赖 debug 开关。

## 健康监控（高频服务）
- 健康检查支持分级修复与冷却控制：
  - `STALL`：`refreshSignal -> forceRelaunch`
  - `PROGRESS_STUCK`：非 STOP 时 `refreshSignal -> reissueDestination -> forceRelaunch`
  - `STOP PROGRESS_STUCK`：自动模式只执行 `refreshSignal -> clearSelfOwnedSingleDirectionMismatch -> reapplyHardStop`，不再 `forceRelaunch`；清理入口仅处理同车 single 旧方向残留，不会重新写 destination 或绕过红灯强制动车。
  - STOP 互卡：自动模式只在双方 STOP、同一 `CONFLICT:single`、方向已知对向、速度低于阈值且不处于 dwell/departure gate/layover/manual hold 时创建 confirmed `DeadlockEpisode`；同一 episode 先 `refresh 双车`，再 `reapplyHardStop 双车`，超过阈值后提交 Smart Dispatcher destroy precheck。
  - 同线级联互卡会优先尝试释放下游链头，而不是让高分的中间 bottleneck 候选反复获得 unlock reservation。候选日志会带 `sameLineCascade=true`，用于确认本轮选择来自级联链头裁决。
  - 当同线级联链头被对向列车顶住时，Smart planner 可产生 `YIELD_TO_HEAD_ON` 候选；执行侧只释放让路车在相关资源上的 `UNLOCK_RESERVATION` / `LOOKAHEAD_PREVIEW` / `QUEUE_POSITION`，不会释放物理占用、不会写 destination、不会签发 movement authority。成功日志为 `SMART_HEAD_ON_YIELD_APPLIED`。
  - 若 Smart planner 或 recovery 只得到 `INSUFFICIENT_DIRECTION_EVIDENCE` / `NEED_DIRECTION_AUDIT` /
    `WOULD_CREATE_OPPOSITE_DIRECTION_CLAIM`，该证据会作为 destroy blocker 传入最终 precheck：普通快速 destroy 被拒绝，并触发一次有界
    direction re-audit（刷新双方信号，优先让 section token 方向补齐链路重新生效）。只有 re-audit 后、等待更长 last-resort
    阈值且仍能证明阻塞活跃交通时，才允许更高门槛的安全移除。
  - 互卡 refresh/hard-stop 只是“恢复动作已执行”，不再作为“已修复”计数；真正的自动兜底由 `SmartDispatcherController -> alias-aware destroyTrainByName -> post cleanup/verification` 完成。
  - 普通长时间停滞 cleanup 与 confirmed deadlock 分开取证且默认关闭。启用后也要求安全恢复至少尝试三轮，并在最后一次 progress/stall recovery mutation 后经过一个后续采样和完整 recovery cooldown；无受控停车/移动/live blocker/active unlock，且最近 blocker 与 Gate Queue 直接成员快照都确认没有正常等待，才进入批次排序。批次内优先空车、最后考虑载客车；执行前会再次读取 live group，且仍需 Smart Dispatcher `ENFORCE` mode gate。
  - WS 的 LWN↔HHU 仅是普通长 corridor 竞争的一种实例：移动中的 owner 保留原子授权，对向列车进入 Gate Queue；真正失去进展的 owner 经过通用恢复与 cleanup 取证后退出，不引入 route/station 特判。
- 每个 signal monitor tick 会先输出 `SMART_DISPATCH_GLOBAL_SNAPSHOT`，随后单车信号评估把 canonical `MovementPlanSnapshot` / `ExpandedPathPlan` 转换为 `ForwardSignalRiskSnapshot`，用于提前 CAUTION 和限速。
- 健康检查由独立定时任务驱动（每秒 tick + `health.check-interval-seconds` 间隔门控），不再依赖信号监控任务触发。
- 这是唯一允许因“持续静止”重新触及发车/目的地执行器的路径；它以实时健康样本和恢复冷却为证据，不能被同 tick 的 occupancy wake-up 或周期信号重评估重复触发。
- `STOP` 信号下的 progress stuck 允许更长宽限（`health.progress-stop-grace-seconds`），避免将正常排队误判为异常。
- 连续修复动作之间受 `health.recovery-cooldown-seconds` 限制，降低高频场景下的抖动与过度修复。
- 详见 `docs/dev/health-monitor.md`。

## 列车速度配置
通过 `/fta train config set|list` 写入列车配置：
- `FTA_TRAIN_TYPE`：车种（METRO/EMU/DMU/DIESEL_PUSH_PULL/ELECTRIC_LOCO，未打标签按 `train.default-type`，默认 metro）
- `FTA_TRAIN_ACCEL_BPS2`：加速度（blocks/second^2）
- `FTA_TRAIN_DECEL_BPS2`：减速度（blocks/second^2）

详见 `docs/dev/train-config.md`。

运行时会把速度换算成 blocks/tick：
- `bps -> bpt`：除以 20
- `bps2 -> bpt2`：除以 20^2

## 进站限速
- 车站、区间停车点与车库咽喉都是精确停车点（`StopApproach.Target#curveStop`），不限速：沿自动运行曲线刹到牌子之后的停车点，压上牌子后由停车对位（AutoStation 或区间点停车，同用 `AutoStopAligner`）接着刹完。只有车库本体按 `runtime.approach-depot-speed-bps` 进场。`runtime.approach-speed-bps` 只在关闭 `runtime.speed-curve-enabled` 时用：没有曲线可接，精确停车点按它进站。
- `runtime.approach-window-blocks` / `runtime.approach-window-edges` 划定进站限速区：节点到其后第一个进站触发点的距离或边数不超过该值时，从该节点起按进站限速运行；停车点本身也算一个区。
- 区外按车型的 S 形制动曲线提前降到区起点，不再有单独的预减速区或末边参数（`approach-target-edges` 已于 config-version 36 移除）。编表与 ETA 用同一判据，改动后需重新 build 时刻表；规则详见 `docs/dev/train-config.md`。

## CAUTION 速度来源
- 优先使用“连通分量 caution 覆盖”（`rail_component_cautions`）。
- 未设置覆盖时回退为 `runtime.caution-speed-bps`。
- 详见 `docs/dev/graph-component-caution.md`。

## lookahead 占用
- `runtime.lookahead-edges` 控制每次申请占用的边数量。
- `runtime.min-clear-edges` 用于限制同向跟驰的最小空闲边数（与 lookahead 取最大值）。
- `runtime.rear-guard-edges` 用于保留车尾之后 N 段边（车身按保守车长整段保留），保护长编组尾部避免追尾；算法见 `occupancy-headway.md`。
- 值越大越保守，能降低咽喉/道岔前卡死风险。
- 保守车长（尾部保护、驶出联锁区的泊位距离、折返后旧进路的释放阈值共用）由 `TrainCartsRuntimeHandle#estimatedTrainLengthBlocks` 实测：
  相邻两节车中心的 L1 距离之和，两端各加"半个车体 + 1 格"（按每节车的 TrainCarts 模型 `cartLength`），每个连接处加 0.25 格曲线余量，
  并以"车体长度之和"与"每节 2 格"中较大者托底（`PhysicalRailFootprintPolicy#conservativeTrainLengthBlocks`）。
  任一节读不到位置或模型时按车长未知处理，保留全部后向路径。以前两端合计只补 2 格，模型车会被严重低估：
  实服 MT（TrainCarts 存档 `SUR100_test`，三节 10.0/9.6/9.95 格）实际 30.55 格，被估成约 23 格。
- `runtime.switcher-zone-edges` 控制道岔联合锁闭范围（向前 N 段边）。
- 单线走廊冲突采用方向锁：同向可跟驰，对向需等待走廊清空。
- 道岔、单线与无方向物理联锁冲突都会进入 Gate Queue。priority 提供每分 0.5 秒、最多 2 分钟的有界时间优势，首次等待时间提供 starvation aging；因此短期高优先级先行，持续刷新的老等待者也不会被后来流量永久插队。
- Smart admission 在只有 queue entry、没有真实外部 claim 时，会用只读队列预览选出队头；队头继续进入正式占用判定，输家保持本地 HOLD。关键日志为 `SMART_QUEUE_ARBITRATION_ADMISSION`。
- queue entry 只表达尚未取得进路者的位次，诊断 blocker 必须标记为 `QUEUE_POSITION`，不能冒充 `MOVEMENT_REQUIRED`、物理占用或已授予行车权。列车已持有同一冲突资源的可执行 `MOVEMENT_REQUIRED` claim 时，失败方的纯队列记录不会再作为 advisory 停车点，也不会进入 Smart Dispatcher 的 normal-admission wait-for graph；真实外部 `NODE`、`EDGE`、`CONFLICT` claim 仍独立扫描并保持 fail-closed。该规则适用于任意多入口合流道岔，不依赖站名、坐标或二值走廊方向。
- 多分支道岔的局部 movement 不再套用单线 `CorridorDirection.A_TO_B/B_TO_A`。`SwitcherMovementTopology` 从双方同一 exact switcher key 的 canonical path 提取 `ingress -> switcher -> egress`，统一分类为 `SAME_MOVEMENT / MERGE / DIVERGE / HEAD_ON / CROSSING / UNKNOWN`；成功 proof 只能由 classifier 从 canonical path、完整 directed edge 与匹配的 `EdgeId` 签发，分类结果只提供拓扑事实，不表示 compatible、safe 或 allowed。blocker 快照会保留同一进度窗口的 `MovementPlanSnapshot`，后到的无 request 刷新不会擦掉 rich evidence；进度变化、签名缺失、道岔重复经过、大小写不规范 key 或单边证据都返回 `UNKNOWN` 并 fail-closed。claim/queue 在新请求缺失 exact signature 时会立即删除旧 remembered evidence，不能让旧 movement 继续参与授权。
- blocker snapshot 查询不存在记录时安静返回空结果；从未受阻不是异常。已有快照过期、progress window 移动或异步结果落后时仍记录明确拒绝原因。咽喉整段原子准入必须保留 typed `OccupancyClaim` 并发布同一类 snapshot；`DEPOT_SPAWN` 在列车尚未写入 progress registry 的生命周期前置窗口允许保存 blocker，而运行中 `RUNTIME_MOVE` 缺少或陈旧 progress 仍拒绝写回。
- Dwell 属于受控停车，健康监控在停站期间持续把 last-move/last-progress 观察时钟锚定到当前时刻；停站结束后的 STOP 必须重新满足 `deadlock-min-stop` 才能进入互卡 fallback，不能把 20 秒上下客时间继承成 deadlock 年龄。
- `CROSSING` 表示两条局部 movement 使用不同入口与出口，但它仍是敌对的侧面交叉进路，必须保持互斥；即使双方都提交了局部 EDGE footprint，也不能据此跳过同一个 switcher conflict。`SAME_MOVEMENT` 只作为既有 single-section 同向跟驰的附加证据，不会独立签发道岔 authority。跨不同 switcher ID 的平交/汇流还必须由共享 interlocking-zone 资源表达，不能假设 exact key 不同就安全。
- mutual wait-for 的全部 active edge 都被双方 fresh canonical plan 证明为同一个 exact switcher 的 `MERGE` 投影时，Smart planner 输出 `SMART_DISPATCH_SWITCHER_MERGE_DETECTED`，并把 exact conflict claim 持有者标记为 `currentConflictOwner`、另一方标记为 `otherTrain`；两者都不是下一位 Gate Queue winner 或已确定的 loser。该纯汇流场景不再误报 `NEED_DIRECTION_AUDIT`，但会明确返回 `SWITCHER_MERGE_EXECUTOR_NOT_READY`。若同一 pattern 还包含其他 NODE/EDGE、single 或其他 switcher blocker，则不能被 MERGE 诊断吞掉，继续走正常 fail-closed 审计。在两阶段停车与 admission lease 尚未建立前，planner 不会删除任何一方的 `MOVEMENT_REQUIRED` claim、不会写 destination、不会失效 movement token，也不会自行签发 authority。
- `SMART_MUTUAL_CONFLICT_OWNER_SET` 在赢家选择时记录每个 owner 的实时请求 priority 与来源、当前节点及 `PHYSICAL_FOOTPRINT/HOLD_ONLY` claim、active movement token 的 claimVersion/aspect/resources。证据缺失会写明 `unavailable:no-live-request` 或 `reason=no-token`，不得再用固定 `unknown` 掩盖仲裁输入。
- Gate Queue 优先级默认按 `OPERATION > depot exit/CREATE > RETURN` 分类；`FTA_PRIORITY` 仍可人工覆盖。Depot spawn gate 不再固定加 `100`，其实际 priority 会出现在 `SMART_DEPOT_SPAWN_AUTHORITY_WINDOW`。
- 交路展开计划（`ExpandedRoutePlan`）：`OccupancyRequestBuilder` 对实时路径与方向上下文路径的“整条剩余交路展开、折返切分、逐段取边”和整段单线方向判定（耗时的主体，随路径长度近似平方增长）都从计划里取。计划按（底层图快照身份、此刻被覆盖封锁的边、实际节点串[含 DYNAMIC 选台与当前节点改写]）记在 `ExpandedRoutePlans`，按图快照弱引用分表、每表 LRU 2048 份；只有 `SimpleRailGraph`、`RailNetwork.View` 及其上的 `EdgeOverrideRailGraph` 共用，其他图实现每次现算。失败日志原文与折返切分事件存进计划，每次使用时按本次列车、交路与用途重新输出，日志条目与频率不变。截断窗口、资源收集、尾部保护、联锁窗口、冲突出口仍在主线程按本次速度、车长、车头位置现算。换图、改覆盖或交路变化后，`RoutePathPrewarmer` 在最短路预热之后，后台按每条交路从各途经点到终点各算一份计划（遇 DYNAMIC 停靠截在它之前），没赶上的第一次在主线程算。测试开关 `fetarute.expandedRoutePlan.verify=true` 让每次命中都再现算一份逐项比对，不一致抛 `AssertionError`。

## 类体积约束：不要再往 RuntimeDispatchService 里加方法

列检试点构建中，`RuntimeDispatchService` 有 999 个方法，连同静态初始化块 `static {}` 已达到 SpotBugs 单类分析上限 1000。回库接入只保留 `returnInspections()` 访问器，校验、接车与续办放在 `ReturnInspectionHandler`。后续新增入口前须先拆分职责并重新核对编译产物。
越线之后整个类被标记 `SKIPPED_CLASS_TOO_BIG` 并**完全跳过静态分析**——而它恰恰是全项目最需要被覆盖的类。

判据（SpotBugs 4.8.6 `AnalysisContext#isTooBig`）：类文件超过 1,000,000 字节，或方法数超过 1000，任一成立即跳过。
不是行数，是方法数（lambda 编译出的合成方法也算）。数法要把带 `throws` 的方法算进去：

```bash
javap -p <class> | grep -cE '\(.*\)( throws [^;]*)?;$'
```

只数 `'(.*);'` 会漏掉 `throws` 子句结尾的方法——主类恰好没有这种方法，测试类里却很多。
这条命令也数不到 `static {}`（它没有括号），而 SpotBugs 把它算作一个方法，所以实际名额要再减一。

因此往这个类里加能力时，做法是把逻辑放进独立协作者，只在它上面留一个访问器。
`StationStopCoordinator` 与 `RuntimeDispatchService#stationStops()` 是现成范例：
时刻表录制播报 + 计划扣留一共只在这个类上花掉一个方法的余量。
`SignallerGateCoordinator`（信号员进路许可闸）同理，只占 `signallerGates()` 一个访问器，各插入点是内联调用，接线用方法引用。

嵌套类编译成独立的 class 文件（`RuntimeDispatchService$Xxx.class`），它的方法不计入外部类的方法数；
Java 11 起嵌套类访问外部类私有成员走 nestmate，也不会在外部类里生成 `access$` 合成方法。
需要大量回调主类私有方法的协作者可以这样拆：`SmartPlannerCycle` 是独立协作者，
它要回调的主类能力由嵌套类 `RuntimeDispatchService$SmartPlannerHost`（实现 `SmartPlannerCycle.Host`）提供，
三十多个回调方法都落在嵌套类里，主类上一个不占。
注意 lambda 仍然编进外部类（`lambda$xxx$N`），嵌套类之外写的 lambda 照样计数。

**`RuntimeDispatchServiceTest` 同样受这个上限约束**（现 998 个方法，`spotbugsTest` 会分析它）。
越线的现象不是它自己报错，而是它被整类跳过后，只在它里面赋值的 `FakeTrain` 字段被误报 `UWF_UNWRITTEN_FIELD`。
新用例放进独立测试类（例如 `RuntimeDispatchPositionHoldTest`），不要再往里加。

加方法前先跑一次 `./gradlew spotbugsMain spotbugsTest`，确认没有把余量花光。

## 车站停靠事件与计划扣留

`StationStopCoordinator` 承担两件不属于调度本身的事（它们不读占用、不改授权、不碰信号）：

1. **停靠事实播报**：`StationStopObserver` 单向接收到站、发车、离开管辖三类事件。
   调度层因此不依赖 timetable 包；观察者整体缺席时，调度行为不变一行。
   当前没有已装配的消费者——这组 seam 是给将来做「表定时分 vs 实测时分」对表用的，
   属于 validation/calibration，**不**参与时刻表构建。
   - 到站：`handleStationArrival` 在 `recordArrivalProgress` 之后播报——进度已提交才算到达，
     提前播报会把"看见牌子"录成"到站"。
   - 发车：由 AutoStation 在拿到许可、松开门锁的同一时刻调用 `stationStops().handleDeparture(...)`。
     不从 `checkDeparture` 的返回路径播报，因为那里有多条 `return true` 属于"不做门控"而非"真的发车"。
2. **计划扣留**：`holdsDeparture` 在 `checkDeparture` 里、**申请任何占用之前**被问一次。
   早到的车等到表定时刻再走；扣留期间它对别的车完全透明。
   已到点/已晚点一律放行，扣留时长被 `HOLD_CEILING`（150 秒）硬封顶——必须低于发车门锁自身
   180 秒的回收时限，否则列车会进入"自己不动、也不再为别人排队"的状态。
   回收时限只收回没人还的锁：AutoStation 停站任务还活着、还没放行时每秒用同一会话续锁（`renewDepartureGate`，锁已不在或换了会话时不动），
   停得久的车（等车掌发车信号、等联挂、解下的车等下一班）不会被超时清掉门锁、再被信号 tick 放走。

另有一处与车辆生命周期相关的接入点：`SimpleTicketAssigner#setLayoverReuseGate`。
时刻表层通过它否决"交路额度已用完"的列车继续接运营班次，被否决的车留在 layover 闲置，
由既有的 `ReclaimManager` 在闲置回收窗口内派 RETURN 票送回库。闸默认恒放行，
未装配时 layover 复用行为与之前完全一致；它只否决 OPERATION 票，RETURN 票不受影响——
否则被否决的车反而没有回家的手段。

详见 `docs/dev/timetable.md`。

## 已知限制
- 占用释放采用事件反射式：列车推进后释放窗口外资源；列车卸载/移除事件主动清理（卸载的车仍在离线存储里，见上文已知缺口），占用快照仍可能在非正常断线时短暂残留。
- 目前默认用 speedLimit/launch 控车；STOP 与 approach 均会按剩余距离计算制动曲线，但仍以 TrainCarts 动作队列执行最终物理运动。
- Smart planner 对真实多分支 merge 的强制 loser claim 释放仍保持关闭；后续只有在 loser 已物理停车、未进入共享 switcher/egress footprint、双方 movement-plan TTL/progress 证据未变，并有 lease 阻止其立即重抢时，才能引入两阶段执行。当前吞吐修复依赖 Gate Queue 正确区分 `QUEUE_POSITION` 与已授予的 hard authority。

## 调度销毁（handleDestroy）与完整清理
- 调度销毁清理范围与 `handleTrainRemoved` 保持一致（进度、停站状态、trigger 状态、信号警告、departure gate、节点历史、动态分配、有效节点覆盖、blocker 快照、routeTrainTracker 位置条目）。Smart Dispatcher 触发的 destroy 还会在数 tick 后执行 verification：确认 runtime group、FTA managed state、occupancy claim、single queue、switcher claim、deadlock graph 与 health episode 不再引用目标列车。
- confirmed deadlock 与普通 stuck cleanup 都只负责发起销毁，不在该调用栈提前释放现场资源。精确 `GroupRemoveEvent` 提交清理后会发布 `OccupancyReleasedEvent`；事件桥唤醒受影响资源上已登记的 Gate Queue 队首及动态容量等待者，并合并到下一 tick 的完整授权重评估。这样既保证后续列车恢复，也不在旧车尚未物理移除时提前放行。
- `train.destroy()` 仍延迟 1 tick 执行物理销毁；post verification 会补跑 runtime cleanup，避免 `GroupRemoveEvent` 缺失时残留 occupancy/queue/retain/blocker snapshot。
- TrainCarts 整列销毁会先逐车厢发出 `MemberRemoveEvent`，最后才发出 `GroupRemoveEvent`/`GroupUnloadEvent`。监听器先同步冻结 FTA 源编组与可见残编的物理实例、撤销旧 Movement Authority，但不释放 claim、不清进度也不销毁；随后按源编组对象身份聚合同 tick 的 member 事件并延迟一 tick 分类。同 tick 收到组移除会取消异常候选并只走正常精确清理，只有下一 tick 仍存活的源组或残编才聚合触发一次 `unexpected-split-*`，避免批量 `/train destroyall` 被误报并递归销毁，同时关闭事件到分类之间的旧授权窗口。
- TrainCarts split 后若把列车临时改成 `main~a/main~b`，运行时会优先使用 `FTA_TRAIN_NAME` 作为逻辑主键，不把这些后缀别名当作真实 rename，避免把进度/占用主键污染成临时名。
- `RuntimeSignalMonitor` 会额外检测“同一逻辑列车名对应多个 live group”的异常场景；但只会把非 split 过渡态的真实重复判为异常，避免 TrainCarts 正常 split/merge 窗口被误杀。
- 异常编组清理（`handleAbnormalGroup`）按来源分级：FTA runtime tag 明确存在的列车会先收集同一逻辑列车的全部相关实体，对它们逐一硬停车并把 FTA 物理身份加入 quarantine，全部隔离完成后才关闭全局授权门、请求现场恢复并延迟销毁整列实体。只要任一隔离实体仍出现在 live group 扫描中，恢复必须保持 `STOP_FIRST`；只有精确匹配该物理身份的 `GroupRemove/Unload` 到达、随后全局现场重建确认实体消失后，才能释放物理资源并重新进入 `READY`，不能在延迟 destroy 前制造空窗。普通 TrainCarts 列车只有在巡检或事件侧看到 `TrainStatus.Derailed` 时才进入安全销毁，并且不会加入 FTA quarantine。无 derailed 状态的 `MemberRemoveEvent` 对普通列车不触发异常清理，避免玩家拆车、其他插件重组或 TrainCarts 内部 split 过渡被误判。
- 状态清理启用 2 秒去重窗口，抑制 TrainCarts split/脱挂事件风暴的重复处理；实体销毁仍会继续尝试覆盖当前事件组，避免 FTA 半编组残留。
- `GroupRemoveEvent` 只会清理“真实离线或真正被销毁”的 FTA 编组；split 临时别名会被识别并跳过，避免把仍在线的 canonical 列车一起清掉。

## 硬占用阻塞检查（Hard Blocker）
- 普通 `allowed=true` 若 blocker 中仍包含其他列车的 NODE/EDGE 硬占用，会强制回退为阻塞信号（STOP），杜绝误放行。
- 带 `conflictRelease=true` 的冲突区释放是例外：它只允许静止/待发列车使用，并由占用层执行 partial acquire，跳过对向列车已持有的 NODE/EDGE 资源。
- CONFLICT 类型资源不视为硬阻塞（由死锁解析器管理）。
- 自身占用（blocker 中 trainName 与当前列车匹配）被跳过。
- blocker 元素为 null 或 resource 为 null 时视为硬阻塞（保守策略）。

## Signal 验证矩阵
- `PROCEED`：前方无占用且无更严格约束时放行。
- `STOP`：前方硬占用、departure gate 持有、或无法定位阻塞位置时停车。
- `CAUTION` / `PROCEED_WITH_CAUTION`：由更远 blocker 或移动授权降级触发。
- `holdStopAtCurrentNode(...)`：统一处理门控等待、dwell、waypoint 停站三类“保持 STOP”场景，并刷新前向队列位次。
- `recentBlockerTrains(...)`：健康监控只读 blocker 快照；过期后会自动失效，避免 stale 阻塞误触发修复。

## 动态终点重启恢复

动态终点实到时记录 `FTA_TERM_PLATFORM`，绑定当次进度时间戳和实停节点。新车初始化时清除。重启时逐节核对交路 UUID、终点索引、进度时间戳和实停记录，核对站台仍在允许范围，且完整车体覆盖的边只指向一个匹配站台。全车实占重建成功后才恢复到站和有效节点，待命登记沿用该股道，日志为 `SMART_DYNAMIC_TERMINAL_RESTORED`。不重播开关门、班次或 PIDS 事件。

旧车仅在全编组均无实停标记时尝试一次兼容迁移。逐车厢核验车名、车次身份、发车时间、交路和终到进度，要求本次运行先于到站、列车静止且目的地为空。车体必须覆盖唯一匹配站台的站牌竖列。提交成功才补写标记并记录 `migrated=true`。部分车厢有标记、标记过期、站序错位或位置不明均保留保护，绝不跳站或用声明占位股道替代实停股道。

## 普通轨实体站牌漏触发保护

车头换轨时只查轨道下方一至两格的站牌索引。只有下一停车节点与现场一致才安排下一拍复核，动态站台须已有明确选台。行经 NTA 二道时以实际选台为准，不从一道人为改派。原生事件已推进、跳停、跳牌、换线、司机接管或车头离开现场均不补发。

漏触发时核对实体牌正反面、动作和轨道绑定。通过后记录 `FTA_STATION_RAIL_RECOVERY` 并调用 TrainCarts 的 `GROUP_ENTER`，沿用原有 AutoStation 停车、去重、门控和站序更新。无法核验时记录 `FTA_STATION_RAIL_STOP` 并沿用站序保护扣停。此机制不修补断轨，也不为脱轨列车重置位置。

列检试点在 `StationRailGuard` 的车头换轨回调里复用 `StopAlignment` 测量车体前端。仅在有人值守、目标命中登记和白名单、实体库牌与最后一跳一致时尝试对位。调度复核当前进度与信号、静态回库终点、容车长度和接单结果，成功后才记录终到并按 `RETURN_INSPECTION` 保持停车。没有接单时继续原有进牌流程，不写目的地、不改信号。进牌后不再补派，避免长车头越过轨端。详见[回库检查试点](inspector.md#回库检查试点)。

库线终点另查轨道支撑块四侧的墙牌。OFL 一道的最后一格轨道与回库墙牌隔着区块边界，不能仅查正下方，也不能等车头再走一拍。只在末项明确有 `DSTY`、实发目的地和固定节点或动态范围均匹配时当拍检查库牌，仍由原有 `GROUP_ENTER` 处理回库。不会根据“临近车库”直接删车或忽略 `status-derailed`。核对日志时，应区分 `reason=DSTY` 的正常回收与越过轨端后触发的异常隔离。

## 健康修复使用有效节点（DYNAMIC 覆盖）
- `forceRelaunchByName` 和 `reissueDestinationByName` 均使用 `resolveEffectiveNode` 获取 DYNAMIC 站台覆盖后的有效节点，确保修复操作将列车发往正确的站台而非 route 定义中的占位符节点。

## 速度命令限幅
- 速度命令会做“限幅 + 迟滞”处理，减少高频抖动引发的解挂风险。
- 仅对“常规跟速”做上行限幅；发车/放行（`allowLaunch=true`）会跳过上行限幅，避免起步龟速。
- 降低 `speedLimit` 不做降速限幅；`runtime.speed-command-decel-factor` 仅作为兼容配置保留，实际减速平滑交由 TrainCarts acceleration/deceleration。
- 参数：
  - `runtime.speed-command-hysteresis-bps`
  - `runtime.speed-command-accel-factor`
  - `runtime.speed-command-decel-factor`

## Waypoint STOP/TERM 停站
- Waypoint STOP/TERM 的平滑减速由到站前 approach limiter 完成；触发节点后进入停车保持与居中流程。
- 列车停稳后才执行 centerTrain 并开始 dwell/WaitState，避免在未停稳时推进门控/折返。

## 后续预留
- 计划把 SignalAspectPolicy 与速度曲线联动，形成更接近 CBTC 的移动闭塞（远期）。

### 信号巡检与时刻表失车核对

`RuntimeSignalMonitor` 只在完整一轮收尾、现场授权已恢复时把即时车名集合交给排班。
`TimetableService.checkMissingOwners` 独立节流，缺席先查随车归属，再走既有失车、改名、补车和取消流程。
预算续跑中的部分名单不能触发失车。核对失败留给后续重试，不把排班异常当作全网信号故障。
该回调不碰列车速度、进路、占用或目的地，原有定期清理继续保留。具体窗口和出票规则见[时刻表说明](timetable.md)。
