package org.fetarute.fetaruteTCAddon.dispatcher.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.bukkit.World;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeOverrideRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.junit.jupiter.api.Test;

/** TCC 改轨封锁：足迹含改动位置的区间（连同整段有名区间）按封锁处理，重建重新走过的位置解封。 */
class RailGraphServiceTrackEditTest {

  private static final UUID WORLD = UUID.randomUUID();
  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
  private static final NodeId A = NodeId.of("A");
  private static final NodeId B = NodeId.of("B");
  private static final NodeId C = NodeId.of("C");
  private static final NodeId D = NodeId.of("D");
  private static final NodeId N1 = NodeId.of("AUTO:world:5:64:0");
  private static final EdgeId AB = EdgeId.undirected(A, B);
  private static final EdgeId CD = EdgeId.undirected(C, D);
  private static final EdgeId A_N1 = EdgeId.undirected(A, N1);
  private static final EdgeId N1_B = EdgeId.undirected(N1, B);

  @Test
  void onlyEdgesWhoseFootprintContainsTheEditAreBlocked() {
    RailGraphService service = serviceWith(twoEdges());

    Set<EdgeId> blocked = service.markTrackEdited(WORLD, Set.of(cell(5)));

    assertEquals(Set.of(AB), blocked);
    assertTrue(service.edgeOverrides(WORLD).get(AB).isBlockedEffective(NOW));
    assertFalse(service.edgeOverrides(WORLD).containsKey(CD));
  }

  @Test
  void blockKeepsTheExistingOverrideFields() {
    RailGraphService service = serviceWith(twoEdges());
    service.putEdgeOverride(speedLimit(AB, 6.0));

    service.markTrackEdited(WORLD, Set.of(cell(5)));

    RailEdgeOverrideRecord record = service.edgeOverrides(WORLD).get(AB);
    assertTrue(record.isBlockedEffective(NOW));
    assertEquals(6.0, record.speedLimitBlocksPerSecond().getAsDouble());
  }

  @Test
  void editInsideANamedSpanBlocksEverySubEdgeAndTheNamedEdge() {
    RailGraphService service = serviceWith(span());

    Set<EdgeId> blocked = service.markTrackEdited(WORLD, Set.of(cell(2)));

    // 子区间供运行时寻路，合成的 A–B 供运维命令与对外 API 按有名区间查封锁。
    assertEquals(Set.of(AB, A_N1, N1_B), blocked);
    assertTrue(service.edgeOverrides(WORLD).get(AB).isBlockedEffective(NOW));
  }

  @Test
  void operatorViewListsANamedSpanOnce() {
    RailGraphService service = serviceWith(span());

    service.markTrackEdited(WORLD, Set.of(cell(2)));

    assertEquals(Set.of(AB), service.trackEditBlockedOperatorEdges(WORLD));
  }

  @Test
  void repeatedEditOfTheSameCellsKeepsCaches() {
    RailGraphService service = serviceWith(twoEdges());
    service.markTrackEdited(WORLD, Set.of(cell(5)));
    long version = service.snapshotVersion();

    service.markTrackEdited(WORLD, Set.of(cell(5)));

    assertEquals(version, service.snapshotVersion(), "TCC 拖动时同一位置会连续触发，不该每次都让下游重算");
  }

  @Test
  void rebuildThatWalkedTheEditUnblocksIt() {
    RailGraphService service = serviceWith(twoEdges());
    service.markTrackEdited(WORLD, Set.of(cell(5)));

    service.resolveTrackEdits(WORLD, Optional.of(twoEdges()));

    assertTrue(service.trackEditBlockedEdges(WORLD).isEmpty());
    assertFalse(service.edgeOverrides(WORLD).containsKey(AB));
  }

  @Test
  void rebuildElsewhereKeepsTheEditBlocked() {
    RailGraphService service = serviceWith(twoEdges());
    service.markTrackEdited(WORLD, Set.of(cell(5)));

    // 本次只重新走了 C–D：A–B 上的改动没被走到，继续封锁。
    service.resolveTrackEdits(WORLD, Optional.of(graph(Map.of(CD, cells(20, 29)), C, D)));

    assertEquals(Set.of(AB), service.trackEditBlockedEdges(WORLD));
  }

  @Test
  void editNoLongerUnderAnyEdgeIsDropped() {
    RailGraphService service = serviceWith(twoEdges());
    service.markTrackEdited(WORLD, Set.of(cell(5)));
    // 局部删除去掉了 A–B：改动处不再封锁任何区间。
    service.putSnapshot(world(), graph(Map.of(CD, cells(20, 29)), C, D), NOW.plusSeconds(1));

    service.resolveTrackEdits(WORLD, Optional.empty());

    // 以后在原处重新铺的轨道不能被这条旧记录误封。
    service.putSnapshot(world(), twoEdges(), NOW.plusSeconds(2));
    assertTrue(service.trackEditBlockedEdges(WORLD).isEmpty());
  }

  @Test
  void resolveWithoutExplorationKeepsEditsStillUnderAnEdge() {
    RailGraphService service = serviceWith(twoEdges());
    service.markTrackEdited(WORLD, Set.of(cell(5)));

    service.resolveTrackEdits(WORLD, Optional.empty());

    assertEquals(Set.of(AB), service.trackEditBlockedEdges(WORLD));
  }

  @Test
  void reactivatingAnotherGraphKeepsUnresolvedEdits() {
    RailGraphService service = serviceWith(twoEdges());
    service.markTrackEdited(WORLD, Set.of(cell(5)));

    service.putSnapshot(world(), twoEdges(), NOW.plusSeconds(1));

    assertEquals(Set.of(AB), service.trackEditBlockedEdges(WORLD));
  }

  @Test
  void graphWithoutCellIndexBlocksNothing() {
    Map<EdgeId, RailEdge> edges = new HashMap<>();
    edges.put(AB, edge(AB));
    RailGraphService service = serviceWith(new SimpleRailGraph(nodes(A, B), edges, Set.of()));

    assertTrue(service.markTrackEdited(WORLD, Set.of(cell(5))).isEmpty());
  }

  private static RailGraphService serviceWith(RailGraph graph) {
    RailGraphService service = new RailGraphService();
    service.putSnapshot(world(), graph, NOW);
    return service;
  }

  /** A–B 占 x=0..9，C–D 占 x=20..29。 */
  private static RailGraph twoEdges() {
    Map<EdgeId, Set<RailFootprintCell>> footprints = new HashMap<>();
    footprints.put(AB, cells(0, 9));
    footprints.put(CD, cells(20, 29));
    return graph(footprints, A, B, C, D);
  }

  /** A–N1–B：A–N1 占 x=0..5，N1–B 占 x=5..9。 */
  private static RailGraph span() {
    Map<EdgeId, Set<RailFootprintCell>> footprints = new HashMap<>();
    footprints.put(A_N1, cells(0, 5));
    footprints.put(N1_B, cells(5, 9));
    Map<NodeId, RailNode> nodes = nodes(A, B);
    nodes.put(
        N1,
        new SignRailNode(
            N1, NodeType.AUTO_BLOCK, new Vector(5, 64, 0), Optional.empty(), Optional.empty()));
    return graph(footprints, nodes);
  }

  private static RailGraph graph(Map<EdgeId, Set<RailFootprintCell>> footprints, NodeId... ids) {
    return graph(footprints, nodes(ids));
  }

  private static RailGraph graph(
      Map<EdgeId, Set<RailFootprintCell>> footprints, Map<NodeId, RailNode> nodes) {
    Map<EdgeId, RailEdge> edges = new HashMap<>();
    Map<EdgeId, RailEdgeFootprint> byEdge = new HashMap<>();
    footprints.forEach(
        (id, cells) -> {
          edges.put(id, edge(id));
          byEdge.put(
              id, new RailEdgeFootprint(RailEdgeFootprint.CURRENT_FORMAT_VERSION, true, cells));
        });
    return new SimpleRailGraph(
        nodes, edges, Set.of(), RailInterlockingState.from(WORLD, edges.keySet(), byEdge));
  }

  private static Map<NodeId, RailNode> nodes(NodeId... ids) {
    Map<NodeId, RailNode> nodes = new HashMap<>();
    for (NodeId id : ids) {
      nodes.put(
          id,
          new SignRailNode(
              id, NodeType.WAYPOINT, new Vector(0, 64, 0), Optional.empty(), Optional.empty()));
    }
    return nodes;
  }

  private static RailEdge edge(EdgeId id) {
    return new RailEdge(id, id.a(), id.b(), 10, 0.0, true, Optional.empty());
  }

  private static Set<RailFootprintCell> cells(int fromX, int toX) {
    Set<RailFootprintCell> cells = new TreeSet<>();
    for (int x = fromX; x <= toX; x++) {
      cells.add(cell(x));
    }
    return cells;
  }

  private static RailFootprintCell cell(int x) {
    return new RailFootprintCell(x, 64, 0);
  }

  private static World world() {
    World world = mock(World.class);
    when(world.getUID()).thenReturn(WORLD);
    when(world.getName()).thenReturn("world");
    return world;
  }

  private static RailEdgeOverrideRecord speedLimit(EdgeId edgeId, double speed) {
    return new RailEdgeOverrideRecord(
        WORLD,
        edgeId,
        OptionalDouble.of(speed),
        OptionalDouble.empty(),
        Optional.empty(),
        false,
        Optional.empty(),
        NOW);
  }
}
