package org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.junit.jupiter.api.Test;

/** 按展开后的路径判断交路是否在某个节点原路折返。 */
class OccupancyRequestBuilderReversalTest {

  private static final NodeId A = NodeId.of("OP:S:ALFA:1");
  private static final NodeId B = NodeId.of("OP:S:BRAVO:1");
  private static final NodeId C = NodeId.of("OP:S:CHARLIE:1");
  private static final NodeId D = NodeId.of("OP:S:DELTA:1");

  private final OccupancyRequestBuilder builder = new OccupancyRequestBuilder(line(), 3, 0, 0, 0);

  private static SimpleRailGraph line() {
    Map<NodeId, RailNode> nodes = new LinkedHashMap<>();
    for (NodeId id : List.of(A, B, C, D)) {
      RailNode node = mock(RailNode.class);
      when(node.id()).thenReturn(id);
      when(node.type()).thenReturn(NodeType.STATION);
      when(node.waypointMetadata()).thenReturn(Optional.empty());
      nodes.put(id, node);
    }
    Map<EdgeId, RailEdge> edges = new LinkedHashMap<>();
    for (List<NodeId> pair : List.of(List.of(A, B), List.of(B, C), List.of(C, D))) {
      EdgeId id = EdgeId.undirected(pair.get(0), pair.get(1));
      edges.put(id, new RailEdge(id, pair.get(0), pair.get(1), 10, 8.0, true, Optional.empty()));
    }
    return new SimpleRailGraph(nodes, edges, Set.of());
  }

  @Test
  void theNodeWhereTheRouteTurnsBackIsAReversal() {
    List<NodeId> route = List.of(A, B, C, B, A);

    assertTrue(builder.reversesAt(route, 2));
    assertFalse(builder.reversesAt(route, 1), "去程经过的节点不算");
    assertFalse(builder.reversesAt(route, 3), "回程经过的节点不算");
  }

  /** 路径点隔着没列进交路的节点：前后两个路径点不同，展开后仍是原路折回。 */
  @Test
  void waypointsNeedNotBeAdjacent() {
    assertTrue(builder.reversesAt(List.of(A, D, B), 1));
  }

  @Test
  void aStraightRouteAndTheEndsAreNotReversals() {
    List<NodeId> straight = List.of(A, B, C, D);

    assertFalse(builder.reversesAt(straight, 1));
    assertFalse(builder.reversesAt(straight, 0));
    assertFalse(builder.reversesAt(straight, 3));
    assertFalse(builder.reversesAt(null, 1));
  }
}
