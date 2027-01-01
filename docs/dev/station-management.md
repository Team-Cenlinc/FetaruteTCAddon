# 站点主数据管理（/fta station）

站点（Station）承载 PIDS/信息屏/停站表解析需要的“可读名称”等主数据。本插件提供 `/fta station` 用于维护站点名称、图节点绑定与可选坐标。

## 显示名约定

- `Station.name` 作为显示名（PIDS/信息屏默认展示）。
- 若由图构建自动创建，`name` 默认等于站点 `code`，可再用 `--name` 覆盖。

## 常用命令

### 列表

`/fta station list <company> <operator>`

### 查看详情

`/fta station info <company> <operator> <station>`

### 清理无用站点（dump）

当线路/牌子已撤销，但数据库残留 Station 记录时，可用 dump 做清理：

`/fta station dump <company> <operator> [--confirm]`

判定为“可清理”的站点需同时满足：

- 不再被任何 RouteStop（stationId）引用；
- 在已加载世界的 `rail_nodes` 中也未发现对应的站点节点（`WaypointKind.STATION`）。

### 删除单个站点（delete）

`/fta station delete <company> <operator> <station> [--confirm]`

- 站点仍被任何交路停靠点引用时拒绝删除，并列出 `运营商/线路/交路#序号`；须先修改相关交路的停靠表。「引用」与车站目录解析停靠点的口径一致：绑定的 stationId（按车站代码定义的停靠点）、节点写法（`SURN:S:PTK:1` 站台或咽喉）、`DYNAMIC:` 写法，以及该站 `--node` 绑定的图节点，任一命中即算；也扫描其他运营商的直通交路。
- 不带 `--confirm` 时只预览：列出该站所在的车站组，确认删除后成员关系随之移除（发出车站组成员移除事件）。
- 已加载世界的 `rail_nodes` 中仍有同运营商、同车站代码的 STATION 节点时允许删除，但会提示下次 `/fta graph build` 将按牌子重建站点记录（名称恢复为车站代码）；要彻底删除须先拆除牌子。
- 某个世界的 `rail_nodes` 读取失败时不当作没有牌子：提示牌子检查不完整，并在控制台记 WARN。
- 按运营商代码与车站代码绑定该站的站台屏、站台公告与待派叫车（没有外键）不阻止删除，但预览与删除后都会提示数量，须另行调整。
- 影响评估要扫全部线路的停靠表，放在异步线程执行，提示、车站目录刷新与车站组通知回到主线程；删除事务失败时提示原因，不刷新目录。

### 修改主数据

`/fta station set <company> <operator> <station> [flags...]`

可用 flags：

- `--name "<name>"`：设置站点名称（显示名）。
- `--secondary "<secondaryName>"`：设置第二语言名称（可选）。
- `--secondary-clear`：清空第二语言名称。
- `--node <nodeId>`：设置绑定的图节点（`graph_node_id`），用于把站点映射到运行图节点。
- `--node-clear`：清空图节点绑定。
- `--here`：将站点位置设置为玩家当前位置（world + x/y/z/yaw/pitch）。
- `--location-clear`：清空站点位置（world/location）。

## 权限与校验

- 命令会检查公司管理权限：公司 Owner/Manager 或 `fetarute.admin` 才能执行 `set`/`dump`/`delete`。
- `list/info` 需要具备公司读取权限（公司成员或管理员）。

## 自动创建（graph build）

执行 `/fta graph build` 后，会异步扫描构建结果中的站点类节点（`WaypointKind.STATION`），并自动创建/补全 Station 记录：

- 新建时默认 `name=code`（可后续用 `/fta station set --name` 修改）
- 不覆盖既有 name/secondary，仅补全缺失的 `graph_node_id` / `world` / `location`

## 车站组（/fta station group）

车站组是乘客视角的一座换乘站，成员是车站记录，可以跨运营商、跨公司（例如 FTA 的 SL 线车站与 SURC 的车站位于同一处）。

- 同一运营商、同一站码的不同股道本来就是同一站，**无需**建组；车站组只用于把不同的车站记录归为同一换乘站。
- 每个车站最多隶属于一个车站组。
- 每个成员标注换乘方式：`SAME_PLATFORM` 同台换乘、`IN_STATION` 站内换乘（默认）、`OUT_OF_STATION` 出站换乘；可选填写步行秒数。
- 组代码在所属公司内唯一（不区分大小写）。多家公司存在同代码的组时，以 `公司代码:组代码` 指定；运营商代码全服唯一，旧库重码时可写成 `公司代码:运营商代码`。按代码未命中时也接受 UUID。

### 命令

| 命令 | 说明 |
|------|------|
| `/fta station group create <company> <code> <name> [secondaryName]` | 创建车站组，归属 `<company>` |
| `/fta station group set <groupCode> [--name 名称] [--secondary 副名\|--secondary-clear]` | 更新组名或副名。省略的字段保持原值，清除副名不能与设置副名同时使用。组代码、成员、场标和换乘时间保持不变 |
| `/fta station group add <groupCode> <operator> <stationCode> [SAME_PLATFORM\|IN_STATION\|OUT_OF_STATION] [walkSecs]` | 加入成员；车站已在本组时更新换乘方式与步行秒数（保留原排序）。新成员排在已有成员之后 |
| `/fta station group badge <groupCode> <operator> <stationCode> <单字或->` | 设置该成员的 [PIDS 场标](pids-style.md#给枢纽的成员站设单字场标)，传 `-` 清除。Tab 列出公司与运营商名称中的单字 |
| `/fta station group remove <groupCode> <operator> <stationCode>` | 移除成员 |
| `/fta station group info <groupCode>` | 列出成员及其场标、各成员的停靠线路与换乘方式 |
| `/fta station group list [company]` | 列出车站组；不指定公司时列出有读取权限的全部公司 |
| `/fta station group delete <groupCode> --confirm` | 删除车站组，成员一并移除 |

中文和带冒号的参数可直接输入，名称中有空格时用英文双引号包住整个参数。原来带引号的写法仍可用。

```text
/fta station group set DPB-Hub --name 深湾枢纽 --secondary "Deep Bay Hub"
/fta station group set DPB-Hub --secondary-clear
/fta station group badge DPB-Hub 31 DPB 北
```

`add` 的运营商未写公司前缀时，优先匹配车站组所属公司的运营商。

### 权限

- 车站组属于创建时指定的公司；`create`、`set`、`add`、`delete` 需要该公司的管理权限（Owner/Manager 或 `fetarute.admin`）。
- 将**其他公司**的车站加入车站组：当前要求操作者同时具备两家公司的管理权限，否则拒绝，并提示需联系对方公司管理员办理。邀请与确认流程尚未开放。
- `badge` 和 `remove` 需要车站组所属公司的管理权限。场标保存在成员关系上，修改换乘信息时保留，离组时一并删除。同组不能重复使用一个场标（字母忽略大小写），不同组可复用。在同一事务中检查本组成员并更新，冲突会返回占用场标的成员站，不覆盖原值。
- `info`、`list`：需要车站组所属公司的读取权限。

### 数据与联动

- 数据表：`fta_station_groups`（组）与 `fta_station_group_members`（成员，`station_id` 全局唯一），见 [schema 设计](../design/company-management-schema.md)。
- 删除公司、运营商、车站或车站组时，相关成员与车站组由仓库在同一事务内显式删除，不依赖数据库外键级联。
- 车站组、车站、线路、运营商的改动会立即刷新车站目录（内存索引）：公开 API 的 `StationApi#linesServing`、`findGroupOfNode` 等查询随即返回新数据，`FetaruteApi#dataRevision()` 递增；车站组变化还会在下一 tick 发出 `StationGroupChangedEvent`。详见 [公开 API](api.md) 的“车站组与停靠线路”一节。
- 停靠线路只统计 `STOP` 与 `TERMINATE`，DYNAMIC 停靠计入其所在车站；出库、回库、运营各阶段的交路均计入。
