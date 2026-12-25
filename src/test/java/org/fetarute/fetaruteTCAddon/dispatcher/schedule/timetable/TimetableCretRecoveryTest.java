package org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable;

import static org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableDutyReplacementTest.passengerFirst;
import static org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableServiceTest.CREATE_ROUTE;
import static org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableServiceTest.providerWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnManager;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnPlan;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnService;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnServiceKey;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.TimetableSpawnManager;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;
import org.junit.jupiter.api.Test;

/** 首班自带 CRET 的交路没有独立出库票。用真正的出票、重试、绑定流程验证中途开服。 */
class TimetableCretRecoveryTest {
  private static final Instant START = Instant.parse("2026-03-02T08:05:00Z");
  private static final Instant ISSUE = Instant.parse("2026-03-02T08:08:39Z");
  private final TimetableService service = new TimetableService(() -> START, null);
  private final SpawnManager delegate = mock(SpawnManager.class);
  private final TimetableSpawnManager manager = new TimetableSpawnManager(delegate, service, null);
  private final Timetable table = passengerFirst(RouteOperationType.OPERATION);
  private final StorageProvider provider = providerWith(table);

  private void load(Timetable published) {
    when(provider.timetables().listPublished()).thenReturn(List.of(published));
    service.applySettings(
        new TimetableService.Settings(
            true, true, Duration.ofSeconds(120), Duration.ofSeconds(300), Duration.ofSeconds(300)));
    service.reload(provider);
    service.setCretLookup(id -> Optional.of(id.equals(CREATE_ROUTE)));
    service.setPendingTicketProbe(manager::hasPendingTicket);
    when(delegate.pollDueTickets(any(), any())).thenReturn(List.of());
    when(delegate.snapshotPlan())
        .thenReturn(
            new SpawnPlan(
                START,
                published.routePlans().stream()
                    .map(
                        p ->
                            new SpawnService(
                                new SpawnServiceKey(p.routeId()),
                                published.companyId(),
                                "C",
                                published.operatorId(),
                                "O",
                                published.lineId(),
                                "L",
                                p.routeId(),
                                p.routeCode(),
                                Duration.ofSeconds(600),
                                "OP:D:DEP:1"))
                    .toList()));
  }

  /** 07:58 的原首班不再出票；08:10 的接班需要 60 秒走行、21 秒就绪。 */
  @Test
  void coldStartUsesPassengerFeederOnceAndKeepsTheOriginalBoardSeparate() {
    load(table);
    assertTrue(manager.pollDueTickets(provider, START).isEmpty());
    assertEquals(1, service.vacantDutyCount());
    assertTrue(manager.pollDueTickets(provider, ISSUE.minusSeconds(1)).isEmpty());
    var tickets = manager.pollDueTickets(provider, ISSUE);
    assertEquals(1, tickets.size());
    var replacement = tickets.getFirst();
    assertEquals(CREATE_ROUTE, replacement.service().routeId());
    assertTrue(replacement.serviceTripId().orElseThrow().contains("-RELIEF-2"));
    assertEquals(
        table.duties().getFirst().tripIds().get(2),
        manager.pickupTripOf(replacement).orElseThrow().trip().id());
    assertTrue(manager.pollDueTickets(provider, ISSUE.plusSeconds(1)).isEmpty());
    manager.onDispatched(replacement, "new-train");
    manager.complete(replacement);
    assertTrue(service.dutyBindingOf("new-train").isPresent());
    assertTrue(manager.pollDueTickets(provider, ISSUE.plusSeconds(5)).isEmpty());
    assertTrue(
        service
            .cancellationOf(
                table.id(),
                table.duties().getFirst().tripIds().getFirst(),
                LocalDate.parse("2026-03-02"))
            .isEmpty());
  }

  @Test
  void passengerCreateWithNoSeparateLegAlsoRecovers() {
    load(passengerFirst(RouteOperationType.CREATE));
    assertTrue(manager.pollDueTickets(provider, START).isEmpty());
    assertEquals(1, manager.pollDueTickets(provider, ISSUE).size());
  }

  @Test
  void unknownCretDoesNotCancelOrSpawn() {
    load(table);
    service.setCretLookup(id -> Optional.empty());
    assertTrue(manager.pollDueTickets(provider, START).isEmpty());
    assertEquals(0, service.vacantDutyCount());
    assertTrue(manager.pollDueTickets(provider, ISSUE).isEmpty());
  }

  /** 原始出库窗口早已错过，即使表定续班还未发车也不能抢派。 */
  @Test
  void openingAfterTheLastUsefulWindowDoesNotCreateBacklog() {
    load(table);
    Instant late = ISSUE.plusSeconds(61);
    assertTrue(manager.pollDueTickets(provider, late).isEmpty());
    assertEquals(0, service.vacantDutyCount());
    assertTrue(service.cancellationsBetween(START, late.plusSeconds(601)).isEmpty());
    assertTrue(manager.pollDueTickets(provider, late.plusSeconds(5)).isEmpty());
  }

  /** 计划还没到不能消耗一次性的恢复机会。 */
  @Test
  void firstEmptySpawnPlanDoesNotLoseStartupRecovery() {
    load(table);
    SpawnPlan ready = delegate.snapshotPlan();
    when(delegate.snapshotPlan()).thenReturn(SpawnPlan.empty());
    assertTrue(manager.pollDueTickets(provider, START).isEmpty());
    assertTrue(service.needsUnboundRecovery());
    when(delegate.snapshotPlan()).thenReturn(ready);
    assertEquals(1, manager.pollDueTickets(provider, ISSUE).size());
    assertFalse(service.needsUnboundRecovery());
  }

  /** 即使开服后才恢复出车，冻结期间积压的首班运营票仍有优先权。 */
  @Test
  void originalOperationTicketPreventsASecondVehicle() {
    load(table);
    manager.markRecoveryStart(Instant.parse("2026-03-02T07:57:59Z"));
    var first = manager.pollDueTickets(provider, Instant.parse("2026-03-02T07:58:04Z"));
    assertEquals(1, first.size());
    assertEquals(0, service.vacantDutyCount());
    assertFalse(first.getFirst().serviceTripId().orElseThrow().contains("-RELIEF-"));
  }

  /** 把原本 09:00 的短交路首班移到与替补竞争的时刻，保留 81 秒走行及就绪样本。 */
  private Timetable withRegularStart(int offsetSeconds) {
    VehicleDuty old = table.duties().get(1);
    TimetableTrip first = table.trip(old.tripIds().getFirst()).orElseThrow();
    int start = ISSUE.atZone(table.zoneId()).toLocalTime().toSecondOfDay() + offsetSeconds;
    TimetableTrip shifted =
        new TimetableTrip(
            first.id(),
            table.id(),
            first.routeId(),
            first.sequence(),
            first.tripCode(),
            start,
            first.dutyId());
    var trips = table.trips().stream().map(t -> t.equals(first) ? shifted : t).toList();
    VehicleDuty other =
        new VehicleDuty(
            old.id(),
            table.id(),
            old.sequence(),
            old.dutyCode(),
            old.startDepotNodeId(),
            old.endDepotNodeId(),
            old.createRouteId(),
            old.returnRouteId(),
            old.tripIds(),
            start,
            start + 81,
            start + 171,
            old.closeReason(),
            old.consist(),
            old.coupling());
    return table.withTripsAndDuties(trips, List.of(table.duties().getFirst(), other));
  }

  @Test
  void normalFirstTripTakesPriorityBeforeAnyReliefTicketIsCreated() {
    load(withRegularStart(0));
    assertTrue(manager.pollDueTickets(provider, START).isEmpty());
    var tickets = manager.pollDueTickets(provider, ISSUE);
    assertEquals(1, tickets.size());
    assertEquals(0, manager.ticketIntentOf(tickets.getFirst()).orElseThrow().tripIndex());
    manager.onDispatched(tickets.getFirst(), "regular");
    manager.complete(tickets.getFirst());
    var next = manager.pollDueTickets(provider, ISSUE.plusSeconds(5));
    assertEquals(1, next.size());
    assertEquals(2, manager.ticketIntentOf(next.getFirst()).orElseThrow().tripIndex());
  }

  @Test
  void delayedReliefYieldsToRegularDepartureAndKeepsItsDeadline() {
    load(withRegularStart(5));
    manager.pollDueTickets(provider, START);
    var relief = manager.pollDueTickets(provider, ISSUE).getFirst();
    var deadline = manager.expiryOf(relief);
    manager.requeue(relief.delayedUntil(ISSUE.plusSeconds(5), "busy"));
    var normal = manager.pollDueTickets(provider, ISSUE.plusSeconds(5));
    assertEquals(1, normal.size());
    assertEquals(0, manager.ticketIntentOf(normal.getFirst()).orElseThrow().tripIndex());
    var retry = manager.pollDueTickets(provider, ISSUE.plusSeconds(10));
    assertEquals(1, retry.size());
    assertEquals(relief.id(), retry.getFirst().id());
    assertEquals(deadline, manager.expiryOf(retry.getFirst()));
    assertEquals(relief.attempts(), retry.getFirst().attempts());
  }

  /** 恰在最晚出库时刻重试，不丢失原票的身份和次数。 */
  @Test
  void retryAtTheLastIssueInstantUsesTheExistingTicket() {
    load(table);
    manager.pollDueTickets(provider, ISSUE.minusSeconds(1));
    var relief = manager.pollDueTickets(provider, ISSUE).getFirst();
    var deadline = manager.expiryOf(relief).orElseThrow();
    var delayed = relief.delayedUntil(deadline, "busy");
    manager.requeue(delayed);
    assertEquals(List.of(delayed), manager.pollDueTickets(provider, deadline));
  }

  /** 最晚出库这一刻仍能派原票，但不能把尚在退避的原票换成新票。 */
  @Test
  void deadlineNeverBypassesTheRetryBackoff() {
    load(table);
    manager.pollDueTickets(provider, ISSUE.minusSeconds(1));
    var relief = manager.pollDueTickets(provider, ISSUE).getFirst();
    var deadline = manager.expiryOf(relief).orElseThrow();
    manager.requeue(relief.delayedUntil(deadline.plusSeconds(2), "busy"));
    assertTrue(manager.pollDueTickets(provider, deadline).isEmpty());
    assertTrue(manager.pollDueTickets(provider, deadline.plusSeconds(2)).isEmpty());
    assertTrue(manager.ticketIntentOf(relief).isEmpty());
  }

  /** 掉 TPS 跳过重试窗口时，上次已检查过的班次不能再按新的轮询间隔续期。 */
  @Test
  void stalledPollDoesNotReissueAnExpiredReplacement() {
    load(table);
    manager.pollDueTickets(provider, ISSUE.minusSeconds(1));
    var relief = manager.pollDueTickets(provider, ISSUE).getFirst();
    manager.requeue(relief.delayedUntil(ISSUE.plusSeconds(5), "busy"));
    assertTrue(manager.pollDueTickets(provider, ISSUE.plusSeconds(22)).isEmpty());
    assertTrue(manager.ticketIntentOf(relief).isEmpty());
  }

  /** 发车计划下架后不沿用旧票；服务在原窗口内恢复时，空缺仍能重新参加仲裁。 */
  @Test
  void removedSpawnServiceCannotDispatchARetryOrReserveTheSlot() {
    load(table);
    manager.pollDueTickets(provider, ISSUE.minusSeconds(1));
    var relief = manager.pollDueTickets(provider, ISSUE).getFirst();
    var original = delegate.snapshotPlan();
    manager.requeue(relief.delayedUntil(ISSUE.plusSeconds(5), "busy"));
    var remaining =
        original.services().stream().filter(s -> !s.routeId().equals(CREATE_ROUTE)).toList();
    when(delegate.snapshotPlan()).thenReturn(new SpawnPlan(original.builtAt(), remaining));
    assertTrue(manager.pollDueTickets(provider, ISSUE.plusSeconds(5)).isEmpty());
    assertTrue(manager.ticketIntentOf(relief).isEmpty());
    assertEquals(1, service.vacantDutyCount());
    when(delegate.snapshotPlan()).thenReturn(original);
    assertEquals(1, manager.pollDueTickets(provider, ISSUE.plusSeconds(10)).size());
  }

  @Test
  void restoredOwnerRevokesQueuedRelief() {
    load(table);
    manager.pollDueTickets(provider, START);
    var relief = manager.pollDueTickets(provider, ISSUE).getFirst();
    var intent = manager.ticketIntentOf(relief).orElseThrow();
    manager.requeue(relief.delayedUntil(ISSUE.plusSeconds(5), "busy"));
    service.bindDuty("old", intent.key(), "persistent-restore");
    assertTrue(manager.pollDueTickets(provider, ISSUE.plusSeconds(5)).isEmpty());
    assertFalse(manager.hasPendingTicket(intent));
    assertEquals(0, service.vacantDutyCount());
  }

  /** 两条交路同时空缺。第一票退避期间可以签发第二票，同时重试也只能放行一张。 */
  @Test
  void simultaneousVacanciesAndConvergingRetriesShareOneSlot() {
    var trips = new ArrayList<>(table.trips());
    var duties = new ArrayList<>(table.duties());
    VehicleDuty old = duties.getFirst();
    UUID copyId = UUID.randomUUID();
    var ids = new ArrayList<UUID>();
    for (UUID id : old.tripIds()) {
      TimetableTrip source = table.trip(id).orElseThrow();
      UUID tripId = UUID.randomUUID();
      trips.add(
          new TimetableTrip(
              tripId,
              table.id(),
              source.routeId(),
              trips.size(),
              "extra-" + source.tripCode(),
              source.departureSecondOfDay(),
              Optional.of(copyId)));
      ids.add(tripId);
    }
    duties.add(
        new VehicleDuty(
            copyId,
            table.id(),
            2,
            "D003",
            old.startDepotNodeId(),
            old.endDepotNodeId(),
            old.createRouteId(),
            old.returnRouteId(),
            ids,
            old.plannedStartSecondOfDay(),
            old.returnSecondOfDay(),
            old.plannedEndSecondOfDay(),
            old.closeReason(),
            old.consist(),
            old.coupling()));
    load(table.withTripsAndDuties(trips, duties));
    manager.pollDueTickets(provider, START);
    assertEquals(2, service.vacantDutyCount());
    var first = manager.pollDueTickets(provider, ISSUE);
    assertEquals(1, first.size());
    manager.requeue(first.getFirst().delayedUntil(ISSUE.plusSeconds(10), "busy"));
    var second = manager.pollDueTickets(provider, ISSUE.plusSeconds(5));
    assertEquals(1, second.size());
    assertFalse(
        manager.ticketIntentOf(first.getFirst()).equals(manager.ticketIntentOf(second.getFirst())));
    manager.requeue(second.getFirst().delayedUntil(ISSUE.plusSeconds(10), "busy"));
    assertEquals(1, manager.pollDueTickets(provider, ISSUE.plusSeconds(10)).size());
    assertEquals(1, manager.pollDueTickets(provider, ISSUE.plusSeconds(11)).size());
  }
}
