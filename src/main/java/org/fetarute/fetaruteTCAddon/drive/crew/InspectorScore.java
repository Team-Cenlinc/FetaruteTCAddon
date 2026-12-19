package org.fetarute.fetaruteTCAddon.drive.crew;

import org.fetarute.fetaruteTCAddon.drive.driver.score.ScoreRules;

/**
 * 列检员一个班次的成绩：满分 100 按项扣分，再折成与驾驶员相同的评级。本类不依赖服务器对象。
 *
 * <ul>
 *   <li>漏检：每点 1 分；
 *   <li>漏判：每处 5 分；
 *   <li>误判：每处 3 分；
 *   <li>防护超时、由系统代撤：每次 5 分；
 *   <li>排到手上却没赶上设防护：每次 2 分。
 * </ul>
 *
 * <p>值守时长不加分，免得挂机刷分；奖励按亲手检完的车算。
 */
public final class InspectorScore {

  static final int MISSED_POINT_PENALTY = 1;
  static final int MISSED_FAULT_PENALTY = 5;
  static final int FALSE_CALL_PENALTY = 3;
  static final int TIMEOUT_PENALTY = 5;
  static final int MISSED_TRAIN_PENALTY = 2;

  private InspectorScore() {}

  /** 成绩与评级。 */
  public static ScoreRules.Result evaluate(InspectorShift shift) {
    return evaluate(shift.counts());
  }

  /** 按此刻的计数算成绩：值守中的实时评分也用它。 */
  public static ScoreRules.Result evaluate(InspectorShift.Counts counts) {
    long penalty =
        (long) counts.missedPoints() * MISSED_POINT_PENALTY
            + (long) counts.missedFaults() * MISSED_FAULT_PENALTY
            + (long) counts.falseCalls() * FALSE_CALL_PENALTY
            + (long) counts.protectionTimeouts() * TIMEOUT_PENALTY
            + (long) counts.missedTrains() * MISSED_TRAIN_PENALTY;
    int points = (int) Math.max(0L, 100L - penalty);
    return new ScoreRules.Result(points, ScoreRules.gradeOf(points, true));
  }

  /** 计奖励的车数：亲手检完的车。 */
  public static double rewardUnits(InspectorShift shift) {
    return shift.counts().trains();
  }
}
