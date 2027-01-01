package org.fetarute.fetaruteTCAddon.dispatcher.runtime.control;

import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.function.DoubleSupplier;
import java.util.function.LongSupplier;
import org.fetarute.fetaruteTCAddon.dispatcher.eta.model.SpeedCurve;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;

/**
 * 人工驾驶的只读信号预告。驾驶侧按当前制动力给出需要看多远，调度侧在同一份前瞻上标出已获准的下一边或前方风险。
 * 预告既不签发许可也不改变限速。过节点时的简化放行没有新测距，仍从上次完整取样的位置扣除里程。
 */
public final class DriverSignalPreview {
  /** 距离从车头起算。只有能定位到常规窗口入口时才把它当作预计变灯点，其余风险只报距风险点的距离。 */
  public record Indication(
      SignalAspect aspect, double speedBps, double distanceBlocks, boolean riskOnly) {}

  private Optional<Indication> sample = Optional.empty();
  private List<SignalLookahead.EdgeSpeedConstraint> clearEdges = List.of();
  private long headProgress;
  private double riskDistance;
  private double stopBoundary = Double.NaN;
  private double obstacle = Double.NaN;
  private final DoubleSupplier odometer;
  private final LongSupplier clock;
  private double accelBps2;
  private double maxSpeedBps;
  private double serviceDecelBps2;
  private double responseSeconds;
  private double stopMarginBlocks;
  private double warningBlocks;
  private double scanBlocks;
  private double reactionBlocks;
  private double windowEntry = Double.NaN;
  private double sampledOdometer;
  private long sampledTick = Long.MIN_VALUE;
  private long validTicks;
  private double boundary = Double.NaN;

  public DriverSignalPreview(DoubleSupplier odometer, LongSupplier clock) {
    this.odometer = odometer;
    this.clock = clock;
  }

  /** 绑定本车折算后的牵引能力与司机停车余量。过慢速边后许可可以升高，预告不能拿当前限速当作车辆极速。 */
  public void configureDynamics(double accelBps2, double maxSpeedBps, double stopMarginBlocks) {
    this.stopMarginBlocks = stopMarginBlocks;
    this.accelBps2 = accelBps2;
    this.maxSpeedBps = maxSpeedBps;
  }

  /** 用运行曲线的一次时间步估计反应期末车速。按已经进入牵引段估算，司机即使现在惰行也可能随时加档。 供取样、准备提示及建议速度恢复使用，不修改许可或防护。 */
  public double reachableSpeedBps(double speed, double seconds) {
    if (!(seconds > 0 && speed > 0 && accelBps2 > 0 && maxSpeedBps > speed)) {
      return speed;
    }
    return SpeedCurve.nextSpeedBps(accelBps2, speed, 0, maxSpeedBps, seconds);
  }

  /** 使用当前可保证的 B4 制动力。额外向前扫描一秒的行程，让两次取样之间也能准时亮灯。 */
  public void update(
      double speed, double decel, double responseSeconds, double leadSeconds, long validTicks) {
    // 关闭提示只取消显示取样，不能丢掉调度申请下一段授权所需的实际制动能力。
    serviceDecelBps2 = decel;
    this.responseSeconds = responseSeconds;
    if (!(speed > 0 && decel > 0 && leadSeconds > 0)) {
      clearSample();
      return;
    }
    this.validTicks = validTicks;
    reactionBlocks = speed * leadSeconds;
    warningBlocks = brakingBlocks(speed, leadSeconds);
    scanBlocks = brakingBlocks(reachableSpeedBps(speed, leadSeconds + 1), leadSeconds + 1);
  }

  /** B4 达到全制动力前的行程及其后刹停距离，与司机防护的常用制动线互为正反算。 */
  private double brakingBlocks(double speed, double delaySeconds) {
    return speed * speed / (2 * serviceDecelBps2) + speed * (responseSeconds + delaySeconds);
  }

  /**
   * 从本拍车头量到下一轮调度被拒后仍能用 B4 停稳的位置。仅用车辆参数，不读取风险提示或司机预告秒数。
   *
   * <p>按运行曲线估算巡检间可达到的速度，并预留司机停车余量、整格测距误差和下一物理拍。 调度另计授权末端的净空。无有效制动参数时不增加距离，原有硬窗口仍生效。
   */
  public long requiredStopBlocks(double speedBps, double intervalSeconds) {
    if (!(speedBps > 0 && serviceDecelBps2 > 0)) {
      return 0;
    }
    double reach = reachableSpeedBps(speedBps, intervalSeconds);
    return (long)
        Math.ceil(brakingBlocks(reach, intervalSeconds) + stopMarginBlocks + 1 + reach / 20.0);
  }

  /** 不含线路安全余量的只读查询距离，0 表示无需预告。 */
  public long scanBlocks() {
    return (long) Math.ceil(scanBlocks);
  }

  /** 简化放行只更新许可。连续过短边时仍要按完整采样时间安排下一次查询。 */
  public boolean needsSample(long interval) {
    return scanBlocks > 0
        && (sampledTick == Long.MIN_VALUE || clock.getAsLong() - sampledTick >= interval);
  }

  /** 新的完整前瞻覆盖旧样本，前车已驶离时立即撤销。 */
  public void observe(OptionalLong distanceFromHead, long margin) {
    sampledOdometer = odometer.getAsDouble();
    sampledTick = clock.getAsLong();
    clearIndication();
    riskDistance = distanceFromHead.isPresent() ? distanceFromHead.getAsLong() : Double.NaN;
    boundary = riskDistance - margin;
  }

  /** 黄灯已生效时按前方实测风险预备停车。只给驾驶建议，不作为红灯或新增的信号确认。 先扣除调度停车余量，驾驶引导再扣司机停车余量，与沿既有授权停车的距离口径一致。 */
  public void observeStopRisk(OptionalLong distanceFromHead, long margin) {
    observeStopRisk(distanceFromHead, distanceFromHead, margin);
  }

  /** 黄灯时制动目标可能比实测占用更近。前者归零时不再报过期距离，后者仍在前方则保持停车提示直到重新取样。 */
  public void observeStopRisk(
      OptionalLong distanceFromHead, OptionalLong actualObstacle, long margin) {
    observe(distanceFromHead, Math.max(0L, margin));
    if (actualObstacle.isPresent()) {
      obstacle = actualObstacle.getAsLong();
      stopBoundary = boundary;
    }
    if (Double.isFinite(boundary) && obstacle > 0) {
      sample = Optional.of(new Indication(SignalAspect.STOP, 0, Math.max(0, boundary), true));
    }
  }

  /** 在同一次绿灯采样中追加实际前车或阻塞。普通限速、计划停站、截窗和变灯点均不是停车目标。 */
  public void includeObstacle(OptionalLong actualObstacle, long margin) {
    if (actualObstacle.isEmpty()
        || (Double.isFinite(obstacle) && obstacle <= actualObstacle.getAsLong())) {
      return;
    }
    obstacle = actualObstacle.getAsLong();
    stopBoundary = Math.max(0, obstacle - Math.max(0, margin));
  }

  /** 已有测距的停车可能性与下一信号独立。只消耗原样本里程与有效期，不能据此取得移动许可。 */
  public OptionalDouble possibleStopBlocks(DriverDirective directive) {
    if (!Double.isFinite(stopBoundary) || !fresh(directive) || directive.isStop()) {
      return OptionalDouble.empty();
    }
    boolean green = directive.aspect() == SignalAspect.PROCEED;
    if (sample.isEmpty() || green != (sample.get().aspect() == SignalAspect.CAUTION)) {
      return OptionalDouble.empty();
    }
    double passed = traveled();
    return passed < obstacle
        ? OptionalDouble.of(Math.max(0, stopBoundary - passed))
        : OptionalDouble.empty();
  }

  /** 简化许可变严时撤销旧预告，不把过牌当成一次完整巡检，也不推迟下一次测距。 */
  public void clearIndication() {
    obstacle = Double.NaN;
    stopBoundary = Double.NaN;
    windowEntry = Double.NaN;
    sample = Optional.empty();
    clearEdges = List.of();
    boundary = Double.NaN;
  }

  /** 按风险首次进入常规前瞻的节点预告。即使还要跨过多条短边，里程倒计时也指向同一处。 */
  public void approachingWindow(long distanceToEntry) {
    windowEntry = distanceToEntry;
  }

  /** 调度侧以这次取样是否有风险决定是否需要读取连通分量的注意限速。 */
  public boolean hasRisk() {
    return Double.isFinite(boundary);
  }

  /** 将本次测距配上实际线路的注意限速。未知变灯位置时不把前方占用入口当作限速生效点。 */
  public void caution(double speedBps) {
    if (hasRisk() && Double.isFinite(speedBps) && speedBps > 0) {
      boolean riskOnly = !Double.isFinite(windowEntry);
      sample =
          Optional.of(
              new Indication(
                  SignalAspect.CAUTION, speedBps, riskOnly ? riskDistance : windowEntry, riskOnly));
    }
  }

  /** 复用本次前瞻的不可变限速表。第零条边是取样时所在边，沿途过点不刷新样本时钟。 */
  public void proceed(SignalLookahead.LookaheadResult lookahead, int count, long headProgress) {
    if (!hasRisk()) {
      clearEdges = lookahead.edgeSpeedConstraints().subList(1, count);
      this.headProgress = headProgress;
    }
  }

  private boolean fresh(DriverDirective directive) {
    return directive != null
        && directive.displayAspect() == directive.aspect()
        && directive.allowLaunch()
        && sampledTick != Long.MIN_VALUE
        && clock.getAsLong() - sampledTick <= validTicks;
  }

  private double traveled() {
    return Math.max(0.0, odometer.getAsDouble() - sampledOdometer);
  }

  /** 只按里程外推一份尚未越过的预告，禁止把过期样本或已越过的边界显示成下一信号。 */
  public Optional<Indication> next(DriverDirective directive) {
    if (!fresh(directive)) {
      return Optional.empty();
    }
    if (sample.isEmpty()) {
      if (directive.aspect() == SignalAspect.PROCEED && !clearEdges.isEmpty()) {
        double progress = headProgress + traveled();
        for (var edge : clearEdges) {
          if (edge.distanceBlocks() > progress) {
            return Optional.of(
                new Indication(
                    SignalAspect.PROCEED,
                    edge.speedLimitBps(),
                    edge.distanceBlocks() - progress,
                    false));
          }
        }
      }
      return Optional.empty();
    }
    Indication indication = sample.get();
    boolean caution =
        directive.aspect() == SignalAspect.CAUTION
            || directive.aspect() == SignalAspect.PROCEED_WITH_CAUTION;
    if (indication.aspect() == SignalAspect.STOP
        ? !caution
        : directive.aspect() != SignalAspect.PROCEED) {
      return Optional.empty();
    }
    double remaining = indication.distanceBlocks() - traveled();
    if (!(remaining > 0)) {
      return Optional.empty();
    }
    return Optional.of(
        new Indication(
            indication.aspect(), indication.speedBps(), remaining, indication.riskOnly()));
  }

  /**
   * 刚越过预计变灯点时，前车可能已向前移动，简化放行没有新测距。若同一份有效样本的风险仍在前方， 只保留控速提醒，不沿用旧距离，也不把它当作下一信号。HUD
   * 可能先于同拍巡检执行，取样到期与旧样本失效 分开判定。新样本、变严、停稳或过期均立即撤销。
   */
  public OptionalDouble pendingCautionBps(DriverDirective directive) {
    if (sample.isEmpty()
        || !fresh(directive)
        || directive.aspect() != SignalAspect.PROCEED
        || !(windowEntry > 0)) {
      return OptionalDouble.empty();
    }
    double passed = traveled();
    return passed >= windowEntry && passed < riskDistance
        ? OptionalDouble.of(sample.get().speedBps())
        : OptionalDouble.empty();
  }

  /** 提示音按反应距离触发，提前显示下一信号本身不触发确认或制动。 */
  public boolean active(DriverDirective directive) {
    if (!fresh(directive) || directive.aspect() != SignalAspect.PROCEED || !hasRisk()) {
      return false;
    }
    double traveled = traveled();
    return boundary - traveled <= warningBlocks || windowEntry - traveled <= reactionBlocks;
  }

  /** 停稳、换端或切换驾驶模式后不沿用原方向的距离。 */
  public void reset() {
    serviceDecelBps2 = 0;
    clearSample();
  }

  private void clearSample() {
    clearIndication();
    warningBlocks = 0;
    scanBlocks = 0;
    sampledTick = Long.MIN_VALUE;
  }
}
