package org.fetarute.fetaruteTCAddon.drive.guard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

/** 出站监视走过的路程逐次采样累加：出站接着弯道时也接近沿轨道的路程。 */
class GuardDepartureWatchTest {

  private static GuardSession.DepartureWatch start(Vector head) {
    return new GuardSession.DepartureWatch(null, head, 30.0, 1000L, null, 0.0);
  }

  @Test
  void aStraightRunAddsUpToTheDistance() {
    GuardSession.DepartureWatch watch = start(new Vector(0, 64, 0));

    watch = watch.movedTo(new Vector(4, 64, 0)).movedTo(new Vector(10, 64, 0));

    assertEquals(10.0, watch.travelled(), 1e-9);
    assertEquals(new Vector(10, 64, 0), watch.lastHead());
    assertEquals(30.0, watch.blocks(), 1e-9, "其余照旧");
  }

  /** 出站就是半径 10 的掉头弯：走完半圈时离起步点的直线只有 20 格，累加的路程接近弧长 31.4 格。 */
  @Test
  void aHairpinAfterThePlatformStillCountsTheWholeWay() {
    GuardSession.DepartureWatch watch = start(new Vector(10, 64, 0));
    for (int i = 1; i <= 12; i++) {
      double theta = Math.PI / 12.0 * i;
      watch = watch.movedTo(new Vector(10.0 * Math.cos(theta), 64.0, 10.0 * Math.sin(theta)));
    }

    assertEquals(Math.PI * 10.0, watch.travelled(), 0.2);
    assertTrue(watch.travelled() >= watch.blocks(), "直线距离 20 格到不了 30 格，累加的路程到得了");
  }

  @Test
  void aMissingPositionChangesNothing() {
    GuardSession.DepartureWatch watch = start(new Vector(0, 64, 0));

    assertSame(watch, watch.movedTo(null));
  }
}
