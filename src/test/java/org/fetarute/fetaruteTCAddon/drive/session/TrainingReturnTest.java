package org.fetarute.fetaruteTCAddon.drive.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.events.seat.MemberBeforeSeatExitEvent;
import java.util.Optional;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("训练车安全下车")
class TrainingReturnTest {
  private final TrainingReturn returns = new TrainingReturn();
  private final World world = mock(World.class);

  private Location spot(int x) {
    Location point = mock(Location.class);
    when(point.getWorld()).thenReturn(world);
    when(point.isWorldLoaded()).thenReturn(true);
    when(point.getBlockX()).thenReturn(x);
    when(point.getBlockY()).thenReturn(64);
    when(world.getMaxHeight()).thenReturn(320);
    when(world.isChunkLoaded(x >> 4, 0)).thenReturn(true);
    Block ground = mock(Block.class);
    Block space = mock(Block.class);
    Material stone = mock(Material.class);
    Material air = mock(Material.class);
    when(stone.isSolid()).thenReturn(true);
    when(air.isAir()).thenReturn(true);
    when(ground.getType()).thenReturn(stone);
    when(space.getType()).thenReturn(air);
    when(space.isPassable()).thenReturn(true);
    when(world.getBlockAt(x, 63, 0)).thenReturn(ground);
    when(world.getBlockAt(x, 64, 0)).thenReturn(space);
    when(world.getBlockAt(x, 65, 0)).thenReturn(space);
    return point;
  }

  @Test
  @DisplayName("首站前超时也能回到车库，车库不可用才改送站台或出生点")
  void preferDepotAndCheckItAgain() {
    Optional<Location> depot = Optional.of(spot(16));
    Optional<Location> platform = Optional.of(spot(32));
    Location spawn = spot(48);
    when(world.getSpawnLocation()).thenReturn(spawn);
    assertEquals(depot, TrainingReturn.target(depot, Optional.empty(), world));
    assertEquals(depot, TrainingReturn.target(depot, platform, world));
    when(world.isChunkLoaded(1, 0)).thenReturn(false);
    assertEquals(platform, TrainingReturn.target(depot, platform, world));
    assertEquals(Optional.of(spawn), TrainingReturn.target(depot, Optional.empty(), world));
  }

  @Test
  @DisplayName("车库旁强制回收时同步设置延迟出口，取消后和正常离座时不串用")
  void delayedSeatCorrectionUsesReturnPointOnlyDuringTeleport() {
    Player rider = mock(Player.class);
    Location target = new Location(world, 2.5, 64, 0.5);
    var event = mock(MemberBeforeSeatExitEvent.class);
    when(event.getEntity()).thenReturn(rider);
    when(rider.teleport(target))
        .thenAnswer(
            call -> {
              returns.onTrainingExit(event);
              return false;
            });
    assertFalse(returns.move(rider, Optional.of(target)));
    verify(event).setExitPosition(target, true);
    clearInvocations(event);
    returns.onTrainingExit(event);
    verify(event, never()).setExitPosition(any(), anyBoolean());
    when(event.isSeatChange()).thenReturn(true);
    assertFalse(returns.move(rider, Optional.of(target)));
    verify(event, never()).setExitPosition(any(), anyBoolean());
  }

  @Test
  @DisplayName("无落脚处或传送被拦截均不能强制离座销毁")
  void neverEjectIntoSection() {
    Player rider = mock(Player.class);
    Location target = new Location(world, 2.5, 64, 0.5);
    assertFalse(returns.move(rider, Optional.empty()));
    when(rider.teleport(target)).thenReturn(false, true);
    assertFalse(returns.move(rider, Optional.of(target)));
    assertTrue(returns.move(rider, Optional.of(target)));
    verify(rider, never()).leaveVehicle();
  }
}
