package org.fetarute.fetaruteTCAddon.dispatcher.runtime.autoblock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import java.util.OptionalDouble;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.junit.jupiter.api.Test;

/**
 * 量到自动闭塞点的距离：沿路径量到锚点方块的入口，弯道上不是直线距离。
 *
 * <p>停车控车拿它在红色闭塞点前停住，所以目标在越点检测的判定线（锚点方块的出口）之前：停在目标处不会被判越过。
 */
class AutoBlockApproachTest {

  private static final RailBlockPos RAIL = new RailBlockPos(0, 64, 0);
  private static final RailBlockPos ANCHOR = new RailBlockPos(10, 64, 0);

  /** 里程 = x + 20；锚点方块 x∈[10, 11]，即里程 [30, 31]：入口 30，越点判定线 31。 */
  private static final RailPath STRAIGHT =
      RailPath.create(new Vector(-20.0, 0.5, 0.5), new Vector(30.0, 0.5, 0.5));

  private static final Vector FORWARD = new Vector(1, 0, 0);
  private static final Vector BACKWARD = new Vector(-1, 0, 0);

  private static Vector at(double x) {
    return new Vector(x, 64.5, 0.5);
  }

  private static OptionalDouble toEntry(RailPath path, Vector position, Vector motion) {
    return AutoBlockApproach.toAnchorEntry(path, RAIL, position, motion, ANCHOR);
  }

  @Test
  void forwardItMeasuresToTheFirstEntryOfTheAnchorCell() {
    assertEquals(5.0, toEntry(STRAIGHT, at(5.0), FORWARD).getAsDouble(), 1.0e-6);
  }

  /** 车头已进锚点方块、检测器还没判越过：已到停车点，按 0 算。 */
  @Test
  void insideTheAnchorCellItIsAlreadyZero() {
    assertEquals(0.0, toEntry(STRAIGHT, at(10.5), FORWARD).getAsDouble(), 0.0);
  }

  @Test
  void pastTheDetectorBoundaryItIsZero() {
    assertEquals(0.0, toEntry(STRAIGHT, at(11.5), FORWARD).getAsDouble(), 0.0);
  }

  /** 反向走时入口是里程较大的那一头。 */
  @Test
  void backwardItMeasuresToTheLastEntry() {
    assertEquals(4.0, toEntry(STRAIGHT, at(15.0), BACKWARD).getAsDouble(), 1.0e-6);
    assertEquals(0.0, toEntry(STRAIGHT, at(10.5), BACKWARD).getAsDouble(), 0.0);
  }

  /** 锚点在身后（往远离它的方向走）：当作已越过。 */
  @Test
  void anAnchorBehindTheHeadCountsAsPassed() {
    assertEquals(0.0, toEntry(STRAIGHT, at(5.0), BACKWARD).getAsDouble(), 0.0);
    assertEquals(0.0, toEntry(STRAIGHT, at(15.0), FORWARD).getAsDouble(), 0.0);
  }

  /** 停在量出的目标处、甚至在锚点方块里再溜一点，检测器都不判越过；要再走过整个锚点方块才判。 */
  @Test
  void theTargetStopsShortOfTheDetectorBoundary() {
    double distance = toEntry(STRAIGHT, at(7.0), FORWARD).getAsDouble();
    assertFalse(AutoBlockCrossing.crossed(STRAIGHT, RAIL, at(7.0), at(7.0 + distance), ANCHOR));
    assertFalse(
        AutoBlockCrossing.crossed(STRAIGHT, RAIL, at(7.0), at(7.0 + distance + 0.9), ANCHOR));
    assertTrue(
        AutoBlockCrossing.crossed(
            STRAIGHT, RAIL, at(7.0), at(7.0 + distance + 1.0 + 1.0e-6), ANCHOR));

    double back = toEntry(STRAIGHT, at(14.0), BACKWARD).getAsDouble();
    assertFalse(AutoBlockCrossing.crossed(STRAIGHT, RAIL, at(14.0), at(14.0 - back), ANCHOR));
    assertFalse(AutoBlockCrossing.crossed(STRAIGHT, RAIL, at(14.0), at(14.0 - back - 0.9), ANCHOR));
    assertTrue(
        AutoBlockCrossing.crossed(
            STRAIGHT, RAIL, at(14.0), at(14.0 - back - 1.0 - 1.0e-6), ANCHOR));
  }

  /**
   * 直角弯后的锚点：路径先沿 x 走 2.5 格，再沿 z 走 5.5 格；锚点方块 x∈[10, 11]、z∈[3, 4]，入口里程 5。车头在里程 0.5 处，到入口的直线约 3.2
   * 格，沿路径是 4.5 格。
   */
  @Test
  void onACurveItMeasuresAlongThePathNotTheChord() {
    RailPath curve =
        RailPath.create(
            new Vector(8, 0.5, 0.5), new Vector(10.5, 0.5, 0.5), new Vector(10.5, 0.5, 6));
    RailBlockPos anchor = new RailBlockPos(10, 64, 3);
    assertEquals(
        4.5,
        AutoBlockApproach.toAnchorEntry(curve, RAIL, at(8.5), FORWARD, anchor).getAsDouble(),
        1.0e-6);
    assertEquals(
        1.5,
        AutoBlockApproach.toAnchorEntry(
                curve, RAIL, new Vector(10.5, 64.5, 5.5), new Vector(0, 0, -1), anchor)
            .getAsDouble(),
        1.0e-6);
  }

  @Test
  void theMotionLengthDoesNotMatter() {
    assertEquals(5.0, toEntry(STRAIGHT, at(5.0), new Vector(0.05, 0, 0)).getAsDouble(), 1.0e-6);
  }

  @Test
  void offThePathItIsEmpty() {
    assertTrue(toEntry(STRAIGHT, new Vector(5.0, 64.5, 2.0), FORWARD).isEmpty());
  }

  @Test
  void aPathThatMissesTheAnchorIsEmpty() {
    assertTrue(
        AutoBlockApproach.toAnchorEntry(
                STRAIGHT, RAIL, at(5.0), FORWARD, new RailBlockPos(100, 64, 0))
            .isEmpty());
  }

  @Test
  void anUnknownDirectionIsEmpty() {
    assertTrue(toEntry(STRAIGHT, at(5.0), new Vector(0, 0, 1)).isEmpty());
    assertTrue(toEntry(STRAIGHT, at(5.0), new Vector(0, 0, 0)).isEmpty());
    assertTrue(toEntry(STRAIGHT, at(5.0), null).isEmpty());
  }
}
