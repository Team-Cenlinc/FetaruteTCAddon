package org.fetarute.fetaruteTCAddon.dispatcher.graph.query;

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

/** 区间在节点处离开的方向：按足迹里离节点最近的一小段定，不看两个节点的连线。 */
class EdgeDepartureTest {

  private static final NodeId N = NodeId.of("SURC:S:SSS:1");
  private static final NodeId A = NodeId.of("SURC:AAA:SSS:1:001");
  private static final NodeId B = NodeId.of("SURC:SSS:BBB:1:001");
  private static final EdgeId NA = EdgeId.undirected(N, A);
  private static final EdgeId NB = EdgeId.undirected(N, B);

  /** 足迹：方块 → 压着它的区间。 */
  private static final class Cells {
    private final Map<RailFootprintCell, Set<EdgeId>> byCell = new HashMap<>();

    Cells add(EdgeId edge, int x, int y, int z) {
      byCell.computeIfAbsent(new RailFootprintCell(x, y, z), key -> new HashSet<>()).add(edge);
      return this;
    }

    Cells row(EdgeId edge, int fromX, int toX, int z) {
      for (int x = Math.min(fromX, toX); x <= Math.max(fromX, toX); x++) {
        add(edge, x, 0, z);
      }
      return this;
    }

    Map<EdgeId, Set<RailFootprintCell>> byEdge() {
      Map<EdgeId, Set<RailFootprintCell>> out = new HashMap<>();
      byCell.forEach(
          (cell, edges) ->
              edges.forEach(edge -> out.computeIfAbsent(edge, key -> new HashSet<>()).add(cell)));
      return out;
    }
  }

  @Test
  void stackedReturnTrackDoesNotReverseDeparture() {
    Cells cells = new Cells().row(NA, 1, 10, 0);
    for (int x = -10; x <= 0; x++) {
      cells.add(NA, x, 4, 0);
    }
    assertTrue(EdgeDeparture.direction(graph(Optional.of(cells)), N, A).orElseThrow().getX() > 0);
  }

  @Test
  void ignoresDisconnectedSharedCellsOnAnotherLevel() {
    Cells cells = new Cells().row(NA, 0, 10, 0).row(NB, -10, 0, 0);
    for (int x = -10; x <= 0; x++) {
      cells.add(NA, x, 4, 0);
    }
    cells.add(NB, 0, 4, 0);
    assertTrue(EdgeDeparture.direction(graph(Optional.of(cells)), N, A).orElseThrow().getX() > 0);
  }

  @Test
  void repeatedQueryUsesSnapshotAndProtectsCachedVector() {
    RailGraph first = org.mockito.Mockito.spy(graph(Optional.of(new Cells().row(NA, 0, 10, 0))));
    EdgeDeparture.direction(first, N, A).orElseThrow().setX(-1);
    assertEquals(1.0, EdgeDeparture.direction(first, N, A).orElseThrow().getX());
    org.mockito.Mockito.verify(first).edgesFrom(N);
    assertEquals(
        -1.0,
        EdgeDeparture.direction(graph(Optional.of(new Cells().row(NA, -10, 0, 0))), N, A)
            .orElseThrow()
            .getX());
  }

  @Test
  void indexReusesImmutableFootprints() {
    var state =
        org.fetarute
            .fetaruteTCAddon
            .dispatcher
            .graph
            .RailGraphService
            .cellIndexOf(graph(Optional.of(new Cells().row(NA, 0, 10, 0))))
            .orElseThrow();
    org.junit.jupiter.api.Assertions.assertSame(
        state.footprintCellsByEdge(), state.footprintCellsByEdge());
  }

  @Test
  void aStraightTrackLeavesAlongItself() {
    Cells cells = new Cells().row(NA, 0, 12, 0).row(NB, 0, -12, 0);

    Vector east =
        EdgeDeparture.direction(cells.byEdge(), new Vector(0.5, 1.0, 2.5), NA, Set.of(NB))
            .orElseThrow();
    Vector west =
        EdgeDeparture.direction(cells.byEdge(), new Vector(0.5, 1.0, 2.5), NB, Set.of(NA))
            .orElseThrow();

    assertEquals(1.0, east.getX(), 1e-9, "节点自己那格两条区间都压着，拿它当起点：牌子偏在轨道旁也不歪");
    assertEquals(0.0, east.getZ(), 1e-9);
    assertEquals(-1.0, west.getX(), 1e-9);
  }

  /** 区间出站往东、在附近折回往西：连线指西，足迹最近的几格仍是往东。 */
  @Test
  void aHairpinNearTheNodeStillLeavesTheWayItStarts() {
    Cells cells = new Cells().row(NB, 0, -12, 0).row(NA, 0, 6, 0);
    for (int z = -1; z >= -4; z--) {
      cells.add(NA, 6, 0, z);
    }
    cells.row(NA, 6, -12, -4);

    Vector out =
        EdgeDeparture.direction(cells.byEdge(), new Vector(0.5, 0.0, 0.5), NA, Set.of(NB))
            .orElseThrow();

    assertTrue(out.getX() > 0.9, "朝东离开: " + out);
  }

  @Test
  void tooFewCellsGiveNoAnswer() {
    Cells cells = new Cells().row(NA, 0, 2, 0).row(NB, 0, -12, 0);

    assertTrue(
        EdgeDeparture.direction(cells.byEdge(), new Vector(0.5, 0.0, 0.5), NA, Set.of(NB))
            .isEmpty(),
        "只有两格独有的足迹");
  }

  @Test
  void aGraphWithoutFootprintsGivesNoAnswer() {
    RailGraph graph = graph(Optional.empty());

    assertTrue(EdgeDeparture.direction(graph, N, A).isEmpty());
  }

  @Test
  void readsTheFootprintsOfTheGraph() {
    Cells cells = new Cells().row(NA, 0, 12, 0).row(NB, 0, -12, 0);
    RailGraph graph = graph(Optional.of(cells));

    Vector toA = EdgeDeparture.direction(graph, N, A).orElseThrow();

    assertEquals(1.0, toA.getX(), 1e-9);
    assertTrue(EdgeDeparture.direction(graph, A, B).isEmpty(), "A 与 B 不直接相连");
  }

  /** A、B 的连线都在节点北边（直线看像同一侧），足迹却一东一西。 */
  private static RailGraph graph(Optional<Cells> cells) {
    Map<NodeId, RailNode> nodes = new HashMap<>();
    nodes.put(N, node(N, NodeType.STATION, 0.5, 0.5));
    nodes.put(A, node(A, NodeType.WAYPOINT, 20.5, -30.5));
    nodes.put(B, node(B, NodeType.WAYPOINT, -20.5, -30.5));
    Map<EdgeId, RailEdge> edges = new HashMap<>();
    edges.put(NA, new RailEdge(NA, N, A, 60, 0.0, true, Optional.empty()));
    edges.put(NB, new RailEdge(NB, N, B, 60, 0.0, true, Optional.empty()));
    if (cells.isEmpty()) {
      return new SimpleRailGraph(nodes, edges, Set.of());
    }
    Map<EdgeId, RailEdgeFootprint> footprints = new HashMap<>();
    cells
        .get()
        .byEdge()
        .forEach(
            (edge, set) ->
                footprints.put(
                    edge,
                    new RailEdgeFootprint(RailEdgeFootprint.CURRENT_FORMAT_VERSION, true, set)));
    return new SimpleRailGraph(
        nodes,
        edges,
        Set.of(),
        RailInterlockingState.from(UUID.randomUUID(), edges.keySet(), footprints));
  }

  private static RailNode node(NodeId id, NodeType type, double x, double z) {
    return new SignRailNode(id, type, new Vector(x, 0.0, z), Optional.empty(), Optional.empty());
  }
}
