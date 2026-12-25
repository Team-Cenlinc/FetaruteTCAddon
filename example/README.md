# PIDS 样式示例

[Retro 复古点阵 LED](pids/retro/) 是一套可编辑的单站台横屏样式，提供 1×3 和 1×4 两种尺寸。插件里附带的 `retro.zip` 就由这个目录生成。

![Retro 1×3 站台屏](../docs/design/pids-style/retro/platform-1x3.png)

## 在服务器上试用

1. 首次启动插件时，空的 `plugins/FetaruteTCAddon/pids/style/` 目录会自动安装 `retro.zip`，同目录有安装说明。
2. 用配置棍先选择 Retro，再点同尺寸的「复古点阵 LED」，或执行 `/fta pids give retro--platform-1x3` 领取安装纸。

如果目录里已有其他包，插件会保留你的选择。要手动添加 Retro，把构建出的 `retro.zip` 原样放入 `pids/style/` 并执行 `/fta reload`。

## 制作自己的样式

复制 [retro](pids/retro/) 目录，在 [pack.xml](pids/retro/pack.xml) 中换一个包 ID 和名称。配色放在 [style.css](pids/retro/style.css)，[pages](pids/retro/pages/) 定义到发屏，[slides](pids/retro/slides/) 定义公告、车厢余座等轮播页。打包时让 `pack.xml` 直接位于 ZIP 根目录。

在仓库根目录执行 `./gradlew retroStyle` 可从原示例生成 `build/pids/retro.zip`。更多画面和模板细节见 [Retro 图鉴](../docs/design/pids-style/retro/README.md) 和 [PIDS 样式包说明](../docs/dev/pids-style.md)。
