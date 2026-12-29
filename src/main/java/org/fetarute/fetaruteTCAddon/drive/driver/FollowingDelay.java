package org.fetarute.fetaruteTCAddon.drive.driver;

import org.fetarute.fetaruteTCAddon.dispatcher.eta.model.SpeedCurve;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SpeedEnvelope;

/**
 * 跟驰慢行与恢复加速的计分参照。沿本车实际走过的里程，估算撤去前车约束后同一段路的运行时分。
 *
 * <p>两条曲线沿同一段实际里程推进。普通曲线遵守固定许可，受限曲线还遵守前车上限，解除后按本车牵引能力追上普通曲线。只保存各自的速度和加速起点，不能回写控车或到发时刻。
 */
final class FollowingDelay {
  private static final double STEP_SECONDS = 1.0 / 20.0;

  private double limitBps;
  private SpeedEnvelope envelope = SpeedEnvelope.empty();
  private double origin;
  private long validThrough;
  private long previousTick = Long.MIN_VALUE;
  private double speedBps;
  private double phaseStartBps;
  private double limitedBps;
  private double limitedStartBps;
  private boolean held;

  /** 保存共享限速之前的上限。人工防护已算到当拍的车头位置，只有 ATO 需要按里程读已有包络。 */
  void observe(double limitBps, SpeedEnvelope envelope, double odometer, long validThrough) {
    if (!(limitBps > 0 && Double.isFinite(limitBps))) {
      clear();
      return;
    }
    this.limitBps = limitBps;
    this.envelope = envelope;
    this.origin = odometer;
    this.validThrough = validThrough;
  }

  /** 仅在前车确实压低了速度时，解除限速或离区后还需继续取得普通控车上限。 */
  boolean recovering() {
    return limitedBps < speedBps;
  }

  /** 确认前车迫使本车停稳。保留停前的普通速度，实际等待由成绩账本另计。原地加入共享的车没有停前参照。 */
  void hold() {
    if (speedBps > 0) {
      limitedBps = 0;
      limitedStartBps = 0;
      held = true;
    }
  }

  /** 司机延迟起步的静止时间没有里程，不计分。跟驰停车以外的自行停车不保留速度差。 */
  void idle() {
    if (!held) {
      resetSpeeds(0);
    }
  }

  /** 监督失效、换控或停车作业中断了两条曲线的可比性。已累计的抵扣仍留在本段成绩中。 */
  void clear() {
    limitBps = 0;
    envelope = SpeedEnvelope.empty();
    previousTick = Long.MIN_VALUE;
    resetSpeeds(0);
  }

  private void resetSpeeds(double speed) {
    speedBps = limitedBps = speed;
    phaseStartBps = limitedStartBps = speed;
    held = false;
  }

  /**
   * 计算一拍中因前车额外多用的秒数。两条曲线均复用编表的中点法，只在受限速度落后时多推一步。 受限时间以本拍实际步长封顶，司机主动慢行或拖延起步不会增加可抵扣时分。
   *
   * @param blocks 本拍里程增量（格）
   * @param odometer 本拍结束时的里程（格）
   * @param followingBps 跟驰允许的速度（格/秒），解除后为正无穷
   * @param accelBps2 本车加速度（格/秒²）
   * @param tick 当前服务器 tick
   */
  double lossSeconds(
      double blocks, double odometer, double followingBps, double accelBps2, long tick) {
    if (tick == previousTick) {
      return 0;
    }
    if (tick > validThrough
        || !(limitBps > 0)
        || !(odometer >= origin)
        || !Double.isFinite(odometer)
        || !(accelBps2 > 0 && Double.isFinite(accelBps2))) {
      clear();
      return 0;
    }
    if (!(blocks > 0 && Double.isFinite(blocks)) || !(followingBps > 0)) {
      return 0;
    }
    double actual = blocks / STEP_SECONDS;
    if (!held && tick != previousTick + 1) {
      resetSpeeds(Math.min(limitBps, actual));
    }
    previousTick = tick;
    held = false;
    double fixed = limitBps;
    if ((followingBps < fixed || recovering()) && !envelope.isEmpty()) {
      fixed = Math.min(fixed, envelope.limitBps(odometer - origin));
    }
    double cap = Math.min(fixed, followingBps);
    // 前车未限速或新的线路限速已消除速度差。记住实速，供下一拍突然截速时使用。
    if (cap >= fixed && (!recovering() || limitedBps >= fixed || actual >= fixed)) {
      resetSpeeds(Math.min(fixed, actual));
      return 0;
    }
    double from = Math.min(fixed, Math.max(actual, speedBps));
    double limitedFrom = Math.min(cap, recovering() ? limitedBps : from);
    speedBps = advance(accelBps2, from, phaseStartBps, fixed, blocks);
    if (speedBps >= fixed) {
      phaseStartBps = speedBps;
    }
    // 新的跟驰约束直接收紧同一条受限曲线，不叠加上一轮的恢复损失。
    // 里程换算出的实速是本步末速，不能再把它当作初速度加速一次。
    double next =
        limitedFrom >= from
            ? speedBps
            : advance(accelBps2, limitedFrom, limitedStartBps, cap, blocks);
    limitedBps = Math.min(Math.min(cap, speedBps), Math.max(actual, next));
    if (limitedBps >= cap) {
      limitedStartBps = limitedBps;
    }
    double ordinarySeconds = 2.0 * blocks / (from + speedBps);
    double limitedSeconds = 2.0 * blocks / (limitedFrom + limitedBps);
    return Math.max(0, Math.min(STEP_SECONDS, limitedSeconds) - ordinarySeconds);
  }

  private static double advance(
      double accel, double from, double phaseStart, double cap, double blocks) {
    return from >= cap
        ? cap
        : Math.min(cap, SpeedCurve.acceleratedBps(accel, from, phaseStart, cap, blocks));
  }
}
