package org.fetarute.fetaruteTCAddon.dispatcher.runtime.autoblock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.junit.jupiter.api.Test;

/** 真正通过路径上锚点方块的全部可能位置后才越点，正反向规则对称。 */
class AutoBlockCrossingTest {

  private static final RailBlockPos RAIL = new RailBlockPos(0, 64, 0);
  private static final RailBlockPos ANCHOR = new RailBlockPos(10, 64, 0);
  private static final RailPath STRAIGHT =
      RailPath.create(new Vector(-20.0, 0.5, 0.5), new Vector(30.0, 0.5, 0.5));

  @Test
  void reachingTheCenterIsNotEnough() {
    assertFalse(crossed(at(10.0), at(10.5)));
    assertFalse(crossed(at(10.5), at(10.9)));
  }

  @Test
  void forwardCrossingTriggersOncePastTheWholeAnchorCell() {
    assertTrue(crossed(at(10.8), at(11.2)));
    assertTrue(crossed(at(9.0), at(12.0)), "一 tick 跨过整个锚点方块");
    assertFalse(crossed(at(11.2), at(12.0)));
  }

  @Test
  void reverseDirectionTriggersSymmetrically() {
    assertFalse(crossed(at(11.0), at(10.5)));
    assertTrue(crossed(at(10.2), at(9.8)));
    assertFalse(crossed(at(9.8), at(9.0)));
  }

  @Test
  void movingAwayFromTheAnchorNeverTriggers() {
    assertFalse(crossed(at(9.0), at(8.0)));
    assertFalse(crossed(at(13.0), at(14.0)));
  }

  @Test
  void offPathOrNonFiniteSamplesDoNotTrigger() {
    assertFalse(crossed(new Vector(10.0, 64.5, 2.0), new Vector(12.0, 64.5, 2.0)));
    assertFalse(crossed(at(Double.NaN), at(12.0)));
    assertFalse(crossed(at(10.0), at(Double.POSITIVE_INFINITY)));
  }

  @Test
  void stepLongerThanEightRailBlocksIsTreatedAsTeleport() {
    assertFalse(crossed(at(5.0), at(14.0)));
    assertTrue(crossed(at(4.0), at(12.0)));
  }

  @Test
  void zeroStepDoesNotTrigger() {
    assertFalse(crossed(at(11.5), at(11.5)));
  }

  @Test
  void aRightAngleCurveCrossesInBothDirections() {
    RailPath curve =
        RailPath.create(
            new Vector(8, 0.5, 0.5), new Vector(10.5, 0.5, 0.5), new Vector(10.5, 0.5, 4));
    assertTrue(
        AutoBlockCrossing.crossed(curve, RAIL, at(10.2), new Vector(10.5, 64.5, 1.3), ANCHOR));
    assertTrue(
        AutoBlockCrossing.crossed(curve, RAIL, new Vector(10.5, 64.5, 1.3), at(9.8), ANCHOR));
  }

  @Test
  void everyVisitToTheSameCellMustBeBehindTheHead() {
    RailPath folded =
        RailPath.create(
            new Vector(9, 0.5, 0.2), new Vector(12, 0.5, 0.2),
            new Vector(12, 0.5, 0.8), new Vector(8, 0.5, 0.8));
    assertFalse(
        AutoBlockCrossing.crossed(
            folded, RAIL, new Vector(10.8, 64.5, 0.2), new Vector(11.2, 64.5, 0.2), ANCHOR));
    assertTrue(
        AutoBlockCrossing.crossed(
            folded, RAIL, new Vector(10.2, 64.5, 0.8), new Vector(9.8, 64.5, 0.8), ANCHOR));
    assertTrue(
        AutoBlockCrossing.crossed(
            folded, RAIL, new Vector(10.2, 64.5, 0.2), new Vector(9.8, 64.5, 0.2), ANCHOR));
  }

  @Test
  void aShortChordDoesNotHideAnExcessiveRailDistance() {
    RailPath folded =
        RailPath.create(
            new Vector(9, 0.5, 0.2), new Vector(30, 0.5, 0.2),
            new Vector(30, 0.5, 0.8), new Vector(8, 0.5, 0.8));
    assertFalse(
        AutoBlockCrossing.crossed(
            folded, RAIL, new Vector(10.8, 64.5, 0.2), new Vector(9.8, 64.5, 0.8), ANCHOR));
  }

  @Test
  void selfIntersectionCannotSupplyAUniqueHeadPosition() {
    RailPath crossing =
        RailPath.create(
            new Vector(9, 0.5, -1), new Vector(12, 0.5, 2),
            new Vector(9, 0.5, 2), new Vector(12, 0.5, -1));
    assertFalse(
        AutoBlockCrossing.crossed(crossing, RAIL, at(10.5), new Vector(11.5, 64.5, -0.5), ANCHOR));
  }

  @Test
  void verticalAndBoundaryAlignedPathsStillCross() {
    RailPath vertical = RailPath.create(new Vector(10, -3, 0), new Vector(10, 4, 0));
    assertTrue(
        AutoBlockCrossing.crossed(
            vertical, RAIL, new Vector(10, 64.5, 0), new Vector(10, 65.2, 0), ANCHOR));
    assertTrue(
        AutoBlockCrossing.crossed(
            vertical, RAIL, new Vector(10, 64.5, 0), new Vector(10, 63.8, 0), ANCHOR));
  }

  @Test
  void missingAnchorAndEmptyPathsNeverTrigger() {
    assertFalse(
        AutoBlockCrossing.crossed(STRAIGHT, RAIL, at(10), at(12), new RailBlockPos(10, 70, 0)));
    assertFalse(AutoBlockCrossing.crossed(RailPath.EMPTY, RAIL, at(10), at(12), ANCHOR));
  }

  @Test
  void inputsAreNotMutated() {
    Vector previous = at(10.8);
    Vector current = at(11.2);
    crossed(previous, current);
    assertEquals(at(10.8), previous);
    assertEquals(at(11.2), current);
  }

  @Test
  void nullArgumentsAreRejected() {
    assertThrows(
        NullPointerException.class,
        () -> AutoBlockCrossing.crossed(null, RAIL, at(1), at(2), ANCHOR));
    assertThrows(
        NullPointerException.class,
        () -> AutoBlockCrossing.crossed(STRAIGHT, null, at(1), at(2), ANCHOR));
    assertThrows(NullPointerException.class, () -> crossed(null, at(1)));
    assertThrows(NullPointerException.class, () -> crossed(at(1), null));
    assertThrows(
        NullPointerException.class,
        () -> AutoBlockCrossing.crossed(STRAIGHT, RAIL, at(1), at(2), null));
  }

  private static boolean crossed(Vector previous, Vector current) {
    return AutoBlockCrossing.crossed(STRAIGHT, RAIL, previous, current, ANCHOR);
  }

  private static Vector at(double x) {
    return new Vector(x, 64.5, 0.5);
  }
}
