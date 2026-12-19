package org.fetarute.fetaruteTCAddon.dispatcher.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.junit.jupiter.api.Test;

class RailGraphLengthAuditTest {

  private static final NodeId A = NodeId.of("OP:S:ALFA:1");
  private static final NodeId B = NodeId.of("OP:S:BRAVO:1");

  private static RailNode node(NodeId id, double x) {
    RailNode node = mock(RailNode.class);
    when(node.id()).thenReturn(id);
    when(node.worldPosition()).thenReturn(new Vector(x, 88.0, 29.0));
    return node;
  }

  private static SimpleRailGraph graph(int lengthBlocks) {
    EdgeId id = EdgeId.undirected(A, B);
    return new SimpleRailGraph(
        Map.of(A, node(A, 169.0), B, node(B, 216.0)),
        Map.of(id, new RailEdge(id, A, B, lengthBlocks, 8.0, true, Optional.empty())),
        Set.of());
  }

  /** 旧版把 47 格的直连 TCC 区间量成 1 格。 */
  @Test
  void aLengthFarBelowTheStraightLineIsFound() {
    List<RailEdge> found = RailGraphLengthAudit.tooShort(graph(1));

    assertEquals(1, found.size());
    assertEquals(EdgeId.undirected(A, B), found.get(0).id());
  }

  /** 真实牌子离轨道几格，量出来略短于牌子之间的直线距离是正常的。 */
  @Test
  void aSmallShortfallIsNormal() {
    assertTrue(RailGraphLengthAudit.tooShort(graph(47)).isEmpty());
    assertTrue(RailGraphLengthAudit.tooShort(graph(40)).isEmpty());
  }
}
