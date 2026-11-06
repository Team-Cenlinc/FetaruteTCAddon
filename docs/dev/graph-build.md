# 调度图构建（/fta graph）

本插件的调度图（RailGraph）用于把世界中的关键节点（站点、区间点、车库、道岔等）抽象成 `Node`，并计算节点之间的区间距离 `Edge.lengthBlocks` 与实际轨道物理足迹，供后续 ETA、间隔、占用与跨区间联锁使用。

图节点不会按轨道方块逐个创建：普通线路长度只增加一个 Node-to-Node Edge 的 `lengthBlocks`，不会产生同等数量的 Node/Edge 或持久化 cell。完整 build 会临时读取实际 RailPath 来发现隐藏平交，随后只保留真实 Zone 的局部方块。数据库与运行时常驻规模因此取决于 Node、Edge 和少量 Zone，而不是线路总方块数；可通过 `/fta graph info` 的 `zone_cells/multi_zone_cells` 监控稀疏空间索引。

## 构建命令

- `/fta graph build [--tickBudgetMs <ms>] [--maxChunks <n>] [--all] [--tcc]`
- `/fta graph continue [--tickBudgetMs <ms>] [--maxChunks <n>]`
- `/fta graph refresh [--tickBudgetMs <ms>]`
- `/fta graph extend [--tickBudgetMs <ms>]`
- `/fta graph status`
- `/fta graph cancel`
- `/fta graph info`
- `/fta graph edge speed set "<a>" "<b>" <speed>`
- `/fta graph edge speed clear "<a>" "<b>"`
- `/fta graph edge speed temp "<a>" "<b>" <speed> <ttl>`
- `/fta graph edge speed temp-clear "<a>" "<b>"`
- `/fta graph edge speed path "<from>" "<to>" <speed> [--confirm]`
- `/fta graph edge speed path temp "<from>" "<to>" <speed> <ttl> [--confirm]`
- `/fta graph edge speed list [--node "<nodeId>"] [page]`
- `/fta graph edge restrict set "<a>" "<b>" <speed> <ttl>`
- `/fta graph edge restrict clear "<a>" "<b>"`
- `/fta graph edge restrict path "<from>" "<to>" <speed> <ttl> [--confirm]`
- `/fta graph edge restrict list [--node "<nodeId>"] [page]`
- `/fta graph edge block set "<a>" "<b>"`
- `/fta graph edge block clear "<a>" "<b>"`
- `/fta graph edge block temp "<a>" "<b>" <ttl>`
- `/fta graph edge block temp-clear "<a>" "<b>"`
- `/fta graph edge block path "<from>" "<to>" [--confirm]`
- `/fta graph edge block path temp "<from>" "<to>" <ttl> [--confirm]`
- `/fta graph edge block list [--node "<nodeId>"] [page]`
- `/fta graph edge get "<a>" "<b>"`
- `/fta graph edge get adjacent "<nodeId>" [page]`
- `/fta graph edge get path "<from>" "<to>" [page]`
- `/fta graph edge overrides orphan list [--node "<nodeId>"] [page]`
- `/fta graph edge overrides orphan cleanup [--node "<nodeId>"] [--confirm]`
- `/fta graph query "<from>" "<to>"`
- `/fta graph path "<from>" "<to>" [page]`
- `/fta graph component "<nodeId>"`
- `/fta graph delete`
- `/fta graph delete here`

### 模式说明

**HERE（玩家默认）**

- 起点优先级：
  1) 若指定 `--tcc`：读取 TCC 编辑器中“当前选中”的轨道方块作为起点
  2) 否则：尝试读取玩家附近的节点牌子（waypoint/autostation/depot）
  3) 再否则：使用玩家脚下附近轨道作为起点
- 发现节点方式：从起点轨道锚点沿轨道连通性扩展，按需异步加载相邻区块，触达区块后扫描 tile entity 中的牌子。
- 只有 HERE 能得到覆盖整个连通分量的完整结果（精确联锁）。

**ALL（控制台默认，或玩家加 `--all`）**

- 仅扫描当前已加载区块内的 tile entity 牌子，不做“沿轨道扩展”，不加载区块，也不会生成续跑状态（continue）。
- TCC 节点上的虚拟牌子没有牌子方块，另外向 TCCoasters 要挂着牌子的节点，所在区块已加载的才算。
- 结果永远是局部的，联锁按不完整发布；适合诊断。`--tcc` 不能与 `--all` 同用。

### 时间预算（tickBudgetMs）

`--tickBudgetMs` 表示 discovery 与 edge explore 阶段每 tick 允许消耗的主线程时间预算（毫秒）：

- 值越小：对主线程影响更小，但构建耗时更长
- 值越大：构建更快，但更可能造成卡顿

默认值为 `10`。轨道发现与 Edge 探索受该预算分片；图组装、分量合并、sparse Zone 编译与 SQL 快照替换仍发生在收尾阶段。轨道方块作为逐边足迹写库并常驻反向索引，大图首次完整 build 应在低峰期执行并观察 tick/heap 峰值。该限制只影响离线构图，不改变运行期按 `edge -> zone` 和 `zone cell -> zone` 查询的复杂度。

### 区块上限（--maxChunks）

HERE 构建沿轨道按需加载区块，`--maxChunks <n>`（默认 256）是本次允许触发加载的区块上限，达到上限会暂停；可用 `/fta graph continue` 续跑。暂停时持有的区块票在续跑完成、取消、删图或被新的构建取代时释放。

激活被拒（仍有列车占用）或写库失败时，续跑状态照样保留，`continue` 会重新尝试激活；任务不会卡在“构建中”。

### 快速刷新（refresh）

`/fta graph refresh` 跳过节点发现，按库里当前的节点重新探索区间，适合“节点牌子没变、轨道改了”。库里已经删掉的节点不会被旧图带回来。刷新不沿轨道做连通发现，不能证明 Edge universe 完整，联锁按不完整发布（已测到的足迹保留）；需要精确联锁时用 build。

refresh 与 extend 在读库后先核对各道岔节点关联的牌子（`SwitcherNodeAudit`），不使用 TrainCarts 的轨道牌子缓存；实体牌子直接读取自身方块的当前牌面，避免同一 tick 的文本跟踪器仍是旧内容，虚拟牌子走 TrackedSign 接口。只有确认该轨道上只剩第三、四行写了条件或 tag 的 switcher 时，才把该道岔节点判为作废；还有任一寻路 switcher、读取失败或找不到道岔牌子时保留。核对本身不改库：refresh 探索时把作废节点排除在外，刷新结果写库时按世界覆盖 rail_nodes，作废节点随新图一起从节点表去掉，成功后报告移除数量；刷新失败、被取消、期间节点有增删、写库失败或被占用拦下时，节点表与生效图都保持原样，图不会因此进入失效状态，也不发失效告警。被占用拦下保存的候选激活时同样把这些节点一并写掉。

核对仍由 TrainCarts 查牌子，以免把相邻股道上靠得近的牌子认成同一段轨道；TrainCarts 查牌子会读轨道 x、z 各 ±1 覆盖的区块，遇到未加载的会在主线程同步加载，所以核对按需分批异步加载这些区块：道岔按区块排序，同一时间为核对挂票或在途加载的区块不超过 4 个（与 build 的并发加载上限相同），判完一批就撤票放回服务器，再推进下一批；一次最多新加载 256 个区块。只撤本次新挂上的插件区块票，不调用任何卸载接口：列车、玩家以及本插件别处挂的票都不受影响。超出加载上限、加载失败或判定出错的节点保留，结束时报告“N 个道岔节点未能核对”。核对期间占住本世界的建图任务位，可用 `/fta graph status`、`/fta graph cancel` 查看或取消。extend 核对出作废节点时不删也不增补，提示先 refresh 或 build（正在使用的图里还有这些节点，增补只往未探索的方向走，消不掉它们）。

### 增量增补（extend）

`/fta graph extend` 把库里有、图里还没有的节点牌子补进图：只从新节点出发，往从未探索过的轨道方向走，不改动任何已有区间。适合在线网边缘延伸新线。以下情况拒绝并提示用 build：

- 当前图没有完整足迹（无法判断哪里探索过）
- 有节点被拆、换了位置（增补只加不改）
- 新牌子的锚点落在已有区间上（需要拆分区间）
- 新轨道接进已有区间中间（那里需要道岔节点），或新轨道上有没挂牌子的道岔
- 新区间足迹不完整（多半是区块未加载——新轨道附近要有人）
- 增补会改变的旧占用资源（区段键、分量键、联锁区）当前正被占用或排队；连通分量键变化会让旧键上的运维限速失效时也拒绝

只要变化的旧资源都空闲，增补可以在运行中执行，不需要全网停车。

## 图构建流水线

构建分为两个阶段（`/fta graph status` 会显示 `phase`）：

1) `discover_nodes`：发现节点
   - 识别并记录：
     - 本插件节点牌子：`waypoint/autostation/depot`
     - TrainCarts 节点牌子：`[train]/[cart] switcher`（支持 `[+train]` 等牌头），仅第三、四行都为空的寻路道岔进图；写了条件或 tag 的 switcher，以及 `[train] tag` 都不进图，也不触发探索的邻轨分支补充。
   - 坐标来源：普通真实节点牌子记录牌子方块坐标；switcher 与虚拟牌子（TCC TrackNodeSign）记录关联轨道方块坐标。
   - 注意：若线网中没有任何 waypoint/autostation/depot 牌子，则该线网不会被视为“本插件接管的信号线路”，build 可能会提示未扫描到节点。


2) `explore_edges`：计算区间距离与临时物理采样
   - **默认（节点到节点探索）**：使用 TrainCarts 的 `TrackWalkingPoint` 从每个节点出发，沿轨道走到下一个节点就停止；每次移动都从 `currentRailPath` 栅格化实际三维轨迹
   - TCCoasters 的曲线、坡道与多段路径通过 TrainCarts 暴露的实际 `RailPath.Segment` 逐方块遍历；不会把两个 NodeId 端点用直线插值。`--tcc` 只负责从编辑器选择解析 seed，后续探索与普通轨道共用同一适配层
   - 节点到节点模式以最短候选写入 `Edge.lengthBlocks`，同时在构建期合并全部成功 walker 候选的实际 RailPath 采样，避免较长的并行候选因不是最短路而从联锁发现中消失
   - 锚点重叠或真实距离四舍五入为 0 时，区间按 1 格保留，实际采样足迹照常合并；两种探索器都对同一区间只告警一次。日志含两端节点，节点到节点模式还含锚点坐标。请检查并挪开过近的牌子，避免距离失真。
   - 完成探索后，系统只把“不同 Edge 真实重合”的方块编译成稀疏联锁 Zone。其余轨道方块不进联锁目录，但作为逐边足迹保留：不进 `RailEdge`，写入 `rail_edges.footprint_json`，并常驻方块到区间的反向索引（车身实测覆盖、改轨定位靠它）
   - 只有全部探索任务正常完成时 sparse catalog 才标记为完整；暂停、缺失 anchor 或无法完整还原的结果保持不完整并触发保守联锁
   - 超距方向不算"无法完整还原"：某方向走满上限仍未遇到任何节点时，按尽头线处理——另一侧视为没有 FTA 节点（非 FTA 轨道或施工中），不产生区间，也不降级 catalog。构建结束时控制台输出一行 `WARN` 清单（`节点@停止坐标`），玩家执行时聊天栏另列出前 10 条并可点击传送；若其中本应是一条真实区间，说明它已从图中缺失，需在停止坐标附近补节点牌子或截断轨道后重建
   - 同一步既超过上限又踏上节点锚点时按"到达"处理，区间照常记录
   - 升级自旧数据库或缺少 `rail_interlocking_snapshots` 时，不会把空目录解释成“无交叉”。必须用当前 Jar 完成一次 HERE build，使 `/fta graph info` 的 captured/expected coverage 完整后才能恢复物理联锁吞吐
   - 节点到节点模式单方向探索上限默认为 `4096` blocks。上限只会被无节点的延伸线走满，取得远大于正常区间长度，是为了让"很长但确实接回线网"的区间仍被发现：否则它会被误当成尽头线从图中消失，而 TrainCarts 仍可能按物理最短路把列车引上这段不受占用与联锁保护的图外轨道

边一律按节点到节点探索（TrainCarts 的 `TrackWalkingPoint`），只走节点之间的轨道段，并能编译稀疏物理联锁。

## 自动闭塞点（长 TCC 区间）

没放区间点牌子的长 TCC 区间只有一个闭塞分区，同一时间只能进一列车。开启 `graph.auto-block`（默认开启、间隔 128 格）后，建图会在这类区间里自动加匿名的闭塞点（`NodeType.AUTO_BLOCK`），不需要放任何牌子。

- **生成范围**：只在 TCC 轨道上生成，普通轨道不生成。区间长度超过 `spacing-blocks` 才切，切成 ⌈长度/间隔⌉ 段，各段尽量等长。
- **不放点的位置**：
  - 道岔段（两个以上出入口）；
  - 挂了任何牌子的轨道段（包括 TCC 节点牌子）；
  - 节点自己的轨道段；
  - 所属控制点或其两层连接邻居存在改变位置、朝向、轨道方块或连接的动画；只改变牌子文本的动画不因此排除；
  - 锚点方块按位置反查时有不止一段轨道穿过（平行股道、交叉轨道）。
  - 一段轨道只放一个点：同一段放两个点时，两头不相邻的子区间会共享这一段的足迹，凭空多出联锁冲突区。
  - 相邻闭塞点之间、闭塞点与区间两端之间至少隔间隔的四分之一。找不到合格位置的切点直接放弃，宁可少切。
- **只在单一轨迹上切**：同一区间各个探索候选走的中间轨迹必须完全一样。比较时去掉两端节点自身的轨道段，因为道岔节点还会从相邻轨道起步。中间有按当时扳向走的、没挂牌子的道岔时，整段不切，避免漏掉另一条进路上的冲突。
- **切分时机**：先做跨股道过滤，再切分。过滤看的是两端牌子节点的股道，先切会让跨股道的错误区间漏过去。
- **长度与足迹**：子区间长度按锚点在轨道上的精确位置计算，总和等于原区间长度。锚点所在那段轨道的足迹同时计入两侧子区间，与牌子节点所在轨道段的处理一致，共享端点的单簇重叠不会生成联锁冲突区。
- **ID 与节点表**（新放的牌子按位置覆盖节点表时，不会顶掉恰好同坐标的闭塞点）：ID 为 `AUTO:<世界名>:x:y:z`（锚点所在方块），写法与 switcher 节点一致，几何不变时重建得到同一 ID。闭塞点和牌子节点一起写进 `rail_nodes`（类型 `AUTO_BLOCK`），也计入节点签名。`AUTO` 是保留前缀，节点牌子不能用它开头。
- **运行时触发**：车头越过闭塞点时，插件用 TrainCarts 的假牌子（`TrackedFakeSign`）先对车头发 `MEMBER_ENTER`、再对编组发 `GROUP_ENTER`，与真牌子一致，按"未声明的中间点"更新最后经过的图节点，不推进运行图进度。
  - 使用实际 `RailPath` 的里程，求路径穿过锚点方块的全部范围；正向通过最后出口、反向通过最早出口才触发。发卡弯再次接近同一方块不会提前推进。
  - 跨轨道段时在状态副本上重走 TrainCarts 轨道，只接受预算内能唯一到达本 tick 位置的走向；无法证明连续经过时跳过。换图后的首个采样重新建立基线。
  - 详见 `docs/dev/runtime-dispatch.md`。
- **运行图**：闭塞点不能写进停靠表（`route define` / `route validate` 会拒绝），途经点、咽喉和单线方向仍要靠有名字的节点。闭塞点没有区间方向元数据，单线方向判定照旧依靠区间点牌子。
- **重建与合并**：
  - 两端有名节点之间串着闭塞点的一段称为"有名区间"，合并时整段对待。
  - 本次结果里同一对端点换了走法（闭塞点变了、从直连变成切分或反过来），先去掉旧图里的旧走法再合并。
  - 本次没有重新走过的有名区间连同闭塞点原样保留。
  - 完整 build 会整段替换两端都在本次结果里的有名区间。
  - refresh 不拿旧闭塞点去探索，而是重新生成。
- **extend**：增补出来的新区间不自动切分，需要时改用 build 或 refresh。已有的闭塞点照常作为锚点，新 walker 会在它们处停下。
- **运维与 API 看到的是有名区间**：
  - `edge speed|restrict|block` 等命令按两端有名节点（A–B）写覆盖，运行时把同一条覆盖套到 A 与 B 之间的每个子区间；子区间自己若有覆盖，以它自己的为准。
  - `edge ... path`、`/fta speed` 与限速棍都会把路径上同一有名区间的子区间合成一条再写覆盖，所以重建后闭塞点变了，覆盖也不会变成孤儿。
  - `orphan list` 不把写在有名区间上的覆盖算作孤儿。
  - `edge get` / `edge get path` 显示合成后的区间。
  - `/fta graph info` 单列"自动闭塞点"的数量与所在区间数。
  - `/fta graph debugstick give` 后持棍潜行右键方块：短暂显示玩家周围 64 格内最近的 32 个自动点锚点方块，并输出最近空间候选的有名区间、两侧邻接子区间长度和封锁来源。青色表示未封锁，红色表示至少一侧封锁，橙色表示无法归属有名区间；这些颜色不代表列车授权。潜行左键无牌子的方块时，可查看该方块 3 格内最近的自动点候选；空间接近不证明在同一股道。粒子仅对操作者可见，每秒最多触发两次，不加载区块或安排常驻任务。
  - 诊断区分待重建、快照、手动和临时封锁；临时封锁按查询时刻判断。粒子显示持久化的锚点方块范围，曲线上的实际越过判定仍使用完整 `RailPath` 里程包络。
  - 对外 Graph API 去掉闭塞点，把子区间合成两端有名节点之间的一条；有名区间拓扑按图实例缓存，换图后重新解析，旧图可以回收。封锁及最短路每次读取当前运维覆盖（含待重建封锁和 TTL），不缓存授权结论。
  - ETA 对外诊断快照的 `currentNode` / `lastPassedNode` 若对应匿名自动点则返回空；内部精确进度和 ETA 计算保持完整，调用方不能从空值推断列车仍在上一站。
- **TCC 改轨（封锁受影响的区间）**：调度图是建图时的快照，TCC 的轨道改动不经过节点牌子、不会同步进图；改动后 TrainCarts 立刻按新轨道开车，调度层却还按旧的区间长度、足迹与自动闭塞点算。装了 TCC 时，改动节点（移动、删除）或连接（新建、删除）会这样处理：
  - **定位**：先按生效图的方块索引找足迹含改动位置的区间。改动位置包括：
    - 创建、移动或删除节点：节点新旧位置、新旧轨道方块，以及两层连接邻居的位置与轨道方块。改变相邻节点的切线会影响再下一段曲线，范围与 TCC 自身的轨道刷新一致；
    - 新建或删除连接：从两个端点分别向外取两层邻居。按控制点对象身份去重，不把同坐标的不同轨道合并。
  - **编辑之前**：拖动开始就记录旧曲线范围并封锁；受影响有名区间的任何子区间、端点或共享冲突资源仍有占用/授权时，取消编辑。只读取占用，不释放授权。普通编辑不阻塞无关区间的运营。同一控制点由多名玩家同时拖动时，每名玩家独立持有编辑保护；一人结束、退出或取消选择，只结束自己的编辑，其他人仍在拖动时继续拒绝建图与发布。
  - **能定位**：只封锁这些区间。属于有名区间时整段一起封锁。其余线路照常运行。
    - 封锁与 `edge block` 的效果相同：不再为它寻路和授权，列车会停在前面。
    - 图标为"失效但继续使用"；`/fta graph info` 显示改轨封锁的区间数。
    - `edge get` 单独列出"待重建封锁"一行；`edge block list` 在手动封锁之后列出待重建封锁的有名区间。它们不能用 `edge block clear` 清除，只能重建改动处。
  - **判不了**：没进索引的区间（不完整取证建的，例如 `--all`）只能用几何上界判断：长 L 的轨道上任一点离较近一端不超过 L/2，改动位置在这个范围内就可能落在它上面。这种情况按在用处理，旧图移出内存，该世界在重建前不能使用调度图。
  - **持久化**：改动位置写进 `rail_pending_rebuild_cells`，服务器重启后照样只封锁这些区间；同一次改动连续触发的事件只在有新位置时写库。判不了而整图失效时（以及图已经移出时又改了轨），把快照标为"未同步"写进库，重启后同样整图失效，直到重建。写待重建位置失败时也退回到"未同步"。
  - **告警**：改动的玩家收到提示（每人 30 秒最多一次）。有 `fetarute.graph.alert` 的管理员在同一段失效期内首次改动、封锁区间变多或升级为整图失效时收到告警；重建换上新图或恢复之后再改轨，算新的一段，重新告警。管理员上线时的提醒会说明有多少区间因改轨封锁。
  - **解封**：任何换上新图的操作（build、refresh、extend、局部删除、激活候选图）之后都会整理一次：
    - build 与 refresh 本次重新走过（足迹里有）的改动位置解除封锁；
    - 新图里已经没有区间经过的改动位置直接去掉（例如局部删除删掉了那段），免得以后在原处新铺的轨道被误封；
    - 可能落在足迹不完整的区间上的位置留着，按判不了处理（整图失效）；
    - 其余的继续封锁：局部构建没走到的，以及合并保留下来、仍含改动位置的旧区间。
    - 节点牌子变化记下的位置也走这套规则（见"快照失效判断"）：局部重建会把拆掉的牌子写回 `rail_nodes`，所以不能按 `rail_nodes` 与图一致就解封，只认重新走过或牌子放回原处。
    - 解封依赖完整取证的足迹，默认的 HERE build（沿轨道加载区块）满足这一点。
  - **没走到改动处**：执行命令的人会收到"仍有 N 个区间待重建封锁"的提示，剩下的位置仍在库里，重启后照旧封锁。剩下的位置若可能落在足迹不完整的区间上（例如这次是 `--all` 构建），只封锁区间不安全，整图失效并提示完整重建。
  - **构建期间改轨**：探索开始前捕获该世界的来源版本，写库和激活候选图前再次核验。版本变化或仍有拖动未结束就丢弃结果并提示重新构建，不清理待重建封锁。首次建图、分批 continue 和候选图重试同样适用；continue 沿用最初凭据，不能用新版本为旧探索结果背书。候选图的凭据还包含本次插件会话，重启后的旧候选必须重新探索。
  - **undo/redo、load/reload、smoothness 修改**：TCC 历史回放、磁盘重载与全局曲线精度修改绕过逐节点编辑事件，历史还可能跨世界。插件在玩家、控制台或 RCON 执行这些 TCC 命令前检查全部占用；存在占用/授权时拒绝。无占用时，必须先持久化所有已加载世界的图失效状态才允许执行；任一世界写入失败或存储不可用，命令都会取消并提示恢复存储后重试。即使写入失败，也会撤下内存旧图、使进行中的构建过期，并继续处理其余世界；内存失效不能替代落库成功。重试补写成功后才放行，完成操作后必须重建。命令根通过实际注册归属识别，兼容 TCC 别名与命名空间；只查询 smoothness 不会使图失效。
- **启动与换图几何核验**：建图探索时按实际轨道足迹采集 TCC 几何摘要，随每条区间保存；合并保留的旧区间沿用原凭据，不能在发布时用现场几何给旧距离重新背书。
  - 摘要包含足迹处全部 TCC 轨道、两层控制点依赖、连接、节点位置与轨道方块、动画几何、生成的 `RailPath` 与平滑精度；不依赖对象身份或连接遍历顺序，正常扳道与路径反向不算改轨。节点朝向（只影响车身侧倾）与 TC/TCC 版本号不参与摘要，升级插件不要求重建。没有 TCC 的位置也保存明确标记，以识别重启前后来新增或删除的 TCC 轨道。
  - 启动预热时全部区间待核验。换图时只核验凭据未经认证的区间：本次构建刚探索并采集凭据的区间（build、refresh、extend 走过的）与旧图里已核验通过、凭据原样保留的区间直接可用；其余（凭据变了、旧图里还没核完或没通过的）先封锁再核验；等占用放开后换上的候选图不算本次采集。旧图换上时还没开认证的，不算核验通过。
  - 核验在主线程分批读取 TCC 内存索引；每 tick 最多检查 128 个采样位置，合作式时间预算 2ms，在两次读取之间检查预算，单次 TCC 调用可能超过预算。不加载 Minecraft 区块；尚未做实服 MSPT 测量。
  - 核验期间有人改轨时不从头重来：已读的摘要作废，正在核的那条区间从第一个方块重读，已核完的区间不再重核（改动处由待重建封锁拦着）。持续改轨时核验仍能推进。
  - 后台收尾只使用探索阶段在主线程采集的不可变几何摘要；refresh 和 extend 的 SQL 与内存激活使用同一份携带凭据的新图。跨世界预建路网发布前还会核对激活后的有效覆盖，几何核验封锁或自动闭塞区间展开变化时丢弃旧候选，按当前封锁重新建网。
  - 凭据完整且摘要一致才撤掉几何核验封锁；缺失、损坏、未知格式、不可读或摘要变化都保持封锁，任一子区间未通过便封锁整个有名区间。该封锁独立于手动、TTL 与待重建封锁，不能用 `edge block clear` 绕过；未通过核验的自动点不触发进度推进。
  - **升级兼容**：旧快照缺少几何凭据。带逐边足迹、足迹上全是普通轨道的旧区间按现场采用（不写库，每次启动重新核对）；有 TCC 轨道或没有足迹的旧区间保持封锁，须按线路重建一次。恢复运营前在 `/fta health status` 确认核验完成；`/fta graph rebuild list` 可查看剩余问题。离线修改 TCC 文件后，相关旧凭据不符时同样须重建。
  - 核验失败不会在下一次查询或现场恢复原样后自动解封，须换上重新探索的图。普通编辑仍由原有编辑事件即时保护；启动核验不能代替运行中第三方 API 与轨道动画的变更通知。
- **待重建明细**：`/fta graph rebuild list [page]` 按有名区间和原因归并，每页十条，显示世界、位置（最多预览三个及总数）、关联节点和首次记录时间，并提供可点击的建图命令。玩家查看所在世界，控制台查看已载入世界；需要 `fetarute.graph.query`。
  - 改轨与改牌的位置首次记录时间写入 SQL，连续编辑同一位置和原因不覆盖该时间；旧库没有时间的记录明确显示未知。几何核验时间是本轮快照载入后首次记录时间，重启后重新计时；诊断时间统一为 UTC。
  - `/fta graph info`、`edge get`、`edge block list` 与调试棒也提示几何核验封锁；`/fta health status` 显示核验中与未通过的子区间数，列表以有名区间归并，两者计数口径不同。
- **已知限制**：
  - 动画检查读取建图时 TCC API 暴露的动画状态；它用于排除会移动的自动闭塞边界，不代表支持在运营中的调度图上使用动态轨道。建图后新增、改写或播放轨道动画缺少覆盖全部入口的变更事件，操作前应停车，完成后重新建图。
  - 启动核验可检测离线修改 TCC CSV 后与旧快照的差异。运行中第三方直接调用轨道 API、绕过 Bukkit 命令事件的命令调用仍没有完整变更通知；这些操作前应停止运营，之后重新建图，不能仅凭控制点牌子位置没变就继续使用旧快照。
  - 修改 `spacing-blocks` 后要重建调度图。
  - 改小间隔、切开了现有区间时，建议重新编排时刻表。

### 自动闭塞点上机验证

1. 在已加载的长 TCC 曲线区间执行 `/fta graph build --tcc`，再用 `/fta graph info` 确认生成数量。使用 `/fta graph debugstick give`，持棍潜行右键方块核对附近锚点；潜行左键锚点附近方块，核对所属有名区间和两侧长度。直线、S 弯、发卡弯各覆盖一处。
2. 单车双向通过同一区间，再提高速度复测：自动点只更新最后经过的图节点，不推进交路索引；曲线再次靠近锚点方块时不能提前触发。保持列车在运行时单 tick 连续路径证明预算内。
3. 长车通过相邻道岔群时，检查自动点不会让授权停在容不下整列车的夹缝；后车接近时，车尾所在的子区间必须仍受保护。
4. 将测试车停在两个自动点之间，重启测试服并恢复占用：只凭旧站点标签不能伪造自动点经过记录，现场子区间仍阻塞后车；缺完整足迹证据时保持先停。车体驶离后再确认启动保护解除。
5. 设置有名区间封锁／临时封锁，核对调试棒的封锁来源、Graph API 合成边和路径查询一致；清除手动封锁或 TTL 到期后重新查询即可更新。待重建封锁仍须重走改动处才解除。
6. 使用 spark 对比自动点开启前后相同车数与线路的采样，重点观察越点检测和实际调度 tick；自动测试通过不能替代这项现场开销验证。

### 启动核验与诊断手动验证

1. 在隔离测试服完成两段不相连线路的 HERE build，等待 `/fta health status` 的核验中和未通过计数归零。确认手动封锁、TTL 和已有待重建封锁没有被核验清除。
2. 停服并备份 TCC 文件，只修改其中一段的控制点或曲线，重启。确认启动核验期间未授权，差异只封锁所属有名区间；另一段核验完成后可用。列表显示差异位置，旧自动点不再推进。
3. 只重建差异区间，等待核验通过；再重启确认新凭据可以解封，无需再次重建。局部构建未走到的旧问题仍封锁。
4. 用无 `geometry_json` 的旧数据库升级，确认迁移保留其他数据、旧图可供诊断但缺证据区间保持封锁；完整重建一次后恢复。旧待重建记录时间应显示未知，新编辑时间应跨重启保留。
5. 模拟几何读取失败或 TC ABI 不兼容，确认几何封锁保留；`/fta health status` 显示越点检测状态、计数与最近异常，日志提供明细查询命令。恢复依赖后重新启动并重建，不能通过清手动封锁解封。

### TCC 改轨手动验证

在测试服预建一条包含发卡弯、自定义轨道方块及多个自动点的线路：

1. 无车时开始拖动控制点，确认两层邻居涉及的有名区间立即显示待重建封锁；拖动中尝试 build，确认拒绝，结束后重建才解封。
2. 让列车取得该有名区间另一自动子区间的授权，再尝试修改，确认编辑被取消且列车占用没有被释放；无关线路仍能编辑和运行。
3. 建图中途改动已经探索过的曲线；分别验证 build、refresh、continue 与待激活候选均不发布旧结果，原有封锁保留。
4. 有占用时分别从玩家和控制台执行 TCC undo/reload，确认拒绝；清空占用后执行，确认图失效，重启后仍失效，重新建图后恢复。
5. 让列车正向、反向经过发卡弯，确认沿轨迹到达自动点之后才触发；换图后的第一个采样不应触发越点。
6. 两名玩家同时拖动同一控制点，第一人分别结束拖动、退出或取消选择，第二人保持拖动。确认 build 仍被拒绝，直到第二人也结束；随后重新建图才解封。
7. 仅在隔离测试服模拟存储不可用或失效标记写入失败，无占用时从玩家、控制台与 RCON 执行 TCC 改轨命令。确认命令被取消、轨道未改变且内存旧图已撤下；恢复存储后重试，确认先写入失效状态再执行，重启仍需重建。

## 区块加载约束（重要）

- HERE 构建沿轨道连通性“按需”异步加载相邻区块（不会无脑全图加载）；达到 `maxChunks` 会暂停并提示 pending chunk 数量，用 `/fta graph continue` 分批续跑
- ALL、refresh、extend 不加载区块：未加载区块视为不可达，可能漏扫节点与边；extend 遇到这种情况会因足迹不完整而拒绝

## Switcher 牌子提示

曾经提供“道岔附近缺少 switcher 牌子”的诊断提示，但在实际线网（尤其是平行轨道/装饰性轨道较多的场景）中误报成本过高，目前已移除该提示逻辑。

结论：`switcher` 牌子不再是必须项，可自由用于 TrainCarts 侧的行为控制或纯装饰；本插件不会因缺失而报警。

## 持久化与预热

成功构建后会写入存储快照：

- `rail_nodes`：节点牌子的当前状态（含 nodeType/坐标/元数据），建牌/拆牌增量同步
- `rail_snapshot_nodes`：最近一次建图时的节点（与 `rail_nodes` 同构，升级时两表都会补齐可空的 `door_direction` 列）。载入调度图用它建图，与 `rail_nodes` 比对得出建图后改过的牌子；旧库没有这张表的数据时，签名一致就补写一份
- `rail_pending_rebuild_cells`：待重建的位置（足迹方块）、关联节点与可空的 `first_seen`，来自 TCC 改轨与有交路在用的节点牌子变化，重启后照样只封锁这些地方（见下文"快照失效判断"）
- `rail_edges`：Node-to-Node 区间、距离与运营属性；`footprint_json` 保存逐边足迹（区间压过的轨道方块），启动时据此重建方块到区间的反向索引，车身实测覆盖、改轨定位与普通轨道旧区间采用都靠它，为空的区间没有足迹；新增可空 `geometry_json` 保存独立的版本化几何核验凭据（含采样位置和摘要），与稀疏联锁快照分开，不把它扩展为全线联锁目录
- `rail_interlocking_snapshots`：每世界一条已校验稀疏联锁快照，包含 coverage、Edge 签名、Zone 参与边与 Zone 局部检测方块
- `rail_edge_overrides`：区间运维覆盖（限速/临时限速/封锁等），不会被 build 覆盖
- `rail_graph_snapshots`：快照元信息（built_at/node_count/edge_count/node_signature）

插件启动时若存储就绪，会从快照预热到内存，`/fta graph info` 可直接查看。

旧数据库缺 `rail_edges.footprint_json` 列时启动自动补上（附加式，不 DROP 任何列），旧行读出为空，按没有足迹处理，重新建图后写入。缺少 sparse snapshot、快照损坏、格式不支持或 Edge 签名不匹配时，Node/Edge 图仍可预热用于诊断，但物理联锁目录按不完整加载并保持 fail-closed。当前构建、Paper API、BKCommonLib、TrainCarts 与 TCCoasters 统一使用 `1.21.10` / `1.21.10-v1`，并以 Java 21 编译；它们必须与生产服实际版本族一致。若现场 TrainCarts ABI 不匹配，现场恢复会捕获 `LinkageError`、回退 `STOP_FIRST` 并保持列车硬停，不会把半水合状态开放为运行授权。

联锁目录按世界的完整 Edge universe 校验 coverage。只要任一区间未被本次受支持的发现流程覆盖，所有预期区间都会额外申请同一个 `interlocking:incomplete:<worldId>` 保守资源；这会暂时串行化该世界的进路，但不会把未知覆盖误当成“没有平交冲突”。完成一次覆盖完整的 graph build 后，该 sentinel 会由精确的 pair-zone 资源取代。

启动/重载时，TrainCarts 当前完整车体只与 sparse Zone 局部方块匹配。普通轨道 cell 没有进入目录是正常 clear 结果；普通 EDGE/NODE 保护来自 Route/Node 与真实车长，不靠坐标反查。旧图或不完整 catalog 仍不足以证明不存在隐藏平交，恢复会保持 `STOP_FIRST`。升级后必须先安全停车，再从目标连通分量执行 `/fta graph build --here --loadChunks --maxChunks <足够覆盖整个连通分量的数量>`。不得使用 `--bfs`；全部节点 anchor 必须可解析，构建过程不得有 chunk 加载失败。若命中 chunk 上限，需按提示执行 `/fta graph continue`，直到状态明确报告完整完成。

快速刷新会把最终图中的 sparse catalog 按不完整发布（已测到的足迹保留，写库时不会被抹掉）；它只适合保守更新拓扑，不能恢复精确 pair-zone，也不能解除启动现场恢复的 `STOP_FIRST`。要恢复完整 coverage，必须使用上述 HERE 完整构建流程，不能使用 `refresh`。

合并规则：完整 build（覆盖整个连通分量）合并进旧图时逐边取足迹——本次重扫到的区间只认本次的证据，没重扫的沿用旧图；所有区间都有完整足迹才发布完整目录。同一区间两边都有时，完整 build 以本次为准（改道后边长变长也会跟上），局部 build 与 refresh 取较短的（walker 会跟着未挂牌道岔当时的扳向绕远，局部证据不足以推翻较短的旧长度）。局部 build、refresh 无法证明完整 Edge universe，即使足迹齐全也按不完整发布，但已测到的足迹保留在索引里、写库时不会被清空；`delete here` 同样保留剩余区间的足迹。重启时完整与否以持久化的联锁快照为准，不会因为足迹齐全被升成完整。refresh 与 extend 写库前会重新读节点表，期间有牌子增删或移动就放弃写入。

若新旧快照会改变列车实际申请的联锁资源投影，而占用管理器仍存在 active claims，build/refresh/delete here 会拒绝激活新快照并继续保留旧快照。请先安全停车并清空占用后再重试；系统不会在热切换时对 old/new 资源静默双写。extend 例外：它逐键核验受影响的旧资源，只要这些资源空闲就可以切换。

这道闸只看和这次切换有关的列车，被挡时报错里会写车名。占用资源不带世界，所以按列车判断，判不清的算有关：

- 占着新旧图里的节点或区间：有关（跨世界开过来、授权已伸进这张图的车靠这条挡住）。
- 只占着道岔、联锁这类冲突资源：看不出属于哪个世界，算有关。
- 占着的节点和区间都不在新旧图里：在别的世界，不挡。
- 旧图已撤下、范围读不全：无法判断，有占用就挡。

换图激活或交路缓存变化后，`RoutePathPrewarmer` 在后台线程（`GraphWorker`，名为 `FTA-graph-worker` 的单线程守护线程）把各交路相邻途经点之间的最短路先算好，填进 `RailGraphPathFinder` 按图实例记的表（含 `DYNAMIC` 候选股道；每张图至多预热记忆容量的一半），首轮信号周期不必在主线程现算。预热用的是与运行时查询同一个图对象（`RailGraphService#runtimeQueryGraph`，有运维覆盖时另预热一份不叠覆盖的底层图给 ETA）；图又换了就停下旧的一轮。没赶上的查询照旧同步搜索。

跨世界路网（`graph.cross-world: true` 时）只在快照版本、传送门连接变化或建网时生效的定时封锁到期时重建，没有定时封锁就不因时间重建。旧网“不比现状宽”（同一批图实例、此刻生效的封锁旧网都已封着、旧网的传送门边现在仍成立）时先继续用旧网、交后台重建，建好后按基准没变才换上；新加封锁、删连接、换图时同步重建。关闭跨世界时行为不变。

节点牌子的注册表、冲突检测、拆牌清理与 `rail_nodes` 增量同步细节，见：`docs/dev/node-sign-registry.md`。

构建完成后会自动触发一次路线可达性校验（仅针对当前世界内涉及到的路线），用于尽早发现“线路节点不连通”的问题；如需手动检查可使用 `/fta route validate`。

## 快照失效判断（node_signature）

为了避免“世界内节点牌子已变更，但仍在使用旧图”的问题，图快照引入了基于 `node_signature` 的失效判断：

- `/fta graph build` 时会把节点集合签名写入 `rail_graph_snapshots.node_signature`
- 建牌/拆牌时插件会对 `rail_nodes` 做增量同步（仅 waypoint/autostation/depot），并据此计算“当前节点签名”
- 若当前签名与快照签名不一致：旧图会被标记为失效，`/fta graph info` 会提示需要重建。旧图都继续供调度使用，只是程度不同：
  - 变化的节点都没有交路在用（途经点、停靠、DYNAMIC 范围、CRET/DSTY 目标、线路出车车库）时，只告警“建议重建”；期间列车经过旧图里没有的新节点牌子时不参与推进
  - 有交路在用、或节点换了位置时，只封锁变化处：
    - 拆掉或移走的牌子：与它相连的每条区间（属于有名区间时整段）；
    - 新放或移到的位置：附近 3 格内最近的足迹所在区间。
    - 封锁与 `edge block` 的效果相同，列车会停在前面，其余线路照常运行。被封锁的位置记为"待重建"写进库，`edge get` / `edge block list` / `/fta graph info` 都能看到。
  - 定位不到变化处（相连区间的足迹没进方块索引，或新位置可能落在这样的区间上）时，旧图移出内存，该世界调度在重建前拿不到图
  - 牌子按原文字放回原处，它引起的封锁随之撤销；重建重新走过变化处也会撤销
- 启动预热：按 `rail_snapshot_nodes` 建图（建图后拆掉的牌子仍在图里，相连区间不会被丢掉、线路不会被拆断），读回待重建的位置；签名不一致或有待重建的位置时按"失效但继续使用"载入。交路载入之后再核对一次：建图后改过、有交路在用的牌子补记为待重建，定位不到的整图失效
  - 旧库没有建图时的节点（升级前建的图）且签名不一致：无从知道改在哪里，仍整图失效，重建一次即可
  - 快照签名为"未同步"（写库失败过）时，库里的节点不可信，整图失效
- 有 `fetarute.graph.alert` 权限的玩家会收到失效与恢复告警，上线时也会被提醒；控制台记 WARN

当图处于 stale 状态时（内存快照被清空），如果你在 HERE 模式只重建某一个联通分量，命令会在需要时从 SQL 加载旧图作为 merge base，避免误删其他联通分量的数据。

实体寻路 switcher 改为条件 switcher 时也会清理其旧节点，但仅在本次编辑确实作废寻路牌子、另一面与同轨道上没有其他寻路 switcher、且轨道周围 ±1 涉及的区块都已加载时删除（不为此加载区块）；新建或编辑已有条件牌子不会删别的有效节点。取消的改牌事件不清理。switcher 的新建、一般拆除、其他类型改写与 TCC 虚拟牌子变更仍需 build；refresh 可补清只剩条件 switcher 的旧节点（extend 只提示）。

注意：该机制只覆盖“节点牌子集合变化”。轨道拓扑变化仍需运维自行决定何时重建。

## 清理与局部清理

- `/fta graph delete`：删除当前世界的内存快照 + SQL 快照（`rail_edges/rail_graph_snapshots`），并清空该世界的续跑缓存（不可恢复）
- `/fta graph delete --hard --confirm`：额外清空 `rail_nodes` 与 `rail_edge_overrides`（危险：会导致重启后 NodeId 冲突检测失效，除非你也清理/重建世界内牌子）
- `/fta graph delete here`：仅删除玩家附近所在的连通分量（通过“最近节点”定位），适合局部重建/排查

注意：清理前请确保没有正在运行的 build/continue 任务（命令会在检测到运行中时拒绝执行）。

## 图信息（/fta graph info）

`/fta graph info` 会输出当前世界内存快照的概要信息，便于诊断：

- builtAt（快照生成时间）
- 连通分量数量（components）
- 封锁边数量（blockedEdges）
- 孤立节点数量（isolatedNodes）
- 各 NodeType 数量（waypoint/station/depot/destination/switcher）
- switcher 来源拆分（来自 switcher 牌子 vs 自动分叉）
- 稀疏物理联锁 catalog（完整/不完整/不可用、covered/expected Edge、zone cell/multi-zone cell、精确联锁区数量）
- 最长的 10 条边（按 lengthBlocks 降序）

## 图查询（/fta graph query/path/component）

图查询命令用于“运维排障/线路验证”，依赖内存快照，因此请先完成一次 `/fta graph build`（若图处于 stale 状态，`/fta graph info` 会提示重建）。

补充：命令侧已适配交互与补全，便于运维快速定位问题。

- `/fta graph` 二级帮助为可点击条目（run/suggest），并按权限与 sender 类型过滤可用命令。
- `query/path/component` 的 nodeId 参数支持 Tab 补全（仅基于内存快照，最多返回 20 条候选；无快照时仅返回占位符）。
- 玩家端由于 Minecraft 命令解析限制，nodeId（含 `:`）建议使用引号包裹（Tab 补全也会返回带引号的候选）。

### 两点可达性（query）

- `/fta graph query "<from>" "<to>"`
  - 输出：hops（跳数）、distance_blocks（最短距离，blocks）、eta（估算）
  - ETA 计算：沿最短路逐段累计（按边限速优先，否则回退默认速度）
  - 默认寻径会绕开被封锁的区间（见下文 edge block）

默认速度来自 `config.yml`：

```yml
graph:
  default-speed-blocks-per-second: 8.0
  # 牌子节点寻找轨道锚点的半径（blocks）
  sign-anchor-search-radius: 6
  # switcher 节点寻找轨道锚点的半径（blocks）
  switcher-anchor-search-radius: 2
```

`default-speed-blocks-per-second` 用于“诊断估算”，建议按服务器实际列车运行速度调参。
锚点半径用于“牌子附近找轨道方块”的容错：站台/装饰距离较大时可适当增大。

### 区间限速/临时限速（edge speed）

区间限速属于“运维覆盖层”（`rail_edge_overrides`），不会被 `/fta graph build` 覆盖；命令支持直接边与“最短路批量”两种形态：

- 直接边（两节点必须相邻）：
  - `/fta graph edge speed set "<a>" "<b>" <speed>`
  - `/fta graph edge speed clear "<a>" "<b>"`
  - `/fta graph edge speed temp "<a>" "<b>" <speed> <ttl>`
  - `/fta graph edge speed temp-clear "<a>" "<b>"`
- 最短路批量：
  - `/fta graph edge speed path "<from>" "<to>" <speed> [--confirm]`
  - `/fta graph edge speed path temp "<from>" "<to>" <speed> <ttl> [--confirm]`
- 查看列表（管理）：
  - `/fta graph edge speed list [--node "<nodeId>"] [page]`

#### 速度单位（命令输入/展示）

约定 `1 block≈1m`，`20 tick = 1s`。内部与存储统一使用 blocks/s（bps），命令支持多单位输入：

- `bps`（blocks/s）：调度层内部单位
- `bpt`（blocks/tick）：TrainCarts 常用语境
- `kmh`/`km/h`/`kph`：人类直观单位

换算：

- `1 bps = 3.6 km/h`
- `1 bpt = 20 bps = 72 km/h`
- `km/h → bps = kmh / 3.6`
- `km/h → bpt = kmh / 72`
- `bps → km/h = bps * 3.6`
- `bpt → km/h = bpt * 72`

输入示例：`80kmh`、`80km/h`、`0.4bpt`、`8bps`（省略单位时默认视为 `kmh`）。

#### TTL 格式

TTL 支持 `s/m/h/d`，并支持组合（例如 `1h30m`）：`90s`、`1m`、`2h`、`1h30m`、`1d`。

#### ETA 与限速的关系

每条边的有效速度（blocks/s）按以下规则计算：

- `base = edge.baseSpeedLimit > 0 ? edge.baseSpeedLimit : graph.default-speed-blocks-per-second`
- `normal = override.speed_limit_bps ? override.speed_limit_bps : base`
- `effective = min(normal, override.temp_speed_limit_bps (若 TTL 仍有效))`

随后按边累计：`edgeSeconds = edge.lengthBlocks / effective`，整段 ETA 为各边之和。

### 临时限速别名（edge restrict）

`restrict` 是 `speed temp` 的语义化别名：用于表达“可通行但临时降速”的限制（TTL 到期自动失效）。

- 直接边：
  - `/fta graph edge restrict set "<a>" "<b>" <speed> <ttl>`
  - `/fta graph edge restrict clear "<a>" "<b>"`
- 最短路批量：
  - `/fta graph edge restrict path "<from>" "<to>" <speed> <ttl> [--confirm]`
- 查看列表（管理）：
  - `/fta graph edge restrict list [--node "<nodeId>"] [page]`

### 区间封锁（edge block）

封锁属于“不可通行”的运维控制（maintenance/事故/临时管制等）：被封锁的 edge 默认不允许寻径穿越。

- 直接边：
  - `/fta graph edge block set "<a>" "<b>"`（手动封锁，必须 clear）
  - `/fta graph edge block clear "<a>" "<b>"`（清除 manual + TTL）
  - `/fta graph edge block temp "<a>" "<b>" <ttl>`（TTL 封锁，到期自动失效）
  - `/fta graph edge block temp-clear "<a>" "<b>"`（仅清除 TTL）
- 最短路批量：
  - `/fta graph edge block path "<from>" "<to>" [--confirm]`
  - `/fta graph edge block path temp "<from>" "<to>" <ttl> [--confirm]`
- 查看列表（管理）：
  - `/fta graph edge block list [--node "<nodeId>"] [page]`

封锁生效规则：`effectiveBlocked = blocked_manual || (blocked_until != null && now < blocked_until)`。

待重建封锁（TCC 改轨、有交路在用的节点牌子变化）不写进 `rail_edge_overrides`，而是记在 `rail_pending_rebuild_cells`，运行时叠在覆盖上（见上文"TCC 改轨"与"快照失效判断"）：`edge block list` 在手动封锁之后另列，`edge block clear` 清不掉，重建改动处后自动解除。

### 快速查看区间状态（edge get）

用于运维快速查看某条区间或一条最短路上的“当前生效速度/限速/临时限速/封锁”等信息：

- 直接区间：`/fta graph edge get "<a>" "<b>"`（两节点必须相邻）
- 相邻区间：`/fta graph edge get adjacent "<nodeId>" [page]`
- 最短路区间详情：`/fta graph edge get path "<from>" "<to>" [page]`

输出中的 flags：`S`=存在长期限速（speed set），`R`=存在生效的临时限速（restrict/temp），`B`=区间被封锁（block）。

### 孤儿 overrides（orphan overrides）

当线路改造/节点改名后，可能出现“库里有 rail_edge_overrides，但当前图快照已不存在该边”的孤儿记录，可用以下命令排查与清理：

- `/fta graph edge overrides orphan list [--node "<nodeId>"] [page]`
- `/fta graph edge overrides orphan cleanup [--node "<nodeId>"] [--confirm]`

### 最短路径（path）

- `/fta graph path "<from>" "<to>" [page]`
  - 分页输出节点序列（每页 10 条）
  - 玩家端会把节点坐标做成可点击 `/tp x y z`，便于定位牌子/咽喉/道岔附近的轨道区域

注意：这里的坐标来自图快照记录的节点坐标（通常是牌子方块坐标），不保证一定落在轨道方块上，仅用于诊断定位。

等长平局（`RailGraphPathFinder`，控车、占用、ETA、编表共用）：先取区间数最少的，再按"从终点倒推取节点 ID 自然序最小的前驱"，
结果只取决于图内容，跨进程一致。区间数优先是为了剪刀渡线——直股一条区间，穿菱形三条，按轨道步数计长度时两者可以等长；
此前只比节点序，规划会穿菱形而实车走直股，菱形上的占用等不到"经过即释放"，一直挂到列车销毁。
区间数也相同时（例如会让环两股道）选哪条只为可复现，不表达运营偏好；要按语义选股道必须显式钉住途经节点。

### 连通分量统计（component）

- `/fta graph component "<nodeId>"`
  - 输出：seed 所在连通分量的 nodes/edges 数量，以及其中 blocked_edges 数量
  - 常用于排查“为什么两点不可达”：先确认是否在同一连通分量，再回到 build 的区块加载/漏扫问题

### 权限

- `fetarute.graph.query`：访问 query/path/component
- `fetarute.graph.edge`：访问 edge speed/restrict/block

## 常见问题：SWITCHER 节点异常增多

若你在旧版本中发现大量“莫名其妙的 SWITCHER”：

- 请确认 TrainCarts 的 `[train] tag` 牌子不会被当作 switcher（当前实现只识别 `[train] switcher`）
- 自动 switcher 已停用；若仍出现异常 SWITCHER，多数来自误放置的 switcher 牌子或旧快照残留

## 常见问题：拆牌后仍提示节点 ID 冲突

若你确认原牌子已经不存在，但重放同一个 `nodeId` 仍提示 conflict，通常原因是“非正常移除”导致注册表/存储残留（例如 WorldEdit/setblock、依附方块破坏的时序差异等）。

建议按以下步骤排查：

1) 开启调试：`config.yml` 中 `debug.enabled: true`，然后 `/fta reload`
2) 使用 conflict 提示中的坐标传送过去，确认该位置是否仍存在节点牌子
3) 若该位置区块此前未加载：先靠近/传送使其加载，再次尝试建牌触发自愈清理

## 快速写入节点牌子

若你已经摆好了牌子方块但不想手动输入长 nodeId，可对准该牌子后执行：

- `/fta graph sign set waypoint <nodeId>`
- `/fta graph sign set autostation <nodeId>`
- `/fta graph sign set depot <nodeId>`

该命令会把牌子前面写成 TrainCarts 格式（`[train]` + `action` + `nodeId`），随后即可用 `/fta graph build` 扫描并建图。

## 节点轨道关联与待激活图（2026-10-12）

真实牌子的锚点统一使用 TrainCarts `RailLookup.discoverRailPieceFromSign`，不按空间距离猜股道。
因此平行轨道附近的牌子即使离另一股道更近，也绑定 TC 认可的轨道；关联缺失或区块未加载时记录缺锚点，
不为此加载区块或换绑邻线。TCC 虚拟牌子继续通过轨道 `TrackedSign` API 扫描，节点记录以轨道坐标为锚点。
同一规则覆盖 build、HERE 起点、refresh、extend 与注册表构图，避免不同入口产生不同拓扑。

TCC 区间的长度是两个节点之间的实际路程。TC 只累计走完的轨道段，而 TCC 的节点段从前一连接的中点延伸到后一连接的中点，walker 从起点段出口出发、一进对端段就算到达，两头各漏半条连接；探索器沿路径把这两段补回来（`NodeSegmentDistance`，普通轨道不补）。TCC 牌子在列车进入节点段时就触发，比节点早最多半条连接，所以运行时的“到达”早于模型位置：向前的距离只会偏保守，车身释放由 `LiveBodyReleaseFloor` 按现场方块兜底。节点坐标经 TCC 读取，读不到时取路径上离方块中心最近的点。逐边足迹同样只算两个节点之间：节点段跨到节点另一侧的部分不算进本区间，否则相邻区间大段重合，会被编成物理联锁。出车、读车库编组和联挂到站都认虚拟牌子：注册表里的坐标就是轨道方块，牌子内容经 TrainCarts 从轨道上读。改动后已有的 TCC 区间要重建一次，时刻表也要重编；启动时发现区间比两端直线距离还短会告警。

零长度警告中的坐标是探索锚点，不是牌子方块坐标。TrainCarts walker 从 junction 端点开始，相邻轨道边界重合时累计几何距离可能为 0；
长度按 TC 累计的几何长度；跨过了轨道却不足 1 格时按 1 格计，相邻轨道正常记 1 格且不告警。不拿方块步数当下限：
原版斜线轨道每块只有约 0.707 格，按步数取大值会把斜线区间放大约 41%。
不同节点真正共享同一锚点时才告警并按最少 1 格保留，不能因此删除边。
不同股道出现同坐标时应核对 TC 关联与锚点索引，不能直接要求玩家移动牌子。debug stick/query/path
查询的是当前生效图；警告来自本次探索，而被占用保护拒绝发布后，诊断仍会显示旧图的结果。

物理联锁投影变化且仍有占用 claim 时，保持旧内存与 SQL 快照生效，将**合并后的完整候选**原子保存到
`plugins/FetaruteTCAddon/pending-graphs/<worldUUID>.json`，包含节点、区间拓扑、稀疏联锁快照与逐边足迹。
格式 v3 保存逐边足迹：激活时随边写入 SQL（`replaceWorld` 整世界重写，缺了足迹会把库里的旧足迹一并清掉），
重启读回后同样重建 cell → edge 索引。v2 缓存仍可读取，但不带逐边足迹；
依赖完整逐边 cell 证据的保护对这类候选继续保守保留，不从缺失索引推断可以释放。
v3 在文件开头写节点数、区间数与构建时间，`/fta graph status` 只流式读这几项，不解码拓扑与联锁、不建图；没有计数的旧缓存退回读整份。
`/fta graph activate` 在占用安全释放后重试，复用既有激活保护及先 SQL 后内存顺序；仍被拦下时候选原样保留、不重写。
存储未就绪时 activate 提示存储问题，不报成被占用拦下。

被拦下时候选的基线（生效图版本与节点签名）当场在主线程取：节点表只在主线程改，晚取会把拦下之后的改牌算进基线，旧候选就可能覆盖这些改动。
整图 JSON 序列化与写盘交给后台线程，命令先回“调度图未切换”，保存成功或失败再另行提示。
同一世界只有最近交出的那份落盘：落盘前在存储的锁内核对编号，被更新的保存或者激活成功、全量 delete 的清理取代时丢弃，不会在清理之后再写出旧候选。
缓存可跨重启读取，每世界保留最新一份；新图成功激活或全量 delete 后清理。候选基线的生效图版本或节点签名
变化时拒绝激活，要求重新构建，避免覆盖等待期间的增量建牌/拆牌或后来发布的图。坏缓存同样拒绝激活。
基线时间按 SQL 的毫秒精度比较，内存纳秒时间经数据库重载后仍视为同一版本。

HERE 分批构建的 continue 缓存仍仅在内存中保存；被占用阻止激活时保留当前续跑状态，可选择继续探索再发布。
完整候选缓存并不保存轨道探索队列，重启后只能激活已算出的结果。

手动验证：有 active claim 时建图确认旧图仍生效；检查 status 候选计数；正常释放占用后 activate，
核对 debug stick 与新 built_at。另测重启后 activate，以及等待期间改牌后旧候选拒绝发布。
