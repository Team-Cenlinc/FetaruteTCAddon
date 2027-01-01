package org.fetarute.fetaruteTCAddon.drive.driver.task;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

import java.util.Optional;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("前往接车的落脚处")
class PickupSpotTest {

  @Test
  @DisplayName("优先车头侧面两格，不落在轨道方向上")
  void prefersTheSideOfTheHeadCar() {
    Optional<Vector> spot =
        PickupSpot.find(
            new Vector(10.5, 64.0, 20.5), new Vector(1.0, 0.0, 0.0), (x, y, z) -> y == 64);

    assertTrue(spot.isPresent());
    assertEquals(10.5, spot.get().getX(), 1.0e-9);
    assertEquals(64.0, spot.get().getY(), 1.0e-9);
    assertEquals(2.0, Math.abs(spot.get().getZ() - 20.5), 1.0e-9);
  }

  @Test
  @DisplayName("站台在哪一侧已知时只在那一侧找：另一侧（轨道边）站得住也不去")
  void onlyThePlatformSide() {
    // 两侧都站得住；站台在 +z 一侧。
    Optional<Vector> spot =
        PickupSpot.findOnSide(
            new Vector(10.5, 64.0, 20.5), new Vector(0.0, 0.0, 1.0), (x, y, z) -> y == 64);

    assertEquals(new Vector(10.5, 64.0, 22.5), spot.orElseThrow());
    assertTrue(
        PickupSpot.findOnSide(
                new Vector(10.5, 64.0, 20.5), new Vector(0.0, 0.0, 1.0), (x, y, z) -> z < 20)
            .isEmpty(),
        "这一侧站不住时为空，由调用方退回两侧都试");
    assertTrue(
        PickupSpot.findOnSide(new Vector(0, 64, 0), null, (x, y, z) -> true).isEmpty(),
        "不知道站台在哪一侧时为空");
  }

  @Test
  @DisplayName("同一高度站不住时上下各试一格")
  void triesOneBlockUpAndDown() {
    Optional<Vector> spot =
        PickupSpot.find(
            new Vector(0.5, 64.0, 0.5), new Vector(0.0, 0.0, 1.0), (x, y, z) -> y == 65 && x < 0);

    assertEquals(new Vector(-1.5, 65.0, 0.5), spot.orElseThrow());
  }

  @Test
  @DisplayName("走向不明时四个方向都试；都站不住时为空")
  void unknownTravelTriesAllFourDirectionsAndMayFail() {
    assertTrue(
        PickupSpot.find(new Vector(0.5, 64.0, 0.5), null, (x, y, z) -> z < -1 && y == 64)
            .isPresent());
    assertTrue(
        PickupSpot.find(new Vector(0.5, 64.0, 0.5), new Vector(), (x, y, z) -> false).isEmpty());
  }

  /** 牌子和轨道都允许玩家穿过，只有实心站台面上连续两格空气才能站人。 */
  @Test
  void findsAirAboveStationSignAndChecksAgain() {
    World world = mock(World.class);
    when(world.getMaxHeight()).thenReturn(320);
    when(world.isChunkLoaded(0, 0)).thenReturn(true);
    Block sign = mock(Block.class);
    Block ground = mock(Block.class);
    Block air = mock(Block.class);
    Material stone = mock(Material.class);
    when(stone.isSolid()).thenReturn(true);
    when(ground.getType()).thenReturn(stone);
    Material wallSign = mock(Material.class);
    when(sign.getType()).thenReturn(wallSign);
    when(sign.isPassable()).thenReturn(true);
    Material empty = mock(Material.class);
    when(empty.isAir()).thenReturn(true);
    when(air.getType()).thenReturn(empty);
    when(world.getBlockAt(1, 62, 1)).thenReturn(ground);
    when(world.getBlockAt(1, 63, 1)).thenReturn(sign);
    when(world.getBlockAt(1, 64, 1)).thenReturn(ground);
    when(world.getBlockAt(1, 65, 1)).thenReturn(air);
    when(world.getBlockAt(1, 66, 1)).thenReturn(air);
    Location anchor = mock(Location.class);
    when(anchor.getWorld()).thenReturn(world);
    when(anchor.isWorldLoaded()).thenReturn(true);
    when(anchor.getBlockX()).thenReturn(1);
    when(anchor.getBlockZ()).thenReturn(1);
    when(anchor.getBlockY()).thenReturn(63);
    when(anchor.getYaw()).thenReturn(92f);
    assertEquals(
        new Location(world, 1.5, 65, 1.5, 92f, 0), PickupSpot.station(anchor).orElseThrow());
    when(world.getBlockAt(1, 66, 1)).thenReturn(sign);
    assertTrue(PickupSpot.station(anchor).isEmpty());
    when(world.isChunkLoaded(0, 0)).thenReturn(false);
    assertTrue(PickupSpot.station(anchor).isEmpty());
    verify(world, never()).getChunkAt(anyInt(), anyInt());
  }
}
