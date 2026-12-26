package org.fetarute.fetaruteTCAddon.dispatcher.runtime.control;

import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.DoubleSupplier;
import java.util.function.LongSupplier;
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
  private final DoubleSupplier odometer;
  private final LongSupplier clock;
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
    scanBlocks = warningBlocks + speed;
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
    windowEntry = Double.NaN;
    sample = Optional.empty();
    riskDistance = distanceFromHead.isPresent() ? distanceFromHead.getAsLong() : Double.NaN;
    boundary = riskDistance - margin;
  }

  /** 过下一个节点时风险将进入常规前瞻。长边上按到该节点的距离提前提醒，避免只在过牌时突然降限速。 */
  public void approachingWindow(long distanceToNextNode) {
    windowEntry = distanceToNextNode;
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
        && directive.aspect() == SignalAspect.PROCEED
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
    double remaining = indication.distanceBlocks() - traveled();
    if (!(remaining > 0)) {
      return Optional.empty();
    }
    return Optional.of(
        new Indication(
            indication.aspect(), indication.speedBps(), remaining, indication.riskOnly()));
  }

  /** 提示音按反应距离触发，提前显示下一信号本身不触发确认或制动。 */
  public boolean active(DriverDirective directive) {
    if (!fresh(directive) || !hasRisk()) {
      return false;
    }
    double traveled = traveled();
    return boundary - traveled <= warningBlocks || windowEntry - traveled <= reactionBlocks;
  }

  /** 停稳、换端或切换驾驶模式后不沿用原方向的距离。 */
  public void reset() {
    sample = Optional.empty();
    warningBlocks = 0;
    scanBlocks = 0;
    sampledTick = Long.MIN_VALUE;
    windowEntry = Double.NaN;
    boundary = Double.NaN;
  }
}
