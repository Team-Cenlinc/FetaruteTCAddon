PIDS 站台屏样式

把样式包原样放入此目录，无需解压。每个包 ID 只保留一份。
安装、更新或移除 ZIP 后，执行 /fta reload。

首次初始化时，如果目录里还没有样式包，插件会自动安装 Retro。
安装路径为 plugins/FetaruteTCAddon/pids/style/retro.zip。
用配置棍打开单站台屏的菜单，先点「样式」中的 Retro，再点「布局」中的复古点阵 LED。
也可以用以下命令领取安装纸。

  /fta pids give retro--platform-1x3
  /fta pids give retro--platform-1x4

如需卸载 Retro，移走 retro.zip 并保留本说明，重启后也会保持卸载。
制作新样式时请修改副本中 pack.xml 的 id 和 name。
重新打包时，确保 pack.xml、style.css、pages/ 和 slides/ 位于 ZIP 根目录。
