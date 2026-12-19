package org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdgeMetadata;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointMetadata;
import org.junit.jupiter.api.Test;

/** 有名区间：两端有名节点之间串着闭塞点的一串子区间；闭塞点度数不是 2 时认不出。 */
class AutoBlockSpansTest {

  private static final NodeId A = NodeId.of("A");
  private static final NodeId B = NodeId.of("B");
  private static final NodeId X = NodeId.of("X");
  private static final NodeId N1 = auto(1);
  private static final NodeId N2 = auto(2);
  private static final WaypointMetadata META_A =
      WaypointMetadata.interval("OP", "A", "B", 1, "001");
  private static final WaypointMetadata META_B =
      WaypointMetadata.interval("OP", "A", "B", 1, "002");

  @Test
  void chainBetweenNamedNodesIsOneSpan() {
    RailGraph graph =
        graph(
            Map.of(A, named(A, META_A), B, named(B, META_B), N1, autoNode(N1), N2, autoNode(N2)),
            edge(A, N1, 100, 0.0),
            edge(N1, N2, 101, 0.0),
            edge(N2, B, 99, 0.0));

    Map<EdgeId, AutoBlockSpans.Span> spans = AutoBlockSpans.byNamedEdge(graph);

    EdgeId named = EdgeId.undirected(A, B);
    assertEquals(Set.of(named), spans.keySet());
    AutoBlockSpans.Span span = spans.get(named);
    assertEquals(List.of(A, N1, N2, B), span.nodes());
    assertEquals(List.of(N1, N2), span.autoBlocks());
    assertEquals(
        List.of(EdgeId.undirected(A, N1), EdgeId.undirected(N1, N2), EdgeId.undirected(N2, B)),
        span.subEdges());
    assertEquals(300, span.lengthBlocks());
  }

  @Test
  void spanSequenceStartsFromTheNamedEdgeA() {
    // 图里按 P → N1 → N2 → C 串起来，有名区间规范化为 (C, P)，序列应从 C 排起
    NodeId p = NodeId.of("P");
    NodeId c = NodeId.of("C");
    RailGraph graph =
        graph(
            Map.of(p, named(p), c, named(c), N1, autoNode(N1), N2, autoNode(N2)),
            edge(p, N1, 10, 0.0),
            edge(N1, N2, 20, 0.0),
            edge(N2, c, 30, 0.0));

    AutoBlockSpans.Span span = AutoBlockSpans.byNamedEdge(graph).get(EdgeId.undirected(c, p));

    assertEquals(c, span.namedEdge().a());
    assertEquals(List.of(c, N2, N1, p), span.nodes());
    assertEquals(
        List.of(EdgeId.undirected(c, N2), EdgeId.undirected(N2, N1), EdgeId.undirected(N1, p)),
        span.subEdges());
    assertEquals(60, span.lengthBlocks());
  }

  @Test
  void subEdgesMapBackToTheirNamedSpan() {
    RailGraph graph = spanGraphWithDirectEdge();

    Map<EdgeId, EdgeId> mapping = AutoBlockSpans.namedEdgeBySubEdge(graph);

    EdgeId named = EdgeId.undirected(A, B);
    assertEquals(
        Map.of(
            EdgeId.undirected(A, N1), named,
            EdgeId.undirected(N1, N2), named,
            EdgeId.undirected(N2, B), named),
        mapping);
  }

  @Test
  void representationsListDirectEdgesAndSpansByNamedEndpoints() {
    RailGraph graph = spanGraphWithDirectEdge();

    Map<EdgeId, List<NodeId>> representations = AutoBlockSpans.representations(graph);

    assertEquals(
        Map.of(
            EdgeId.undirected(A, B), List.of(A, N1, N2, B), EdgeId.undirected(B, X), List.of(B, X)),
        representations);
  }

  @Test
  void foldedEdgeSumsLengthTakesMinimumSpeedAndEndpointMetadata() {
    RailGraph graph =
        graph(
            Map.of(A, named(A, META_A), B, named(B, META_B), N1, autoNode(N1), N2, autoNode(N2)),
            edge(A, N1, 100, 10.0),
            edge(N1, N2, 100, 8.0),
            edge(N2, B, 100, 10.0));

    RailEdge folded = AutoBlockSpans.spanEdge(graph, new EdgeId(B, A)).orElseThrow();

    assertEquals(EdgeId.undirected(A, B), folded.id());
    assertEquals(A, folded.from());
    assertEquals(B, folded.to());
    assertEquals(300, folded.lengthBlocks());
    assertEquals(8.0, folded.baseSpeedLimit());
    assertTrue(folded.bidirectional());
    assertEquals(
        Optional.of(new RailEdgeMetadata(Optional.of(META_A), Optional.of(META_B))),
        folded.metadata());
  }

  @Test
  void spanEdgeIsEmptyForDirectOrUnknownEdges() {
    RailGraph graph = spanGraphWithDirectEdge();

    assertTrue(AutoBlockSpans.spanEdge(graph, EdgeId.undirected(B, X)).isEmpty());
    assertTrue(AutoBlockSpans.spanEdge(graph, EdgeId.undirected(A, X)).isEmpty());
  }

  @Test
  void autoBlockWithThreeEdgesYieldsNoSpan() {
    RailGraph graph =
        graph(
            Map.of(A, named(A), B, named(B), X, named(X), N1, autoNode(N1), N2, autoNode(N2)),
            edge(A, N1, 100, 0.0),
            edge(N1, N2, 100, 0.0),
            edge(N2, B, 100, 0.0),
            edge(N2, X, 100, 0.0));

    assertTrue(AutoBlockSpans.byNamedEdge(graph).isEmpty());
    assertTrue(AutoBlockSpans.namedEdgeBySubEdge(graph).isEmpty());
  }

  @Test
  void danglingAutoBlockYieldsNoSpan() {
    RailGraph graph = graph(Map.of(A, named(A), N1, autoNode(N1)), edge(A, N1, 100, 0.0));

    assertTrue(AutoBlockSpans.byNamedEdge(graph).isEmpty());
    assertFalse(AutoBlockSpans.representations(graph).containsKey(EdgeId.undirected(A, N1)));
  }

  @Test
  void chainLoopingBackToTheSameNamedNodeYieldsNoSpan() {
    RailGraph graph =
        graph(
            Map.of(A, named(A), N1, autoNode(N1), N2, autoNode(N2)),
            edge(A, N1, 100, 0.0),
            edge(N1, N2, 100, 0.0),
            edge(N2, A, 100, 0.0));

    assertTrue(AutoBlockSpans.byNamedEdge(graph).isEmpty());
  }

  @Test
  void isAutoBlockChecksTheNodeType() {
    RailGraph graph = spanGraphWithDirectEdge();

    assertTrue(AutoBlockSpans.isAutoBlock(graph, N1));
    assertFalse(AutoBlockSpans.isAutoBlock(graph, A));
    assertFalse(AutoBlockSpans.isAutoBlock(graph, NodeId.of("missing")));
  }

  /** A–N1–N2–B 加一条直连 B–X。 */
  private static RailGraph spanGraphWithDirectEdge() {
    return graph(
        Map.of(A, named(A), B, named(B), X, named(X), N1, autoNode(N1), N2, autoNode(N2)),
        edge(A, N1, 100, 0.0),
        edge(N1, N2, 100, 0.0),
        edge(N2, B, 100, 0.0),
        edge(B, X, 40, 0.0));
  }

  private static NodeId auto(int x) {
    return AutoBlockIds.nodeIdFor("world", new RailBlockPos(x, 64, 0));
  }

  private static RailNode named(NodeId id) {
    return new SignRailNode(
        id, NodeType.WAYPOINT, new Vector(0, 0, 0), Optional.empty(), Optional.empty());
  }

  private static RailNode named(NodeId id, WaypointMetadata metadata) {
    return new SignRailNode(
        id, NodeType.WAYPOINT, new Vector(0, 0, 0), Optional.empty(), Optional.of(metadata));
  }

  private static RailNode autoNode(NodeId id) {
    return new SignRailNode(
        id, NodeType.AUTO_BLOCK, new Vector(0, 64, 0), Optional.empty(), Optional.empty());
  }

  private static RailEdge edge(NodeId from, NodeId to, int length, double speed) {
    EdgeId id = EdgeId.undirected(from, to);
    return new RailEdge(id, id.a(), id.b(), length, speed, true, Optional.empty());
  }

  private static RailGraph graph(Map<NodeId, RailNode> nodes, RailEdge... edges) {
    Map<EdgeId, RailEdge> edgesById = new HashMap<>();
    for (RailEdge edge : edges) {
      edgesById.put(edge.id(), edge);
    }
    return new SimpleRailGraph(nodes, edgesById, Set.of());
  }
}
