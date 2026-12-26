# HUD 模板系统（Template Service）

本模块用于统一管理 HUD 文本模板（MiniMessage + `{placeholder}`），并按线路绑定模板供 BossBar/ActionBar/Scoreboard 等展示层复用。

## 模板类型
- `BOSSBAR`：车上 BossBar 标题（单行，支持 MiniMessage）。
- `ACTIONBAR`：车上 ActionBar 文本（单行，支持 MiniMessage）。
- `ANNOUNCEMENT`：ActionBar 广播（预留）。
- `PLAYER_DISPLAY`：Scoreboard LCD（车内 PIDS）。
- `STATION_DISPLAY`：站牌显示（预留）。

## 下车与离岗

乘客横栏、动作栏和车内侧边栏由 `PassengerHudListener` 统一处理退出事件，平时仍按各自周期刷新。
下车事件未取消时，下一游戏 tick 再查玩家当前乘坐的列车。换座或换乘成功就保留显示，已经离车就清掉乘客信息。
车掌、驾驶员离岗时也检查一次，留在车上的玩家可以继续看乘客信息。退出服务器时直接清理。

同一玩家的横栏在乘车期间复用，线路模板和仅显示目的地的回退模式共用一个对象。
侧边栏只在当前板仍为本次乘车创建的板时恢复原板。岗位或其他插件已接管时，只注销旧乘客板上的 `fta_hud` 目标。

## 渲染顺序
1) 去掉条件占位符缺值的行（见下文“条件占位符”）
2) `{placeholder}` 替换（未提供的 key 原样保留，便于排查模板）
3) MiniMessage 解析（占位符的值里可以带颜色标签，如换乘线路色块）
4) Adventure Component 输出；计分板再按 `max_width` 截断

BossBar、ActionBar、计分板与后续站点对话框共用同一套替换与解析（`HudText`）。

解析只开放展示类标签：颜色、样式（粗体、斜体等）、渐变、彩虹、过渡、`pride`、阴影色、`reset`、按键名（`<key:...>`）、
可翻译文本（`<lang:...>`）与精灵图（`<sprite:...>`，1.21.9 以上客户端）。点击、悬停、插入、换行、字体、选择器、计分板与 NBT 读取
都不解析、按原文显示：站名、线路名来自主数据，公司成员就能改，会原样进入模板，对话框里的文字又可以点，名称里夹带的点击事件不能变成钓鱼链接或命令。

## 条件占位符 `{?key}`
写成 `{?key}` 的占位符有值时与 `{key}` 一样替换；值缺失（未提供、空白或 `-`）时**整行不显示**。只对“行”生效：

- BossBar / ActionBar：该行不参与轮播；某状态的行全部被隐藏时，与没写这个状态一样回退到 `DEFAULT`、再到无前缀行。
- 计分板：静态页、`header` / `footer` 与 `row` 里的该行去掉，下面的行依次上移。
- 后续站点对话框：每站的说明行省略。

计分板标题与列表的 `empty` 文案、对话框的标题、概况与每站标题行是单行，不做隐藏：缺值时 `{?key}` 与 `{key}` 一样替换（得到 `-` 或空）。

用于只在部分站、部分时刻才有内容的行，例如：

```text
ARRIVING_1: <green>▼</green> <yellow>{next_station}</yellow> <white>到了</white>
ARRIVING_3: <green>▼</green> <yellow>{next_station}</yellow> <dark_gray>━</dark_gray> <white>可换乘</white> {?transfer_lines}
IN_TRIP_5: <white>下一站</white> <yellow>{next_station}</yellow> <dark_gray>┃</dark_gray> <gold>晚点约 {?delay_minutes} 分钟</gold>
```

没有换乘的站只轮播 `ARRIVING_1`；有换乘时两行轮流出现。写错 key 时该行永远不显示，排查时先检查拼写。

## 默认模板回退顺序
每块 HUD 按以下顺序取模板：线路绑定模板 → `config.yml` 的 `runtime.hud.<通道>.template` →
`plugins/FetaruteTCAddon/default_hud_template.yml`（`bossbar.template` / `actionbar.template` / `player_display.template`）→
语言文件（`display.hud.bossbar.template` 等）或内置常量。

### 默认模板升级
`default_hud_template.yml` 只在文件不存在时从插件复制；为了让新版默认模板到达已部署的服务器，每次加载（启动、`/fta reload`）逐个通道比对：

- 与插件内置的当前默认模板相同：照用。
- 与某个**已发布过的旧版默认模板**相同（指纹列在插件内 `hud/default_hud_template.history`）：说明没改过，按新版显示；
  文件里所有通道都是这种情况时，直接把文件换成新版并在日志里说明。
- 留空或删掉某个通道：照旧表示不用这个文件、回退到语言文件里的模板，算作改过。
- 其余（管理员改过，包括插件并不内置的通道，如 `announcement`）：照用文件里的模板，不覆盖；新版新增的状态行要自己合并。

只有没有任何通道被改过时才整份换成新版，换之前另存为 `default_hud_template.yml.bak`；否则文件不动，旧版默认模板只在内存里按新版显示。

指纹是模板文本按行去掉行尾空白、去掉首尾空行后的 SHA-256。**修改内置默认模板时，必须把修改前各通道的指纹追加到历史文件**，
否则已部署的旧版会被当成“改过”而停在旧版。

线路绑定模板与 `config.yml` 里的模板属于管理员，不会自动升级。

## 状态模板（可选）
BossBar/ActionBar 支持按状态选择模板行，格式为：

```text
IDLE_1: <template line>
DEPARTING: <template line>
ARRIVING_1: <template line>
ARRIVING_2: <template line>
IN_TRIP: <template line>
TERM_ARRIVING: <template line>
AT_LAST_STATION: <template line>
```

- 状态：`DEFAULT` / `IDLE` / `AT_LAST_STATION` / `AT_STATION` / `ON_LAYOVER` / `DEPARTING` / `ARRIVING` / `TERM_ARRIVING` / `IN_TRIP` / `OUT_OF_SERVICE` / `JOIN_ARRIVING` / `AT_JOIN_STATION` / `DIVIDE_ARRIVING` / `AT_DIVIDE_STATION` / `CAR_ENDS_ARRIVING` / `AT_CAR_END` / `SKIP_PASSING`
- 可选后缀 `_n` 表示轮播顺序（按数字升序轮播）
- 若模板内没有任何状态行，则保持“整段文本作为单行标题”的兼容行为
- 若某状态未定义，会优先回退到 `DEFAULT`，再回退到“无前缀模板行”
- AT_STATION 表示“在站”：从到站（进度推进到本站）起，到拿到发车许可为止；停站计时（`dwellRemainingSec > 0`）也算。
  只看停站计时会有两个空档——计时要等停稳若干 tick 才开始、计时到期后还要关门过门控——HUD 会在空档里按“已推进的下一站”闪一下，
  或把站台上关门的车显示成临时停车。IDLE 为站外静止（临时停车）
- ON_LAYOVER 表示终到后折返/待命，优先级高于 AT_LAST_STATION/AT_STATION
- OUT_OF_SERVICE 表示回库车已越过运营终点（「回库 / Not in Service」，与 `dest_eop` 显示「回库」同一判定），优先于除 ON_LAYOVER 外的所有状态。
  **只有模板写了 `OUT_OF_SERVICE` 行才生效**：没写的模板（包括此前的全部模板）仍按停站、运行、临时停车等状态显示，不会回退到 `DEFAULT`。
  越过运营终点后 `next_station` 为 `-`（不再退回去显示已经过的终点站）。没改过的默认模板会自动升级到含这一状态的版本，改过的需手动加上，见上文“默认模板升级”
- AT_LAST_STATION 表示停在终点站（EOP），优先级高于 AT_STATION
- JOIN_ARRIVING / AT_JOIN_STATION 代替 TERM_ARRIVING / AT_LAST_STATION：交路是写了联挂（`COPL`）的主干的回程支线，运营终点就是联挂站，
  车在那里挂上主干后接着走，不是终点站（此时 `dest_eop` 已是主干的终点，`join_station` 是联挂站）。与 OUT_OF_SERVICE 一样**只有模板写了才生效**，
  没写时仍按终点站显示
- SKIP_PASSING 代替行驶中的 IN_TRIP / DEPARTING：正接近信号员令越过的站（`skip_passing` 有值）时报“列车通过某站、本站不停车”。
  同样**只有模板写了才生效**，没写时照旧显示行驶状态；越过站与后续站点的写法见下文“越站字段”
- DIVIDE_ARRIVING / AT_DIVIDE_STATION、CAR_ENDS_ARRIVING / AT_CAR_END 按玩家所在的车厢决定（同一列车上的乘客可能不同），见下文“分行字段”；
  同样**只有模板写了才生效**
- 兼容旧模板的 `STOP`/`LAYOVER`/`TERMINAL_ARRIVING` 前缀，解析时会视为 `AT_STATION`/`ON_LAYOVER`/`TERM_ARRIVING`

轮播间隔可通过模板行配置：
```text
rotate_ticks: 40
```

### 双语轮播（BossBar / ActionBar / Scoreboard 同步）

三块显示共用同一个时钟和同一个中英文切换周期 `runtime.hud.language-rotate-ticks`（默认 60），并且**先定语言、再轮播**：
同一语言有多行时，每轮到这种语言换下一行。因此某个状态的行数不同（如 `DEPARTING` 两行中文一行英文）、
或各模板的 `rotate_ticks` / `page_duration_ticks` 不同，都不会让横栏与侧边栏一块中文一块英文。
只有一种语言的状态仍按模板自己的周期轮播。

语言按行内容自动识别，不需要改模板：去掉 MiniMessage 标签与 `{占位符}` 后含汉字为第一语言，只有拉丁字母为第二语言；
都没有时看占位符名（`*_lang2`、`*_en_US` 为第二语言，`*_zh_CN` 为第一语言），其余视为通用行（两种语言下都可出现）。

## BossBar 进度表达式（可选）
BossBar 进度条支持由模板表达式驱动（ActionBar 不使用进度）：

```text
progress: {progress}
progress: {eta_minutes} / 10
```

- 表达式会先做 `{placeholder}` 替换，再进行基础运算（`+ - * /` 与括号）
- 结果会被 clamp 到 0.0 ~ 1.0，解析失败则回退到默认进度算法

## 线路绑定
绑定记录存储在 `hud_line_bindings`：
- `line_id` + `template_type` → `template_id`

绑定后 BossBar 会按线路自动选择模板。

## 命令（MVP）
模板管理：
- `/fta template create <type> <company> <name>`
- `/fta template edit <type> <company> <name>`
- `/fta template define`
- `/fta template info <type> <company> <name>`
- `/fta template list <company> [type]`
- `/fta template delete <type> <company> <name> --confirm`

线路绑定：
- `/fta line hud set <company> <operator> <line> <type> <template>`
- `/fta line hud clear <company> <operator> <line> <type>`
- `/fta line hud show <company> <operator> <line>`

## 占位符
BossBar/ActionBar 支持以下占位符（模板中使用 `{xxx}`）：

### 基础字段（线路/站点）

线路与运营商字段取**列车当前所属的线路**：直通运转（停靠点 `CHANGE:<运营商>:<线路>`）换线后，`line*`、`operator`、`company*`
以及按线路绑定的模板都换成新线路；`route_*` 仍是交路本身。当前线路以列车的 `FTA_OPERATOR_CODE`/`FTA_LINE_CODE` 标签为准，
标签不全时为交路本身的线路（口径见 `RouteLineChanges`；代码不区分大小写，显示按主数据的写法）。

- `line`：线路显示名（优先 Line.name，其次 line code）；缺失为 `-`
  - 例：`{line}` → `S2`
- `line_lang2`：线路第二语言名（Line.secondaryName，缺失回退到 `line`）
  - 例：`{line_lang2}` → `东湾 Line`
- `line_code`：线路 code（优先 Line.code，其次 RouteMetadata.lineId）
  - 例：`{line_code}` → `S2`
- `line_name`：线路名称（Line.name）
  - 例：`{line_name}` → `东湾快线`
- `line_color`：线路颜色（Line.color，形如 `#RRGGBB`；缺失为 `""`）
  - 例：`<# {line_color}>` → `<#2BC4FF>`（模板内自行包裹）
- `line_color_tag`：线路颜色标签，可直接写成 MiniMessage 标签：六位十六进制（带不带 `#` 均可）规范成 `#RRGGBB`，
  原版颜色名原样小写（`grey`、`dark_grey` 换成 `gray`、`dark_gray`）；其余（含未设置）为 `white`
  - 例：`<{line_color_tag}>{line}` → `<#2BC4FF>LINE`
- `operator`：运营商 code（当前线路的运营商；未直通时即 RouteMetadata.operator）
  - 例：`{operator}` → `SURN`
- `company`：公司显示名（优先 Company.name，其次 company code）
  - 例：`{company}` → `FetaRail`
- `company_code`：公司 code
  - 例：`{company_code}` → `FETA`
- `company_name`：公司名称
  - 例：`{company_name}` → `FetaRail Co.`
- `route_code`：班次/route code（RouteMetadata.serviceId）
  - 例：`{route_code}` → `EXP-01`
- `route_name`：班次/route 展示名（Route.name，来自 RouteMetadata.displayName）
  - 例：`{route_name}` → `机场直达`
- `route_id`：RouteId 原始值（如 `OP:LINE:ROUTE`）
  - 例：`{route_id}` → `SURN:NE:EXP-01`
- `next_station`：下一停靠站（RouteStop 中非 PASS 的下一站）；缺失为 `-`
  - 例：`Next: {next_station}` → `Next: Central`
- `next_station_code`：下一站 code（用于精简显示）
  - 例：`{next_station_code}` → `CEN`
- `next_station_lang2`：下一站第二语言名（缺失为 `-`）
  - 例：`{next_station_lang2}` → `Central`
- `next_station_track`：下一站的站台号（从节点 ID 解析；缺失为 `-`）。动态站台按这趟车的选台结果，尚未选台时为 `-`（不显示占位股道）；后续站点对话框与计分板列表的站台号同一口径
- `current_station`：当前站（由运行时快照推断站名）；缺失为 `-`
  - 例：`本站 {current_station}` → `本站 Central`
- `current_station_code`：当前站 code
  - 例：`{current_station_code}` → `CEN`
- `current_station_lang2`：当前站第二语言名（缺失为 `-`）
  - 例：`{current_station_lang2}` → `Central`
终点口径统一由 `RouteTerminals` 定义，HUD、站牌、公开 API、列车命名共用同一套选站规则：

- `dest_eor`：End of Route（交路的最后一个节点，常为车库或折返线；缺失回退 `-`）
  - 车库显示为同代码车站名接「车库」：`SURC:D:LWN:1` → `林湾车库`，`_lang2` → `Lym Won Depot`，`_code` → `LWN`；
    没有同代码车站时用站码（`LWN车库` / `LWN Depot`）
  - 折返线、区间点显示它之前最近的车站：`SURC:OFL:MLU:2:004`（OFL 后折返）→ OFL，而不是车根本不去的 MLU
  - 例：`To {dest_eor}` → `To Central`
- `dest_eor_code`：End of Route code
  - 例：`{dest_eor_code}` → `CEN`
- `dest_eor_lang2`：End of Route 第二语言名（缺失为 `-`）
  - 例：`{dest_eor_lang2}` → `Central`
- `dest_eop`：End of Operation（退出营运前的最后一个车站：最后停靠的车站，回库途中只通过的车站与折返线上的 TERM 都不算；无则回退到 `dest_eor`）
  - RETURN（回库）线路：越过运营终点之前显示终点站名，之后显示 `回库`（`_code` 为 `OUT_OF_SERVICE`，`_lang2` 为 `Not in Service`）
  - 例：`To {dest_eop}` → `To HHU`
- `dest_eop_code`：End of Operation code
  - 例：`{dest_eop_code}` → `DEP`
- `dest_eop_lang2`：End of Operation 第二语言名（缺失为 `-`）
  - 例：`{dest_eop_lang2}` → `Depot`
- `route_pattern`：线路运行模式（i18n: enum.route-pattern-type.*，缺失为 `-`）
  - 例：`{route_pattern}` → `特快`
- `route_pattern_<locale>`：指定语言标签的运行模式（从 lang/<locale>.yml 读取）
  - 例：`{route_pattern_zh_CN}` → `特快`
  - 取数：取自交路缓存里的 `pattern_type`（按列车当前交路 ID），不读列车标签 `FTA_PATTERN`，交路重载后立即跟随，HUD 自己不缓存。
    `FTA_PATTERN` 是出车时写下的；折返复用换交路时运行时会同步改写它（车名的种别字母也取自同一处），但早先版本不改写，
    读标签会让靠复用接班的快速交路（如 MT-3）一直显示出车时那条交路的种别。
- `label_line`：语言文件里的“线路”标签
  - 例：`<dark_aqua>{label_line}</dark_aqua>` → `线路`
- `label_next`：语言文件里的“下一站”标签
  - 例：`<dark_aqua>{label_next}</dark_aqua>` → `下一站`

### 直通运转字段
前方下一次换线（不含已到达的换线站）；没有换线时文字为 `-`、`through_line_color` 为空、`through_line_color_tag` 为 `white`。
- `through_station` / `through_station_code` / `through_station_lang2`：换线站（列车在此以原线路到达、以新线路发车）
- `through_line` / `through_line_lang2` / `through_line_code` / `through_line_name` / `through_line_color` / `through_line_color_tag`：换线后的线路，含义同 `line*`
- `through_operator`：换线后线路的运营商 code
  - 例：`本列车自 {through_station} 起直通运行 <{through_line_color_tag}>{through_line}</{through_line_color_tag}>`

### 分行字段
列车在前方（或此刻停着、还没拆的这一站）分行（交路 `DECP`）时按玩家所在的车厢给出，与站台屏分行页同一来源（解编服务的分行预测）；不分行、不知道玩家在第几节时都是 `-`。
- `division_station` / `division_station_code` / `division_station_lang2`：分行站
- `car_destination` / `car_destination_lang2`：本节车厢那一段分行后开往的车站；那一段分行后不载客（本站待命、回库）时为 `-`
- `car_terminates` / `car_terminates_lang2`：本节车厢那一段分行后不载客时为分行站（本节车厢在那里停止载客），否则为 `-`
- `car_change_destination` / `car_change_destination_lang2`：本节车厢那一段分行后不载客时，另一段开往的车站（去那里的乘客要在分行站换到另一段）；
  本节车厢接着载客、另一段也不载客时为 `-`
- `car_change_cars` / `car_change_cars_lang2`：另一段的节数（如 `4`）与英文写法（`4 cars`、`1 car`）；有 `car_change_destination` 时才有值
- `car_change_end` / `car_change_end_lang2`：另一段在本节车厢的哪一头：`前` / `front`（另一段是车头一段）或 `后` / `rear`
  - 例：`前往 {?car_change_destination} 请在该站换乘{car_change_end} {car_change_cars} 节` → `前往 南渡 请在该站换乘前 4 节`
- 本节车厢那一段分行后接着载客、开往的又不是列车的终点时，玩家的 `dest_eop`（含 `_code`、`_lang2`）改为那一段的去向——乘客留在这节车厢里到的是那里，
  `开往 {dest_eop}`（DEPARTING、DEFAULT、计分板表头、对话框标题）随之显示本节车厢的去向；`dest_eor` 原本与 `dest_eop` 是同一站时一并改写。
  列车已不载客（`dest_eop` 为「回库」）时不改
- 默认模板的 ActionBar 在站内（`AT_STATION`）与行驶中（`IN_TRIP`）各轮播一句：`本列车在 {?division_station} 分行 ┃ 本节车厢开往 {?car_destination}`，
  本节车厢不再载客时改为 `本列车在 {?car_terminates} 分行 ┃ 本节车厢在该站停止载客`
- 在运营终点分行、玩家这节车厢分行后接着载客时（`car_destination` 有值、分行站就是下一站或此刻这一站），`TERM_ARRIVING` / `AT_LAST_STATION`
  换成 `DIVIDE_ARRIVING` / `AT_DIVIDE_STATION`（模板写了才换）：报“本站分行，本节车厢开往 X”与“请留在车内”，不报终点站
- 玩家这节车厢分行后不载客时（`car_terminates` 有值），到分行站时 `ARRIVING` / `TERM_ARRIVING` 换成 `CAR_ENDS_ARRIVING`，停在分行站、还没拆时
  `AT_STATION` / `AT_LAST_STATION` 换成 `AT_CAR_END`（模板写了才换；分行站在途中、在运营终点都换）：报“本节车厢终点 X 即将到达”“本节车厢在本站止，请下车”，
  默认 ActionBar 另报“本节车厢（第 n 节）在 X 止，前往 Y 请在该站换乘前 N 节”“前往 Y 的乘客请下车，经站台换乘前 N 节”
- 计分板列表与后续站点对话框的前方各站也按玩家所在的车厢：先列本交路到分行站（含）为止的各站；那一段分行后不载客时列到分行站为止，分行站记为终点；
  那一段改跑另一条交路时接着列那条交路分行站之后、到运营终点为止的各站（这些站没有本车的 ETA 与晚点，ETA 显示为不可用）；接着跑本交路时与整列车相同。
  不分行、不知道玩家在第几节时照整列车
- 后续站点对话框每行另有 `stop_car_destination` / `stop_car_terminates`（这一行是分行站时为上面两个值）与 `stop_join_destination`（这一行是联挂站时为联挂后开往的车站），
  语言文件 `display.trip.row.coupling` 的说明行用它们（接在 `details` 之后，已部署的语言文件只补缺的键）

### 待命字段
- `next_trip_destination` / `next_trip_destination_code` / `next_trip_destination_lang2`：待命车接下来那一趟开往的车站（按表运行时表上已定；那一趟联挂时为联挂后的终点）；
  不在待命、不按表或查不到时为 `-`
- `next_trip_departure`：那一趟的计划发车时刻（`HH:mm`，服务器时区）；不在待命、不按表或查不到时为 `-`
- `next_trip_minutes`：离那一趟发车还有几分钟（向上取整，已过发车时刻时为 `0`）；折返整备好的时刻晚于计划发车时刻时按整备好的时刻算。缺失同上
- 默认模板在 `ON_LAYOVER` 时 BossBar 轮播 `本列车下一趟 {?next_trip_departure} 开往 {?next_trip_destination}`，
  ActionBar 轮播 `本列车下一趟开往 {?next_trip_destination}` 与 `还有 {?next_trip_minutes} 分钟发车 ┃ 可留在车上等候`

### 联挂字段
交路是写了联挂（`COPL FROM:<交路>`）的主干的回程支线、只挂上这一条主干时，`dest_eop` 显示联挂后主干的终点（乘客留在车上就到那里），并给出联挂站；
不联挂、挂上不同的主干（去向说不准）、越过运营终点时都是 `-`，`dest_eop` 照本交路自己的终点。
- `join_station` / `join_station_code` / `join_station_lang2`：联挂站（本交路的运营终点）
- 默认模板的 ActionBar 在站内（`AT_STATION`）与行驶中（`IN_TRIP`）各轮播一句 `本列车在 {?join_station} 联挂 ┃ 继续开往 {dest_eop}`；
  到联挂站时（`JOIN_ARRIVING`、`AT_JOIN_STATION`）报“本列车在本站联挂后开往 X”与“继续乘车的乘客请留在车内”，不报终点站

### 越站字段
信号员令晚点的车越过本楼的下一个停车站时，这一站从“停靠”变成“通过”；乘客 HUD 与站牌、站台广播用同一份越站令。
- `skip_station` / `skip_station_code` / `skip_station_lang2`：本列车要越过的站；没有越站、或越站已解除时为 `-`
- `skip_passing` / `skip_passing_code` / `skip_passing_lang2`：正接近被越的站时才有值，其余为 `-`；`SKIP_PASSING` 状态据此替换行驶中的状态

### 换乘与晚点字段
- `transfer_lines`：下一站可换乘的线路，每条线一个线路色色块紧跟线路代码（如 `█DS █WS`）；没有换乘为 `-`
- `transfer_line_names` / `transfer_line_names_lang2`：同上，文字为线路名 / 第二语言名（未填写时为线路名）
  - 换乘口径与站台屏相同：停靠该站及同组车站的线路（`StationApi#linesServing`），去掉本车在这一站所属的线路——
    换线站以原线路到达、以新线路发车，两条都去掉；换线之后的站，列车离开的那条线在那里算换乘
- `delay_minutes`：按表运行时到达下一站的晚点分钟数（预计到达减计划到达，与站台屏同一口径）；不足 1 分钟、不按表运行时为 `-`
  - 与 `eta_status` 里的“延误”不同：后者是被扣停的时长，不看时刻表
- 以上字段通常配合条件占位符使用：`可换乘 {?transfer_lines}`、`晚点约 {?delay_minutes} 分钟`

### ETA 字段
- `eta_status`：ETA 状态短文本（Arriving/3m/Delayed 5m 等）
  - 列车被扣停（信号、占用、授权等）满 1 分钟显示 `Delayed N m`，N 为已扣分钟数；被扣停时不显示 Arriving
  - 例：`ETA {eta_status}` → `ETA 3m`
- `eta_minutes`：ETA 分钟数（四舍五入；无 ETA 为 `-`）
  - 被扣停时按“已扣多久就估计还要多久”顺延（上限 5 分钟），扣停解除后回落
  - 例：`{eta_minutes}m` → `3m`

### 速度字段
- `speed`：带单位的速度（km/h）
  - 例：`{speed}` → `42.3 km/h`
- `speed_kmh`：数值（km/h，不含单位）
  - 例：`{speed_kmh}` → `42.3`
- `speed_bps`：数值（blocks per second，不含单位）
  - 例：`{speed_bps}` → `11.76`
- `speed_unit`：速度单位文本（来自语言文件）
  - 例：`{speed_unit}` → `km/h`

### 乘客侧字段
- `player_carriage_no`：玩家所在车厢序号（从 1 开始，无法解析为 `-`）
  - 例：`{player_carriage_no}` → `2`
- `player_carriage_total`：列车编组总车厢数（无法解析为 `-`）
  - 例：`{player_carriage_total}` → `8`
- `trip_dialog_key`：后续站点对话框的入口按键（`<key:key.swapOffhand>`，客户端按玩家自己的键位显示）；
  只在按键入口开着、且玩家还没打开过对话框时有值，否则为 `-`。配合 `{?trip_dialog_key}` 做一次性的入口提示

### 信号/占用字段
- `signal_status`：中文信号提示（通行/注意/停车）
  - 例：`Signal {signal_status}` → `Signal 注意`
- `signal_aspect`：枚举值（PROCEED/PROCEED_WITH_CAUTION/CAUTION/STOP/UNKNOWN）
  - 例：`{signal_aspect}` → `PROCEED`
- `signal_color_tag`：信号颜色标签（可直接写成 MiniMessage 标签）
  - 例：`<{signal_color_tag}>⬤</{signal_color_tag}>`

### 运行状态字段
- `service_status`：营运状态（营运中/待命）
  - 例：`{service_status}` → `待命`
- `progress`：进度值（0.0 ~ 1.0）
  - 例：`{progress}` → `0.65`
- `progress_percent`：进度百分比（0-100）
  - 例：`{progress_percent}%` → `65%`
- `train_name`：列车名
  - 例：`Train {train_name}` → `Train S2-01`
- `layover_wait`：待命持续时间（分钟，例 `3m`；非待命为 `-`）
  - 例：`Layover {layover_wait}` → `Layover 5m`
- `time_hhmm` / `time_HHmm`：当前时间（24h，HH:mm）
  - 例：`{time_hhmm}` → `20:10`
- `time_hhmmss` / `time_HHmmSS`：当前时间（24h，HH:mm:ss）
  - 例：`{time_hhmmss}` → `20:10:32`

### 综合示例
```text
<dark_aqua>{label_line}</dark_aqua> <white>{line}</white> <dark_gray>|</dark_gray>
<dark_aqua>{label_next}</dark_aqua> <white>{next_station}</white> <dark_gray>|</dark_gray>
<gold>{eta_status}</gold> <dark_gray>|</dark_gray> <aqua>{speed_kmh} {speed_unit}</aqua>
```

## 存储表
- `hud_templates`：模板主表（company + type + name 唯一）
- `hud_line_bindings`：线路绑定（line + type 唯一）

## Scoreboard（PLAYER_DISPLAY）模板规范
Scoreboard 使用 YAML 模板，支持“静态页 + list_page 生成器”。示例：

```yaml
lines: 10
page_duration_ticks: 60
pages:
  IN_TRIP_1:
    title: "<{line_color_tag}>▋</{line_color_tag}><white> {line}</white><gray> | </gray><white>{dest_eop}</white>"
    kind: list_page
    source: next_stops
    limit: 12
    header:
      - "<gray>Upcoming</gray>"
    row: "<white>{index}. {station}</white> <gray>{eta}</gray>"
    window:
      size: 3
      step: 3
      fixed: 3
      mode: chunk
      periodTicks: 120
      resetOnStop: true
    footer:
      - ""
      - "<gray>{time_hhmm}</gray>"
  ARRIVING_1:
    lines:
      - "<yellow>Arriving</yellow> <white>{next_station}</white>"
      - "<gray>Please prepare to exit.</gray>"
```

### 顶层字段说明
- `lines`：每页固定行数（最大 15）。
- `max_width`：标题与每行的最大宽度（像素，按原版字体估算：汉字 9、多数英文字母 6、空格 4），超出截掉并补 `…`；默认 128（约 14 个汉字），`0` 表示不限。
  计分板按最长一行撑宽，长站名、长英文名最容易把它撑开挡住画面；换乘这类宽内容建议放 ActionBar。
  没写 `max_width` 的既有模板（线路绑定模板、`config.yml` 里的模板）同样按 128 截断；要保留原样请写 `max_width: 0`。
- `page_duration_ticks`：分页轮播间隔（ticks），用于单语状态与同一语言内的多页；中英文页按全局 `language-rotate-ticks` 与 BossBar/ActionBar 同步切换（见“双语轮播”）。
- `title`：Scoreboard 标题（MiniMessage，占位符同 BossBar/ActionBar；建议在 page 内单独配置）。
- `pages`：按 HUD 状态分组的页面。

### HUD State Key
Scoreboard 使用 HUD 状态名分组，`_n` 为页序号（排序轮播）：
- `DEFAULT_*`
- `IDLE_*`
- `AT_STATION_*`
- `AT_LAST_STATION_*`
- `ON_LAYOVER_*`
- `DEPARTING_*`
- `ARRIVING_*`
- `TERM_ARRIVING_*`
- `IN_TRIP_*`
- `OUT_OF_SERVICE_*`（只有写了才生效，见上文“状态模板”）
- `JOIN_ARRIVING_*`、`AT_JOIN_STATION_*`、`DIVIDE_ARRIVING_*`、`AT_DIVIDE_STATION_*`、`CAR_ENDS_ARRIVING_*`、`AT_CAR_END_*`（同上）

### 静态页
- `kind` 可省略或设为 `static`。
- `lines`：字符串列表（MiniMessage + `{placeholder}`）。
- `title`：可选，覆盖顶层标题（随页轮播）。

### list_page（页面生成器）
字段说明：
- `kind`: `list_page`
- `source`: 列表数据源（当前仅 `next_stops`；列车分行时按玩家所在的车厢，见“分行字段”）
- `limit`: 最大条目数（用于截断列表总长度）
- `row`: 每行模板（MiniMessage + item 占位符，可写为字符串或列表）
- `header` / `footer`: 可选，列表前后附加行
- `empty`: 可选，无数据时填充内容（默认 `-`）
- `window`: 窗口滚动配置

`window` 字段：
- `size`: 展示行数
- `step`: 每次滚动跨几站（chunk 通常等于 `size`，slide 通常为 `1`）
- `fixed`: 固定显示的前 N 条（不参与窗口滚动）
- `mode`: `chunk` 或 `slide`
- `periodTicks`: 滚动周期（ticks）
- `resetOnStop`: 到站推进或状态切换时重置窗口
- `windowOffset`: 运行时窗口偏移（从第几个 stop 开始展示），由系统按 `size/step` 自动计算

`row` 支持多行（列表形式）：会为每个 stop 输出多行，常用于“符号行 + 文本行”组合。

windowOffset 规则（用于“固定前三站 + 滚动后续”）：
- 窗口滚动只作用于“fixed 之后的列表”，固定行不参与滚动
- 当前展示区间：`stops[fixed + windowOffset .. fixed + windowOffset + size - 1]`
- `chunk` 模式：`windowOffset = pageIndex * step`（默认 step=size），超过最大 offset 回到 0
- `slide` 模式：`windowOffset = windowOffset + step`，超过最大 offset 回到 0

list-item 占位符（`next_stops`）：
- `index` / `idx`：序号（从 1 开始）
- `station` / `station_code` / `station_lang2` / `station_track`
- `eta` / `eta_minutes` / `eta_status`
- `transfer_lines` / `transfer_line_names` / `transfer_line_names_lang2` / `delay_minutes`：该站的换乘与晚点，含义同全局字段
- 行内的 `line*`（`line`、`line_lang2`、`line_code`、`line_name`、`line_color`、`line_color_tag`）取**该站所属的线路**：
  直通运转换线之后的各站显示新线路（与列车当前线路相同的站不覆盖），所以 `<{line_color_tag}>◘</{line_color_tag}>` 这类行首色块会在换线站起变色

## 后续站点对话框（`/fta trip`）
乘客需要时自己打开，不在上车时弹出（Paper 对话框，需要 1.21.6 及以上的客户端）：

- 入口：乘坐 FTA 列车时按副手交换键（默认 F），或输入 `/fta trip`（权限 `fetarute.trip`，默认所有人；按键与对话框按钮也检查）。
  只在乘车时拦截副手交换，下车后按键恢复原功能；`runtime.hud.trip-dialog.swap-hand-key: false` 关掉按键入口。同一玩家 1 秒内只打开一次。
- 提示：默认 ActionBar 模板在 `IN_TRIP` 轮播里有一页 `按 {?trip_dialog_key} 查看后续站点`，玩家打开过一次后（记在玩家数据
  `fetarutetcaddon:trip_dialog_used`）不再出现。
- 内容：标题（线路、种别、终点）、列车概况、前方最多 12 站。每站一个图标——下一站矿车、有换乘的站动力铁轨、终点红旗、其余铁轨；
  说明行依次为第二语言站名、换乘、晚点、直通换线。内容是打开那一刻的快照，对话框里有“刷新”与“只看换乘站”
  （只看换乘站时往前看 64 站、筛完再截，仍保留下一站、终点站与换线站）；乘客下车时，本插件打开且未关闭的对话框会关掉。
- 按钮回调只记“是否只看换乘站”，执行时现取当前服务实例；`/fta reload` 之后点旧对话框的按钮也走新实例。
- 文案在语言文件 `display.trip.*`，与 HUD 模板同一写法（`{key}` + MiniMessage，`{?key}` 缺值省略整行），
  行内占位符同计分板列表行，另有 `line_change`（直通运转在这一站换到另一条线时为新线路名）。
