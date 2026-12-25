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

/** 列检班次结算：没经手不写记录，经手的写记录、发奖励，按整班计件与听音合计。 */
class InspectorSettlementTest {

  private final List<DriveTaskRecord> records = new ArrayList<>();
  private final List<String> told = new ArrayList<>();
  private final List<DriveRewards.Reward> paid = new ArrayList<>();

  private DriveRewardConfig config = DriveRewardConfig.defaults();

  private final SettlementHost host =
      new SettlementHost() {
        @Override
        public DriveRewardConfig rewards() {
          return config;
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
    var base = shift(new InspectorShift.Counts(3, 16, 1, 0, 1, 0, 0, 0, 0, 2, 1, 1, 0, 0));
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
  void defaultSGradePricesMatchTheTemplate() throws Exception {
    var file = new org.bukkit.configuration.file.YamlConfiguration();
    file.load(new java.io.File("src/main/resources/drive.yml"));
    config =
        DriveRewardConfig.from(
            file.getConfigurationSection("rewards"),
            message -> {
              throw new AssertionError(message);
            });
    assertEquals(DriveRewardConfig.defaults().inspector(), config.inspector());
    for (int n = 0; n < 3; n++) {
      int local = n == 1 ? 1 : 0;
      int repair = n == 2 ? 1 : 0;
      int faults = local + repair;
      settlement.settle(
          shift(
              new InspectorShift.Counts(
                  1, 8, faults, 0, 0, 0, 0, 0, 0, faults, faults, local, repair, 0)));
    }
    assertEquals(List.of(7.5, 10.5, 13.5), paid.stream().map(DriveRewards.Reward::money).toList());
  }

  @Test
  void allFiveItemsShareOneGradeAndRoundOnce() {
    settlement.settle(shift(new InspectorShift.Counts(3, 24, 2, 0, 0, 0, 0, 0, 0, 2, 2, 1, 1, 1)));
    assertEquals(32.25, paid.get(0).money());
    assertEquals(12, paid.get(0).experience());
    assertTrue(records.get(0).detailJson().contains("\"quizRight\":1"));
  }

  @Test
  void quizOnlyAndPartialWorkAreIndependent() {
    settlement.settle(shift(new InspectorShift.Counts(0, 1, 1, 1, 0, 0, 0, 0, 1, 1, 1, 0, 0, 1)));
    assertEquals(0.75, paid.get(0).money());
    assertEquals(0, paid.get(0).experience());
  }

  @Test
  void configuredRatesAllowZeroAndRetainLegacyTrainPrice() {
    var section = new org.bukkit.configuration.MemoryConfiguration();
    section.set("inspector-per-train-ratio", 0.5);
    section.set("inspector-per-detection-ratio", 0);
    section.set("inspector-per-local-ratio", 0.4);
    section.set("inspector-per-repair-ratio", 1.0);
    section.set("inspector-per-quiz-ratio", 0.2);
    config =
        DriveRewardConfig.from(
            section,
            message -> {
              throw new AssertionError(message);
            });
    settlement.settle(shift(new InspectorShift.Counts(2, 16, 2, 0, 0, 0, 0, 0, 0, 2, 2, 1, 1, 1)));
    assertEquals(19.5, paid.get(0).money());
    assertEquals(7, paid.get(0).experience());
    section.set("enabled", false);
    config = DriveRewardConfig.from(section, null);
    settlement.settle(shift(new InspectorShift.Counts(1, 8, 0, 0, 0, 0, 0, 0)));
    assertEquals(1, paid.size());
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
