package org.fetarute.fetaruteTCAddon.dispatcher.graph.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Map;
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

class PendingRebuildDiagnosticsTest {
  @Test
  void reportsTheNamedSectionWithAllPositionsAndTheEarliestTime() {
    UUID worldId = UUID.randomUUID();
    World world = mock(World.class);
    when(world.getUID()).thenReturn(worldId);
    NodeId a = NodeId.of("A"), auto = NodeId.of("AUTO:test:2:64:0"), b = NodeId.of("B");
    EdgeId left = EdgeId.undirected(a, auto), right = EdgeId.undirected(auto, b);
    RailFootprintCell first = new RailFootprintCell(1, 64, 0),
        second = new RailFootprintCell(3, 64, 0);
    var graph =
        new SimpleRailGraph(
            Map.of(
                a,
                node(a, NodeType.WAYPOINT),
                auto,
                node(auto, NodeType.AUTO_BLOCK),
                b,
                node(b, NodeType.WAYPOINT)),
            Map.of(left, edge(left), right, edge(right)),
            Set.of(),
            RailInterlockingState.from(
                worldId,
                Set.of(left, right),
                Map.of(
                    left, new RailEdgeFootprint(1, true, Set.of(first)),
                    right, new RailEdgeFootprint(1, true, Set.of(second)))));
    var service = new RailGraphService();
    service.putSnapshot(world, graph, Instant.now());
    Instant since = Instant.parse("2026-10-25T12:00:00Z");
    service.markPendingRebuild(
        worldId,
        Set.of(
            new PendingRebuildCell(first, Optional.empty(), Optional.of(since)),
            new PendingRebuildCell(second, Optional.empty(), Optional.of(since.plusSeconds(1)))));
    var rows = PendingRebuildDiagnostics.inspect(service, worldId);
    assertEquals(1, rows.size());
    assertEquals(Optional.of(EdgeId.undirected(a, b)), rows.getFirst().edge());
    assertEquals(Set.of(first, second), Set.copyOf(rows.getFirst().positions()));
    assertEquals(Optional.of(since), rows.getFirst().firstSeen());
  }

  @Test
  void withdrawnGraphsAndLegacyTimesRemainExplicitlyUnknown() {
    var service = new RailGraphService();
    UUID world = UUID.randomUUID();
    NodeId cause = NodeId.of("A");
    service.markPendingRebuild(
        world,
        Set.of(
            new PendingRebuildCell(
                new RailFootprintCell(1, 64, 0), Optional.of(cause), Optional.empty())));
    var row = PendingRebuildDiagnostics.inspect(service, world).getFirst();
    assertTrue(row.edge().isEmpty());
    assertTrue(row.firstSeen().isEmpty());
    assertEquals("sign", row.reason());
    assertEquals(Optional.of(cause), row.cause());
  }

  private static RailNode node(NodeId id, NodeType type) {
    return new SignRailNode(id, type, new Vector(), Optional.empty(), Optional.empty());
  }

  private static RailEdge edge(EdgeId id) {
    return new RailEdge(id, id.a(), id.b(), 100, 0, true, Optional.empty());
  }
}
