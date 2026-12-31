package org.fetarute.fetaruteTCAddon.integration.tcc;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.World;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyClaim;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.junit.jupiter.api.Test;

/** 编辑许可使用真实图索引和占用资源键，整个有名区间内的车尾保护同样阻止改轨。 */
class TccTrackEditGuardTest {

  private static final NodeId A = NodeId.of("A");
  private static final NodeId B = NodeId.of("B");
  private static final NodeId AUTO = NodeId.of("AUTO:world:5:64:0");
  private static final EdgeId FIRST = EdgeId.undirected(A, AUTO);
  private static final EdgeId LAST = EdgeId.undirected(AUTO, B);

  @Test
  void editingOneSubEdgeIsDeniedWhileAnotherSubEdgeOfTheSpanIsOccupied() {
    World world = world();
    RailGraphService graphs = graphs(world, true);
    TccTrackEditGuard guard =
        new TccTrackEditGuard(graphs, () -> List.of(claim(OccupancyResource.forEdge(LAST))));

    assertFalse(guard.test(world, Set.of(cell(1))));
    assertTrue(graphs.pendingRebuildCells(world.getUID()).isEmpty(), "许可查询不能修改封锁状态");
  }

  @Test
  void occupiedBoundaryNodeAlsoPreventsEditingTheSpan() {
    World world = world();
    TccTrackEditGuard guard =
        new TccTrackEditGuard(
            graphs(world, true), () -> List.of(claim(OccupancyResource.forNode(B))));

    assertFalse(guard.test(world, Set.of(cell(1))));
  }

  @Test
  void occupiedIsolatedNodeCannotBeEditedJustBecauseItHasNoIndexedEdges() {
    World world = world();
    RailGraphService graphs = new RailGraphService();
    graphs.putSnapshot(
        world, new SimpleRailGraph(Map.of(A, node(A, 0)), Map.of(), Set.of()), Instant.EPOCH);
    TccTrackEditGuard guard =
        new TccTrackEditGuard(graphs, () -> List.of(claim(OccupancyResource.forNode(A))));

    assertFalse(guard.test(world, Set.of(cell(0))));
  }

  @Test
  void unrelatedClaimDoesNotPreventLocalEditing() {
    World world = world();
    TccTrackEditGuard guard =
        new TccTrackEditGuard(
            graphs(world, true),
            () -> List.of(claim(OccupancyResource.forNode(NodeId.of("ELSEWHERE")))));

    assertTrue(guard.test(world, Set.of(cell(1))));
  }

  @Test
  void incompleteFootprintDoesNotTurnAnOccupiedSectionIntoAnEditableSection() {
    World world = world();
    TccTrackEditGuard guard =
        new TccTrackEditGuard(
            graphs(world, false), () -> List.of(claim(OccupancyResource.forEdge(LAST))));

    assertFalse(guard.test(world, Set.of(cell(1))));
  }

  /** 重启时固定占用尚未恢复，持久化共享名单也能拒绝施工。 */
  @Test
  void protectedRosterWithoutClaimsStillBlocksEditing() {
    var world = world();
    var guard = new TccTrackEditGuard(graphs(world, true), List::of, () -> List.of(B.value()));
    assertFalse(guard.test(world, Set.of(cell(1))));
    assertTrue(guard.test(world, Set.of(cell(10000))));
  }

  @Test
  void emptyClaimsAllowEditing() {
    World world = world();

    assertTrue(new TccTrackEditGuard(graphs(world, true), List::of).test(world, Set.of(cell(1))));
  }

  private static RailGraphService graphs(World world, boolean complete) {
    Map<NodeId, RailNode> nodes = Map.of(A, node(A, 0), AUTO, node(AUTO, 5), B, node(B, 10));
    Map<EdgeId, RailEdge> edges = Map.of(FIRST, edge(FIRST), LAST, edge(LAST));
    RailInterlockingState index =
        RailInterlockingState.from(
            world.getUID(),
            edges.keySet(),
            Map.of(
                FIRST,
                    new RailEdgeFootprint(
                        RailEdgeFootprint.CURRENT_FORMAT_VERSION,
                        complete,
                        Set.of(cell(0), cell(1), cell(5))),
                LAST,
                    new RailEdgeFootprint(
                        RailEdgeFootprint.CURRENT_FORMAT_VERSION,
                        complete,
                        Set.of(cell(5), cell(9), cell(10)))));
    RailGraphService service = new RailGraphService();
    service.putSnapshot(world, new SimpleRailGraph(nodes, edges, Set.of(), index), Instant.EPOCH);
    return service;
  }

  private static RailNode node(NodeId id, int x) {
    return new SignRailNode(
        id,
        id.equals(AUTO) ? NodeType.AUTO_BLOCK : NodeType.WAYPOINT,
        new Vector(x, 64, 0),
        Optional.empty(),
        Optional.empty());
  }

  private static RailEdge edge(EdgeId id) {
    return new RailEdge(id, id.a(), id.b(), 10, 0, true, Optional.empty());
  }

  private static OccupancyClaim claim(OccupancyResource resource) {
    return new OccupancyClaim(
        resource, "train", Optional.empty(), Instant.EPOCH, Duration.ZERO, Optional.empty());
  }

  private static RailFootprintCell cell(int x) {
    return new RailFootprintCell(x, 64, 0);
  }

  private static World world() {
    World world = mock(World.class);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    return world;
  }
}
