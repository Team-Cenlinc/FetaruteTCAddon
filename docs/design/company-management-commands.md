# 公司管理命令/操作草案

本表列出计划实现的 `/fta` 子命令，方便对应 DAO 层的读写需求。所有命令默认通过 CloudSimpleHandler 注册，同时在 `FtaRootCommand` 下暴露 Tab 补全。`<code>` 参数均指人类可读 ID，若用户输入 UUID 则同样可解析。

## 约定
- `role` 列指调用者需要具备的最小权限（插件权限节点或成员角色）。`ADMIN` 指拥有 `fetarute.admin` 的全局管理员。
- `DAO` 列标记将调用的仓库接口，便于梳理需要实现的存储操作。
- 多数命令在执行前需通过 `PlayerIdentityService` 确认/创建玩家身份。

## Company 级命令
| 命令 | 说明 | 所需角色/权限 | DAO 交互 |
| --- | --- | --- | --- |
| `/fta company create <code> <name> [secondaryName]` | 创建公司，调用者自动成为 OWNER，余额为 0 | 玩家自身 + `fetarute.company.create` | `PlayerIdentityRepository`, `CompanyRepository`, `CompanyMemberRepository` |
| `/fta company list [--owner <identity>]` | 列出玩家拥有/加入的公司 | PLAYER | `CompanyRepository`, `CompanyMemberRepository` |
| `/fta company info <company>` | 查看公司详情、成员、运营商统计 | 成员或 ADMIN | 所有仓库只读 |
| `/fta company rename <company> <name> [secondaryName]` | 更新显示名 | OWNER/MANAGER | `CompanyRepository.save` |
| `/fta company transfer <company> <player>` | 变更 OWNER，自动调整成员角色 | OWNER 或 ADMIN | `CompanyRepository.save`, `CompanyMemberRepository` |
| `/fta company delete <company>` | 解散公司（软删除 status=DELETED） | OWNER + 确认 | `CompanyRepository.save`, 可能触发级联 |
| `/fta company balance deposit/withdraw <company> <amount>` | 财务操作，预留给 Vault 集成 | FINANCE/ADMIN | 未来 `CompanyAccountsRepo` |
| `/fta company admin list` | 查看所有公司（含 DELETED） | ADMIN (`fetarute.admin`) | `CompanyRepository.listAll` |
| `/fta company admin restore <company>` | 把 status=DELETED 的公司恢复为 ACTIVE | ADMIN | `CompanyRepository.save` |
| `/fta company admin purge <company>` | 永久删除公司及所有子实体（危险操作） | ADMIN + 二次确认 | `CompanyRepository.delete` |
| `/fta company admin takeover <company>` | 将自己设为临时 OWNER（用于无人托管的公司） | ADMIN | `CompanyRepository.save`, `CompanyMemberRepository.save` |

## Company 成员管理
| 命令 | 说明 | 角色 | DAO |
| --- | --- | --- | --- |
| `/fta company member invite <company> <player> [role...]` | 发送成员邀请（需对方确认），默认 STAFF | OWNER/MANAGER | `CompanyMemberInviteRepository.save` |
| `/fta company member accept <company>` | 接受邀请并加入公司 | PLAYER | `CompanyMemberInviteRepository.find/delete`, `CompanyMemberRepository.save` |
| `/fta company member decline <company>` | 拒绝邀请 | PLAYER | `CompanyMemberInviteRepository.find/delete` |
| `/fta company member invites` | 列出待处理邀请 | PLAYER | `CompanyMemberInviteRepository.listInvites` |
| `/fta company member setroles <company> <player> <role...>` | 设置玩家多角色列表 | OWNER/MANAGER | `CompanyMemberRepository.save` |
| `/fta company member remove <company> <player>` | 移除成员 | OWNER/MANAGER 或 SELF | `CompanyMemberRepository.delete` |
| `/fta company member list <company>` | 列出成员与角色 | 成员 | `CompanyMemberRepository.listMembers` |

## Operator 命令
| 命令 | 说明 | 角色 | DAO |
| --- | --- | --- | --- |
| `/fta operator create <company> <code> <name> [secondary]` | 创建运营商，代码全服唯一且不分大小写，格式与改码一致（如 SURN） | OWNER/MANAGER | `OperatorRepository.save` |
| `/fta operator list <company>` | 列出公司内所有运营商 | 成员 | `OperatorRepository.listByCompany` |
| `/fta operator set <company> <operator> [--name ... --color ... --priority <n>]` | 更新运营商属性 | OWNER/MANAGER | `OperatorRepository.save` |
| `/fta operator recode <company> <operator> <newCode> [--confirm]` | 预览并改运营商代码，同步节点牌、交路、PIDS、时刻表、叫车及历史引用 | OWNER，涉及其他公司仅限 `fetarute.admin` | `OperatorRenameService` |
| `/fta operator delete <company> <operator> --confirm` | 删除运营商，级联线路/站点/Route | OWNER/MANAGER + 确认 | `OperatorRepository.delete` |

### 改运营商代码

运营商代码全服唯一，显示名可重复。用 `/fta operator set <company> <operator> --name "<name>"` 修改显示名，用 `/fta operator recode` 修改代码。公司和运营商参数也接受 UUID。

例如把 A 公司名下的 SURN 改为 NTR，由同一名玩家先后执行以下命令。

```text
/fta operator recode A SURN NTR
/fta operator recode A SURN NTR --confirm
```

1. 先备份世界和数据库，核实节点登记完整，暂停相关自动发车，等在途车、计划票、折返交接和 CBTC 共享区间出清，相关站长、信号员与列检员下岗。已发布时刻表可保留，未派出的叫车与加开无需取消。避免同时编表、编辑交路、改牌或建图。共享数据库的其他服务器也应暂停相关写入，恢复前重载各服缓存。大型路网宜安排维护窗口，改牌和提交在主线程执行。
2. 所属公司 OWNER 或管理员先执行第一条。新代码全服唯一，不分大小写，允许 1–64 个 ASCII 字母、数字、下划线或短横线。保留完整代码 `AUTO`、`PORTAL`、`SWITCHER`、`DYNAMIC`，仍可使用 `DYNAMIC1`。预览只读，列出节点牌、停靠表、站点、车库池、列检车库登记、本服回库股道、PIDS 屏幕和公告、时刻表、待派单、历史记录与分量限速的变动数量。跨公司直通交路或别家公司引用该运营商节点时，仅管理员可确认。MANAGER 无权改码。
3. 核对后点击提示填入确认命令，或在 3 分钟内执行第二条。每人保留最近一次可用预览，确认时复核原运营商、目标代码、权限和清单。只在确认后分批加载牌子区块，请保持在线。世界未加载、登记与实物不符、保护检查失败、TCC 节点上锁或含动画、目标节点 ID 已占用时中止。
4. 改码后在每个受影响世界先执行 `/fta graph refresh`，按最新登记移除旧码节点。刷新成功后再沿相关轨道执行 `/fta graph build`，恢复联锁覆盖。直接 build 会合并旧快照，可能把同一股道的新旧两条边一起写回，导致联锁拒绝放行。核对 `/fta route validate`、TC 下一跳、出入库和直通换线，检查时刻表的计划股道、站牌和待派单后再恢复运营。

**节点牌**　牌面 ID 的首段就是运营商代码。建牌和编辑时无需绑定公司或运营商，也不要求建牌人是公司成员。改码会更新所有首段匹配的已登记节点和相应的直通交路引用。例如 `SURN:S:X:1` 会随 `SURN` 改码，`SURN2:S:X:1` 保持不变。

**旧库兼容**　旧库中唯一的非 ASCII 代码仍可读取并改成新代码。PIDS 转大写后重合的代码（如 `ß` 与 `SS`）按重码处理。原代码与保留字冲突时也会拦截自动改码。

**旧库重码**　如果启动日志提示「运营商代码全服冲突」，同一代码的引用无法安全区分。即使指定公司和运营商 UUID，`recode` 也会在扫描牌子前拒绝该代码。需先在维护窗口核对和处理旧库冲突，避免直接删除运营商导致业务数据级联删除。

**自动迁移范围**　保留 UUID 和名称，按 `rail_nodes` 登记的世界和坐标核对实体牌正反面及 TCC 虚拟牌，修改 Waypoint（含咽喉）、AutoStation、Depot 的运营商段。同步当前节点、相关边的人工覆盖、站点绑定与存车线池、线路车库池、常规与一次性交路停靠表以及 `CHANGE`、`DYNAMIC`、`CRET`、`DSTY`。已建图快照保留作差异比对。节点和停靠表在同一事务内批量更新，逐项核对影响行数。所有数据库变更使用同一事务，失败时逆序尝试恢复已写牌面。世界存档和 SQL 不能共同原子提交，遇到进程中断或恢复告警须按日志逐块核查。

#### 运营商代码引用清单

| 数据 | 改码处理 |
| --- | --- |
| [列检](../dev/inspector.md) | 同一事务变更各服 SQL 整库和单股道登记，逐服校验版本。本服 `config.yml` 的 `inspector.return-tracks` 只换命中股道的运营商段，写入前备份为 `config.yml.bak`。确认后若写牌或事务失败，按原文恢复。其他服务器的本地白名单须分别核对。 |
| 直通交路 | 按公司及运营商核对 `timetable_create_route` 和 `timetable_return_route` 四段路径，仅替换运营商段。别家运营交路引用本公司的出入库交路时也需管理员。 |
| [时刻表](../dev/timetable.md) | 处理草稿、已发布和归档记录中的交路节点、计划股道、车辆交路首尾车库及邻表显示路径。保留发布状态、时刻、车次、车型、加解编关系和邻表基线版本。 |
| [待派叫车与加开](../dev/player-call.md) | 分别迁移上车站、方向终点和加开车库，更新本服队列、折返票标签、生成点和锁定股道。原编号、计划时刻、超时起点与车型保留。 |
| [旅行护照](../dev/passport.md)和岗位 | 按公司迁移站、线与运营商印章。站长、信号员历史明细按运营商代码迁移。保留累计进度与成绩。若本服成就配置指定了线路白名单，备份并同步更新。 |
| 图和限速 | 分量键是分量内字典序最小的节点名。按改名后的顺序重算，保留速度和生效记录。旧图节点、边、联锁快照与待重建封锁保留作一致性比对，建图后刷新。切勿手改快照签名或实占日志。 |
| UUID 与局部码 | 公司、线路、站点、车站组、控制区、时刻表计划和编组方案的 UUID 关系保留。单独的站码、线码、交路码、经由站列表和班次号不变。 |

**另行核查**　未登记的牌子、原生 TC destination、玩家手里的旧书、既有导出、其他服务器的配置及自由文本不作全文替换。新领的编组方案书和时刻表计划书用运营商 UUID 定位。改码后重新取交路编辑书，避免用旧书再次覆盖停靠表。停运期间注意待派单仍按原时刻计时。

#### PIDS 屏幕与公告

地图物品按屏幕 UUID 找数据，改码只更新数据库和内存里的绑定，无需拆装屏幕或加载展示框所在区块。屏幕与公告的原记录参与确认校验，预览后重新配置过受影响的屏幕或公告时要重新预览。写牌失败时，屏幕和公告与运营商、交路一起回滚。

- 车站屏和仅绑运营商的屏保留原布局、控制区、工位、站台、外观与模式。轮播顺序保留，线路过滤只换 `运营商:线路` 的前缀。若同一屏已引用目标代码，先核对绑定再改码。
- 轮播或线路筛选涉及其他公司的屏幕须由管理员确认。
- 公告按发布公司 UUID 和原运营商代码迁移，包含未开始与已结束的公告。保留内容版本，标题、正文、时间范围和站线筛选不变。
- 提交后 `PidsService` 更新屏幕和公告的内存记录，清除到发、取消、线路状态及运营商补全缓存，并立即安排异步重建名称目录。目录就绪前可能短暂显示代码。无需执行 `/fta reload`。

## Line 命令
| 命令 | 说明 | 角色 | DAO |
| --- | --- | --- | --- |
| `/fta line create <operator> <code> <name>` | 新建线路（1号线等） | OWNER/MANAGER | `LineRepository.save` |
| `/fta line set <line> [--name --secondary --service-type --color --status --freq <sec>]` | 更新线路属性 | OWNER/MANAGER | `LineRepository.save` |
| `/fta line recode <company> <operator> <line> <newCode> [--confirm]` | 预览并修改本运营商下的线路代码 | OWNER 或管理员 | `ServiceRecode` |
| `/fta line list <operator>` | 查看运营商下线路 | 成员 | `LineRepository.listByOperator` |
| `/fta line delete <line>` | 删除线路（需确保无 active route） | OWNER/MANAGER | `LineRepository.delete` |

## Station 命令
| 命令 | 说明 | 角色 | DAO |
| --- | --- | --- | --- |
| `/fta station register <operator> <code> <name>` | 手动注册站点，不自动定位 | DISPATCHER/MANAGER | `StationRepository.save` |
| `/fta station bind <station> --sign` | 读取玩家看向的轨道牌子位置，写入 location/world/graphNodeId | DISPATCHER/MANAGER | `StationRepository.save` |
| `/fta station set <station> [--name --secondary --primary-line --graph-node <id>]` | 更新站点属性 | DISPATCHER/MANAGER | `StationRepository.save` |
| `/fta station list <operator>` | 列出运营商车站 | 成员 | `StationRepository.listByOperator` |
| `/fta station group create <company> <code> <name> [secondaryName]` | 创建车站组（换乘站） | OWNER/MANAGER | `StationGroupRepository.save` |
| `/fta station group add <group> <operator> <station> [transferType] [walkSecs]` | 加入/更新车站组成员；跨公司须同时管理两家公司 | OWNER/MANAGER | `StationGroupRepository.saveMember` |
| `/fta station group remove <group> <operator> <station>` | 移除成员 | OWNER/MANAGER | `StationGroupRepository.removeMember` |
| `/fta station group info <group>` / `list [company]` | 查看车站组成员、停靠线路与换乘方式 | 成员 | `StationDirectory` |
| `/fta station group delete <group> --confirm` | 删除车站组 | OWNER/MANAGER | `StationGroupRepository.delete` |

## Route 命令
| 命令 | 说明 | 角色 | DAO |
| --- | --- | --- | --- |
| `/fta route create <line> <code> <name> --tc <tcRoute>` | 新建 Route 并绑定 TC route ID | DISPATCHER/MANAGER | `RouteRepository.save` |
| `/fta route set <route> [--name --pattern --tc --dist --runtime --spawn --spawn-clear]` | 更新 Route 属性 | DISPATCHER/MANAGER | `RouteRepository.save` |
| `/fta route recode <company> <operator> <line> <route> <newCode> [--confirm]` | 预览并修改本线路下的交路代码 | OWNER 或管理员 | `ServiceRecode` |
| `/fta route list <line>` | 列出线路下 Route | 成员 | `RouteRepository.listByLine` |
| `/fta route stop add <route> <sequence> (--station <station> | --waypoint <node>) [--dwell <sec> --pass <type>]` | 插入停靠点 | DISPATCHER/MANAGER | `RouteStopRepository.save` |
| `/fta route stop remove <route> <sequence>` | 移除停靠 | DISPATCHER/MANAGER | `RouteStopRepository.delete` |
| `/fta route stop list <route>` | 查看停靠表 | 成员 | `RouteStopRepository.listByRoute` |
| `/fta route validate <company> <operator> <line> [route]` | 校验停靠表结构与图可达性 | 成员 | `RouteStopRepository.listByRoute` |

### 线路与交路改码

在 `line info` 或 `route info` 点击「更改代码」，填入新码后先看预览。下例先改线路，再用新线路码定位交路。每次预览通过后，点「填入确认命令」可得到带引号的 UUID 参数，核对后由本人发送。也可以按下面的写法用当前代码确认。

```text
/fta line recode "A" "OP" "L1" L2
/fta line recode "A" "OP" "L1" L2 --confirm
/fta route recode "A" "OP" "L2" "EXP-01" EXP-02
/fta route recode "A" "OP" "L2" "EXP-01" EXP-02 --confirm
```

- 仅玩家可用。公司所有者可处理本公司范围内的改码。影响其他公司的交路、屏幕或邻表时，需要 `fetarute.admin`。先备份数据库和成就目录，等待涉及的列车、派发任务和值守结束。
- 新码限 1–64 个英文字母、数字、下划线或短横线，保留 `ALL`。线路在运营商下、交路在线路下检查重码，忽略大小写。跨线重名导致运行计划书的裸交路码无法区分时先处理定点歧义。
- 预览在后台读取引用，不写库。每类命令保留本人最近一次预览，3600 tick 后失效。确认时重新检查权限、运行状态和存储实例，并在事务中复核引用清单。原值、引用或目标改变后重新预览。若提示已提交但刷新失败，先重启再恢复运营，勿重复确认。

| 改动 | 随之迁移的引用 |
| --- | --- |
| Line | 换线动作 `CHANGE:OP:L1`、出入库走行引用的线路段、运行计划书的限定组键、邻表路径、PIDS 线路筛选与公告、护照线路印章及成就的线路白名单 |
| Route | 出入库走行引用的交路段、运行计划书的定点、时刻表中按基础交路 UUID 识别的各车型方案 |
| 两者 | 发车快照按对应的 UUID 更新，重新载入交路、时刻表及显示缓存。计划书原有分页、注释和换行保留 |

改码保留线路和交路 UUID、显示名、节点牌、站台号、交路组、班次号、计划时刻、股道安排、历史结算和运营晚点。线路改码不会连带改写看起来带有旧线路前缀的交路码。玩家手里的书和外部脚本需自行核对。恢复运营前用新码执行 `line info`、`route info` 和 `route validate`，确认运行计划与站牌筛选。

## Depot 命令
| 命令 | 说明 | 角色 | DAO |
| --- | --- | --- | --- |
| `/fta depot spawn <company> <operator> <line> <route> "<nodeId>" [--pattern "<pattern>"]` | 手动触发车库生成列车（pattern 优先级：flag &gt; route metadata &gt; 牌子第 4 行） | OWNER/MANAGER + `fetarute.depot.spawn` | `RouteRepository`, `RouteStopRepository`, `StationRepository` |

## Player Identity / 管理命令
| 命令 | 说明 | 权限 | DAO |
| --- | --- | --- | --- |
| `/fta identity lookup <player>` | 显示玩家 UUID、authType、隶属公司 | ADMIN | `PlayerIdentityRepository`, `CompanyMemberRepository` |
| `/fta identity relink <player> <uuid> <authType>` | 手动修正身份（离线→在线） | ADMIN | `PlayerIdentityRepository.save` |

## API/Hooks
- 提供 `CompanyQueryService` 供 GUI / REST 调用（根据 code/UUID 查询公司/线路/站点/Route）。
- 事件：`CompanyUpdatedEvent`, `OperatorUpdatedEvent` 等，命令执行成功后在 Bukkit 主线程广播，便于信息屏监听。
- 未来需暴露 `/fta export company <code>` 之类的命令，将结构序列化为 JSON 供外部 API 使用。

> 上述命令为草案，可在实现阶段根据 UI/权限需求再增减。核心是与 DAO 操作一一对应，确保测试时方便 Mock。
