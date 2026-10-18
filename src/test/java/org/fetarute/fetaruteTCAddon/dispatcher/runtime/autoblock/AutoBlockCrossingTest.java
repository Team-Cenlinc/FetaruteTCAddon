package org.fetarute.fetaruteTCAddon.dispatcher.runtime.autoblock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

/** 越过自动闭塞点：触发面在锚点方块中心沿本 tick 位移方向前方 1 格，只在越过的那一 tick 触发。 */
class AutoBlockCrossingTest {

  /** 锚点方块 (10, 64, 0) 的中心 (10.5, 64.5, 0.5)。 */
  private static final Vector CENTER = AutoBlockCrossing.center(10, 64, 0);

  @Test
  void centerIsTheMiddleOfTheBlock() {
    assertEquals(new Vector(10.5, 64.5, 0.5), CENTER);
  }

  @Test
  void reachingTheCenterIsNotEnough() {
    assertFalse(AutoBlockCrossing.crossed(at(10.0), at(10.5), CENTER));
    assertFalse(AutoBlockCrossing.crossed(at(10.0), at(11.4), CENTER));
  }

  @Test
  void forwardCrossingTriggersOncePastTheMargin() {
    assertTrue(AutoBlockCrossing.crossed(at(11.0), at(11.5), CENTER), "恰好到触发面");
    assertTrue(AutoBlockCrossing.crossed(at(11.0), at(11.6), CENTER));
    assertTrue(AutoBlockCrossing.crossed(at(9.0), at(12.0), CENTER), "一 tick 跨过中心与触发面");
  }

  @Test
  void alreadyBeyondTheTriggerDoesNotRetrigger() {
    assertFalse(AutoBlockCrossing.crossed(at(11.5), at(12.0), CENTER));
    assertFalse(AutoBlockCrossing.crossed(at(11.6), at(12.4), CENTER));
  }

  @Test
  void reverseDirectionTriggersSymmetrically() {
    assertFalse(AutoBlockCrossing.crossed(at(11.0), at(10.5), CENTER));
    assertFalse(AutoBlockCrossing.crossed(at(10.0), at(9.6), CENTER));
    assertTrue(AutoBlockCrossing.crossed(at(10.0), at(9.5), CENTER));
    assertTrue(AutoBlockCrossing.crossed(at(10.0), at(9.4), CENTER));
    assertFalse(AutoBlockCrossing.crossed(at(9.5), at(9.0), CENTER));
  }

  @Test
  void movingAwayFromTheAnchorNeverTriggers() {
    assertFalse(AutoBlockCrossing.crossed(at(9.0), at(8.0), CENTER));
    assertFalse(AutoBlockCrossing.crossed(at(13.0), at(14.0), CENTER));
  }

  @Test
  void lateralOffsetBeyondTwoBlocksDoesNotTrigger() {
    assertFalse(
        AutoBlockCrossing.crossed(
            new Vector(10.0, 64.5, 3.0), new Vector(12.0, 64.5, 3.0), CENTER));
    assertTrue(
        AutoBlockCrossing.crossed(
            new Vector(10.0, 64.5, 2.0), new Vector(12.0, 64.5, 2.0), CENTER));
    assertFalse(
        AutoBlockCrossing.crossed(new Vector(10.0, 67.0, 0.5), new Vector(12.0, 67.0, 0.5), CENTER),
        "高架上方的另一股道");
  }

  @Test
  void stepLongerThanEightBlocksIsTreatedAsTeleport() {
    assertFalse(AutoBlockCrossing.crossed(at(5.0), at(14.0), CENTER));
    assertTrue(AutoBlockCrossing.crossed(at(4.0), at(12.0), CENTER), "恰好 8 格仍算正常行驶");
  }

  @Test
  void zeroStepDoesNotTrigger() {
    assertFalse(AutoBlockCrossing.crossed(at(11.5), at(11.5), CENTER));
  }

  @Test
  void inputsAreNotMutated() {
    Vector previous = at(11.0);
    Vector current = at(11.6);
    Vector center = CENTER.clone();

    AutoBlockCrossing.crossed(previous, current, center);

    assertEquals(at(11.0), previous);
    assertEquals(at(11.6), current);
    assertEquals(CENTER, center);
  }

  @Test
  void nullArgumentsAreRejected() {
    assertThrows(NullPointerException.class, () -> AutoBlockCrossing.crossed(null, at(1), CENTER));
    assertThrows(NullPointerException.class, () -> AutoBlockCrossing.crossed(at(1), null, CENTER));
    assertThrows(NullPointerException.class, () -> AutoBlockCrossing.crossed(at(1), at(2), null));
  }

  /** 沿锚点所在行进线（y=64.5, z=0.5）上的位置。 */
  private static Vector at(double x) {
    return new Vector(x, 64.5, 0.5);
  }
}
