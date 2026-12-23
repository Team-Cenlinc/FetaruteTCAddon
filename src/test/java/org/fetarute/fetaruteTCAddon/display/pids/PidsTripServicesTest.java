package org.fetarute.fetaruteTCAddon.display.pids;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.fetarute.fetaruteTCAddon.api.eta.EtaApi;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.ExtraOptions;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.OnDemandTrip;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.Timetable;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableAssignment;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableService;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableTestFixtures;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableTrip;
import org.junit.jupiter.api.Test;

/** 预测、票据、运行、折返与取消必须使用同一班次的身份，不能按查询次序发号。 */
class PidsTripServicesTest {
  private static final String ROUTE = "OP:A1:R";
  private final TimetableService service = mock(TimetableService.class);
  private final Timetable base = TimetableTestFixtures.singleTripTimetable("T1", "OP:S:A:1");
  private final UUID route = base.trips().get(0).routeId();
  private final PidsTripServices services =
      new PidsTripServices(() -> Optional.of(service), code -> Optional.of(route));

  private TimetableTrip trip(String code, int second) {
    return new TimetableTrip(
        UUID.randomUUID(), base.id(), route, 0, code, second, Optional.empty());
  }

  private static PidsSettings settings(String yaml) throws Exception {
    YamlConfiguration config = new YamlConfiguration();
    config.loadFromString("special-services:\n" + yaml);
    return PidsSettings.parse(config, Logger.getLogger("test"));
  }

  private void publish(List<TimetableTrip> trips) {
    Timetable table =
        new Timetable(
            base.id(),
            base.companyId(),
            base.operatorId(),
            base.lineId(),
            "A-B",
            base.name(),
            base.status(),
            base.zoneId(),
            14400,
            93600,
            base.routePlans(),
            trips,
            List.of(),
            Optional.empty(),
            Instant.EPOCH,
            Instant.EPOCH);
    when(service.publishedTimetables()).thenReturn(List.of(table));
  }

  private EtaApi.BoardRow row(Optional<String> ticket) {
    var row = mock(EtaApi.BoardRow.class);
    when(row.routeId()).thenReturn(ROUTE);
    when(row.trainName()).thenReturn(Optional.of("car"));
    when(row.serviceTripId()).thenReturn(ticket);
    return row;
  }

  @Test
  void explicitPurposePrecedesRunningNameWithoutRules() throws Exception {
    var resolver =
        new PidsTripServices(
            Optional::empty,
            code -> Optional.empty(),
            name -> Optional.of(ExtraOptions.Type.TEST_RUN));
    var settings = settings("  []");
    var options =
        new ExtraOptions(Optional.of(ExtraOptions.Type.MAINTENANCE), Optional.empty(), false);
    assertEquals(
        Optional.of(PidsSpecialService.Maintenance.INSTANCE),
        resolver.resolve(settings, row(Optional.of(OnDemandTrip.formatExtra("tag", options)))));
    assertEquals(
        Optional.of(new PidsSpecialService.Extra(ExtraOptions.Type.TEST_RUN)),
        resolver.resolve(settings, row(Optional.empty())));
    assertTrue(resolver.resolve(settings, row(Optional.of("other"))).isEmpty());
  }

  @Test
  void oneMaintenanceTripDoesNotAffectNeighboursOrUnboundTrains() throws Exception {
    var settings = settings("  - {route: 'OP:A1:R', trip: 'T-02', kind: MAINTENANCE}");
    var work = trip("T-02", 36000);
    publish(List.of(trip("T-01", 30000), work));
    var running = row(Optional.empty());
    assertTrue(services.resolve(settings, running).isEmpty());
    when(service.assignmentOf("car"))
        .thenReturn(
            Optional.of(
                new TimetableAssignment(
                    "car",
                    base.id(),
                    work.id(),
                    work.tripCode(),
                    route,
                    Optional.empty(),
                    LocalDate.EPOCH,
                    Instant.EPOCH,
                    0,
                    0)));
    assertEquals(
        Optional.of(PidsSpecialService.Maintenance.INSTANCE), services.resolve(settings, running));
    assertTrue(
        services.resolve(settings, row(Optional.of("TIMETABLE-A-B-T-01-2027-01-01"))).isEmpty());
    assertTrue(
        services.resolve(settings, row(Optional.of("TIMETABLE-A-B-T-02-2027-01-01"))).isPresent());
    assertTrue(services.resolve(settings, row(Optional.of("TIMETABLE-A-B-T-02-bad"))).isEmpty());
  }

  @Test
  void secondaryBrandSharesTheScheduledNumber() throws Exception {
    var settings =
        settings(
            """
        - {route: 'OP:A1:R', kind: LIMITED_EXPRESS, name: 海风, name-secondary: Umikaze}
        """);
    publish(List.of(trip("X-1", 24000), trip("X-2", 25000)));
    assertEquals(
        Optional.of(new PidsSpecialService.LimitedExpress("海风 02", Optional.of("Umikaze 02"))),
        services.scheduled(settings, ROUTE, base.id(), "X-2"));
  }

  @Test
  void numbersFollowServiceDayAndSkipEngineeringTrips() throws Exception {
    var settings =
        settings(
            """
        - {route: 'OP:A1:R', kind: LIMITED_EXPRESS, name: 海风}
        - {route: 'op:a1:r', trip: 'work', kind: MAINTENANCE}
        """);
    publish(List.of(trip("X-3", 600), trip("WORK", 72000), trip("X-1", 24000), trip("X-2", 81000)));
    var late = row(Optional.of("TIMETABLE-A-B-X-3-2027-01-02"));
    assertEquals(
        Optional.of(new PidsSpecialService.LimitedExpress("海风 03")),
        services.resolve(settings, late));
    assertEquals(
        Optional.of(new PidsSpecialService.LimitedExpress("海风 01")),
        services.scheduled(settings, ROUTE, base.id(), "X-1"));
    assertEquals(
        Optional.of(new PidsSpecialService.LimitedExpress("海风 02")),
        services.scheduled(settings, ROUTE, base.id(), "X-2"));
    assertEquals(
        Optional.of(PidsSpecialService.Maintenance.INSTANCE),
        services.scheduled(settings, ROUTE, base.id(), "WORK"));
    assertEquals(
        Optional.of(new PidsSpecialService.LimitedExpress("海风 03")),
        services.resolve(settings, late));
    publish(List.of(trip("X-3", 600)));
    assertEquals(
        Optional.of(new PidsSpecialService.LimitedExpress("海风 01")),
        services.resolve(settings, late));
  }

  @Test
  void emptyTripCannotExpandMaintenanceToEntireRoute() throws Exception {
    var settings = settings("  - {route: 'OP:A1:R', trip: '', kind: MAINTENANCE}");
    assertTrue(settings.specialServices().isEmpty());
  }
}
