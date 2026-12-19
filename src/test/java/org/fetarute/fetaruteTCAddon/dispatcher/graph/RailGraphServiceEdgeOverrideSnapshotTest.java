package org.fetarute.fetaruteTCAddon.dispatcher.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import org.bukkit.World;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeOverrideRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.junit.jupiter.api.Test;

/** 边覆盖只读快照：不改时复用同一份，写入与删除后立即反映；写在有名区间上的覆盖套到生效图的各子区间。 */
class RailGraphServiceEdgeOverrideSnapshotTest {

  private static final UUID WORLD = UUID.randomUUID();
  private static final NodeId A = NodeId.of("A");
  private static final NodeId B = NodeId.of("B");
  private static final NodeId N1 = NodeId.of("AUTO:world:1:64:0");
  private static final NodeId N2 = NodeId.of("AUTO:world:2:64:0");
  private static final NodeId M1 = NodeId.of("AUTO:world:3:64:0");
  private static final EdgeId EDGE = EdgeId.undirected(A, B);
  private static final EdgeId A_N1 = EdgeId.undirected(A, N1);
  private static final EdgeId N1_N2 = EdgeId.undirected(N1, N2);
  private static final EdgeId N2_B = EdgeId.undirected(N2, B);

  @Test
  void snapshotIsReusedUntilOverridesChange() {
    RailGraphService service = new RailGraphService();

    Map<EdgeId, RailEdgeOverrideRecord> empty = service.edgeOverrides(WORLD);
    assertTrue(empty.isEmpty());
    assertSame(empty, service.edgeOverrides(WORLD));

    service.putEdgeOverride(speedLimit(10.0));
    Map<EdgeId, RailEdgeOverrideRecord> afterPut = service.edgeOverrides(WORLD);
    assertEquals(OptionalDouble.of(10.0), afterPut.get(EDGE).speedLimitBlocksPerSecond());
    assertSame(afterPut, service.edgeOverrides(WORLD));

    service.putEdgeOverride(speedLimit(12.0));
    assertEquals(
        OptionalDouble.of(12.0),
        service.edgeOverrides(WORLD).get(EDGE).speedLimitBlocksPerSecond());

    service.deleteEdgeOverride(WORLD, EDGE);
    assertTrue(service.edgeOverrides(WORLD).isEmpty());
  }

  @Test
  void spanOverrideIsExpandedOntoEverySubEdge() {
    RailGraphService service = new RailGraphService();
    service.putSnapshot(world(), twoAutoSpanGraph(), Instant.EPOCH);
    RailEdgeOverrideRecord override = speedLimit(10.0);

    service.putEdgeOverride(override);

    Map<EdgeId, RailEdgeOverrideRecord> overrides = service.edgeOverrides(WORLD);
    assertEquals(Set.of(EDGE, A_N1, N1_N2, N2_B), overrides.keySet());
    assertSame(override, overrides.get(EDGE));
    assertSame(override, overrides.get(A_N1));
    assertSame(override, overrides.get(N1_N2));
    assertSame(override, overrides.get(N2_B));
    assertEquals(EDGE, overrides.get(N1_N2).edgeId(), "记录本身仍写在有名区间上");
    assertSame(overrides, service.edgeOverrides(WORLD));
    assertEquals(Optional.of(override), service.getEdgeOverride(WORLD, EDGE));
    assertTrue(service.getEdgeOverride(WORLD, A_N1).isEmpty(), "原始记录不因展开而变多");
  }

  @Test
  void overrideWrittenBeforeActivationIsExpandedAfterActivation() {
    RailGraphService service = new RailGraphService();
    service.putEdgeOverride(speedLimit(10.0));
    assertEquals(Set.of(EDGE), service.edgeOverrides(WORLD).keySet());

    service.putSnapshot(world(), twoAutoSpanGraph(), Instant.EPOCH);

    assertEquals(Set.of(EDGE, A_N1, N1_N2, N2_B), service.edgeOverrides(WORLD).keySet());
  }

  @Test
  void subEdgeOwnOverrideWinsOverTheSpanOverride() {
    RailGraphService service = new RailGraphService();
    service.putSnapshot(world(), twoAutoSpanGraph(), Instant.EPOCH);
    service.putEdgeOverride(speedLimit(10.0));
    service.putEdgeOverride(speedLimit(N1_N2, 5.0));

    Map<EdgeId, RailEdgeOverrideRecord> overrides = service.edgeOverrides(WORLD);

    assertEquals(OptionalDouble.of(5.0), overrides.get(N1_N2).speedLimitBlocksPerSecond());
    assertEquals(OptionalDouble.of(10.0), overrides.get(A_N1).speedLimitBlocksPerSecond());
    assertEquals(OptionalDouble.of(10.0), overrides.get(N2_B).speedLimitBlocksPerSecond());
  }

  @Test
  void reactivationFollowsTheNewSpans() {
    RailGraphService service = new RailGraphService();
    World world = world();
    service.putSnapshot(world, twoAutoSpanGraph(), Instant.EPOCH);
    service.putEdgeOverride(speedLimit(10.0));
    assertTrue(service.edgeOverrides(WORLD).containsKey(N1_N2));

    service.putSnapshot(world, oneAutoSpanGraph(), Instant.EPOCH.plusSeconds(1));

    assertEquals(
        Set.of(EDGE, EdgeId.undirected(A, M1), EdgeId.undirected(M1, B)),
        service.edgeOverrides(WORLD).keySet());

    service.putSnapshot(world, directGraph(), Instant.EPOCH.plusSeconds(2));

    assertEquals(Set.of(EDGE), service.edgeOverrides(WORLD).keySet());
  }

  @Test
  void effectiveSpeedLimitOfASubEdgeHonoursTheSpanOverride() {
    RailGraphService service = new RailGraphService();
    RailGraph graph = twoAutoSpanGraph();
    service.putSnapshot(world(), graph, Instant.EPOCH);
    RailEdge subEdge = graph.findEdge(N1_N2).orElseThrow();
    assertEquals(
        8.0, service.effectiveSpeedLimitBlocksPerSecond(WORLD, subEdge, Instant.EPOCH, 8.0));

    service.putEdgeOverride(speedLimit(5.0));
    assertEquals(
        5.0, service.effectiveSpeedLimitBlocksPerSecond(WORLD, subEdge, Instant.EPOCH, 8.0));

    service.putEdgeOverride(
        new RailEdgeOverrideRecord(
            WORLD,
            EDGE,
            OptionalDouble.of(5.0),
            OptionalDouble.of(2.0),
            Optional.of(Instant.EPOCH.plusSeconds(60)),
            false,
            Optional.empty(),
            Instant.EPOCH));
    assertEquals(
        2.0, service.effectiveSpeedLimitBlocksPerSecond(WORLD, subEdge, Instant.EPOCH, 8.0));
  }

  @Test
  void spanOverrideDoesNotLeakIntoOtherWorlds() {
    RailGraphService service = new RailGraphService();
    service.putSnapshot(world(), twoAutoSpanGraph(), Instant.EPOCH);
    service.putEdgeOverride(speedLimit(10.0));

    assertFalse(service.edgeOverrides(UUID.randomUUID()).containsKey(N1_N2));
  }

  private static World world() {
    World world = mock(World.class);
    when(world.getUID()).thenReturn(WORLD);
    when(world.getName()).thenReturn("world");
    return world;
  }

  /** A–N1–N2–B。 */
  private static RailGraph twoAutoSpanGraph() {
    return graph(
        Map.of(
            A,
            node(A, NodeType.WAYPOINT),
            B,
            node(B, NodeType.WAYPOINT),
            N1,
            auto(N1),
            N2,
            auto(N2)),
        edge(A, N1),
        edge(N1, N2),
        edge(N2, B));
  }

  /** A–M1–B。 */
  private static RailGraph oneAutoSpanGraph() {
    return graph(
        Map.of(A, node(A, NodeType.WAYPOINT), B, node(B, NodeType.WAYPOINT), M1, auto(M1)),
        edge(A, M1),
        edge(M1, B));
  }

  /** A–B 直连。 */
  private static RailGraph directGraph() {
    return graph(Map.of(A, node(A, NodeType.WAYPOINT), B, node(B, NodeType.WAYPOINT)), edge(A, B));
  }

  private static RailNode auto(NodeId id) {
    return node(id, NodeType.AUTO_BLOCK);
  }

  private static RailNode node(NodeId id, NodeType type) {
    return new SignRailNode(id, type, new Vector(0, 64, 0), Optional.empty(), Optional.empty());
  }

  private static RailEdge edge(NodeId from, NodeId to) {
    EdgeId id = EdgeId.undirected(from, to);
    return new RailEdge(id, id.a(), id.b(), 100, 0.0, true, Optional.empty());
  }

  private static RailGraph graph(Map<NodeId, RailNode> nodes, RailEdge... edges) {
    Map<EdgeId, RailEdge> edgesById = new HashMap<>();
    for (RailEdge edge : edges) {
      edgesById.put(edge.id(), edge);
    }
    return new SimpleRailGraph(nodes, edgesById, Set.of());
  }

  private static RailEdgeOverrideRecord speedLimit(double speed) {
    return speedLimit(EDGE, speed);
  }

  private static RailEdgeOverrideRecord speedLimit(EdgeId edgeId, double speed) {
    return new RailEdgeOverrideRecord(
        WORLD,
        edgeId,
        OptionalDouble.of(speed),
        OptionalDouble.empty(),
        Optional.empty(),
        false,
        Optional.empty(),
        Instant.EPOCH);
  }
}
