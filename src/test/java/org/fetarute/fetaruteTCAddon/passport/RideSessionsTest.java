package org.fetarute.fetaruteTCAddon.passport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationPassThrough;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationStopEvent;
import org.junit.jupiter.api.Test;

class RideSessionsTest {
  private final RideSessions sessions = new RideSessions();
  private final UUID route = UUID.randomUUID();
  private final UUID a = UUID.randomUUID();
  private final UUID b = UUID.randomUUID();
  private final Optional<String> model = Optional.of("sh_a8");

  private StationStopEvent stop(int i, String node) {
    return new StationStopEvent(
        "Train", Optional.of(route), "R", i, 5, node, Instant.EPOCH.plusSeconds(60L * i));
  }

  @Test
  void onlyThroughPassengersCountAndSeatChangesKeepTheStreak() {
    var first = stop(0, "OP:S:A:1");
    var next = stop(2, "OP:S:B:1");
    sessions.depart(first, model, Set.of(a));
    sessions.depart(first, model, Set.of(a, b));
    sessions.leaveExcept(a, Optional.of("train"));
    assertTrue(sessions.arrive(first, Set.of(a)).isEmpty());
    var ride = sessions.arrive(next, Set.of(a, b)).orElseThrow();
    assertEquals(Map.of(a, 1L), ride.riders());
    assertEquals(120, ride.seconds());
    assertTrue(sessions.arrive(next, Set.of(a)).isEmpty());
    sessions.depart(next, model, Set.of(a, b));
    assertEquals(
        Map.of(a, 2L, b, 1L),
        sessions.arrive(stop(4, "OP:S:C:1"), Set.of(a, b)).orElseThrow().riders());
    assertEquals(Map.of(a, 1L), ride.riders());
  }

  @Test
  void dismountReleaseAndReassignmentInvalidateTheLeg() {
    var first = stop(0, "OP:S:A:1");
    var next = stop(2, "OP:S:B:1");
    sessions.depart(first, model, Set.of(a, b));
    sessions.leaveExcept(a, Optional.empty());
    assertTrue(sessions.arrive(next, Set.of(a)).isEmpty());
    sessions.depart(first, model, Set.of(a));
    sessions.release("TRAIN");
    assertTrue(sessions.arrive(next, Set.of(a)).isEmpty());
    sessions.depart(first, model, Set.of(a));
    var other =
        new StationStopEvent(
            "Train", Optional.of(UUID.randomUUID()), "R", 2, 5, next.nodeId(), next.at());
    assertTrue(sessions.arrive(other, Set.of(a)).isEmpty());
    assertTrue(sessions.arrive(next, Set.of(a)).isEmpty());
  }

  @Test
  void passThroughRestoresOuterScopeAfterNestedCallbacksAndExceptions() {
    // 避免初始化插件与配置：只验证同步回调期间外层标志的生命周期。
    org.junit.jupiter.api.Assertions.assertThrows(
        IllegalStateException.class,
        () ->
            StationPassThrough.run(
                () -> {
                  assertTrue(StationPassThrough.active());
                  StationPassThrough.run(() -> assertTrue(StationPassThrough.active()));
                  assertTrue(StationPassThrough.active());
                  throw new IllegalStateException("模拟到发回调异常");
                }));
    org.junit.jupiter.api.Assertions.assertFalse(StationPassThrough.active());
  }

  @Test
  void passengerServiceIncludesCreateAndReturnBetweenTheirPublicStops() {
    var stops =
        List.of(
            scheduled(0, "OP:D:X:1", RouteStopPassType.STOP),
            scheduled(1, "OP:S:A:1", RouteStopPassType.STOP),
            scheduled(2, "OP:S:B:1", RouteStopPassType.PASS),
            scheduled(3, "OP:S:C:1", RouteStopPassType.TERMINATE),
            scheduled(4, "OP:D:Y:1", RouteStopPassType.STOP));
    for (var type : RouteOperationType.values()) {
      assertFalse(Journey.passengerStop(type, stops, -1));
      assertFalse(Journey.passengerStop(type, stops, 0));
      assertTrue(Journey.passengerStop(type, stops, 1));
      assertFalse(Journey.passengerStop(type, stops, 2));
      assertTrue(Journey.passengerStop(type, stops, 3));
      assertFalse(Journey.passengerStop(type, stops, 4));
      assertFalse(Journey.passengerStop(type, stops, 5));
      assertFalse(Journey.passengerStop(type, List.of(), 0));
    }
  }

  private RouteStop scheduled(int sequence, String node, RouteStopPassType type) {
    return new RouteStop(
        route,
        sequence,
        Optional.empty(),
        Optional.of(node),
        Optional.empty(),
        type,
        Optional.empty());
  }

  @Test
  void distanceFollowsIntermediateNodesAndActualPlatforms() {
    var from = stop(0, "OP:S:A:2");
    var to = stop(2, "OP:S:B:3");
    assertEquals(Journey.station(from), Journey.station(stop(0, "OP:S:A:1")));
    assertEquals(Optional.of("OP:A"), Journey.station(from));
    assertTrue(Journey.station(stop(0, "OP:S:A:1:2")).isEmpty());
    var x = NodeId.of(from.nodeId());
    var y = NodeId.of("OP:A:B:1:1");
    var z = NodeId.of(to.nodeId());
    var xy = edge(x, y, 10);
    var yz = edge(y, z, 10);
    var xz = edge(x, z, 1);
    var graph =
        new SimpleRailGraph(
            Map.of(x, node(x), y, node(y), z, node(z)),
            Map.of(xy.id(), xy, yz.id(), yz, xz.id(), xz),
            Set.of());
    var nodes = List.of(NodeId.of("OP:S:A:1"), y, NodeId.of("OP:S:B:1"));
    assertEquals(20, Journey.meters(Optional.of(graph), nodes, from, to).orElseThrow());
    assertTrue(Journey.meters(Optional.of(SimpleRailGraph.empty()), nodes, from, to).isEmpty());
  }

  private static SignRailNode node(NodeId id) {
    return new SignRailNode(
        id, NodeType.WAYPOINT, new Vector(0, 0, 0), Optional.empty(), Optional.empty());
  }

  private static RailEdge edge(NodeId a, NodeId b, int length) {
    var id = EdgeId.undirected(a, b);
    return new RailEdge(id, id.a(), id.b(), length, 0, true, Optional.empty());
  }
}
