PIDS 样式包安装示例 · Retro 复古点阵 LED

这个目录只存放示例。要在站台屏使用 Retro，请按以下步骤操作。

1. 将本目录中的 retro.zip 原样复制到旁边的 style 目录，无需解压。
   安装后的路径应为 plugins/FetaruteTCAddon/pids/style/retro.zip
2. 执行 /fta reload
3. 用配置棍打开单站台屏的「布局」，选择同尺寸的「复古点阵 LED」。
   新建屏幕时也可以用以下命令领取安装纸。

   /fta pids give retro--platform-1x3
   /fta pids give retro--platform-1x4

其他样式包也按相同方式安装。每个包 ID 只保留一份。
制作自己的样式时，解压副本并修改 pack.xml 中的 id 和 name。
重新打包时，把 pack.xml、style.css、pages/ 和 slides/ 直接放在 ZIP 根目录。
