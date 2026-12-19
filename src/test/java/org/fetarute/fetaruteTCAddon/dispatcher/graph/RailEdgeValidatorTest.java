package org.fetarute.fetaruteTCAddon.dispatcher.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.junit.jupiter.api.Test;

/** 跨股道直连约束：同一区间不同股道的牌子节点不能直连；道岔、传送门与自动闭塞点不受约束。 */
class RailEdgeValidatorTest {

  private static final String TRACK_1 = "OP:X:Y:1:001";
  private static final String TRACK_2 = "OP:X:Y:2:001";

  @Test
  void sameSectionDifferentTracksViolates() {
    assertTrue(
        RailEdgeValidator.violatesCrossTrackConstraint(
            TRACK_1, TRACK_2, NodeType.WAYPOINT, NodeType.WAYPOINT));
    assertFalse(
        RailEdgeValidator.violatesCrossTrackConstraint(
            TRACK_1, "OP:X:Y:1:002", NodeType.WAYPOINT, NodeType.WAYPOINT));
  }

  @Test
  void autoBlockEndpointsAreExempt() {
    // 坐标 ID 按段数会被解析成"同一区间不同股道"，必须靠类型豁免
    String autoA = "AUTO:world:1:64:3";
    String autoB = "AUTO:world:1:65:3";
    assertTrue(RailEdgeValidator.violatesCrossTrackConstraint(autoA, autoB, null, null));

    assertFalse(
        RailEdgeValidator.violatesCrossTrackConstraint(
            autoA, autoB, NodeType.AUTO_BLOCK, NodeType.AUTO_BLOCK));
    assertFalse(
        RailEdgeValidator.violatesCrossTrackConstraint(
            TRACK_1, autoA, NodeType.WAYPOINT, NodeType.AUTO_BLOCK));
    assertFalse(
        RailEdgeValidator.violatesCrossTrackConstraint(
            autoA, TRACK_1, NodeType.AUTO_BLOCK, NodeType.WAYPOINT));
  }

  @Test
  void filterKeepsEdgesBetweenAutoBlocks() {
    NodeId autoA = NodeId.of("AUTO:world:1:64:3");
    NodeId autoB = NodeId.of("AUTO:world:1:65:3");
    EdgeId edgeId = EdgeId.undirected(autoA, autoB);
    ExploredRailEdge edge =
        new ExploredRailEdge(
            10, new RailEdgeFootprint(RailEdgeFootprint.CURRENT_FORMAT_VERSION, true, Set.of()));

    Map<EdgeId, ExploredRailEdge> filtered =
        RailEdgeValidator.filterCrossTrackExploredEdges(
            Map.of(edgeId, edge),
            Map.of(
                autoA, node(autoA, NodeType.AUTO_BLOCK), autoB, node(autoB, NodeType.AUTO_BLOCK)));

    assertEquals(Map.of(edgeId, edge), filtered);
  }

  private static RailNode node(NodeId id, NodeType type) {
    return new SignRailNode(id, type, new Vector(0, 0, 0), Optional.empty(), Optional.empty());
  }
}
