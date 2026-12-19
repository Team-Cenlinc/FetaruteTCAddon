package org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.util.HashMap;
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
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.control.EdgeOverrideRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeOverrideRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPathFinder;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.junit.jupiter.api.Test;

/** 线路 A–B–C–E，另有一条绕行 C–D–E；交路停靠点之间按调度的找法走。 */
class RouteBlockageCheckTest {
  private static final NodeId A = NodeId.of("A");
  private static final NodeId B = NodeId.of("B");
  private static final NodeId C = NodeId.of("C");
  private static final NodeId D = NodeId.of("D");
  private static final NodeId E = NodeId.of("E");
  private static final NodeId X = NodeId.of("X");
  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

  private final RailGraphPathFinder finder = new RailGraphPathFinder();

  @Test
  void anOpenRouteHasNoBlockedSegment() {
    assertEquals(
        Optional.empty(), RouteBlockageCheck.firstBlocked(graph(false), List.of(A, C), 0, finder));
  }

  @Test
  void aBlockedEdgeWithoutDetourIsReportedAsTheStopPair() {
    RailGraph view = blocked(graph(false), EdgeId.undirected(B, C));

    assertEquals(
        Optional.of(new RouteBlockageCheck.Blocked(A, C)),
        RouteBlockageCheck.firstBlocked(view, List.of(A, C, E), 0, finder));
  }

  @Test
  void aDetourAroundTheBlockKeepsTheRouteOpen() {
    RailGraph view = blocked(graph(true), EdgeId.undirected(C, E));

    assertEquals(Optional.empty(), RouteBlockageCheck.firstBlocked(view, List.of(A, E), 0, finder));
  }

  /** 调度先认直接相连的区间、不再找路；这里同样不拦，免得比调度还严。 */
  @Test
  void aDirectlyConnectedPairIsLeftToDispatch() {
    RailGraph view = blocked(graph(false), EdgeId.undirected(A, B));

    assertEquals(Optional.empty(), RouteBlockageCheck.firstBlocked(view, List.of(A, B), 0, finder));
  }

  /** 连封锁都穿过去也找不到路（节点不在图里），不是封锁挡的，照旧交给原来的流程。 */
  @Test
  void aPairUnreachableEvenThroughBlocksIsNotABlockage() {
    RailGraph view = blocked(graph(false), EdgeId.undirected(B, C));

    assertEquals(Optional.empty(), RouteBlockageCheck.firstBlocked(view, List.of(A, X), 0, finder));
  }

  @Test
  void segmentsBeforeTheStartIndexAreSkipped() {
    RailGraph view = blocked(graph(false), EdgeId.undirected(B, C));

    assertEquals(
        Optional.empty(), RouteBlockageCheck.firstBlocked(view, List.of(A, C, E), 1, finder));
    assertEquals(
        Optional.of(new RouteBlockageCheck.Blocked(A, C)),
        RouteBlockageCheck.firstBlocked(view, List.of(A, C, E), 0, finder));
  }

  private static SimpleRailGraph graph(boolean withDetour) {
    Map<NodeId, RailNode> nodes = new HashMap<>();
    Map<EdgeId, RailEdge> edges = new HashMap<>();
    for (NodeId id : List.of(A, B, C, D, E)) {
      nodes.put(
          id,
          new SignRailNode(
              id, NodeType.WAYPOINT, new Vector(0, 0, 0), Optional.empty(), Optional.empty()));
    }
    edge(edges, A, B);
    edge(edges, B, C);
    edge(edges, C, E);
    if (withDetour) {
      edge(edges, C, D);
      edge(edges, D, E);
    }
    return new SimpleRailGraph(nodes, edges, Set.of());
  }

  private static void edge(Map<EdgeId, RailEdge> edges, NodeId a, NodeId b) {
    EdgeId id = EdgeId.undirected(a, b);
    edges.put(id, new RailEdge(id, id.a(), id.b(), 10, 0.0, true, Optional.empty()));
  }

  private static RailGraph blocked(RailGraph graph, EdgeId edge) {
    return new EdgeOverrideRailGraph(
        graph,
        Map.of(
            edge,
            new RailEdgeOverrideRecord(
                UUID.randomUUID(),
                edge,
                OptionalDouble.empty(),
                OptionalDouble.empty(),
                Optional.empty(),
                true,
                Optional.empty(),
                NOW)),
        NOW);
  }
}
