# 列车控车牌与显式旁路

## 调度受管列车

受管列车经过本地 `[train]` 或 `[cart]` 牌子时自动忽略以下 TrainCarts 原生动作。无需添加标签，也不改变列车模板。

| 原生动作 | 原因 |
| --- | --- |
| `launch` | 避免在调度许可之外另行加速或发车 |
| `station` | 防止原生车站接管停站、发车或离站清除等待动作 |
| `property` 的第三行是 `maxspeed` 或 `speedlimit` | 防止覆盖调度下发的速度上限，包括更低的上限。受管线路的限速应设置在调度图上 |

沿用 `ManagedTrains` 的交路身份判据。按 TrainCarts 缓存的实际动作类型判断，不按文字前缀拦截，不全局扫描列车。普通列车、只有车型标签的列车、远程控制牌和其他属性保持原行为。远控牌可同时作用于多列车，不能按一次触发整批取消。

FTCA 的 AutoStation、Waypoint、Depot、PIDS，原生 destination、switcher、destroy、wait、blocker、互斥区、传送门、动画和广播均不在自动过滤范围。建牌、拆牌和图注册流程保持不变。

## 显式全局旁路

任意车厢带有精确的 `FTA_BYPASS` 标签时，整列车沿用全局旁路。仅保留 `destroy`、`switcher` 和已启用传送功能时的 `portal` 头。此模式会跳过运营牌，正常运营列车不要用它代替自动过滤。

两种模式共用 `TrainSignBypassListener`。在 `LOWEST` 先行取消，若有其他监听撤销取消，`HIGHEST` 再检查一次。只处理运行时的 `SignActionEvent`。

## 显式旁路的使用方法

给目标列车添加 `FTA_BYPASS` tag（由 TrainCarts 管理列车属性）：

- 可通过 TrainCarts 的命令为列车添加 tag（具体命令随版本可能略有差异）
- 或在列车保存配置中添加对应的 tags 字段

若要恢复正常牌子控制，移除该 tag 即可。

## 调试

当 `debug.enabled=true` 时，监听器会输出被屏蔽的牌子触发日志（包含列车名、触发 action、牌子类型与坐标），便于排查：

- TrainCarts 可能会对同一块牌子触发多次事件（例如 `member_enter` 会按每节车厢触发一次），因此理论上会出现重复日志。
- 监听器仅在 `member_enter` 且触发成员为列车“车头（head）”时输出一次，因此同一块牌子只会打印一次日志。

- 实现位置：`src/main/java/org/fetarute/fetaruteTCAddon/dispatcher/sign/TrainSignBypassListener.java`
