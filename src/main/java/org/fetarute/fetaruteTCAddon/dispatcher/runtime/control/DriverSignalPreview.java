package org.fetarute.fetaruteTCAddon.dispatcher.runtime.control;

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
  private double riskDistance;
  private double stopBoundary = Double.NaN;
  private double obstacle = Double.NaN;
  private final DoubleSupplier odometer;
  private final LongSupplier clock;
  private double accelBps2;
  private double maxSpeedBps;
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

  /** 绑定本车折算后的牵引能力。过慢速边后许可可以升高，预告不能拿当前限速当作车辆极速。 */
  public void configureTraction(double accelBps2, double maxSpeedBps) {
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
    if (!(speed > 0 && decel > 0 && leadSeconds > 0)) {
      reset();
      return;
    }
    this.validTicks = validTicks;
    reactionBlocks = speed * leadSeconds;
    warningBlocks = speed * speed / (2 * decel) + speed * (responseSeconds + leadSeconds);
    // 仍由一次有边数上限的前瞻完成。把下一次巡检前可能提起的速度也计入扫描距离。
    double reach = reachableSpeedBps(speed, leadSeconds + 1);
    scanBlocks = reach * reach / (2 * decel) + reach * (responseSeconds + leadSeconds + 1);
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

  /** 只有下一边已在本次硬授权内、沿途无风险时，才能报告继续通行。 */
  public void proceed(double speedBps, long distance) {
    if (!hasRisk() && distance > 0 && Double.isFinite(speedBps) && speedBps > 0) {
      sample = Optional.of(new Indication(SignalAspect.PROCEED, speedBps, distance, false));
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
    if (sample.isEmpty() || !fresh(directive)) {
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
    clearIndication();
    warningBlocks = 0;
    scanBlocks = 0;
    sampledTick = Long.MIN_VALUE;
  }
}
