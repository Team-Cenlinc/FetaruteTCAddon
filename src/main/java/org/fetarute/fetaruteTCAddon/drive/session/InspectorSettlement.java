package org.fetarute.fetaruteTCAddon.drive.session;

import java.time.ZoneId;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.drive.crew.InspectorRecordCodec;
import org.fetarute.fetaruteTCAddon.drive.crew.InspectorScore;
import org.fetarute.fetaruteTCAddon.drive.crew.InspectorShift;
import org.fetarute.fetaruteTCAddon.drive.driver.score.ScoreRules;

/**
 * 列检员班次结算：算成绩、写记录、发奖励，并把成绩告诉在线的列检员。与站长班次结算同一套做法。
 *
 * <p>无作业且未答对听音题时不结算。普通值守按各项工作量结算，练习和考试不发奖励。只在主线程调用，不抛异常。
 */
final class InspectorSettlement implements InspectorShift.Settlement {

  private final SettlementHost host;
  private final ZoneId zone;

  /**
   * @param zone 记录的运营日按这个时区取下岗时刻的日期（服务器时区）
   */
  InspectorSettlement(SettlementHost host, ZoneId zone) {
    this.host = Objects.requireNonNull(host, "host");
    this.zone = Objects.requireNonNull(zone, "zone");
  }

  @Override
  public void settle(InspectorShift shift) {
    if (shift == null || shift.practiced()) {
      return;
    }
    try {
      settleNow(shift);
    } catch (RuntimeException ex) {
      host.warn("列检员班次结算失败: " + shift.playerName() + " " + shift.depot() + " " + ex);
    }
  }

  private void settleNow(InspectorShift shift) {
    if (shift.trainsHandled() <= 0 && shift.counts().quizRight() == 0) {
      host.tell(shift.player(), "inspector.result.no-trains", Map.of("depot", shift.depot()));
      return;
    }
    ScoreRules.Result result = InspectorScore.evaluate(shift);
    host.saveRecord(
        InspectorRecordCodec.record(UUID.randomUUID(), host.serverId(), shift, result, zone));
    if (shift.examined()) {
      return;
    }
    DriveRewardPayer.Paid paid =
        host.payPerTrain(
            shift.player(),
            shift.playerName(),
            1.0,
            InspectorScore.rewardUnits(shift.counts(), host.rewards().inspector()),
            result.grade());
    InspectorShift.Counts counts = shift.counts();
    host.tell(
        shift.player(),
        "inspector.result.summary",
        Map.of(
            "depot",
            shift.depot(),
            "points",
            String.valueOf(result.points()),
            "grade",
            result.grade().name(),
            "trains",
            String.valueOf(counts.trains())));
    host.tell(
        shift.player(),
        "inspector.result.detail",
        Map.of(
            "handled",
            String.valueOf(counts.faultsHandled()),
            "missed-points",
            String.valueOf(counts.missedPoints()),
            "missed-faults",
            String.valueOf(counts.missedFaults()),
            "false-calls",
            String.valueOf(counts.falseCalls()),
            "timeouts",
            String.valueOf(counts.protectionTimeouts()),
            "missed-trains",
            String.valueOf(counts.missedTrains())));
    host.tellPaid(shift.player(), paid);
  }
}
