package org.fetarute.fetaruteTCAddon.display.pids;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fetarute.fetaruteTCAddon.api.eta.EtaApi;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.ExtraOptions;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.OnDemandTrip;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.TimetableSpawnManager;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.Timetable;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableService;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableTrip;

/** 将站牌上的一行还原为表定车次。票据优先于车名，避免折返预告沿用来车的班次。 按已发布时刻表的不可变快照建立索引，换表或重载配置才重排，不按到站次序计数。 */
final class PidsTripServices {
  private final Supplier<Optional<TimetableService>> source;
  private final Function<String, Optional<UUID>> routeIds;
  private final Function<String, Optional<ExtraOptions.Type>> running;
  private volatile Optional<Index> cached = Optional.empty();

  PidsTripServices(
      Supplier<Optional<TimetableService>> source, Function<String, Optional<UUID>> routeIds) {
    this(source, routeIds, name -> Optional.empty());
  }

  PidsTripServices(
      Supplier<Optional<TimetableService>> source,
      Function<String, Optional<UUID>> routeIds,
      Function<String, Optional<ExtraOptions.Type>> running) {
    this.running = running;
    this.source = source;
    this.routeIds = routeIds;
  }

  /** 没有时刻表服务时仅使用交路默认值。 */
  static PidsTripServices unbound() {
    return new PidsTripServices(Optional::empty, route -> Optional.empty());
  }

  /** 折返行已经给出下一班的标识时，即使没命中也不能用当前列车的上一班来补。 */
  Optional<PidsSpecialService> resolve(PidsSettings settings, EtaApi.BoardRow row) {
    Optional<ExtraOptions.Type> purpose =
        row.serviceTripId().isPresent()
            ? OnDemandTrip.extraOptions(row.serviceTripId()).type()
            : row.trainName().flatMap(running);
    if (purpose.isPresent()) {
      return purpose.map(PidsSpecialService::of);
    }
    if (settings.specialServices().isEmpty()) {
      return Optional.empty();
    }
    Optional<PidsSpecialService> fallback = settings.specialService(row.routeId());
    Optional<TimetableService> service = source.get();
    if (service.isEmpty()) {
      return fallback;
    }
    Index index = index(settings, service.get());
    String route = row.routeId().toUpperCase(Locale.ROOT);
    if (row.serviceTripId().isPresent()) {
      return row.serviceTripId()
          .flatMap(TimetableSpawnManager::boardTripKey)
          .map(key -> index.tickets().get(new Ticket(route, key)))
          .or(() -> fallback);
    }
    return row.trainName()
        .flatMap(service.get()::assignmentOf)
        .map(a -> index.trips().get(new Trip(route, a.timetableId(), a.tripCode())))
        .or(() -> fallback);
  }

  /** 本站表定发车时间。折返预告按下一班的票据取日历日，不得借用来车的当前绑定。 */
  Optional<Instant> departure(PidsSettings settings, EtaApi.BoardRow row) {
    if (row.stopSequence() < 0 || row.terminating() || row.passing() || row.outOfService()) {
      return Optional.empty();
    }
    var service = source.get();
    if (service.isEmpty()) {
      return Optional.empty();
    }
    if (row.serviceTripId().isEmpty()) {
      return row.trainName()
          .filter(
              name ->
                  service
                      .get()
                      .assignmentOf(name)
                      .filter(
                          a ->
                              routeIds.apply(row.routeId()).filter(a.routeId()::equals).isPresent())
                      .isPresent())
          .flatMap(name -> service.get().plannedDepartureOf(name, row.stopSequence()));
    }
    String id = row.serviceTripId().get();
    return TimetableSpawnManager.boardTripKey(id)
        .flatMap(key -> routeIds.apply(row.routeId()).map(route -> new ScheduleKey(route, key)))
        .map(key -> index(settings, service.get()).schedules().get(key))
        .flatMap(
            schedule ->
                schedule.departure(
                    LocalDate.parse(id.substring(id.length() - 10)), row.stopSequence()));
  }

  private record ScheduleKey(UUID route, String key) {}

  /** 普通票据末尾为发车日历日，出入库走行票则是服务日，跨午夜时由原时刻表换算。 */
  private record Schedule(Timetable table, TimetableTrip trip) {
    Optional<Instant> departure(LocalDate date, int sequence) {
      LocalDate day =
          table.isLegTrip(trip)
              ? table.departureOnServiceDay(trip, date).atZone(table.zoneId()).toLocalDate()
              : date;
      return table.scheduledDeparture(trip, sequence, day);
    }
  }

  /** 取消与末班判定直接使用时刻表中的车次号，取消仍占用原来的特急编号。 */
  Optional<PidsSpecialService> scheduled(
      PidsSettings settings, String route, UUID table, String code) {
    if (settings.specialServices().isEmpty()) {
      return Optional.empty();
    }
    return source
        .get()
        .map(service -> index(settings, service).trips().get(new Trip(route, table, code)))
        .or(() -> settings.specialService(route, code));
  }

  private Index index(PidsSettings settings, TimetableService service) {
    List<Timetable> tables = service.publishedTimetables();
    return cached
        .filter(i -> i.tables() == tables && i.settings() == settings)
        .orElseGet(
            () -> {
              Index fresh = build(settings, tables);
              cached = Optional.of(fresh);
              return fresh;
            });
  }

  private record Ticket(String route, String key) {}

  private record Trip(String route, UUID table, String code) {
    Trip {
      route = route.toUpperCase(Locale.ROOT);
      code = code.toUpperCase(Locale.ROOT);
    }
  }

  private record Index(
      PidsSettings settings,
      List<Timetable> tables,
      Map<Ticket, PidsSpecialService> tickets,
      Map<Trip, PidsSpecialService> trips,
      Map<ScheduleKey, Schedule> schedules) {}

  /** 同表同交路按服务日内的计划发车顺序编号；同秒按车次号定序，跨午夜用时刻表自身的日期换算。 */
  private Index build(PidsSettings settings, List<Timetable> tables) {
    Map<UUID, String> routes = new HashMap<>();
    settings.specialServices().keySet().stream()
        .map(PidsSettings.ServiceKey::route)
        .distinct()
        .forEach(route -> routeIds.apply(route).ifPresent(id -> routes.put(id, route)));
    Map<Ticket, PidsSpecialService> tickets = new HashMap<>();
    Map<Trip, PidsSpecialService> trips = new HashMap<>();
    Map<ScheduleKey, Schedule> schedules = new HashMap<>();
    for (Timetable table : tables) {
      for (TimetableTrip trip : table.trips()) {
        schedules.put(
            new ScheduleKey(trip.routeId(), TimetableSpawnManager.boardTripKey(table, trip)),
            new Schedule(table, trip));
      }
      Map<UUID, Integer> counts = new HashMap<>();
      List<TimetableTrip> ordered =
          table.trips().stream()
              .filter(t -> routes.containsKey(t.routeId()))
              .sorted(
                  Comparator.comparing(
                          (TimetableTrip t) -> table.departureOnServiceDay(t, LocalDate.EPOCH))
                      .thenComparing(TimetableTrip::tripCode))
              .toList();
      for (TimetableTrip trip : ordered) {
        String route = routes.get(trip.routeId());
        var match = settings.specialService(route, trip.tripCode());
        if (match.isEmpty()) {
          continue;
        }
        PidsSpecialService value = match.get();
        if (value instanceof PidsSpecialService.LimitedExpress express) {
          int number = counts.merge(trip.routeId(), 1, Integer::sum);
          value = express.numbered(number);
        }
        trips.put(new Trip(route, table.id(), trip.tripCode()), value);
        tickets.put(new Ticket(route, TimetableSpawnManager.boardTripKey(table, trip)), value);
      }
    }
    return new Index(
        settings, tables, Map.copyOf(tickets), Map.copyOf(trips), Map.copyOf(schedules));
  }
}
