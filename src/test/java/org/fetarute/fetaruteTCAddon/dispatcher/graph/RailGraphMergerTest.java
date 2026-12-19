package org.fetarute.fetaruteTCAddon.dispatcher.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockSpans;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.junit.jupiter.api.Test;

final class RailGraphMergerTest {

  @Test
  void appendsWhenNoNodeOverlap() {
    RailGraph base = graph(Set.of(node("A"), node("B")), Set.of(edge("A", "B", 5)), Set.of());
    RailGraph update = graph(Set.of(node("X"), node("Y")), Set.of(edge("X", "Y", 7)), Set.of());

    RailGraphMerger.MergeResult merged = RailGraphMerger.appendOrReplaceComponents(base, update);

    assertEquals(RailGraphMerger.MergeAction.APPEND, merged.action());
    assertEquals(0, merged.removedEdges());
    assertEquals(4, merged.totalNodes());
    assertEquals(2, merged.totalEdges());
    assertTrue(merged.graph().findNode(NodeId.of("A")).isPresent());
    assertTrue(merged.graph().findNode(NodeId.of("X")).isPresent());
  }

  @Test
  void replacesOverlappedComponent() {
    RailGraph base =
        graph(
            Set.of(node("A"), node("B"), node("X"), node("Y")),
            Set.of(edge("A", "B", 5), edge("X", "Y", 7)),
            Set.of());
    RailGraph update =
        graph(
            Set.of(node("X"), node("Y"), node("Z")),
            Set.of(edge("X", "Z", 2), edge("Z", "Y", 3)),
            Set.of());

    RailGraphMerger.MergeResult merged = RailGraphMerger.appendOrReplaceComponents(base, update);

    // 新行为：保守合并不会删除分量外的节点，只会替换"两端都在 update 中"的边
    assertEquals(RailGraphMerger.MergeAction.REPLACE_EDGES, merged.action());
    // 不再删除整个分量，所以 replacedComponentCount/removedNodes 为 0
    // X-Y 边会被删除（因为 X、Y 都在 update 中）
    assertEquals(1, merged.removedEdges());
    // 所有 5 个节点都保留
    assertEquals(5, merged.totalNodes());
    // A-B (保留) + X-Z (新) + Z-Y (新) = 3
    assertEquals(3, merged.totalEdges());

    assertTrue(merged.graph().findNode(NodeId.of("A")).isPresent());
    assertTrue(merged.graph().findNode(NodeId.of("B")).isPresent());
    assertTrue(merged.graph().findNode(NodeId.of("X")).isPresent());
    assertTrue(merged.graph().findNode(NodeId.of("Y")).isPresent());
    assertTrue(merged.graph().findNode(NodeId.of("Z")).isPresent());
    // X-Y 旧边被 update 的新边替换（update 没有 X-Y，所以被删除）
    assertFalse(
        merged.graph().edges().stream()
            .anyMatch(e -> e.id().equals(EdgeId.undirected(NodeId.of("X"), NodeId.of("Y")))));
  }

  @Test
  void preservesBlockedEdgesWhenAppending() {
    EdgeId blocked = EdgeId.undirected(NodeId.of("A"), NodeId.of("B"));
    RailGraph base =
        graph(Set.of(node("A"), node("B")), Set.of(edge("A", "B", 5)), Set.of(blocked));
    RailGraph update = graph(Set.of(node("X"), node("Y")), Set.of(edge("X", "Y", 7)), Set.of());

    RailGraphMerger.MergeResult merged = RailGraphMerger.appendOrReplaceComponents(base, update);

    assertTrue(merged.graph().isBlocked(blocked));
  }

  @Test
  void upsertKeepsBaseNodesAndOverwritesEdges() {
    EdgeId blocked = EdgeId.undirected(NodeId.of("A"), NodeId.of("B"));
    RailGraph base =
        graph(
            Set.of(node("A"), node("B"), node("X"), node("Y")),
            Set.of(edge("A", "B", 5), edge("X", "Y", 7)),
            Set.of(blocked));
    RailGraph update =
        graph(
            Set.of(node("X"), node("Y"), node("Z")),
            Set.of(edge("X", "Y", 9), edge("Y", "Z", 2)),
            Set.of());

    RailGraphMerger.MergeResult merged = RailGraphMerger.upsert(base, update);

    assertEquals(RailGraphMerger.MergeAction.UPSERT, merged.action());
    assertEquals(0, merged.removedEdges());
    assertEquals(5, merged.totalNodes());
    assertEquals(3, merged.totalEdges());
    assertTrue(merged.graph().findNode(NodeId.of("A")).isPresent());
    assertTrue(merged.graph().findNode(NodeId.of("B")).isPresent());
    assertTrue(merged.graph().isBlocked(blocked));
    // 局部合并取最短长度：base X-Y=7, update X-Y=9 -> 合并后应为 7
    assertTrue(
        merged.graph().edges().stream()
            .anyMatch(
                edge ->
                    edge.id().equals(EdgeId.undirected(NodeId.of("X"), NodeId.of("Y")))
                        && edge.lengthBlocks() == 7));
  }

  @Test
  void mergedNodeTakesDoorDirectionFromTheRescannedSign() {
    RailGraph base =
        graph(
            Set.of(station("A", "NORTH"), station("B", "SOUTH"), station("C", "EAST")),
            Set.of(edge("A", "B", 5), edge("B", "C", 5)),
            Set.of());
    RailGraph update =
        graph(
            Set.of(station("A", "BOTH"), station("B", null)), Set.of(edge("A", "B", 5)), Set.of());

    RailGraph merged = RailGraphMerger.upsert(base, update).graph();

    assertEquals(
        Optional.of("BOTH"), merged.findNode(NodeId.of("A")).orElseThrow().doorDirection());
    assertEquals(
        Optional.empty(),
        merged.findNode(NodeId.of("B")).orElseThrow().doorDirection(),
        "牌子上删掉了开门方向：随之清空，不沿用旧值");
    assertEquals(
        Optional.of("EAST"),
        merged.findNode(NodeId.of("C")).orElseThrow().doorDirection(),
        "没重扫的节点原样保留");
  }

  @Test
  void mergingSeparatelyVerifiedUniversesFailsClosedUntilFullBuild() {
    UUID worldId = UUID.randomUUID();
    RailGraph base =
        verifiedGraph(worldId, Set.of(node("A"), node("B")), Set.of(edge("A", "B", 5)), Set.of());
    RailGraph update =
        verifiedGraph(worldId, Set.of(node("X"), node("Y")), Set.of(edge("X", "Y", 8)), Set.of());

    RailGraph merged = RailGraphMerger.upsert(base, update).graph();

    RailInterlockingState state = ((RailGraphInterlockingSupport) merged).interlockingState();
    assertTrue(state.available());
    assertFalse(state.coverage().complete());
    assertEquals(
        1, state.zoneKeysForEdge(EdgeId.undirected(NodeId.of("A"), NodeId.of("B"))).size());
    assertEquals(
        1, state.zoneKeysForEdge(EdgeId.undirected(NodeId.of("X"), NodeId.of("Y"))).size());
  }

  @Test
  void removesComponentBySeed() {
    RailGraph base =
        graph(
            Set.of(node("A"), node("B"), node("X"), node("Y"), node("Z")),
            Set.of(edge("A", "B", 5), edge("X", "Y", 7), edge("Y", "Z", 2)),
            Set.of());

    RailGraphMerger.RemoveResult removed =
        RailGraphMerger.removeComponents(base, Set.of(NodeId.of("X")));

    assertEquals(1, removed.removedComponentCount());
    assertEquals(3, removed.removedNodes());
    assertEquals(2, removed.removedEdges());
    assertEquals(2, removed.totalNodes());
    assertEquals(1, removed.totalEdges());
    assertTrue(removed.graph().findNode(NodeId.of("A")).isPresent());
    assertTrue(removed.graph().findNode(NodeId.of("B")).isPresent());
    assertFalse(removed.graph().findNode(NodeId.of("X")).isPresent());
  }

  @Test
  void removeComponentIgnoresUnknownSeed() {
    RailGraph base = graph(Set.of(node("A"), node("B")), Set.of(edge("A", "B", 5)), Set.of());

    RailGraphMerger.RemoveResult removed =
        RailGraphMerger.removeComponents(base, Set.of(NodeId.of("unknown")));

    assertEquals(0, removed.removedComponentCount());
    assertEquals(0, removed.removedNodes());
    assertEquals(0, removed.removedEdges());
    assertEquals(2, removed.totalNodes());
    assertEquals(1, removed.totalEdges());
  }

  @Test
  void removesMultipleComponentsWhenSeedsInDifferentComponents() {
    RailGraph base =
        graph(
            Set.of(node("A"), node("B"), node("X"), node("Y"), node("Z"), node("P"), node("Q")),
            Set.of(edge("A", "B", 5), edge("X", "Y", 7), edge("Y", "Z", 2), edge("P", "Q", 1)),
            Set.of());

    RailGraphMerger.RemoveResult removed =
        RailGraphMerger.removeComponents(base, Set.of(NodeId.of("X"), NodeId.of("P")));

    assertEquals(2, removed.removedComponentCount());
    assertEquals(5, removed.removedNodes());
    assertEquals(3, removed.removedEdges());
    assertEquals(2, removed.totalNodes());
    assertEquals(1, removed.totalEdges());
    assertTrue(removed.graph().findNode(NodeId.of("A")).isPresent());
    assertTrue(removed.graph().findNode(NodeId.of("B")).isPresent());
    assertTrue(removed.graph().findNode(NodeId.of("X")).isEmpty());
    assertTrue(removed.graph().findNode(NodeId.of("P")).isEmpty());
  }

  @Test
  void removesComponentOnceWhenSeedsOverlapSameComponent() {
    RailGraph base =
        graph(
            Set.of(node("A"), node("B"), node("X"), node("Y"), node("Z")),
            Set.of(edge("A", "B", 5), edge("X", "Y", 7), edge("Y", "Z", 2)),
            Set.of());

    RailGraphMerger.RemoveResult removed =
        RailGraphMerger.removeComponents(base, Set.of(NodeId.of("X"), NodeId.of("Z")));

    assertEquals(1, removed.removedComponentCount());
    assertEquals(3, removed.removedNodes());
    assertEquals(2, removed.removedEdges());
    assertEquals(2, removed.totalNodes());
    assertEquals(1, removed.totalEdges());
    assertTrue(removed.graph().findNode(NodeId.of("A")).isPresent());
    assertTrue(removed.graph().findNode(NodeId.of("B")).isPresent());
    assertTrue(removed.graph().findNode(NodeId.of("X")).isEmpty());
    assertTrue(removed.graph().findNode(NodeId.of("Z")).isEmpty());
  }

  @Test
  void preservesBlockedEdgesWhenRemovingOtherComponent() {
    EdgeId blocked = EdgeId.undirected(NodeId.of("A"), NodeId.of("B"));
    RailGraph base =
        graph(
            Set.of(node("A"), node("B"), node("X"), node("Y")),
            Set.of(edge("A", "B", 5), edge("X", "Y", 7)),
            Set.of(blocked));

    RailGraphMerger.RemoveResult removed =
        RailGraphMerger.removeComponents(base, Set.of(NodeId.of("X")));

    assertEquals(1, removed.removedComponentCount());
    assertEquals(2, removed.removedNodes());
    assertEquals(1, removed.removedEdges());
    assertEquals(2, removed.totalNodes());
    assertEquals(1, removed.totalEdges());
    assertTrue(removed.graph().isBlocked(blocked));
  }

  @Test
  void completeBuildMergeKeepsExactInterlockingAcrossBothBuilds() {
    UUID worldId = UUID.randomUUID();
    RailGraph base = footprintGraph(worldId, Map.of(edge("A", "B", 2), cells(0, 1)), Set.of());
    RailGraph update = footprintGraph(worldId, Map.of(edge("X", "Y", 2), cells(10, 11)), Set.of());

    RailGraph merged = RailGraphMerger.appendOrReplaceComponents(base, update).graph();

    RailInterlockingState state = stateOf(merged);
    assertTrue(state.coverage().complete());
    assertEquals(
        Set.of(edgeId("A", "B"), edgeId("X", "Y")), state.participatingFootprints().keySet());
  }

  @Test
  void overlapBetweenKeptAndRediscoveredEdgesBecomesAZone() {
    UUID worldId = UUID.randomUUID();
    RailGraph base = footprintGraph(worldId, Map.of(edge("A", "B", 3), cells(4, 5, 6)), Set.of());
    RailGraph update =
        footprintGraph(worldId, Map.of(edge("X", "Y", 3), cells(5, 20, 21)), Set.of());

    RailInterlockingState state =
        stateOf(RailGraphMerger.appendOrReplaceComponents(base, update).graph());

    Set<String> abZones = state.zoneKeysForEdge(edgeId("A", "B"));
    assertEquals(1, abZones.size());
    assertEquals(abZones, state.zoneKeysForEdge(edgeId("X", "Y")));
  }

  @Test
  void partialMergeKeepsFootprintsButPublishesIncomplete() {
    UUID worldId = UUID.randomUUID();
    RailGraph base = footprintGraph(worldId, Map.of(edge("A", "B", 2), cells(0, 1)), Set.of());
    RailGraph update = footprintGraph(worldId, Map.of(edge("X", "Y", 2), cells(10, 11)), Set.of());

    RailInterlockingState state = stateOf(RailGraphMerger.upsert(base, update).graph());

    assertFalse(state.coverage().complete());
    assertTrue(state.cellCoverageAvailable());
    assertEquals(
        Set.of(edgeId("A", "B"), edgeId("X", "Y")), state.participatingFootprints().keySet());
  }

  @Test
  void rediscoveredEdgeWithoutEvidenceDropsTheOldFootprint() {
    UUID worldId = UUID.randomUUID();
    RailGraph base =
        footprintGraph(
            worldId,
            Map.of(edge("A", "B", 2), cells(0, 1), edge("X", "Y", 2), cells(10, 11)),
            Set.of());
    RailGraph update = footprintGraph(worldId, Map.of(edge("A", "B", 4), Set.of()), Set.of());

    RailInterlockingState state =
        stateOf(RailGraphMerger.appendOrReplaceComponents(base, update).graph());

    assertFalse(state.coverage().complete());
    assertEquals(Set.of(edgeId("X", "Y")), state.participatingFootprints().keySet());
  }

  @Test
  void removingAComponentKeepsTheRemainingFootprints() {
    UUID worldId = UUID.randomUUID();
    RailGraph base =
        footprintGraph(
            worldId,
            Map.of(edge("A", "B", 2), cells(0, 1), edge("X", "Y", 2), cells(10, 11)),
            Set.of());

    RailGraph remaining = RailGraphMerger.removeComponents(base, Set.of(NodeId.of("A"))).graph();

    RailInterlockingState state = stateOf(remaining);
    assertTrue(state.coverage().complete());
    assertEquals(Set.of(edgeId("X", "Y")), state.participatingFootprints().keySet());
  }

  @Test
  void retainNodesDropsDeletedNodesWithTheirEdges() {
    UUID worldId = UUID.randomUUID();
    RailGraph base =
        footprintGraph(
            worldId,
            Map.of(edge("A", "B", 2), cells(0, 1), edge("B", "C", 2), cells(1, 2)),
            Set.of());

    RailGraph kept = RailGraphMerger.retainNodes(base, Set.of(NodeId.of("A"), NodeId.of("B")));

    assertEquals(2, kept.nodes().size());
    assertEquals(Set.of(edgeId("A", "B")), stateOf(kept).participatingFootprints().keySet());
    assertTrue(kept.findNode(NodeId.of("C")).isEmpty());
  }

  @Test
  void rediscoveredEdgeKeepsOldMetadataWhenUpdateHasNone() {
    EdgeId id = edgeId("X", "Y");
    RailEdgeMetadata metadata = new RailEdgeMetadata(Optional.empty(), Optional.empty());
    RailGraph base =
        graph(
            Set.of(node("X"), node("Y")),
            Set.of(new RailEdge(id, id.a(), id.b(), 9, 0.0, true, Optional.of(metadata))),
            Set.of());
    RailGraph update = graph(Set.of(node("X"), node("Y")), Set.of(edge("X", "Y", 7)), Set.of());

    RailEdge merged = RailGraphMerger.upsert(base, update).graph().edges().iterator().next();

    assertEquals(7, merged.lengthBlocks());
    assertEquals(Optional.of(metadata), merged.metadata());
  }

  @Test
  void completeBuildTakesRediscoveredLengthEvenWhenLonger() {
    RailGraph base = graph(Set.of(node("X"), node("Y")), Set.of(edge("X", "Y", 7)), Set.of());
    RailGraph update = graph(Set.of(node("X"), node("Y")), Set.of(edge("X", "Y", 9)), Set.of());

    RailEdge merged =
        RailGraphMerger.appendOrReplaceComponents(base, update).graph().edges().iterator().next();

    assertEquals(9, merged.lengthBlocks());
  }

  @Test
  void upsertNeverPublishesCompleteCatalogEvenWhenUpdateCoversEveryEdge() {
    UUID worldId = UUID.randomUUID();
    RailGraph base = footprintGraph(worldId, Map.of(edge("A", "B", 2), cells(0, 1)), Set.of());
    RailGraph update = footprintGraph(worldId, Map.of(edge("A", "B", 2), cells(0, 1)), Set.of());

    RailInterlockingState state = stateOf(RailGraphMerger.upsert(base, update).graph());

    assertFalse(state.coverage().complete());
    assertEquals(Set.of(edgeId("A", "B")), state.participatingFootprints().keySet());
  }

  @Test
  void upsertReplacesASpanWhoseAutoBlocksChanged() {
    RailGraph base =
        graph(
            Set.of(node("A"), node("B"), autoNode(N1)),
            Set.of(edge("A", N1, 150), edge(N1, "B", 150)),
            Set.of());
    RailGraph update =
        graph(
            Set.of(node("A"), node("B"), autoNode(M1), autoNode(M2)),
            Set.of(edge("A", M1, 100), edge(M1, M2, 100), edge(M2, "B", 100)),
            Set.of());

    RailGraph merged = RailGraphMerger.upsert(base, update).graph();

    assertTrue(merged.findNode(NodeId.of(N1)).isEmpty());
    assertFalse(merged.findEdge(edgeId("A", N1)).isPresent());
    assertFalse(merged.findEdge(edgeId(N1, "B")).isPresent());
    assertTrue(merged.findNode(NodeId.of(M1)).isPresent());
    assertTrue(merged.findNode(NodeId.of(M2)).isPresent());
    assertEquals(3, merged.edges().size());
    assertEquals(1, merged.edgesFrom(NodeId.of("A")).size(), "A–B 之间只剩一条进路");
    assertEquals(
        java.util.List.of(NodeId.of("A"), NodeId.of(M1), NodeId.of(M2), NodeId.of("B")),
        AutoBlockSpans.byNamedEdge(merged).get(edgeId("A", "B")).nodes());
  }

  @Test
  void upsertKeepsASpanWithTheSameAutoBlocks() {
    RailGraph base =
        graph(
            Set.of(node("A"), node("B"), autoNode(N1)),
            Set.of(edge("A", N1, 150), edge(N1, "B", 150)),
            Set.of());
    RailGraph update =
        graph(
            Set.of(node("A"), node("B"), autoNode(N1)),
            Set.of(edge("A", N1, 155), edge(N1, "B", 148)),
            Set.of());

    RailGraph merged = RailGraphMerger.upsert(base, update).graph();

    assertEquals(3, merged.nodes().size());
    assertEquals(150, merged.findEdge(edgeId("A", N1)).orElseThrow().lengthBlocks());
    assertEquals(148, merged.findEdge(edgeId(N1, "B")).orElseThrow().lengthBlocks());
    assertTrue(AutoBlockSpans.byNamedEdge(merged).containsKey(edgeId("A", "B")));
  }

  @Test
  void upsertReplacesADirectEdgeWithTheNewSpan() {
    RailGraph base = graph(Set.of(node("A"), node("B")), Set.of(edge("A", "B", 300)), Set.of());
    RailGraph update =
        graph(
            Set.of(node("A"), node("B"), autoNode(N1)),
            Set.of(edge("A", N1, 150), edge(N1, "B", 150)),
            Set.of());

    RailGraph merged = RailGraphMerger.upsert(base, update).graph();

    assertTrue(merged.findEdge(edgeId("A", "B")).isEmpty());
    assertEquals(2, merged.edges().size());
    assertTrue(AutoBlockSpans.byNamedEdge(merged).containsKey(edgeId("A", "B")));
  }

  @Test
  void upsertReplacesASpanWithTheNewDirectEdge() {
    RailGraph base =
        graph(
            Set.of(node("A"), node("B"), autoNode(N1)),
            Set.of(edge("A", N1, 150), edge(N1, "B", 150)),
            Set.of());
    RailGraph update = graph(Set.of(node("A"), node("B")), Set.of(edge("A", "B", 90)), Set.of());

    RailGraph merged = RailGraphMerger.upsert(base, update).graph();

    assertTrue(merged.findNode(NodeId.of(N1)).isEmpty());
    assertEquals(1, merged.edges().size());
    assertEquals(90, merged.findEdge(edgeId("A", "B")).orElseThrow().lengthBlocks());
  }

  @Test
  void upsertKeepsBaseSpansTheUpdateDidNotWalk() {
    RailGraph base =
        graph(
            Set.of(node("A"), node("B"), node("C"), autoNode(N1)),
            Set.of(edge("A", N1, 150), edge(N1, "B", 150), edge("B", "C", 20)),
            Set.of());
    RailGraph update = graph(Set.of(node("B"), node("C")), Set.of(edge("B", "C", 18)), Set.of());

    RailGraph merged = RailGraphMerger.upsert(base, update).graph();

    assertTrue(merged.findNode(NodeId.of(N1)).isPresent());
    assertTrue(AutoBlockSpans.byNamedEdge(merged).containsKey(edgeId("A", "B")));
    assertEquals(18, merged.findEdge(edgeId("B", "C")).orElseThrow().lengthBlocks());
  }

  @Test
  void completeBuildDropsBaseSpansWhoseEndpointsWereRebuilt() {
    RailGraph base =
        graph(
            Set.of(node("A"), node("B"), node("C"), autoNode(N1), autoNode(N2)),
            Set.of(edge("A", N1, 150), edge(N1, "B", 150), edge("B", N2, 80), edge(N2, "C", 80)),
            Set.of());
    RailGraph update =
        graph(
            Set.of(node("A"), node("B"), autoNode(M1)),
            Set.of(edge("A", M1, 140), edge(M1, "B", 140)),
            Set.of());

    RailGraph merged = RailGraphMerger.appendOrReplaceComponents(base, update).graph();

    assertTrue(merged.findNode(NodeId.of(N1)).isEmpty(), "两端都重建过的旧闭塞点去掉");
    assertFalse(merged.findEdge(edgeId("A", N1)).isPresent());
    assertFalse(merged.findEdge(edgeId(N1, "B")).isPresent());
    assertTrue(merged.findNode(NodeId.of(M1)).isPresent());
    assertEquals(
        java.util.List.of(NodeId.of("A"), NodeId.of(M1), NodeId.of("B")),
        AutoBlockSpans.byNamedEdge(merged).get(edgeId("A", "B")).nodes());
    assertTrue(merged.findNode(NodeId.of(N2)).isPresent(), "C 没重建，B–C 的闭塞点保留");
    assertTrue(AutoBlockSpans.byNamedEdge(merged).containsKey(edgeId("B", "C")));
  }

  @Test
  void completeBuildDropsTheOldSpanEvenWhenTheEndpointsNoLongerConnect() {
    RailGraph base =
        graph(
            Set.of(node("A"), node("B"), autoNode(N1)),
            Set.of(edge("A", N1, 150), edge(N1, "B", 150)),
            Set.of());
    RailGraph update = graph(Set.of(node("A"), node("B")), Set.of(), Set.of());

    RailGraph merged = RailGraphMerger.appendOrReplaceComponents(base, update).graph();

    assertTrue(merged.findNode(NodeId.of(N1)).isEmpty());
    assertTrue(merged.edges().isEmpty());
  }

  @Test
  void retainNodesKeepsAutoBlocksOfSpansWhoseEndpointsAreKept() {
    RailGraph base =
        graph(
            Set.of(node("A"), node("B"), node("C"), autoNode(N1), autoNode(N2)),
            Set.of(edge("A", N1, 150), edge(N1, "B", 150), edge("B", N2, 80), edge(N2, "C", 80)),
            Set.of());

    RailGraph kept = RailGraphMerger.retainNodes(base, Set.of(NodeId.of("A"), NodeId.of("B")));

    assertTrue(kept.findNode(NodeId.of(N1)).isPresent());
    assertTrue(kept.findEdge(edgeId("A", N1)).isPresent());
    assertTrue(kept.findEdge(edgeId(N1, "B")).isPresent());
    assertTrue(kept.findNode(NodeId.of(N2)).isEmpty(), "C 被删，B–C 的闭塞点跟着去掉");
    assertTrue(kept.findNode(NodeId.of("C")).isEmpty());
    assertEquals(2, kept.edges().size());
  }

  @Test
  void retainNodesDropsAutoBlocksWhenOneEndpointIsGone() {
    RailGraph base =
        graph(
            Set.of(node("A"), node("B"), autoNode(N1)),
            Set.of(edge("A", N1, 150), edge(N1, "B", 150)),
            Set.of());

    RailGraph kept = RailGraphMerger.retainNodes(base, Set.of(NodeId.of("A")));

    assertEquals(1, kept.nodes().size());
    assertTrue(kept.edges().isEmpty());
  }

  private static final String N1 = "AUTO:world:1:64:0";
  private static final String N2 = "AUTO:world:2:64:0";
  private static final String M1 = "AUTO:world:3:64:0";
  private static final String M2 = "AUTO:world:4:64:0";

  private static org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode autoNode(String id) {
    return new SignRailNode(
        NodeId.of(id),
        NodeType.AUTO_BLOCK,
        new Vector(0, 64, 0),
        Optional.empty(),
        Optional.empty());
  }

  private static RailGraph footprintGraph(
      UUID worldId,
      Map<
              RailEdge,
              Set<org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell>>
          edges,
      Set<EdgeId> blockedEdges) {
    Map<NodeId, org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode> nodesById = new HashMap<>();
    Map<EdgeId, RailEdge> edgesById = new HashMap<>();
    Map<EdgeId, org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint>
        footprints = new HashMap<>();
    edges.forEach(
        (edge, edgeCells) -> {
          nodesById.put(edge.from(), node(edge.from().value()));
          nodesById.put(edge.to(), node(edge.to().value()));
          edgesById.put(edge.id(), edge);
          footprints.put(
              edge.id(),
              new org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint(
                  1, true, edgeCells));
        });
    return new SimpleRailGraph(
        nodesById,
        edgesById,
        blockedEdges,
        RailInterlockingState.from(worldId, edgesById.keySet(), footprints));
  }

  private static Set<org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell>
      cells(int... xs) {
    Set<org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell> out =
        new java.util.HashSet<>();
    for (int x : xs) {
      out.add(
          new org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell(
              x, 64, 0));
    }
    return out;
  }

  private static RailInterlockingState stateOf(RailGraph graph) {
    return ((RailGraphInterlockingSupport) graph).interlockingState();
  }

  private static EdgeId edgeId(String a, String b) {
    return EdgeId.undirected(NodeId.of(a), NodeId.of(b));
  }

  private static SimpleRailGraph graph(
      Set<org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode> nodes,
      Set<RailEdge> edges,
      Set<EdgeId> blockedEdges) {
    Map<NodeId, org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode> nodesById = new HashMap<>();
    for (org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode node : nodes) {
      nodesById.put(node.id(), node);
    }
    Map<EdgeId, RailEdge> edgesById = new HashMap<>();
    for (RailEdge edge : edges) {
      edgesById.put(edge.id(), edge);
    }
    return new SimpleRailGraph(nodesById, edgesById, blockedEdges);
  }

  private static SimpleRailGraph verifiedGraph(
      UUID worldId,
      Set<org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode> nodes,
      Set<RailEdge> edges,
      Set<EdgeId> blockedEdges) {
    Map<NodeId, org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode> nodesById = new HashMap<>();
    for (org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode node : nodes) {
      nodesById.put(node.id(), node);
    }
    Map<EdgeId, RailEdge> edgesById = new HashMap<>();
    for (RailEdge edge : edges) {
      edgesById.put(edge.id(), edge);
    }
    return new SimpleRailGraph(
        nodesById,
        edgesById,
        blockedEdges,
        RailInterlockingState.fromSnapshot(
            worldId,
            edgesById.keySet(),
            new org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingCoverage(
                edgesById.size(), edgesById.size(), true),
            Map.of()));
  }

  private static org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode node(String id) {
    return new SignRailNode(
        NodeId.of(id), NodeType.WAYPOINT, new Vector(0, 0, 0), Optional.empty(), Optional.empty());
  }

  private static org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode station(
      String id, String doorDirection) {
    return new SignRailNode(
        NodeId.of(id),
        NodeType.STATION,
        new Vector(0, 0, 0),
        Optional.empty(),
        Optional.empty(),
        Optional.ofNullable(doorDirection));
  }

  private static RailEdge edge(String a, String b, int length) {
    EdgeId id = EdgeId.undirected(NodeId.of(a), NodeId.of(b));
    return new RailEdge(id, id.a(), id.b(), length, 0.0, true, Optional.empty());
  }

  /**
   * 回归测试：用户在 A 区域 build 后，再去 B 区域 build，应保留 A 区域的节点。
   *
   * <p>场景：A 区域有节点 [A1, A2, S]，B 区域有节点 [B1, B2, S]，两者共享中央 switcher S。 旧实现会在合并时删除整个 A 分量（因为有交集
   * S），新实现应保留所有节点。
   */
  @Test
  void preservesPreviousBuildWhenSharedSwitcher() {
    // A 区域 build 结果
    RailGraph regionA =
        graph(
            Set.of(node("A1"), node("A2"), node("S")),
            Set.of(edge("A1", "A2", 10), edge("A2", "S", 20)),
            Set.of());
    // B 区域 build 结果（共享 S）
    RailGraph regionB =
        graph(
            Set.of(node("B1"), node("B2"), node("S")),
            Set.of(edge("B1", "B2", 15), edge("B2", "S", 25)),
            Set.of());

    // 模拟：先 build A（A 成为 base），再 build B（B 成为 update）
    RailGraphMerger.MergeResult merged =
        RailGraphMerger.appendOrReplaceComponents(regionA, regionB);

    // 新行为验证
    assertEquals(RailGraphMerger.MergeAction.REPLACE_EDGES, merged.action());
    // A 区域的 3 个节点 + B 区域的 2 个新节点（S 重复）= 5
    assertEquals(5, merged.totalNodes());
    // 所有节点都应该存在
    assertTrue(merged.graph().findNode(NodeId.of("A1")).isPresent(), "A1 should exist");
    assertTrue(merged.graph().findNode(NodeId.of("A2")).isPresent(), "A2 should exist");
    assertTrue(merged.graph().findNode(NodeId.of("S")).isPresent(), "S should exist");
    assertTrue(merged.graph().findNode(NodeId.of("B1")).isPresent(), "B1 should exist");
    assertTrue(merged.graph().findNode(NodeId.of("B2")).isPresent(), "B2 should exist");
    // 所有边都应该存在（A1-A2, A2-S, B1-B2, B2-S）
    assertEquals(4, merged.totalEdges());
  }

  /**
   * 回归测试：多次 build 同一区域时，只替换该区域的边，不影响其他区域。
   *
   * <p>场景：已有图包含两个不连通分量 [A, B] 和 [X, Y]。 用户重新 build 了 [A, B] 区域，得到新边长。 合并后 [X, Y] 分量应完全保留，[A, B]
   * 的边应被更新。
   */
  @Test
  void preservesOtherComponentsWhenRebuildingOneArea() {
    // 已有图：两个分量
    RailGraph base =
        graph(
            Set.of(node("A"), node("B"), node("X"), node("Y")),
            Set.of(edge("A", "B", 100), edge("X", "Y", 50)),
            Set.of());
    // 用户重新 build 了 [A, B] 区域，得到更短的边长
    RailGraph update = graph(Set.of(node("A"), node("B")), Set.of(edge("A", "B", 80)), Set.of());

    RailGraphMerger.MergeResult merged = RailGraphMerger.appendOrReplaceComponents(base, update);

    assertEquals(RailGraphMerger.MergeAction.REPLACE_EDGES, merged.action());
    // [X, Y] 分量完整保留
    assertTrue(merged.graph().findNode(NodeId.of("X")).isPresent());
    assertTrue(merged.graph().findNode(NodeId.of("Y")).isPresent());
    // X-Y 边保留
    EdgeId xyEdge = EdgeId.undirected(NodeId.of("X"), NodeId.of("Y"));
    RailEdge xyEdgeObj =
        merged.graph().edges().stream().filter(e -> e.id().equals(xyEdge)).findFirst().orElse(null);
    assertTrue(xyEdgeObj != null, "X-Y edge should be preserved");
    assertEquals(50, xyEdgeObj.lengthBlocks());
    // A-B 边被更新为更短的值
    EdgeId abEdge = EdgeId.undirected(NodeId.of("A"), NodeId.of("B"));
    RailEdge abEdgeObj =
        merged.graph().edges().stream().filter(e -> e.id().equals(abEdge)).findFirst().orElse(null);
    assertEquals(80, abEdgeObj.lengthBlocks());
    // 总共 4 个节点、2 条边
    assertEquals(4, merged.totalNodes());
    assertEquals(2, merged.totalEdges());
  }
}
