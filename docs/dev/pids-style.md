# PIDS 样式包 v1

[Classic 源文件](../../src/main/pids-style/classic/)随插件编译。执行 `./gradlew classicStyle` 得到 `build/pids/classic.zip`，插件资源路径为 `pids/style/classic.zip`。默认屏幕直接使用内置包，原有布局 ID 不变，无须安装或迁移。

## 安装外部样式

服务器使用 `plugins/FetaruteTCAddon/pids/style/` 目录。首次初始化时，如果这里还没有 ZIP，插件会安装 `retro.zip` 并写入 `README.txt`。首次启动完成后就能在单站台屏的布局菜单里选择 1×3 或 1×4 的「复古点阵 LED」。已有屏幕保持原布局。

- **已有样式包**。初始化时只补说明，保留原包，避免与改过文件名的 Retro 重复。旧版本留下的 `pids/example/` 不参与加载。
- **安装或更新**。将 ZIP 原样放进 `pids/style/`，每个样式 ID 只保留一份，执行 `/fta reload`。可以从插件 JAR 的 `pids/style/retro.zip` 取出随附版本。
- **卸载**。移走对应 ZIP，执行 `/fta reload`。保留 `pids/style/README.txt`，插件重启时就不会重新安装 Retro。

示例包直接从 [Retro 源码](../../example/pids/retro/) 构建。[示例目录](../../example/README.md) 介绍文件结构和制作步骤。

## 配置棍选布局

打开菜单时，先按屏幕尺寸、站台屏或控制台筛选，再定位到正在使用的样式和布局。按「样式」浏览 Classic、Commuter、Metro、Retro 等已加载的包，按「布局」选择具体变体。旧 YAML 布局单列一组。只有一个可用样式时直接显示布局。

- 每行最多四个选项，左右箭头浏览其余选项。悬停可查看全名和点击执行的命令。
- 样式与箭头只调用 `/fta pids menu <屏幕> [样式 ID] [页码]`，屏幕保持原样。点布局才执行 `/fta pids set <屏幕> layout <布局 ID>`。信号员控制台使用 `/fta signal console` 前缀。
- 「组合翻页」只列当前组里可与主布局搭配的页面，序号表示已加入的附加页顺序。再点一次可移除。浏览另一组不会清空已有组合。

**车站到发屏默认只有一页。** Classic、Commuter 和 Metro 按屏幕容量显示当前筛选范围内最近的班次，列表随到发数据更新，不自动切到远期班次。手动组合不同布局、线路状况和停站表等组件的翻页各自独立。

## 同组车站合屏

在 Classic、Commuter 或 Metro 的 3×5 到发统屏上，用配置棍绑定其中一个成员站，在「到发范围」选择组名。附近有重名车站时，菜单用运营商代码区分。点「仅本站」恢复单站。命令也可以直接切换。

```text
/fta pids set <屏幕> group on
/fta pids set <屏幕> group off
```

- 只有目录中至少有两个有效成员时才提供合屏选项。标题使用组名。内置统屏的线路标与单站模式一致，均不附加运营商代码。先合并各成员站实时快照，再按到站时刻取最近的班次，同一时刻按组内顺序排列。各站的广播、改台事件和缓存仍各自独立。
- **分场站台**。Classic、Commuter 和 Metro 的站台栏都按实际停靠的成员站显示场标。设好场标后，站台栏只保留站台号和单字方块，不加英文代码。例如 SURC 的 KL 线列车停靠 SURN 1 站台时，线路栏显示 KL，站台栏显示 1 和 SURN 的场标。
- 线路按钮带运营商，例如 `/fta pids set <屏幕> line SURC:WS` 只选 SURC 的 WS，裸代码 `WS` 匹配各运营商同码线路。筛选项再次点击即可取消，也可分别用 `line all` 和 `platform all` 恢复全部。
- 原绑定站决定管理权限。右键[叫车](player-call.md)按本屏的站台和线路筛选列出各场方向。站台屏、站场图、信号员控制台和线路状况页不合并到发。组合翻页里的线路状况页按下方的轮播清单显示。
- `pids_screens.station_group` 只保存开关，旧屏幕默认关闭。成员随 PIDS 目录刷新，通常在一分钟内生效。改绑其他车站或仅绑定运营商时关闭开关。

### 轮播多个运营商的线路状况

在 Classic、Commuter 或 Metro 配置棍的「组合翻页」中加入「线路状况」，再在「轮播运营商」行点选另一家。以绑定 31 的深湾屏为例，同组的 SURC 可跨公司加入。点击 SURC 相当于执行 `/fta pids set <屏幕> rotate SURC`，先显示 31，再显示 SURC。再次点击可取消，`rotate clear` 恢复只显示绑定运营商。配置时沿用屏幕和目标运营商的管理权限。

- 轮播与「到发范围」独立。绑定车站的纯状况屏也可选同组运营商。只绑运营商时可选同公司运营商。同一家有多个成员站时只列一次。
- 每次轮到状况页时显示一页，按加入顺序放完一家再换下一家。线路筛选可用 `31:KL` 和 `SURC:WS` 分别指定。未给某家指定线路时显示其全部线路。
- 目录刷新后跳过已离组且不同公司的运营商。未配置或没有有效选择时只显示绑定运营商。

### 给枢纽的成员站设单字场标

由车站组管理者在 [车站组命令](station-management.md) 中指定。示例中两个成员站的站码均为 DPB，组代码为 BAY。请按实际组代码和站码替换。

```text
/fta station group badge BAY SURC DPB 中
/fta station group badge BAY SURN DPB 北
/fta station group info BAY
```

最后一个参数可从公司名和运营商名的单字补全中选，也能手输一个汉字、字母或数字。比如生存中部铁路选「中」。同组场标不能重复，英文字母不区分大小写。Tab 会跳过其他场已占用的字。手输冲突时会提示占用方的运营商和站码，原场标保持不变。传 `-` 清除。颜色取该站运营商的主题色，缺省为灰色。所有展示此组的合屏共用设置，单站屏不受影响。

### 只看指定场区的站台

在配置棍的「到发范围」选择车站组，点站台「全部」清空旧筛选，再分别点 SURC 行的 3 和 SURN 行的 1。青色加粗表示选中，再点一次取消。线路筛选仍然生效。等价命令如下。

```text
/fta pids set <屏幕> group on
/fta pids set <屏幕> platform all
/fta pids set <屏幕> platform SURC:3
/fta pids set <屏幕> platform SURN:1
```

- 组内同一运营商有多个站时使用 `SURC:HHU:3`。配置棍和存储始终带完整站码，组成员调整不会把原选择扩大到新站。图中消失的股道仍能取消。
- 裸号 `3` 覆盖各场 3 站台。此时点某一场的 3 会只取消该场，其他已建图的 3 站台保持选中。取消最后一项即恢复全部。
- 直通、待定站台和改台都按各成员站单独判定。合屏只勾选其他场时，右键也只列该场的叫车方向。
- 组解散、仅剩本站或目录暂时不可用时，保留原筛选。本站只显示选中的股道，若只选了外场则到发列表为空，不能从屏幕叫车。组恢复后原选择重新生效。管理员主动切回「仅本站」时才清除外场选择，此时若未选本站股道则显示本站全部。
- 未设场标时，显示公司名和场区代码。公司名缺失时用运营商名。公司全名先按像素缩字，缩到 10 像素仍放不下时，优先使用能完整显示的公司代码，否则省略过长的名称。场区代码另起一行，过长时保留首尾。配置棍悬停在场区或站台上可看完整公司名和站名。

## 横屏叫车提示

Commuter 和 Metro 的 1×3、1×4 站台屏在能叫车时显示双语右键提示。空屏保留「暂无后续列车」，已有班次时用最后一个空位，满屏不挤掉班次。双站台屏按两侧各自的股道判断，通过、禁乘等警示优先。2×1 停站屏沿用底行提示，车站统屏沿用右键入口，不显示站台叫车提示。

## Metro 城市地铁

[Metro 源文件](../../src/main/pids-style/metro/)随插件打包。用配置棍选择「样式」中的 Metro，再点所需布局，也可以用 `/fta pids give metro--platform-1x3` 领取安装纸。已有屏幕用 `/fta pids set <屏幕> layout metro--platform-1x3` 切换。安装包可用 `./gradlew metroStyle` 单独生成，输出为 `build/pids/metro.zip`。

Metro 单站台横屏后两班的英文终点栏在 1×3 上为 108 像素，在 1×4 上为 194 像素。长站名先缩字，再按单词边界省略。首班与后两班保留相同的 112 像素到站栏。

地铁屏的线路号按实际着色的圆形边界居中。相同直径共用字号上限，放不下的长代码才缩字。实心圆和取消班次的空心圆分别取边界，按原始地图像素验收时，同一轴两边留白最多相差 1 像素。地铁屏省去经由信息和各停、快速等车种标签。双站台屏的号码分别靠近对应股道。3×5 车站统屏合屏时增加分场站台列，单站模式保留原布局。站台绑定仍用于过滤班次和判定安全提示。终点与运营状态保留双语，倒计时取预计到站时间。即使有表定发车时间，右侧仍显示剩余分钟。到发页省去准点、晚点和计划标签。已关联在途列车的分钟数左上角显示实时标记，圆点贴近数字，两道波纹朝左上方展开，计划、已出票待发和缺少列车关联的预测使用灰色分钟。载客列车进站和停靠时，整行铺本班线路色，圆标与双语文字按亮度选用深色或浅色，状态靠右。双站台只铺对应股道的班次行，停站屏只铺顶部线路与到站信息行。取消时显示红字和空心线路标。线路运行状况页仍报告延误。昼夜切换保留线路原色，禁乘列车沿用黄黑提示。礼仪、通过、公告、宣传、空位和分行页使用包内的 [副页模板](../../src/main/pids-style/metro/slides/)。

| 屏幕 | 布局 ID | 显示内容 |
| --- | --- | --- |
| 单站台 | `metro--platform-1x3`、`metro--platform-1x4` | 首班和后两班，宽屏将经由栏空间留给双语终点和列车爱称 |
| 双站台 | `metro--island-1x3`、`metro--island-1x4` | 两侧各显示两班，空屏和本侧通过警示期间保留站台号 |
| 停站屏 | `metro--platform-2x1` | 按实际停站翻页，不另标经由站，保留直通、联挂和取消等提示 |
| 车站 | `metro--station-3x5` | 固定显示最近六班，无页码，可与状态屏组合。每行底线横跨 640 像素，线路标和到站栏仍保留原有边距 |
| 线路运行状况 | `metro--status-3x5` | 线路、状态与说明，支持运营商轮播 |

双站台组件使用 `commuter="island-eta"`，与 `island` 共用选台和警示逻辑。A2 简化版把站台号放在外角的 40×32 反色块里，旁边只写双语站台标签。横线以下分左右两栏，首班与下一班的圆标居中对齐，终点左对齐。警示仅替换本侧横线以下的内容。执行 `./gradlew test --tests '*PidsRendererTest.metroPreview'` 在 `build/reports/pids/metro/` 生成地图调色板预览。

执行 `./gradlew test --tests '*PidsRendererTest.sharedPlatformPreviews'` 在 `build/reports/pids/shared/` 查看昼夜对照，包含 Metro 实时与计划混排、停靠行、Commuter 混线与同线、两种车站屏的终到班次。

## Commuter 通勤铁路

[Commuter 源文件](../../src/main/pids-style/commuter/)与 Classic 一起打进插件。持配置棍打开聊天菜单，先点 Commuter，再选同尺寸的布局。「外观」控制日间、夜间和自动配色。双站台换单站台前，先在「站台」取消勾选不再使用的股道。切换时不会自动丢弃绑定。

| 屏幕 | 布局 ID | 显示内容 |
| --- | --- | --- |
| 1×3 原版 | `commuter--platform-1x3` | 单站台，不显示号码，本班与后两班 |
| 1×3 A | `commuter--platform-1x3-a` | 单站台，首班色块左侧显示站台号 |
| 1×3 A 右 | `commuter--platform-1x3-a-right` | 单站台，后续两班在左，首班和站台号在右 |
| 1×4 | `commuter--platform-1x4` | 单站台，首班另列经由站，后两班有爱称栏 |
| 1×3、1×4 双站台 | `commuter--island-1x3`、`commuter--island-1x4` | 两侧分别显示本班和下一班，号码在靠股道的外缘 |
| 2×1 | `commuter--platform-2x1` | 上半保留首班，下面翻停站表和后续两班 |
| 3×5 | `commuter--station-3x5` | 六行等高出发表，小线路标，最右列查站台 |
| 3×5 线路运行状况 | `commuter--status-3x5` | 最多六条线路，显示正常、延误、停运等状态和双语说明，可按运营商轮播 |

**大厅组合翻页**。先绑定车站并选 `commuter--station-3x5`，再在「组合翻页」点 `commuter--status-3x5`。命令为 `/fta pids set <屏幕> page commuter--status-3x5`，再次执行可移除。只看状态时可把状态屏设为主布局，仅绑定运营商。两种屏的线路标都保持线路原色。顶栏左侧叠放站名或运营商的主副语言，中间留白，右侧时钟独占一栏。状态屏通过 `<title size="0" secondary="0" />` 隐藏页名。轮播标签只使用时钟左侧的预留区域，空间不足时先收起其他运营商，再退回页码。状态组件的 `ruled="true"` 使用细分隔线与双语表头，异常状态用文字色区分，省略属性则保留 Classic 的反白色块。

也可以用 `/fta pids set <屏幕> layout commuter--platform-1x3-a` 或 `/fta pids give commuter--platform-1x3-a`。股道在看屏者右侧时可选「站台号右」，或用 `/fta pids set <屏幕> layout commuter--platform-1x3-a-right`。换回 Classic 原版用 `platform-1x3`。运行 `./gradlew commuterStyle`，解压 `build/pids/commuter.zip` 并改包 ID 即可另做一个版本。

- **副页对齐**。通勤横屏的表头和后续行共用车种、终点两列，左缘分别为 131 和 198 像素。警示页去掉上下各 5 像素的条纹后，分隔线位于第 51 像素。警示页按着色像素下缘对齐（从 0 开始计数）。站台号在 31 像素宽的数字列内水平居中，竖向对准双语警示标题区（y=13–42）的中线。单个数字高 28 像素，较宽的号码按列宽缩字。站台译名、分隔竖线、工程车译名和通过提示的下缘落在 y=42，下栏两组提示落在 y=106。没有译名时主行独占底边。普通副页按缩字后的实际笔画高度将整组文字居中。
- **车种与经由**。通勤屏用 `{train.type.secondary-or-via}` 在车种译名原位显示本班第一个有效经由站，跟随 Classic 的 `english-seconds` 和 `remark-seconds`（默认 6 秒和 4 秒）。无经由或关闭备注时保留译名。1×4 单站台首班已有常驻双语经由栏，只有后续两班轮换。双站台两侧同步。双站台首班、1×3 双站台后续班次和 2×1 竖屏表头的车种各占一行。默认前 3 秒显示主语言，接着 3 秒显示副语言，最后 4 秒有经由时显示经由，无经由时回到主语言。缺少译名时保留主语言。关闭备注仍会轮换车种语言。终点译名、时刻和状态不跟着换页。原有 `{train.type.secondary}` 始终取车种译名。
- **时间与颜色**。发车时间取本站表定时刻，按屏幕时区显示。本站终到保留班次，发车时间固定写「—」。其余班次缺表定时间时显示到站倒计时，再缺失则显示横线。晚点单独写在状态栏。日夜共用班次原色和对应的对比文字，禁乘列车使用固定的黄黑配色。
- **双站台**。将站牌位置投影到看屏方向的右轴。缺少坐标或投影重合时按站台号排序，背面反序。只绑一条股道时使用左栏。待定列车不占任一侧，改站台的车只在新股道出现。禁乘或通过时本侧优先警示，另一侧继续报车。通过警示从最后一次看到通过车起按股道分别保持 `render.notice-pin-seconds` 秒。公共公告、宣传和礼仪页沿用整屏轮播，双站台不混排两列车的车厢图。
- **混线提示**。1×3 三种单站台横屏和 1×4 单站台横屏比较当前可见班次的线路代码与原始线路色。有不同线路时，后续两行都在发车时间前显示本班号牌。号牌采用 27×21 像素，和 `MT`、`DS` 这类奇数宽高的字形匹配，左右、上下分别等距。号牌和时刻之间留 3 像素。同线时保留原来的时间和状态列宽。
- **单站台横屏**。本班、提示、后续三行用于礼仪、十周年、站台变更和进站画面。没有后续车时提示居中。1×3 A 副页的右上角通常显示站台号，取消、站台待定或变更时优先显示对应状态。进站画面读取本班实际进站状态，与声音开关和聊天通知独立。普通公告保留原文分页，未配置引导路线时不编造换站台路径。空位按已有座位占用率分级，未配置座位显示横线，满座显示 0。通勤横屏下方只保留三档图例，不显示全列合计或乘车建议。余座、联挂、分行和解编后页面共用车厢宽度，按八节编组计算上限（1×3 每节 43 像素，1×4 每节 59 像素），车间距 3 像素。短编组整列居中，长编组或拆开后的间隙放不下时全列等宽缩窄。首节外侧保留小窗，车头朝右时小窗和编号顺序随之镜像，文字保持正向。分行与联挂从车头起算车号，保留已拆开间隙和虚线。长标题上下分行，给车头文字留出独立空间。禁乘和通过安全提示不显示后续车。
- **竖屏**。普通页最多四站，经由、取消或联挂提示会减少可用行数。进站或停靠中只翻停站，页码不把暂时跳过的后续页算进去。无可乘列车时沿用原有空屏和叫车提示。
- **排版**。单站台到发和大厅逐列用 XML 排版。长字段先逐档缩字，再在列内省略，副语言可按词省略。`header.{line,platform,destination,departure,departures,service,status}` 分别支持 `.primary` 和 `.secondary`，例如 `{header.departure.primary}`。`{train.via.primary}` 与 `{train.via.secondary}` 只在首班绑定第一个经由站，含本地化标签。
- **组合组件**。`<screen commuter="compact">` 与 `numbered` 需要 `single-platform="true"` 和到发循环，分别选择无号码或带号码的紧凑副页。`island` 使用空的 1×3 或 1×4 根元素，`portrait` 搭配 2×1 的停站表。紧凑副页、双栏和竖屏头部由 Java 组合绘制。需要完全自定义副页时可去掉横屏的 `commuter` 属性，直接使用 `slides/` 模板。

执行 `./gradlew test --tests '*PidsRendererTest.commuterPreview'`，在 `build/reports/pids/commuter/` 检查日夜、长站名、空屏、单班及六类副页。参见[设计与预览](../design/pids-style/commuter.md)。

## 做一个可单独选择的站台屏

1. 复制 Classic 目录，把 `pack.xml` 改为 `<style format="1" id="sur" name="SUR Central" />`。ID 用 1–32 个小写字母、数字、下划线或连字符，以字母或数字开头，不能包含连续两个连字符。
2. 在 `pages/` 只保留 [platform-1x3.xml](../../src/main/pids-style/classic/pages/platform-1x3.xml)。改 `style.css` 的 `.dark` 中的 `background`，或修改 `.row-lead` 的 `panel`。改变列宽时同步修改相邻列的起点。
3. 在副本根目录执行 `zip -X -r ../sur.zip pack.xml style.css pages slides`。未使用副页时省略 slides。所有入口直接位于 ZIP 根目录，避免附带父目录、编辑器缓存或系统隐藏文件。
4. 放入 `plugins/FetaruteTCAddon/pids/style/`，执行 `/fta reload`。用 `/fta pids give sur--platform-1x3` 领取安装纸，或对已有同尺寸站台屏执行 `/fta pids set <屏幕> layout sur--platform-1x3`。换回原版使用 `platform-1x3`。站台号在右的版本加 `-right`。
5. 切换白天和夜间外观，检查长站名、工程车、通过和取消。确认没有遮住禁乘提示。已有翻页组合仍按各页的布局 ID 选择样式。

同名页面以包 ID 区分。文件名去掉 `.xml` 后用 1–48 个小写字母、数字、下划线或连字符，以字母或数字开头。信号员控制台沿用 `/fta signal console give`。使用 `classic` 作为包 ID 会全局覆盖内置页面，必须包含全部 13 个布局。原 `pids/layouts/*.yml` 仍优先于同名 ZIP 页面，使用原日夜色板。

## 如何读页面

`screen` 的 `rows` 和 `cols` 是地图块数，每块 128 × 128 像素。组件按 XML 顺序绘制。位置相对画布，组件内部的列位置相对组件左缘。用 `mirror="true"` 可由站台屏自动派生镜像页面，限 platform、clock、line-band、departures 组件。镜像仅调换组件位置，文字保持正向。

| 示例 | 组件和用途 |
| --- | --- |
| platform-1x3、platform-1x4 | platform 站台号、clock 时钟、line-band 线路色带、departures 到发表 |
| platform-group-1x3、platform-group-1x4 | 多站台编号和到发股道 |
| platform-2x1 | stop-list 后续停站 |
| station-3x5 | station-title 标题、line-strip 线路列表、带表头的到发表 |
| status-3x5 | line-status 运行状况大行和小行 |
| yard-3x5、yard-4x8 | yard 站场图、yard-legend 图例 |
| signalbox-3x5、signalbox-4x8 | yard 站场图、train-list 列车表、signal-buttons 操作区 |

到发表的 `columns` 定义列边界，`row` 按顺序绑定到发记录，`count` 表示重复行数。每行可分别设置 badge、destination、platform 和 arrival。车种、终点、ETA、禁乘状态等由已有视图提供，模板无需复制调度逻辑。

## CSS 子集

```css
clock { size: 20px; }
.row-lead { height: 52px; panel: true; }
.dark { background: #191919; text: #ffffff; }
```

组件名选择器会影响同名的所有节点。类选择器通过 `class="row-lead"` 引用，可用空格分隔多个类。优先级从低到高为组件名、类、XML 属性。同级按 CSS 文件顺序覆盖。属性名与原布局的组件参数一致。像素值可写整数或带 px，字号仍受像素字体限制。颜色使用 #RRGGBB，.dark 和 .light 中省略的颜色继承对应默认值，最终由地图调色板量化。

这是面向铁路组件的声明式格式。当前没有浏览器盒模型、任意表达式、脚本、外部资源、图片、动画和自定义字体。工程车等禁乘列车的临站整屏警示与设备测试卡仍由内置逻辑绘制。

## 自定义轮播副页

[Classic 的六个副页](../../src/main/pids-style/classic/slides/) 各自对应一种已有状态。副页与主页共用 CSS 和色板。运行时先确定该显示哪类内容，再用当前布局所属的包绘制。写一个模板不会新增轮播时段，也不会改变进站、停靠、通过和重要公告的优先级。2×1 停站屏仍按停站表规则翻页，不会多出车厢页。

同一类模板按尺寸、通用模板、内置默认值的顺序选择。例如 1×3 横屏先用 `slides/1x3/courtesy.xml`，没有时用 `slides/courtesy.xml`。2×1 的目录名为 `2x1`。镜像页继承同尺寸副页。旧包不需要新增文件。

| 文件 | 可用自适应组件 | 可绑定数据 |
| --- | --- | --- |
| courtesy.xml | notice 图标、标题与说明 | 双语 title、body |
| passing.xml | 必须以 notice 开头，后面只能跟可选的 line-band，确保安全提示不会被覆盖 | 由 notice 保留双语提示 |
| bulletin.xml | bulletin-header 标签和页码，必需的 bulletin-body 分页正文 | 双语 label、title 和 page.number、page.count |
| campaign.xml | campaign-art 原活动画面，clock 沿用主页时钟 | clock、brand、period、双语 title 和 body。纯图形活动没有文案字段值 |
| vacancy.xml | train-header、必需的 car-list、legend 提示与图例 | 双语 destination、advice、many、some、few 及车厢页公共字段 |
| division.xml | train-header、必需的 car-list，含分段括号与去向 | 双语 title 及车厢页公共字段 |

副页根元素为 `<slide>`。可像 [Metro](../../src/main/pids-style/metro/slides/) 选用 `<slide variant="round">`。横屏礼仪、通过和带标志的活动共用圆标、标题与下方双语说明区。通过页的变体也决定 1×3 和 1×4 禁乘警示的排版。公告保留原分页正文，空位与分行页的车厢图上方复用到站分钟格。无品牌标志的活动继续绘制活动原画。

[Retro](../design/pids-style/retro/README.md) 在 `pack.xml` 声明 `<style format="1" id="retro" name="Retro" dot-pitch="2" />`。包级灯距支持 1 和 2。省略时保持地图像素坐标。选择 2 时，主页、所有副页、缺省模板及工程车警示都在逻辑灯阵上绘制，适用于单行、至少三块地图宽的横屏。主页支持 XML 图元、到发循环、时钟和线路色带。副页使用普通 `<slide>`，不能切换为 `round` 或让局部车厢使用独立灯距。

每张地图提供 64 × 64 格。位置、宽高、间距、字号和 CSS 尺寸均按格解释，即使带有 px 后缀。建议用 10 或 12 格字及其整数倍。编译器按逻辑边界检查所有组件。字宽测量、换行、裁剪和图形合成都在同一分辨率下完成。输出时每格仅写入地图的 `(2x, 2y)`，其余像素为主题背景。地图数量、屏幕绑定和轮播时机不变。点阵 `train-header` 对齐线路、车种、标题和到站信息，分段括号和双语去向随车段移动。公告正文按 10 格字预检和分页。通过页保留系统警示，标题限 10 或 12 格。

从旧点阵包迁移时，删除主页的隔行和隔列遮罩，把坐标、尺寸和字号换算为灯数，保留 `rows`、`cols`、`offset` 和 `limit`。单格图元宽高至少为 1。未启用包级灯距的旧包仍可单独使用 `<slide variant="matrix">`，加载时会把该页的地图像素尺寸换算为灯数。执行 `./gradlew retroStyle` 可生成外部样例 `build/pids/retro.zip`。

自适应组件放在根下，按 XML 顺序绘制。各页都可用 `<line-band/>` 继承主页色带。除通过页外可混排 text、rect、line、row、column、stack、spacer，不支持到发循环或到发行条件。通用模板的固定坐标要能放进采用该模板的各个布局。公告正文沿用发布时的分页区域，横屏从 y=46、竖屏从 y=44 起排，竖屏标题已含在正文中。自定义页眉请预留正文空间。

例如将下列文件放在 `slides/1x3/courtesy.xml`，按标题和说明分组，各自先显示主语言，再显示副语言。所有文案来自 `pids.board.notice`，切换语言时不必重做样式。

```xml
<slide>
  <rect width="6" height="120" color="info"/>
  <column x="18" y="12" gap="6">
    <text width="352" size="24">{title.primary}</text>
    <text width="352" color="muted">{title.secondary}</text>
    <text width="352">{body.primary}</text>
    <text width="352" color="muted">{body.secondary}</text>
  </column>
  <line-band/>
</slide>
```

`notice` 支持 `icon-side="left|right"` 和 `title-size="12|20|24"`。竖屏图标居中。车厢页都可以读取 `{line.code}`、`{cars.count}`、`{eta.minutes}` 和双语 type、status、minutes。倒计时以外的状态没有分钟数。主副语言分别使用 `.primary` 与 `.secondary`。使用语言文件提供文案时，单节车厢对应主副语言的 `-one`、`-one-secondary` 两个键。站名取站点数据，公告取运营方输入。活动可以实现 `PidsCampaignArt.Captioned` 提供排版所需的文案。

```xml
<slide>
  <train-header/>
  <car-list y="44" inset="8" height="24" gap="4"/>
  <legend/>
  <line-band/>
</slide>
```

车厢行上缘为 y，左右边距 inset 为 0–48，车高 height 为 12–64，车间距 gap 为 0–16，均以当前画布单位计，也可写在 CSS 类中。空位页沿用 TC 座位状态和空位数，未配置座位的车厢为空心。可在 `car-list` 中放入一个 `<car color="{car.level.color}"><text size="10">#{car.number} {car.vacant}</text></car>`。车号由车头起算，字号可选 10、12、20 或 24，不能大于车高。文字过宽时优先保留空位数。车厢内的 `text` 默认按节独立缩字（`fit="individual"`）。设置 `fit="uniform"` 后，按最宽的标注为整列选择相同字号，连续画布最小为 10 像素，整屏灯阵放不下两位数时回退到 3×5 字模。分行、解挂后和联挂时，车厢图随实际朝向绘制，并保留实心、空心、虚线和去向。分段说明跟随车厢行，车底以下常规页需留 44 像素，整屏灯阵需留 28 格（56 地图像素）。

[Retro](../design/pids-style/retro/README.md) 的分行页与空位页共用一组车厢尺寸。两页的 `car-list` 都支持 `center-ink="true"`，按可见笔画居中车内数字与分段双语去向。省略或填 `false` 时沿用原来的字体度量。

连续像素画布的两种车厢图均可单独设置 `dot-pitch="2"`，也可在 CSS 中写 `dot-pitch: 2px`。车身、车窗、车内文字和站台线按屏幕左上角为原点，每隔两个地图像素点亮一颗灯。车宽和车间距按整颗灯排布。车内小于 20 像素的数字使用 3×5 灯字形，带文字前缀的标注在小字号下回退到余座数。非点阵副页省略灯距或设为 `1` 时使用连续像素。

空位页可用 `<car-list dot-pitch="2" fill="outline" />` 点亮车厢轮廓和数字。有座车厢用双排底灯，未配置座位时用单排底灯和横线。省略 `fill` 或填 `solid` 时使用实心车身和反白数字。分行页的实心、空心和虚线由分段状态决定，不能设置 `fill`。

仅分行页可以在 `car-list` 上指定 `color`，例如 `<car-list y="44" inset="8" height="28" gap="4" color="green" center-ink="true" />`。可在 XML 中绑定 `{train.line.color}` 取线路原色，或使用默认的 `{train.badge.color}` 取班次色牌颜色。主题色和 `#RRGGBB` 也可在 CSS 类中设置，XML 属性优先。实心填色、空心和虚线描边共用该色，描边对比度不足时使用正文色，停用段保留次要文字色。空位页的车色始终取自各节余座等级。

`./gradlew test --tests '*PidsRendererTest.classicSlidePreview'` 对比 Classic 与默认组件的日夜像素，输出 20 张地图色板预览到 `build/reports/pids/slides/`。

## 加载与验证

启动或 `/fta reload` 时编译，帧刷新不解析文件。只接收 pack.xml、style.css、pages/*.xml 和下文列出的 slides 模板，禁用 DTD 和外部实体。每包最多 64 项、展开总量 1 MiB，每份 XML 至多 512 个元素、深度 16，CSS 至多 512 条规则。解析或布局校验失败会记录警告，同路径重载保留最近一次可用包。删除 ZIP 后重载卸载，缺失页面沿用原同尺寸回退。重启不保留内存中的上次版本。

执行 `./gradlew test --tests '*PidsStylePackTest' --tests '*PidsRendererTest.classicPixelPreview'` 可验证内置包的布局和日夜配色，并将 13 种布局的 26 张日夜预览写到 `build/reports/pids/`。预览使用固定测试数据，先逐像素比较新旧 RGB，再输出地图量化后的 PNG。修改 Classic 源文件的外观会使基准对比失败，制作独立变体请复制后改 ID。

## 基础组件与数据绑定

执行 `./gradlew duoStyle` 得到 `build/pids/duo.zip`。把它放进插件的 `pids/style/` 后执行 `/fta reload`。在同尺寸屏幕上选择 `duo--board`（1×3）或 `duo--vertical`（2×1）。对应的 [横版 XML](../../src/main/pids-style/duo/pages/board.xml) 和 [竖版 XML](../../src/main/pids-style/duo/pages/vertical.xml) 共用 [style.css](../../src/main/pids-style/duo/style.css)。这是独立示例包，不会自动装到服务器。

### 两种翻页

- 2×1 **停站表**显示同一班车的后续车站。使用 [Classic 的 stop-list](../../src/main/pids-style/classic/pages/platform-2x1.xml)，组件按可用高度和备注占用决定每页站数。在 `stop-list` 上设 `show-via="false"` 可同时关闭终点下方的经由提示和停站表里的经由标记。经由站仍列为停车站，分页不为隐藏的提示留空。省略该属性时保留经由信息。翻完停站后可显示后续列车、公告等页面。停留时间在 `pids.yml` 的 `render.stop-page-seconds`，默认 8 秒。下一班变更后，停站表回到第一页。
- **自定义到发列表**可按班次分页。需要翻页时，在一个 repeat 上设置 `limit` 和 `page-seconds`。先按线路与站台筛选，再按班次切页，末页不会复用旧行。省略 `page-seconds` 时仅显示前 limit 行。一屏有多个组合布局时，每轮轮到这个布局就推进一页，停留时间沿用组合翻页配置。单布局使用同站同步时钟，进入时可能正好位于第 2 页。没有车时显示 1/1，使用 empty 条件自定义提示。

下面是可直接放入包内 `pages/mini.xml` 的 2×1 到发屏。每页显示三班，每 8 秒切换。页码从 1 开始。

```xml
<screen name="双语竖屏" rows="2" cols="1">
  <text x="4" y="4" width="120">{station.primary}</text>
  <repeat items="{departures}" y="24" height="66" gap="2" limit="3" page-seconds="8">
    <rect width="128" height="16" color="{train.badge.color}" />
    <text x="4" y="2" width="120" color="{train.badge.ink}">{train.line.code} {train.type.primary}</text>
    <text x="4" y="18" width="120">{train.destination.primary}</text>
    <text x="4" y="32" width="120" size="10" color="muted">{train.destination.secondary}</text>
    <text x="4" y="48" width="120" color="{train.status.color}">{train.eta.minutes} {train.status.primary}</text>
  </repeat>
  <text x="4" y="88" width="120" when="empty">{empty.primary}</text>
  <text x="4" y="238" width="120" align="right">{page.number}/{page.count}</text>
</screen>
```

### 组件规则

[Commuter 主页](../../src/main/pids-style/commuter/pages/platform-1x3.xml)使用 `<screen single-platform="true" …>` 只绑定一个站台，保留副页轮播，不绘制号码。该属性仅用于带到发循环或停站表且没有 `platform` 组件的页面。省略时保持原来的站台选择规则。

- `text` 必填 width，正文和 value 属性任选其一。支持文字与多个字段混排。size 为字号和高度，默认 12，支持 10 或 12 的整数倍，最高 120。align 可为 left、center、right。左右对齐取字形可见边缘，居中时按可见笔画在框内水平、垂直居中，奇偶像素不匹配时两侧留白相差 1 像素。可指定 `min-size`，超宽时按可用像素字号逐档缩小，在原高度内垂直居中，最小字号仍超宽才省略。默认 `overflow="ellipsis"` 按字形省略，`overflow="words"` 优先从单词边界省略。绘制前按实际字形调整基线，为 y、g 等字母的下伸笔画留出空间。字形本身高于字号时居中裁切，不侵入相邻行。
- 在 `repeat` 上设置 `arrival-fill="line"`，并在行首放置覆盖整行的 `rect`（颜色为 `background` 或 `panel`）。载客进站时这些底色随线路切换，文字与线路标自动使用对比色，分隔线沿用原色。默认 `none` 保持原有行配色。
- `arrival-cell` 在到发循环中绘制剩余分钟及双语单位，例如 `<arrival-cell x="264" y="10" width="112" height="56" />`。最小 48×24，颜色由主题提供。载客进站时使用线路色底，主副语言按字形右缘对齐，停靠时默认使用主题提示色底，取消时改写状态。包根 `pack.xml` 设置 `boarding-fill="line"` 后，载客停靠与进站共用线路色，配合 `arrival-fill="line"` 可铺满整行。省略或填 `theme` 保留默认行为。宽度达到 108 像素可并排显示提示和分钟，窄格优先显示提示，计划班次从 76 像素起可同时显示分钟。
- 包根 `pack.xml` 设置 `timing="countdown"` 可省略到发数据中的正晚点标签，保留通过、改站、计划等提示，并在停站屏使用同款分钟格。`timing="signal"` 以信号角标标记实时倒计时，省去计划标签，其他运营提示优先。默认 `full` 保留正晚点。圆标与此选项可分别启用。
- `group-platform` 用于到发循环，至少 80×28 像素。建议加 `when="grouped"`，组件同时排版站台号和场标，未设场标时自动改用公司名和场区码。
- `line-badge` 用于到发循环，指定 width 和 height（均至少 20 像素），自动读取线路码与班次颜色，取消时改画空心。包根 `pack.xml` 的 `<style line-badge="circle" … />` 让它与停站、线路状态、空位、分行等原生组件统一使用圆形标，按短边确定直径，字号随代码宽度缩小。省略属性保留矩形。
- `rect` 指定 width 和 height，`line` 省略一个维度时该维度为 1 像素。color 可用 #RRGGBB、text、muted、background、panel、outline、amber、red、info、green。行内还可绑定 train.line.color、train.badge.color、train.badge.ink 和 train.status.color，用单层花括号包围。线路色与工程车的黄黑警示色可独立取用。动态颜色在 XML 属性中写。
- `row`、`column`、`stack` 分别横排、竖排和层叠。子组件使用容器内的坐标。row 与 column 按子组件尺寸推进，可设 gap，spacer 占用固定宽或高。声明容器尺寸时子元素须放得下。repeat 的 height 是单行高度，子元素相对每行左上角定位。
- `repeat` 只支持一层，集合为 `{departures}`，变量固定为 train，limit 为 1–32。`offset` 从 0 起算，跳过前面若干班，offset + limit 最多 32。分页时 offset 必须为 0，只允许一个 repeat，不能与原生 departures 同页。单页展开最多 1024 个节点。基础组件用于到发屏，可以和原生时钟、站台号等平级混排。停站表、线路状态屏、站场图和控制台使用各自的原生组件。基础组件不支持 mirror 镜像。
- text、rect、line 的 `when` 默认 always。行内外均支持 grouped（当前有合屏班次）和 single-station（未显示合屏班次）。行外支持 empty（没有班次）和 occupied（至少一班），行内支持 brand、no-brand、cancelled、countdown、no-countdown、scheduled、unscheduled，后两项按是否存在本站表定发车时刻判断。行内的 `mixed-lines` 和 `single-line` 按本页所有可见班次判断是否混线，适用于文字和线路标。没有对应班次时整行不画。明确绑定单股道后，该股道有已确定站台的禁乘列车进站或停车时，原生安全提示优先。

### 数据字段

| 作用域 | 可用字段 |
| --- | --- |
| 全屏 | clock、platforms、page.number、page.count |
| 全屏双语 | station、minutes、empty、call、header.arrival |
| 每班 | train.operator、train.line.code、train.platform、train.platform.company、train.platform.area、train.departure、train.departure-or-eta、train.eta.minutes、train.eta.short |
| 每班双语 | train.type、train.destination、train.brand、train.status、train.via |

`{train.operator}` 在合屏时给出线路运营商代码。`{train.platform.company}` 和 `{train.platform.area}` 按班次数据的来源站给出站台所属公司和场区，单站时均为空。可在 repeat 外独立放置 `{call.primary}` 与 `{call.secondary}`，仅在站台屏有空位且可叫车时有值。

`train.departure` 为表定发车时间，缺失时为空。`train.departure-or-eta` 用于发车栏，本站终到返回「—」，其他班次优先用表定发车时间，缺失时回退到 `train.eta.short`。`train.eta.short` 为数字与本地化分钟单位，非倒计时状态为 `--`。双语字段加 `.primary` 或 `.secondary`，例如 `{train.brand.secondary}`。名称来自站点主数据、语言文件和 [特急配置](pids-special-services.md)，不会自动翻译。副名缺失时返回空串。终点和特急爱称分别取值，禁乘车的终点格使用用途文案。没有倒计时的状态下 train.eta.minutes 为空，建议用 countdown 条件包住单位。绑定只读本站当前过滤后的视图，不执行脚本或反射。错误的绑定会阻止整个新包加载。

执行 `./gradlew test --tests '*PidsComposerTest.xmlDuoBindsBothLanguagesAndCyclesThroughFilteredRows'` 会通过外部 ZIP 路径生成两种布局各两页的地图预览，结果在 `build/reports/pids/duo--*.png`。
