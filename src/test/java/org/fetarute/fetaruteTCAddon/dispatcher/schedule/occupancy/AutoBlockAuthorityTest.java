package org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.junit.jupiter.api.Test;

/** 自动点只细分闭塞，不能缩短道岔原子进路或整列车身的保护范围。 */
class AutoBlockAuthorityTest {

  private static final NodeId START = NodeId.of("OP:S:A:1");
  private static final NodeId FIRST_SWITCH = NodeId.of("SWITCHER:world:10:64:0");
  private static final NodeId FIRST_AUTO = NodeId.of("AUTO:world:20:64:0");
  private static final NodeId SECOND_SWITCH = NodeId.of("SWITCHER:world:30:64:0");
  private static final NodeId SECOND_AUTO = NodeId.of("AUTO:world:40:64:0");
  private static final NodeId END = NodeId.of("OP:S:B:1");

  @Test
  void anAutoBlockCannotEndAuthorityInAGapTooShortForTheTrain() {
    OccupancyRequestContext context = movement(40L);

    assertEquals(SECOND_AUTO, context.pathNodes().get(context.pathNodes().size() - 1));
    assertEquals(
        ResourceIntent.MOVEMENT_REQUIRED,
        context.request().intentFor(OccupancyResource.forNode(SECOND_SWITCH)));
  }

  @Test
  void anAutoBlockWithEnoughBerthEndsAuthorityBeforeTheNextSwitch() {
    OccupancyRequestContext context = movement(10L);

    assertEquals(FIRST_AUTO, context.pathNodes().get(context.pathNodes().size() - 1));
    assertFalse(context.pathNodes().contains(SECOND_SWITCH));
  }

  @Test
  void passingAnAutoBlockRetainsEveryEdgeStillUnderTheTrain() {
    OccupancyRequest request = rearGuard(25L);

    for (EdgeId edge :
        List.of(
            EdgeId.undirected(FIRST_SWITCH, FIRST_AUTO),
            EdgeId.undirected(FIRST_AUTO, SECOND_SWITCH),
            EdgeId.undirected(SECOND_SWITCH, SECOND_AUTO))) {
      assertTrue(request.resourceList().contains(OccupancyResource.forEdge(edge)));
      assertEquals(
          ResourceIntent.PROTECTIVE_RETAIN, request.intentFor(OccupancyResource.forEdge(edge)));
    }
    assertFalse(
        request
            .resourceList()
            .contains(OccupancyResource.forEdge(EdgeId.undirected(START, FIRST_SWITCH))));
  }

  @Test
  void unknownTrainLengthRetainsTheWholeProvenRearPath() {
    OccupancyRequest request = rearGuard(Long.MAX_VALUE);

    assertTrue(
        request
            .resourceList()
            .contains(OccupancyResource.forEdge(EdgeId.undirected(START, FIRST_SWITCH))));
    assertTrue(request.resourceList().contains(OccupancyResource.forNode(START)));
  }

  private static OccupancyRequestContext movement(long berth) {
    return new OccupancyRequestBuilder(graph(), 1, 0, 0, 0)
        .withMinimumConflictExitDistanceBlocks(berth)
        .buildContextFromNodes(
            "T",
            Optional.empty(),
            List.of(START, END),
            0,
            Instant.EPOCH,
            0,
            AuthorizationPurpose.RUNTIME_MOVE)
        .orElseThrow();
  }

  private static OccupancyRequest rearGuard(long length) {
    return new OccupancyRequestBuilder(graph(), 1, 0, 0, 0, 0L, 0, length, message -> {})
        .buildRearGuardRequestFromNodes(
            "T", Optional.empty(), List.of(START, SECOND_AUTO, END), 1, Instant.EPOCH, 0);
  }

  private static SimpleRailGraph graph() {
    List<NodeId> path = List.of(START, FIRST_SWITCH, FIRST_AUTO, SECOND_SWITCH, SECOND_AUTO, END);
    Map<NodeId, RailNode> nodes = new LinkedHashMap<>();
    for (NodeId id : path) {
      NodeType type =
          id.value().startsWith("AUTO:")
              ? NodeType.AUTO_BLOCK
              : id.value().startsWith("SWITCHER:") ? NodeType.SWITCHER : NodeType.STATION;
      nodes.put(id, new SignRailNode(id, type, new Vector(), Optional.empty(), Optional.empty()));
    }
    Map<EdgeId, RailEdge> edges = new LinkedHashMap<>();
    for (int index = 0; index + 1 < path.size(); index++) {
      NodeId from = path.get(index);
      NodeId to = path.get(index + 1);
      EdgeId id = EdgeId.undirected(from, to);
      edges.put(id, new RailEdge(id, from, to, index == 4 ? 100 : 10, 8.0, true, Optional.empty()));
    }
    return new SimpleRailGraph(nodes, edges, Set.of());
  }
}
