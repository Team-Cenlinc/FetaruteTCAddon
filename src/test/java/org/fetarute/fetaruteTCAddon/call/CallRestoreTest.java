package org.fetarute.fetaruteTCAddon.call;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import com.bergerkiller.bukkit.tc.properties.TrainPropertiesStore;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.plugin.PluginManager;
import org.bukkit.scheduler.BukkitScheduler;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.api.event.TrainCallArrivedEvent;
import org.fetarute.fetaruteTCAddon.api.event.TrainCallDispatchedEvent;
import org.fetarute.fetaruteTCAddon.api.event.TrainCallEndedEvent;
import org.fetarute.fetaruteTCAddon.call.repository.PendingCallRepository;
import org.fetarute.fetaruteTCAddon.company.model.Line;
import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.company.model.Route;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.company.model.RoutePatternType;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.LayoverRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.ReclaimManager;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RouteProgressRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.model.TripSource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.OnDemandTrip;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SimpleTicketAssigner;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnManager;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnService;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnServiceKey;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnTicket;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.TicketAssigner;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.Timetable;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableAssignment;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableService;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableTrip;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.VehicleDuty;
import org.fetarute.fetaruteTCAddon.display.pids.PidsService;
import org.fetarute.fetaruteTCAddon.display.pids.PidsStationKey;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

/**
 * 重启后找回还没派出的叫车：票不在发车侧了就按原编号重新排车出票；票还在（重载）不动；方向没了、超时的作废并从库里删掉。
 *
 * <p>夹具：线路 WS 开了叫车，交路 DEP（车库，CRET）→ PPK → NTA，在 PPK 叫开往 NTA 的车（从车库出车）。
 */
class CallRestoreTest {

  private static final Instant T = Instant.parse("2026-10-08T12:00:00Z");
  private static final PidsStationKey PPK = new PidsStationKey("SURC", "PPK");

  private CallFixture fixture;
  private UUID routeId;
  private FetaruteTCAddon plugin;
  private PendingCallRepository stored;
  private TicketAssigner assigner;
  private SpawnManager spawnManager;
  private List<PendingCallRecord> rows;
  private RouteDefinitionCache cache;
  private Line line;
  private Operator operator;
  private MockedStatic<Bukkit> bukkit;

  @BeforeEach
  void setUp() {
    bukkit = mockStatic(Bukkit.class);
    fixture = new CallFixture(T, Map.of("allow_player_call", true));
    routeId = fixture.routeId;
    plugin = fixture.plugin;
    stored = fixture.stored;
    assigner = fixture.assigner;
    spawnManager = fixture.spawnManager;
    rows = fixture.rows;
    cache = fixture.cache;
    line = fixture.line;
    operator = fixture.operator;
  }

  @AfterEach
  void tearDown() {
    bukkit.close();
  }

  /** 直通车在北场上车。待派单的股道与发车票的上车站都必须属于北场。 */
  @Test
  void screenCallUsesBoardingAreaForTicketAndPendingRecord() {
    useRoute(
        List.of(
            stop(0, "SURC:D:DEP:1", RouteStopPassType.PASS, "CRET SURC:D:DEP:1"),
            stop(1, "SURN:S:DPB:1", RouteStopPassType.STOP, "DYNAMIC:SURN:S:DPB"),
            stop(2, "SURC:S:NTA:1", RouteStopPassType.TERMINATE, null)));
    var station = new PidsStationKey("SURN", "DPB");
    var service = new CallService(plugin);
    var scope = new CallService.Scope(station, Set.of("3"), Set.of("SURC:WS"));
    var player = mock(org.bukkit.entity.Player.class);
    when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    var direction = service.options(scope, Optional.empty(), T).getFirst().direction();
    assertEquals("3", direction.platformLabel());
    assertTrue(
        service
            .options(
                new CallService.Scope(station, Set.of("A"), scope.lines()), Optional.empty(), T)
            .isEmpty());
    var result = service.call(player, scope, direction.key());
    assertEquals(CallService.Outcome.ISSUED, result.outcome());
    var ticket = ArgumentCaptor.forClass(SpawnTicket.class);
    verify(spawnManager).requeue(ticket.capture());
    assertEquals(
        Optional.of(new CallTag(result.callId().orElseThrow(), station).format()),
        OnDemandTrip.callTagOf(ticket.getValue().serviceTripId()));
    var saved = ArgumentCaptor.forClass(PendingCallRecord.class);
    verify(stored).save(saved.capture());
    assertEquals(station, saved.getValue().station());
    assertEquals(Set.of("3"), saved.getValue().screenPlatforms());
  }

  /** 在限定线路的屏上叫车后，交路改为在上车站换线。重启时不得把同终点的其他线路当作原单。 */
  @Test
  void restoreRejectsChangedPassengerLine() {
    var scope = new CallService.Scope(PPK, Set.of("1"), Set.of("SURC:WS"));
    var service = new CallService(plugin);
    var player = mock(org.bukkit.entity.Player.class);
    when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    var direction = service.options(scope, Optional.empty(), T).getFirst().direction();
    var result = service.call(player, scope, direction.key());
    assertEquals(CallService.Outcome.ISSUED, result.outcome());
    var saved = ArgumentCaptor.forClass(PendingCallRecord.class);
    verify(stored).save(saved.capture());
    rows.add(saved.getValue());
    clearInvocations(spawnManager, stored);

    usePpkStop("CHANGE:SURN:KL");
    var restarted = new CallService(plugin);
    Instant now = saved.getValue().createdAt().plusSeconds(30);
    assertTrue(restarted.options(scope, Optional.empty(), now).isEmpty());
    restarted.restorePending(now);
    verify(spawnManager, never()).requeue(any());
    verify(stored, never()).save(any());
    verify(stored).delete(saved.getValue().id());
  }

  /** 不限股道的交路在两块屏上分别指定 3、1 道。3 道的待派单只能挡住 3 道重复叫车。 */
  @Test
  void unboundedPendingCallOnlyBlocksTheSelectedTrack() {
    usePpkStop("DYNAMIC:SURC:S:PPK");
    var service = new CallService(plugin);
    var third = new CallService.Scope(PPK, Set.of("3"), Set.of("SURC:WS"));
    var first = new CallService.Scope(PPK, Set.of("1"), third.lines());
    var player = mock(org.bukkit.entity.Player.class);
    when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    var key = service.options(third, Optional.empty(), T).getFirst().direction().key();
    assertEquals(CallService.Outcome.ISSUED, service.call(player, third, key).outcome());
    Instant now = Instant.now();
    assertEquals(
        CallRules.Outcome.ALREADY_CALLED,
        service.options(third, Optional.empty(), now).getFirst().verdict().outcome());
    var other = service.options(first, Optional.empty(), now).getFirst();
    assertEquals(CallRules.Outcome.AVAILABLE, other.verdict().outcome());
    assertEquals(CallService.Outcome.NOT_FOUND, service.call(player, first, key).outcome());
  }

  /** 旧四段键未写乘客线路，不限股道时也未写站台。原管理线路仍在时按原屏幕筛选恢复。 */
  @Test
  void legacyUnboundedCallRestoresTheOriginalTrackAndLine() {
    usePpkStop("DYNAMIC:SURC:S:PPK");
    var old = legacyCall("", "03");
    new CallService(plugin).restorePending(T);
    var saved = ArgumentCaptor.forClass(PendingCallRecord.class);
    verify(stored).save(saved.capture());
    assertEquals(old.id(), saved.getValue().id());
    assertEquals(line.id() + "|LOCAL|SURC:NTA|3|SURC:WS", saved.getValue().directionKey());
  }

  /** 即使只剩一个同终点的直通方向，也不能用它替换旧单的管理线路。 */
  @Test
  void legacyCallCannotBeReissuedOnAnotherPassengerLine() {
    var old = legacyCall("1", "1");
    usePpkStop("CHANGE:SURN:KL");
    new CallService(plugin).restorePending(T);
    verify(spawnManager, never()).requeue(any());
    verify(stored).delete(old.id());
  }

  private PendingCallRecord legacyCall(String keyTrack, String screenTrack) {
    var old =
        new PendingCallRecord(
            UUID.randomUUID(),
            UUID.randomUUID(),
            PPK,
            Set.of(screenTrack),
            line.id() + "|LOCAL|SURC:NTA|" + keyTrack,
            line.id(),
            T.minusSeconds(30),
            OptionalInt.empty());
    rows.add(old);
    return old;
  }

  /** 票不在发车侧（重启）：按原编号重新出票，叫车标签与超时起点照旧，库里那一行重新写入。 */
  @Test
  void aStoredCallWhoseTicketIsGoneIsReissuedUnderItsOwnId() {
    PendingCallRecord call = storedCall(T.minusSeconds(30));
    CallService service = new CallService(plugin);

    service.restorePending(T);

    ArgumentCaptor<SpawnTicket> ticket = ArgumentCaptor.forClass(SpawnTicket.class);
    verify(spawnManager).requeue(ticket.capture());
    assertEquals(call.id(), ticket.getValue().id());
    assertEquals(TripSource.ON_DEMAND, ticket.getValue().source());
    assertEquals(
        Optional.of(new CallTag(call.id(), PPK).format()),
        OnDemandTrip.callTagOf(ticket.getValue().serviceTripId()));
    ArgumentCaptor<PendingCallRecord> saved = ArgumentCaptor.forClass(PendingCallRecord.class);
    verify(stored).save(saved.capture());
    assertEquals(call.id(), saved.getValue().id());
    assertEquals(call.createdAt(), saved.getValue().createdAt(), "超时仍从原叫车时刻算");
    verify(stored, never()).delete(any());
  }

  /** 票还在（重载）：不重复出票。 */
  @Test
  void aStoredCallWhoseTicketIsLiveIsLeftAlone() {
    PendingCallRecord call = storedCall(T.minusSeconds(30));
    when(assigner.isTicketLive(call.id())).thenReturn(true);
    CallService service = new CallService(plugin);

    service.restorePending(T);

    verify(spawnManager, never()).requeue(any());
    verify(stored, never()).delete(any());
  }

  /** 线路关了叫车：方向没了，作废并从库里删掉。 */
  @Test
  void aStoredCallWhoseDirectionIsGoneIsDropped() {
    PendingCallRecord call = storedCall(T.minusSeconds(30));
    line = fixture.line = line(Map.of());
    CallService service = new CallService(plugin);

    service.restorePending(T);

    verify(spawnManager, never()).requeue(any());
    verify(stored).delete(call.id());
  }

  /** 找回时已经等过了超时：作废，不再出票。 */
  @Test
  void aStoredCallThatTimedOutIsDropped() {
    PendingCallRecord call = storedCall(T.minus(Duration.ofMinutes(11)));
    CallService service = new CallService(plugin);

    service.restorePending(T);

    verify(spawnManager, never()).requeue(any());
    verify(stored).delete(call.id());
  }

  /** 找回时已超时作废：发叫车结束事件（等太久撤票）。 */
  @Test
  void aTimedOutCallFiresTheEndedEvent() {
    PluginManager events = mock(PluginManager.class);
    bukkit.when(Bukkit::getPluginManager).thenReturn(events);
    PendingCallRecord call = storedCall(T.minus(Duration.ofMinutes(11)));

    new CallService(plugin).restorePending(T);

    ArgumentCaptor<Event> fired = ArgumentCaptor.forClass(Event.class);
    verify(events).callEvent(fired.capture());
    TrainCallEndedEvent ended = (TrainCallEndedEvent) fired.getValue();
    assertEquals(call.id(), ended.getCallId());
    assertEquals(Optional.of(call.playerId()), ended.getPlayerId());
    assertEquals(TrainCallEndedEvent.Reason.TIMED_OUT, ended.getReason());
    assertEquals("PPK", ended.getStationCode());
  }

  /** 派出与到站各发一次事件（下一拍发出），带着叫车的玩家；叫车单从还没派出变成已派出。到别的站、再到一次都不发。 */
  @Test
  void dispatchAndArrivalFireTheirEventsOnce() {
    PluginManager events = mock(PluginManager.class);
    bukkit.when(Bukkit::getPluginManager).thenReturn(events);
    PendingCallRecord call = storedCall(T.minusSeconds(30));
    CallService service = new CallService(plugin);
    service.restorePending(T);
    // 派出与到站事件下一拍才发：插件启用后由调度器排到主线程（这里当场执行）
    when(plugin.isEnabled()).thenReturn(true);
    BukkitScheduler scheduler = mock(BukkitScheduler.class);
    when(scheduler.runTask(eq(plugin), any(Runnable.class)))
        .thenAnswer(
            invocation -> {
              ((Runnable) invocation.getArgument(1)).run();
              return null;
            });
    bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
    assertEquals(
        Optional.of(false),
        service.snapshotOf(call.id()).map(CallService.CallSnapshot::dispatched));
    ArgumentCaptor<SpawnTicket> ticket = ArgumentCaptor.forClass(SpawnTicket.class);
    verify(spawnManager).requeue(ticket.capture());

    try (MockedStatic<TrainPropertiesStore> store = mockStatic(TrainPropertiesStore.class)) {
      store.when(() -> TrainPropertiesStore.exists("Train-1")).thenReturn(true);
      store.when(() -> TrainPropertiesStore.get("Train-1")).thenReturn(mock(TrainProperties.class));
      service.onDispatched(ticket.getValue(), "Train-1");
    }
    service.onStationArrival("Train-1", Optional.of(routeId), 2, "SURC:S:NTA:1");
    service.onStationArrival("Train-1", Optional.of(routeId), 1, "SURC:S:PPK:1");
    service.onStationArrival("Train-1", Optional.of(routeId), 1, "SURC:S:PPK:2");

    ArgumentCaptor<Event> fired = ArgumentCaptor.forClass(Event.class);
    verify(events, org.mockito.Mockito.times(2)).callEvent(fired.capture());
    TrainCallDispatchedEvent dispatched = (TrainCallDispatchedEvent) fired.getAllValues().get(0);
    assertEquals(call.id(), dispatched.getCallId());
    assertEquals(Optional.of(call.playerId()), dispatched.getPlayerId());
    assertEquals("Train-1", dispatched.getTrainName());
    assertEquals(Optional.of(routeId), dispatched.getRouteId());
    TrainCallArrivedEvent arrived = (TrainCallArrivedEvent) fired.getAllValues().get(1);
    assertEquals(call.id(), arrived.getCallId());
    assertEquals(Optional.of(call.playerId()), arrived.getPlayerId());
    assertEquals("SURC:S:PPK:1", arrived.getNodeId());

    CallService.CallSnapshot running = service.snapshotOf(call.id()).orElseThrow();
    assertTrue(running.dispatched());
    assertEquals(Optional.of("Train-1"), running.trainName());
    assertEquals(List.of(running), service.snapshotsOf(call.playerId()));
  }

  /** 首站待命车在叫车的车站接走：车派出时已经停在这一站，到站事件跟着派出事件发出（之后不会再“到达”这一站）。 */
  @Test
  void aCallServedAtTheCalledStationArrivesOnDispatch() {
    PluginManager events = mock(PluginManager.class);
    bukkit.when(Bukkit::getPluginManager).thenReturn(events);
    useRoute(
        List.of(
            stop(0, "SURC:S:PPK:1", RouteStopPassType.STOP, null),
            stop(1, "SURC:S:NTA:1", RouteStopPassType.TERMINATE, null)));
    LayoverRegistry registry = new LayoverRegistry();
    registry.register(
        "standby-1", "surc:s:ppk:1", NodeId.of("SURC:S:PPK:1"), T.minusSeconds(60), Map.of());
    when(plugin.getLayoverRegistry()).thenReturn(Optional.of(registry));
    PendingCallRecord call = storedCall(T.minusSeconds(30));
    CallService service = new CallService(plugin);
    service.restorePending(T);
    when(plugin.isEnabled()).thenReturn(true);
    BukkitScheduler scheduler = mock(BukkitScheduler.class);
    when(scheduler.runTask(eq(plugin), any(Runnable.class)))
        .thenAnswer(
            invocation -> {
              ((Runnable) invocation.getArgument(1)).run();
              return null;
            });
    bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
    ArgumentCaptor<SpawnTicket> ticket = ArgumentCaptor.forClass(SpawnTicket.class);
    verify(spawnManager).requeue(ticket.capture());

    try (MockedStatic<TrainPropertiesStore> store = mockStatic(TrainPropertiesStore.class)) {
      store.when(() -> TrainPropertiesStore.exists("standby-1")).thenReturn(true);
      store
          .when(() -> TrainPropertiesStore.get("standby-1"))
          .thenReturn(mock(TrainProperties.class));
      service.onDispatched(ticket.getValue(), "standby-1");
    }
    service.onStationArrival("standby-1", Optional.of(routeId), 0, "SURC:S:PPK:1");

    ArgumentCaptor<Event> fired = ArgumentCaptor.forClass(Event.class);
    verify(events, org.mockito.Mockito.times(2)).callEvent(fired.capture());
    assertTrue(fired.getAllValues().get(0) instanceof TrainCallDispatchedEvent);
    TrainCallArrivedEvent arrived = (TrainCallArrivedEvent) fired.getAllValues().get(1);
    assertEquals(call.id(), arrived.getCallId());
    assertEquals("SURC:S:PPK:1", arrived.getNodeId());
  }

  /** 交路查不到时按站台节点的写法认车站。 */
  @Test
  void stationNodesBelongToTheirStation() {
    assertEquals(Optional.of(PPK), CallService.stationOfNode("SURC:S:PPK:2"));
    assertEquals(Optional.of(PPK), CallService.stationOfNode("surc:s:ppk:1"));
    assertTrue(CallService.stationOfNode("SURC:D:PPK:1").isEmpty());
    assertTrue(CallService.stationOfNode("PPK").isEmpty());
  }

  /** 读库只在第一次启动时做：之后再启动（重载）不会把已删掉的叫车读回来。 */
  @Test
  void storedCallsAreReadOnlyOnce() {
    storedCall(T.minusSeconds(30));
    CallService service = new CallService(plugin);
    service.restorePending(T);
    rows.add(storedCallRecord(T.minusSeconds(5)));

    service.restorePending(T.plusSeconds(1));

    verify(stored, org.mockito.Mockito.times(1)).listAll();
  }

  /** 找回推迟到启动后 {@link CallService#RESTORE_DELAY}：现场占用重建、待命池登记做完再排车；这之前也不撤票。 */
  @Test
  void restoreWaitsForTheStartupDelay() {
    bukkit.when(Bukkit::getScheduler).thenReturn(mock(BukkitScheduler.class));
    storedCall(Instant.now().minusSeconds(30));
    CallService service = new CallService(plugin);
    service.start();
    Instant now = Instant.now();

    service.sweep(now);
    verify(spawnManager, never()).requeue(any());
    verify(stored, never()).delete(any());

    service.sweep(now.plus(CallService.RESTORE_DELAY).plusSeconds(1));
    verify(spawnManager).requeue(any());
  }

  /** 线路开关还没读到（后台读还没完成或读失败）时不找回：读不到就当方向没了，叫车会被作废。 */
  @Test
  void restoreWaitsForTheCallLines() {
    when(plugin.isEnabled()).thenReturn(true);
    BukkitScheduler scheduler = mock(BukkitScheduler.class);
    List<Runnable> queued = new ArrayList<>();
    when(scheduler.runTaskAsynchronously(eq(plugin), any(Runnable.class)))
        .thenAnswer(
            invocation -> {
              queued.add(invocation.getArgument(1));
              return null;
            });
    bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
    storedCall(Instant.now().minusSeconds(30));
    CallService service = new CallService(plugin);
    service.start();
    Instant due = Instant.now().plus(CallService.RESTORE_DELAY).plusSeconds(1);

    service.sweep(due);
    verify(spawnManager, never()).requeue(any());
    verify(stored, never()).delete(any());

    queued.remove(0).run();
    service.sweep(due.plusSeconds(1));
    verify(spawnManager).requeue(any());
  }

  /** 按表运行打开时找回只接叫来的待命车：刚重启时账本是空的，首站那辆车看着没绑交路，其实多半还担着时刻表的班。 */
  @Test
  void restoreDoesNotTakeAStandbyTrainWhenTheTimetableIsOn() {
    PendingCallRecord call = standbyOnlyRoute();
    TimetableService timetable = mock(TimetableService.class);
    when(timetable.settings())
        .thenReturn(
            new TimetableService.Settings(
                true, true, Duration.ZERO, Duration.ofSeconds(300), Duration.ZERO));
    when(timetable.dutyBindingOf(any())).thenReturn(Optional.empty());
    when(plugin.getTimetableService()).thenReturn(Optional.of(timetable));

    new CallService(plugin).restorePending(T);

    verify(spawnManager, never()).requeue(any());
    verify(stored).delete(call.id());
  }

  /** 按表运行打开时，首站等着的是叫来的车（车上有叫车标签，重启后照样认得）：找回可以接它。 */
  @Test
  void restoreTakesACalledStandbyTrainWhenTheTimetableIsOn() {
    PendingCallRecord call = standbyOnlyRoute();
    LayoverRegistry registry = new LayoverRegistry();
    registry.register(
        "called-1",
        "surc:s:aaa:1",
        NodeId.of("SURC:S:AAA:1"),
        T.minusSeconds(60),
        Map.of(SimpleTicketAssigner.TAG_CALLED_TRAIN, UUID.randomUUID() + "@SURC:NTA"));
    when(plugin.getLayoverRegistry()).thenReturn(Optional.of(registry));
    TimetableService timetable = mock(TimetableService.class);
    when(timetable.settings())
        .thenReturn(
            new TimetableService.Settings(
                true, true, Duration.ZERO, Duration.ofSeconds(300), Duration.ZERO));
    when(timetable.dutyBindingOf(any())).thenReturn(Optional.empty());
    when(plugin.getTimetableService()).thenReturn(Optional.of(timetable));

    new CallService(plugin).restorePending(T);

    ArgumentCaptor<SpawnTicket> ticket = ArgumentCaptor.forClass(SpawnTicket.class);
    verify(spawnManager).requeue(ticket.capture());
    assertEquals(call.id(), ticket.getValue().id());
  }

  /** 车库让表定：同一出库点 3 分钟内有表定出库时不从车库出车，区间生成也不行（这里没有调度图）就排不出车；区间生成一直不成时也不改走车库。 */
  @Test
  void theDepotYieldsToATimetableDeparture() {
    storedCall(T.minusSeconds(30));
    // 找回按叫车服务给的时刻判，改走车源按此刻判：两处各放一班
    TimetableService timetable =
        timetableWithDeparture(T.plusSeconds(60), Instant.now().plusSeconds(60));
    when(plugin.getTimetableService()).thenReturn(Optional.of(timetable));
    CallService service = new CallService(plugin);

    service.restorePending(T);

    verify(spawnManager, never()).requeue(any());
    assertTrue(!service.allowsDepotSpawn(ticketOnRoute()), "车库要让给表定出库，不改走车库");
  }

  /** 交路缓存重建时看不到车库，不能把未知状态解释成加开可以抢先出库。 */
  @Test
  void manualExtraWaitsForDepotDefinition() {
    var service = new CallService(plugin);
    var call = ticketOnRoute();
    var extra = extraOnRoute(call);
    when(plugin.getRouteDefinitionCache()).thenReturn(Optional.empty());
    assertTrue(!service.allowsDepotSpawn(extra));
    assertTrue(service.allowsDepotSpawn(call));
  }

  private static SpawnTicket extraOnRoute(SpawnTicket call) {
    return new SpawnTicket(
        call.id(),
        call.service(),
        T,
        T,
        T,
        0,
        0L,
        Optional.empty(),
        Optional.empty(),
        Optional.of(OnDemandTrip.formatExtra(new CallTag(call.id(), PPK).format())),
        TripSource.ON_DEMAND,
        0);
  }

  /** HHU 两线交替出库。间隔 196 秒时有短窗口，164 秒时没有；必须保留真实到达证据。 */
  @Test
  void manualExtraRequiresClearPreviousTrainAndTimeBeforeNext() {
    Instant now = Instant.now();
    var call = ticketOnRoute();
    var extra = extraOnRoute(call);
    var timetable = timetableWithDeparture();
    when(plugin.getTimetableService()).thenReturn(Optional.of(timetable));
    var table = mock(Timetable.class);
    var duty = mock(VehicleDuty.class);
    UUID tid = UUID.randomUUID();
    UUID did = UUID.randomUUID();
    LocalDate day = LocalDate.of(2026, 10, 9);
    TimetableTrip trip =
        new TimetableTrip(UUID.randomUUID(), tid, routeId, 0, "M1", 0, Optional.of(did));
    TimetableTrip next =
        new TimetableTrip(UUID.randomUUID(), tid, routeId, 1, "M2", 196, Optional.empty());
    when(table.id()).thenReturn(tid);
    when(table.duty(did)).thenReturn(Optional.of(duty));
    when(table.serviceDayOf(trip, day)).thenReturn(day);
    when(duty.tripIds()).thenReturn(List.of(trip.id()));
    var prior = new TimetableService.DueTrip(table, trip, day, now.minusSeconds(68));
    var later = new TimetableService.DueTrip(table, next, day, now.plusSeconds(128));
    when(timetable.tripsBetween(any(), any())).thenReturn(List.of(prior, later));
    var progress = mock(RouteProgressRegistry.class);
    var entry = mock(RouteProgressRegistry.RouteProgressEntry.class);
    when(plugin.getRouteProgressRegistry()).thenReturn(Optional.of(progress));
    when(timetable.runningVehicleFor(any())).thenReturn(Optional.of("train"));
    when(timetable.assignmentOf("train"))
        .thenReturn(
            Optional.of(
                new TimetableAssignment(
                    "train",
                    tid,
                    trip.id(),
                    "M1",
                    routeId,
                    Optional.of(did),
                    day,
                    prior.departure(),
                    0,
                    0)));
    when(progress.get("train")).thenReturn(Optional.of(entry));
    when(entry.trainName()).thenReturn("train");
    when(entry.routeUuid()).thenReturn(routeId);
    when(entry.currentIndex()).thenReturn(2);
    when(entry.lastUpdatedAt()).thenReturn(now);
    var service = new CallService(plugin);
    assertFalse(service.allowsDepotSpawn(extra), "只有索引不能证明出清");
    when(progress.arrivalNodeAt("train", 2)).thenReturn(Optional.of(NodeId.of("SURC:S:PPK:1")));
    assertTrue(service.allowsDepotSpawn(extra));
    assertFalse(service.allowsDepotSpawn(call), "玩家叫车保持三分钟");
    when(entry.lastUpdatedAt()).thenReturn(now.minusSeconds(40));
    assertFalse(service.allowsDepotSpawn(extra));
    when(entry.lastUpdatedAt()).thenReturn(now);
    when(timetable.tripsBetween(any(), any()))
        .thenReturn(
            List.of(prior, new TimetableService.DueTrip(table, next, day, now.plusSeconds(96))));
    assertFalse(new CallService(plugin).allowsDepotSpawn(extra), "必须给下一班留足时间");
  }

  /** 表定出库在 3 分钟开外：车库照常出车（对照）。 */
  @Test
  void aLaterTimetableDepartureDoesNotBlockTheDepot() {
    storedCall(T.minusSeconds(30));
    TimetableService timetable =
        timetableWithDeparture(
            T.plus(CallService.DEPOT_YIELD_AHEAD).plusSeconds(60),
            Instant.now().plus(CallService.DEPOT_YIELD_AHEAD).plusSeconds(60));
    when(plugin.getTimetableService()).thenReturn(Optional.of(timetable));
    CallService service = new CallService(plugin);

    service.restorePending(T);

    verify(spawnManager).requeue(any());
    assertTrue(service.allowsDepotSpawn(ticketOnRoute()));
  }

  /** 按表运行打开、同一车库的这条交路在 {@code departures} 各有一班表定出库。 */
  private TimetableService timetableWithDeparture(Instant... departures) {
    TimetableService timetable = mock(TimetableService.class);
    when(timetable.settings())
        .thenReturn(
            new TimetableService.Settings(
                true, true, Duration.ZERO, Duration.ofSeconds(300), Duration.ZERO));
    when(timetable.dutyBindingOf(any())).thenReturn(Optional.empty());
    UUID timetableId = UUID.randomUUID();
    TimetableTrip trip =
        new TimetableTrip(UUID.randomUUID(), timetableId, routeId, 0, "T1", 0, Optional.empty());
    when(timetable.tripsBetween(any(), any()))
        .thenAnswer(
            invocation -> {
              Instant from = invocation.getArgument(0);
              Instant to = invocation.getArgument(1);
              List<TimetableService.DueTrip> due = new ArrayList<>();
              for (Instant at : departures) {
                if (at.isAfter(from) && !at.isAfter(to)) {
                  due.add(
                      new TimetableService.DueTrip(
                          mock(Timetable.class), trip, LocalDate.of(2026, 10, 9), at));
                }
              }
              return due;
            });
    when(timetable.legsBetween(any(), any())).thenReturn(List.of());
    return timetable;
  }

  private SpawnTicket ticketOnRoute() {
    return new SpawnTicket(
        UUID.randomUUID(),
        new SpawnService(
            new SpawnServiceKey(routeId),
            UUID.randomUUID(),
            "SURC",
            operator.id(),
            "SURC",
            line.id(),
            "WS",
            routeId,
            "WS-N",
            Duration.ofMinutes(10),
            "SURC:D:DEP:1"),
        T,
        T,
        T,
        0,
        0L,
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        TripSource.ON_DEMAND,
        0,
        Optional.empty());
  }

  /** 回库途中的叫来的车（跑上别的回库交路）：叫车标签留着（时刻表照样不管它），不算线路的叫车车数；还在跑叫车那一趟的照常算（对照）。 */
  @Test
  void returningCalledTrainsKeepTheirTagButFreeTheLineLimit() {
    UUID returnRouteId = UUID.randomUUID();
    Route returnRoute =
        new Route(
            returnRouteId,
            "WS-D",
            line.id(),
            "WS-D",
            Optional.empty(),
            RoutePatternType.LOCAL,
            RouteOperationType.RETURN,
            Optional.empty(),
            Optional.empty(),
            Map.of(),
            T,
            T);
    when(cache.findRecord(returnRouteId))
        .thenReturn(Optional.of(new RouteDefinitionCache.RouteRecord(operator, line, returnRoute)));
    TrainProperties first = calledTrain("ret-1", returnRouteId);
    TrainProperties second = calledTrain("ret-2", returnRouteId);
    CallService returning = new CallService(plugin);
    try (MockedStatic<TrainPropertiesStore> store = mockStatic(TrainPropertiesStore.class)) {
      store.when(TrainPropertiesStore::getAll).thenReturn(List.of(first, second));
      returning.sweep(T);
    }

    assertTrue(returning.isCalledTrain("ret-1"), "回库途中仍是叫来的车");
    verify(first, never()).removeTags(any(String[].class));
    assertEquals(
        CallRules.Outcome.AVAILABLE,
        returning.options(PPK, Set.of(), Optional.empty(), T).get(0).verdict().outcome(),
        "回库途中的两辆不占线路的叫车车数（上限 2）");

    CallService serving = new CallService(plugin);
    List<TrainProperties> running =
        List.of(calledTrain("run-1", routeId), calledTrain("run-2", routeId));
    try (MockedStatic<TrainPropertiesStore> store = mockStatic(TrainPropertiesStore.class)) {
      store.when(TrainPropertiesStore::getAll).thenReturn(running);
      serving.sweep(T);
    }
    assertEquals(
        CallRules.Outcome.LINE_LIMIT,
        serving.options(PPK, Set.of(), Optional.empty(), T).get(0).verdict().outcome(),
        "还在跑叫车那一趟的两辆占满上限");
  }

  /** 折返车派出：写上叫车标签与留给这一单的标记，叫车不算派出（不删库、不通知），折返车留着等这一单的票、回收不碰；这一单的票接走它以后才算派出。 */
  @Test
  void aTurnbackTrainWaitsForItsCallTicket() {
    PendingCallRecord call = storedCall(T.minusSeconds(30));
    CallService service = new CallService(plugin);
    service.restorePending(T);
    ArgumentCaptor<SpawnTicket> callTicket = ArgumentCaptor.forClass(SpawnTicket.class);
    verify(spawnManager).requeue(callTicket.capture());
    SpawnTicket ticket = ticketOnRoute();
    SpawnTicket turnback =
        new SpawnTicket(
            UUID.randomUUID(),
            ticket.service(),
            T,
            T,
            T,
            0,
            0L,
            Optional.empty(),
            Optional.empty(),
            Optional.of(
                OnDemandTrip.format(new CallTag(call.id(), PPK).format(), Optional.empty(), true)),
            TripSource.ON_DEMAND,
            0,
            Optional.empty());
    TrainProperties properties = mock(TrainProperties.class);

    try (MockedStatic<TrainPropertiesStore> store = mockStatic(TrainPropertiesStore.class)) {
      store.when(() -> TrainPropertiesStore.exists("tb-1")).thenReturn(true);
      store.when(() -> TrainPropertiesStore.get("tb-1")).thenReturn(properties);
      service.onDispatched(turnback, "tb-1");

      verify(properties).addTags(SimpleTicketAssigner.TAG_CALL_TURNBACK + "=" + call.id());
      assertTrue(service.heldForCall("tb-1"), "折返车等这一单的票来接");
      verify(stored, never()).delete(call.id());

      service.onDispatched(callTicket.getValue(), "tb-1");
    }
    assertTrue(!service.heldForCall("tb-1"), "这一单的票接走以后不再留着");
    verify(stored).delete(call.id());
  }

  /** 折返车车源：叫车票与折返车票一起出；叫车票的票面时刻写折返车预计开出终点的时刻，两张票都从现在起可派。 */
  @Test
  void aTurnbackCallIssuesBothTicketsAndDatesTheCallTicket() {
    PendingCallRecord call = storedCall(T.minusSeconds(30));

    turnbackService().restorePending(T);

    List<SpawnTicket> tickets = requeued(2);
    SpawnTicket callTicket = tickets.get(0);
    SpawnTicket turnback = tickets.get(1);
    assertEquals(call.id(), callTicket.id());
    assertFalse(OnDemandTrip.isTurnback(callTicket.serviceTripId()));
    assertEquals(T.plusSeconds(TURNBACK_DEPART_SECONDS), callTicket.dueAt(), "票面时刻是折返车开出终点的时刻");
    assertEquals(T, callTicket.notBefore());
    assertTrue(OnDemandTrip.isTurnback(turnback.serviceTripId()));
    assertEquals(
        Optional.of(call.id().toString()), OnDemandTrip.callIdOf(turnback.serviceTripId()));
    assertEquals(OptionalInt.of(1), OnDemandTrip.entryIndexOf(turnback.serviceTripId()));
    assertEquals(T, turnback.dueAt());
  }

  /** 取消、超时撤票时一并撤掉还没派出的折返车票。 */
  @Test
  void droppingATurnbackCallWithdrawsTheTurnbackTicket() {
    PendingCallRecord cancelled = storedCall(T.minusSeconds(30));
    PendingCallRecord timedOut = storedCall(T.minusSeconds(30));
    CallService service = turnbackService();
    service.restorePending(T);
    List<SpawnTicket> tickets = requeued(4);
    UUID cancelledTurnback = turnbackTicketOf(tickets, cancelled.id());
    UUID timedOutTurnback = turnbackTicketOf(tickets, timedOut.id());
    when(assigner.isTicketLive(any())).thenReturn(true);
    when(assigner.withdraw(any())).thenReturn(true);

    assertEquals(
        CallService.CancelOutcome.CANCELLED, service.cancel(cancelled.playerId(), cancelled.id()));
    verify(assigner).withdraw(cancelledTurnback);
    verify(assigner, never()).withdraw(timedOutTurnback);

    sweep(service, T.plus(Duration.ofMinutes(20)), List.of());
    verify(assigner).withdraw(timedOut.id());
    verify(assigner).withdraw(timedOutTurnback);
    verify(stored).delete(timedOut.id());
  }

  /** 折返车票没了、车也没开出来：这一单作废；折返车已经在路上就不作废（对照）。 */
  @Test
  void aLostTurnbackDropsTheCall() {
    PendingCallRecord call = storedCall(T.minusSeconds(30));
    CallService service = turnbackService();
    service.restorePending(T);
    when(assigner.isTicketLive(call.id())).thenReturn(true);
    when(assigner.withdraw(call.id())).thenReturn(true);

    sweep(service, T.plusSeconds(1), List.of(turnbackTrain("tb-1", call.id())));
    verify(stored, never()).delete(call.id());

    sweep(service, T.plusSeconds(2), List.of());
    verify(assigner).withdraw(call.id());
    verify(stored).delete(call.id());
  }

  /** 派出时标签写不上（车还没进属性表）：补写期间不当作折返车丢了，车进了属性表就补上。 */
  @Test
  void turnbackTagsThatCannotBeWrittenYetAreRetried() {
    PendingCallRecord call = storedCall(T.minusSeconds(30));
    CallService service = turnbackService();
    service.restorePending(T);
    SpawnTicket turnback = requeued(2).get(1);
    when(assigner.isTicketLive(call.id())).thenReturn(true);
    when(assigner.withdraw(call.id())).thenReturn(true);
    TrainProperties properties = mock(TrainProperties.class);

    try (MockedStatic<TrainPropertiesStore> store = mockStatic(TrainPropertiesStore.class)) {
      store.when(() -> TrainPropertiesStore.exists("tb-1")).thenReturn(false);
      store.when(TrainPropertiesStore::getAll).thenReturn(List.of());
      service.onDispatched(turnback, "tb-1");
      service.sweep(T.plusSeconds(1));
      verify(stored, never()).delete(call.id());

      store.when(() -> TrainPropertiesStore.exists("tb-1")).thenReturn(true);
      store.when(() -> TrainPropertiesStore.get("tb-1")).thenReturn(properties);
      service.sweep(T.plusSeconds(2));
    }
    verify(properties).addTags(SimpleTicketAssigner.TAG_CALL_TURNBACK + "=" + call.id());
  }

  /** 折返车在终点等这一单的票：留着期间不派回库；就绪满 call.turnback-hold-seconds（默认 90 秒）还没被接走就作废这一单、放车回库。 */
  @Test
  void aTurnbackHeldTooLongDropsTheCallAndGoesBackToTheDepot() {
    PendingCallRecord call = storedCall(T.minusSeconds(30));
    CallService service = turnbackService();
    service.restorePending(T);
    UUID turnbackTicket = turnbackTicketOf(requeued(2), call.id());
    when(assigner.isTicketLive(any())).thenReturn(true);
    when(assigner.withdraw(any())).thenReturn(true);
    LayoverRegistry registry = new LayoverRegistry();
    registry.register(
        "tb-1",
        "surc:s:aaa:1",
        NodeId.of("SURC:S:AAA:1"),
        T,
        Map.of(
            SimpleTicketAssigner.TAG_CALLED_TRAIN,
            new CallTag(call.id(), PPK).format(),
            SimpleTicketAssigner.TAG_CALL_TURNBACK,
            call.id().toString()));
    when(plugin.getLayoverRegistry()).thenReturn(Optional.of(registry));
    ReclaimManager reclaim = mock(ReclaimManager.class);
    when(reclaim.returnCalledTrain(eq("tb-1"), any()))
        .thenReturn(ReclaimManager.CalledReturn.ASSIGNED);
    when(plugin.getReclaimManager()).thenReturn(Optional.of(reclaim));
    List<TrainProperties> trains = List.of(turnbackTrain("tb-1", call.id()));

    sweep(service, T.plusSeconds(80), trains);
    assertTrue(service.heldForCall("tb-1"));
    assertTrue(service.reservationLive(call.id().toString()));
    verify(reclaim, never()).returnCalledTrain(any(), any());
    verify(stored, never()).delete(call.id());

    sweep(service, T.plusSeconds(91), trains);
    verify(assigner).withdraw(call.id());
    verify(assigner).withdraw(turnbackTicket);
    verify(stored).delete(call.id());
    assertFalse(service.reservationLive(call.id().toString()), "这一单没了，车上的保留不再算数");
    verify(reclaim).returnCalledTrain(eq("tb-1"), any());
  }

  private static final int TURNBACK_DEPART_SECONDS = 120;

  /** 车源是折返车的叫车服务：在开往本交路首站的交路（这里借用本交路）第 1 段区间生成。 */
  private CallService turnbackService() {
    CallPlanner planner = mock(CallPlanner.class);
    CallPlanner.Plan plan =
        new CallPlanner.Plan(
            routeId,
            1,
            CallPlanner.Source.TURNBACK,
            Optional.empty(),
            OptionalInt.of(200),
            Optional.of(
                new CallPlanner.Turnback(
                    routeId,
                    new CallPlanner.Entry(1, NodeId.of("SURC:S:AAA:1"), 0L, 100L),
                    OptionalInt.of(TURNBACK_DEPART_SECONDS))));
    when(planner.plan(any(), any(), any())).thenReturn(Optional.of(plan));
    return new CallService(plugin, planner);
  }

  private List<SpawnTicket> requeued(int count) {
    ArgumentCaptor<SpawnTicket> tickets = ArgumentCaptor.forClass(SpawnTicket.class);
    verify(spawnManager, org.mockito.Mockito.times(count)).requeue(tickets.capture());
    return tickets.getAllValues();
  }

  private static UUID turnbackTicketOf(List<SpawnTicket> tickets, UUID callId) {
    return tickets.stream()
        .filter(ticket -> OnDemandTrip.isTurnback(ticket.serviceTripId()))
        .filter(
            ticket ->
                OnDemandTrip.callIdOf(ticket.serviceTripId())
                    .equals(Optional.of(callId.toString())))
        .findFirst()
        .orElseThrow()
        .id();
  }

  private static void sweep(CallService service, Instant now, List<TrainProperties> trains) {
    try (MockedStatic<TrainPropertiesStore> store = mockStatic(TrainPropertiesStore.class)) {
      store.when(TrainPropertiesStore::getAll).thenReturn(trains);
      service.sweep(now);
    }
  }

  /** 留给叫车 {@code callId} 的折返车。 */
  private static TrainProperties turnbackTrain(String name, UUID callId) {
    TrainProperties properties = mock(TrainProperties.class);
    when(properties.getTrainName()).thenReturn(name);
    when(properties.hasTags()).thenReturn(true);
    when(properties.getTags())
        .thenReturn(
            List.of(
                SimpleTicketAssigner.TAG_CALLED_TRAIN + "=" + new CallTag(callId, PPK).format(),
                SimpleTicketAssigner.TAG_CALL_TURNBACK + "=" + callId));
    return properties;
  }

  /** 一辆叫来的车：叫车跑的是本夹具的交路，此刻跑在 {@code currentRoute} 上。 */
  private TrainProperties calledTrain(String name, UUID currentRoute) {
    TrainProperties properties = mock(TrainProperties.class);
    when(properties.getTrainName()).thenReturn(name);
    when(properties.hasTags()).thenReturn(true);
    when(properties.getTags())
        .thenReturn(
            List.of(
                SimpleTicketAssigner.TAG_CALLED_TRAIN + "=" + UUID.randomUUID() + "@SURC:NTA",
                "FTA_ROUTE_ID=" + currentRoute,
                CallService.TAG_CALL_ROUTE + "=" + routeId));
    return properties;
  }

  /** 不按表运行的线路：首站的待命车照常可接（对照）。 */
  @Test
  void withoutATimetableRestoreMayUseTheStandbyTrain() {
    PendingCallRecord call = standbyOnlyRoute();

    new CallService(plugin).restorePending(T);

    ArgumentCaptor<SpawnTicket> ticket = ArgumentCaptor.forClass(SpawnTicket.class);
    verify(spawnManager).requeue(ticket.capture());
    assertEquals(call.id(), ticket.getValue().id());
  }

  /** 读库失败（存储一时不可用）不算读过：下一次找回再读。 */
  @Test
  void aFailedReadIsRetriedOnTheNextRestore() {
    storedCall(T.minusSeconds(30));
    when(stored.listAll())
        .thenThrow(new StorageException("db down"))
        .thenAnswer(invocation -> List.copyOf(rows));
    CallService service = new CallService(plugin);

    service.restorePending(T);
    verify(spawnManager, never()).requeue(any());

    service.restorePending(T.plusSeconds(1));
    verify(spawnManager).requeue(any());
  }

  /** 找回改了叫车（重新出票或作废）：站台屏快照作废，立刻按新的叫车显示。 */
  @Test
  void restoreInvalidatesTheBoards() {
    PidsService pids = mock(PidsService.class);
    when(plugin.getPidsService()).thenReturn(Optional.of(pids));
    storedCall(T.minusSeconds(30));

    new CallService(plugin).restorePending(T);

    verify(pids).invalidateSnapshots();
  }

  /** 插件运行时存库交给后台、按提交顺序执行，不占主线程。 */
  @Test
  void storageWritesRunInTheBackground() {
    CallService service = new CallService(plugin);
    // 线路开关先读好（插件未启用时当场读），下面只排存库这一件后台任务。
    service.callableAt(PPK, Set.of(), Set.of());
    when(plugin.isEnabled()).thenReturn(true);
    BukkitScheduler scheduler = mock(BukkitScheduler.class);
    List<Runnable> queued = new ArrayList<>();
    when(scheduler.runTaskAsynchronously(eq(plugin), any(Runnable.class)))
        .thenAnswer(
            invocation -> {
              queued.add(invocation.getArgument(1));
              return null;
            });
    bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
    storedCall(T.minusSeconds(30));

    service.restorePending(T);

    verify(stored, never()).save(any());
    assertEquals(1, queued.size());
    queued.remove(0).run();
    verify(stored).save(any());
  }

  /** 派出时把指定的站台写进列车标签；查指定站台不分列车名大小写。 */
  @Test
  void dispatchWritesThePinTag() {
    useDynamicPpk();
    storedCall(T.minusSeconds(30), Set.of("2"));
    CallService service = new CallService(plugin);
    service.restorePending(T);
    ArgumentCaptor<SpawnTicket> ticket = ArgumentCaptor.forClass(SpawnTicket.class);
    verify(spawnManager).requeue(ticket.capture());
    TrainProperties properties = mock(TrainProperties.class);

    try (MockedStatic<TrainPropertiesStore> store = mockStatic(TrainPropertiesStore.class)) {
      store.when(() -> TrainPropertiesStore.exists("Train-1")).thenReturn(true);
      store.when(() -> TrainPropertiesStore.get("Train-1")).thenReturn(properties);
      service.onDispatched(ticket.getValue(), "Train-1");
    }

    verify(properties).addTags(CallService.TAG_CALL_PLATFORM + "=" + routeId + "|1|SURC:S:PPK:2");
    assertEquals(Optional.of("SURC:S:PPK:2"), service.pinnedPlatformOf("train-1", routeId, 1));
  }

  /** 接着跑一趟没有指定站台的叫车：上一趟留下的站台标签摘掉。 */
  @Test
  void dispatchWithoutAPinRemovesTheOldTag() {
    storedCall(T.minusSeconds(30));
    CallService service = new CallService(plugin);
    service.restorePending(T);
    ArgumentCaptor<SpawnTicket> ticket = ArgumentCaptor.forClass(SpawnTicket.class);
    verify(spawnManager).requeue(ticket.capture());
    String old = CallService.TAG_CALL_PLATFORM + "=" + UUID.randomUUID() + "|1|SURC:S:PPK:1";
    TrainProperties properties = mock(TrainProperties.class);
    when(properties.hasTags()).thenReturn(true);
    when(properties.getTags()).thenReturn(List.of(old));

    try (MockedStatic<TrainPropertiesStore> store = mockStatic(TrainPropertiesStore.class)) {
      store.when(() -> TrainPropertiesStore.exists("Train-1")).thenReturn(true);
      store.when(() -> TrainPropertiesStore.get("Train-1")).thenReturn(properties);
      service.onDispatched(ticket.getValue(), "Train-1");
    }

    verify(properties).removeTags(old);
    assertTrue(service.pinnedPlatformOf("Train-1", routeId, 1).isEmpty());
  }

  /** 重启后按列车标签认出叫来的车，指定的站台一并读回。 */
  @Test
  void theRestartReadsThePinBackFromTheTag() {
    TrainProperties properties = mock(TrainProperties.class);
    when(properties.hasTags()).thenReturn(true);
    when(properties.getTags())
        .thenReturn(
            List.of(
                "FTA_CALL=" + new CallTag(UUID.randomUUID(), PPK).format(),
                CallService.TAG_CALL_PLATFORM + "=" + routeId + "|1|SURC:S:PPK:2"));
    when(properties.getTrainName()).thenReturn("Train-9");
    CallService service = new CallService(plugin);

    try (MockedStatic<TrainPropertiesStore> store = mockStatic(TrainPropertiesStore.class)) {
      store.when(TrainPropertiesStore::getAll).thenReturn(List.of(properties));
      service.restorePending(T);
    }

    assertEquals(Optional.of("SURC:S:PPK:2"), service.pinnedPlatformOf("Train-9", routeId, 1));
  }

  /** 交路改成首站 AAA（不是车库），首站有一辆待命车；返回这一方向的叫车。 */
  private PendingCallRecord standbyOnlyRoute() {
    useRoute(
        List.of(
            stop(0, "SURC:S:AAA:1", RouteStopPassType.STOP, null),
            stop(1, "SURC:S:PPK:1", RouteStopPassType.STOP, null),
            stop(2, "SURC:S:NTA:1", RouteStopPassType.TERMINATE, null)));
    LayoverRegistry registry = new LayoverRegistry();
    registry.register(
        "standby-1", "surc:s:aaa:1", NodeId.of("SURC:S:AAA:1"), T.minusSeconds(60), Map.of());
    when(plugin.getLayoverRegistry()).thenReturn(Optional.of(registry));
    return storedCall(T.minusSeconds(30));
  }

  /** PPK 改成 DYNAMIC 停靠（1、2 道）。 */
  private void useDynamicPpk() {
    usePpkStop("DYNAMIC:SURC:S:PPK:[1:2]");
  }

  private void usePpkStop(String notes) {
    useRoute(
        List.of(
            stop(0, "SURC:D:DEP:1", RouteStopPassType.PASS, "CRET SURC:D:DEP:1"),
            stop(1, "SURC:S:PPK:1", RouteStopPassType.STOP, notes),
            stop(2, "SURC:S:NTA:1", RouteStopPassType.TERMINATE, null)));
  }

  private void useRoute(List<RouteStop> stops) {
    List<NodeId> nodes =
        stops.stream().map(stop -> NodeId.of(stop.waypointNodeId().orElseThrow())).toList();
    RouteDefinition definition =
        new RouteDefinition(new RouteId("SURC:WS:WS-N"), nodes, Optional.empty());
    RouteDefinitionCache.RouteRecord record = cache.findRecord(routeId).orElseThrow();
    when(cache.entries())
        .thenReturn(
            List.of(new RouteDefinitionCache.RouteEntry(routeId, definition, record, stops)));
    when(cache.findById(routeId)).thenReturn(Optional.of(definition));
    when(cache.listStops(definition.id())).thenReturn(stops);
  }

  /** 首站是车库：有车源，不报。 */
  @Test
  void aDepotRouteHasASource() {
    assertTrue(new CallService(plugin).unsourcedDirections(line.id()).isEmpty());
  }

  /** 首站不是车库、没有交路在首站终到、查不到调度图（没有区间点可生成）：首站与途中站的这个方向都报；补上一条在首站终到并留在待命池的交路就不报。 */
  @Test
  void aDirectionWithoutAnySourceIsReported() {
    RouteDefinitionCache.RouteEntry plain =
        entry(
            UUID.randomUUID(),
            org.fetarute.fetaruteTCAddon.dispatcher.route.RouteLifecycleMode.DESTROY_AFTER_TERM,
            RouteOperationType.OPERATION,
            "SURC:S:AAA:1",
            "SURC:S:PPK:1",
            "SURC:S:NTA:1");
    when(cache.entries()).thenReturn(List.of(plain));

    List<CallService.UnsourcedDirection> unsourced =
        new CallService(plugin).unsourcedDirections(line.id());

    assertEquals(
        List.of(new PidsStationKey("SURC", "AAA"), PPK),
        unsourced.stream().map(CallService.UnsourcedDirection::station).toList(),
        "首站与途中站开往 NTA 的方向都没有车源");
    assertTrue(
        unsourced.stream()
            .allMatch(d -> d.direction().destination().equals(new PidsStationKey("SURC", "NTA"))));

    RouteDefinitionCache.RouteEntry endsAtAaa =
        entry(
            UUID.randomUUID(),
            org.fetarute.fetaruteTCAddon.dispatcher.route.RouteLifecycleMode.REUSE_AT_TERM,
            RouteOperationType.OPERATION,
            "SURC:S:NTA:1",
            "SURC:S:PPK:2",
            "SURC:S:AAA:2");
    when(cache.entries()).thenReturn(List.of(plain, endsAtAaa));

    List<CallService.UnsourcedDirection> after =
        new CallService(plugin).unsourcedDirections(line.id());
    assertTrue(
        after.stream()
            .noneMatch(d -> d.direction().destination().equals(new PidsStationKey("SURC", "NTA"))),
        "首站 AAA 有交路终到并留在待命池: " + after);
  }

  private RouteDefinitionCache.RouteEntry entry(
      UUID id,
      org.fetarute.fetaruteTCAddon.dispatcher.route.RouteLifecycleMode lifecycle,
      RouteOperationType type,
      String... nodes) {
    List<RouteStop> stops = new ArrayList<>();
    for (int i = 0; i < nodes.length; i++) {
      stops.add(
          new RouteStop(
              id,
              i,
              Optional.empty(),
              Optional.of(nodes[i]),
              Optional.empty(),
              i == nodes.length - 1 ? RouteStopPassType.TERMINATE : RouteStopPassType.STOP,
              Optional.empty()));
    }
    Route route =
        new Route(
            id,
            "R-" + id,
            line.id(),
            "R",
            Optional.empty(),
            RoutePatternType.LOCAL,
            type,
            Optional.empty(),
            Optional.empty(),
            Map.of(),
            T,
            T);
    return new RouteDefinitionCache.RouteEntry(
        id,
        new RouteDefinition(
            new RouteId("SURC:WS:R-" + id),
            java.util.Arrays.stream(nodes).map(NodeId::of).toList(),
            Optional.empty(),
            lifecycle),
        new RouteDefinitionCache.RouteRecord(operator, line, route),
        stops);
  }

  private PendingCallRecord storedCall(Instant createdAt) {
    return storedCall(createdAt, Set.of());
  }

  private PendingCallRecord storedCall(Instant createdAt, Set<String> screenPlatforms) {
    PendingCallRecord call = storedCallRecord(createdAt, screenPlatforms);
    rows.add(call);
    return call;
  }

  private PendingCallRecord storedCallRecord(Instant createdAt) {
    return storedCallRecord(createdAt, Set.of());
  }

  private PendingCallRecord storedCallRecord(Instant createdAt, Set<String> screenPlatforms) {
    String key =
        CallCatalog.directions(
                List.of(plugin.getRouteDefinitionCache().orElseThrow().entries().iterator().next()),
                null,
                candidate -> true,
                PPK,
                screenPlatforms)
            .get(0)
            .key();
    return new PendingCallRecord(
        UUID.randomUUID(),
        UUID.randomUUID(),
        PPK,
        screenPlatforms,
        key,
        line.id(),
        createdAt,
        OptionalInt.empty());
  }

  private Line line(Map<String, Object> metadata) {
    return fixture.line(metadata);
  }

  private RouteStop stop(int sequence, String node, RouteStopPassType type, String notes) {
    return fixture.stop(sequence, node, type, notes);
  }
}
