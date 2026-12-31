package org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.LayoverRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationStopEvent;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.model.TripSource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.Timetable;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableDutyStore;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableRoutePlan;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableService;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableStatus;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableStop;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableTrip;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.VehicleDuty;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.repository.TimetableRepository;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;
import org.junit.jupiter.api.Test;

/**
 * 表定出票的交路意图：一个 duty 的出库票、两张运营票、回库票各自知道自己是谁，并通过三个钩子交给票据分配器。
 *
 * <p>这里不跑真的分配器：只验证本层给出的答案——候选过滤、到期时刻、派发回调——是对的。
 */
class TimetableSpawnManagerTest {

  private static final ZoneId ZONE = ZoneId.of("UTC");
  private static final UUID COMPANY = UUID.randomUUID();
  private static final UUID OPERATOR = UUID.randomUUID();
  private static final UUID LINE = UUID.randomUUID();
  private static final UUID ROUTE = UUID.randomUUID();
  private static final UUID CREATE_ROUTE = UUID.randomUUID();
  private static final UUID RETURN_ROUTE = UUID.randomUUID();
  private static final UUID TIMETABLE = UUID.randomUUID();
  private static final UUID DUTY = UUID.randomUUID();
  private static final UUID TRIP_ONE = UUID.randomUUID();
  private static final UUID TRIP_TWO = UUID.randomUUID();
  private static final Instant DAY = Instant.parse("2026-03-02T00:00:00Z");

  /** 模拟轨道核验重试跨过发车秒。只补冻结期间那一班，不补停服期间的出库票，也不重复出票。 */
  @Test
  void recoveryRetriesPreserveFirstWindowUntilNormalPolling() {
    Fixture fixture = fixture();
    Instant due = DAY.plusSeconds(8 * 3600);
    fixture.manager.markRecoveryStart(due.minusSeconds(10));
    fixture.manager.markRecoveryStart(due.plusSeconds(1));
    List<SpawnTicket> tickets =
        fixture.manager.pollDueTickets(fixture.provider, due.plusSeconds(2));
    assertEquals(1, tickets.size());
    assertEquals(ROUTE, tickets.getFirst().service().routeId());
    assertEquals(due, tickets.getFirst().dueAt());
    fixture.manager.complete(tickets.getFirst());
    fixture.manager.markRecoveryStart(due.minusSeconds(10));
    assertTrue(fixture.manager.pollDueTickets(fixture.provider, due.plusSeconds(3)).isEmpty());
  }

  /** 走行票同样遵守左开右闭窗口。核验过久时沿用既有追补上限。 */
  @Test
  void recoveryWindowHonorsLegBoundaryAndCatchUpLimit() {
    Instant due = DAY.plusSeconds(8 * 3600 - 180);
    Fixture fixture = fixture();
    fixture.manager.markRecoveryStart(due.minusSeconds(1));
    List<SpawnTicket> tickets = fixture.manager.pollDueTickets(fixture.provider, due);
    assertEquals(1, tickets.size());
    assertEquals(CREATE_ROUTE, tickets.getFirst().service().routeId());

    Fixture boundary = fixture();
    boundary.manager.markRecoveryStart(due);
    assertTrue(boundary.manager.pollDueTickets(boundary.provider, due.plusSeconds(2)).isEmpty());

    Fixture expired = fixture();
    expired.service.applySettings(
        new TimetableService.Settings(
            true, true, Duration.ofSeconds(120), Duration.ofSeconds(300), Duration.ofSeconds(5)));
    expired.manager.markRecoveryStart(due.minusSeconds(1));
    assertTrue(expired.manager.pollDueTickets(expired.provider, due.plusSeconds(6)).isEmpty());
  }

  /** 带客出库展示行只绑定走行票，不另外出车，也不消耗首个运营班次的进度。 */
  @Test
  void passengerCreateDisplayRowSharesOneTicketAndKeepsOperationProgressAtZero() {
    Timetable table = timetable();
    var createTrip =
        new TimetableTrip(
            UUID.randomUUID(),
            TIMETABLE,
            CREATE_ROUTE,
            2,
            "CRT-001",
            8 * 3600 - 180,
            Optional.of(DUTY));
    List<TimetableTrip> rows = new ArrayList<>(table.trips());
    rows.add(createTrip);
    Fixture fixture = fixture(table.withTripsAndDuties(rows, table.duties()));
    List<SpawnTicket> tickets = fixture.pollAll();
    assertEquals(4, tickets.size(), "展示行不增加独立出票");
    assertEquals(
        TRIP_ONE,
        fixture.manager.pickupTripOf(tickets.get(0)).orElseThrow().trip().id(),
        "驾驶员接车仍以要接的运营班次为准");
    fixture.manager.onDispatched(tickets.get(0), "passenger-create");
    assertEquals(
        Optional.of(createTrip.id()),
        fixture
            .service
            .assignmentOf("passenger-create")
            .map(
                org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableAssignment
                    ::tripId));
    assertEquals(
        0, fixture.service.dutyProgressOf("passenger-create").orElseThrow().assignedTrips());
    assertEquals(
        Optional.of(tickets.get(0).dueAt()),
        fixture.service.plannedDepartureOf("passenger-create", 0),
        "窗口前出库的展示车次仍属于实际出票当天");
    fixture.manager.onDispatched(tickets.get(1), "passenger-create");
    assertEquals(
        1, fixture.service.dutyProgressOf("passenger-create").orElseThrow().assignedTrips());
  }

  /** 未派出的带客出库票作废时同步取消展示车次，不把取消记到运营首班。 */
  @Test
  void abandonedPassengerCreateCancelsItsDisplayTrip() {
    Timetable table = passengerCreateTimetable();
    Fixture fixture = fixture(table);
    SpawnTicket create = fixture.pollAll().get(0);
    var display = table.legTrip(table.duties().get(0), RouteOperationType.CREATE).orElseThrow();
    List<org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TripCancellations.Cancellation>
        cancelled = new ArrayList<>();
    fixture.service.setCancellationListener(cancelled::add);

    fixture.manager.complete(create);
    fixture.manager.complete(create);

    var date = java.time.LocalDate.ofInstant(create.dueAt(), ZONE);
    assertEquals(1, cancelled.size(), "重复完成不能重复发送取消事件");
    assertTrue(fixture.service.cancellationOf(TIMETABLE, display.id(), date).isPresent());
    assertTrue(fixture.service.cancellationOf(TIMETABLE, TRIP_ONE, date).isEmpty());
  }

  /** 提前出票进入重试队列的带客出库票过期，仍走同一取消路径。 */
  @Test
  void expiredPassengerCreateRetryCancelsItsDisplayTrip() {
    Timetable table = passengerCreateTimetable();
    Fixture fixture = fixture(table);
    fixture.manager.pollDueTickets(fixture.provider, DAY.plusSeconds(7 * 3600));
    SpawnTicket create =
        fixture.manager.pollDueTickets(fixture.provider, DAY.plusSeconds(8 * 3600 - 180)).get(0);
    fixture.manager.requeue(create);
    assertEquals(fixture.manager.snapshotQueue().size(), fixture.manager.queuedTicketCount());
    assertFalse(fixture.manager.supersededForBoard(create), "按表出票的重试仍须在站牌显示");
    fixture.manager.pollDueTickets(fixture.provider, create.dueAt().plusSeconds(301));
    var display = table.legTrip(table.duties().get(0), RouteOperationType.CREATE).orElseThrow();
    assertTrue(
        fixture
            .service
            .cancellationOf(
                TIMETABLE, display.id(), java.time.LocalDate.ofInstant(create.dueAt(), ZONE))
            .isPresent());
  }

  /** 中途开服没有出库票窗口：缺车的按需交路只补还能准点接上的班次，按它的计划出库时刻出票，并且一单只派一辆。 */
  @Test
  void coldStartRecoversAnUnboundOperationDispatchedDuty() {
    SpawnService create = service(CREATE_ROUTE, "CRT", "OP:D:DEP:1");
    SpawnPlan demandPlan =
        new SpawnPlan(
            Instant.EPOCH,
            List.of(
                new SpawnService(
                    create.key(),
                    create.companyId(),
                    create.companyCode(),
                    create.operatorId(),
                    create.operatorCode(),
                    create.lineId(),
                    create.lineCode(),
                    create.routeId(),
                    create.routeCode(),
                    Optional.empty(),
                    create.depotNodeId()),
                service(ROUTE, "R1", "OP:D:DEP:1"),
                service(RETURN_ROUTE, "RET", "OP:D:DEP:1")));
    Fixture fixture = fixture(timetable(), demandPlan);
    fixture.service.setPendingTicketProbe(fixture.manager::hasPendingTicket);
    assertTrue(
        fixture
            .manager
            .pollDueTickets(fixture.provider, DAY.plusSeconds(8 * 3600 + 5 * 60))
            .isEmpty(),
        "第二班 08:10 的替补 08:07 才出库");
    Instant now = DAY.plusSeconds(8 * 3600 + 7 * 60);

    List<SpawnTicket> tickets = fixture.manager.pollDueTickets(fixture.provider, now);

    assertEquals(1, tickets.size(), tickets::toString);
    SpawnTicket replacement = tickets.get(0);
    assertEquals(CREATE_ROUTE, replacement.service().routeId());
    assertEquals(
        1,
        fixture
            .manager
            .pickupTripOf(replacement)
            .orElseThrow()
            .timetable()
            .duties()
            .get(0)
            .tripIds()
            .indexOf(TRIP_TWO));
    assertEquals(TRIP_TWO, fixture.manager.pickupTripOf(replacement).orElseThrow().trip().id());
    assertTrue(fixture.manager.pollDueTickets(fixture.provider, now.plusSeconds(1)).isEmpty());
    fixture.manager.onDispatched(replacement, "replacement");
    assertTrue(fixture.manager.pollDueTickets(fixture.provider, now.plusSeconds(2)).isEmpty());
  }

  /** 开服补车只补一次：交路时间窗还没过、但已经没有能补的班次时，后续出票不能每轮都重新补登、再以过期关掉（刷日志、重派已取消的班）。 */
  @Test
  void coldStartRecoveryRunsOnceAfterRestore() {
    Fixture fixture = fixture(timetable(), demandPlan());
    fixture.service.setPendingTicketProbe(fixture.manager::hasPendingTicket);
    Instant now = DAY.plusSeconds(8 * 3600 + 16 * 60);

    for (int i = 0; i < 3; i++) {
      assertTrue(
          fixture.manager.pollDueTickets(fixture.provider, now.plusSeconds(5L * i)).isEmpty());
    }

    long closed =
        fixture.logs.stream()
            .filter(line -> line.startsWith("TIMETABLE_DUTY_VACANCY_CLOSED"))
            .count();
    assertEquals(1, closed, fixture.logs::toString);
  }

  /** 正常票从门控重试恢复时优先，替补只在另一股道或车库有余量时尝试。 */
  @Test
  void gateRetryAlwaysPrecedesReliefOnTheSelectedTrack() {
    Fixture fixture = fixture(timetable(), demandPlan());
    Instant now = DAY.plusSeconds(8 * 3600 + 7 * 60);
    fixture.manager.pollDueTickets(fixture.provider, now.minusSeconds(120));
    SpawnTicket replacement =
        fixture
            .manager
            .pollDueTickets(fixture.provider, now)
            .getFirst()
            .withSelectedDepot("OP:D:DEP:1");
    var normal =
        new SpawnTicket(
            UUID.randomUUID(),
            replacement.service(),
            now,
            now,
            0,
            0,
            Optional.of("op:d:dep:1"),
            Optional.of("route-blocked:origin"));
    var other = normal.withSelectedDepot("OP:D:DEP:2");
    assertEquals(
        List.of(normal, other, replacement),
        fixture.manager.replacementLast(List.of(normal, replacement, other)));
    assertTrue(fixture.manager.yieldsToDepotTicket(replacement, List.of(normal)));
    assertFalse(fixture.manager.yieldsToDepotTicket(replacement, List.of(other)));
    assertFalse(fixture.manager.yieldsToDepotTicket(normal, List.of(replacement)));
  }

  /** 排队期间接班目标被取消，重试不能继续放车，也不能改绑到别的班次。 */
  @Test
  void queuedReplacementRechecksTargetAfterDepotWasBusy() {
    Fixture fixture = fixture(timetable(), demandPlan());
    fixture.service.setPendingTicketProbe(fixture.manager::hasPendingTicket);
    Instant now = DAY.plusSeconds(8 * 3600 + 7 * 60);
    fixture.manager.pollDueTickets(fixture.provider, now.minusSeconds(120));
    SpawnTicket replacement = fixture.manager.pollDueTickets(fixture.provider, now).getFirst();
    var intent = fixture.manager.ticketIntentOf(replacement).orElseThrow();
    var target = fixture.manager.pickupTripOf(replacement).orElseThrow();
    fixture.manager.requeue(replacement.delayedUntil(now.plusSeconds(1), "busy"));
    var retry = fixture.manager.pollDueTickets(fixture.provider, now.plusSeconds(1)).getFirst();
    assertEquals(replacement.id(), retry.id());
    fixture.manager.requeue(retry.delayedUntil(now.plusSeconds(2), "busy"));
    fixture.service.cancelUndispatched(target, "withdrawn");
    assertTrue(fixture.manager.pollDueTickets(fixture.provider, now.plusSeconds(2)).isEmpty());
    assertFalse(fixture.manager.hasPendingTicket(intent));
    assertTrue(
        fixture.service.cancellationOf(TIMETABLE, TRIP_TWO, target.serviceDate()).isPresent());
  }

  /** 归属读失败时不放出库重试，恢复后原车已经接手就静默撤票，不连带取消运营班次。 */
  @Test
  void queuedReplacementWaitsForRecoveryAndYieldsToSurvivor() {
    Fixture fixture = fixture(timetable(), demandPlan());
    fixture.service.setPendingTicketProbe(fixture.manager::hasPendingTicket);
    Instant now = DAY.plusSeconds(8 * 3600 + 7 * 60);
    fixture.manager.pollDueTickets(fixture.provider, now.minusSeconds(120));
    SpawnTicket replacement = fixture.manager.pollDueTickets(fixture.provider, now).get(0);
    var intent = fixture.manager.ticketIntentOf(replacement).orElseThrow();
    fixture.manager.requeue(replacement.delayedUntil(now.plusSeconds(1), "busy"));
    var store = mock(TimetableDutyStore.class);
    when(store.read()).thenThrow(new IllegalStateException("offline")).thenReturn(Map.of());
    fixture.service.setDutyStore(store);
    assertTrue(fixture.manager.pollDueTickets(fixture.provider, now.plusSeconds(2)).isEmpty());
    assertTrue(fixture.manager.hasPendingTicket(intent));
    fixture.service.bindDuty("survivor", intent.key(), "test-survivor");
    assertTrue(fixture.manager.pollDueTickets(fixture.provider, now.plusSeconds(3)).isEmpty());
    assertFalse(fixture.manager.hasPendingTicket(intent));
    assertTrue(
        fixture
            .service
            .cancellationOf(TIMETABLE, TRIP_TWO, java.time.LocalDate.ofInstant(now, ZONE))
            .isEmpty());
  }

  /** 替补票派出时交路已被别的车接下（重启后留在线上的车按时间绑回）：不能再把第二辆车绑上同一交路。 */
  @Test
  void dispatchDoesNotBindASecondVehicleToARunningDuty() {
    Fixture fixture = fixture(timetable(), demandPlan());
    fixture.service.setPendingTicketProbe(fixture.manager::hasPendingTicket);
    fixture.manager.pollDueTickets(fixture.provider, DAY.plusSeconds(8 * 3600 + 5 * 60));
    Instant now = DAY.plusSeconds(8 * 3600 + 7 * 60);
    SpawnTicket replacement = fixture.manager.pollDueTickets(fixture.provider, now).get(0);
    var duty = fixture.manager.pickupTripOf(replacement).orElseThrow();
    fixture.service.bindDuty(
        "survivor",
        new org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableService.DutyKey(
            TIMETABLE,
            duty.timetable().duties().get(0).id(),
            java.time.LocalDate.ofInstant(now, ZONE)),
        "test-survivor");

    fixture.manager.onDispatched(replacement, "replacement");

    assertTrue(fixture.service.dutyBindingOf("replacement").isEmpty(), "交路已有车时不绑第二辆");
    assertTrue(fixture.service.dutyBindingOf("survivor").isPresent());
  }

  private static SpawnPlan demandPlan() {
    SpawnService create = service(CREATE_ROUTE, "CRT", "OP:D:DEP:1");
    return new SpawnPlan(
        Instant.EPOCH,
        List.of(
            new SpawnService(
                create.key(),
                create.companyId(),
                create.companyCode(),
                create.operatorId(),
                create.operatorCode(),
                create.lineId(),
                create.lineCode(),
                create.routeId(),
                create.routeCode(),
                Optional.empty(),
                create.depotNodeId()),
            service(ROUTE, "R1", "OP:D:DEP:1"),
            service(RETURN_ROUTE, "RET", "OP:D:DEP:1")));
  }

  /** 一天之内的四张票按时间依次出现，各带正确的交路意图：CREATE、第 0 班、第 1 班、RETURN。 */
  @Test
  void ticketsCarryTheirDutyIntent() {
    Fixture fixture = fixture();

    List<SpawnTicket> tickets = fixture.pollAll();

    assertEquals(4, tickets.size(), () -> tickets.toString());
    assertEquals(CREATE_ROUTE, tickets.get(0).service().routeId());
    assertEquals(ROUTE, tickets.get(1).service().routeId());
    assertEquals(ROUTE, tickets.get(2).service().routeId());
    assertEquals(RETURN_ROUTE, tickets.get(3).service().routeId());
    assertEquals(DAY.plusSeconds(8 * 3600 - 180), tickets.get(0).dueAt(), "出库票提前走行 + 就绪");
    assertEquals(DAY.plusSeconds(8 * 3600), tickets.get(1).dueAt());
    assertEquals(DAY.plusSeconds(8 * 3600 + 600), tickets.get(2).dueAt());
    assertEquals(DAY.plusSeconds(8 * 3600 + 950), tickets.get(3).dueAt(), "回库票在末班到达 + 折返");
  }

  /** 续班票只接本交路的车：没绑交路的车能接首班，接不了第二班；派发回调把车绑上后就能接了。 */
  @Test
  void continuationTicketWaitsForItsOwnVehicle() {
    Fixture fixture = fixture();
    List<SpawnTicket> tickets = fixture.pollAll();
    SpawnTicket first = tickets.get(1);
    SpawnTicket second = tickets.get(2);

    assertTrue(fixture.manager.acceptsCandidate(first, "train-fresh"), "首班可以接没绑交路的车");
    assertFalse(fixture.manager.acceptsCandidate(second, "train-fresh"), "续班要等本交路的车");

    fixture.manager.onDispatched(first, "train-fresh");

    assertTrue(fixture.manager.acceptsCandidate(second, "train-fresh"), "跑了首班的车就是本交路的车");
    assertFalse(fixture.manager.acceptsCandidate(second, "train-stranger"));
    assertTrue(fixture.manager.acceptsCandidate(mock(SpawnTicket.class), "anyone"), "不是本层的票一律放行");
  }

  /** 驾驶员接车按票找车次：出库票是交路首班，运营票是自己那一班，回库票与别层的票没有。 */
  @Test
  void pickupTripFollowsTheTicketIntent() {
    Fixture fixture = fixture();
    List<SpawnTicket> tickets = fixture.pollAll();

    TimetableService.DueTrip viaCreate = fixture.manager.pickupTripOf(tickets.get(0)).orElseThrow();
    TimetableService.DueTrip first = fixture.manager.pickupTripOf(tickets.get(1)).orElseThrow();
    assertEquals("R1-001", viaCreate.trip().tripCode());
    assertEquals("R1-001", first.trip().tripCode());
    assertEquals(first.serviceDate(), viaCreate.serviceDate(), "出库票找到的车次与运营票同一天");
    assertEquals(
        "R1-002", fixture.manager.pickupTripOf(tickets.get(2)).orElseThrow().trip().tripCode());
    assertTrue(fixture.manager.pickupTripOf(tickets.get(3)).isEmpty());
    assertTrue(fixture.manager.pickupTripOf(mock(SpawnTicket.class)).isEmpty());
  }

  /** 交路首班有出库走行：列车从交路的车库出车；续班由终点站待命车接，不从车库出车。 */
  @Test
  void depotOriginIsTheDutysStartDepotForItsFirstTrip() {
    Fixture fixture = fixture();

    assertEquals(Optional.of("OP:D:DEP:1"), fixture.service().depotOriginOf(TIMETABLE, "R1-001"));
    assertTrue(fixture.service().depotOriginOf(TIMETABLE, "R1-002").isEmpty());
    assertTrue(fixture.service().depotOriginOf(UUID.randomUUID(), "R1-001").isEmpty());
  }

  /** 重试队列里的票同样到期作废：被 requeue 的出库票过了容差不会再被放出来。 */
  @Test
  void requeuedTicketsExpireToo() {
    Fixture fixture = fixture();
    SpawnTicket create = fixture.pollAll().get(0);
    fixture.logs.clear();

    fixture.manager.requeue(create.delayedUntil(create.dueAt().plusSeconds(10), "depot-busy"));
    List<SpawnTicket> beforeExpiry =
        fixture.manager.pollDueTickets(fixture.provider, create.dueAt().plusSeconds(60));
    fixture.manager.requeue(create.delayedUntil(create.dueAt().plusSeconds(70), "depot-busy"));
    List<SpawnTicket> afterExpiry =
        fixture.manager.pollDueTickets(fixture.provider, create.dueAt().plusSeconds(301));

    assertTrue(beforeExpiry.stream().anyMatch(t -> t.id().equals(create.id())), "容差内照常重试");
    assertTrue(afterExpiry.stream().noneMatch(t -> t.id().equals(create.id())), "过了容差不再放出");
    assertTrue(
        fixture.logs.stream()
            .anyMatch(line -> line.contains("reason=abandoned") && line.contains("CREATE")),
        () -> fixture.logs.toString());
    assertTrue(fixture.manager.expiryOf(create).isEmpty(), "作废后不再跟踪");
  }

  /** 跨零点：00:20 那班的交路意图用服务日，与前一晚出库票绑的车对得上。 */
  @Test
  void overnightTripsShareTheServiceDayWithTheirCreateLeg() {
    Fixture fixture = fixture(overnightTimetable());
    fixture.manager.pollDueTickets(fixture.provider, DAY.plusSeconds(22 * 3600));
    List<SpawnTicket> tickets =
        new ArrayList<>(
            fixture.manager.pollDueTickets(fixture.provider, DAY.plusSeconds(26 * 3600)));
    tickets.sort(
        java.util.Comparator.comparing(SpawnTicket::dueAt)
            .thenComparingLong(SpawnTicket::sequenceNumber));
    SpawnTicket create = tickets.get(0);
    SpawnTicket lateTrip = tickets.get(1);
    assertEquals(CREATE_ROUTE, create.service().routeId());
    assertEquals(DAY.plusSeconds(24 * 3600 + 20 * 60), lateTrip.dueAt(), "次日 00:20 发车");

    fixture.manager.onDispatched(create, "train-night");

    assertTrue(
        fixture.manager.acceptsCandidate(lateTrip, "train-night"),
        () -> "前一晚出库的车必须能接次日凌晨的班次: " + fixture.logs);
  }

  /** 到期 = 计划时刻 + assign-tolerance；派发成功后不再有到期。 */
  @Test
  void expiryIsDueAtPlusAssignTolerance() {
    Fixture fixture = fixture();
    SpawnTicket first = fixture.pollAll().get(1);

    assertEquals(Optional.of(first.dueAt().plusSeconds(300)), fixture.manager.expiryOf(first));
    fixture.manager.onDispatched(first, "train-1");
    fixture.manager.complete(first);
    assertTrue(fixture.manager.expiryOf(first).isEmpty());
    assertTrue(fixture.manager.expiryOf(mock(SpawnTicket.class)).isEmpty(), "不是本层的票没有到期");
  }

  /**
   * 续班票与回库票等本交路的车：交路有车在路上就不到期，晚点就晚发；首班与出库票照常到期。
   *
   * <p>本层同时如实回答"这张票还在不在等车"：派出去之后就不在了。
   */
  @Test
  void aContinuationTicketDoesNotExpireWhileItsVehicleIsOnTheWay() {
    Fixture fixture = fixture();
    List<SpawnTicket> tickets = fixture.pollAll();
    SpawnTicket create = tickets.get(0);
    SpawnTicket first = tickets.get(1);
    SpawnTicket second = tickets.get(2);
    SpawnTicket ret = tickets.get(3);
    TimetableService.TicketIntent secondIntent =
        new TimetableService.TicketIntent(
            TIMETABLE,
            DUTY,
            java.time.LocalDate.of(2026, 3, 2),
            org.fetarute.fetaruteTCAddon.company.model.RouteOperationType.OPERATION,
            1);

    assertEquals(
        Optional.of(second.dueAt().plusSeconds(300)),
        fixture.manager.expiryOf(second),
        "交路还没有车：照常到期");

    fixture.manager.onDispatched(create, "train-1");

    assertTrue(fixture.manager.expiryOf(second).isEmpty(), "车在出库走行上：续班票等它");
    assertTrue(fixture.manager.expiryOf(ret).isEmpty(), "回库票同样等它");
    assertEquals(
        Optional.of(first.dueAt().plusSeconds(300)), fixture.manager.expiryOf(first), "首班照常到期");
    assertTrue(fixture.manager.hasPendingTicket(secondIntent));

    fixture.manager.onDispatched(second, "train-1");

    assertFalse(fixture.manager.hasPendingTicket(secondIntent), "派出去就不再等车");
    assertFalse(fixture.manager.hasPendingTicket(null));

    TimetableService.TicketIntent returnIntent =
        new TimetableService.TicketIntent(
            TIMETABLE,
            DUTY,
            java.time.LocalDate.of(2026, 3, 2),
            org.fetarute.fetaruteTCAddon.company.model.RouteOperationType.RETURN,
            0);
    assertTrue(fixture.manager.hasPendingTicket(returnIntent));
    fixture.manager.complete(ret);
    assertFalse(fixture.manager.hasPendingTicket(returnIntent), "作废（没派出就完成）也不再等车");
  }

  /** 出库票派发成功后，实体车立刻绑到交路上——它就是这个 duty 的车，后面的运营票只认它。 */
  @Test
  void createDispatchBindsTheTrainToTheDuty() {
    Fixture fixture = fixture();
    SpawnTicket create = fixture.pollAll().get(0);

    fixture.manager.onDispatched(create, "train-out-of-depot");

    assertEquals(
        Optional.of(
            new TimetableService.DutyKey(TIMETABLE, DUTY, java.time.LocalDate.of(2026, 3, 2))),
        fixture.service.dutyBindingOf("train-out-of-depot"));
  }

  /** 没派出去就被放弃的票会留下 abandoned 记录；派出去的不会。 */
  @Test
  void abandonedTicketsAreLogged() {
    Fixture fixture = fixture();
    List<SpawnTicket> tickets = fixture.pollAll();
    fixture.logs.clear();

    fixture.manager.onDispatched(tickets.get(1), "train-1");
    fixture.manager.complete(tickets.get(1));
    fixture.manager.complete(tickets.get(2));

    assertEquals(
        1,
        fixture.logs.stream().filter(line -> line.contains("reason=abandoned")).count(),
        () -> fixture.logs.toString());
    assertTrue(
        fixture.logs.stream()
            .anyMatch(line -> line.contains("reason=abandoned") && line.contains("tripIndex=1")),
        () -> fixture.logs.toString());
  }

  /** 放弃的运营票登记为整趟取消；派出去的运营票、放弃的走行票都不算。 */
  @Test
  void abandonedOperationTicketCancelsItsTrip() {
    Fixture fixture = fixture();
    List<SpawnTicket> tickets = fixture.pollAll();
    List<org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TripCancellations.Cancellation>
        cancelled = new ArrayList<>();
    fixture.service.setCancellationListener(cancelled::add);
    java.time.LocalDate date = java.time.LocalDate.of(2026, 3, 2);

    fixture.manager.complete(tickets.get(0));
    fixture.manager.onDispatched(tickets.get(1), "train-1");
    fixture.manager.complete(tickets.get(1));
    fixture.manager.complete(tickets.get(2));

    assertEquals(1, cancelled.size(), () -> cancelled.toString());
    assertEquals(TRIP_TWO, cancelled.get(0).tripId());
    assertEquals(
        org.fetarute
            .fetaruteTCAddon
            .dispatcher
            .schedule
            .timetable
            .TripCancellations
            .Reason
            .NOT_DISPATCHED,
        cancelled.get(0).reason());
    assertEquals("ticket-abandoned", cancelled.get(0).detail());
    assertTrue(fixture.service.cancellationOf(TIMETABLE, TRIP_ONE, date).isEmpty());
    assertTrue(fixture.service.cancellationOf(TIMETABLE, TRIP_TWO, date).isPresent());
  }

  /** 站牌行的车次标识找回表上那一班：预测行按预测时记下的，已出没派的票按登记。 */
  @Test
  void aBoardRowsTripIdLeadsBackToItsDutyIntent() {
    Fixture fixture = fixture();
    List<SpawnTicket> forecast =
        fixture.manager.snapshotForecast(DAY.plusSeconds(8 * 3600 - 60), Duration.ofMinutes(20), 5);
    SpawnTicket second =
        forecast.stream()
            .filter(ticket -> ROUTE.equals(ticket.service().routeId()))
            .filter(ticket -> ticket.dueAt().equals(DAY.plusSeconds(8 * 3600 + 600)))
            .findFirst()
            .orElseThrow();

    TimetableService.TicketIntent intent =
        fixture.manager.intentOfServiceTrip(second.serviceTripId().orElseThrow()).orElseThrow();
    assertEquals(RouteOperationType.OPERATION, intent.kind());
    assertEquals(1, intent.tripIndex());

    List<SpawnTicket> issued = fixture.pollAll();
    fixture.manager.snapshotForecast(DAY.plusSeconds(23 * 3600), Duration.ofMinutes(1), 5);
    String firstTrip = issued.get(1).serviceTripId().orElseThrow();
    assertEquals(
        0,
        fixture.manager.intentOfServiceTrip(firstTrip).orElseThrow().tripIndex(),
        "预测窗口已过：按已出的票找");
    fixture.manager.onDispatched(issued.get(1), "train-1");
    assertEquals(
        0,
        fixture.manager.intentOfServiceTrip(firstTrip).orElseThrow().tripIndex(),
        "派出后已出的票摘掉；预测时记下的意图保留到服务日过去");
    assertTrue(fixture.manager.intentOfServiceTrip("no-such-trip").isEmpty());
  }

  /** 站台屏与只读 HTTP 接口用不同时间窗交错预测：后一次不冲掉前一次记下的意图；服务日早于前一天的随预测清掉。 */
  @Test
  void interleavedForecastsKeepEachOthersIntents() {
    Fixture fixture = fixture();
    String later =
        fixture
            .manager
            .snapshotForecast(DAY.plusSeconds(8 * 3600 - 60), Duration.ofMinutes(20), 5)
            .stream()
            .filter(ticket -> ROUTE.equals(ticket.service().routeId()))
            .filter(ticket -> ticket.dueAt().equals(DAY.plusSeconds(8 * 3600 + 600)))
            .findFirst()
            .orElseThrow()
            .serviceTripId()
            .orElseThrow();

    fixture.manager.snapshotForecast(DAY.plusSeconds(8 * 3600 - 60), Duration.ofMinutes(2), 5);
    assertTrue(fixture.manager.intentOfServiceTrip(later).isPresent(), "窄时间窗的预测不冲掉宽时间窗记下的");

    fixture.manager.snapshotForecast(DAY.plus(Duration.ofDays(3)), Duration.ofMinutes(1), 5);
    assertTrue(fixture.manager.intentOfServiceTrip(later).isEmpty(), "服务日早于前一天的清掉");
  }

  /** 重新发布时刻表（沿用 ID、更新时刻变了）：旧表记下的意图整本作废，不会被当成新表的同一车次；再预测一次又记上。 */
  @Test
  void republishingDiscardsForecastIntents() {
    Timetable original = timetable();
    Fixture fixture = fixture(original);
    Instant at = DAY.plusSeconds(8 * 3600 - 60);
    String later =
        fixture.manager.snapshotForecast(at, Duration.ofMinutes(20), 5).stream()
            .filter(ticket -> ROUTE.equals(ticket.service().routeId()))
            .filter(ticket -> ticket.dueAt().equals(DAY.plusSeconds(8 * 3600 + 600)))
            .findFirst()
            .orElseThrow()
            .serviceTripId()
            .orElseThrow();
    assertTrue(fixture.manager.intentOfServiceTrip(later).isPresent());

    Timetable republished =
        new Timetable(
            original.id(),
            original.companyId(),
            original.operatorId(),
            original.lineId(),
            original.code(),
            original.name(),
            original.status(),
            original.zoneId(),
            original.serviceStartSecondOfDay(),
            original.serviceEndSecondOfDay(),
            original.routePlans(),
            original.trips(),
            original.duties(),
            original.notes(),
            original.createdAt(),
            original.updatedAt().plusSeconds(60));
    when(fixture.provider().timetables().listPublished()).thenReturn(List.of(republished));
    fixture.service().reload(fixture.provider());
    assertTrue(fixture.manager.intentOfServiceTrip(later).isEmpty(), "旧表的意图作废");

    fixture.manager.snapshotForecast(at, Duration.ofMinutes(20), 5);
    assertTrue(fixture.manager.intentOfServiceTrip(later).isPresent(), "按新表重新记上");
  }

  /** 已取消的车次不会开出，站牌预测里不再出现；站牌与站台屏从时刻表的取消标记显示它。 */
  @Test
  void cancelledTripsAreLeftOutOfTheForecast() {
    Fixture fixture = fixture();
    List<SpawnTicket> tickets = fixture.pollAll();
    fixture.manager.complete(tickets.get(2));

    List<SpawnTicket> forecast =
        fixture.manager.snapshotForecast(DAY.plusSeconds(8 * 3600 - 60), Duration.ofMinutes(20), 5);

    List<UUID> routes = forecast.stream().map(ticket -> ticket.service().routeId()).toList();
    assertEquals(1, routes.stream().filter(ROUTE::equals).count(), () -> "只剩第 0 班: " + forecast);
    assertEquals(
        DAY.plusSeconds(8 * 3600),
        forecast.stream()
            .filter(ticket -> ROUTE.equals(ticket.service().routeId()))
            .findFirst()
            .orElseThrow()
            .dueAt());
  }

  /** 发车计划里没有的交路：预测按现拼的发车服务照样列出表定班次；出票只给解编生出的交路用现拼的服务，普通交路仍然不出。 */
  @Test
  void routesOutsideThePlanAreForecastButNotTicketed() {
    SpawnPlan withoutRoute =
        new SpawnPlan(
            Instant.EPOCH,
            List.of(
                service(CREATE_ROUTE, "CRT", "OP:D:DEP:1"),
                service(RETURN_ROUTE, "RET", "OP:D:DEP:1")));
    Fixture fixture = fixture(timetable(), withoutRoute);
    Instant now = DAY.plusSeconds(8 * 3600 - 60);

    assertTrue(
        fixture.manager.snapshotForecast(now, Duration.ofMinutes(20), 5).stream()
            .noneMatch(ticket -> ROUTE.equals(ticket.service().routeId())),
        "没接入现拼服务：计划里没有就不列");

    fixture.manager.setUnplannedServices(
        routeId ->
            ROUTE.equals(routeId)
                ? Optional.of(service(ROUTE, "R1", "OP:D:DEP:1"))
                : Optional.empty());

    assertTrue(
        fixture.manager.snapshotForecast(now, Duration.ofMinutes(20), 5).stream()
            .anyMatch(ticket -> ROUTE.equals(ticket.service().routeId())));
    assertTrue(
        fixture.manager.pollDueTickets(fixture.provider, DAY.plusSeconds(8 * 3600 + 60)).stream()
            .noneMatch(ticket -> ROUTE.equals(ticket.service().routeId())),
        "不是解编生出的交路：出票不用现拼的服务");
  }

  /** 解编生出的交路（解下的车接的班次）：交路不在发车计划里也要出票，否则解下的车等一张永远不来的票、堵住解编站。 */
  @Test
  void aSplitChildTripIsTicketedThoughItsRouteIsOutsideThePlan() {
    Timetable base = timetable();
    VehicleDuty plain = base.duties().get(0);
    VehicleDuty child =
        new VehicleDuty(
            plain.id(),
            plain.timetableId(),
            plain.sequence(),
            plain.dutyCode(),
            "OP:S:AAA:1",
            plain.endDepotNodeId(),
            Optional.empty(),
            plain.returnRouteId(),
            plain.tripIds(),
            8 * 3600,
            plain.returnSecondOfDay(),
            plain.plannedEndSecondOfDay(),
            plain.closeReason(),
            Optional.empty(),
            new org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.DutyCoupling(
                Optional.of(UUID.randomUUID()), Optional.empty()));
    Timetable table =
        new Timetable(
            base.id(),
            base.companyId(),
            base.operatorId(),
            base.lineId(),
            base.code(),
            base.name(),
            base.status(),
            base.zoneId(),
            base.serviceStartSecondOfDay(),
            base.serviceEndSecondOfDay(),
            base.routePlans(),
            base.trips(),
            List.of(child),
            base.notes(),
            base.createdAt(),
            base.updatedAt());
    Fixture fixture =
        fixture(
            table,
            new SpawnPlan(
                Instant.EPOCH,
                List.of(
                    service(CREATE_ROUTE, "CRT", "OP:D:DEP:1"),
                    service(RETURN_ROUTE, "RET", "OP:D:DEP:1"))));
    fixture.manager.setUnplannedServices(
        routeId ->
            ROUTE.equals(routeId)
                ? Optional.of(service(ROUTE, "R1", "OP:S:AAA:1"))
                : Optional.empty());

    fixture.manager.pollDueTickets(fixture.provider, DAY.plusSeconds(8 * 3600 - 60));
    List<SpawnTicket> tickets =
        fixture.manager.pollDueTickets(fixture.provider, DAY.plusSeconds(8 * 3600 + 5));

    assertTrue(
        tickets.stream().anyMatch(ticket -> ROUTE.equals(ticket.service().routeId())),
        () -> "解下的车接的第一班要出票: " + tickets + " " + fixture.logs);
  }

  /**
   * 出库票在车库口重试期间，重启后留下的车在首站接下了这个交路：出库票作废，不再出第二辆车。
   *
   * <p>2026-09-27 实服就是这个顺序——出库票被车库咽喉挡了一分钟，这期间留下的车绑走了那一班；出库票随后照发，
   * 同一交路两辆车，后出的那辆从此抢下一班。续班票不受影响：它只接本交路的车，不会多出车。
   */
  @Test
  void createTicketIsDroppedOnceItsDutyHasATrain() {
    Fixture fixture = fixture();
    List<SpawnTicket> tickets = fixture.pollAll();
    SpawnTicket create = tickets.get(0);
    SpawnTicket continuation = tickets.get(2);
    Instant now = DAY.plusSeconds(8 * 3600 + 5);
    fixture.service.scheduledDepartureAt(
        new StationStopEvent("train-restored", Optional.of(ROUTE), "R1", 0, 2, "OP:S:AAA:1", now));
    fixture.logs.clear();

    fixture.manager.requeue(create.delayedUntil(now, "depot-busy"));
    fixture.manager.requeue(continuation.delayedUntil(now, "waiting-vehicle"));
    List<SpawnTicket> released =
        fixture.manager.pollDueTickets(fixture.provider, now.plusSeconds(5));

    assertTrue(released.stream().noneMatch(t -> t.id().equals(create.id())), "交路已有车，不再出库");
    assertTrue(released.stream().anyMatch(t -> t.id().equals(continuation.id())), "续班票照常放出");
    assertTrue(
        fixture.logs.stream()
            .anyMatch(
                line ->
                    line.contains("reason=duty-already-running")
                        && line.contains("kind=CREATE")
                        && line.contains("train=train-restored")),
        () -> fixture.logs.toString());
    assertTrue(
        fixture.logs.stream().noneMatch(line -> line.contains("reason=abandoned")),
        () -> "作废原因必须是交路已有车，不能混进超时：" + fixture.logs);
    assertTrue(fixture.manager.expiryOf(create).isEmpty(), "作废后不再跟踪");
  }

  /** 首班本身从车库始发（没有出库走行）时，首班票就是出库票：交路已有车同样作废。 */
  @Test
  void depotFirstTripTicketIsDroppedOnceItsDutyHasATrain() {
    Fixture fixture = fixture(depotStartTimetable());
    List<SpawnTicket> tickets = fixture.pollAll();
    SpawnTicket firstTrip = tickets.get(0);
    assertEquals(ROUTE, firstTrip.service().routeId(), () -> tickets.toString());
    Instant now = DAY.plusSeconds(8 * 3600 + 5);
    fixture.service.scheduledDepartureAt(
        new StationStopEvent("train-restored", Optional.of(ROUTE), "R1", 0, 2, "OP:S:AAA:1", now));

    fixture.manager.requeue(firstTrip.delayedUntil(now, "depot-busy"));
    List<SpawnTicket> released =
        fixture.manager.pollDueTickets(fixture.provider, now.plusSeconds(5));

    assertTrue(
        released.stream().noneMatch(t -> t.id().equals(firstTrip.id())),
        () -> fixture.logs.toString());
  }

  /** 最早提前量：测试统一 15 分钟。 */
  private static final Duration MAX_LEAD = Duration.ofMinutes(15);

  /** 挑股道：车库空着，用命令里指定的那条。 */
  private static final EarlySpawnPlan.TrackChooser REQUESTED_TRACK =
      plan -> EarlySpawnYard.Decision.use(plan.requestedNode());

  /** 07:57 出库走行的计划时刻。 */
  private static final Instant CREATE_DEPARTURE = DAY.plusSeconds(8 * 3600 - 180);

  /** 手动提前出车：下一班出库走行现在就出票（计划时刻不变、来源记为手动、出库点为挑出的股道），正点时不再出第二张；再提前一次说下一班已出车，不往后找。 */
  @Test
  void anEarlySpawnIssuesTheNextDepotDepartureOnce() {
    Fixture fixture = fixture();
    Instant now = DAY.plusSeconds(7 * 3600 + 50 * 60);
    fixture.manager.pollDueTickets(fixture.provider, now);

    TimetableSpawnManager.EarlySpawn early =
        fixture.manager.issueEarly(
            CREATE_ROUTE, "OP:D:DEP:1", now, Duration.ofMinutes(60), MAX_LEAD, REQUESTED_TRACK);

    assertEquals(TimetableSpawnManager.EarlySpawnOutcome.ISSUED, early.outcome());
    assertEquals("R1-001", early.tripCode(), "出库走行报它要去接的那一班");
    assertEquals(Optional.of(CREATE_DEPARTURE), early.plannedDeparture());
    assertEquals(Optional.of("OP:D:DEP:1"), early.depotNode());
    List<SpawnTicket> released =
        fixture.manager.pollDueTickets(fixture.provider, now.plusSeconds(1));
    assertEquals(1, released.size(), () -> released.toString());
    SpawnTicket ticket = released.get(0);
    assertEquals(CREATE_ROUTE, ticket.service().routeId());
    assertEquals(CREATE_DEPARTURE, ticket.dueAt(), "计划时刻不变：出车后扣到这个时刻");
    assertFalse(ticket.notBefore().isAfter(now.plusSeconds(1)), "现在就放出去出车");
    assertEquals(
        org.fetarute.fetaruteTCAddon.dispatcher.schedule.model.TripSource.MANUAL, ticket.source());
    assertEquals(Optional.of("OP:D:DEP:1"), ticket.selectedDepotNodeId());
    assertTrue(fixture.manager.pickupTripOf(ticket).isPresent(), "带着交路意图：派出即绑交路");

    List<SpawnTicket> atPlanned =
        fixture.manager.pollDueTickets(fixture.provider, CREATE_DEPARTURE.plusSeconds(10));
    assertTrue(
        atPlanned.stream().noneMatch(t -> CREATE_ROUTE.equals(t.service().routeId())),
        () -> "同一班不出第二张：" + atPlanned);

    TimetableSpawnManager.EarlySpawn again =
        fixture.manager.issueEarly(
            CREATE_ROUTE, "OP:D:DEP:1", now, Duration.ofMinutes(60), MAX_LEAD, REQUESTED_TRACK);
    assertEquals(TimetableSpawnManager.EarlySpawnOutcome.ALREADY_OUT, again.outcome(), "只提前下一班");
    assertEquals("R1-001", again.tripCode());
    assertEquals(Optional.of(CREATE_DEPARTURE), again.plannedDeparture());
  }

  /** 交路已经有车在跑（例如提前出的车已经派出），下一班同样算已出车。 */
  @Test
  void anEarlySpawnRefusesWhenTheNextDutyAlreadyHasATrain() {
    Fixture fixture = fixture();
    Instant now = DAY.plusSeconds(7 * 3600 + 50 * 60);
    fixture.service.bindDuty(
        "train-A",
        new TimetableService.DutyKey(TIMETABLE, DUTY, java.time.LocalDate.of(2026, 3, 2)),
        "test");

    TimetableSpawnManager.EarlySpawn early =
        fixture.manager.issueEarly(
            CREATE_ROUTE, "OP:D:DEP:1", now, Duration.ofMinutes(60), MAX_LEAD, REQUESTED_TRACK);

    assertEquals(TimetableSpawnManager.EarlySpawnOutcome.ALREADY_OUT, early.outcome());
    assertTrue(fixture.manager.pollDueTickets(fixture.provider, now.plusSeconds(1)).isEmpty());
  }

  /** 离计划发车超过最早提前量：不出票，告诉最早什么时候可以提前出。 */
  @Test
  void anEarlySpawnRefusesBeforeTheLeadWindow() {
    Fixture fixture = fixture();
    Instant now = DAY.plusSeconds(7 * 3600 + 30 * 60);
    fixture.manager.pollDueTickets(fixture.provider, now);
    List<EarlySpawnPlan> asked = new ArrayList<>();

    TimetableSpawnManager.EarlySpawn early =
        fixture.manager.issueEarly(
            CREATE_ROUTE,
            "OP:D:DEP:1",
            now,
            Duration.ofMinutes(60),
            MAX_LEAD,
            plan -> {
              asked.add(plan);
              return EarlySpawnYard.Decision.use(plan.requestedNode());
            });

    assertEquals(TimetableSpawnManager.EarlySpawnOutcome.TOO_EARLY, early.outcome());
    assertEquals("R1-001", early.tripCode());
    assertEquals(Optional.of(CREATE_DEPARTURE), early.plannedDeparture());
    assertTrue(asked.isEmpty(), "还太早时不去挑股道");
    assertTrue(fixture.manager.pollDueTickets(fixture.provider, now.plusSeconds(1)).isEmpty());
  }

  /** 选不出股道就不出票：原因原样交回；之后照常可以再提前（这一班没有被占住）。 */
  @Test
  void aBlockedEarlySpawnIssuesNothing() {
    Fixture fixture = fixture();
    Instant now = DAY.plusSeconds(7 * 3600 + 50 * 60);
    fixture.manager.pollDueTickets(fixture.provider, now);
    EarlySpawnYard.Blocker blocker =
        new EarlySpawnYard.Blocker(
            EarlySpawnYard.Reason.TRACK_OCCUPIED, "OP:D:DEP:1", Optional.empty());

    TimetableSpawnManager.EarlySpawn early =
        fixture.manager.issueEarly(
            CREATE_ROUTE,
            "OP:D:DEP:1",
            now,
            Duration.ofMinutes(60),
            MAX_LEAD,
            plan -> EarlySpawnYard.Decision.blocked(blocker));

    assertEquals(TimetableSpawnManager.EarlySpawnOutcome.BLOCKED, early.outcome());
    assertEquals(Optional.of(blocker), early.blocker());
    assertEquals(Optional.of(CREATE_DEPARTURE), early.plannedDeparture());
    assertTrue(fixture.manager.pollDueTickets(fixture.provider, now.plusSeconds(1)).isEmpty());
    assertEquals(
        TimetableSpawnManager.EarlySpawnOutcome.ISSUED,
        fixture
            .manager
            .issueEarly(
                CREATE_ROUTE, "OP:D:DEP:1", now, Duration.ofMinutes(60), MAX_LEAD, REQUESTED_TRACK)
            .outcome());
  }

  /** 挑股道拿到的是还没定出库点的票（出库点规范是交路的 CRET 写法）与本车自己之外的计划使用；出库点按挑出的股道写进票。 */
  @Test
  void theTrackChooserSeesAnUnpinnedTicketAndPinsItsChoice() {
    Fixture fixture = fixture();
    Instant now = DAY.plusSeconds(7 * 3600 + 50 * 60);
    fixture.manager.pollDueTickets(fixture.provider, now);
    List<EarlySpawnPlan> asked = new ArrayList<>();

    TimetableSpawnManager.EarlySpawn early =
        fixture.manager.issueEarly(
            CREATE_ROUTE,
            "OP:D:DEP:1",
            now,
            Duration.ofMinutes(60),
            MAX_LEAD,
            plan -> {
              asked.add(plan);
              return EarlySpawnYard.Decision.use("OP:D:DEP:3");
            });

    assertEquals(1, asked.size());
    EarlySpawnPlan plan = asked.get(0);
    assertEquals("OP:D:DEP:1", plan.requestedNode());
    assertEquals(CREATE_DEPARTURE, plan.plannedDeparture());
    assertEquals("R1-001", plan.tripCode());
    assertEquals(Optional.empty(), plan.ticket().selectedDepotNodeId(), "出库点还没定");
    assertEquals("OP:D:DEP:1", plan.ticket().service().depotNodeId());
    assertTrue(
        plan.departures().stream().noneMatch(t -> CREATE_ROUTE.equals(t.service().routeId())),
        () -> "不把自己算成别的车：" + plan.departures());
    assertTrue(plan.arrivals().isEmpty(), "自己的交路回库不算");
    assertEquals(Optional.of("OP:D:DEP:3"), early.depotNode());
    SpawnTicket ticket =
        fixture.manager.pollDueTickets(fixture.provider, now.plusSeconds(1)).get(0);
    assertEquals(Optional.of("OP:D:DEP:3"), ticket.selectedDepotNodeId());
    assertEquals("OP:D:DEP:3", ticket.service().depotNodeId());
  }

  /** 别的车库、不归时刻表发车的线路都不出票：前者说没有车次，后者交回原来的手动出车。 */
  @Test
  void anEarlySpawnOnlyTakesThisDepotsTimetabledDepartures() {
    Fixture fixture = fixture();
    Instant now = DAY.plusSeconds(7 * 3600 + 50 * 60);

    assertEquals(
        TimetableSpawnManager.EarlySpawnOutcome.NONE_UPCOMING,
        fixture
            .manager
            .issueEarly(
                CREATE_ROUTE,
                "OP:D:OTHER:1",
                now,
                Duration.ofMinutes(60),
                MAX_LEAD,
                REQUESTED_TRACK)
            .outcome());
    assertEquals(
        TimetableSpawnManager.EarlySpawnOutcome.NONE_UPCOMING,
        fixture
            .manager
            .issueEarly(
                CREATE_ROUTE,
                "OP:D:DEP:1",
                DAY.plusSeconds(7 * 3600 + 30 * 60),
                Duration.ofMinutes(10),
                MAX_LEAD,
                REQUESTED_TRACK)
            .outcome(),
        "07:57 的出库走行不在 10 分钟内");
    assertEquals(
        TimetableSpawnManager.EarlySpawnOutcome.NOT_TIMETABLED,
        fixture
            .manager
            .issueEarly(
                UUID.randomUUID(),
                "OP:D:DEP:1",
                now,
                Duration.ofMinutes(60),
                MAX_LEAD,
                REQUESTED_TRACK)
            .outcome());

    TimetableSpawnManager.EarlySpawn byPassengerRoute =
        fixture.manager.issueEarly(
            ROUTE, "OP:D:DEP:1", now, Duration.ofMinutes(60), MAX_LEAD, REQUESTED_TRACK);
    assertEquals(
        TimetableSpawnManager.EarlySpawnOutcome.ISSUED,
        byPassengerRoute.outcome(),
        "写首班的载客线路也认成它的出库走行");
    assertEquals(Optional.of(CREATE_DEPARTURE), byPassengerRoute.plannedDeparture());
    assertEquals(
        CREATE_ROUTE,
        fixture
            .manager
            .pollDueTickets(fixture.provider, now.plusSeconds(1))
            .get(0)
            .service()
            .routeId());
  }

  /** 任务板只读计划，反复刷新不会把下一班提前出票。 */
  @Test
  void inspectorForecastDoesNotIssueTickets() {
    Fixture fixture = fixture();
    Instant now = DAY.plusSeconds(7 * 3600 + 50 * 60);
    var forecast = fixture.manager.depotForecast(now);
    assertEquals(CREATE_DEPARTURE, forecast.get("OP:D:DEP:1").next());
    assertEquals(forecast, fixture.manager.depotForecast(now));
    assertEquals(
        TimetableSpawnManager.EarlySpawnOutcome.ISSUED,
        fixture
            .manager
            .issueEarlyFromTracks(
                "OP:D:DEP:1"::equalsIgnoreCase,
                now,
                Duration.ofMinutes(60),
                MAX_LEAD,
                REQUESTED_TRACK)
            .outcome());
  }

  /** 表定出库与未托管的间隔班次共用预测，重复看同一窗口不会占用车次、消耗序号或挤掉真实车票。 */
  @Test
  void plannedDeparturesCombineOnlyUnmanagedHeadwaysWithScheduledStarts() {
    Fixture fixture = fixture();
    Instant now = CREATE_DEPARTURE.minusSeconds(10);
    StorageSpawnManager delegate = mock(StorageSpawnManager.class);
    when(delegate.snapshotPlan()).thenReturn(plan());
    var interval = service(UUID.randomUUID(), "WS", "OP:D:LWN:2");
    var headways =
        List.of(interval, plan().services().getFirst()).stream()
            .map(
                s ->
                    new SpawnTicket(
                        UUID.randomUUID(),
                        s,
                        CREATE_DEPARTURE,
                        CREATE_DEPARTURE,
                        0,
                        0L,
                        Optional.empty(),
                        Optional.empty()))
            .toList();
    when(delegate.snapshotForecast(any(), any(), org.mockito.ArgumentMatchers.anyInt()))
        .thenReturn(headways);
    var manager = new TimetableSpawnManager(delegate, fixture.service, fixture.logs::add);
    manager.pollDueTickets(fixture.provider, now);
    for (int i = 0; i < 2; i++) {
      var forecast = manager.plannedDepartures(now, CREATE_DEPARTURE, Optional.empty());
      assertEquals(
          List.of(CREATE_ROUTE, interval.routeId()),
          forecast.stream().map(t -> t.service().routeId()).toList());
      assertTrue(manager.snapshotQueue().isEmpty());
    }
    var due = manager.pollDueTickets(fixture.provider, CREATE_DEPARTURE);
    assertEquals(1, due.size());
    assertEquals(CREATE_ROUTE, due.getFirst().service().routeId());
    assertEquals(1, due.getFirst().sequenceNumber());
    assertEquals(
        List.of(interval.routeId()),
        manager.plannedDepartures(now, CREATE_DEPARTURE, Optional.empty()).stream()
            .map(t -> t.service().routeId())
            .toList());
  }

  /** 列检值守：不分线路，只认所辖股道；出库点用计划的股道，带回票号。 */
  @Test
  void anEarlySpawnFromTracksTakesTheNextDepartureOfThoseTracks() {
    Fixture fixture = fixture();
    Instant now = DAY.plusSeconds(7 * 3600 + 50 * 60);

    assertEquals(
        TimetableSpawnManager.EarlySpawnOutcome.NONE_UPCOMING,
        fixture
            .manager
            .issueEarlyFromTracks(
                "OP:D:OTHER:1"::equalsIgnoreCase,
                now,
                Duration.ofMinutes(60),
                MAX_LEAD,
                REQUESTED_TRACK)
            .outcome());
    assertEquals(
        TimetableSpawnManager.EarlySpawnOutcome.TOO_EARLY,
        fixture
            .manager
            .issueEarlyFromTracks(
                "OP:D:DEP:1"::equalsIgnoreCase,
                now,
                Duration.ofMinutes(60),
                Duration.ofSeconds(60),
                REQUESTED_TRACK)
            .outcome());

    TimetableSpawnManager.EarlySpawn early =
        fixture.manager.issueEarlyFromTracks(
            "OP:D:DEP:1"::equalsIgnoreCase, now, Duration.ofMinutes(60), MAX_LEAD, REQUESTED_TRACK);

    assertEquals(TimetableSpawnManager.EarlySpawnOutcome.ISSUED, early.outcome());
    assertEquals(Optional.of(CREATE_DEPARTURE), early.plannedDeparture());
    assertEquals(Optional.of("OP:D:DEP:1"), early.depotNode());
    SpawnTicket ticket =
        fixture.manager.pollDueTickets(fixture.provider, now.plusSeconds(1)).get(0);
    assertEquals(Optional.of(ticket.id()), early.ticket());
    assertEquals(
        TimetableSpawnManager.EarlySpawnOutcome.ALREADY_OUT,
        fixture
            .manager
            .issueEarlyFromTracks(
                "OP:D:DEP:1"::equalsIgnoreCase,
                now,
                Duration.ofMinutes(60),
                MAX_LEAD,
                REQUESTED_TRACK)
            .outcome());
  }

  /** 首班线路本身从车库始发（首站 CRET；已发布档案不记出库点，按交路首站认）：提前出这一班；同一车库换条股道也认，出库点按指定的股道。 */
  @Test
  void anEarlySpawnTakesADepotStartTripOnAnyTrackOfThatDepot() {
    Timetable base = depotStartTimetable();
    List<TimetableRoutePlan> plans = new ArrayList<>();
    for (TimetableRoutePlan plan : base.routePlans()) {
      plans.add(
          plan.routeId().equals(ROUTE)
              ? new TimetableRoutePlan(
                  ROUTE,
                  "R1",
                  1,
                  plan.stops(),
                  "OP:D:DEP:1",
                  "OP:S:CCC:1",
                  Optional.empty(),
                  Optional.empty())
              : plan);
    }
    Fixture fixture = fixture(base.withPlansTripsAndDuties(plans, base.trips(), base.duties()));
    fixture.service.setRouteStartsWithCret(ROUTE::equals);
    Instant now = DAY.plusSeconds(7 * 3600 + 50 * 60);

    TimetableSpawnManager.EarlySpawn early =
        fixture.manager.issueEarly(
            ROUTE, "OP:D:DEP:2", now, Duration.ofMinutes(60), MAX_LEAD, REQUESTED_TRACK);

    assertEquals(TimetableSpawnManager.EarlySpawnOutcome.ISSUED, early.outcome());
    assertEquals("R1-001", early.tripCode());
    assertEquals(Optional.of(DAY.plusSeconds(8 * 3600)), early.plannedDeparture());
    SpawnTicket ticket =
        fixture.manager.pollDueTickets(fixture.provider, now.plusSeconds(1)).get(0);
    assertEquals(Optional.of("OP:D:DEP:2"), ticket.selectedDepotNodeId());
    assertEquals("OP:D:DEP:2", ticket.service().depotNodeId());
  }

  /** 同一份档案、首站不是 CRET：起点只是车库股道上的折返点，这一班要前一班的车来接，不当成车库始发提前出。 */
  @Test
  void aTurnbackOnADepotTrackIsNotAnEarlyDepotStart() {
    Timetable base = depotStartTimetable();
    List<TimetableRoutePlan> plans = new ArrayList<>();
    for (TimetableRoutePlan plan : base.routePlans()) {
      plans.add(
          plan.routeId().equals(ROUTE)
              ? new TimetableRoutePlan(
                  ROUTE,
                  "R1",
                  1,
                  plan.stops(),
                  "OP:D:DEP:1",
                  "OP:S:CCC:1",
                  Optional.empty(),
                  Optional.empty())
              : plan);
    }
    Fixture fixture = fixture(base.withPlansTripsAndDuties(plans, base.trips(), base.duties()));

    TimetableSpawnManager.EarlySpawn early =
        fixture.manager.issueEarly(
            ROUTE,
            "OP:D:DEP:2",
            DAY.plusSeconds(7 * 3600 + 50 * 60),
            Duration.ofMinutes(60),
            MAX_LEAD,
            REQUESTED_TRACK);

    assertNotEquals(TimetableSpawnManager.EarlySpawnOutcome.ISSUED, early.outcome());
  }

  /** 计划时刻已过、票还在车库等出库的那一班仍是下一班：不往后提前出下下班。 */
  @Test
  void aDueDepartureStillWaitingAtTheDepotIsTheNextOne() {
    Fixture fixture = fixture();
    fixture.manager.pollDueTickets(fixture.provider, DAY.plusSeconds(7 * 3600 + 50 * 60));
    List<SpawnTicket> due =
        fixture.manager.pollDueTickets(fixture.provider, CREATE_DEPARTURE.plusSeconds(10));
    assertTrue(
        due.stream().anyMatch(t -> CREATE_ROUTE.equals(t.service().routeId())), due::toString);

    TimetableSpawnManager.EarlySpawn early =
        fixture.manager.issueEarly(
            CREATE_ROUTE,
            "OP:D:DEP:1",
            CREATE_DEPARTURE.plusSeconds(60),
            Duration.ofMinutes(60),
            MAX_LEAD,
            REQUESTED_TRACK);

    assertEquals(TimetableSpawnManager.EarlySpawnOutcome.ALREADY_OUT, early.outcome());
    assertEquals("R1-001", early.tripCode());
    assertEquals(Optional.of(CREATE_DEPARTURE), early.plannedDeparture());
  }

  /** 找回：交路已不在现行时刻表里（重新发布过）不绑；已经绑在这个交路上算找回成功。 */
  @Test
  void anEarlyHoldIsNotRestoredOntoAGoneDuty() {
    Fixture fixture = fixture();
    java.time.LocalDate date = java.time.LocalDate.of(2026, 3, 2);
    String gone =
        TimetableSpawnManager.formatIntent(
            new TimetableService.TicketIntent(
                UUID.randomUUID(), UUID.randomUUID(), date, RouteOperationType.CREATE, 0));

    assertFalse(fixture.manager.restoreEarlyHold("train-A", gone));
    assertTrue(fixture.service.dutyBindingOf("train-A").isEmpty());

    String token =
        TimetableSpawnManager.formatIntent(
            new TimetableService.TicketIntent(TIMETABLE, DUTY, date, RouteOperationType.CREATE, 0));
    assertTrue(fixture.manager.restoreEarlyHold("train-B", token));
    assertTrue(fixture.manager.restoreEarlyHold("train-B", token), "已经绑在这个交路上");
  }

  /** DYNAMIC 出库点：票上保留写法、股道只钉在 selectedDepot 上；重试丢掉股道后发车侧拿复查计划重新挑。 */
  @Test
  void aDynamicDepotKeepsItsSpecForTheRecheck() {
    Fixture fixture = fixture(timetable(), dynamicPlan());
    Instant now = DAY.plusSeconds(7 * 3600 + 50 * 60);
    fixture.manager.pollDueTickets(fixture.provider, now);

    TimetableSpawnManager.EarlySpawn early =
        fixture.manager.issueEarly(
            CREATE_ROUTE,
            "OP:D:DEP:1",
            now,
            Duration.ofMinutes(60),
            MAX_LEAD,
            plan -> EarlySpawnYard.Decision.use("OP:D:DEP:2"));

    assertEquals(Optional.of("OP:D:DEP:2"), early.depotNode());
    SpawnTicket ticket =
        fixture.manager.pollDueTickets(fixture.provider, now.plusSeconds(1)).get(0);
    assertEquals(Optional.of("OP:D:DEP:2"), ticket.selectedDepotNodeId());
    assertEquals(DYNAMIC_DEPOT, ticket.service().depotNodeId(), "保留 DYNAMIC 写法");

    SpawnTicket retried = ticket.blockedUntil(now.plusSeconds(5), "blocked");
    EarlySpawnPlan recheck =
        fixture.manager.earlyRecheckPlan(retried, now.plusSeconds(5)).orElseThrow();
    assertEquals(CREATE_DEPARTURE, recheck.plannedDeparture());
    assertEquals(DYNAMIC_DEPOT, recheck.ticket().service().depotNodeId());
    assertTrue(
        fixture
            .manager
            .earlyRecheckPlan(
                new SpawnTicket(
                    UUID.randomUUID(),
                    ticket.service(),
                    ticket.dueAt(),
                    now,
                    0,
                    0L,
                    Optional.empty(),
                    Optional.empty()),
                now)
            .isEmpty(),
        "不是本层的提前出车票，不复查");
  }

  /** 按表回库：交路的计划到达车库时刻落在窗口里才算，回库线路取回库走行。 */
  @Test
  void depotArrivalsComeFromTheDutyEnd() {
    Fixture fixture = fixture();
    Instant end = DAY.plusSeconds(8 * 3600 + 600 + 230 + 120 + 90);

    List<TimetableService.DueArrival> arrivals =
        fixture.service.depotArrivalsBetween(DAY.plusSeconds(8 * 3600), end);

    assertEquals(1, arrivals.size(), arrivals::toString);
    assertEquals("D001", arrivals.get(0).duty().dutyCode());
    assertEquals(end, arrivals.get(0).at());
    assertEquals(Optional.of(RETURN_ROUTE), arrivals.get(0).routeId());
    assertTrue(fixture.service.depotArrivalsBetween(end, end.plusSeconds(600)).isEmpty(), "窗口起点不含");
  }

  /** 重启找回：提前出车的票带着交路意图，写法读回来相同；按它绑回交路后，这一班到点不再出车。 */
  @Test
  void anEarlyHoldRebindsItsDutyAfterARestart() {
    Fixture fixture = fixture();
    Instant now = DAY.plusSeconds(7 * 3600 + 50 * 60);
    fixture.manager.pollDueTickets(fixture.provider, now);
    fixture.manager.issueEarly(
        CREATE_ROUTE, "OP:D:DEP:1", now, Duration.ofMinutes(60), MAX_LEAD, REQUESTED_TRACK);
    SpawnTicket ticket =
        fixture.manager.pollDueTickets(fixture.provider, now.plusSeconds(1)).get(0);
    String token = fixture.manager.earlyHoldToken(ticket).orElseThrow();
    assertEquals(
        Optional.of(token),
        TimetableSpawnManager.parseIntent(token).map(TimetableSpawnManager::formatIntent));

    Fixture restarted = fixture();
    restarted.manager.pollDueTickets(restarted.provider, now.plusSeconds(30));
    assertTrue(restarted.manager.restoreEarlyHold("train-A", token));
    assertEquals(
        Optional.of(
            new TimetableService.DutyKey(TIMETABLE, DUTY, java.time.LocalDate.of(2026, 3, 2))),
        restarted.service.dutyBindingOf("train-A"));
    List<SpawnTicket> atPlanned =
        restarted.manager.pollDueTickets(restarted.provider, CREATE_DEPARTURE.plusSeconds(10));
    assertTrue(
        atPlanned.stream().noneMatch(t -> CREATE_ROUTE.equals(t.service().routeId())),
        () -> "绑回交路后不再出第二辆：" + atPlanned);
    assertFalse(restarted.manager.restoreEarlyHold("train-B", token), "交路已有车时不绑");
    assertFalse(restarted.manager.restoreEarlyHold("train-C", "bad"), "写法不对时不绑");
  }

  // ------------------------------------------------------------------ 夹具

  /** 同一份表，但交路没有出库走行：首班 route 本身从车库始发，首班票就是出库票。 */
  private static Timetable depotStartTimetable() {
    Timetable base = timetable();
    VehicleDuty duty = base.duties().get(0);
    return base.withTripsAndDuties(
        base.trips(),
        List.of(
            new VehicleDuty(
                duty.id(),
                duty.timetableId(),
                duty.sequence(),
                duty.dutyCode(),
                duty.startDepotNodeId(),
                duty.endDepotNodeId(),
                Optional.empty(),
                duty.returnRouteId(),
                duty.tripIds(),
                8 * 3600,
                duty.returnSecondOfDay(),
                duty.plannedEndSecondOfDay(),
                duty.closeReason())));
  }

  /**
   * 交路换车：车在 08:05 被清掉，交路空出来；替补车按第二班（08:10 发）的计划出库时刻 08:07 发出替补出库票，派发时新车绑上交路。 替补票作废时还来得及准点，下一轮再发。
   */
  @Test
  void aVacantDutyGetsAReplacementCreateTicket() {
    assertReplacementCreateTicket(false);
  }

  /** 漏掉移除事件也只派一张出库票，弃票允许重试，实体化成功后不再补车。 */
  @Test
  void aMissingDutyOwnerGetsAReplacementCreateTicket() {
    assertReplacementCreateTicket(true);
  }

  private void assertReplacementCreateTicket(boolean missedRemoval) {
    Timetable table = passengerCreateTimetable();
    java.util.concurrent.atomic.AtomicReference<Instant> clock =
        new java.util.concurrent.atomic.AtomicReference<>(DAY.plusSeconds(8 * 3600 + 5));
    List<String> logs = new ArrayList<>();
    TimetableService service = new TimetableService(clock::get, logs::add);
    service.applySettings(
        new TimetableService.Settings(
            true, true, Duration.ofSeconds(120), Duration.ofSeconds(300), Duration.ofHours(24)));
    StorageProvider provider = mock(StorageProvider.class);
    TimetableRepository repository = mock(TimetableRepository.class);
    when(provider.timetables()).thenReturn(repository);
    when(repository.listPublished()).thenReturn(List.of(table));
    service.reload(provider);
    SpawnManager delegate = mock(SpawnManager.class);
    when(delegate.pollDueTickets(any(), any())).thenReturn(List.of());
    when(delegate.snapshotPlan()).thenReturn(plan());
    TimetableSpawnManager manager = new TimetableSpawnManager(delegate, service, logs::add);

    service.scheduledDepartureAt(stop("train-A", 0, clock.get()));
    clock.set(DAY.plusSeconds(8 * 3600 + 5 * 60));
    if (missedRemoval) {
      service.retain(List.of());
    } else {
      service.release("train-A", "train-removed");
    }
    assertEquals(1, service.vacantDutyCount(), "车被清掉，交路空缺");
    assertTrue(manager.pollDueTickets(provider, clock.get()).isEmpty(), "替补按计划 08:07 出库");

    clock.set(DAY.plusSeconds(8 * 3600 + 7 * 60));
    List<SpawnTicket> first = manager.pollDueTickets(provider, clock.get());
    assertEquals(1, first.size(), first::toString);
    SpawnTicket replacement = first.get(0);
    assertEquals(CREATE_ROUTE, replacement.service().routeId());
    assertTrue(
        logs.stream()
            .anyMatch(line -> line.contains("TIMETABLE_SPAWN_TICKET kind=CREATE replacement=true")),
        logs::toString);

    manager.complete(replacement);
    UUID createTrip =
        table.legTrip(table.duties().get(0), RouteOperationType.CREATE).orElseThrow().id();
    assertTrue(
        service.cancellationOf(TIMETABLE, createTrip, java.time.LocalDate.of(2026, 3, 2)).isEmpty(),
        "中途替补弃票不能取消原始出库展示行");
    List<SpawnTicket> retried = manager.pollDueTickets(provider, clock.get().plusSeconds(5));
    assertEquals(1, retried.size(), "作废之后还赶得上，再发一张");

    manager.onDispatched(retried.get(0), "train-B");
    assertEquals(
        Optional.of(
            new TimetableService.DutyKey(TIMETABLE, DUTY, java.time.LocalDate.of(2026, 3, 2))),
        service.dutyBindingOf("train-B"));
    assertEquals(0, service.vacantDutyCount());
    assertTrue(manager.pollDueTickets(provider, clock.get().plusSeconds(10)).isEmpty(), "空缺已填上");
  }

  /**
   * 中途顶班的车也跑带客出库线路，到站时不能按交路就近配上本交路早上那一班出库展示车次：那一班早过了，晚点算出来几十分钟， 当场按晚点上限换下、再派一辆，OFL
   * 一段一下子多出好几辆车。出库展示车次只由开班出库票按意图精确绑定。
   */
  @Test
  void aMidDutyReplacementIsNotMatchedToTheOpeningDisplayTrip() {
    Timetable table = passengerCreateTimetable();
    java.util.concurrent.atomic.AtomicReference<Instant> clock =
        new java.util.concurrent.atomic.AtomicReference<>(DAY.plusSeconds(8 * 3600 + 5));
    List<String> logs = new ArrayList<>();
    TimetableService service = new TimetableService(clock::get, logs::add);
    service.applySettings(
        new TimetableService.Settings(
            true, true, Duration.ofSeconds(120), Duration.ofSeconds(300), Duration.ofHours(24)));
    StorageProvider provider = mock(StorageProvider.class);
    TimetableRepository repository = mock(TimetableRepository.class);
    when(provider.timetables()).thenReturn(repository);
    when(repository.listPublished()).thenReturn(List.of(table));
    service.reload(provider);
    SpawnManager delegate = mock(SpawnManager.class);
    when(delegate.pollDueTickets(any(), any())).thenReturn(List.of());
    when(delegate.snapshotPlan()).thenReturn(plan());
    TimetableSpawnManager manager = new TimetableSpawnManager(delegate, service, logs::add);
    service.scheduledDepartureAt(stop("train-A", 0, clock.get()));
    clock.set(DAY.plusSeconds(8 * 3600 + 5 * 60));
    service.release("train-A", "train-removed");
    clock.set(DAY.plusSeconds(8 * 3600 + 7 * 60));
    SpawnTicket replacement = manager.pollDueTickets(provider, clock.get()).get(0);
    String openingId =
        manager.snapshotForecast(DAY.plusSeconds(7 * 3600), Duration.ofHours(2), 5).stream()
            .filter(ticket -> ticket.service().routeId().equals(CREATE_ROUTE))
            .findFirst()
            .orElseThrow()
            .serviceTripId()
            .orElseThrow();
    assertEquals(0, manager.intentOfServiceTrip(openingId).orElseThrow().tripIndex());
    String reliefId = replacement.serviceTripId().orElseThrow();
    assertFalse(openingId.equals(reliefId), "排队中的替补和原带客出库不能共用站牌标识");
    assertTrue(manager.intentOfServiceTrip(reliefId).isEmpty(), "走行票没有原班表定时刻");
    assertTrue(replacement.timetableDriven());
    assertEquals(
        reliefId,
        replacement.delayedUntil(clock.get().plusSeconds(1), "busy").serviceTripId().orElseThrow());
    manager.onDispatched(replacement, "train-B");

    clock.set(DAY.plusSeconds(8 * 3600 + 8 * 60));
    service.scheduledDepartureAt(
        new org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationStopEvent(
            "train-B", Optional.of(CREATE_ROUTE), "CRT", 1, 2, "OP:S:AAA:1", clock.get()));

    assertTrue(
        service.assignments().stream().noneMatch(a -> a.tripCode().equals("CRT-001")),
        "顶班车不绑早上的出库展示车次: " + service.assignments());
    assertEquals(
        Optional.of(
            new TimetableService.DutyKey(TIMETABLE, DUTY, java.time.LocalDate.of(2026, 3, 2))),
        service.dutyBindingOf("train-B"),
        "交路仍归顶班车");
    assertEquals(0, service.vacantDutyCount(), "不因假晚点换下再派一辆");
  }

  /** 叫车的按需票在按表运行的交路上照常放出（headway 票照旧拦下），也不向 delegate 报完成。 */
  @Test
  void onDemandTicketsPassThroughManagedRoutes() {
    Fixture fixture = fixture();
    SpawnManager delegate = mock(SpawnManager.class);
    when(delegate.snapshotPlan()).thenReturn(plan());
    TimetableSpawnManager manager = new TimetableSpawnManager(delegate, fixture.service, s -> {});
    Instant now = DAY.plusSeconds(7 * 3600);
    SpawnTicket call =
        new SpawnTicket(
            UUID.randomUUID(),
            service(ROUTE, "R1", "OP:D:DEP:1"),
            now,
            now,
            now,
            0,
            0L,
            Optional.empty(),
            Optional.empty(),
            Optional.of("CALL-test"),
            TripSource.ON_DEMAND,
            0,
            Optional.empty());
    SpawnTicket headway =
        new SpawnTicket(
            UUID.randomUUID(),
            service(ROUTE, "R1", "OP:D:DEP:1"),
            now,
            now,
            0,
            1L,
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            TripSource.SCHEDULED,
            0);
    when(delegate.pollDueTickets(any(), any())).thenReturn(List.of(call, headway));
    when(delegate.snapshotQueue()).thenReturn(List.of(call, headway));
    assertTrue(manager.supersededForBoard(headway), "底层间隔票在等待出队时也不应上屏");
    assertFalse(manager.supersededForBoard(call), "人工叫车仍然上屏");
    assertEquals(List.of(call, headway), manager.snapshotQueue(), "预测不能改写调度队列");
    verify(delegate, never()).complete(headway);

    List<SpawnTicket> released = manager.pollDueTickets(fixture.provider, now);

    assertTrue(released.contains(call), "叫车票照常放出");
    assertFalse(released.contains(headway), "按表运行的交路仍拦下 headway 票");
    verify(delegate, never()).complete(call);
    verify(delegate).complete(headway);
  }

  /** 叫来的车不进时刻表：在车站不匹配车次、不绑交路、不按表扣车。 */
  @Test
  void unscheduledTrainsAreNeverBoundToTrips() {
    Fixture fixture = fixture();
    fixture.service.setUnscheduledTrain(name -> name.startsWith("called"));
    Instant departure = DAY.plusSeconds(8 * 3600 - 30);

    Optional<Instant> called = fixture.service.scheduledDepartureAt(stop("called-1", 0, departure));
    Optional<Instant> regular = fixture.service.scheduledDepartureAt(stop("train-1", 0, departure));

    assertTrue(called.isEmpty(), "叫来的车不按表扣车");
    assertTrue(fixture.service.dutyBindingOf("called-1").isEmpty(), "叫来的车不绑交路");
    assertTrue(regular.isPresent(), "普通车照常按表");
  }

  private static org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationStopEvent stop(
      String train, int index, Instant at) {
    return new org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationStopEvent(
        train, Optional.of(ROUTE), "R1", index, 2, index == 0 ? "OP:S:AAA:1" : "OP:S:CCC:1", at);
  }

  /** 区分车型的表：出库票与运营票带交路的车型，回库票不出车、不带；没绑交路的车接首班要车型相同。 */
  @Test
  void ticketsCarryTheDutyConsist() {
    Fixture fixture = fixture(withDutyConsist(timetable(), "m8"));
    fixture
        .service()
        .setConsistOfTrain(name -> Optional.of(name.startsWith("eight") ? "m8" : "m6"));

    List<SpawnTicket> tickets = fixture.pollAll();

    assertEquals(Optional.of("m8"), tickets.get(0).consist(), "出库票出交路的车型");
    assertEquals(Optional.of("m8"), tickets.get(1).consist());
    assertEquals(Optional.of("m8"), tickets.get(2).consist());
    assertEquals(Optional.empty(), tickets.get(3).consist(), "回库票不出车");
    assertTrue(fixture.manager.acceptsCandidate(tickets.get(1), "eight-1"));
    assertFalse(fixture.manager.acceptsCandidate(tickets.get(1), "six-1"), "别的车型接不了首班");
    assertEquals(Optional.of("m8"), tickets.get(0).withRetry(DAY, "retry").consist(), "重试票保留车型");
  }

  /** 拆挂链断了也能自己接上：主干交路首班要挂上的回程支线交路没有车时，出库票与首班票出联挂之后的整列；回程支线有车时照常出联挂之前的那一段。续班票不受影响。 */
  @Test
  void aTrunkWhoseFeederHasNoCarSpawnsTheWholeConsist() {
    Timetable base = withDutyConsist(timetable(), "kiha");
    VehicleDuty trunk = base.duties().get(0);
    UUID feederId =
        UUID.nameUUIDFromBytes("feeder".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    // 回程支线那一班排在主干之后，不挤占前面几张票的次序
    TimetableTrip feederTrip =
        new TimetableTrip(
            UUID.nameUUIDFromBytes("feeder-trip".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
            base.id(),
            ROUTE,
            99,
            "R1-099",
            9 * 3600 + 1800,
            Optional.of(feederId));
    VehicleDuty feeder =
        new VehicleDuty(
            feederId,
            trunk.timetableId(),
            trunk.sequence() + 1,
            "F001",
            trunk.startDepotNodeId(),
            trunk.endDepotNodeId(),
            Optional.empty(),
            Optional.empty(),
            List.of(feederTrip.id()),
            feederTrip.departureSecondOfDay(),
            feederTrip.departureSecondOfDay() + 230,
            feederTrip.departureSecondOfDay() + 230,
            VehicleDuty.CloseReason.IDLE_LIMIT,
            Optional.of("kiha"),
            new org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.DutyCoupling(
                Optional.empty(), Optional.of(trunk.tripIds().get(0))));
    List<TimetableTrip> trips = new ArrayList<>(base.trips());
    trips.add(feederTrip);
    Timetable published = base.withTripsAndDuties(trips, List.of(trunk, feeder));
    Fixture fixture = fixture(published);
    fixture.manager.setFullConsists(
        route -> ROUTE.equals(route) ? Optional.of("kiha+kiha") : Optional.empty());

    List<SpawnTicket> tickets = fixture.pollAll();
    assertEquals(Optional.of("kiha+kiha"), tickets.get(0).consist(), "回程支线没车：出库票出整列");
    assertEquals(Optional.of("kiha+kiha"), tickets.get(1).consist(), "首班票同样");
    assertEquals(Optional.of("kiha"), tickets.get(2).consist(), "续班票照交路车型");

    Fixture coming = fixture(published);
    coming.manager.setFullConsists(
        route -> ROUTE.equals(route) ? Optional.of("kiha+kiha") : Optional.empty());
    coming
        .service()
        .bindDuty(
            "feeder-train",
            new TimetableService.DutyKey(
                published.id(), feederId, java.time.LocalDate.of(2026, 3, 2)),
            "test");
    assertEquals(Optional.of("kiha"), coming.pollAll().get(0).consist(), "回程支线有车：出联挂之前的那一段");
  }

  private static Timetable withDutyConsist(Timetable source, String consist) {
    List<VehicleDuty> duties = new ArrayList<>();
    for (VehicleDuty duty : source.duties()) {
      duties.add(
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
              duty.plannedStartSecondOfDay(),
              duty.returnSecondOfDay(),
              duty.plannedEndSecondOfDay(),
              duty.closeReason(),
              Optional.of(consist)));
    }
    return source.withTripsAndDuties(source.trips(), duties);
  }

  private static Timetable passengerCreateTimetable() {
    Timetable table = timetable();
    List<TimetableTrip> rows = new ArrayList<>(table.trips());
    rows.add(
        new TimetableTrip(
            UUID.randomUUID(),
            TIMETABLE,
            CREATE_ROUTE,
            2,
            "CRT-001",
            8 * 3600 - 180,
            Optional.of(DUTY)));
    return table.withTripsAndDuties(rows, table.duties());
  }

  private static Fixture fixture() {
    return fixture(timetable());
  }

  private static Fixture fixture(Timetable published) {
    return fixture(published, plan());
  }

  private static Fixture fixture(Timetable published, SpawnPlan spawnPlan) {
    List<String> logs = new ArrayList<>();
    TimetableService service = new TimetableService(() -> DAY.plusSeconds(8 * 3600), logs::add);
    service.applySettings(
        new TimetableService.Settings(
            true, true, Duration.ofSeconds(120), Duration.ofSeconds(300), Duration.ofHours(24)));
    StorageProvider provider = mock(StorageProvider.class);
    TimetableRepository repository = mock(TimetableRepository.class);
    when(provider.timetables()).thenReturn(repository);
    when(repository.listPublished()).thenReturn(List.of(published));
    service.reload(provider);

    SpawnManager delegate = mock(SpawnManager.class);
    when(delegate.pollDueTickets(any(), any())).thenReturn(List.of());
    when(delegate.snapshotPlan()).thenReturn(spawnPlan);
    TimetableSpawnManager manager = new TimetableSpawnManager(delegate, service, logs::add);
    return new Fixture(manager, service, provider, logs);
  }

  private record Fixture(
      TimetableSpawnManager manager,
      TimetableService service,
      StorageProvider provider,
      List<String> logs) {

    /** 先在服务日前一刻轮询建立窗口起点，再一次性取出当天全部票据，按计划时刻排序（分配器也是按时刻处理的）。 */
    List<SpawnTicket> pollAll() {
      manager.pollDueTickets(provider, DAY.plusSeconds(7 * 3600));
      List<SpawnTicket> tickets =
          new ArrayList<>(manager.pollDueTickets(provider, DAY.plusSeconds(10 * 3600)));
      tickets.sort(
          java.util.Comparator.comparing(SpawnTicket::dueAt)
              .thenComparingLong(SpawnTicket::sequenceNumber));
      return tickets;
    }
  }

  private static final String DYNAMIC_DEPOT = "DYNAMIC:OP:D:DEP:[1:3]";

  /** 出库走行线路的出库点写成 DYNAMIC。 */
  private static SpawnPlan dynamicPlan() {
    return new SpawnPlan(
        Instant.EPOCH,
        List.of(
            service(CREATE_ROUTE, "CRT", DYNAMIC_DEPOT),
            service(ROUTE, "R1", "OP:D:DEP:1"),
            service(RETURN_ROUTE, "RET", "OP:D:DEP:1")));
  }

  private static SpawnPlan plan() {
    return new SpawnPlan(
        Instant.EPOCH,
        List.of(
            service(CREATE_ROUTE, "CRT", "OP:D:DEP:1"),
            service(ROUTE, "R1", "OP:D:DEP:1"),
            service(RETURN_ROUTE, "RET", "OP:D:DEP:1")));
  }

  private static SpawnService service(UUID routeId, String code, String depot) {
    return new SpawnService(
        new SpawnServiceKey(routeId),
        COMPANY,
        "COMP",
        OPERATOR,
        "OP",
        LINE,
        "L1",
        routeId,
        code,
        Duration.ofSeconds(600),
        depot);
  }

  /** 跨零点：窗口 23:00→25:00，唯一一班 00:20 发（取模后 1200 秒），出库票 23:57，服务日是前一天。 */
  private static Timetable overnightTimetable() {
    UUID lateTrip = UUID.randomUUID();
    Timetable base = timetable();
    int departure = 24 * 3600 + 20 * 60;
    return new Timetable(
        TIMETABLE,
        COMPANY,
        OPERATOR,
        LINE,
        "NIGHT",
        "跨零点",
        TimetableStatus.PUBLISHED,
        ZONE,
        23 * 3600,
        25 * 3600,
        base.routePlans(),
        List.of(
            new TimetableTrip(lateTrip, TIMETABLE, ROUTE, 0, "R1-001", 20 * 60, Optional.of(DUTY))),
        List.of(
            new VehicleDuty(
                DUTY,
                TIMETABLE,
                0,
                "D001",
                "OP:D:DEP:1",
                "OP:D:DEP:1",
                Optional.of(CREATE_ROUTE),
                Optional.of(RETURN_ROUTE),
                List.of(lateTrip),
                departure - 180,
                departure + 230 + 120,
                departure + 230 + 120 + 90,
                VehicleDuty.CloseReason.HORIZON_END)),
        Optional.empty(),
        DAY,
        DAY);
  }

  /** 两班车、一个交路：出库 07:57，08:00 与 08:10 发，08:15:50 发回库票。 */
  private static Timetable timetable() {
    List<TimetableStop> stops =
        List.of(
            new TimetableStop(
                0, Optional.of("AAA"), Optional.of("OP:S:AAA:1"), 0, 0, RouteStopPassType.STOP),
            new TimetableStop(
                1,
                Optional.of("CCC"),
                Optional.of("OP:S:CCC:1"),
                230,
                230,
                RouteStopPassType.STOP));
    return new Timetable(
        TIMETABLE,
        COMPANY,
        OPERATOR,
        LINE,
        "TT1",
        "测试表",
        TimetableStatus.PUBLISHED,
        ZONE,
        8 * 3600,
        9 * 3600,
        List.of(
            new TimetableRoutePlan(
                ROUTE,
                "R1",
                1,
                stops,
                "OP:S:AAA:1",
                "OP:S:CCC:1",
                Optional.empty(),
                Optional.empty()),
            new TimetableRoutePlan(
                CREATE_ROUTE,
                "CRT",
                RouteOperationType.CREATE,
                0,
                List.of(
                    new TimetableStop(
                        0,
                        Optional.empty(),
                        Optional.of("OP:D:DEP:1"),
                        0,
                        0,
                        RouteStopPassType.STOP),
                    new TimetableStop(
                        1,
                        Optional.of("AAA"),
                        Optional.of("OP:S:AAA:1"),
                        60,
                        60,
                        RouteStopPassType.STOP)),
                "OP:D:DEP:1",
                "OP:S:AAA:1",
                Optional.empty(),
                Optional.empty()),
            new TimetableRoutePlan(
                RETURN_ROUTE,
                "RET",
                RouteOperationType.RETURN,
                0,
                List.of(
                    new TimetableStop(
                        0,
                        Optional.of("CCC"),
                        Optional.of("OP:S:CCC:1"),
                        0,
                        0,
                        RouteStopPassType.STOP),
                    new TimetableStop(
                        1,
                        Optional.empty(),
                        Optional.of("OP:D:DEP:1"),
                        90,
                        90,
                        RouteStopPassType.STOP)),
                "OP:S:CCC:1",
                "OP:D:DEP:1",
                Optional.empty(),
                Optional.empty())),
        List.of(
            new TimetableTrip(TRIP_ONE, TIMETABLE, ROUTE, 0, "R1-001", 8 * 3600, Optional.of(DUTY)),
            new TimetableTrip(
                TRIP_TWO, TIMETABLE, ROUTE, 1, "R1-002", 8 * 3600 + 600, Optional.of(DUTY))),
        List.of(
            new VehicleDuty(
                DUTY,
                TIMETABLE,
                0,
                "D001",
                "OP:D:DEP:1",
                "OP:D:DEP:1",
                Optional.of(CREATE_ROUTE),
                Optional.of(RETURN_ROUTE),
                List.of(TRIP_ONE, TRIP_TWO),
                8 * 3600 - 180,
                8 * 3600 + 600 + 230 + 120,
                8 * 3600 + 600 + 230 + 120 + 90,
                VehicleDuty.CloseReason.MAX_TRIPS)),
        Optional.empty(),
        DAY,
        DAY);
  }

  /** 复现实车同站两股道同时就绪：迟到的带客回库和正点快车共线，有条件才换序，原票与交路不变。 */
  @Test
  void readyRapidCanGoBeforeLatePassengerReturn() {
    var base = timetable();
    var slow = UUID.randomUUID();
    var inbound = UUID.randomUUID();
    int start = 8 * 3600;
    var duty =
        new VehicleDuty(
            slow,
            TIMETABLE,
            1,
            "D002",
            "OP:D:DEP:1",
            "OP:D:DEP:1",
            Optional.of(CREATE_ROUTE),
            Optional.of(RETURN_ROUTE),
            List.of(inbound),
            start - 150,
            start + 580,
            start + 740,
            VehicleDuty.CloseReason.MAX_TRIPS);
    var rows = new ArrayList<>(base.trips());
    rows.add(
        new TimetableTrip(inbound, TIMETABLE, ROUTE, 2, "R1-003", start + 30, Optional.of(slow)));
    rows.add(
        new TimetableTrip(
            UUID.randomUUID(),
            TIMETABLE,
            RETURN_ROUTE,
            3,
            "RET-002",
            start + 580,
            Optional.of(slow)));
    var plans =
        List.of(
            base.routePlan(CREATE_ROUTE).orElseThrow(),
            corridorPlan(ROUTE, RouteOperationType.OPERATION, 35),
            corridorPlan(RETURN_ROUTE, RouteOperationType.RETURN, 71));
    var fixture =
        fixture(base.withPlansTripsAndDuties(plans, rows, List.of(base.duties().getFirst(), duty)));
    Instant now = DAY.plusSeconds(start + 600);
    var manager = fixture.manager;
    var ready = new ArrayList<SpawnTicket>();
    for (var ticket : fixture.pollAll()) {
      var intent = manager.ticketIntentOf(ticket).orElseThrow();
      if (ticket.dueAt().isBefore(now.minusSeconds(20))) {
        manager.onDispatched(ticket, intent.dutyId().equals(slow) ? "Local" : "Rapid");
      } else if (!ticket.dueAt().isAfter(now)) {
        ready.add(ticket);
      }
    }
    assertEquals(2, ready.size());
    fixture.service.setPendingTicketProbe(
        intent -> {
          throw new AssertionError("仲裁不得扫描待发队列");
        });
    var registry = new LayoverRegistry();
    var one = new NodeId("OP:S:PPK:1");
    var two = new NodeId("OP:S:PPK:2");
    registry.register("Local", one.value(), one, now, Map.of());
    registry.register("Rapid", two.value(), two, now.plusSeconds(1), Map.of());
    assertEquals(ready, manager.orderReadyDepartures(ready, Function.identity(), registry, now));
    registry.register("Rapid", two.value(), two, now, Map.of());
    assertEquals(
        List.of(ready.getLast(), ready.getFirst()),
        manager.orderReadyDepartures(ready, Function.identity(), registry, now));
    assertEquals(
        ready,
        manager.orderReadyDepartures(ready, Function.identity(), registry, now.plusSeconds(281)),
        "晚点已过分配容差的慢车应优先疏解");
    registry.register("Rapid", one.value(), one, now, Map.of());
    assertEquals(
        ready,
        manager.orderReadyDepartures(ready, Function.identity(), registry, now),
        "同股道不能由后车抢发");
    registry.register("Rapid", two.value(), two, now, Map.of());
    registry.register("Local", one.value(), one, now, Map.of("FTA_PRIORITY", "1"));
    assertEquals(ready, manager.orderReadyDepartures(ready, Function.identity(), registry, now));
    var wrongOne = new NodeId("OP:S:OTHER:1");
    var wrongTwo = new NodeId("OP:S:OTHER:2");
    registry.register("Local", wrongOne.value(), wrongOne, now, Map.of());
    registry.register("Rapid", wrongTwo.value(), wrongTwo, now, Map.of());
    assertEquals(
        ready,
        manager.orderReadyDepartures(ready, Function.identity(), registry, now),
        "两车所在站与表定始发不符，不得抢发");
    assertEquals(slow, manager.ticketIntentOf(ready.getFirst()).orElseThrow().dutyId());
  }

  private static TimetableRoutePlan corridorPlan(UUID id, RouteOperationType kind, int seconds) {
    var stops =
        List.of(
            new TimetableStop(
                0, Optional.of("PPK"), Optional.of("OP:S:PPK:1"), 0, 0, RouteStopPassType.STOP),
            new TimetableStop(
                1, Optional.of("RVS"), Optional.of("OP:S:RVS:2"), 18, 18, RouteStopPassType.PASS),
            new TimetableStop(
                2,
                Optional.of("PTK"),
                Optional.of("OP:S:PTK:2"),
                seconds,
                seconds,
                RouteStopPassType.STOP));
    return new TimetableRoutePlan(
        id,
        kind.name(),
        kind,
        1,
        stops,
        "OP:S:PPK:1",
        "OP:S:PTK:2",
        Optional.empty(),
        Optional.empty());
  }
}
