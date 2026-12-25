package org.fetarute.fetaruteTCAddon.passport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.PlatformResolution;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchService;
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
    sessions.depart(first, model, Set.of(a), Map.of());
    sessions.depart(first, model, Set.of(a, b), Map.of());
    sessions.leaveExcept(a, Optional.of("train"));
    assertTrue(sessions.arrive(first, Set.of(a)).isEmpty());
    var ride = sessions.arrive(next, Set.of(a, b)).orElseThrow();
    assertEquals(Set.of(a), ride.riders().keySet());
    assertEquals(120, ride.seconds());
    assertTrue(sessions.arrive(next, Set.of(a)).isEmpty());
    sessions.depart(next, model, Set.of(a, b), Map.of());
    var second = sessions.arrive(stop(4, "OP:S:C:1"), Set.of(a, b)).orElseThrow();
    assertEquals(Set.of(a, b), second.riders().keySet());
    assertEquals(ride.riders().get(a), second.riders().get(a));
    assertFalse(second.riders().get(a).equals(second.riders().get(b)));
    assertEquals(Set.of(a), ride.riders().keySet());
  }

  @Test
  void dismountReleaseAndReassignmentInvalidateTheLeg() {
    var first = stop(0, "OP:S:A:1");
    var next = stop(2, "OP:S:B:1");
    sessions.depart(first, model, Set.of(a, b), Map.of());
    sessions.leaveExcept(a, Optional.empty());
    assertTrue(sessions.arrive(next, Set.of(a)).isEmpty());
    sessions.depart(first, model, Set.of(a), Map.of());
    sessions.release("TRAIN");
    assertTrue(sessions.arrive(next, Set.of(a)).isEmpty());
    sessions.depart(first, model, Set.of(a), Map.of());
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
  void dynamicTurnbackOriginAndTwoPassesCountOneLegToTheFirstStop() {
    var origin = stop(0, "OP:S:A:2");
    var destination = stop(3, "OP:S:D:1");
    var stops =
        List.of(
            new RouteStop(
                route,
                0,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                RouteStopPassType.STOP,
                Optional.of("DYNAMIC:OP:S:A")),
            scheduled(1, "OP:S:B:1", RouteStopPassType.PASS),
            scheduled(2, "OP:S:C:1", RouteStopPassType.PASS),
            scheduled(3, destination.nodeId(), RouteStopPassType.STOP));
    assertTrue(Journey.passengerStop(RouteOperationType.OPERATION, stops, 0));
    sessions.depart(origin, model, Set.of(a), Map.of());
    for (int i : List.of(1, 2)) {
      assertFalse(Journey.passengerStop(RouteOperationType.OPERATION, stops, i));
      sessions.passed(stop(i, stops.get(i).waypointNodeId().orElseThrow()));
    }
    assertTrue(Journey.passengerStop(RouteOperationType.OPERATION, stops, 3));
    var leg = sessions.arrive(destination, Set.of(a, b)).orElseThrow();
    assertEquals(Set.of(a), leg.riders().keySet());
    assertEquals("OP:A", Journey.station(leg.departure()).orElseThrow());
    assertEquals(Set.of(1, 2), leg.platforms().keySet());
    assertEquals(180, leg.seconds());
    assertTrue(sessions.arrive(destination, Set.of(a)).isEmpty());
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
    var stops =
        List.of(
            scheduled(0, x.value(), RouteStopPassType.STOP),
            scheduled(1, y.value(), RouteStopPassType.PASS),
            scheduled(2, z.value(), RouteStopPassType.STOP));
    sessions.depart(from, model, Set.of(a), Map.of());
    var ride = sessions.arrive(to, Set.of(a)).orElseThrow();
    assertEquals(20, Journey.meters(Optional.of(graph), nodes, stops, ride, to).orElseThrow());
    assertTrue(
        Journey.meters(Optional.of(SimpleRailGraph.empty()), nodes, stops, ride, to).isEmpty());
  }

  @Test
  void dynamicPassUsesActualTrackAndNeverGuessesAnUnresolvedPlatform() {
    var from = stop(0, "OP:S:A:1");
    var to = stop(2, "OP:S:B:1");
    var x = NodeId.of(from.nodeId());
    var z = NodeId.of(to.nodeId());
    var declared = NodeId.of("OP:S:M:1");
    var actual = NodeId.of("OP:S:M:2");
    var xa = edge(x, actual, 10);
    var az = edge(actual, z, 10);
    var xd = edge(x, declared, 100);
    var dz = edge(declared, z, 100);
    var graph =
        new SimpleRailGraph(
            Map.of(x, node(x), z, node(z), declared, node(declared), actual, node(actual)),
            Map.of(xa.id(), xa, az.id(), az, xd.id(), xd, dz.id(), dz),
            Set.of());
    var nodes = List.of(x, declared, z);
    var stops =
        List.of(
            scheduled(0, x.value(), RouteStopPassType.STOP),
            new RouteStop(
                route,
                1,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                RouteStopPassType.PASS,
                Optional.of("DYNAMIC:OP:S:M:[1:2]")),
            scheduled(2, z.value(), RouteStopPassType.STOP));
    var dispatch = mock(RuntimeDispatchService.class);
    var definition = new RouteDefinition(RouteId.of("R"), nodes, Optional.empty());
    when(dispatch.resolveEffectiveWaypointsForEvent("Train", definition))
        .thenReturn(List.of(x, actual, z));
    when(dispatch.hasEffectiveNode("Train", definition, 1)).thenReturn(true);
    var selected = Journey.selectedPlatforms(dispatch, from, definition, stops);
    assertEquals(Map.of(1, actual), selected);
    sessions.depart(from, model, Set.of(a), selected);
    var before = sessions.arrive(to, Set.of(a)).orElseThrow();
    assertEquals(20, Journey.meters(Optional.of(graph), nodes, stops, before, to).orElseThrow());

    sessions.depart(from, model, Set.of(a), Map.of(1, declared));
    sessions.resolved(
        new PlatformResolution(
            "Train",
            "R",
            1,
            declared,
            Optional.of(declared),
            actual,
            Optional.empty(),
            true,
            Instant.EPOCH));
    var changed = sessions.arrive(to, Set.of(a)).orElseThrow();
    assertEquals(20, Journey.meters(Optional.of(graph), nodes, stops, changed, to).orElseThrow());

    sessions.depart(from, model, Set.of(a), Map.of(1, declared));
    sessions.passed(stop(1, actual.value()));
    var passed = sessions.arrive(to, Set.of(a)).orElseThrow();
    assertEquals(20, Journey.meters(Optional.of(graph), nodes, stops, passed, to).orElseThrow());
    assertEquals(120, passed.seconds());

    sessions.depart(from, model, Set.of(a), Map.of());
    sessions.resolved(
        new PlatformResolution(
            "Train",
            "other",
            1,
            declared,
            Optional.empty(),
            actual,
            Optional.empty(),
            true,
            Instant.EPOCH));
    var missing = sessions.arrive(to, Set.of(a)).orElseThrow();
    assertTrue(Journey.meters(Optional.of(graph), nodes, stops, missing, to).isEmpty());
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
