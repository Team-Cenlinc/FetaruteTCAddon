package org.fetarute.fetaruteTCAddon.drive.session;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.UUID;
import java.util.function.DoubleUnaryOperator;
import org.bukkit.inventory.ItemStack;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverDirective;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverInterrupt;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverStationStop;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SignalLookahead;
import org.fetarute.fetaruteTCAddon.drive.DriveConfig;
import org.fetarute.fetaruteTCAddon.drive.SimulationLevel;
import org.fetarute.fetaruteTCAddon.drive.cab.CabSystems;
import org.fetarute.fetaruteTCAddon.drive.cab.CabTick;
import org.fetarute.fetaruteTCAddon.drive.cab.Vigilance;
import org.fetarute.fetaruteTCAddon.drive.driver.CabChange;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverGuidance;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverGuidanceConfig;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverLink;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverProtection;
import org.fetarute.fetaruteTCAddon.drive.driver.SignalAcknowledge;
import org.fetarute.fetaruteTCAddon.drive.driver.score.ScoreRules;
import org.fetarute.fetaruteTCAddon.drive.dynamics.DriveDynamics;
import org.fetarute.fetaruteTCAddon.drive.dynamics.DriveParams;
import org.fetarute.fetaruteTCAddon.drive.dynamics.Notch;
import org.fetarute.fetaruteTCAddon.drive.dynamics.NotchSelector;
import org.fetarute.fetaruteTCAddon.drive.dynamics.ReverserPosition;
import org.fetarute.fetaruteTCAddon.drive.energy.SuperCapacitor;
import org.fetarute.fetaruteTCAddon.drive.hud.OverspeedLevel;
import org.fetarute.fetaruteTCAddon.drive.inventory.HotbarRewriter;
import org.fetarute.fetaruteTCAddon.drive.menu.DriveDoors;
import org.fetarute.fetaruteTCAddon.drive.seat.CabSeatKey;
import org.fetarute.fetaruteTCAddon.drive.seat.SeatBinding;
import org.fetarute.fetaruteTCAddon.drive.setup.PowerSupply;
import org.fetarute.fetaruteTCAddon.drive.setup.SetupSystem;
import org.fetarute.fetaruteTCAddon.drive.setup.TrainSetup;
import org.fetarute.fetaruteTCAddon.drive.sound.DriveCueTracker;

/**
 * 一名驾驶员对一列车的手动驾驶会话。
 *
 * <p>会话保存档位、动力学状态和座位绑定；逐 tick 的速度推进由 {@link ManualDriveAction} 调用 {@link #advance}。
 * 所有方法只能在服务器主线程调用，{@link #phase()}（volatile）与 {@link #rewriter()}（不可变）例外，网络线程会读取它们。
 *
 * <p>会话有三个阶段：{@link Phase#ACTIVE 驾驶中}；驾驶员离开后进入 {@link Phase#STOPPING 制动停车}，由会话自己把列车刹停，
 * 以免无人驾驶的列车一路冲出去；停稳后 {@link Phase#ENDED 结束}。
 */
public final class DriveSession implements DriveDoors.Cab {

  /** 直接送进驾驶室后，等 TrainCarts 让人坐下最多等几个 tick。 */
  private static final long CAB_MOVE_SETTLE_TICKS = 5L;

  /** 会话阶段。 */
  public enum Phase {
    ACTIVE,
    STOPPING,
    ENDED
  }

  /** 会话结束的原因。 */
  public enum EndReason {
    COMMAND,
    LEFT_SEAT,
    SEAT_LOST,
    TRAIN_GONE,
    OFFLINE,
    GAME_MODE,
    DEATH,
    ADMIN,
    DISABLED,
    /** 驾驶调度列车：交还自动运行（驾驶员离开、调度层请求、管理员或总开关）。 */
    HANDBACK,
    /** 驾驶调度列车：调度层要销毁这列车或列车已异常。 */
    DISPATCH_ABORT,
    /** 驾驶调度列车：任务完成。 */
    TASK_COMPLETE,
    /** 驾驶调度列车：卡住太久，被看门狗收回。 */
    WATCHDOG,
    /** 驾驶调度列车：折返换端没能在时限内坐进前端驾驶室，交还自动运行发车。 */
    CAB_CHANGE_TIMEOUT,
    /** 驾驶调度列车：列车按交路开到收车地点（通常是车库）正常收车，驾驶正常结束。 */
    SERVICE_END,
    /** 驾驶调度列车：列车分行后未在时限内选择继续哪一段，交还自动运行。 */
    SPLIT_TIMEOUT,
    /** 驾驶调度列车：列车分行后改驾解下的一段，留下的一段交还自动运行。 */
    SPLIT_SWITCH,
    /** 驾驶调度列车：联挂进站与挂车由调度控车，本趟在进站前结算；挂上后可交还驾驶。 */
    COUPLING
  }

  private static final double TICKS_PER_SECOND = 20.0;
  private static final double STEP_SECONDS = 1.0 / TICKS_PER_SECOND;

  /** 最高速度的变化小于它（格/秒）视为没变。 */
  private static final double TOP_SPEED_EPS_BPS = 0.01;

  /** 车厢实际速度低于它（blocks/tick）视为停住，与 TrainCarts 的 launch 判定相同。 */
  private static final double STALLED_BPT = 0.001;

  /** 我们命令的速度高于它（格/秒）而车厢停住，才算被挡住。 */
  private static final double STALL_DETECT_BPS = 0.2;

  /** 连续多少 tick 被判为停住才确认被挡（跳过传送、动作重建后的瞬时读数）。 */
  private static final int STALL_CONFIRM_TICKS = 3;

  /** 驾驶员离座或已离开时列车自动使用的常用制动档。 */
  private static final Notch UNATTENDED_NOTCH = Notch.B3;

  /** 失效导向安全的制动：制动力不打折。 */
  private static final DoubleUnaryOperator FULL_BRAKE = demand -> 1.0;

  /** 两次调头之间至少间隔的 tick，防止座位序号判断异常时来回调头。 */
  private static final int MIN_REVERSE_INTERVAL_TICKS = 10;

  private final UUID playerId;
  private final String playerName;
  private final DriveConfig config;
  private final DriveDynamics dynamics;
  private final NotchSelector selector = new NotchSelector();
  private final List<ItemStack> hotbar;
  private final HotbarRewriter<ItemStack> rewriter;

  private SeatBinding binding;
  private volatile Phase phase = Phase.ACTIVE;
  private EndReason endReason;
  private ReverserPosition reverser = ReverserPosition.FORWARD;
  private boolean leftDoorOpen;
  private boolean rightDoorOpen;
  private long doorsClosingUntilTick = Long.MIN_VALUE;
  private volatile int menuTopSize;
  private volatile boolean rewriteFailed;
  private boolean seated = true;
  private boolean ambiguousCabReversed;
  private long lastReverseTick = Long.MIN_VALUE / 2;
  private int originalHeldSlot = -1;
  private long lastAdvanceTick = Long.MIN_VALUE / 2;
  private long lastSneakTick = Long.MIN_VALUE / 2;
  private boolean sneakHeld;
  private boolean sneakEdges;
  private long exitAllowedTick = Long.MIN_VALUE / 2;
  private long exitBlockedTick = Long.MIN_VALUE / 2;
  private long cabMovedTick = Long.MIN_VALUE / 2;
  private final SeatExitGuard exitGuard = new SeatExitGuard();
  private long seatLostSinceTick = -1;
  private long groupMissingSinceTick = -1;
  private double lastCapBps;

  /** 最近一次为跟随信号抬高到的最高速度（格/秒）。 */
  private double raisedTopBps;

  private final SpeedLimitTracker speedLimit;
  private final TrainSetup setup;
  private final CabSystems cab;
  private Vigilance.Event pendingVigilanceEvent = Vigilance.Event.NONE;
  private long actionBarHeldUntil = Long.MIN_VALUE;
  private int stallTicks;
  private int actionGeneration;
  private DriverStationStop.Phase lastStationPhase;
  private DriverLink driverLink;
  private Optional<UUID> tutorialDrive = Optional.empty();
  private boolean tutorialParked;

  private double odometerBlocks;
  private boolean adviceBraking;
  private ScoreRules.Result liveScore;
  private long endArmedUntilTick = Long.MIN_VALUE;
  private final CabChange cabChange = new CabChange();
  private CabSeatKey pendingCabSeat;
  private CabSeatKey confirmedCabSeat;

  /** 超级电容车的储能（多模车换到超级电容时补上）；从没用过超级电容的为空。 */
  private SuperCapacitor supercap;

  /** 多模车：交路备注 POWER 要求的这一段受电方式；交路到这里还没写 POWER 时为空。 */
  private PowerSupply sectionPower;

  /** 车上有的受电方式（第一个是默认模式）；单模车只有一种。 */
  private List<PowerSupply> powerSupplies = List.of();

  /** 上一次报过的电量状态（跨越时提示一次）。 */
  private SuperCapacitor.Level reportedSupercapLevel = SuperCapacitor.Level.NORMAL;

  /** 待报的电量事件，见 {@link #takeSupercapEvent()}。 */
  private SupercapEvent pendingSupercapEvent;

  /** 超级电容要提示驾驶员的事件。 */
  public enum SupercapEvent {
    /** 电量低于预警线。 */
    LOW,
    /** 电量耗尽，牵引切除。 */
    DEPLETED,
    /** 停站充满。 */
    CHARGED
  }

  /** 不需要启动流程的会话（列车已就绪）。 */
  public DriveSession(
      UUID playerId,
      String playerName,
      SeatBinding binding,
      DriveParams params,
      DriveConfig config,
      List<ItemStack> hotbar) {
    this(
        playerId,
        playerName,
        binding,
        params,
        config,
        hotbar,
        TrainSetup.alwaysReady(config.defaultPower(), config.setupTimings()),
        CabSystems.disabled());
  }

  /**
   * @param setup 这列车的启动流程状态；全部接通之前不能牵引
   * @param cab simulation 级的车上系统；standard 级传 {@link CabSystems#disabled()}
   */
  public DriveSession(
      UUID playerId,
      String playerName,
      SeatBinding binding,
      DriveParams params,
      DriveConfig config,
      List<ItemStack> hotbar,
      TrainSetup setup,
      CabSystems cab) {
    this.setup = Objects.requireNonNull(setup, "setup");
    this.cab = Objects.requireNonNull(cab, "cab");
    this.playerId = Objects.requireNonNull(playerId, "playerId");
    this.playerName = Objects.requireNonNull(playerName, "playerName");
    this.binding = Objects.requireNonNull(binding, "binding");
    this.config = Objects.requireNonNull(config, "config");
    this.dynamics = new DriveDynamics(Objects.requireNonNull(params, "params"), config);
    this.hotbar = List.copyOf(hotbar);
    this.rewriter = new HotbarRewriter<>(this.hotbar, () -> menuTopSize);
    this.speedLimit = new SpeedLimitTracker(config.speedLimitOverride());
    this.supercap =
        setup.supply().storesEnergy() ? new SuperCapacitor(config.supercap(), 1.0) : null;
  }

  /** 超级电容车的储能；当前不用超级电容时为空。 */
  public Optional<SuperCapacitor> supercap() {
    return Optional.ofNullable(activeSupercap());
  }

  private SuperCapacitor activeSupercap() {
    return setup.supply().storesEnergy() ? supercap : null;
  }

  /** 受电方式换了（多模车）：换成超级电容时补上储能，按满电算（此前一直在网下行驶）。 */
  public void powerSupplyChanged() {
    if (setup.supply().storesEnergy() && supercap == null) {
      supercap = new SuperCapacitor(config.supercap(), 1.0);
    }
  }

  /** 记下这一段要求的受电方式（交路备注 POWER）；{@code null} 清掉。 */
  public void setSectionPower(PowerSupply mode) {
    this.sectionPower = mode;
  }

  /** 车上有的受电方式；多于一种时驾驶台菜单第三排显示各模式按钮、侧边栏显示受电一行。 */
  public List<PowerSupply> powerSupplies() {
    return powerSupplies;
  }

  public void setPowerSupplies(List<PowerSupply> supplies) {
    this.powerSupplies = supplies == null ? List.of() : List.copyOf(supplies);
  }

  /** 这一段要求、而列车还没换过去的受电方式；没有要换的时为空。 */
  public Optional<PowerSupply> pendingPower() {
    return sectionPower == null || sectionPower == setup.supply()
        ? Optional.empty()
        : Optional.of(sectionPower);
  }

  /** simulation 级：这一段要求别的受电方式（涉及内燃的由驾驶员在驾驶台换），而当前方式要靠接触网或第三轨，开进来就没电。 */
  public boolean noLinePower() {
    return setupMode() == SimulationLevel.SetupMode.MANUAL
        && pendingPower().isPresent()
        && !setup.supply().selfPowered();
  }

  /** 取出并清除待报的电量事件；没有时为空。 */
  public Optional<SupercapEvent> takeSupercapEvent() {
    SupercapEvent event = pendingSupercapEvent;
    pendingSupercapEvent = null;
    return Optional.ofNullable(event);
  }

  public UUID playerId() {
    return playerId;
  }

  public String playerName() {
    return playerName;
  }

  public SeatBinding binding() {
    return binding;
  }

  /**
   * 更新座位绑定。编组调头后车厢序号会翻转，所以驾驶员在座位上时每个 tick 都要用最新位置刷新。
   *
   * @throws IllegalArgumentException 新绑定属于另一列车
   */
  public void rebind(SeatBinding newBinding) {
    Objects.requireNonNull(newBinding, "newBinding");
    if (!newBinding.trainName().equals(binding.trainName())) {
      throw new IllegalArgumentException("绑定的列车名不一致");
    }
    if (newBinding.memberIndex() != binding.memberIndex()) {
      // 换了一节车厢（或整列调头使序号翻转）：之前为“没有前后之分”的座位记的调头次数不再适用。
      ambiguousCabReversed = false;
    }
    this.binding = newBinding;
  }

  public String trainName() {
    return binding.trainName();
  }

  /** 调度给列车改了名（终点站复用接下一班）：座位绑定跟着新车名走，车厢与座位不变。 */
  public void followRename(String newTrainName) {
    this.binding = new SeatBinding(newTrainName, binding.memberIndex(), binding.seatIndex());
  }

  public DriveParams params() {
    return dynamics.params();
  }

  public Phase phase() {
    return phase;
  }

  public EndReason endReason() {
    return endReason;
  }

  public List<ItemStack> hotbar() {
    return hotbar;
  }

  public HotbarRewriter<ItemStack> rewriter() {
    return rewriter;
  }

  public NotchSelector selector() {
    return selector;
  }

  /**
   * 当前生效的档位。
   *
   * <p>驾驶员在座时取手柄档位；制动停车阶段、驾驶员暂时离座或正在折返换端时取自动制动档。牵引档在{@link #tractionBlocked() 牵引被封锁}时按惰行处理， 制动不受影响。
   */
  public Notch notch() {
    if (!attended()) {
      return UNATTENDED_NOTCH;
    }
    Notch current = selector.current();
    return current.isTraction() && tractionBlocked() ? Notch.N : current;
  }

  /** 驾驶员在驾驶室操纵：会话驾驶中、在座，且不在折返换端途中（换端时坐在原来那一端也不算在岗）。 */
  private boolean attended() {
    return phase == Phase.ACTIVE && seated && !cabChange.holding() && !tutorialParked;
  }

  /** 换端判定查到的计划发车（终点待命时要查下一趟），连同查时的 tick、是否待命、列车名与驾驶任务；查不到时为 {@code null}。列车改名或任务换了（接续下一趟）都要重查。 */
  public record PlannedDepartureMemo(
      long tick, boolean layover, String trainName, Object taskKey, java.time.Instant planned) {}

  private org.fetarute.fetaruteTCAddon.drive.seat.CabSeatsMemo cabSeatsMemo;
  private PlannedDepartureMemo plannedDepartureMemo;

  /** 上次找到的编组：按列车名找要遍历全服编组，每 tick 都找时先看它还在不在、名字对不对。 */
  private MinecartGroup lastGroup;

  public MinecartGroup lastGroup() {
    return lastGroup;
  }

  public void setLastGroup(MinecartGroup group) {
    this.lastGroup = group;
  }

  public org.fetarute.fetaruteTCAddon.drive.seat.CabSeatsMemo cabSeatsMemo() {
    return cabSeatsMemo;
  }

  public void setCabSeatsMemo(org.fetarute.fetaruteTCAddon.drive.seat.CabSeatsMemo memo) {
    this.cabSeatsMemo = memo;
  }

  public PlannedDepartureMemo plannedDepartureMemo() {
    return plannedDepartureMemo;
  }

  public void setPlannedDepartureMemo(PlannedDepartureMemo memo) {
    this.plannedDepartureMemo = memo;
  }

  /** 折返换端的进度。 */
  public CabChange cabChange() {
    return cabChange;
  }

  /** 驾驶座没有标记的列车上，等驾驶员确认的座位（换端时坐进了要换到的那一端）；不在等确认时为空。 */
  public Optional<CabSeatKey> pendingCabSeat() {
    return Optional.ofNullable(pendingCabSeat);
  }

  public void setPendingCabSeat(CabSeatKey seat) {
    this.pendingCabSeat = seat;
  }

  /** 驾驶员确认过的驾驶座。 */
  public Optional<CabSeatKey> confirmedCabSeat() {
    return Optional.ofNullable(confirmedCabSeat);
  }

  public void setConfirmedCabSeat(CabSeatKey seat) {
    this.confirmedCabSeat = seat;
  }

  /** 牵引是否被封锁：列车尚未启动、换向手柄在空挡、有车门没关（含关门动画还没放完），或 simulation 级的车上系统不允许（故障、停放制动、制动管、风压、制动试验）。 */
  public boolean tractionBlocked() {
    return !setup.ready()
        || cab.tractionBlock().isPresent()
        || noLinePower()
        || (activeSupercap() != null && activeSupercap().depleted())
        || reverser == ReverserPosition.NEUTRAL
        || trainDoorsOpen()
        || doorsClosing(lastAdvanceTick);
  }

  /** 我们命令的当前速度（格/秒）。 */
  public double speedBps() {
    return dynamics.speedBps();
  }

  /** 最近一次推进时的速度上限（格/秒）。 */
  public double capBps() {
    return lastCapBps;
  }

  /**
   * 记下接管时写给 TrainCarts 的速度上限（blocks/tick）。
   *
   * <p>允许超速时，之后每次推进都会把它还原回去，并把牌子等途径设定的新上限记作提示用的限速。
   */
  public void setGuardedSpeedLimit(double blocksPerTick) {
    speedLimit.guard(blocksPerTick);
  }

  /** 接管后线路给出的最近一个限速（格/tick）；会话结束时列车应保留它。 */
  public OptionalDouble observedSpeedLimitBpt() {
    return speedLimit.observedLimitBpt();
  }

  /**
   * 动作栏上显示的限速（格/秒）；没有限速信息时为 {@code NaN}。
   *
   * <p>允许超速时，它是接管之后被牌子等途径设定的限速（车速可以超过它）；否则就是实际生效的速度上限。
   */
  public double displayLimitBps() {
    if (isAto()) {
      // ATO 下由自动运行控车，驾驶员看不到行车许可。
      return Double.NaN;
    }
    if (driverLink != null && driverLink.lastDecision() != null) {
      return driverLink.lastDecision().permittedBps();
    }
    return speedLimit.displayLimitBps(lastCapBps);
  }

  /**
   * 驾驶调度列车时，信号允许的速度高于车辆最高速度就跟上去：编表与自动运行都只受线路与信号限制，人工驾驶也不该比它们慢。 超速仍由车载防护按信号管着。抬高时一并抬高 TrainCarts
   * 的限速属性（它是硬上限）；只在允许速度升高时抬，不跟牌子改的限速来回争。
   */
  private void raiseTopSpeed(TrainProperties properties) {
    double top = dynamics.params().maxSpeedBps();
    DriverLink link = driverLink;
    if (link != null && link.controlsPhysically() && link.directive() != null) {
      double permitted = link.directive().permittedBps();
      if (Double.isFinite(permitted) && permitted > top) {
        top = permitted;
      }
    }
    dynamics.setTopSpeedBps(top);
    if (!(top > raisedTopBps + TOP_SPEED_EPS_BPS)) {
      raisedTopBps = Math.min(raisedTopBps, top);
      return;
    }
    raisedTopBps = top;
    double wanted = top / TICKS_PER_SECOND;
    if (properties.getSpeedLimit() < wanted) {
      properties.setSpeedLimit(wanted);
      speedLimit.guard(wanted);
    }
  }

  /**
   * 超级电容：停站时充电（升降弓由站台上的 TC 牌子负责；车门由车掌或站台开关时也算，见 {@link #chargesSupercap()}），否则按本步的牵引与常用制动耗电、再生。
   * 电量跨越预警线、耗尽、充满时记一个事件。
   *
   * @param failSafe 本步是失效导向安全的制动（紧急、停放、无人）：不再生
   * @param mainCircuit 主电路是否接通：断开时没有电制动，不再生
   */
  private void tickSupercap(
      boolean failSafe, boolean mainCircuit, double tractionScale, double speedBefore) {
    SuperCapacitor supercap = activeSupercap();
    if (supercap == null) {
      return;
    }
    boolean wasFull = supercap.full();
    if (chargesSupercap()) {
      supercap.charge(STEP_SECONDS);
      if (!wasFull && supercap.full()) {
        pendingSupercapEvent = SupercapEvent.CHARGED;
      }
    } else {
      supercap.stopCharging();
      double effort = dynamics.effort();
      double traction =
          effort > 0.0 ? effort * dynamics.params().accelBps2() * clampScale(tractionScale) : 0.0;
      double brake =
          effort < 0.0 && !failSafe && mainCircuit ? -effort * dynamics.params().decelBps2() : 0.0;
      supercap.drive(traction, brake, speedBefore, STEP_SECONDS);
    }
    SuperCapacitor.Level level = supercap.level();
    if (level != reportedSupercapLevel) {
      if (level == SuperCapacitor.Level.DEPLETED) {
        pendingSupercapEvent = SupercapEvent.DEPLETED;
      } else if (level == SuperCapacitor.Level.LOW
          && reportedSupercapLevel == SuperCapacitor.Level.NORMAL) {
        pendingSupercapEvent = SupercapEvent.LOW;
      }
      reportedSupercapLevel = level;
    }
  }

  /** 停站充电：停稳且开着车门（{@link #trainDoorsOpen}），或停在站台接手开关门的这一站（驾驶员这边看不到站台开的门，按停在这一站算）。 */
  boolean chargesSupercap() {
    return isStopped()
        && (trainDoorsOpen() || (driverLink != null && driverLink.stationDoorsTakenOver()));
  }

  /** 车门开着：驾驶员自己开的，或这一站车门归车掌、车掌开着（含关门动画；驾驶员这边的车门状态这时一直是关着的）。 */
  public boolean trainDoorsOpen() {
    return anyDoorOpen() || (driverLink != null && driverLink.guardDoorsOpen());
  }

  /** 会话结束：不再充电。 */
  public void stopCharging() {
    if (supercap != null) {
      supercap.stopCharging();
    }
  }

  /** 接管时按列车上保存的电量开始，并按它定下已报过的状态（不在上车时补报“电量低”）。 */
  public void restoreSupercap(double fraction) {
    if (supercap != null) {
      supercap.reset(fraction);
      reportedSupercapLevel = supercap.level();
    }
  }

  private static double clampScale(double scale) {
    return Double.isNaN(scale) ? 1.0 : Math.max(0.0, Math.min(1.0, scale));
  }

  /** 上一次记进诊断日志的停站阶段（只用于在阶段变化时记一条）。 */
  public DriverStationStop.Phase lastStationPhase() {
    return lastStationPhase;
  }

  public void setLastStationPhase(DriverStationStop.Phase phase) {
    this.lastStationPhase = phase;
  }

  /** 免任务的调度列车教程授权，跟随本次会话，结束时不转给下一班。 */
  public Optional<UUID> tutorialDrive() {
    return tutorialDrive;
  }

  /** 终点开门后锁定自动制动，直到教程交还。即使停站结束或信号转绿，也不再接受牵引和换端。 */
  boolean parkTutorialAtTerminal(boolean terminal) {
    if (tutorialDrive.isPresent() && terminal && isStopped()) {
      tutorialParked = true;
    }
    return tutorialParked;
  }

  boolean tutorialParked() {
    return tutorialParked;
  }

  void bindTutorialDrive(UUID drive) {
    tutorialDrive = Optional.of(drive);
  }

  /** 驾驶调度列车时的控制链路；驾驶非调度列车时为 {@code null}。 */
  public DriverLink driverLink() {
    return driverLink;
  }

  /** 接上调度列车的控制链路。 */
  public void attachDriverLink(DriverLink link) {
    this.driverLink = link;
    if (link != null) {
      link.signalPreview()
          .configureDynamics(
              dynamics.params().accelBps2(),
              dynamics.params().maxSpeedBps(),
              config.driver().stopMarginBlocks());
    }
  }

  /**
   * 接管行驶中的列车时，在首次调度取样前按实测车速和当前制动力准备前瞻。
   *
   * @return 是否需要安排一次完整刷新。与行驶中补查共用节流，等待期间仍按无许可防护。
   */
  boolean prepareRollingTakeover() {
    if (driverLink == null || !driverLink.controlsPhysically() || isStopped()) {
      return false;
    }
    driverLink.prepareSignalPreview(
        speedBps(), serviceDecelBps2(), serviceResponseSeconds(), config.driver());
    return driverLink.requestSignalRefresh(config.driver().directiveStaleTicks());
  }

  private double serviceDecelBps2() {
    return dynamics.params().decelBps2() * config.brakeFraction(Notch.B4) * cab.brakeScale();
  }

  private double serviceResponseSeconds() {
    return dynamics.serviceResponseSeconds() + cab.serviceApplyLagSeconds();
  }

  /** 是否在驾驶调度列车。 */
  public boolean isDispatchDriving() {
    return driverLink != null;
  }

  /** 共享准入和每帧续期只接受仍在座的同一驾驶员。离座、换端、交还、紧急扣车时不自动换控制方。 */
  boolean sectionReady() {
    return attended()
        && driverLink != null
        && !driverLink.cabHold()
        && !driverLink.handbackRequested()
        && !driverLink.turnbackPending()
        && !driverLink.emergencyLatched()
        && tutorialDrive.isEmpty();
  }

  /** ATO：自动运行操纵列车，驾驶员只确认发车，可拉 EB 转为人工驾驶。 */
  public boolean isAto() {
    return driverLink != null && !driverLink.controlsPhysically();
  }

  /** ATO 下没有控车动作推进：按实测车速累计里程（卡住计时、指令后的里程都靠它）。 */
  public void addOdometer(double blocks) {
    if (blocks > 0.0 && Double.isFinite(blocks)) {
      odometerBlocks += blocks;
    }
  }

  /** 过期的许可不可继续显示绿灯，也不可用旧包络推算下一信号。 */
  public boolean hasFreshDirective() {
    return driverLink != null
        && driverLink.directive() != null
        && driverLink.ticksSinceDirective() <= config.driver().directiveStaleTicks();
  }

  /**
   * 算此刻的行车引导：前方目标、距离、建议速度与是否提示开始制动（回差按上一次的结论）。
   *
   * <p>ATO 下调度不向驾驶员下发行车许可，只按前方停车点给目标与距离，不给建议速度、不提示制动。
   *
   * @return 驾驶非调度列车时为空
   */
  public Optional<DriverGuidance.Advice> updateGuidance(DriverGuidanceConfig guidance) {
    DriverLink link = driverLink;
    if (link == null) {
      adviceBraking = false;
      return Optional.empty();
    }
    boolean physically = link.controlsPhysically();
    DriverDirective directive = physically && hasFreshDirective() ? link.directive() : null;
    DriverProtection.Decision decision = physically ? link.lastDecision() : null;
    double permitted =
        decision != null
            ? decision.permittedBps()
            : directive != null ? directive.permittedBps() : speedBps();
    // STOP 的目标 0 是终点速度。途中建议速度由停车曲线和当前容许速度决定。
    double requested =
        directive == null || directive.isStop()
            ? Double.POSITIVE_INFINITY
            : directive.requestedBps();
    // 停车信号没给距离（就地停车）按停车点就在车头处。
    double stopSignal =
        directive != null && directive.isStop()
            ? directive.distanceBlocks().isPresent() ? link.authorityAheadBlocks() : 0.0
            : Double.NaN;
    List<SignalLookahead.EdgeSpeedConstraint> edges =
        directive == null || directive.envelope() == null
            ? List.of()
            : directive.envelope().edgeLimits();
    DriverLink.StationTarget station = link.stationTarget().orElse(null);
    double lead = directive == null ? 0 : config.guidanceLeadSeconds();
    DriverGuidance.Advice advice =
        DriverGuidance.evaluate(
            new DriverGuidance.Input(
                speedBps(),
                isStopped(),
                requested,
                permitted,
                stopSignal,
                station == null ? Double.NaN : station.remainingBlocks(),
                edges,
                link.travelledSinceDirective(),
                serviceDecelBps2(),
                serviceResponseSeconds(),
                config.driver().stopMarginBlocks(),
                adviceBraking),
            guidance,
            link.signalPreview().next(directive),
            lead,
            link.section(),
            link.signalPreview().reachableSpeedBps(speedBps(), lead),
            link.signalPreview().possibleStopBlocks(directive));
    if (directive != null && !isStopped()) {
      advice = advice.withCautionStatus(directive, link.signalPreview());
    }
    if (!physically && advice.brake()) {
      advice =
          new DriverGuidance.Advice(
              advice.target(), advice.suggestedBps(), DriverGuidance.Action.RUN, Optional.empty());
    }
    adviceBraking = advice.brake();
    return Optional.of(link.guideTraction(advice, speedBps(), lead > 0 && !isStopped()));
  }

  /**
   * 这一帧给提示音用的驾驶状态。
   *
   * @param advice 这一帧的行车引导；驾驶非调度列车时为 {@code null}
   */
  public DriveCueTracker.Snapshot cueSnapshot(DriverGuidance.Advice advice) {
    DriverLink link = driverLink;
    boolean physically = link == null || link.controlsPhysically();
    boolean overspeedRed =
        physically
            && OverspeedLevel.classify(speedBps(), displayLimitBps(), overspeedRedRatio())
                == OverspeedLevel.OVER;
    if (link == null) {
      return new DriveCueTracker.Snapshot(
          false, -1, DriverProtection.Intervention.NONE, overspeedRed, false, null, false);
    }
    DriverDirective directive = physically ? link.directive() : null;
    int aspectRank =
        directive == null
            ? -1
            : switch (directive.displayAspect()) {
              case PROCEED -> 0;
              case PROCEED_WITH_CAUTION -> 1;
              case CAUTION -> 2;
              case STOP -> 3;
            };
    DriverProtection.Decision decision = physically ? link.lastDecision() : null;
    return new DriveCueTracker.Snapshot(
        physically && link.signalAcknowledge().pending(),
        aspectRank,
        decision == null ? DriverProtection.Intervention.NONE : decision.intervention(),
        overspeedRed,
        (advice != null && (advice.brake() || advice.prepare()))
            || link.signalPreview().active(directive),
        link.stationStop().map(DriverStationStop::phase).orElse(null),
        link.departurePrompt());
  }

  /** 驾驶调度列车时到此刻为止的成绩估算（侧边栏显示）；还没算过时为空。 */
  public Optional<ScoreRules.Result> liveScore() {
    return Optional.ofNullable(liveScore);
  }

  public void setLiveScore(ScoreRules.Result result) {
    this.liveScore = result;
  }

  /** 驾驶台的“结束驾驶”按钮点过一次，等再次点击确认，直到 {@code untilTick}。 */
  public void armEnd(long untilTick) {
    this.endArmedUntilTick = untilTick;
  }

  /** “结束驾驶”是否在等再次点击确认。 */
  public boolean endArmed(long nowTick) {
    return nowTick < endArmedUntilTick;
  }

  /** 让正在运行的控车动作自行退出（转为 ATO 时由自动运行接着操纵）。 */
  public void releaseAction() {
    nextActionGeneration();
  }

  /** 会话累计走过的距离（格），按积分速度计。 */
  public double odometerBlocks() {
    return odometerBlocks;
  }

  /** 调度要求立即停住时同步归零积分速度并锁住手柄。共享区保护停车可以逐帧重发，只有普通强停计分。 */
  void stopImmediately(DriverInterrupt reason) {
    resetSpeed(0.0);
    forceEmergency();
    if (reason == DriverInterrupt.EMERGENCY_INSTANT && driverLink != null) {
      driverLink.countForcedStop();
    }
  }

  /** 立即施加紧急制动（停稳前不能缓解）。 */
  public void forceEmergency() {
    selector.force(Notch.EB);
  }

  /** 超出限速的比例达到它时标红，否则标黄。 */
  public double overspeedRedRatio() {
    return config.overspeedRedRatio();
  }

  /** 是否已停稳。 */
  public boolean isStopped() {
    return dynamics.speedBps() <= config.stoppedSpeedBps();
  }

  /** 这列车的启动流程状态。 */
  public TrainSetup setup() {
    return setup;
  }

  /** simulation 级的车上系统。 */
  public CabSystems cab() {
    return cab;
  }

  /** 当前的牵引（正）或制动（负）力度，满力为 1，紧急制动可超过 1。 */
  public double effort() {
    return dynamics.effort();
  }

  /** 紧急制动力相对常用制动的倍数，即力度的下限的绝对值。 */
  public double emergencyMultiplier() {
    return config.emergencyMultiplier();
  }

  /** 驾驶员有操作（换档、右键）：警惕装置重新计时。 */
  public void acknowledgeVigilance(long nowTick) {
    cab.acknowledge(nowTick);
  }

  /** 驾驶台提示占着动作栏到哪个 tick 为止；之前驾驶 HUD 不覆盖动作栏。 */
  public long actionBarHeldUntil() {
    return actionBarHeldUntil;
  }

  public void holdActionBar(long untilTick) {
    this.actionBarHeldUntil = untilTick;
  }

  /** 取出并清除上一次推进时警惕装置产生的事件。 */
  public Vigilance.Event takeVigilanceEvent() {
    Vigilance.Event event = pendingVigilanceEvent;
    pendingVigilanceEvent = Vigilance.Event.NONE;
    return event;
  }

  /** 本会话的仿真等级（会话开始时定下，玩家自选的或 drive.yml 的）。 */
  public SimulationLevel level() {
    return config.level();
  }

  /** 本会话启动流程的操作方式（取会话开始时的仿真等级）。 */
  public SimulationLevel.SetupMode setupMode() {
    return config.level().setupMode();
  }

  /** 换向手柄的位置。 */
  public ReverserPosition reverser() {
    return reverser;
  }

  public void setReverser(ReverserPosition position) {
    this.reverser = Objects.requireNonNull(position, "position");
  }

  /** 左车门（按驾驶员面朝的方向）是否打开。 */
  public boolean isLeftDoorOpen() {
    return leftDoorOpen;
  }

  /** 右车门（按驾驶员面朝的方向）是否打开。 */
  public boolean isRightDoorOpen() {
    return rightDoorOpen;
  }

  public boolean anyDoorOpen() {
    return leftDoorOpen || rightDoorOpen;
  }

  /** 车门正在关：关门动画放到这个 tick 才结束。 */
  public void markDoorsClosing(long untilTick) {
    doorsClosingUntilTick = Math.max(doorsClosingUntilTick, untilTick);
  }

  /** 关门动画是否还在放（车门还没真正关上）。 */
  public boolean doorsClosing(long nowTick) {
    return !anyDoorOpen() && nowTick < doorsClosingUntilTick;
  }

  /**
   * 记录车门状态。
   *
   * @param left 是否为左车门；否则为右车门
   * @param open 是否打开
   */
  public void setDoorOpen(boolean left, boolean open) {
    if (left) {
      leftDoorOpen = open;
    } else {
      rightDoorOpen = open;
    }
  }

  /** 发给该驾驶员的背包数据包曾改写失败（客户端可能看到过真实物品）；网络线程会写入。 */
  public boolean rewriteFailed() {
    return rewriteFailed;
  }

  public void markRewriteFailed() {
    this.rewriteFailed = true;
  }

  /** 菜单窗口上半部分的槽位数；没有打开菜单时为 0。网络线程会读取它。 */
  public int menuTopSize() {
    return menuTopSize;
  }

  public void setMenuTopSize(int size) {
    this.menuTopSize = Math.max(0, size);
  }

  /**
   * 驾驶员所在的驾驶室当前是不是编组的车头端。
   *
   * <p>座位在编组前半的车厢时算车头端，后半算车尾端。单节车、以及奇数节编组正中间的车厢没有前后之分（调头后序号不变）， 这时改为记录我们调过几次头。
   *
   * @param memberCount 编组节数
   */
  public boolean cabAtHead(int memberCount) {
    if (hasNoFront(memberCount)) {
      return !ambiguousCabReversed;
    }
    return binding.cabSign(memberCount) > 0;
  }

  private boolean hasNoFront(int memberCount) {
    return memberCount <= 1 || ((memberCount & 1) == 1 && binding.memberIndex() == memberCount / 2);
  }

  /**
   * 驾驶员想去的方向是否就是编组车头指向的方向。
   *
   * <p>前进挡时驾驶员要朝自己面朝的方向走，后退挡时朝相反方向走；空挡不牵引，无所谓方向。TrainCarts 只会沿车头方向给正的前进力，所以两者不一致时必须先把整列调头。
   *
   * @param memberCount 编组节数
   */
  public boolean travelsTowardHead(int memberCount) {
    if (reverser == ReverserPosition.NEUTRAL) {
      return true;
    }
    return cabAtHead(memberCount) == (reverser == ReverserPosition.FORWARD);
  }

  /**
   * 现在能不能调头：已停稳，且距离上一次调头已过最小间隔。
   *
   * @param nowTick 当前服务器 tick
   */
  public boolean mayReverse(long nowTick) {
    return isStopped() && nowTick - lastReverseTick >= MIN_REVERSE_INTERVAL_TICKS;
  }

  /**
   * 记下我们刚把整列调了头。
   *
   * @param memberCount 编组节数
   * @param nowTick 当前服务器 tick
   */
  public void noteReversedByUs(int memberCount, long nowTick) {
    if (hasNoFront(memberCount)) {
      ambiguousCabReversed = !ambiguousCabReversed;
    }
    lastReverseTick = nowTick;
  }

  /** 会话开始前玩家选中的快捷栏槽位；结束时还原。尚未记录时为 -1。 */
  public int originalHeldSlot() {
    return originalHeldSlot;
  }

  public void setOriginalHeldSlot(int slot) {
    this.originalHeldSlot = slot;
  }

  /** 上一次推进发生的服务器 tick；用来发现动作被 TrainCarts 清掉了。 */
  public long lastAdvanceTick() {
    return lastAdvanceTick;
  }

  /** 记下动作刚被挂上的时刻，避免在它第一次推进之前被当作已丢失而重复挂载。 */
  public void touch(long nowTick) {
    lastAdvanceTick = nowTick;
  }

  /**
   * 开始新一代控车动作，返回它的代号。
   *
   * <p>旧一代动作下次更新时发现代号不符就自行结束，所以任何时刻最多只有一个动作在推进速度。
   */
  int nextActionGeneration() {
    return ++actionGeneration;
  }

  int actionGeneration() {
    return actionGeneration;
  }

  /** 以给定速度重新开始积分；接管已在运动的列车时使用。 */
  public void resetSpeed(double speedBps) {
    dynamics.reset(speedBps);
  }

  public void noteSneak(long nowTick) {
    this.lastSneakTick = nowTick;
  }

  /** 潜行键状态（输入事件）：按下的那一刻记为一次潜行，按住不放不重复记。 */
  public void noteSneakInput(boolean sneaking, long nowTick) {
    if (sneaking && !sneakHeld) {
      this.lastSneakTick = nowTick;
    }
    this.sneakHeld = sneaking;
    this.sneakEdges = true;
  }

  /** 潜行键此刻是否按着（只在收得到输入事件时可靠）。 */
  public boolean sneakHeld() {
    return sneakHeld;
  }

  /** 是否收到过潜行键的输入事件：收到过时 {@link #lastSneakTick()} 只在重新按下时变。 */
  public boolean sneakEdges() {
    return sneakEdges;
  }

  /** 最近一次按下潜行键的 tick。 */
  public long lastSneakTick() {
    return lastSneakTick;
  }

  /** 按 Shift 离座的防误操作。 */
  public SeatExitGuard exitGuard() {
    return exitGuard;
  }

  /** 放行了一次玩家发起的离座（按住 Shift 等到停车才离座时，离座时刻可能已远离按下的时刻）。 */
  public void noteExitAllowed(long nowTick) {
    this.exitAllowedTick = nowTick;
  }

  /** 系统刚把驾驶员直接送进另一端驾驶室（折返换端）。 */
  public void noteCabMove(long nowTick) {
    this.cabMovedTick = nowTick;
  }

  /** 刚被直接送进驾驶室的几个 tick 内：TrainCarts 还没让人坐下时按送回座位处理，不当成走远了。 */
  public boolean cabMovedRecently(long nowTick) {
    return nowTick - cabMovedTick <= CAB_MOVE_SETTLE_TICKS;
  }

  /** 拦下了一次玩家发起的离座：这次按键之后若仍掉出座位，按意外离座处理（送回座位），不算主动离座。 */
  public void noteExitBlocked(long nowTick) {
    this.exitBlockedTick = nowTick;
  }

  /** 潜行或放行离座后多少 tick 内离座视为主动离座；最近一次按键的离座请求被拦下时不算。 */
  public boolean sneakedRecently(long nowTick) {
    if (exitBlockedTick >= lastSneakTick && exitBlockedTick > exitAllowedTick) {
      return false;
    }
    return nowTick - Math.max(lastSneakTick, exitAllowedTick) <= config.exitSneakWindowTicks();
  }

  /** 记录驾驶员离开座位，返回已离开多少 tick。 */
  public long markSeatLost(long nowTick) {
    seated = false;
    if (seatLostSinceTick < 0) {
      seatLostSinceTick = nowTick;
    }
    return nowTick - seatLostSinceTick;
  }

  public void markSeated() {
    seatLostSinceTick = -1;
    seated = true;
  }

  /** 记录找不到编组，返回已找不到多少 tick。 */
  public long markGroupMissing(long nowTick) {
    if (groupMissingSinceTick < 0) {
      groupMissingSinceTick = nowTick;
    }
    return nowTick - groupMissingSinceTick;
  }

  public void markGroupFound() {
    groupMissingSinceTick = -1;
  }

  /**
   * 驾驶员离开：转入制动停车。
   *
   * @return 是否转入了制动停车；已经结束或已在制动时返回 {@code false}
   */
  public boolean beginStopping(EndReason reason) {
    if (phase != Phase.ACTIVE) {
      return false;
    }
    this.endReason = reason;
    this.phase = Phase.STOPPING;
    return true;
  }

  /** 结束会话，不再控车。 */
  public void finish(EndReason reason) {
    if (phase == Phase.ENDED) {
      return;
    }
    if (endReason == null) {
      endReason = reason;
    }
    this.phase = Phase.ENDED;
    dynamics.reset(0.0);
  }

  /**
   * 推进一 tick：按档位积分速度，并在制动停车阶段停稳后结束会话。
   *
   * @param group 被驾驶的编组
   * @param nowTick 当前服务器 tick
   */
  void advance(MinecartGroup group, long nowTick) {
    if (nowTick == lastAdvanceTick) {
      return;
    }
    lastAdvanceTick = nowTick;
    var properties = group.getProperties();
    raiseTopSpeed(properties);
    lastCapBps =
        speedLimit.onTick(
            properties.getSpeedLimit(), dynamics.topSpeedBps(), properties::setSpeedLimit);
    detectStall(group);
    Notch effective = notch();
    boolean parkingBraking = cab.enabled() && cab.air().parkingApplied() && !isStopped();
    if (parkingBraking && effective != Notch.EB) {
      // 行进中停放制动（弹簧制动）施加着，例如失风后自动施加：至少按 B4 制动。
      effective = Notch.B4;
    }
    if (driverLink != null && driverLink.controlsPhysically()) {
      effective = superviseDriver(effective, nowTick);
    }
    // 失效导向安全：紧急制动、无人驾驶时（含折返换端途中）的自动制动与停放制动不靠主风缸，不随风压打折，也不用电制动。
    boolean failSafe = effective == Notch.EB || parkingBraking || !attended();
    boolean mainCircuit = setup.mainCircuitPowered();
    double speedBefore = dynamics.speedBps();
    double tractionScale = cab.tractionScale(speedBefore);
    dynamics.step(
        STEP_SECONDS,
        effective,
        lastCapBps,
        tractionScale,
        failSafe ? FULL_BRAKE : demand -> cab.serviceBrakeScale(demand, speedBefore, mainCircuit));
    odometerBlocks += dynamics.speedBps() * STEP_SECONDS;
    tickSupercap(failSafe, mainCircuit, tractionScale, speedBefore);
    boolean attended = attended();
    Vigilance.Event event =
        cab.tick(
            nowTick,
            STEP_SECONDS,
            new CabTick(
                setup.state(SetupSystem.AUX) == TrainSetup.State.ON,
                mainCircuit,
                Math.max(0.0, -dynamics.effort()),
                failSafe,
                effective == Notch.EB,
                speedBefore,
                isStopped(),
                attended,
                setup.ready()));
    if (cab.takeEmergencyRequest()) {
      // 制动管失压：紧急制动，停稳前不能缓解。
      selector.force(Notch.EB);
    }
    if (event == Vigilance.Event.TRIPPED && driverLink != null) {
      driverLink.countVigilanceTrip();
    }
    if (event == Vigilance.Event.TRIPPED) {
      // 警惕装置超时：紧急制动，停稳前不能缓解（档位选择器的紧急制动锁定）。
      selector.force(Notch.EB);
    }
    if (event != Vigilance.Event.NONE) {
      pendingVigilanceEvent = event;
    }
    if (phase == Phase.STOPPING && dynamics.speedBps() <= config.stoppedSpeedBps()) {
      finish(endReason);
    }
  }

  /**
   * 保护包络：按调度层的指令决定此刻是否介入，返回介入后实际生效的档位。
   *
   * <p>立即停住时把积分速度清零（控车动作随之把列车速度写成 0）；紧急制动锁住手柄，停稳后才能缓解。
   */
  Notch superviseDriver(Notch effective, long nowTick) {
    DriverLink link = driverLink;
    boolean stopped = isStopped();
    // 信号变严要右键确认：行车中迟迟不确认先常用制动，再紧急制动。
    SignalAcknowledge confirm = link.signalAcknowledge();
    if (link.directive() != null) {
      confirm.observe(
          link.directive().displayAspect(),
          nowTick,
          !stopped,
          config.level() == SimulationLevel.SIMULATION);
    }
    SignalAcknowledge.Intervention unconfirmed = confirm.intervention(nowTick, !stopped);
    if (unconfirmed == SignalAcknowledge.Intervention.EMERGENCY) {
      selector.force(Notch.EB);
      effective = Notch.EB;
    } else if (unconfirmed == SignalAcknowledge.Intervention.SERVICE) {
      effective = atLeastServiceBrake(effective);
    }
    if (stopped && link.emergencyLatched()) {
      link.releaseEmergency();
    }
    DriverLink.StationTarget station = link.stationTarget().orElse(null);
    DriverProtection.Decision decision =
        link.supervise(
            new DriverProtection.Input(
                dynamics.speedBps(),
                stopped,
                link.directive(),
                link.ticksSinceDirective(),
                link.travelledSinceDirective(),
                serviceDecelBps2(),
                dynamics.emergencyStoppingDistanceBlocks(),
                serviceResponseSeconds(),
                link.serviceStopRequested(),
                link.serviceLatched(),
                station == null ? Double.NaN : station.remainingBlocks(),
                station != null && station.precise(),
                station != null && link.terminalAhead(),
                effective == Notch.B4 || effective == Notch.EB),
            config.driver(),
            nowTick,
            lastCapBps);
    // 与这一拍的制动判定共用同一份跟驰距离，不再读取或写入 TC 限速属性。
    lastCapBps = Math.min(lastCapBps, decision.sectionCapBps());
    if (decision.handbackRequested()) {
      // 共享期间同样要求停车，但擅自交还会让整个共享区失去监督。新固定许可到来前维持停车。
      if (link.inSection()) {
        link.requestServiceStop();
      } else {
        link.requestHandback("directive-stale");
      }
    }
    switch (decision.intervention()) {
      case CLAMP -> {
        dynamics.reset(0.0);
        selector.force(Notch.EB);
        return Notch.EB;
      }
      case EMERGENCY -> {
        selector.force(Notch.EB);
        return Notch.EB;
      }
      case SERVICE -> {
        return atLeastServiceBrake(effective);
      }
      default -> {}
    }
    if (link.emergencyLatched()) {
      selector.force(Notch.EB);
      return Notch.EB;
    }
    if (decision.tractionInhibited() && effective.isTraction()) {
      return Notch.N;
    }
    return effective;
  }

  /** 至少按 B4 制动；手柄已在更重的档位时保持。 */
  private static Notch atLeastServiceBrake(Notch effective) {
    if (effective == Notch.EB || effective == Notch.B4) {
      return effective;
    }
    return Notch.B4;
  }

  /**
   * 写给 TrainCarts 的前进力（blocks/tick，已按物理小步数均分）。
   *
   * <p>永远不为负：TrainCarts 的前进力是沿当前运动方向的，负值会让速度方向每个 tick 翻转一次。要朝车尾方向开，先把整列调头。
   */
  double forcePerStep(int stepCount) {
    return dynamics.speedBps() / TICKS_PER_SECOND / Math.max(1, stepCount);
  }

  /** 我们命令了速度而车厢却停住，说明被挡（碰撞、脱轨），把积分速度归零，免得挡开后列车突然冲出去。 */
  private void detectStall(MinecartGroup group) {
    if (dynamics.speedBps() <= STALL_DETECT_BPS) {
      stallTicks = 0;
      return;
    }
    boolean anyStopped = false;
    for (MinecartMember<?> member : group) {
      if (member.getRealSpeed() < STALLED_BPT) {
        anyStopped = true;
        break;
      }
    }
    stallTicks = anyStopped ? stallTicks + 1 : 0;
    if (stallTicks >= STALL_CONFIRM_TICKS) {
      dynamics.reset(0.0);
      stallTicks = 0;
    }
  }
}
