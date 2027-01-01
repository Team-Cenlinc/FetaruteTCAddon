# 车掌

调度列车上可以有一名车掌，与驾驶员或 ATO 搭档。车掌坐车尾驾驶室；有车掌时车门归车掌：停妥后开门，停站时可下到站台，停站时间到关门并监视，门全关后回座、确认出站信号开放、按发车铃。驾驶员（或 ATO）收到发车信号才起步。

## 上岗与离岗

- `/fta guard on`：坐在调度列车（`ManagedTrains.isFtaManaged`）车尾驾驶室的座位上执行。驾驶座的认定与驾驶员相同（`drive.yml` 的 `driver.cab-seat-names`，没有标记时按车厢位置）；车尾端（`CabSeats.End.TAIL`）才行，单节车坐另一头的驾驶室即可。一列车只有一名车掌；正在驾驶的玩家不能当车掌，车掌也不能同时驾驶（`drive.command.start.guard-on-duty`）。
- `/fta guard off` 结束值乘，`/fta guard seat` 传送入座，`/fta guard status` 查看，`/fta guard call [signal|doors|obstruction]` 呼叫信号员（见下文“按钮与铃”与 `signaller.md`「呼叫」），管理员 `/fta guard stop <玩家>` 撤下。车掌菜单（F）里“结束值乘”点两次也结束。
- 权限 `fetarute.drive.guard`（默认 OP，含在 `fetarute.drive.player` 打包节点里；考过操作许可证上的车掌资格也给这个节点）。
- 值乘结束（含离线、死亡、列车不在了、漏乘、连续超时、换端没坐进车尾）时车掌开着的门随之关上，车门交还驾驶员或站台；站台的停站发现车门不归车掌了，剩下的开关门与发车按原来的方式进行。

## 车掌任务（`GuardTasks`、`GuardTask`）

- `/fta guard tasks [车站]` 打开车掌任务板（`TaskBoard.Kind.GUARD`，与驾驶员任务板同一套车次与筛选，名额分开算）：左键领取本班车掌，已领的车次红色标出领取人。一个车次一名车掌、一名玩家一个未结束的任务；值乘中、驾驶中或领着驾驶任务时不能领，领着车掌任务或在值乘时也不能领驾驶任务（同一时间只当一个角色）。
- 已领取的任务每秒推进（`GuardSessionManager#tickClaims`，判定在 `GuardTasks#step`）：对上列车后它停在接班站时，动作栏提示坐第几节车尾驾驶室，坐进去即自动上岗（不用再确认）；列车开过接班站、或还没对上列车而计划发车已过 10 分钟即作废。`/fta guard task goto` 在列车旁时直接坐进车掌那一端，`status`、`abandon` 查看与放弃（值乘中放弃即离岗）。也可以先 `/fta guard on`：上岗时列车就是任务的那一列（或正跑着那一班）就接上任务。
- 始发站（接班站序号 0）的终点站待命车：派车前（`DriveSessionManager#allowLayoverDispatch`，驾驶员与车掌各自判定，都放行才派）先扣着一列车等车掌（`GuardTasks#layover`），时限与驾驶员接车相同；通知车掌坐下一趟发车端另一头的驾驶室（分不出发车端时两头都行，`layoverCab`），坐好上岗后只派这一列；扣车期间（车掌已坐进去上岗、这一班还没开出时也一样，`pickupInterest`）这一班的其他候选车也不派，被扣的车不派去跑别的车次、也不给非表定的票（`heldForOther`）；车掌正在别的车上值乘或在驾驶时不扣车；到时限没上岗照常派车，任务作废。上岗被别的插件取消（`GuardDutyStartEvent`）时这一班作废，不每秒重试。开着接车传送时，离得远可用 `goto` 送到驾驶室旁。
- 任务那一趟结算时（终点站换车次、或值乘结束）任务随之结束，记下成绩；没做过作业就结束的按结束原因了结。带交班站的任务（插件派出）在列车到交班站停妥、车门还没开时交班（在交班站按开门键也是直接交班，不由车掌开门）（`EndReason.HANDOVER`，算开完），车门交还站台。插件派任务可关掉奖励（`TaskSpec#rewards`）。

## 公开 API（1.14.0）

- `FetaruteApi#guard()`（`GuardApi`，实现 `GuardApiImpl`）：`offersAt` 列可领车掌的车次、`assign` 派车掌任务（请求写法同驾驶任务，`TaskSpecResolver` 与驾驶任务共用车次与车站核对，可设交班站、关奖励）、`abandon`、`taskOf`/`dutyOf`/`guardOf`（任意线程读快照，`GuardSessionManager#refreshViews` 每 10 tick 与每次发事件前刷新）、`records`/`stats`（`mode = GUARD` 的记录与累计成绩）。
- 事件在车掌模块里当场发出（`GuardSessionManager#callEvent`）：领取（可取消，`GuardTasks#setBeforeClaim`）、上岗（可取消，新上岗结果 `CANCELLED`）、每站作业、发车信号（含站台代发）、紧急停车、异常报告、每趟成绩（只发按时刻表运行的）、任务结束（每个任务一次，`GuardTask#announceFinish`）、离岗。快照换算在 `GuardViews`。

## 站台与车掌

站台把停站交给车掌：与驾驶员控车时同一个 `DriverStationStop`，经 `ControlAuthority#beginStationStop` 交给车上的 `GuardLink`（`DriverControlRegistry` 里与驾驶员链路并列登记，按列车属性对象，换掉时按车名找回）。

- 自动运行（含 ATO 驾驶员）的车照样由站台对位停车、加等待动作，只把车门交给车掌；人工驾驶的车由驾驶员停车，车门同样归车掌（`driverOperatesDoors` 在有车掌时为假，驾驶员的左右门按钮提示 `drive.menu.deny.guard-doors`，驾驶员会话也不再回报车门）。
- 中途离开：F 菜单点两次「结束值乘」或 `/fta guard off`（`COMMAND`），已做的站照常结算，领的任务记为放弃；上岗说明、第一次上岗的提示、行驶中或关着门按 Shift 被拦时都告诉车掌怎么结束；不结束就走开、车开走后算漏乘（`LEFT_BEHIND`）。
- 车掌会话每 tick 按站台推进到的阶段回报车门（关门动画放完前仍算开着），站台按它推进：等开门 → 停站（从开门起算）→ 等关门 → 等发车 → 放行。
- 等发车那一步依次过三道（`AutoStationSignAction#crewDeparture`）：出站门控、车掌的发车信号（`ControlAuthority#holdForGuard`，门控不放行时也问，车掌据此暂停计时）、ATO 驾驶员的确认发车（车掌放行之后才问）。人工驾驶放出出站许可等驾驶员起步；自动运行的车与自动运行同一放行动作，列车立即开走，停站阶段置为 `DEPART`，车掌会话在列车开出时结束这一站。
- 停站中途上岗：站台已开着、还没开始关的门交给车掌（`handOverOpenDoors`，与驾驶员中途接管同一套；站台侧判不出时两侧都记成开着）；交来的门记成开着时门会话也记成开过门（`ManualDoor#markOpenedByStation`），关门照常播动画。人工驾驶的车停站中途上岗：站台已交给驾驶员、还没开门的这一站一并交给车掌（`DriverControlRegistry#bindGuard`），车掌接着开关门、发发车信号，不必等站台兜底；已经开过门的（停站、关门、等发车）不交，车掌没做这一站的作业，不算他做过的站。
- 站台兜底：车掌开不了门（列车没有车门动画）时，停妥 2 分钟后由站台接手开关门。

## 时限（`GuardStopWork`）

| 步骤 | 从何时起算 | 默认 | 超时 |
|---|---|---|---|
| 开门 | 停妥 | `open-doors-seconds` 30 | 代开站台侧的门，记一次超时 |
| 关门 | 停站时间到（可在提前关门的窗口里提前关，见下文） | `close-doors-seconds` 15 | 代关，记一次超时 |
| 回座、出发确认、发车铃 | 门全关；只累计出站放行着的时间（相邻两次询问都放行着，中间那段才算） | `depart-signal-seconds` 15 | 传送回车掌座位、代发发车信号，记一次超时 |

- 异常情况报告（快捷栏 4 号或菜单）：选原因（夹人夹物 / 上下车拥挤 / 乘客求助 / 设备异常），当前这一步延长 `incident-extension-seconds`，每站最多 `incident-max-per-stop` 次；驾驶员动作栏同时显示。
- 一站有超时记一站；连续 `end-after-timeouts`（默认 3）站有超时，值乘结束（`TIMEOUTS`），完成一站不超时即清零。
- 提前关门：绑定车次的列车，开门满停站下限、且离计划发车只剩这列车的关门动画与发车作业（一般约 10 秒，旧式门动画长的车更早）时就能关门，关好即结束停站、进入等发车，不必等停站倒数走完（窗口算法见 `autostation.md`「停站流程」）。窗口之前按关门键无效，侧边栏提示还要几秒（`drive.guard.deny.close-too-early`）；开错了一侧时随时能关，好纠正。没绑车次的列车窗口就是停站结束。窗口内关门不扣分；`GuardApi.StopWork#closedEarly` 恒为 false，下一次不兼容的 API 版本移除。
- 站长：这列车是系统排给站长的当前这一列时，车掌看到的出站要等站长的发车信号才算放行，这时侧边栏写“等站长”（见 `station-master.md`）；站长可以在提前关门的窗口里先发，门关好就不用等；站长可以催关，车掌收到 `stationmaster.crew.close-request`。
- 出发确认：等发车那一步、出站放行时按下才算；确认在列车动之前一直有效。
- 发车铃一长：门全关、坐在自己的车掌座位、已确认才算发车信号；发了之后出站一放行就放行。

## 按钮与铃

- 快捷栏（数据包层改写，背包本身不动）：1 开左门、2 开右门、3 关门、4 异常报告、6 出发确认、7 发车铃、9 紧急停车；5、8 空着。左右按列车行进方向算（与报站、站台屏、驾驶员一致；车掌坐车尾面朝后方，与自己的左右相反）：`DriveDoors` 与驾驶员共用，车掌的 `DriveDoors.Cab#doorsFromHead` 固定按车头端，开门、应开哪一侧、开错门、侧边栏都用 `DriveDoors#doorFacing`；出站监视的车后方向仍按车掌实际面朝的方向（`DriveDoors#cabFacing`）。开门键对已开着的一侧无效，关门后再开门照样按开门键。选中格子后右键按下，按住右键时客户端连续发包只算一次；发车铃按住多久响多久。
- 材质包标记（写在 `custom_model_data`，见 [resource-pack.md](resource-pack.md)）：车门沿用驾驶台的 `fetarute:drive/panel/door_l_*`、`door_r_*`；其余是 `fetarute:drive/guard/<键>`（`door_close[_on]`、`report[_used]`、`confirm_stop|go|done`、`buzzer[_on]`、`emergency[_on]`、菜单的 `seat`），结束值乘沿用 `panel/end|end_confirm`。没装材质包时按染料区分，“亮起”加附魔光效。
- simulation 级人工驾驶的驾驶员收到发车信号后，要在 `ack-seconds`（默认 5）秒内按丢弃键回一短表示收到（`PendingAcks`，期限另留出认出一短要等的时间；等的期间转成 ATO 的不记），提示写在发车信号那一行（`drive.guard.driver.signal-ack`）；到时没回记一次漏确认（与漏确认信号同一项，扣 5 分）。车掌离岗时不再等。
- 铃（`BuzzerPress`）：按住约 0.8 秒（`buzzer-long-ticks`）为一长；一短之后 1 秒（`buzzer-double-ticks`）内再按一下为呼叫。车掌一长＝发车信号；一短＝收到；两短＝呼叫驾驶员，车上没有驾驶员（自动运行、只有车掌）时改为呼叫信号员。驾驶员的铃是丢弃键（Q，驾驶中本来不用）：一短收到、两短呼叫车掌（车上没有车掌时呼叫信号员）。丢弃键按一下发一个包，按 `BuzzerPress#forKey` 识别：两个包相隔超过 2 tick 就是又按了一下，快速连按两下也是两短；按住时系统先隔初始延迟再按键重复，整段算一次按住。铃声（`sounds.buzzer`）只给这列车上的驾驶员与车掌听。
- 呼叫信号员：两短铃（车上没有驾驶员时）、菜单的呼叫按钮（同上）或 `/fta guard call [原因]`（有没有驾驶员都行）。前两种在列车停着时弹出选原因的对话框（叫不到时直接说明原因、不弹框），行驶中直接按一般联系呼叫，见 `signaller.md`「呼叫」。三种都与驾驶员共用去处与 5 秒冷却（`DriverSide#callSignaller` → `SignallerCalls`，岗位记为车掌）。结果写在侧边栏提示行（`drive.guard.signaller.*`：已呼叫哪片信号楼、已在等回复、不在有人值守的控制区内也没接近、没人值守、功能未启用），命令另发聊天框；信号员的回复与“未回复”以聊天与动作栏发给车掌本人。列车停在人工控制的控制区入口等候进路时，侧边栏多一行“信号员 入口等候进路”，写明此刻该用发车铃两短还是命令（`DriverSide#signallerWaiting`）。
- 按住多久的量法：快捷栏上的发车铃带“可使用”组件（`consumable`，使用 3600 秒、无动画无声音无粒子），准星没对着方块或实体时客户端按下只发一次“使用”、之后一直处于使用状态，松开时另发 `RELEASE_USE_ITEM`（`InputSignal.RELEASE_USE`），按住多久就是多久。车掌坐在自己的座位上时方块与实体交互距离临时降为 0（`GuardSeatReach`，临时修饰符，离座、离岗撤掉）：对着方块右键时服务器取消这一下，Paper 会让客户端停止使用，改为每 4 tick 重发，只能按重发间隔（超过 0.3 秒算松开）猜，网络或客户端卡一下就断开。按住期间又收到包、或第一个包是对方块或实体，按重发间隔判；报着按住满 10 秒没等到松开作废；手离开发车铃这一格算松开。铃声不跟着收包响，按住期间每 4 tick 补响一次。
- 时刻一律按客户端时钟（`ClientClock`）：数客户端每结束一 tick 发来的 tick 结束包（1.21.2 起），按键包排在第几个 tick 后面就是在客户端上哪一 tick 按的，所有玩家从进服起计数；没收到过这种包的客户端退回按真实时间。车掌的发车铃（含重发间隔的退路）、驾驶员的丢弃键铃、两边右键“新按下”的判定、同一次右键的去重都用它：网络延迟、抖动、丢包重传只让包晚到，不会把按住拆开、把两下并成一下或少算按住的时长；服务器卡顿也不影响。`BuzzerPress` 每收到一个包先按读数把早该结束的认掉（过了松开门槛的那一下、等过时限的一短），两下的包挤在一起到也分得开；收到松开后下一个右键一定算新按下。
- 车掌菜单（F，27 格）：传送入座、呼叫（车上有驾驶员时写“呼叫驾驶员”，没有时写“呼叫信号员”，与两短铃相同）、异常报告、结束值乘。
- 离座：停稳且车门开着时 Shift 才放行（下到站台监视），行驶中、车门关着时拦下；在站台上右键自己的列车回到车掌座位。停车位置标只开部分车厢的车门、车掌那节不开时，下车后的下一拍送到最近一节开门车厢旁的站台上（站台在哪一侧已知时只找那一侧，`PickupSpot#findOnSide`，找不到就不送，免得落到邻线轨道上；不知道时两侧都试；TrainCarts 离座事件与原版下车事件都会问到，同一拍只安排一次），免得落到站台外；车门全关、还没回座时每站在聊天栏发一次带“传送回座位”按钮的提示（`drive.guard.return-seat-offer`，即 `/fta guard seat`）。列车开走时车掌不在车上、离每节车厢都超过 48 格：漏乘，值乘结束（`LEFT_BEHIND`）。

## 紧急停车与监视

- 紧急停车（快捷栏 9 号，车掌阀）：只在列车行驶中有效（停着时不按发车铃列车就不会开）。人工驾驶的车把驾驶员的手柄拨到 EB（等同驾驶员自己拉 EB，不记防护介入、不扣驾驶员的分），由驾驶员停稳后缓解；自动运行（含 ATO）的车按紧急制动减速度刹停（`EmergencyBrakeAction`，与驾驶员拨到 EB 同一口径：车种减速度 × `emergency-multiplier`；车速只降不升，每 tick 先取实际车速与算出的车速中较小的一个，调度的硬停车只归零车速、不清动作队列，也不会被推回去）并扣着：扣着期间 `DriverControlRegistry#isDriverControlled` 为真，调度不替它起步、健康层不当它停滞，车掌停稳后按住发车铃一长声解除（`drive.guard.emergency.released`），或扣满 `emergency-hold-seconds`（默认 120）自动解除，解除时立即重算一次信号。车掌离岗时扣着的一并解除。驾驶员动作栏同时提示。
- 关门监视：关门动画放着时每 5 tick 采样一次（`GuardWatch#closingWatch`）：不在车上、离自己那节车厢（本站自己那节不开门时，量到最近一节开门车厢，即下车时被送到的那节，`GuardSessionManager#watchCar`）不超过 `watch-radius-blocks`、视线水平方向与车身夹角不超过 `watch-angle-degrees`（朝车头或车尾都行）。合格的采样不少于 `watch-ratio` 算合格；动画放完时侧边栏的提示行告知结果，不合格也发到聊天框。
- 出站监视：车掌放行、列车开出这一站时开始，到车头走过“车长 + `departure-watch-extra-blocks`”（直线距离）或 `departure-watch-max-seconds` 为止，每 5 tick 采样一次（`GuardWatch#departureWatch`）：坐在车掌座位上，视线朝站台一侧或朝车后（车掌驾驶室面朝的方向），夹角不超过 60°。结束时告知结果。
- 两种监视的结果记在这一站的 `GuardStopWork` 里，供成绩使用。

## 终点站换端与座位预留

- 车掌坐在发车端的另一头（`GuardCabChange`）。发车端：有驾驶员（人工或 ATO）时跟驾驶员的换端判定（`GuardCabChange#fromDriver`：换端时按他要换到的那一端，不换端时按他坐的车厢）；只有车掌时，终点站待命按线路图预计（`TerminalCabEnd`，待命期间只查一次），其余时候车头端发车。单节车不换端。
- 放行前已知下一趟由车掌这一端发车：聊天栏告知换到另一头（`drive.guard.cab-change.announce`），不计时。派车放行、列车调头后车掌预留的座位不在车尾端：在换端时间预留（与驾驶员相同，`driver.cab-change` 段按车长算）内坐进车尾端驾驶室；超时、或人工驾驶的驾驶员先开了车，直接送进去，送不了值乘结束（`CAB_CHANGE`）。
- 换端途中车门关着也可以下车；在站台上右键要换到的那一端的车厢入座。菜单“传送入座”或 `/fta guard seat` 直接送过去（时间够时可选）。
- 一起传送：驾驶员被直接送进发车端（准备时间不足、换端超时、点了直接换端）时，车掌一起送进另一头（`GuardSessionManager#moveWithDriver`）；车掌被直接送过去时，驾驶员也在换端就一起送（`DriverSide#moveWithGuard`）。先核对两端的驾驶座标记和实际乘客。只有目标座互相占用时才需要一人先让座，另一人从源车厢通过 TrainCarts 换座。让座者通过同一换座接口同步入座，不能只写座位提示等待乘客列表刷新。两边成功才更新岗位绑定。被取消时尝试恢复空着的原座，不能挤掉第三人。
- 调头后按车厢实体重新定位车掌座位。菜单回座和右键回座都要核对预留，跨车厢换座也检查目标座。离座恢复按绑定车厢计算距离。已在岗换端可从同一世界本车任一车厢旁 16 格内到达远端，普通接班仍须距目标端车不超过 64 格。
- 座位预留：车掌值乘期间，别人（乘客、驾驶员）坐不进车掌预留的座位（TrainCarts `MemberBeforeSeatEnterEvent` 与 `MemberBeforeSeatChangeEvent`，`GuardSessionManager#blocksSeat`）；换端时预留只让给这列车的驾驶员（乘客照样坐不进），坐进另一头后预留改到新座位。左右车门的记录按行进方向记，车掌换端不对调；开着门时列车调头（行进方向反了）才对调（`DriveDoors#followCab`）。
- 正线原地折返（没经过待命的调头）：开始换端时列车还停着，同样扣住（撤掉调头后排上的发车动作），车掌坐进车尾端后重算信号发车；已经开动了才开始换端的直接送进去。
- 换端扣车：车上没有人工驾驶的驾驶员（只有车掌，或 ATO 驾驶员）时，从终点站待命起扣着列车（`GuardLink#cabHold`，按驾驶员控制处理）；派车放行时只调头、不发车（只有车掌时由 `GuardLink#takeTurnback` 取走调头标记），车掌坐进车尾端（或不必换）后解除并重算信号，交回自动运行发车。人工驾驶由驾驶员自己起步，驾驶员动作栏提示车掌换端与就位。

## 分行与联挂

分行或联挂导致值乘提前结束时，成绩记录、任务事件及[职业成就](passport.md)使用同一终态。当前车次有指定交班站，或为考试、练习任务时，提前结束按中断处理。正常到交班站按完成处理。提前上车时，下一趟车次的交班限制不影响这一趟的成绩。

- 分行（交路 `DECP`，见 `coupler.md`）：车掌不在中途结算，解编等这一站开过门再拆。拆开后聊天栏请车掌在 60 秒内选择（`/fta guard split keep|switch|end`）：keep 继续值乘留下的一段（座位随解下的一段分开时送进留下一段车尾的驾驶室，送不进结束值乘）；switch 按做过的站结算后结束（`SPLIT_SWITCH`），送进解下一段车掌那一头（下一趟发车端的另一头）重新上岗；end 结束（`SPLIT_END`）；超时结束（`SPLIT_TIMEOUT`）；还没选列车就开走视为 keep。选择期间这一站的作业先停着，座位不在列车上也不按列车不在处理。
- 联挂（交路 `COPL`）：回程支线车上的车掌在进站前结束值乘（`COUPLING`，它的身份挂上后作废）；主干上的车掌挂上后不在车尾时换到车尾驾驶室。

## 成绩、奖励与记录

- 只有做过作业的站才记（`GuardLink.Settled#worked`）：车门放行过、或有超时由站台代做；越站、开门前就结束的停站不计成绩、奖励与考试站数。
- 按车次分趟（`GuardTrip`）。每站归接手停站时的车次，按时刻表、车次号和运营日区分。车掌直接读取 `TimetableService#assignmentOf` 的当前绑定，避免同一 tick 内派车后仍读到公开 API 缓存的旧车次。站外每秒检查一次车次，接到新站时先处理 `GuardLink` 队列里的上一站，再切换车次。出站监视的采样在整趟结算时计分。
- 折返离岗（`GuardSessionManager#settleDuty`）。即使还没到下一次轮询，离岗也会补记已结束的停站。列车已绑定另一班时，仍在收尾的旧站作业归上一趟，上一趟按完成结算一次。随后换端失败、漏乘或主动离岗不会撤销这笔奖励。未换车次、离岗时查不到新绑定或本趟因连续超时被撤下，仍按原离岗原因结算。仅调头或改名不能证明已换车次。
- 计分（`GuardScore`，满分 100，评级阈值与驾驶员共用 `ScoreRules#gradeOf`）：开门超时、关门超时、发车铃超时、开错一侧车门各 5 分；关门监视不合格、出站监视不合格各 2 分（没采到样的不判）；异常情况报告只记次数不扣分。成绩单每项扣分一行（`drive.guard.sheet.*`），全无扣分时一行说明。
- 终态：开完一趟为完成；车掌自己结束、离线、死亡、游戏模式不允许为放弃；管理员撤下、列车不在了、功能关闭为中断；连续超时、漏乘、换端没坐进车尾为未完成（最高 D）。
- 奖励（`DriveRewards#guard`，单价、评级系数、货币与发放方式沿用 `rewards` 段）：每完成一站作业按驾驶员人工停站单价乘 `guard.reward-per-stop-ratio`（默认 1.0），里程（值乘期间列车车头走过的距离）按驾驶员每公里单价乘 `guard.reward-per-km-ratio`（默认 0.5），再乘评级系数；车掌搭 ATO 也全额。完成、放弃、中断的按做过的站发，未完成的不发（成绩单后说明）。
- 同车加成（`rewards.crew-bonus`，默认 0.5 即 +50%，0 不加）：驾驶员人工驾驶（ATO 不算）、车上同时有车掌在岗的那段，双方都按各自的单价对这部分多发这个比例，再乘评级系数。
  驾驶员一侧：`DriverLink` 按每拍的 `guardAboard` 另记同车里程（`TaskScore#addCrewDistance`，ATO 判离开前挂起的那段同样挂起），人工停站结束时车掌在岗另记一站（越站不算）；
  车掌一侧：`GuardTrip` 按 `DriverSide#drivenManually` 另记同车里程与做过作业的站。发了加成时奖励提示后另起一行说明（`drive.reward.crew-bonus`）。
- 记录：写进 `drive_task_records`，`mode` 为 `GUARD`（`DriveTaskRecord#MODE_GUARD`），明细见 `GuardRecordCodec`；`/fta drive records` 照样列出，驾驶排行与驾驶员的汇总（`/fta drive top`、API 的统计）不算车掌的记录。
- 不按时刻表运行的列车没有车次：整段值乘算一趟，只给成绩，不记录、不发奖励（与驾驶员接管不按表运行的列车不记任务一致）。

### 折返验收

选有连续两班的时刻表列车，车掌完成去程终点站作业。分别在派车后立即执行 `/fta guard off`、换端失败退出、正常换端并继续值乘三种情况下检查 `/fta drive records`、经验和余额。去程应仅有一条完成记录，包含终点站，符合发奖条件时只发一次。继续值乘时，返程作业单独计分。自动化用例见 `GuardTurnbackSettlementTest`。

## 车掌资格（操作许可证的车掌考法）

- 操作许可证上驾驶、车掌、信号员三个岗位并列（`LicenseClass#post`）：车掌不是更高一级的驾驶资格，不占驾驶的级数（`LicenseClass#graded` 为假，`LicenseConfig#levelOf` 为 0）。许可证成书第一页分驾驶、车掌、信号员三栏（驾驶只印持有的最高一级，没取得的写“未取得”，没开放也没取得的整栏不印）；旧版式的证（改名为操作许可证之前印的驾驶证）在玩家上线读到记录后原地换成新版，证号不变（`LicenseCardItem#outdated`，书上记着版式版本）；`/fta license` 先列驾驶的阶梯，再列车掌、信号员，只写名字（“车掌”）。考过后的下一步提示用 `drive.license.next-endorsement`（键名沿用）。

- `drive.yml` 的 `license.classes.guard`：考法 `exam: guard`（`LicenseClass.Exam.GUARD`），不要求先有驾驶资格，考过给 `fetarute.drive.guard`。默认做满 `exam-stops`（3）站、及格 `min-points`（70），`allow-wrong-door: false`，报名前要做完 `training-runs`（1）次练习。
- 车掌功能关着或不可用时不能报名考试或练习（`drive.license.exam.guard-unavailable`）；正在驾驶、值乘、领着驾驶或车掌任务时也不能（`LicenseService#crewBusy`）。
- 考试由系统指派：报名（`/fta license exam guard [车站]`）时与路考一样在报名的车站（不写站码时取附近的车站）挑一班车，派一个来源为 `exam` 的车掌任务（`GuardSessionManager#assign`）。车掌在交班站停妥即交班、不做那一站的作业，所以交班站排在第 `exam-stops + 1` 个停车站。挑车跳过马上要开走、已经晚点、已有车掌任务或车掌的车次。报名时说明考哪一班（线路、开往、站台、发车时刻，车次号只作附注，`TaskBoardSource#label`）、考试内容、讲评方式、及格条件、开始方式，并发一本《FTCA 车掌手册》（`DriverHandbook#guard`，`/fta handbook guard` 再领）。列车到站后坐进车尾驾驶室即上岗（与车掌任务板领的任务同一套），考试期间临时挂上车掌权限。任务没上岗就了结（列车没等到、已开走、放弃）时考试不计成绩、可以马上重考（`LicenseService#onGuardTaskFinished`）。
- 练习不派车：玩家先坐上要练的那列调度列车（中途站停站中，或在终点站待命），再输入 `/fta license practice guard`；从这一站起（终点站待命车从它下一趟的始发站起）派一个来源为 `training` 的车掌区间任务（`TaskBoardSource#intervalSpec`），交班站同样排在第 `exam-stops + 1` 个停车站。要求列车在 `training.routes` 里（为空不限）、晚点不超过 `training.drill-max-delay-seconds`、这一趟没有车掌。逐站讲评与考试相同，夹人夹物演练在 `training.drill` 打开时也安排（没按时处置只提醒）；做满站数后按考试标准讲评并计一次练习，临时权限留到值乘到交班站（`guardPracticeJudged`）；中途结束不计次。练习的这一趟不发奖励、不写记录（`GuardTrip#practiced`）。
- 考官只认考试或练习派的那一班（`LicenseService#onExamDuty`：车掌任务在值乘中、来源对得上），另上别的车做的站不算。
- 考官（`GuardExaminer`，操作许可证服务实现）：车掌每做完一站作业（出站监视采完）交给它，逐站讲评开门、关门、关门监视、发车信号、出站监视（`GuardExam#review`）；哪一站超时当场不及格，开错车门按 `allow-wrong-door`，做满站数后按车掌成绩判定（`GuardExam#judge`）。值乘中途结束：连续超时、漏乘、换端没坐进车尾为不及格，其余不计成绩（`GuardExam#ended`）。不及格进入 `retry-cooldown-minutes` 冷却，并在下一拍结束这次值乘（`EXAM`）；及格当场发证，值乘照常继续。
- 夹人夹物演练（`license.classes.<id>.drill-seconds`，车掌考法默认 15，0 为不演练）：报名时在第二站到最后一站里随机排一站（只考一站时就在这一站，`GuardExam#drillStop`）；车掌在那一站按下关门时考官（`GuardExaminer#drillDue`）让站台报告夹人夹物，车掌要在时限内再开车门并报告“夹人夹物”（先后不限，`GuardDrill`），处置完成告知用时，没按时处置当场不及格（`GuardExam#drillMissed`，下一拍结束值乘）。列车晚点超过 `training.drill-max-delay-seconds` 时顺延到下一站，顺延到考完也没演练就不演练；考试中只演练一次。
- 考试中做的这一趟不发奖励（`GuardTrip#examined`），记录照写。

## 显示

- 车掌的提示全在侧边栏（与驾驶员同一套 `DriveSidebar`，标题 `drive.guard.sidebar.title`），不用动作栏：车厢里的乘客信息（`ActionBarTrainHudManager`）与报站（`PidsAnnouncer`）都走动作栏，车掌也会被它们覆盖。乘客的计分板 HUD（`ScoreboardTrainHudManager`）对驾驶员与值乘中的车掌都让位（`DriveSessionManager#usesCrewSidebar`）：车掌也坐在车上，它不让位就会把计分板换成乘客的，`DriveSidebar` 被换掉后让给对方、不再抢回。自上而下：
  - 提示（`GuardSession#showNotice`）：按钮的结果、超时代做、监视结果、演练结果，停留 3 秒，有新提示时下一拍就刷新；超时代做、监视不合格、紧急停车与解除、演练处置完成、驾驶员呼叫另发到聊天框（`drive.guard.alert`）。
  - 演练：考试演练进行中时剩余秒数与再开门、报告两项是否已做。
  - 列车、值乘（驾驶员 / ATO / 自动运行）、车站（停站时带开门方向）或下一站、作业（写明右键哪一格与剩余秒数，停站时倒数站台的剩余停站时间 `DriverStationStop#dwellRemainingTicks`，`GuardDisplay#stepRow`）、出站（等发车时）、车门、超时站数、换端。
- 上岗前（任务已领、列车到站）的“请坐第几节”、他人坐车掌预留座位的提醒仍用动作栏：那时还没有车掌侧边栏。
- 车掌提示（`GuardTip`，`GuardTips` 记录与弹出）：第一次上岗、开门、关门与关门监视、回座、等候出站信号、出发确认、发车铃、出站监视、终点换端时，各在聊天框与屏幕下方说明一次要做什么；每名玩家每种只出一次（玩家持久数据 `guard_tip_*`），两条之间至少隔 3 秒。与驾驶员的驾驶提示同一套做法，`/fta drive tutorial reset` 一并重置。第一次上岗那条附《车掌手册》按钮。
- 驾驶员那边：车掌上岗、离岗、发车信号、呼叫、应答、报告都在动作栏提示（`drive.guard.driver.*`）。车上有车掌时（`DriverLink#guardAboard`，DSM 每拍按 `DriverControlRegistry#guardOperatesDoors` 更新），驾驶员的车站提示开关门那几步写“车门由车掌开关”、等发车写“等候车掌发车信号”，都不要驾驶员动手（`DriverStationHint.Kind.GUARD_DOORS`/`GUARD_SIGNAL`），开关门的驾驶提示与练习教练也不再教驾驶员开关门；驾驶员第一次与车掌同车时出一次驾驶提示 `guard-aboard`，讲清车门归车掌、等一长声再起步、simulation 级要按一下 Q 键回一短、连按两下 Q 键呼叫车掌。
  车门归属按这一站在谁手里（`DriverControlRegistry#guardOperatesDoorsAt`）：车掌在驾驶员这一站已开过门之后才上岗时，这一站不交给车掌，车门仍归驾驶员（驾驶员照常开关门、回报车门，`guardAboard` 这一站为假），下一站起归车掌；驾驶员关门动画放完前也算开着，这时不让车掌上岗。
  车门归车掌时驾驶员这边的车门状态一直是关着的，凡是要看「车门开着」的地方改看车掌回报给这一站的车门（`DriverLink#guardDoorsOpen`、`DriveSession#trainDoorsOpen`）：车门牵引联锁、超级电容停站充电、教程步骤；侧边栏车门一行写「车掌已开门 / 关闭（车掌开关）」，驾驶台左右门按钮不亮、不能点并写明车掌开着还是关着。
  站台接手开关门（驾驶员或车掌迟迟不开门）的这一站，列车停在原地时同样按停站充电（`DriverLink#stationDoorsTakenOver`）。
  车门归车掌的站（`DriverStationStop#doorsByGuard`，车掌接这一站时标上）开错侧门、站台代开不记进驾驶员的停站成绩，车掌自己的成绩里照记。
