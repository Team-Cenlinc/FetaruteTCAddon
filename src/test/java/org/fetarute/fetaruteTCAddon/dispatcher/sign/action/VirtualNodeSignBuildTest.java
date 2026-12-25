package org.fetarute.fetaruteTCAddon.dispatcher.sign.action;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.common.BlockLocation;
import com.bergerkiller.bukkit.tc.TrainCarts;
import com.bergerkiller.bukkit.tc.events.SignActionEvent;
import com.bergerkiller.bukkit.tc.events.SignChangeActionEvent;
import com.bergerkiller.bukkit.tc.pathfinding.PathProvider;
import com.bergerkiller.bukkit.tc.pathfinding.PathWorld;
import com.bergerkiller.bukkit.tc.rails.RailLookup.TrackedSign;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeStorageSynchronizer;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignTextParser;
import org.junit.jupiter.api.Test;

/** TCC 节点牌子没有牌子方块，按轨道方块注册：同一格的旧记录要分清是换了内容还是别的节点。 */
class VirtualNodeSignBuildTest {

  private static final String OLD_ID = "SURN:PTK:GPT:1:00";
  private static final String NEW_ID = "SURN:PTK:GPT:1:01";

  private final SignNodeRegistry registry = new SignNodeRegistry();
  private final SignNodeStorageSynchronizer storage = mock(SignNodeStorageSynchronizer.class);

  /** 查轨道的结果由测试给定，不碰 TrainCarts。 */
  private final class Action extends AbstractNodeSignAction {
    boolean onRail;
    java.util.Set<NodeId> onRailIds = java.util.Set.of();
    Optional<SignNodeDefinition> parsedOverride = Optional.empty();

    Action() {
      super(
          "waypoint",
          VirtualNodeSignBuildTest.this.registry,
          NodeType.WAYPOINT,
          message -> {},
          null,
          storage);
    }

    @Override
    boolean signOnRail(Block rail, NodeId nodeId) {
      return onRail || onRailIds.contains(nodeId);
    }

    @Override
    boolean virtualSignOnRail(Block rail, NodeId nodeId) {
      return onRail || onRailIds.contains(nodeId);
    }

    @Override
    protected Optional<SignNodeDefinition> parseDefinition(SignActionEvent info) {
      return parsedOverride.isPresent() ? parsedOverride : super.parseDefinition(info);
    }
  }

  private static SignNodeDefinition definition(String id) {
    return SignTextParser.parseWaypointLike(id, NodeType.WAYPOINT).orElseThrow();
  }

  private static SignChangeActionEvent event(Block block, String id, boolean realSign) {
    TrackedSign tracked = mock(TrackedSign.class);
    when(tracked.isRealSign()).thenReturn(realSign);
    SignChangeActionEvent event = mock(SignChangeActionEvent.class);
    when(event.isTrainSign()).thenReturn(true);
    when(event.isCartSign()).thenReturn(true);
    when(event.getLine(2)).thenReturn(id);
    when(event.getBlock()).thenReturn(block);
    when(event.getTrackedSign()).thenReturn(tracked);
    return event;
  }

  /** 代建实体牌和虚拟牌都只登记牌面节点，建牌人不必提供公司身份，运营商也无需预先建档。 */
  @Test
  void registeringNodeTextDoesNotRequireBuilderIdentity() {
    var action = new Action();
    var player = mock(Player.class);
    var world = world();
    for (boolean real : new boolean[] {true, false}) {
      var rail = block(world, real ? 1 : 2, 64, 2);
      String id = real ? "UNREGISTERED:X:Y:1:01" : "UNREGISTERED:X:Y:1:02";
      var sign = event(rail, id, real);
      when(sign.getPlayer()).thenReturn(player);
      assertTrue(action.build(sign));
      verify(sign, never()).setCancelled(true);
      assertEquals(definition(id), registry.get(rail).orElseThrow());
      verify(storage).upsert(rail, definition(id));
    }
    verify(player, never()).getUniqueId();
  }

  /** 节点牌子换了 ID：旧记录清掉，新 ID 注册上，不能悄悄跳过。 */
  @Test
  void replacedVirtualSignRegistersTheNewId() {
    Block rail = block(world(), 1, 64, 2);
    registry.put(rail, definition(OLD_ID));
    SignChangeActionEvent event = event(rail, NEW_ID, false);

    new Action().build(event);

    verify(event, never()).setCancelled(true);
    assertEquals(NEW_ID, registry.get(rail).orElseThrow().nodeId().value());
    verify(storage).delete(rail, definition(OLD_ID));
    verify(storage).upsert(rail, definition(NEW_ID));
  }

  /** 这一格还挂着别的节点：注册表一格存不下两个，明确拒绝，旧记录原样留着。 */
  @Test
  void anotherNodeOnTheSameRailBlockIsRefused() {
    Block rail = block(world(), 1, 64, 2);
    registry.put(rail, definition(OLD_ID));
    SignChangeActionEvent event = event(rail, NEW_ID, false);
    Action action = new Action();
    action.onRail = true;

    assertTrue(action.build(event));

    verify(event).setCancelled(true);
    assertEquals(OLD_ID, registry.get(rail).orElseThrow().nodeId().value());
    verify(storage, never()).delete(any(), any());
    verify(storage, never()).upsert(any(), any());
  }

  /** 换成的新 ID 在别处已有：建牌被拒、牌子会退回原样，所以旧记录必须还在。 */
  @Test
  void replacementRefusedByAConflictKeepsTheOldRegistration() {
    World world = loadedWorld();
    Block rail = block(world, 1, 64, 2);
    registry.put(rail, definition(OLD_ID));
    Block other = block(world, 9, 64, 9);
    when(other.getState()).thenReturn(mock(BlockState.class));
    when(world.getBlockAt(9, 64, 9)).thenReturn(other);
    registry.put(other, definition(NEW_ID));
    SignChangeActionEvent event = event(rail, NEW_ID, false);
    Action action = new Action();
    // 旧 ID 已不在这一格，新 ID 还挂在别处
    action.onRailIds = java.util.Set.of(NodeId.of(NEW_ID));

    action.build(event);

    verify(event).setCancelled(true);
    assertEquals(OLD_ID, registry.get(rail).orElseThrow().nodeId().value());
    assertEquals(NEW_ID, registry.get(other).orElseThrow().nodeId().value());
    verify(storage, never()).delete(any(), any());
  }

  /** 同一节点只改了内容：直接覆盖，不算拆了又建。 */
  @Test
  void sameNodeWithNewContentOverwritesWithoutDeleting() {
    Block rail = block(world(), 1, 64, 2);
    registry.put(rail, definition(OLD_ID));
    SignNodeDefinition withDoor = definition(OLD_ID).withDoorDirection(Optional.of("NORTH"));
    Action action = new Action();
    action.parsedOverride = Optional.of(withDoor);
    SignChangeActionEvent event = event(rail, OLD_ID, false);

    action.build(event);

    verify(event, never()).setCancelled(true);
    assertEquals(withDoor, registry.get(rail).orElseThrow());
    verify(storage, never()).delete(any(), any());
    verify(storage).upsert(rail, withDoor);
  }

  /** 内容没变（TC 重新加载牌子）、真实牌子：照旧跳过。 */
  @Test
  void unchangedOrRealSignsAreStillSkipped() {
    Block rail = block(world(), 1, 64, 2);
    registry.put(rail, definition(OLD_ID));
    Action action = new Action();

    action.build(event(rail, OLD_ID, false));
    action.build(event(rail, NEW_ID, true));

    assertEquals(OLD_ID, registry.get(rail).orElseThrow().nodeId().value());
    verify(storage, never()).upsert(any(), any());
    verify(storage, never()).delete(any(), any());
  }

  /** 别处建同 ID：旧位置是 TCC 节点牌子时那里本来就没有牌子方块，不能当成已拆，重复 ID 要拦下。 */
  @Test
  void duplicateOfAVirtualSignIsARealConflict() {
    World world = loadedWorld();
    Block rail = block(world, 1, 64, 2);
    when(rail.getState()).thenReturn(mock(BlockState.class));
    when(world.getBlockAt(1, 64, 2)).thenReturn(rail);
    registry.put(rail, definition(OLD_ID));
    Action action = new Action();
    action.onRail = true;
    Block elsewhere = block(world, 9, 64, 9);
    SignChangeActionEvent event = event(elsewhere, OLD_ID, true);

    action.build(event);

    verify(event).setCancelled(true);
    assertTrue(registry.get(rail).isPresent());
    assertTrue(registry.get(elsewhere).isEmpty());
    verify(storage, never()).delete(any(), any());
  }

  /** 旧位置的虚拟牌子确实没了：才按陈旧记录清掉，新牌子注册上。 */
  @Test
  void staleVirtualRegistrationIsStillRepaired() {
    World world = loadedWorld();
    Block fallback = block(world, 0, 64, 0);
    when(fallback.getState()).thenReturn(mock(BlockState.class));
    when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenReturn(fallback);
    Block rail = block(world, 1, 64, 2);
    when(rail.getState()).thenReturn(mock(BlockState.class));
    when(world.getBlockAt(1, 64, 2)).thenReturn(rail);
    registry.put(rail, definition(OLD_ID));
    Block elsewhere = block(world, 9, 64, 9);
    SignChangeActionEvent event = event(elsewhere, OLD_ID, true);

    new Action().build(event);

    verify(event, never()).setCancelled(true);
    assertTrue(registry.get(rail).isEmpty());
    assertTrue(registry.get(elsewhere).isPresent());
    verify(storage).delete(rail, definition(OLD_ID));
  }

  /** 注册成功才通知 TC：TC 的寻路表不会因为放牌就记下名字。 */
  @Test
  void aRegisteredNodeIsAnnouncedToTrainCarts() {
    Block rail = block(world(), 1, 64, 2);
    SignChangeActionEvent event = event(rail, NEW_ID, false);
    PathProvider provider = onRails(event, rail);

    new Action().build(event);

    verify(provider).discoverFromRail(new BlockLocation("world", 1, 64, 2));
  }

  @Test
  void aRefusedNodeIsNotAnnounced() {
    Block rail = block(world(), 1, 64, 2);
    registry.put(rail, definition(OLD_ID));
    SignChangeActionEvent event = event(rail, NEW_ID, false);
    PathProvider provider = onRails(event, rail);
    Action action = new Action();
    action.onRail = true;

    action.build(event);

    verify(provider, never()).discoverFromRail(any());
  }

  /** 实体牌子放牌不通知：TC 会沿连通的路网逐级重寻，每放一块来一遍太贵，建图后统一处理。 */
  @Test
  void aRealSignIsNotAnnouncedWhenPlaced() {
    Block rail = block(world(), 1, 64, 2);
    SignChangeActionEvent event = event(rail, NEW_ID, true);
    PathProvider provider = onRails(event, rail);

    new Action().build(event);

    assertEquals(NEW_ID, registry.get(rail).orElseThrow().nodeId().value());
    verify(provider, never()).discoverFromRail(any());
  }

  /** 玩家重建定义没变的 TCC 牌子（改第四行）：TC 认识这个名字，不重新登记就误报同名。 */
  @Test
  void anUnchangedVirtualSignRebuiltByAPlayerIsAnnouncedAgain() {
    Block rail = block(world(), 1, 64, 2);
    registry.put(rail, definition(OLD_ID));
    SignChangeActionEvent event = event(rail, OLD_ID, false);
    when(event.getPlayer()).thenReturn(mock(Player.class));
    PathProvider provider = onRails(event, rail);

    new Action().build(event);

    verify(provider).discoverFromRail(new BlockLocation("world", 1, 64, 2));
    verify(storage, never()).upsert(any(), any());
  }

  /** 没有玩家在看，也就没有误报可防，不值得让 TC 重走路网。 */
  @Test
  void anUnchangedSignWithoutAPlayerIsNotAnnounced() {
    Block rail = block(world(), 1, 64, 2);
    registry.put(rail, definition(OLD_ID));
    SignChangeActionEvent event = event(rail, OLD_ID, false);
    PathProvider provider = onRails(event, rail);

    new Action().build(event);

    verify(provider, never()).discoverFromRail(any());
  }

  /** 这一格挂着别的节点、建牌被拒：不是同一块牌子，不能动 TC 的登记。 */
  @Test
  void aRefusedReplacementByAPlayerIsNotAnnounced() {
    Block rail = block(world(), 1, 64, 2);
    registry.put(rail, definition(OLD_ID));
    SignChangeActionEvent event = event(rail, NEW_ID, false);
    when(event.getPlayer()).thenReturn(mock(Player.class));
    PathProvider provider = onRails(event, rail);
    Action action = new Action();
    action.onRail = true;

    action.build(event);

    verify(provider, never()).discoverFromRail(any());
  }

  private static PathProvider onRails(SignChangeActionEvent event, Block rail) {
    World world = rail.getWorld();
    PathWorld pathWorld = mock(PathWorld.class);
    PathProvider provider = mock(PathProvider.class);
    when(provider.getWorld(world)).thenReturn(pathWorld);
    TrainCarts trainCarts = mock(TrainCarts.class);
    when(trainCarts.getPathProvider()).thenReturn(provider);
    when(event.hasRails()).thenReturn(true);
    when(event.getRails()).thenReturn(rail);
    when(event.getWorld()).thenReturn(world);
    when(event.getTrainCarts()).thenReturn(trainCarts);
    return provider;
  }

  private static World world() {
    World world = mock(World.class);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    when(world.getName()).thenReturn("world");
    return world;
  }

  private static World loadedWorld() {
    World world = world();
    when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
    return world;
  }

  private static Block block(World world, int x, int y, int z) {
    Location location = mock(Location.class);
    when(location.getWorld()).thenReturn(world);
    when(location.getBlockX()).thenReturn(x);
    when(location.getBlockY()).thenReturn(y);
    when(location.getBlockZ()).thenReturn(z);
    Block block = mock(Block.class);
    when(block.getLocation()).thenReturn(location);
    when(block.getWorld()).thenReturn(world);
    when(block.getX()).thenReturn(x);
    when(block.getY()).thenReturn(y);
    when(block.getZ()).thenReturn(z);
    return block;
  }
}
