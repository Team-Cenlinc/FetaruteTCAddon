package org.fetarute.fetaruteTCAddon.api.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeOverrideRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.junit.jupiter.api.Test;

/** 对外有名区间的拓扑可缓存，运维封锁必须保持实时。 */
class GraphApiAutoBlockTest {
  private static final UUID WORLD = UUID.randomUUID();
  private static final NodeId A = NodeId.of("OP:S:A:1");
  private static final NodeId N = NodeId.of("AUTO:world:10:64:0");
  private static final NodeId B = NodeId.of("OP:S:B:1");
  private final RailGraphService service = mock(RailGraphService.class);
  private final GraphApiImpl api = new GraphApiImpl(service);

  @Test
  void foldedEdgesAndPathsFollowBlockChangesWithoutReplacingTheGraph() {
    install(graph(N, 10));
    var snapshot = api.getSnapshot(WORLD).orElseThrow();
    assertEquals(2, snapshot.nodes().size());
    assertEquals(1, snapshot.edges().size());
    assertFalse(snapshot.edges().get(0).blocked());
    assertEquals(
        List.of(A.value(), B.value()),
        api.findShortestPath(WORLD, A.value(), B.value()).orElseThrow().nodes());

    EdgeId sub = EdgeId.undirected(A, N);
    when(service.edgeOverrides(WORLD))
        .thenReturn(
            Map.of(
                sub,
                new RailEdgeOverrideRecord(
                    WORLD,
                    sub,
                    OptionalDouble.empty(),
                    OptionalDouble.empty(),
                    Optional.empty(),
                    true,
                    Optional.empty(),
                    Instant.EPOCH)));

    assertTrue(api.getSnapshot(WORLD).orElseThrow().edges().get(0).blocked());
    assertTrue(api.findShortestPath(WORLD, A.value(), B.value()).isEmpty());
    when(service.edgeOverrides(WORLD)).thenReturn(Map.of());
    assertFalse(api.getSnapshot(WORLD).orElseThrow().edges().get(0).blocked());
  }

  @Test
  void aNewGraphAtTheSameTimestampCannotReuseOldSpanTopology() {
    install(graph(N, 10));
    assertEquals(20, api.getSnapshot(WORLD).orElseThrow().edges().get(0).lengthBlocks());
    NodeId moved = NodeId.of("AUTO:world:30:64:0");
    RailGraph replacement = graph(moved, 25);
    install(replacement);
    when(service.snapshotAll())
        .thenReturn(
            Map.of(WORLD, new RailGraphService.RailGraphSnapshot(replacement, Instant.EPOCH)));

    var snapshot = api.getSnapshot(WORLD).orElseThrow();

    assertEquals(1, snapshot.edges().size());
    assertEquals(50, snapshot.edges().get(0).lengthBlocks());
    assertEquals(EdgeId.undirected(A, B).toString(), snapshot.edges().get(0).id());
    assertEquals(snapshot, api.listAllSnapshots().iterator().next().snapshot());
    assertEquals(
        List.of(EdgeId.undirected(A, B).toString()),
        api.findShortestPath(WORLD, A.value(), B.value()).orElseThrow().edges());
    assertTrue(api.findShortestPath(WORLD, moved.value(), B.value()).isEmpty());
  }

  private void install(RailGraph graph) {
    when(service.getSnapshot(WORLD))
        .thenReturn(Optional.of(new RailGraphService.RailGraphSnapshot(graph, Instant.EPOCH)));
  }

  private static RailGraph graph(NodeId auto, int length) {
    Map<NodeId, org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode> nodes =
        Map.of(
            A,
                new SignRailNode(
                    A, NodeType.STATION, new Vector(), Optional.empty(), Optional.empty()),
            auto,
                new SignRailNode(
                    auto, NodeType.AUTO_BLOCK, new Vector(), Optional.empty(), Optional.empty()),
            B,
                new SignRailNode(
                    B, NodeType.STATION, new Vector(), Optional.empty(), Optional.empty()));
    EdgeId first = EdgeId.undirected(A, auto);
    EdgeId second = EdgeId.undirected(auto, B);
    return new SimpleRailGraph(
        nodes,
        Map.of(
            first, new RailEdge(first, A, auto, length, 8, true, Optional.empty()),
            second, new RailEdge(second, auto, B, length, 8, true, Optional.empty())),
        Set.of());
  }
}
