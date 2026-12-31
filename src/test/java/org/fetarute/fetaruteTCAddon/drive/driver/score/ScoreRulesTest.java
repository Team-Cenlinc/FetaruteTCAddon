package org.fetarute.fetaruteTCAddon.drive.driver.score;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import java.time.Instant;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverStationStop;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.StopAlignment;
import org.fetarute.fetaruteTCAddon.drive.driver.record.DriveTaskRecordCodec;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("成绩规则")
class ScoreRulesTest {
  @Test
  @DisplayName("跟驰慢行与停稳等待合并后取整，只认本段增长，缺测或换站清账")
  void mixedReliefOnlyAppliesToRecordedGrowth() {
    var score = new TaskScore();
    Instant now = Instant.EPOCH;
    score.addFollowingLoss(20);
    score.observeDelay(OptionalLong.of(0), Optional.of("A#1"), now);
    for (int i = 0; i < 30; i++) {
      score.addFollowingLoss(0.025);
    }
    score.observeDelay(OptionalLong.of(0), Optional.of("A#1"), now.plusSeconds(1));
    score.trackWait(true, now.plusSeconds(2));
    score.addFollowingLoss(20);
    score.trackWait(false, now.plusMillis(3250));
    score.observeDelay(OptionalLong.of(10), Optional.of("A#2"), now.plusSeconds(10));
    assertEquals(2, score.delayReliefSeconds());
    score.addFollowingLoss(15);
    score.observeDelay(OptionalLong.of(11), Optional.of("A#3"), now.plusSeconds(30));
    assertEquals(3, score.delayReliefSeconds());
    score.addFollowingLoss(25);
    score.observeDelay(OptionalLong.of(11), Optional.of("A#4"), now.plusSeconds(65));
    score.observeDelay(OptionalLong.of(60), Optional.of("A#5"), now.plusSeconds(125));
    assertEquals(3, score.delayReliefSeconds());
    score.addFollowingLoss(35);
    score.observeDelay(OptionalLong.empty(), Optional.empty(), now.plusSeconds(180));
    score.observeDelay(OptionalLong.of(120), Optional.of("A#6"), now.plusSeconds(250));
    assertEquals(3, score.delayReliefSeconds());
    score.observeDelay(OptionalLong.of(1), Optional.of("A#7"), now.plusSeconds(300));
    assertEquals(1, score.delayReliefSeconds());
  }

  private static StopScore stop(
      StopAlignment.Outcome window, boolean wrongDoor, boolean takenOver) {
    return new StopScore("站", 0.0, window, wrongDoor, takenOver);
  }

  @Test
  @DisplayName("全部停准、无介入：满分 S")
  void perfect() {
    TaskScore score = new TaskScore();
    score.addStop(stop(StopAlignment.Outcome.ACCURATE, false, false));
    score.setDelayAtStart(OptionalLong.of(10));
    score.setDelayAtEnd(OptionalLong.of(35));
    assertEquals(new ScoreRules.Result(100, ScoreRules.Grade.S), ScoreRules.evaluate(score, true));
  }

  @Test
  @DisplayName("逐项扣分与评级")
  void penalties() {
    TaskScore score = new TaskScore();
    score.addStop(stop(StopAlignment.Outcome.ACCEPTED, true, false));
    score.addStop(stop(StopAlignment.Outcome.OVERRUN, false, true));
    score.setCounts(2, 1, 0, 3, 1, 1.2, 0, 1);
    score.setDelayAtStart(OptionalLong.of(0));
    score.setDelayAtEnd(OptionalLong.of(95));
    // 停站 2+5+5+5，ATP 4，紧急 5，漏确认 5，迟确认 2，晚点 (95-30)/10=6
    ScoreRules.Result result = ScoreRules.evaluate(score, true);
    assertEquals(100 - 17 - 4 - 5 - 5 - 2 - 6, result.points());
    assertEquals(ScoreRules.Grade.C, result.grade());
  }

  @Test
  @DisplayName("等到正点不计新增晚点，原始正晚点差照常对外")
  void earlyToOnTimeIsNotDelay() {
    TaskScore score = new TaskScore();
    score.setDelayAtStart(OptionalLong.of(-90));
    score.setDelayAtEnd(OptionalLong.of(0));
    assertEquals(90, score.delayGainedSeconds().orElseThrow());
    assertEquals(0, score.chargeableDelaySeconds().orElseThrow());
    assertEquals(100, ScoreRules.evaluate(score, true).points());
    score.setDelayAtEnd(OptionalLong.of(40));
    assertEquals(99, ScoreRules.evaluate(score, true).points());
  }

  @Test
  @DisplayName("同一条到发反复采样不吞抵扣，同值的新到发不能把等待留给后续违规")
  void waitBelongsOnlyToItsOwnLeg() {
    TaskScore score = new TaskScore();
    Instant now = Instant.EPOCH;
    score.observeDelay(OptionalLong.of(0), Optional.of("T#1"), now);
    score.trackWait(true, now);
    score.observeDelay(OptionalLong.of(0), Optional.of("T#1"), now.plusSeconds(45));
    score.trackWait(true, now.plusSeconds(75));
    score.trackWait(false, now.plusSeconds(90));
    score.observeDelay(OptionalLong.of(130), Optional.of("T#2"), now.plusSeconds(160));
    score.trackWait(true, now.plusSeconds(180));
    score.observeDelay(OptionalLong.of(130), Optional.of("T#3"), now.plusSeconds(270));
    score.trackWait(false, now.plusSeconds(270));
    score.observeDelay(OptionalLong.of(190), Optional.of("T#4"), now.plusSeconds(350));
    score.setDelayAtEnd(OptionalLong.of(190));
    assertEquals(90, score.delayReliefSeconds());
    assertEquals(100, score.chargeableDelaySeconds().orElseThrow());
    assertEquals(93, ScoreRules.evaluate(score, true).points());
    var json = JsonParser.parseString(DriveTaskRecordCodec.encode(score)).getAsJsonObject();
    assertEquals(190, json.get("delayGainedSeconds").getAsLong());
    assertEquals(100, json.get("chargeableDelaySeconds").getAsLong());
    assertEquals(90, json.get("delayReliefSeconds").getAsLong());
  }

  @Test
  @DisplayName("追回晚点、首条基准之前的等待和缺测区间均不能产生抵扣余额")
  void recoveryAndMissingSamplesCannotBankWait() {
    var score = new TaskScore();
    var now = Instant.EPOCH;
    score.trackWait(true, now);
    score.observeDelay(OptionalLong.of(40), Optional.of("T#1"), now.plusSeconds(50));
    score.trackWait(true, now.plusSeconds(60));
    score.observeDelay(OptionalLong.of(130), Optional.of("T#2"), now.plusSeconds(180));
    assertEquals(90, score.delayReliefSeconds());
    score.trackWait(false, now.plusSeconds(180));
    score.observeDelay(OptionalLong.of(40), Optional.of("T#3"), now.plusSeconds(300));
    assertEquals(0, score.delayReliefSeconds());
    score.trackWait(true, now.plusSeconds(310));
    score.observeDelay(OptionalLong.empty(), Optional.empty(), now.plusSeconds(375));
    score.observeDelay(OptionalLong.of(130), Optional.of("T#4"), now.plusSeconds(400));
    score.setDelayAtEnd(OptionalLong.of(130));
    assertEquals(94, ScoreRules.evaluate(score, true).points());
    score.setDelayAtEnd(OptionalLong.empty());
    assertTrue(score.chargeableDelaySeconds().isEmpty());
    assertEquals(100, ScoreRules.evaluate(score, true).points());
  }

  @Test
  @DisplayName("没完成的任务最高 D；扣分不低于 0")
  void incompleteAndFloor() {
    TaskScore score = new TaskScore();
    assertEquals(ScoreRules.Grade.D, ScoreRules.evaluate(score, false).grade());
    score.setCounts(0, 0, 10, 0, 0, 0.0, 0, 0);
    assertEquals(0, ScoreRules.evaluate(score, true).points());
  }

  @Test
  @DisplayName("车门归车掌的站：开错门、站台代开不记给驾驶员")
  void guardDoorFaultsAreNotTheDrivers() {
    DriverStationStop own =
        new DriverStationStop(
            NodeId.of("OP:S:STA:1"), "一站", UUID.randomUUID(), new Vector(), null, false, true);
    DriverStationStop guarded =
        new DriverStationStop(
            NodeId.of("OP:S:STA:2"), "二站", UUID.randomUUID(), new Vector(), null, false, true);
    guarded.markDoorsByGuard();
    for (DriverStationStop stop : java.util.List.of(own, guarded)) {
      stop.updateOffset(0.0);
      stop.markStopped();
      stop.reportDoors(false, true, true);
      stop.markDoorsTakenOver();
      stop.end();
    }

    StopScore driverDoors = StopScore.of(own);
    assertTrue(driverDoors.wrongDoor() && driverDoors.doorsTakenOver(), "驾驶员自己开关门的站照扣");
    StopScore guardDoors = StopScore.of(guarded);
    assertFalse(guardDoors.wrongDoor());
    assertFalse(guardDoors.doorsTakenOver());
  }

  @Test
  @DisplayName("没停妥的停站不计；明细 JSON 带格式版本")
  void stopScoreAndCodec() {
    DriverStationStop stationStop =
        new DriverStationStop(
            NodeId.of("OP:S:STA:1"), "测试站", UUID.randomUUID(), new Vector(), null, false, true);
    stationStop.end();
    assertNull(StopScore.of(stationStop));
    DriverStationStop stopped =
        new DriverStationStop(
            NodeId.of("OP:S:STA:2"), "二站", UUID.randomUUID(), new Vector(), null, false, true);
    stopped.updateOffset(4.0);
    stopped.markStopped();
    stopped.end();
    StopScore score = StopScore.of(stopped);
    assertEquals(StopAlignment.Outcome.ACCEPTED, score.outcome());

    TaskScore task = new TaskScore();
    task.addStop(score);
    String json = DriveTaskRecordCodec.encode(task);
    assertTrue(json.contains("\"formatVersion\":1"), json);
    assertTrue(json.contains("二站"), json);
  }
}
