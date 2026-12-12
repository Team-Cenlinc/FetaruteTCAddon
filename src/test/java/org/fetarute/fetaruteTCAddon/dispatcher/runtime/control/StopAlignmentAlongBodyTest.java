package org.fetarute.fetaruteTCAddon.dispatcher.runtime.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

/** 停车偏移沿车身量：车身内按车厢中心连成的折线，两端沿走向延长；直线上与按车头车尾连线投影一致。 */
class StopAlignmentAlongBodyTest {

  private static final Vector EAST = new Vector(1, 0, 0);
  private static final Vector WEST = new Vector(-1, 0, 0);

  @Test
  void onAStraightTrackItMatchesTheChordProjection() {
    List<Vector> carts =
        List.of(new Vector(10, 64, 0.5), new Vector(6, 64, 0.5), new Vector(2, 64, 0.5));
    Vector stop = new Vector(8, 64, 0.8);

    double position = StopAlignment.positionAlongBody(carts, EAST, WEST, stop);

    assertEquals(2.0, position, 1e-9);
    // 列车中心在车身长度一半处（4 格）；与旧算法（车头车尾中点、车尾指向车头）同一个数
    Vector center = new Vector(6, 64, 0.5);
    assertEquals(StopAlignment.signedOffset(center, stop, EAST), position - 4.0, 1e-9);
    assertEquals(
        -3.0,
        StopAlignment.positionAlongBody(carts, EAST, WEST, new Vector(13, 64, 0.5)),
        1e-9,
        "车头前方为负");
    assertEquals(
        10.0,
        StopAlignment.positionAlongBody(carts, EAST, WEST, new Vector(0, 64, 0.5)),
        1e-9,
        "车尾后方接着量");
  }

  /** 列车弯成半圈（半径 10）：车头车尾连线投影只有 18.7 格，沿车身是 25.9 格（弧长 26.2）。 */
  @Test
  void onAHalfCircleItMeasuresAlongTheBody() {
    List<Vector> carts = new ArrayList<>();
    for (int i = 0; i <= 6; i++) {
      double theta = -Math.PI / 6.0 * i;
      carts.add(new Vector(10.0 * Math.cos(theta), 64.0, 10.0 * Math.sin(theta)));
    }
    Vector forward = new Vector(0, 0, 1);
    Vector backward = new Vector(0, 0, 1);
    Vector stop = carts.get(5).clone();

    double position = StopAlignment.positionAlongBody(carts, forward, backward, stop);

    double chord = 20.0 * Math.sin(Math.PI / 12.0);
    assertEquals(5.0 * chord, position, 1e-9);
    assertEquals(10.0 * 5.0 * Math.PI / 6.0, position, 0.5, "接近弧长");
    Vector head = carts.get(0);
    Vector tail = carts.get(6);
    double chordProjection = StopAlignment.signedOffset(head, stop, head.clone().subtract(tail));
    assertTrue(chordProjection < position - 5.0, "旧算法明显偏短: " + chordProjection);
  }

  @Test
  void aPointFarFromTheBodyCannotBeMeasured() {
    List<Vector> carts = List.of(new Vector(10, 64, 0), new Vector(6, 64, 0));

    assertTrue(
        Double.isNaN(StopAlignment.positionAlongBody(carts, EAST, WEST, new Vector(10, 64, 8))));
    assertTrue(
        Double.isNaN(StopAlignment.positionAlongBody(carts, null, WEST, new Vector(12, 64, 0))),
        "车头走向量不出");
  }

  @Test
  void aSingleCarProjectsOnItsTravel() {
    List<Vector> carts = List.of(new Vector(10, 64, 0));

    assertEquals(
        -2.0, StopAlignment.positionAlongBody(carts, EAST, null, new Vector(12, 64, 5)), 1e-9);
    assertTrue(
        Double.isNaN(StopAlignment.positionAlongBody(carts, null, null, new Vector(12, 64, 0))));
  }

  @Test
  void theTrackTangentTakesItsSenseFromTheHint() {
    Vector flipped = StopAlignment.orientedLike(new Vector(-0.8, 0, 0.6), new Vector(1, 0, 0));
    assertEquals(0.8, flipped.getX(), 1e-9);
    assertEquals(-0.6, flipped.getZ(), 1e-9);

    assertEquals(
        new Vector(0, 0, 1), StopAlignment.orientedLike(null, new Vector(0, 0, 1)), "切线取不到：用提示方向");
    assertNull(StopAlignment.orientedLike(EAST, new Vector(0, 1, 0)), "提示方向竖直：量不出");
    assertNull(StopAlignment.orientedLike(EAST, null));
  }
}
