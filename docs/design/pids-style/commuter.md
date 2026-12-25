# Commuter 通勤铁路站台屏 · 样式探索

## 已实现 · 九个可选布局

在配置棍菜单的「样式」中点 Commuter，再在「布局」选择同尺寸变体。单站台横屏混线时，后续两班均在时间前显示线路色号牌。同线时保持原有布局。车站到发屏固定一页，本站终到班次保留，发车栏显示「—」。[布局 ID、使用说明与 XML 接口](../../dev/pids-style.md#commuter-通勤铁路) · [内置样式包](../../../src/main/pids-style/commuter/pages/)

以下用固定班次经过插件渲染器和 Minecraft 地图调色板生成，保留原始像素。昼夜切换只改屏幕底色、普通文字和提示色。双站台的号码始终在外侧，竖屏上方保留本班。进站提示跟随班次状态，实际声音继续由原有广播模块负责。滚动到下方可对照早期设计稿。

### 车种译名与经由

同一块 3×5 出发屏上，只有经由海湾的两班 WS 各停会切换车种副行。对照两帧，站名、车种主行、站台和时刻保持原位。横屏使用同一节奏，1×4 单站台首班保留独立的双语经由栏。双行车种回到主页时，副行先显示译名。

![车种译名，默认 6 秒](commuter/runtime-service-en.png)

![经由站，默认 4 秒](commuter/runtime-service-via.png)

### 单站台与大厅

![1×3 原版](commuter/runtime-board-dark.png)

![1×3 A 站台号在左](commuter/runtime-platform-1x3-a-dark.png)

![1×3 A 站台号在右](commuter/runtime-platform-1x3-a-right-dark.png)

![1×4 单站台](commuter/runtime-platform-1x4-dark.png)

![3×5 车站出发](commuter/runtime-station-3x5-dark.png)

![3×5 线路运行状况](commuter/runtime-status-3x5-dark.png)

<details>
<summary>查看日间对照</summary>

![1×3 原版](commuter/runtime-board-light.png)

![1×3 A 站台号在左](commuter/runtime-platform-1x3-a-light.png)

![1×3 A 站台号在右](commuter/runtime-platform-1x3-a-right-light.png)

![1×4 单站台](commuter/runtime-platform-1x4-light.png)

![3×5 车站出发](commuter/runtime-station-3x5-light.png)

![3×5 线路运行状况](commuter/runtime-status-3x5-light.png)

</details>

### 双站台与竖屏

双站台首班、1×3 双站台的后续班次和竖屏表头用同一格轮换车种。以下三帧中，左侧后续班次先显示「各停」，再显示「Local」。首班经由海湾时，第三帧在首班车种栏显示「经由 海湾」。站名、时刻和状态保持原位。

![1×3 双站台，车种主语言](commuter/runtime-island-1x3-dark.png)

![1×3 双站台，车种副语言](commuter/runtime-island-1x3-translated-dark.png)

![1×3 双站台，首班经由海湾](commuter/runtime-island-1x3-via-dark.png)

![1×4 双站台](commuter/runtime-island-1x4-dark.png)

![2×1 停站](commuter/runtime-stops-dark.png)

![2×1 后续班次](commuter/runtime-following-dark.png)

<details>
<summary>查看日间对照</summary>

![1×3 双站台](commuter/runtime-island-1x3-light.png)

![1×4 双站台](commuter/runtime-island-1x4-light.png)

![2×1 停站](commuter/runtime-stops-light.png)

![2×1 后续班次](commuter/runtime-following-light.png)

</details>

### 紧凑副页

同尺寸屏幕按八节编组确定车厢宽度上限。对照三节和八节的余座图，短编组居中，首节的小窗靠车头一侧。联挂时车号与小窗同时显示，虚线表示待联挂车厢。

![进站](commuter/runtime-compact-arrival-dark.png)

![三节，车头朝左](commuter/runtime-compact-seats-three-dark.png)

![八节，车头朝右](commuter/runtime-compact-seats-dark.png)

![本站联挂，车头朝右](commuter/runtime-compact-join-dark.png)

![解挂](commuter/runtime-compact-split-dark.png)

![禁乘](commuter/runtime-compact-work-dark.png)

![站台变更](commuter/runtime-compact-change-dark.png)

![礼仪](commuter/runtime-compact-order-dark.png)

![十周年](commuter/runtime-compact-promo-dark.png)

<details>
<summary>查看日间对照</summary>

![进站](commuter/runtime-compact-arrival-light.png)

![三节，车头朝左](commuter/runtime-compact-seats-three-light.png)

![八节，车头朝右](commuter/runtime-compact-seats-light.png)

![本站联挂，车头朝右](commuter/runtime-compact-join-light.png)

![解挂](commuter/runtime-compact-split-light.png)

![禁乘](commuter/runtime-compact-work-light.png)

![站台变更](commuter/runtime-compact-change-light.png)

![礼仪](commuter/runtime-compact-order-light.png)

![十周年](commuter/runtime-compact-promo-light.png)

</details>

---

## 1×3 特殊页 · 满宽设计稿

主页保留原版和 A。特殊页采用 Classic 的横向排法，顶部一行核对本班，内容按需要占用下方整行或两行。这里保留定稿时的固定样例，便于与上方实际渲染对照。

- **空位与解挂**共用 8 节编组。车头在右，空位按现有座位占用率分级，绿色低于 50%，黄色从 50% 至不足 80%，红色从 80% 起。横线表示未配置座位，0 表示满座。解挂页改标车号，车号从车头起算。
- **广播、短宣传和乘车提示**使用中间一行，底部留给下一班。实际进站画面由首班状态触发。没有后续班次时不保留空的信息行。
- **站台变更**只强调新站台，底部示例路线应由运营方提供。**工程车和通过**使用固定黑底黄字，警示优先，不轮播后续车。

**车厢空位 · 带站台号**

![车厢空位 · 带站台号](commuter/compact-seats-dark.png)

**车厢空位 · 无站台号**

![车厢空位 · 无站台号](commuter/compact-seats-plain-dark.png)

**解挂分行**

![解挂分行](commuter/compact-split-dark.png)

**进站广播同步**

![进站广播同步](commuter/compact-announce-dark.png)

**Fetarute 十周年**

沿用 Classic 十周年页的 Fetarute 标志矢量路径和昼夜配色，按 36 × 36 像素绘制。中间一行保留周年标题、月份和双语致谢，上下两行继续显示本班和下一班。

![十周年 · 带站台号](commuter/compact-promo-dark.png)

![十周年 · 无站台号](commuter/compact-promo-plain-dark.png)

**乘车提示**

![乘车提示](commuter/compact-courtesy-dark.png)

**站台变更**

![站台变更](commuter/compact-notice-dark.png)

**工程车**

![工程车](commuter/compact-work-dark.png)

**列车通过**

![列车通过](commuter/compact-pass-dark.png)

<details>
<summary>日间对照（工程车与通过页昼夜相同）</summary>

**车厢空位 · 带站台号**

![车厢空位 · 带站台号](commuter/compact-seats-light.png)

**车厢空位 · 无站台号**

![车厢空位 · 无站台号](commuter/compact-seats-plain-light.png)

**解挂分行**

![解挂分行](commuter/compact-split-light.png)

**进站广播同步**

![进站广播同步](commuter/compact-announce-light.png)

**Fetarute 十周年**

![十周年 · 带站台号](commuter/compact-promo-light.png)

![十周年 · 无站台号](commuter/compact-promo-plain-light.png)

**乘车提示**

![乘车提示](commuter/compact-courtesy-light.png)

**站台变更**

![站台变更](commuter/compact-notice-light.png)

</details>

---

## 1×3 单站台 · 特殊页左右分区（早期对照）

保留原版和 A，B、C 作为历史对照。以下是早期左右分栏草稿。最终选用了上方的满宽设计。

| 场景 | 原版 | A · 融合式 |
| --- | --- | --- |
| 工程车 | ![工程车](commuter/special-work-base-dark.png) | ![工程车](commuter/special-work-a-dark.png) |
| 车厢空位 | ![车厢空位](commuter/special-seats-base-dark.png) | ![车厢空位](commuter/special-seats-a-dark.png) |
| 解挂分行 | ![解挂分行](commuter/special-split-base-dark.png) | ![解挂分行](commuter/special-split-a-dark.png) |
| 周年宣传 | ![周年宣传](commuter/special-promo-base-dark.png) | ![周年宣传](commuter/special-promo-a-dark.png) |
| 进站广播同步 | ![进站广播同步](commuter/special-announce-base-dark.png) | ![进站广播同步](commuter/special-announce-a-dark.png) |
| 列车通过 | ![列车通过](commuter/special-pass-base-dark.png) | ![列车通过](commuter/special-pass-a-dark.png) |
| 乘车提示 | ![乘车提示](commuter/special-courtesy-base-dark.png) | ![乘车提示](commuter/special-courtesy-a-dark.png) |

**站台变更 · 两版共用**

![站台变更](commuter/special-notice-base-dark.png)

- **工程车和通过**优先显示禁乘提示，固定黄黑，不与宣传交替。示例为即将通过，停车作业时应换成对应动作。
- **空位**按车厢实际座位统计。占用率低于 50% 为绿，50% 至不足 80% 为黄，80% 起为红。空心横线表示未配置座位，红色 0 表示满座。车头文字随现场朝向换侧。
- **解挂**保留前后分段的去向。图例中后 3 辆去松林，前 3 辆去大港城。
- **宣传与乘车提示**沿用左右分区。周年示例采用固定活动配色。
- **进站广播**建议只在对应股道显示。用左侧确认列车，右侧短暂展示进站提醒，不跟随个人静音设置反复切换公共屏幕。
- **站台变更**保留受影响班次的发车时间和终点，暂时隐藏旧号牌，只突出新站台号。

<details>
<summary>日间对照（固定配色的页面不重复列出）</summary>

| 场景 | 原版 | A · 融合式 |
| --- | --- | --- |
| 车厢空位 | ![车厢空位](commuter/special-seats-base-light.png) | ![车厢空位](commuter/special-seats-a-light.png) |
| 解挂分行 | ![解挂分行](commuter/special-split-base-light.png) | ![解挂分行](commuter/special-split-a-light.png) |
| 进站广播同步 | ![进站广播同步](commuter/special-announce-base-light.png) | ![进站广播同步](commuter/special-announce-a-light.png) |
| 乘车提示 | ![乘车提示](commuter/special-courtesy-base-light.png) | ![乘车提示](commuter/special-courtesy-a-light.png) |

**站台变更 · 两版共用**

![站台变更](commuter/special-notice-base-light.png)

</details>

---

## 1×3 单站台 · 号码位置对照

四版共用 210 像素的主色块和 174 像素的后续班次区。统一用 3 站台、WS 快速、大港城和同一发车时间比较。原版为已实现布局，A、B、C 是用项目渲染器绘制的静态方案。

| 方案 | 1×3 单站台 |
| --- | --- |
| 原版 · 无站台号 | ![原版 · 无站台号](commuter/number-none-dark.png) |
| A · 融合式 | ![A · 融合式](commuter/number-a-dark.png) |
| B · 角标式 | ![B · 角标式](commuter/number-b-dark.png) |
| C · 反白式 | ![C · 反白式](commuter/number-c-dark.png) |

- **原版**保留 190 像素的终点区，适合已有站台号标牌的位置。
- **A** 用一条细竖线隔出站台号。数字最大，终点区缩至 135 像素，时间与状态也共用较窄的空间。
- **B** 将号码与线路号、车种放在同一行，终点仍有 190 像素。上方的副语言车种需要留意长词。
- **C** 把反白号码放在左上角，保留整行发车时间和状态。终点区与 A 同宽。

<details>
<summary>日间对照</summary>

| 方案 | 1×3 单站台 |
| --- | --- |
| 原版 · 无站台号 | ![原版 · 无站台号](commuter/number-none-light.png) |
| A · 融合式 | ![A · 融合式](commuter/number-a-light.png) |
| B · 角标式 | ![B · 角标式](commuter/number-b-light.png) |
| C · 反白式 | ![C · 反白式](commuter/number-c-light.png) |

</details>

---

## 其他规格 · 设计预览

以下各款采用同一组虚构班次。图片由临时 XML 和项目像素字体离线绘制，按地图调色板转换后放大两倍。这里展示版式，实际可选布局及输出见本文开头。

### 1×3 单站台 · 外置号码草稿

![3 站台在左侧](commuter/family-left-dark.png)
![3 站台在右侧](commuter/family-right-dark.png)

此稿尝试了两个方向的号牌，最终采用色块内的 A 版。草稿中数字与双语站台标签上下居中。52 像素给号牌，176 像素给当前班次，156 像素给后续两班。翻转时移动整块区域，文字保持正常阅读方向。已有实体号牌时仍可选无号码版。

### 1×4 单站台

![单站台宽屏夜间](commuter/family-wide-dark.png)

宽屏把左侧终点放大至 36 像素，留出经由站的位置。右下角也放得下特急品牌。长终点优先，空间不足时先移除经由或品牌。

### 2×1 竖屏

| 沿途停站 | 后续列车 |
| --- | --- |
| ![竖屏停站表夜间](commuter/family-stops-dark.png) | ![竖屏后续班次夜间](commuter/family-following-dark.png) |

顶部 102 像素保留当前列车。下方先列四个停站，再显示两班后续车。停站多时建议按站序增加页数，保持表定时间不动。

### 1×3 与 1×4 双站台

![双站台窄屏夜间](commuter/family-island-dark.png)

![双站台宽屏夜间](commuter/family-island-wide-dark.png)

本例左端为 3 站台，右端为 4 站台。号码始终靠近对应股道。背面屏应对调两组站台及班次，不能按站台号大小排序。每侧独立取该股道最近两班，避免同一股道连续两班挤掉另一侧。窄屏将车种移到表定时间下方，宽屏单列车种。站台号只在需要区分候车位置的屏幕显示。

### 3×5 大厅出发屏

![大厅出发屏夜间](commuter/family-hall-dark.png)

按发车顺序排六个等高行。线路色仅用于小号线路标，晚点单独着色。表头统一标出发车时间、线路、车种、终点、状态和站台，乘客可沿最右列查找站台。「发车时间 / Departure」显示表定时刻，晚点单独写在状态列。

<details>
<summary>查看日间对照</summary>

![左侧号牌日间](commuter/family-left-light.png)
![右侧号牌日间](commuter/family-right-light.png)

![单站台宽屏日间](commuter/family-wide-light.png)

![竖屏停站表日间](commuter/family-stops-light.png)

![竖屏后续班次日间](commuter/family-following-light.png)

![双站台窄屏日间](commuter/family-island-light.png)

![双站台宽屏日间](commuter/family-island-wide-light.png)

![大厅出发屏日间](commuter/family-hall-light.png)

</details>

---

## 原版 · 1×3 单站台

[主页 XML](../../../src/main/pids-style/commuter/pages/platform-1x3.xml) · [副页 XML](../../../src/main/pids-style/commuter/slides/) · [使用说明](../../dev/pids-style.md)

左侧固定线路色，日间和夜间共用同一套对比文字。右侧展示后两班，终点和车种各有自己的宽度。本站终到的发车栏显示「—」，其他班次缺少表定时间时以带单位的到站倒计时替代。下图为实际样式包在固定样例上的地图调色板输出。

![夜间](commuter/live-board-dark.png)
![日间](commuter/live-board-light.png)

### 文字溢出

左侧终点可用 190 像素，右侧每班 84 像素。先降字号再省略，英文优先保留完整的词。特急品牌只在左侧独占一行。示例刻意让两班长站名同时出现，检查第三班倒计时和晚点状态是否还能读到。

![长站名和特急品牌](commuter/live-overflow-dark.png)

### 通用副页模板对照

![乘车提示](commuter/live-courtesy-dark.png)
![通过警示](commuter/live-passing-dark.png)
![公告](commuter/live-bulletin-dark.png)
![宣传](commuter/live-campaign-dark.png)
![座位空位](commuter/live-vacancy-dark.png)
![解挂分行](commuter/live-division-dark.png)

---

## 第五轮 · 左边看这班，右边看后两班（原稿）

![夜间，左侧为正在上客的大港城快速，右侧为海湾各停和北松林特急](commuter/split-dark.png)

![日间，深青色主区配白底后续班次](commuter/split-light.png)

左侧 210 像素给最近一班。先读终点和车种，再看底部的表定发车时间与上客状态。WS 是线路标，全屏不展示车次号。右侧两班各占 64 像素，保留表定时间，晚点单独标注。

这版更适合单线站台。右侧的四字以上站名与特急品牌需要另试排版。两张图均为固定样例，经项目 XML 渲染器离线绘制，未接入实时班次。

---

## 第四轮 · 简洁发车表

假设三班 WS 列车都开往大港城，乘客要找下一班快速。三版都让车种独立成列，主语言在上，第二语言在下。左侧时间始终为表定发车时间，07:52 的快速晚点 3 分钟，时间列仍保留 07:52。样张沿用现有「各停、快速、特急」译名。

### 03A · 等高三行

![单线发车表，时间右侧依次为车种、终点和状态](commuter/simple-a-dark.png)

**推荐给单线站台。** 线路号只在表头出现一次。三行的车种和终点一样大，找到「快速」后往左看时间、往右看晚点。特急品牌跟在终点后面，长站名时优先保留终点和车种。

### 03B · 每行标车次

![无表头，时间下方显示线路与车次，车种靠近状态](commuter/simple-b-dark.png)

适合多条线路共用的站台。左边细条跟随线路色，时间下方保留线路号和车次号。乘客可以按车次核对列车，代价是时间和车种隔得较远。

### 03C · 突出下一班

![深蓝底突出下一班，后两班沿用同一列顺序](commuter/simple-c-dark.png)

保留 02 的首班色块，线路色缩到左侧和首班车种。适合需要从远处确认即将发车的列车时使用。后两班车种字号较小，比较快慢车时 03A 更清楚。

<details>
<summary>查看三版日间效果</summary>

![03A 日间](commuter/simple-a-light.png)

![03B 日间](commuter/simple-b-light.png)

![03C 日间](commuter/simple-c-light.png)

</details>

以上为固定示例数据，经 XML 布局和项目内置字体渲染，按地图调色板转换后从 384 × 128 放大两倍。尚未接入实时数据或验证长站名布局。

---

## 第三轮 · 02「下一班」的大色块探索

沿用 02 的上下分区。首班占上半屏 64 像素，后续两班各占 32 像素。每行从左到右铺满，表定时间纵向对齐，状态贴右。WS 使用青色，NL 使用橙色。同一组班次只改变线路色覆盖范围，便于比较。

### 02A · 首班横幅接时间列

![夜间，深蓝色时间块和青色首班横幅，后续两班时间按线路着色](commuter/block-a-dark.png)

首班左侧 100 像素用深蓝衬出时间，剩余 284 像素铺线路色。后两班把线路色收进时间列。**建议先试这一版**，从远处能先辨认大字终点，走近后可以沿左边找下一班和后两班的时间。需要实测深色线路与深蓝时间块的区分度。

### 02B · 一整张地图给时间

![夜间，左侧 128 像素独立时间列，首班右侧深蓝底](commuter/block-b-dark.png)

色块在第一张地图的右缘切开，首班时间用 40 号字。右侧深蓝底保持固定，后两班的色牌包含线路和车种。适合乘客习惯按发车时间找车的车站，代价是首班的终点字号从 36 降到 30。

### 02C · 每班一条线路色带

![夜间，顶部整行青色，后两班的终点与车种使用各自线路色](commuter/block-c-dark.png)

首班整行使用线路色，后续两班只把时间留在中性色块中。晚点时右端另用深底亮字，避免橙色线路与警示色混淆。适合多条线路共用站台，连续三班同色时靠横线区分行。

<details>
<summary>查看 02A、02B、02C 的日间版</summary>

![02A 日间](commuter/block-a-light.png)

![02B 日间](commuter/block-b-light.png)

![02C 日间](commuter/block-c-light.png)

</details>

六张图都使用虚构班次、项目像素字体和地图调色板。实际接入时，应根据量化后的底色选择深浅文字，长终点优先于爱称。站台绑定与表定时间的数据要求见文末。

---

## 第二轮 · 三班同屏，先看什么？（存档）

这一轮比较了「发车表」与另外两种阅读顺序。 三个时刻都能从左列直接读出，最上方的「表定发车」说明它们的含义。第二班即使晚点 3 分，仍在 07:52 这一行找。站台已有固定标识，三版都让整行留给列车，不设站台号侧栏、站名或当前时钟。

### 01 · 发车表

![深色发车表，表定发车、线路与车种、开往、状态四栏](commuter/timetable-dark.png)

用 19 像素放一行中文表头，下面三行各 36 像素。时间和状态分居两端，线路色只用于线路号。中间留给终点，特急爱称排在终点旁。站名较长时优先保留终点，爱称移到详情页。普通班次保留空白，便于沿列扫读。

### 02 · 下一班

![线路色横贯首行，下一班开往大港城，下面保留两班](commuter/next-dark.png)

首班占 62 像素，后续两班各 33 像素。把首班发车时间嵌在线路色里，远处先看到时间和大字终点。下方两班沿用同一时间列和状态列。适合上车点附近，代价是后续列车的副语言更小。

### 03 · 按线路找车

![线路色牌贴左，目的地和经由居中，表定发车时间靠右](commuter/branch-dark.png)

把线路和车种合成贴边色牌，紧接着写终点。中间一栏依次展示特急爱称或能区分支线的经由站。时间与状态靠右，便于同一终点有多条走法时先挑线路。无表头时应在屏外注明时间含义。

<details>
<summary>比较三版日间配色</summary>

![日间发车表](commuter/timetable-light.png)

![日间下一班](commuter/next-light.png)

![日间按线路找车](commuter/branch-light.png)

</details>

以上为同一组虚构班次的排版样张。使用项目 XML 渲染器、像素字体与地图色板，384 × 128 像素放大两倍。时间、经由和状态均为示例，尚未接入实时数据。车厢空位、分行和停站详情仍留给独立副页。

---

## 第一轮 · 行高对照（存档）

![三行夜间版，07:43 大港城特急、07:52 海湾各停、08:06 北松林快速](commuter/three-dark.png)

这块屏装在已有固定站台标识的单一候车区。每班占一整行，取消站台号侧栏、站名和当前时钟，左列只写**本站表定发车时间**。同一站台的不同线路可以同屏。多站台共用的大厅屏仍需要标明乘车地点。

### 三种排法

同一块 1×3 横屏，原始画布 384 × 128 像素。以下均放大两倍。三组使用同一批虚构班次，便于比较字号和行距。

| 方案 | 行高（像素） | 后续列车 | 适用场景 |
| --- | --- | --- | --- |
| A · 两行 | 64 / 64 | 1 班 | 观看距离较远，需要明确标出「表定发车」 |
| B · 三行 | 43 / 43 / 42 | 2 班 | 快慢车共线，需要同时比较多班车 |
| C · 首班放大 | 56 / 36 / 36 | 2 班 | 靠近上车位置，重点确认眼前这一班 |

### A · 两班等高

![两班等高，发车时间上方标明表定发车](commuter/two-dark.png)

时间和终点最醒目。线路号、中文车种、副语言车种在同一色牌内纵排。两班都能留出解释时间含义的空间，代价是看不到第三班快速车。

### B · 三班等高

![三行日间版，首行使用浅灰底，发车时间使用深琥珀色](commuter/three-light.png)

首行只换底色和时间颜色，三行的数字、色牌和终点左缘完全对齐。列车离站后，下一行上移，乘客不需要重新找时间。英文紧跟对应中文，特急爱称与终点分开。普通班次不留爱称占位，长站名可使用中间整段。

| 横坐标（像素） | 内容 | 排版规则 |
| --- | --- | --- |
| 0–3 | 线路色条 | 工程车改用警示黄 |
| 4–83 | 表定发车 | 24 号、24 小时制，跨午夜按运营日期排序 |
| 84–153 | 线路与车种 | 线路号与主语言车种同排，副语言在下 |
| 154–301 | 终点与爱称 | 终点优先，长站名先收起爱称，再缩小字号 |
| 302–383 | 运行状态 | 右对齐，主语言在上，副语言在下 |

**需要实地确认**　没有表头时，乘客是否会把左列看成预计发车时间？可在屏幕外的固定标牌注明「表定发车」，也可以采用 A 版的行内说明。右侧保留状态，避免同时出现两个没有说明的时刻。

### C · 首班放大

![首班大字，下面两班采用紧凑行](commuter/lead-dark.png)

首行时间放大到 30 号，终点放大到 24 号。下两行仍保留双语终点和状态。第一班即将进站时容易辨认，但后续班次的副语言离分隔线更近，远处阅读需要实测。

## 晚点、取消与工程车

![三行异常状态，首班晚点五分，第二班取消，工程车通过](commuter/disruption-dark.png)

- **晚点**　07:43 保持不变。右侧写「晚点 5 分」，乘客仍然能按原班次查找。不用到站延误推算预计发车时刻。
- **取消**　保留原定时间并划线，状态写「取消」。保留线路和目的地，方便核对受影响的班次。
- **通过**　工程车用黄黑色牌，时间栏显示横线，避免把通过时刻当成可以上车的时间。临站时仍由整屏安全提示抢占。
- **临时加开**　没有表定发车时间时，使用带单位的到站倒计时，例如「7 分」，并明确标注加开。无法获取到站信息时显示横线。
- **停靠中**　保留表定发车时间，右侧显示「停靠中」。已离站的班次退出列表。仅有一班时留空后续位置，全部为空时使用本地化的无车提示。

<details>
<summary>查看其余日间样张</summary>

![两行日间版](commuter/two-light.png)

![首班放大日间版](commuter/lead-light.png)

![晚点、取消和工程车日间版](commuter/disruption-light.png)

</details>
