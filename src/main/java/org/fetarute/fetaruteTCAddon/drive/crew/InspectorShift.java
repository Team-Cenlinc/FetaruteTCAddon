package org.fetarute.fetaruteTCAddon.drive.crew;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 列检员的一个班次：上岗到下岗之间的作业计数，下岗时交给结算（成绩、记录、奖励）。
 *
 * @param player 列检员
 * @param playerName 列检员名
 * @param depot 车库代码（如 {@code SURC:D:LWN}）
 * @param start 上岗时刻
 * @param end 下岗时刻
 * @param counts 作业计数
 * @param examined 是否为考试或练习班次
 * @param practiced 是否为练习班次
 * @param endReason 下岗原因
 */
public record InspectorShift(
    UUID player,
    String playerName,
    String depot,
    Instant start,
    Instant end,
    Counts counts,
    EndReason endReason,
    boolean examined,
    boolean practiced) {
  /** 普通值守班次。 */
  public InspectorShift(
      UUID player,
      String playerName,
      String depot,
      Instant start,
      Instant end,
      Counts counts,
      EndReason endReason) {
    this(player, playerName, depot, start, end, counts, endReason, false, false);
  }

  public InspectorShift {
    Objects.requireNonNull(player, "player");
    playerName = playerName == null ? "" : playerName;
    depot = depot == null ? "" : depot;
    Objects.requireNonNull(start, "start");
    Objects.requireNonNull(end, "end");
    counts = counts == null ? Counts.NONE : counts;
    Objects.requireNonNull(endReason, "endReason");
  }

  /**
   * 作业计数。
   *
   * @param trains 完整敲检并亲手撤防护的车
   * @param knocked 敲过的检查点
   * @param faultsHandled 处置对了的毛病
   * @param missedPoints 漏检：撤防护时单上还没敲的点
   * @param missedFaults 漏判：有毛病却放过，或一般毛病只就地处理
   * @param falseCalls 误判：好点做了处置，或轻微毛病送了扣修
   * @param protectionTimeouts 过了时限防护还没撤、由系统代撤
   * @param faults 纳入计分的异常点数
   * @param detected 发现且采取了处置的异常点数，含处置不当，不用于计奖
   * @param paidLocal 完整检车中正确就地处理的点数
   * @param paidRepair 完整检车中正确扣修的点数
   * @param quizRight 普通值守中答对的听音题数
   * @param incomplete 漏检后亲手撤防的车，计成绩但不给列数奖励
   * @param missedTrains 排到手上却没赶上设防护的车
   */
  public record Counts(
      int trains,
      int knocked,
      int faultsHandled,
      int missedPoints,
      int missedFaults,
      int falseCalls,
      int protectionTimeouts,
      int missedTrains,
      int incomplete,
      int faults,
      int detected,
      int paidLocal,
      int paidRepair,
      int quizRight) {
    /** 兼容未单列提前撤防的作业计数。 */
    public Counts(
        int trains,
        int knocked,
        int faultsHandled,
        int missedPoints,
        int missedFaults,
        int falseCalls,
        int protectionTimeouts,
        int missedTrains) {
      this(
          trains,
          knocked,
          faultsHandled,
          missedPoints,
          missedFaults,
          falseCalls,
          protectionTimeouts,
          missedTrains,
          0,
          0,
          0,
          0,
          0,
          0);
    }

    public static final Counts NONE = new Counts(0, 0, 0, 0, 0, 0, 0, 0);

    public Counts {
      paidLocal = Math.max(0, paidLocal);
      paidRepair = Math.max(0, paidRepair);
      quizRight = Math.max(0, quizRight);
      incomplete = Math.max(0, incomplete);
      trains = Math.max(0, trains);
      knocked = Math.max(0, knocked);
      faultsHandled = Math.max(0, faultsHandled);
      missedPoints = Math.max(0, missedPoints);
      missedFaults = Math.max(0, missedFaults);
      falseCalls = Math.max(0, falseCalls);
      protectionTimeouts = Math.max(0, protectionTimeouts);
      missedTrains = Math.max(0, missedTrains);
    }
  }

  /** 经手的车：亲手检完的、代撤防护的与没赶上的。 */
  public int trainsHandled() {
    return counts.trains()
        + counts.protectionTimeouts()
        + counts.missedTrains()
        + counts.incomplete();
  }

  /** 值守时长；时钟倒退时为 0。 */
  public Duration duration() {
    return end.isBefore(start) ? Duration.ZERO : Duration.between(start, end);
  }

  /** 下岗原因。 */
  public enum EndReason {
    /** 自己下岗。 */
    OFF_DUTY,
    /** 离开车库过久。 */
    LEFT_DEPOT,
    /** 下线。 */
    QUIT,
    /** 死亡或改了游戏模式。 */
    INCAPACITATED,
    /** 考试或练习结束。 */
    EXAM,
    /** 插件关闭、重载或列检功能关闭。 */
    SHUTDOWN
  }

  /** 下岗时的结算（成绩、记录、奖励）。只在主线程调用，不抛异常。 */
  @FunctionalInterface
  public interface Settlement {

    /** 不结算。 */
    Settlement NONE = shift -> {};

    void settle(InspectorShift shift);
  }
}
