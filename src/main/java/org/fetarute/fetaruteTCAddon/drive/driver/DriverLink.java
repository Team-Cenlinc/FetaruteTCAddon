package org.fetarute.fetaruteTCAddon.drive.driver;

import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;
import java.util.function.LongSupplier;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverDirective;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverSignalPreview;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverStationStop;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SectionIndication;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SpeedEnvelope;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.StopAlignment;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.StopWindow;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.drive.driver.score.ScoreRules;
import org.fetarute.fetaruteTCAddon.drive.driver.score.StopScore;
import org.fetarute.fetaruteTCAddon.drive.driver.score.TaskScore;

/**
 * 一名驾驶员与一列调度列车之间的控制链路：调度层交来的最新指令、调度层的停车要求，以及保护包络最近一次的结论。
 *
 * <p>只在服务器主线程读写。
 */
public final class DriverLink {

  private final UUID playerId;
  private final String trainName;
  private final DoubleSupplier odometer;
  private final LongSupplier clock;
  private TrainProperties properties;
  private boolean guardAboard;
  private DrivingMode mode = DrivingMode.MANUAL;

  private DriverDirective directive;
  private long directiveTick;
  private double odometerAtDirective;
  private boolean serviceStopRequested;
  private boolean emergencyLatched;
  private String handbackReason;
  private final DriverSignalPreview signalPreview;
  private final DriverGuidance.Recovery guidanceRecovery = new DriverGuidance.Recovery();
  private long lastSignalRequest = Long.MIN_VALUE;
  private final DriverProtection protection = new DriverProtection();
  private DriverProtection.Decision lastDecision;
  private DriverProtection.Intervention brakeNotice = DriverProtection.Intervention.NONE;
  private long brakeNoticeUntil;
  private static final int BRAKE_NOTICE_TICKS = 20;

  private Optional<SectionIndication> section = Optional.empty();
  private BooleanSupplier sectionCurrent = () -> false;
  private final FollowingDelay followingDelay = new FollowingDelay();
  private double atoAccelBps2;
  private double sectionOdometer;

  private DriverStationStop stationStop;
  private NodeId completedStopNode;
  private StopWindow stopWindow = StopWindow.DEFAULTS;
  private NodeId approachNode;
  private boolean approachStation;
  private StopAlignment.Reference approachReference = StopAlignment.Reference.CENTER;
  private double approachRemainingAtSample = Double.NaN;
  private double odometerAtApproachSample;
  private long approachSampleTick;
  private Instant approachSampledAt;

  private DriverStationStop lastStop;
  private final SignalAcknowledge signalAcknowledge = new SignalAcknowledge();
  private TaskScore score = new TaskScore();

  /** 上次记里程时的里程表读数；还没记过时为 {@code NaN}。 */
  private double distanceOdometer = Double.NaN;

  /** ATO 下连续多少站超时未确认发车就判定驾驶员不在；0 表示不判定。 */
  private int awayAfterTimeouts;

  /** ATO 下连续超时未确认发车的站数，确认一次即清零。 */
  private int confirmTimeouts;

  /** 第一次超时以后挂起的里程与停站：确认发车或结算时照计，判定不在时作废。 */
  private double pendingManualBlocks;

  private double pendingAtoBlocks;

  /** 挂起的人工驾驶里程里车掌在岗的那段（同车加成）。 */
  private double pendingCrewBlocks;

  /** 上一站结束时的里程表读数（站台接手开关门时据此判断列车还在不在那一站）。 */
  private double lastStopEndedOdometer = Double.NaN;

  private int pendingAtoStops;

  /** 刚判定不在 / 刚恢复，等驾驶会话提示一次。 */
  private Boolean awayNotice;

  /** ATO 下终点站结算时的里程表读数：这一站已记进刚结算的那一趟，从这里发车不再记一站；没有时为 {@code NaN}。 */
  private double settledAtoStopOdometer = Double.NaN;

  /** 已记进上一趟成绩的停站（终点站结算时正在停的那一站）：停站结束时不再记进下一趟。 */
  private DriverStationStop settledStop;

  private int vigilanceTrips;
  private long stuckTicks;
  private long heldTicks;
  private double stuckOdometerAnchor;
  private DriverRescueLadder.Stage ladderStage = DriverRescueLadder.Stage.NONE;
  private long departureHoldSince = -1L;
  private long departureHoldQueriedAt = -1L;

  /** 本站出站放行着的累计时长（tick）：只有它计入确认发车的时限，前方不放行的时间不算。 */
  private long departureOpenTicks;

  private boolean departureConfirmed;
  private int lateDepartures;

  /** 停站将尽、开始接受提前确认发车时的里程；没有开始时为 NaN。列车一动即失效。 */
  private double departureArmOdometer = Double.NaN;

  /** 提前确认发车时的里程；没有提前确认时为 NaN。列车一动即失效。 */
  private double preConfirmOdometer = Double.NaN;

  /** 站台放行时的里程与 tick：刚放行的一小段时间里同一处不再开始接受确认（毫秒计的剩余停站与按 tick 计的停站可能差一秒）。 */
  private double departureReleasedOdometer = Double.NaN;

  private long departureReleasedTick = Long.MIN_VALUE;

  /** 放行后多久（tick）内原地不再开始接受确认；之后原地再停站（终点原地折返）照常接受。 */
  private static final long RELEASE_REARM_GUARD_TICKS = 100L;

  private DriverDoorSide requiredDoorSide = DriverDoorSide.NONE;
  private String targetLabel = "";
  private String nextStopLabel = "";
  private String skipOrder = "";
  private String skippedStation;
  private int tripSkippedStops;
  private boolean doorsClosing;
  private boolean turnbackPending;
  private boolean atLayover;
  private boolean cabHold;
  private int announcedStops;
  private DriverSchedule schedule;
  private DriverPass nextPass;
  private boolean terminalAhead;
  private DriverStationStop terminalStop;
  private DriverNextTrip nextTrip;
  private UUID announcedNextTrip;

  private int serviceInterventions;
  private int emergencyInterventions;
  private int forcedStops;
  private long blockingSeconds;
  private DriverCongestion.Stage congestionStage = DriverCongestion.Stage.NONE;

  /**
   * @param odometer 驾驶会话累计走过的距离（格）
   * @param clock 当前服务器 tick
   */
  public DriverLink(
      UUID playerId,
      String trainName,
      TrainProperties properties,
      DoubleSupplier odometer,
      LongSupplier clock) {
    this.playerId = Objects.requireNonNull(playerId, "playerId");
    this.trainName = Objects.requireNonNull(trainName, "trainName");
    this.properties = properties;
    this.odometer = Objects.requireNonNull(odometer, "odometer");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.signalPreview = new DriverSignalPreview(odometer, clock);
  }

  /** 每一监督帧单独记录里程。此处不刷新固定许可的时效、信号确认或超速记录。 */
  public void observeSection(SectionIndication indication, BooleanSupplier current) {
    section = Optional.of(indication);
    sectionCurrent = Objects.requireNonNull(current);
    sectionOdometer = odometer.getAsDouble();
    if (indication.locked() || (indication.limit().isEmpty() && !followingDelay.recovering())) {
      followingDelay.clear();
    }
  }

  /** 在账本正式移交前，即使车序为首车、许可为正或监督已经锁闭，也不能自动更换驾驶方式。 */
  public boolean inSection() {
    return section.isPresent();
  }

  /** 交接只撤销共享控制。尚未恢复的速度差由固定许可下的行驶里程继续核销。 */
  public void releaseSection() {
    if (!followingDelay.recovering()) {
      followingDelay.clear();
    }
    section = Optional.empty();
    sectionCurrent = () -> false;
  }

  /** 监督在两次动力学积分之间也可能失效。无有效帧时保留锁闭，不退回普通绿灯。 */
  public Optional<SectionIndication> section() {
    if (section.isEmpty()) {
      return section;
    }
    var sample = section.orElseThrow();
    if (sample.locked()) {
      return section;
    }
    double travelled = odometer.getAsDouble() - sectionOdometer;
    if (!sectionCurrent.getAsBoolean() || !Double.isFinite(travelled) || travelled < 0) {
      followingDelay.clear();
      section = Optional.of(sample.freeze());
      return section;
    }
    if (sample.limit().isEmpty() || travelled <= 0) {
      return section;
    }
    var limit = sample.limit().orElseThrow();
    return Optional.of(
        new SectionIndication(
            sample.position(),
            sample.count(),
            false,
            Optional.of(
                new SectionIndication.Limit(
                    Math.max(0, limit.blocks() - travelled), limit.capBps()))));
  }

  public UUID playerId() {
    return playerId;
  }

  public String trainName() {
    return trainName;
  }

  /** 这列车上有值乘的车掌：车门由车掌开关，发车等车掌的发车信号。 */
  public boolean guardAboard() {
    return guardAboard;
  }

  /**
   * 这一站车门归车掌（见 {@code
   * DriverControlRegistry#guardOperatesDoorsAt}）、车掌开着门（车掌回报给站台的，关门动画放完前也算开着）；不改停站状态。
   */
  public boolean guardDoorsOpen() {
    return guardAboard && stationStop != null && stationStop.active() && stationStop.anyDoorOpen();
  }

  /** 刚结束的这一站由站台接手开关门（驾驶员或车掌迟迟不开门），列车还停在原地：车门由站台开关，驾驶员与车掌这边都看不到。 */
  public boolean stationDoorsTakenOver() {
    return stationStop == null
        && lastStop != null
        && lastStop.doorsTakenOver()
        && stillAt(lastStopEndedOdometer);
  }

  public void setGuardAboard(boolean guardAboard) {
    this.guardAboard = guardAboard;
  }

  public TrainProperties properties() {
    return properties;
  }

  void rebind(TrainProperties newProperties) {
    if (properties != newProperties) {
      followingDelay.clear();
    }
    this.properties = newProperties;
  }

  public DrivingMode mode() {
    return mode;
  }

  public void setMode(DrivingMode mode) {
    if (this.mode != mode) {
      followingDelay.clear();
    }
    this.mode = Objects.requireNonNull(mode, "mode");
  }

  /** 转为人工驾驶：ATO 期间调度层不向驾驶员下发行车许可，旧许可的距离与包络早已过时，清掉后由下一条指令重新开始 （没有指令时防护按限制速度、停着不许起步）。 */
  public void enterManual() {
    followingDelay.clear();
    mode = DrivingMode.MANUAL;
    markPresent();
    cabHold = false;
    directive = null;
    lastDecision = null;
    brakeNotice = DriverProtection.Intervention.NONE;
    protection.reset();
    signalPreview.reset();
    guidanceRecovery.reset();
    lastSignalRequest = Long.MIN_VALUE;
    signalAcknowledge.reset();
    clearDepartureHold();
    departureArmOdometer = Double.NaN;
    preConfirmOdometer = Double.NaN;
    if (handbackReason == null) {
      serviceStopRequested = false;
    }
  }

  /** 转为 ATO：清掉人工驾驶时等着的信号确认与防护结论。 */
  public void enterAto() {
    followingDelay.clear();
    mode = DrivingMode.ATO;
    lastDecision = null;
    brakeNotice = DriverProtection.Intervention.NONE;
    protection.reset();
    signalPreview.reset();
    guidanceRecovery.reset();
    lastSignalRequest = Long.MIN_VALUE;
    signalAcknowledge.reset();
  }

  /** 驾驶员是否物理控车（ATO 下由自动运行代为操纵）。 */
  public boolean controlsPhysically() {
    return mode == DrivingMode.MANUAL;
  }

  /** ATO 下扣着列车等驾驶员换端：终点站待命到派车放行、折返换端进行中。期间调度层按驾驶员控制处理，放行时只调头、不发车；驾驶员坐进发车端后解除，交回自动运行发车。 */
  public boolean cabHold() {
    return cabHold && mode == DrivingMode.ATO;
  }

  /**
   * 设置 ATO 换端扣车。开始与解除时都清掉手上的行车许可：扣车期间只认放行后新收到的许可，解除后 ATO 不再收许可。
   *
   * @return 状态是否有变化
   */
  public boolean setCabHold(boolean hold) {
    boolean effective = hold && mode == DrivingMode.ATO;
    if (effective == cabHold) {
      return false;
    }
    cabHold = effective;
    directive = null;
    return true;
  }

  /** 在岗 ATO 仅旁听普通上限和原有斜坡包络，不能因此刷新人工驾驶许可。 */
  void observeAtoCurve(double limitBps, double accelBps2, SpeedEnvelope envelope, int ttlTicks) {
    atoAccelBps2 = accelBps2;
    followingDelay.observe(
        limitBps, envelope, odometer.getAsDouble(), clock.getAsLong() + ttlTicks);
  }

  /** 收到调度层的新指令。 */
  public void acceptDirective(DriverDirective newDirective) {
    Objects.requireNonNull(newDirective, "directive");
    long tick = clock.getAsLong();
    if (directive != null
        && (directive.aspect() == SignalAspect.CAUTION
            || directive.aspect() == SignalAspect.PROCEED_WITH_CAUTION)
        && newDirective.aspect() == SignalAspect.PROCEED
        && newDirective.allowLaunch()
        && newDirective.envelope() != null
        && newDirective.envelope().progressOnly()) {
      directive = directive.retainCaution(newDirective, travelledSinceDirective());
      return;
    }
    if (directive != null && directiveTick == tick) {
      newDirective = newDirective.afterSameTick(directive);
    }
    this.directive = newDirective;
    // 变严后即使在同一巡检周期又放行，也不应恢复旧的下一信号。
    if (newDirective.aspect() != SignalAspect.PROCEED || !newDirective.allowLaunch()) {
      signalPreview.clearIndication();
    }
    this.directiveTick = tick;
    this.odometerAtDirective = odometer.getAsDouble();
    if (!newDirective.isStop() && handbackReason == null) {
      serviceStopRequested = false;
    }
  }

  /** 只平滑人工驾驶 HUD 的建议速度。无有效许可、停稳或关闭预告时，下一次引导从头开始。 */
  public DriverGuidance.Advice guideTraction(
      DriverGuidance.Advice advice, double speed, boolean enabled) {
    if (!enabled) {
      guidanceRecovery.reset();
      return advice;
    }
    return guidanceRecovery.apply(advice, speed, clock.getAsLong(), signalPreview);
  }

  /** 驾驶室使用的预告，与实际行车许可分开。 */
  public DriverSignalPreview signalPreview() {
    return signalPreview;
  }

  /** 接管首拍和后续物理拍共用同一前瞻范围，只提供取样参数，不签发或续期许可。 */
  public void prepareSignalPreview(
      double speedBps, double serviceDecelBps2, double responseSeconds, DriverConfig config) {
    signalPreview.update(
        speedBps,
        serviceDecelBps2,
        responseSeconds,
        config.cautionLeadSeconds(),
        config.directiveStaleTicks());
  }

  /** 行驶中若完整巡检过慢，按最多一秒、至多半个过期周期补查。请求本身不续期，失败后仍按原规则过期。 */
  public boolean requestSignalRefresh(int staleTicks) {
    long interval = Math.max(1, Math.min(20, staleTicks / 2));
    long now = clock.getAsLong();
    if (!controlsPhysically()
        || (ticksSinceDirective() < interval && !signalPreview.needsSample(interval))
        || (lastSignalRequest != Long.MIN_VALUE && now - lastSignalRequest < interval)) {
      return false;
    }
    lastSignalRequest = now;
    return true;
  }

  public DriverDirective directive() {
    return directive;
  }

  /** 收到最近一次指令时的 tick；还没收到时为 {@link Long#MIN_VALUE}。 */
  public long directiveTick() {
    return directive == null ? Long.MIN_VALUE : directiveTick;
  }

  /** 收到最近一次指令后过了多少 tick；还没收到时为 {@link Long#MAX_VALUE}。 */
  public long ticksSinceDirective() {
    return directive == null ? Long.MAX_VALUE : Math.max(0L, clock.getAsLong() - directiveTick);
  }

  /** 收到最近一次指令后走了多远（格）。 */
  public double travelledSinceDirective() {
    return directive == null ? 0.0 : Math.max(0.0, odometer.getAsDouble() - odometerAtDirective);
  }

  /** 行车许可还允许车头往前走多远（格）：不是停车信号时为无穷大；停车信号按授权末端减去收到指令后走过的距离； 没有指令或停车信号没给距离时为 0。 */
  public double authorityAheadBlocks() {
    if (directive == null) {
      return 0.0;
    }
    if (!directive.isStop()) {
      return Double.POSITIVE_INFINITY;
    }
    return directive.distanceBlocks().isPresent()
        ? Math.max(0.0, directive.distanceBlocks().getAsLong() - travelledSinceDirective())
        : 0.0;
  }

  /** 站停的停车窗口（驾驶配置）。 */
  public StopWindow stopWindow() {
    return stopWindow;
  }

  public void setStopWindow(StopWindow window) {
    this.stopWindow = window == null ? StopWindow.DEFAULTS : window;
  }

  /** 调度层要求停车（自动运行下的立即停车）；收到下一条非停车指令时解除，已请求交还时不解除。 */
  public void requestServiceStop() {
    serviceStopRequested = true;
  }

  public boolean serviceStopRequested() {
    return serviceStopRequested;
  }

  /** 调度层要求紧急制动，停稳后解除。 */
  public void latchEmergency() {
    emergencyLatched = true;
  }

  public boolean emergencyLatched() {
    return emergencyLatched;
  }

  public void releaseEmergency() {
    emergencyLatched = false;
  }

  /** 请求停车后交还自动运行。 */
  public void requestHandback(String reason) {
    if (handbackReason == null) {
      handbackReason = reason == null ? "unknown" : reason;
    }
    serviceStopRequested = true;
  }

  public boolean handbackRequested() {
    return handbackReason != null;
  }

  public String handbackReason() {
    return handbackReason;
  }

  /** 将连续的防护判定和介入计数绑定到本次人工驾驶，调度重发指令不会重置制动进度。 */
  public DriverProtection.Decision supervise(
      DriverProtection.Input input, DriverConfig config, long nowTick) {
    return supervise(input, config, nowTick, Double.POSITIVE_INFINITY);
  }

  /** 车辆自身更低的限速只用于收紧计分参照，不改变原有的防护判定。 */
  public DriverProtection.Decision supervise(
      DriverProtection.Input input, DriverConfig config, long nowTick, double vehicleCapBps) {
    prepareSignalPreview(
        input.stopped() ? 0 : input.speedBps(),
        input.serviceDecelBps2(),
        input.reactionSeconds(),
        config);
    boolean scoredLatch =
        lastDecision != null
            && lastDecision.scoredIntervention() == DriverProtection.Intervention.SERVICE;
    DriverProtection.Decision decision =
        protection.evaluateTick(input, config, nowTick, scoredLatch);
    var shared = section();
    if (trackingFollowing()) {
      // 停在跟驰界限上时调度可能不再下发普通指令。停车期间保留速度差，重新移动时必须有新鲜的固定许可。
      if (input.directive() != null
          && input.ticksSinceDirective() <= config.directiveStaleTicks()) {
        double fixed = Math.min(vehicleCapBps, decision.permittedBps());
        followingDelay.observe(fixed, SpeedEnvelope.empty(), 0, nowTick + 1);
      } else if (!input.stopped()) {
        followingDelay.clear();
      }
    }
    if (shared.isPresent()) {
      decision = DriverProtection.restrict(decision, input, config, shared.get());
    }
    recordDecision(decision);
    return decision;
  }

  /** 保存实际制动供控车和显示使用。只按计分等级的上升计次，避免共享强停掩盖随后发生的固定侧越界。 */
  public void recordDecision(DriverProtection.Decision decision) {
    DriverProtection.Intervention previous =
        lastDecision == null
            ? DriverProtection.Intervention.NONE
            : lastDecision.scoredIntervention();
    DriverProtection.Intervention current = decision.scoredIntervention();
    if (current != previous && current.ordinal() > previous.ordinal()) {
      switch (current) {
        case SERVICE -> serviceInterventions++;
        case EMERGENCY -> emergencyInterventions++;
        case CLAMP -> forcedStops++;
        default -> {}
      }
    }
    var action = decision.intervention();
    if (action.ordinal() >= DriverProtection.Intervention.EMERGENCY.ordinal()
        && (lastDecision == null || action != lastDecision.intervention())
        && action.ordinal() >= displayedIntervention().ordinal()) {
      brakeNotice = action;
      brakeNoticeUntil = Long.MAX_VALUE;
    }
    lastDecision = decision;
  }

  /** 动作栏独立保留短促的强停和紧急制动。首帧真正呈现后才开始计时，绝不延长物理制动、回差或计分。 */
  public DriverProtection.Intervention displayedIntervention() {
    var live =
        lastDecision == null ? DriverProtection.Intervention.NONE : lastDecision.intervention();
    return brakeNotice.ordinal() > live.ordinal() && clock.getAsLong() < brakeNoticeUntil
        ? brakeNotice
        : live;
  }

  /** 仅在驾驶动作栏确实显示了防护提示时调用。持续介入由实时判定接续。 */
  public void brakeNoticeShown() {
    if (brakeNoticeUntil == Long.MAX_VALUE) {
      brakeNoticeUntil = clock.getAsLong() + BRAKE_NOTICE_TICKS;
    }
  }

  public DriverProtection.Decision lastDecision() {
    return lastDecision;
  }

  /** 上一次评估是否处于常用制动介入。 */
  public boolean serviceLatched() {
    return lastDecision != null
        && lastDecision.intervention() == DriverProtection.Intervention.SERVICE;
  }

  /** 记录调度要求的普通强停。共享区的保护停车不计入驾驶成绩。 */
  public void countForcedStop() {
    forcedStops++;
  }

  /**
   * 前方停车点：列车中心还能走多远（格）。
   *
   * @param node 车站或停车点节点
   * @param remainingBlocks 列车中心到停车点的距离；越过为负
   * @param precise 由站台按实际位置量出（进站后）；否则是按调度采样推算的估计
   * @param station 车站；否则是区间停车点（调度在车头到点时就地停车）
   * @param reference 用列车的哪个部位对准停车点：车站牌子是列车中心，停车位置标与区间停车点是车头
   */
  public record StationTarget(
      NodeId node,
      double remainingBlocks,
      boolean precise,
      boolean station,
      StopAlignment.Reference reference) {}

  /** 估计值超过这么久没有更新就不再使用。 */
  private static final long APPROACH_SAMPLE_MAX_AGE_TICKS = 100L;

  /** 记一站停站成绩；人工驾驶、车上有车掌在岗时另记一站同车（越站不算）。 */
  private void recordStop(DriverStationStop stop) {
    score.addStop(StopScore.of(stop));
    if (guardAboard && controlsPhysically() && !stop.skipped()) {
      score.addCrewStop();
    }
  }

  /** 站台交来一次停站。 */
  public void beginStationStop(DriverStationStop stop) {
    followingDelay.clear();
    this.stationStop = Objects.requireNonNull(stop, "stop");
    stop.setWindow(stopWindow);
  }

  /** 进行中的停站；结束后清掉，并记住这一站，避免调度采样还没刷新时又把它当成前方停车点。 */
  public Optional<DriverStationStop> stationStop() {
    if (stationStop != null && !stationStop.active()) {
      completedStopNode = stationStop.node();
      if (completedStopNode.equals(approachNode)) {
        // 停过的这一站不再是前方停车点（调度采样要过一会儿才刷新）。
        approachNode = null;
        approachRemainingAtSample = Double.NaN;
      }
      lastStop = stationStop;
      lastStopEndedOdometer = odometer.getAsDouble();
      if (stationStop != settledStop) {
        recordStop(stationStop);
      }
      if (stationStop.skipped()) {
        skippedStation = stationStop.stationName();
        tripSkippedStops++;
      }
      stationStop = null;
    }
    return Optional.ofNullable(stationStop);
  }

  /**
   * 用调度层的诊断采样更新前方停车点的估计。
   *
   * @param node 前方停车节点；没有时为 {@code null}
   * @param kind 停车点类型；只认车站与区间停车点（{@code station}、{@code stop_waypoint}）
   * @param headDistanceBlocks 车头到停车节点的距离
   * @param sampledAt 采样时刻；与上次相同时不更新
   * @param halfLengthBlocks 车头到列车中心的距离
   */
  public void updateApproach(
      NodeId node,
      String kind,
      OptionalDouble headDistanceBlocks,
      Instant sampledAt,
      double halfLengthBlocks) {
    // 车站按列车中心对标；区间停车点由调度在车头到点时就地停车，按车头算。
    boolean station = "station".equals(kind);
    updateApproach(
        node,
        kind,
        headDistanceBlocks,
        sampledAt,
        station ? Math.max(0.0, halfLengthBlocks) : 0.0,
        station ? StopAlignment.Reference.CENTER : StopAlignment.Reference.HEAD);
  }

  /** 这份诊断采样还没处理过：同一份采样每 tick 都会送来，调用方可以先用它省掉停车点查询。 */
  public boolean isNewApproachSample(Instant sampledAt) {
    return sampledAt != null && !sampledAt.equals(approachSampledAt);
  }

  /**
   * 用调度层的诊断采样更新前方停车点的估计，停车点相对停车节点另有偏移时用这个（例如停车位置标）。
   *
   * @param targetOffsetBlocks 停车点比车头到停车节点的距离多出多少（列车中心对标时为半个车长，车头对标时为标志在车站牌子前方的距离）
   * @param reference 用列车的哪个部位对准停车点
   */
  public void updateApproach(
      NodeId node,
      String kind,
      OptionalDouble headDistanceBlocks,
      Instant sampledAt,
      double targetOffsetBlocks,
      StopAlignment.Reference reference) {
    if (sampledAt == null || sampledAt.equals(approachSampledAt)) {
      return;
    }
    approachSampledAt = sampledAt;
    boolean stopKind = "station".equals(kind) || "stop_waypoint".equals(kind);
    if (node != null && !node.equals(completedStopNode)) {
      completedStopNode = null;
    }
    // 先结算已结束的停站，让刚停过的这一站进入 completedStopNode。
    stationStop();
    if (node == null
        || !stopKind
        || headDistanceBlocks == null
        || headDistanceBlocks.isEmpty()
        || node.equals(completedStopNode)) {
      approachNode = null;
      approachRemainingAtSample = Double.NaN;
      return;
    }
    approachNode = node;
    approachStation = "station".equals(kind);
    approachReference = reference == null ? StopAlignment.Reference.CENTER : reference;
    approachRemainingAtSample = headDistanceBlocks.getAsDouble() + targetOffsetBlocks;
    odometerAtApproachSample = odometer.getAsDouble();
    approachSampleTick = clock.getAsLong();
  }

  /** 前方停车点；进站后按站台量出的偏移，进站前按调度采样推算，都没有时为空。 */
  public Optional<StationTarget> stationTarget() {
    DriverStationStop stop = stationStop().orElse(null);
    if (stop == null) {
      return approachEstimate();
    }
    if (stop.phase() != DriverStationStop.Phase.APPROACH) {
      return Optional.empty();
    }
    if (Double.isFinite(stop.offsetBlocks())) {
      return Optional.of(
          new StationTarget(stop.node(), -stop.offsetBlocks(), true, true, stop.reference()));
    }
    // 站台还没量出偏移（刚交来停站，或量不出列车走向）：沿用进站前对这一站的估计。
    return approachEstimate().filter(target -> target.node().equals(stop.node()));
  }

  private Optional<StationTarget> approachEstimate() {
    if (approachNode == null
        || !Double.isFinite(approachRemainingAtSample)
        || clock.getAsLong() - approachSampleTick > APPROACH_SAMPLE_MAX_AGE_TICKS) {
      return Optional.empty();
    }
    double travelled = Math.max(0.0, odometer.getAsDouble() - odometerAtApproachSample);
    return Optional.of(
        new StationTarget(
            approachNode,
            approachRemainingAtSample - travelled,
            false,
            approachStation,
            approachReference));
  }

  /** 信号确认。 */
  public SignalAcknowledge signalAcknowledge() {
    return signalAcknowledge;
  }

  /** 本次驾驶的成绩明细（各站停站随停站结束记入）。 */
  public TaskScore score() {
    return score;
  }

  /** 警惕装置紧急制动一次。 */
  public void countVigilanceTrip() {
    vigilanceTrips++;
  }

  /** 一趟结束：还没判定不在的挂起部分照计，已判定不在的作废。 */
  private void settlePending() {
    if (away()) {
      clearPending();
    } else {
      creditPending();
    }
  }

  /** 把介入与确认的计数写进成绩明细。 */
  public TaskScore finalizeScore() {
    settlePending();
    stationStop();
    if (stationStop != null && stationStop.phase() != DriverStationStop.Phase.APPROACH) {
      // 停在站内就结束驾驶（到终点站、到交班站、停站中放弃）：这一站已停妥，交还后才由站台收尾，这里先记下。
      lastStop = stationStop;
      if (stationStop != settledStop) {
        recordStop(stationStop);
      }
      stationStop = null;
    }
    score.setCounts(
        serviceInterventions,
        emergencyInterventions,
        forcedStops,
        signalAcknowledge.acknowledgements(),
        signalAcknowledge.misses(),
        signalAcknowledge.averageReactionSeconds(),
        vigilanceTrips,
        lateDepartures);
    return score;
  }

  /**
   * 终点站结算这一趟、接着开下一趟：把正在停的这一站记进本趟成绩（停站本身照常进行，不结束），写上计数后交出本趟成绩，再把成绩、计数与已报的停站数清零给下一趟。
   *
   * @return 本趟的成绩明细
   */
  public TaskScore settleTrip() {
    settlePending();
    if (mode == DrivingMode.ATO) {
      // ATO 停站在放行发车时才计，终点站的发车属于下一趟：这一站记进刚结算的这一趟，下一趟从这里发车时不再计。
      if (!away()) {
        score.addAtoStop();
      }
      settledAtoStopOdometer = odometer.getAsDouble();
    }
    stationStop();
    if (stationStop != null
        && stationStop != settledStop
        && stationStop.phase() != DriverStationStop.Phase.APPROACH) {
      recordStop(stationStop);
      settledStop = stationStop;
    }
    // 不走 finalizeScore：那会把正在停的这一站从链路上摘掉，终点站的停站显示与换端还要用它。
    score.setCounts(
        serviceInterventions,
        emergencyInterventions,
        forcedStops,
        signalAcknowledge.acknowledgements(),
        signalAcknowledge.misses(),
        signalAcknowledge.averageReactionSeconds(),
        vigilanceTrips,
        lateDepartures);
    TaskScore settled = score;
    score = new TaskScore();
    followingDelay.clear();
    tripSkippedStops = 0;
    serviceInterventions = 0;
    emergencyInterventions = 0;
    forcedStops = 0;
    vigilanceTrips = 0;
    lateDepartures = 0;
    signalAcknowledge.resetCounts();
    announcedStops = 0;
    return settled;
  }

  /**
   * 到此刻为止的成绩估算：已停过的站（含正在停的这一站）、到此刻的介入与确认计数、此刻的晚点，按开到终点给评级。与结束时同一套规则。
   *
   * @param delayNowSeconds 此刻的晚点（秒）；查不到时为空
   */
  public ScoreRules.Result liveResult(OptionalLong delayNowSeconds) {
    TaskScore live = new TaskScore();
    for (StopScore stop : score.stops()) {
      live.addStop(stop);
    }
    if (stationStop != null
        && stationStop != settledStop
        && stationStop.active()
        && stationStop.phase() != DriverStationStop.Phase.APPROACH) {
      live.addStop(StopScore.of(stationStop));
    }
    live.setCounts(
        serviceInterventions,
        emergencyInterventions,
        forcedStops,
        signalAcknowledge.acknowledgements(),
        signalAcknowledge.misses(),
        signalAcknowledge.averageReactionSeconds(),
        vigilanceTrips,
        lateDepartures);
    score.copyDelayTo(live, delayNowSeconds);
    return ScoreRules.evaluate(live, true);
  }

  /** 最近一次已结束的停站；还没停过时为空。 */
  public Optional<DriverStationStop> lastStop() {
    stationStop();
    return Optional.ofNullable(lastStop);
  }

  /**
   * 本车是否因跟驰界限或监督锁闭无法起步。人工驾驶还要看最近一拍的实际牵引上限，停车余量内即使剩余距离为正也不能走。 解除共享、前车限制撤销或切到 ATO 后，不再沿用人工驾驶的停车余量。
   */
  public boolean heldBySection() {
    var current = section();
    if (current.isEmpty()) {
      return false;
    }
    var indication = current.orElseThrow();
    return indication.prohibitsMovement()
        || (controlsPhysically()
            && indication.limit().isPresent()
            && lastDecision != null
            && lastDecision.sectionCapBps() <= 0);
  }

  /** 走过这么远算有进展。 */
  private static final double PROGRESS_BLOCKS = 2.0;

  /** 本拍的停留原因。表定停站与指令缺失只能暂停救援，不能用作司机晚点抵扣的凭据。 */
  public enum Wait {
    NONE,
    ROUTINE,
    DISPATCH,
    SECTION;

    /** 共享与调度同时扣车也只计一次。 */
    public boolean excused() {
      return this == SECTION || this == DISPATCH;
    }
  }

  /**
   * 每拍只读一次跟驰约束。实际走过两格就清零，跟驰等待既不算驾驶员卡住，也不占用调度扣车交还时限。
   *
   * @param dispatch 表定停站、调度扣车或无扣车
   * @return 供本拍评分和任务时限共同使用的停留原因
   */
  public Wait tickStuck(Wait dispatch) {
    Wait reason = heldBySection() ? Wait.SECTION : dispatch;
    double travelled = odometer.getAsDouble();
    if (travelled - stuckOdometerAnchor >= PROGRESS_BLOCKS) {
      stuckOdometerAnchor = travelled;
      stuckTicks = 0L;
      heldTicks = 0L;
      ladderStage = DriverRescueLadder.Stage.NONE;
    } else if (reason == Wait.NONE) {
      stuckTicks++;
    } else if (reason != Wait.SECTION) {
      heldTicks++;
    }
    return reason;
  }

  /** 复用驾驶台已有的本站表定发车时刻。早到等点、尚在移动、可自行起步时都没有可抵扣的等待。 区间预报的下一站到达时刻不能用于判定本站是否已经到点。 */
  public void trackDelayWait(Wait wait, boolean stopped, Instant now) {
    boolean early = schedule != null && schedule.departure() && now.isBefore(schedule.planned());
    score.trackWait(stopped && wait.excused() && !early, now);
  }

  /** 共享中只允许提醒，转 ATO 或交还都会改变准入时的控制身份。解除共享后按原阶梯处理。 */
  public DriverRescueLadder.Stage rescueStage(DriverRecovery recovery) {
    var stage = DriverRescueLadder.stage(stuckSeconds(), recovery);
    return inSection() && stage.ordinal() > DriverRescueLadder.Stage.WARN.ordinal()
        ? DriverRescueLadder.Stage.WARN
        : stage;
  }

  /** 没有前进、一直被扣住的累计秒数（交还给自动运行后由健康层的恢复手段接手）。 */
  public long heldSeconds() {
    return heldTicks / 20L;
  }

  /** 累计卡住的秒数。 */
  public long stuckSeconds() {
    return stuckTicks / 20L;
  }

  /** 时间阶梯已经走到的档位（每档的动作只做一次）。 */
  public DriverRescueLadder.Stage ladderStage() {
    return ladderStage;
  }

  public void setLadderStage(DriverRescueLadder.Stage stage) {
    this.ladderStage = Objects.requireNonNull(stage, "stage");
  }

  /** 由驾驶会话每 tick 调用，按驾驶模式记里程。返回同一拍的里程增量（格），供跟驰计分复用。 */
  public double trackDistance(boolean ato) {
    double now = odometer.getAsDouble();
    double delta = 0;
    if (!Double.isNaN(distanceOdometer)) {
      delta = Math.max(0.0, now - distanceOdometer);
      // 判定不在时不计；第一次超时以后先挂起。
      if (!away() && confirmTimeouts > 0) {
        if (ato) {
          pendingAtoBlocks += delta;
        } else {
          pendingManualBlocks += delta;
          if (guardAboard) {
            pendingCrewBlocks += delta;
          }
        }
      } else if (!away()) {
        score.addDistance(delta, ato);
        if (!ato && guardAboard) {
          score.addCrewDistance(delta);
        }
      }
    }
    distanceOdometer = now;
    return delta;
  }

  /** 仍受前车约束或还在恢复加速时才需要普通控车曲线。离区后不再查询共享监督。 */
  public boolean trackingFollowing() {
    return followingDelay.recovering()
        || (section.isPresent() && section.orElseThrow().limit().isPresent());
  }

  /** 与救援计时共用本拍已核实的扣停原因。只有跟驰停车才保留停前速度，例行停站或其他扣车会结束恢复。 */
  public void trackFollowing(
      double blocks, double manualAccelBps2, long nowTick, Wait wait, boolean stopped) {
    if (!score.hasDelaySample() || away() || wait == Wait.ROUTINE || wait == Wait.DISPATCH) {
      followingDelay.clear();
      return;
    }
    if (wait == Wait.SECTION) {
      if (stopped) {
        followingDelay.hold();
      }
      return;
    }
    if (stopped) {
      followingDelay.idle();
      return;
    }
    boolean manual = controlsPhysically();
    double cap = Double.POSITIVE_INFINITY;
    if (section.isPresent() && section.orElseThrow().limit().isPresent()) {
      if (manual && lastDecision == null) {
        return;
      }
      cap =
          manual
              ? lastDecision.permittedBps()
              : section.orElseThrow().limit().orElseThrow().capBps();
    }
    double accel = manual ? manualAccelBps2 : atoAccelBps2;
    score.addFollowingLoss(
        followingDelay.lossSeconds(blocks, distanceOdometer, cap, accel, nowTick));
    if (!trackingFollowing()) {
      followingDelay.clear();
    }
  }

  /** 站台多久没再问，就不再提示“站台正在等确认”（出站门控关上时站台不问）。 */
  private static final long DEPARTURE_QUERY_GAP_TICKS = 60L;

  /** 出站放行着时站台每隔这么久问一次；两次询问相隔更久，说明中间门控关过。 */
  private static final long DEPARTURE_POLL_TICKS = 20L;

  /** 站台开始一次停站：上一站没放行就结束的确认状态作废（终点原地折返、停站被别的流程接手）。 */
  public void stationStopStarted() {
    followingDelay.clear();
    clearDepartureHold();
  }

  /**
   * ATO 下站台问是否还要扣着等驾驶员确认发车：站台只在出站门控放行时才问。驾驶员确认过就放行；放行着的时间累计满时限也放行，记一次迟确认。
   *
   * <p>前方不放行（闭塞、按表扣车）的时间不计入时限：两次询问之间相隔超过一个询问周期，说明中间门控关过，那一段不算。已给的确认在列车动之前一直有效，门控关上再放行时一问就走。
   *
   * @param timeoutTicks 出站放行着最多等多久
   */
  public boolean holdDeparture(long timeoutTicks) {
    if (mode != DrivingMode.ATO) {
      return false;
    }
    long now = clock.getAsLong();
    if (departureHoldSince < 0L) {
      departureHoldSince = now;
      departureOpenTicks = 0L;
    } else if (now - departureHoldQueriedAt <= DEPARTURE_POLL_TICKS) {
      departureOpenTicks += Math.max(0L, now - departureHoldQueriedAt);
    }
    departureHoldQueriedAt = now;
    // 停站结束前或门控关着时已确认（之后列车没动过）：站台一问就放行，驾驶员的反应时间不算进停站。
    if (stillAt(preConfirmOdometer)) {
      departureConfirmed = true;
    }
    preConfirmOdometer = Double.NaN;
    if (departureConfirmed) {
      releaseDeparture();
      markPresent();
      if (!takeSettledTerminal()) {
        score.addAtoStop();
      }
      return false;
    }
    if (departureOpenTicks >= timeoutTicks) {
      releaseDeparture();
      lateDepartures++;
      boolean settledTerminal = takeSettledTerminal();
      confirmTimeouts++;
      if (away()) {
        if (confirmTimeouts == awayAfterTimeouts) {
          // 刚判定不在：第一次超时以来挂起的里程与停站作废。
          clearPending();
          awayNotice = Boolean.TRUE;
        }
      } else if (!settledTerminal) {
        pendingAtoStops++;
      }
      return false;
    }
    return true;
  }

  /**
   * ATO 下连续多少站超时未确认发车就判定驾驶员不在：之后（含第一次超时以来）的里程与停站不计奖励，直到再确认一次发车。
   *
   * @param timeouts 站数；0 表示不判定
   */
  public void setAwayAfterTimeouts(int timeouts) {
    this.awayAfterTimeouts = Math.max(0, timeouts);
  }

  /** 已判定驾驶员不在：ATO 下连续超时未确认发车达到设定站数。 */
  public boolean away() {
    return awayAfterTimeouts > 0 && confirmTimeouts >= awayAfterTimeouts;
  }

  /** 刚判定不在（true）或刚恢复（false）时取一次，取走后清空；没有变化时为空。 */
  public Optional<Boolean> takeAwayNotice() {
    Optional<Boolean> notice = Optional.ofNullable(awayNotice);
    awayNotice = null;
    return notice;
  }

  /** 这一站是刚结算那一趟的终点站（已记进那一趟）：从这里发车不再记一站。取一次即清掉。 */
  private boolean takeSettledTerminal() {
    boolean settled = stillAt(settledAtoStopOdometer);
    settledAtoStopOdometer = Double.NaN;
    return settled;
  }

  /** 驾驶员在：确认了发车或转人工驾驶。挂起的里程与停站照计；之前判定过不在的，提示恢复。 */
  private void markPresent() {
    if (away()) {
      awayNotice = Boolean.FALSE;
    }
    confirmTimeouts = 0;
    creditPending();
  }

  private void creditPending() {
    score.addDistance(pendingManualBlocks, false);
    score.addDistance(pendingAtoBlocks, true);
    score.addCrewDistance(pendingCrewBlocks);
    for (int i = 0; i < pendingAtoStops; i++) {
      score.addAtoStop();
    }
    clearPending();
  }

  private void clearPending() {
    pendingManualBlocks = 0.0;
    pendingAtoBlocks = 0.0;
    pendingCrewBlocks = 0.0;
    pendingAtoStops = 0;
  }

  private void releaseDeparture() {
    clearDepartureHold();
    departureArmOdometer = Double.NaN;
    departureReleasedOdometer = odometer.getAsDouble();
    departureReleasedTick = clock.getAsLong();
  }

  private void clearDepartureHold() {
    departureHoldSince = -1L;
    departureHoldQueriedAt = -1L;
    departureOpenTicks = 0L;
    departureConfirmed = false;
  }

  /** 站台正在等驾驶员确认发车。 */
  public boolean departurePending() {
    return departureHoldSince >= 0L
        && clock.getAsLong() - departureHoldQueriedAt <= DEPARTURE_QUERY_GAP_TICKS;
  }

  /** 列车停着没动：离提前确认的位置不到这么多格。 */
  private static final double STILL_BLOCKS = 1.0;

  private boolean stillAt(double mark) {
    return !Double.isNaN(mark) && Math.abs(odometer.getAsDouble() - mark) < STILL_BLOCKS;
  }

  /** ATO 下停站将尽（剩余停站不超过提前确认的秒数）：从此刻到列车起步，驾驶员都可以提前确认发车。由驾驶会话每 tick 判断后调用。 */
  public void openDepartureArm() {
    boolean justReleased =
        stillAt(departureReleasedOdometer)
            && clock.getAsLong() - departureReleasedTick < RELEASE_REARM_GUARD_TICKS;
    if (mode == DrivingMode.ATO && !stillAt(departureArmOdometer) && !justReleased) {
      departureArmOdometer = odometer.getAsDouble();
    }
  }

  /** 驾驶员已确认发车，等站台放行（提前确认的或停站结束后确认的；出站门控关着时同样记着）。 */
  public boolean departureConfirmed() {
    return mode == DrivingMode.ATO
        && (stillAt(preConfirmOdometer) || (departureHoldSince >= 0L && departureConfirmed));
  }

  /** 要提示驾驶员确认发车：停站将尽或站台正在等，且还没确认。 */
  public boolean departurePrompt() {
    if (mode != DrivingMode.ATO || departureConfirmed()) {
      return false;
    }
    return departurePending() || stillAt(departureArmOdometer);
  }

  /**
   * 驾驶员确认发车：站台正在等时立即放行；停站将尽时先记下，停站一结束就放行。
   *
   * @return 这次确认被接受（已确认过的不再算）
   */
  public boolean confirmDeparture() {
    if (!departurePrompt()) {
      return false;
    }
    if (departurePending()) {
      departureConfirmed = true;
    } else {
      preConfirmOdometer = odometer.getAsDouble();
    }
    return true;
  }

  /** ATO 下超时未确认发车的次数。 */
  public int lateDepartures() {
    return lateDepartures;
  }

  /** 本站应开的门（驾驶会话按驾驶员朝向算好后写入，供显示）。 */
  public DriverDoorSide requiredDoorSide() {
    return requiredDoorSide;
  }

  public void setRequiredDoorSide(DriverDoorSide side) {
    this.requiredDoorSide = side == null ? DriverDoorSide.NONE : side;
  }

  /** 前方的停车站是本交路的终点站（或列车已停在终点站）：防护不许冲过可开门范围。 */
  public boolean terminalAhead() {
    return terminalAhead;
  }

  public void setTerminalAhead(boolean terminalAhead) {
    this.terminalAhead = terminalAhead;
  }

  /** 前方停车点的站名（显示用）；没有时为空串。 */
  public String targetLabel() {
    return targetLabel;
  }

  /** 刚越站的站名（取走后清空）：驾驶侧据此提示一次。 */
  public Optional<String> takeSkippedStation() {
    Optional<String> station = Optional.ofNullable(skippedStation);
    skippedStation = null;
    return station;
  }

  /** 按交路进度的下一个停靠站（与乘客 HUD 一致）；不明时为空串。 */
  public String nextStopLabel() {
    return nextStopLabel;
  }

  public void setNextStopLabel(String label) {
    this.nextStopLabel = label == null ? "" : label;
  }

  /** 信号楼令这趟车越过的站（站名），侧边栏的调度命令一行；没有越站令或已过站时为空。 */
  public Optional<String> skipOrder() {
    return skipOrder.isEmpty() ? Optional.empty() : Optional.of(skipOrder);
  }

  public void setSkipOrder(String station) {
    this.skipOrder = station == null ? "" : station;
  }

  public void setTargetLabel(String label) {
    this.targetLabel = label == null ? "" : label;
  }

  /** 已对外报过成绩的停站数。 */
  public int announcedStops() {
    return announcedStops;
  }

  public void setAnnouncedStops(int count) {
    this.announcedStops = count;
  }

  /** 列车停在终点站待命：派车放行那一拍要按发车方向调头。到了终点站，下一趟的越站从零计。 */
  public void setTurnbackPending(boolean pending) {
    this.turnbackPending = pending;
    if (pending) {
      tripSkippedStops = 0;
    }
  }

  /** 本趟越站次数：终点站结算、到终点站等开出下一趟时清零（不结算的接管，例如没有时刻表车次的，也按趟计）。 */
  public int tripSkippedStops() {
    return tripSkippedStops;
  }

  /** 列车登记为终点站待命（驾驶会话每拍按待命登记更新）。 */
  public void setAtLayover(boolean layover) {
    this.atLayover = layover;
  }

  public boolean atLayover() {
    return atLayover;
  }

  /** 列车停在终点站待命、派车还没放行（放行那一拍取走调头标记）。 */
  public boolean turnbackPending() {
    return turnbackPending;
  }

  /** 取走调头标记：有标记时返回 true 并清除。 */
  public boolean takeTurnback() {
    boolean pending = turnbackPending;
    turnbackPending = false;
    return pending;
  }

  /** 列车此刻的车名：调度改名（终点站复用接下一班）后与接管时的车名不同。 */
  public String currentTrainName() {
    TrainProperties current = properties;
    String name = current == null ? null : current.getTrainName();
    return name == null || name.isBlank() ? trainName : name;
  }

  /** 车门已关、关门动画还在放。 */
  public boolean doorsClosing() {
    return doorsClosing;
  }

  public void setDoorsClosing(boolean closing) {
    this.doorsClosing = closing;
  }

  /** 表定时刻（区间里是下一站到站，停站时是本站发车）；不按表运行时为空。 */
  public Optional<DriverSchedule> schedule() {
    return Optional.ofNullable(schedule);
  }

  public void setSchedule(DriverSchedule schedule) {
    this.schedule = schedule;
  }

  /** 到下一个停车站之前的通过站与表定通过时刻；没有通过站或不按表运行时为空。 */
  public Optional<DriverPass> nextPass() {
    return Optional.ofNullable(nextPass);
  }

  public void setNextPass(DriverPass pass) {
    this.nextPass = pass;
  }

  /** 认定这次停站是本交路的终点站停站（停站期间认定一次即可，之后不随显示层的判定闪动）。 */
  public void markTerminalStop(DriverStationStop stop) {
    this.terminalStop = stop;
  }

  /**
   * 列车停在终点站、车门已开（不开门的站台停稳即算）：从这时起驾驶员就可以去换端。
   *
   * @return 不在终点站停站，或还在进站、等开门时为 {@code false}
   */
  public boolean atTerminalStop() {
    return terminalStopNow().map(stop -> stop.phase().doorsOpened()).orElse(false);
  }

  /** 此刻的终点站停站；不在终点站停站时为空。 */
  public Optional<DriverStationStop> terminalStopNow() {
    return stationStop().filter(stop -> stop == terminalStop);
  }

  /** 列车本趟终到后接续担当的下一趟；不在终点站附近或查不到时为空。 */
  public Optional<DriverNextTrip> nextTrip() {
    return Optional.ofNullable(nextTrip);
  }

  public void setNextTrip(DriverNextTrip trip) {
    this.nextTrip = trip;
  }

  /** 下一趟已经用别的方式告诉过驾驶员（例如接管时）：之后查到同一趟不再另说。 */
  public void markNextTripAnnounced(UUID tripId) {
    this.announcedNextTrip = tripId;
  }

  /**
   * 取走还没告诉过驾驶员的下一趟：同一趟只告诉一次。
   *
   * @return 已告诉过或没有下一趟时为空
   */
  public Optional<DriverNextTrip> takeNextTripAnnouncement() {
    if (nextTrip == null || nextTrip.tripId().equals(announcedNextTrip)) {
      return Optional.empty();
    }
    announcedNextTrip = nextTrip.tripId();
    return Optional.of(nextTrip);
  }

  /**
   * 记下后车被这列车直接挡住的时长，返回新到达的处置档位（每档只返回一次；不再挡住时清零）。
   *
   * @return 这一次新到达的档位；没有新档位时为 {@link DriverCongestion.Stage#NONE}
   */
  public DriverCongestion.Stage updateBlocking(long seconds, DriverRecovery recovery) {
    // 拥堵采样与驾驶监督并非同一时刻。共享中不沿用上次采样的挡车时长触发接管。
    blockingSeconds = inSection() ? 0L : Math.max(0L, seconds);
    DriverCongestion.Stage stage = DriverCongestion.stage(blockingSeconds, recovery);
    if (stage == DriverCongestion.Stage.NONE) {
      congestionStage = DriverCongestion.Stage.NONE;
      return DriverCongestion.Stage.NONE;
    }
    if (stage.ordinal() <= congestionStage.ordinal()) {
      return DriverCongestion.Stage.NONE;
    }
    congestionStage = stage;
    return stage;
  }

  /** 后车被这列车挡住、已经提醒过驾驶员时，被挡了多少秒；没有提醒时为 0。 */
  public long warnedBlockingSeconds() {
    return congestionStage == DriverCongestion.Stage.NONE ? 0L : blockingSeconds;
  }

  /** 已到达的处置档位要等列车停着才能执行（转 ATO）时，退回上一档，下一次评估再试。 */
  public void deferCongestionStage() {
    if (congestionStage == DriverCongestion.Stage.ATO) {
      congestionStage = DriverCongestion.Stage.WARN;
    }
  }

  public int serviceInterventions() {
    return serviceInterventions;
  }

  public int emergencyInterventions() {
    return emergencyInterventions;
  }

  public int forcedStops() {
    return forcedStops;
  }
}
