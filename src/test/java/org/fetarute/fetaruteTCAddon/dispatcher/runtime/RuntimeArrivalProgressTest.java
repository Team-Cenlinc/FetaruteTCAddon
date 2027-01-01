package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.dynamicStop;
import static org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.graphWithConflictFreeLinearPath;
import static org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.routeStop;
import static org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.testConfigView;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.controller.components.RailState;
import com.bergerkiller.bukkit.tc.signactions.SignActionType;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.FakeTrain;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchTestFixtures.TagStore;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainConfigResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ClaimRole;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyClaim;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyDecision;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyRequest;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyRequestBuilder;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspectPolicy;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.signal.RuntimeDispatchRequestProvider;
import org.fetarute.fetaruteTCAddon.dispatcher.signal.RuntimeSignalReevaluationScheduler;
import org.fetarute.fetaruteTCAddon.dispatcher.signal.SignalEvaluator;
import org.fetarute.fetaruteTCAddon.dispatcher.signal.event.SignalEventBus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

/** 到达事实与下一跳授权分离的运行时回归测试。 */
class RuntimeArrivalProgressTest {

  @Test
  void platformReleaseWakesUnqueuedCapacityWaiterOnTheNextTick() {
    PassArrivalFixture fixture = passArrivalFixture();
    List<Runnable> nextTickTasks = new ArrayList<>();
    List<String> reevaluated = new ArrayList<>();
    RuntimeSignalReevaluationScheduler scheduler =
        new RuntimeSignalReevaluationScheduler(
            nextTickTasks::add,
            trainName -> {
              reevaluated.add(trainName);
              fixture.service().handleSignalTick(fixture.train(), false);
            });
    RuntimeDispatchRequestProvider provider =
        new RuntimeDispatchRequestProvider(
            fixture.occupancy(), fixture.service()::trainsWaitingForDynamicCapacity);
    SignalEvaluator bridge = new SignalEvaluator(fixture.eventBus(), provider, scheduler::request);
    bridge.start();
    assertTrue(
        fixture
            .occupancy()
            .acquire(
                new OccupancyRequest(
                    "platform-owner",
                    Optional.empty(),
                    Instant.now(),
                    List.of(OccupancyResource.forNode(fixture.platform())),
                    Map.of()))
            .allowed());

    fixture.arrive();

    assertFalse(
        fixture.occupancy().snapshotQueues().stream()
            .flatMap(q -> q.entries().stream())
            .anyMatch(entry -> entry.trainName().equals("incoming")));
    assertTrue(nextTickTasks.isEmpty());
    OccupancyResource unrelated = OccupancyResource.forNode(NodeId.of("OP:S:OTHER:1"));
    assertTrue(
        fixture
            .occupancy()
            .acquire(
                new OccupancyRequest(
                    "unrelated-owner",
                    Optional.empty(),
                    Instant.now(),
                    List.of(unrelated),
                    Map.of()))
            .allowed());
    fixture.occupancy().releaseByTrain("unrelated-owner");
    assertTrue(nextTickTasks.isEmpty());
    fixture.occupancy().releaseByTrain("platform-owner");

    assertTrue(reevaluated.isEmpty());
    assertEquals(SignalAspect.STOP, fixture.progress().lastSignal());
    verify(fixture.train().properties(), never()).setDestination(anyString());
    assertEquals(1, nextTickTasks.size());

    nextTickTasks.remove(0).run();

    assertEquals(List.of("incoming"), reevaluated);
    verify(fixture.train().properties()).setDestination(fixture.platform().value());
    verify(fixture.train().properties(), never()).setDestination(fixture.approach().value());
    assertTrue(
        provider
            .trainsWaitingFor(List.of(OccupancyResource.forNode(fixture.platform())))
            .isEmpty());
    bridge.stop();
    scheduler.close();
  }

  @Test
  void platformReleaseWakesCapacityWaiterBeforeAnIntermediatePassNode() {
    PassArrivalFixture fixture = passArrivalFixture();
    List<Runnable> nextTickTasks = new ArrayList<>();
    RuntimeSignalReevaluationScheduler scheduler =
        new RuntimeSignalReevaluationScheduler(
            nextTickTasks::add,
            trainName -> fixture.service().handleSignalTick(fixture.train(), false));
    RuntimeDispatchRequestProvider provider =
        new RuntimeDispatchRequestProvider(
            fixture.occupancy(), fixture.service()::trainsWaitingForDynamicCapacity);
    SignalEvaluator bridge = new SignalEvaluator(fixture.eventBus(), provider, scheduler::request);
    bridge.start();
    List<OccupancyResource> resources = List.of(OccupancyResource.forNode(fixture.platform()));
    assertTrue(
        fixture
            .occupancy()
            .acquire(
                new OccupancyRequest(
                    "platform-owner", Optional.empty(), Instant.now(), resources, Map.of()))
            .allowed());

    fixture.service().handleSignalTick(fixture.train(), false);
    fixture.service().handleSignalTick(fixture.train(), false);

    assertEquals(0, fixture.progress().currentIndex());
    assertEquals(SignalAspect.STOP, fixture.progress().lastSignal());
    verify(fixture.train().properties(), never()).setDestination(anyString());
    assertTrue(nextTickTasks.isEmpty());
    fixture.occupancy().releaseByTrain("platform-owner");
    assertEquals(1, nextTickTasks.size());
    nextTickTasks.remove(0).run();

    verify(fixture.train().properties()).setDestination(fixture.approach().value());
    assertTrue(provider.trainsWaitingFor(resources).isEmpty());
    bridge.stop();
    scheduler.close();
  }

  @Test
  void capacityWakeupRechecksOccupancyWhenThePlatformIsTakenBeforeTheNextTick() {
    PassArrivalFixture fixture = passArrivalFixture();
    List<Runnable> nextTickTasks = new ArrayList<>();
    RuntimeSignalReevaluationScheduler scheduler =
        new RuntimeSignalReevaluationScheduler(
            nextTickTasks::add,
            trainName -> fixture.service().handleSignalTick(fixture.train(), false));
    RuntimeDispatchRequestProvider provider =
        new RuntimeDispatchRequestProvider(
            fixture.occupancy(), fixture.service()::trainsWaitingForDynamicCapacity);
    SignalEvaluator bridge = new SignalEvaluator(fixture.eventBus(), provider, scheduler::request);
    bridge.start();
    List<OccupancyResource> resources = List.of(OccupancyResource.forNode(fixture.platform()));
    assertTrue(
        fixture
            .occupancy()
            .acquire(
                new OccupancyRequest(
                    "first-owner", Optional.empty(), Instant.now(), resources, Map.of()))
            .allowed());
    fixture.arrive();

    fixture.occupancy().releaseByTrain("first-owner");
    assertTrue(
        fixture
            .occupancy()
            .acquire(
                new OccupancyRequest(
                    "new-owner", Optional.empty(), Instant.now(), resources, Map.of()))
            .allowed());
    assertEquals(1, nextTickTasks.size());
    nextTickTasks.remove(0).run();

    assertEquals(SignalAspect.STOP, fixture.progress().lastSignal());
    verify(fixture.train().properties(), never()).setDestination(anyString());
    assertTrue(
        fixture.occupancy().snapshotClaims().stream()
            .anyMatch(
                claim ->
                    claim.trainName().equals("new-owner") && resources.contains(claim.resource())));
    assertEquals(List.of("incoming"), provider.trainsWaitingFor(resources));

    fixture.occupancy().releaseByTrain("new-owner");
    assertEquals(1, nextTickTasks.size());
    nextTickTasks.remove(0).run();
    verify(fixture.train().properties()).setDestination(fixture.platform().value());
    bridge.stop();
    scheduler.close();
  }

  @Test
  void renamedCapacityWaiterReceivesReleaseNotificationsUnderTheCommittedOwner() {
    PassArrivalFixture fixture = passArrivalFixture();
    List<OccupancyResource> resources = List.of(OccupancyResource.forNode(fixture.platform()));
    assertTrue(
        fixture
            .occupancy()
            .acquire(
                new OccupancyRequest(
                    "platform-owner", Optional.empty(), Instant.now(), resources, Map.of()))
            .allowed());
    fixture.arrive();

    when(fixture.train().properties().getTrainName()).thenReturn("incoming-renamed");

    assertEquals(
        "incoming-renamed", fixture.service().handleRenameIfNeeded(fixture.train().properties()));
    assertEquals(
        List.of("incoming-renamed"), fixture.service().trainsWaitingForDynamicCapacity(resources));
    assertTrue(fixture.registry().get("incoming").isEmpty());
    assertEquals(1, fixture.registry().get("incoming-renamed").orElseThrow().currentIndex());
    assertTrue(fixture.service().isMovementInhibited("incoming-renamed"));
  }

  @Test
  void waypointMemberEnterRecordsArrivalBeforeWaitingForDynamicCapacity() {
    PassArrivalFixture fixture = passArrivalFixture();
    List<OccupancyResource> rearProtection =
        List.of(
            OccupancyResource.forNode(fixture.route().waypoints().get(0)),
            OccupancyResource.forEdge(
                EdgeId.undirected(fixture.route().waypoints().get(0), fixture.approach())));
    assertTrue(
        fixture
            .occupancy()
            .acquire(
                new OccupancyRequest(
                    "incoming", Optional.empty(), Instant.now(), rearProtection, Map.of()))
            .allowed());
    assertTrue(
        fixture
            .occupancy()
            .acquire(
                new OccupancyRequest(
                    "platform-owner",
                    Optional.empty(),
                    Instant.now(),
                    List.of(OccupancyResource.forNode(fixture.platform())),
                    Map.of()))
            .allowed());

    fixture.arrive();

    assertEquals(1, fixture.progress().currentIndex());
    assertEquals(Optional.of(fixture.approach()), fixture.progress().lastPassedGraphNode());
    assertEquals(SignalAspect.STOP, fixture.progress().lastSignal());
    assertEquals(0, fixture.train().launchCalls);
    verify(fixture.train().properties(), never()).setDestination(anyString());
    assertTrue(
        fixture.occupancy().snapshotClaims().stream()
            .anyMatch(
                claim ->
                    claim.trainName().equals("platform-owner")
                        && claim.resource().equals(OccupancyResource.forNode(fixture.platform()))));
    assertTrue(
        fixture.occupancy().snapshotClaims().stream()
            .filter(claim -> claim.trainName().equals("incoming"))
            .map(OccupancyClaim::resource)
            .toList()
            .containsAll(rearProtection));

    fixture.occupancy().releaseByTrain("platform-owner");
    fixture.service().handleSignalTick(fixture.train(), false);

    verify(fixture.train().properties()).setDestination(fixture.platform().value());
    verify(fixture.train().properties(), never()).setDestination(fixture.approach().value());
  }

  @Test
  void waypointArrivalKeepsCandidateRejectionAndActualArrivalEvidence() {
    PassArrivalFixture fixture = passArrivalFixture();
    assertTrue(
        fixture
            .occupancy()
            .acquire(
                new OccupancyRequest(
                    "platform-owner",
                    Optional.empty(),
                    Instant.now(),
                    List.of(OccupancyResource.forNode(fixture.platform())),
                    Map.of()))
            .allowed());

    fixture.arrive();
    fixture.arrive();

    RuntimeStopState stop = fixture.service().getActiveStopState("incoming").orElseThrow();
    assertTrue(stop.detail().contains("candidate=" + fixture.platform().value()));
    assertTrue(stop.detail().contains("node-occupied"));
    assertTrue(stop.detail().contains("owner=platform-owner"));
    assertTrue(stop.detail().contains("role=MOVEMENT_REQUIRED"));
    assertEquals(
        1,
        fixture.logs().stream()
            .filter(
                message ->
                    message.startsWith("SMART_ROUTE_ARRIVAL train=incoming")
                        && message.contains("index=1")
                        && message.contains("arrivedNode=" + fixture.approach().value()))
            .count());
    // 候选拒绝只供诊断，不能把授权窗口之外的站台占用升级为实际前向 blocker。
    assertTrue(stop.blockers().isEmpty());
  }

  @Test
  void waypointMemberEnterKeepsArrivalAndStopsWhenGraphIsUnavailable() {
    PassArrivalFixture fixture = passArrivalFixture();
    var snapshot = fixture.graphs().getSnapshot(fixture.train().worldId());
    when(fixture.graphs().getSnapshot(fixture.train().worldId())).thenReturn(Optional.empty());
    fixture.registry().updateSignal("incoming", SignalAspect.PROCEED, Instant.now());

    fixture.arrive();

    assertEquals(1, fixture.progress().currentIndex());
    assertEquals(Optional.of(fixture.approach()), fixture.progress().lastPassedGraphNode());
    assertEquals(SignalAspect.STOP, fixture.progress().lastSignal());
    assertTrue(fixture.train().hardStopCalls > 0);
    verify(fixture.train().properties(), never()).setDestination(anyString());
    assertEquals(0, fixture.train().launchCalls);

    when(fixture.graphs().getSnapshot(fixture.train().worldId())).thenReturn(snapshot);
    fixture.service().handleSignalTick(fixture.train(), false);

    verify(fixture.train().properties()).setDestination(fixture.platform().value());
    verify(fixture.train().properties(), never()).setDestination(fixture.approach().value());
  }

  @Test
  void waypointMemberEnterKeepsArrivalWhenTheOutgoingPathCannotBeBuilt() {
    PassArrivalFixture fixture = passArrivalFixture();
    var snapshot = fixture.graphs().getSnapshot(fixture.train().worldId());
    when(fixture.routes().findStop(fixture.route().id(), 2))
        .thenReturn(Optional.of(routeStop(2, fixture.platform(), RouteStopPassType.STOP)));
    RailGraph incomplete =
        graphWithConflictFreeLinearPath(fixture.route().waypoints().subList(0, 2), 80);
    when(fixture.graphs().getSnapshot(fixture.train().worldId()))
        .thenReturn(Optional.of(new RailGraphService.RailGraphSnapshot(incomplete, Instant.now())));
    fixture.registry().updateSignal("incoming", SignalAspect.PROCEED, Instant.now());

    fixture.arrive();

    assertEquals(1, fixture.progress().currentIndex());
    assertEquals(Optional.of(fixture.approach()), fixture.progress().lastPassedGraphNode());
    assertEquals(SignalAspect.STOP, fixture.progress().lastSignal());
    assertTrue(fixture.service().isMovementInhibited("incoming"));
    verify(fixture.train().properties(), never()).setDestination(anyString());
    assertEquals(0, fixture.train().launchCalls);

    when(fixture.graphs().getSnapshot(fixture.train().worldId())).thenReturn(snapshot);
    fixture.service().handleSignalTick(fixture.train(), false);

    verify(fixture.train().properties()).setDestination(fixture.platform().value());
    verify(fixture.train().properties(), never()).setDestination(fixture.approach().value());
  }

  @Test
  void dynamicStationArrivalRecordsTheActualPlatformInsteadOfThePlaceholder() {
    PassArrivalFixture fixture = passArrivalFixture();
    NodeId actualPlatform = NodeId.of("OP:S:PPK:2");
    when(fixture.routes().findStop(fixture.route().id(), 2))
        .thenReturn(Optional.of(dynamicStop(2, fixture.platform(), "DYNAMIC:OP:S:PPK:[1:2]")));

    fixture
        .service()
        .handleStationArrival(
            fixture.train(),
            new SignNodeDefinition(
                actualPlatform, NodeType.STATION, Optional.empty(), Optional.empty()));

    assertEquals(2, fixture.progress().currentIndex());
    assertEquals(Optional.of(actualPlatform), fixture.progress().lastPassedGraphNode());
    assertEquals(0, fixture.train().launchCalls);
  }

  /**
   * STOP 路点推进到下一站时按信号 tick 的同一个分配器选台：不写范围的 DYNAMIC 是该站现有的全部股道，1 道被占就选 2 道，
   * 不把车当作“没有站台”扣在原地；选定的股道播报给站台观察者。
   */
  @Test
  void aStopWaypointPicksAFreeTrackOfAnUnboundedDynamicStation() {
    PassArrivalFixture fixture = passArrivalFixture();
    NodeId second = NodeId.of("OP:S:PPK:2");
    RailGraph graph =
        graphWithConflictFreeLinearPath(
            List.of(
                fixture.route().waypoints().get(0), fixture.approach(), second, fixture.platform()),
            80);
    when(fixture.graphs().getSnapshot(fixture.train().worldId()))
        .thenReturn(Optional.of(new RailGraphService.RailGraphSnapshot(graph, Instant.now())));
    when(fixture.routes().findStop(fixture.route().id(), 1))
        .thenReturn(Optional.of(routeStop(1, fixture.approach(), RouteStopPassType.STOP)));
    RouteStop unbounded = dynamicStop(2, fixture.platform(), "DYNAMIC:OP:S:PPK");
    when(fixture.routes().findStop(fixture.route().id(), 2)).thenReturn(Optional.of(unbounded));
    when(fixture.signs().findByNodeId(eq(second), any()))
        .thenReturn(
            Optional.of(
                new SignNodeRegistry.SignNodeInfo(
                    new SignNodeDefinition(
                        second, NodeType.STATION, Optional.empty(), Optional.empty()),
                    fixture.worldId(),
                    "world",
                    0,
                    64,
                    0)));
    assertTrue(
        fixture
            .occupancy()
            .acquire(
                new OccupancyRequest(
                    "platform-owner",
                    Optional.empty(),
                    Instant.now(),
                    List.of(OccupancyResource.forNode(fixture.platform())),
                    Map.of()))
            .allowed());
    List<PlatformResolution> resolved = new ArrayList<>();
    fixture
        .service()
        .stationStops()
        .setObserver(
            new StationStopObserver() {
              @Override
              public void onStationArrival(StationStopEvent event) {}

              @Override
              public void onStationDeparture(StationStopEvent event) {}

              @Override
              public void onPlatformResolved(PlatformResolution resolution) {
                resolved.add(resolution);
              }
            });

    // STOP 路点不走经过推进（member enter 只记经过节点），推进由进度触发器完成。
    fixture
        .service()
        .handleProgressTrigger(
            fixture.train(),
            fixture.event(),
            new SignNodeDefinition(
                fixture.approach(), NodeType.WAYPOINT, Optional.empty(), Optional.empty()));

    assertEquals(
        second,
        fixture.service().resolveEffectiveWaypointsForEvent("incoming", fixture.route()).get(2));
    assertTrue(fixture.service().hasEffectiveNode("incoming", fixture.route(), 2));
    assertEquals(1, resolved.size(), "第一次定下播报一次；之后同值不再播报");
    assertEquals(second, resolved.get(0).node());
    assertTrue(resolved.get(0).dynamic());
    assertEquals(PlatformResolution.Reason.ASSIGNED, resolved.get(0).reason());
  }

  /** 交路在车库咽喉折返：从运行时进度触发器驱动，途经同车库 2 道咽喉不能被当成终点 6 道咽喉而提前终到，开到折返咽喉本身才推进。 */
  @Test
  void passingAnotherDepotThroatDoesNotArriveAtTheTurnbackThroat() {
    NodeId station = NodeId.of("SURC:S:OFL:2");
    NodeId otherThroat = NodeId.of("SURC:D:OFL:2:001");
    NodeId turnback = NodeId.of("SURC:D:OFL:6:001");
    RouteDefinition route =
        new RouteDefinition(
            RouteId.of("throat-turnback"), List.of(station, turnback), Optional.empty());
    TagStore tags =
        new TagStore(
            "turnback",
            "FTA_OPERATOR_CODE=op",
            "FTA_LINE_CODE=l1",
            "FTA_ROUTE_CODE=throat-turnback",
            "FTA_ROUTE_INDEX=0");
    UUID worldId = UUID.randomUUID();
    ConfigManager config = mock(ConfigManager.class);
    when(config.current()).thenReturn(testConfigView(20, 20.0));
    RailGraphService graphs = mock(RailGraphService.class);
    when(graphs.getSnapshot(worldId))
        .thenReturn(
            Optional.of(
                new RailGraphService.RailGraphSnapshot(
                    graphWithConflictFreeLinearPath(List.of(station, otherThroat, turnback), 80),
                    Instant.now())));
    RouteDefinitionCache routes = mock(RouteDefinitionCache.class);
    when(routes.findByCodes("op", "l1", "throat-turnback")).thenReturn(Optional.of(route));
    List<RouteStop> stops =
        List.of(
            routeStop(0, station, RouteStopPassType.STOP),
            routeStop(1, turnback, RouteStopPassType.TERMINATE));
    when(routes.listStops(route.id())).thenReturn(stops);
    when(routes.findStop(route.id(), 0)).thenReturn(Optional.of(stops.get(0)));
    when(routes.findStop(route.id(), 1)).thenReturn(Optional.of(stops.get(1)));
    RouteProgressRegistry registry = new RouteProgressRegistry();
    registry.initFromTags("turnback", tags.properties(), route);
    RuntimeDispatchService service =
        new RuntimeDispatchService(
            new SimpleOccupancyManager(
                (routeId, resource) -> Duration.ZERO, SignalAspectPolicy.defaultPolicy()),
            graphs,
            routes,
            registry,
            mock(SignNodeRegistry.class),
            mock(LayoverRegistry.class),
            new DwellRegistry(),
            config,
            null,
            new TrainConfigResolver(),
            null);
    var event = mock(com.bergerkiller.bukkit.tc.events.SignActionEvent.class);
    var world = mock(org.bukkit.World.class);
    when(world.getUID()).thenReturn(worldId);
    when(event.getWorld()).thenReturn(world);
    when(event.getAction()).thenReturn(SignActionType.MEMBER_ENTER);

    service.handleProgressTrigger(
        new FakeTrain(worldId, tags.properties(), false),
        event,
        new SignNodeDefinition(otherThroat, NodeType.WAYPOINT, Optional.empty(), Optional.empty()));

    assertEquals(0, registry.get("turnback").orElseThrow().currentIndex());
  }

  /** 区间点终到的到站效果在对位停妥后才做；对位没开始时（不是编组进入、列车句柄无效、无法调度）必须当场做完——否则不登记待命，车停在终点再也不折返。 */
  @Test
  void terminateWaypointRegistersLayoverAtOnceWhenAlignmentCannotStart() {
    NodeId station = NodeId.of("SURC:S:OFL:2");
    NodeId turnback = NodeId.of("SURC:D:OFL:6:001");
    RouteDefinition route =
        new RouteDefinition(
            RouteId.of("throat-turnback"),
            List.of(station, turnback),
            Optional.empty(),
            org.fetarute.fetaruteTCAddon.dispatcher.route.RouteLifecycleMode.REUSE_AT_TERM);
    TagStore tags =
        new TagStore(
            "turnback",
            "FTA_OPERATOR_CODE=op",
            "FTA_LINE_CODE=l1",
            "FTA_ROUTE_CODE=throat-turnback",
            "FTA_ROUTE_INDEX=0");
    UUID worldId = UUID.randomUUID();
    ConfigManager config = mock(ConfigManager.class);
    when(config.current()).thenReturn(testConfigView(20, 20.0));
    RailGraphService graphs = mock(RailGraphService.class);
    when(graphs.getSnapshot(worldId))
        .thenReturn(
            Optional.of(
                new RailGraphService.RailGraphSnapshot(
                    graphWithConflictFreeLinearPath(List.of(station, turnback), 80),
                    Instant.now())));
    RouteDefinitionCache routes = mock(RouteDefinitionCache.class);
    when(routes.findByCodes("op", "l1", "throat-turnback")).thenReturn(Optional.of(route));
    List<RouteStop> stops =
        List.of(
            routeStop(0, station, RouteStopPassType.STOP),
            routeStop(1, turnback, RouteStopPassType.TERMINATE));
    when(routes.listStops(route.id())).thenReturn(stops);
    when(routes.findStop(route.id(), 0)).thenReturn(Optional.of(stops.get(0)));
    when(routes.findStop(route.id(), 1)).thenReturn(Optional.of(stops.get(1)));
    RouteProgressRegistry registry = new RouteProgressRegistry();
    registry.initFromTags("turnback", tags.properties(), route);
    LayoverRegistry layovers = new LayoverRegistry();
    RuntimeDispatchService service =
        new RuntimeDispatchService(
            new SimpleOccupancyManager(
                (routeId, resource) -> Duration.ZERO, SignalAspectPolicy.defaultPolicy()),
            graphs,
            routes,
            registry,
            mock(SignNodeRegistry.class),
            layovers,
            new DwellRegistry(),
            config,
            null,
            new TrainConfigResolver(),
            null);
    var event = mock(com.bergerkiller.bukkit.tc.events.SignActionEvent.class);
    var world = mock(org.bukkit.World.class);
    when(world.getUID()).thenReturn(worldId);
    when(event.getWorld()).thenReturn(world);
    when(event.getAction()).thenReturn(SignActionType.GROUP_ENTER);
    when(event.hasGroup()).thenReturn(false);

    service.handleProgressTrigger(
        new FakeTrain(worldId, tags.properties(), false),
        event,
        new SignNodeDefinition(turnback, NodeType.WAYPOINT, Optional.empty(), Optional.empty()));

    assertEquals(1, registry.get("turnback").orElseThrow().currentIndex());
    assertTrue(layovers.get("turnback").isPresent(), "对位没开始时当场登记待命");
  }

  @Test
  void waypointMemberEnterStopsWhenRouteDefinitionIsUnavailable() {
    assertMissingArrivalRouteStops(PassArrivalFixture::arrive);
  }

  @Test
  void progressTriggerStopsWhenRouteDefinitionIsUnavailable() {
    assertMissingArrivalRouteStops(
        fixture ->
            fixture
                .service()
                .handleProgressTrigger(
                    fixture.train(),
                    fixture.event(),
                    new SignNodeDefinition(
                        fixture.approach(),
                        NodeType.WAYPOINT,
                        Optional.empty(),
                        Optional.empty())));
  }

  @Test
  void stationArrivalStopsWhenRouteDefinitionIsUnavailable() {
    assertMissingArrivalRouteStops(
        fixture ->
            fixture
                .service()
                .handleStationArrival(
                    fixture.train(),
                    new SignNodeDefinition(
                        fixture.platform(), NodeType.STATION, Optional.empty(), Optional.empty())));
  }

  /**
   * 折返 guard 的路线到达兜底释放要靠运行时把"路线下标"喂进来；两处入口（waypoint 推进、站台到达）各自传 currentIndex，传错或改成 -1 时
   * 兜底会静默失效、旧站台占用留到车销毁。这里从真实入口驱动，节点事件链故意断开（跳过 MID），只有路线到达证据能放行。
   */
  @Test
  void waypointProgressFeedsTheRouteIndexToTheTurnbackGuard() {
    PassArrivalFixture fixture = passArrivalFixture();
    OccupancyResource stale = OccupancyResource.forConflict("stale-turnback");
    registerTurnbackGuardWithBrokenNodeChain(fixture, stale);
    assertTrue(isProtected(fixture, stale));

    fixture.arrive();

    assertEquals(1, fixture.progress().currentIndex());
    assertFalse(isProtected(fixture, stale), "到达路线下标 1 且累计前进已超过阈值，兜底应当放行");
  }

  @Test
  void stationArrivalFeedsTheRouteIndexToTheTurnbackGuard() {
    PassArrivalFixture fixture = passArrivalFixture();
    OccupancyResource stale = OccupancyResource.forConflict("stale-turnback");
    registerTurnbackGuardWithBrokenNodeChain(fixture, stale);
    assertTrue(isProtected(fixture, stale));

    fixture
        .service()
        .handleStationArrival(
            fixture.train(),
            new SignNodeDefinition(
                fixture.platform(), NodeType.STATION, Optional.empty(), Optional.empty()));

    assertEquals(2, fixture.progress().currentIndex());
    assertFalse(isProtected(fixture, stale), "到达路线下标 2 且累计前进已超过阈值，兜底应当放行");
  }

  /** 登记路径 station → MID → approach → platform，其中 MID 不在路线上、列车不会触发它：连续节点链必然断开。 */
  private void registerTurnbackGuardWithBrokenNodeChain(
      PassArrivalFixture fixture, OccupancyResource stale) {
    NodeId station = fixture.route().waypoints().get(0);
    NodeId mid = NodeId.of("OP:MID:1");
    RuntimeTrainHandle guarded = mock(RuntimeTrainHandle.class);
    when(guarded.estimatedTrainLengthBlocks()).thenReturn(OptionalDouble.of(2.0));
    fixture
        .service()
        .registerTurnbackFootprintGuard(
            guarded,
            "incoming",
            station,
            Set.of(stale),
            List.of(
                new TurnbackFootprintGuardRegistry.ForwardPathEdge(station, mid, 10.0),
                new TurnbackFootprintGuardRegistry.ForwardPathEdge(mid, fixture.approach(), 70.0),
                new TurnbackFootprintGuardRegistry.ForwardPathEdge(
                    fixture.approach(), fixture.platform(), 80.0)),
            1,
            new TurnbackFootprintGuardRegistry.RouteEvidence(
                fixture.route().id().value(), fixture.route().waypoints(), 0));
  }

  private static boolean isProtected(PassArrivalFixture fixture, OccupancyResource resource) {
    OccupancyDecision decision =
        new OccupancyDecision(
            false,
            Instant.now(),
            SignalAspect.STOP,
            List.of(
                new OccupancyClaim(
                    resource,
                    "other",
                    Optional.empty(),
                    Instant.now(),
                    Duration.ZERO,
                    Optional.empty(),
                    ClaimRole.MOVEMENT_REQUIRED)),
            false);
    return fixture.service().hasTurnbackProtectedBlocker("incoming", decision);
  }

  /** 线路证据暂缺时立即撤销旧放行，保留已确认进度和现场占用。 */
  private void assertMissingArrivalRouteStops(
      java.util.function.Consumer<PassArrivalFixture> arrival) {
    PassArrivalFixture fixture = passArrivalFixture();
    when(fixture.routes().findByCodes("op", "l1", "capacity-arrival")).thenReturn(Optional.empty());
    fixture.registry().updateSignal("incoming", SignalAspect.PROCEED, Instant.now());
    assertTrue(
        fixture
            .occupancy()
            .acquire(
                new OccupancyRequest(
                    "incoming",
                    Optional.empty(),
                    Instant.now(),
                    List.of(OccupancyResource.forNode(fixture.approach())),
                    Map.of()))
            .allowed());
    var claimsBefore = fixture.occupancy().snapshotClaims();

    arrival.accept(fixture);

    assertEquals(SignalAspect.STOP, fixture.progress().lastSignal());
    assertTrue(fixture.train().hardStopCalls > 0);
    assertTrue(fixture.service().isMovementInhibited("incoming"));
    assertEquals(0, fixture.progress().currentIndex());
    assertEquals(claimsBefore, fixture.occupancy().snapshotClaims());
    verify(fixture.train().properties(), never()).setDestination(anyString());
    assertEquals(0, fixture.train().launchCalls);
  }

  /** 共享区两次周期刷新之间过中间牌，下一帧必须能读到新路径和配套固定授权，重复进牌不再签发。 */
  @Test
  void intermediateSectionSignRenewsThePlanBeforeTheNextObservation() {
    var f = passArrivalFixture();
    var middle = NodeId.of("OP:PPK:RVS:1:009");
    var graph =
        graphWithConflictFreeLinearPath(
            List.of(f.route().waypoints().getFirst(), middle, f.approach(), f.platform()), 80);
    when(f.graphs().getSnapshot(f.worldId()))
        .thenReturn(Optional.of(new RailGraphService.RailGraphSnapshot(graph, Instant.now())));
    var definition =
        new SignNodeDefinition(middle, NodeType.WAYPOINT, Optional.empty(), Optional.empty());
    var service = f.service();
    service.setSectionProtection("incoming"::equals, name -> 15.0, name -> Optional.empty());
    service.handleSignalTick(f.train(), false);
    int launches = f.train().launchCalls;
    service.handleWaypointMemberEnter(f.train(), f.event(), definition);
    assertEquals(Optional.of(middle), f.progress().lastPassedGraphNode());
    assertEquals(0, f.progress().currentIndex());
    var plan =
        service.peekForwardMovementPlan("incoming", Instant.EPOCH, Instant.now()).orElseThrow();
    assertEquals(middle, plan.expandedPathNodes().getFirst());
    var token = service.peekActiveMovementAuthority("incoming", Instant.now()).orElseThrow();
    assertEquals(middle, token.fromNode());
    var previews = ArgumentCaptor.forClass(OccupancyRequest.class);
    verify(f.occupancy(), org.mockito.Mockito.atLeastOnce()).scanAdvisoryRisks(previews.capture());
    var preview = previews.getValue();
    assertFalse(preview.hasMovementRequiredResources());
    assertEquals(
        Optional.of(middle), preview.directedContext().orElseThrow().lastPassedGraphNode());
    service.handleWaypointMemberEnter(f.train(), f.event(), definition);
    assertSame(
        plan,
        service.peekForwardMovementPlan("incoming", Instant.EPOCH, Instant.now()).orElseThrow());
    assertSame(token, service.peekActiveMovementAuthority("incoming", Instant.now()).orElseThrow());
    assertEquals(launches, f.train().launchCalls);
  }

  /** 共享期间不能把出口以后的硬申请带给后车，交还固定闭塞后下一次更新应恢复原窗口。 */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void sectionExitBoundsOnlyTheFollowersForwardAuthority(boolean stationExit) {
    var f = passArrivalFixture(stationExit);
    when(f.routes().findStop(f.route().id(), 2))
        .thenReturn(Optional.of(routeStop(2, f.platform(), RouteStopPassType.STOP)));
    var service = f.service();
    service.setSectionProtection(
        "incoming"::equals, name -> 15.0, name -> Optional.of(f.approach()));
    service.handleSignalTick(f.train(), false);
    var exit = OccupancyResource.forNode(f.platform());
    var token = service.peekActiveMovementAuthority("incoming", Instant.now()).orElseThrow();
    assertTrue(token.resources().contains(OccupancyResource.forNode(f.approach())));
    assertFalse(token.resources().contains(exit));
    assertTrue(f.occupancy().claimsOn(exit).isEmpty());
    assertEquals(
        stationExit ? f.route().waypoints().subList(0, 2) : f.route().waypoints(),
        service
            .peekForwardMovementPlan("incoming", Instant.EPOCH, Instant.now())
            .orElseThrow()
            .expandedPathNodes());
    service.setSectionProtection(null, null, null);
    service.handleSignalTick(f.train(), false);
    assertEquals(
        f.route().waypoints(),
        service
            .peekForwardMovementPlan("incoming", Instant.EPOCH, Instant.now())
            .orElseThrow()
            .expandedPathNodes());
    // 固定闭塞恢复完整前瞻，过牌后才凭新申请获得下一跳令牌。
    assertTrue(f.occupancy().claimsOn(exit).isEmpty());
    f.arrive();
    assertTrue(
        service
            .peekActiveMovementAuthority("incoming", Instant.now())
            .orElseThrow()
            .resources()
            .contains(exit));
  }

  /** 旧授权外的前车只阻止延伸。若同一硬资源同时报告本车持有和外车阻塞，过牌和周期两阶段均必须撤权。 */
  @ParameterizedTest
  @CsvSource({
    "pass,",
    "canEnter,",
    "pass,MOVEMENT_REQUIRED",
    "canEnter,MOVEMENT_REQUIRED",
    "acquire,PHYSICAL_FOOTPRINT",
    "canEnter,PROTECTIVE_RETAIN"
  })
  void movingPassChecksBlockerAgainstHeldPath(String phase, ClaimRole insideBlocker) {
    var f = passArrivalFixture(true, testConfigView(20, 130 / 3.6, 3, 2));
    var route = f.route();
    var from = route.waypoints().getFirst();
    var pass = f.approach();
    var end = f.platform();
    var stops =
        List.of(
            routeStop(0, from, RouteStopPassType.STOP),
            routeStop(1, pass, RouteStopPassType.PASS),
            routeStop(2, end, RouteStopPassType.TERMINATE));
    when(f.routes().listStops(route.id())).thenReturn(stops);
    for (var stop : stops) {
      when(f.routes().findStop(route.id(), stop.sequence())).thenReturn(Optional.of(stop));
    }
    var path =
        List.of(from, pass, NodeId.of("a"), NodeId.of("b"), NodeId.of("c"), NodeId.of("d"), end);
    Map<NodeId, RailNode> nodes = new LinkedHashMap<>();
    Map<EdgeId, RailEdge> edges = new LinkedHashMap<>();
    for (int i = 0; i < path.size(); i++) {
      var id = path.get(i);
      boolean station = route.waypoints().contains(id);
      nodes.put(
          id,
          new SignRailNode(
              id,
              station ? NodeType.STATION : NodeType.AUTO_BLOCK,
              new Vector((i - 1) * 124, 64, 0),
              station ? Optional.of(id.value()) : Optional.empty(),
              Optional.empty()));
      if (i > 0) {
        var key = EdgeId.undirected(path.get(i - 1), id);
        edges.put(
            key, new RailEdge(key, path.get(i - 1), id, 124, 130 / 3.6, true, Optional.empty()));
      }
    }
    var graph =
        RuntimeDispatchTestFixtures.sectionlessGraph(new SimpleRailGraph(nodes, edges, Set.of()));
    when(f.graphs().getSnapshot(f.worldId()))
        .thenReturn(Optional.of(new RailGraphService.RailGraphSnapshot(graph, Instant.now())));
    var properties = f.train().properties();
    properties.addTags("FTA_TRAIN_TYPE=metro", "FTA_TRAIN_DECEL_BPS2=1.5");
    when(properties.getDestination()).thenReturn(pass.value());
    var moving = new FakeTrain(f.worldId(), properties, true, 120 / 72.0);
    var position = new Location(null, -60, 64, 0);
    var rail = mock(RailState.class);
    when(rail.positionLocation()).thenReturn(position);
    moving.railState = Optional.of(rail);
    var leader =
        new OccupancyRequestBuilder(graph, 1, 0, 0, 0)
            .buildContextFromNodes("front", Optional.empty(), path, 5, Instant.now(), 0)
            .orElseThrow()
            .request();
    assertTrue(f.occupancy().acquire(leader).allowed());
    f.service().handleSignalTick(moving, true);
    var granted =
        f.service()
            .peekActiveMovementAuthority("incoming", Instant.now())
            .orElseThrow(() -> new AssertionError(f.logs()));
    assertEquals(Optional.of(path.get(4)), granted.authorityEndNode());
    if (insideBlocker != null) {
      var resource = OccupancyResource.forNode(path.get(2));
      assertTrue(granted.resources().contains(resource));
      var blocker =
          new OccupancyClaim(
              resource,
              "other",
              Optional.empty(),
              Instant.now(),
              Duration.ZERO,
              Optional.empty(),
              insideBlocker);
      var denial =
          new OccupancyDecision(
              false, Instant.now(), SignalAspect.STOP, List.of(blocker), false, "blocked");
      if (phase.equals("acquire")) {
        f.occupancy().releaseByTrain("front");
        org.mockito.Mockito.doReturn(denial)
            .when(f.occupancy())
            .acquire(any(OccupancyRequest.class));
      } else {
        org.mockito.Mockito.doReturn(denial)
            .when(f.occupancy())
            .canEnter(any(OccupancyRequest.class));
      }
    }
    if (!phase.equals("pass")) {
      position.setX(-1.5);
      f.service().handleSignalTick(moving, true);
      if (insideBlocker != null) {
        var blocked = f.service().getActiveStopState("incoming").orElseThrow();
        assertFalse(blocked.detail().contains("braking=held-authority"));
        if (insideBlocker == ClaimRole.PROTECTIVE_RETAIN) {
          assertFalse(blocked.invalidatesAuthority());
          assertEquals("PROTECTIVE_RETAIN_HOLD", blocked.reasonCode());
        } else {
          assertTrue(blocked.invalidatesAuthority());
          assertEquals(1, moving.hardStopCalls);
        }
        return;
      }
      assertTrue(
          f.service()
              .getActiveStopState("incoming")
              .orElseThrow()
              .detail()
              .contains("braking=held-authority"));
    }
    position.setX(0);
    when(f.event().getAction()).thenReturn(SignActionType.GROUP_ENTER);
    f.service()
        .handleProgressTrigger(
            moving,
            f.event(),
            new SignNodeDefinition(pass, NodeType.STATION, Optional.empty(), Optional.empty()));
    assertEquals(1, f.registry().get("incoming").orElseThrow().currentIndex());
    var stop = f.service().getActiveStopState("incoming").orElseThrow();
    if (insideBlocker != null) {
      assertTrue(stop.invalidatesAuthority());
      assertEquals(1, moving.hardStopCalls);
      return;
    }
    assertEquals(0, moving.hardStopCalls);
    assertFalse(stop.invalidatesAuthority());
    assertTrue(stop.detail().contains("braking=held-authority"), stop::toString);
    assertTrue(
        f.occupancy().snapshotClaims().stream()
            .anyMatch(
                claim ->
                    claim.trainName().equals("incoming")
                        && claim.role() == ClaimRole.MOVEMENT_REQUIRED
                        && claim.resource().equals(OccupancyResource.forNode(path.get(4)))));
    assertTrue(f.service().peekActiveMovementAuthority("incoming", Instant.now()).isEmpty());
    f.occupancy().releaseByTrain("front");
    when(properties.getDestination()).thenReturn(end.value());
    f.service().handleSignalTick(f.train(), true);
    assertTrue(f.service().getActiveStopState("incoming").isEmpty());
    assertEquals(SignalAspect.PROCEED, f.registry().get("incoming").orElseThrow().lastSignal());
  }

  /** 使用真实进度与占用账本，从上一站进入 PASS，覆盖到达事实与下一跳授权的交接。 */
  private PassArrivalFixture passArrivalFixture() {
    return passArrivalFixture(false);
  }

  private PassArrivalFixture passArrivalFixture(boolean stationExit) {
    return passArrivalFixture(stationExit, testConfigView(20, 20.0));
  }

  private PassArrivalFixture passArrivalFixture(
      boolean stationExit, ConfigManager.ConfigView settings) {
    NodeId station = NodeId.of("OP:S:RVS:1");
    NodeId approach = NodeId.of(stationExit ? "OP:S:MID:1" : "OP:PPK:RVS:1:001");
    NodeId platform = NodeId.of("OP:S:PPK:1");
    RouteDefinition route =
        new RouteDefinition(
            RouteId.of("capacity-arrival"), List.of(station, approach, platform), Optional.empty());
    TagStore tags =
        new TagStore(
            "incoming",
            "FTA_OPERATOR_CODE=op",
            "FTA_LINE_CODE=l1",
            "FTA_ROUTE_CODE=capacity-arrival",
            "FTA_ROUTE_INDEX=0");
    UUID worldId = UUID.randomUUID();
    RailGraph graph = graphWithConflictFreeLinearPath(route.waypoints(), 80);
    ConfigManager config = mock(ConfigManager.class);
    when(config.current()).thenReturn(settings);
    RailGraphService graphs = mock(RailGraphService.class);
    when(graphs.getSnapshot(worldId))
        .thenReturn(Optional.of(new RailGraphService.RailGraphSnapshot(graph, Instant.now())));
    when(graphs.effectiveSpeedLimitBlocksPerSecond(any(), any(), any(), anyDouble(), anyDouble()))
        .thenReturn(1000.0);
    RouteDefinitionCache routes = mock(RouteDefinitionCache.class);
    when(routes.findByCodes("op", "l1", "capacity-arrival")).thenReturn(Optional.of(route));
    when(routes.findStop(route.id(), 1))
        .thenReturn(Optional.of(routeStop(1, approach, RouteStopPassType.PASS)));
    when(routes.findStop(route.id(), 2))
        .thenReturn(Optional.of(dynamicStop(2, platform, "DYNAMIC:OP:S:PPK:[1:1]")));
    SignalEventBus eventBus = new SignalEventBus();
    SimpleOccupancyManager occupancy =
        spy(
            new SimpleOccupancyManager(
                (routeId, resource) -> Duration.ZERO,
                SignalAspectPolicy.defaultPolicy(),
                eventBus));
    SignNodeRegistry signs = mock(SignNodeRegistry.class);
    when(signs.findByNodeId(eq(platform), any()))
        .thenReturn(
            Optional.of(
                new SignNodeRegistry.SignNodeInfo(
                    new SignNodeDefinition(
                        platform, NodeType.STATION, Optional.empty(), Optional.empty()),
                    worldId,
                    "world",
                    0,
                    64,
                    0)));
    RouteProgressRegistry registry = new RouteProgressRegistry();
    registry.initFromTags("incoming", tags.properties(), route);
    List<String> logs = new ArrayList<>();
    RuntimeDispatchService service =
        new RuntimeDispatchService(
            occupancy,
            graphs,
            routes,
            registry,
            signs,
            mock(LayoverRegistry.class),
            new DwellRegistry(),
            config,
            null,
            new TrainConfigResolver(),
            logs::add);
    var event = mock(com.bergerkiller.bukkit.tc.events.SignActionEvent.class);
    var world = mock(org.bukkit.World.class);
    when(world.getUID()).thenReturn(worldId);
    when(event.getWorld()).thenReturn(world);
    when(event.getAction()).thenReturn(SignActionType.MEMBER_ENTER);
    FakeTrain train = new FakeTrain(worldId, tags.properties(), false);

    return new PassArrivalFixture(
        approach, platform, route, routes, graphs, registry, occupancy, service, train, event, logs,
        eventBus, signs, worldId);
  }

  private record PassArrivalFixture(
      NodeId approach,
      NodeId platform,
      RouteDefinition route,
      RouteDefinitionCache routes,
      RailGraphService graphs,
      RouteProgressRegistry registry,
      SimpleOccupancyManager occupancy,
      RuntimeDispatchService service,
      FakeTrain train,
      com.bergerkiller.bukkit.tc.events.SignActionEvent event,
      List<String> logs,
      SignalEventBus eventBus,
      SignNodeRegistry signs,
      UUID worldId) {
    void arrive() {
      service.handleWaypointMemberEnter(
          train,
          event,
          new SignNodeDefinition(approach, NodeType.WAYPOINT, Optional.empty(), Optional.empty()));
    }

    RouteProgressRegistry.RouteProgressEntry progress() {
      return registry.get("incoming").orElseThrow();
    }
  }
}
