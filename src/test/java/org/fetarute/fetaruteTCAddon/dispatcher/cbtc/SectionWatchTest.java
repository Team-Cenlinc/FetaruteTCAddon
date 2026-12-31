package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Rail;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.junit.jupiter.api.Test;

/** 只使受影响的观察会话失效，普通供电更新不应视为道岔改线。 */
class SectionWatchTest {
  private final TrainObservations.Budget budget = new TrainObservations.Budget(0, () -> 0);
  private final World world = mock(World.class);
  private final SectionWatch watch = new SectionWatch(world);
  private final RailBlockPos pos = new RailBlockPos(15, 64, 8);

  private Block block(int x) {
    var block = mock(Block.class);
    when(block.getWorld()).thenReturn(world);
    when(block.getX()).thenReturn(x);
    when(block.getY()).thenReturn(64);
    when(block.getZ()).thenReturn(8);
    return block;
  }

  @Test
  void newVehiclesAndTeleportInvalidateOnlyTheLocalFrame() {
    watch.watch(pos);
    var cart = mock(org.bukkit.entity.Minecart.class);
    var create = mock(org.bukkit.event.vehicle.VehicleCreateEvent.class);
    var move = mock(org.bukkit.event.entity.EntityTeleportEvent.class);
    var here = new org.bukkit.Location(world, 15, 64, 8);
    var far = new org.bukkit.Location(world, 200, 64, 8);
    when(create.getVehicle()).thenReturn(cart);
    when(cart.getLocation()).thenReturn(far, here);
    watch.created(create);
    assertEquals(0, watch.membershipVersion());
    watch.created(create);
    assertEquals(1, watch.membershipVersion());
    when(move.getEntity()).thenReturn(cart);
    when(move.getFrom()).thenReturn(far);
    when(move.getTo()).thenReturn(here);
    watch.teleport(move);
    assertEquals(2, watch.membershipVersion());
    var section = new SectionIndex(false);
    section.endpoint(here.toVector());
    watch.observe(section);
    when(move.getTo()).thenReturn(new org.bukkit.Location(world, 28, 64, 8));
    watch.teleport(move);
    assertEquals(3, watch.membershipVersion());
    watch.validate(budget);
    verifyNoInteractions(world);
  }

  @Test
  void localChangesInvalidateBeforeTheNextRead() {
    watch.track(pos, Rail.Shape.EAST_WEST);
    var event = mock(BlockBreakEvent.class);
    var unrelated = block(44);
    var local = block(15);
    when(event.getBlock()).thenReturn(unrelated, local);
    watch.remove(event);
    assertEquals(0, watch.events());
    watch.validate(budget);
    watch.remove(event);
    assertThrows(IllegalStateException.class, () -> watch.validate(budget));
    verify(event, never()).setCancelled(anyBoolean());
    verifyNoInteractions(world);
  }

  @Test
  void signBelowAnIntermediateRailOrOnTheNextChunkInvalidates() {
    for (int x : new int[] {15, 16}) {
      var local = new SectionWatch(world);
      local.track(pos, Rail.Shape.EAST_WEST);
      var sign = block(x);
      when(sign.getY()).thenReturn(62);
      var event = mock(org.bukkit.event.block.SignChangeEvent.class);
      when(event.getBlock()).thenReturn(sign);
      local.sign(event);
      assertThrows(IllegalStateException.class, () -> local.validate(budget));
      assertEquals(1, local.events());
      assertEquals(local.peakNanos(), local.drainEventNanos());
      assertEquals(0, local.drainEventNanos());
      verify(sign, never()).getBlockData();
    }
  }

  @Test
  void unloadingNeighborInvalidatesEvenIfAlreadyReloaded() {
    when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
    watch.guard(pos, 2);
    var event = mock(ChunkUnloadEvent.class);
    var chunk = mock(Chunk.class);
    when(event.getWorld()).thenReturn(world);
    when(event.getChunk()).thenReturn(chunk);
    when(chunk.getX()).thenReturn(1);
    watch.unload(event);
    assertThrows(IllegalStateException.class, () -> watch.validate(budget));
    verify(world, never()).getBlockAt(anyInt(), anyInt(), anyInt());
  }

  @Test
  void unrelatedPhysicsInsideSameChunkDoesNotExhaustTheSectionBudget() {
    watch.track(pos, Rail.Shape.EAST_WEST);
    var event = mock(BlockPhysicsEvent.class);
    var unrelated = block(3);
    when(event.getBlock()).thenReturn(unrelated);
    for (int i = 0; i < 4200; i++) {
      watch.physics(event);
    }
    watch.validate(budget);
    assertEquals(0, watch.events());
    verifyNoInteractions(world);
  }

  @Test
  void repeatedPhysicsInOneColumnStopsObservationWithoutReadingTheWorld() {
    watch.track(pos, Rail.Shape.EAST_WEST);
    var event = mock(BlockPhysicsEvent.class);
    var local = block(15);
    when(event.getBlock()).thenReturn(local);
    for (int i = 0; i < 4200; i++) {
      watch.physics(event);
    }
    assertTrue(watch.events() <= 4096);
    watch.drainEventNanos();
    assertThrows(IllegalStateException.class, () -> watch.validate(budget));
    verifyNoInteractions(world);
  }

  @Test
  void emptySideStillDetectsNewTrackAndRemovedRail() {
    var side = block(15);
    watch.watch(pos);
    when(side.isEmpty()).thenReturn(true);
    assertFalse(watch.shapeChanged(pos, side));
    verify(side, never()).getBlockData();
    when(side.isEmpty()).thenReturn(false);
    var rail = mock(Rail.class);
    when(side.getBlockData()).thenReturn(rail);
    when(rail.getShape()).thenReturn(Rail.Shape.EAST_WEST);
    assertTrue(watch.shapeChanged(pos, side));
    watch.track(pos, Rail.Shape.EAST_WEST);
    assertFalse(watch.shapeChanged(pos, side));
    when(side.isEmpty()).thenReturn(true);
    assertTrue(watch.shapeChanged(pos, side));
  }

  @Test
  void lateReplacementIsRejectedByNextSample() {
    var local = block(15);
    var event = mock(BlockPhysicsEvent.class);
    var rail = mock(Rail.class);
    when(event.getBlock()).thenReturn(local);
    when(local.getBlockData()).thenReturn(rail);
    when(rail.getShape()).thenReturn(Rail.Shape.EAST_WEST);
    when(world.isChunkLoaded(0, 0)).thenReturn(true);
    when(world.getBlockAt(15, 64, 8)).thenReturn(local);
    watch.track(pos, Rail.Shape.EAST_WEST);
    watch.physics(event);
    when(rail.getShape()).thenReturn(Rail.Shape.NORTH_SOUTH);
    assertThrows(IllegalStateException.class, () -> watch.validate(budget));
    assertFalse(watch.unchanged(0));
  }

  @Test
  void physicsOnlyInvalidatesWhenGeometryChanges() {
    watch.track(pos, Rail.Shape.EAST_WEST);
    var event = mock(BlockPhysicsEvent.class);
    var local = block(15);
    var rail = mock(Rail.class);
    when(rail.getShape()).thenReturn(Rail.Shape.EAST_WEST);
    when(local.getBlockData()).thenReturn(rail);
    when(event.getBlock()).thenReturn(local);
    when(world.isChunkLoaded(0, 0)).thenReturn(true);
    when(world.getBlockAt(15, 64, 8)).thenReturn(local);
    watch.physics(event);
    assertThrows(
        TrainObservations.BudgetExceeded.class,
        () -> watch.validate(new TrainObservations.Budget(0, () -> 2_000_000)));
    verify(world, never()).getBlockAt(anyInt(), anyInt(), anyInt());
    assertFalse(watch.verified());
    watch.validate(budget);
    assertTrue(watch.verified());
    assertTrue(watch.unchanged(0));
    when(rail.getShape()).thenReturn(Rail.Shape.NORTH_SOUTH);
    watch.physics(event);
    assertFalse(watch.verified());
    assertFalse(watch.unchanged(0));
    assertThrows(IllegalStateException.class, () -> watch.validate(budget));
  }
}
