package org.fetarute.fetaruteTCAddon.dispatcher.graph.sync;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.junit.jupiter.api.Test;

/** 普通轨和支撑方块走相同的施工保护，最终被取消的事件不得污染图快照。 */
class RailEditListenerTest {
  private final RailGraphService graphs = mock(RailGraphService.class);
  private final RailNodeIncrementalSync sync = mock(RailNodeIncrementalSync.class);
  private final World world = mock(World.class);
  private final Player player = mock(Player.class);
  private final Block track = mock(Block.class);
  private final RailFootprintCell cell = new RailFootprintCell(0, 64, 0);
  private final LocaleManager locale = mock(LocaleManager.class);

  RailEditListenerTest() {
    when(world.getUID()).thenReturn(UUID.randomUUID());
    when(world.getMaxHeight()).thenReturn(320);
    when(track.getWorld()).thenReturn(world);
    when(track.getY()).thenReturn(64);
    when(track.getType()).thenReturn(Material.POWERED_RAIL);
    when(graphs.placementOf(eq(world.getUID()), any()))
        .thenReturn(RailGraphService.CellPlacement.OFF_GRAPH);
    when(graphs.placementOf(world.getUID(), cell))
        .thenReturn(RailGraphService.CellPlacement.INDEXED);
  }

  @Test
  void supportBreakUsesRailPositionAndRespectsCancellation() {
    var support = mock(Block.class);
    when(support.getType()).thenReturn(Material.STONE);
    when(support.getWorld()).thenReturn(world);
    when(support.getY()).thenReturn(63);
    when(support.getRelative(BlockFace.UP)).thenReturn(track);
    var listener =
        new RailEditListener(
            graphs, sync, (w, cells) -> !cells.contains(cell), ignored -> {}, locale);
    var event = new BlockBreakEvent(support, player);
    listener.breaking(event);
    assertTrue(event.isCancelled());
    listener.broken(event);
    verifyNoInteractions(sync);
    event.setCancelled(false);
    listener.broken(event);
    verify(sync).markTrackEdited(eq(world), eq(Set.of(cell)), any());
  }

  @Test
  void replacingRailProtectsAdjacentSlopeAndDoesNotRecordDeniedPlace() {
    when(track.getType()).thenReturn(Material.STONE);
    var prior = mock(BlockState.class);
    when(prior.getType()).thenReturn(Material.RAIL);
    var slope = new RailFootprintCell(-1, 65, 0);
    when(graphs.placementOf(world.getUID(), slope))
        .thenReturn(RailGraphService.CellPlacement.INDEXED);
    var listener =
        new RailEditListener(
            graphs, sync, (w, cells) -> !cells.contains(slope), ignored -> {}, locale);
    var event = mock(BlockPlaceEvent.class);
    when(event.getBlock()).thenReturn(track);
    when(event.getBlockReplacedState()).thenReturn(prior);
    when(event.getPlayer()).thenReturn(player);
    listener.placing(event);
    verify(event).setCancelled(true);
    listener.placed(event);
    verifyNoInteractions(sync);
  }
}
