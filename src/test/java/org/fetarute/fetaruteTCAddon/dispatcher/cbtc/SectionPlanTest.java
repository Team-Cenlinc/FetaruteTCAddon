package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Rail;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SingleLineSectionInfo;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.TrainCartsAutoBlockTrackProbe;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingCoverage;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPathFinder;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointKind;
import org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointMetadata;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache.RouteEntry;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache.RouteRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/** 三角区最小合成图。核对候选图长不代表实际列车能从任意入口转向任意出口。 */
class SectionPlanTest {
  private final Map<NodeId, RailNode> nodes = new HashMap<>();
  private final Map<EdgeId, RailEdge> edges = new HashMap<>();

  private void line(String names, int... lengths) {
    var ids = Arrays.stream(names.split(" ")).map(NodeId::of).toList();
    assertEquals(lengths.length + 1, ids.size());
    for (NodeId id : ids) {
      String key = id.value();
      NodeType type =
          key.length() == 1
              ? NodeType.SWITCHER
              : key.startsWith("WP")
                  ? NodeType.WAYPOINT
                  : key.startsWith("AUTO") ? NodeType.AUTO_BLOCK : NodeType.STATION;
      Optional<WaypointMetadata> metadata =
          type == NodeType.WAYPOINT
              ? Optional.of(
                  new WaypointMetadata(
                      "SURC",
                      "WSD",
                      Optional.of("JBS"),
                      1,
                      Optional.of(key),
                      WaypointKind.INTERVAL))
              : Optional.empty();
      nodes.put(id, new SignRailNode(id, type, new Vector(), Optional.empty(), metadata));
    }
    for (int i = 0; i < lengths.length; i++) {
      EdgeId id = EdgeId.undirected(ids.get(i), ids.get(i + 1));
      edges.put(id, new RailEdge(id, id.a(), id.b(), lengths[i], 20, true, Optional.empty()));
    }
  }

  /** KL 实际四边长度。短窗口、同一首边和入口等待都能发起踏勘，仍需唯一的出口及同向完整交路。 */
  @Test
  void stationSpanUsesOriginalEdgesAndRequiresVerifiedDirection() {
    String names = "DHR CEC CTP TSY SHM";
    line(names, 929, 3548, 1206, 702);
    var path = Arrays.stream(names.split(" ")).map(NodeId::of).toList();
    var graph = new SimpleRailGraph(nodes, edges, Set.of());
    var id = UUID.randomUUID();
    var inspected = plan("DHR", "SHM", Map.of(id, route("KL", names)));
    assertTrue(inspected.stationSpan());
    assertTrue(inspected.canObserve());
    assertEquals(4, inspected.edges().size());
    assertEquals(3548, graph.findEdge(inspected.edges().get(1)).orElseThrow().lengthBlocks());
    assertFalse(plan("DHR", "SHM", Map.of(id, route("KL", "DHR CEC CTP"))).canObserve());
    assertFalse(
        plan(
                "DHR",
                "SHM",
                Map.of(id, route("KL", names), UUID.randomUUID(), route("back", "CTP CEC")))
            .canObserve());
    var world = mock(World.class);
    when(world.isChunkLoaded(0, 0)).thenReturn(true);
    var expected = new SectionAutoPilot.Candidate(id, path.getFirst(), path.getLast());
    for (var rear : List.of(path.subList(0, 2), path.subList(0, 3), path.subList(1, 3))) {
      var auto = new SectionAutoPilot();
      auto.observe(id, "lead", path.subList(1, 3));
      auto.observe(id, "rear", rear);
      assertEquals(expected, auto.candidate("rear", graph, world).orElseThrow());
      auto.observe(id, "reverse", path.subList(1, 3).reversed());
      assertTrue(auto.candidate("rear", graph, world).isEmpty());
    }
    line("CTP SIDE", 30);
    assertThrows(
        IllegalArgumentException.class, () -> plan("DHR", "SHM", Map.of(id, route("KL", names))));
  }

  /** 明写或省略中间点都要核对有向展开。短前瞻能找到已驶过区间点的前车，绝不省略两端保护边。 */
  @Test
  void stationSpanFollowsExistingWaypointsAndAutoBlocks() {
    String names = "AA BB WP1 AUTO1 WP2 CC DD EE";
    line(names, 100, 400, 600, 600, 400, 100, 100);
    var path = Arrays.stream(names.split(" ")).map(NodeId::of).toList();
    var graph = new SimpleRailGraph(nodes, edges, Set.of());
    var id = UUID.randomUUID();
    for (String declaration : List.of(names, "AA BB CC DD EE", "AA BB WP2 CC DD EE")) {
      var preview = plan("AA", "EE", Map.of(id, route("out", declaration)));
      assertTrue(preview.stationSpan());
      assertTrue(preview.canObserve());
    }
    for (String invalid :
        List.of("AA CC DD EE", "AA BB DD EE", "AA BB CC EE", "AA BB WP2 WP1 CC DD EE")) {
      assertFalse(plan("AA", "EE", Map.of(id, route("invalid", invalid))).canObserve());
    }
    var stopping = entry(id, route("stopping", names), Optional.empty());
    var stops = new java.util.ArrayList<>(stopping.stops());
    stops.set(
        2,
        new RouteStop(
            id,
            2,
            Optional.empty(),
            Optional.of("WP1"),
            Optional.of(30),
            RouteStopPassType.STOP,
            Optional.empty()));
    assertFalse(
        SectionPlan.inspect(
                graph,
                path.getFirst(),
                path.getLast(),
                List.of(new RouteEntry(id, stopping.definition(), stopping.record(), stops)))
            .canObserve());
    var world = mock(World.class);
    when(world.isChunkLoaded(0, 0)).thenReturn(true);
    var expected = new SectionAutoPilot.Candidate(id, path.getFirst(), path.getLast());
    for (int start : List.of(0, 1)) {
      var auto = new SectionAutoPilot();
      auto.observe(id, "lead", path.subList(3, 5));
      auto.observe(id, "rear", path.subList(start, start + 2));
      assertEquals(expected, auto.candidate("rear", graph, world).orElseThrow());
      auto.observe(id, "opposed", path.subList(4, 6).reversed());
      assertTrue(auto.candidate("rear", graph, world).isEmpty());
    }
    line("WP2 SIDE", 10);
    assertThrows(
        IllegalArgumentException.class, () -> plan("AA", "EE", Map.of(id, route("out", names))));
  }

  /** 前后两个站间也可能全是路径点，完整声明必须实际经过未明写的固定保护边。 */
  @Test
  void stationSpanRequiresAllExpandedGuardEdges() {
    line("AA WP0 BB WP1 WP2 CC WP3 WP4 DD", 60, 100, 300, 700, 500, 120, 150, 100);
    var routeId = UUID.randomUUID();
    assertTrue(plan("WP0", "WP4", Map.of(routeId, route("out", "AA BB CC DD"))).canObserve());
    for (String partial : List.of("BB CC DD", "AA BB CC", "AA BB CC WP3", "AA BB DD")) {
      assertFalse(plan("WP0", "WP4", Map.of(routeId, route("short", partial))).canObserve());
    }
    assertFalse(
        plan(
                "WP0",
                "WP4",
                Map.of(
                    routeId,
                    route("out", "AA BB CC DD"),
                    UUID.randomUUID(),
                    route("back", "DD CC")))
            .canObserve());
  }

  /** 3,548 格被拆为 28 条边，两侧保护边也是自动点。自动点不能把站间切断或掩盖中间的封锁。 */
  @Test
  void virtualGuardsAndLongStationSpanStillRequireEverySubEdge() {
    String middle =
        java.util.stream.IntStream.range(1, 28)
            .mapToObj(i -> "AUTO:w:" + i + ":64:0")
            .collect(java.util.stream.Collectors.joining(" "));
    String names = "AA AUTO:w:0:64:0 BB " + middle + " CC AUTO:w:28:64:0 AUTO:w:29:64:0 DD";
    var path = Arrays.stream(names.split(" ")).map(NodeId::of).toList();
    int[] lengths = new int[path.size() - 1];
    Arrays.fill(lengths, 127);
    lengths[2] = 119;
    line(names, lengths);
    var id = UUID.randomUUID();
    var graph = new SimpleRailGraph(nodes, edges, Set.of());
    var world = mock(World.class);
    when(world.isChunkLoaded(0, 0)).thenReturn(true);
    var pilot = new SectionAutoPilot();
    pilot.observe(id, "lead", path.subList(21, 23));
    pilot.observe(id, "rear", path.subList(1, 4));
    var candidate = pilot.candidate("rear", graph, world).orElseThrow();
    assertEquals(path.get(1), candidate.from());
    assertEquals(path.get(path.size() - 2), candidate.to());
    var inspected =
        plan(
            candidate.from().value(),
            candidate.to().value(),
            Map.of(id, route("out", "AA BB CC DD")));
    assertTrue(inspected.stationSpan());
    assertTrue(inspected.canObserve());
    var blocked =
        new SimpleRailGraph(nodes, edges, Set.of(EdgeId.undirected(path.get(18), path.get(19))));
    assertTrue(pilot.candidate("rear", blocked, world).isEmpty());
    assertFalse(StationSpan.withinWindow(java.util.Collections.nCopies(14, "WP"), i -> false));
    assertFalse(StationSpan.withinWindow(java.util.Collections.nCopies(513, "AUTO"), i -> true));
  }

  /** 遇到封锁边时在前方有名点交接，不能跳过中间的封锁继续找出口。 */
  @Test
  void automaticSurveyKeepsOnlyIndependentPrefix() {
    String names = "AA WP1 WP2 WP3 WP4 BB";
    line(names, 100, 100, 100, 100, 100);
    var path = Arrays.stream(names.split(" ")).map(NodeId::of).toList();
    var world = mock(World.class);
    when(world.isChunkLoaded(0, 0)).thenReturn(true);
    var id = UUID.randomUUID();
    var auto = new SectionAutoPilot();
    auto.observe(id, "lead", path.subList(1, 3));
    auto.observe(id, "rear", path);
    var graph =
        new SimpleRailGraph(nodes, edges, Set.of(EdgeId.undirected(path.get(4), path.get(5))));
    assertEquals(path.get(4), auto.candidate("rear", graph, world).orElseThrow().to());
    var junction = Mockito.spy(new SimpleRailGraph(nodes, edges, Set.of()));
    Mockito.doReturn(Set.of("cross"))
        .when(junction)
        .zoneKeysForEdge(EdgeId.undirected(path.get(4), path.get(5)));
    assertEquals(path.get(4), auto.candidate("rear", junction, world).orElseThrow().to());
    graph = new SimpleRailGraph(nodes, edges, Set.of(EdgeId.undirected(path.get(2), path.get(3))));
    assertTrue(auto.candidate("rear", graph, world).isEmpty());
  }

  /** 同向不同首边才启动踏勘。反向、跨世界、出口不足、道岔与重复边都不能靠距离拼接。 */
  @Test
  void automaticCandidateRequiresTwoAlignedPlansAndAnExit() {
    line("AA WP1 WP2 WP3 BB", 60, 60, 60, 60);
    var graph = new SimpleRailGraph(nodes, edges, Set.of());
    var path = Arrays.stream("AA WP1 WP2 WP3 BB".split(" ")).map(NodeId::of).toList();
    UUID world = UUID.randomUUID();
    World loaded = mock(World.class);
    when(loaded.isChunkLoaded(0, 0)).thenReturn(true);
    var auto = new SectionAutoPilot();
    auto.observe(world, "tail", path);
    auto.observe(UUID.randomUUID(), "other", path.subList(1, 5));
    assertTrue(auto.candidate("tail", graph, loaded).isEmpty());
    auto.observe(world, "lead", path.subList(1, 5));
    assertEquals(
        new SectionAutoPilot.Candidate(world, path.getFirst(), path.getLast()),
        auto.candidate("tail", graph, loaded).orElseThrow());
    var opposed = new SectionAutoPilot();
    opposed.observe(world, "tail", path);
    opposed.observe(world, "lead", path.subList(1, 5));
    opposed.observe(world, "reverse", path.reversed().subList(2, 5));
    assertTrue(opposed.candidate("tail", graph, loaded).isEmpty());
    line("WP2 SIDE", 10);
    assertTrue(
        auto.candidate("tail", new SimpleRailGraph(nodes, edges, Set.of()), loaded).isEmpty());
    auto.observe(world, "exit", path.subList(2, 5));
    assertTrue(auto.candidate("tail", graph, loaded).isEmpty());
    auto.observe(world, "same", path);
    assertTrue(auto.candidate("tail", graph, loaded).isEmpty());
  }

  /** 远端未加载可提前交接，车间空洞或出口余量不足则连只读踏勘也不启动。 */
  @Test
  void automaticSurveyStopsAtFirstUnloadedChunk() {
    String names = "AA WP1 WP2 WP3 WP4 BB";
    line(names, 60, 60, 60, 60, 60);
    var path = Arrays.stream(names.split(" ")).map(NodeId::of).toList();
    for (int i = 0; i < path.size(); i++) {
      var id = path.get(i);
      var node = nodes.get(id);
      nodes.put(
          id,
          new SignRailNode(
              id,
              node.type(),
              new Vector(-517, 76, 16 * i),
              Optional.empty(),
              node.waypointMetadata()));
    }
    var graph = new SimpleRailGraph(nodes, edges, Set.of());
    World loaded = mock(World.class);
    for (int i = 0; i < 5; i++) {
      when(loaded.isChunkLoaded(-33, i)).thenReturn(true);
    }
    var auto = new SectionAutoPilot();
    UUID world = UUID.randomUUID();
    auto.observe(world, "lead", path.subList(1, 6));
    auto.observe(world, "tail", path);
    assertEquals(path.get(4), auto.candidate("tail", graph, loaded).orElseThrow().to());
    when(loaded.isChunkLoaded(-33, 5)).thenReturn(true);
    when(loaded.isChunkLoaded(-33, 2)).thenReturn(false);
    assertTrue(auto.candidate("tail", graph, loaded).isEmpty());
  }

  private SectionPlan plan(String a, String b, Map<UUID, RouteDefinition> routes) {
    return SectionPlan.inspect(
        new SimpleRailGraph(nodes, edges, Set.of()),
        NodeId.of(a),
        NodeId.of(b),
        routes.entrySet().stream()
            .map(e -> entry(e.getKey(), e.getValue(), Optional.empty()))
            .toList());
  }

  private RouteEntry entry(UUID id, RouteDefinition route, Optional<String> notes) {
    var stops =
        route.waypoints().stream()
            .map(
                node ->
                    new RouteStop(
                        id,
                        1,
                        Optional.empty(),
                        Optional.of(node.value()),
                        Optional.empty(),
                        RouteStopPassType.PASS,
                        notes))
            .toList();
    return new RouteEntry(id, route, org.mockito.Mockito.mock(RouteRecord.class), stops);
  }

  private RouteDefinition route(String code, String names) {
    return new RouteDefinition(
        RouteId.of(code),
        Arrays.stream(names.split(" ")).map(NodeId::of).toList(),
        Optional.empty());
  }

  /** 试用和点名限速都核对原图最后一条边，不能漏掉覆盖视图下的联锁和桥链。 */
  @Test
  void pilotRejectsInterlockingBridgeAndMissingEdge() {
    line("WSD WP1 JBS", 100, 150);
    var candidate = plan("WSD", "JBS", Map.of(UUID.randomUUID(), route("DS", "WSD JBS")));
    var graph = Mockito.mock(SimpleRailGraph.class);
    for (var edge : candidate.edges()) {
      Mockito.when(graph.findEdge(edge)).thenReturn(Optional.of(edges.get(edge)));
    }
    var last = candidate.edges().getLast();
    assertTrue(candidate.independent(graph, () -> {}));
    var world = UUID.randomUUID();
    assertFalse(candidate.supportsMoving(graph, world, () -> {}));
    var physical = Mockito.mock(RailInterlockingState.class);
    Mockito.when(graph.interlockingState()).thenReturn(physical);
    Mockito.when(physical.worldId()).thenReturn(Optional.of(world));
    Mockito.when(physical.coverage()).thenReturn(new RailInterlockingCoverage(2, 2, true));
    Mockito.when(physical.expectedEdges()).thenReturn(Set.copyOf(candidate.edges()));
    assertTrue(candidate.supportsMoving(graph, world, () -> {}));
    assertFalse(candidate.supportsMoving(graph, UUID.randomUUID(), () -> {}));
    Mockito.when(graph.zoneKeysForEdge(last)).thenReturn(Set.of("zone"));
    assertFalse(candidate.independent(graph, () -> {}));
    assertFalse(candidate.supportsMoving(graph, world, () -> {}));
    Mockito.when(graph.zoneKeysForEdge(last)).thenReturn(Set.of());
    var section =
        new SingleLineSectionInfo(
            "bridge:test",
            last.a(),
            last.b(),
            List.of(last.a(), last.b()),
            List.of(last.a(), last.b()),
            List.of(),
            true);
    Mockito.when(graph.sectionInfoForEdge(last)).thenReturn(Optional.of(section));
    assertFalse(candidate.independent(graph, () -> {}));
    assertFalse(candidate.supportsMoving(graph, world, () -> {}));
    Mockito.when(graph.sectionInfoForEdge(last)).thenReturn(Optional.empty());
    Mockito.when(graph.findEdge(last)).thenReturn(Optional.empty());
    assertFalse(candidate.independent(graph, () -> {}));
  }

  @Test
  void triangleNeverJoinsSeparateTurns() {
    line(
        "W1 WP10 WP9 WP8 WP7 WP6 WP5 WP4 WP3 WP2 WP1 J1",
        45,
        32,
        30,
        35,
        24,
        26,
        28,
        28,
        24,
        33,
        33);
    line("J4 WP12 WP13 WP14 WP15 WP16 WP17 W4", 69, 30, 65, 42, 20, 21, 46);
    line("J3 D C A S1", 153, 2, 16, 146);
    line("W2 A", 270);
    line("S2 B J2", 149, 172);
    line("B C", 17);
    line("D W3", 255);
    assertEquals(338, plan("W1", "J1", Map.of()).length());
    assertEquals(293, plan("J4", "W4", Map.of()).length());
    checkBlocked("J3 D C A S1", 317);
    checkBlocked("W2 A S1", 416);
    checkBlocked("S2 B J2", 321);
    checkBlocked("S2 B C D W3", 423);
    checkBlocked("B C A", 33);
    checkBlocked("S2 B C A S1", 328);
  }

  private void checkBlocked(String expected, long length) {
    var path = route("MT", expected).waypoints();
    var a = path.getFirst();
    var b = path.getLast();
    var candidate =
        new RailGraphPathFinder()
            .shortestPath(
                new SimpleRailGraph(nodes, edges, Set.of()),
                a,
                b,
                RailGraphPathFinder.Options.shortestDistance())
            .orElseThrow();
    assertEquals(path, candidate.nodes());
    assertEquals(length, candidate.totalLengthBlocks());
    assertTrue(
        assertThrows(IllegalArgumentException.class, () -> plan(a.value(), b.value(), Map.of()))
            .getMessage()
            .startsWith("boundary"));
  }

  @Test
  void explicitAndImplicitPathsUseSameRails() {
    line("W1 WP1 AUTO1 WP2 J1", 40, 60, 70, 10);
    UUID a = UUID.randomUUID(), b = UUID.randomUUID();
    var plan =
        plan(
            "W1",
            "J1",
            Map.of(
                a,
                route("MT2", "W1 WP1 WP2 J1"),
                b,
                route("MT3", "W1 J1"),
                UUID.randomUUID(),
                route("opposite", "J1 W1")));
    assertEquals(Set.of(a, b), plan.routes().keySet());
    assertEquals(Set.of("opposite"), plan.reverse());
    assertThrows(IllegalArgumentException.class, () -> plan("W1", "AUTO1", Map.of()));
  }

  @Test
  void outsideStopsCoverBothDirectionsOfInnerSection() {
    line("AA WP1 WP2 BB", 60, 80, 90);
    var forward = UUID.randomUUID();
    var result =
        plan(
            "WP1",
            "WP2",
            Map.of(forward, route("F", "AA BB"), UUID.randomUUID(), route("R", "BB AA")));
    assertEquals(Set.of("R"), result.reverse());
    assertFalse(result.canObserve());
    assertTrue(plan("WP1", "WP2", Map.of(forward, route("F", "AA BB"))).canObserve());
    assertFalse(plan("WP1", "WP2", Map.of()).canObserve());
    assertEquals(Set.of(forward), result.routes().keySet());
  }

  /** 固定出库目标即使带有站台选择备注，也须按真实车库方向判别。 */
  @Test
  void fixedDepotWithDynamicNoteKeepsReverseLeg() {
    line("OP:S:Z:1 OP:S:A:1 WP1 WP2 OP:D:D:1", 40, 40, 40, 40);
    var depot = NodeId.of("OP:D:D:1");
    nodes.put(
        depot,
        new SignRailNode(depot, NodeType.DEPOT, new Vector(), Optional.empty(), Optional.empty()));
    var id = UUID.randomUUID();
    var route = route("R", "OP:D:D:1 OP:S:A:1");
    var basic = entry(id, route, Optional.empty());
    var fixed = entry(id, route, Optional.of("CRET OP:D:D:1\nDYNAMIC:OP:S:Z:[1]"));
    var reverse =
        new RouteEntry(
            id,
            route,
            basic.record(),
            java.util.List.of(fixed.stops().getFirst(), basic.stops().getLast()));
    var forward = entry(UUID.randomUUID(), route("F", "WP1 WP2"), Optional.empty());
    var result =
        SectionPlan.inspect(
            new SimpleRailGraph(nodes, edges, Set.of()),
            NodeId.of("WP1"),
            NodeId.of("WP2"),
            java.util.List.of(forward, reverse));
    assertEquals(Set.of("R"), result.reverse());
    assertFalse(result.canObserve());
  }

  @Test
  void dynamicPlatformCanExposeAnOppositeLeg() {
    line("OP:S:A:1 WP1 WP2 OP:S:B:1", 60, 80, 90);
    var id = UUID.randomUUID();
    var route = route("R", "OP:S:B:9 OP:S:A:1");
    var basic = entry(id, route, Optional.empty());
    var dynamic = entry(id, route, Optional.of("DYNAMIC:OP:S:B:[1,2]"));
    var combined =
        new RouteEntry(
            id,
            route,
            basic.record(),
            java.util.List.of(dynamic.stops().getFirst(), basic.stops().getLast()));
    var result =
        SectionPlan.inspect(
            new SimpleRailGraph(nodes, edges, Set.of()),
            NodeId.of("WP1"),
            NodeId.of("WP2"),
            java.util.List.of(combined));
    assertEquals(Set.of("R"), result.reverse());
  }

  @Test
  void previewDoesNotMemoizeOrTreatDynamicPlaceholderAsAnAssignedPlatform() {
    line("W1 WP1 J1", 40, 60);
    var graph = new SimpleRailGraph(nodes, edges, Set.of());
    var a = NodeId.of("W1");
    var b = NodeId.of("J1");
    var dynamic =
        entry(UUID.randomUUID(), route("DYN", "W1 J1"), Optional.of("DYNAMIC:SURC:S:JBS:[1,2]"));
    var plan = SectionPlan.inspect(graph, a, b, java.util.List.of(dynamic));
    assertTrue(plan.routes().isEmpty());
    assertFalse(RailGraphPathFinder.remembers(graph, a, b));
    assertTrue(
        new RailGraphPathFinder()
            .shortestPath(graph, a, b, RailGraphPathFinder.Options.shortestDistance())
            .isPresent());
    assertTrue(RailGraphPathFinder.remembers(graph, a, b));
  }

  @Test
  void blockedDirectLegIsNotReinterpretedAsADetour() {
    line("W1 WP1 J1", 40, 60);
    line("W1 J1", 80);
    var a = NodeId.of("W1");
    var b = NodeId.of("J1");
    var graph = new SimpleRailGraph(nodes, edges, Set.of(EdgeId.undirected(a, b)));
    var direct = entry(UUID.randomUUID(), route("direct", "W1 J1"), Optional.empty());
    assertTrue(SectionPlan.inspect(graph, a, b, java.util.List.of(direct)).routes().isEmpty());
  }

  @Test
  void portalIsNeverAnEndpointOrAnIntermediateSectionNode() {
    line("AA WP1 BB", 30, 40);
    var portal = NodeId.of("WP1");
    nodes.put(
        portal,
        new SignRailNode(
            portal, NodeType.PORTAL, new Vector(), Optional.empty(), Optional.empty()));
    assertThrows(IllegalArgumentException.class, () -> plan("AA", "WP1", Map.of()));
    assertThrows(IllegalArgumentException.class, () -> plan("AA", "BB", Map.of()));
  }

  @Test
  void unsignedBranchAndMissingEndpointAreRejected() {
    line("J1 WP1 W1", 100, 100);
    line("WP1 X1", 60);
    assertThrows(IllegalArgumentException.class, () -> plan("J1", "W1", Map.of()));
    assertThrows(IllegalArgumentException.class, () -> plan("J1", "X2", Map.of()));
    assertThrows(IllegalArgumentException.class, () -> plan("J1", "J1", Map.of()));
  }

  @Test
  void crossingWithoutSharedNodesStillRejectsAndDoesNotUnblockEdges() {
    line("J1 W1", 100);
    line("X1 Y1", 100);
    var a = NodeId.of("J1");
    var b = NodeId.of("W1");
    var edge = EdgeId.undirected(a, b);
    var other = EdgeId.undirected(NodeId.of("X1"), NodeId.of("Y1"));
    var blocked = new SimpleRailGraph(nodes, edges, Set.of(edge));
    assertThrows(
        IllegalArgumentException.class,
        () -> SectionPlan.inspect(blocked, a, b, java.util.List.of()));
    assertTrue(blocked.isBlocked(edge));
    var crossing = new RailEdgeFootprint(1, true, Set.of(new RailFootprintCell(5, 64, 0)));
    var state =
        RailInterlockingState.from(
            UUID.randomUUID(), edges.keySet(), Map.of(edge, crossing, other, crossing));
    var graph = new SimpleRailGraph(nodes, edges, Set.of(), state);
    assertTrue(
        assertThrows(
                IllegalArgumentException.class,
                () -> SectionPlan.inspect(graph, a, b, java.util.List.of()))
            .getMessage()
            .startsWith("interlocking"));
    assertFalse(graph.isBlocked(edge));
  }

  @Test
  void sidingMayJoinEvenWhenTheSwitchLooksStraight() {
    assertTrue(
        TrainCartsAutoBlockTrackProbe.feeds(
            Rail.Shape.NORTH_SOUTH, BlockFace.EAST, Rail.Shape.EAST_WEST, 0));
    assertTrue(
        TrainCartsAutoBlockTrackProbe.feeds(
            Rail.Shape.NORTH_SOUTH, BlockFace.EAST, Rail.Shape.ASCENDING_WEST, -1));
    assertFalse(
        TrainCartsAutoBlockTrackProbe.feeds(
            Rail.Shape.NORTH_SOUTH, BlockFace.EAST, Rail.Shape.NORTH_SOUTH, 0));
    assertFalse(
        TrainCartsAutoBlockTrackProbe.feeds(
            Rail.Shape.NORTH_SOUTH, BlockFace.EAST, Rail.Shape.EAST_WEST, 1));
    assertFalse(
        TrainCartsAutoBlockTrackProbe.feeds(
            Rail.Shape.SOUTH_EAST, BlockFace.EAST, Rail.Shape.EAST_WEST, 0));
  }
}
