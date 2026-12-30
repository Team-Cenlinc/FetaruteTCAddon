package org.fetarute.fetaruteTCAddon.dispatcher.graph.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import org.bukkit.World;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.ExploredRailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphInterlockingSupport;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockIds;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockShortfallReport;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockSpans;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockSplit;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeOverrideRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.junit.jupiter.api.Test;

class RailGraphBuildJobTest {

  @Test
  void assembledGraphImmediatelyCarriesCapturedWorldInterlockingState() {
    UUID worldId = UUID.fromString("11111111-2222-3333-4444-555555555555");
    NodeId a = NodeId.of("A");
    NodeId b = NodeId.of("B");
    EdgeId edgeId = EdgeId.undirected(a, b);
    RailEdgeFootprint footprint =
        new RailEdgeFootprint(
            RailEdgeFootprint.CURRENT_FORMAT_VERSION, true, Set.of(new RailFootprintCell(1, 2, 3)));

    RailGraph graph =
        RailGraphBuildJob.buildGraph(
            worldId,
            List.of(node(worldId, a, 0), node(worldId, b, 2)),
            Map.of(edgeId, new ExploredRailEdge(2, footprint)));

    RailGraphInterlockingSupport support =
        assertInstanceOf(RailGraphInterlockingSupport.class, graph);
    assertTrue(support.interlockingState().available());
    assertTrue(support.interlockingState().coverage().complete());
    assertEquals(0, support.interlockingState().indexedZoneCellCount());
  }

  @Test
  void partialWorldDiscoveryCannotPublishCompleteEdgeFootprints() {
    EdgeId edgeId = EdgeId.undirected(NodeId.of("A"), NodeId.of("B"));
    ExploredRailEdge captured =
        new ExploredRailEdge(
            2,
            new RailEdgeFootprint(
                RailEdgeFootprint.CURRENT_FORMAT_VERSION,
                true,
                Set.of(new RailFootprintCell(1, 2, 3))));

    ExploredRailEdge published =
        RailGraphBuildJob.applyBuildCompletion(
                Map.of(edgeId, captured), RailGraphBuildCompletion.PARTIAL_UNLOADED_CHUNKS)
            .get(edgeId);

    assertEquals(captured.footprint().cells(), published.footprint().cells());
    assertFalse(published.footprint().complete());
  }

  @Test
  void unresolvedNodeAnchorCannotPublishCompleteEdgeFootprints() {
    EdgeId edgeId = EdgeId.undirected(NodeId.of("A"), NodeId.of("B"));
    ExploredRailEdge captured =
        new ExploredRailEdge(
            2,
            new RailEdgeFootprint(
                RailEdgeFootprint.CURRENT_FORMAT_VERSION,
                true,
                Set.of(new RailFootprintCell(1, 2, 3))));

    ExploredRailEdge published =
        RailGraphBuildJob.applyBuildCompletion(
                Map.of(edgeId, captured), RailGraphBuildCompletion.COMPLETE, false)
            .get(edgeId);

    assertFalse(published.footprint().complete());
  }

  @Test
  void autoBlockSplitReplacesTheEdgeWithAnonymousNodesAndSubEdges() {
    UUID worldId = UUID.randomUUID();
    NodeId a = NodeId.of("OP:A:B:1:001");
    NodeId b = NodeId.of("OP:A:B:1:002");
    EdgeId named = EdgeId.undirected(a, b);

    RailGraph graph =
        RailGraphBuildJob.buildGraph(
            worldId,
            List.of(node(worldId, a, 0), node(worldId, b, 300)),
            Map.of(named, splitEdge(a)));

    RailNode first = graph.findNode(AUTO_1).orElseThrow();
    assertEquals(NodeType.AUTO_BLOCK, first.type());
    assertEquals(100, first.worldPosition().getBlockX());
    assertEquals(64, first.worldPosition().getBlockY());
    assertEquals(NodeType.AUTO_BLOCK, graph.findNode(AUTO_2).orElseThrow().type());
    assertTrue(graph.findEdge(named).isEmpty());
    Set<EdgeId> subEdges =
        Set.of(
            EdgeId.undirected(a, AUTO_1),
            EdgeId.undirected(AUTO_1, AUTO_2),
            EdgeId.undirected(AUTO_2, b));
    assertEquals(4, graph.nodes().size());
    assertEquals(3, graph.edges().size());
    assertEquals(100, graph.findEdge(EdgeId.undirected(a, AUTO_1)).orElseThrow().lengthBlocks());
    assertEquals(
        100, graph.findEdge(EdgeId.undirected(AUTO_1, AUTO_2)).orElseThrow().lengthBlocks());
    assertEquals(100, graph.findEdge(EdgeId.undirected(AUTO_2, b)).orElseThrow().lengthBlocks());
    var state = ((RailGraphInterlockingSupport) graph).interlockingState();
    assertEquals(subEdges, state.participatingFootprints().keySet());
    assertTrue(state.coverage().complete());
    assertEquals(0, state.exactZoneCount(), "相邻子区间只在闭塞点那段轨道上重合，不生成联锁区");
    assertEquals(
        List.of(a, AUTO_1, AUTO_2, b), AutoBlockSpans.byNamedEdge(graph).get(named).nodes());
  }

  @Test
  void sharedFirstAnchorKeepsSeparatePathsAndPhysicalInterlocking() {
    UUID world = UUID.randomUUID();
    var a = NodeId.of("A");
    var b = NodeId.of("B");
    var c = NodeId.of("C");
    var d = NodeId.of("D");
    var ab = EdgeId.undirected(a, b);
    var cd = EdgeId.undirected(c, d);
    var last = new RailBlockPos(450, 64, 0);
    var other = AutoBlockIds.nodeIdFor("world", last);
    var second =
        new AutoBlockSplit(
            c,
            List.of(
                new AutoBlockSplit.Anchor(AUTO_1, BLOCK_1), new AutoBlockSplit.Anchor(other, last)),
            List.of(100, 110, 90),
            List.of(cells(400, 100), cells(100, 450), cells(450, 500)));
    var edges =
        Map.of(
            ab,
            splitEdge(a),
            cd,
            new ExploredRailEdge(
                300,
                new RailEdgeFootprint(1, true, cells(400, 100, 450, 500)),
                Optional.of(second)));
    var graph =
        RailGraphBuildJob.buildGraph(
            world,
            List.of(
                node(world, a, 0), node(world, b, 300), node(world, c, 400), node(world, d, 500)),
            edges);
    assertTrue(graph.findNode(AUTO_1).isEmpty());
    var spans = AutoBlockSpans.byNamedEdge(graph);
    assertEquals(List.of(a, AUTO_2, b), spans.get(ab).nodes());
    assertEquals(List.of(c, other, d), spans.get(cd).nodes());
    var state = ((RailGraphInterlockingSupport) graph).interlockingState();
    var firstZone = state.zoneKeysForEdge(EdgeId.undirected(a, AUTO_2));
    assertFalse(firstZone.isEmpty());
    assertEquals(firstZone, state.zoneKeysForEdge(EdgeId.undirected(c, other)));
    World level = mock(World.class);
    when(level.getUID()).thenReturn(world);
    when(level.getName()).thenReturn("world");
    var service = new RailGraphService();
    service.putSnapshot(level, graph, Instant.EPOCH);
    service.putEdgeOverride(
        new RailEdgeOverrideRecord(
            world,
            ab,
            OptionalDouble.of(5.0),
            OptionalDouble.empty(),
            Optional.empty(),
            true,
            Optional.empty(),
            Instant.EPOCH));
    var overrides = service.edgeOverrides(world);
    for (var sub : spans.get(ab).subEdges()) {
      assertTrue(overrides.get(sub).blockedManual());
      assertEquals(OptionalDouble.of(5.0), overrides.get(sub).speedLimitBlocksPerSecond());
    }
    assertTrue(spans.get(cd).subEdges().stream().noneMatch(overrides::containsKey));
    var reports = AutoBlockShortfallReport.collect(edges, graph);
    assertEquals(2, reports.size());
    for (var report : reports) {
      assertEquals(2, report.shortfall().wanted());
      assertEquals(1, report.shortfall().placed());
      assertEquals(Optional.of(BLOCK_1), report.shortfall().location());
    }
  }

  @Test
  void crossTrackEdgeCarryingASplitIsStillFiltered() {
    // 同一区间不同股道之间的直连是探索误连：先切的话子区间一端变成闭塞点，就过滤不掉了
    UUID worldId = UUID.randomUUID();
    NodeId track1 = NodeId.of("OP:X:Y:1:001");
    NodeId track2 = NodeId.of("OP:X:Y:2:001");

    RailGraph graph =
        RailGraphBuildJob.buildGraph(
            worldId,
            List.of(node(worldId, track1, 0), node(worldId, track2, 300)),
            Map.of(EdgeId.undirected(track1, track2), splitEdge(track1)));

    assertTrue(graph.edges().isEmpty());
    assertEquals(Set.of(track1, track2), nodeIds(graph));
  }

  @Test
  void withAutoBlockNodesAppendsAutoRecordsAfterSignNodes() {
    UUID worldId = UUID.randomUUID();
    NodeId a = NodeId.of("OP:A:B:1:001");
    NodeId b = NodeId.of("OP:A:B:1:002");
    List<RailNodeRecord> signNodes = List.of(node(worldId, a, 0), node(worldId, b, 300));
    RailGraph graph =
        RailGraphBuildJob.buildGraph(
            worldId, signNodes, Map.of(EdgeId.undirected(a, b), splitEdge(a)));

    List<RailNodeRecord> records = RailGraphBuildJob.withAutoBlockNodes(worldId, signNodes, graph);

    assertEquals(signNodes, records.subList(0, 2));
    assertEquals(4, records.size());
    Map<NodeId, RailNodeRecord> autos = new java.util.HashMap<>();
    records.subList(2, 4).forEach(record -> autos.put(record.nodeId(), record));
    assertEquals(
        new RailNodeRecord(
            worldId, AUTO_1, NodeType.AUTO_BLOCK, 100, 64, 0, Optional.empty(), Optional.empty()),
        autos.get(AUTO_1));
    assertEquals(
        new RailNodeRecord(
            worldId, AUTO_2, NodeType.AUTO_BLOCK, 200, 64, 0, Optional.empty(), Optional.empty()),
        autos.get(AUTO_2));
  }

  @Test
  void withAutoBlockNodesKeepsSignNodesWhenNothingWasSplit() {
    UUID worldId = UUID.randomUUID();
    List<RailNodeRecord> signNodes =
        List.of(node(worldId, NodeId.of("A"), 0), node(worldId, NodeId.of("B"), 2));
    RailGraph graph = RailGraphBuildJob.buildGraph(worldId, signNodes, Map.of());

    assertEquals(signNodes, RailGraphBuildJob.withAutoBlockNodes(worldId, signNodes, graph));
  }

  @Test
  void buildCompletionDowngradeKeepsTheSplit() {
    NodeId a = NodeId.of("A");
    EdgeId edgeId = EdgeId.undirected(a, NodeId.of("B"));
    ExploredRailEdge captured = splitEdge(a);

    ExploredRailEdge partial =
        RailGraphBuildJob.applyBuildCompletion(
                Map.of(edgeId, captured), RailGraphBuildCompletion.PARTIAL_UNLOADED_CHUNKS)
            .get(edgeId);
    ExploredRailEdge unresolved =
        RailGraphBuildJob.applyBuildCompletion(
                Map.of(edgeId, captured), RailGraphBuildCompletion.COMPLETE, false)
            .get(edgeId);
    ExploredRailEdge complete =
        RailGraphBuildJob.applyBuildCompletion(
                Map.of(edgeId, captured), RailGraphBuildCompletion.COMPLETE)
            .get(edgeId);

    assertFalse(partial.footprint().complete());
    assertEquals(captured.autoBlockSplit(), partial.autoBlockSplit());
    assertEquals(captured.autoBlockSplit(), unresolved.autoBlockSplit());
    assertEquals(captured.autoBlockSplit(), complete.autoBlockSplit());
  }

  private static final RailBlockPos BLOCK_1 = new RailBlockPos(100, 64, 0);
  private static final RailBlockPos BLOCK_2 = new RailBlockPos(200, 64, 0);
  private static final NodeId AUTO_1 = AutoBlockIds.nodeIdFor("world", BLOCK_1);
  private static final NodeId AUTO_2 = AutoBlockIds.nodeIdFor("world", BLOCK_2);

  /** 长 300 的区间，从 {@code from} 一端起在 100、200 处各放一个闭塞点。 */
  private static ExploredRailEdge splitEdge(NodeId from) {
    AutoBlockSplit split =
        new AutoBlockSplit(
            from,
            List.of(
                new AutoBlockSplit.Anchor(AUTO_1, BLOCK_1),
                new AutoBlockSplit.Anchor(AUTO_2, BLOCK_2)),
            List.of(100, 100, 100),
            List.of(cells(0, 100), cells(100, 200), cells(200, 300)));
    return new ExploredRailEdge(
        300,
        new RailEdgeFootprint(
            RailEdgeFootprint.CURRENT_FORMAT_VERSION, true, cells(0, 100, 200, 300)),
        Optional.of(split));
  }

  private static Set<RailFootprintCell> cells(int... xs) {
    Set<RailFootprintCell> cells = new java.util.TreeSet<>();
    for (int x : xs) {
      cells.add(new RailFootprintCell(x, 64, 0));
    }
    return cells;
  }

  private static Set<NodeId> nodeIds(RailGraph graph) {
    Set<NodeId> ids = new java.util.HashSet<>();
    graph.nodes().forEach(node -> ids.add(node.id()));
    return ids;
  }

  private static RailNodeRecord node(UUID worldId, NodeId nodeId, int x) {
    return new RailNodeRecord(
        worldId, nodeId, NodeType.WAYPOINT, x, 0, 0, Optional.empty(), Optional.empty());
  }
}
