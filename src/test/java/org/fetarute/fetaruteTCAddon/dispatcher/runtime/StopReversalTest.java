package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.junit.jupiter.api.Test;

/** 越站的换向判据：把这一站前后两段交路按调度图展开，比站前最后一个节点与站后第一个节点；判不了一律按换向算（不让越）。 */
class StopReversalTest {

  private static final String TRAIN = "SURC-WS-A-0001";
  private static final NodeId W1 = NodeId.of("SURC:AAA:SSS:1:001");
  private static final NodeId W2 = NodeId.of("SURC:SSS:BBB:1:001");
  private static final NodeId T = NodeId.of("SURC:AAA:SSS:1:002");
  private static final NodeId U = NodeId.of("SURC:SSS:BBB:1:002");
  private static final NodeId S1 = NodeId.of("SURC:S:SSS:1");
  private static final NodeId S2 = NodeId.of("SURC:S:SSS:2");

  /** 交路 W1 → SSS → W2，SSS 是第 1 个下标。 */
  private static final RouteDefinition ROUTE =
      new RouteDefinition(RouteId.of("SURC:WS:WS-N"), List.of(W1, S1, W2), Optional.empty());

  private final RouteDefinitionCache routes = mock(RouteDefinitionCache.class);

  private StopReversal reversal(RailGraph graph) {
    when(routes.findStop(any(), anyInt())).thenReturn(Optional.empty());
    return new StopReversal(() -> List.of(graph), () -> 1L, routes, (train, route) -> null);
  }

  /** 一张带坐标的小图。 */
  private static final class Graph {
    private final Map<NodeId, RailNode> nodes = new HashMap<>();
    private final Map<EdgeId, RailEdge> edges = new HashMap<>();

    Graph node(NodeId id, double x, double z) {
      NodeType type = id.value().contains(":S:") ? NodeType.STATION : NodeType.WAYPOINT;
      nodes.put(
          id, new SignRailNode(id, type, new Vector(x, 0, z), Optional.empty(), Optional.empty()));
      return this;
    }

    Graph edge(NodeId a, NodeId b) {
      EdgeId id = EdgeId.undirected(a, b);
      edges.put(id, new RailEdge(id, a, b, 10, 0.0, true, Optional.empty()));
      return this;
    }

    RailGraph build() {
      return new SimpleRailGraph(new HashMap<>(nodes), new HashMap<>(edges), Set.of());
    }

    /** 区间足迹：区间压过的方块（y 都取 0）。 */
    private final Map<EdgeId, Set<RailFootprintCell>> prints = new HashMap<>();

    Graph cells(NodeId a, NodeId b, int fromX, int toX, int z) {
      Set<RailFootprintCell> set =
          prints.computeIfAbsent(EdgeId.undirected(a, b), key -> new HashSet<>());
      for (int x = Math.min(fromX, toX); x <= Math.max(fromX, toX); x++) {
        set.add(new RailFootprintCell(x, 0, z));
      }
      return this;
    }

    /** 带足迹的图：建图时记下了各区间实际压过的方块。 */
    RailGraph buildWithFootprints() {
      Map<EdgeId, RailEdgeFootprint> footprints = new HashMap<>();
      prints.forEach(
          (edge, set) ->
              footprints.put(
                  edge,
                  new RailEdgeFootprint(RailEdgeFootprint.CURRENT_FORMAT_VERSION, true, set)));
      return new SimpleRailGraph(
          new HashMap<>(nodes),
          new HashMap<>(edges),
          Set.of(),
          RailInterlockingState.from(UUID.randomUUID(), edges.keySet(), footprints));
    }
  }

  /** 弯道上的直通站：站台东西走向，两头出站后都折向北，站与两头节点的连线看上去在同一侧；足迹贴着轨道，一东一西，认得出是直通。 */
  @Test
  void aThroughStationOnABendRunsThroughWhenFootprintsAreKnown() {
    Graph graph =
        new Graph()
            .node(W1, -20, -60)
            .node(T, -20, -30)
            .node(S1, 0, 0)
            .node(U, 20, -30)
            .node(W2, 20, -60)
            .edge(W1, T)
            .edge(T, S1)
            .edge(S1, U)
            .edge(U, W2)
            .cells(T, S1, -12, 0, 0)
            .cells(S1, U, 0, 12, 0)
            .cells(W1, T, -20, -20, -40)
            .cells(U, W2, 20, 20, -40);

    assertFalse(reversal(graph.build()).through(TRAIN, ROUTE, 1), "没有足迹时只能看连线：不让越");
    assertTrue(reversal(graph.buildWithFootprints()).through(TRAIN, ROUTE, 1));
  }

  /** 两条区间从站的同一头出去（站后有道岔），绕远以后两头节点的连线一东一西：足迹认得出是折返。 */
  @Test
  void bothLinksLeavingTheSameEndAreAReversalEvenIfTheirNodesLieOpposite() {
    Graph graph =
        new Graph()
            .node(W1, -60, -5)
            .node(T, -30, -5)
            .node(S1, 0, 0)
            .node(U, 30, 5)
            .node(W2, 60, 5)
            .edge(W1, T)
            .edge(T, S1)
            .edge(S1, U)
            .edge(U, W2)
            // 站后 1~5 格是两条区间共用的道岔前那一段，之后一条偏北、一条偏南
            .cells(T, S1, 0, 5, 0)
            .cells(S1, U, 0, 5, 0)
            .cells(T, S1, 6, 11, -2)
            .cells(S1, U, 6, 11, 2)
            .cells(W1, T, -60, -30, -5)
            .cells(U, W2, 30, 60, 5);

    assertTrue(reversal(graph.build()).through(TRAIN, ROUTE, 1), "只看连线会当成直通");
    assertFalse(reversal(graph.buildWithFootprints()).through(TRAIN, ROUTE, 1));
  }

  @Test
  void aThroughStationRunsThrough() {
    RailGraph graph =
        new Graph()
            .node(W1, 0, 0)
            .node(T, 5, 0)
            .node(S1, 10, 0)
            .node(U, 15, 0)
            .node(W2, 20, 0)
            .edge(W1, T)
            .edge(T, S1)
            .edge(S1, U)
            .edge(U, W2)
            .build();

    assertTrue(reversal(graph).through(TRAIN, ROUTE, 1));
  }

  /** 前后两段在站的同一头接上：车从哪来就往哪回，路径点不同也认得出。 */
  @Test
  void goingBackOutTheWayItCameIsAReversal() {
    RailGraph graph =
        new Graph()
            .node(W1, 0, 5)
            .node(W2, 0, -5)
            .node(T, 5, 0)
            .node(S1, 10, 0)
            .node(U, 15, 0)
            .edge(W1, T)
            .edge(W2, T)
            .edge(T, S1)
            .edge(S1, U)
            .build();

    assertFalse(reversal(graph).through(TRAIN, ROUTE, 1));
  }

  /** 车站两头接的节点在同一侧：看不出直通还是折返，不让越。 */
  @Test
  void neighboursOnTheSameSideAreRefused() {
    RailGraph graph =
        new Graph()
            .node(W1, -10, 5)
            .node(W2, -10, -5)
            .node(T, 0, 1)
            .node(U, 0, -1)
            .node(S1, 10, 0)
            .edge(W1, T)
            .edge(T, S1)
            .edge(S1, U)
            .edge(U, W2)
            .build();

    assertFalse(reversal(graph).through(TRAIN, ROUTE, 1));
  }

  /** 站节点接了三条以上区间：哪两条是“一进一出”说不准，不让越。 */
  @Test
  void aStationWithThreeLinksIsRefused() {
    NodeId spur = NodeId.of("SURC:SSS:CCC:1:001");
    RailGraph graph =
        new Graph()
            .node(W1, 0, 0)
            .node(S1, 10, 0)
            .node(W2, 20, 0)
            .node(spur, 10, 10)
            .edge(W1, S1)
            .edge(S1, W2)
            .edge(S1, spur)
            .build();

    assertFalse(reversal(graph).through(TRAIN, ROUTE, 1));
  }

  /** 站不在任何一张调度图上（图没建、跨了世界）：不让越。 */
  @Test
  void aStationMissingFromTheGraphIsRefused() {
    RailGraph graph = new Graph().node(W1, 0, 0).node(W2, 20, 0).edge(W1, W2).build();

    assertFalse(reversal(graph).through(TRAIN, ROUTE, 1));
  }

  /** DYNAMIC 停站：每一条候选股道都要直通，有一条是尽头线就不让越。 */
  @Test
  void everyDynamicTrackMustRunThrough() {
    Graph base =
        new Graph()
            .node(W1, 0, 0)
            .node(S1, 10, 0)
            .node(S2, 10, 4)
            .node(W2, 20, 0)
            .edge(W1, S1)
            .edge(S1, W2)
            .edge(W1, S2);
    StopReversal deadEnd = reversal(base.build());
    when(routes.findStop(ROUTE.id(), 1))
        .thenReturn(
            Optional.of(
                RuntimeDispatchTestFixtures.dynamicStop(1, S1, "DYNAMIC:SURC:S:SSS:[1:2]")));
    assertFalse(deadEnd.through(TRAIN, ROUTE, 1), "2 道是尽头线");

    StopReversal bothThrough = reversal(base.edge(S2, W2).build());
    when(routes.findStop(ROUTE.id(), 1))
        .thenReturn(
            Optional.of(
                RuntimeDispatchTestFixtures.dynamicStop(1, S1, "DYNAMIC:SURC:S:SSS:[1:2]")));
    assertTrue(bothThrough.through(TRAIN, ROUTE, 1));
  }

  /** 交路首尾没有前后两段：判不了。 */
  @Test
  void theEndsOfTheRouteCannotBeJudged() {
    RailGraph graph = new Graph().node(W1, 0, 0).node(S1, 10, 0).node(W2, 20, 0).build();
    List<NodeId> nodes = new ArrayList<>(ROUTE.waypoints());

    assertFalse(reversal(graph).through(TRAIN, ROUTE, 0));
    assertFalse(reversal(graph).through(TRAIN, ROUTE, nodes.size() - 1));
  }
}
