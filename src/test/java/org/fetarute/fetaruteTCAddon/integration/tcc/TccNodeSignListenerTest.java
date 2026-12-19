package org.fetarute.fetaruteTCAddon.integration.tcc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.coasters.events.CoasterAfterChangeNodeEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterDeleteNodeEvent;
import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import com.bergerkiller.bukkit.common.bases.IntVector3;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeStorageSynchronizer;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignTextParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TccNodeSignListenerTest {

  private static final SignNodeDefinition DEFINITION =
      SignTextParser.parseWaypointLike("SURN:PTK:GPT:1:00", NodeType.WAYPOINT).orElseThrow();

  private final SignNodeRegistry registry = new SignNodeRegistry();
  private final SignNodeStorageSynchronizer storage = mock(SignNodeStorageSynchronizer.class);
  private final List<Runnable> nextTick = new ArrayList<>();
  private final List<NodeId> asked = new ArrayList<>();
  private boolean onRail;

  private World world;
  private Block rail;
  private TrackNode node;
  private TccNodeSignListener listener;

  @BeforeEach
  void setUp() {
    world = mock(World.class);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    when(world.getName()).thenReturn("world");
    when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
    Location location = mock(Location.class);
    when(location.getWorld()).thenReturn(world);
    when(location.getBlockX()).thenReturn(1);
    when(location.getBlockY()).thenReturn(64);
    when(location.getBlockZ()).thenReturn(2);
    rail = mock(Block.class);
    when(rail.getLocation()).thenReturn(location);
    when(rail.getWorld()).thenReturn(world);
    when(rail.getX()).thenReturn(1);
    when(rail.getY()).thenReturn(64);
    when(rail.getZ()).thenReturn(2);
    when(world.getBlockAt(1, 64, 2)).thenReturn(rail);
    node = mock(TrackNode.class);
    when(node.getBukkitWorld()).thenReturn(world);
    when(node.getRailBlock(true)).thenReturn(new IntVector3(1, 64, 2));
    listener =
        new TccNodeSignListener(
            registry,
            storage,
            (block, id) -> {
              asked.add(id);
              return onRail;
            },
            nextTick::add,
            message -> {});
  }

  private CoasterAfterChangeNodeEvent changed() {
    CoasterAfterChangeNodeEvent event = mock(CoasterAfterChangeNodeEvent.class);
    when(event.getNode()).thenReturn(node);
    return event;
  }

  /** 摘牌：TCC 不触发 destroy，下一 tick 核对后清掉注册表与库里的记录。 */
  @Test
  void removedSignClearsTheRegistration() {
    registry.put(rail, DEFINITION);

    listener.onNodeChanged(changed());
    assertTrue(registry.get(rail).isPresent(), "当 tick 不动：事件还在 TCC 改牌流程中间");
    nextTick.forEach(Runnable::run);

    assertTrue(registry.get(rail).isEmpty());
    verify(storage).delete(rail, DEFINITION);
    assertEquals(List.of(DEFINITION.nodeId()), asked);
  }

  /** 删节点同样清理。 */
  @Test
  void deletedNodeClearsTheRegistration() {
    registry.put(rail, DEFINITION);
    CoasterDeleteNodeEvent event = mock(CoasterDeleteNodeEvent.class);
    when(event.getNode()).thenReturn(node);

    listener.onNodeDeleted(event);
    nextTick.forEach(Runnable::run);

    assertTrue(registry.get(rail).isEmpty());
    verify(storage).delete(rail, DEFINITION);
  }

  /** 改的是别的东西（拖节点、加别的牌子）：牌子还在就不动。 */
  @Test
  void signStillThereIsKept() {
    registry.put(rail, DEFINITION);
    onRail = true;

    listener.onNodeChanged(changed());
    nextTick.forEach(Runnable::run);

    assertTrue(registry.get(rail).isPresent());
    verify(storage, never()).delete(any(), any());
  }

  /** 这一格没有注册记录：连核对都不排。 */
  @Test
  void nothingScheduledWithoutARegistration() {
    listener.onNodeChanged(changed());

    assertTrue(nextTick.isEmpty());
  }

  /** 区块没加载：不为清理加载区块。 */
  @Test
  void unloadedChunkIsLeftAlone() {
    registry.put(rail, DEFINITION);
    when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(false);

    listener.onNodeChanged(changed());

    assertTrue(nextTick.isEmpty());
    assertTrue(registry.get(rail).isPresent());
  }
}
