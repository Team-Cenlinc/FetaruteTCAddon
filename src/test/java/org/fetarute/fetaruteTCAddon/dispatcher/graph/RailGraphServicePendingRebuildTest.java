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
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService.CellPlacement;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeOverrideRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.junit.jupiter.api.Test;

/** 待重建的位置：足迹含它的区间（连同整段有名区间）按封锁处理，重建重新走过、牌子放回原处或与图无关时解封。 */
class RailGraphServicePendingRebuildTest {

  private static final UUID WORLD = UUID.randomUUID();
  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
  private static final NodeId A = NodeId.of("A");
  private static final NodeId B = NodeId.of("B");
  private static final NodeId C = NodeId.of("C");
  private static final NodeId D = NodeId.of("D");
  private static final NodeId E = NodeId.of("E");
  private static final NodeId F = NodeId.of("F");
  private static final NodeId N1 = NodeId.of("AUTO:world:5:64:0");
  private static final EdgeId AB = EdgeId.undirected(A, B);
  private static final EdgeId CD = EdgeId.undirected(C, D);
  private static final EdgeId EF = EdgeId.undirected(E, F);
  private static final EdgeId A_N1 = EdgeId.undirected(A, N1);
  private static final EdgeId N1_B = EdgeId.undirected(N1, B);

  @Test
  void onlyEdgesWhoseFootprintContainsTheCellAreBlocked() {
    RailGraphService service = serviceWith(twoEdges());

    assertTrue(service.markPendingRebuild(WORLD, Set.of(trackEdit(5))));

    assertEquals(Set.of(AB), service.pendingRebuildBlockedEdges(WORLD));
    assertTrue(service.edgeOverrides(WORLD).get(AB).isBlockedEffective(NOW));
    assertFalse(service.edgeOverrides(WORLD).containsKey(CD));
  }

  @Test
  void blockKeepsTheExistingOverrideFields() {
    RailGraphService service = serviceWith(twoEdges());
    service.putEdgeOverride(speedLimit(AB, 6.0));

    service.markPendingRebuild(WORLD, Set.of(trackEdit(5)));

    RailEdgeOverrideRecord record = service.edgeOverrides(WORLD).get(AB);
    assertTrue(record.isBlockedEffective(NOW));
    assertEquals(6.0, record.speedLimitBlocksPerSecond().getAsDouble());
  }

  @Test
  void cellInsideANamedSpanBlocksEverySubEdgeAndTheNamedEdge() {
    RailGraphService service = serviceWith(span());

    service.markPendingRebuild(WORLD, Set.of(trackEdit(2)));

    // 子区间供运行时寻路，合成的 A–B 供运维命令与对外 API 按有名区间查封锁。
    assertEquals(Set.of(AB, A_N1, N1_B), service.pendingRebuildBlockedEdges(WORLD));
    assertTrue(service.edgeOverrides(WORLD).get(AB).isBlockedEffective(NOW));
    assertEquals(Set.of(AB), service.pendingRebuildBlockedOperatorEdges(WORLD));
  }

  @Test
  void repeatedMarkOfTheSameCellsKeepsCaches() {
    RailGraphService service = serviceWith(twoEdges());
    service.markPendingRebuild(WORLD, Set.of(trackEdit(5)));
    long version = service.snapshotVersion();

    assertFalse(service.markPendingRebuild(WORLD, Set.of(trackEdit(5))));

    assertEquals(version, service.snapshotVersion(), "TCC 拖动时同一位置会连续触发，不该每次都让下游重算");
  }

  private static boolean release(RailGraphService service, Optional<RailGraph> explored) {
    var graph = service.getSnapshot(WORLD).orElseThrow().graph();
    var released =
        RailGraphService.planReleases(graph, explored, service.pendingRebuildCells(WORLD));
    service.applyReleases(WORLD, released);
    return !released.isEmpty();
  }

  @Test
  void walkingOnlyOneOperatorAtACrossingKeepsTheOtherBlocked() {
    var next = graph(Map.of(AB, cells(0, 9), CD, cells(5, 14)), A, B, C, D);
    var one = graph(Map.of(AB, cells(0, 9)), A, B);
    var pending = Set.of(trackEdit(5));
    assertTrue(RailGraphService.planReleases(next, Optional.of(one), pending).isEmpty());
    assertEquals(pending, RailGraphService.planReleases(next, Optional.of(next), pending));
  }

  @Test
  void refreshKeepsTheSignBlockWhenOnlyTheRegistryContainsTheNode() {
    var fresh = graph(Map.of(AB, cells(0, 9)), A, B, C);
    var track = trackEdit(5);
    var missed = PendingRebuildCell.signChange(cell(5), C);
    var reached = PendingRebuildCell.signChange(cell(5), A);
    assertEquals(
        Set.of(track, reached),
        RailGraphService.planReleases(fresh, Optional.of(fresh), Set.of(track, missed, reached)));
  }

  /** 已索引的股道不能替同一处缺足迹的股道证明安全。直接建图和重试激活都须拒绝。 */
  @Test
  void indexedCrossingDoesNotHideAnUnindexedLine() {
    var walked = graph(Map.of(AB, cells(0, 9)), A, B);
    var mixed = graph(Map.of(AB, cells(0, 9), CD, Set.of()), A, B, C, D);
    var pending = Set.of(trackEdit(5));
    var service = serviceWith(mixed);
    assertEquals(CellPlacement.MAY_TOUCH_UNINDEXED, service.placementOf(WORLD, cell(5)));
    service.markPendingRebuild(WORLD, pending);
    assertFalse(service.pendingRebuildLocatable(WORLD));
    org.junit.jupiter.api.Assertions.assertThrows(
        IllegalStateException.class,
        () -> RailGraphService.planReleases(mixed, Optional.of(walked), pending));
    org.junit.jupiter.api.Assertions.assertThrows(
        IllegalStateException.class,
        () -> RailGraphService.planReleases(mixed, Optional.empty(), pending));
    assertEquals(
        pending, RailGraphService.planReleases(withUnindexedEdge(), Optional.of(walked), pending));
  }

  @Test
  void rebuildThatWalkedTheCellUnblocksIt() {
    RailGraphService service = serviceWith(twoEdges());
    service.markPendingRebuild(WORLD, Set.of(trackEdit(5)));

    assertTrue(release(service, Optional.of(twoEdges())));

    assertTrue(service.pendingRebuildBlockedEdges(WORLD).isEmpty());
    assertFalse(service.edgeOverrides(WORLD).containsKey(AB));
  }

  @Test
  void rebuildElsewhereKeepsTheCellBlocked() {
    RailGraphService service = serviceWith(twoEdges());
    service.markPendingRebuild(WORLD, Set.of(trackEdit(5)));

    // 本次只重新走了 C–D：A–B 上的改动没被走到，继续封锁。
    release(service, Optional.of(graph(Map.of(CD, cells(20, 29)), C, D)));

    assertEquals(Set.of(AB), service.pendingRebuildBlockedEdges(WORLD));
  }

  @Test
  void cellNoLongerUnderAnyEdgeIsDropped() {
    RailGraphService service = serviceWith(twoEdges());
    service.markPendingRebuild(WORLD, Set.of(trackEdit(5)));
    // 局部删除去掉了 A–B：改动处不再封锁任何区间。
    service.putSnapshot(world(), graph(Map.of(CD, cells(20, 29)), C, D), NOW.plusSeconds(1));

    release(service, Optional.empty());

    // 以后在原处重新铺的轨道不能被这条旧记录误封。
    service.putSnapshot(world(), twoEdges(), NOW.plusSeconds(2));
    assertTrue(service.pendingRebuildBlockedEdges(WORLD).isEmpty());
  }

  @Test
  void resolveWithoutExplorationKeepsCellsStillUnderAnEdge() {
    RailGraphService service = serviceWith(twoEdges());
    service.markPendingRebuild(WORLD, Set.of(trackEdit(5)));

    assertFalse(release(service, Optional.empty()));

    assertEquals(Set.of(AB), service.pendingRebuildBlockedEdges(WORLD));
  }

  @Test
  void reactivatingAnotherGraphKeepsUnresolvedCells() {
    RailGraphService service = serviceWith(twoEdges());
    service.markPendingRebuild(WORLD, Set.of(trackEdit(5)));

    service.putSnapshot(world(), twoEdges(), NOW.plusSeconds(1));

    assertEquals(Set.of(AB), service.pendingRebuildBlockedEdges(WORLD));
  }

  @Test
  void liftRemovesOnlyTheCellsOfThatSign() {
    RailGraphService service = serviceWith(twoEdges());
    service.markPendingRebuild(
        WORLD,
        Set.of(
            PendingRebuildCell.signChange(cell(5), A),
            PendingRebuildCell.signChange(cell(25), C),
            trackEdit(6)));

    assertTrue(service.liftPendingRebuild(WORLD, A));

    assertEquals(
        Set.of(PendingRebuildCell.signChange(cell(25), C), trackEdit(6)),
        service.pendingRebuildCells(WORLD));
    assertEquals(Set.of(AB, CD), service.pendingRebuildBlockedEdges(WORLD), "TCC 改轨的方块不随牌子撤销");
  }

  @Test
  void placementTellsIndexedUnindexedAndOffGraphCellsApart() {
    RailGraphService service = serviceWith(withUnindexedEdge());

    assertEquals(CellPlacement.INDEXED, service.placementOf(WORLD, cell(5)));
    // E–F 长 10、没进索引：离端点不超过 5+2 格的方块可能在它上面。
    assertEquals(CellPlacement.MAY_TOUCH_UNINDEXED, service.placementOf(WORLD, cell(105)));
    assertEquals(CellPlacement.OFF_GRAPH, service.placementOf(WORLD, cell(500)));
    assertTrue(service.isEdgeIndexed(WORLD, AB));
    assertFalse(service.isEdgeIndexed(WORLD, EF));
  }

  @Test
  void unindexedEdgeIsSuspectedWithinHalfItsLengthOfAnEnd() {
    // A(0,64,0)–B(100,64,0)，长 100、没进索引：离较近一端不超过 50（加余量）的位置都可能在它上面。
    EdgeId ab = AB;
    Map<NodeId, RailNode> nodes = new HashMap<>();
    nodes.put(A, node(A, new Vector(0, 64, 0)));
    nodes.put(B, node(B, new Vector(100, 64, 0)));
    RailGraphService service =
        serviceWith(
            new SimpleRailGraph(
                nodes,
                Map.of(ab, new RailEdge(ab, ab.a(), ab.b(), 100, 0.0, true, Optional.empty())),
                Set.of()));

    assertEquals(
        CellPlacement.MAY_TOUCH_UNINDEXED,
        service.placementOf(WORLD, new RailFootprintCell(30, 64, 40)));
    assertEquals(
        CellPlacement.OFF_GRAPH, service.placementOf(WORLD, new RailFootprintCell(200, 64, 0)));
  }

  @Test
  void cellThatMayTouchAnUnindexedEdgeIsKeptAndNotLocatable() {
    RailGraphService service = serviceWith(withUnindexedEdge());
    service.markPendingRebuild(WORLD, Set.of(trackEdit(105)));

    org.junit.jupiter.api.Assertions.assertThrows(
        IllegalStateException.class, () -> release(service, Optional.empty()));

    // 判不了的不能当成"与图无关"丢掉，否则 E–F 就被悄悄放行了。
    assertEquals(Set.of(trackEdit(105)), service.pendingRebuildCells(WORLD));
    assertFalse(service.pendingRebuildLocatable(WORLD));
  }

  @Test
  void graphWithoutCellIndexBlocksNothingAndIsNotLocatable() {
    Map<EdgeId, RailEdge> edges = new HashMap<>();
    edges.put(AB, edge(AB));
    Map<NodeId, RailNode> nodes = new HashMap<>();
    nodes.put(A, node(A, new Vector(0, 64, 0)));
    nodes.put(B, node(B, new Vector(9, 64, 0)));
    RailGraphService service = serviceWith(new SimpleRailGraph(nodes, edges, Set.of()));
    service.markPendingRebuild(WORLD, Set.of(trackEdit(5)));

    assertTrue(service.pendingRebuildBlockedEdges(WORLD).isEmpty());
    assertFalse(service.pendingRebuildLocatable(WORLD));
  }

  @Test
  void clearingTheSnapshotForgetsPendingCells() {
    RailGraphService service = serviceWith(twoEdges());
    service.markPendingRebuild(WORLD, Set.of(trackEdit(5)));

    service.clearSnapshot(world());

    assertTrue(service.pendingRebuildCells(WORLD).isEmpty());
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

  /** A–B 足迹进了索引（x=0..9）；E–F 在 x=100..110，足迹没进索引。 */
  private static RailGraph withUnindexedEdge() {
    Map<EdgeId, RailEdge> edges = new HashMap<>();
    edges.put(AB, edge(AB));
    edges.put(EF, edge(EF));
    Map<NodeId, RailNode> nodes = new HashMap<>();
    nodes.put(A, node(A, new Vector(0, 64, 0)));
    nodes.put(B, node(B, new Vector(9, 64, 0)));
    nodes.put(E, node(E, new Vector(100, 64, 0)));
    nodes.put(F, node(F, new Vector(110, 64, 0)));
    return new SimpleRailGraph(
        nodes,
        edges,
        Set.of(),
        RailInterlockingState.from(
            WORLD,
            edges.keySet(),
            Map.of(
                AB,
                new RailEdgeFootprint(
                    RailEdgeFootprint.CURRENT_FORMAT_VERSION, true, cells(0, 9)))));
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
      nodes.put(id, node(id, new Vector(0, 64, 0)));
    }
    return nodes;
  }

  private static RailNode node(NodeId id, Vector position) {
    return new SignRailNode(id, NodeType.WAYPOINT, position, Optional.empty(), Optional.empty());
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

  private static PendingRebuildCell trackEdit(int x) {
    return PendingRebuildCell.trackEdit(cell(x));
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
