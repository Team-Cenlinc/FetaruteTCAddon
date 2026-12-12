package org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.HashSet;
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
import org.junit.jupiter.api.Test;

/** 区间生成的朝向：图上有区间足迹时按区间在生成点处的走向，不按节点连线。 */
class EntrySpawnHeadingTest {

  private static final NodeId BEHIND = NodeId.of("SURC:AAA:BBB:1:001");
  private static final NodeId HERE = NodeId.of("SURC:AAA:BBB:1:002");
  private static final NodeId AHEAD = NodeId.of("SURC:AAA:BBB:1:003");

  /** 车从西往东开过生成点，前后两条区间出了生成点都绕了超过半圈：前方节点在西北、身后节点在西南，两条连线相加指向正北；足迹贴着轨道，朝东。 */
  @Test
  void followsTheTrackAtTheSpawnPointOnLongLoops() {
    RailGraph graph = graph(true);

    double[] heading =
        SimpleTicketAssigner.entryHeadingAlongTrack(
                graph, HERE, Optional.of(AHEAD), Optional.of(BEHIND))
            .orElseThrow();

    assertTrue(heading[0] > 0.0, "朝东");
    assertEquals(0.0, heading[1], 1e-9);
  }

  @Test
  void withoutFootprintsTheCallerKeepsUsingNodeLines() {
    RailGraph graph = graph(false);

    assertTrue(
        SimpleTicketAssigner.entryHeadingAlongTrack(
                graph, HERE, Optional.of(AHEAD), Optional.of(BEHIND))
            .isEmpty());
  }

  private static RailGraph graph(boolean withFootprints) {
    Map<NodeId, RailNode> nodes = new HashMap<>();
    nodes.put(BEHIND, node(BEHIND, -30.5, 10.5));
    nodes.put(HERE, node(HERE, 0.5, 0.5));
    nodes.put(AHEAD, node(AHEAD, -30.5, -10.5));
    EdgeId behindEdge = EdgeId.undirected(BEHIND, HERE);
    EdgeId aheadEdge = EdgeId.undirected(HERE, AHEAD);
    Map<EdgeId, RailEdge> edges = new HashMap<>();
    edges.put(behindEdge, new RailEdge(behindEdge, BEHIND, HERE, 120, 0.0, true, Optional.empty()));
    edges.put(aheadEdge, new RailEdge(aheadEdge, HERE, AHEAD, 120, 0.0, true, Optional.empty()));
    if (!withFootprints) {
      return new SimpleRailGraph(nodes, edges, Set.of());
    }
    Set<RailFootprintCell> behindCells = new HashSet<>();
    Set<RailFootprintCell> aheadCells = new HashSet<>();
    for (int x = 0; x <= 12; x++) {
      aheadCells.add(new RailFootprintCell(x, 0, 0));
      behindCells.add(new RailFootprintCell(-x, 0, 0));
    }
    Map<EdgeId, RailEdgeFootprint> footprints =
        Map.of(
            behindEdge,
            new RailEdgeFootprint(RailEdgeFootprint.CURRENT_FORMAT_VERSION, true, behindCells),
            aheadEdge,
            new RailEdgeFootprint(RailEdgeFootprint.CURRENT_FORMAT_VERSION, true, aheadCells));
    return new SimpleRailGraph(
        nodes,
        edges,
        Set.of(),
        RailInterlockingState.from(UUID.randomUUID(), edges.keySet(), footprints));
  }

  private static RailNode node(NodeId id, double x, double z) {
    return new SignRailNode(
        id, NodeType.WAYPOINT, new Vector(x, 0.0, z), Optional.empty(), Optional.empty());
  }
}
