package org.fetarute.fetaruteTCAddon.editor;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import org.fetarute.fetaruteTCAddon.command.CompanyAccessChecker.Scope;
import org.fetarute.fetaruteTCAddon.company.api.StationDirectory;
import org.fetarute.fetaruteTCAddon.company.model.*;
import org.fetarute.fetaruteTCAddon.storage.TransitTestStorage;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 用真实 SQLite 验证站序映射、整表冲突、回执和回滚。 */
class EditorRoutesTest {
  private static EditorRoutes.Draft proposal(
      EditorRoutes.Target target, UUID key, int seconds, EditorRoutes.Rules rules, Scope scope) {
    var change = new StopChange.Dwell(0, seconds);
    return target.draft(
        key,
        change,
        target.changed(change, scope, rules).orElseThrow(),
        scope,
        rules.directory(),
        Instant.now().plusSeconds(60).getEpochSecond());
  }

  @Test
  void dynamicStationsCarryNamesButOnlyManagersGetMapKeys(@TempDir Path directory)
      throws Exception {
    try (var db = TransitTestStorage.open(directory)) {
      var company = db.company("TEST");
      var op = db.operator(company, "OP", "#123456");
      var route =
          db.route(
              db.line(op, "L", "Line", "#123456"),
              "EX",
              RoutePatternType.LOCAL,
              RouteOperationType.OPERATION);
      db.station(op, "A", "东站");
      db.stops(
          route,
          new String[] {"STOP", "OP:S:A:1"},
          new String[] {"TERMINATE", null, "DYNAMIC:OP:S:A"});
      var names = new StationDirectory(null, ignored -> {});
      names.reload(db.provider());
      var allowed = Set.of(company.id());
      var manager = new Scope(allowed, allowed);
      var target =
          EditorRoutes.find(
                  db.provider(),
                  route.id(),
                  manager,
                  () -> db.provider().routeStops().listByRoute(route.id()))
              .orElseThrow();
      var rows =
          target.data(manager, names.snapshot(), false, false).body().getAsJsonArray("stops");
      assertEquals("东站", rows.get(0).getAsJsonObject().get("label").getAsString());
      assertEquals("OP:S:A:1", rows.get(0).getAsJsonObject().get("nodeId").getAsString());
      assertEquals("OP:S:A", rows.get(1).getAsJsonObject().get("stationKey").getAsString());
      var view =
          target
              .data(new Scope(allowed, Set.of()), names.snapshot(), false, false)
              .body()
              .toString();
      assertTrue(view.contains("东站"));
      assertFalse(view.contains("OP:S:") || view.contains("DYNAMIC"));
    }
  }

  @Test
  void onlyUpdatesConfirmedStopAndRollsBackDuplicateReceipt(@TempDir Path directory)
      throws Exception {
    try (var db = TransitTestStorage.open(directory)) {
      var company = db.company("TEST");
      var identity = company.ownerIdentityId();
      var op = db.operator(company, "OP", "#123456");
      var line = db.line(op, "L", "Line", "#123456");
      var route = db.route(line, "EX", RoutePatternType.LOCAL, RouteOperationType.OPERATION);
      db.stops(
          route, new String[] {"STOP", "OP:S:A:1", "preserved"}, new String[] {"PASS", "OP:S:B:1"});
      var storage = db.provider();
      var scope = new Scope(Set.of(company.id()), Set.of(company.id()));
      Scope viewer = new Scope(scope.readable(), Set.of());
      assertTrue(scope.intersect(viewer).managed().isEmpty());
      assertTrue(viewer.intersect(scope).managed().isEmpty());
      var stops = storage.routeStops();
      var original = stops.listByRoute(route.id());
      assertTrue(
          EditorRoutes.find(
                  storage, route.id(), new Scope(Set.of(), Set.of()), () -> fail("不可见交路不能读取停靠表"))
              .isEmpty());
      var target = EditorRoutes.find(storage, route.id(), scope, () -> original).orElseThrow();
      assertFalse(target.accepts(1, 25));
      assertFalse(target.accepts(0, -1));
      var directoryView = new StationDirectory(null, ignored -> {});
      directoryView.reload(storage);
      var rules =
          new EditorRoutes.Rules(
              directoryView.snapshot(),
              org.mockito.Mockito.mock(
                  org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService.class),
              rows -> fail("停时沿用单行写入"));
      var draft = proposal(target, UUID.randomUUID(), 45, rules, scope);
      assertEquals(draft.id(), EditorRoutes.parseToken(draft.token()));
      assertTrue(EditorRoutes.commit(storage, identity, () -> viewer, draft, rules).isEmpty());
      assertTrue(stops.receipt(draft.id(), identity).isEmpty());
      var updated = EditorRoutes.commit(storage, identity, () -> scope, draft, rules).orElseThrow();
      assertEquals(45, stops.listByRoute(route.id()).getFirst().dwellSeconds().orElseThrow());
      assertEquals(10, stops.receipt(draft.id(), identity).orElseThrow().sequence());
      assertTrue(stops.receipt(draft.id(), UUID.randomUUID()).isEmpty());
      assertEquals(original.get(1), updated.stops().get(1));
      assertEquals(Optional.of("preserved"), updated.stops().getFirst().notes());
      assertTrue(EditorRoutes.commit(storage, identity, () -> scope, draft, rules).isEmpty());
      var duplicate = proposal(updated, draft.id(), 55, rules, scope);
      assertThrows(
          StorageException.class,
          () -> EditorRoutes.commit(storage, identity, () -> scope, duplicate, rules));
      assertEquals(updated.stops(), stops.listByRoute(route.id()));
      var another = proposal(updated, UUID.randomUUID(), 60, rules, scope);
      stops.save(
          new RouteStop(
              route.id(),
              20,
              Optional.empty(),
              Optional.of("OP:S:B:1"),
              Optional.empty(),
              RouteStopPassType.PASS,
              Optional.of("modified")));
      assertTrue(EditorRoutes.commit(storage, identity, () -> scope, another, rules).isEmpty());
      assertTrue(stops.receipt(another.id(), identity).isEmpty());
    }
  }
}
