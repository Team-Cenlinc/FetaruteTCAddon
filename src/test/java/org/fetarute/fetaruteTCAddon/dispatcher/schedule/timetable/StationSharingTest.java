package org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.dispatcher.eta.model.RunTimeModel;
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
import org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointKind;
import org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointMetadata;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableConflictChecker.Conflict;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableConflictChecker.Footprints;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableConflictChecker.GraphIndex;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableConflictChecker.Kind;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableConflictChecker.Movement;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableConflictChecker.RouteProfile;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.scope.NeighborTimetable;
import org.junit.jupiter.api.Test;

/** 直连站间有独立回线，只有 B 至 C 能共享。轨道上不插入额外节点。 */
class StationSharingTest {
  private static final List<String> STOPS =
      List.of("OP:S:A:1", "OP:S:B:1", "OP:S:C:1", "OP:S:D:1", "OP:S:E:1");
  private static final UUID ID = TimetableTestFixtures.routeId("local");
  private static final TimetableBuildOptions.Following RULES =
      new TimetableBuildOptions.Following(1, 20, 1, 1, 1, Map.of(ID, 30L), 0, true);

  private static final BlockingTimes.Trajectories MODEL =
      run -> {
        int length = run.edges().stream().mapToInt(RailEdge::lengthBlocks).sum();
        double[] x = new double[length + 1];
        double[] t = new double[length + 1];
        double[] speed = new double[length + 1];
        for (int i = 0; i <= length; i++) {
          x[i] = i;
          t[i] = i / 10.0;
          speed[i] = 10;
        }
        return Optional.of(new RunTimeModel.Trajectory(x, t, speed));
      };

  private final RailGraph graph = graph(true);
  private final RouteProfile profile = profile("local", STOPS);

  /** 站间两车可重叠，入口固定边仍须独立出清。后车太近、站停变长或调大 separation 都会重新约束共享边。 */
  @Test
  void twoTrainsCanShareButTheBrakingFrontAndStationStayStillBind() {
    var selected = StationSharing.select(graph, List.of(profile), List.of(), RULES, MODEL);
    var shared = selected.get(ID).getFirst();
    assertNotNull(shared);
    assertEquals(188, shared.stationNeed());
    assertEquals(13, shared.tracking());
    var fixed = GraphIndex.of(graph).withBlocking(RULES, MODEL);
    var moving = GraphIndex.of(graph).withBlocking(RULES, MODEL, selected);
    assertFalse(check(fixed, 235, 0).isEmpty());
    assertTrue(check(moving, 235, 0).isEmpty(), () -> check(moving, 235, 0).toString());
    String key = TimetableConflictChecker.edgeKey(profile.segments().get(1).edges().getFirst());
    var overlap = check(moving, 140, 0);
    assertTrue(overlap.stream().noneMatch(c -> c.resource().startsWith(key)));
    assertTrue(overlap.stream().anyMatch(c -> c.resource().startsWith("edge:OP:S:A:1~OP:S:B:1")));
    assertTrue(check(moving, 15, 0).stream().anyMatch(c -> c.resource().startsWith(key)));
    assertTrue(check(moving, 40, 30).stream().anyMatch(c -> c.resource().equals(key)));
    assertTrue(
        TimetableConflictChecker.resourceKeysOf(profile, moving)
            .contains(key + StationSharing.CAPACITY));
    var slots = new Footprints(moving.withoutBlocking()).of(ID, profile).slots();
    assertEquals(5, slots.stream().filter(s -> s.kind() == Kind.TRACK).count());
    assertTrue(slots.stream().noneMatch(s -> TimetableConflictChecker.isBlocking(s.key())));
    var movements = List.of(move("A", 0), move("B", 100), move("C", 150));
    assertTrue(
        TimetableConflictChecker.check(moving, Map.of(ID, profile), movements, List.of(), 0)
            .conflicts()
            .stream()
            .anyMatch(c -> c.resource().startsWith(key) && c.second().equals("C")));
  }

  /** 同一交路经过两段独立长边。每段只用一条追踪约束和一份双车容量，保护边互不复用。 */
  @Test
  void independentSpansAlongOneRouteBothConstrainTheSchedule() {
    var points = new ArrayList<>(STOPS);
    points.addAll(List.of("OP:S:F:1", "OP:S:G:1", "OP:S:H:1", "OP:S:I:1"));
    var routeGraph = graph(true, false, points);
    var local = profile(routeGraph, "local", points, 5);
    var selected = StationSharing.select(routeGraph, List.of(local), List.of(), RULES, MODEL);
    assertEquals(
        List.of(1, 5), selected.get(ID).stream().map(s -> s.span().fromStop()).sorted().toList());
    var index = GraphIndex.of(routeGraph).withBlocking(RULES, MODEL, selected);
    var slots = new Footprints(index).of(ID, local).slots();
    assertEquals(2, slots.stream().filter(s -> s.key().endsWith(StationSharing.CAPACITY)).count());
    var report =
        TimetableConflictChecker.check(
            index,
            Map.of(ID, local),
            List.of(move("A", 0), move("B", 100), move("C", 150)),
            List.of(),
            0);
    for (var span : selected.get(ID)) {
      var key =
          TimetableConflictChecker.edgeKey(span.span().edges().getFirst())
              + StationSharing.CAPACITY;
      assertTrue(
          report.conflicts().stream()
              .anyMatch(c -> c.resource().equals(key) && c.second().equals("C")));
    }
  }

  /** 离中点很远的一次提速同样会推远制动前沿。站间时长与站停均相同时，追踪约束仍需收紧。 */
  @Test
  void brakingFrontBetweenStationsGovernsHeadway() {
    BlockingTimes.Trajectories faster =
        run ->
            MODEL
                .of(run)
                .map(
                    base -> {
                      var speed = base.speed();
                      if (speed.length > 300) {
                        speed[300] = 29;
                      }
                      return new RunTimeModel.Trajectory(base.distance(), base.seconds(), speed);
                    });
    var steady =
        StationSharing.select(graph, List.of(profile), List.of(), RULES, MODEL).get(ID).getFirst();
    var peak =
        StationSharing.select(graph, List.of(profile), List.of(), RULES, faster).get(ID).getFirst();
    assertEquals(steady.stationNeed(), peak.stationNeed());
    assertTrue(peak.tracking() > steady.tracking());
    var index = GraphIndex.of(graph).withBlocking(RULES, MODEL, Map.of(ID, List.of(steady)));
    var key = TimetableConflictChecker.edgeKey(steady.span().edges().getFirst());
    assertTrue(check(index, 100, 0).stream().noneMatch(c -> c.resource().startsWith(key)));
  }

  /** A 站发车时后车还未整列进入选区，即使预计 B 至 C 共享，也必须从 A 就申请到固定出口 D。 */
  @Test
  void earlierDepartureRetainsItsFullGateAcrossFutureSharedSpan() {
    var rules = new TimetableBuildOptions.Following(1, 20, 1, 1, 3, Map.of(ID, 30L), 0, true);
    var selected = StationSharing.select(graph, List.of(profile), List.of(), rules, MODEL);
    assertTrue(selected.containsKey(ID));
    var fixed = GraphIndex.of(graph).withBlocking(rules, MODEL);
    var moving = GraphIndex.of(graph).withBlocking(rules, MODEL, selected);
    String key = TimetableConflictChecker.edgeKey(profile.segments().get(2).edges().getFirst());
    var expected = fixed.blocking().of(profile, fixed).orElseThrow();
    var actual = moving.blocking().of(profile, moving).orElseThrow();
    assertEquals(-1, actual.need(key).orElseThrow());
    assertEquals(expected.need(key), actual.need(key));
    assertEquals(expected.release(key), actual.release(key));
    assertTrue(check(moving, 235, 0).stream().anyMatch(c -> c.resource().startsWith(key)));
  }

  /** 增加到站停留后，出口占用必须随实际发车时刻延长。 */
  @Test
  void longerDwellDelaysHandoverWithoutReprofiling() {
    var selected = StationSharing.select(graph, List.of(profile), List.of(), RULES, MODEL);
    var moving = GraphIndex.of(graph).withBlocking(RULES, MODEL, selected);
    var longer = profile("local", STOPS, 60);
    var slots = new Footprints(moving).of(ID, longer).slots();
    var exit =
        slots.stream()
            .filter(s -> s.key().endsWith(StationSharing.CAPACITY))
            .findFirst()
            .orElseThrow();
    assertEquals(
        longer.stops().get(2).departureOffsetSeconds() + selected.get(ID).getFirst().exitClear(),
        exit.to());
  }

  @Test
  void missingEvidenceOrDisabledControlKeepsTheWholeEdge() {
    var profiles = List.of(profile);
    assertTrue(StationSharing.select(graph(false), profiles, List.of(), RULES, MODEL).isEmpty());
    assertTrue(
        StationSharing.select(graph, profiles, List.of(), RULES.withTrainLengths(Map.of()), MODEL)
            .isEmpty());
    assertTrue(
        StationSharing.select(
                graph, profiles, List.of(), RULES.withTrainLengths(Map.of(ID, 100L)), MODEL)
            .isEmpty());
    assertTrue(
        StationSharing.select(graph, profiles, List.of(), RULES, BlockingTimes.Trajectories.NONE)
            .isEmpty());
    assertTrue(
        StationSharing.select(
                graph,
                profiles,
                List.of(),
                new TimetableBuildOptions.Following(1, 20, 1, 1, 3, Map.of(ID, 30L)),
                MODEL)
            .isEmpty());
    assertTrue(
        StationSharing.select(
                graph,
                profiles,
                List.of(),
                RULES,
                run ->
                    Optional.of(
                        new RunTimeModel.Trajectory(
                            new double[] {0, 100},
                            new double[] {0, Double.NaN},
                            new double[] {0, 0})))
            .isEmpty());
  }

  @Test
  void reverseNeighborOrUnknownVariantCannotBypassExclusiveTrack() {
    var reverse = profile("reverse", STOPS.reversed());
    var rules = RULES.withTrainLengths(Map.of(ID, 30L, reverse.routeId(), 30L));
    assertTrue(
        StationSharing.select(graph, List.of(profile, reverse), List.of(), rules, MODEL).isEmpty());
    var neighbor =
        new NeighborTimetable(
            ID,
            "neighbor",
            Instant.EPOCH,
            ZoneOffset.UTC,
            1,
            false,
            false,
            Map.of(ID, profile),
            List.of(),
            List.of(),
            List.of());
    assertTrue(
        StationSharing.select(graph, List.of(profile), List.of(neighbor), RULES, MODEL).isEmpty());
    var variant = profile.asVariant(reverse.routeId(), 10);
    var pair = List.of(profile, variant);
    assertTrue(StationSharing.select(graph, pair, List.of(), RULES, MODEL).isEmpty());
    assertEquals(2, StationSharing.select(graph, pair, List.of(), rules, MODEL).size());
  }

  /** 同一选区的两段曲线只取一次。投影不同发车时刻不重新走曲线，动态站台不能共用这份判断。 */
  @Test
  void curvesAreReadOnceAndUnresolvedPlatformsStayFixed() {
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    BlockingTimes.Trajectories curves =
        run -> {
          calls.incrementAndGet();
          return MODEL.of(run);
        };
    var selected = StationSharing.select(graph, List.of(profile), List.of(), RULES, curves);
    var index = GraphIndex.of(graph).withBlocking(RULES, curves, selected);
    check(index, 140, 0);
    check(index, 235, 0);
    assertEquals(2, calls.get());
    var platforms = new ArrayList<>(profile.platforms());
    var station = platforms.get(1);
    platforms.set(
        1, new TimetableConflictChecker.Platform(station.nodeId(), station.group(), true));
    var dynamic = new RouteProfile(ID, "local", profile.stops(), profile.segments(), platforms);
    assertTrue(StationSharing.select(graph, List.of(dynamic), List.of(), RULES, curves).isEmpty());
    assertEquals(2, calls.get());
  }

  /** 不论通过点是否明写，使用相同的停车到停车轨迹，入口出口均从相邻多边走行取出。 */
  @Test
  void sharedRunHasSameCapacityWithExplicitOrImplicitWaypoints() {
    var split = graph(true, true);
    var declared = new ArrayList<>(STOPS);
    declared.addAll(2, List.of("OP:B:C:1:001", "OP:B:C:1:002"));
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    for (var points : List.of(STOPS, declared)) {
      var local = profile(split, "local", points, 5);
      BlockingTimes.Trajectories curves =
          run -> {
            calls.incrementAndGet();
            return MODEL.of(run);
          };
      var selected = StationSharing.select(split, List.of(local), List.of(), RULES, curves);
      var chosen = selected.get(ID).getFirst();
      assertNotNull(chosen);
      assertEquals(3, chosen.span().edges().size());
      assertEquals(chosen.span().edges().getFirst().id(), chosen.edge());
      assertEquals(188, chosen.stationNeed());
      assertEquals(13, chosen.tracking());
      var index = GraphIndex.of(split).withBlocking(RULES, curves, selected);
      var slots = new Footprints(index).of(ID, local).slots();
      String key = TimetableConflictChecker.edgeKey(chosen.span().edges().getFirst());
      var first = slots.stream().filter(slot -> slot.key().equals(key)).findFirst().orElseThrow();
      var last =
          slots.stream()
              .filter(slot -> slot.key().equals(key + StationSharing.CAPACITY))
              .findFirst()
              .orElseThrow();
      assertEquals(15, first.from());
      assertEquals(37, first.to());
      assertEquals(15, last.from());
      assertEquals(225, last.to());
      assertEquals(
          2,
          slots.stream()
              .filter(
                  slot ->
                      slot.key().startsWith(key) && TimetableConflictChecker.isBlocking(slot.key()))
              .count());
      // 入口一条走行曲线、共享站间一条、出口一条。出口保护和固定前沿共用最后一条。
      assertEquals(3, calls.getAndSet(0));
      assertTrue(
          TimetableConflictChecker.check(
                  index, Map.of(ID, local), List.of(move("A", 0), move("B", 235)), List.of(), 0)
              .conflicts()
              .isEmpty());
      assertTrue(
          TimetableConflictChecker.check(
                  index, Map.of(ID, local), List.of(move("A", 0), move("B", 15)), List.of(), 0)
              .conflicts()
              .stream()
              .anyMatch(c -> c.resource().startsWith(key)));
      var partial = profile(split, "partial", declared.subList(2, 5), 5);
      assertTrue(
          StationSharing.select(split, List.of(local, partial), List.of(), RULES, MODEL).isEmpty());
    }
  }

  private List<Conflict> check(GraphIndex index, int gap, int separation) {
    return TimetableConflictChecker.check(
            index,
            Map.of(ID, profile),
            List.of(move("A", 0), move("B", gap)),
            List.of(),
            separation)
        .conflicts();
  }

  private Movement move(String code, int start) {
    return new Movement(code, ID, start, Optional.empty());
  }

  private RouteProfile profile(String code, List<String> points) {
    return profile(code, points, 5);
  }

  private RouteProfile profile(String code, List<String> points, int dwell) {
    return profile(graph, code, points, dwell);
  }

  private RouteProfile profile(RailGraph graph, String code, List<String> points, int dwell) {
    var route = TimetableTestFixtures.route(code, points);
    var id = TimetableTestFixtures.routeId(code);
    var stops = TimetableTestFixtures.stops(id, points.size(), dwell);
    for (int i = 1; i < points.size() - 1; i++) {
      if (points.get(i).startsWith("OP:B:C:")) {
        stops.set(
            i,
            new RouteStop(
                id,
                i,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                RouteStopPassType.PASS,
                Optional.empty()));
      }
    }
    var timing =
        new TimetableTimingCalculator()
            .compute(graph, TimetableTestFixtures.perEdgeSpeedModel(), route, stops, Duration.ZERO);
    assertTrue(timing.ok());
    return new RouteProfile(
        id,
        code,
        timing.stops(),
        timing.segments(),
        TimetableConflictChecker.platformsOf(timing.stops(), stops, route.waypoints()));
  }

  /** 两侧道岔位于五点窗口以外，回线使五点区段不属于物理单线桥。 */
  private static RailGraph graph(boolean complete) {
    return graph(complete, false);
  }

  private static RailGraph graph(boolean complete, boolean split) {
    return graph(complete, split, STOPS);
  }

  private static RailGraph graph(boolean complete, boolean split, List<String> stations) {
    var path = new ArrayList<>(stations);
    path.add("SWITCHER:X");
    path.add("SWITCHER:Y");
    var types = new HashMap<String, NodeType>();
    var links = new ArrayList<TimetableTestFixtures.Edge>();
    for (int i = 0; i < path.size(); i++) {
      String a = path.get(i);
      types.put(a, i < stations.size() ? NodeType.STATION : NodeType.SWITCHER);
      int length =
          i == 1 || i == 5 && i < stations.size() - 1 ? 2000 : i < stations.size() - 1 ? 100 : 1800;
      links.add(new TimetableTestFixtures.Edge(a, path.get((i + 1) % path.size()), length, 10));
    }
    if (split) {
      String ingress = "OP:A:B:1:001";
      String exit = "OP:C:D:1:001";
      types.put(ingress, NodeType.WAYPOINT);
      types.put(exit, NodeType.WAYPOINT);
      links.set(0, new TimetableTestFixtures.Edge(STOPS.get(0), ingress, 40, 10));
      links.set(2, new TimetableTestFixtures.Edge(STOPS.get(2), exit, 50, 10));
      links.add(new TimetableTestFixtures.Edge(ingress, STOPS.get(1), 60, 10));
      links.add(new TimetableTestFixtures.Edge(exit, STOPS.get(3), 50, 10));
      String first = "OP:B:C:1:001";
      String last = "OP:B:C:1:002";
      types.put(first, NodeType.WAYPOINT);
      types.put(last, NodeType.WAYPOINT);
      links.remove(1);
      links.add(new TimetableTestFixtures.Edge(STOPS.get(1), first, 400, 10));
      links.add(new TimetableTestFixtures.Edge(first, last, 1200, 10));
      links.add(new TimetableTestFixtures.Edge(last, STOPS.get(2), 400, 10));
    }
    var source = TimetableTestFixtures.graph(types, links);
    var nodes = new HashMap<NodeId, RailNode>();
    for (var n : source.nodes()) {
      if (n.type() == NodeType.WAYPOINT) {
        var meta =
            new WaypointMetadata(
                "OP", "B", Optional.of("C"), 1, Optional.of(n.id().value()), WaypointKind.INTERVAL);
        nodes.put(
            n.id(),
            new SignRailNode(
                n.id(), n.type(), n.worldPosition(), Optional.empty(), Optional.of(meta)));
      } else {
        nodes.put(n.id(), n);
      }
    }
    var edges = new HashMap<EdgeId, RailEdge>();
    var footprints = new HashMap<EdgeId, RailEdgeFootprint>();
    for (var e : source.edges()) {
      edges.put(e.id(), e);
      if (complete) {
        var cell = new RailFootprintCell(10 * edges.size(), 64, 0);
        footprints.put(e.id(), new RailEdgeFootprint(1, true, Set.of(cell)));
      }
    }
    return new SimpleRailGraph(
        nodes, edges, Set.of(), RailInterlockingState.from(ID, edges.keySet(), footprints));
  }
}
