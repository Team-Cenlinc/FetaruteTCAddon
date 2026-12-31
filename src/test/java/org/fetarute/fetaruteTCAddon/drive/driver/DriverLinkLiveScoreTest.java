package org.fetarute.fetaruteTCAddon.drive.driver;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StopControlMode;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverDirective;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SectionIndication;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SpeedEnvelope;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverProtection.Decision;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverProtection.Intervention;
import org.fetarute.fetaruteTCAddon.drive.driver.score.ScoreRules;
import org.fetarute.fetaruteTCAddon.drive.driver.task.TaskViews;
import org.fetarute.fetaruteTCAddon.drive.hud.DriverReport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("实时评分")
class DriverLinkLiveScoreTest {

  private final AtomicLong clock = new AtomicLong(100L);
  private double odometer;
  private final DriverLink link =
      new DriverLink(UUID.randomUUID(), "T-1", null, () -> odometer, clock::get);

  @Test
  @DisplayName("跟驰等待只改驾驶分数，实际晚点在公开接口、成绩单和折返结算中保持原值")
  void followingWaitAffectsScoreOnly() {
    var now = Instant.EPOCH;
    link.score().observeDelay(OptionalLong.of(0), Optional.of("A#1"), now);
    link.observeSection(
        new SectionIndication(2, 2, false, Optional.of(new SectionIndication.Limit(0, 0))),
        () -> true);
    link.trackDelayWait(link.tickStuck(DriverLink.Wait.DISPATCH), false, now);
    link.trackDelayWait(link.tickStuck(DriverLink.Wait.DISPATCH), true, now.plusSeconds(5));
    link.releaseSection();
    link.trackDelayWait(link.tickStuck(DriverLink.Wait.NONE), true, now.plusSeconds(95));
    var actual = OptionalLong.of(125);
    link.score().observeDelay(actual, Optional.of("A#2"), now.plusSeconds(160));
    var result = link.liveResult(actual);
    assertEquals(100, result.points());
    var settled = link.settleTrip();
    settled.setDelayAtEnd(actual);
    assertEquals(result, ScoreRules.evaluate(settled, true));
    assertEquals(
        actual,
        TaskViews.score(settled, result.points(), result.grade().name()).delayGainedSeconds());
    var lines = DriverReport.sheet(settled);
    assertEquals("drive.task.sheet.delay", lines.getFirst().key());
    assertEquals("+125", lines.getFirst().parts().get("end").values().get("value"));
    assertEquals("90", lines.getLast().values().get("relief"));
    assertEquals("35", lines.getLast().values().get("charged"));
    link.score().observeDelay(OptionalLong.of(0), Optional.of("B#1"), now.plusSeconds(200));
    assertEquals(94, link.liveResult(OptionalLong.of(90)).points());
  }

  @Test
  @DisplayName("人工驾驶从巡航降至跟驰上限，自己再慢一半开同样距离也不会多抵扣")
  void manualFollowingCreditsOnlyRestrictedDistance() {
    var now = Instant.EPOCH;
    link.score().observeDelay(OptionalLong.of(0), Optional.of("A#1"), now);
    link.trackDistance(false);
    var config = DriverConfig.defaults();
    var directive =
        new DriverDirective(
            SignalAspect.PROCEED,
            StopControlMode.BRAKING_TO_PLANNED_STOP,
            20,
            20,
            true,
            OptionalLong.empty(),
            SpeedEnvelope.empty());
    var section =
        new SectionIndication(2, 2, false, Optional.of(new SectionIndication.Limit(500, 10)));
    for (int tick = 0; tick <= 1200; tick++) {
      long current = clock.incrementAndGet();
      link.observeSection(
          tick == 0
              ? new SectionIndication(
                  2, 2, false, Optional.of(new SectionIndication.Limit(500, 25)))
              : section,
          () -> true);
      double speed = tick == 0 ? 20 : tick <= 400 ? 10 : 5;
      link.supervise(
          new DriverProtection.Input(speed, false, directive, 0, 0, 1.4, 20, 0.5, false, false),
          config,
          current,
          20);
      odometer += speed / 20;
      double blocks = link.trackDistance(false);
      assertEquals(DriverLink.Wait.NONE, link.tickStuck(DriverLink.Wait.NONE));
      link.trackFollowing(blocks, 1, current, DriverLink.Wait.NONE, false);
      if (tick == 400) {
        link.score().observeDelay(OptionalLong.of(12), Optional.of("A#2"), now.plusSeconds(20));
        assertEquals(10, link.score().delayReliefSeconds());
      }
    }
    var actual = OptionalLong.of(60);
    link.score().observeDelay(actual, Optional.of("A#3"), now.plusSeconds(60));
    var live = link.liveResult(actual);
    var settled = link.settleTrip();
    settled.setDelayAtEnd(actual);
    assertEquals(20, settled.delayReliefSeconds());
    assertEquals(40, settled.chargeableDelaySeconds().orElseThrow());
    assertEquals(60, settled.delayGainedSeconds().orElseThrow());
    assertEquals(99, live.points());
    assertEquals(live, ScoreRules.evaluate(settled, true));
    assertEquals(0, link.score().delayReliefSeconds());
  }

  @Test
  @DisplayName("更严的车辆上限、失效的固定指令和撤销的共享监督均不能抵扣慢行")
  void manualFollowingRequiresTwoValidLimits() {
    var now = Instant.EPOCH;
    link.score().observeDelay(OptionalLong.of(0), Optional.of("A#1"), now);
    link.trackDistance(false);
    var config = DriverConfig.defaults();
    var directive =
        new DriverDirective(
            SignalAspect.PROCEED,
            StopControlMode.BRAKING_TO_PLANNED_STOP,
            20,
            20,
            true,
            OptionalLong.empty(),
            SpeedEnvelope.empty());
    var section =
        new SectionIndication(2, 2, false, Optional.of(new SectionIndication.Limit(500, 1)));
    for (int tick = 1; tick <= 600; tick++) {
      long current = clock.incrementAndGet();
      link.observeSection(section, () -> current <= 500);
      long age = tick > 200 && tick <= 400 ? config.directiveStaleTicks() + 1 : 0;
      link.supervise(
          new DriverProtection.Input(1, false, directive, age, 0, 1.4, 1, 0, false, false),
          config,
          current,
          tick <= 200 ? 1 : 20);
      odometer += 0.05;
      double blocks = link.trackDistance(false);
      if (link.tickStuck(DriverLink.Wait.NONE) == DriverLink.Wait.NONE) {
        link.trackFollowing(blocks, 1, current, DriverLink.Wait.NONE, false);
      }
    }
    link.score().observeDelay(OptionalLong.of(40), Optional.of("A#2"), now.plusSeconds(60));
    assertEquals(0, link.score().delayReliefSeconds());
  }

  @Test
  @DisplayName("到点前的表定等待不能掩盖之后的驾驶晚点，到点后调度仍扣车才抵扣")
  void plannedWaitCannotCoverDriverDelay() {
    Instant now = Instant.EPOCH;
    link.setSchedule(new DriverSchedule(true, now.plusSeconds(90), OptionalLong.of(-90)));
    link.score().observeDelay(OptionalLong.of(-90), Optional.of("A#1"), now);
    link.trackDelayWait(DriverLink.Wait.DISPATCH, true, now);
    link.trackDelayWait(DriverLink.Wait.DISPATCH, true, now.plusSeconds(90));
    link.trackDelayWait(DriverLink.Wait.NONE, true, now.plusSeconds(120));
    link.score().observeDelay(OptionalLong.of(120), Optional.of("A#2"), now.plusSeconds(210));
    assertEquals(30, link.score().delayReliefSeconds());
    assertEquals(94, link.liveResult(OptionalLong.of(120)).points());
  }

  @Test
  @DisplayName("没有扣分时满分，按开到终点给评级")
  void cleanRunIsFullMarks() {
    ScoreRules.Result result = link.liveResult(OptionalLong.empty());
    assertEquals(100, result.points());
    assertEquals(ScoreRules.Grade.S, result.grade());
  }

  @Test
  @DisplayName("介入次数与此刻的晚点实时计入，不影响结束时的成绩明细")
  void countsInterventionsAndDelaySoFar() {
    link.recordDecision(new Decision(Intervention.SERVICE, 10.0, true, false));
    link.recordDecision(new Decision(Intervention.NONE, 10.0, false, false));
    link.recordDecision(new Decision(Intervention.EMERGENCY, 10.0, true, false));
    link.score().setDelayAtStart(OptionalLong.of(0L));

    ScoreRules.Result result = link.liveResult(OptionalLong.of(130L));

    // ATP 2 + 紧急 5 + 晚点增加 130 秒（让出 30 秒后每 10 秒 1 分）10 = 17。
    assertEquals(83, result.points());
    assertEquals(ScoreRules.Grade.B, result.grade());
    assertEquals(0, link.score().serviceInterventions(), "估算不写回成绩明细");
  }
}
