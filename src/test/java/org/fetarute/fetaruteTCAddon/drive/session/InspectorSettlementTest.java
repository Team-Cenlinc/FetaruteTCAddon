package org.fetarute.fetaruteTCAddon.drive.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.drive.crew.InspectorScore;
import org.fetarute.fetaruteTCAddon.drive.crew.InspectorShift;
import org.fetarute.fetaruteTCAddon.drive.driver.DriveRewardConfig;
import org.fetarute.fetaruteTCAddon.drive.driver.DriveRewards;
import org.fetarute.fetaruteTCAddon.drive.driver.record.DriveTaskRecord;
import org.junit.jupiter.api.Test;

/** 列检班次结算：没经手不写记录，经手的写记录、发奖励，只按亲手检完的车计。 */
class InspectorSettlementTest {

  private final List<DriveTaskRecord> records = new ArrayList<>();
  private final List<String> told = new ArrayList<>();
  private final List<DriveRewards.Reward> paid = new ArrayList<>();

  private final SettlementHost host =
      new SettlementHost() {
        @Override
        public DriveRewardConfig rewards() {
          return new DriveRewardConfig(
              true, 10, 2, 20, 5, 0.5, Map.of(), "", "FRD", 3, 0.5, 1.0, 0.5, 0.5);
        }

        @Override
        public DriveRewardPayer.Paid pay(
            UUID playerId, String playerName, DriveRewards.Reward reward) {
          paid.add(reward);
          return new DriveRewardPayer.Paid(1, Optional.empty());
        }

        @Override
        public void saveRecord(DriveTaskRecord record) {
          records.add(record);
        }

        @Override
        public void tell(UUID playerId, String key, Map<String, String> values) {
          told.add(key);
        }

        @Override
        public String serverId() {
          return null;
        }

        @Override
        public void warn(String message) {
          throw new AssertionError(message);
        }
      };

  private final InspectorSettlement settlement = new InspectorSettlement(host, ZoneId.of("UTC"));

  private static InspectorShift shift(InspectorShift.Counts counts) {
    Instant start = Instant.parse("2026-11-04T10:00:00Z");
    return new InspectorShift(
        UUID.randomUUID(),
        "P",
        "SURC:D:LWN",
        start,
        start.plusSeconds(600),
        counts,
        InspectorShift.EndReason.OFF_DUTY);
  }

  @Test
  void practiceAndExamNeverPayAndOnlyExamWritesHistory() {
    var base = shift(new InspectorShift.Counts(3, 16, 1, 0, 1, 0, 0, 0, 0, 2, 1));
    for (boolean practice : List.of(true, false)) {
      settlement.settle(
          new InspectorShift(
              base.player(),
              base.playerName(),
              base.depot(),
              base.start(),
              base.end(),
              base.counts(),
              InspectorShift.EndReason.EXAM,
              true,
              practice));
      assertTrue(paid.isEmpty());
      assertEquals(practice ? 0 : 1, records.size());
    }
    var summary =
        org.fetarute.fetaruteTCAddon.drive.crew.InspectorRecordCodec.summary(records.get(0));
    assertEquals("50%", summary.get("detected"));
    assertEquals("50%", summary.get("missed"));
    assertEquals("3", summary.get("trains"));
  }

  @Test
  void noTrainsNoRecord() {
    settlement.settle(shift(InspectorShift.Counts.NONE));
    assertTrue(records.isEmpty());
    assertTrue(paid.isEmpty());
    assertEquals(List.of("inspector.result.no-trains"), told);
  }

  @Test
  void handledTrainsWriteARecordAndPay() {
    settlement.settle(shift(new InspectorShift.Counts(2, 16, 1, 1, 1, 1, 0, 0)));
    assertEquals(1, records.size());
    DriveTaskRecord record = records.get(0);
    assertEquals(DriveTaskRecord.MODE_INSPECTOR, record.mode());
    assertEquals(91, record.points());
    assertEquals(1, paid.size());
    assertTrue(told.contains("inspector.result.summary"));
    assertTrue(told.contains("inspector.result.detail"));
  }

  @Test
  void onlyTimeoutsWriteARecordButPayNothing() {
    settlement.settle(shift(new InspectorShift.Counts(0, 0, 0, 0, 0, 0, 1, 0)));
    assertEquals(1, records.size());
    assertTrue(paid.isEmpty());
  }

  @Test
  void scoreDeductsEachItemAndFloorsAtZero() {
    assertEquals(
        100 - 1 - 5 - 3 - 5 - 2,
        InspectorScore.evaluate(new InspectorShift.Counts(1, 8, 0, 1, 1, 1, 1, 1)).points());
    assertEquals(
        0, InspectorScore.evaluate(new InspectorShift.Counts(0, 0, 0, 0, 100, 0, 0, 0)).points());
  }
}
