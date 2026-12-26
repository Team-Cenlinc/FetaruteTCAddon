package org.fetarute.fetaruteTCAddon.drive.crew;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** 站长和列检员的操作许可证考官：考试或练习中的这一班，岗位服务把上岗、作业与下岗报给它。由操作许可证服务实现；岗位服务不依赖它的实现。只在主线程调用，不抛异常。 */
public interface SiteExaminer {

  /** 没有考官：谁都不在考。 */
  SiteExaminer NONE = new SiteExaminer() {};

  /** 考官认定的当班进度，模拟题完成条件随练习与考试规则而定。 */
  record Progress(boolean practice, int completed, int required, boolean drillDone) {}

  /** 供岗位侧边栏读取本次练习或考试的进度，普通值守没有考核目标。 */
  default Optional<Progress> progress(UUID player) {
    return Optional.empty();
  }

  /** 作业事件。 */
  enum Event {
    /** 完成一列作业。 */
    COMPLETED,
    /** 未完成一列作业。 */
    INCOMPLETE,
    /** 监视或故障判断不合格。 */
    MISTAKE,
    /** 模拟事件处置正确。 */
    SIM_RIGHT,
    /** 模拟事件处置错误。 */
    SIM_WRONG,
    /** 模拟事件没按时处置。 */
    SIM_MISSED,
    /** 模拟事件用的车不在了，作废。 */
    SIM_CANCELLED
  }

  /** 这名玩家此刻在岗位考试或练习的这一班上（值守中的模拟事件不另出题，只出考官要的那一道）。 */
  default boolean examining(UUID player) {
    return false;
  }

  /** 这一班是练习（不写记录、不发奖励）。 */
  default boolean practicing(UUID player) {
    return false;
  }

  /**
   * 上岗了。
   *
   * @param player 当班玩家
   * @param station 车站或车库
   * @param now 上岗时刻
   */
  default void onDutyStarted(UUID player, String station, Instant now) {}

  /** 作业事件。 */
  default void onEvent(UUID player, Event event) {}

  /** 下岗了（结算之后）。 */
  default void onDutyEnded(UUID player) {}
}
