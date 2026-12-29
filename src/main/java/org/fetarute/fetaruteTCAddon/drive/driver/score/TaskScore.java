package org.fetarute.fetaruteTCAddon.drive.driver.score;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * 一趟任务的成绩明细：各站停站、介入与确认的计数、晚点变化。只在服务器主线程写入。
 *
 * <p>到发偏差始终保留原值。只在驾驶评分中按相邻到发记录核销被迫等待和跟驰慢行损失，每一趟独立累计。
 */
public final class TaskScore {

  private final List<StopScore> stops = new ArrayList<>();
  private int serviceInterventions;
  private int emergencyInterventions;
  private int forcedStops;
  private int signalAcknowledgements;
  private int signalMisses;
  private double signalReactionSeconds;
  private int vigilanceTrips;
  private int lateDepartureConfirmations;
  private OptionalLong delayAtStartSeconds = OptionalLong.empty();
  private OptionalLong delayAtEndSeconds = OptionalLong.empty();
  private OptionalLong lastDelay = OptionalLong.empty();
  private Optional<String> delayStamp = Optional.empty();
  private Optional<Instant> waitingSince = Optional.empty();
  private double pendingReliefSeconds;
  private long delayReliefSeconds;
  private double manualBlocks;
  private double atoBlocks;
  private int atoStops;
  private double crewBlocks;
  private int crewStops;

  public void addStop(StopScore stop) {
    if (stop != null) {
      stops.add(stop);
    }
  }

  public List<StopScore> stops() {
    return List.copyOf(stops);
  }

  /** 已记下成绩的停站数。 */
  public int stopCount() {
    return stops.size();
  }

  /** 记下走过的距离（格），按当时是人工驾驶还是 ATO 分开计。 */
  public void addDistance(double blocks, boolean ato) {
    if (!(blocks > 0.0) || !Double.isFinite(blocks)) {
      return;
    }
    if (ato) {
      atoBlocks += blocks;
    } else {
      manualBlocks += blocks;
    }
  }

  /** 人工驾驶走过的距离（格）。 */
  public double manualBlocks() {
    return manualBlocks;
  }

  /** ATO 运行走过的距离（格）。 */
  public double atoBlocks() {
    return atoBlocks;
  }

  /** ATO 下停了一站（站台由系统停，不计对标成绩，只计站数）。 */
  public void addAtoStop() {
    atoStops++;
  }

  /** ATO 下停的站数。 */
  public int atoStops() {
    return atoStops;
  }

  /** 人工驾驶、车上同时有车掌在岗时走过的距离（格）：已记在人工驾驶里程里，另记一份给同车加成。 */
  public void addCrewDistance(double blocks) {
    if (blocks > 0.0 && Double.isFinite(blocks)) {
      crewBlocks += blocks;
    }
  }

  /** 同车（人工驾驶、车掌在岗）走过的距离（格）。 */
  public double crewBlocks() {
    return crewBlocks;
  }

  /** 人工驾驶、车上同时有车掌在岗时停了一站：已记在停站成绩里，另记一份给同车加成。 */
  public void addCrewStop() {
    crewStops++;
  }

  /** 同车（人工驾驶、车掌在岗）停的站数。 */
  public int crewStops() {
    return crewStops;
  }

  /** 记下防护介入与确认的计数（结束时一次写入）。 */
  public void setCounts(
      int service,
      int emergency,
      int forced,
      int acknowledgements,
      int misses,
      double reactionSeconds,
      int vigilance,
      int lateDepartures) {
    this.serviceInterventions = service;
    this.emergencyInterventions = emergency;
    this.forcedStops = forced;
    this.signalAcknowledgements = acknowledgements;
    this.signalMisses = misses;
    this.signalReactionSeconds = reactionSeconds;
    this.vigilanceTrips = vigilance;
    this.lateDepartureConfirmations = lateDepartures;
  }

  public void setDelayAtStart(OptionalLong seconds) {
    delayAtStartSeconds = seconds == null ? OptionalLong.empty() : seconds;
    lastDelay = delayAtStartSeconds;
    delayStamp = Optional.empty();
    waitingSince = Optional.empty();
    pendingReliefSeconds = 0;
    delayReliefSeconds = 0;
  }

  /** 是否已记下接班时的晚点。 */
  public boolean hasDelayAtStart() {
    return delayAtStartSeconds.isPresent();
  }

  /** 上一条到发读数存在时，才可把行驶损失归入当前区间。 */
  public boolean hasDelaySample() {
    return lastDelay.isPresent();
  }

  public void setDelayAtEnd(OptionalLong seconds) {
    this.delayAtEndSeconds = seconds == null ? OptionalLong.empty() : seconds;
  }

  /** 接班时的晚点（秒，提前为负）；查不到时为空。 */
  public OptionalLong delayAtStartSeconds() {
    return delayAtStartSeconds;
  }

  /** 结束时的晚点（秒，提前为负）；查不到时为空。 */
  public OptionalLong delayAtEndSeconds() {
    return delayAtEndSeconds;
  }

  /** 驾驶期间晚点增加了多少秒（提前为负）；接班或结束时查不到晚点时为空。 */
  public OptionalLong delayGainedSeconds() {
    if (delayAtStartSeconds.isEmpty() || delayAtEndSeconds.isEmpty()) {
      return OptionalLong.empty();
    }
    return OptionalLong.of(delayAtEndSeconds.getAsLong() - delayAtStartSeconds.getAsLong());
  }

  /** 当前是否有尚未关闭的等待区间。正常运行时不必每拍取时钟。 */
  public boolean trackingWait() {
    return waitingSince.isPresent();
  }

  /** 只记录已停稳且确实不准起步的时间。多个扣车原因重叠只算一次，按现实时间累计到下一次实际到发。 接班基准还不存在时无法归责，首条有效记录之前的等待也不结转。 */
  public void trackWait(boolean held, Instant now) {
    if (lastDelay.isEmpty() || held == trackingWait()) {
      return;
    }
    if (held) {
      waitingSince = Optional.of(now);
    } else {
      Instant since = waitingSince.orElseThrow();
      if (now.isAfter(since)) {
        Duration elapsed = Duration.between(since, now);
        pendingReliefSeconds += elapsed.getSeconds() + elapsed.getNano() / 1.0e9;
      }
      waitingSince = Optional.empty();
    }
  }

  /** 与停稳等待共用本段余额。逐拍累加跟驰慢行损失，到发时才取整秒。停稳计时尚未关闭时不叠加。 */
  public void addFollowingLoss(double seconds) {
    if (lastDelay.isPresent() && !trackingWait() && seconds > 0 && Double.isFinite(seconds)) {
      pendingReliefSeconds += seconds;
    }
  }

  /**
   * 按实际到发事件区分版本。相同读数的新到发也要清掉本段余额，重复刷新同一条记录则保留余额。只冲抵本段正晚点的增加，追回后抵扣额不能超过本趟剩余净晚点。缺测时丢弃无法归属的余额。
   *
   * @param seconds 本车次最近一次实际到发偏差，提前为负
   * @param stamp 车次、停靠序号、到发类型与事件时间，缺失时只能依据偏差变化识别新记录
   * @param now 本次采样时刻
   */
  public void observeDelay(OptionalLong seconds, Optional<String> stamp, Instant now) {
    if (!hasDelayAtStart()) {
      setDelayAtStart(seconds);
      delayStamp = stamp;
      return;
    }
    if (seconds.isPresent() && seconds.equals(lastDelay) && stamp.equals(delayStamp)) {
      return;
    }
    boolean held = waitingSince.isPresent();
    trackWait(false, now);
    if (seconds.isPresent()) {
      long current = Math.max(0L, seconds.getAsLong());
      if (lastDelay.isPresent()) {
        long growth = Math.max(0L, current - Math.max(0L, lastDelay.getAsLong()));
        // 消除逐拍累加在整秒边界的浮点误差，未满一秒的余额不跨站。
        delayReliefSeconds += Math.min(growth, (long) (pendingReliefSeconds + 1.0e-9));
      }
      delayReliefSeconds = Math.min(delayReliefSeconds, netDelay(current));
    }
    pendingReliefSeconds = 0;
    lastDelay = seconds;
    delayStamp = stamp;
    trackWait(held && seconds.isPresent(), now);
  }

  /** 与时刻表晚点账本一致，提前回到正点不产生新增晚点。 */
  private long netDelay(long end) {
    return Math.max(0L, Math.max(0L, end) - Math.max(0L, delayAtStartSeconds.orElseThrow()));
  }

  /** 实时成绩只复制已确认的抵扣与原始读数，不复制正在计时的区间。 */
  public void copyDelayTo(TaskScore live, OptionalLong current) {
    live.setDelayAtStart(delayAtStartSeconds);
    live.setDelayAtEnd(current);
    live.delayReliefSeconds = delayReliefSeconds;
  }

  /** 本趟尚未追回、可归因于跟驰或调度扣车的晚点秒数。 */
  public long delayReliefSeconds() {
    return delayReliefSeconds;
  }

  /** 扣除被迫等待与跟驰慢行后的计分晚点，尚未应用评分宽限。运营偏差和公开 API 仍使用原始到发读数。 */
  public OptionalLong chargeableDelaySeconds() {
    if (delayAtStartSeconds.isEmpty() || delayAtEndSeconds.isEmpty()) {
      return OptionalLong.empty();
    }
    return OptionalLong.of(
        Math.max(0L, netDelay(delayAtEndSeconds.getAsLong()) - delayReliefSeconds));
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

  public int signalAcknowledgements() {
    return signalAcknowledgements;
  }

  public int signalMisses() {
    return signalMisses;
  }

  public double signalReactionSeconds() {
    return signalReactionSeconds;
  }

  public int vigilanceTrips() {
    return vigilanceTrips;
  }

  public int lateDepartureConfirmations() {
    return lateDepartureConfirmations;
  }
}
