# PIDS 样式包 v1

[Classic 源文件](../../src/main/pids-style/classic/)随插件编译。执行 `./gradlew classicStyle` 得到 `build/pids/classic.zip`，插件资源路径为 `pids/style/classic.zip`。默认屏幕直接使用内置包，原有布局 ID 不变，无须安装或迁移。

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

副页根元素为 `<slide>`。自适应组件放在根下，按 XML 顺序绘制。各页都可用 `<line-band/>` 继承主页色带。除通过页外可混排 text、rect、line、row、column、stack、spacer，不支持到发循环或到发行条件。通用模板的固定坐标要能放进采用该模板的各个布局。公告正文沿用发布时的分页区域，横屏从 y=46、竖屏从 y=44 起排，竖屏标题已含在正文中。自定义页眉请预留正文空间。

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

车厢行上缘为 y，左右边距 inset 为 0–48，车高 height 为 12–64，车间距 gap 为 0–16，均以像素计，也可写在 CSS 类中。空位页沿用 TC 座位状态和空位数，未配置座位的车厢为空心。可在 `car-list` 中放入一个 `<car color="{car.level.color}"><text size="10">#{car.number} {car.vacant}</text></car>`。车号由车头起算，字号可选 10、12、20 或 24，不能大于车高。文字过宽时优先保留空位数。分行、解挂后和联挂时，车厢图随实际朝向绘制，并保留实心、空心、虚线和去向。分段说明跟随车厢行，车底以下需留 44 像素。

`./gradlew test --tests '*PidsRendererTest.classicSlidePreview'` 对比 Classic 与默认组件的日夜像素，输出 20 张地图色板预览到 `build/reports/pids/slides/`。

## 加载与验证

启动或 `/fta reload` 时编译，帧刷新不解析文件。只接收 pack.xml、style.css、pages/*.xml 和下文列出的 slides 模板，禁用 DTD 和外部实体。每包最多 64 项、展开总量 1 MiB，每份 XML 至多 512 个元素、深度 16，CSS 至多 512 条规则。解析或布局校验失败会记录警告，同路径重载保留最近一次可用包。删除 ZIP 后重载卸载，缺失页面沿用原同尺寸回退。重启不保留内存中的上次版本。

执行 `./gradlew test --tests '*PidsStylePackTest' --tests '*PidsRendererTest.classicPixelPreview'` 可验证内置包的布局和日夜配色，并将 13 种布局的 26 张日夜预览写到 `build/reports/pids/`。预览使用固定测试数据，先逐像素比较新旧 RGB，再输出地图量化后的 PNG。修改 Classic 源文件的外观会使基准对比失败，制作独立变体请复制后改 ID。

## 基础组件与数据绑定

执行 `./gradlew duoStyle` 得到 `build/pids/duo.zip`。把它放进插件的 `pids/style/` 后执行 `/fta reload`。在同尺寸屏幕上选择 `duo--board`（1×3）或 `duo--vertical`（2×1）。对应的 [横版 XML](../../src/main/pids-style/duo/pages/board.xml) 和 [竖版 XML](../../src/main/pids-style/duo/pages/vertical.xml) 共用 [style.css](../../src/main/pids-style/duo/style.css)。这是独立示例包，不会自动装到服务器。

### 两种翻页

- 2×1 **停站表**显示同一班车的后续车站。使用 [Classic 的 stop-list](../../src/main/pids-style/classic/pages/platform-2x1.xml)，组件按可用高度和备注占用决定每页站数。翻完停站后可显示后续列车、公告等页面。停留时间在 `pids.yml` 的 `render.stop-page-seconds`，默认 8 秒。下一班变更后，停站表回到第一页。
- **到发列表**按班次分页。在一个 repeat 上设置 `limit` 和 `page-seconds`。先按线路与站台筛选，再按班次切页，末页不会复用旧行。省略 `page-seconds` 时仅显示前 limit 行。一屏有多个组合布局时，每轮轮到这个布局就推进一页，停留时间沿用组合翻页配置。单布局使用同站同步时钟，进入时可能正好位于第 2 页。没有车时显示 1/1，使用 empty 条件自定义提示。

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

- `text` 必填 width，正文和 value 属性任选其一。支持文字与多个字段混排。size 为字号和高度，默认 12，支持 10 或 12 的整数倍，最高 120。align 可为 left、center、right。超宽省略。绘制前按实际字形调整基线，为 y、g 等字母的下伸笔画留出空间。字形本身高于字号时居中裁切，不侵入相邻行。
- `rect` 指定 width 和 height，`line` 省略一个维度时该维度为 1 像素。color 可用 #RRGGBB、text、muted、background、panel、outline、amber、red、info、green。行内还可绑定 train.line.color、train.badge.color、train.badge.ink 和 train.status.color，用单层花括号包围。线路色与工程车的黄黑警示色可独立取用。动态颜色在 XML 属性中写。
- `row`、`column`、`stack` 分别横排、竖排和层叠。子组件使用容器内的坐标。row 与 column 按子组件尺寸推进，可设 gap，spacer 占用固定宽或高。声明容器尺寸时子元素须放得下。repeat 的 height 是单行高度，子元素相对每行左上角定位。
- `repeat` 只支持一层，集合为 `{departures}`，变量固定为 train，limit 为 1–32。分页时只允许一个 repeat，不能与原生 departures 同页。单页展开最多 1024 个节点。基础组件用于到发屏，可以和原生时钟、站台号等平级混排。停站表、线路状态屏、站场图和控制台使用各自的原生组件。基础组件不支持 mirror 镜像。
- text、rect、line 的 `when` 默认 always。行外支持 empty，行内支持 brand、no-brand、cancelled、countdown。没有对应班次时整行不画。明确绑定单股道后，该股道有已确定站台的禁乘列车进站或停车时，原生安全提示优先。

### 数据字段

| 作用域 | 可用字段 |
| --- | --- |
| 全屏 | clock、platforms、page.number、page.count |
| 全屏双语 | station、minutes、empty |
| 每班 | train.line.code、train.platform、train.eta.minutes |
| 每班双语 | train.type、train.destination、train.brand、train.status |

双语字段加 `.primary` 或 `.secondary`，例如 `{train.brand.secondary}`。名称来自站点主数据、语言文件和 [特急配置](pids-special-services.md)，不会自动翻译。副名缺失时返回空串。终点和特急爱称分别取值，禁乘车的终点格使用用途文案。没有倒计时的状态下 train.eta.minutes 为空，建议用 countdown 条件包住单位。绑定只读本站当前过滤后的视图，不执行脚本或反射。错误的绑定会阻止整个新包加载。

执行 `./gradlew test --tests '*PidsComposerTest.xmlDuoBindsBothLanguagesAndCyclesThroughFilteredRows'` 会通过外部 ZIP 路径生成两种布局各两页的地图预览，结果在 `build/reports/pids/duo--*.png`。
