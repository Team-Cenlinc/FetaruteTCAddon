package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.testConfigView;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.events.SignActionEvent;
import com.bergerkiller.bukkit.tc.properties.CartProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPathFinder;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointMetadata;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.FakeTrain;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.TagStore;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainConfigResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ClaimRole;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyClaim;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyRequest;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspectPolicy;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.junit.jupiter.api.Test;

/**
 * 全网重建先停期间的到站：只提交到达事实，重建按新进度摆放占用，不留"幽灵车"。
 *
 * <p>照 2026-09-28 实服 3291：SPB:1 发车、开到 PTK:1 的同一刻别的车断车触发全网重建，到站被丢，重建按旧进度把它的占用摆回 SPB:1，
 * 后车合法开进空站台，两车从此永久互卡。夹具：车库侧 Z —50— SPB:1 —50— 区间点 —50— PTK:1 —50— RVS:1，交路 SPB:1 → PTK:1 → RVS:1。
 */
class StartupFreezeArrivalTest {

  private static final UUID ROUTE_UUID = UUID.randomUUID();
  private static final String TRAIN = "SURC-MT-LP-3291";
  private static final NodeId Z = NodeId.of("SURC:SPB:JBS:1:001");
  private static final NodeId SPB = NodeId.of("SURC:S:SPB:1");
  private static final NodeId MID = NodeId.of("SURC:PTK:SPB:1:001");
  private static final NodeId AUTO = NodeId.of("AUTO:world:0:64:20");
  private static final NodeId PTK = NodeId.of("SURC:S:PTK:1");
  private static final NodeId EXIT = NodeId.of("SURC:PTK:RVS:1:001");
  private static final RailFootprintCell ON_EXIT = new RailFootprintCell(0, 64, 40);
  private static final RailFootprintCell SHARED_EXIT = new RailFootprintCell(0, 64, 45);
  private static final RailFootprintCell PAST_EXIT = new RailFootprintCell(0, 64, 50);
  private static final NodeId RVS = NodeId.of("SURC:S:RVS:1");
  private static final RailFootprintCell AT_SPB = new RailFootprintCell(0, 64, 10);
  private static final RailFootprintCell AT_PTK = new RailFootprintCell(0, 64, 30);

  /** 上一站的迟到事件不能把同一趟车拉回身后，更不能覆盖实际到站锚点。 */
  @Test
  void delayedStationCannotRewindProgress() {
    assertDelayedEventIgnored(false);
  }

  @Test
  void delayedProgressTriggerCannotRewindProgress() {
    assertDelayedEventIgnored(true);
  }

  private static void assertDelayedEventIgnored(boolean trigger) {
    var scenario = new Scenario(false, UUID.randomUUID(), true);
    var train = scenario.hydratedAtSpb();
    train.liveRailFootprintCells = Optional.of(Set.of(AT_PTK));
    scenario.service.handleStationArrival(train, station(PTK, "PTK"));
    assertEquals(1, scenario.registry.get(TRAIN).orElseThrow().currentIndex());
    var saved = List.copyOf(scenario.tags.tags);
    if (trigger) {
      scenario.service.handleProgressTrigger(
          train, mock(SignActionEvent.class), station(SPB, "SPB"));
    } else {
      scenario.service.handleStationArrival(train, station(SPB, "SPB"));
    }
    assertEquals(1, scenario.registry.get(TRAIN).orElseThrow().currentIndex());
    assertEquals(Optional.of(PTK), scenario.registry.arrivalNodeAt(TRAIN, 1));
    assertEquals(Set.copyOf(saved), Set.copyOf(scenario.tags.tags));
  }

  @Test
  void anArrivalDuringTheFreezeIsCommittedAndTheRebuildFollowsIt() {
    Scenario scenario = new Scenario();
    FakeTrain train = scenario.hydratedAtSpb();

    scenario.service.beginStartupOccupancyReconstruction("unexpected-split");
    train.liveRailFootprintCells = Optional.of(Set.of(AT_PTK));
    scenario.service.handleStationArrival(train, station(PTK, "PTK"));
    scenario.rebuild(train);

    RouteProgressRegistry.RouteProgressEntry progress = scenario.registry.get(TRAIN).orElseThrow();
    assertEquals(1, progress.currentIndex(), "到站事实已提交");
    assertEquals(Optional.of(PTK), progress.lastPassedGraphNode());
    assertEquals(
        Optional.of(ClaimRole.PROTECTIVE_RETAIN),
        scenario.roleOf(OccupancyResource.forNode(SPB)),
        "SPB:1 最多是列尾防护，不能是车所在的位置");
    assertTrue(
        scenario
            .roleOf(OccupancyResource.forNode(PTK))
            .filter(role -> role != ClaimRole.PROTECTIVE_RETAIN)
            .isPresent(),
        "车在 PTK:1");
    assertTrue(
        scenario.messages.stream()
            .anyMatch(
                message ->
                    message.startsWith("SMART_STARTUP_FREEZE_ARRIVAL_COMMITTED train=" + TRAIN)
                        && message.contains("index=1")),
        scenario.messages::toString);
  }

  /** 推进点经过交路外的区间点：只更新最近经过节点，交路索引不动。 */
  @Test
  void aPassedIntervalPointDuringTheFreezeUpdatesTheLastPassedNode() {
    Scenario scenario = new Scenario();
    FakeTrain train = scenario.hydratedAtSpb();

    scenario.service.beginStartupOccupancyReconstruction("unexpected-split");
    scenario.service.handleProgressTrigger(
        train,
        mock(SignActionEvent.class),
        new SignNodeDefinition(
            MID,
            NodeType.WAYPOINT,
            Optional.empty(),
            Optional.of(WaypointMetadata.interval("SURC", "SPB", "PTK", 1, "001"))));

    RouteProgressRegistry.RouteProgressEntry progress = scenario.registry.get(TRAIN).orElseThrow();
    assertEquals(0, progress.currentIndex());
    assertEquals(Optional.of(MID), progress.lastPassedGraphNode());
  }

  /** 自动点在交路之外：先停期间补记经过事实，重建仍保护现场车体，不能把它当成下一站到达。 */
  @Test
  void anAutoBlockDuringFreezeKeepsRouteIndexAndHydratesTheOccupiedSubEdge() {
    Scenario scenario = new Scenario(true);
    FakeTrain train = scenario.hydratedAtSpb();
    scenario.service.beginStartupOccupancyReconstruction("unexpected-split");
    train.liveRailFootprintCells = Optional.of(Set.of(AT_PTK));
    scenario.service.handleProgressTrigger(
        train,
        mock(SignActionEvent.class),
        new SignNodeDefinition(AUTO, NodeType.AUTO_BLOCK, Optional.empty(), Optional.empty()));

    scenario.rebuild(train);

    RouteProgressRegistry.RouteProgressEntry progress = scenario.registry.get(TRAIN).orElseThrow();
    assertEquals(0, progress.currentIndex());
    assertEquals(Optional.of(AUTO), progress.lastPassedGraphNode());
    assertTrue(
        scenario
            .roleOf(OccupancyResource.forEdge(EdgeId.undirected(AUTO, PTK)))
            .filter(role -> role != ClaimRole.PROTECTIVE_RETAIN)
            .isPresent(),
        scenario.messages::toString);
  }

  /** 几何暂封不能把经过记录提前判成无路径，核验结束后用新现场重建。 */
  @Test
  void pendingGeometryDefersHydrationUntilRetry() {
    Scenario before = new Scenario();
    FakeTrain train = before.passedMidpoint();
    Scenario after = new Scenario(false, before.worldId);
    when(after.railGraphService.hasPendingTrackGeometry(before.worldId)).thenReturn(true, false);
    assertFalse(after.service.prepareStartupOccupancySnapshot(List.of(train)));
    assertTrue(after.service.captureReadyStartupRecoveryEpoch().isEmpty());
    assertTrue(after.registry.get(TRAIN).isEmpty());
    assertTrue(after.manager.snapshotClaims().isEmpty());
    after.rebuild(train);
    assertEquals(Optional.of(MID), after.registry.lastPassedGraphNode(TRAIN));
  }

  /** 牌下共享格不能代替独立出边采样。车尾跨界时仍保护入边。 */
  @Test
  void restoredBoundaryNeedsAnIndependentOutboundSample() {
    for (boolean beyond : List.of(true, false)) {
      var before = new Scenario();
      var lead = before.passedMidpoint();
      var after = new Scenario(false, before.worldId);
      lead.liveRailFootprintCells =
          Optional.of(beyond ? Set.of(SHARED_EXIT, AT_PTK) : Set.of(SHARED_EXIT));
      after.rebuild(lead);
      assertEquals(Optional.of(beyond ? MID : SPB), after.registry.lastPassedGraphNode(TRAIN));
      assertTrue(after.roleOf(OccupancyResource.forEdge(EdgeId.undirected(SPB, MID))).isPresent());
    }
  }

  /** 对照 HHU 的 004 漏记、003 已经过。恢复仅在完整实占提交后生效，二次重启不再推进。 */
  @Test
  void missedPassRequiresBothSidesAndNoActions() {
    var before = new Scenario();
    var train = before.passedMidpoint();
    var props = train.properties();
    TrainTagHelper.writeTag(props, "FTA_ROUTE_ID", ROUTE_UUID.toString());
    var route =
        new RouteDefinition(RouteId.of("MT-1N_Short"), List.of(SPB, MID, RVS), Optional.empty());
    var progress = new RouteProgressRegistry().initFromTags(TRAIN, props, route);
    when(props.getDestination()).thenReturn(MID.value());
    PassageCheckpoint.record(
        train,
        Optional.of(progress),
        new SignNodeDefinition(EXIT, NodeType.WAYPOINT, Optional.empty(), Optional.empty()));
    for (String mode : List.of("stop", "action", "partial", "ambiguous", "pass")) {
      var after = new Scenario(false, before.worldId);
      var defs = after.routeDefinitions;
      when(defs.findById(ROUTE_UUID)).thenReturn(Optional.of(route));
      when(defs.findStop(route.id(), 1))
          .thenReturn(
              Optional.of(
                  new RouteStop(
                      ROUTE_UUID,
                      1,
                      Optional.empty(),
                      Optional.of(MID.value()),
                      Optional.empty(),
                      mode.equals("stop") ? RouteStopPassType.STOP : RouteStopPassType.PASS,
                      mode.equals("action") ? Optional.of("CHANGE:op:l2") : Optional.empty())));
      when(defs.findStop(route.id(), 2))
          .thenReturn(
              Optional.of(
                  new RouteStop(
                      ROUTE_UUID,
                      2,
                      Optional.empty(),
                      Optional.of(RVS.value()),
                      Optional.empty(),
                      RouteStopPassType.STOP,
                      Optional.empty())));
      var graph = after.missedPassGraph();
      when(after.railGraphService.getSnapshot(before.worldId))
          .thenReturn(Optional.of(new RailGraphService.RailGraphSnapshot(graph, Instant.now())));
      train.liveRailFootprintCells =
          Optional.of(
              switch (mode) {
                case "partial" -> Set.of(PAST_EXIT, SHARED_EXIT);
                case "ambiguous" -> Set.of(ON_EXIT, SHARED_EXIT);
                default -> Set.of(ON_EXIT, SHARED_EXIT, PAST_EXIT);
              });
      after.rebuild(train);
      assertEquals(
          mode.equals("pass") ? 1 : 0,
          after.registry.get(TRAIN).orElseThrow().currentIndex(),
          mode + after.messages);
      if (mode.equals("pass")) {
        assertEquals(Optional.of(EXIT), after.registry.lastPassedGraphNode(TRAIN));
        assertEquals(Optional.of(RVS), after.registry.get(TRAIN).orElseThrow().nextTarget());
        assertTrue(
            TrainTagHelper.readTagValue(props, PassageCheckpoint.TAG)
                .orElseThrow()
                .endsWith("|" + RVS.value() + "|" + EXIT.value()));
        var again = new Scenario(false, before.worldId);
        when(again.routeDefinitions.findById(ROUTE_UUID)).thenReturn(Optional.of(route));
        when(again.railGraphService.getSnapshot(before.worldId))
            .thenReturn(Optional.of(new RailGraphService.RailGraphSnapshot(graph, Instant.now())));
        again.rebuild(train);
        assertEquals(1, again.registry.get(TRAIN).orElseThrow().currentIndex());
        assertEquals(Optional.of(EXIT), again.registry.lastPassedGraphNode(TRAIN));
      }
    }
  }

  /** MLU 出站后经过岔区，存档在 002，实车压住下一目标 001。不能把仅有目标外侧的车当作还在来向。 */
  @Test
  void finalApproachRequiresIndependentInboundEvidence() {
    var graph = new Scenario().missedPassGraph();
    var path =
        new RailGraphPathFinder()
            .shortestPath(graph, SPB, EXIT, RailGraphPathFinder.Options.shortestDistance())
            .orElseThrow();
    for (var cells :
        List.of(
            Set.of(ON_EXIT),
            Set.of(ON_EXIT, SHARED_EXIT, PAST_EXIT),
            Set.of(SHARED_EXIT),
            Set.of(SHARED_EXIT, PAST_EXIT),
            Set.of(PAST_EXIT),
            Set.of(AT_SPB, ON_EXIT))) {
      assertEquals(
          cells.contains(ON_EXIT) && !cells.contains(AT_SPB),
          PassageCheckpoint.onFinalApproach(
              graph, path, cells, LiveBodyReleaseFloor.coverage(graph, cells)),
          cells.toString());
    }
  }

  /** 老车仍压着岔前区间点时只定位到该点，岔心、来向车头或缺失的边界格均不能代替出边车头。 */
  @Test
  void approachCannotCrossJunctionOrRelyOnSharedCellAlone() {
    var junction = NodeId.of("SWITCHER:Towny:509:74:1014");
    var nodes =
        Map.of(
            SPB,
            stationNode(SPB, "SPB"),
            MID,
            interval(MID, "SPB", "PTK", "001"),
            junction,
            (RailNode)
                new SignRailNode(
                    junction, NodeType.SWITCHER, new Vector(), Optional.empty(), Optional.empty()),
            PTK,
            stationNode(PTK, "PTK"),
            RVS,
            stationNode(RVS, "RVS"));
    Map<EdgeId, RailEdge> edges = new LinkedHashMap<>();
    Map<EdgeId, RailEdgeFootprint> footprints = new LinkedHashMap<>();
    edge(edges, footprints, SPB, MID, AT_SPB, AT_PTK);
    edge(edges, footprints, MID, junction, AT_PTK, ON_EXIT, SHARED_EXIT);
    edge(edges, footprints, junction, PTK, SHARED_EXIT, PAST_EXIT);
    edge(edges, footprints, junction, RVS, SHARED_EXIT);
    var graph =
        new SimpleRailGraph(
            nodes,
            edges,
            Set.of(),
            RailInterlockingState.from(UUID.randomUUID(), edges.keySet(), footprints));
    var finder = new RailGraphPathFinder();
    var path =
        finder
            .shortestPath(graph, SPB, PTK, RailGraphPathFinder.Options.shortestDistance())
            .orElseThrow();
    var cells = Set.of(AT_SPB, AT_PTK, ON_EXIT, SHARED_EXIT);
    var body = LiveBodyReleaseFloor.coverage(graph, cells);
    assertEquals(
        Optional.of(MID), PassageCheckpoint.approachNode(graph, path, cells, body, ON_EXIT));
    for (var wrong : List.of(AT_SPB, AT_PTK, SHARED_EXIT, PAST_EXIT)) {
      assertTrue(PassageCheckpoint.approachNode(graph, path, cells, body, wrong).isEmpty());
    }
    for (var missing : cells) {
      var partial = new java.util.HashSet<>(cells);
      partial.remove(missing);
      assertTrue(
          PassageCheckpoint.approachNode(
                  graph, path, partial, LiveBodyReleaseFloor.coverage(graph, partial), ON_EXIT)
              .isEmpty());
    }
  }

  /** 两列车冷启动，前车全身已过中间点，后车占着出发站来向。前车不能在后车身上重建旧尾防。 */
  @Test
  void coldStartupDoesNotReclaimClearedRearUnderFollowingTrain() {
    Scenario before = new Scenario();
    FakeTrain lead = before.passedMidpoint();
    Scenario scenario = new Scenario(false, before.worldId);
    FakeTrain following =
        new FakeTrain(
            scenario.worldId,
            new TagStore(
                    "following",
                    "FTA_OPERATOR_CODE=op",
                    "FTA_LINE_CODE=l1",
                    "FTA_ROUTE_CODE=r1",
                    "FTA_ROUTE_INDEX=0")
                .properties(),
            false);
    following.liveRailFootprintCells = Optional.of(Set.of(AT_SPB));
    var trains = List.<RuntimeTrainHandle>of(lead, following);
    int launches = lead.launchCalls;
    assertTrue(
        scenario.service.prepareStartupOccupancySnapshot(trains), scenario.messages::toString);
    assertEquals(launches, lead.launchCalls);
    assertEquals(0, following.launchCalls);
    assertTrue(
        scenario.service.completeStartupOccupancyReconstruction(trains),
        scenario.messages::toString);
    scenario.service.handleSignalTick(lead, false);
    scenario.service.handleSignalTick(following, false);
    scenario.service.handleSignalTick(lead, false);
    var rear = OccupancyResource.forEdge(EdgeId.undirected(Z, SPB));
    assertTrue(scenario.roleOf(rear).isEmpty(), () -> scenario.manager.snapshotClaims().toString());
    assertTrue(scenario.roleOf(OccupancyResource.forEdge(EdgeId.undirected(MID, PTK))).isPresent());
    assertTrue(
        scenario.roleOf(OccupancyResource.forNode(SPB)).isEmpty(),
        () -> scenario.manager.snapshotClaims().toString());
    assertEquals(0, scenario.registry.get(TRAIN).orElseThrow().currentIndex());
    assertEquals(Optional.of(MID), scenario.registry.lastPassedGraphNode(TRAIN));
  }

  /** 自动点也需要真实经过，重建不推进交路。 */
  @Test
  void coldStartupRestoresObservedAutoBlock() {
    Scenario before = new Scenario(true);
    FakeTrain lead = before.passedMidpoint();
    Scenario after = new Scenario(true, before.worldId);
    after.rebuild(lead);
    assertEquals(Optional.of(AUTO), after.registry.lastPassedGraphNode(TRAIN));
    assertEquals(0, after.registry.get(TRAIN).orElseThrow().currentIndex());
  }

  /** 全局重建未提交时不发布经过记录；重试必须再次核对当时的车体。 */
  @Test
  void failedStartupDoesNotPublishOrCachePassage() {
    Scenario before = new Scenario();
    FakeTrain lead = before.passedMidpoint();
    Scenario after = new Scenario(false, before.worldId);
    FakeTrain missing =
        new FakeTrain(
            after.worldId,
            new TagStore(
                    "missing",
                    "FTA_OPERATOR_CODE=op",
                    "FTA_LINE_CODE=l1",
                    "FTA_ROUTE_CODE=r1",
                    "FTA_ROUTE_INDEX=0")
                .properties(),
            false);
    missing.liveRailFootprintCells = Optional.empty();
    var trains = List.<RuntimeTrainHandle>of(lead, missing);
    assertFalse(after.service.prepareStartupOccupancySnapshot(trains));
    assertTrue(after.service.captureReadyStartupRecoveryEpoch().isEmpty());
    assertEquals(Optional.of(SPB), after.registry.lastPassedGraphNode(TRAIN));
    lead.liveRailFootprintCells = Optional.of(Set.of(AT_SPB));
    after.rebuild(lead);
    assertEquals(Optional.of(SPB), after.registry.lastPassedGraphNode(TRAIN));
    assertTrue(after.roleOf(OccupancyResource.forNode(SPB)).isPresent());
  }

  /** 同一条交路上，车次、世界、进度代次和逐车厢记录必须同时吻合。 */
  @Test
  void coldStartupRejectsMismatchedPassageScope() {
    Scenario before = new Scenario();
    FakeTrain lead = before.passedMidpoint();
    Scenario elsewhere = new Scenario();
    FakeTrain transferred = new FakeTrain(elsewhere.worldId, lead.properties(), false);
    transferred.liveRailFootprintCells = Optional.of(Set.of(AT_PTK));
    elsewhere.rebuild(transferred);
    assertEquals(Optional.of(SPB), elsewhere.registry.lastPassedGraphNode(TRAIN));
    for (var key : List.of("FTA_TRAIN_UID", "FTA_ROUTE_ID", "FTA_ROUTE_UPDATED_AT")) {
      var original = TrainTagHelper.readTagValue(lead.properties(), key).orElseThrow();
      TrainTagHelper.writeTag(
          lead.properties(),
          key,
          key.equals("FTA_ROUTE_UPDATED_AT") ? "1001" : UUID.randomUUID().toString());
      Scenario after = new Scenario(false, before.worldId);
      after.rebuild(lead);
      assertEquals(Optional.of(SPB), after.registry.lastPassedGraphNode(TRAIN), key);
      TrainTagHelper.writeTag(lead.properties(), key, original);
    }
    var detached = mock(CartProperties.class);
    var partial = new java.util.HashSet<>(before.tags.tags);
    partial.removeIf(tag -> tag.startsWith("FTA_TRAIN_UID="));
    when(detached.getTags()).thenReturn(partial);
    when(lead.properties().iterator()).thenAnswer(inv -> List.of(detached).iterator());
    Scenario after = new Scenario(false, before.worldId);
    after.rebuild(lead);
    assertEquals(Optional.of(SPB), after.registry.lastPassedGraphNode(TRAIN));
  }

  /** 仿 SCC → WSD → JBS 的旧索引错位。即使存档有效，也不能用下一站之外的足迹补办停车。 */
  @Test
  void footprintPastNextStationCannotJustifyPassage() {
    Scenario before = new Scenario();
    FakeTrain lead = before.passedMidpoint();
    lead.liveRailFootprintCells = Optional.of(Set.of(new RailFootprintCell(0, 64, 40)));
    int launches = lead.launchCalls;
    Scenario after = new Scenario(false, before.worldId);
    assertTrue(
        after.service.prepareStartupOccupancySnapshot(List.of(lead)), after.messages::toString);
    assertTrue(after.service.captureReadyStartupRecoveryEpoch().isEmpty());
    assertEquals(launches, lead.launchCalls);
    assertEquals(Optional.of(SPB), after.registry.lastPassedGraphNode(TRAIN));
    assertEquals(0, after.registry.get(TRAIN).orElseThrow().currentIndex());
    assertEquals(Optional.of(PTK), after.registry.get(TRAIN).orElseThrow().nextTarget());
    assertTrue(after.roleOf(OccupancyResource.forEdge(EdgeId.undirected(PTK, RVS))).isPresent());
    assertTrue(
        after.messages.stream().anyMatch(s -> s.contains("SMART_STARTUP_PASSAGE_REJECTED")),
        after.messages::toString);
  }

  /** 已离开该站的旧会话，不得再按上一站扣点、申请占用或发车。 */
  @Test
  void previousStopCannotOpenDepartureGateAfterProgressAdvanced() {
    var scenario = new Scenario(false, UUID.randomUUID(), true);
    var train = scenario.hydratedAtSpb();
    train.liveRailFootprintCells = Optional.of(Set.of(AT_PTK));
    scenario.service.handleStationArrival(train, station(PTK, "PTK"));
    var stops = scenario.service.stationStops();
    assertTrue(stops.confirmedArrivalIndex(train.properties(), SPB).isEmpty());
    assertEquals(1, stops.confirmedArrivalIndex(train.properties(), PTK).orElseThrow());
    var claims = Set.copyOf(scenario.manager.snapshotClaims());
    assertFalse(scenario.service.checkDeparture(train, station(SPB, "SPB")));
    assertEquals(claims, Set.copyOf(scenario.manager.snapshotClaims()));
  }

  /** 重建过程中已收到新的现场经过事件，旧实体存档不能盖掉本轮观测。 */
  @Test
  void liveIntermediateObservationVetoesOlderDepartureProof() {
    var before = new Scenario(false, UUID.randomUUID(), true);
    var train = before.splitSave(true);
    var after = new Scenario(false, before.worldId, true);
    var missing =
        new FakeTrain(
            before.worldId,
            new TagStore(
                    "missing",
                    "FTA_OPERATOR_CODE=op",
                    "FTA_LINE_CODE=l1",
                    "FTA_ROUTE_CODE=r1",
                    "FTA_ROUTE_INDEX=0")
                .properties(),
            false);
    missing.liveRailFootprintCells = Optional.empty();
    assertFalse(after.service.prepareStartupOccupancySnapshot(List.of(train, missing)));
    assertTrue(after.registry.updateLastPassedGraphNode(TRAIN, MID, Instant.now()));
    after.rebuild(train);
    assertTrue(after.service.isStartupStationHeld(TRAIN));
    assertEquals(Optional.of(MID), after.registry.lastPassedGraphNode(TRAIN));
    assertEquals(0, after.registry.get(TRAIN).orElseThrow().currentIndex());
  }

  /** 模拟实体已经保存到出站区间、TrainProperties 仍停在上一次写盘时的交路进度。 */
  @Test
  void newerDepartedConsistRecoversExactlyOneStopAfterAtomicCommit() {
    var before = new Scenario(false, UUID.randomUUID(), true);
    var train = before.splitSave(true);
    var after = new Scenario(false, before.worldId, true);
    var missing =
        new FakeTrain(
            before.worldId,
            new TagStore(
                    "other",
                    "FTA_OPERATOR_CODE=op",
                    "FTA_LINE_CODE=l1",
                    "FTA_ROUTE_CODE=r1",
                    "FTA_ROUTE_INDEX=0")
                .properties(),
            false);
    missing.liveRailFootprintCells = Optional.empty();
    assertFalse(after.service.prepareStartupOccupancySnapshot(List.of(train, missing)));
    assertEquals(
        Optional.of(0),
        TrainTagHelper.readIntTag(train.properties(), RouteProgressRegistry.TAG_ROUTE_INDEX));
    assertEquals(0, after.registry.get(TRAIN).orElseThrow().currentIndex());
    after.rebuild(train);
    assertEquals(1, after.registry.get(TRAIN).orElseThrow().currentIndex());
    assertEquals(Optional.of(PTK), after.registry.arrivalNodeAt(TRAIN, 1));
    assertEquals(Optional.of(RVS), after.registry.get(TRAIN).orElseThrow().nextTarget());
    assertEquals(
        Optional.of(1),
        TrainTagHelper.readIntTag(train.properties(), RouteProgressRegistry.TAG_ROUTE_INDEX));
    assertFalse(after.service.isStartupStationHeld(TRAIN));
    assertTrue(
        after
            .roleOf(OccupancyResource.forNode(SPB))
            .filter(role -> role != ClaimRole.PROTECTIVE_RETAIN)
            .isEmpty(),
        "不能把旧索引对应的站台当作车身位置");
    assertTrue(
        after.messages.stream()
            .anyMatch(line -> line.startsWith("SMART_STARTUP_STATION_RESTORED")));
    assertTrue(after.messages.stream().noneMatch(line -> line.startsWith("SMART_ROUTE_ARRIVAL ")));
  }

  @Test
  void arrivalWithoutDepartureOrDifferentDutyCannotSkipStop() {
    for (String key :
        List.of(
            "no-departure",
            "other-server",
            "FTA_RUN_ID",
            "FTA_TRAIN_UID",
            "FTA_ROUTE_UPDATED_AT",
            "FTA_TIMETABLE_DUTY")) {
      var before = new Scenario(false, UUID.randomUUID(), true);
      var train = before.splitSave(!key.equals("no-departure"));
      if (key.equals("other-server")) {
        train.departureProof = train.departureProof.map(value -> "other-" + value);
      } else if (!key.equals("no-departure")) {
        TrainTagHelper.writeTag(
            train.properties(),
            key,
            key.equals("FTA_ROUTE_UPDATED_AT") ? "1001" : UUID.randomUUID().toString());
      }
      var after = new Scenario(false, before.worldId, true);
      after.rebuild(train);
      assertTrue(after.service.isStartupStationHeld(TRAIN), key);
      assertEquals(0, after.registry.get(TRAIN).orElseThrow().currentIndex());
      assertEquals(0, train.launchCalls);
    }
  }

  /** 模拟旧存档里 SCC 索引落后、实车已经跨过 WSD 出站后的第一个区间点。 */
  @Test
  void staleStationCannotLaunchAcrossTheMissedStopAfterReady() {
    var scenario = new Scenario(false, UUID.randomUUID(), true);
    var train = new FakeTrain(scenario.worldId, scenario.tags.properties(), false);
    train.liveRailFootprintCells = Optional.of(Set.of(ON_EXIT, PAST_EXIT));
    scenario.rebuild(train);
    scenario.service.handleSignalTick(train, true);
    assertEquals(0, train.launchCalls, "不能把已经在下一站出站侧的车向旧目标发车");
    assertTrue(scenario.service.isStartupStationHeld(TRAIN));
    assertFalse(scenario.service.checkDeparture(train, station(PTK, "PTK")));
    scenario.service.handleStationArrival(train, station(PTK, "PTK"));
    train.liveRailFootprintCells = Optional.of(Set.of(ON_EXIT));
    scenario.rebuild(train);
    assertEquals(0, train.launchCalls);
    assertTrue(scenario.service.captureReadyStartupRecoveryEpoch().isPresent());
    assertTrue(scenario.service.isMovementInhibited(TRAIN));
    assertEquals(0, scenario.registry.get(TRAIN).orElseThrow().currentIndex());
    assertEquals(Optional.of(SPB), scenario.registry.lastPassedGraphNode(TRAIN));
    assertEquals(
        Optional.of(ClaimRole.HOLD_ONLY),
        scenario.roleOf(OccupancyResource.forEdge(EdgeId.undirected(EXIT, RVS))));
    assertTrue(
        scenario.messages.stream().anyMatch(s -> s.contains("startup-station-index-mismatch")),
        scenario.messages::toString);
  }

  /** 正常进站时车头已探出站台，车尾仍在来向，不能只看车头就误扣。 */
  @Test
  void longConsistStraddlingStationIsNotHeld() {
    var scenario = new Scenario(false, UUID.randomUUID(), true);
    var train = new FakeTrain(scenario.worldId, scenario.tags.properties(), false);
    train.liveRailFootprintCells = Optional.of(Set.of(AT_PTK, ON_EXIT, PAST_EXIT));
    scenario.rebuild(train);
    assertFalse(scenario.service.isStartupStationHeld(TRAIN));
    assertTrue(scenario.roleOf(OccupancyResource.forEdge(EdgeId.undirected(MID, PTK))).isPresent());
  }

  /** 与 CSB、ZKW 现场同序：对位中全网重建，READY 后才收到本站原车的停妥回调。 */
  @Test
  void liveAlignmentCompletesOnlyAfterItsOwnSettledArrival() {
    var scenario = new Scenario(false, UUID.randomUUID(), true);
    var train = scenario.aligningAtPtk();
    scenario.rebuild(train);
    scenario.rebuild(train);
    int launched = train.launchCalls;
    assertTrue(scenario.service.isStartupStationHeld(TRAIN));
    scenario.service.acquireDepartureGate(TRAIN, "live", "autostation_dwell");
    var platform = station(PTK, "PTK");
    scenario.service.handleStationArrival(train, platform);
    scenario.service.handleStationArrival(train, platform, Optional.of("old"));
    scenario.service.handleStationArrival(train, station(RVS, "RVS"), Optional.of("live"));
    assertTrue(scenario.service.isStartupStationHeld(TRAIN));
    assertEquals(0, scenario.registry.get(TRAIN).orElseThrow().currentIndex());
    scenario.service.handleStationArrival(train, platform, Optional.of("live"));
    assertFalse(scenario.service.isStartupStationHeld(TRAIN), scenario.messages::toString);
    assertEquals(Optional.of(PTK), scenario.registry.arrivalNodeAt(TRAIN, 1));
    assertTrue(scenario.service.hasDepartureGate(TRAIN));
    assertEquals(launched, train.launchCalls);
    assertTrue(scenario.roleOf(OccupancyResource.forEdge(EdgeId.undirected(MID, PTK))).isPresent());
  }

  /** 即使持有同名车的会话号，另一组实体到站也必须触发原有重复身份保护。 */
  @Test
  void duplicateGroupDuringAlignmentStillClosesAuthorizationGate() {
    var scenario = new Scenario(false, UUID.randomUUID(), true);
    var train = scenario.aligningAtPtk();
    scenario.rebuild(train);
    scenario.service.acquireDepartureGate(TRAIN, "live", "autostation_dwell");
    var duplicate = new FakeTrain(scenario.worldId, train.properties(), false);
    scenario.service.handleStationArrival(duplicate, station(PTK, "PTK"), Optional.of("live"));
    assertTrue(scenario.service.captureReadyStartupRecoveryEpoch().isEmpty());
    assertTrue(scenario.service.isStartupStationHeld(TRAIN));
    assertEquals(0, scenario.registry.get(TRAIN).orElseThrow().currentIndex());
  }

  /** 快照刚提交、信号监督还没就绪：只记到站事实，不能提前授权。 */
  @Test
  void settledWhileHydratingCommitsArrivalWithoutOpeningTheGate() {
    var scenario = new Scenario(false, UUID.randomUUID(), true);
    var train = scenario.aligningAtPtk();
    assertTrue(scenario.service.prepareStartupOccupancySnapshot(List.of(train)));
    assertTrue(scenario.service.isStartupStationHeld(TRAIN));
    int launched = train.launchCalls;
    scenario.service.acquireDepartureGate(TRAIN, "live", "autostation_dwell");
    scenario.service.handleStationArrival(train, station(PTK, "PTK"), Optional.of("live"));
    assertTrue(scenario.service.captureReadyStartupRecoveryEpoch().isEmpty());
    assertFalse(scenario.service.isStartupStationHeld(TRAIN));
    assertEquals(Optional.of(PTK), scenario.registry.arrivalNodeAt(TRAIN, 1));
    assertTrue(scenario.service.completeStartupOccupancyReconstruction(List.of(train)));
    assertEquals(launched, train.launchCalls);
    assertTrue(scenario.service.hasDepartureGate(TRAIN));
  }

  /** 实体和站台相同也不能拿旧回调推进已换班的车。 */
  @Test
  void changedRunCannotResumeAlignment() {
    var scenario = new Scenario(false, UUID.randomUUID(), true);
    var train = scenario.aligningAtPtk();
    scenario.rebuild(train);
    TrainTagHelper.writeTag(train.properties(), "FTA_RUN_ID", "new");
    scenario.service.acquireDepartureGate(TRAIN, "live", "autostation_dwell");
    scenario.service.handleStationArrival(train, station(PTK, "PTK"), Optional.of("live"));
    assertTrue(scenario.service.isStartupStationHeld(TRAIN));
    assertEquals(0, scenario.registry.get(TRAIN).orElseThrow().currentIndex());
  }

  /** HAS 二道进站时关服。TC 已见到站牌但未停稳，恢复不得再向旧目标发车。 */
  @Test
  void unfinishedAlignmentRetainsPhysicalClaimsWithoutPretendingArrival() {
    var scenario = new Scenario(false, UUID.randomUUID(), true);
    var props = scenario.tags.properties();
    TrainTagHelper.writeTag(props, RouteProgressRegistry.TAG_ROUTE_ID, ROUTE_UUID.toString());
    RouteProgressRegistry.markStationAlignment(props, ROUTE_UUID, 1);
    var train = new FakeTrain(scenario.worldId, props, false);
    train.liveRailFootprintCells = Optional.of(Set.of(AT_PTK, ON_EXIT));
    scenario.rebuild(train);
    scenario.rebuild(train);
    scenario.service.acquireDepartureGate(TRAIN, "live", "autostation_dwell");
    scenario.service.handleStationArrival(train, station(PTK, "PTK"), Optional.of("live"));
    scenario.service.handleSignalTick(train, true);
    assertTrue(scenario.service.isStartupStationHeld(TRAIN));
    assertEquals(0, train.launchCalls);
    assertEquals(0, scenario.registry.get(TRAIN).orElseThrow().currentIndex());
    assertTrue(scenario.registry.arrivalNodeAt(TRAIN, 1).isEmpty());
    assertTrue(scenario.roleOf(OccupancyResource.forEdge(EdgeId.undirected(MID, PTK))).isPresent());
  }

  /** 换车次、正常到站或进度已提交时，不把旧对位标记带进下一次接管。 */
  @Test
  void staleAlignmentCannotHoldAnotherRunOrCommittedProgress() {
    var scenario = new Scenario(false, UUID.randomUUID(), true);
    var props = scenario.tags.properties();
    TrainTagHelper.writeTag(props, RouteProgressRegistry.TAG_ROUTE_ID, ROUTE_UUID.toString());
    TrainTagHelper.writeTag(props, "FTA_RUN_ID", "old");
    RouteProgressRegistry.markStationAlignment(props, ROUTE_UUID, 1);
    TrainTagHelper.writeTag(props, "FTA_RUN_ID", "new");
    var train = new FakeTrain(scenario.worldId, props, false);
    train.liveRailFootprintCells = Optional.of(Set.of(AT_PTK));
    scenario.rebuild(train);
    assertFalse(scenario.service.isStartupStationHeld(TRAIN));
    var entry = scenario.registry.get(TRAIN).orElseThrow();
    RouteProgressRegistry.markStationAlignment(props, ROUTE_UUID, 1);
    assertTrue(RouteProgressRegistry.alignmentMarker(props, entry).isPresent());
    scenario.service.handleStationArrival(train, station(PTK, "PTK"));
    assertFalse(RouteProgressRegistry.alignmentMarker(props, entry).isPresent());
  }

  /** 只有站台相邻边时，站牌与车头、车体中心的偏移无法区分，不能擅自扣车。 */
  @Test
  void platformEdgeAloneDoesNotProveAStationMismatch() {
    var scenario = new Scenario(false, UUID.randomUUID(), true);
    var train = new FakeTrain(scenario.worldId, scenario.tags.properties(), false);
    train.liveRailFootprintCells = Optional.of(Set.of(ON_EXIT));
    scenario.rebuild(train);
    assertFalse(scenario.service.isStartupStationHeld(TRAIN));
  }

  /** WSD 出站 010 的同一个格会落在相邻两条边上，必须另有出站远端的独立命中。 */
  @Test
  void sharedExitCellNeedsIndependentEvidenceBeyondPlatform() {
    var scenario = new Scenario(false, UUID.randomUUID(), true);
    var train = new FakeTrain(scenario.worldId, scenario.tags.properties(), false);
    train.liveRailFootprintCells = Optional.of(Set.of(ON_EXIT, SHARED_EXIT));
    scenario.rebuild(train);
    assertFalse(scenario.service.isStartupStationHeld(TRAIN));
    int launches = train.launchCalls;
    train.liveRailFootprintCells = Optional.of(Set.of(ON_EXIT, SHARED_EXIT, PAST_EXIT));
    scenario.rebuild(train);
    assertTrue(scenario.service.isStartupStationHeld(TRAIN));
    assertEquals(launches, train.launchCalls);
  }

  /** 迟加载首拍也要拦截。核实后走运维改交路的清理和重新水合流程，同名编组不继承旧扣停。 */
  @Test
  void lateLoadIsHeldUntilRouteIsCorrected() {
    var scenario = new Scenario(false, UUID.randomUUID(), true);
    assertTrue(scenario.service.rebuildOccupancySnapshot(List.of()));
    var train = new FakeTrain(scenario.worldId, scenario.tags.properties(), false);
    train.liveRailFootprintCells = Optional.of(Set.of(PAST_EXIT));
    scenario.service.handleSignalTick(train, true);
    assertTrue(scenario.service.isStartupStationHeld(TRAIN));
    assertEquals(0, train.launchCalls);
    scenario.service.handleTrainRemoved(TRAIN);
    TrainTagHelper.writeTag(train.properties(), RouteProgressRegistry.TAG_ROUTE_INDEX, "1");
    scenario.service.handleSignalTick(train, true);
    assertFalse(scenario.service.isStartupStationHeld(TRAIN));
    assertEquals(1, scenario.registry.get(TRAIN).orElseThrow().currentIndex());
    assertEquals(Optional.of(RVS), scenario.registry.get(TRAIN).orElseThrow().nextTarget());
  }

  /** 只定位到一部分车厢时，不得据此缩短后方保护。 */
  @Test
  void coldStartupRejectsPartiallyLocatedBody() {
    Scenario before = new Scenario();
    FakeTrain lead = before.passedMidpoint();
    lead.liveRailFootprintCells = Optional.of(Set.of(AT_PTK, new RailFootprintCell(999, 64, 999)));
    Scenario after = new Scenario(false, before.worldId);
    after.rebuild(lead);
    assertEquals(Optional.of(SPB), after.registry.lastPassedGraphNode(TRAIN));
    assertTrue(after.roleOf(OccupancyResource.forNode(SPB)).isPresent());
  }

  /** 冷启动没有自动点经过事件：按现场足迹恢复车体，不能凭最近锚点伪造经过记录。 */
  @Test
  void coldStartupProtectsAnAutoSubEdgeWithoutInventingAPassedPoint() {
    Scenario scenario = new Scenario(true);
    FakeTrain train = new FakeTrain(scenario.worldId, scenario.tags.properties(), false);
    train.liveRailFootprintCells = Optional.of(Set.of(AT_PTK));

    scenario.rebuild(train);

    var progress = scenario.registry.get(TRAIN).orElseThrow();
    assertEquals(0, progress.currentIndex());
    assertTrue(progress.lastPassedGraphNode().filter(AUTO::equals).isEmpty());
    OccupancyResource occupied = OccupancyResource.forEdge(EdgeId.undirected(AUTO, PTK));
    var decision =
        scenario.manager.canEnter(
            new OccupancyRequest(
                "following-train", Optional.empty(), Instant.now(), List.of(occupied), Map.of()));
    assertFalse(decision.allowed(), () -> "现场子区间不得向后车开放：" + scenario.manager.snapshotClaims());
    assertTrue(
        decision.blockers().stream()
            .anyMatch(
                claim -> claim.trainName().equals(TRAIN) && claim.resource().equals(occupied)),
        decision::toString);
  }

  /** 稀疏 Zone 的空命中不能替代完整车体定位；自动点图上找不到车体区间时保持先停。 */
  @Test
  void coldStartupWithoutLocatableBodyCannotOpenTheAuthorizationGate() {
    Scenario scenario = new Scenario(true);
    FakeTrain train = new FakeTrain(scenario.worldId, scenario.tags.properties(), false);
    train.liveRailFootprintCells = Optional.of(Set.of(new RailFootprintCell(999, 64, 999)));

    assertFalse(scenario.service.prepareStartupOccupancySnapshot(List.of(train)));
    assertTrue(scenario.service.captureReadyStartupRecoveryEpoch().isEmpty());
    assertTrue(train.hardStopCalls > 0);
  }

  @Test
  void startupBodyGuardRetainsUnknownObservationsAndReleasesOnlyAfterClearEvidence() {
    Scenario scenario = new Scenario(true);
    FakeTrain train = new FakeTrain(scenario.worldId, scenario.tags.properties(), false);
    train.liveRailFootprintCells = Optional.of(Set.of(AT_PTK));
    scenario.rebuild(train);
    OccupancyResource occupied = OccupancyResource.forEdge(EdgeId.undirected(AUTO, PTK));

    train.liveRailFootprintCells = Optional.empty();
    scenario.service.handleSignalTick(train, false);
    assertTrue(scenario.roleOf(occupied).isPresent());

    train.liveRailFootprintCells = Optional.of(Set.of(AT_SPB));
    scenario.service.handleSignalTick(train, false);
    assertTrue(
        scenario.roleOf(occupied).isEmpty(), () -> scenario.manager.snapshotClaims().toString());
  }

  /** 同名的另一个物理实体（重复身份、残编）在先停期间到站：不是已确认的主人，不补记。 */
  @Test
  void anArrivalFromAnotherPhysicalInstanceIsNotCommitted() {
    Scenario scenario = new Scenario();
    FakeTrain train = scenario.hydratedAtSpb();

    scenario.service.beginStartupOccupancyReconstruction("unexpected-split");
    FakeTrain impostor = new FakeTrain(scenario.worldId, train.properties, false);
    impostor.liveRailFootprintCells = Optional.of(Set.of(AT_PTK));
    scenario.service.handleStationArrival(impostor, station(PTK, "PTK"));

    assertEquals(0, scenario.registry.get(TRAIN).orElseThrow().currentIndex());
  }

  private static SignNodeDefinition station(NodeId id, String code) {
    return new SignNodeDefinition(
        id,
        NodeType.STATION,
        Optional.empty(),
        Optional.of(WaypointMetadata.station("SURC", code, 1)));
  }

  private static final class Scenario {
    private final UUID worldId;
    private final SimpleOccupancyManager manager =
        new SimpleOccupancyManager(
            (routeId, resource) -> Duration.ZERO, SignalAspectPolicy.defaultPolicy());
    private final TagStore tags =
        new TagStore(
            TRAIN,
            "FTA_OPERATOR_CODE=op",
            "FTA_LINE_CODE=l1",
            "FTA_ROUTE_CODE=r1",
            "FTA_ROUTE_INDEX=0");
    private final RouteProgressRegistry registry = new RouteProgressRegistry();
    private final List<String> messages = new ArrayList<>();
    private final RuntimeDispatchService service;
    private final RouteDefinitionCache routeDefinitions = mock(RouteDefinitionCache.class);
    private final RailGraphService railGraphService = mock(RailGraphService.class);

    private Scenario() {
      this(false);
    }

    private final NodeId midpoint;

    private Scenario(boolean automaticMidpoint) {
      this(automaticMidpoint, UUID.randomUUID());
    }

    private final boolean withExit;

    private Scenario(boolean automaticMidpoint, UUID world) {
      this(automaticMidpoint, world, false);
    }

    private Scenario(boolean automaticMidpoint, UUID world, boolean withExit) {
      this.withExit = withExit;
      worldId = world;
      midpoint = automaticMidpoint ? AUTO : MID;
      RouteDefinition route =
          new RouteDefinition(RouteId.of("MT-1N_Short"), List.of(SPB, PTK, RVS), Optional.empty());
      ConfigManager configManager = mock(ConfigManager.class);
      when(configManager.current()).thenReturn(testConfigView(20, 20.0));
      when(railGraphService.getSnapshot(worldId))
          .thenReturn(Optional.of(new RailGraphService.RailGraphSnapshot(graph(), Instant.now())));
      when(railGraphService.effectiveSpeedLimitBlocksPerSecond(
              any(), any(), any(), anyDouble(), anyDouble()))
          .thenReturn(1000.0);
      when(routeDefinitions.findByCodes("op", "l1", "r1")).thenReturn(Optional.of(route));
      if (withExit) {
        when(routeDefinitions.findStop(route.id(), 1))
            .thenReturn(
                Optional.of(
                    new RouteStop(
                        ROUTE_UUID,
                        1,
                        Optional.empty(),
                        Optional.of(PTK.value()),
                        Optional.of(20),
                        RouteStopPassType.STOP,
                        Optional.empty())));
      }
      service =
          new RuntimeDispatchService(
              manager,
              railGraphService,
              routeDefinitions,
              registry,
              mock(SignNodeRegistry.class),
              mock(LayoverRegistry.class),
              new DwellRegistry(),
              configManager,
              null,
              new TrainConfigResolver(),
              messages::add);
    }

    private FakeTrain splitSave(boolean depart) {
      tags.tags.add("FTA_TRAIN_UID=" + UUID.randomUUID());
      tags.tags.add("FTA_RUN_ID=" + UUID.randomUUID());
      tags.tags.add(
          "FTA_TIMETABLE_DUTY=1,"
              + UUID.randomUUID()
              + ",1000,"
              + UUID.randomUUID()
              + ",2026-12-22,2,-");
      tags.tags.add("FTA_ROUTE_ID=" + ROUTE_UUID);
      tags.tags.add("FTA_ROUTE_UPDATED_AT=1000");
      var cart = mock(CartProperties.class);
      when(cart.getTags()).thenAnswer(inv -> Set.copyOf(tags.tags));
      when(tags.properties().iterator()).thenAnswer(inv -> List.of(cart).iterator());
      when(tags.properties().size()).thenReturn(1);
      var train = hydratedAtSpb();
      var saved = List.copyOf(tags.tags);
      train.liveRailFootprintCells = Optional.of(Set.of(AT_PTK));
      var proof = service.stationStops().prepareDepartureProof(train, PTK).orElseThrow();
      service.handleStationArrival(train, station(PTK, "PTK"));
      if (depart) {
        proof.run();
        assertTrue(train.departureProof.isPresent());
      }
      assertEquals(1, registry.get(TRAIN).orElseThrow().currentIndex());
      tags.tags.clear();
      tags.tags.addAll(saved);
      train.launchCalls = 0;
      train.liveRailFootprintCells = Optional.of(Set.of(ON_EXIT, PAST_EXIT));
      return train;
    }

    /** 用真实的经过事件写入标签，重启时只交给新调度器同一编组及其轨道足迹。 */
    private FakeTrain passedMidpoint() {
      tags.tags.add("FTA_TRAIN_UID=" + UUID.randomUUID());
      tags.tags.add("FTA_ROUTE_ID=" + UUID.randomUUID());
      tags.tags.add("FTA_ROUTE_UPDATED_AT=1000");
      var cart = mock(CartProperties.class);
      when(cart.getTags()).thenAnswer(inv -> Set.copyOf(tags.tags));
      when(tags.properties().iterator()).thenAnswer(inv -> List.of(cart).iterator());
      when(tags.properties().size()).thenReturn(1);
      var train = hydratedAtSpb();
      train.liveRailFootprintCells = Optional.of(Set.of(AT_PTK));
      service.handleWaypointMemberEnter(
          train,
          mock(SignActionEvent.class),
          new SignNodeDefinition(
              midpoint,
              midpoint.equals(AUTO) ? NodeType.AUTO_BLOCK : NodeType.WAYPOINT,
              Optional.empty(),
              Optional.of(WaypointMetadata.interval("SURC", "SPB", "PTK", 1, "001"))));
      assertEquals(Optional.of(midpoint), registry.lastPassedGraphNode(TRAIN));
      assertTrue(
          TrainTagHelper.readTagValue(train.properties(), PassageCheckpoint.TAG).isPresent());
      return train;
    }

    /** 车停在 SPB:1、完成一次启动重建：它成为已确认的物理主人。 */
    private FakeTrain hydratedAtSpb() {
      FakeTrain train = new FakeTrain(worldId, tags.properties(), false);
      train.liveRailFootprintCells = Optional.of(Set.of(AT_SPB));
      rebuild(train);
      return train;
    }

    private FakeTrain aligningAtPtk() {
      var props = tags.properties();
      TrainTagHelper.writeTag(props, RouteProgressRegistry.TAG_ROUTE_ID, ROUTE_UUID.toString());
      var train = hydratedAtSpb();
      RouteProgressRegistry.markStationAlignment(props, ROUTE_UUID, 1);
      train.liveRailFootprintCells = Optional.of(Set.of(AT_PTK, ON_EXIT));
      return train;
    }

    private void rebuild(FakeTrain train) {
      assertTrue(service.prepareStartupOccupancySnapshot(List.of(train)), messages::toString);
      assertTrue(
          service.completeStartupOccupancyReconstruction(List.of(train)), messages::toString);
    }

    private Optional<ClaimRole> roleOf(OccupancyResource resource) {
      return manager.snapshotClaims().stream()
          .filter(claim -> claim.resource().equals(resource) && TRAIN.equals(claim.trainName()))
          .map(OccupancyClaim::role)
          .findFirst();
    }

    private SimpleRailGraph missedPassGraph() {
      Map<NodeId, RailNode> nodes =
          Map.of(
              SPB,
              stationNode(SPB, "SPB"),
              MID,
              interval(MID, "SPB", "PTK", "001"),
              EXIT,
              interval(EXIT, "PTK", "RVS", "001"),
              RVS,
              stationNode(RVS, "RVS"));
      Map<EdgeId, RailEdge> edges = new LinkedHashMap<>();
      Map<EdgeId, RailEdgeFootprint> footprints = new LinkedHashMap<>();
      edge(edges, footprints, SPB, MID, AT_SPB);
      edge(edges, footprints, MID, EXIT, ON_EXIT, SHARED_EXIT);
      edge(edges, footprints, EXIT, RVS, PAST_EXIT, SHARED_EXIT);
      return new SimpleRailGraph(
          nodes, edges, Set.of(), RailInterlockingState.from(worldId, edges.keySet(), footprints));
    }

    private SimpleRailGraph graph() {
      Map<NodeId, RailNode> nodes = new LinkedHashMap<>();
      nodes.put(Z, interval(Z, "JBS", "SPB", "001"));
      nodes.put(SPB, stationNode(SPB, "SPB"));
      nodes.put(
          midpoint,
          midpoint.equals(AUTO)
              ? new SignRailNode(
                  AUTO, NodeType.AUTO_BLOCK, new Vector(), Optional.empty(), Optional.empty())
              : interval(MID, "SPB", "PTK", "001"));
      nodes.put(PTK, stationNode(PTK, "PTK"));
      nodes.put(RVS, stationNode(RVS, "RVS"));
      Map<EdgeId, RailEdge> edges = new LinkedHashMap<>();
      Map<EdgeId, RailEdgeFootprint> footprints = new LinkedHashMap<>();
      edge(edges, footprints, Z, SPB, AT_SPB);
      if (withExit) {
        edge(edges, footprints, SPB, midpoint, new RailFootprintCell(0, 64, 20));
        edge(edges, footprints, midpoint, PTK, AT_PTK);
      } else {
        edge(edges, footprints, SPB, midpoint, new RailFootprintCell(0, 64, 20), SHARED_EXIT);
        edge(edges, footprints, midpoint, PTK, AT_PTK, SHARED_EXIT);
      }
      if (withExit) {
        nodes.put(EXIT, interval(EXIT, "PTK", "RVS", "001"));
        edge(edges, footprints, PTK, EXIT, ON_EXIT, SHARED_EXIT);
        edge(edges, footprints, EXIT, RVS, PAST_EXIT, SHARED_EXIT);
      } else {
        edge(edges, footprints, PTK, RVS, ON_EXIT);
      }
      return new SimpleRailGraph(
          nodes, edges, Set.of(), RailInterlockingState.from(worldId, edges.keySet(), footprints));
    }
  }

  private static RailNode stationNode(NodeId id, String code) {
    return new SignRailNode(
        id,
        NodeType.STATION,
        new Vector(),
        Optional.empty(),
        Optional.of(WaypointMetadata.station("SURC", code, 1)));
  }

  private static RailNode interval(NodeId id, String from, String to, String sequence) {
    return new SignRailNode(
        id,
        NodeType.WAYPOINT,
        new Vector(),
        Optional.empty(),
        Optional.of(WaypointMetadata.interval("SURC", from, to, 1, sequence)));
  }

  private static void edge(
      Map<EdgeId, RailEdge> edges,
      Map<EdgeId, RailEdgeFootprint> footprints,
      NodeId from,
      NodeId to,
      RailFootprintCell... cells) {
    EdgeId id = EdgeId.undirected(from, to);
    edges.put(id, new RailEdge(id, from, to, 50, -1.0, true, Optional.empty()));
    footprints.put(id, new RailEdgeFootprint(1, true, Set.of(cells)));
  }
}
