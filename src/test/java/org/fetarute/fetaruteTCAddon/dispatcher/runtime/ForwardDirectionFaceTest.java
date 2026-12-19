package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.bukkit.block.BlockFace;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

/** 车头朝向按轨道切线取十六个水平方位之一，选台把任意水平方位都换算成来车方向。 */
class ForwardDirectionFaceTest {

  @Test
  void cardinalTracksStayCardinal() {
    assertEquals(
        Optional.of(BlockFace.EAST),
        TrainCartsRuntimeHandle.nearestHorizontalFace(new Vector(1.0, 0.0, 0.05)));
    assertEquals(
        Optional.of(BlockFace.NORTH),
        TrainCartsRuntimeHandle.nearestHorizontalFace(new Vector(0.0, 0.3, -1.0)),
        "坡道上只看水平分量");
  }

  @Test
  void diagonalAndArbitraryAnglesAreKept() {
    assertEquals(
        Optional.of(BlockFace.NORTH_EAST),
        TrainCartsRuntimeHandle.nearestHorizontalFace(new Vector(1.0, 0.0, -1.0)));
    // 约 30°（从正东往南偏）：十六方位里最近的是东南偏东
    assertEquals(
        Optional.of(BlockFace.EAST_SOUTH_EAST),
        TrainCartsRuntimeHandle.nearestHorizontalFace(new Vector(0.866, 0.0, 0.5)));
  }

  @Test
  void verticalOrMissingMotionGivesNothing() {
    assertTrue(TrainCartsRuntimeHandle.nearestHorizontalFace(null).isEmpty());
    assertTrue(TrainCartsRuntimeHandle.nearestHorizontalFace(new Vector(0.0, 1.0, 0.0)).isEmpty());
    assertTrue(
        TrainCartsRuntimeHandle.nearestHorizontalFace(new Vector(0.01, 1.0, 0.0)).isEmpty(),
        "几乎竖直");
  }

  @Test
  void anyHorizontalFaceBecomesATravelDirection() {
    Vector east = DynamicPlatformAllocator.blockFaceToVector2d(BlockFace.EAST);
    assertEquals(1.0, east.getX(), 1e-9);
    assertEquals(0.0, east.getZ(), 1e-9);

    Vector northEast = DynamicPlatformAllocator.blockFaceToVector2d(BlockFace.NORTH_EAST);
    assertEquals(Math.sqrt(0.5), northEast.getX(), 1e-9);
    assertEquals(-Math.sqrt(0.5), northEast.getZ(), 1e-9);

    Vector eastSouthEast = DynamicPlatformAllocator.blockFaceToVector2d(BlockFace.EAST_SOUTH_EAST);
    assertEquals(1.0, eastSouthEast.length(), 1e-9);
    assertTrue(eastSouthEast.getX() > eastSouthEast.getZ() && eastSouthEast.getZ() > 0.0);

    assertNull(DynamicPlatformAllocator.blockFaceToVector2d(BlockFace.UP));
    assertNull(DynamicPlatformAllocator.blockFaceToVector2d(BlockFace.SELF));
    assertNull(DynamicPlatformAllocator.blockFaceToVector2d(null));
  }
}
