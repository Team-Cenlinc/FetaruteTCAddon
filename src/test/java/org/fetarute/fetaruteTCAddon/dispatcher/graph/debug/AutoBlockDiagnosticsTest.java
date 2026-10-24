package org.fetarute.fetaruteTCAddon.dispatcher.graph.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeOverrideRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.junit.jupiter.api.Test;

/** 诊断只读图中真实生成的自动点；空间近邻不能被解释成轨道连通关系。 */
class AutoBlockDiagnosticsTest {
  private static final UUID WORLD = UUID.randomUUID();
  private static final NodeId A = NodeId.of("OP:S:A:1");
  private static final NodeId N = NodeId.of("AUTO:world:10:64:0");
  private static final NodeId M = NodeId.of("AUTO:world:20:64:0");
  private static final NodeId B = NodeId.of("OP:S:B:1");
  private final RailGraphService service = mock(RailGraphService.class);

  @Test
  void nearbyPointsDescribeTheirNamedSpanAndActualSubEdgeLengths() {
    install();

    var report =
        new AutoBlockDiagnostics(service)
            .nearby(WORLD, new Vector(10.5, 64.5, 0.5), 64, 1, Instant.EPOCH)
            .orElseThrow();

    assertEquals(2, report.total());
    assertEquals(1, report.points().size());
    var point = report.points().get(0);
    assertEquals(N, point.nodeId());
    assertEquals(Optional.of(EdgeId.undirected(A, B)), point.namedEdge());
    assertEquals(
        List.of(10, 20),
        point.segments().stream()
            .map(AutoBlockDiagnostics.Segment::lengthBlocks)
            .sorted()
            .toList());
    assertTrue(
        point.segments().stream()
            .allMatch(segment -> segment.status() == AutoBlockDiagnostics.Status.OPEN));
  }

  @Test
  void blockReasonsAreReadFreshAndTtlExpiresWithoutRebuildingTheGraph() {
    install();
    EdgeId edge = EdgeId.undirected(A, N);
    AutoBlockDiagnostics diagnostics = new AutoBlockDiagnostics(service);
    when(service.pendingRebuildBlockedEdges(WORLD)).thenReturn(Set.of(edge));
    assertEquals(AutoBlockDiagnostics.Status.PENDING_REBUILD, status(diagnostics, Instant.EPOCH));

    when(service.pendingRebuildBlockedEdges(WORLD)).thenReturn(Set.of());
    when(service.edgeOverrides(WORLD))
        .thenReturn(
            Map.of(
                edge,
                new RailEdgeOverrideRecord(
                    WORLD,
                    edge,
                    OptionalDouble.empty(),
                    OptionalDouble.empty(),
                    Optional.empty(),
                    false,
                    Optional.of(Instant.EPOCH.plusSeconds(5)),
                    Instant.EPOCH)));
    assertEquals(AutoBlockDiagnostics.Status.TEMPORARY_BLOCKED, status(diagnostics, Instant.EPOCH));
    assertEquals(
        AutoBlockDiagnostics.Status.OPEN, status(diagnostics, Instant.EPOCH.plusSeconds(5)));
  }

  @Test
  void spatialFilteringDoesNotInventConnectionsAndMissingGraphsStayMissing() {
    AutoBlockDiagnostics diagnostics = new AutoBlockDiagnostics(service);
    assertTrue(diagnostics.nearby(WORLD, new Vector(), 64, 32, Instant.EPOCH).isEmpty());
    install();
    var report =
        diagnostics.nearby(WORLD, new Vector(20, 64, 0), 1, 32, Instant.EPOCH).orElseThrow();
    assertEquals(
        List.of(M), report.points().stream().map(AutoBlockDiagnostics.Point::nodeId).toList());
    assertEquals(1, report.total());
    assertTrue(
        diagnostics
            .nearby(WORLD, new Vector(200, 64, 0), 1, 32, Instant.EPOCH)
            .orElseThrow()
            .points()
            .isEmpty());
  }

  private static AutoBlockDiagnostics.Status status(AutoBlockDiagnostics diagnostics, Instant now) {
    return diagnostics
        .nearby(WORLD, new Vector(10, 64, 0), 1, 1, now)
        .orElseThrow()
        .points()
        .get(0)
        .segments()
        .stream()
        .filter(segment -> segment.neighbour().equals(A))
        .findFirst()
        .orElseThrow()
        .status();
  }

  private void install() {
    Map<NodeId, RailNode> nodes = new LinkedHashMap<>();
    for (NodeId id : List.of(A, N, M, B)) {
      nodes.put(
          id,
          new SignRailNode(
              id,
              id.equals(N) || id.equals(M) ? NodeType.AUTO_BLOCK : NodeType.STATION,
              new Vector(id.equals(N) ? 10 : id.equals(M) ? 20 : 0, 64, 0),
              Optional.empty(),
              Optional.empty()));
    }
    Map<EdgeId, RailEdge> edges = new LinkedHashMap<>();
    add(edges, A, N, 10);
    add(edges, N, M, 20);
    add(edges, M, B, 30);
    when(service.getSnapshot(WORLD))
        .thenReturn(
            Optional.of(
                new RailGraphService.RailGraphSnapshot(
                    new SimpleRailGraph(nodes, edges, Set.of()), Instant.EPOCH)));
  }

  private static void add(Map<EdgeId, RailEdge> edges, NodeId from, NodeId to, int length) {
    EdgeId id = EdgeId.undirected(from, to);
    edges.put(id, new RailEdge(id, from, to, length, 8.0, true, Optional.empty()));
  }
}
