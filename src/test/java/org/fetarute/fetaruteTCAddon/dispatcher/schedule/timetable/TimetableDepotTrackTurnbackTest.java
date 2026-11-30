package org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable;

import static org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableServiceTest.CREATE_ROUTE;
import static org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableServiceTest.ROUTE;
import static org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableServiceTest.providerWith;
import static org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableServiceTest.timetable;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * 运营班次的起点是车库股道上的折返点：节点名带 {@code :D:}，但首站不是 CRET，班次要靠前一班的车或替补来接，不会自己从车库出车。
 *
 * <p>夹具同 {@link TimetableReplacementPunctualityTest}：交路 D001 三班 08:00、08:10、08:20，出库线路走行 60 秒、就绪
 * 120 秒，发车容差 300 秒；只是运营线路的起点与出库线路的终点换成 {@code OP:D:AAA:1:001}。
 */
class TimetableDepotTrackTurnbackTest {

  private static final String TURNBACK = "OP:D:AAA:1:001";

  private final AtomicReference<Instant> clock =
      new AtomicReference<>(Instant.parse("2026-03-02T08:11:00Z"));
  private final List<String> logs = new ArrayList<>();
  private final List<TripCancellations.Cancellation> heard = new ArrayList<>();
  private final TimetableService service = new TimetableService(clock::get, logs::add);

  /** 发布时交路已开始、还没有车：登记空缺，等替补。 */
  private Timetable publishWithoutVehicle() {
    Timetable table = onDepotTrack(timetable(TimetableStatus.PUBLISHED, 3));
    service.applySettings(
        new TimetableService.Settings(
            true, true, Duration.ofSeconds(120), Duration.ofSeconds(300), Duration.ofSeconds(300)));
    service.setCancellationListener(heard::add);
    service.reload(providerWith(table));
    service.restoreDutyBindings(clock.get());
    service.recoverUnboundDuties(Set.of(CREATE_ROUTE), clock.get());
    return table;
  }

  private List<TimetableService.Replacement> at(String time) {
    clock.set(Instant.parse("2026-03-02T" + time + "Z"));
    return service.replacementsDue(clock.get());
  }

  /** 08:11 发布：08:10 那班来不及准点、又没有车，当即取消；替补 08:17 出库，准点接 08:20 那班。 */
  @Test
  void aDutyStartingOnADepotTrackTurnbackGetsAReplacement() {
    Timetable table = publishWithoutVehicle();
    List<UUID> trips = table.duties().get(0).tripIds();
    assertEquals(1, service.vacantDutyCount());

    assertTrue(at("08:11:00").isEmpty(), "等计划出库时刻");
    assertEquals(
        List.of(trips.get(1)),
        heard.stream().map(TripCancellations.Cancellation::tripId).toList(),
        "没有车接的那一班取消: " + logs);

    List<TimetableService.Replacement> issued = at("08:17:00");
    assertEquals(1, issued.size(), logs::toString);
    assertEquals(2, issued.get(0).tripIndex());
    assertEquals(CREATE_ROUTE, issued.get(0).createRouteId());
  }

  /** 首站真是 CRET 的交路：班次自己从车库出车，不派替补，也不取消。 */
  @Test
  void aCretRouteStillCountsAsADepotStart() {
    service.setRouteStartsWithCret(ROUTE::equals);
    publishWithoutVehicle();

    assertTrue(at("08:11:00").isEmpty());
    assertTrue(at("08:17:00").isEmpty());
    assertFalse(heard.stream().findAny().isPresent(), "自己出车的班次不取消: " + heard);
  }

  /** 查不出首站是不是 CRET（查询抛异常）：拿不准时按车库起点处理，不派替补，也不取消。 */
  @Test
  void anUnreadableRouteCountsAsADepotStart() {
    service.setRouteStartsWithCret(
        routeId -> {
          throw new IllegalStateException("交路缓存未就绪");
        });
    publishWithoutVehicle();

    assertTrue(at("08:11:00").isEmpty());
    assertTrue(at("08:17:00").isEmpty());
    assertFalse(heard.stream().findAny().isPresent(), "拿不准时不取消: " + heard);
  }

  /** 运营线路起点、出库线路终点都换成车库股道上的折返点。 */
  private static Timetable onDepotTrack(Timetable source) {
    List<TimetableRoutePlan> plans = new ArrayList<>();
    for (TimetableRoutePlan plan : source.routePlans()) {
      List<TimetableStop> stops = new ArrayList<>();
      for (TimetableStop stop : plan.stops()) {
        boolean moved = stop.nodeId().filter("OP:S:AAA:1"::equals).isPresent();
        stops.add(
            moved
                ? new TimetableStop(
                    stop.stopSequence(),
                    Optional.empty(),
                    Optional.of(TURNBACK),
                    stop.arrivalOffsetSeconds(),
                    stop.departureOffsetSeconds(),
                    stop.passType())
                : stop);
      }
      plans.add(
          new TimetableRoutePlan(
              plan.routeId(),
              plan.routeCode(),
              plan.kind(),
              plan.weight(),
              stops,
              rename(plan.originNodeId()),
              rename(plan.terminalNodeId()),
              plan.depotNodeId(),
              plan.notes(),
              plan.external(),
              plan.consist()));
    }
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
        plans,
        source.trips(),
        source.duties(),
        source.notes(),
        source.createdAt(),
        source.updatedAt());
  }

  private static String rename(String nodeId) {
    return "OP:S:AAA:1".equals(nodeId) ? TURNBACK : nodeId;
  }
}
