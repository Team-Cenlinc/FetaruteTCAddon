# 节点牌子注册表与增量同步

本文描述 `waypoint` / `autostation` / `depot` 三类节点牌子的注册表（Registry）、冲突检测、拆牌清理，以及 `rail_nodes` 的持久化策略。

## 目标与边界

- 目标：把“节点牌子”稳定抽象为 `Node`，供调度层与 `/fta graph` 建图/诊断使用。
- 边界：这里只同步节点（`rail_nodes`）。区间距离/边（`rail_edges`）仍需要运维执行 `/fta graph build` 刷新。

## 节点 ID 与运营商代码

牌面只写节点 ID，例如 `SURN:S:X:1`。首段 `SURN` 按文本解析，`waypoint_operator` 保存该文本，节点不存公司或运营商 UUID。放置和编辑时无需先注册运营商，也不检查建牌人的公司身份。节点格式、重复 ID、建牌权限和领地保护仍生效。

全服唯一性由运营商注册和[改码命令](../design/company-management-commands.md)保证。注册和改码时保留 `AUTO`、`PORTAL`、`SWITCHER` 和 `DYNAMIC`，建牌时无需查询运营商。建图后的站点自动补全只为能查到唯一运营商的车站创建或更新站点资料，不给牌子添加归属。

## 保留前缀 AUTO

`AUTO:` 开头的节点 ID 由建图自动生成（自动闭塞点，见 `docs/dev/graph-build.md`「自动闭塞点」）。牌子解析会拒绝这个前缀，运营商代码不能取 `AUTO`。

## 建牌（注册）

当你放置/编辑一个符合 TrainCarts 牌子格式的节点牌子时（`[train]`/`[cart]` + `waypoint/autostation/depot` + `nodeId`）：

1) 解析：从牌子第 3/4 行解析 `nodeId`
   - Depot 牌子第 4 行可填写 TrainCarts 的 spawn pattern（例如 `4m`），仅供 `/fta depot spawn` 默认读取，不参与 `nodeId` 解析。
   - AutoStation 牌子第 4 行可填写开门方向（`N/E/S/W/NE/NW/SE/SW/BOTH/NONE`），仅供停站开门逻辑使用，不参与 `nodeId` 解析。
   - AutoStation 行为细节见：`docs/dev/autostation.md`
2) 冲突检测：同一个 `nodeId` 不允许被多个方块位置占用
   - 冲突时会显示已占用的位置，并取消本次写入（牌子内容不会被改成“看起来有效但未注册”的状态）
3) 写入：
   - 内存注册表：`SignNodeRegistry`（按 `world + x,y,z` 键控）
   - 存储增量：`rail_nodes`（`upsert`）

## 拆牌（清理）

拆牌清理同时覆盖“TrainCarts destroy 回调”和“玩家拆方块”的两条链路：

- **TrainCarts destroy（首选）**：当牌子被正常移除时，TrainCarts 会回调 `SignAction#destroy()`，插件清理注册表并执行 `rail_nodes` 删除。
- **BlockBreakEvent 兜底**：监听 `BlockBreakEvent(MONITOR, ignoreCancelled=true)`，只在真正破坏成功后清理：
  - 玩家直接打掉牌子本体：按方块坐标命中注册表 → 清理
  - 玩家打掉“依附方块”导致牌子掉落：扫描相邻可能依附的牌子方块 → 清理

另外：TrainCarts 在拆牌时会先读一次 `getRailDestinationName()` 再调用 `destroy()` 清缓存，因此 `getRailDestinationName()` 必须在注册表缺失时也能从牌子文本回退解析。

## TCC 节点牌子

TCC 节点上的牌子是虚拟牌子，没有牌子方块，注册表与 `rail_nodes` 按节点所在的轨道方块记。由此多了几条规则：

- **一格一个节点**：注册表一格只存一条。同一轨道方块上已有别的节点时，新牌子被拒绝并提示；节点牌子换了 ID，旧记录在新 ID 的冲突检查通过后才清掉，同一 ID 只改内容（例如开门方向）直接覆盖。
- **冲突自愈认虚拟牌子**：别处建同 ID 的牌子时，旧位置不是牌子方块不等于已拆。先经 TrainCarts 查这个轨道方块上有没有这个节点的虚拟牌子，有就是真冲突；查询失败时也按还在算，不删记录。
- **拆牌清理**：TCC 摘牌、删节点不触发 `SignAction#destroy()`。`TccNodeSignListener` 在节点变化后的下一 tick 按现状核对：节点所在轨道方块的注册记录，轨道上已没有这个节点的牌子（真实或虚拟）就清掉注册表与 `rail_nodes`。
- **未覆盖**：节点搬到别的轨道方块时，注册记录留在旧位置，重建调度图时按实地牌子重写。

### /fta node

给 TCC 编辑器里选中的节点写牌子，权限 `fetarute.graph.sign`，未安装 TCC 时只提示。真实牌子仍用 `/fta graph sign set`。

- `/fta node set autostation <nodeId> <开门方向>`：开门方向必填，写错直接拒绝（手写牌子写错只是不开门）。
- `/fta node set waypoint <nodeId>`
- `/fta node set depot <nodeId> [spawnPattern]`
- `/fta node set stopmark <car:…> [door:…]`：可一次写多个选中节点。
- `/fta node set switcher`：给选中节点里的分岔节点（连着三条及以上轨道）写寻路道岔牌子 `[+train] switcher`（第三、四行空，TrainCarts 按列车目的地扳道岔）。可一次选一片：不是分岔的节点跳过；已有写了条件或 tag 的道岔牌子、或牌头不是 `[train]`/`[+train]` 的寻路道岔牌子（`[!train]` 反相红石、`[cart]` 逐车厢触发、限方向等）的节点不动，也不另加；已有 `[train]` 寻路道岔牌子换成常开牌头。
- `/fta node info`：列出选中节点上的牌子，标出已注册的那块。
- `/fta node clear`：摘掉选中节点上的 FTA 牌子，其余牌子不动。道岔牌子是 TrainCarts 的牌子，`clear` 不摘，免得改站点牌子时顺手把道岔摘掉；要摘用 TCC 自己的改牌。

TCC 节点搬到别的轨道方块时没有事件能清旧位置：重建调度图拿到实地位置后，把这个节点留在别处的注册记录清掉。

TC 在车头进入节点段时就发牌子事件，离节点可能还有半条连接：调度监听和车站牌子收到事件后先排着，车头走到节点才处理（详见 `docs/dev/runtime-dispatch.md`「TCC 轨道上的牌子」）。TCC 轨道上的实体牌子也一样。

调试棒、限速棒和运行图编辑书都沿视线找节点：TCC 轨道悬在空中，点击事件拿不到它，准星对准节点所在的轨道方块就能选中（6 格内，碰到实体方块或点中的方块为止，选不到它们后面的节点）。轨道中段不算，要对准节点。紧跟着的连发事件只算一次。

命令写出的牌子牌头一律是 `[+train]`（常开，不依赖红石），`/fta graph sign` 和自动闭塞点的假牌子也一样。先前写成 `[train]` 的节点，重跑同一条 `set` 会换成 `[+train]`。

规则：

- 节点牌子只能选中一个节点，节点 ID 不可重复。
- 校验用手写牌子的同一套解析。节点上已有同类牌子时替换（红石通道保留），其余牌子不动；已有多块同类牌子时分不清换哪块，拒绝并提示先 `clear`。
- 写入走 TCC 的改牌流程：TCC 权限、粒子和撤销记录都和手动加牌一样。只改牌子不算改轨，有车占用也能写，也不封锁区间（见 `docs/dev/graph-build.md`「TCC 改轨」）；节点牌子的变化走节点牌子同步，和实体牌子一样，新节点在重建后才进图。
- 带 TCC 动画的节点拒绝：动画状态里另存着牌子，只改当前的会被动画切回去。

## 非正常移除（WorldEdit / setblock 等）

WorldEdit、命令替换方块等场景可能不会触发 `destroy/BlockBreakEvent`，造成 **注册表/DB 残留**，进而出现“牌子已不在，但重放仍提示 conflict”。

为降低运维成本，插件在“发生冲突的建牌”时会做一次轻量自愈：

- 仅当冲突位置在 **同一世界** 且其所在 **chunk 已加载** 时，验证旧位置方块：
  - 若旧位置已不是节点牌子：自动清理残留（注册表 + `rail_nodes`），然后允许新牌子注册
  - 若旧位置仍是节点牌子但 `nodeId` 已改变：自动修复旧位置记录（更新注册表 + `rail_nodes`），解除对旧 `nodeId` 的占用
- 不会主动加载区块：避免因为一次建牌触发大量区块加载导致卡服

## 与调度图（RailGraph）快照的关系

- 建牌/拆牌会对 `rail_nodes` 做增量同步，并据此计算节点集合签名（`node_signature`），用于标记 `RailGraph` 快照是否 stale。
- 当 `node_signature` 不一致时，图标为 stale（`/fta graph info` 会提示），但旧图继续供调度使用：变化的节点没有交路在用时只告警；有交路在用或换了位置时只封锁变化处的区间（记为待重建，写进 `rail_pending_rebuild_cells`）；定位不到变化处时才清空内存中的图快照。按原文字把牌子放回原处会撤销它引起的封锁。规则详见 `docs/dev/graph-build.md`「快照失效判断」。
- 在 stale 状态下执行 HERE build：命令会优先从存储加载旧图作为 merge base，避免只重建一个联通分量却误删其他分量。

## 运维排查建议

1) 打开调试日志：`config.yml` 中 `debug.enabled: true`，然后 `/fta reload`
2) 复现 conflict 时优先看提示里的位置，确认“占用方块”是否真的仍存在节点牌子
3) 若冲突位置区块未加载：先传送/靠近使其加载，再重试建牌触发自愈

## 手工测试清单

- 正常放置 → 正常打掉牌子本体 → 立刻重放同 `nodeId` 应可注册
- 墙牌/挂牌：打掉依附方块让牌子掉落 → 重放同 `nodeId` 应可注册
- WorldEdit/setblock 删除：在冲突位置 chunk 已加载时，重放同 `nodeId` 应触发自愈并放行
- 改牌文本：把同一块牌子从 `nodeId=A` 改成 `nodeId=B`，应释放 `A`；改成已存在的 `nodeId` 应提示 conflict 且本次写入被取消
