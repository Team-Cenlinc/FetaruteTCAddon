package org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import com.bergerkiller.bukkit.tc.properties.TrainPropertiesStore;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.company.model.Line;
import org.fetarute.fetaruteTCAddon.company.model.LineServiceType;
import org.fetarute.fetaruteTCAddon.company.model.LineStatus;
import org.fetarute.fetaruteTCAddon.company.model.Route;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.company.model.RoutePatternType;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.company.model.Station;
import org.fetarute.fetaruteTCAddon.company.repository.LineRepository;
import org.fetarute.fetaruteTCAddon.company.repository.RouteRepository;
import org.fetarute.fetaruteTCAddon.company.repository.RouteStopRepository;
import org.fetarute.fetaruteTCAddon.company.repository.StationRepository;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphConflictSupport;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.LayoverDispatchResult;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.LayoverRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RouteProgressRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchService;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeTrainHandle;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.ServiceTicket;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.SignallerGateCoordinator;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainSpawnTagInitializer;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainTagHelper;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SignallerGate;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.model.TripSource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.CorridorDirection;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyClaim;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyDecision;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyManager;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyPreviewSupport;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyRequest;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyRequestContext;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.MockedStatic;

class SimpleTicketAssignerLayoverTest {

  private interface PreviewOccupancyManager extends OccupancyManager, OccupancyPreviewSupport {}

  @Test
  void tickMarksPendingWhenRouteStartsWithStopAndNoLayoverCandidate() {
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));

    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.findCandidates("A")).thenReturn(List.of());

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            mock(RuntimeDispatchService.class),
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assigner.tick(provider, Instant.now());

    verify(spawnManager, never()).requeue(any());
    verify(spawnManager, never()).complete(any());
  }

  /** 票据级过滤把唯一的候选拒掉：票据进 pending 等待，不派给别的车，也不新出库。 */
  @Test
  void candidateFilterKeepsTicketPendingInsteadOfTakingAnotherVehicle() {
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));

    LayoverRegistry.LayoverCandidate stranger =
        new LayoverRegistry.LayoverCandidate(
            "train-other-duty", "A", NodeId.of("A"), Instant.now(), Map.of());
    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.findCandidates("A")).thenReturn(List.of(stranger));
    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);
    assigner.setLayoverCandidateFilter((t, trainName) -> !trainName.equals("train-other-duty"));

    assigner.tick(provider, Instant.now());

    verify(runtimeDispatchService, never()).dispatchLayover(any(), any(ServiceTicket.class));
    verify(spawnManager, never()).complete(any());
    assertEquals(List.of(ticket), assigner.snapshotPendingTickets());
  }

  /** 票据级到期：过了到期时刻还挂在 pending 的票被作废并报完成，不再等全局 max-age。 */
  @Test
  void expiredPendingTicketIsAbandoned() {
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any()))
        .thenReturn(List.of(ticket))
        .thenReturn(List.of());
    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.findCandidates("A")).thenReturn(List.of());

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            mock(RuntimeDispatchService.class),
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);
    Instant t0 = Instant.parse("2026-02-01T00:00:00Z");
    assigner.setTicketExpiry(t -> Optional.of(t0.plusSeconds(300)));

    assigner.tick(provider, t0);
    assertEquals(List.of(ticket), assigner.snapshotPendingTickets());
    assigner.tick(provider, t0.plusSeconds(299));
    verify(spawnManager, never()).complete(any());

    assigner.tick(provider, t0.plusSeconds(300));

    verify(spawnManager).complete(ticket);
    assertTrue(assigner.snapshotPendingTickets().isEmpty());
  }

  /**
   * 续班票等本交路的车：到期回调说"不到期"时，过了计划时刻 + 容差票照样挂着；晚到的车进入待命就派上它，不作废、不另出车。
   *
   * <p>到期回调在出票层由 {@code TimetableService#awaitsOwnVehicle} 决定，这里只钉住分配器一侧：不到期的票不会被别的计时器丢掉。
   */
  @Test
  void aTicketAwaitingItsLateVehicleIsDispatchedWhenTheVehicleArrives() {
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any()))
        .thenReturn(List.of(ticket))
        .thenReturn(List.of());
    Instant t0 = Instant.parse("2026-02-01T00:00:00Z");
    LayoverRegistry.LayoverCandidate lateVehicle =
        new LayoverRegistry.LayoverCandidate(
            "train-late", "A", NodeId.of("A"), t0.plusSeconds(600), Map.of());
    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.findCandidates("A")).thenReturn(List.of());
    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    when(runtimeDispatchService.dispatchLayover(eq(lateVehicle), any(ServiceTicket.class)))
        .thenReturn(LayoverDispatchResult.success("train-late"));
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);
    assigner.setTicketExpiry(t -> Optional.empty());

    assigner.tick(provider, t0);
    assigner.tick(provider, t0.plusSeconds(600));
    verify(spawnManager, never()).complete(any());
    assertEquals(List.of(ticket), assigner.snapshotPendingTickets(), "过了容差仍在等本交路的车");

    when(layoverRegistry.findCandidates("A")).thenReturn(List.of(lateVehicle));
    try (MockedStatic<TrainPropertiesStore> trainPropertiesStore =
        mockStatic(TrainPropertiesStore.class)) {
      assigner.tick(provider, t0.plusSeconds(610));
    }

    verify(runtimeDispatchService).dispatchLayover(eq(lateVehicle), any(ServiceTicket.class));
    verify(spawnManager).complete(ticket);
    assertTrue(assigner.snapshotPendingTickets().isEmpty());
  }

  /** 复用成功时先回调派发结果（带改名后的列车名），再向 SpawnManager 报完成。 */
  @Test
  void dispatchListenerSeesTheCommittedTrainNameBeforeCompletion() {
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));
    LayoverRegistry.LayoverCandidate candidate =
        new LayoverRegistry.LayoverCandidate(
            "train-1", "A", NodeId.of("A"), Instant.now(), Map.of());
    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.findCandidates("A")).thenReturn(List.of(candidate));
    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    when(runtimeDispatchService.dispatchLayover(eq(candidate), any(ServiceTicket.class)))
        .thenReturn(LayoverDispatchResult.success("train-1-renamed"));
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);
    List<String> seen = new ArrayList<>();
    assigner.setDispatchListener(
        (t, trainName) -> {
          seen.add(t.id() + "->" + trainName);
          verify(spawnManager, never()).complete(any());
        });

    try (MockedStatic<TrainPropertiesStore> trainPropertiesStore =
        mockStatic(TrainPropertiesStore.class)) {
      assigner.tick(provider, Instant.now());
    }

    assertEquals(List.of(ticket.id() + "->train-1-renamed"), seen);
    verify(spawnManager).complete(ticket);
  }

  @Test
  void clearPendingTicketsPreservesTicketOwnedByDispatchAttempt() {
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));
    LayoverRegistry layoverRegistry = new LayoverRegistry();
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            mock(RuntimeDispatchService.class),
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);
    Instant now = Instant.parse("2026-02-01T00:00:00Z");
    assigner.tick(provider, now);
    layoverRegistry.register("inbound", "A", NodeId.of("A"), now, Map.of());
    layoverRegistry
        .claimDispatch("inbound", ticket.id().toString(), "outbound", Instant.now())
        .orElseThrow();

    assertEquals(0, assigner.clearPendingTickets());

    assertEquals(List.of(ticket), assigner.snapshotPendingTickets());
    verify(spawnManager, never()).complete(any());
  }

  @Test
  void tickCompletesWhenLayoverDispatchSucceeds() {
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));

    LayoverRegistry.LayoverCandidate candidate =
        new LayoverRegistry.LayoverCandidate(
            "train-1", "A", NodeId.of("A"), Instant.now(), Map.of());
    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.findCandidates("A")).thenReturn(List.of(candidate));

    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    when(runtimeDispatchService.dispatchLayover(eq(candidate), any(ServiceTicket.class)))
        .thenReturn(LayoverDispatchResult.success("train-1-renamed"));

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);

    try (MockedStatic<TrainPropertiesStore> trainPropertiesStore =
        mockStatic(TrainPropertiesStore.class)) {
      assigner.tick(provider, Instant.now());
      trainPropertiesStore.verify(() -> TrainPropertiesStore.get("train-1-renamed"));
    }

    verify(spawnManager).complete(ticket);
    verify(spawnManager, never()).requeue(any());
    assertEquals(1L, assigner.snapshotDiagnostics().success());
    assertEquals(0L, assigner.snapshotDiagnostics().retries());
  }

  @Test
  void forceAssignWritesLifecycleTagsToDispatchedTrainName() {
    UUID lineId = UUID.randomUUID();
    UUID routeId = UUID.randomUUID();
    StorageProvider provider =
        mockProviderForRouteOperation(
            lineId, routeId, "RET-1", RouteOperationType.RETURN, "A", "B");
    LayoverRegistry.LayoverCandidate candidate =
        new LayoverRegistry.LayoverCandidate(
            "inbound", "A", NodeId.of("A"), Instant.now(), Map.of());
    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.get("inbound")).thenReturn(Optional.of(candidate));
    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    when(runtimeDispatchService.dispatchLayover(eq(candidate), any(ServiceTicket.class)))
        .thenReturn(LayoverDispatchResult.success("outbound-renamed"));
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            mock(SpawnManager.class),
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);
    ServiceTicket serviceTicket =
        new ServiceTicket(
            UUID.randomUUID().toString(),
            Instant.now(),
            routeId,
            "A",
            0,
            ServiceTicket.TicketMode.RETURN);
    TrainProperties dispatchedProperties = mock(TrainProperties.class);

    try (MockedStatic<TrainPropertiesStore> trainPropertiesStore =
        mockStatic(TrainPropertiesStore.class)) {
      trainPropertiesStore
          .when(() -> TrainPropertiesStore.get("outbound-renamed"))
          .thenReturn(dispatchedProperties);

      assertTrue(assigner.forceAssign(provider, "inbound", serviceTicket));

      trainPropertiesStore.verify(() -> TrainPropertiesStore.get("outbound-renamed"));
      verify(dispatchedProperties).addTags("FTA_OP_TRIPS=0");
    }
  }

  /** 折返事务提交后再读库会失败：生命周期标签必须在提交前读好，票据照常完成，不留在待派里被另一辆车再派一次。 */
  @Test
  void layoverTicketCompletesWhenStorageFailsAfterCommit() {
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, false);
    AtomicBoolean committed = failStorageAfterCommit(provider);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));
    LayoverRegistry.LayoverCandidate candidate =
        new LayoverRegistry.LayoverCandidate(
            "train-1", "A", NodeId.of("A"), Instant.now(), Map.of());
    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.findCandidates("A")).thenReturn(List.of(candidate));
    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    when(runtimeDispatchService.dispatchLayover(eq(candidate), any(ServiceTicket.class)))
        .thenAnswer(
            invocation -> {
              committed.set(true);
              return LayoverDispatchResult.success("train-1-renamed");
            });
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);
    List<String> dispatched = new ArrayList<>();
    assigner.setDispatchListener((t, trainName) -> dispatched.add(trainName));
    TrainProperties properties = mock(TrainProperties.class);

    try (MockedStatic<TrainPropertiesStore> trainPropertiesStore =
        mockStatic(TrainPropertiesStore.class)) {
      trainPropertiesStore
          .when(() -> TrainPropertiesStore.get("train-1-renamed"))
          .thenReturn(properties);
      assigner.tick(provider, Instant.now());
    }

    verify(properties).addTags("FTA_OP_TRIPS=1");
    assertEquals(List.of("train-1-renamed"), dispatched);
    verify(spawnManager).complete(ticket);
    verify(spawnManager, never()).requeue(any());
    assertTrue(assigner.snapshotPendingTickets().isEmpty());
    assertEquals(1L, assigner.snapshotDiagnostics().success());
  }

  /** 写生命周期标签本身出错：折返已经提交，票据照常完成。 */
  @Test
  void layoverTicketCompletesWhenTagWritingFailsAfterCommit() {
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));
    LayoverRegistry.LayoverCandidate candidate =
        new LayoverRegistry.LayoverCandidate(
            "train-1", "A", NodeId.of("A"), Instant.now(), Map.of());
    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.findCandidates("A")).thenReturn(List.of(candidate));
    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    when(runtimeDispatchService.dispatchLayover(eq(candidate), any(ServiceTicket.class)))
        .thenReturn(LayoverDispatchResult.success("train-1-renamed"));
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);

    try (MockedStatic<TrainPropertiesStore> trainPropertiesStore =
        mockStatic(TrainPropertiesStore.class)) {
      trainPropertiesStore
          .when(() -> TrainPropertiesStore.get("train-1-renamed"))
          .thenThrow(new IllegalStateException("属性读取失败"));
      assigner.tick(provider, Instant.now());
    }

    verify(spawnManager).complete(ticket);
    verify(spawnManager, never()).requeue(any());
    assertTrue(assigner.snapshotPendingTickets().isEmpty());
  }

  /** 强制分配同样在提交前读好交路阶段与交路组：提交后读库失败不影响结果与标签。 */
  @Test
  void forceAssignResolvesLifecycleTagsBeforeCommit() {
    UUID lineId = UUID.randomUUID();
    UUID routeId = UUID.randomUUID();
    StorageProvider provider =
        mockProviderForRouteOperation(
            lineId, routeId, "RET-1", RouteOperationType.RETURN, "A", "B");
    AtomicBoolean committed = failStorageAfterCommit(provider);
    LayoverRegistry.LayoverCandidate candidate =
        new LayoverRegistry.LayoverCandidate(
            "inbound", "A", NodeId.of("A"), Instant.now(), Map.of());
    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.get("inbound")).thenReturn(Optional.of(candidate));
    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    when(runtimeDispatchService.dispatchLayover(eq(candidate), any(ServiceTicket.class)))
        .thenAnswer(
            invocation -> {
              committed.set(true);
              return LayoverDispatchResult.success("outbound-renamed");
            });
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            mock(SpawnManager.class),
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);
    ServiceTicket serviceTicket =
        new ServiceTicket(
            UUID.randomUUID().toString(),
            Instant.now(),
            routeId,
            "A",
            0,
            ServiceTicket.TicketMode.OPERATION);
    TrainProperties dispatchedProperties = mock(TrainProperties.class);

    try (MockedStatic<TrainPropertiesStore> trainPropertiesStore =
        mockStatic(TrainPropertiesStore.class)) {
      trainPropertiesStore
          .when(() -> TrainPropertiesStore.get("outbound-renamed"))
          .thenReturn(dispatchedProperties);

      assertTrue(assigner.forceAssign(provider, "inbound", serviceTicket));
    }

    // 交路阶段取库里的 RETURN，而不是票据上写的 OPERATION：说明是提交前读到的。
    verify(dispatchedProperties).addTags("FTA_OP_TRIPS=0");
  }

  /** 一张票处理途中读库出错：重新入队（计一次重试），同一拍的其他票照常处理，异常最后再抛出。 */
  @Test
  void dueTicketThatThrowsIsRequeuedAndOtherTicketsStillRun() {
    UUID lineId = UUID.randomUUID();
    UUID failingRoute = UUID.randomUUID();
    UUID healthyRoute = UUID.randomUUID();
    StorageProvider provider =
        mockProviderForRoutes(lineId, Map.of(failingRoute, "RF", healthyRoute, "RH"), false);
    LineRepository lines = provider.lines();
    Line line = lines.findById(lineId).orElseThrow();
    when(lines.findById(lineId))
        .thenThrow(new StorageException("读库失败"))
        .thenReturn(Optional.of(line));
    SpawnTicket failing = buildTicket(failingRoute, lineId, "RF", 0L);
    SpawnTicket healthy = buildTicket(healthyRoute, lineId, "RH", 1L);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(failing, healthy));
    LayoverRegistry.LayoverCandidate candidate =
        new LayoverRegistry.LayoverCandidate(
            "train-1", "A", NodeId.of("A"), Instant.now(), Map.of());
    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.findCandidates("A")).thenReturn(List.of(candidate));
    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    when(runtimeDispatchService.dispatchLayover(eq(candidate), any(ServiceTicket.class)))
        .thenReturn(LayoverDispatchResult.success("train-1-renamed"));
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(
                Map.of(
                    failingRoute, routeDefinition("OP:L1:RF"),
                    healthyRoute, routeDefinition("OP:L1:RH"))),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);

    try (MockedStatic<TrainPropertiesStore> trainPropertiesStore =
        mockStatic(TrainPropertiesStore.class)) {
      assertThrows(StorageException.class, () -> assigner.tick(provider, Instant.now()));
    }

    ArgumentCaptor<SpawnTicket> requeued = ArgumentCaptor.forClass(SpawnTicket.class);
    verify(spawnManager).requeue(requeued.capture());
    SpawnTicket first = requeued.getValue().id().equals(failing.id()) ? failing : healthy;
    SpawnTicket second = first == failing ? healthy : failing;
    assertEquals(first.id(), requeued.getValue().id());
    assertEquals(1, requeued.getValue().attempts());
    assertEquals(Optional.of("exception:StorageException"), requeued.getValue().lastError());
    verify(spawnManager).complete(second);
    verify(spawnManager, never()).complete(first);
  }

  /** 运行库版本不匹配之类的 LinkageError 同样不能让已取出的票丢掉。 */
  @Test
  void dueTicketThatThrowsLinkageErrorIsRequeued() {
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, false);
    LineRepository lines = provider.lines();
    when(lines.findById(any())).thenThrow(new NoClassDefFoundError("com/example/Missing"));
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            mockRuntimeDispatchServiceAllowingSmartAdmission(),
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            mock(LayoverRegistry.class),
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assertThrows(NoClassDefFoundError.class, () -> assigner.tick(provider, Instant.now()));

    ArgumentCaptor<SpawnTicket> requeued = ArgumentCaptor.forClass(SpawnTicket.class);
    verify(spawnManager).requeue(requeued.capture());
    assertEquals(ticket.id(), requeued.getValue().id());
    assertEquals(Optional.of("exception:NoClassDefFoundError"), requeued.getValue().lastError());
  }

  /** 排序与车库仲裁读库出错：这一批票都还没处理，原样放回队列且不计重试。 */
  @Test
  void dueTicketsAreReturnedWhenOrderingFails() {
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, false);
    RouteRepository routes = provider.routes();
    when(routes.findById(routeId)).thenThrow(new StorageException("读库失败"));
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            mockRuntimeDispatchServiceAllowingSmartAdmission(),
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            mock(LayoverRegistry.class),
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assertThrows(StorageException.class, () -> assigner.tick(provider, Instant.now()));

    ArgumentCaptor<SpawnTicket> requeued = ArgumentCaptor.forClass(SpawnTicket.class);
    verify(spawnManager).requeue(requeued.capture());
    assertEquals(ticket.id(), requeued.getValue().id());
    assertEquals(0, requeued.getValue().attempts());
    verify(spawnManager, never()).complete(any());
  }

  /** 让 {@code provider} 在 {@code committed} 置位后，交路与线路读库一律抛错。 */
  private static AtomicBoolean failStorageAfterCommit(StorageProvider provider) {
    AtomicBoolean committed = new AtomicBoolean();
    RouteRepository routes = provider.routes();
    LineRepository lines = provider.lines();
    when(provider.routes())
        .thenAnswer(
            invocation -> {
              if (committed.get()) {
                throw new StorageException("提交后读库失败");
              }
              return routes;
            });
    when(provider.lines())
        .thenAnswer(
            invocation -> {
              if (committed.get()) {
                throw new StorageException("提交后读库失败");
              }
              return lines;
            });
    return committed;
  }

  /** 折返复用不生成实体，不占 {@code max-spawn-per-tick} 的名额：名额为 1 时两张折返票也都要当拍试到。 */
  @Test
  void layoverTicketsDoNotUseTheSpawnBudget() {
    UUID lineId = UUID.randomUUID();
    UUID firstRouteId = UUID.randomUUID();
    UUID secondRouteId = UUID.randomUUID();
    SpawnTicket firstTicket = buildTicket(firstRouteId, lineId, "R1", 0L);
    SpawnTicket secondTicket = buildTicket(secondRouteId, lineId, "R2", 1L);
    StorageProvider provider =
        mockProviderForRoutes(lineId, Map.of(firstRouteId, "R1", secondRouteId, "R2"), false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    Instant now = Instant.parse("2026-02-01T00:00:00Z");
    when(spawnManager.pollDueTickets(eq(provider), eq(now)))
        .thenReturn(List.of(firstTicket, secondTicket));

    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.findCandidates("A")).thenReturn(List.of());

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(
                Map.of(
                    firstRouteId,
                    routeDefinition("OP:L1:R1"),
                    secondRouteId,
                    routeDefinition("OP:L1:R2"))),
            mock(RuntimeDispatchService.class),
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assigner.tick(provider, now);

    verify(spawnManager, never()).requeue(any());
    assertEquals(
        Set.of(firstTicket.id(), secondTicket.id()),
        assigner.snapshotPendingTickets().stream()
            .map(SpawnTicket::id)
            .collect(java.util.stream.Collectors.toSet()),
        "两张折返票都不生成实体，名额为 1 也都要当拍试到");
  }

  @Test
  void tickKeepsLayoverPendingWhenSpawnControlLineCapIsFull() {
    UUID lineId = UUID.randomUUID();
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId, lineId, "R1", 0L);
    StorageProvider provider =
        mockProviderForRoutes(
            lineId, Map.of(routeId, "R1"), false, Map.of(LineSpawnMetadata.KEY_MAX_TRAINS, 1));
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));

    LayoverRegistry.LayoverCandidate candidate =
        new LayoverRegistry.LayoverCandidate(
            "train-1", "A", NodeId.of("A"), Instant.now(), Map.of());
    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.findCandidates("A")).thenReturn(List.of(candidate));

    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    when(runtimeDispatchService.snapshotProgressEntries())
        .thenReturn(congestedProgressEntries(routeId, "OP:L1:R1"));

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assigner.tick(provider, Instant.now());

    verify(runtimeDispatchService, never())
        .dispatchLayover(eq(candidate), any(ServiceTicket.class));
    assertEquals(1, assigner.snapshotPendingTickets().size(), "超出容量时应等待后续复用窗口");
  }

  @Test
  void tickRequeueIncrementsDiagnostics() {
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));

    RouteDefinitionCache routeDefinitions = mock(RouteDefinitionCache.class);
    when(routeDefinitions.findById(routeId)).thenReturn(Optional.empty());

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            routeDefinitions,
            mock(RuntimeDispatchService.class),
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            mock(LayoverRegistry.class),
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assigner.tick(provider, Instant.now());

    assertEquals(0L, assigner.snapshotDiagnostics().success());
    assertEquals(1L, assigner.snapshotDiagnostics().retries());
    assertEquals(
        1L, assigner.snapshotDiagnostics().requeueByError().getOrDefault("route-not-found", 0L));
  }

  @Test
  void tickTriesNextReadyLayoverCandidateWhenFirstCandidateBlocked() {
    UUID lineId = UUID.randomUUID();
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId, lineId, "R1", 0L);
    StorageProvider provider = mockProviderForRoutes(lineId, Map.of(routeId, "R1"), false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));

    LayoverRegistry.LayoverCandidate first =
        new LayoverRegistry.LayoverCandidate(
            "train-1", "A", NodeId.of("A"), Instant.now(), Map.of());
    LayoverRegistry.LayoverCandidate second =
        new LayoverRegistry.LayoverCandidate(
            "train-2", "A", NodeId.of("A"), Instant.now(), Map.of());
    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.findCandidates("A")).thenReturn(List.of(first, second));

    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    when(runtimeDispatchService.dispatchLayover(eq(first), any(ServiceTicket.class)))
        .thenReturn(LayoverDispatchResult.failed(first.trainName(), "blocked"));
    when(runtimeDispatchService.dispatchLayover(eq(second), any(ServiceTicket.class)))
        .thenReturn(LayoverDispatchResult.success(second.trainName()));

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(Map.of(routeId, routeDefinition("OP:L1:R1"))),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assigner.tick(provider, Instant.now());

    verify(runtimeDispatchService).dispatchLayover(eq(first), any(ServiceTicket.class));
    verify(runtimeDispatchService).dispatchLayover(eq(second), any(ServiceTicket.class));
    verify(spawnManager).complete(ticket);
    assertEquals(1L, assigner.snapshotDiagnostics().success());
  }

  @Test
  void tickStopsTryingCandidatesWhenFailedDispatchLeavesActiveAttempt() {
    UUID lineId = UUID.randomUUID();
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId, lineId, "R1", 0L);
    StorageProvider provider = mockProviderForRoutes(lineId, Map.of(routeId, "R1"), false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));
    Instant now = Instant.now();
    LayoverRegistry layoverRegistry = new LayoverRegistry();
    layoverRegistry.register("train-1", "A", NodeId.of("A"), now.minusSeconds(2), Map.of());
    layoverRegistry.register("train-2", "A", NodeId.of("A"), now.minusSeconds(1), Map.of());
    LayoverRegistry.LayoverCandidate first = layoverRegistry.get("train-1").orElseThrow();
    LayoverRegistry.LayoverCandidate second = layoverRegistry.get("train-2").orElseThrow();

    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    when(runtimeDispatchService.dispatchLayover(any(), any(ServiceTicket.class)))
        .thenAnswer(
            invocation -> {
              LayoverRegistry.LayoverCandidate candidate = invocation.getArgument(0);
              ServiceTicket serviceTicket = invocation.getArgument(1);
              if (candidate.trainName().equals(first.trainName())) {
                layoverRegistry
                    .claimDispatch(
                        candidate.trainName(),
                        serviceTicket.ticketId(),
                        "train-1-outbound",
                        Instant.now())
                    .orElseThrow();
                return LayoverDispatchResult.failed(
                    candidate.trainName(), "handoff-commit-pending");
              }
              return LayoverDispatchResult.success(candidate.trainName());
            });

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(Map.of(routeId, routeDefinition("OP:L1:R1"))),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assigner.tick(provider, now);

    verify(runtimeDispatchService).dispatchLayover(eq(first), any(ServiceTicket.class));
    verify(runtimeDispatchService, never()).dispatchLayover(eq(second), any(ServiceTicket.class));
    assertEquals(
        "train-1",
        layoverRegistry.findDispatchAttemptOwner(ticket.id().toString()).orElseThrow().trainName());
    assertEquals(List.of(ticket), assigner.snapshotPendingTickets());
  }

  @Test
  void tickRetriesExistingAttemptOwnerInsteadOfEarlierFifoCandidate() {
    UUID lineId = UUID.randomUUID();
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId, lineId, "R1", 0L);
    StorageProvider provider = mockProviderForRoutes(lineId, Map.of(routeId, "R1"), false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));
    Instant now = Instant.now();
    LayoverRegistry layoverRegistry = new LayoverRegistry();
    layoverRegistry.register("fifo-first", "A", NodeId.of("A"), now.minusSeconds(2), Map.of());
    layoverRegistry.register("attempt-owner", "A", NodeId.of("A"), now.minusSeconds(1), Map.of());
    LayoverRegistry.LayoverCandidate fifoFirst = layoverRegistry.get("fifo-first").orElseThrow();
    layoverRegistry
        .claimDispatch(
            "attempt-owner", ticket.id().toString(), "attempt-owner-outbound", Instant.now())
        .orElseThrow();
    LayoverRegistry.LayoverCandidate attemptOwner =
        layoverRegistry.findDispatchAttemptOwner(ticket.id().toString()).orElseThrow();

    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    when(runtimeDispatchService.dispatchLayover(eq(attemptOwner), any(ServiceTicket.class)))
        .thenReturn(
            LayoverDispatchResult.failed(attemptOwner.trainName(), "handoff-commit-pending"));

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(Map.of(routeId, routeDefinition("OP:L1:R1"))),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assigner.tick(provider, now);

    verify(runtimeDispatchService).dispatchLayover(eq(attemptOwner), any(ServiceTicket.class));
    verify(runtimeDispatchService, never())
        .dispatchLayover(eq(fifoFirst), any(ServiceTicket.class));
    assertEquals(List.of(ticket), assigner.snapshotPendingTickets());
  }

  @Test
  void onLayoverRegisteredRotatesPendingRoutesWithinSameLineAndTerminal() {
    UUID lineId = UUID.randomUUID();
    UUID route1Id = UUID.randomUUID();
    UUID route2Id = UUID.randomUUID();
    SpawnTicket route1Ticket = buildTicket(route1Id, lineId, "R1", 0L);
    SpawnTicket route2Ticket = buildTicket(route2Id, lineId, "R2", 1L);
    StorageProvider provider =
        mockProviderForRoutes(lineId, Map.of(route1Id, "R1", route2Id, "R2"), false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any()))
        .thenReturn(List.of(route1Ticket, route2Ticket));

    LayoverRegistry.LayoverCandidate candidate =
        new LayoverRegistry.LayoverCandidate(
            "train-1", "A", NodeId.of("A"), Instant.now(), Map.of());
    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.findCandidates("A"))
        .thenReturn(List.of()) // tick: route1 入 pending
        .thenReturn(List.of()) // tick: route2 入 pending
        .thenReturn(List.of(candidate)) // 回调1: 第一次尝试
        .thenReturn(List.of(candidate)) // 回调1: 第二次尝试
        .thenReturn(List.of(candidate)) // 回调2: 第一次尝试（应轮转到 R2）
        .thenReturn(List.of(candidate)); // 回调2: 第二次尝试

    RuntimeDispatchService runtimeDispatchService = mock(RuntimeDispatchService.class);
    when(runtimeDispatchService.dispatchLayover(eq(candidate), any(ServiceTicket.class)))
        .thenReturn(LayoverDispatchResult.failed(candidate.trainName(), "blocked"));

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(
                Map.of(
                    route1Id, routeDefinition("OP:L1:R1"),
                    route2Id, routeDefinition("OP:L1:R2"))),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            2,
            10);

    assigner.tick(provider, Instant.now());
    assertEquals(2, assigner.snapshotPendingTickets().size(), "两张票据应进入 pending");

    assigner.onLayoverRegistered(candidate);
    assigner.onLayoverRegistered(candidate);

    ArgumentCaptor<ServiceTicket> ticketCaptor = ArgumentCaptor.forClass(ServiceTicket.class);
    verify(runtimeDispatchService, times(4)).dispatchLayover(eq(candidate), ticketCaptor.capture());
    List<ServiceTicket> attempted = ticketCaptor.getAllValues();
    assertEquals(route1Id, attempted.get(0).routeId(), "第一轮应先尝试 R1");
    assertEquals(route2Id, attempted.get(1).routeId(), "第一轮第二次应尝试 R2");
    assertEquals(route2Id, attempted.get(2).routeId(), "第二轮应从 R2 开始（轮转）");
    assertEquals(route1Id, attempted.get(3).routeId(), "第二轮第二次应回到 R1");
    assertTrue(assigner.snapshotPendingTickets().size() >= 2, "派发失败后 pending 不应被误删");
  }

  @Test
  void tickRotatesImmediateLayoverDispatchOrderWithinSameLineAndTerminal() {
    UUID lineId = UUID.randomUUID();
    UUID route1Id = UUID.randomUUID();
    UUID route2Id = UUID.randomUUID();
    SpawnTicket route1TicketA = buildTicket(route1Id, lineId, "R1", 0L);
    SpawnTicket route2TicketA = buildTicket(route2Id, lineId, "R2", 1L);
    SpawnTicket route1TicketB = buildTicket(route1Id, lineId, "R1", 2L);
    SpawnTicket route2TicketB = buildTicket(route2Id, lineId, "R2", 3L);
    StorageProvider provider =
        mockProviderForRoutes(lineId, Map.of(route1Id, "R1", route2Id, "R2"), false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any()))
        .thenReturn(List.of(route1TicketA, route2TicketA))
        .thenReturn(List.of(route1TicketB, route2TicketB));

    LayoverRegistry.LayoverCandidate candidate =
        new LayoverRegistry.LayoverCandidate(
            "train-1", "A", NodeId.of("A"), Instant.now(), Map.of());
    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.findCandidates("A"))
        .thenReturn(List.of(candidate))
        .thenReturn(List.of(candidate))
        .thenReturn(List.of(candidate))
        .thenReturn(List.of(candidate));

    RuntimeDispatchService runtimeDispatchService = mock(RuntimeDispatchService.class);
    when(runtimeDispatchService.dispatchLayover(eq(candidate), any(ServiceTicket.class)))
        .thenReturn(LayoverDispatchResult.success(candidate.trainName()));

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(
                Map.of(
                    route1Id, routeDefinition("OP:L1:R1"),
                    route2Id, routeDefinition("OP:L1:R2"))),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            2,
            10);

    assigner.tick(provider, Instant.now());
    assigner.tick(provider, Instant.now().plusSeconds(1));

    ArgumentCaptor<ServiceTicket> ticketCaptor = ArgumentCaptor.forClass(ServiceTicket.class);
    verify(runtimeDispatchService, times(4)).dispatchLayover(eq(candidate), ticketCaptor.capture());
    List<ServiceTicket> attempted = ticketCaptor.getAllValues();
    assertEquals(route1Id, attempted.get(0).routeId(), "第一轮应先尝试 R1");
    assertEquals(route2Id, attempted.get(1).routeId(), "第一轮第二次应尝试 R2");
    assertEquals(route2Id, attempted.get(2).routeId(), "第二轮应从 R2 开始（轮转）");
    assertEquals(route1Id, attempted.get(3).routeId(), "第二轮第二次应回到 R1");
  }

  @Test
  void onLayoverRegisteredMatchesPendingTerminalByStationKeyForDynamicPlaceholder() {
    UUID lineId = UUID.randomUUID();
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId, lineId, "R1", 0L);
    StorageProvider provider = mockProviderForRoutes(lineId, Map.of(routeId, "R1"), false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));

    LayoverRegistry.LayoverCandidate candidate =
        new LayoverRegistry.LayoverCandidate(
            "train-1", "surc:s:ppk:2", NodeId.of("SURC:S:PPK:2"), Instant.now(), Map.of());
    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.findCandidates("SURC:S:PPK:1"))
        .thenReturn(List.of()) // tick: 首次进入 pending
        .thenReturn(List.of(candidate)); // onLayoverRegistered: 触发 pending 派发

    RuntimeDispatchService runtimeDispatchService = mock(RuntimeDispatchService.class);
    when(runtimeDispatchService.dispatchLayover(eq(candidate), any(ServiceTicket.class)))
        .thenReturn(LayoverDispatchResult.success(candidate.trainName()));

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(Map.of(routeId, routeDefinition("SURC:MT:R1", "SURC:S:PPK:1"))),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assigner.tick(provider, Instant.now());
    assertEquals(1, assigner.snapshotPendingTickets().size(), "首次应进入 pending");

    assigner.onLayoverRegistered(candidate);

    verify(runtimeDispatchService).dispatchLayover(eq(candidate), any(ServiceTicket.class));
    verify(spawnManager).complete(ticket);
    assertEquals(0, assigner.snapshotPendingTickets().size(), "匹配成功后应从 pending 移除");
  }

  @Test
  void tickCompletesPendingTicketWhenRouteDefinitionDisappears() {
    UUID lineId = UUID.randomUUID();
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId, lineId, "R1", 0L);
    StorageProvider provider = mockProviderForRoutes(lineId, Map.of(routeId, "R1"), false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any()))
        .thenReturn(List.of(ticket))
        .thenReturn(List.of());

    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.findCandidates("A")).thenReturn(List.of());

    RouteDefinitionCache routeDefinitions = mock(RouteDefinitionCache.class);
    when(routeDefinitions.findById(routeId))
        .thenReturn(Optional.of(routeDefinition("OP:L1:R1")))
        .thenReturn(Optional.empty());

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            routeDefinitions,
            mock(RuntimeDispatchService.class),
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);

    Instant t0 = Instant.now();
    assigner.tick(provider, t0);
    assertEquals(1, assigner.snapshotPendingTickets().size(), "首轮应进入 pending");

    assigner.tick(provider, t0.plusSeconds(1));
    assertEquals(0, assigner.snapshotPendingTickets().size(), "route 丢失后应从 pending 清理");
    verify(spawnManager).complete(ticket);
  }

  @Test
  void tickPreservesDispatchAttemptAcrossHardExpiryAndMissingRouteDefinition() {
    UUID lineId = UUID.randomUUID();
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId, lineId, "R1", 0L);
    StorageProvider provider = mockProviderForRoutes(lineId, Map.of(routeId, "R1"), false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any()))
        .thenReturn(List.of(ticket))
        .thenReturn(List.of());
    RouteDefinitionCache routeDefinitions = mock(RouteDefinitionCache.class);
    when(routeDefinitions.findById(routeId))
        .thenReturn(Optional.of(routeDefinition("OP:L1:R1")))
        .thenReturn(Optional.empty());
    LayoverRegistry layoverRegistry = new LayoverRegistry();
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            routeDefinitions,
            mock(RuntimeDispatchService.class),
            mockConfigManager(0.0, Duration.ofSeconds(600)),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);
    Instant t0 = Instant.parse("2026-02-01T00:00:00Z");
    assigner.tick(provider, t0);
    layoverRegistry.register("inbound", "A", NodeId.of("A"), t0, Map.of());
    layoverRegistry
        .claimDispatch("inbound", ticket.id().toString(), "outbound", Instant.now())
        .orElseThrow();

    assigner.tick(provider, t0.plusSeconds(601));

    assertEquals(List.of(ticket), assigner.snapshotPendingTickets());
    verify(spawnManager, never()).complete(any());
  }

  @Test
  void maxRetryCannotCompletePendingTicketOwnedByDispatchAttempt() {
    UUID lineId = UUID.randomUUID();
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId, lineId, "R1", 0L);
    StorageProvider provider = mockProviderForRoutes(lineId, Map.of(routeId, "R1"), false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));
    LayoverRegistry layoverRegistry = new LayoverRegistry();
    RuntimeDispatchService runtimeDispatchService = mock(RuntimeDispatchService.class);
    when(runtimeDispatchService.dispatchLayover(any(), any(ServiceTicket.class)))
        .thenReturn(LayoverDispatchResult.failed("inbound", "handoff-commit-pending"));
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            1);
    Instant t0 = Instant.parse("2026-02-01T00:00:00Z");
    assigner.tick(provider, t0);
    layoverRegistry.register("inbound", "A", NodeId.of("A"), t0, Map.of());
    layoverRegistry
        .claimDispatch("inbound", ticket.id().toString(), "outbound", Instant.now())
        .orElseThrow();
    when(provider.routes().findById(routeId)).thenReturn(Optional.empty());

    assigner.tick(provider, t0.plusSeconds(1));

    assertEquals(List.of(ticket), assigner.snapshotPendingTickets());
    verify(spawnManager, never()).complete(any());
  }

  /**
   * 认领了折返事务的车被时刻表从交路上解下（晚点上限）：票据随之到期，原车也过不了票据过滤，这张票再也完成不了。
   * 必须放弃事务——释放认领、按作废结掉票据，车留在待命池交给回收；否则认领永远挡着作废、回收与滞留销毁，车占着终点站台不动。
   */
  @Test
  void expiredTicketWhoseOwnerCanNoLongerTakeItAbandonsTheDispatchAttempt() {
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any()))
        .thenReturn(List.of(ticket))
        .thenReturn(List.of());
    LayoverRegistry layoverRegistry = new LayoverRegistry();
    RuntimeDispatchService runtimeDispatchService = mock(RuntimeDispatchService.class);
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);
    Instant t0 = Instant.parse("2026-02-01T00:00:00Z");
    assigner.setTicketExpiry(t -> Optional.of(t0.plusSeconds(300)));
    assigner.tick(provider, t0);
    layoverRegistry.register("inbound", "A", NodeId.of("A"), t0, Map.of());
    layoverRegistry.claimDispatch("inbound", ticket.id().toString(), "outbound", t0).orElseThrow();
    assigner.setTicketOwnership((t, trainName) -> !trainName.equals("inbound"));
    assigner.setLayoverCandidateFilter((t, trainName) -> !trainName.equals("inbound"));

    assigner.tick(provider, t0.plusSeconds(299));
    assertTrue(layoverRegistry.hasDispatchAttemptForTicket(ticket.id().toString()));
    verify(spawnManager, never()).complete(any());

    assigner.tick(provider, t0.plusSeconds(300));

    verify(spawnManager).complete(ticket);
    assertTrue(assigner.snapshotPendingTickets().isEmpty());
    assertFalse(layoverRegistry.hasDispatchAttemptForTicket(ticket.id().toString()));
    assertTrue(layoverRegistry.get("inbound").isPresent(), "车留在待命池，交给回收");
    verify(runtimeDispatchService, never()).dispatchLayover(any(), any(ServiceTicket.class));
  }

  /** 票据到期时原车只是被驾乘接车或联挂暂时扣着（票据过滤拒绝），交路仍归它：扣车放开后照样能重试，保留认领与票据。 */
  @Test
  void expiredTicketKeepsDispatchAttemptWhileOwnerIsOnlyTemporarilyHeld() {
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any()))
        .thenReturn(List.of(ticket))
        .thenReturn(List.of());
    LayoverRegistry layoverRegistry = new LayoverRegistry();
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            mock(RuntimeDispatchService.class),
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);
    Instant t0 = Instant.parse("2026-02-01T00:00:00Z");
    assigner.setTicketExpiry(t -> Optional.of(t0.plusSeconds(300)));
    assigner.tick(provider, t0);
    layoverRegistry.register("inbound", "A", NodeId.of("A"), t0, Map.of());
    layoverRegistry.claimDispatch("inbound", ticket.id().toString(), "outbound", t0).orElseThrow();
    assigner.setLayoverCandidateFilter((t, trainName) -> !trainName.equals("inbound"));

    assigner.tick(provider, t0.plusSeconds(300));

    assertEquals(List.of(ticket), assigner.snapshotPendingTickets());
    assertTrue(layoverRegistry.hasDispatchAttemptForTicket(ticket.id().toString()));
    verify(spawnManager, never()).complete(any());
  }

  /** 票据到期但原车仍能接这张票：交接做了一半，只能由同一张票重试完成，照旧保留认领与票据。 */
  @Test
  void expiredTicketKeepsDispatchAttemptWhileOwnerCanStillTakeIt() {
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any()))
        .thenReturn(List.of(ticket))
        .thenReturn(List.of());
    LayoverRegistry layoverRegistry = new LayoverRegistry();
    RuntimeDispatchService runtimeDispatchService = mock(RuntimeDispatchService.class);
    when(runtimeDispatchService.dispatchLayover(any(), any(ServiceTicket.class)))
        .thenReturn(LayoverDispatchResult.failed("inbound", "handoff-commit-pending"));
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);
    Instant t0 = Instant.parse("2026-02-01T00:00:00Z");
    assigner.setTicketExpiry(t -> Optional.of(t0.plusSeconds(300)));
    assigner.tick(provider, t0);
    layoverRegistry.register("inbound", "A", NodeId.of("A"), t0, Map.of());
    layoverRegistry.claimDispatch("inbound", ticket.id().toString(), "outbound", t0).orElseThrow();

    assigner.tick(provider, t0.plusSeconds(300));

    assertEquals(List.of(ticket), assigner.snapshotPendingTickets());
    assertTrue(layoverRegistry.hasDispatchAttemptForTicket(ticket.id().toString()));
    verify(spawnManager, never()).complete(any());
  }

  private static SpawnTicket buildTicket(UUID routeId) {
    return buildTicket(routeId, UUID.randomUUID(), "R1", 0L);
  }

  private static SpawnTicket buildTicket(
      UUID routeId, UUID lineId, String routeCode, long sequence) {
    SpawnService service =
        new SpawnService(
            new SpawnServiceKey(routeId),
            UUID.randomUUID(),
            "COMP",
            UUID.randomUUID(),
            "OP",
            lineId,
            "L1",
            routeId,
            routeCode,
            Duration.ofSeconds(60),
            "SURN:D:DEPOT:1");
    Instant now = Instant.now();
    return new SpawnTicket(
        UUID.randomUUID(), service, now, now, 0, sequence, Optional.empty(), Optional.empty());
  }

  private static StorageProvider mockProvider(UUID routeId, boolean withCret) {
    return mockProviderForRoutes(UUID.randomUUID(), Map.of(routeId, "R1"), withCret);
  }

  private static StorageProvider mockProviderForRoutes(
      UUID lineId, Map<UUID, String> routes, boolean withCret) {
    return mockProviderForRoutes(lineId, routes, withCret, Map.of());
  }

  private static StorageProvider mockProviderForRoutes(
      UUID lineId, Map<UUID, String> routes, boolean withCret, Map<String, Object> lineMetadata) {
    return mockProviderForRoutes(
        lineId, routes, withCret ? routes.keySet() : Set.of(), lineMetadata);
  }

  /** 同一条线上有的 route 从车库始发（首站 CRET）、有的从折返站起步。 */
  private static StorageProvider mockProviderForRoutes(
      UUID lineId,
      Map<UUID, String> routes,
      Set<UUID> cretRoutes,
      Map<String, Object> lineMetadata) {
    StorageProvider provider = mock(StorageProvider.class);
    LineRepository lineRepository = mock(LineRepository.class);
    RouteRepository routeRepository = mock(RouteRepository.class);
    RouteStopRepository stopRepository = mock(RouteStopRepository.class);
    when(provider.lines()).thenReturn(lineRepository);
    when(provider.routes()).thenReturn(routeRepository);
    when(provider.routeStops()).thenReturn(stopRepository);

    Line line =
        new Line(
            lineId,
            "L1",
            UUID.randomUUID(),
            "Line",
            Optional.empty(),
            LineServiceType.METRO,
            Optional.empty(),
            LineStatus.ACTIVE,
            Optional.of(60),
            lineMetadata,
            Instant.now(),
            Instant.now());
    when(lineRepository.findById(lineId)).thenReturn(Optional.of(line));

    for (Map.Entry<UUID, String> entry : routes.entrySet()) {
      UUID routeId = entry.getKey();
      String routeCode = entry.getValue();
      Route route =
          new Route(
              routeId,
              routeCode,
              lineId,
              "Route",
              Optional.empty(),
              RoutePatternType.LOCAL,
              RouteOperationType.OPERATION,
              Optional.empty(),
              Optional.empty(),
              Map.of(),
              Instant.now(),
              Instant.now());
      when(routeRepository.findById(routeId)).thenReturn(Optional.of(route));

      RouteStop first =
          new RouteStop(
              routeId,
              0,
              Optional.empty(),
              Optional.of("A"),
              Optional.empty(),
              RouteStopPassType.STOP,
              cretRoutes.contains(routeId) ? Optional.of("CRET SURN:D:DEPOT:1") : Optional.empty());
      RouteStop second =
          new RouteStop(
              routeId,
              1,
              Optional.empty(),
              Optional.of("B"),
              Optional.empty(),
              RouteStopPassType.STOP,
              Optional.empty());
      when(stopRepository.listByRoute(routeId)).thenReturn(List.of(first, second));
    }
    return provider;
  }

  private static StorageProvider mockProviderForRouteOperation(
      UUID lineId,
      UUID routeId,
      String routeCode,
      RouteOperationType operationType,
      String firstNode,
      String secondNode) {
    return mockProviderForRouteOperation(
        lineId, routeId, routeCode, operationType, firstNode, secondNode, Map.of());
  }

  private static StorageProvider mockProviderForRouteOperation(
      UUID lineId,
      UUID routeId,
      String routeCode,
      RouteOperationType operationType,
      String firstNode,
      String secondNode,
      Map<String, Object> lineMetadata) {
    StorageProvider provider = mock(StorageProvider.class);
    LineRepository lineRepository = mock(LineRepository.class);
    RouteRepository routeRepository = mock(RouteRepository.class);
    RouteStopRepository stopRepository = mock(RouteStopRepository.class);
    when(provider.lines()).thenReturn(lineRepository);
    when(provider.routes()).thenReturn(routeRepository);
    when(provider.routeStops()).thenReturn(stopRepository);

    Line line =
        new Line(
            lineId,
            "L1",
            UUID.randomUUID(),
            "Line",
            Optional.empty(),
            LineServiceType.METRO,
            Optional.empty(),
            LineStatus.ACTIVE,
            Optional.of(60),
            lineMetadata,
            Instant.now(),
            Instant.now());
    when(lineRepository.findById(lineId)).thenReturn(Optional.of(line));

    Route route =
        new Route(
            routeId,
            routeCode,
            lineId,
            "Route",
            Optional.empty(),
            RoutePatternType.LOCAL,
            operationType,
            Optional.empty(),
            Optional.empty(),
            Map.of(),
            Instant.now(),
            Instant.now());
    when(routeRepository.findById(routeId)).thenReturn(Optional.of(route));

    RouteStop first =
        new RouteStop(
            routeId,
            0,
            Optional.empty(),
            Optional.of(firstNode),
            Optional.empty(),
            RouteStopPassType.STOP,
            Optional.empty());
    RouteStop second =
        new RouteStop(
            routeId,
            1,
            Optional.empty(),
            Optional.of(secondNode),
            Optional.empty(),
            RouteStopPassType.STOP,
            Optional.empty());
    when(stopRepository.listByRoute(routeId)).thenReturn(List.of(first, second));
    return provider;
  }

  private static StorageProvider mockProviderForOperationAndCreateRoute(
      UUID lineId, UUID operationRouteId, UUID createRouteId) {
    StorageProvider provider = mock(StorageProvider.class);
    LineRepository lineRepository = mock(LineRepository.class);
    RouteRepository routeRepository = mock(RouteRepository.class);
    RouteStopRepository stopRepository = mock(RouteStopRepository.class);
    when(provider.lines()).thenReturn(lineRepository);
    when(provider.routes()).thenReturn(routeRepository);
    when(provider.routeStops()).thenReturn(stopRepository);

    Line line =
        new Line(
            lineId,
            "L1",
            UUID.randomUUID(),
            "Line",
            Optional.empty(),
            LineServiceType.METRO,
            Optional.empty(),
            LineStatus.ACTIVE,
            Optional.of(60),
            Map.of(),
            Instant.now(),
            Instant.now());
    when(lineRepository.findById(lineId)).thenReturn(Optional.of(line));

    Route operationRoute =
        new Route(
            operationRouteId,
            "OP-1",
            lineId,
            "Operation",
            Optional.empty(),
            RoutePatternType.LOCAL,
            RouteOperationType.OPERATION,
            Optional.empty(),
            Optional.empty(),
            Map.of(),
            Instant.now(),
            Instant.now());
    Route createRoute =
        new Route(
            createRouteId,
            "CREATE-1",
            lineId,
            "Create",
            Optional.empty(),
            RoutePatternType.LOCAL,
            RouteOperationType.CREATE,
            Optional.empty(),
            Optional.empty(),
            Map.of(),
            Instant.now(),
            Instant.now());
    when(routeRepository.findById(operationRouteId)).thenReturn(Optional.of(operationRoute));
    when(routeRepository.findById(createRouteId)).thenReturn(Optional.of(createRoute));
    when(routeRepository.listByLine(lineId)).thenReturn(List.of(operationRoute, createRoute));

    RouteStop operationFirst =
        new RouteStop(
            operationRouteId,
            0,
            Optional.empty(),
            Optional.of("A"),
            Optional.empty(),
            RouteStopPassType.STOP,
            Optional.of("CRET SURN:D:DEPOT:1"));
    RouteStop operationSecond =
        new RouteStop(
            operationRouteId,
            1,
            Optional.empty(),
            Optional.of("B"),
            Optional.empty(),
            RouteStopPassType.STOP,
            Optional.empty());
    RouteStop createFirst =
        new RouteStop(
            createRouteId,
            0,
            Optional.empty(),
            Optional.of("A"),
            Optional.empty(),
            RouteStopPassType.STOP,
            Optional.of("CRET SURN:D:DEPOT:2"));
    RouteStop createSecond =
        new RouteStop(
            createRouteId,
            1,
            Optional.empty(),
            Optional.of("B"),
            Optional.empty(),
            RouteStopPassType.STOP,
            Optional.empty());
    when(stopRepository.listByRoute(operationRouteId))
        .thenReturn(List.of(operationFirst, operationSecond));
    when(stopRepository.listByRoute(createRouteId)).thenReturn(List.of(createFirst, createSecond));
    return provider;
  }

  private static StorageProvider mockProviderForRouteWithStationDestination(
      UUID lineId, UUID routeId, UUID stationId, NodeId depotNode, String stationCode) {
    StorageProvider provider = mock(StorageProvider.class);
    LineRepository lineRepository = mock(LineRepository.class);
    RouteRepository routeRepository = mock(RouteRepository.class);
    RouteStopRepository stopRepository = mock(RouteStopRepository.class);
    StationRepository stationRepository = mock(StationRepository.class);
    when(provider.lines()).thenReturn(lineRepository);
    when(provider.routes()).thenReturn(routeRepository);
    when(provider.routeStops()).thenReturn(stopRepository);
    when(provider.stations()).thenReturn(stationRepository);

    UUID operatorId = UUID.randomUUID();
    Instant now = Instant.parse("2026-02-01T00:00:00Z");
    Line line =
        new Line(
            lineId,
            "L1",
            operatorId,
            "Line",
            Optional.empty(),
            LineServiceType.METRO,
            Optional.empty(),
            LineStatus.ACTIVE,
            Optional.of(60),
            Map.of(),
            now,
            now);
    Route route =
        new Route(
            routeId,
            "R1",
            lineId,
            "RouteName",
            Optional.empty(),
            RoutePatternType.LOCAL,
            RouteOperationType.OPERATION,
            Optional.empty(),
            Optional.empty(),
            Map.of(),
            now,
            now);
    Station station =
        new Station(
            stationId,
            stationCode,
            operatorId,
            Optional.of(lineId),
            "Central",
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.of("SURN:S:" + stationCode + ":1"),
            Optional.empty(),
            List.of(),
            Map.of(),
            now,
            now);
    RouteStop first =
        new RouteStop(
            routeId,
            0,
            Optional.empty(),
            Optional.of(depotNode.value()),
            Optional.empty(),
            RouteStopPassType.STOP,
            Optional.of("CRET " + depotNode.value()));
    RouteStop second =
        new RouteStop(
            routeId,
            1,
            Optional.of(stationId),
            Optional.of("SURN:S:" + stationCode + ":1"),
            Optional.empty(),
            RouteStopPassType.TERMINATE,
            Optional.empty());

    when(lineRepository.findById(lineId)).thenReturn(Optional.of(line));
    when(routeRepository.findById(routeId)).thenReturn(Optional.of(route));
    when(stopRepository.listByRoute(routeId)).thenReturn(List.of(first, second));
    when(stationRepository.findById(stationId)).thenReturn(Optional.of(station));
    return provider;
  }

  private static RouteDefinitionCache mockRouteDefinitions(UUID routeId) {
    return mockRouteDefinitions(Map.of(routeId, routeDefinition("OP:L1:R1")));
  }

  private static RouteDefinitionCache mockRouteDefinitions(Map<UUID, RouteDefinition> definitions) {
    RouteDefinitionCache cache = mock(RouteDefinitionCache.class);
    for (Map.Entry<UUID, RouteDefinition> entry : definitions.entrySet()) {
      when(cache.findById(entry.getKey())).thenReturn(Optional.of(entry.getValue()));
    }
    return cache;
  }

  private static RouteDefinition routeDefinition(String routeValue) {
    return routeDefinition(routeValue, "A");
  }

  private static RouteDefinition routeDefinition(String routeValue, String startNode) {
    return new RouteDefinition(
        RouteId.of(routeValue), List.of(NodeId.of(startNode), NodeId.of("B")), Optional.empty());
  }

  private static SimpleRailGraph graphWithSingleEdge(NodeId from, NodeId to) {
    RailNode fromNode =
        new SignRailNode(
            from, NodeType.DEPOT, new Vector(0.0, 64.0, 0.0), Optional.empty(), Optional.empty());
    RailNode toNode =
        new SignRailNode(
            to, NodeType.WAYPOINT, new Vector(10.0, 64.0, 0.0), Optional.empty(), Optional.empty());
    EdgeId edgeId = EdgeId.undirected(from, to);
    RailEdge edge = new RailEdge(edgeId, from, to, 10, 8.0, true, Optional.empty());
    return new SimpleRailGraph(Map.of(from, fromNode, to, toNode), Map.of(edgeId, edge), Set.of());
  }

  private static SimpleRailGraph graphWithDepotLinearPath(List<NodeId> nodes) {
    java.util.Map<NodeId, RailNode> railNodes = new java.util.LinkedHashMap<>();
    java.util.Map<EdgeId, RailEdge> edges = new java.util.LinkedHashMap<>();
    for (int i = 0; i < nodes.size(); i++) {
      NodeId node = nodes.get(i);
      NodeType type = i == 0 ? NodeType.DEPOT : NodeType.WAYPOINT;
      railNodes.put(
          node,
          new SignRailNode(
              node, type, new Vector(i * 10.0, 64.0, 0.0), Optional.empty(), Optional.empty()));
    }
    for (int i = 0; i + 1 < nodes.size(); i++) {
      NodeId from = nodes.get(i);
      NodeId to = nodes.get(i + 1);
      EdgeId edgeId = EdgeId.undirected(from, to);
      edges.put(edgeId, new RailEdge(edgeId, from, to, 10, 8.0, true, Optional.empty()));
    }
    return new SimpleRailGraph(railNodes, edges, Set.of());
  }

  private static SimpleTicketAssigner createDepotGateAssigner(
      StorageProvider provider,
      UUID routeId,
      NodeId depotNode,
      SimpleRailGraph graph,
      RouteDefinition route,
      OccupancyResource blockedResource,
      DepotSpawner depotSpawner) {
    return createDepotGateAssigner(
        provider, routeId, depotNode, graph, route, blockedResource, depotSpawner, message -> {});
  }

  private static SimpleTicketAssigner createDepotGateAssigner(
      StorageProvider provider,
      UUID routeId,
      NodeId depotNode,
      SimpleRailGraph graph,
      RouteDefinition route,
      OccupancyResource blockedResource,
      DepotSpawner depotSpawner,
      java.util.function.Consumer<String> debugLogger) {
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any()))
        .thenReturn(List.of(buildTicket(routeId)));
    when(spawnManager.snapshotQueue()).thenReturn(List.of());
    return createDepotGateAssigner(
        provider,
        spawnManager,
        Map.of(routeId, route),
        depotNode,
        graph,
        blockedResource,
        depotSpawner,
        mock(LayoverRegistry.class),
        debugLogger);
  }

  /** 车库出库口被 {@code blockedResource} 挡住的分配器；到期票据、route 定义与折返池由调用方给。 */
  private static SimpleTicketAssigner createDepotGateAssigner(
      StorageProvider provider,
      SpawnManager spawnManager,
      Map<UUID, RouteDefinition> routes,
      NodeId depotNode,
      SimpleRailGraph graph,
      OccupancyResource blockedResource,
      DepotSpawner depotSpawner,
      LayoverRegistry layoverRegistry,
      java.util.function.Consumer<String> debugLogger) {
    return createDepotGateAssigner(
        provider,
        spawnManager,
        routes,
        depotNode,
        graph,
        blockedResource,
        depotSpawner,
        layoverRegistry,
        debugLogger,
        null);
  }

  /**
   * 同上；{@code queryGraph} 不为空时是叠加了运维覆盖的运行时查询图（{@link RailGraphService#runtimeQueryGraph}），为空时没有覆盖。
   */
  private static SimpleTicketAssigner createDepotGateAssigner(
      StorageProvider provider,
      SpawnManager spawnManager,
      Map<UUID, RouteDefinition> routes,
      NodeId depotNode,
      SimpleRailGraph graph,
      OccupancyResource blockedResource,
      DepotSpawner depotSpawner,
      LayoverRegistry layoverRegistry,
      java.util.function.Consumer<String> debugLogger,
      RailGraph queryGraph) {
    UUID worldId = UUID.randomUUID();
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getSnapshot(worldId))
        .thenReturn(Optional.of(new RailGraphService.RailGraphSnapshot(graph, Instant.now())));
    if (queryGraph != null) {
      when(railGraphService.runtimeQueryGraph(eq(worldId), any(Instant.class)))
          .thenReturn(Optional.of(queryGraph));
    }
    SignNodeRegistry signNodeRegistry = registryWithDepot(worldId, depotNode);

    PreviewOccupancyManager occupancyManager = mock(PreviewOccupancyManager.class);
    when(occupancyManager.snapshotClaims()).thenReturn(List.of());
    when(occupancyManager.canEnterPreview(any(OccupancyRequest.class)))
        .thenAnswer(
            inv -> {
              OccupancyRequest request = inv.getArgument(0);
              boolean blocked = request.resourceList().contains(blockedResource);
              if (!blocked) {
                return new OccupancyDecision(true, request.now(), SignalAspect.PROCEED, List.of());
              }
              OccupancyClaim blocker =
                  new OccupancyClaim(
                      blockedResource,
                      "busy-train",
                      Optional.empty(),
                      request.now(),
                      Duration.ZERO,
                      Optional.empty());
              return new OccupancyDecision(
                  false, request.now(), SignalAspect.STOP, List.of(blocker));
            });

    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();

    return new SimpleTicketAssigner(
        spawnManager,
        depotSpawner,
        occupancyManager,
        railGraphService,
        mockRouteDefinitions(routes),
        runtimeDispatchService,
        mockConfigManager(),
        signNodeRegistry,
        layoverRegistry,
        debugLogger,
        Duration.ofSeconds(1),
        1,
        10);
  }

  /** 车库 → 道岔 SW → 主线 B：出库要占道岔冲突 {@code switcher:SW}。 */
  private static SimpleRailGraph graphDepotThroughSwitcher(NodeId depotNode) {
    NodeId switcherNode = NodeId.of("SW");
    NodeId mainNode = NodeId.of("B");
    EdgeId depotSwitcher = EdgeId.undirected(depotNode, switcherNode);
    EdgeId switcherMain = EdgeId.undirected(switcherNode, mainNode);
    return new SimpleRailGraph(
        Map.of(
            depotNode,
            new SignRailNode(
                depotNode,
                NodeType.DEPOT,
                new Vector(-10.0, 64.0, 0.0),
                Optional.empty(),
                Optional.empty()),
            switcherNode,
            new SignRailNode(
                switcherNode,
                NodeType.SWITCHER,
                new Vector(0.0, 64.0, 0.0),
                Optional.empty(),
                Optional.empty()),
            mainNode,
            new SignRailNode(
                mainNode,
                NodeType.WAYPOINT,
                new Vector(10.0, 64.0, 0.0),
                Optional.empty(),
                Optional.empty())),
        Map.of(
            depotSwitcher,
            new RailEdge(depotSwitcher, depotNode, switcherNode, 10, 8.0, true, Optional.empty()),
            switcherMain,
            new RailEdge(switcherMain, switcherNode, mainNode, 10, 8.0, true, Optional.empty())),
        Set.of());
  }

  private static RuntimeDispatchService mockRuntimeDispatchServiceAllowingSmartAdmission() {
    RuntimeDispatchService runtimeDispatchService = mock(RuntimeDispatchService.class);
    when(runtimeDispatchService.snapshotProgressEntries()).thenReturn(Map.of());
    when(runtimeDispatchService.snapshotEffectiveStartNodes()).thenReturn(Map.of());
    when(runtimeDispatchService.prepareDepotSpawnDynamicAuthority(
            anyString(),
            any(RouteDefinition.class),
            any(),
            anyInt(),
            any(RailGraph.class),
            any(Instant.class)))
        .thenAnswer(
            invocation -> Optional.of(List.copyOf(invocation.<List<NodeId>>getArgument(2))));
    when(runtimeDispatchService.smartDepotAdmissionAllowsSpawn(
            anyString(), any(RailGraph.class), any(OccupancyRequestContext.class)))
        .thenReturn(true);
    when(runtimeDispatchService.captureReadyStartupRecoveryEpoch()).thenReturn(OptionalLong.of(1L));
    when(runtimeDispatchService.isStartupRecoveryEpochReady(anyLong())).thenReturn(true);
    when(runtimeDispatchService.registerExpectedMaterializedSpawn(
            any(RuntimeTrainHandle.class), any(OccupancyRequest.class), anyLong()))
        .thenReturn(true);
    when(runtimeDispatchService.expectedMaterializedSpawnStatus(
            any(RuntimeTrainHandle.class), anyLong()))
        .thenReturn(RuntimeDispatchService.ExpectedMaterializedSpawnStatus.PROMOTED);
    return runtimeDispatchService;
  }

  private static SimpleRailGraph graphWithTwoDepotStarts(
      NodeId depotOne, NodeId depotTwo, NodeId nodeA, NodeId nodeB) {
    RailNode depotOneNode =
        new SignRailNode(
            depotOne,
            NodeType.DEPOT,
            new Vector(-20.0, 64.0, 0.0),
            Optional.empty(),
            Optional.empty());
    RailNode depotTwoNode =
        new SignRailNode(
            depotTwo,
            NodeType.DEPOT,
            new Vector(-10.0, 64.0, 0.0),
            Optional.empty(),
            Optional.empty());
    RailNode a =
        new SignRailNode(
            nodeA,
            NodeType.WAYPOINT,
            new Vector(0.0, 64.0, 0.0),
            Optional.empty(),
            Optional.empty());
    RailNode b =
        new SignRailNode(
            nodeB,
            NodeType.WAYPOINT,
            new Vector(10.0, 64.0, 0.0),
            Optional.empty(),
            Optional.empty());
    EdgeId edgeDepotOneA = EdgeId.undirected(depotOne, nodeA);
    EdgeId edgeDepotTwoA = EdgeId.undirected(depotTwo, nodeA);
    EdgeId edgeAB = EdgeId.undirected(nodeA, nodeB);
    return new SimpleRailGraph(
        Map.of(depotOne, depotOneNode, depotTwo, depotTwoNode, nodeA, a, nodeB, b),
        Map.of(
            edgeDepotOneA,
            new RailEdge(edgeDepotOneA, depotOne, nodeA, 10, 8.0, true, Optional.empty()),
            edgeDepotTwoA,
            new RailEdge(edgeDepotTwoA, depotTwo, nodeA, 10, 8.0, true, Optional.empty()),
            edgeAB,
            new RailEdge(edgeAB, nodeA, nodeB, 10, 8.0, true, Optional.empty())),
        Set.of());
  }

  private static SignNodeRegistry registryWithDepot(UUID worldId, NodeId depotNode) {
    SignNodeRegistry signNodeRegistry = mock(SignNodeRegistry.class);
    SignNodeRegistry.SignNodeInfo depotInfo =
        new SignNodeRegistry.SignNodeInfo(
            new SignNodeDefinition(depotNode, NodeType.DEPOT, Optional.empty(), Optional.empty()),
            worldId,
            "TestWorld",
            0,
            64,
            0);
    when(signNodeRegistry.snapshotInfos()).thenReturn(Map.of("depot", depotInfo));
    return signNodeRegistry;
  }

  private static SignNodeRegistry registryWithDepots(
      UUID worldId, NodeId depotOne, NodeId depotTwo) {
    SignNodeRegistry signNodeRegistry = mock(SignNodeRegistry.class);
    SignNodeRegistry.SignNodeInfo depotOneInfo =
        new SignNodeRegistry.SignNodeInfo(
            new SignNodeDefinition(depotOne, NodeType.DEPOT, Optional.empty(), Optional.empty()),
            worldId,
            "TestWorld",
            -20,
            64,
            0);
    SignNodeRegistry.SignNodeInfo depotTwoInfo =
        new SignNodeRegistry.SignNodeInfo(
            new SignNodeDefinition(depotTwo, NodeType.DEPOT, Optional.empty(), Optional.empty()),
            worldId,
            "TestWorld",
            -10,
            64,
            0);
    when(signNodeRegistry.snapshotInfos())
        .thenReturn(Map.of("depot-1", depotOneInfo, "depot-2", depotTwoInfo));
    return signNodeRegistry;
  }

  private static ConfigManager mockConfigManager() {
    return mockConfigManager(0.0);
  }

  private static ConfigManager mockConfigManager(double layoverFallbackMultiplier) {
    return mockConfigManager(layoverFallbackMultiplier, Duration.ofDays(1));
  }

  private static ConfigManager mockConfigManager(
      double layoverFallbackMultiplier, Duration pendingLayoverMaxAge) {
    ConfigManager configManager = mock(ConfigManager.class);
    ConfigManager.ConfigView view = mock(ConfigManager.ConfigView.class);
    ConfigManager.SpawnSettings spawnSettings = mock(ConfigManager.SpawnSettings.class);
    ConfigManager.RuntimeSettings runtimeSettings = mock(ConfigManager.RuntimeSettings.class);
    when(configManager.current()).thenReturn(view);
    when(view.spawnSettings()).thenReturn(spawnSettings);
    when(view.runtimeSettings()).thenReturn(runtimeSettings);
    when(spawnSettings.layoverFallbackMultiplier()).thenReturn(layoverFallbackMultiplier);
    when(spawnSettings.pendingLayoverMaxAgeSeconds())
        .thenReturn(Math.max(0L, pendingLayoverMaxAge.toSeconds()));
    // 准入上限默认关闭（0），使既有 layover 用例的行为与引入准入控制之前一致；
    // 阈值给真值，避免 Mockito 的 int/double 默认 0 让拥挤门控恒真。
    when(spawnSettings.maxActiveTrains()).thenReturn(0);
    when(spawnSettings.congestionHoldThreshold()).thenReturn(0.58D);
    when(spawnSettings.congestionReleaseThreshold()).thenReturn(0.48D);
    when(runtimeSettings.lookaheadEdges()).thenReturn(2);
    when(runtimeSettings.minClearEdges()).thenReturn(0);
    when(runtimeSettings.rearGuardEdges()).thenReturn(0);
    when(runtimeSettings.switcherZoneEdges()).thenReturn(1);
    return configManager;
  }

  @Test
  void tickRefreshesExpiredPendingLayoverTicketsWithoutDropping() {
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    // 首次 tick：返回票据，无候选，票据进入 pending
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));

    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.findCandidates("A")).thenReturn(List.of());

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            mock(RuntimeDispatchService.class),
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);

    Instant t0 = Instant.now();
    assigner.tick(provider, t0);
    assertEquals(1, assigner.snapshotPendingTickets().size(), "票据应进入 pending 队列");

    // 二次 tick：时间未过期，票据仍保留
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of());
    Instant t1 = t0.plusSeconds(100);
    assigner.tick(provider, t1);
    assertEquals(1, assigner.snapshotPendingTickets().size(), "未超时，票据仍保留");

    // 三次 tick：时间超过刷新窗口，票据应保留并刷新等待窗口（不直接丢弃）
    Instant t2 = t0.plusSeconds(301);
    assigner.tick(provider, t2);
    assertEquals(1, assigner.snapshotPendingTickets().size(), "超时后应仅刷新窗口，不应丢票据");
    verify(spawnManager, never()).complete(ticket);
  }

  @Test
  void tickDropsPendingLayoverTicketsAfterHardMaxAgeEvenAfterRefresh() {
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));

    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.findCandidates("A")).thenReturn(List.of());

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            mock(RuntimeDispatchService.class),
            mockConfigManager(0.0, Duration.ofSeconds(600)),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);

    Instant t0 = Instant.now();
    assigner.tick(provider, t0);
    assertEquals(1, assigner.snapshotPendingTickets().size(), "首次无候选应进入 pending");

    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of());
    assigner.tick(provider, t0.plusSeconds(301));
    assertEquals(1, assigner.snapshotPendingTickets().size(), "刷新窗口不应重置首次入队时间");

    assigner.tick(provider, t0.plusSeconds(601));
    assertEquals(0, assigner.snapshotPendingTickets().size(), "超过硬最大等待时间后应清理 pending");
    verify(spawnManager).complete(ticket);
  }

  @Test
  void tickKeepsOriginalPendingTimestampWhenRetryBlockedBySignal() {
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, false);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any()))
        .thenReturn(List.of(ticket))
        .thenReturn(List.of())
        .thenReturn(List.of());

    LayoverRegistry.LayoverCandidate candidate =
        new LayoverRegistry.LayoverCandidate(
            "train-1", "A", NodeId.of("A"), Instant.now(), Map.of());
    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.findCandidates("A")).thenReturn(List.of(candidate));

    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    when(runtimeDispatchService.dispatchLayover(eq(candidate), any(ServiceTicket.class)))
        .thenReturn(LayoverDispatchResult.failed(candidate.trainName(), "blocked"));

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);

    Instant t0 = Instant.now();
    assigner.tick(provider, t0);
    assertEquals(1, assigner.snapshotPendingTickets().size(), "首次阻塞后应进入 pending");

    Instant t1 = t0.plusSeconds(100);
    assigner.tick(provider, t1);
    assertEquals(1, assigner.snapshotPendingTickets().size(), "中途重试受阻不应重置超时计时");

    Instant t2 = t0.plusSeconds(301);
    assigner.tick(provider, t2);
    assertEquals(1, assigner.snapshotPendingTickets().size(), "超过刷新窗口后仍应保留 pending");
    verify(spawnManager, never()).complete(ticket);
  }

  @Test
  void tickSkipsFallbackWhenReturnRouteStartsFromStation() {
    UUID lineId = UUID.randomUUID();
    UUID routeId = UUID.randomUUID();
    SpawnService service =
        new SpawnService(
            new SpawnServiceKey(routeId),
            UUID.randomUUID(),
            "COMP",
            UUID.randomUUID(),
            "OP",
            lineId,
            "L1",
            routeId,
            "RET-S",
            Duration.ofSeconds(60),
            "DYNAMIC:SURC:S:PPK");
    Instant now = Instant.now();
    SpawnTicket ticket =
        new SpawnTicket(
            UUID.randomUUID(), service, now, now, 0, 0L, Optional.empty(), Optional.empty());

    StorageProvider provider =
        mockProviderForRouteOperation(
            lineId, routeId, "RET-S", RouteOperationType.RETURN, "SURC:S:PPK:1", "SURC:S:RVS:2");
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any()))
        .thenReturn(List.of(ticket))
        .thenReturn(List.of());

    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.findCandidates("SURC:S:PPK:1")).thenReturn(List.of());

    DepotSpawner depotSpawner = mock(DepotSpawner.class);
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            depotSpawner,
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(Map.of(routeId, routeDefinition("SURC:MT:RET-S", "SURC:S:PPK:1"))),
            mock(RuntimeDispatchService.class),
            mockConfigManager(1.0),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);

    Instant t0 = Instant.now();
    assigner.tick(provider, t0);
    assertEquals(1, assigner.snapshotPendingTickets().size(), "首轮应进入 pending");

    assigner.tick(provider, t0.plusSeconds(70));
    assertEquals(1, assigner.snapshotPendingTickets().size(), "非 depot 首站应继续等待 Layover 复用");
    verify(spawnManager, never()).requeue(any());
    verify(depotSpawner, never()).spawn(any(), any(), any(), any());
  }

  @Test
  void tickSkipsEveryDepotFallbackEntryWhileDispatchAttemptIsActive() {
    UUID lineId = UUID.randomUUID();
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId, lineId, "RET-1", 0L);
    StorageProvider provider =
        mockProviderForRouteOperation(
            lineId, routeId, "RET-1", RouteOperationType.RETURN, "A", "B");
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));
    LayoverRegistry layoverRegistry = new LayoverRegistry();
    RuntimeDispatchService runtimeDispatchService = mock(RuntimeDispatchService.class);
    when(runtimeDispatchService.dispatchLayover(any(), any(ServiceTicket.class)))
        .thenReturn(LayoverDispatchResult.failed("inbound", "handoff-commit-pending"));
    DepotSpawner depotSpawner = mock(DepotSpawner.class);
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            depotSpawner,
            mock(OccupancyManager.class),
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            runtimeDispatchService,
            mockConfigManager(1.0),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);
    Instant t0 = Instant.parse("2026-02-01T00:00:00Z");
    assigner.tick(provider, t0);
    layoverRegistry.register("inbound", "A", NodeId.of("A"), t0, Map.of());
    layoverRegistry
        .claimDispatch("inbound", ticket.id().toString(), "outbound", Instant.now())
        .orElseThrow();

    assigner.tick(provider, t0.plusSeconds(61));

    assertEquals(List.of(ticket), assigner.snapshotPendingTickets());
    verify(depotSpawner, never()).spawn(any(), any(), any(), any());
    verify(spawnManager, never()).complete(any());
  }

  /** 信号员闸拦下出车：车还没实体化，用将要出车的车名问；被拦就本轮不出车，票不丢、不耗重试预算。放行后照常出车。 */
  @Test
  void signallerGateHoldsDepotSpawnBeforeTheTrainIsMaterialized() {
    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    SignallerGateCoordinator gates = mock(SignallerGateCoordinator.class);
    when(runtimeDispatchService.signallerGates()).thenReturn(gates);
    AtomicBoolean block = new AtomicBoolean(true);
    List<String> asked = new ArrayList<>();
    when(gates.admit(anyString(), any(OccupancyRequest.class), any(Instant.class)))
        .thenAnswer(
            invocation -> {
              asked.add(invocation.getArgument(0));
              Instant now = invocation.getArgument(2);
              return block.get()
                  ? Optional.of(new SignallerGate.Hold("SURN:DEPOT", now))
                  : Optional.empty();
            });
    SameTickFallbackFixture fixture = sameTickFallbackFixture(2, runtimeDispatchService);
    SimpleTicketAssigner assigner = fixture.assigner();
    Instant t0 = fixture.t0();

    assigner.tick(fixture.provider(), t0);
    assigner.tick(fixture.provider(), t0.plusSeconds(61));

    verify(fixture.depotSpawner(), never()).spawn(any(), any(), any(), any());
    verify(fixture.spawnManager(), never()).complete(any());
    assertFalse(asked.isEmpty(), "出车前问了闸");
    assertTrue(asked.stream().allMatch(name -> name != null && !name.isBlank()));

    block.set(false);
    SameTickFallbackFixture released = sameTickFallbackFixture(2, runtimeDispatchService);
    released.assigner().tick(released.provider(), released.t0());
    released.assigner().tick(released.provider(), released.t0().plusSeconds(61));
    verify(released.depotSpawner(), times(2)).spawn(eq(released.provider()), any(), any(), any());
  }

  @Test
  void tickBalancesSameTickFallbackSpawnsAcrossDynamicDepotTracks() {
    SameTickFallbackFixture fixture = sameTickFallbackFixture(2);
    SimpleTicketAssigner assigner = fixture.assigner();
    StorageProvider provider = fixture.provider();
    DepotSpawner depotSpawner = fixture.depotSpawner();
    Instant t0 = fixture.t0();
    NodeId depotOne = fixture.depotOne();
    NodeId depotTwo = fixture.depotTwo();

    assigner.tick(provider, t0);
    assertEquals(2, assigner.snapshotPendingTickets().size());

    assigner.tick(provider, t0.plusSeconds(61));

    ArgumentCaptor<SpawnTicket> spawnedTickets = ArgumentCaptor.forClass(SpawnTicket.class);
    verify(depotSpawner, times(2)).spawn(eq(provider), spawnedTickets.capture(), any(), any());
    assertEquals(
        Set.of(depotOne.value(), depotTwo.value()),
        spawnedTickets.getAllValues().stream()
            .map(ticket -> ticket.selectedDepotNodeId().orElse(""))
            .collect(java.util.stream.Collectors.toSet()));
  }

  /**
   * 同一拍两张折返票都到了降级补发时刻、名额只有 1：一张去车库补发，另一张原样留在 pending。
   *
   * <p>不能先把它从 pending 摘下来再在实体化处延后——那样它回到发车队列，下一拍重新进 pending，降级计时从头再来。
   */
  @Test
  void pendingFallbackBeyondTheSpawnBudgetKeepsWaiting() {
    SameTickFallbackFixture fixture = sameTickFallbackFixture(1);
    fixture.assigner().tick(fixture.provider(), fixture.t0());
    assertEquals(2, fixture.assigner().snapshotPendingTickets().size());

    fixture.assigner().tick(fixture.provider(), fixture.t0().plusSeconds(61));

    verify(fixture.depotSpawner(), times(1)).spawn(eq(fixture.provider()), any(), any(), any());
    assertEquals(1, fixture.assigner().snapshotPendingTickets().size(), "另一张还在等");
    ArgumentCaptor<SpawnTicket> requeued = ArgumentCaptor.forClass(SpawnTicket.class);
    verify(fixture.spawnManager(), org.mockito.Mockito.atLeast(0)).requeue(requeued.capture());
    assertTrue(
        requeued.getAllValues().stream()
            .noneMatch(ticket -> ticket.lastError().equals(Optional.of("spawn-per-tick-limit"))),
        () -> requeued.getAllValues().toString());
  }

  private record SameTickFallbackFixture(
      SimpleTicketAssigner assigner,
      StorageProvider provider,
      SpawnManager spawnManager,
      DepotSpawner depotSpawner,
      SpawnTicket first,
      SpawnTicket second,
      Instant t0,
      NodeId depotOne,
      NodeId depotTwo) {}

  /** 两张 RETURN 票、线路 depot 为 DYNAMIC 两股道，spawn 本身返回空；t0 进 pending，61 秒后到降级补发时刻。 */
  private static SameTickFallbackFixture sameTickFallbackFixture(int maxSpawnPerTick) {
    return sameTickFallbackFixture(
        maxSpawnPerTick, mockRuntimeDispatchServiceAllowingSmartAdmission());
  }

  private static SameTickFallbackFixture sameTickFallbackFixture(
      int maxSpawnPerTick, RuntimeDispatchService runtimeDispatchService) {
    UUID lineId = UUID.randomUUID();
    UUID routeId = UUID.randomUUID();
    NodeId depotOne = NodeId.of("SURN:D:DEPOT:1");
    NodeId depotTwo = NodeId.of("SURN:D:DEPOT:2");
    NodeId nodeA = NodeId.of("A");
    NodeId nodeB = NodeId.of("B");
    SpawnTicket first = buildTicket(routeId, lineId, "RET-1", 0L);
    SpawnTicket second = buildTicket(routeId, lineId, "RET-1", 1L);
    StorageProvider provider =
        mockProviderForRouteOperation(
            lineId,
            routeId,
            "RET-1",
            RouteOperationType.RETURN,
            depotOne.value(),
            nodeA.value(),
            Map.of(LineSpawnMetadata.KEY_DEPOTS, List.of("DYNAMIC:SURN:D:DEPOT:[1:2]")));
    SpawnManager spawnManager = mock(SpawnManager.class);
    Instant t0 = Instant.parse("2026-02-01T00:00:00Z");
    when(spawnManager.pollDueTickets(eq(provider), any()))
        .thenReturn(List.of(first, second))
        .thenReturn(List.of());

    UUID worldId = UUID.randomUUID();
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getSnapshot(worldId))
        .thenReturn(
            Optional.of(
                new RailGraphService.RailGraphSnapshot(
                    graphWithTwoDepotStarts(depotOne, depotTwo, nodeA, nodeB), t0)));
    PreviewOccupancyManager occupancyManager = mock(PreviewOccupancyManager.class);
    when(occupancyManager.snapshotClaims()).thenReturn(List.of());
    when(occupancyManager.canEnterPreview(any(OccupancyRequest.class)))
        .thenAnswer(
            invocation -> {
              OccupancyRequest request = invocation.getArgument(0);
              return new OccupancyDecision(true, request.now(), SignalAspect.PROCEED, List.of());
            });

    DepotSpawner depotSpawner = mock(DepotSpawner.class);
    when(depotSpawner.spawn(eq(provider), any(), any(), any())).thenReturn(Optional.empty());
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            depotSpawner,
            occupancyManager,
            railGraphService,
            mockRouteDefinitions(
                Map.of(
                    routeId,
                    new RouteDefinition(
                        RouteId.of("OP:L1:RET-1"),
                        List.of(depotOne, nodeA, nodeB),
                        Optional.empty()))),
            runtimeDispatchService,
            mockConfigManager(1.0),
            registryWithDepots(worldId, depotOne, depotTwo),
            new LayoverRegistry(),
            null,
            Duration.ofSeconds(1),
            maxSpawnPerTick,
            10);
    return new SameTickFallbackFixture(
        assigner, provider, spawnManager, depotSpawner, first, second, t0, depotOne, depotTwo);
  }

  @Test
  void tickDepotSpawnRequestIncludesDepotLookaheadWhenRouteStartsAtStation() {
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, true);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));

    UUID worldId = UUID.randomUUID();
    NodeId depotNode = NodeId.of("SURN:D:DEPOT:1");
    NodeId throatNode = NodeId.of("SURN:D:DEPOT:1:001");
    NodeId nodeA = NodeId.of("A");
    NodeId nodeB = NodeId.of("B");
    RailNode depot =
        new SignRailNode(
            depotNode,
            NodeType.DEPOT,
            new Vector(-10.0, 64.0, 0.0),
            Optional.empty(),
            Optional.empty());
    RailNode throat =
        new SignRailNode(
            throatNode,
            NodeType.SWITCHER,
            new Vector(0.0, 64.0, 0.0),
            Optional.empty(),
            Optional.empty());
    RailNode a =
        new SignRailNode(
            nodeA,
            NodeType.WAYPOINT,
            new Vector(10.0, 64.0, 0.0),
            Optional.empty(),
            Optional.empty());
    RailNode b =
        new SignRailNode(
            nodeB,
            NodeType.WAYPOINT,
            new Vector(20.0, 64.0, 0.0),
            Optional.empty(),
            Optional.empty());
    EdgeId edgeDepotThroat = EdgeId.undirected(depotNode, throatNode);
    EdgeId edgeThroatA = EdgeId.undirected(throatNode, nodeA);
    EdgeId edgeAB = EdgeId.undirected(nodeA, nodeB);
    RailEdge depotThroat =
        new RailEdge(edgeDepotThroat, depotNode, throatNode, 10, 8.0, true, Optional.empty());
    RailEdge throatA =
        new RailEdge(edgeThroatA, throatNode, nodeA, 10, 8.0, true, Optional.empty());
    RailEdge ab = new RailEdge(edgeAB, nodeA, nodeB, 10, 8.0, true, Optional.empty());
    SimpleRailGraph graph =
        new SimpleRailGraph(
            Map.of(depotNode, depot, throatNode, throat, nodeA, a, nodeB, b),
            Map.of(edgeDepotThroat, depotThroat, edgeThroatA, throatA, edgeAB, ab),
            java.util.Set.of());
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getSnapshot(worldId))
        .thenReturn(Optional.of(new RailGraphService.RailGraphSnapshot(graph, Instant.now())));

    PreviewOccupancyManager occupancyManager = mock(PreviewOccupancyManager.class);
    ArgumentCaptor<OccupancyRequest> requestCaptor =
        ArgumentCaptor.forClass(OccupancyRequest.class);
    when(occupancyManager.canEnterPreview(requestCaptor.capture()))
        .thenReturn(new OccupancyDecision(false, Instant.now(), SignalAspect.STOP, List.of()));

    SignNodeRegistry signNodeRegistry = mock(SignNodeRegistry.class);
    SignNodeDefinition depotDefinition =
        new SignNodeDefinition(depotNode, NodeType.DEPOT, Optional.empty(), Optional.empty());
    SignNodeRegistry.SignNodeInfo depotInfo =
        new SignNodeRegistry.SignNodeInfo(depotDefinition, worldId, "TestWorld", 0, 64, 0);
    when(signNodeRegistry.snapshotInfos()).thenReturn(Map.of("depot", depotInfo));

    DepotSpawner depotSpawner = mock(DepotSpawner.class);
    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            depotSpawner,
            occupancyManager,
            railGraphService,
            mockRouteDefinitions(routeId),
            runtimeDispatchService,
            mockConfigManager(),
            signNodeRegistry,
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assigner.tick(provider, Instant.now());

    OccupancyRequest captured = requestCaptor.getValue();
    assertTrue(captured.resourceList().contains(OccupancyResource.forEdge(edgeDepotThroat)));
    verify(depotSpawner, never()).spawn(any(), any(), any(), any());
  }

  @Test
  void tickFailsClosedBeforeGateWhenDepotDynamicAuthorityCannotBePrepared() {
    UUID routeId = UUID.randomUUID();
    NodeId depotNode = NodeId.of("SURN:D:DEPOT:1");
    NodeId actualPlatform = NodeId.of("SURN:S:PPK:1");
    NodeId dynamicPlaceholder = NodeId.of("DYNAMIC:SURN:PPK:[1:2]");
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, true);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));
    when(spawnManager.snapshotQueue()).thenReturn(List.of());

    UUID worldId = UUID.randomUUID();
    SimpleRailGraph graph = graphWithSingleEdge(depotNode, actualPlatform);
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getSnapshot(worldId))
        .thenReturn(Optional.of(new RailGraphService.RailGraphSnapshot(graph, Instant.now())));
    SignNodeRegistry signNodeRegistry = registryWithDepot(worldId, depotNode);

    PreviewOccupancyManager occupancyManager = mock(PreviewOccupancyManager.class);
    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    when(runtimeDispatchService.prepareDepotSpawnDynamicAuthority(
            anyString(), any(RouteDefinition.class), any(), eq(0), eq(graph), any(Instant.class)))
        .thenReturn(Optional.empty());
    DepotSpawner depotSpawner = mock(DepotSpawner.class);
    RouteDefinition route =
        new RouteDefinition(
            RouteId.of("OP:L1:R1"), List.of(depotNode, dynamicPlaceholder), Optional.empty());
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            depotSpawner,
            occupancyManager,
            railGraphService,
            mockRouteDefinitions(Map.of(routeId, route)),
            runtimeDispatchService,
            mockConfigManager(),
            signNodeRegistry,
            mock(LayoverRegistry.class),
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assigner.tick(provider, Instant.now());

    verify(runtimeDispatchService)
        .prepareDepotSpawnDynamicAuthority(
            anyString(), eq(route), eq(route.waypoints()), eq(0), eq(graph), any(Instant.class));
    verify(runtimeDispatchService).cancelPreparedDepotSpawnDynamicAuthority(anyString());
    verify(occupancyManager, never()).canEnterPreview(any(OccupancyRequest.class));
    verify(occupancyManager, never()).canEnter(any(OccupancyRequest.class));
    verify(occupancyManager, never()).acquire(any(OccupancyRequest.class));
    verify(depotSpawner, never()).spawn(any(), any(), any(), any());
    verify(spawnManager).requeue(any(SpawnTicket.class));
  }

  @Test
  void tickUsesPreparedDynamicPlatformForDepotGateAndDestination() {
    UUID routeId = UUID.randomUUID();
    NodeId depotNode = NodeId.of("SURN:D:DEPOT:1");
    NodeId actualPlatform = NodeId.of("SURN:S:PPK:2");
    NodeId dynamicPlaceholder = NodeId.of("DYNAMIC:SURN:PPK:[1:2]");
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, true);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));
    when(spawnManager.snapshotQueue()).thenReturn(List.of());

    Instant now = Instant.parse("2026-07-17T08:00:00Z");
    UUID worldId = UUID.randomUUID();
    SimpleRailGraph graph = graphWithSingleEdge(depotNode, actualPlatform);
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getSnapshot(worldId))
        .thenReturn(Optional.of(new RailGraphService.RailGraphSnapshot(graph, now)));
    SignNodeRegistry signNodeRegistry = registryWithDepot(worldId, depotNode);

    PreviewOccupancyManager occupancyManager = mock(PreviewOccupancyManager.class);
    when(occupancyManager.snapshotClaims()).thenReturn(List.of());
    when(occupancyManager.canEnterPreview(any(OccupancyRequest.class)))
        .thenAnswer(
            invocation -> {
              OccupancyRequest request = invocation.getArgument(0);
              return new OccupancyDecision(true, request.now(), SignalAspect.PROCEED, List.of());
            });

    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    when(runtimeDispatchService.prepareDepotSpawnDynamicAuthority(
            anyString(), any(RouteDefinition.class), any(), eq(0), eq(graph), eq(now)))
        .thenReturn(Optional.of(List.of(depotNode, actualPlatform)));
    DepotSpawner depotSpawner = mock(DepotSpawner.class);
    when(depotSpawner.spawn(eq(provider), any(), anyString(), eq(now)))
        .thenReturn(Optional.empty());
    RouteDefinition route =
        new RouteDefinition(
            RouteId.of("OP:L1:R1"), List.of(depotNode, dynamicPlaceholder), Optional.empty());
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            depotSpawner,
            occupancyManager,
            railGraphService,
            mockRouteDefinitions(Map.of(routeId, route)),
            runtimeDispatchService,
            mockConfigManager(),
            signNodeRegistry,
            mock(LayoverRegistry.class),
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assigner.tick(provider, now);

    ArgumentCaptor<OccupancyRequest> requestCaptor =
        ArgumentCaptor.forClass(OccupancyRequest.class);
    verify(occupancyManager).canEnterPreview(requestCaptor.capture());
    OccupancyRequest gateRequest = requestCaptor.getValue();
    assertTrue(
        gateRequest
            .resourceList()
            .contains(OccupancyResource.forEdge(EdgeId.undirected(depotNode, actualPlatform))));
    assertTrue(gateRequest.resourceList().contains(OccupancyResource.forNode(actualPlatform)));
    assertFalse(gateRequest.resourceList().contains(OccupancyResource.forNode(dynamicPlaceholder)));
    TrainProperties properties = mock(TrainProperties.class);
    assertTrue(
        SimpleTicketAssigner.applyPreparedSpawnDestination(
            properties, List.of(depotNode, actualPlatform)));
    verify(properties).setDestination(actualPlatform.value());
    verify(properties, never()).setDestination(dynamicPlaceholder.value());
  }

  @Test
  void tickDepotSpawnRequestUsesSelectedLineDepotAsGateStart() {
    UUID lineId = UUID.randomUUID();
    UUID routeId = UUID.randomUUID();
    NodeId depotOne = NodeId.of("SURN:D:DEPOT:1");
    NodeId depotTwo = NodeId.of("SURN:D:DEPOT:2");
    NodeId nodeA = NodeId.of("A");
    NodeId nodeB = NodeId.of("B");
    SpawnTicket ticket = buildTicket(routeId, lineId, "R1", 0L);
    StorageProvider provider =
        mockProviderForRoutes(
            lineId,
            Map.of(routeId, "R1"),
            true,
            Map.of(LineSpawnMetadata.KEY_DEPOTS, List.of(depotTwo.value())));
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));

    UUID worldId = UUID.randomUUID();
    RailNode depot1 =
        new SignRailNode(
            depotOne,
            NodeType.DEPOT,
            new Vector(-20.0, 64.0, 0.0),
            Optional.empty(),
            Optional.empty());
    RailNode depot2 =
        new SignRailNode(
            depotTwo,
            NodeType.DEPOT,
            new Vector(-10.0, 64.0, 0.0),
            Optional.empty(),
            Optional.empty());
    RailNode a =
        new SignRailNode(
            nodeA,
            NodeType.WAYPOINT,
            new Vector(0.0, 64.0, 0.0),
            Optional.empty(),
            Optional.empty());
    RailNode b =
        new SignRailNode(
            nodeB,
            NodeType.WAYPOINT,
            new Vector(10.0, 64.0, 0.0),
            Optional.empty(),
            Optional.empty());
    EdgeId edgeDepotOneA = EdgeId.undirected(depotOne, nodeA);
    EdgeId edgeDepotTwoA = EdgeId.undirected(depotTwo, nodeA);
    EdgeId edgeAB = EdgeId.undirected(nodeA, nodeB);
    SimpleRailGraph graph =
        new SimpleRailGraph(
            Map.of(depotOne, depot1, depotTwo, depot2, nodeA, a, nodeB, b),
            Map.of(
                edgeDepotOneA,
                new RailEdge(edgeDepotOneA, depotOne, nodeA, 10, 8.0, true, Optional.empty()),
                edgeDepotTwoA,
                new RailEdge(edgeDepotTwoA, depotTwo, nodeA, 10, 8.0, true, Optional.empty()),
                edgeAB,
                new RailEdge(edgeAB, nodeA, nodeB, 10, 8.0, true, Optional.empty())),
            java.util.Set.of());
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getSnapshot(worldId))
        .thenReturn(Optional.of(new RailGraphService.RailGraphSnapshot(graph, Instant.now())));

    SignNodeRegistry signNodeRegistry = mock(SignNodeRegistry.class);
    SignNodeRegistry.SignNodeInfo depotOneInfo =
        new SignNodeRegistry.SignNodeInfo(
            new SignNodeDefinition(depotOne, NodeType.DEPOT, Optional.empty(), Optional.empty()),
            worldId,
            "TestWorld",
            -20,
            64,
            0);
    SignNodeRegistry.SignNodeInfo depotTwoInfo =
        new SignNodeRegistry.SignNodeInfo(
            new SignNodeDefinition(depotTwo, NodeType.DEPOT, Optional.empty(), Optional.empty()),
            worldId,
            "TestWorld",
            -10,
            64,
            0);
    when(signNodeRegistry.snapshotInfos())
        .thenReturn(Map.of("depot-1", depotOneInfo, "depot-2", depotTwoInfo));

    PreviewOccupancyManager occupancyManager = mock(PreviewOccupancyManager.class);
    ArgumentCaptor<OccupancyRequest> requestCaptor =
        ArgumentCaptor.forClass(OccupancyRequest.class);
    when(occupancyManager.canEnterPreview(requestCaptor.capture()))
        .thenReturn(new OccupancyDecision(false, Instant.now(), SignalAspect.STOP, List.of()));

    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    RouteDefinition route =
        new RouteDefinition(
            RouteId.of("OP:L1:R1"), List.of(depotOne, nodeA, nodeB), Optional.empty());
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            occupancyManager,
            railGraphService,
            mockRouteDefinitions(Map.of(routeId, route)),
            runtimeDispatchService,
            mockConfigManager(),
            signNodeRegistry,
            mock(LayoverRegistry.class),
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assigner.tick(provider, Instant.now());

    OccupancyRequest captured = requestCaptor.getValue();
    assertTrue(captured.resourceList().contains(OccupancyResource.forNode(depotTwo)));
    assertFalse(captured.resourceList().contains(OccupancyResource.forNode(depotOne)));
    assertTrue(captured.resourceList().contains(OccupancyResource.forEdge(edgeDepotTwoA)));
    String conflictKey =
        ((RailGraphConflictSupport) graph).conflictKeyForEdge(edgeDepotTwoA).orElseThrow();
    assertEquals(CorridorDirection.B_TO_A, captured.corridorDirections().get(conflictKey));
    assertEquals(0, captured.conflictEntryOrders().get(conflictKey));
  }

  @Test
  void tickDepotSpawnIgnoresRemotePhysicalOccupancyOutsideAuthority() {
    UUID routeId = UUID.randomUUID();
    NodeId depotNode = NodeId.of("SURN:D:DEPOT:1");
    NodeId throatNode = NodeId.of("SURN:D:DEPOT:1:001");
    NodeId midOne = NodeId.of("M1");
    NodeId midTwo = NodeId.of("M2");
    NodeId midThree = NodeId.of("M3");
    NodeId endNode = NodeId.of("B");
    EdgeId blockedEdge = EdgeId.undirected(midTwo, midThree);
    SimpleRailGraph graph =
        graphWithDepotLinearPath(List.of(depotNode, throatNode, midOne, midTwo, midThree, endNode));
    StorageProvider provider = mockProvider(routeId, true);
    DepotSpawner depotSpawner = mock(DepotSpawner.class);
    SimpleTicketAssigner assigner =
        createDepotGateAssigner(
            provider,
            routeId,
            depotNode,
            graph,
            new RouteDefinition(
                RouteId.of("OP:L1:R1"), List.of(depotNode, endNode), Optional.empty()),
            OccupancyResource.forEdge(blockedEdge),
            depotSpawner);

    assigner.tick(provider, Instant.now());

    verify(depotSpawner).spawn(any(), any(), anyString(), any());
  }

  /** 交路中段的区间被封锁、绕不过去：车出来也一步走不了，只会被健康监控清掉再出替补，所以不出车，票延后。 */
  @Test
  void tickDepotSpawnHoldsWhenTheRouteIsBlockedByAnOverride() {
    UUID routeId = UUID.randomUUID();
    NodeId depotNode = NodeId.of("SURN:D:DEPOT:1");
    NodeId endNode = NodeId.of("B");
    NodeId midTwo = NodeId.of("M2");
    NodeId midThree = NodeId.of("M3");
    EdgeId blockedEdge = EdgeId.undirected(midTwo, midThree);
    SimpleRailGraph graph =
        graphWithDepotLinearPath(
            List.of(
                depotNode,
                NodeId.of("SURN:D:DEPOT:1:001"),
                NodeId.of("M1"),
                midTwo,
                midThree,
                endNode));
    RailGraph withBlock =
        new org.fetarute.fetaruteTCAddon.dispatcher.graph.control.EdgeOverrideRailGraph(
            graph,
            Map.of(
                blockedEdge,
                new org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeOverrideRecord(
                    UUID.randomUUID(),
                    blockedEdge,
                    java.util.OptionalDouble.empty(),
                    java.util.OptionalDouble.empty(),
                    Optional.empty(),
                    true,
                    Optional.empty(),
                    Instant.now())),
            Instant.now());
    StorageProvider provider = mockProvider(routeId, true);
    SpawnManager spawnManager = mock(SpawnManager.class);
    // 票已选定股道（DYNAMIC 选股道或多车库选择的结果）：推迟时要丢掉，下次重新挑
    when(spawnManager.pollDueTickets(eq(provider), any()))
        .thenReturn(List.of(buildTicket(routeId).withSelectedDepot(depotNode.value())));
    when(spawnManager.snapshotQueue()).thenReturn(List.of());
    DepotSpawner depotSpawner = mock(DepotSpawner.class);
    SimpleTicketAssigner assigner =
        createDepotGateAssigner(
            provider,
            spawnManager,
            Map.of(
                routeId,
                new RouteDefinition(
                    RouteId.of("OP:L1:R1"), List.of(depotNode, endNode), Optional.empty())),
            depotNode,
            graph,
            OccupancyResource.forNode(NodeId.of("unused")),
            depotSpawner,
            mock(LayoverRegistry.class),
            message -> {},
            withBlock);

    assigner.tick(provider, Instant.now());

    verify(depotSpawner, never()).spawn(any(), any(), any(), any());
    assertTrue(
        assigner.snapshotDiagnostics().requeueByError().keySet().stream()
            .anyMatch(reason -> reason.endsWith("route-blocked:SURN:D:DEPOT:1->B")),
        () -> assigner.snapshotDiagnostics().requeueByError().toString());
    ArgumentCaptor<SpawnTicket> requeued = ArgumentCaptor.forClass(SpawnTicket.class);
    verify(spawnManager).requeue(requeued.capture());
    assertEquals(0, requeued.getValue().attempts(), "推迟不耗重试预算");
    assertEquals(
        Optional.empty(), requeued.getValue().selectedDepotNodeId(), "挡住的可能只是这条股道的出口，下次重新挑股道");
  }

  @Test
  void tickDepotSpawnBlocksWhenReturningBranchHoldsSharedSwitcher() {
    UUID routeId = UUID.randomUUID();
    NodeId depotNode = NodeId.of("SURN:D:DEPOT:1");
    NodeId switcherNode = NodeId.of("SW");
    NodeId mainNode = NodeId.of("B");
    NodeId branchNode = NodeId.of("BRANCH");
    EdgeId depotSwitcher = EdgeId.undirected(depotNode, switcherNode);
    EdgeId switcherMain = EdgeId.undirected(switcherNode, mainNode);
    EdgeId switcherBranch = EdgeId.undirected(switcherNode, branchNode);
    RailNode depot =
        new SignRailNode(
            depotNode,
            NodeType.DEPOT,
            new Vector(-10.0, 64.0, 0.0),
            Optional.empty(),
            Optional.empty());
    RailNode switcher =
        new SignRailNode(
            switcherNode,
            NodeType.SWITCHER,
            new Vector(0.0, 64.0, 0.0),
            Optional.empty(),
            Optional.empty());
    RailNode main =
        new SignRailNode(
            mainNode,
            NodeType.WAYPOINT,
            new Vector(10.0, 64.0, 0.0),
            Optional.empty(),
            Optional.empty());
    RailNode branch =
        new SignRailNode(
            branchNode,
            NodeType.WAYPOINT,
            new Vector(0.0, 64.0, 10.0),
            Optional.empty(),
            Optional.empty());
    SimpleRailGraph graph =
        new SimpleRailGraph(
            Map.of(depotNode, depot, switcherNode, switcher, mainNode, main, branchNode, branch),
            Map.of(
                depotSwitcher,
                new RailEdge(
                    depotSwitcher, depotNode, switcherNode, 10, 8.0, true, Optional.empty()),
                switcherMain,
                new RailEdge(switcherMain, switcherNode, mainNode, 10, 8.0, true, Optional.empty()),
                switcherBranch,
                new RailEdge(
                    switcherBranch, switcherNode, branchNode, 10, 8.0, true, Optional.empty())),
            Set.of());
    StorageProvider provider = mockProvider(routeId, true);
    DepotSpawner depotSpawner = mock(DepotSpawner.class);
    SimpleTicketAssigner assigner =
        createDepotGateAssigner(
            provider,
            routeId,
            depotNode,
            graph,
            new RouteDefinition(
                RouteId.of("OP:L1:R1"), List.of(depotNode, mainNode), Optional.empty()),
            OccupancyResource.forConflict("switcher:" + switcherNode.value()),
            depotSpawner);

    assigner.tick(provider, Instant.now());

    verify(depotSpawner, never()).spawn(any(), any(), any(), any());
  }

  /**
   * 一张出不了库的票不能占住整拍：2026-09-27 实服每 5 秒唯一的名额总给同一张被车库咽喉挡住的票， WS 在 CHT 的折返票被延后 41 次、一次都没试过。
   *
   * <p>被闭塞挡住的出库票不生成实体、不占名额；同一拍里的折返票照常去试（这里没有待命车，所以进 pending）。
   */
  @Test
  void blockedDepotTicketDoesNotStarveTheRestOfTheTick() {
    UUID lineId = UUID.randomUUID();
    UUID depotRouteId = UUID.randomUUID();
    UUID layoverRouteId = UUID.randomUUID();
    NodeId depotNode = NodeId.of("SURN:D:DEPOT:1");
    SpawnTicket depotTicket = buildTicket(depotRouteId, lineId, "R1", 0L);
    SpawnTicket layoverTicket = buildTicket(layoverRouteId, lineId, "R2", 1L);
    StorageProvider provider =
        mockProviderForRoutes(
            lineId,
            Map.of(depotRouteId, "R1", layoverRouteId, "R2"),
            Set.of(depotRouteId),
            Map.of());
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any()))
        .thenReturn(List.of(depotTicket, layoverTicket));
    when(spawnManager.snapshotQueue()).thenReturn(List.of());
    DepotSpawner depotSpawner = mock(DepotSpawner.class);
    List<String> debugMessages = new ArrayList<>();
    SimpleTicketAssigner assigner =
        createDepotGateAssigner(
            provider,
            spawnManager,
            Map.of(
                depotRouteId,
                new RouteDefinition(
                    RouteId.of("OP:L1:R1"), List.of(depotNode, NodeId.of("B")), Optional.empty()),
                layoverRouteId,
                routeDefinition("OP:L1:R2", "A")),
            depotNode,
            graphDepotThroughSwitcher(depotNode),
            OccupancyResource.forConflict("switcher:SW"),
            depotSpawner,
            mock(LayoverRegistry.class),
            debugMessages::add);

    assigner.tick(provider, Instant.now());

    verify(depotSpawner, never()).spawn(any(), any(), any(), any());
    ArgumentCaptor<SpawnTicket> requeued = ArgumentCaptor.forClass(SpawnTicket.class);
    verify(spawnManager).requeue(requeued.capture());
    assertEquals(depotTicket.id(), requeued.getValue().id());
    assertTrue(
        requeued.getValue().lastError().orElse("").startsWith("gate-blocked"),
        () -> requeued.getValue().toString());
    assertEquals(
        List.of(layoverTicket.id()),
        assigner.snapshotPendingTickets().stream().map(SpawnTicket::id).toList(),
        "折返票当拍就试了");
    assertTrue(
        debugMessages.stream().noneMatch(line -> line.contains("spawn-per-tick-limit")),
        debugMessages::toString);
  }

  /**
   * 被闭塞挡住是推迟不是失败：不消耗重试预算，并丢掉本次选的 depot（下次重新挑，backoff 才能生效）。
   *
   * <p>旧行为是 attempts + 1，重试预算用完就把票丢掉——实服一张表定出库票被咽喉挡了约 100 秒就这样作废，整个交路没了车，而它自己的容差是 300 秒。
   */
  @Test
  void gateBlockedDepotTicketKeepsItsRetryBudget() {
    UUID routeId = UUID.randomUUID();
    NodeId depotNode = NodeId.of("SURN:D:DEPOT:1");
    Instant now = Instant.now();
    SpawnTicket nearlyExhausted = buildTicket(routeId).withSelectedDepot(depotNode.value());
    for (int i = 0; i < 9; i++) {
      nearlyExhausted = nearlyExhausted.withRetry(now, "earlier-failure");
    }
    nearlyExhausted = nearlyExhausted.withSelectedDepot(depotNode.value());
    StorageProvider provider = mockProvider(routeId, true);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(nearlyExhausted));
    when(spawnManager.snapshotQueue()).thenReturn(List.of());
    SimpleTicketAssigner assigner =
        createDepotGateAssigner(
            provider,
            spawnManager,
            Map.of(
                routeId,
                new RouteDefinition(
                    RouteId.of("OP:L1:R1"), List.of(depotNode, NodeId.of("B")), Optional.empty())),
            depotNode,
            graphDepotThroughSwitcher(depotNode),
            OccupancyResource.forConflict("switcher:SW"),
            mock(DepotSpawner.class),
            mock(LayoverRegistry.class),
            message -> {});

    assigner.tick(provider, now);

    verify(spawnManager, never()).complete(any());
    ArgumentCaptor<SpawnTicket> requeued = ArgumentCaptor.forClass(SpawnTicket.class);
    verify(spawnManager).requeue(requeued.capture());
    assertEquals(9, requeued.getValue().attempts(), "max-attempts 是 10，被挡住不该把它推到上限");
    assertTrue(requeued.getValue().selectedDepotNodeId().isEmpty(), "depot 要重新挑");
  }

  /**
   * 名额仍然限实体化：两个车库的票都能出库时，一拍只生成一辆，另一张以 {@code spawn-per-tick-limit} 延后且不算失败。
   *
   * <p>这里的 spawn 本身失败了（返回空）——调用 spawn 就算用掉名额，因为区块加载与实体生成的开销已经花了。
   */
  @Test
  void spawnBudgetStillCapsMaterializationsPerTick() {
    verifyDepotBudget(DepotSpawner.ChunkStatus.READY);
  }

  /** 只读间隔发车的预测，不出票、不占进路，重复股道只加载一次，缩短轮询不重复扫描。 */
  @Test
  void intervalForecastWarmsTheDepotOnceWithoutIssuingOrReadingStorage() {
    UUID routeId = UUID.randomUUID();
    NodeId depot = NodeId.of("SURN:D:DEPOT:1");
    SpawnTicket ticket = buildTicket(routeId);
    Instant now = ticket.dueAt().minusSeconds(8);
    StorageSpawnManager manager = mock(StorageSpawnManager.class);
    when(manager.snapshotForecast(now, Duration.ofSeconds(10), 1))
        .thenReturn(List.of(ticket, ticket));
    DepotSpawner spawner = mock(DepotSpawner.class);
    when(spawner.preloadDepotChunks(depot, true)).thenReturn(DepotSpawner.ChunkStatus.LOADING);
    var definition = routeDefinition("OP:L1:R1", depot.value());
    RouteDefinitionCache cache = mockRouteDefinitions(Map.of(routeId, definition));
    var record = mock(RouteDefinitionCache.RouteRecord.class);
    Route route = mock(Route.class);
    when(route.operationType()).thenReturn(RouteOperationType.OPERATION);
    when(record.route()).thenReturn(route);
    Line line = mock(Line.class);
    when(line.metadata()).thenReturn(Map.of());
    when(record.line()).thenReturn(line);
    when(cache.findRecord(routeId)).thenReturn(Optional.of(record));
    var stop = directiveStop(routeId, 0, "CRET " + depot.value());
    when(cache.listStops(definition.id())).thenReturn(List.of(stop));
    var occupancy = mock(PreviewOccupancyManager.class);
    var assigner =
        new SimpleTicketAssigner(
            manager,
            spawner,
            occupancy,
            mock(RailGraphService.class),
            cache,
            mockRuntimeDispatchServiceAllowingSmartAdmission(),
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            mock(LayoverRegistry.class),
            null,
            Duration.ofSeconds(2),
            1,
            10);
    StorageProvider provider = mock(StorageProvider.class);
    assigner.tick(provider, now);
    assigner.tick(provider, now.plusMillis(50));
    verify(manager, times(1)).snapshotForecast(any(), any(), anyInt());
    verify(spawner).preloadDepotChunks(depot, true);
    verify(spawner, never()).spawn(any(), any(), any(), any());
    verify(manager, never()).requeue(any());
    verify(occupancy, never()).canEnterPreview(any());
    verify(provider, never()).routes();
    verify(provider, never()).routeStops();
  }

  /** 共享监督期间，第一张票等区块，第二张票仍能正常使用本轮的实体化名额。 */
  @Test
  void waitingForDepotChunksKeepsTicketAndSpawnBudget() {
    verifyDepotBudget(DepotSpawner.ChunkStatus.LOADING);
  }

  /** 预取失败只扣本票一次重试，不占本轮生成名额。 */
  @Test
  void failedDepotChunksConsumeAnAttemptButNoSpawnBudget() {
    verifyDepotBudget(DepotSpawner.ChunkStatus.FAILED);
  }

  private void verifyDepotBudget(DepotSpawner.ChunkStatus status) {
    boolean coldFirst = status != DepotSpawner.ChunkStatus.READY;
    UUID lineId = UUID.randomUUID();
    UUID routeOneId = UUID.randomUUID();
    UUID routeTwoId = UUID.randomUUID();
    NodeId depotOne = NodeId.of("SURN:D:DEPOT:1");
    NodeId depotTwo = NodeId.of("SURN:D:DEPOT:2");
    NodeId nodeA = NodeId.of("A");
    NodeId nodeB = NodeId.of("B");
    SpawnTicket depotOneTicket =
        buildTicket(routeOneId, lineId, "R1", 0L).withSelectedDepot(depotOne.value());
    SpawnTicket depotTwoTicket =
        buildTicket(routeTwoId, lineId, "R2", 1L).withSelectedDepot(depotTwo.value());
    StorageProvider provider =
        mockProviderForRoutes(
            lineId,
            Map.of(routeOneId, "R1", routeTwoId, "R2"),
            true,
            Map.of(LineSpawnMetadata.KEY_DEPOTS, List.of(depotOne.value(), depotTwo.value())));
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any()))
        .thenReturn(List.of(depotOneTicket, depotTwoTicket));
    UUID worldId = UUID.randomUUID();
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getSnapshot(worldId))
        .thenReturn(
            Optional.of(
                new RailGraphService.RailGraphSnapshot(
                    graphWithTwoDepotStarts(depotOne, depotTwo, nodeA, nodeB), Instant.now())));
    PreviewOccupancyManager occupancyManager = mock(PreviewOccupancyManager.class);
    when(occupancyManager.snapshotClaims()).thenReturn(List.of());
    when(occupancyManager.canEnterPreview(any(OccupancyRequest.class)))
        .thenAnswer(
            inv ->
                new OccupancyDecision(
                    true,
                    inv.<OccupancyRequest>getArgument(0).now(),
                    SignalAspect.PROCEED,
                    List.of()));
    DepotSpawner depotSpawner = mock(DepotSpawner.class);
    if (coldFirst) {
      when(depotSpawner.preloadDepotChunks(depotOne, false)).thenReturn(status);
    }
    when(depotSpawner.spawn(any(), any(), any(), any())).thenReturn(Optional.empty());
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            depotSpawner,
            occupancyManager,
            railGraphService,
            mockRouteDefinitions(
                Map.of(
                    routeOneId,
                    new RouteDefinition(
                        RouteId.of("OP:L1:R1"), List.of(depotOne, nodeA, nodeB), Optional.empty()),
                    routeTwoId,
                    new RouteDefinition(
                        RouteId.of("OP:L1:R2"),
                        List.of(depotTwo, nodeA, nodeB),
                        Optional.empty()))),
            mockRuntimeDispatchServiceAllowingSmartAdmission(),
            mockConfigManager(),
            registryWithDepots(worldId, depotOne, depotTwo),
            mock(LayoverRegistry.class),
            null,
            Duration.ofSeconds(1),
            1,
            2);

    assigner.tick(provider, Instant.now());

    verify(depotSpawner, times(1)).spawn(any(), any(), any(), any());
    ArgumentCaptor<SpawnTicket> requeued = ArgumentCaptor.forClass(SpawnTicket.class);
    verify(spawnManager, times(2)).requeue(requeued.capture());
    String reason =
        switch (status) {
          case READY -> "spawn-per-tick-limit";
          case LOADING -> "depot-chunks-loading";
          case FAILED -> "depot-chunks-failed";
        };
    SpawnTicket deferred =
        requeued.getAllValues().stream()
            .filter(ticket -> ticket.lastError().equals(Optional.of(reason)))
            .findFirst()
            .orElseThrow(() -> new AssertionError(requeued.getAllValues().toString()));
    assertEquals(status == DepotSpawner.ChunkStatus.FAILED ? 1 : 0, deferred.attempts());
    if (coldFirst) {
      assertEquals(depotOneTicket.id(), deferred.id());
      if (status == DepotSpawner.ChunkStatus.LOADING) {
        assertEquals(depotOneTicket.selectedDepotNodeId(), deferred.selectedDepotNodeId());
      }
      verify(depotSpawner)
          .spawn(
              any(),
              org.mockito.ArgumentMatchers.argThat(
                  ticket -> ticket.id().equals(depotTwoTicket.id())),
              any(),
              any());
    }
    if (status == DepotSpawner.ChunkStatus.FAILED) {
      // 原票再次选定同一股道，第二次失败触及上限，不能再回到队列。
      SpawnTicket retry = deferred.withSelectedDepot(depotOne.value());
      when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(retry));
      assigner.tick(provider, retry.notBefore());
      verify(depotSpawner, times(2)).preloadDepotChunks(depotOne, false);
      verify(spawnManager)
          .complete(org.mockito.ArgumentMatchers.argThat(t -> t.id().equals(retry.id())));
      verify(spawnManager, times(2)).requeue(any());
    }
  }

  @Test
  void depotGateTraceIncludesSelectedDepotAndBlockers() {
    UUID routeId = UUID.randomUUID();
    NodeId depotNode = NodeId.of("SURN:D:DEPOT:1");
    NodeId switcherNode = NodeId.of("SW");
    NodeId mainNode = NodeId.of("B");
    EdgeId depotSwitcher = EdgeId.undirected(depotNode, switcherNode);
    EdgeId switcherMain = EdgeId.undirected(switcherNode, mainNode);
    RailNode depot =
        new SignRailNode(
            depotNode,
            NodeType.DEPOT,
            new Vector(-10.0, 64.0, 0.0),
            Optional.empty(),
            Optional.empty());
    RailNode switcher =
        new SignRailNode(
            switcherNode,
            NodeType.SWITCHER,
            new Vector(0.0, 64.0, 0.0),
            Optional.empty(),
            Optional.empty());
    RailNode main =
        new SignRailNode(
            mainNode,
            NodeType.WAYPOINT,
            new Vector(10.0, 64.0, 0.0),
            Optional.empty(),
            Optional.empty());
    SimpleRailGraph graph =
        new SimpleRailGraph(
            Map.of(depotNode, depot, switcherNode, switcher, mainNode, main),
            Map.of(
                depotSwitcher,
                new RailEdge(
                    depotSwitcher, depotNode, switcherNode, 10, 8.0, true, Optional.empty()),
                switcherMain,
                new RailEdge(
                    switcherMain, switcherNode, mainNode, 10, 8.0, true, Optional.empty())),
            Set.of());
    StorageProvider provider = mockProvider(routeId, true);
    DepotSpawner depotSpawner = mock(DepotSpawner.class);
    List<String> debugMessages = new ArrayList<>();
    SimpleTicketAssigner assigner =
        createDepotGateAssigner(
            provider,
            routeId,
            depotNode,
            graph,
            new RouteDefinition(
                RouteId.of("OP:L1:R1"), List.of(depotNode, mainNode), Optional.empty()),
            OccupancyResource.forConflict("switcher:SW"),
            depotSpawner,
            debugMessages::add);

    assigner.tick(provider, Instant.now());

    verify(depotSpawner, never()).spawn(any(), any(), any(), any());
    String trace =
        debugMessages.stream()
            .filter(message -> message.startsWith("Depot gate blocked trace:"))
            .findFirst()
            .orElse("");
    assertFalse(trace.isBlank());
    assertTrue(trace.contains("ticket="));
    assertTrue(trace.contains("route=OP/L1/R1"));
    assertTrue(trace.contains("selectedDepotNodeId=" + depotNode.value()));
    assertTrue(trace.contains("candidateDepots="));
    assertTrue(trace.contains("originalFirstWaypoint=" + depotNode.value()));
    assertTrue(trace.contains("effectiveFirstWaypoint=" + depotNode.value()));
    assertTrue(trace.contains("expandedPath=[SURN:D:DEPOT:1, SW, B]"));
    assertTrue(trace.contains("authorityEdgeCount="));
    assertTrue(trace.contains("CONFLICT:switcher:SW"));
    assertTrue(trace.contains("busy-train"));
    assertTrue(trace.contains("spawnLease=held"));
    assertTrue(trace.contains("occupancyVersion="));
  }

  @Test
  void tickPrioritizesUnderloadedDepotBeforePerTickLimit() {
    UUID lineId = UUID.randomUUID();
    UUID routeOneId = UUID.randomUUID();
    UUID routeTwoId = UUID.randomUUID();
    NodeId depotOne = NodeId.of("SURN:D:DEPOT:1");
    NodeId depotTwo = NodeId.of("SURN:D:DEPOT:2");
    NodeId nodeA = NodeId.of("A");
    NodeId nodeB = NodeId.of("B");
    SpawnTicket depotOneTicket =
        buildTicket(routeOneId, lineId, "R1", 0L).withSelectedDepot(depotOne.value());
    SpawnTicket depotTwoTicket =
        buildTicket(routeTwoId, lineId, "R2", 1L).withSelectedDepot(depotTwo.value());
    StorageProvider provider =
        mockProviderForRoutes(
            lineId,
            Map.of(routeOneId, "R1", routeTwoId, "R2"),
            true,
            Map.of(LineSpawnMetadata.KEY_DEPOTS, List.of(depotOne.value(), depotTwo.value())));
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any()))
        .thenReturn(List.of(depotOneTicket, depotTwoTicket));

    UUID worldId = UUID.randomUUID();
    SimpleRailGraph graph = graphWithTwoDepotStarts(depotOne, depotTwo, nodeA, nodeB);
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getSnapshot(worldId))
        .thenReturn(Optional.of(new RailGraphService.RailGraphSnapshot(graph, Instant.now())));

    SignNodeRegistry signNodeRegistry = registryWithDepots(worldId, depotOne, depotTwo);
    PreviewOccupancyManager occupancyManager = mock(PreviewOccupancyManager.class);
    ArgumentCaptor<OccupancyRequest> requestCaptor =
        ArgumentCaptor.forClass(OccupancyRequest.class);
    when(occupancyManager.canEnterPreview(requestCaptor.capture()))
        .thenReturn(new OccupancyDecision(false, Instant.now(), SignalAspect.STOP, List.of()));

    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    RouteProgressRegistry.RouteProgressEntry activeAtDepotOne =
        new RouteProgressRegistry.RouteProgressEntry(
            "active-d1",
            routeOneId,
            RouteId.of("OP:L1:R1"),
            0,
            Optional.of(depotOne),
            Optional.empty(),
            SignalAspect.PROCEED,
            Instant.now());
    when(runtimeDispatchService.snapshotProgressEntries())
        .thenReturn(Map.of("active-d1", activeAtDepotOne));
    when(runtimeDispatchService.snapshotEffectiveStartNodes())
        .thenReturn(Map.of("active-d1", depotOne));

    RouteDefinition routeOne =
        new RouteDefinition(
            RouteId.of("OP:L1:R1"), List.of(depotOne, nodeA, nodeB), Optional.empty());
    RouteDefinition routeTwo =
        new RouteDefinition(
            RouteId.of("OP:L1:R2"), List.of(depotTwo, nodeA, nodeB), Optional.empty());
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            occupancyManager,
            railGraphService,
            mockRouteDefinitions(Map.of(routeOneId, routeOne, routeTwoId, routeTwo)),
            runtimeDispatchService,
            mockConfigManager(),
            signNodeRegistry,
            mock(LayoverRegistry.class),
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assigner.tick(provider, Instant.now());

    // 两张票都会被试（被挡住的票不占名额）；排序决定谁先试、谁先拿到实体化名额。
    OccupancyRequest first = requestCaptor.getAllValues().get(0);
    assertTrue(first.resourceList().contains(OccupancyResource.forNode(depotTwo)));
    assertFalse(first.resourceList().contains(OccupancyResource.forNode(depotOne)));
  }

  @Test
  void tickMaterializesDynamicDepotTicketsAcrossActualDepotsInSameTick() {
    UUID lineId = UUID.randomUUID();
    UUID routeOneId = UUID.randomUUID();
    UUID routeTwoId = UUID.randomUUID();
    NodeId depotOne = NodeId.of("SURN:D:DEPOT:1");
    NodeId depotTwo = NodeId.of("SURN:D:DEPOT:2");
    NodeId nodeA = NodeId.of("A");
    NodeId nodeB = NodeId.of("B");
    String dynamicDepot = "DYNAMIC:SURN:D:DEPOT:[1:2]";
    SpawnTicket first = buildTicket(routeOneId, lineId, "R1", 0L);
    SpawnTicket second = buildTicket(routeTwoId, lineId, "R2", 1L);
    StorageProvider provider =
        mockProviderForRoutes(
            lineId,
            Map.of(routeOneId, "R1", routeTwoId, "R2"),
            true,
            Map.of(LineSpawnMetadata.KEY_DEPOTS, List.of(dynamicDepot)));
    SpawnManager spawnManager = mock(SpawnManager.class);
    Instant now = Instant.parse("2026-02-01T00:00:00Z");
    when(spawnManager.pollDueTickets(eq(provider), eq(now))).thenReturn(List.of(first, second));
    when(spawnManager.snapshotQueue()).thenReturn(List.of());

    UUID worldId = UUID.randomUUID();
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getSnapshot(worldId))
        .thenReturn(
            Optional.of(
                new RailGraphService.RailGraphSnapshot(
                    graphWithTwoDepotStarts(depotOne, depotTwo, nodeA, nodeB), now)));
    SignNodeRegistry signNodeRegistry = registryWithDepots(worldId, depotOne, depotTwo);
    PreviewOccupancyManager occupancyManager = mock(PreviewOccupancyManager.class);
    when(occupancyManager.snapshotClaims()).thenReturn(List.of());
    when(occupancyManager.canEnterPreview(any(OccupancyRequest.class)))
        .thenAnswer(
            inv -> {
              OccupancyRequest request = inv.getArgument(0);
              return new OccupancyDecision(true, request.now(), SignalAspect.PROCEED, List.of());
            });

    DepotSpawner depotSpawner = mock(DepotSpawner.class);
    when(depotSpawner.spawn(eq(provider), any(), any(), eq(now))).thenReturn(Optional.empty());
    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();

    RouteDefinition routeOne =
        new RouteDefinition(
            RouteId.of("OP:L1:R1"), List.of(depotOne, nodeA, nodeB), Optional.empty());
    RouteDefinition routeTwo =
        new RouteDefinition(
            RouteId.of("OP:L1:R2"), List.of(depotOne, nodeA, nodeB), Optional.empty());
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            depotSpawner,
            occupancyManager,
            railGraphService,
            mockRouteDefinitions(Map.of(routeOneId, routeOne, routeTwoId, routeTwo)),
            runtimeDispatchService,
            mockConfigManager(),
            signNodeRegistry,
            mock(LayoverRegistry.class),
            null,
            Duration.ofSeconds(1),
            2,
            10);

    assigner.tick(provider, now);

    ArgumentCaptor<SpawnTicket> ticketCaptor = ArgumentCaptor.forClass(SpawnTicket.class);
    verify(depotSpawner, times(2)).spawn(eq(provider), ticketCaptor.capture(), any(), eq(now));
    assertEquals(
        Set.of(depotOne.value(), depotTwo.value()),
        ticketCaptor.getAllValues().stream()
            .map(ticket -> ticket.selectedDepotNodeId().orElse(""))
            .collect(java.util.stream.Collectors.toSet()));
  }

  @Test
  void tickMaterializesSparseDynamicDepotTicketsWithoutExcludedTracks() {
    UUID lineId = UUID.randomUUID();
    UUID routeOneId = UUID.randomUUID();
    UUID routeTwoId = UUID.randomUUID();
    NodeId depotOne = NodeId.of("SURN:D:DEPOT:1");
    NodeId depotTwo = NodeId.of("SURN:D:DEPOT:3");
    NodeId nodeA = NodeId.of("A");
    NodeId nodeB = NodeId.of("B");
    String dynamicDepot = "DYNAMIC:SURN:D:DEPOT:[1,3,5]";
    SpawnTicket first = buildTicket(routeOneId, lineId, "R1", 0L);
    SpawnTicket second = buildTicket(routeTwoId, lineId, "R2", 1L);
    StorageProvider provider =
        mockProviderForRoutes(
            lineId,
            Map.of(routeOneId, "R1", routeTwoId, "R2"),
            true,
            Map.of(LineSpawnMetadata.KEY_DEPOTS, List.of(dynamicDepot)));
    SpawnManager spawnManager = mock(SpawnManager.class);
    Instant now = Instant.parse("2026-02-01T00:00:00Z");
    when(spawnManager.pollDueTickets(eq(provider), eq(now))).thenReturn(List.of(first, second));
    when(spawnManager.snapshotQueue()).thenReturn(List.of());

    UUID worldId = UUID.randomUUID();
    NodeId excludedDepot = NodeId.of("SURN:D:DEPOT:2");
    SimpleRailGraph base = graphWithTwoDepotStarts(depotOne, depotTwo, nodeA, nodeB);
    Map<NodeId, RailNode> nodes = new java.util.HashMap<>();
    base.nodes().forEach(node -> nodes.put(node.id(), node));
    nodes.put(
        excludedDepot,
        new SignRailNode(
            excludedDepot,
            NodeType.DEPOT,
            new Vector(-15, 64, 0),
            Optional.empty(),
            Optional.empty()));
    Map<EdgeId, RailEdge> edges = new java.util.HashMap<>();
    base.edges().forEach(edge -> edges.put(edge.id(), edge));
    RailEdge excludedEdge =
        new RailEdge(
            EdgeId.undirected(excludedDepot, nodeA),
            excludedDepot,
            nodeA,
            10,
            20,
            true,
            Optional.empty());
    edges.put(excludedEdge.id(), excludedEdge);
    SimpleRailGraph withExcludedTrack = new SimpleRailGraph(nodes, edges, Set.of());
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getSnapshot(worldId))
        .thenReturn(Optional.of(new RailGraphService.RailGraphSnapshot(withExcludedTrack, now)));
    SignNodeRegistry signNodeRegistry = registryWithDepots(worldId, depotOne, depotTwo);
    Map<String, SignNodeRegistry.SignNodeInfo> allDepots =
        new java.util.HashMap<>(signNodeRegistry.snapshotInfos());
    allDepots.put(
        "excluded",
        new SignNodeRegistry.SignNodeInfo(
            new SignNodeDefinition(
                excludedDepot, NodeType.DEPOT, Optional.empty(), Optional.empty()),
            worldId,
            "TestWorld",
            -15,
            64,
            0));
    when(signNodeRegistry.snapshotInfos()).thenReturn(Map.copyOf(allDepots));
    PreviewOccupancyManager occupancyManager = mock(PreviewOccupancyManager.class);
    when(occupancyManager.snapshotClaims()).thenReturn(List.of());
    when(occupancyManager.canEnterPreview(any(OccupancyRequest.class)))
        .thenAnswer(
            inv -> {
              OccupancyRequest request = inv.getArgument(0);
              return new OccupancyDecision(true, request.now(), SignalAspect.PROCEED, List.of());
            });

    DepotSpawner depotSpawner = mock(DepotSpawner.class);
    when(depotSpawner.spawn(eq(provider), any(), any(), eq(now))).thenReturn(Optional.empty());
    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();

    RouteDefinition routeOne =
        new RouteDefinition(
            RouteId.of("OP:L1:R1"), List.of(depotOne, nodeA, nodeB), Optional.empty());
    RouteDefinition routeTwo =
        new RouteDefinition(
            RouteId.of("OP:L1:R2"), List.of(depotOne, nodeA, nodeB), Optional.empty());
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            depotSpawner,
            occupancyManager,
            railGraphService,
            mockRouteDefinitions(Map.of(routeOneId, routeOne, routeTwoId, routeTwo)),
            runtimeDispatchService,
            mockConfigManager(),
            signNodeRegistry,
            mock(LayoverRegistry.class),
            null,
            Duration.ofSeconds(1),
            2,
            10);

    assigner.tick(provider, now);

    ArgumentCaptor<SpawnTicket> ticketCaptor = ArgumentCaptor.forClass(SpawnTicket.class);
    verify(depotSpawner, times(2)).spawn(eq(provider), ticketCaptor.capture(), any(), eq(now));
    assertEquals(
        Set.of(depotOne.value(), depotTwo.value()),
        ticketCaptor.getAllValues().stream()
            .map(ticket -> ticket.selectedDepotNodeId().orElse(""))
            .collect(java.util.stream.Collectors.toSet()));
  }

  @Test
  void tickBuildsTrainNameFromDestinationCodeForCretSpawn() {
    UUID lineId = UUID.randomUUID();
    UUID routeId = UUID.randomUUID();
    UUID stationId = UUID.randomUUID();
    NodeId depotNode = NodeId.of("SURN:D:DEPOT:1");
    NodeId stationNode = NodeId.of("SURN:S:DST:1");
    StorageProvider provider =
        mockProviderForRouteWithStationDestination(lineId, routeId, stationId, depotNode, "DST");
    SpawnTicket ticket = buildTicket(routeId, lineId, "R1", 0L);
    SpawnManager spawnManager = mock(SpawnManager.class);
    Instant now = Instant.parse("2026-02-01T00:00:00Z");
    when(spawnManager.pollDueTickets(eq(provider), eq(now))).thenReturn(List.of(ticket));
    when(spawnManager.snapshotQueue()).thenReturn(List.of());

    UUID worldId = UUID.randomUUID();
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getSnapshot(worldId))
        .thenReturn(
            Optional.of(
                new RailGraphService.RailGraphSnapshot(
                    graphWithSingleEdge(depotNode, stationNode), now)));
    SignNodeRegistry signNodeRegistry = registryWithDepot(worldId, depotNode);
    PreviewOccupancyManager occupancyManager = mock(PreviewOccupancyManager.class);
    when(occupancyManager.snapshotClaims()).thenReturn(List.of());
    when(occupancyManager.canEnterPreview(any(OccupancyRequest.class)))
        .thenAnswer(
            inv -> {
              OccupancyRequest request = inv.getArgument(0);
              return new OccupancyDecision(true, request.now(), SignalAspect.PROCEED, List.of());
            });

    DepotSpawner depotSpawner = mock(DepotSpawner.class);
    when(depotSpawner.spawn(eq(provider), any(), any(), eq(now))).thenReturn(Optional.empty());
    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    RouteDefinition route =
        new RouteDefinition(
            RouteId.of("OP:L1:R1"), List.of(depotNode, stationNode), Optional.empty());
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            depotSpawner,
            occupancyManager,
            railGraphService,
            mockRouteDefinitions(Map.of(routeId, route)),
            runtimeDispatchService,
            mockConfigManager(),
            signNodeRegistry,
            mock(LayoverRegistry.class),
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assigner.tick(provider, now);

    ArgumentCaptor<String> trainNameCaptor = ArgumentCaptor.forClass(String.class);
    verify(depotSpawner).spawn(eq(provider), any(), trainNameCaptor.capture(), eq(now));
    assertTrue(
        trainNameCaptor.getValue().startsWith("OP-L1-LD-"),
        "列车名目的地位应使用目的地 code 的首字母，而不是站名或 route 名");
  }

  @Test
  void tickOperationRouteWithCretStillSpawnsWhenLineHasCreateRoute() {
    UUID lineId = UUID.randomUUID();
    UUID operationRouteId = UUID.randomUUID();
    UUID createRouteId = UUID.randomUUID();
    NodeId depotNode = NodeId.of("SURN:D:DEPOT:1");
    NodeId nodeA = NodeId.of("A");
    NodeId nodeB = NodeId.of("B");
    SpawnTicket ticket = buildTicket(operationRouteId, lineId, "OP-1", 0L);
    StorageProvider provider =
        mockProviderForOperationAndCreateRoute(lineId, operationRouteId, createRouteId);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));

    UUID worldId = UUID.randomUUID();
    RailNode depot =
        new SignRailNode(
            depotNode,
            NodeType.DEPOT,
            new Vector(-10.0, 64.0, 0.0),
            Optional.empty(),
            Optional.empty());
    RailNode a =
        new SignRailNode(
            nodeA,
            NodeType.WAYPOINT,
            new Vector(0.0, 64.0, 0.0),
            Optional.empty(),
            Optional.empty());
    RailNode b =
        new SignRailNode(
            nodeB,
            NodeType.WAYPOINT,
            new Vector(10.0, 64.0, 0.0),
            Optional.empty(),
            Optional.empty());
    EdgeId edgeDepotA = EdgeId.undirected(depotNode, nodeA);
    EdgeId edgeAB = EdgeId.undirected(nodeA, nodeB);
    SimpleRailGraph graph =
        new SimpleRailGraph(
            Map.of(depotNode, depot, nodeA, a, nodeB, b),
            Map.of(
                edgeDepotA,
                new RailEdge(edgeDepotA, depotNode, nodeA, 10, 8.0, true, Optional.empty()),
                edgeAB,
                new RailEdge(edgeAB, nodeA, nodeB, 10, 8.0, true, Optional.empty())),
            java.util.Set.of());
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getSnapshot(worldId))
        .thenReturn(Optional.of(new RailGraphService.RailGraphSnapshot(graph, Instant.now())));

    SignNodeRegistry signNodeRegistry = mock(SignNodeRegistry.class);
    SignNodeRegistry.SignNodeInfo depotInfo =
        new SignNodeRegistry.SignNodeInfo(
            new SignNodeDefinition(depotNode, NodeType.DEPOT, Optional.empty(), Optional.empty()),
            worldId,
            "TestWorld",
            0,
            64,
            0);
    when(signNodeRegistry.snapshotInfos()).thenReturn(Map.of("depot", depotInfo));

    PreviewOccupancyManager occupancyManager = mock(PreviewOccupancyManager.class);
    when(occupancyManager.canEnterPreview(any(OccupancyRequest.class)))
        .thenReturn(new OccupancyDecision(false, Instant.now(), SignalAspect.STOP, List.of()));
    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.findCandidates(any())).thenReturn(List.of());
    RouteDefinition route =
        new RouteDefinition(
            RouteId.of("OP:L1:OP-1"), List.of(depotNode, nodeA, nodeB), Optional.empty());
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            occupancyManager,
            railGraphService,
            mockRouteDefinitions(Map.of(operationRouteId, route)),
            mockRuntimeDispatchServiceAllowingSmartAdmission(),
            mockConfigManager(),
            signNodeRegistry,
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assigner.tick(provider, Instant.now());

    verify(occupancyManager).canEnterPreview(any(OccupancyRequest.class));
    assertEquals(
        0,
        assigner.snapshotPendingTickets().size(),
        "CRET 运营 route 不应因 CREATE route 存在而转入 Layover");
  }

  @Test
  void depotSpawnDoesNotAcquireOccupancyBeforeGroupCreation() {
    UUID routeId = UUID.randomUUID();
    NodeId depotNode = NodeId.of("SURN:D:DEPOT:1");
    NodeId nextNode = NodeId.of("B");
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, true);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));
    when(spawnManager.snapshotQueue()).thenReturn(List.of());

    UUID worldId = UUID.randomUUID();
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getSnapshot(worldId))
        .thenReturn(
            Optional.of(
                new RailGraphService.RailGraphSnapshot(
                    graphWithSingleEdge(depotNode, nextNode), Instant.now())));

    SignNodeRegistry signNodeRegistry = registryWithDepot(worldId, depotNode);
    PreviewOccupancyManager occupancyManager = mock(PreviewOccupancyManager.class);
    when(occupancyManager.snapshotClaims()).thenReturn(List.of());
    when(occupancyManager.canEnterPreview(any(OccupancyRequest.class)))
        .thenAnswer(
            inv -> {
              OccupancyRequest request = inv.getArgument(0);
              return new OccupancyDecision(true, request.now(), SignalAspect.PROCEED, List.of());
            });
    when(occupancyManager.acquire(any(OccupancyRequest.class)))
        .thenAnswer(
            inv -> {
              OccupancyRequest request = inv.getArgument(0);
              return new OccupancyDecision(true, request.now(), SignalAspect.PROCEED, List.of());
            });

    DepotSpawner depotSpawner = mock(DepotSpawner.class);
    when(depotSpawner.spawn(any(), any(), any(), any())).thenReturn(Optional.empty());
    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            depotSpawner,
            occupancyManager,
            railGraphService,
            mockRouteDefinitions(
                Map.of(
                    routeId,
                    new RouteDefinition(
                        RouteId.of("OP:L1:R1"), List.of(depotNode, nextNode), Optional.empty()))),
            runtimeDispatchService,
            mockConfigManager(),
            signNodeRegistry,
            mock(LayoverRegistry.class),
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assigner.tick(provider, Instant.now());

    InOrder inOrder = inOrder(occupancyManager, depotSpawner);
    inOrder.verify(occupancyManager).canEnterPreview(any(OccupancyRequest.class));
    inOrder.verify(depotSpawner).spawn(any(), any(), any(), any());
    verify(spawnManager, never()).complete(any());
    verify(occupancyManager, never()).canEnter(any(OccupancyRequest.class));
    verify(occupancyManager, never()).acquire(any(OccupancyRequest.class));
    verify(spawnManager).requeue(any(SpawnTicket.class));

    when(runtimeDispatchService.captureReadyStartupRecoveryEpoch())
        .thenReturn(OptionalLong.empty());
    assigner.tick(provider, Instant.now().plusSeconds(1));

    verify(depotSpawner, times(1)).spawn(any(), any(), any(), any());
    verify(spawnManager, times(2)).requeue(any(SpawnTicket.class));
  }

  @Test
  void materializedSpawnWritesRollbackMarkerBeforeFallibleInitializationAndReassertsItOnFailure() {
    MutableTrainTags trainTags = new MutableTrainTags();
    RuntimeTrainHandle train = mock(RuntimeTrainHandle.class);
    when(train.properties()).thenReturn(trainTags.properties());
    DepotSpawner.MaterializedSpawn materializedSpawn =
        new DepotSpawner.MaterializedSpawn(
            train,
            () -> {
              assertTrue(
                  trainTags.hasTag(TrainSpawnTagInitializer.TAG_MATERIALIZED_ROLLBACK_PENDING),
                  "可失败初始化开始前必须已建立持久化回滚边界");
              TrainTagHelper.removeTagKey(
                  trainTags.properties(),
                  TrainSpawnTagInitializer.TAG_MATERIALIZED_ROLLBACK_PENDING);
              throw new IllegalStateException("test-initializer-failure");
            });

    assertThrows(
        IllegalStateException.class,
        () ->
            SimpleTicketAssigner.initializeMaterializedSpawnWithRollbackMarker(materializedSpawn));

    assertTrue(
        trainTags.hasTag(TrainSpawnTagInitializer.TAG_MATERIALIZED_ROLLBACK_PENDING),
        "initializer 删除 marker 后抛错时必须在 finally 中恢复墓碑");
  }

  @Test
  void tickKeepsMaterializedDepotSpawnPendingUntilFootprintPromotion() {
    UUID routeId = UUID.randomUUID();
    NodeId depotNode = NodeId.of("SURN:D:DEPOT:1");
    NodeId nextNode = NodeId.of("B");
    SpawnTicket ticket = buildTicket(routeId);
    StorageProvider provider = mockProvider(routeId, true);
    SpawnManager spawnManager = mock(SpawnManager.class);
    Instant spawnedAt = Instant.parse("2026-07-31T00:00:00Z");
    when(spawnManager.pollDueTickets(eq(provider), eq(spawnedAt))).thenReturn(List.of(ticket));
    when(spawnManager.pollDueTickets(eq(provider), eq(spawnedAt.plusSeconds(1))))
        .thenReturn(List.of());
    when(spawnManager.snapshotQueue()).thenReturn(List.of());

    UUID worldId = UUID.randomUUID();
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getSnapshot(worldId))
        .thenReturn(
            Optional.of(
                new RailGraphService.RailGraphSnapshot(
                    graphWithSingleEdge(depotNode, nextNode), spawnedAt)));
    SignNodeRegistry signNodeRegistry = registryWithDepot(worldId, depotNode);

    PreviewOccupancyManager occupancyManager = mock(PreviewOccupancyManager.class);
    when(occupancyManager.snapshotClaims()).thenReturn(List.of());
    when(occupancyManager.canEnterPreview(any(OccupancyRequest.class)))
        .thenAnswer(
            invocation -> {
              OccupancyRequest request = invocation.getArgument(0);
              return new OccupancyDecision(true, request.now(), SignalAspect.PROCEED, List.of());
            });
    when(occupancyManager.canEnter(any(OccupancyRequest.class)))
        .thenAnswer(
            invocation -> {
              OccupancyRequest request = invocation.getArgument(0);
              return new OccupancyDecision(true, request.now(), SignalAspect.PROCEED, List.of());
            });
    when(occupancyManager.acquire(any(OccupancyRequest.class)))
        .thenAnswer(
            invocation -> {
              OccupancyRequest request = invocation.getArgument(0);
              return new OccupancyDecision(true, request.now(), SignalAspect.PROCEED, List.of());
            });

    MutableTrainTags trainTags = new MutableTrainTags();
    TrainProperties properties = trainTags.properties();
    RuntimeTrainHandle train = mock(RuntimeTrainHandle.class);
    when(train.isValid()).thenReturn(true);
    when(train.properties()).thenReturn(properties);
    DepotSpawner depotSpawner = mock(DepotSpawner.class);
    when(depotSpawner.spawn(eq(provider), eq(ticket), anyString(), eq(spawnedAt)))
        .thenReturn(Optional.of(new DepotSpawner.MaterializedSpawn(train, () -> {})));

    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    when(runtimeDispatchService.expectedMaterializedSpawnStatus(
            any(RuntimeTrainHandle.class), eq(1L)))
        .thenReturn(
            RuntimeDispatchService.ExpectedMaterializedSpawnStatus.PROVISIONAL,
            RuntimeDispatchService.ExpectedMaterializedSpawnStatus.PROMOTED);

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            depotSpawner,
            occupancyManager,
            railGraphService,
            mockRouteDefinitions(
                Map.of(
                    routeId,
                    new RouteDefinition(
                        RouteId.of("OP:L1:R1"), List.of(depotNode, nextNode), Optional.empty()))),
            runtimeDispatchService,
            mockConfigManager(),
            signNodeRegistry,
            mock(LayoverRegistry.class),
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assigner.tick(provider, spawnedAt);

    verify(depotSpawner).spawn(eq(provider), eq(ticket), anyString(), eq(spawnedAt));
    verify(runtimeDispatchService).refreshSignal(train);
    verify(spawnManager, never()).complete(any(SpawnTicket.class));
    verify(spawnManager, never()).requeue(any(SpawnTicket.class));
    verify(train, never()).destroy();
    assertTrue(
        trainTags.hasTag(TrainSpawnTagInitializer.TAG_MATERIALIZED_ROLLBACK_PENDING),
        "等待 footprint promotion 时必须保留跨重启事务墓碑");

    doAnswer(
            invocation -> {
              assertTrue(
                  trainTags.hasTag(TrainSpawnTagInitializer.TAG_MATERIALIZED_ROLLBACK_PENDING),
                  "票据提交完成前不得清除实体化事务墓碑");
              return null;
            })
        .when(spawnManager)
        .complete(ticket);

    assigner.tick(provider, spawnedAt.plusSeconds(1));

    verify(runtimeDispatchService, times(2)).refreshSignal(train);
    verify(spawnManager).complete(ticket);
    verify(spawnManager, never()).requeue(any(SpawnTicket.class));
    verify(depotSpawner, times(1)).spawn(any(), any(), anyString(), any());
    verify(train, never()).destroy();
    assertFalse(
        trainTags.hasTag(TrainSpawnTagInitializer.TAG_MATERIALIZED_ROLLBACK_PENDING),
        "票据成功提交后必须清除实体化事务墓碑");
  }

  /** 驾驶员要从车库接车：出车后在第一拍信号之前挂上发车门控，车停在车库股道上；不要求时不挂。 */
  @Test
  void depotSpawnHoldAcquiresTheDriverPickupGateBeforeTheFirstSignalRefresh() {
    for (boolean hold : new boolean[] {true, false}) {
      UUID routeId = UUID.randomUUID();
      NodeId depotNode = NodeId.of("SURN:D:DEPOT:1");
      NodeId nextNode = NodeId.of("B");
      SpawnTicket ticket = buildTicket(routeId);
      StorageProvider provider = mockProvider(routeId, true);
      SpawnManager spawnManager = mock(SpawnManager.class);
      Instant spawnedAt = Instant.parse("2026-07-31T00:00:00Z");
      when(spawnManager.pollDueTickets(eq(provider), eq(spawnedAt))).thenReturn(List.of(ticket));
      when(spawnManager.snapshotQueue()).thenReturn(List.of());

      UUID worldId = UUID.randomUUID();
      RailGraphService railGraphService = mock(RailGraphService.class);
      when(railGraphService.getSnapshot(worldId))
          .thenReturn(
              Optional.of(
                  new RailGraphService.RailGraphSnapshot(
                      graphWithSingleEdge(depotNode, nextNode), spawnedAt)));
      PreviewOccupancyManager occupancyManager = mock(PreviewOccupancyManager.class);
      when(occupancyManager.snapshotClaims()).thenReturn(List.of());
      org.mockito.stubbing.Answer<OccupancyDecision> allow =
          invocation -> {
            OccupancyRequest request = invocation.getArgument(0);
            return new OccupancyDecision(true, request.now(), SignalAspect.PROCEED, List.of());
          };
      when(occupancyManager.canEnterPreview(any(OccupancyRequest.class))).thenAnswer(allow);
      when(occupancyManager.canEnter(any(OccupancyRequest.class))).thenAnswer(allow);
      when(occupancyManager.acquire(any(OccupancyRequest.class))).thenAnswer(allow);

      MutableTrainTags trainTags = new MutableTrainTags();
      RuntimeTrainHandle train = mock(RuntimeTrainHandle.class);
      when(train.isValid()).thenReturn(true);
      when(train.properties()).thenReturn(trainTags.properties());
      DepotSpawner depotSpawner = mock(DepotSpawner.class);
      when(depotSpawner.spawn(eq(provider), eq(ticket), anyString(), eq(spawnedAt)))
          .thenReturn(Optional.of(new DepotSpawner.MaterializedSpawn(train, () -> {})));
      RuntimeDispatchService runtimeDispatchService =
          mockRuntimeDispatchServiceAllowingSmartAdmission();

      SimpleTicketAssigner assigner =
          new SimpleTicketAssigner(
              spawnManager,
              depotSpawner,
              occupancyManager,
              railGraphService,
              mockRouteDefinitions(
                  Map.of(
                      routeId,
                      new RouteDefinition(
                          RouteId.of("OP:L1:R1"), List.of(depotNode, nextNode), Optional.empty()))),
              runtimeDispatchService,
              mockConfigManager(),
              registryWithDepot(worldId, depotNode),
              mock(LayoverRegistry.class),
              null,
              Duration.ofSeconds(1),
              1,
              10);
      List<String> asked = new ArrayList<>();
      assigner.setDepotSpawnHold(
          (heldTicket, trainName) -> {
            asked.add(trainName);
            return hold;
          });

      assigner.tick(provider, spawnedAt);

      assertEquals(1, asked.size(), "每次出车问一次");
      verify(runtimeDispatchService).refreshSignal(train);
      if (hold) {
        InOrder order = inOrder(runtimeDispatchService);
        order
            .verify(runtimeDispatchService)
            .acquireDepartureGate(
                eq(asked.get(0)), eq(SimpleTicketAssigner.DRIVER_PICKUP_GATE), anyString());
        order.verify(runtimeDispatchService).refreshSignal(train);
      } else {
        verify(runtimeDispatchService, never())
            .acquireDepartureGate(anyString(), anyString(), anyString());
      }
    }
  }

  /** 手动提前出车：出库后在第一拍信号之前挂上门控，停在车库等计划时刻；门控快到兜底失效时重挂，到点放行并刷新信号。 */
  @Test
  void earlySpawnWaitsAtTheDepotUntilItsPlannedDeparture() {
    UUID routeId = UUID.randomUUID();
    NodeId depotNode = NodeId.of("SURN:D:DEPOT:1");
    NodeId nextNode = NodeId.of("B");
    Instant spawnedAt = Instant.parse("2026-07-31T00:00:00Z");
    SpawnTicket planned = buildTicket(routeId);
    SpawnTicket ticket =
        new SpawnTicket(
            planned.id(),
            planned.service(),
            spawnedAt.plusSeconds(300),
            spawnedAt,
            0,
            0L,
            Optional.empty(),
            Optional.empty(),
            Optional.of("TIMETABLE-TT1-R1-001-2026-07-31"),
            TripSource.MANUAL,
            0);
    StorageProvider provider = mockProvider(routeId, true);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), eq(spawnedAt))).thenReturn(List.of(ticket));
    when(spawnManager.pollDueTickets(
            eq(provider),
            org.mockito.ArgumentMatchers.argThat(at -> at != null && at.isAfter(spawnedAt))))
        .thenReturn(List.of());
    when(spawnManager.snapshotQueue()).thenReturn(List.of());

    UUID worldId = UUID.randomUUID();
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getSnapshot(worldId))
        .thenReturn(
            Optional.of(
                new RailGraphService.RailGraphSnapshot(
                    graphWithSingleEdge(depotNode, nextNode), spawnedAt)));
    PreviewOccupancyManager occupancyManager = mock(PreviewOccupancyManager.class);
    when(occupancyManager.snapshotClaims()).thenReturn(List.of());
    org.mockito.stubbing.Answer<OccupancyDecision> allow =
        invocation -> {
          OccupancyRequest request = invocation.getArgument(0);
          return new OccupancyDecision(true, request.now(), SignalAspect.PROCEED, List.of());
        };
    when(occupancyManager.canEnterPreview(any(OccupancyRequest.class))).thenAnswer(allow);
    when(occupancyManager.canEnter(any(OccupancyRequest.class))).thenAnswer(allow);
    when(occupancyManager.acquire(any(OccupancyRequest.class))).thenAnswer(allow);

    MutableTrainTags trainTags = new MutableTrainTags();
    RuntimeTrainHandle train = mock(RuntimeTrainHandle.class);
    when(train.isValid()).thenReturn(true);
    when(train.properties()).thenReturn(trainTags.properties());
    DepotSpawner depotSpawner = mock(DepotSpawner.class);
    when(depotSpawner.spawn(eq(provider), eq(ticket), anyString(), eq(spawnedAt)))
        .thenReturn(Optional.of(new DepotSpawner.MaterializedSpawn(train, () -> {})));
    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            depotSpawner,
            occupancyManager,
            railGraphService,
            mockRouteDefinitions(
                Map.of(
                    routeId,
                    new RouteDefinition(
                        RouteId.of("OP:L1:R1"), List.of(depotNode, nextNode), Optional.empty()))),
            runtimeDispatchService,
            mockConfigManager(),
            registryWithDepot(worldId, depotNode),
            mock(LayoverRegistry.class),
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assigner.tick(provider, spawnedAt);

    org.mockito.ArgumentCaptor<String> name = org.mockito.ArgumentCaptor.forClass(String.class);
    InOrder order = inOrder(runtimeDispatchService);
    order
        .verify(runtimeDispatchService)
        .acquireDepartureGate(
            name.capture(), eq(SimpleTicketAssigner.EARLY_SPAWN_GATE), anyString());
    order.verify(runtimeDispatchService).refreshSignal(train);
    String trainName = name.getValue();
    assertTrue(trainTags.hasTag(SimpleTicketAssigner.TAG_EARLY_SPAWN_HOLD), "放行时刻写进列车标签，重启后据此找回");
    when(runtimeDispatchService.hasDepartureGate(trainName)).thenReturn(true);

    assigner.tick(provider, spawnedAt.plusSeconds(30));
    verify(runtimeDispatchService, times(1))
        .acquireDepartureGate(
            eq(trainName), eq(SimpleTicketAssigner.EARLY_SPAWN_GATE), anyString());
    assigner.tick(provider, spawnedAt.plusSeconds(61));
    verify(runtimeDispatchService, times(2))
        .acquireDepartureGate(
            eq(trainName), eq(SimpleTicketAssigner.EARLY_SPAWN_GATE), anyString());
    verify(runtimeDispatchService, never()).releaseDepartureGate(anyString(), anyString());

    when(runtimeDispatchService.releaseDepartureGate(
            trainName, SimpleTicketAssigner.EARLY_SPAWN_GATE))
        .thenReturn(true);
    int refreshesBefore =
        org.mockito.Mockito.mockingDetails(runtimeDispatchService).getInvocations().stream()
            .filter(invocation -> invocation.getMethod().getName().equals("refreshSignal"))
            .mapToInt(invocation -> 1)
            .sum();
    assigner.tick(provider, spawnedAt.plusSeconds(300));
    verify(runtimeDispatchService)
        .releaseDepartureGate(trainName, SimpleTicketAssigner.EARLY_SPAWN_GATE);
    verify(runtimeDispatchService, times(refreshesBefore + 1)).refreshSignal(train);
    assertFalse(trainTags.hasTag(SimpleTicketAssigner.TAG_EARLY_SPAWN_HOLD), "放行后清掉标签");

    assigner.tick(provider, spawnedAt.plusSeconds(400));
    verify(runtimeDispatchService, times(1))
        .releaseDepartureGate(trainName, SimpleTicketAssigner.EARLY_SPAWN_GATE);
  }

  /** 车库防护（列检员）：设着时过了计划时刻接着扣；撤了或判定出错就放行。按票号找得到等候的车。 */
  @Test
  void depotProtectionHoldsAnEarlySpawnPastItsPlannedDeparture() {
    UUID routeId = UUID.randomUUID();
    NodeId depotNode = NodeId.of("SURN:D:DEPOT:1");
    NodeId nextNode = NodeId.of("B");
    Instant spawnedAt = Instant.parse("2026-07-31T00:00:00Z");
    SpawnTicket planned = buildTicket(routeId);
    SpawnTicket ticket =
        new SpawnTicket(
            planned.id(),
            planned.service(),
            spawnedAt.plusSeconds(300),
            spawnedAt,
            0,
            0L,
            Optional.empty(),
            Optional.empty(),
            Optional.of("TIMETABLE-TT1-R1-001-2026-07-31"),
            TripSource.MANUAL,
            0);
    StorageProvider provider = mockProvider(routeId, true);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), eq(spawnedAt))).thenReturn(List.of(ticket));
    when(spawnManager.pollDueTickets(
            eq(provider),
            org.mockito.ArgumentMatchers.argThat(at -> at != null && at.isAfter(spawnedAt))))
        .thenReturn(List.of());
    when(spawnManager.snapshotQueue()).thenReturn(List.of());

    UUID worldId = UUID.randomUUID();
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getSnapshot(worldId))
        .thenReturn(
            Optional.of(
                new RailGraphService.RailGraphSnapshot(
                    graphWithSingleEdge(depotNode, nextNode), spawnedAt)));
    PreviewOccupancyManager occupancyManager = mock(PreviewOccupancyManager.class);
    when(occupancyManager.snapshotClaims()).thenReturn(List.of());
    org.mockito.stubbing.Answer<OccupancyDecision> allow =
        invocation -> {
          OccupancyRequest request = invocation.getArgument(0);
          return new OccupancyDecision(true, request.now(), SignalAspect.PROCEED, List.of());
        };
    when(occupancyManager.canEnterPreview(any(OccupancyRequest.class))).thenAnswer(allow);
    when(occupancyManager.canEnter(any(OccupancyRequest.class))).thenAnswer(allow);
    when(occupancyManager.acquire(any(OccupancyRequest.class))).thenAnswer(allow);

    MutableTrainTags trainTags = new MutableTrainTags();
    RuntimeTrainHandle train = mock(RuntimeTrainHandle.class);
    when(train.isValid()).thenReturn(true);
    when(train.properties()).thenReturn(trainTags.properties());
    DepotSpawner depotSpawner = mock(DepotSpawner.class);
    when(depotSpawner.spawn(eq(provider), eq(ticket), anyString(), eq(spawnedAt)))
        .thenReturn(Optional.of(new DepotSpawner.MaterializedSpawn(train, () -> {})));
    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            depotSpawner,
            occupancyManager,
            railGraphService,
            mockRouteDefinitions(
                Map.of(
                    routeId,
                    new RouteDefinition(
                        RouteId.of("OP:L1:R1"), List.of(depotNode, nextNode), Optional.empty()))),
            runtimeDispatchService,
            mockConfigManager(),
            registryWithDepot(worldId, depotNode),
            mock(LayoverRegistry.class),
            null,
            Duration.ofSeconds(1),
            1,
            10);

    java.util.concurrent.atomic.AtomicBoolean protecting =
        new java.util.concurrent.atomic.AtomicBoolean(true);
    assigner.setDepotProtection(name -> protecting.get());
    assertTrue(assigner.earlySpawnTrainOf(ticket.id()).isEmpty(), "还没出车");

    assigner.tick(provider, spawnedAt);

    String trainName = assigner.earlySpawnTrainOf(ticket.id()).orElseThrow();
    when(runtimeDispatchService.hasDepartureGate(trainName)).thenReturn(true);
    assertTrue(assigner.earlySpawnTrainOf(UUID.randomUUID()).isEmpty());

    assigner.tick(provider, spawnedAt.plusSeconds(300));
    assigner.tick(provider, spawnedAt.plusSeconds(320));
    verify(runtimeDispatchService, never()).releaseDepartureGate(anyString(), anyString());
    assertTrue(trainTags.hasTag(SimpleTicketAssigner.TAG_EARLY_SPAWN_HOLD), "防护设着：过了计划时刻接着扣");

    protecting.set(false);
    assigner.tick(provider, spawnedAt.plusSeconds(325));
    verify(runtimeDispatchService)
        .releaseDepartureGate(trainName, SimpleTicketAssigner.EARLY_SPAWN_GATE);
    assertTrue(assigner.earlySpawnTrainOf(ticket.id()).isEmpty(), "放行后不再等候");
  }

  /** 车库防护判定出错时放行，不把车扣死。 */
  @Test
  void depotProtectionFailureReleasesTheTrain() {
    UUID routeId = UUID.randomUUID();
    NodeId depotNode = NodeId.of("SURN:D:DEPOT:1");
    NodeId nextNode = NodeId.of("B");
    Instant spawnedAt = Instant.parse("2026-07-31T00:00:00Z");
    SpawnTicket planned = buildTicket(routeId);
    SpawnTicket ticket =
        new SpawnTicket(
            planned.id(),
            planned.service(),
            spawnedAt.plusSeconds(300),
            spawnedAt,
            0,
            0L,
            Optional.empty(),
            Optional.empty(),
            Optional.of("TIMETABLE-TT1-R1-001-2026-07-31"),
            TripSource.MANUAL,
            0);
    StorageProvider provider = mockProvider(routeId, true);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), eq(spawnedAt))).thenReturn(List.of(ticket));
    when(spawnManager.pollDueTickets(
            eq(provider),
            org.mockito.ArgumentMatchers.argThat(at -> at != null && at.isAfter(spawnedAt))))
        .thenReturn(List.of());
    when(spawnManager.snapshotQueue()).thenReturn(List.of());

    UUID worldId = UUID.randomUUID();
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getSnapshot(worldId))
        .thenReturn(
            Optional.of(
                new RailGraphService.RailGraphSnapshot(
                    graphWithSingleEdge(depotNode, nextNode), spawnedAt)));
    PreviewOccupancyManager occupancyManager = mock(PreviewOccupancyManager.class);
    when(occupancyManager.snapshotClaims()).thenReturn(List.of());
    org.mockito.stubbing.Answer<OccupancyDecision> allow =
        invocation -> {
          OccupancyRequest request = invocation.getArgument(0);
          return new OccupancyDecision(true, request.now(), SignalAspect.PROCEED, List.of());
        };
    when(occupancyManager.canEnterPreview(any(OccupancyRequest.class))).thenAnswer(allow);
    when(occupancyManager.canEnter(any(OccupancyRequest.class))).thenAnswer(allow);
    when(occupancyManager.acquire(any(OccupancyRequest.class))).thenAnswer(allow);

    MutableTrainTags trainTags = new MutableTrainTags();
    RuntimeTrainHandle train = mock(RuntimeTrainHandle.class);
    when(train.isValid()).thenReturn(true);
    when(train.properties()).thenReturn(trainTags.properties());
    DepotSpawner depotSpawner = mock(DepotSpawner.class);
    when(depotSpawner.spawn(eq(provider), eq(ticket), anyString(), eq(spawnedAt)))
        .thenReturn(Optional.of(new DepotSpawner.MaterializedSpawn(train, () -> {})));
    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            depotSpawner,
            occupancyManager,
            railGraphService,
            mockRouteDefinitions(
                Map.of(
                    routeId,
                    new RouteDefinition(
                        RouteId.of("OP:L1:R1"), List.of(depotNode, nextNode), Optional.empty()))),
            runtimeDispatchService,
            mockConfigManager(),
            registryWithDepot(worldId, depotNode),
            mock(LayoverRegistry.class),
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assigner.setDepotProtection(
        name -> {
          throw new IllegalStateException("boom");
        });
    assigner.tick(provider, spawnedAt);
    String trainName = assigner.earlySpawnTrainOf(ticket.id()).orElseThrow();

    assigner.tick(provider, spawnedAt.plusSeconds(300));

    verify(runtimeDispatchService)
        .releaseDepartureGate(trainName, SimpleTicketAssigner.EARLY_SPAWN_GATE);
  }

  /** 重启后按列车标签找回提前出车：重新挂门控、绑回交路，到点放行并清掉标签；放行时刻已过的只清标签、不扣车。 */
  @Test
  void earlySpawnHoldsAreRestoredFromTrainTagsAfterARestart() {
    Instant now = Instant.parse("2026-07-31T00:00:00Z");
    UUID routeId = UUID.randomUUID();
    StorageProvider provider = mockProvider(routeId, true);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(any(), any())).thenReturn(List.of());
    when(spawnManager.snapshotQueue()).thenReturn(List.of());
    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    PreviewOccupancyManager occupancyManager = mock(PreviewOccupancyManager.class);
    when(occupancyManager.snapshotClaims()).thenReturn(List.of());
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            occupancyManager,
            mock(RailGraphService.class),
            mockRouteDefinitions(Map.of()),
            runtimeDispatchService,
            mockConfigManager(),
            registryWithDepot(UUID.randomUUID(), NodeId.of("SURN:D:DEPOT:1")),
            mock(LayoverRegistry.class),
            null,
            Duration.ofSeconds(1),
            1,
            10);
    List<String> restored = new ArrayList<>();
    assigner.setEarlySpawnBinding(
        new SimpleTicketAssigner.EarlySpawnBinding() {
          @Override
          public Optional<String> tokenOf(SpawnTicket ticket) {
            return Optional.empty();
          }

          @Override
          public boolean restore(String trainName, String token) {
            restored.add(trainName + "|" + token);
            return true;
          }
        });
    MutableTrainTags heldTags = new MutableTrainTags();
    when(heldTags.properties().getTrainName()).thenReturn("SURN-L1-A");
    TrainTagHelper.writeTag(
        heldTags.properties(),
        SimpleTicketAssigner.TAG_EARLY_SPAWN_HOLD,
        now.plusSeconds(300).getEpochSecond() + ";TOKEN");
    RuntimeTrainHandle held = mock(RuntimeTrainHandle.class);
    when(held.isValid()).thenReturn(true);
    when(held.properties()).thenReturn(heldTags.properties());
    MutableTrainTags staleTags = new MutableTrainTags();
    when(staleTags.properties().getTrainName()).thenReturn("SURN-L1-B");
    TrainTagHelper.writeTag(
        staleTags.properties(),
        SimpleTicketAssigner.TAG_EARLY_SPAWN_HOLD,
        String.valueOf(now.minusSeconds(5).getEpochSecond()));
    RuntimeTrainHandle stale = mock(RuntimeTrainHandle.class);
    when(stale.isValid()).thenReturn(true);
    when(stale.properties()).thenReturn(staleTags.properties());

    assigner.restoreEarlySpawnHolds(List.of(held, stale), now);

    verify(runtimeDispatchService)
        .acquireDepartureGate(
            eq("SURN-L1-A"), eq(SimpleTicketAssigner.EARLY_SPAWN_GATE), anyString());
    verify(runtimeDispatchService, never())
        .acquireDepartureGate(eq("SURN-L1-B"), anyString(), anyString());
    assertEquals(List.of("SURN-L1-A|TOKEN"), restored);
    assertTrue(heldTags.hasTag(SimpleTicketAssigner.TAG_EARLY_SPAWN_HOLD));
    assertFalse(staleTags.hasTag(SimpleTicketAssigner.TAG_EARLY_SPAWN_HOLD), "放行时刻已过，只清标签");

    assigner.restoreEarlySpawnHolds(List.of(held), now.plusSeconds(1));
    verify(runtimeDispatchService, times(1))
        .acquireDepartureGate(
            eq("SURN-L1-A"), eq(SimpleTicketAssigner.EARLY_SPAWN_GATE), anyString());
    assertEquals(1, restored.size(), "已经在扣的车不重复找回");

    when(runtimeDispatchService.hasDepartureGate("SURN-L1-A")).thenReturn(true);
    when(runtimeDispatchService.releaseDepartureGate(
            "SURN-L1-A", SimpleTicketAssigner.EARLY_SPAWN_GATE))
        .thenReturn(true);
    assigner.tick(provider, now.plusSeconds(300));
    verify(runtimeDispatchService)
        .releaseDepartureGate("SURN-L1-A", SimpleTicketAssigner.EARLY_SPAWN_GATE);
    verify(runtimeDispatchService).refreshSignal(held);
    assertFalse(heldTags.hasTag(SimpleTicketAssigner.TAG_EARLY_SPAWN_HOLD), "到点放行后清掉标签");
  }

  /** 提前出车挑股道的现场数据：别的线路从同一条固定股道出库就拒绝；车库池按占用挑空股道，正驶向车库回库的车也要留一条。 */
  @Test
  void earlySpawnTrackChoiceSeesSharedTracksAndInboundTrains() {
    UUID ownRoute = UUID.randomUUID();
    UUID otherLineRoute = UUID.randomUUID();
    UUID returnRoute = UUID.randomUUID();
    RouteDefinition otherLine =
        new RouteDefinition(
            RouteId.of("SURN:L2:DS"),
            List.of(NodeId.of("SURN:D:HHU:3"), NodeId.of("B")),
            Optional.empty());
    RouteDefinition returning =
        new RouteDefinition(
            RouteId.of("SURN:L1:RET"),
            List.of(NodeId.of("SURN:S:CCC:1"), NodeId.of("SURN:D:OFL:1")),
            Optional.empty());
    RouteDefinitionCache routeDefinitions = mock(RouteDefinitionCache.class);
    when(routeDefinitions.findById(otherLineRoute)).thenReturn(Optional.of(otherLine));
    when(routeDefinitions.listStops(otherLine.id()))
        .thenReturn(
            List.of(
                directiveStop(otherLineRoute, 0, "CRET SURN:D:HHU:3"),
                new RouteStop(
                    otherLineRoute,
                    1,
                    Optional.empty(),
                    Optional.of("B"),
                    Optional.empty(),
                    RouteStopPassType.STOP,
                    Optional.empty())));
    when(routeDefinitions.findById(returnRoute)).thenReturn(Optional.of(returning));
    when(routeDefinitions.findStop(returning.id(), 1))
        .thenReturn(Optional.of(directiveStop(returnRoute, 1, "DSTY DYNAMIC:SURN:D:OFL:[1:2]")));
    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    PreviewOccupancyManager occupancyManager = mock(PreviewOccupancyManager.class);
    when(occupancyManager.isNodeOccupied(NodeId.of("SURN:D:OFL:1"))).thenReturn(true);
    SignNodeRegistry registry = mock(SignNodeRegistry.class);
    Map<String, SignNodeRegistry.SignNodeInfo> depots = new java.util.HashMap<>();
    for (String track : List.of("SURN:D:HHU:3", "SURN:D:OFL:1", "SURN:D:OFL:2")) {
      depots.put(
          track,
          new SignNodeRegistry.SignNodeInfo(
              new SignNodeDefinition(
                  NodeId.of(track), NodeType.DEPOT, Optional.empty(), Optional.empty()),
              UUID.randomUUID(),
              "TestWorld",
              0,
              64,
              0));
    }
    when(registry.snapshotInfos()).thenReturn(depots);
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            mock(SpawnManager.class),
            mock(DepotSpawner.class),
            occupancyManager,
            mock(RailGraphService.class),
            routeDefinitions,
            runtimeDispatchService,
            mockConfigManager(),
            registry,
            mock(LayoverRegistry.class),
            null,
            Duration.ofSeconds(1),
            1,
            10);
    Instant planned = Instant.parse("2026-07-31T08:00:00Z");

    SpawnTicket otherDeparture = ticketFrom(otherLineRoute, "DS-1F_Full", "SURN:D:HHU:3");
    EarlySpawnYard.Decision shared =
        assigner.chooseEarlySpawnTrack(
            null,
            new EarlySpawnPlan(
                ticketFrom(ownRoute, "MT-2F_Short", "SURN:D:HHU:3"),
                "SURN:D:HHU:3",
                "MT-001",
                planned,
                List.of(otherDeparture),
                List.of()),
            planned);
    EarlySpawnYard.Blocker blocker = shared.blocker().orElseThrow();
    assertEquals(EarlySpawnYard.Reason.NEEDED_BY_OTHERS, blocker.reason());
    assertEquals(EarlySpawnYard.UseKind.DEPARTURE, blocker.use().orElseThrow().kind());
    assertEquals("DS-1F_Full", blocker.use().orElseThrow().subject());

    EarlySpawnPlan pool =
        new EarlySpawnPlan(
            ticketFrom(ownRoute, "MT-1N_Short", "DYNAMIC:SURN:D:OFL:[1:2]"),
            "SURN:D:OFL:1",
            "MT-002",
            planned,
            List.of(),
            List.of());
    assertEquals(
        Optional.of("SURN:D:OFL:2"),
        assigner.chooseEarlySpawnTrack(null, pool, planned).track(),
        "车库池：挑空着的股道，不用指定的那条");

    when(runtimeDispatchService.snapshotProgressEntries())
        .thenReturn(
            Map.of(
                "SURN-L1-RET",
                new RouteProgressRegistry.RouteProgressEntry(
                    "SURN-L1-RET",
                    returnRoute,
                    returning.id(),
                    0,
                    Optional.empty(),
                    Optional.empty(),
                    SignalAspect.PROCEED,
                    planned)));
    EarlySpawnYard.Blocker inbound =
        assigner.chooseEarlySpawnTrack(null, pool, planned).blocker().orElseThrow();
    assertEquals(EarlySpawnYard.UseKind.INBOUND, inbound.use().orElseThrow().kind());
    assertEquals("SURN-L1-RET", inbound.use().orElseThrow().subject());
  }

  private static RouteStop directiveStop(UUID routeId, int sequence, String directive) {
    return new RouteStop(
        routeId,
        sequence,
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        RouteStopPassType.PASS,
        Optional.of(directive));
  }

  private static SpawnTicket ticketFrom(UUID routeId, String routeCode, String depot) {
    SpawnService service =
        new SpawnService(
            new SpawnServiceKey(routeId),
            UUID.randomUUID(),
            "COMP",
            UUID.randomUUID(),
            "SURN",
            UUID.randomUUID(),
            "L1",
            routeId,
            routeCode,
            Duration.ofSeconds(60),
            depot);
    Instant at = Instant.parse("2026-07-31T07:55:00Z");
    return new SpawnTicket(
        UUID.randomUUID(), service, at, at, 0, 0L, Optional.empty(), Optional.empty());
  }

  /** 提前出车扣车：被推了一下（在动但没越过车库节点）不丢扣车、门控被清掉就重挂；越过车库节点才算开走。到点按会话号放行，留着的旧门控（不是本次挂的）也放掉。 */
  @Test
  void earlySpawnHoldSurvivesANudgeAndReleasesByGateSession() {
    Instant now = Instant.parse("2026-07-31T00:00:00Z");
    UUID routeId = UUID.randomUUID();
    StorageProvider provider = mockProvider(routeId, true);
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(any(), any())).thenReturn(List.of());
    when(spawnManager.snapshotQueue()).thenReturn(List.of());
    RuntimeDispatchService runtimeDispatchService =
        mockRuntimeDispatchServiceAllowingSmartAdmission();
    PreviewOccupancyManager occupancyManager = mock(PreviewOccupancyManager.class);
    when(occupancyManager.snapshotClaims()).thenReturn(List.of());
    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            occupancyManager,
            mock(RailGraphService.class),
            mockRouteDefinitions(Map.of()),
            runtimeDispatchService,
            mockConfigManager(),
            registryWithDepot(UUID.randomUUID(), NodeId.of("SURN:D:DEPOT:1")),
            mock(LayoverRegistry.class),
            null,
            Duration.ofSeconds(1),
            1,
            10);
    MutableTrainTags nudgedTags = new MutableTrainTags();
    when(nudgedTags.properties().getTrainName()).thenReturn("SURN-L1-A");
    TrainTagHelper.writeTag(
        nudgedTags.properties(),
        SimpleTicketAssigner.TAG_EARLY_SPAWN_HOLD,
        String.valueOf(now.plusSeconds(300).getEpochSecond()));
    RuntimeTrainHandle nudged = mock(RuntimeTrainHandle.class);
    when(nudged.isValid()).thenReturn(true);
    when(nudged.properties()).thenReturn(nudgedTags.properties());
    MutableTrainTags departedTags = new MutableTrainTags();
    when(departedTags.properties().getTrainName()).thenReturn("SURN-L1-C");
    TrainTagHelper.writeTag(
        departedTags.properties(),
        SimpleTicketAssigner.TAG_EARLY_SPAWN_HOLD,
        String.valueOf(now.plusSeconds(300).getEpochSecond()));
    RuntimeTrainHandle departed = mock(RuntimeTrainHandle.class);
    when(departed.isValid()).thenReturn(true);
    when(departed.properties()).thenReturn(departedTags.properties());
    // A 身上留着一道旧门控（不是本次挂的）：找回时记成不是自己的。
    when(runtimeDispatchService.hasDepartureGate("SURN-L1-A")).thenReturn(true);

    assigner.restoreEarlySpawnHolds(List.of(nudged, departed), now);
    verify(runtimeDispatchService, never())
        .acquireDepartureGate(eq("SURN-L1-A"), anyString(), anyString());

    when(nudged.isMoving()).thenReturn(true);
    when(departed.isMoving()).thenReturn(true);
    when(runtimeDispatchService.hasDepartureGate("SURN-L1-A")).thenReturn(false);
    when(runtimeDispatchService.snapshotProgressEntries())
        .thenReturn(
            Map.of(
                "SURN-L1-A",
                new RouteProgressRegistry.RouteProgressEntry(
                    "SURN-L1-A",
                    routeId,
                    RouteId.of("SURN:L1:R1"),
                    0,
                    Optional.empty(),
                    Optional.empty(),
                    SignalAspect.PROCEED,
                    now),
                "SURN-L1-C",
                new RouteProgressRegistry.RouteProgressEntry(
                    "SURN-L1-C",
                    routeId,
                    RouteId.of("SURN:L1:R1"),
                    1,
                    Optional.empty(),
                    Optional.empty(),
                    SignalAspect.PROCEED,
                    now)));
    assigner.tick(provider, now.plusSeconds(10));

    verify(runtimeDispatchService)
        .acquireDepartureGate(
            eq("SURN-L1-A"), eq(SimpleTicketAssigner.EARLY_SPAWN_GATE), anyString());
    assertTrue(nudgedTags.hasTag(SimpleTicketAssigner.TAG_EARLY_SPAWN_HOLD), "被推了一下，接着扣");
    assertFalse(departedTags.hasTag(SimpleTicketAssigner.TAG_EARLY_SPAWN_HOLD), "越过车库节点才算开走");

    when(runtimeDispatchService.releaseDepartureGate(
            "SURN-L1-A", SimpleTicketAssigner.EARLY_SPAWN_GATE))
        .thenReturn(true);
    assigner.tick(provider, now.plusSeconds(300));
    verify(runtimeDispatchService)
        .releaseDepartureGate("SURN-L1-A", SimpleTicketAssigner.EARLY_SPAWN_GATE);
    verify(runtimeDispatchService).refreshSignal(nudged);
  }

  /** 列车上的提前出车标签：写法读回来相同，坏写法读不出。 */
  @Test
  void earlySpawnHoldTagRoundTrips() {
    Instant at = Instant.ofEpochSecond(1_790_000_000L);
    SimpleTicketAssigner.EarlySpawnHoldTag tag =
        new SimpleTicketAssigner.EarlySpawnHoldTag(at, Optional.of("a,b,c"));

    assertEquals(Optional.of(tag), SimpleTicketAssigner.EarlySpawnHoldTag.parse(tag.format()));
    assertEquals(
        Optional.of(new SimpleTicketAssigner.EarlySpawnHoldTag(at, Optional.empty())),
        SimpleTicketAssigner.EarlySpawnHoldTag.parse(String.valueOf(at.getEpochSecond())));
    assertTrue(SimpleTicketAssigner.EarlySpawnHoldTag.parse("soon").isEmpty());
  }

  @Test
  void depotSpawnRegistersExpectedPhysicalGroupAfterAcquireBeforeSignalRefresh() {
    RuntimeDispatchService runtimeDispatchService = mock(RuntimeDispatchService.class);
    RuntimeTrainHandle train = mock(RuntimeTrainHandle.class);
    OccupancyRequest authority = mock(OccupancyRequest.class);
    List<String> order = new ArrayList<>();
    when(runtimeDispatchService.registerExpectedMaterializedSpawn(train, authority, 7L))
        .thenAnswer(
            invocation -> {
              order.add("register");
              return true;
            });

    assertTrue(
        SimpleTicketAssigner.registerExpectedMaterializedSpawnBeforeFirstRefresh(
            runtimeDispatchService, train, authority, 7L, () -> order.add("refresh")));

    assertEquals(List.of("register", "refresh"), order);

    order.clear();
    when(runtimeDispatchService.registerExpectedMaterializedSpawn(train, authority, 8L))
        .thenAnswer(
            invocation -> {
              order.add("register-rejected");
              return false;
            });
    assertFalse(
        SimpleTicketAssigner.registerExpectedMaterializedSpawnBeforeFirstRefresh(
            runtimeDispatchService, train, authority, 8L, () -> order.add("refresh")));
    assertEquals(List.of("register-rejected"), order);
  }

  @Test
  void materializedSpawnTicketWaitsOnlyWithinBoundedFootprintHydrationGrace() {
    Instant deadline = Instant.parse("2026-07-30T12:00:10Z");

    assertEquals(
        SimpleTicketAssigner.MaterializedSpawnProgress.WAIT,
        SimpleTicketAssigner.materializedSpawnProgress(
            RuntimeDispatchService.ExpectedMaterializedSpawnStatus.PROVISIONAL,
            deadline.minusMillis(1),
            deadline));
    assertEquals(
        SimpleTicketAssigner.MaterializedSpawnProgress.ROLLBACK,
        SimpleTicketAssigner.materializedSpawnProgress(
            RuntimeDispatchService.ExpectedMaterializedSpawnStatus.PROVISIONAL,
            deadline,
            deadline));
    assertEquals(
        SimpleTicketAssigner.MaterializedSpawnProgress.ROLLBACK,
        SimpleTicketAssigner.materializedSpawnProgress(
            RuntimeDispatchService.ExpectedMaterializedSpawnStatus.STALE_OR_UNKNOWN,
            deadline.minusSeconds(1),
            deadline));
    assertEquals(
        SimpleTicketAssigner.MaterializedSpawnProgress.COMPLETE,
        SimpleTicketAssigner.materializedSpawnProgress(
            RuntimeDispatchService.ExpectedMaterializedSpawnStatus.PROMOTED,
            deadline.plusSeconds(1),
            deadline));
  }

  @Test
  void rollbackRequiredMaterializedSpawnCannotReenterPromotionEvaluation() {
    assertTrue(
        SimpleTicketAssigner.shouldEvaluateMaterializedSpawnPromotion(
            SimpleTicketAssigner.PendingMaterializedSpawnPhase.AWAITING_PROMOTION));
    assertFalse(
        SimpleTicketAssigner.shouldEvaluateMaterializedSpawnPromotion(
            SimpleTicketAssigner.PendingMaterializedSpawnPhase.ROLLBACK_REQUIRED));
    assertFalse(
        SimpleTicketAssigner.shouldEvaluateMaterializedSpawnPromotion(
            SimpleTicketAssigner.PendingMaterializedSpawnPhase.AWAITING_REMOVAL));
  }

  @Test
  void materializedSpawnRollbackContainsTrainBeforeReleasingAccountingState() {
    RuntimeTrainHandle handle = mock(RuntimeTrainHandle.class);
    List<String> order = new ArrayList<>();
    doAnswer(
            invocation -> {
              order.add("stop-hard");
              return null;
            })
        .when(handle)
        .stopHard();
    doAnswer(
            invocation -> {
              order.add("destroy");
              return null;
            })
        .when(handle)
        .destroy();

    boolean rolledBack =
        SimpleTicketAssigner.containMaterializedSpawnBeforeRelease(
            handle,
            () -> order.add("cancel-authority"),
            () -> order.add("release-lease"),
            () -> order.add("requeue"),
            null);

    assertTrue(rolledBack);
    assertEquals(
        List.of("stop-hard", "destroy", "cancel-authority", "release-lease", "requeue"), order);
  }

  @Test
  void materializedSpawnRollbackRetainsAccountingStateWhenHardStopFails() {
    RuntimeTrainHandle handle = mock(RuntimeTrainHandle.class);
    List<String> accountingActions = new ArrayList<>();
    List<String> diagnostics = new ArrayList<>();
    doThrow(new NoSuchMethodError("runtime-abi")).when(handle).stopHard();

    boolean rolledBack =
        SimpleTicketAssigner.containMaterializedSpawnBeforeRelease(
            handle,
            () -> accountingActions.add("cancel-authority"),
            () -> accountingActions.add("release-lease"),
            () -> accountingActions.add("requeue"),
            diagnostics::add);

    assertFalse(rolledBack);
    verify(handle, never()).destroy();
    assertTrue(accountingActions.isEmpty());
    assertTrue(diagnostics.stream().anyMatch(message -> message.contains("NoSuchMethodError")));
  }

  @Test
  void materializedSpawnRollbackDoesNotReleaseLeaseWhenAuthorityCleanupFails() {
    RuntimeTrainHandle handle = mock(RuntimeTrainHandle.class);
    List<String> order = new ArrayList<>();
    doAnswer(
            invocation -> {
              order.add("stop-hard");
              return null;
            })
        .when(handle)
        .stopHard();
    doAnswer(
            invocation -> {
              order.add("destroy");
              return null;
            })
        .when(handle)
        .destroy();

    boolean rolledBack =
        SimpleTicketAssigner.containMaterializedSpawnBeforeRelease(
            handle,
            () -> {
              order.add("cancel-authority");
              throw new NoSuchMethodError("runtime-abi");
            },
            () -> order.add("release-lease"),
            () -> order.add("requeue"),
            null);

    assertFalse(rolledBack);
    assertEquals(List.of("stop-hard", "destroy", "cancel-authority"), order);
  }

  @Test
  void tickRequeuesOperationTicketWhenCongestionHoldTriggered() {
    UUID lineId = UUID.randomUUID();
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId, lineId, "R1", 0L);
    StorageProvider provider =
        mockProviderForRouteOperation(
            lineId, routeId, "R1", RouteOperationType.OPERATION, "SURN:D:DEPOT:1", "B");
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));

    OccupancyManager occupancyManager = mock(OccupancyManager.class);
    when(occupancyManager.snapshotClaims()).thenReturn(List.of(congestedEdgeClaim()));

    RuntimeDispatchService runtimeDispatchService = mock(RuntimeDispatchService.class);
    when(runtimeDispatchService.snapshotProgressEntries())
        .thenReturn(congestedProgressEntries(routeId, "OP:L1:R1"));

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            occupancyManager,
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            mock(LayoverRegistry.class),
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assigner.tick(provider, Instant.now());

    ArgumentCaptor<SpawnTicket> requeued = ArgumentCaptor.forClass(SpawnTicket.class);
    verify(spawnManager).requeue(requeued.capture());
    verify(spawnManager, never()).complete(any());
    // 拥堵是线网状态，不该消耗这张票的重试预算：attempts 必须原地不动，retries 不计。
    // 否则顶住闸门约 max-attempts × retry-delay 之后票据会被 complete 掉，
    // 等网疏通了班次已经凭空少了一批——那是取消发车，不是推迟发车。
    assertEquals(ticket.attempts(), requeued.getValue().attempts(), "闸门延后不应累加 attempts");
    assertEquals(0L, assigner.snapshotDiagnostics().retries());
    // 但"拦了多少次"必须仍然可数。
    assertEquals(
        1L, assigner.snapshotDiagnostics().requeueByError().getOrDefault("congestion-hold", 0L));
  }

  /**
   * 表定车次不受拥堵闸门约束：与上一条同样的拥堵现场，票换成按表出的（车次号带 {@code TIMETABLE-} 前缀），就不该因拥堵被扣。
   *
   * <p>何时发车由时刻表决定，编表时已经过冲突检查；拥堵闸门排在复用在网车之前，扣下表定班次会把折返的车留在终点。
   */
  @Test
  void timetableTicketIsNotHeldByTheCongestionGate() {
    UUID lineId = UUID.randomUUID();
    UUID routeId = UUID.randomUUID();
    SpawnTicket headway = buildTicket(routeId, lineId, "R1", 0L);
    SpawnTicket ticket =
        new SpawnTicket(
            headway.id(),
            headway.service(),
            headway.dueAt(),
            headway.notBefore(),
            headway.firstDueAt(),
            0,
            0L,
            Optional.empty(),
            Optional.empty(),
            Optional.of(SpawnTicket.TIMETABLE_TRIP_PREFIX + "SURC-Composed-R1-001-2026-09-27"),
            TripSource.SCHEDULED,
            0);
    assertTrue(ticket.timetableDriven());
    assertFalse(headway.timetableDriven(), "按间隔出的票没有车次号");
    StorageProvider provider =
        mockProviderForRouteOperation(
            lineId, routeId, "R1", RouteOperationType.OPERATION, "SURN:D:DEPOT:1", "B");
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));

    OccupancyManager occupancyManager = mock(OccupancyManager.class);
    when(occupancyManager.snapshotClaims()).thenReturn(List.of(congestedEdgeClaim()));

    RuntimeDispatchService runtimeDispatchService = mock(RuntimeDispatchService.class);
    when(runtimeDispatchService.snapshotProgressEntries())
        .thenReturn(congestedProgressEntries(routeId, "OP:L1:R1"));

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            occupancyManager,
            mock(RailGraphService.class),
            mockRouteDefinitions(routeId),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            mock(LayoverRegistry.class),
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assigner.tick(provider, Instant.now());

    assertEquals(
        0L,
        assigner.snapshotDiagnostics().requeueByError().getOrDefault("congestion-hold", 0L),
        "表定车次不该被拥堵闸门扣下");
  }

  /** 同一片拥堵现场，只有管理员加开票豁免软评分。真正出库前仍须给图定车让路。 */
  @Test
  void manualExtraStillYieldsToTimetableWhilePassengerCallKeepsCongestionGate() {
    UUID lineId = UUID.randomUUID();
    UUID routeId = UUID.randomUUID();
    SpawnTicket headway = buildTicket(routeId, lineId, "R1", 0L);
    StorageProvider provider =
        mockProviderForRouteOperation(
            lineId, routeId, "R1", RouteOperationType.CREATE, "SURN:D:DEPOT:1", "B");
    when(provider.routeStops().listByRoute(routeId))
        .thenReturn(List.of(directiveStop(routeId, 0, "CRET SURN:D:DEPOT:1")));
    for (boolean extra : List.of(false, true)) {
      String id =
          extra
              ? OnDemandTrip.formatExtra("a@SURN:A")
              : OnDemandTrip.format("a@SURN:A", Optional.empty());
      SpawnTicket ticket =
          new SpawnTicket(
              headway.id(),
              headway.service(),
              headway.dueAt(),
              headway.notBefore(),
              headway.firstDueAt(),
              0,
              0L,
              Optional.empty(),
              Optional.empty(),
              Optional.of(id),
              TripSource.ON_DEMAND,
              0);
      SpawnManager manager = mock(SpawnManager.class);
      when(manager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));
      OccupancyManager occupancy = mock(OccupancyManager.class);
      when(occupancy.snapshotClaims()).thenReturn(List.of(congestedEdgeClaim()));
      RuntimeDispatchService runtime = mock(RuntimeDispatchService.class);
      when(runtime.snapshotProgressEntries())
          .thenReturn(congestedProgressEntries(routeId, "OP:L1:R1"));
      DepotSpawner depot = mock(DepotSpawner.class);
      SimpleTicketAssigner assigner =
          new SimpleTicketAssigner(
              manager,
              depot,
              occupancy,
              mock(RailGraphService.class),
              mockRouteDefinitions(routeId),
              runtime,
              mockConfigManager(),
              mock(SignNodeRegistry.class),
              mock(LayoverRegistry.class),
              null,
              Duration.ofSeconds(1),
              1,
              10);
      assigner.setOnDemandDepotGate(ignored -> false);
      assigner.tick(provider, Instant.now());
      String reason = extra ? "call-depot-yields-timetable" : "congestion-hold";
      assertEquals(1L, assigner.snapshotDiagnostics().requeueByError().getOrDefault(reason, 0L));
      verify(manager).requeue(org.mockito.ArgumentMatchers.argThat(retry -> retry.attempts() == 0));
      verify(manager, never()).complete(any());
      org.mockito.Mockito.verifyNoInteractions(depot);
    }
  }

  @Test
  void tickAllowsReturnRouteToEnterPendingWhenCongestionHigh() {
    UUID lineId = UUID.randomUUID();
    UUID routeId = UUID.randomUUID();
    SpawnTicket ticket = buildTicket(routeId, lineId, "RET-1", 0L);
    StorageProvider provider =
        mockProviderForRouteOperation(
            lineId, routeId, "RET-1", RouteOperationType.RETURN, "A", "B");
    SpawnManager spawnManager = mock(SpawnManager.class);
    when(spawnManager.pollDueTickets(eq(provider), any())).thenReturn(List.of(ticket));

    OccupancyManager occupancyManager = mock(OccupancyManager.class);
    when(occupancyManager.snapshotClaims()).thenReturn(List.of(congestedEdgeClaim()));

    RuntimeDispatchService runtimeDispatchService = mock(RuntimeDispatchService.class);
    when(runtimeDispatchService.snapshotProgressEntries())
        .thenReturn(congestedProgressEntries(routeId, "OP:L1:RET-1"));

    LayoverRegistry layoverRegistry = mock(LayoverRegistry.class);
    when(layoverRegistry.findCandidates("A")).thenReturn(List.of());

    SimpleTicketAssigner assigner =
        new SimpleTicketAssigner(
            spawnManager,
            mock(DepotSpawner.class),
            occupancyManager,
            mock(RailGraphService.class),
            mockRouteDefinitions(Map.of(routeId, routeDefinition("OP:L1:RET-1", "A"))),
            runtimeDispatchService,
            mockConfigManager(),
            mock(SignNodeRegistry.class),
            layoverRegistry,
            null,
            Duration.ofSeconds(1),
            1,
            10);

    assigner.tick(provider, Instant.now());

    verify(spawnManager, never()).requeue(any(SpawnTicket.class));
    assertEquals(1, assigner.snapshotPendingTickets().size());
    assertEquals(0L, assigner.snapshotDiagnostics().retries());
  }

  /** 提供会真实保存增删结果的 TrainCarts tag mock，供跨 tick 生命周期断言使用。 */
  private static final class MutableTrainTags {
    private final TrainProperties properties = mock(TrainProperties.class);
    private final List<String> tags = new ArrayList<>();

    private MutableTrainTags() {
      when(properties.hasTags()).thenAnswer(invocation -> !tags.isEmpty());
      when(properties.getTags()).thenAnswer(invocation -> List.copyOf(tags));
      doAnswer(
              invocation -> {
                for (Object argument : invocation.getArguments()) {
                  if (argument instanceof String tag) {
                    tags.add(tag);
                  }
                }
                return null;
              })
          .when(properties)
          .addTags(any(String[].class));
      doAnswer(
              invocation -> {
                for (Object argument : invocation.getArguments()) {
                  if (argument instanceof String tag) {
                    tags.remove(tag);
                  }
                }
                return null;
              })
          .when(properties)
          .removeTags(any(String[].class));
    }

    private TrainProperties properties() {
      return properties;
    }

    private boolean hasTag(String key) {
      return TrainTagHelper.readTagValue(properties, key).isPresent();
    }
  }

  private static OccupancyClaim congestedEdgeClaim() {
    return new OccupancyClaim(
        OccupancyResource.forEdge(EdgeId.undirected(NodeId.of("A"), NodeId.of("B"))),
        "T-BUSY",
        Optional.empty(),
        Instant.now(),
        Duration.ZERO,
        Optional.empty());
  }

  private static Map<String, RouteProgressRegistry.RouteProgressEntry> congestedProgressEntries(
      UUID routeId, String routeValue) {
    RouteProgressRegistry.RouteProgressEntry entry1 =
        new RouteProgressRegistry.RouteProgressEntry(
            "T1",
            routeId,
            RouteId.of(routeValue),
            0,
            Optional.of(NodeId.of("B")),
            Optional.empty(),
            SignalAspect.STOP,
            Instant.now());
    RouteProgressRegistry.RouteProgressEntry entry2 =
        new RouteProgressRegistry.RouteProgressEntry(
            "T2",
            routeId,
            RouteId.of(routeValue),
            0,
            Optional.of(NodeId.of("B")),
            Optional.empty(),
            SignalAspect.STOP,
            Instant.now());
    RouteProgressRegistry.RouteProgressEntry entry3 =
        new RouteProgressRegistry.RouteProgressEntry(
            "T3",
            routeId,
            RouteId.of(routeValue),
            0,
            Optional.of(NodeId.of("B")),
            Optional.empty(),
            SignalAspect.STOP,
            Instant.now());
    return Map.of("t1", entry1, "t2", entry2, "t3", entry3);
  }
}
