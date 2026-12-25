package org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable;

import static org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableDutyReplacementTest.overnight;
import static org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableServiceTest.CREATE_ROUTE;
import static org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableServiceTest.event;
import static org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableServiceTest.providerWith;
import static org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableServiceTest.timetable;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationStopEvent;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationStopObserver;
import org.junit.jupiter.api.Test;

/**
 * 随列车保存的交路记录：开服恢复、写回与兜底清理。
 *
 * <p>夹具交路 D001 在 3 月 2 日服务日 07:57 出库、08:17:20 回到车库；跨零点夹具 23:47 出库、次日 00:17:20 回到车库。
 */
class TimetableDutyRecoveryTest {

  private final AtomicReference<Instant> clock =
      new AtomicReference<>(Instant.parse("2026-03-02T08:00:00Z"));
  private final List<String> warnings = new ArrayList<>();

  /** 记录写入的交路记录存储；{@code failReads} 次读取先抛异常。 */
  private static final class RecordingStore implements TimetableDutyStore {
    final Map<String, String> tokens;
    final List<String> writes = new ArrayList<>();
    int failReads;
    int reads;

    RecordingStore(Map<String, String> tokens) {
      this.tokens = tokens;
    }

    @Override
    public Map<String, String> read() {
      reads++;
      if (failReads > 0) {
        failReads--;
        throw new IllegalStateException("store unavailable");
      }
      return tokens;
    }

    @Override
    public void write(String trainName, Optional<String> token) {
      writes.add(trainName + "=" + token.orElse("-"));
      token.ifPresentOrElse(value -> tokens.put(trainName, value), () -> tokens.remove(trainName));
    }
  }

  private TimetableService service(Timetable table, Duration maxDelay) {
    TimetableService service = new TimetableService(clock::get, message -> {});
    service.setWarningLogger(warnings::add);
    service.applySettings(
        new TimetableService.Settings(
            true,
            true,
            Duration.ofSeconds(120),
            Duration.ofSeconds(300),
            Duration.ofSeconds(300),
            Duration.ZERO,
            maxDelay));
    service.reload(providerWith(table));
    return service;
  }

  private static String token(Timetable table, LocalDate serviceDay, int tripIndex) {
    VehicleDuty duty = table.duties().get(0);
    return new DutyRecoveryToken(
            new TimetableService.DutyKey(table.id(), duty.id(), serviceDay),
            table.updatedAt().toEpochMilli(),
            tripIndex + 1,
            Optional.of(duty.tripIds().get(tripIndex)))
        .encode();
  }

  /** 停服过夜，次日 09:00 开服：昨天的交路早已结束，不能绑回去（否则随即被判严重晚点、退役并取消昨天的班次），记录一并清掉。 */
  @Test
  void aTokenOfADutyThatEndedYesterdayIsClearedInsteadOfRestored() {
    Timetable table = timetable(TimetableStatus.PUBLISHED, 2);
    RecordingStore store =
        new RecordingStore(
            new HashMap<>(Map.of("train-A", token(table, LocalDate.of(2026, 3, 2), 0))));
    TimetableService service = service(table, Duration.ofSeconds(900));
    service.setDutyStore(store);

    service.restoreDutyBindings(Instant.parse("2026-03-03T09:00:00Z"));

    assertTrue(service.dutyBindingOf("train-A").isEmpty());
    assertTrue(service.assignmentOf("train-A").isEmpty());
    assertEquals(List.of("train-A=-"), store.writes, "过期记录清掉，下次开服不再读到");
  }

  /** 跨零点：属于 3 月 2 日服务日的交路在 3 月 3 日 00:05 仍在跑，按昨天的服务日恢复。 */
  @Test
  void anOvernightDutyIsRestoredAfterMidnightWhileStillRunning() {
    Timetable table = overnight(timetable(TimetableStatus.PUBLISHED, 3));
    RecordingStore store =
        new RecordingStore(
            new HashMap<>(Map.of("train-A", token(table, LocalDate.of(2026, 3, 2), 1))));
    TimetableService service = service(table, Duration.ZERO);
    service.setDutyStore(store);

    service.restoreDutyBindings(Instant.parse("2026-03-03T00:05:00Z"));

    assertEquals(
        Optional.of(LocalDate.of(2026, 3, 2)),
        service.dutyBindingOf("train-A").map(TimetableService.DutyKey::serviceDate));
    assertEquals(
        Optional.of(LocalDate.of(2026, 3, 3)),
        service.assignmentOf("train-A").map(TimetableAssignment::serviceDate),
        "00:00 那班按发车的日历日绑定");
    assertTrue(store.writes.isEmpty());
  }

  /** 时间窗是"回到车库的计划时刻 + 晚点上限"：跨零点交路 00:17:20 回库、上限 900 秒，00:32:20 之前恢复，之后清掉。 */
  @Test
  void theRecoveryWindowEndsAtThePlannedDepotArrivalPlusTheDelayCap() {
    Timetable table = overnight(timetable(TimetableStatus.PUBLISHED, 3));
    String saved = token(table, LocalDate.of(2026, 3, 2), 2);

    RecordingStore inside = new RecordingStore(new HashMap<>(Map.of("train-A", saved)));
    TimetableService before = service(table, Duration.ofSeconds(900));
    before.setDutyStore(inside);
    before.restoreDutyBindings(Instant.parse("2026-03-03T00:32:19Z"));
    assertTrue(before.dutyBindingOf("train-A").isPresent());
    assertTrue(inside.writes.isEmpty());

    RecordingStore outside = new RecordingStore(new HashMap<>(Map.of("train-A", saved)));
    TimetableService after = service(table, Duration.ofSeconds(900));
    after.setDutyStore(outside);
    after.restoreDutyBindings(Instant.parse("2026-03-03T00:32:20Z"));
    assertTrue(after.dutyBindingOf("train-A").isEmpty());
    assertEquals(List.of("train-A=-"), outside.writes);
  }

  /** 读记录失败不能抛到启动门里：保持待恢复，期间不补缺车交路（未知的车不能当成不存在），下一轮读成功再恢复、再补。 */
  @Test
  void aFailedReadKeepsRecoveryPendingAndHoldsBackUnboundRecovery() {
    Timetable table = timetable(TimetableStatus.PUBLISHED, 2);
    RecordingStore store = new RecordingStore(new HashMap<>());
    store.failReads = 2;
    TimetableService service = service(table, Duration.ZERO);
    service.setDutyStore(store);
    Instant now = Instant.parse("2026-03-02T08:05:00Z");

    assertDoesNotThrow(() -> service.restoreDutyBindings(now));
    service.recoverUnboundDuties(Set.of(CREATE_ROUTE), now);
    assertEquals(0, service.vacantDutyCount(), "恢复未完成时不补车");
    assertDoesNotThrow(() -> service.restoreDutyBindings(now));
    assertEquals(1, warnings.size(), () -> "连续失败只告警一次：" + warnings);

    service.restoreDutyBindings(now);
    service.recoverUnboundDuties(Set.of(CREATE_ROUTE), now);
    assertEquals(1, service.vacantDutyCount(), "恢复完成后照常补缺车交路");
  }

  /** 判断"叫来的车"的回调出错时不能把整个恢复打断：按不是叫来的车处理（与其余调用同一口径）。 */
  @Test
  void aThrowingUnscheduledProbeDoesNotAbortRecovery() {
    Timetable table = timetable(TimetableStatus.PUBLISHED, 2);
    RecordingStore store =
        new RecordingStore(
            new HashMap<>(Map.of("train-A", token(table, LocalDate.of(2026, 3, 2), 0))));
    TimetableService service = service(table, Duration.ZERO);
    service.setDutyStore(store);
    service.setUnscheduledTrain(
        name -> {
          throw new IllegalStateException("probe failed");
        });

    assertDoesNotThrow(() -> service.restoreDutyBindings(Instant.parse("2026-03-02T08:00:45Z")));
    assertTrue(service.dutyBindingOf("train-A").isPresent());
  }

  /** 两辆车带着同一个交路的记录：按车名定胜者，与读出来的顺序无关。 */
  @Test
  void duplicateOwnersResolveByTrainNameRegardlessOfReadOrder() {
    Timetable table = timetable(TimetableStatus.PUBLISHED, 2);
    String saved = token(table, LocalDate.of(2026, 3, 2), 0);
    for (List<String> order :
        List.of(List.of("b-train", "a-train"), List.of("a-train", "b-train"))) {
      Map<String, String> tokens = new LinkedHashMap<>();
      order.forEach(name -> tokens.put(name, saved));
      TimetableService service = service(table, Duration.ZERO);
      service.setDutyStore(new RecordingStore(tokens));

      service.restoreDutyBindings(Instant.parse("2026-03-02T08:00:45Z"));

      assertTrue(service.dutyBindingOf("a-train").isPresent(), order::toString);
      assertTrue(service.dutyBindingOf("b-train").isEmpty(), order::toString);
    }
  }

  /** 首次绑上交路只写一次记录（不先删后写），之后同一交路、同一班的重复确认不再写。 */
  @Test
  void bindingWritesTheTokenOnceAndRepeatedConfirmationsWriteNothing() {
    Timetable table = timetable(TimetableStatus.PUBLISHED, 2);
    RecordingStore store = new RecordingStore(new HashMap<>());
    TimetableService service = service(table, Duration.ZERO);
    service.setDutyStore(store);
    service.restoreDutyBindings(clock.get());

    service.scheduledDepartureAt(event("train-A", 0, Instant.parse("2026-03-02T08:00:05Z")));
    assertEquals(1, store.writes.size(), store.writes::toString);
    assertFalse(store.writes.get(0).endsWith("=-"), store.writes::toString);
    assertEquals(
        Optional.of(1),
        DutyRecoveryToken.parse(store.tokens.get("train-A")).map(DutyRecoveryToken::assignedTrips),
        "记录里的进度就是第一班");

    service.scheduledDepartureAt(event("train-A", 1, Instant.parse("2026-03-02T08:01:50Z")));
    service.bindDuty("train-A", service.dutyBindingOf("train-A").orElseThrow(), "repeat");
    assertEquals(1, store.writes.size(), store.writes::toString);
  }

  /** 兜底清理用服务上注入的同一份记录：带着交路记录的离线车保留归属。 */
  @Test
  void retainKeepsOfflineOwnersFromTheInjectedStore() {
    Timetable table = timetable(TimetableStatus.PUBLISHED, 2);
    RecordingStore store = new RecordingStore(new HashMap<>());
    TimetableService service = service(table, Duration.ZERO);
    service.setDutyStore(store);
    service.restoreDutyBindings(clock.get());
    service.scheduledDepartureAt(event("train-A", 0, Instant.parse("2026-03-02T08:00:05Z")));

    service.retain(List.of());

    assertTrue(service.dutyBindingOf("train-A").isPresent(), "离线车仍持有交路");
    assertTrue(service.assignmentOf("train-A").isPresent());
  }

  /** 离线编组改名时，随车交路记录仍代表原交路，清理旧名不能下发替补或覆写新名标签。 */
  @Test
  void renamedSavedOwnerBlocksReplacementBeforeRebinding() {
    Timetable table = timetable(TimetableStatus.PUBLISHED, 2);
    RecordingStore store = new RecordingStore(new HashMap<>());
    TimetableService service = service(table, Duration.ZERO);
    service.setDutyStore(store);
    service.restoreDutyBindings(clock.get());
    service.scheduledDepartureAt(event("train-A", 0, Instant.parse("2026-03-02T08:00:05Z")));
    store.tokens.put("train-B", store.tokens.remove("train-A"));
    store.writes.clear();
    List<TripCancellations.Cancellation> heard = new ArrayList<>();
    service.setCancellationListener(heard::add);

    service.retain(List.of());

    assertTrue(store.writes.isEmpty());
    assertTrue(heard.isEmpty());
    assertEquals(0, service.vacantDutyCount());
    assertTrue(service.dutyBindingOf("train-A").isEmpty());
  }

  /** 读记录失败时兜底清理什么都不清：不知道哪些离线车还在，清掉归属会让交路被别的车接走。 */
  @Test
  void retainKeepsEverythingWhenTheStoreCannotBeRead() {
    Timetable table = timetable(TimetableStatus.PUBLISHED, 2);
    RecordingStore store = new RecordingStore(new HashMap<>());
    TimetableService service = service(table, Duration.ZERO);
    service.setDutyStore(store);
    service.restoreDutyBindings(clock.get());
    service.scheduledDepartureAt(event("train-A", 0, Instant.parse("2026-03-02T08:00:05Z")));
    store.failReads = 1;

    assertDoesNotThrow(() -> service.retain(List.of()));

    assertTrue(service.dutyBindingOf("train-A").isPresent());
    assertTrue(service.assignmentOf("train-A").isPresent());
  }

  /** 正常巡检不查属性，离线车和失败的读操作不放弃绑定，确认销毁只开一张补车票。 */
  @Test
  void signalSweepOnlyChecksMissingOwnersAfterRecoveryAndAtBoundedRate() {
    Timetable table = timetable(TimetableStatus.PUBLISHED, 2);
    RecordingStore store = new RecordingStore(new HashMap<>());
    TimetableService service = service(table, Duration.ZERO);
    service.setDutyStore(store);
    Instant now = clock.get();
    service.checkMissingOwners(java.util.Set.of(), now);
    assertEquals(0, store.reads);
    service.restoreDutyBindings(now);
    service.scheduledDepartureAt(event("train-A", 0, now.plusSeconds(5)));
    service.checkMissingOwners(java.util.Set.of("TRAIN-A"), now.plusSeconds(5));
    assertEquals(1, store.reads);
    service.checkMissingOwners(java.util.Set.of(), now.plusSeconds(10));
    assertEquals(2, store.reads);
    assertTrue(service.dutyBindingOf("train-A").isPresent());
    store.tokens.clear();
    store.failReads = 1;
    service.checkMissingOwners(java.util.Set.of(), now.plusSeconds(15));
    service.checkMissingOwners(java.util.Set.of(), now.plusSeconds(16));
    assertEquals(3, store.reads);
    assertTrue(service.dutyBindingOf("train-A").isPresent());
    service.checkMissingOwners(java.util.Set.of(), now.plusSeconds(20));
    assertTrue(service.dutyBindingOf("train-A").isEmpty());
    assertEquals(1, service.vacantDutyCount());
    assertEquals(1, service.replacementsDue(now.plusSeconds(420)).size());
    assertTrue(service.replacementsDue(now.plusSeconds(421)).isEmpty());
  }

  /** 替补车复走原首班，沿途的门控查询不能把已取消的首班复活。重启后仍只接表定目标。 */
  @Test
  void reliefIsNotTheOriginalPassengerTripEvenAfterRestart() {
    var table = TimetableDutyReplacementTest.passengerFirst(RouteOperationType.OPERATION);
    var duty = table.duties().getFirst();
    var day = LocalDate.parse("2026-03-02");
    var store = new RecordingStore(new HashMap<>());
    var service = service(table, Duration.ZERO);
    service.setCretLookup(id -> Optional.of(id.equals(CREATE_ROUTE)));
    service.setDutyStore(store);
    clock.set(Instant.parse("2026-03-02T07:58:00Z"));
    service.restoreDutyBindings(clock.get());
    var first =
        new TimetableService.TicketIntent(
            table.id(), duty.id(), day, RouteOperationType.OPERATION, 0);
    service.bindDuty("old", first.key(), "ticket-operation");
    service.bindDispatchedTrip("old", first, service.tripOfIntent(first));
    clock.set(clock.get().plusSeconds(20));
    service.release("old", "train-removed");
    assertTrue(service.cancellationOf(table.id(), duty.tripIds().getFirst(), day).isPresent());
    clock.set(Instant.parse("2026-03-02T07:58:39Z"));
    var next = service.replacementsDue(clock.get()).getFirst();
    assertEquals(1, next.tripIndex());
    var create =
        new TimetableService.TicketIntent(table.id(), duty.id(), day, RouteOperationType.CREATE, 1);
    assertTrue(service.canRetryReplacement(create, next.createRouteId()));
    service.setCretLookup(id -> id.equals(CREATE_ROUTE) ? Optional.empty() : Optional.of(false));
    assertFalse(service.canRetryReplacement(create, next.createRouteId()));
    service.setCretLookup(id -> Optional.of(id.equals(CREATE_ROUTE)));
    service.bindDuty("replacement", create.key(), "ticket-create");
    assertFalse(service.canRetryReplacement(create, next.createRouteId()));
    service.bindDispatchedTrip("replacement", create, Optional.empty());
    var feederStop =
        new StationStopEvent(
            "replacement",
            Optional.of(CREATE_ROUTE),
            "CRT",
            1,
            2,
            "OP:S:AAA:1",
            clock.get().plusSeconds(60));
    assertTrue(service.scheduledDepartureAt(feederStop).isEmpty());
    assertTrue(service.assignmentOf("replacement").isEmpty());
    assertTrue(service.cancellationOf(table.id(), duty.tripIds().getFirst(), day).isPresent());
    var restored = service(table, Duration.ZERO);
    restored.setDutyStore(store);
    restored.restoreDutyBindings(feederStop.at());
    assertTrue(restored.scheduledDepartureAt(feederStop).isEmpty());
    assertTrue(restored.assignmentOf("replacement").isEmpty());
    assertFalse(restored.acceptsVehicle(first, "replacement"));
    var target =
        new TimetableService.TicketIntent(
            table.id(), duty.id(), day, RouteOperationType.OPERATION, 1);
    assertTrue(restored.acceptsVehicle(target, "replacement"));
    restored.bindDispatchedTrip("replacement", target, restored.tripOfIntent(target));
    assertEquals(next.trip().id(), restored.assignmentOf("replacement").orElseThrow().tripId());
    assertEquals(2, restored.dutyProgressOf("replacement").orElseThrow().assignedTrips());
  }

  /** 卸载时提前返回，车次绑定与晚点账留着等车醒来；它们不会无限期留着：车被删掉后 TrainCarts 不再有它的属性，交路记录随之消失， 下一次兜底清理就把它清掉。 */
  @Test
  void stateKeptForAnUnloadedVehicleIsDroppedOnceItsSavedDutyIsGone() {
    Timetable table = timetable(TimetableStatus.PUBLISHED, 2);
    RecordingStore store = new RecordingStore(new HashMap<>());
    TimetableService service = service(table, Duration.ZERO);
    service.setDutyStore(store);
    service.restoreDutyBindings(clock.get());
    service.scheduledDepartureAt(event("train-A", 0, Instant.parse("2026-03-02T08:00:05Z")));

    service.release("train-A", StationStopObserver.RELEASE_UNLOADED);
    service.retain(List.of());
    assertTrue(service.assignmentOf("train-A").isPresent(), "离线期间保留");
    assertTrue(service.dutyBindingOf("train-A").isPresent());

    store.tokens.clear();
    service.retain(List.of());
    assertTrue(service.assignmentOf("train-A").isEmpty());
    assertTrue(service.dutyBindingOf("train-A").isEmpty());
    assertTrue(service.dutyProgressOf("train-A").isEmpty());
  }

  /** 跨日续班按原服务日恢复，秒以下的窗口端点按左开右闭处理。超出晚点上限或已有取消记录的票不追补。 */
  @Test
  void continuationAfterMidnightMustStillBeUsable() {
    var table = TimetableDutyReplacementTest.overnight(timetable(TimetableStatus.PUBLISHED, 2));
    var midnight = Instant.parse("2026-03-03T00:00:00Z");
    var day = LocalDate.parse("2026-03-02");
    for (int delay : List.of(-1, 0, 59, 60, 300)) {
      clock.set(midnight.plusSeconds(delay));
      var active = service(table, Duration.ofMinutes(1));
      active.setDutyStore(new RecordingStore(new HashMap<>(Map.of("old", token(table, day, 0)))));
      active.restoreDutyBindings(clock.get());
      var due = active.tripsBetween(midnight.minusNanos(1), midnight);
      assertEquals(1, due.size());
      assertTrue(active.tripsBetween(midnight, midnight.plusNanos(1)).isEmpty());
      var recovered = active.drainRecoveredContinuations(clock.get(), id -> true);
      assertEquals(delay >= 0 && delay < 60 ? due : List.of(), recovered);
      assertTrue(active.drainRecoveredContinuations(clock.get(), id -> true).isEmpty());
    }
  }

  /** 已经被取消的续班不能因恢复车底而自动恢复出票。 */
  @Test
  void cancelledContinuationStaysCancelledOnRestore() {
    var table = timetable(TimetableStatus.PUBLISHED, 2);
    var departure = Instant.parse("2026-03-02T08:10:00Z");
    clock.set(departure.plusSeconds(4));
    var active = service(table, Duration.ofMinutes(1));
    active.setDutyStore(
        new RecordingStore(
            new HashMap<>(Map.of("old", token(table, LocalDate.parse("2026-03-02"), 0)))));
    var trip = active.tripsBetween(departure.minusSeconds(1), departure).getFirst();
    active.cancelUndispatched(trip, "cancel-before-restore");
    active.restoreDutyBindings(clock.get());
    assertTrue(active.drainRecoveredContinuations(clock.get(), id -> true).isEmpty());
    assertTrue(active.cancellationOf(table.id(), trip.trip().id(), trip.serviceDate()).isPresent());
  }

  /** 停服错过末班回库，首次出票只补当前服务日的这一张；未跑完、尚未到点或超窗都不补。 */
  @Test
  void recoveredPassengerReturnRequiresLastTripAndLiveWindow() {
    Timetable base = timetable(TimetableStatus.PUBLISHED, 2);
    var duty = base.duties().getFirst();
    var trips = new ArrayList<>(base.trips());
    trips.add(
        new TimetableTrip(
            java.util.UUID.randomUUID(),
            base.id(),
            duty.returnRouteId().orElseThrow(),
            2,
            "RET-001",
            duty.returnSecondOfDay(),
            Optional.of(duty.id())));
    Timetable table = base.withTripsAndDuties(trips, base.duties());
    LocalDate day = LocalDate.of(2026, 3, 2);
    Instant departure =
        day.atStartOfDay(table.zoneId()).toInstant().plusSeconds(duty.returnSecondOfDay());
    for (int seconds : List.of(-1, 0, 19, 300)) {
      for (int index : List.of(0, 1)) {
        clock.set(departure.plusSeconds(seconds));
        TimetableService service = service(table, Duration.ofSeconds(900));
        service.setDutyStore(
            new RecordingStore(new HashMap<>(Map.of("Train-A", token(table, day, index)))));
        service.restoreDutyBindings(clock.get());
        assertTrue(
            service.drainRecoveredReturns(clock.get(), route -> false).isEmpty(), "出车计划还未加载");
        var recovered = service.drainRecoveredReturns(clock.get(), route -> true);
        boolean expected = index == 1 && seconds >= 0 && seconds < 300;
        assertEquals(expected ? 1 : 0, recovered.size(), "末班索引=" + index + " 晚点=" + seconds);
        if (expected) {
          assertEquals(departure, recovered.getFirst().departure());
          assertEquals(duty.id(), recovered.getFirst().duty().id());
          assertTrue(service.nextDepartureOf("Train-A").isPresent());
        }
        assertTrue(service.drainRecoveredReturns(clock.get(), route -> true).isEmpty());
      }
    }
  }
}
