package org.fetarute.fetaruteTCAddon.integration.tcc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import com.bergerkiller.bukkit.common.bases.IntVector3;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.junit.jupiter.api.Test;

/** TCC 改轨：提示限频（每名玩家在提示间隔内只提示一次），以及按方块索引与几何上界定位受影响的区间。 */
class TccTrackEditListenerTest {

  private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");
  private static final UUID WORLD = UUID.randomUUID();
  private static final NodeId A = NodeId.of("A");
  private static final NodeId B = NodeId.of("B");
  private static final EdgeId AB = EdgeId.undirected(A, B);

  private final AtomicReference<Instant> now = new AtomicReference<>(START);
  private final TccTrackEditListener listener =
      new TccTrackEditListener(
          new RailGraphService(),
          (world, cells, located) -> {},
          mock(LocaleManager.class),
          message -> {},
          now::get);

  @Test
  void firstEditNotifiesAndRepeatsWithinTheIntervalAreSuppressed() {
    UUID player = UUID.randomUUID();

    assertTrue(listener.shouldNotify(player));
    advance(Duration.ofSeconds(1));
    assertFalse(listener.shouldNotify(player));
    advance(Duration.ofSeconds(28));
    assertFalse(listener.shouldNotify(player), "29 秒仍在间隔内");
  }

  @Test
  void notifiesAgainOnceTheIntervalHasPassed() {
    UUID player = UUID.randomUUID();
    assertTrue(listener.shouldNotify(player));

    advance(TccTrackEditListener.NOTICE_INTERVAL);

    assertTrue(listener.shouldNotify(player), "恰好满间隔即可再提示");
  }

  @Test
  void suppressedEditsDoNotPushTheNextNoticeBack() {
    UUID player = UUID.randomUUID();
    assertTrue(listener.shouldNotify(player));
    advance(Duration.ofSeconds(20));
    assertFalse(listener.shouldNotify(player));

    advance(Duration.ofSeconds(10));
    assertTrue(listener.shouldNotify(player), "间隔从上一次真正提示起算");

    advance(Duration.ofSeconds(29));
    assertFalse(listener.shouldNotify(player));
    advance(Duration.ofSeconds(1));
    assertTrue(listener.shouldNotify(player));
  }

  @Test
  void playersAreRateLimitedIndependently() {
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();

    assertTrue(listener.shouldNotify(first));
    assertTrue(listener.shouldNotify(second));
    advance(Duration.ofSeconds(5));
    assertFalse(listener.shouldNotify(first));
    assertFalse(listener.shouldNotify(second));
  }

  @Test
  void editOnAnIndexedFootprintIsLocated() {
    RailInterlockingState state = indexedState();

    assertTrue(
        TccTrackEditListener.touchesIndexedEdge(state, Set.of(new RailFootprintCell(5, 64, 0))));
    assertFalse(
        TccTrackEditListener.touchesIndexedEdge(state, Set.of(new RailFootprintCell(50, 64, 0))));
    assertFalse(
        TccTrackEditListener.touchesIndexedEdge(
            RailInterlockingState.unavailable(), Set.of(new RailFootprintCell(5, 64, 0))));
  }

  @Test
  void unindexedEdgeIsSuspectedWithinHalfItsLengthOfAnEnd() {
    // A(0,64,0)–B(100,64,0)，长 100：离较近一端不超过 50（加余量）的位置都可能在它上面。
    RailGraph graph = graph(100);
    Set<EdgeId> none = TccTrackEditListener.indexedEdgesOf(RailInterlockingState.unavailable());

    assertTrue(
        TccTrackEditListener.mayTouchUnindexedEdge(graph, none, List.of(new Vector(30, 64, 40))));
    assertFalse(
        TccTrackEditListener.mayTouchUnindexedEdge(graph, none, List.of(new Vector(200, 64, 0))));
  }

  @Test
  void indexedEdgeIsNotSuspectedByTheGeometricBound() {
    RailGraph graph = graph(100);

    assertFalse(
        TccTrackEditListener.mayTouchUnindexedEdge(
            graph,
            TccTrackEditListener.indexedEdgesOf(indexedState()),
            List.of(new Vector(30, 64, 40))));
  }

  @Test
  void cellsAreTheBlocksOfThePositions() {
    assertEquals(
        Set.of(new RailFootprintCell(1, 64, -1), new RailFootprintCell(-2, 63, 0)),
        TccTrackEditListener.cellsOf(
            java.util.Arrays.asList(
                new Vector(1.5, 64.2, -0.5), null, new Vector(-1.5, 63.9, 0.1))));
  }

  @Test
  void movedNodeAlsoCoversItsNeighboursAndTheirRailBlocks() {
    TrackNode neighbour = trackNode(new Vector(10.5, 64, 0.5), new IntVector3(10, 64, 0));
    // 自定义了轨道方块：足迹按轨道方块记，与节点位置不在同一格。
    TrackNode moved = trackNode(new Vector(5.5, 64, 0.5), new IntVector3(5, 63, 0), neighbour);

    assertEquals(
        Set.of(
            new RailFootprintCell(5, 64, 0),
            new RailFootprintCell(5, 63, 0),
            new RailFootprintCell(10, 64, 0)),
        TccTrackEditListener.cellsOf(TccTrackEditListener.trackPositions(moved, true)));
    assertEquals(
        Set.of(new RailFootprintCell(5, 64, 0), new RailFootprintCell(5, 63, 0)),
        TccTrackEditListener.cellsOf(TccTrackEditListener.trackPositions(moved, false)));
  }

  private static TrackNode trackNode(
      Vector position, IntVector3 railBlock, TrackNode... neighbours) {
    TrackNode node = mock(TrackNode.class);
    when(node.getPosition()).thenReturn(position);
    when(node.getRailBlock(true)).thenReturn(railBlock);
    when(node.getNeighbours()).thenReturn(List.of(neighbours));
    return node;
  }

  /** A–B 的足迹 x=0..9 进了索引。 */
  private static RailInterlockingState indexedState() {
    Set<RailFootprintCell> cells = new java.util.TreeSet<>();
    for (int x = 0; x <= 9; x++) {
      cells.add(new RailFootprintCell(x, 64, 0));
    }
    return RailInterlockingState.from(
        WORLD,
        Set.of(AB),
        Map.of(AB, new RailEdgeFootprint(RailEdgeFootprint.CURRENT_FORMAT_VERSION, true, cells)));
  }

  private static RailGraph graph(int length) {
    Map<NodeId, RailNode> nodes = new HashMap<>();
    nodes.put(A, node(A, new Vector(0, 64, 0)));
    nodes.put(B, node(B, new Vector(length, 64, 0)));
    Map<EdgeId, RailEdge> edges = new HashMap<>();
    edges.put(AB, new RailEdge(AB, AB.a(), AB.b(), length, 0.0, true, Optional.empty()));
    return new SimpleRailGraph(nodes, edges, Set.of());
  }

  private static RailNode node(NodeId id, Vector position) {
    return new SignRailNode(id, NodeType.WAYPOINT, position, Optional.empty(), Optional.empty());
  }

  private void advance(Duration duration) {
    now.updateAndGet(instant -> instant.plus(duration));
  }
}
