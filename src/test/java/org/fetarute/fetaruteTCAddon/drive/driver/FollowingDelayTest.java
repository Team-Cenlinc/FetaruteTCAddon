package org.fetarute.fetaruteTCAddon.drive.driver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import org.fetarute.fetaruteTCAddon.dispatcher.eta.model.SpeedCurve;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SpeedEnvelope;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("跟驰慢行时分")
class FollowingDelayTest {
  private final FollowingDelay delay = new FollowingDelay();

  @Test
  @DisplayName("沿同一段路起步，参照曲线尚未达到跟驰上限前没有损失")
  void accelerationBeforeRestrictionIsNotDelay() {
    delay.observe(20, SpeedEnvelope.empty(), 0, 2000);
    double loss = 0;
    for (int tick = 1; tick <= 2000; tick++) {
      loss += delay.lossSeconds(0.25, tick * 0.25, 10, 1, tick);
      if (tick == 100) {
        assertEquals(0, loss, 1e-9);
      }
    }
    // 500 格按两档巡航速度直接相减会多抵扣起步的部分。
    assertTrue(loss > 0 && loss < 25);
  }

  @Test
  @DisplayName("只在前车可能收紧时读取原包络，按已走距离处理慢速边，样本过期即停用")
  void usesExistingEnvelopeAndExpiry() {
    var reads = new AtomicInteger();
    var envelope =
        SpeedEnvelope.empty()
            .with(
                blocks -> {
                  reads.incrementAndGet();
                  return blocks < 2 ? 20 : 8;
                });
    delay.observe(20, envelope, 100, 4);
    assertEquals(0, delay.lossSeconds(0, 100, 10, 1, 0));
    assertEquals(0, delay.lossSeconds(1, 101, 20, 1, 1));
    assertEquals(0, reads.get());
    assertEquals(0, delay.lossSeconds(1, 101, 10, 1, 2));
    assertEquals(0.025, delay.lossSeconds(0.5, 101.5, 10, 1, 3), 1e-9);
    assertEquals(0, delay.lossSeconds(0.5, 102, 10, 1, 4));
    assertEquals(0, delay.lossSeconds(0.5, 101, 10, 1, 5));
    assertEquals(3, reads.get());
  }

  @Test
  @DisplayName("第一拍直接截速时沿用截速前的巡航速度，同一拍不会重复计入")
  void capDropsInOneTick() {
    delay.observe(20, SpeedEnvelope.empty(), 0, 10);
    assertEquals(0, delay.lossSeconds(1, 1, 25, 1, 1));
    assertEquals(0.025, delay.lossSeconds(0.5, 1.5, 10, 1, 2), 1e-9);
    assertEquals(0, delay.lossSeconds(0.5, 1.5, 10, 1, 2));
    assertEquals(0.0125, delay.lossSeconds(0.25, 1.75, 10, 1, 3), 1e-9);
  }

  @Test
  @DisplayName("恢复加速只补同一里程的时间差，起步或牵引慢一倍不多补")
  void recoveryMatchesLaunchCurve() {
    for (double start : new double[] {0, 10}) {
      double normal = recoveryLoss(start, 1);
      assertEquals(normal, recoveryLoss(start, 0.5), 0.05);
      assertTrue(recoveryLoss(start, 1.4) < normal);
    }
  }

  private double recoveryLoss(double start, double traction) {
    delay.clear();
    delay.observe(20, SpeedEnvelope.empty(), 0, 5000);
    delay.lossSeconds(1, 1, 25, 1, 1);
    if (start == 0) {
      delay.hold();
    } else {
      delay.lossSeconds(start / 20, 2, start, 1, 2);
    }
    double speed = start;
    double lost = 0;
    double distance = 0;
    int ticks = 0;
    for (; ticks < 4000; ticks++) {
      if (speed >= 20) {
        break;
      }
      speed = SpeedCurve.nextSpeedBps(traction, speed, start, 20, 0.05);
      distance += speed / 20;
      lost += delay.lossSeconds(speed / 20, 2 + distance, Double.POSITIVE_INFINITY, 1, 3 + ticks);
    }
    assertEquals(20, speed);
    assertFalse(delay.recovering());
    if (traction == 1) {
      assertEquals(ticks * 0.05 - distance / 20, lost, 0.05);
    }
    return lost;
  }

  @Test
  @DisplayName("逐步放宽和再次收紧只走一条受限曲线，新的线路限速能结束恢复")
  void partialAndRepeatedReleases() {
    delay.observe(20, SpeedEnvelope.empty(), 0, 50);
    delay.lossSeconds(1, 1, 25, 1, 1);
    assertEquals(0.025, delay.lossSeconds(0.5, 1.5, 10, 1, 2), 1e-9);
    double partial = delay.lossSeconds(0.5, 2, 15, 1, 3);
    assertTrue(partial > 0.024 && partial < 0.025);
    assertEquals(0.0375, delay.lossSeconds(0.25, 2.25, 5, 1, 4), 1e-9);
    assertTrue(delay.recovering());
    delay.observe(20, SpeedEnvelope.empty().withSignalCap(4), 2.25, 50);
    assertEquals(0, delay.lossSeconds(0.2, 2.45, Double.POSITIVE_INFINITY, 1, 5));
    assertFalse(delay.recovering());
  }

  @Test
  @DisplayName("原地入区没有停前速度，失效的运行曲线也不能沿用")
  void noRecoveryWithoutEvidence() {
    delay.observe(20, SpeedEnvelope.empty(), 0, 3);
    delay.hold();
    assertFalse(delay.recovering());
    delay.lossSeconds(1, 1, 25, 1, 1);
    delay.lossSeconds(0.5, 1.5, 10, 1, 2);
    assertTrue(delay.recovering());
    assertEquals(0, delay.lossSeconds(0.5, 2, Double.POSITIVE_INFINITY, 1, 4));
    assertFalse(delay.recovering());
  }

  @Test
  @DisplayName("漏拍、无效里程和重置不能套用先前的高速参照")
  void gapsAndInvalidMovementDoNotCarrySpeed() {
    delay.observe(20, SpeedEnvelope.empty(), 0, 100);
    assertEquals(0, delay.lossSeconds(1, 1, 10, 1, 1));
    assertEquals(0, delay.lossSeconds(0.25, 1.25, 10, 1, 3));
    assertEquals(0, delay.lossSeconds(0.25, 1.5, 0, 1, 4));
    assertEquals(0, delay.lossSeconds(Double.NaN, 2, 10, 1, 5));
    assertEquals(0, delay.lossSeconds(1, 3, 10, 1, 6));
    delay.clear();
    assertEquals(0, delay.lossSeconds(0.5, 3.5, 10, 1, 7));
    delay.observe(20, SpeedEnvelope.empty(), 3.5, 100);
    assertEquals(0, delay.lossSeconds(0.25, 3.75, 10, 1, 8));
  }
}
