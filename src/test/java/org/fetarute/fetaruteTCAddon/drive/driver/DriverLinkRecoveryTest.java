package org.fetarute.fetaruteTCAddon.drive.driver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.eta.model.SpeedCurve;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StopControlMode;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverDirective;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SectionIndication;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SpeedEnvelope;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.drive.driver.score.ScoreRules;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("跟驰解除后的驾驶评分")
class DriverLinkRecoveryTest {
  private final DriverConfig config = DriverConfig.defaults();
  private final DriverDirective proceed =
      new DriverDirective(
          SignalAspect.PROCEED,
          StopControlMode.BRAKING_TO_PLANNED_STOP,
          20,
          20,
          true,
          OptionalLong.empty(),
          SpeedEnvelope.empty());
  private long tick;
  private double odometer;
  private final DriverLink link =
      new DriverLink(UUID.randomUUID(), "T", null, () -> odometer, () -> tick);

  private void follow(boolean ato) {
    if (ato) {
      link.enterAto();
    }
    link.score().observeDelay(OptionalLong.of(0), Optional.of("A#1"), Instant.EPOCH);
    link.trackDistance(ato);
    section(25);
    move(20);
    section(10);
    for (int i = 0; i < 400; i++) {
      move(10);
    }
  }

  private void section(double cap) {
    link.observeSection(
        new SectionIndication(2, 2, false, Optional.of(new SectionIndication.Limit(500, cap))),
        () -> true);
  }

  private void move(double speed) {
    tick++;
    boolean stopped = speed == 0;
    if (link.controlsPhysically()) {
      link.supervise(
          new DriverProtection.Input(speed, stopped, proceed, 0, 0, 1.4, 20, 0.5, false, false),
          config,
          tick,
          20);
    } else if (link.trackingFollowing() && (tick - 1) % 20 == 0) {
      link.observeAtoCurve(20, 1, SpeedEnvelope.empty().withSignalCap(20), 60);
    }
    odometer += speed / 20;
    double blocks = link.trackDistance(!link.controlsPhysically());
    var wait = link.tickStuck(DriverLink.Wait.NONE);
    if (link.trackingFollowing()) {
      link.trackFollowing(blocks, 1, tick, wait, stopped);
    }
    if (wait.excused() || link.score().trackingWait()) {
      link.trackDelayWait(wait, stopped, Instant.EPOCH.plusMillis(tick * 50));
    }
  }

  private void accelerate(double start) {
    double speed = start;
    for (int i = 0; speed < 20 && i < 500; i++) {
      speed = SpeedCurve.nextSpeedBps(1, speed, start, 20, 0.05);
      move(speed);
    }
    assertEquals(20, speed);
  }

  private void settle(long expected) {
    var raw = OptionalLong.of(100);
    link.score().observeDelay(raw, Optional.of("A#2"), Instant.EPOCH.plusSeconds(200));
    var live = link.liveResult(raw);
    var score = link.settleTrip();
    score.setDelayAtEnd(raw);
    assertEquals(expected, score.delayReliefSeconds());
    assertEquals(100 - expected, score.chargeableDelaySeconds().orElseThrow());
    assertEquals(raw, score.delayGainedSeconds());
    assertEquals(live, ScoreRules.evaluate(score, true));
    assertEquals(0, link.score().delayReliefSeconds());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  @DisplayName("离区后恢复到巡航，普通许可续用到恢复完成，原始读数和折返不受影响")
  void releaseWhileMoving(boolean ato) {
    follow(ato);
    link.releaseSection();
    assertFalse(link.inSection());
    assertTrue(link.trackingFollowing());
    accelerate(10);
    assertFalse(link.trackingFollowing());
    settle(12);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  @DisplayName("成为首车后从跟驰停车恢复，司机放行后原地多等五秒不计入")
  void restartAfterHold(boolean ato) {
    follow(ato);
    section(0);
    for (int i = 0; i < 600; i++) {
      move(0);
    }
    link.observeSection(new SectionIndication(1, 2, false, Optional.empty()), () -> true);
    for (int i = 0; i < 100; i++) {
      move(0);
    }
    accelerate(0);
    assertTrue(link.inSection());
    assertFalse(link.trackingFollowing());
    settle(50);
  }

  @Test
  @DisplayName("监督锁闭后正式移交不能继续抵扣")
  void frozenSectionDropsRecovery() {
    follow(false);
    link.observeSection(new SectionIndication(2, 2, true, Optional.empty()), () -> true);
    link.releaseSection();
    accelerate(10);
    settle(10);
  }

  @Test
  @DisplayName("停站作业清除恢复参照，保留已经发生的慢行")
  void stationStopsRecovery() {
    follow(true);
    link.releaseSection();
    link.stationStopStarted();
    accelerate(0);
    settle(10);
  }
}
