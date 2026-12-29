package org.fetarute.fetaruteTCAddon.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyMap;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.company.model.Line;
import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.company.model.Route;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.PendingRebuildCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdgeMetadata;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphComponentIndex;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphInterlockingSupport;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphLocalEdit;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphMerger;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphBuildCompletion;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphBuildOutcome;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphBuildResult;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphSignature;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.geometry.RailTrackGeometry;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.geometry.RailTrackGeometrySources;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailComponentCautionRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeOverrideRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailGraphSnapshotRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPathFinder;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailEdgeRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.sync.RailNodeIncrementalSync;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyClaim;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyManager;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyQueueEntry;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyQueueSnapshot;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyQueueSupport;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.fetarute.fetaruteTCAddon.storage.StorageManager;
import org.fetarute.fetaruteTCAddon.storage.TransitTestStorage;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.execution.ExecutionCoordinator;
import org.incendo.cloud.internal.CommandRegistrationHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 31 与 ZZ 实际接轨。故意让错号与正确编号同格，检查重扫、单删与发布前的保护。 */
final class LocalGraphPreviewTest {
  private static final UUID WORLD = UUID.randomUUID();
  private static final NodeId A = NodeId.of("31:S:WJR:1"),
      X = NodeId.of("31:S:KXR:1"),
      K = NodeId.of("31:S:KWR:1"),
      B = NodeId.of("31:S:HML:1"),
      Z = NodeId.of("ZZ:S:AAA:1"),
      T = NodeId.of("ZZ:S:BBB:1");
  private static final NodeId AUTO = NodeId.of("AUTO:Towny:5:70:0"),
      SW = NodeId.of("SWITCHER:Towny:40:70:0");
  private static final EdgeId SHARED = edge(B, Z), FOREIGN = edge(Z, T);
  private final RouteDefinitionCache routes = new RouteDefinitionCache(ignored -> {});
  private final RailGraphService service = new RailGraphService();

  private static EdgeId edge(NodeId a, NodeId b) {
    return EdgeId.undirected(a, b);
  }

  private static RailNode station(NodeId id, int x) {
    NodeType type =
        id.equals(AUTO)
            ? NodeType.AUTO_BLOCK
            : id.equals(SW) ? NodeType.SWITCHER : NodeType.STATION;
    return new SignRailNode(
        id, type, new Vector(x, 70, 0), Optional.of(id.value()), Optional.empty());
  }

  /** 每条边都有可区分的几何和联锁证据。ZZ 的内部边附带封锁。 */
  private static RailGraph graph(List<RailNode> nodes, EdgeId... links) {
    Map<NodeId, RailNode> byId = new HashMap<>();
    nodes.forEach(n -> byId.put(n.id(), n));
    Map<EdgeId, RailEdge> edges = new HashMap<>();
    Map<EdgeId, RailEdgeFootprint> footprints = new HashMap<>();
    Map<EdgeId, RailTrackGeometry> geometry = new HashMap<>();
    for (EdgeId id : links) {
      edges.put(
          id,
          new RailEdge(
              id,
              id.a(),
              id.b(),
              10,
              17,
              true,
              Optional.of(new RailEdgeMetadata(Optional.empty(), Optional.empty()))));
      var cell = new RailFootprintCell(id.hashCode(), 70, 0);
      footprints.put(id, new RailEdgeFootprint(1, true, Set.of(cell)));
      geometry.put(id, new RailTrackGeometry(Map.of(cell, RailTrackGeometrySources.NO_TCC)));
    }
    return new SimpleRailGraph(
        byId,
        edges,
        edges.containsKey(FOREIGN) ? Set.of(FOREIGN) : Set.of(),
        RailInterlockingState.from(WORLD, edges.keySet(), footprints),
        geometry);
  }

  private static RailEdgeOverrideRecord block(EdgeId edge, Optional<Instant> until) {
    return new RailEdgeOverrideRecord(
        WORLD,
        edge,
        OptionalDouble.empty(),
        OptionalDouble.empty(),
        Optional.empty(),
        until.isEmpty(),
        until,
        Instant.now());
  }

  private static RailEdgeOverrideRecord foreignOverride() {
    return new RailEdgeOverrideRecord(
        WORLD,
        FOREIGN,
        OptionalDouble.of(18),
        OptionalDouble.empty(),
        Optional.empty(),
        true,
        Optional.empty(),
        Instant.ofEpochMilli(100));
  }

  private static RailGraph base(NodeId middle) {
    return graph(
        List.of(station(A, 0), station(middle, 10), station(B, 20), station(Z, 30), station(T, 40)),
        edge(A, middle),
        edge(middle, B),
        SHARED,
        FOREIGN);
  }

  private static RailGraph scan(NodeId middle) {
    return graph(
        List.of(station(A, 0), station(middle, 10), station(B, 20)),
        edge(A, middle),
        edge(middle, B));
  }

  private static RailGraphBuildOutcome measured(RailGraph graph) {
    return measured(graph, Instant.now());
  }

  private static RailGraphBuildOutcome measured(RailGraph graph, Instant builtAt) {
    var result =
        new RailGraphBuildResult(
            graph,
            builtAt,
            RailGraphSignature.signatureForNodes(
                FtaGraphCommand.nodeRecordsFromGraph(WORLD, graph)),
            FtaGraphCommand.nodeRecordsFromGraph(WORLD, graph),
            List.of(),
            List.of());
    return new RailGraphBuildOutcome(
        result, RailGraphBuildCompletion.COMPLETE, Optional.empty(), List.of());
  }

  private static RailGraphLocalEdit repair(RailGraph before) {
    return RailGraphLocalEdit.rebuild(before, A, B, measured(scan(K)));
  }

  private LocalGraphPreview.Baseline baseline(RailGraph graph) {
    var rows = FtaGraphCommand.nodeRecordsFromGraph(WORLD, graph);
    var inputs =
        new LocalGraphPreview.Inputs(
            WORLD,
            graph,
            Instant.EPOCH,
            service.captureTrackSource(WORLD),
            service.snapshotVersion(),
            routes,
            routes.revision());
    return new LocalGraphPreview.Baseline(
        inputs,
        new RailGraphSnapshotRecord(
            WORLD,
            Instant.EPOCH,
            rows.size(),
            graph.edges().size(),
            RailGraphSignature.signatureForNodes(rows)),
        Set.copyOf(rows),
        0,
        0,
        Map.of(FOREIGN, foreignOverride()));
  }

  private static void assertOtherOperator(RailGraph base, RailGraph result) {
    assertEquals(base.findNode(Z), result.findNode(Z));
    assertEquals(base.findNode(T), result.findNode(T));
    for (var id : List.of(SHARED, FOREIGN)) {
      assertSame(base.findEdge(id).orElseThrow(), result.findEdge(id).orElseThrow());
      assertEquals(base.isBlocked(id), result.isBlocked(id));
      assertEquals(base.trackGeometry().get(id), result.trackGeometry().get(id));
      assertEquals(
          ((RailGraphInterlockingSupport) base).interlockingState().footprintCellsByEdge().get(id),
          ((RailGraphInterlockingSupport) result)
              .interlockingState()
              .footprintCellsByEdge()
              .get(id));
    }
  }

  @Test
  void fullBuildDropsOldCodeInBothSortOrdersAndRepairsExistingDuplicates() {
    for (var old : List.of(X, NodeId.of("31:S:KAR:1"))) {
      var before = base(old);
      var next = RailGraphMerger.appendOrReplaceComponents(before, scan(K)).graph();
      assertTrue(next.findNode(old).isEmpty());
      assertEquals(5, next.nodes().size());
      assertEquals(4, next.edges().size());
      assertOtherOperator(before, next);
    }
    var duplicate =
        graph(
            List.of(station(A, 0), station(X, 10), station(K, 10), station(B, 20)),
            edge(A, X),
            edge(X, B),
            edge(A, K),
            edge(K, B));
    var repaired = RailGraphMerger.appendOrReplaceComponents(duplicate, scan(K)).graph();
    assertEquals(3, repaired.nodes().size());
    assertTrue(repaired.findNode(X).isEmpty());
  }

  @Test
  void incompleteAmbiguousAndCrossOperatorRenamesAreNeverGuessed() {
    var before = base(X);
    assertThrows(IllegalArgumentException.class, () -> RailGraphMerger.upsert(before, scan(K)));
    assertThrows(
        IllegalArgumentException.class,
        () -> RailGraphMerger.appendOrReplaceComponents(before, scan(NodeId.of("OTHER:S:KWR:1"))));
    assertThrows(
        IllegalArgumentException.class,
        () -> RailGraphMerger.appendOrReplaceComponents(before, graph(List.of(station(K, 10)))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RailGraphMerger.appendOrReplaceComponents(
                before, graph(List.of(station(K, 10), station(Z, 10)))));
    assertEquals(5, before.nodes().size());
  }

  @Test
  void deleteDoesNotBridgeTheGapAndARebuildCanReconnectIt() {
    var before = base(X);
    var delete = RailGraphLocalEdit.delete(before, X);
    assertTrue(delete.validate(FOREIGN::equals).resources().contains(OccupancyResource.forNode(X)));
    assertEquals(Set.of(X), delete.removed());
    assertEquals(2, delete.graph().edges().size());
    assertOtherOperator(before, delete.graph());
    var reconnected = repair(delete.graph());
    reconnected.validate(FOREIGN::equals);
    assertOtherOperator(before, reconnected.graph());
    assertEquals(4, reconnected.graph().edges().size());
  }

  @Test
  void sectionCanSplitAnExistingEdgeAndRemoveAnObsoleteSign() {
    var direct = graph(List.of(station(A, 0), station(B, 20)), edge(A, B));
    var inserted = repair(direct);
    assertTrue(inserted.graph().findEdge(edge(A, B)).isEmpty());
    assertEquals(2, inserted.graph().edges().size());
    var removed = RailGraphLocalEdit.rebuild(base(K), A, B, measured(direct));
    assertEquals(Set.of(K), removed.removed());
    assertTrue(removed.graph().findEdge(edge(A, B)).isPresent());
  }

  @Test
  void autoBlocksAreRemovedWithTheNamedSectionOnly() {
    var before =
        graph(
            List.of(
                station(A, 0),
                station(AUTO, 5),
                station(X, 10),
                station(B, 20),
                station(Z, 30),
                station(T, 40)),
            edge(A, AUTO),
            edge(AUTO, X),
            edge(X, B),
            SHARED,
            FOREIGN);
    var deleted = RailGraphLocalEdit.delete(before, X);
    assertEquals(Set.of(X, AUTO), deleted.removed());
    assertOtherOperator(before, deleted.graph());
    assertEquals(Set.of(X, AUTO), repair(before).removed());
    assertTrue(
        RailGraphMerger.appendOrReplaceComponents(before, scan(K))
            .graph()
            .findNode(AUTO)
            .isEmpty());
    assertThrows(IllegalArgumentException.class, () -> RailGraphLocalEdit.delete(before, AUTO));
  }

  /** 有名区间由直连改为两个子段时，覆盖按新图展开，预览不能改动当前覆盖。 */
  @Test
  void candidateUsesItsOwnAutomaticBlockSpans() {
    var direct = graph(List.of(station(A, 0), station(B, 20)), edge(A, B));
    var split =
        graph(
            List.of(station(A, 0), station(AUTO, 5), station(B, 20)), edge(A, AUTO), edge(AUTO, B));
    var world = mock(World.class);
    when(world.getUID()).thenReturn(WORLD);
    service.putSnapshot(world, direct, Instant.EPOCH);
    var block = block(edge(A, B), Optional.empty());
    service.putEdgeOverride(block);
    var prepared = service.prepareSnapshot(WORLD, split);
    var candidate = service.candidateEdgeOverrides(WORLD, prepared, Set.of(), Set.of());
    assertEquals(block, candidate.get(edge(A, AUTO)));
    assertEquals(block, candidate.get(edge(AUTO, B)));
    assertEquals(Map.of(edge(A, B), block), service.edgeOverrides(WORLD));
    service.putSnapshot(world, prepared, Instant.now());
    assertEquals(candidate, service.edgeOverrides(WORLD));
  }

  /** 无关运营商的独立分量有临时封锁时，当前预览仍能用满两分钟。 */
  @Test
  void unrelatedBlockDoesNotShortenConfirmation() {
    var isolated =
        graph(
            List.of(station(A, 0), station(X, 10), station(B, 20), station(Z, 30), station(T, 40)),
            edge(A, X),
            edge(X, B),
            FOREIGN);
    var now = Instant.now();
    var expires = now.plusSeconds(120);
    var block = block(FOREIGN, Optional.of(now.plusSeconds(3)));
    assertEquals(
        expires,
        LocalRouteImpact.validateOverrides(
            repair(isolated),
            List.of(route("ZZ", Z, T)),
            Map.of(FOREIGN, block),
            Map.of(FOREIGN, block),
            now,
            expires));
  }

  @Test
  void directAndIndirectCrossOperatorChangesFailClosed() {
    var before = base(X);
    assertThrows(IllegalArgumentException.class, () -> RailGraphLocalEdit.delete(before, B));
    assertThrows(
        IllegalArgumentException.class,
        () -> RailGraphLocalEdit.rebuild(before, A, Z, measured(scan(K))));
    assertThrows(
        IllegalArgumentException.class,
        () -> RailGraphLocalEdit.rebuild(before, A, B, measured(scan(Z))));
    var shared =
        graph(
            List.of(station(A, 0), station(X, 10), station(B, 20), station(Z, 30), station(T, 40)),
            edge(Z, A),
            edge(A, X),
            edge(X, B),
            edge(B, T));
    assertThrows(
        IllegalArgumentException.class,
        () -> RailGraphLocalEdit.delete(shared, X).validate(ignored -> false));
    var branch =
        graph(
            List.of(station(A, 0), station(SW, 10), station(B, 20), station(Z, 30)),
            edge(A, SW),
            edge(SW, B),
            edge(SW, Z));
    assertThrows(IllegalArgumentException.class, () -> repair(branch));
    assertThrows(IllegalArgumentException.class, () -> RailGraphLocalEdit.delete(branch, SW));
  }

  @Test
  void incompleteObservationOrChangedEndpointsCannotReplaceTheOldSection() {
    var before = base(X);
    var read = measured(scan(K));
    for (var reason : RailGraphBuildCompletion.values()) {
      if (reason.canReplaceComponents()) {
        continue;
      }
      var partial = new RailGraphBuildOutcome(read.result(), reason, Optional.empty(), List.of());
      assertThrows(
          IllegalArgumentException.class, () -> RailGraphLocalEdit.rebuild(before, A, B, partial));
    }
    var moved = graph(List.of(station(A, 1), station(B, 20)), edge(A, B));
    assertThrows(
        IllegalArgumentException.class,
        () -> RailGraphLocalEdit.rebuild(before, A, B, measured(moved)));
    var cut = graph(List.of(station(A, 0), station(B, 20)));
    assertThrows(
        IllegalArgumentException.class,
        () -> RailGraphLocalEdit.rebuild(before, A, B, measured(cut)));
    var collision =
        graph(List.of(station(A, 0), station(K, 30), station(B, 20)), edge(A, K), edge(K, B));
    assertThrows(
        IllegalArgumentException.class,
        () -> RailGraphLocalEdit.rebuild(before, A, B, measured(collision)));
  }

  @Test
  void preventsOrphanLimitsAndComponentCautionLoss() {
    var before = base(X);
    var edit = repair(before);
    assertThrows(IllegalArgumentException.class, () -> edit.validate(edge(A, X)::equals));
    var key = RailGraphComponentIndex.fromGraph(before).componentKey(A);
    service.putComponentCaution(new RailComponentCautionRecord(WORLD, key, 4, Instant.now()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            LocalGraphPreview.create(
                baseline(before), RailGraphLocalEdit.delete(before, X), service));
    assertOtherOperator(before, edit.graph());
  }

  @Test
  void writesOnlyTheChangedRowsAndRejectsConcurrentChanges() {
    var before = base(X);
    var preview = LocalGraphPreview.create(baseline(before), repair(before), service);
    var db = mock(StorageProvider.class, RETURNS_DEEP_STUBS);
    when(db.railGraphSnapshots().findByWorld(WORLD))
        .thenReturn(Optional.of(preview.baseline().snapshot()));
    var repo = db.railNodes();
    when(repo.listByWorld(WORLD)).thenReturn(List.copyOf(preview.baseline().stored()));
    preview.delta().apply(db);
    verify(repo).delete(WORLD, X);
    verify(repo).upsert(argThat(row -> row.nodeId().equals(K)));
    verify(repo, never()).replaceWorld(any(), any());
    verify(repo, never()).delete(WORLD, Z);
    verify(repo, never()).upsert(argThat(row -> row.nodeId().equals(Z)));
    when(repo.listByWorld(WORLD)).thenReturn(List.of());
    assertThrows(IllegalStateException.class, () -> preview.baseline().verifyStorage(db));
    when(repo.revision(WORLD)).thenReturn(1L);
    assertThrows(IllegalStateException.class, () -> preview.delta().apply(db));
    verify(repo, times(1)).delete(WORLD, X);
  }

  @Test
  void previewIsBoundToGraphSourceStoredNodesAndToken() {
    var before = base(X);
    var preview = LocalGraphPreview.create(baseline(before), repair(before), service);
    String token = preview.token().toString();
    preview.verify(token, baseline(before).inputs(), Instant.now());
    assertThrows(
        IllegalStateException.class,
        () -> preview.verify("old", baseline(before).inputs(), Instant.now()));
    assertThrows(
        IllegalStateException.class,
        () -> preview.verify(token, baseline(before).inputs(), preview.expiresAt()));
    routes.clear();
    assertThrows(
        IllegalStateException.class,
        () -> preview.verify(token, baseline(before).inputs(), Instant.now()));
    var fresh = LocalGraphPreview.create(baseline(before), repair(before), service);
    service.recordTrackSourceChange(WORLD);
    assertThrows(
        IllegalStateException.class,
        () -> fresh.verify(fresh.token().toString(), baseline(before).inputs(), Instant.now()));
    Set<RailNodeRecord> stored = new HashSet<>(preview.baseline().stored());
    stored.removeIf(node -> node.nodeId().equals(Z));
    var dirty =
        new LocalGraphPreview.Baseline(
            baseline(before).inputs(), preview.baseline().snapshot(), stored, 0, 0, Map.of());
    assertThrows(
        IllegalArgumentException.class,
        () -> LocalGraphPreview.create(dirty, repair(before), service));
  }

  private static RouteDefinitionCache.RouteEntry route(String owner, NodeId... stops) {
    var operator = mock(Operator.class);
    when(operator.code()).thenReturn(owner);
    var line = mock(Line.class);
    when(line.metadata()).thenReturn(Map.of());
    var record = new RouteDefinitionCache.RouteRecord(operator, line, mock(Route.class));
    return new RouteDefinitionCache.RouteEntry(
        UUID.randomUUID(),
        new RouteDefinition(RouteId.of(owner + ":Z:UP"), List.of(stops), Optional.empty()),
        record,
        List.of());
  }

  @Test
  void routeUseAndForeignThroughServiceBlockRemoval() {
    var before = base(X);
    for (var route : List.of(route("ZZ", A, X), route("ZZ", A, B))) {
      assertThrows(
          IllegalArgumentException.class,
          () -> LocalGraphPreview.validateRoutes(repair(before), List.of(route)));
    }
  }

  @Test
  void unaffectedForeignLegsAndOwnDisconnectionsDoNotRunDijkstra() {
    var u = NodeId.of("ZZ:S:CCC:1");
    var v = NodeId.of("ZZ:S:DDD:1");
    var before =
        graph(
            List.of(
                station(A, 0),
                station(X, 10),
                station(B, 20),
                station(Z, 30),
                station(T, 40),
                station(u, 50),
                station(v, 60)),
            edge(A, X),
            edge(X, B),
            SHARED,
            FOREIGN,
            edge(u, v));
    var edit = repair(before);
    LocalGraphPreview.validateRoutes(
        edit, List.of(route("ZZ", B, Z, T), route("ZZ", u, v), route("ZZ", Z, B)));
    for (var graph : List.of(before, edit.graph())) {
      assertFalse(RailGraphPathFinder.remembers(graph, B, Z));
      assertFalse(RailGraphPathFinder.remembers(graph, Z, B));
      assertFalse(RailGraphPathFinder.remembers(graph, Z, T));
      assertFalse(RailGraphPathFinder.remembers(graph, u, v));
    }
    var deletion = RailGraphLocalEdit.delete(before, X);
    assertThrows(
        IllegalArgumentException.class,
        () -> LocalGraphPreview.validateRoutes(deletion, List.of(route("31", A, B))));
    assertFalse(RailGraphPathFinder.remembers(before, A, B));
    assertFalse(RailGraphPathFinder.remembers(deletion.graph(), A, B));
  }

  /** 修改同一编号的区间，其他区间的物理证据保持不变。 */
  private static RailGraph remeasure(RailGraph graph, int length, boolean geometryChange) {
    var id = edge(A, X);
    var nodes = new HashMap<NodeId, RailNode>();
    var edges = new HashMap<EdgeId, RailEdge>();
    graph.nodes().forEach(node -> nodes.put(node.id(), node));
    graph.edges().forEach(edge -> edges.put(edge.id(), edge));
    var old = edges.get(id);
    edges.put(
        id, new RailEdge(id, id.a(), id.b(), length, old.baseSpeedLimit(), true, old.metadata()));
    var geometry = new HashMap<>(graph.trackGeometry());
    if (geometryChange) {
      var cells = geometry.get(id).cells();
      geometry.put(
          id, new RailTrackGeometry(Map.of(cells.keySet().iterator().next(), "a".repeat(64))));
    }
    return new SimpleRailGraph(
        nodes,
        edges,
        edges.containsKey(FOREIGN) ? Set.of(FOREIGN) : Set.of(),
        ((RailGraphInterlockingSupport) graph).interlockingState(),
        geometry);
  }

  /** 原路走 Z。经 X 的新区间变短或平局时，对照完整寻路检查双向及所有端点组合。 */
  @ParameterizedTest
  @ValueSource(ints = {5, 10, 20, 30})
  void changesWithAnAlternateRouteAgreeWithFullSearch(int length) {
    var ring =
        graph(
            List.of(station(A, 0), station(X, 10), station(B, 20), station(Z, 30), station(T, 40)),
            edge(A, X),
            edge(X, B),
            edge(A, Z),
            SHARED,
            FOREIGN);
    var before = remeasure(ring, 20, false);
    var edit =
        RailGraphLocalEdit.rebuild(before, A, B, measured(remeasure(scan(X), length, false)));
    var finder = new RailGraphPathFinder();
    var options = RailGraphPathFinder.Options.shortestDistance();
    assertEquals(
        List.of(A, Z, B), finder.shortestPath(before, A, B, options).orElseThrow().nodes());
    for (var from : List.of(A, X, B, Z, T)) {
      for (var to : List.of(A, X, B, Z, T)) {
        if (from.equals(to)) {
          continue;
        }
        var previous = finder.shortestPath(before, from, to, options);
        var next = finder.shortestPath(edit.graph(), from, to, options);
        var route = route("ZZ", from, to);
        if (previous.equals(next)) {
          LocalGraphPreview.validateRoutes(edit, List.of(route, route));
        } else {
          assertThrows(
              IllegalArgumentException.class,
              () -> LocalGraphPreview.validateRoutes(edit, List.of(route)),
              from + " -> " + to);
        }
      }
    }
    if (length <= 10) {
      assertThrows(
          IllegalArgumentException.class,
          () -> LocalGraphPreview.validateRoutes(edit, List.of(route("ZZ", A, B))));
    }
  }

  @Test
  void identicalScanDoesNotRewriteEvidenceAndGeometryOnlyUpdatesOneEdge(@TempDir Path dir)
      throws Exception {
    var before = base(X);
    var original = baseline(before);
    var same = RailGraphLocalEdit.rebuild(before, A, B, measured(scan(X)));
    var identical = LocalGraphPreview.create(original, same, service);
    var delta = identical.delta();
    assertTrue(delta.metadata().isEmpty());
    assertEquals(original.inputs().builtAt(), identical.result().builtAt());
    var guarded = mock(StorageProvider.class, RETURNS_DEEP_STUBS);
    when(guarded.railGraphSnapshots().findByWorld(WORLD))
        .thenReturn(Optional.of(original.snapshot()));
    delta.apply(guarded);
    verify(guarded.railGraphSnapshots(), never()).save(any());
    verify(guarded, never()).railEdges();
    verify(guarded, never()).railInterlockingSnapshots();
    assertTrue(
        delta.changed().isEmpty() && delta.removed().isEmpty() && delta.interlocking().isEmpty());
    assertTrue(delta.current().changed().isEmpty() && delta.snapshot().changed().isEmpty());

    var edit = RailGraphLocalEdit.rebuild(before, A, B, measured(remeasure(scan(X), 10, true)));
    LocalGraphPreview.validateRoutes(edit, List.of(route("ZZ", A, B)));
    assertFalse(RailGraphPathFinder.remembers(before, A, B));
    assertFalse(RailGraphPathFinder.remembers(edit.graph(), A, B));
    var changed = LocalGraphPreview.create(original, edit, service).delta();
    assertTrue(changed.removed().isEmpty() && changed.interlocking().isEmpty());
    assertEquals(
        List.of(edge(A, X)), changed.changed().stream().map(e -> e.row().edgeId()).toList());
    try (var db = TransitTestStorage.open(dir)) {
      var repo = db.provider().railEdges();
      var foreignWorld = UUID.randomUUID();
      for (var world : List.of(WORLD, foreignWorld)) {
        repo.replaceWorld(
            world,
            before.edges().stream().map(e -> RailEdgeRecord.fromGraph(world, before, e)).toList());
      }
      var untouched = repo.listByWorld(foreignWorld);
      repo.applyChanges(WORLD, changed.removed(), changed.changed());
      assertTrue(repo.listByWorld(WORLD).contains(changed.changed().get(0).row()));
      assertThrows(
          IllegalArgumentException.class,
          () -> repo.applyChanges(foreignWorld, Set.of(FOREIGN), changed.changed()));
      assertEquals(untouched, repo.listByWorld(foreignWorld));
    }
  }

  /** 后台确认通过后，节点表哪怕被同值回写也须作废本次清单。另一个世界写入不作废本世界。 */
  @Test
  void clearingLastComponentKeepsSignsAndCanUndoAfterCommit(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var provider = db.provider();
      var initial = measured(scan(X)).result();
      GraphDelta.full(GraphDelta.Stored.read(provider, WORLD), initial, Set.of())
          .commit(provider, () -> {});
      var before = GraphDelta.Stored.read(provider, WORLD);
      var clear = GraphDelta.clear(before, Set.of());
      var receipt = clear.commit(provider, () -> {});
      var empty = GraphDelta.Stored.read(provider, WORLD);
      assertTrue(empty.edges().isEmpty() && empty.nodes().isEmpty());
      assertTrue(empty.locking().isEmpty() && empty.metadata().isEmpty());
      assertEquals(before.signs(), empty.signs());
      clear.undo(provider, receipt);
      var restored = GraphDelta.Stored.read(provider, WORLD);
      assertEquals(before.metadata(), restored.metadata());
      assertEquals(before.nodes(), restored.nodes());
      assertEquals(before.edges(), restored.edges());
      assertEquals(before.locking(), restored.locking());
      assertEquals(before.signs(), restored.signs());
    }
  }

  @Test
  void lateNodeWriteInvalidatesCheckedDeltaOnlyInItsWorld(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var provider = db.provider();
      var before = base(X);
      var base = baseline(before);
      var rows = List.copyOf(base.stored());
      provider.railGraphSnapshots().save(base.snapshot());
      provider.railNodes().replaceWorld(WORLD, rows);
      provider.railSnapshotNodes().replaceWorld(WORLD, rows);
      var stored = LocalGraphPreview.Baseline.read(base.inputs(), provider);
      var preview = LocalGraphPreview.create(stored, repair(before), service);
      stored.verifyStorage(provider);
      provider.railNodes().replaceWorld(UUID.randomUUID(), List.of());
      stored.verifyRevisions(provider);
      provider.railNodes().upsert(rows.get(0));
      assertThrows(IllegalStateException.class, () -> preview.delta().apply(provider));
      assertEquals(base.stored(), Set.copyOf(provider.railSnapshotNodes().listByWorld(WORLD)));
    }
  }

  /** 预建后旧图若已换过，不能复用“投影未变”的结论绕开占用检查。 */
  @Test
  void projectionCheckIsBoundToTheOriginalSnapshot() {
    var world = mock(World.class);
    when(world.getUID()).thenReturn(WORLD);
    var before = base(X);
    service.putSnapshot(world, before, Instant.EPOCH);
    var prepared = service.prepareSnapshot(WORLD, before);
    service.putSnapshot(world, base(K), Instant.now());
    service.setSnapshotActivationGuard(scope -> Optional.of("ZZ"));
    assertThrows(
        IllegalStateException.class, () -> service.validatePreparedActivation(world, prepared));
    assertThrows(
        IllegalStateException.class,
        () -> service.putSnapshot(world, prepared, Instant.now(), Set.of()));
    assertTrue(service.getSnapshot(world).orElseThrow().graph().findNode(K).isPresent());
  }

  @Test
  void signCorrectedBeforeRebuildOnlyNeedsSnapshotChange() {
    var before = base(X);
    var old = baseline(before);
    var corrected =
        new LocalGraphPreview.Baseline(
            old.inputs(), old.snapshot(), baseline(base(K)).stored(), 0, 0, old.overrides());
    var delta = LocalGraphPreview.create(corrected, repair(before), service).delta();
    assertTrue(delta.current().changed().isEmpty() && delta.current().removed().isEmpty());
    assertEquals(Set.of(X), delta.snapshot().removed());
    assertEquals(
        List.of(K), delta.snapshot().changed().stream().map(RailNodeRecord::nodeId).toList());
  }

  /** 以数据库触发器禁止任何对保留行的写入，包括先删再插、同值更新和遗漏世界条件。 */
  private static void protectRetainedRows(Path dir) throws Exception {
    try (var connection =
            java.sql.DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("transit.sqlite"));
        var statement = connection.createStatement()) {
      final String abort = " BEGIN SELECT RAISE(ABORT, '保留行被写入'); END";
      final String oldSign = " WHEN OLD.node_id NOT IN ('31:S:KXR:1','31:S:KWR:1')" + abort;
      final String newSign = " WHEN NEW.node_id NOT IN ('31:S:KXR:1','31:S:KWR:1')" + abort;
      final String foreignEdge = " WHEN OLD.node_a LIKE 'ZZ:%' OR OLD.node_b LIKE 'ZZ:%'" + abort;
      final String newForeignEdge =
          " WHEN NEW.node_a LIKE 'ZZ:%' OR NEW.node_b LIKE 'ZZ:%'" + abort;
      statement.execute(
          "CREATE TRIGGER retain_pending BEFORE DELETE ON fta_rail_pending_rebuild_cells"
              + " WHEN OLD.node_id LIKE 'ZZ:%'"
              + abort);
      statement.execute("CREATE TRIGGER node_remove BEFORE DELETE ON fta_rail_nodes" + oldSign);
      statement.execute("CREATE TRIGGER node_insert BEFORE INSERT ON fta_rail_nodes" + newSign);
      statement.execute("CREATE TRIGGER node_update BEFORE UPDATE ON fta_rail_nodes" + abort);
      statement.execute(
          "CREATE TRIGGER built_remove BEFORE DELETE ON fta_rail_snapshot_nodes" + oldSign);
      statement.execute(
          "CREATE TRIGGER built_insert BEFORE INSERT ON fta_rail_snapshot_nodes" + newSign);
      statement.execute(
          "CREATE TRIGGER built_update BEFORE UPDATE ON fta_rail_snapshot_nodes" + abort);
      statement.execute("CREATE TRIGGER edge_remove BEFORE DELETE ON fta_rail_edges" + foreignEdge);
      statement.execute("CREATE TRIGGER edge_update BEFORE UPDATE ON fta_rail_edges" + foreignEdge);
      statement.execute(
          "CREATE TRIGGER edge_insert BEFORE INSERT ON fta_rail_edges" + newForeignEdge);
    }
  }

  private enum LateChange {
    CLAIM,
    QUEUE,
    GUARD,
    CANCEL,
    ROUTES,
    PERMISSION,
    SIGN
  }

  /** 显式推进后台队列和下一 tick 的主线程回调，让每个竞态都有确定的插入点。 */
  @Nested
  class LocalApply {
    @TempDir Path dir;
    private TransitTestStorage db;
    private StorageProvider provider;
    private FtaGraphCommand command;
    private final FetaruteTCAddon plugin = mock(FetaruteTCAddon.class);
    private final StorageManager storage = mock(StorageManager.class);
    private final World world = mock(World.class);
    private final Player player = mock(Player.class);
    private final LocaleManager locale = mock(LocaleManager.class);
    private final SignNodeRegistry registry = new SignNodeRegistry();
    private final OccupancyManager occupancy =
        mock(
            OccupancyManager.class,
            org.mockito.Mockito.withSettings().extraInterfaces(OccupancyQueueSupport.class));
    private final BukkitScheduler scheduler = mock(BukkitScheduler.class);
    private final RouteDefinitionCache cache = spy(routes);
    private final RailGraph before = base(X);
    private final List<RailNodeRecord> rows = FtaGraphCommand.nodeRecordsFromGraph(WORLD, before);
    private final java.util.Queue<Runnable> worker =
        new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final java.util.Queue<Runnable> main =
        new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final Thread primary = Thread.currentThread();
    private final java.util.Queue<Thread> writers =
        new java.util.concurrent.ConcurrentLinkedQueue<>();
    private RailEdgeOverrideRecord override;
    private final PendingRebuildCell local =
        PendingRebuildCell.signChange(new RailFootprintCell(edge(A, X).hashCode(), 70, 0), X);
    private final PendingRebuildCell foreign =
        PendingRebuildCell.signChange(new RailFootprintCell(FOREIGN.hashCode(), 70, 0), Z);

    @BeforeEach
    void setUp() throws Exception {
      db = TransitTestStorage.open(dir);
      provider = db.provider();
      var server = mock(Server.class);
      when(world.getUID()).thenReturn(WORLD);
      when(world.getName()).thenReturn("Towny");
      when(player.getWorld()).thenReturn(world);
      when(player.getUniqueId()).thenReturn(UUID.randomUUID());
      when(player.hasPermission(anyString())).thenReturn(true);
      when(player.isOnline()).thenReturn(true);
      when(server.getScheduler()).thenReturn(scheduler);
      doAnswer(
              call -> {
                worker.add(call.getArgument(1, Runnable.class));
                return null;
              })
          .when(scheduler)
          .runTaskAsynchronously(any(), any(Runnable.class));
      doAnswer(
              call -> {
                main.add(call.getArgument(1, Runnable.class));
                return null;
              })
          .when(scheduler)
          .runTask(any(), any(Runnable.class));
      when(locale.component(anyString(), anyMap())).thenReturn(Component.empty());
      when(locale.component(anyString())).thenReturn(Component.empty());
      when(plugin.getDataFolder()).thenReturn(dir.toFile());
      when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
      when(plugin.getServer()).thenReturn(server);
      when(plugin.getLocaleManager()).thenReturn(locale);
      when(plugin.getSignNodeRegistry()).thenReturn(registry);
      when(plugin.getOccupancyManager()).thenReturn(occupancy);
      when(plugin.getRailGraphService()).thenReturn(service);
      when(plugin.getStorageManager()).thenReturn(storage);
      when(plugin.getRouteDefinitionCache()).thenReturn(Optional.of(cache));
      when(storage.isReady()).thenReturn(true);
      when(storage.provider()).thenReturn(Optional.of(provider));
      command = new FtaGraphCommand(plugin);
      var built = measured(before).result();
      GraphDelta.full(GraphDelta.Stored.read(provider, WORLD), built, Set.of())
          .commit(provider, () -> {});
      protectRetainedRows(dir);
      override = foreignOverride();
      provider.railEdgeOverrides().upsert(override);
      service.putSnapshot(world, before, built.builtAt());
      service.putEdgeOverride(override);
      command.syncSignNodeRegistry(world, rows);
      var watched = spy(provider);
      doAnswer(
              call -> {
                writers.add(Thread.currentThread());
                return provider.transactionManager();
              })
          .when(watched)
          .transactionManager();
      when(storage.provider()).thenReturn(Optional.of(watched));
      when(plugin.getRailNodeSync())
          .thenReturn(Optional.of(new RailNodeIncrementalSync(storage, service, ignored -> {})));
    }

    @AfterEach
    void close() throws Exception {
      db.close();
      assertFalse(writers.contains(primary), "差异写入和撤回都必须在后台开启事务");
    }

    private void background() {
      java.util.concurrent.CompletableFuture.runAsync(worker.remove()).join();
    }

    private void finish() {
      background();
      main.remove().run();
    }

    private LocalGraphPreview begin(boolean rebuild) {
      var pending = Set.of(local, foreign);
      service.markPendingRebuild(WORLD, pending);
      provider.railPendingRebuildCells().replaceWorld(WORLD, pending);
      var preview =
          LocalGraphPreview.create(
              LocalGraphPreview.Baseline.read(command.localInputs(world), provider),
              rebuild ? repair(before) : RailGraphLocalEdit.delete(before, X),
              service);
      assertEquals(Set.of(local), preview.delta().released());
      command.showLocalPreview(player, preview);
      command.applyLocalEdit(player, preview.token().toString());
      return preview;
    }

    private LocalGraphPreview confirm(boolean rebuild) {
      var preview = begin(rebuild);
      finish();
      assertTrue(writers.isEmpty());
      assertEquals(1, worker.size());
      return preview;
    }

    private CommandManager<CommandSender> manager() {
      CommandManager<CommandSender> manager =
          new CommandManager<>(
              ExecutionCoordinator.simpleCoordinator(),
              CommandRegistrationHandler.nullCommandRegistrationHandler()) {
            @Override
            public boolean hasPermission(CommandSender sender, String permission) {
              return sender.hasPermission(permission);
            }
          };
      command.register(manager);
      return manager;
    }

    /** 经命令确认和真实 SQLite 事务验证两类操作。提交被挡或写入中途失败都不能提前修改注册表或换图。 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void applyIsAtomicAndScopedAcrossReload(boolean rebuild) throws Exception {
      var originalRegistry = registry.snapshotInfos();
      // 真正从命令发起一次单删，让后台完成，再在主线程接收前更新交路。旧预览不能展示，也不能同步重算。
      var observed = new java.util.concurrent.atomic.AtomicReference<Thread>();
      doAnswer(
              call -> {
                observed.set(Thread.currentThread());
                return List.of();
              })
          .when(cache)
          .entries();
      command.startLocalEdit(player, X, Optional.empty(), false, 10, 256);
      assertTrue(observed.get() == null);
      background();
      assertTrue(observed.get() != null && observed.get() != primary);
      cache.clear();
      main.remove().run();
      assertTrue(worker.isEmpty());
      verify(scheduler, never())
          .runTaskLater(any(), any(Runnable.class), org.mockito.Mockito.anyLong());
      assertSame(before, service.getSnapshot(world).orElseThrow().graph());
      var edit = rebuild ? repair(before) : RailGraphLocalEdit.delete(before, X);
      var preview =
          LocalGraphPreview.create(
              LocalGraphPreview.Baseline.read(command.localInputs(world), provider), edit, service);
      command.showLocalPreview(player, preview);
      var token = preview.token().toString();
      command.applyLocalEdit(player, "other");
      when(occupancy.snapshotClaims())
          .thenReturn(
              List.of(
                  new OccupancyClaim(
                      OccupancyResource.forNode(X),
                      "KL",
                      Optional.empty(),
                      Instant.now(),
                      Duration.ZERO,
                      Optional.empty())));
      command.applyLocalEdit(player, token);
      finish();
      assertSame(before, service.getSnapshot(world).orElseThrow().graph());
      assertEquals(originalRegistry, registry.snapshotInfos());
      when(occupancy.snapshotClaims()).thenReturn(List.of());
      service.setSnapshotActivationGuard(scope -> Optional.of("KL"));
      command.applyLocalEdit(player, token);
      finish();
      assertSame(before, service.getSnapshot(world).orElseThrow().graph());
      assertEquals(originalRegistry, registry.snapshotInfos());
      service.setSnapshotActivationGuard(scope -> Optional.empty());

      var failing = spy(provider);
      var edges = mock(RailEdgeRepository.class);
      doThrow(new IllegalStateException("模拟写边失败")).when(edges).applyChanges(any(), any(), any());
      doReturn(edges).when(failing).railEdges();
      when(storage.provider()).thenReturn(Optional.of(failing));
      command.showLocalPreview(player, preview);
      command.applyLocalEdit(player, token);
      finish();
      verify(edges, never()).applyChanges(any(), any(), any());
      finish();
      verify(edges).applyChanges(any(), any(), any());
      verify(edges, never()).replaceWorld(any(), any());
      assertEquals(Set.copyOf(rows), Set.copyOf(provider.railNodes().listByWorld(WORLD)));
      assertEquals(Set.copyOf(rows), Set.copyOf(provider.railSnapshotNodes().listByWorld(WORLD)));
      assertSame(before, service.getSnapshot(world).orElseThrow().graph());
      assertEquals(originalRegistry, registry.snapshotInfos());

      when(storage.provider()).thenReturn(Optional.of(provider));
      var fresh =
          LocalGraphPreview.create(
              LocalGraphPreview.Baseline.read(command.localInputs(world), provider), edit, service);
      command.showLocalPreview(player, fresh);
      var manager = manager();
      command.applyLocalEdit(player, fresh.token().toString());
      background();
      manager.commandExecutor().executeCommand(player, "fta graph cancel").join();
      main.remove().run();
      assertSame(before, service.getSnapshot(world).orElseThrow().graph());
      assertEquals(originalRegistry, registry.snapshotInfos());

      command.applyLocalEdit(player, fresh.token().toString());
      background();
      command.syncSignNodeRegistry(world, rows);
      main.remove().run();
      assertSame(before, service.getSnapshot(world).orElseThrow().graph());
      assertEquals(originalRegistry, registry.snapshotInfos());
      manager.commandExecutor().executeCommand(player, "fta graph apply " + fresh.token()).join();
      finish();
      finish();
      var active = service.getSnapshot(world).orElseThrow().graph();
      assertSame(edit.graph(), active);
      assertOtherOperator(before, active);
      assertTrue(registry.findByNodeId(X, null).isEmpty());
      assertEquals(rebuild, registry.findByNodeId(K, null).isPresent());
      assertTrue(registry.findByNodeId(Z, null).isPresent());
      var saved = provider.railSnapshotNodes().listByWorld(WORLD);
      assertEquals(Set.copyOf(fresh.result().nodes()), Set.copyOf(saved));
      assertEquals(Set.copyOf(saved), Set.copyOf(provider.railNodes().listByWorld(WORLD)));
      var restored =
          RailGraphService.buildGraphFromRecords(
              saved,
              provider.railEdges().listByWorld(WORLD),
              provider.railInterlockingSnapshots().findByWorld(WORLD));
      assertTrue(restored.findNode(X).isEmpty());
      assertEquals(rebuild, restored.findNode(K).isPresent());
      assertEquals(before.findEdge(FOREIGN), restored.findEdge(FOREIGN));
      assertEquals(before.trackGeometry().get(FOREIGN), restored.trackGeometry().get(FOREIGN));
      assertEquals(List.of(override), provider.railEdgeOverrides().listByWorld(WORLD));
      long version = service.snapshotVersion();
      command.applyLocalEdit(player, fresh.token().toString());
      assertEquals(version, service.snapshotVersion());
    }

    /** 完整建图只实测 31 的一段，另一端连接 ZZ。触发器也禁止把 ZZ 原行删掉再写回。 */
    private void fullBuild() throws Exception {
      fullBuild(Instant.now());
    }

    private void fullBuild(Instant builtAt) throws Exception {
      FtaGraphCommandApplyBuildSuccessTest.registerTask(command, world);
      command
          .buildFinished(
              player, world, System.nanoTime(), locale, service.captureTrackSource(WORLD))
          .accept(
              Optional.empty(),
              () -> {
                org.junit.jupiter.api.Assertions.assertNotSame(
                    primary, Thread.currentThread(), "组图和签名计算必须在后台");
                return measured(scan(K), builtAt);
              });
    }

    @Test
    void fullBuildCommitsOnWorkerAndOnlyPublishesOnMain() throws Exception {
      var pending = Set.of(local, foreign);
      service.markPendingRebuild(WORLD, pending);
      provider.railPendingRebuildCells().replaceWorld(WORLD, pending);
      fullBuild();
      assertEquals(1, worker.size());
      finish();
      assertTrue(writers.isEmpty(), "主线程核验时尚未开启写事务");
      background();
      assertEquals(1, writers.size());
      assertSame(before, service.getSnapshot(world).orElseThrow().graph());
      assertEquals(pending, service.pendingRebuildCells(WORLD));
      assertEquals(List.of(foreign), provider.railPendingRebuildCells().listByWorld(WORLD));
      assertTrue(
          provider.railSnapshotNodes().listByWorld(WORLD).stream()
              .anyMatch(row -> row.nodeId().equals(K)));
      main.remove().run();
      var active = service.getSnapshot(world).orElseThrow().graph();
      assertTrue(active.findNode(K).isPresent());
      assertTrue(active.findNode(X).isEmpty());
      assertOtherOperator(before, active);
      assertEquals(Set.of(foreign), service.pendingRebuildCells(WORLD));
      assertEquals(List.of(override), provider.railEdgeOverrides().listByWorld(WORLD));
    }

    /** 同一快照从整秒列读回时，局部预览和完整建图对截断、四舍五入的判断应一致。 */
    @ParameterizedTest
    @ValueSource(ints = {0, 123, 875})
    void fullBuildAcceptsSameSnapshotAtSecondPrecision(int millis) throws Exception {
      var second = Instant.parse("2026-12-20T10:30:01Z");
      var live = second.plusMillis(millis);
      var saved = millis < 500 ? second : second.plusSeconds(1);
      // 在写入和事务内读回之间模拟 MySQL TIMESTAMP 列的整秒精度。
      try (var connection =
              java.sql.DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("transit.sqlite"));
          var statement = connection.createStatement()) {
        statement.execute(
            "CREATE TRIGGER round_snapshot AFTER UPDATE OF built_at ON fta_rail_graph_snapshots"
                + " WHEN NEW.built_at % 1000 != 0 BEGIN UPDATE fta_rail_graph_snapshots"
                + " SET built_at = ((NEW.built_at + 500) / 1000) * 1000"
                + " WHERE world_id = NEW.world_id; END");
      }
      fullBuild(live);
      finish();
      finish();
      assertEquals(saved, provider.railGraphSnapshots().findByWorld(WORLD).orElseThrow().builtAt());
      assertEquals(saved, service.getSnapshot(world).orElseThrow().builtAt());
      LocalGraphPreview.Baseline.read(command.localInputs(world), provider);
      var secondBuild = second.plusSeconds(10);
      fullBuild(secondBuild);
      // 同时跑完首轮的站点同步与结果通知，按实际发布的第二份快照验收。
      while (!worker.isEmpty() || !main.isEmpty()) {
        if (!worker.isEmpty()) {
          background();
        }
        if (!main.isEmpty()) {
          main.remove().run();
        }
      }
      assertEquals(secondBuild, service.getSnapshot(world).orElseThrow().builtAt());
      assertEquals(
          secondBuild, provider.railGraphSnapshots().findByWorld(WORLD).orElseThrow().builtAt());
    }

    /** 相邻的整秒快照也可能是后继写入，不能靠放宽时间窗口消除误报。 */
    @Test
    void nextSecondIsNotTheSameSnapshot() throws Exception {
      var snapshot = provider.railGraphSnapshots().findByWorld(WORLD).orElseThrow();
      var next = Instant.parse("2026-12-20T10:30:02Z");
      service.putSnapshot(world, before, next.minusMillis(125));
      provider
          .railGraphSnapshots()
          .save(
              new RailGraphSnapshotRecord(
                  WORLD,
                  next,
                  snapshot.nodeCount(),
                  snapshot.edgeCount(),
                  snapshot.nodeSignature()));
      assertThrows(
          IllegalStateException.class,
          () -> LocalGraphPreview.Baseline.read(command.localInputs(world), provider));
      fullBuild();
      finish();
      assertTrue(worker.isEmpty());
      assertTrue(writers.isEmpty());
    }

    /** 预览后或事务提交后新增分量限速，切换前须重新检查分量归属。 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void lateComponentCautionPreventsSplit(boolean afterCommit) throws Exception {
      var key = service.componentKey(WORLD, A).orElseThrow();
      var preview = begin(false);
      assertTrue(preview.impact().changedComponentKeys().contains(key));
      if (afterCommit) {
        finish();
        background();
      }
      var record = new RailComponentCautionRecord(WORLD, key, 4.0, Instant.now());
      provider.railComponentCautions().upsert(record);
      service.putComponentCaution(record);
      if (afterCommit) {
        main.remove().run();
      }
      while (!worker.isEmpty()) {
        finish();
      }
      String current = service.componentKey(WORLD, A).orElseThrow();
      assertTrue(
          service.componentCautionSpeedBlocksPerSecond(WORLD, current).isPresent(),
          "分量限速脱落，原键为 " + key + "，当前键为 " + current);
      assertSame(before, service.getSnapshot(world).orElseThrow().graph());
      assertEquals(afterCommit ? 2 : 0, writers.size());
      assertEquals(Set.copyOf(rows), Set.copyOf(provider.railSnapshotNodes().listByWorld(WORLD)));
      assertEquals(
          Set.of(local, foreign),
          Set.copyOf(provider.railPendingRebuildCells().listByWorld(WORLD)));
    }

    /** 待重建与几何核验封锁同时存在时，候选只解除批准的位置，且与实际换图结果相同。 */
    @Test
    void predictedClosuresMatchPublication() {
      service.requireTrackGeometryVerification();
      service.putSnapshot(world, before, Instant.EPOCH, Set.of(edge(A, X), SHARED, FOREIGN));
      var other = PendingRebuildCell.signChange(new RailFootprintCell(SHARED.hashCode(), 70, 0), Z);
      service.markPendingRebuild(WORLD, Set.of(local, other));
      var prepared = service.prepareSnapshot(WORLD, before);
      var predicted = service.candidateEdgeOverrides(WORLD, prepared, Set.of(), Set.of(local));
      assertTrue(service.edgeOverrides(WORLD).containsKey(edge(A, X)));
      assertEquals(Set.of(edge(X, B), SHARED, FOREIGN), predicted.keySet());
      service.applyReleases(WORLD, Set.of(local));
      service.putSnapshot(world, prepared, Instant.now());
      assertEquals(predicted, service.edgeOverrides(WORLD));
    }

    /** 无关分量新增限速不妨碍当前操作，也不丢失该限速。 */
    @Test
    void unrelatedCautionSurvivesLocalPublication() {
      var preview = confirm(false);
      background();
      String other = "ZZ:S:OTHER:1";
      service.putComponentCaution(new RailComponentCautionRecord(WORLD, other, 7, Instant.now()));
      main.remove().run();
      assertSame(preview.edit().graph(), service.getSnapshot(world).orElseThrow().graph());
      assertEquals(7, service.componentCautionSpeedBlocksPerSecond(WORLD, other).orElseThrow());
    }

    /** 备用线路被手动或临时封锁时，单删会切断另一运营商实际可用的唯一路径。 */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void activeBlockProtectsForeignThroughRoute(boolean manual, @TempDir Path probe)
        throws Exception {
      var ring =
          graph(
              List.of(
                  station(A, 0), station(X, 10), station(B, 20), station(Z, 30), station(T, 40)),
              edge(A, X),
              edge(X, B),
              edge(A, Z),
              SHARED,
              FOREIGN);
      var original = remeasure(ring, 20, false);
      var edit = RailGraphLocalEdit.delete(original, X);
      var limit =
          block(edge(A, Z), manual ? Optional.empty() : Optional.of(Instant.now().plusSeconds(60)));
      var finder = new RailGraphPathFinder();
      var options = RailGraphPathFinder.Options.shortestDistance();
      var built = measured(original).result();
      service.putSnapshot(world, original, built.builtAt());
      service.putEdgeOverride(limit);
      var active = service.runtimeQueryGraph(WORLD, Instant.now()).orElseThrow();
      assertEquals(
          List.of(A, X, B), finder.shortestPath(active, A, B, options).orElseThrow().nodes());
      var next = new RailGraphService();
      next.putSnapshot(world, edit.graph(), built.builtAt());
      next.putEdgeOverride(limit);
      assertTrue(
          finder
              .shortestPath(
                  next.runtimeQueryGraph(WORLD, Instant.now()).orElseThrow(), A, B, options)
              .isEmpty());
      var through = route("ZZ", A, B);
      when(cache.entries()).thenReturn(List.of(through));
      try (var sample = TransitTestStorage.open(probe)) {
        var sql = sample.provider();
        GraphDelta.full(GraphDelta.Stored.read(sql, WORLD), built, Set.of()).commit(sql, () -> {});
        sql.railEdgeOverrides().upsert(limit);
        var baseline = LocalGraphPreview.Baseline.read(command.localInputs(world), sql);
        assertTrue(baseline.overrides().containsKey(edge(A, Z)));
        var error =
            assertThrows(
                IllegalArgumentException.class,
                () -> LocalGraphPreview.create(baseline, edit, service));
        assertTrue(error.getMessage().contains("ZZ:Z:UP"), error::getMessage);
      }
    }

    /** TTL 到期不会修改图版本。预览有效期不能越过当时生效的临时封锁。 */
    @Test
    void expiryAndSameKeyOverrideChangeInvalidatePreview() {
      Instant until = Instant.now().plusSeconds(60);
      var block = block(SHARED, Optional.of(until));
      service.putEdgeOverride(block);
      provider.railEdgeOverrides().upsert(block);
      doReturn(List.of(route("ZZ", B, Z))).when(cache).entries();
      var inputs = command.localInputs(world);
      var baseline = LocalGraphPreview.Baseline.read(inputs, provider);
      var preview = LocalGraphPreview.create(baseline, repair(before), service);
      assertEquals(until, preview.expiresAt());
      preview.verify(preview.token().toString(), inputs, until.minusMillis(1));
      assertThrows(
          IllegalStateException.class,
          () -> preview.verify(preview.token().toString(), inputs, until));
      provider.railEdgeOverrides().upsert(block(SHARED, Optional.empty()));
      assertThrows(IllegalStateException.class, () -> baseline.verifyStorage(provider));
    }

    @Test
    void fullBuildCannotOverwriteNewerStoredSnapshot() throws Exception {
      var snapshot = provider.railGraphSnapshots().findByWorld(WORLD).orElseThrow();
      var newer =
          new RailGraphSnapshotRecord(
              WORLD,
              snapshot.builtAt().plusSeconds(1),
              snapshot.nodeCount(),
              snapshot.edgeCount(),
              snapshot.nodeSignature());
      provider.railGraphSnapshots().save(newer);
      fullBuild();
      finish();
      assertTrue(worker.isEmpty());
      assertTrue(writers.isEmpty());
      assertEquals(Optional.of(newer), provider.railGraphSnapshots().findByWorld(WORLD));
      assertSame(before, service.getSnapshot(world).orElseThrow().graph());
    }

    @Test
    void fullBuildAbortsWhenAnotherSignChangesBeforeTheTransaction() throws Exception {
      fullBuild();
      finish();
      provider.railNodes().delete(WORLD, X);
      finish();
      assertEquals(1, writers.size());
      assertSame(before, service.getSnapshot(world).orElseThrow().graph());
      assertEquals(Set.copyOf(rows), Set.copyOf(provider.railSnapshotNodes().listByWorld(WORLD)));
      assertTrue(
          provider.railNodes().listByWorld(WORLD).stream()
              .noneMatch(row -> row.nodeId().equals(X)));
    }

    /** 写库成功后到下一 tick 才新增的占用、改轨和取消都必须撤回，保留共享边和旁线封锁。 */
    @ParameterizedTest
    @ValueSource(strings = {"guard", "cancel", "track"})
    void fullBuildRollsBackLateConflicts(String conflict) throws Exception {
      var pending = Set.of(local, foreign);
      service.markPendingRebuild(WORLD, pending);
      provider.railPendingRebuildCells().replaceWorld(WORLD, pending);
      var baseline = GraphDelta.Stored.read(provider, WORLD);
      fullBuild();
      finish();
      background();
      assertEquals(1, writers.size());
      switch (conflict) {
        case "guard" -> service.setSnapshotActivationGuard(scope -> Optional.of("KL"));
        case "cancel" -> manager()
            .commandExecutor()
            .executeCommand(player, "fta graph cancel")
            .join();
        case "track" -> service.recordTrackSourceChange(WORLD);
        default -> throw new AssertionError(conflict);
      }
      main.remove().run();
      assertEquals(1, worker.size());
      assertTrue(service.deferUntilGraphWriteDone(WORLD, () -> {}));
      finish();
      assertEquals(2, writers.size());
      assertSame(before, service.getSnapshot(world).orElseThrow().graph());
      var restored = GraphDelta.Stored.read(provider, WORLD);
      assertEquals(baseline.nodes(), restored.nodes());
      assertEquals(baseline.signs(), restored.signs());
      assertEquals(baseline.metadata(), restored.metadata());
      assertEquals(baseline.edges(), restored.edges());
      assertEquals(baseline.locking(), restored.locking());
      assertEquals(pending, Set.copyOf(provider.railPendingRebuildCells().listByWorld(WORLD)));
      assertFalse(service.deferUntilGraphWriteDone(WORLD, () -> {}));
    }

    @Test
    void fullBuildDoesNotRestoreAnUnexploredRemovedSign() throws Exception {
      // 使用当前可改的 X 作为未探索的牌子，模拟 ZZ 从另一头建图。
      provider.railNodes().delete(WORLD, X);
      FtaGraphCommandApplyBuildSuccessTest.registerTask(command, world);
      command
          .buildFinished(
              player, world, System.nanoTime(), locale, service.captureTrackSource(WORLD))
          .accept(
              Optional.empty(),
              () -> measured(graph(List.of(station(Z, 30), station(T, 40)), FOREIGN)));
      finish();
      assertSame(before, service.getSnapshot(world).orElseThrow().graph());
      assertTrue(writers.isEmpty());
      assertTrue(worker.isEmpty());
      assertTrue(
          provider.railNodes().listByWorld(WORLD).stream()
              .noneMatch(row -> row.nodeId().equals(X)));
    }

    @Test
    void cancelledFirstBuildRestoresMissingSnapshotAndLocking() throws Exception {
      var result = measured(scan(K)).result();
      // 首建用独立空库，避免与保护保留行的触发器混用。
      try (var fresh = TransitTestStorage.open(dir.resolve("fresh"))) {
        var empty = fresh.provider();
        var delta = GraphDelta.full(GraphDelta.Stored.read(empty, WORLD), result, Set.of());
        var receipt = delta.commit(empty, () -> {});
        assertTrue(empty.railGraphSnapshots().findByWorld(WORLD).isPresent());
        delta.undo(empty, receipt);
        var restored = GraphDelta.Stored.read(empty, WORLD);
        assertTrue(restored.signs().isEmpty());
        assertTrue(restored.nodes().isEmpty());
        assertTrue(restored.edges().isEmpty());
        assertTrue(restored.metadata().isEmpty());
        assertTrue(restored.locking().isEmpty());
      }
    }

    /** 后台已归还 SQLite 的唯一连接，主线程尚未发布。两个世界的重载资格互不干扰。 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void commitsBeforePublishingAndReleasesOnlyLocalBlocks(boolean rebuild) {
      var preview = confirm(rebuild);
      var originalRegistry = registry.snapshotInfos();
      background();
      assertEquals(1, writers.size());
      assertSame(before, service.getSnapshot(world).orElseThrow().graph());
      assertEquals(originalRegistry, registry.snapshotInfos());
      assertEquals(Set.of(local, foreign), service.pendingRebuildCells(WORLD));
      assertEquals(List.of(foreign), provider.railPendingRebuildCells().listByWorld(WORLD));
      assertEquals(
          Set.copyOf(preview.result().nodes()),
          Set.copyOf(provider.railNodes().listByWorld(WORLD)));
      var reload = mock(StorageProvider.class);
      var callback = mock(Runnable.class);
      service.reloadFromStorage(reload, world, Runnable::run, callback);
      org.mockito.Mockito.verifyNoInteractions(reload);
      verify(callback).run();
      var deferred = mock(Runnable.class);
      assertTrue(service.deferUntilGraphWriteDone(WORLD, deferred));
      assertFalse(service.deferUntilGraphWriteDone(UUID.randomUUID(), deferred));
      verify(deferred, never()).run();
      main.remove().run();
      verify(deferred).run();
      assertSame(preview.edit().graph(), service.getSnapshot(world).orElseThrow().graph());
      assertEquals(Set.of(foreign), service.pendingRebuildCells(WORLD));
      assertEquals(List.of(foreign), provider.railPendingRebuildCells().listByWorld(WORLD));
      assertEquals(1, writers.size());
      assertOtherOperator(before, service.getSnapshot(world).orElseThrow().graph());
    }

    /** SQL 已提交后才出现冲突。撤回同样只碰本段，注册表、旧图、邻线封锁、限速和联锁证据都要保留。 */
    @ParameterizedTest
    @EnumSource(LateChange.class)
    void lateChangesUndoExactRowsAndKeepWorldReserved(LateChange change) {
      var originalRegistry = registry.snapshotInfos();
      var oldEdges = provider.railEdges().listByWorld(WORLD);
      var oldLock = provider.railInterlockingSnapshots().findByWorld(WORLD);
      var preview = confirm(change != LateChange.CLAIM);
      var oldPending = provider.railPendingRebuildCells().listByWorld(WORLD);
      background();
      assertEquals(1, writers.size());
      var later =
          new RailNodeRecord(
              WORLD, X, NodeType.STATION, 88, 70, 0, Optional.of(X.value()), Optional.empty());
      switch (change) {
        case CLAIM -> when(occupancy.snapshotClaims())
            .thenReturn(
                List.of(
                    new OccupancyClaim(
                        OccupancyResource.forNode(X),
                        "KL",
                        Optional.empty(),
                        Instant.now(),
                        Duration.ZERO,
                        Optional.empty())));
        case QUEUE -> when(((OccupancyQueueSupport) occupancy).snapshotQueues())
            .thenReturn(
                List.of(
                    new OccupancyQueueSnapshot(
                        OccupancyResource.forNode(X),
                        Optional.empty(),
                        0,
                        List.of(mock(OccupancyQueueEntry.class)))));
        case GUARD -> service.setSnapshotActivationGuard(scope -> Optional.of("KL"));
        case CANCEL -> manager()
            .commandExecutor()
            .executeCommand(player, "fta graph cancel")
            .join();
        case ROUTES -> cache.clear();
        case PERMISSION -> when(player.hasPermission(anyString())).thenReturn(false);
        case SIGN -> provider.railNodes().upsert(later);
      }
      main.remove().run();
      assertEquals(1, worker.size());
      assertEquals(1, writers.size());
      command.startLocalEdit(player, X, Optional.empty(), false, 10, 256);
      assertEquals(1, worker.size(), "撤回期间不能在本世界另起建图任务");
      finish();
      assertEquals(2, writers.size());
      assertSame(before, service.getSnapshot(world).orElseThrow().graph());
      assertEquals(originalRegistry, registry.snapshotInfos());
      var expected = new HashSet<>(rows);
      if (change == LateChange.SIGN) {
        expected.removeIf(row -> row.nodeId().equals(X));
        expected.add(later);
      }
      assertEquals(expected, Set.copyOf(provider.railNodes().listByWorld(WORLD)));
      assertEquals(Set.copyOf(rows), Set.copyOf(provider.railSnapshotNodes().listByWorld(WORLD)));
      assertEquals(oldEdges, provider.railEdges().listByWorld(WORLD));
      assertEquals(oldLock, provider.railInterlockingSnapshots().findByWorld(WORLD));
      assertEquals(
          Optional.of(preview.baseline().snapshot()),
          provider.railGraphSnapshots().findByWorld(WORLD));
      assertEquals(List.of(override), provider.railEdgeOverrides().listByWorld(WORLD));
      var restored = provider.railPendingRebuildCells().listByWorld(WORLD);
      assertEquals(Set.copyOf(oldPending), Set.copyOf(restored));
      for (var cell : restored) {
        assertEquals(oldPending.get(oldPending.indexOf(cell)).firstSeen(), cell.firstSeen());
      }
      assertFalse(service.deferUntilGraphWriteDone(WORLD, () -> {}));
      command.startLocalEdit(player, X, Optional.empty(), false, 10, 256);
      assertEquals(1, worker.size(), "撤回完成后应释放任务位");
    }

    @Test
    void cancelBeforeTransactionNeverWritesOrStartsAnotherJob() {
      var preview = confirm(true);
      manager().commandExecutor().executeCommand(player, "fta graph cancel").join();
      command.applyLocalEdit(player, preview.token().toString());
      assertEquals(1, worker.size());
      finish();
      assertTrue(writers.isEmpty());
      assertSame(before, service.getSnapshot(world).orElseThrow().graph());
      assertEquals(Set.copyOf(rows), Set.copyOf(provider.railNodes().listByWorld(WORLD)));
      assertFalse(service.deferUntilGraphWriteDone(WORLD, () -> {}));
    }

    @Test
    void rejectedWriteNeverFallsBackToMainThread() {
      begin(true);
      background();
      doThrow(new java.util.concurrent.RejectedExecutionException())
          .when(scheduler)
          .runTaskAsynchronously(any(), any(Runnable.class));
      main.remove().run();
      assertTrue(worker.isEmpty());
      assertTrue(writers.isEmpty());
      assertSame(before, service.getSnapshot(world).orElseThrow().graph());
      assertFalse(service.deferUntilGraphWriteDone(WORLD, () -> {}));
    }

    @Test
    void rejectedMainCallbackUndoesOnWorkerAndReleasesJob() {
      var preview = confirm(false);
      doThrow(new java.util.concurrent.RejectedExecutionException())
          .when(scheduler)
          .runTask(any(), any(Runnable.class));
      background();
      assertEquals(2, writers.size());
      assertTrue(main.isEmpty());
      assertSame(before, service.getSnapshot(world).orElseThrow().graph());
      assertEquals(
          Optional.of(preview.baseline().snapshot()),
          provider.railGraphSnapshots().findByWorld(WORLD));
      assertEquals(Set.copyOf(rows), Set.copyOf(provider.railSnapshotNodes().listByWorld(WORLD)));
      assertFalse(service.deferUntilGraphWriteDone(WORLD, () -> {}));
      command.startLocalEdit(player, X, Optional.empty(), false, 10, 256);
      assertEquals(1, worker.size());
    }

    @Test
    void undoDoesNotOverwriteSuccessorSnapshot() {
      var preview = confirm(true);
      background();
      cache.clear();
      main.remove().run();
      var successor =
          new RailGraphSnapshotRecord(
              WORLD,
              Instant.ofEpochMilli(12345),
              preview.result().nodes().size(),
              preview.result().graph().edges().size(),
              "newer");
      provider.railGraphSnapshots().save(successor);
      finish();
      verify(locale).component("command.graph.local.undo-failed");
      assertEquals(Optional.of(successor), provider.railGraphSnapshots().findByWorld(WORLD));
      assertEquals(
          Set.copyOf(preview.result().nodes()),
          Set.copyOf(provider.railSnapshotNodes().listByWorld(WORLD)));
      assertSame(before, service.getSnapshot(world).orElseThrow().graph());
      assertEquals(List.of(override), provider.railEdgeOverrides().listByWorld(WORLD));
    }

    @Test
    void changeDuringTransactionRollsBackWithoutSecondWrite() {
      var watched = storage.provider().orElseThrow();
      var edges = spy(provider.railEdges());
      doAnswer(
              call -> {
                call.callRealMethod();
                service.recordTrackSourceChange(WORLD);
                return null;
              })
          .when(edges)
          .applyChanges(any(), any(), any());
      doReturn(edges).when(watched).railEdges();
      var preview = confirm(true);
      finish();
      verify(edges).applyChanges(any(), any(), any());
      assertEquals(1, writers.size());
      assertTrue(worker.isEmpty());
      assertEquals(
          Optional.of(preview.baseline().snapshot()),
          provider.railGraphSnapshots().findByWorld(WORLD));
      assertEquals(
          Set.of(local, foreign),
          Set.copyOf(provider.railPendingRebuildCells().listByWorld(WORLD)));
      assertEquals(Set.copyOf(rows), Set.copyOf(provider.railSnapshotNodes().listByWorld(WORLD)));
      assertEquals(Set.copyOf(rows), Set.copyOf(provider.railNodes().listByWorld(WORLD)));
      assertSame(before, service.getSnapshot(world).orElseThrow().graph());
    }
  }

  @Test
  void deleteHereRefusesMixedComponentsEvenFromAnInteriorNode() {
    assertThrows(
        IllegalArgumentException.class, () -> RailGraphLocalEdit.deleteComponent(base(X), A));
    assertEquals(3, RailGraphLocalEdit.deleteComponent(scan(X), A).removedNodes());
  }

  @Test
  void aSignOnACrossOperatorBoundaryCannotBeRenamedByBuild() {
    var before = graph(List.of(station(X, 10), station(Z, 30)), edge(X, Z));
    var after = graph(List.of(station(K, 10), station(Z, 30)), edge(K, Z));
    assertThrows(
        IllegalArgumentException.class,
        () -> RailGraphMerger.appendOrReplaceComponents(before, after));
  }

  @Test
  void deletePreservesAlreadyCorrectedRegistrationOnTheSameBlock() {
    var duplicate =
        graph(
            List.of(station(A, 0), station(X, 10), station(K, 10), station(B, 20)),
            edge(A, X),
            edge(X, B),
            edge(A, K),
            edge(K, B));
    var preview =
        LocalGraphPreview.create(
            baseline(duplicate), RailGraphLocalEdit.delete(duplicate, X), service);
    var plugin = mock(FetaruteTCAddon.class);
    when(plugin.getDataFolder()).thenReturn(new java.io.File("."));
    var registry = new SignNodeRegistry();
    when(plugin.getSignNodeRegistry()).thenReturn(registry);
    var command = new FtaGraphCommand(plugin);
    var world = mock(World.class);
    when(world.getUID()).thenReturn(WORLD);
    when(world.getName()).thenReturn("Towny");
    command.syncSignNodeRegistry(world, FtaGraphCommand.nodeRecordsFromGraph(WORLD, scan(K)));
    assertEquals(List.of(K), preview.registryNodes().stream().map(RailNodeRecord::nodeId).toList());
    preview.verifyRegistry(registry);
    command.syncSignNodeRegistry(world, FtaGraphCommand.nodeRecordsFromGraph(WORLD, scan(Z)));
    assertThrows(IllegalStateException.class, () -> preview.verifyRegistry(registry));
  }

  @Test
  void pendingRebuildOnSharedCellIsNotReleasedByALocalScan() {
    var before = base(X);
    var attempted = repair(before);
    var cell = new RailFootprintCell(edge(A, K).hashCode(), 70, 0);
    var away = new RailFootprintCell(FOREIGN.hashCode(), 70, 0);
    attempted.validatePending(Set.of(PendingRebuildCell.trackEdit(away)));
    assertThrows(
        IllegalArgumentException.class,
        () -> attempted.validatePending(Set.of(new PendingRebuildCell(cell, Optional.of(Z)))));
    var colliding =
        new RailGraphLocalEdit(
            before,
            attempted.graph(),
            Optional.of(before),
            "31",
            attempted.oldNodes(),
            attempted.oldEdges());
    assertThrows(
        IllegalArgumentException.class,
        () -> colliding.validatePending(Set.of(PendingRebuildCell.trackEdit(away))));
  }

  /** 站前有道岔时可以把边界收在道岔，但不能借无运营商编号的道岔删到邻线。 */
  @Test
  void switcherAsBoundaryRequiresAllExitsToHaveTheSameOwner() {
    var local = NodeId.of("31:S:WJR:2");
    var branch =
        graph(
            List.of(
                station(A, 0), station(local, 2), station(SW, 5), station(X, 10), station(B, 20)),
            edge(A, SW),
            edge(local, SW),
            edge(SW, X),
            edge(X, B));
    var measured =
        graph(List.of(station(SW, 5), station(K, 10), station(B, 20)), edge(SW, K), edge(K, B));
    var edit = RailGraphLocalEdit.rebuild(branch, SW, B, measured(measured));
    edit.validate(edge(A, SW)::equals);
    assertEquals(branch.findEdge(edge(A, SW)), edit.graph().findEdge(edge(A, SW)));
    assertEquals(branch.findEdge(edge(local, SW)), edit.graph().findEdge(edge(local, SW)));
    assertEquals(Set.of(X), RailGraphLocalEdit.delete(branch, X).removed());
    var shared =
        graph(
            List.of(station(A, 0), station(Z, 2), station(SW, 5), station(X, 10), station(B, 20)),
            edge(A, SW),
            edge(Z, SW),
            edge(SW, X),
            edge(X, B));
    assertThrows(IllegalArgumentException.class, () -> RailGraphLocalEdit.delete(shared, X));
    assertThrows(
        IllegalArgumentException.class,
        () -> RailGraphLocalEdit.rebuild(shared, SW, B, measured(measured)));
  }
}
