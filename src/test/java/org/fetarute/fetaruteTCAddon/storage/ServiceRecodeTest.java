package org.fetarute.fetaruteTCAddon.storage;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.api.ServiceRecode;
import org.fetarute.fetaruteTCAddon.company.model.Route;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.company.model.RoutePatternType;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.PlatformPlan;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.Timetable;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableRouteMetadata;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableRoutePlan;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableStatus;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableStop;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableTrip;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.VehicleDuty;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.plan.TimetablePlan;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.scope.TimetableBaseline;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** SQLite 端到端核对改码后的引用范围、计划书原文、邻表与已发布班次。 */
class ServiceRecodeTest {
  private static final Instant NOW = Instant.ofEpochMilli(1234567890000L);

  @Test
  void publishedAndArchivedTablesKeepTripsVersionsAndBaselines(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var p = db.provider();
      var op = db.operator(db.company("A"), "OLD", null);
      var line = db.line(op, "L", "L", null);
      var route = db.route(line, "OLD", RoutePatternType.LOCAL, RouteOperationType.OPERATION);
      var table = UUID.randomUUID();
      var duty = UUID.randomUUID();
      var trip = UUID.randomUUID();
      var neighbor = UUID.randomUUID();
      var other = db.operator(db.company("B"), "BBB", null);
      var foreign = db.line(other, "B", "B", null);
      var tt = p.timetables();
      var plan =
          new TimetableRoutePlan(
              route.id(),
              "OLD",
              1,
              List.of(
                  new TimetableStop(
                      0,
                      Optional.of("OLD"),
                      Optional.of("OLD:S:OLD:1"),
                      0,
                      5,
                      RouteStopPassType.STOP),
                  new TimetableStop(
                      1,
                      Optional.of("BBB"),
                      Optional.of("BBB:S:BBB:1"),
                      300,
                      320,
                      RouteStopPassType.STOP)),
              "OLD:S:OLD:1",
              "BBB:S:BBB:1",
              Optional.of("OLD:D:Y:1"),
              Optional.empty());
      var run = new TimetableTrip(trip, table, route.id(), 0, "OLD-1", 28800, Optional.of(duty));
      tt.save(
          new Timetable(
              table,
              op.companyId(),
              op.id(),
              line.id(),
              "TT",
              "OLD",
              TimetableStatus.PUBLISHED,
              ZoneId.of("UTC"),
              18000,
              82800,
              List.of(plan),
              List.of(run),
              List.of(
                  new VehicleDuty(
                      duty,
                      table,
                      0,
                      "D1",
                      "OLD:D:Y:1",
                      "OLD:D:Y:2",
                      Optional.empty(),
                      Optional.empty(),
                      List.of(trip),
                      28500,
                      29200,
                      29700,
                      VehicleDuty.CloseReason.MAX_TRIPS)),
              Optional.of("OLD"),
              NOW,
              NOW));
      tt.replacePlatformPlans(table, List.of(new PlatformPlan(trip, 0, "OLD:S:OLD:3")));
      tt.save(
          new Timetable(
              neighbor,
              other.companyId(),
              other.id(),
              foreign.id(),
              "T2",
              "旧表",
              TimetableStatus.ARCHIVED,
              ZoneId.of("UTC"),
              18000,
              82800,
              List.of(),
              List.of(),
              List.of(),
              Optional.empty(),
              NOW,
              NOW));
      tt.replaceBaselines(
          neighbor,
          List.of(new TimetableBaseline(neighbor, table, "A/OLD/L/TT", NOW, 12, 3, true)));
      var service = new ServiceRecode(p, Optional.empty());
      var change = service.preview(line.id(), Optional.empty(), "N");
      assertTrue(change.external());
      assertThrows(StorageException.class, () -> service.commit(change, false));
      service.commit(change, true);
      assertEquals("A/OLD/N/TT", tt.listBaselines(neighbor).getFirst().neighborCode());
      var second = service.preview(line.id(), Optional.of(route.id()), "NEW");
      service.commit(second, false);
      var updated = tt.findById(table).orElseThrow();
      assertEquals(NOW, updated.updatedAt());
      assertEquals(TimetableStatus.PUBLISHED, updated.status());
      assertEquals("NEW", updated.routePlans().getFirst().routeCode());
      assertEquals("OLD:S:OLD:1", updated.routePlans().getFirst().originNodeId());
      assertEquals(List.of(run), updated.trips());
      assertEquals("OLD:D:Y:1", updated.duties().getFirst().startDepotNodeId());
      assertEquals(List.of(new PlatformPlan(trip, 0, "OLD:S:OLD:3")), tt.listPlatformPlans(table));
      assertEquals("OLD", p.routes().findById(route.id()).orElseThrow().name());
    }
  }

  @Test
  void changesOnlyScopedReferencesAndPreservesBookLayout(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var p = db.provider();
      var op = db.operator(db.company("A"), "OP", null);
      var line = db.line(op, "L", "L", null);
      var route = db.route(line, "R", RoutePatternType.LOCAL, RouteOperationType.OPERATION);
      var other = db.operator(db.company("B"), "OP2", null);
      var foreign = db.line(other, "L", "L", null);
      var ref = db.route(foreign, "R", RoutePatternType.LOCAL, RouteOperationType.OPERATION);
      String key = TimetableRouteMetadata.KEY_CREATE_ROUTE;
      p.routes()
          .save(
              new Route(
                  ref.id(),
                  ref.code(),
                  ref.lineId(),
                  ref.name(),
                  ref.secondaryName(),
                  ref.patternType(),
                  ref.operationType(),
                  ref.distanceMeters(),
                  ref.runtimeSeconds(),
                  Map.of(key, "A/OP/L/R"),
                  NOW,
                  NOW));
      db.stops(
          ref,
          new String[] {
            "STOP", "OP:S:L:1", "CHANGE:OP:L  L\r\nCHANGE:OP2:L\nCHANGE:OP:L2\nDYNAMIC:OP:L:[1:2]"
          });
      String original = "[bands]\r\n L/G 06:00-08:00 300 # L/G\f【定点】\n07:10  R extra # R";
      var book = new TimetablePlan(UUID.randomUUID(), op.id(), "P", "P", original, NOW, NOW);
      p.timetablePlans().save(book);
      var service = new ServiceRecode(p, Optional.empty());
      var change = service.preview(line.id(), Optional.empty(), "LX");
      assertTrue(change.external());
      assertEquals("L", p.lines().findById(line.id()).orElseThrow().code());
      assertThrows(StorageException.class, () -> service.commit(change, false));
      service.commit(change, true);
      var stop = p.routeStops().listByRoute(ref.id()).getFirst();
      assertEquals("OP:S:L:1", stop.waypointNodeId().orElseThrow());
      assertEquals(
          "CHANGE:OP:LX  L\r\nCHANGE:OP2:L\nCHANGE:OP:L2\nDYNAMIC:OP:L:[1:2]",
          stop.notes().orElseThrow());
      assertEquals("L", p.lines().findById(foreign.id()).orElseThrow().code());
      assertEquals("A/OP/LX/R", p.routes().findById(ref.id()).orElseThrow().metadata().get(key));
      service.commit(service.preview(line.id(), Optional.of(route.id()), "RX"), true);
      assertEquals("A/OP/LX/RX", p.routes().findById(ref.id()).orElseThrow().metadata().get(key));
      assertEquals("R", p.routes().findById(ref.id()).orElseThrow().code());
      assertEquals(
          original.replace(" L/G 06", " LX/G 06").replace("  R extra", "  RX extra"),
          p.timetablePlans().findById(book.id()).orElseThrow().body());
    }
  }

  @Test
  void rejectsStalePreviewConflictsAndAmbiguousPins(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var p = db.provider();
      var op = db.operator(db.company("A"), "OP", null);
      var line = db.line(op, "L", "line", null);
      var r = db.route(line, "R", RoutePatternType.LOCAL, RouteOperationType.OPERATION);
      var l2 = db.line(op, "L2", "other", null);
      db.route(l2, "R", RoutePatternType.LOCAL, RouteOperationType.OPERATION);
      var service = new ServiceRecode(p, Optional.empty());
      assertFalse(service.preview(line.id(), Optional.empty(), "l2").allowed(true));
      assertThrows(
          IllegalArgumentException.class,
          () -> service.preview(line.id(), Optional.empty(), "bad:code"));
      assertThrows(
          java.util.NoSuchElementException.class,
          () -> service.preview(l2.id(), Optional.of(r.id()), "N"));
      var pending = service.preview(line.id(), Optional.of(r.id()), "RX");
      assertTrue(pending.allowed(false));
      p.timetablePlans()
          .save(
              new TimetablePlan(UUID.randomUUID(), op.id(), "P", "P", "[pins]\n07:10 R", NOW, NOW));
      assertThrows(StorageException.class, () -> service.commit(pending, true));
      assertFalse(service.preview(line.id(), Optional.of(r.id()), "RX").allowed(true));
      assertEquals("R", p.routes().findById(r.id()).orElseThrow().code());
    }
  }
}
