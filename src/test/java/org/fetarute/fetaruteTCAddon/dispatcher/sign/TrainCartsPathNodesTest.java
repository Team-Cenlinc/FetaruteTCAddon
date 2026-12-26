package org.fetarute.fetaruteTCAddon.dispatcher.sign;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.common.BlockLocation;
import com.bergerkiller.bukkit.tc.TrainCarts;
import com.bergerkiller.bukkit.tc.events.SignActionEvent;
import com.bergerkiller.bukkit.tc.pathfinding.PathNode;
import com.bergerkiller.bukkit.tc.pathfinding.PathProvider;
import com.bergerkiller.bukkit.tc.pathfinding.PathWorld;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Optional;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/** 节点牌子要主动通知 TC：TC 的寻路表不会因为放牌就记下名字。 */
class TrainCartsPathNodesTest {

  private static final String NAME = "SURN:S:LAC:1";
  private static final BlockLocation RAIL_LOCATION = new BlockLocation("world", 190, 100, -29);
  private static final BlockLocation ELSEWHERE = new BlockLocation("world", 500, 64, 500);

  private final PathProvider provider = mock(PathProvider.class);
  private final PathWorld pathWorld = mock(PathWorld.class);
  private final World world = mock(World.class);
  private final Block rail = mock(Block.class);

  @BeforeEach
  void setUp() {
    when(provider.getWorld(world)).thenReturn(pathWorld);
    when(world.getName()).thenReturn("world");
    when(world.isChunkLoaded(11, -2)).thenReturn(true);
    when(rail.getWorld()).thenReturn(world);
    when(rail.getX()).thenReturn(190);
    when(rail.getY()).thenReturn(100);
    when(rail.getZ()).thenReturn(-29);
  }

  /** 放牌：TC 接下来要查重名，所以旧登记要在通知之前撤掉。 */
  private void announce(boolean declaredOnOtherRail) {
    TrainCartsPathNodes.announce(
        provider, world, rail, Optional.of(NAME), (node, name) -> declaredOnOtherRail);
  }

  /** 找得到位置的节点：{@code location} 是公开的 final 字段，mock 不会给它赋值。 */
  private static PathNode nodeAt(BlockLocation location) throws ReflectiveOperationException {
    PathNode node = mock(PathNode.class);
    Field field = PathNode.class.getField("location");
    field.setAccessible(true);
    field.set(node, location);
    return node;
  }

  @Test
  void aNewSignSendsTrainCartsToItsRail() {
    announce(false);

    verify(provider).discoverFromRail(RAIL_LOCATION);
  }

  /** 牌子不在轨道上：没有可以通知的位置，连 TC 都不用问。 */
  @Test
  void aSignWithoutRailsAnnouncesNothing() {
    SignActionEvent event = mock(SignActionEvent.class);
    TrainCarts trainCarts = mock(TrainCarts.class);
    when(trainCarts.getPathProvider()).thenReturn(provider);
    when(event.getTrainCarts()).thenReturn(trainCarts);
    when(event.hasRails()).thenReturn(false);

    TrainCartsPathNodes.announce(event, Optional.of(NAME));

    verifyNoInteractions(provider);
  }

  /** 这块牌子改内容前的记录：撤掉重新登记，否则玩家收到“已存在同名目的地”的误报。 */
  @Test
  void theSignsOwnOldRegistrationIsDroppedBeforeItIsFoundAgain() throws Exception {
    PathNode own = nodeAt(RAIL_LOCATION);
    when(pathWorld.getNodeByName(NAME)).thenReturn(own);

    announce(true);

    InOrder order = inOrder(own, provider);
    order.verify(own).rerouteConnected();
    order.verify(provider).discoverFromRail(RAIL_LOCATION);
  }

  /** 别处的旧记录，那里的牌子已经摘了：同样是陈旧的。 */
  @Test
  void aStaleRegistrationElsewhereIsDropped() throws Exception {
    PathNode stale = nodeAt(ELSEWHERE);
    when(pathWorld.getNodeByName(NAME)).thenReturn(stale);

    announce(false);

    verify(stale).rerouteConnected();
  }

  /** 别处还真挂着同名牌子（FTA 不管的 TC 原生牌子）：留着，让 TC 照常提示真正的重名。 */
  @Test
  void aRealDuplicateElsewhereIsLeftForTrainCartsToReport() throws Exception {
    PathNode duplicate = nodeAt(ELSEWHERE);
    when(pathWorld.getNodeByName(NAME)).thenReturn(duplicate);

    announce(true);

    verify(duplicate, never()).rerouteConnected();
    verify(provider).discoverFromRail(RAIL_LOCATION);
  }

  /** 这根轨道上已有节点：TC 见到已登记的轨道就跳过，不撤掉的话新名字永远记不上。 */
  @Test
  void aNodeAlreadyOnTheRailIsFoundAgainSoItPicksUpTheNewName() {
    PathNode onRail = mock(PathNode.class);
    when(pathWorld.getNodeAtRail(rail)).thenReturn(onRail);

    announce(false);

    InOrder order = inOrder(onRail, provider);
    order.verify(onRail).rerouteConnected();
    order.verify(provider).discoverFromRail(RAIL_LOCATION);
  }

  @Test
  void signsAlreadyInTheWorldAreAnnouncedRailByRail() {
    TrainCartsPathNodes.discover(
        provider, world, List.of(new RailBlockPos(190, 100, -29), new RailBlockPos(144, 88, 77)));

    verify(provider).discoverFromRail(RAIL_LOCATION);
    verify(provider).discoverFromRail(new BlockLocation("world", 144, 88, 77));
  }

  /** 问过一次还不认识就不再等它，否则每次发车都要等一轮。 */
  @Test
  void aRailIsOnlyAskedAboutOnce() {
    Block once = mock(Block.class);
    when(once.getWorld()).thenReturn(world);
    when(once.getX()).thenReturn(7001);
    when(once.getY()).thenReturn(64);
    when(once.getZ()).thenReturn(7001);
    BlockLocation location = new BlockLocation("world", 7001, 64, 7001);

    TrainCartsPathNodes.discoverOnce(provider, once);
    TrainCartsPathNodes.discoverOnce(provider, once);

    verify(provider).discoverFromRail(location);
  }

  private static RailNode graphNode(NodeType type, String name, Vector position) {
    RailNode node = mock(RailNode.class);
    when(node.type()).thenReturn(type);
    when(node.trainCartsDestination()).thenReturn(Optional.ofNullable(name));
    when(node.worldPosition()).thenReturn(position);
    return node;
  }

  private void afterGraphBuild(List<RailNode> nodes, List<RailBlockPos> virtualRails) {
    TrainCartsPathNodes.afterGraphBuild(
        provider, world, nodes, virtualRails, node -> Optional.of(RAIL_LOCATION));
  }

  /** 改码后局部重建会保留远端旧节点。不能为了通知 TC 在主线程读未加载区块。 */
  @Test
  void mergedSnapshotSkipsUnloadedRailLookup() {
    var remote = graphNode(NodeType.DEPOT, "OLD:D:HHU:1", new Vector(-513, 73, 128));
    var local = graphNode(NodeType.DEPOT, "NEW:D:HHU:1", new Vector(190, 100, -29));
    TrainCartsPathNodes.afterGraphBuild(
        provider,
        world,
        List.of(remote, local),
        List.of(),
        node -> {
          org.junit.jupiter.api.Assertions.assertSame(local, node);
          return Optional.of(RAIL_LOCATION);
        });
    verify(world).isChunkLoaded(-33, 8);
    verify(provider).discoverFromRail(RAIL_LOCATION);
  }

  /** TC 不认识的节点：实体牌子建图时补上，单独一条线也能进寻路表。 */
  @Test
  void aGraphNodeTrainCartsDoesNotKnowIsAnnounced() {
    afterGraphBuild(
        List.of(graphNode(NodeType.STATION, NAME, new Vector(190, 100, -29))), List.of());

    verify(provider).discoverFromRail(RAIL_LOCATION);
  }

  /** 大路网上 TC 都认识的节点：不能因为建了一次图就全网重寻。图里记的可能是牌子位置，靠近即算。 */
  @Test
  void aGraphNodeTrainCartsAlreadyKnowsIsLeftAlone() throws Exception {
    PathNode known = nodeAt(RAIL_LOCATION);
    when(pathWorld.getNodeByName(NAME)).thenReturn(known);

    afterGraphBuild(
        List.of(graphNode(NodeType.STATION, NAME, new Vector(190, 98, -29))), List.of());

    verify(known, never()).rerouteConnected();
    verify(provider, never()).discoverFromRail(any());
  }

  /** TC 记的位置已不对（节点搬走了）：撤掉旧的，在新位置登记。 */
  @Test
  void aGraphNodeThatMovedIsRegisteredAgain() throws Exception {
    PathNode old = nodeAt(ELSEWHERE);
    when(pathWorld.getNodeByName(NAME)).thenReturn(old);

    afterGraphBuild(
        List.of(graphNode(NodeType.STATION, NAME, new Vector(190, 100, -29))), List.of());

    InOrder order = inOrder(old, provider);
    order.verify(old).rerouteConnected();
    order.verify(provider).discoverFromRail(RAIL_LOCATION);
  }

  /** TCC 节点图里记的就是轨道，差一格也是搬过了。 */
  @Test
  void aVirtualNodeOffByOneBlockHasMoved() throws Exception {
    RailBlockPos virtual = new RailBlockPos(190, 100, -29);
    PathNode old = nodeAt(new BlockLocation("world", 190, 100, -30));
    when(pathWorld.getNodeByName(NAME)).thenReturn(old);

    afterGraphBuild(
        List.of(graphNode(NodeType.STATION, NAME, new Vector(190, 100, -29))), List.of(virtual));

    verify(old).rerouteConnected();
  }

  /** 改轨后 TC 存的接口名可能指向别的接口：已登记的 TCC 节点重新寻路。 */
  @Test
  void knownVirtualRailsAreRoutedAgain() {
    PathNode known = mock(PathNode.class);
    when(pathWorld.getNodeAtRail(RAIL_LOCATION)).thenReturn(known);

    afterGraphBuild(List.of(), List.of(new RailBlockPos(190, 100, -29)));

    verify(known).rerouteConnected();
  }

  @Test
  void unknownVirtualRailsAreAnnounced() {
    afterGraphBuild(List.of(), List.of(new RailBlockPos(190, 100, -29)));

    verify(provider).discoverFromRail(RAIL_LOCATION);
  }

  /** 道岔节点的目的地字段存的是标记，传送门和自动闭塞点也不是 TC 的目的地。 */
  @Test
  void nodesThatAreNotDestinationsAreSkipped() {
    afterGraphBuild(
        List.of(
            graphNode(NodeType.SWITCHER, "marker", new Vector(1, 64, 1)),
            graphNode(NodeType.PORTAL, "portal", new Vector(2, 64, 2)),
            graphNode(NodeType.AUTO_BLOCK, "auto", new Vector(3, 64, 3))),
        List.of());

    verify(provider, never()).discoverFromRail(any());
  }
}
