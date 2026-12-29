package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.World;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.PendingRebuildCell;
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
import org.junit.jupiter.api.Test;

/** 用真实的足迹、联锁和版本写入，验证独立改轨的核销不会冲掉未经通知的失效。 */
class SectionScopeTest {
  private final UUID id = UUID.randomUUID();
  private final World world = mock(World.class);
  private final RailGraphService graphs = new RailGraphService();
  private final RailFootprintCell local = new RailFootprintCell(0, 64, 0);
  private final RailFootprintCell far = new RailFootprintCell(500, 64, 0);
  private final RailFootprintCell adjacent = new RailFootprintCell(1, 65, 0);

  private SectionScope prepare(boolean linked, boolean incomplete) {
    when(world.getUID()).thenReturn(id);
    var nodes = new HashMap<NodeId, RailNode>();
    var edges = new HashMap<EdgeId, RailEdge>();
    var footprints = new HashMap<EdgeId, RailEdgeFootprint>();
    var first = new RailFootprintCell(15, 64, 0);
    var second = new RailFootprintCell(350, 64, 0);
    for (int i = 0; i < 3; i++) {
      var a = NodeId.of("A" + i);
      var b = NodeId.of("B" + i);
      for (var node : List.of(a, b)) {
        nodes.put(
            node,
            new SignRailNode(
                node,
                NodeType.STATION,
                new Vector(i * 250, 64, 0),
                Optional.empty(),
                Optional.empty()));
      }
      var key = EdgeId.undirected(a, b);
      edges.put(key, new RailEdge(key, a, b, 250, 16, true, Optional.empty()));
      if (!incomplete || i != 1) {
        var cells =
            switch (i) {
              case 0 -> Set.of(local, first);
              case 1 -> linked ? Set.of(first, second) : Set.of(new RailFootprintCell(225, 64, 0));
              default -> Set.of(second, far, adjacent);
            };
        footprints.put(key, new RailEdgeFootprint(1, true, cells));
      }
    }
    var graph =
        new SimpleRailGraph(
            nodes, edges, Set.of(), RailInterlockingState.from(id, edges.keySet(), footprints));
    graphs.putSnapshot(world, graph, Instant.EPOCH);
    var scope = new SectionScope(graphs, id, graph);
    scope.prepare(NodeId.of("A0"));
    assertTrue(scope.current());
    return scope;
  }

  private RailGraphService.RailGraphStaleState stale() {
    return new RailGraphService.RailGraphStaleState(Instant.EPOCH, "same", "same", 6, 3, 6, true);
  }

  private RailGraphService.TrackEdit edit(RailFootprintCell cell) {
    long epoch = graphs.recordTrackSourceChange(id);
    return graphs.blockEditedTrack(
        id, epoch, List.of(PendingRebuildCell.trackEdit(cell)), stale(), Set.of(cell));
  }

  @Test
  void onlyACompleteChainCanKeepTheCurrentSession() {
    var scope = prepare(false, false);
    var event = edit(far);
    assertFalse(scope.current());
    scope.completed(event);
    assertTrue(scope.current());
    scope.completed(edit(far));
    assertTrue(scope.current());
    graphs.markStale(world, stale());
    assertFalse(scope.current());
    scope.completed(edit(far));
    assertFalse(scope.current());
  }

  @Test
  void unknownEpochAndMissingVersionAreNotReconciled() {
    var scope = prepare(false, false);
    graphs.recordTrackSourceChange(id);
    scope.completed(edit(far));
    assertFalse(scope.current());
    scope = prepare(false, false);
    graphs.markPendingRebuild(id, Set.of(PendingRebuildCell.trackEdit(local)));
    scope.completed(edit(far));
    assertFalse(scope.current());
  }

  @Test
  void nearbySlopeLinkedComponentAndPartialCoverageRemainProtected() {
    var scope = prepare(false, false);
    scope.completed(edit(adjacent));
    assertFalse(scope.current());
    scope = prepare(true, false);
    scope.completed(edit(far));
    assertFalse(scope.current());
    scope = prepare(false, true);
    scope.completed(edit(far));
    assertFalse(scope.current());
  }

  @Test
  void localChangeOrAnActiveEditorImmediatelyRevokesTheProof() {
    var scope = prepare(false, false);
    scope.completed(edit(local));
    assertFalse(scope.current());
    scope = prepare(false, false);
    var token = new Object();
    graphs.beginTrackSourceEdit(id, token);
    scope.completed(edit(far));
    assertFalse(scope.current());
    graphs.endTrackSourceEdit(id, token);
    assertFalse(scope.current());
  }
}
