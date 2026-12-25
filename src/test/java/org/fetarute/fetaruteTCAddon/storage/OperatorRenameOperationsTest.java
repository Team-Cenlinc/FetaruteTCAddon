package org.fetarute.fetaruteTCAddon.storage;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.call.CallTag;
import org.fetarute.fetaruteTCAddon.call.PendingCallRecord;
import org.fetarute.fetaruteTCAddon.company.api.OperatorDispatchRename;
import org.fetarute.fetaruteTCAddon.company.api.OperatorRenameService;
import org.fetarute.fetaruteTCAddon.company.model.Route;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.company.model.RoutePatternType;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.model.TripSource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.OnDemandTrip;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnService;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnServiceKey;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnTicket;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.StorageSpawnManager;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.TimetableSpawnManager;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.PlatformPlan;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.Timetable;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableRoutePlan;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableService;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableStatus;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableStop;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableTrip;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.VehicleDuty;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.scope.TimetableBaseline;
import org.fetarute.fetaruteTCAddon.display.pids.PidsStationKey;
import org.fetarute.fetaruteTCAddon.drive.driver.record.DriveTaskRecord;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.storage.jdbc.JdbcStorageProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** SQLite 端到端核对运营数据和重启恢复键，包含邻表、已发布计划和跨公司待派。 */
class OperatorRenameOperationsTest {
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
      var service = new OperatorRenameService(p);
      var change = service.preview(op.id(), "NEW");
      assertEquals(2, change.timetables().size());
      assertFalse(change.canApply(false));
      assertThrows(
          StorageException.class,
          () ->
              service.commit(
                  change,
                  true,
                  () -> {
                    throw new IllegalStateException("写牌失败");
                  }));
      assertEquals(change, service.preview(op.id(), "NEW"));
      service.commit(change, true, () -> {});
      var live = new TimetableService(() -> NOW, s -> {});
      live.applySettings(
          new TimetableService.Settings(true, false, Duration.ZERO, Duration.ZERO, Duration.ZERO));
      assertEquals(1, live.reload(p));
      assertEquals(Optional.of("NEW:S:OLD:3"), live.plannedPlatform(trip, 0));
      var updated = live.publishedTimetables().get(0);
      assertEquals(NOW, updated.updatedAt());
      assertEquals(List.of(run), updated.trips());
      assertEquals("NEW:D:Y:1", updated.duties().get(0).startDepotNodeId());
      assertEquals("NEW:D:Y:2", updated.duties().get(0).endDepotNodeId());
      var snapshot = updated.routePlans().get(0);
      assertEquals("OLD", snapshot.routeCode());
      assertEquals("NEW:S:OLD:1", snapshot.originNodeId());
      assertEquals("BBB:S:BBB:1", snapshot.terminalNodeId());
      assertEquals(Optional.of("NEW:D:Y:1"), snapshot.depotNodeId());
      assertEquals(Optional.of("NEW:S:OLD:1"), snapshot.stops().get(0).nodeId());
      assertEquals(Optional.of("OLD"), snapshot.stops().get(0).stationCode());
      assertEquals(TimetableStatus.ARCHIVED, tt.findById(neighbor).orElseThrow().status());
      assertEquals(
          List.of(new TimetableBaseline(neighbor, table, "A/NEW/L/TT", NOW, 12, 3, true)),
          tt.listBaselines(neighbor));
    }
  }

  @Test
  void pendingCallsExtrasAndLiveTurnbackKeepIds(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var p = db.provider();
      var op = db.operator(db.company("A"), "OLD", null);
      var line = db.line(op, "L", "L", null);
      var other = db.line(db.operator(db.company("B"), "BBB", null), "B", "B", null);
      var route = db.route(line, "R", RoutePatternType.LOCAL, RouteOperationType.OPERATION);
      var station = new PidsStationKey("OLD", "X");
      UUID id = UUID.randomUUID(), player = UUID.randomUUID();
      var call =
          new PendingCallRecord(
              id,
              player,
              station,
              Set.of("1"),
              line.id() + "|LOCAL|OLD:X|1/2",
              line.id(),
              NOW,
              OptionalInt.of(80));
      var repo = p.pendingCalls();
      repo.save(call);
      var service = new OperatorRenameService(p);
      var stale = service.preview(op.id(), "NEW");
      String extra = "EXTRA:" + route.id() + ":OLD:D:Y:1|SPECIAL:1:T0xE";
      repo.save(
          new PendingCallRecord(
              UUID.randomUUID(),
              player,
              station,
              Set.of(),
              extra,
              line.id(),
              NOW,
              OptionalInt.empty()));
      repo.save(
          new PendingCallRecord(
              UUID.randomUUID(),
              player,
              new PidsStationKey("BBB", "Y"),
              Set.of(),
              other.id() + "|LOCAL|OLD:X|",
              other.id(),
              NOW,
              OptionalInt.empty()));
      assertThrows(StorageException.class, () -> service.commit(stale, false, () -> fail("已过期")));
      var plan = service.preview(op.id(), "NEW");
      assertTrue(plan.crossCompany());
      assertEquals(3, plan.calls().size());
      var spawn = new StorageSpawnManager(null, null);
      var origin =
          new SpawnService(
              new SpawnServiceKey(route.id()),
              op.companyId(),
              "A",
              op.id(),
              "OLD",
              line.id(),
              "L",
              route.id(),
              "R",
              Optional.empty(),
              "OLD:D:Y:1");
      String trip =
          OnDemandTrip.format(
              new CallTag(id, station).format(),
              Optional.of(new OnDemandTrip.Entry(1, Optional.of(NodeId.of("OLD:X:Y:1:00")))),
              true);
      var ticket =
          new SpawnTicket(
              UUID.randomUUID(),
              origin,
              NOW,
              NOW,
              NOW,
              3,
              17,
              Optional.of("OLD:D:Y:2"),
              Optional.empty(),
              Optional.of(trip),
              TripSource.ON_DEMAND,
              0);
      spawn.requeue(ticket);
      service.commit(plan, true, () -> {});
      new TimetableSpawnManager(spawn, new TimetableService(() -> NOW, s -> {}), s -> {})
          .afterOperatorRename(new OperatorDispatchRename(plan));
      var after = spawn.snapshotQueue().get(0);
      assertEquals(ticket.id(), after.id());
      assertEquals(3, after.attempts());
      assertEquals("NEW", after.service().operatorCode());
      assertEquals("NEW:D:Y:1", after.service().depotNodeId());
      assertEquals(Optional.of("NEW:D:Y:2"), after.selectedDepotNodeId());
      assertEquals(Optional.of(trip.replace("OLD:", "NEW:")), after.serviceTripId());
      var saved = repo.listAll();
      assertTrue(
          saved.contains(
              new PendingCallRecord(
                  id,
                  player,
                  new PidsStationKey("NEW", "X"),
                  Set.of("1"),
                  line.id() + "|LOCAL|NEW:X|1/2",
                  line.id(),
                  NOW,
                  OptionalInt.of(80))));
      assertTrue(
          saved.stream().anyMatch(c -> c.directionKey().equals(extra.replace("OLD:", "NEW:"))));
      assertTrue(
          saved.stream()
              .anyMatch(
                  c ->
                      c.station().operatorCode().equals("BBB")
                          && c.directionKey().equals(other.id() + "|LOCAL|NEW:X|")));
    }
  }

  @Test
  void scopedHistoryPreservesOtherCompanyAndScores(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var p = db.provider();
      var company = db.company("A");
      var op = db.operator(company, "OLD", null);
      var other = db.operator(db.company("B"), "EXT", null);
      db.station(op, "X", "X");
      var player = UUID.randomUUID();
      var detail =
          "{\"role\":\"station-master\",\"operator\":\"OLD\",\"station\":\"X\",\"signals\":9}";
      p.driveTaskRecords()
          .save(
              new DriveTaskRecord(
                  UUID.randomUUID(),
                  "s",
                  player,
                  "OLD",
                  UUID.randomUUID(),
                  "",
                  LocalDate.of(2026, 1, 1),
                  "X",
                  "",
                  DriveTaskRecord.MODE_STATION_MASTER,
                  "DONE",
                  42,
                  "A",
                  NOW,
                  NOW,
                  detail));
      var source = ((JdbcStorageProvider) p).dataSource();
      try (var conn = source.getConnection();
          var stmt =
              conn.prepareStatement(
                  "INSERT INTO fta_travel_passports(player_identity_id,progress) VALUES (?,?)")) {
        stmt.setString(1, company.ownerIdentityId().toString());
        stmt.setString(
            2,
            "{\"rides\":8,\"stations\":[\"OLD:X\"],\"lines\":[\""
                + op.companyId()
                + "/OLD:L\"],\"operators\":[\""
                + op.companyId()
                + "/OLD\",\""
                + other.companyId()
                + "/OLD\"]}");
        stmt.executeUpdate();
      }
      var service = new OperatorRenameService(p);
      var plan = service.preview(op.id(), "NEW");
      assertEquals(2, plan.history().size());
      service.commit(plan, true, () -> {});
      var record = p.driveTaskRecords().listByPlayer(player, 1).get(0);
      assertEquals(42, record.points());
      assertEquals("OLD", record.playerName());
      assertEquals(detail.replace("OLD", "NEW"), record.detailJson());
      try (var conn = source.getConnection();
          var stmt = conn.prepareStatement("SELECT progress FROM fta_travel_passports");
          var rows = stmt.executeQuery()) {
        assertTrue(rows.next());
        String json = rows.getString(1);
        assertTrue(json.contains(op.companyId() + "/NEW:X"));
        assertTrue(json.contains(op.companyId() + "/NEW:L"));
        assertTrue(json.contains(other.companyId() + "/OLD"));
        assertTrue(json.contains("\"rides\":8"));
      }
    }
  }

  @Test
  void externalAccessRouteOnlyChangesQualifiedCompany(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var p = db.provider();
      var op = db.operator(db.company("A"), "OLD", null);
      var other = db.operator(db.company("B"), "EXT", null);
      var line = db.line(other, "L", "L", null);
      var r = db.route(line, "R", RoutePatternType.LOCAL, RouteOperationType.OPERATION);
      p.routes()
          .save(
              new Route(
                  r.id(),
                  r.code(),
                  r.lineId(),
                  r.name(),
                  r.secondaryName(),
                  r.patternType(),
                  r.operationType(),
                  r.distanceMeters(),
                  r.runtimeSeconds(),
                  Map.of(
                      "timetable_create_route",
                      "A/old/L/OUT",
                      "timetable_return_route",
                      "B/OLD/L/IN",
                      "memo",
                      "A/OLD/L/OUT"),
                  r.createdAt(),
                  r.updatedAt()));
      var service = new OperatorRenameService(p);
      var plan = service.preview(op.id(), "NEW");
      assertTrue(plan.crossCompany());
      assertEquals(1, plan.accessRoutes().size());
      service.commit(plan, true, () -> {});
      var metadata = p.routes().findById(r.id()).orElseThrow().metadata();
      assertEquals("A/NEW/L/OUT", metadata.get("timetable_create_route"));
      assertEquals("B/OLD/L/IN", metadata.get("timetable_return_route"));
      assertEquals("A/OLD/L/OUT", metadata.get("memo"));
    }
  }
}
