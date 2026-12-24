package org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable;

import static org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableServiceTest.CREATE_ROUTE;
import static org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableServiceTest.event;
import static org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableServiceTest.providerWith;
import static org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableServiceTest.timetable;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationStopObserver;
import org.junit.jupiter.api.Test;

/**
 * 交路换车：严重晚点、接不上下一班的车从交路上换下来，替补车从车库出来接它还赶得上的班次。
 *
 * <p>夹具是一个三班的交路 D001（08:00、08:10、08:20 从 AAA 发车），出库线路 DEP → AAA 走行 60 秒、就绪 120 秒， 发车容差 300 秒。
 */
class TimetableDutyReplacementTest {

  private static final Instant T0 = Instant.parse("2026-03-02T08:00:05Z");

  private final AtomicReference<Instant> clock = new AtomicReference<>(T0);
  private final List<String> logs = new ArrayList<>();
  private final TimetableService service = new TimetableService(clock::get, logs::add);

  private void start(Timetable published) {
    service.applySettings(
        new TimetableService.Settings(
            true, true, Duration.ofSeconds(120), Duration.ofSeconds(300), Duration.ofSeconds(300)));
    service.reload(providerWith(published));
    service.scheduledDepartureAt(event("train-A", 0, T0));
  }

  /** 同 {@link #start}，另设晚点上限 900 秒。 */
  private void startWithDelayCap(Timetable published) {
    service.applySettings(
        new TimetableService.Settings(
            true,
            true,
            Duration.ofSeconds(120),
            Duration.ofSeconds(300),
            Duration.ofSeconds(300),
            Duration.ZERO,
            Duration.ofSeconds(900)));
    service.reload(providerWith(published));
    service.scheduledDepartureAt(event("train-A", 0, T0));
  }

  /** 第二班（交路第 1 班）的票一直在等 train-A：晚点就晚发，不按容差作废。 */
  private void secondTripTicketWaits() {
    service.setPendingTicketProbe(
        intent -> intent.kind() == RouteOperationType.OPERATION && intent.tripIndex() == 1);
  }

  private TimetableService.DutyKey dutyOfTrainA() {
    return service.dutyBindingOf("train-A").orElseThrow();
  }

  private List<TimetableService.Replacement> at(String time) {
    clock.set(Instant.parse("2026-03-02T" + time + "Z"));
    return service.replacementsDue(clock.get());
  }

  /**
   * 第二班 08:10 过了容差（08:15）还没接上：替补车赶得上第三班（08:20 发，08:17 出库，走行 + 就绪 180 秒），于是把 train-A 换下来。 08:17
   * 发出替补出库票，只发一张；替补车出库即绑上交路，空缺填上，train-A 再也绑不回去。
   */
  @Test
  void aVehicleThatMissedItsNextTripIsReplacedForTheNextReachableOne() {
    start(timetable(TimetableStatus.PUBLISHED, 3));
    TimetableService.DutyKey duty = dutyOfTrainA();

    assertTrue(at("08:15:30").isEmpty(), "替补车 08:17 才需要出库");
    assertTrue(service.dutyBindingOf("train-A").isEmpty(), "train-A 已从交路上换下");
    assertTrue(service.retiredFromDuty("train-A"));
    assertTrue(service.allowsReturn("train-A"), "换下来的车没有交路可守，回库闸放行");
    assertEquals(1, service.vacantDutyCount());
    assertTrue(
        logs.stream()
            .anyMatch(
                line ->
                    line.startsWith("TIMETABLE_DUTY_VACATED train=train-A")
                        && line.contains("reason=next-trip-missed")),
        logs::toString);

    assertTrue(
        service.scheduledDepartureAt(event("train-A", 0, clock.get())).isEmpty(),
        "换下来的车在门控上按时间也匹配不回原交路（第三班 08:20 在容差内）");
    assertTrue(service.dutyBindingOf("train-A").isEmpty());

    List<TimetableService.Replacement> issued = at("08:17:00");
    assertEquals(1, issued.size());
    TimetableService.Replacement replacement = issued.get(0);
    assertEquals(2, replacement.tripIndex());
    assertEquals(CREATE_ROUTE, replacement.createRouteId());
    assertEquals(Instant.parse("2026-03-02T08:20:00Z"), replacement.departure());
    assertEquals(RouteOperationType.CREATE, replacement.leg(clock.get()).kind());
    assertEquals(
        Instant.parse("2026-03-02T08:18:00Z"),
        replacement.latestIssue(),
        "最晚 08:18 出库：计划出库 08:17 再宽限两次出票检查的相隔（08:15:30 到 08:17，至多 60 秒），晚过就赶不上准点");
    assertTrue(at("08:17:05").isEmpty(), "出库票在路上，不再派第二辆");

    service.bindDuty("train-B", duty, "ticket-create");
    assertEquals(0, service.vacantDutyCount(), "替补车绑上，空缺填上");
    assertTrue(
        logs.stream().anyMatch(line -> line.startsWith("TIMETABLE_DUTY_REPLACED train=train-B")));

    service.bindDuty("train-A", duty, "trip-assigned");
    assertEquals(duty, service.dutyBindingOf("train-B").orElseThrow());
    assertTrue(service.dutyBindingOf("train-A").isEmpty(), "换下来的车不许绑回去");
    TimetableService.TicketIntent third =
        new TimetableService.TicketIntent(
            duty.timetableId(), duty.dutyId(), duty.serviceDate(), RouteOperationType.OPERATION, 2);
    assertTrue(service.acceptsVehicle(third, "train-B"));
    assertFalse(service.acceptsVehicle(third, "train-A"));
  }

  /** 表里没有能把车送到那一班起点的出库线路：替补车赶不上，就不换——换了只会让原车连后面还接得上的班次也跑不了。 */
  @Test
  void aVehicleIsKeptWhenNoReplacementCanMakeIt() {
    start(withoutCreateRoutes(timetable(TimetableStatus.PUBLISHED, 3)));

    assertTrue(at("08:15:30").isEmpty());
    assertTrue(service.dutyBindingOf("train-A").isPresent(), "没有替补，原车照旧留在交路上");
    assertEquals(0, service.vacantDutyCount());
  }

  /** 晚点在追赶余量以内（容差 300 + 120 秒）不换：停站压缩与超速还追得回来。 */
  @Test
  void aModeratelyLateVehicleIsNotReplaced() {
    start(timetable(TimetableStatus.PUBLISHED, 3));

    clock.set(Instant.parse("2026-03-02T08:08:20Z"));
    service.observeStop(event("train-A", 1, clock.get()), false);

    assertTrue(service.dutyBindingOf("train-A").isPresent(), "晚 400 秒，还在余量以内");
  }

  /** 替补出库票作废：空缺退回待派，下一轮为还能准点接上的班次再派。08:17 出库的票 08:18 作废时第三班已来不及准点，不再派、当即取消； 剩下的班次全都过了容差就撤销空缺。 */
  @Test
  void abandonedReplacementsAreRetriedUntilNoTripIsLeft() {
    start(timetable(TimetableStatus.PUBLISHED, 3));
    at("08:15:30");
    TimetableService.Replacement first = at("08:17:00").get(0);

    service.replacementAbandoned(
        new TimetableService.TicketIntent(
            first.key().timetableId(),
            first.key().dutyId(),
            first.key().serviceDate(),
            RouteOperationType.CREATE,
            first.tripIndex()));
    assertEquals(1, at("08:17:10").size(), "作废时还来得及准点接第三班，再派一张");

    service.replacementAbandoned(
        new TimetableService.TicketIntent(
            first.key().timetableId(),
            first.key().dutyId(),
            first.key().serviceDate(),
            RouteOperationType.CREATE,
            first.tripIndex()));
    List<TripCancellations.Cancellation> heard = new ArrayList<>();
    service.setCancellationListener(heard::add);
    assertTrue(at("08:18:00").isEmpty(), "第三班已来不及准点，不再派");
    assertEquals(
        List.of(TripCancellations.Reason.VEHICLE_REMOVED),
        heard.stream().map(TripCancellations.Cancellation::reason).toList(),
        "替补接不上的第三班当即取消");
    assertEquals(1, service.vacantDutyCount());
    assertTrue(at("08:25:30").isEmpty());
    assertEquals(0, service.vacantDutyCount(), "第三班 08:25 也作废了，没有班可接");
    assertTrue(
        logs.stream()
            .anyMatch(
                line ->
                    line.startsWith("TIMETABLE_DUTY_VACANCY_CLOSED")
                        && line.contains("reason=remaining-trips-expired")),
        logs::toString);
  }

  /**
   * 提前换车只在替补车赶得上<b>下一班</b>时做：08:14 晚 740 秒，替补车现在出库 08:17 才到，赶不上第二班（08:15 截止）；
   * 它赶得上第三班，但原车晚点跑第二班也许还在容差内（终点有折返余量时）——不提前换，等第二班真的作废再说。
   */
  @Test
  void earlyReplacementRequiresTheNextTripToBeCovered() {
    start(timetable(TimetableStatus.PUBLISHED, 3));

    clock.set(Instant.parse("2026-03-02T08:14:00Z"));
    service.observeStop(event("train-A", 1, clock.get()), false);

    assertTrue(service.dutyBindingOf("train-A").isPresent());
    assertTrue(at("08:15:30").isEmpty(), "第二班作废之后照常换车，替补车 08:17 出库");
    assertTrue(service.dutyBindingOf("train-A").isEmpty());
  }

  /** 替补出库票丢了（票据追踪重置、发车复位）：它要接的那一班过了容差，在途标记作废；没有班可接就撤销空缺。 */
  @Test
  void anInFlightReplacementIsClearedOnceItsTripExpires() {
    start(timetable(TimetableStatus.PUBLISHED, 3));
    at("08:15:30");
    assertEquals(1, at("08:17:00").size());

    assertTrue(at("08:25:30").isEmpty());
    assertEquals(0, service.vacantDutyCount(), "第三班 08:25 截止，在途替补作废，空缺撤销");
  }

  /** 换下来的车绑上别的交路就回到正常运营：回收不能再把它当成换下来的车。 */
  @Test
  void aRetiredVehicleThatTakesAnotherDutyIsNoLongerRetired() {
    start(timetable(TimetableStatus.PUBLISHED, 3));
    TimetableService.DutyKey duty = dutyOfTrainA();
    at("08:15:30");
    assertTrue(service.retiredFromDuty("train-A"));

    service.bindDuty(
        "train-A",
        new TimetableService.DutyKey(
            duty.timetableId(), duty.dutyId(), duty.serviceDate().plusDays(1)),
        "trip-assigned");

    assertFalse(service.retiredFromDuty("train-A"));
  }

  /**
   * 车被清掉（清车、手动删车）时交路还有两班：交路转成空缺，替补赶不上的第二班当即取消，第三班留给替补。
   *
   * <p>08:12:30 删车：替补现在出库、走行 + 就绪 180 秒，08:15:30 才到，赶不上第二班（08:15 截止）；第三班 08:17 出库赶得上。
   * 当前这一班（起点还没开出）照旧整趟取消。
   */
  @Test
  void aRemovedVehicleHandsItsDutyToAReplacementAndCancelsWhatItCannotReach() {
    List<TripCancellations.Cancellation> heard = new ArrayList<>();
    service.setCancellationListener(heard::add);
    Timetable table = timetable(TimetableStatus.PUBLISHED, 3);
    start(table);
    List<UUID> trips = table.duties().get(0).tripIds();
    clock.set(Instant.parse("2026-03-02T08:12:30Z"));

    service.release("train-A", "health-stuck-cleanup-timeout");

    assertEquals(
        List.of(trips.get(0), trips.get(1)),
        heard.stream().map(TripCancellations.Cancellation::tripId).toList(),
        logs::toString);
    TripCancellations.Cancellation second = heard.get(1);
    assertEquals(TripCancellations.Scope.FULL, second.scope());
    assertEquals(TripCancellations.Reason.VEHICLE_REMOVED, second.reason());
    assertEquals("train-A", second.trainName().orElseThrow());
    assertTrue(
        second.detail().startsWith("duty-vacated:health-stuck-cleanup-timeout replacement-from="),
        second.detail());
    assertEquals(1, service.vacantDutyCount());
    assertTrue(
        logs.stream()
            .anyMatch(
                line ->
                    line.startsWith("TIMETABLE_DUTY_VACATED train=train-A")
                        && line.contains("reason=removed:health-stuck-cleanup-timeout")
                        && line.contains("fromTrip=1")),
        logs::toString);
    assertFalse(service.retiredFromDuty("train-A"), "车已离开运行时，不再记退役");

    List<TimetableService.Replacement> issued = at("08:17:00");
    assertEquals(1, issued.size());
    assertEquals(2, issued.get(0).tripIndex(), "替补接第三班");
    assertEquals(2, heard.size(), "第三班有替补，不取消");
  }

  /** 漏掉移除事件时，多个旧名只交接一次，重复巡检和迟到的删除事件不得重复报取消。 */
  @Test
  void missingLastOwnerHandsOverOnceAndPreservesReachableTrips() {
    List<TripCancellations.Cancellation> heard = new ArrayList<>();
    service.setCancellationListener(heard::add);
    Timetable table = timetable(TimetableStatus.PUBLISHED, 3);
    start(table);
    service.observeStop(event("train-A", 0, T0), true);
    service.bindDuty("old-name", service.dutyBindingOf("train-A").orElseThrow(), "ticket-create");
    service.retain(null);
    assertTrue(service.assignmentOf("train-A").isPresent());
    clock.set(Instant.parse("2026-03-02T08:12:30Z"));

    service.retain(List.of());
    service.retain(List.of());
    service.release("train-A", "train-removed");

    assertEquals(1, service.vacantDutyCount());
    assertEquals(
        table.duties().get(0).tripIds().subList(0, 2),
        heard.stream().map(TripCancellations.Cancellation::tripId).toList());
    assertEquals(TripCancellations.Scope.PARTIAL, heard.get(0).scope());
    assertEquals(1, heard.get(0).firstCancelledStopSequence());
    assertEquals(TripCancellations.Scope.FULL, heard.get(1).scope());
    assertEquals(
        List.of(2), at("08:17:00").stream().map(TimetableService.Replacement::tripIndex).toList());
    assertTrue(at("08:17:01").isEmpty());
    assertEquals(2, heard.size());
  }

  /** 折返后仍在同一交路上的新车名必须阻止旧名的取消与补车。 */
  @Test
  void retainDropsTheOldNameWithoutCancellingALiveDuty() {
    List<TripCancellations.Cancellation> heard = new ArrayList<>();
    service.setCancellationListener(heard::add);
    start(timetable(TimetableStatus.PUBLISHED, 3));
    var duty = service.dutyBindingOf("train-A").orElseThrow();
    service.bindDuty("train-B", duty, "ticket-operation");

    service.retain(List.of("TRAIN-B"));

    assertTrue(service.assignmentOf("train-A").isEmpty());
    assertTrue(service.dutyBindingOf("train-A").isEmpty());
    assertEquals(duty, service.dutyBindingOf("train-B").orElseThrow());
    assertEquals(0, service.vacantDutyCount());
    assertTrue(heard.isEmpty());
  }

  /** 带客 CREATE 直接排成首班时没有独立出库走行。取同车型最短折返，不能零秒折返或把待命全算进去。 */
  @Test
  void passengerFirstTripAllowsTimeToTurnBeforeTakingOver() {
    verifyPassengerReplacement(passengerFirst(RouteOperationType.CREATE));
  }

  /** 原交路首班即使是 OPERATION，只有明确的首站 CRET 才允许二次出库。 */
  @Test
  void passengerOperationRequiresConfirmedCretForRelief() {
    Timetable table = passengerFirst(RouteOperationType.OPERATION);
    service.setCretLookup(id -> Optional.of(id.equals(CREATE_ROUTE)));
    verifyPassengerReplacement(table);
  }

  /** 未就绪的缓存、旧接口用来表示未知的 true 都不能当成肯定证据。 */
  @Test
  void unknownCretCannotDispatchPassengerRelief() {
    Timetable table = passengerFirst(RouteOperationType.OPERATION);
    service.setCretLookup(id -> id.equals(CREATE_ROUTE) ? Optional.empty() : Optional.of(false));
    loseThroughVehicle(table);
    assertTrue(at("08:08:39").isEmpty());
    service.setRouteStartsWithCret(CREATE_ROUTE::equals);
    assertTrue(at("08:08:40").isEmpty());
    service.setCretLookup(id -> Optional.of(id.equals(CREATE_ROUTE)));
    assertEquals(1, at("08:08:41").size(), "缓存恢复后仍能接上，不能提前取消");
  }

  /** 首班出库到站 60 秒，短交路 21 秒接回库，长交路另有待命。 */
  static Timetable passengerFirst(RouteOperationType kind) {
    Timetable base = timetable(TimetableStatus.PUBLISHED, 2);
    VehicleDuty old = base.duties().get(0);
    TimetableTrip first =
        new TimetableTrip(
            UUID.randomUUID(),
            base.id(),
            CREATE_ROUTE,
            2,
            "CRT-1",
            8 * 3600 - 120,
            Optional.of(old.id()));
    UUID shortId = UUID.randomUUID();
    TimetableTrip shortTrip =
        new TimetableTrip(
            UUID.randomUUID(), base.id(), CREATE_ROUTE, 3, "CRT-2", 9 * 3600, Optional.of(shortId));
    List<TimetableTrip> trips = new ArrayList<>(base.trips());
    trips.add(first);
    trips.add(shortTrip);
    VehicleDuty through =
        new VehicleDuty(
            old.id(),
            base.id(),
            0,
            "D001",
            old.startDepotNodeId(),
            old.endDepotNodeId(),
            Optional.empty(),
            old.returnRouteId(),
            List.of(first.id(), old.tripIds().get(0), old.tripIds().get(1)),
            first.departureSecondOfDay(),
            old.returnSecondOfDay(),
            old.plannedEndSecondOfDay(),
            old.closeReason());
    VehicleDuty shortDuty =
        new VehicleDuty(
            shortId,
            base.id(),
            1,
            "D002",
            old.startDepotNodeId(),
            old.endDepotNodeId(),
            Optional.empty(),
            old.returnRouteId(),
            List.of(shortTrip.id()),
            9 * 3600,
            9 * 3600 + 81,
            9 * 3600 + 171,
            old.closeReason());
    List<TimetableRoutePlan> plans =
        base.routePlans().stream()
            .map(
                plan ->
                    plan.routeId().equals(CREATE_ROUTE)
                        ? new TimetableRoutePlan(
                            plan.routeId(),
                            plan.routeCode(),
                            kind,
                            0,
                            plan.stops(),
                            plan.originNodeId(),
                            plan.terminalNodeId(),
                            Optional.empty(),
                            Optional.empty())
                        : plan)
            .toList();
    // 首班提前至 07:58，必须落在同一个服务日，不能沿用原夹具 08:00 的窗口起点。
    return new Timetable(
        base.id(),
        base.companyId(),
        base.operatorId(),
        base.lineId(),
        base.code(),
        base.name(),
        base.status(),
        base.zoneId(),
        0,
        86400,
        plans,
        trips,
        List.of(through, shortDuty),
        base.notes(),
        base.createdAt(),
        base.updatedAt());
  }

  private void loseThroughVehicle(Timetable table) {
    service.applySettings(
        new TimetableService.Settings(
            true, true, Duration.ofSeconds(120), Duration.ofSeconds(300), Duration.ofSeconds(300)));
    service.reload(providerWith(table));
    var intent =
        new TimetableService.TicketIntent(
            table.id(),
            table.duties().get(0).id(),
            LocalDate.parse("2026-03-02"),
            RouteOperationType.OPERATION,
            1);
    service.bindDuty("train-A", intent.key(), "ticket-operation");
    service.bindDispatchedTrip("train-A", intent, service.tripOfIntent(intent));

    service.retain(List.of());
  }

  private void verifyPassengerReplacement(Timetable table) {
    loseThroughVehicle(table);
    assertTrue(at("08:08:38").isEmpty());
    var replacements = at("08:08:39");
    assertEquals(1, replacements.size(), logs::toString);
    assertEquals(2, replacements.get(0).tripIndex());
    assertEquals(CREATE_ROUTE, replacements.get(0).createRouteId());
    assertTrue(at("08:08:40").isEmpty(), "在途票不能重复出车");
    assertEquals(Instant.parse("2026-03-02T08:10:00Z"), replacements.get(0).departure());
  }

  /** 没有出库线路能把替补送到起点：剩下的班次当即全部取消，不再等每张票各自过容差。 */
  @Test
  void aRemovedVehicleWithoutAnyReplacementCancelsTheRestOfItsDuty() {
    List<TripCancellations.Cancellation> heard = new ArrayList<>();
    service.setCancellationListener(heard::add);
    Timetable table = withoutCreateRoutes(timetable(TimetableStatus.PUBLISHED, 3));
    start(table);
    clock.set(Instant.parse("2026-03-02T08:05:00Z"));

    service.release("train-A", "train-removed");

    assertEquals(
        table.duties().get(0).tripIds(),
        heard.stream().map(TripCancellations.Cancellation::tripId).toList(),
        logs::toString);
    assertTrue(heard.get(2).detail().endsWith("no-replacement"), heard.get(2).detail());
  }

  /** 只扣车不出票：没有替补可派，后面的班次也可能被别的车按时间接上，不提前取消，也不登记空缺。 */
  @Test
  void withoutTicketingTheRestOfTheDutyIsLeftAlone() {
    List<TripCancellations.Cancellation> heard = new ArrayList<>();
    service.setCancellationListener(heard::add);
    Timetable table = timetable(TimetableStatus.PUBLISHED, 3);
    service.applySettings(
        new TimetableService.Settings(
            true,
            false,
            Duration.ofSeconds(120),
            Duration.ofSeconds(300),
            Duration.ofSeconds(300)));
    service.reload(providerWith(table));
    service.scheduledDepartureAt(event("train-A", 0, T0));
    assertTrue(service.dutyBindingOf("train-A").isPresent());

    service.release("train-A", "train-removed");

    assertEquals(
        List.of(table.duties().get(0).tripIds().get(0)),
        heard.stream().map(TripCancellations.Cancellation::tripId).toList(),
        "只有当前这一班");
    assertEquals(0, service.vacantDutyCount());
  }

  /** 跑完交路的车回库销毁是正常收车：没有班次可交，不记空缺、不印"换下"。 */
  @Test
  void aVehicleThatFinishedItsDutyLeavesNoVacancy() {
    start(timetable(TimetableStatus.PUBLISHED, 1));

    service.release("train-A", "depot-stored");

    assertEquals(0, service.vacantDutyCount());
    assertTrue(
        logs.stream().noneMatch(line -> line.startsWith("TIMETABLE_DUTY_VACATED")), logs::toString);
  }

  /** TrainCarts 卸载不算车没了：车在离线存储里，醒来还是它。交路不交给替补，也不提前取消后面的班次。 */
  @Test
  void anUnloadedVehicleKeepsItsDutyForWhenItWakesUp() {
    List<TripCancellations.Cancellation> heard = new ArrayList<>();
    service.setCancellationListener(heard::add);
    Timetable table = timetable(TimetableStatus.PUBLISHED, 3);
    start(table);
    clock.set(Instant.parse("2026-03-02T08:12:30Z"));

    service.release("train-A", StationStopObserver.RELEASE_UNLOADED);

    assertEquals(0, service.vacantDutyCount());
    assertTrue(service.dutyBindingOf("train-A").isPresent(), "离线车辆仍持有交路");
    assertTrue(heard.isEmpty(), "卸载不代表车辆消失，不取消它正在跑的班次");
  }

  /**
   * 跨零点：交路属于 3 月 2 日的服务日，00:00 那班却在 3 月 3 日发车。当即取消要按发车的日历日登记——站牌、出票、到期作废都按日历日查，
   * 按服务日登记站牌看不到，票到期还会再发一次事件。
   */
  @Test
  void cancellationsAcrossMidnightUseTheDepartureDate() {
    List<TripCancellations.Cancellation> heard = new ArrayList<>();
    service.setCancellationListener(heard::add);
    Timetable table = overnight(timetable(TimetableStatus.PUBLISHED, 3));
    service.applySettings(
        new TimetableService.Settings(
            true, true, Duration.ofSeconds(120), Duration.ofSeconds(300), Duration.ofSeconds(300)));
    service.reload(providerWith(table));
    service.scheduledDepartureAt(event("train-A", 0, Instant.parse("2026-03-02T23:50:05Z")));
    UUID midnightTrip = table.duties().get(0).tripIds().get(1);
    clock.set(Instant.parse("2026-03-03T00:02:30Z"));

    service.release("train-A", "train-removed");

    TripCancellations.Cancellation midnight =
        heard.stream().filter(c -> c.tripId().equals(midnightTrip)).findFirst().orElseThrow();
    assertEquals(LocalDate.of(2026, 3, 3), midnight.serviceDate());
    assertEquals(Instant.parse("2026-03-03T00:00:00Z"), midnight.plannedDeparture());
    assertTrue(
        service.cancellationOf(table.id(), midnightTrip, LocalDate.of(2026, 3, 3)).isPresent());
    assertEquals(2, heard.size(), "00:10 那班替补赶得上，不取消: " + heard);
  }

  /**
   * 晚点上限：第二班 08:10 的票一直在等 train-A（续班票等本交路的车没有时限）。晚过 900 秒（08:25）还没开出， 即使没有替补可派也从交路上解下，
   * 剩下的两班当即取消——不然那张票会一直挂着，站牌上一直是一班不会来的车。
   */
  @Test
  void aVehicleBeyondTheDelayCapIsVacatedEvenWithoutAReplacement() {
    List<TripCancellations.Cancellation> heard = new ArrayList<>();
    service.setCancellationListener(heard::add);
    Timetable table = withoutCreateRoutes(timetable(TimetableStatus.PUBLISHED, 3));
    startWithDelayCap(table);
    secondTripTicketWaits();

    assertTrue(at("08:24:59").isEmpty());
    assertTrue(service.dutyBindingOf("train-A").isPresent(), "晚 899 秒，票还在等它");

    assertTrue(at("08:25:00").isEmpty(), "没有出库线路，派不出替补");
    assertTrue(service.dutyBindingOf("train-A").isEmpty());
    assertTrue(service.retiredFromDuty("train-A"), "解下的车由回收带走");
    assertTrue(
        logs.stream()
            .anyMatch(
                line ->
                    line.startsWith("TIMETABLE_DUTY_VACATED train=train-A")
                        && line.contains("reason=late-900s")
                        && line.contains("fromTrip=1")),
        logs::toString);
    assertEquals(
        table.duties().get(0).tripIds().subList(1, 3),
        heard.stream().map(TripCancellations.Cancellation::tripId).toList(),
        "剩下的两班当即取消");
    assertTrue(heard.get(0).detail().startsWith("duty-vacated:late-900s"), heard.get(0).detail());
  }

  /** 晚点上限触发后，替补赶得上的班次照常由替补接：08:25 解下，第四班 08:30 的替补 08:27 出库；中间赶不上的第二、三班取消。 */
  @Test
  void theDelayCapHandsLaterTripsToAReplacement() {
    List<TripCancellations.Cancellation> heard = new ArrayList<>();
    service.setCancellationListener(heard::add);
    Timetable table = timetable(TimetableStatus.PUBLISHED, 4);
    startWithDelayCap(table);
    secondTripTicketWaits();

    assertTrue(at("08:15:30").isEmpty());
    assertTrue(service.dutyBindingOf("train-A").isPresent(), "票还在等它：不按接不上下一班换车");

    assertTrue(at("08:25:00").isEmpty());
    assertTrue(service.dutyBindingOf("train-A").isEmpty());
    assertEquals(
        table.duties().get(0).tripIds().subList(1, 3),
        heard.stream().map(TripCancellations.Cancellation::tripId).toList());
    List<TimetableService.Replacement> issued = at("08:27:00");
    assertEquals(1, issued.size());
    assertEquals(3, issued.get(0).tripIndex());
  }

  /** 不设晚点上限（0）时，票在等的车照旧一直等。 */
  @Test
  void withoutADelayCapAWaitedVehicleKeepsItsDuty() {
    start(timetable(TimetableStatus.PUBLISHED, 3));
    secondTripTicketWaits();

    at("08:40:00");

    assertTrue(service.dutyBindingOf("train-A").isPresent());
  }

  /** 停在这里的车按表还有没有活：交路里还没跑的班次有一班从这里发车、还赶得上（没过容差，或票还在等它）就有；夹具的班次都从 AAA 发车，停在 CCC 的车没有活。 */
  @Test
  void idleForGoodFollowsTheRemainingTripsOfTheDuty() {
    start(timetable(TimetableStatus.PUBLISHED, 3));

    clock.set(Instant.parse("2026-03-02T08:05:00Z"));
    assertFalse(service.idleForGoodAt("train-A", "OP:S:AAA:1", Optional.empty()));
    assertTrue(service.idleForGoodAt("train-A", "OP:S:CCC:1", Optional.empty()), "没有一班从 CCC 发车");

    clock.set(Instant.parse("2026-03-02T08:15:30Z"));
    assertFalse(
        service.idleForGoodAt("train-A", "OP:S:AAA:2", Optional.empty()),
        "第二班过了容差，第三班 08:20 还赶得上（同一站台组）");

    clock.set(Instant.parse("2026-03-02T08:25:30Z"));
    secondTripTicketWaits();
    assertFalse(service.idleForGoodAt("train-A", "OP:S:AAA:1", Optional.empty()), "第二班的票还在等它");
    service.setPendingTicketProbe(intent -> false);
    assertTrue(service.idleForGoodAt("train-A", "OP:S:AAA:1", Optional.empty()), "剩下的班次都过了容差");
  }

  /** 换下来的车没有活；叫来的车不归时刻表判；只扣车不出票时不判。 */
  @Test
  void idleForGoodCoversRetiredButNotUnscheduledVehicles() {
    start(timetable(TimetableStatus.PUBLISHED, 3));
    at("08:15:30");
    assertTrue(service.retiredFromDuty("train-A"));
    assertTrue(service.idleForGoodAt("train-A", "OP:S:AAA:1", Optional.empty()));

    service.setUnscheduledTrain(train -> train.equals("train-A"));
    assertFalse(service.idleForGoodAt("train-A", "OP:S:AAA:1", Optional.empty()));

    service.setUnscheduledTrain(train -> false);
    service.applySettings(
        new TimetableService.Settings(
            true,
            false,
            Duration.ofSeconds(120),
            Duration.ofSeconds(300),
            Duration.ofSeconds(300)));
    assertFalse(service.idleForGoodAt("train-A", "OP:S:AAA:1", Optional.empty()));
  }

  /** 没绑交路的车只能接首班：刚跑完由时刻表出票的交路、10 分钟内没有首班从它停的地方发车时没有活；别的交路的车不判。 */
  @Test
  void anUnboundVehicleIsIdleForGoodWithoutAFirstTripNearby() {
    start(timetable(TimetableStatus.PUBLISHED, 3));
    Optional<UUID> managedRoute = Optional.of(TimetableServiceTest.ROUTE);

    clock.set(Instant.parse("2026-03-02T07:55:00Z"));
    assertFalse(service.idleForGoodAt("train-B", "OP:S:AAA:1", managedRoute), "08:00 的首班从 AAA 发车");
    assertTrue(service.idleForGoodAt("train-B", "OP:S:CCC:1", managedRoute));
    assertFalse(
        service.idleForGoodAt("train-B", "OP:S:CCC:1", Optional.of(UUID.randomUUID())),
        "不由时刻表出票的交路");
    assertFalse(service.idleForGoodAt("train-B", "OP:S:CCC:1", Optional.empty()));

    clock.set(Instant.parse("2026-03-02T07:49:00Z"));
    assertTrue(service.idleForGoodAt("train-B", "OP:S:AAA:1", managedRoute), "首班在 11 分钟后");
  }

  /**
   * 计划窗口从零点起、交路却拖过 24 点（实服三张表都是这样）：零点后的班次属于前一个服务日，在服务日的下一个日历日发车。
   *
   * <p>只认窗口起点时，00:00 那班会被算成服务日当天凌晨——整整早 24 小时，票不出、交路的续班一开始就"过了容差"。
   */
  @Test
  void tripsAfterMidnightBelongToTheDutysServiceDayWhenTheWindowStartsAtMidnight() {
    Timetable table = overnight(timetable(TimetableStatus.PUBLISHED, 3), 0, 24 * 3600);
    List<UUID> ids = table.duties().get(0).tripIds();
    TimetableTrip lateEvening = table.trip(ids.get(0)).orElseThrow();
    TimetableTrip midnight = table.trip(ids.get(1)).orElseThrow();
    LocalDate march2 = LocalDate.of(2026, 3, 2);

    assertEquals(march2, table.serviceDayOf(midnight, march2.plusDays(1)));
    assertEquals(
        Instant.parse("2026-03-03T00:00:00Z"), table.departureOnServiceDay(midnight, march2));
    assertEquals(march2, table.serviceDayOf(lateEvening, march2));
    assertEquals(
        Instant.parse("2026-03-02T23:50:00Z"), table.departureOnServiceDay(lateEvening, march2));

    Timetable morning = timetable(TimetableStatus.PUBLISHED, 3);
    TimetableTrip first = morning.trip(morning.duties().get(0).tripIds().get(0)).orElseThrow();
    assertEquals(march2, morning.serviceDayOf(first, march2), "白天的交路不受影响");
  }

  /** 同一份表挪到深夜：三班 23:50、00:00、00:10，计划窗口 23:00 起，后两班跨零点。 */
  static Timetable overnight(Timetable source) {
    return overnight(source, 23 * 3600, 25 * 3600);
  }

  /** 同一份表挪到深夜，计划窗口另给。 */
  static Timetable overnight(Timetable source, int serviceStart, int serviceEnd) {
    VehicleDuty duty = source.duties().get(0);
    int[] departures = {23 * 3600 + 50 * 60, 0, 10 * 60};
    List<TimetableTrip> trips = new ArrayList<>();
    for (int i = 0; i < source.trips().size(); i++) {
      TimetableTrip trip = source.trips().get(i);
      trips.add(
          new TimetableTrip(
              trip.id(),
              trip.timetableId(),
              trip.routeId(),
              trip.sequence(),
              trip.tripCode(),
              departures[i],
              trip.dutyId()));
    }
    VehicleDuty shifted =
        new VehicleDuty(
            duty.id(),
            duty.timetableId(),
            duty.sequence(),
            duty.dutyCode(),
            duty.startDepotNodeId(),
            duty.endDepotNodeId(),
            duty.createRouteId(),
            duty.returnRouteId(),
            duty.tripIds(),
            departures[0] - 180,
            24 * 3600 + departures[2] + 230 + 120,
            24 * 3600 + departures[2] + 230 + 120 + 90,
            duty.closeReason());
    return new Timetable(
        source.id(),
        source.companyId(),
        source.operatorId(),
        source.lineId(),
        source.code(),
        source.name(),
        source.status(),
        source.zoneId(),
        serviceStart,
        serviceEnd,
        source.routePlans(),
        trips,
        List.of(shifted),
        source.notes(),
        source.createdAt(),
        source.updatedAt());
  }

  /** 同一份表去掉 CREATE 线路：替补车无路可走。 */
  private static Timetable withoutCreateRoutes(Timetable source) {
    return new Timetable(
        source.id(),
        source.companyId(),
        source.operatorId(),
        source.lineId(),
        source.code(),
        source.name(),
        source.status(),
        source.zoneId(),
        source.serviceStartSecondOfDay(),
        source.serviceEndSecondOfDay(),
        source.routePlans().stream()
            .filter(plan -> plan.kind() != RouteOperationType.CREATE)
            .toList(),
        source.trips(),
        source.duties(),
        source.notes(),
        source.createdAt(),
        source.updatedAt());
  }
}
