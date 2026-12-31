package org.fetarute.fetaruteTCAddon.editor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.command.CompanyAccessChecker.Scope;
import org.fetarute.fetaruteTCAddon.company.api.StationDirectory;
import org.fetarute.fetaruteTCAddon.company.model.*;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.*;
import org.fetarute.fetaruteTCAddon.dispatcher.node.*;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.storage.TransitTestStorage;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 结构编辑必须保留未显示的动作，且与停时一样在确认时重新核验。 */
class StopChangeTest {
  @Test
  void rejectsUntrustedFieldsAndInvalidIndices() {
    var input = new JsonObject();
    input.addProperty("action", "route.stop.move");
    input.addProperty("routeId", UUID.randomUUID().toString());
    input.addProperty("baseRevision", "r1");
    input.addProperty("sequence", 1);
    input.addProperty("toSequence", 0);
    assertEquals(new StopChange.Move(1, 0), StopChange.parse(input));
    input.addProperty("notes", "CRET");
    assertThrows(IllegalArgumentException.class, () -> StopChange.parse(input));
    input.remove("notes");
    for (long bad : new long[] {-1, 1L << 32}) {
      input.addProperty("toSequence", bad);
      assertThrows(IllegalArgumentException.class, () -> StopChange.parse(input));
    }
  }

  /** 两站交路删除任意一站都会让运行缓存移除整条定义，连旧版已生成的预览也不能写入。 */
  @Test
  void keepsTwoRunnableNodesOnPreviewAndCommit(@TempDir Path temp) throws Exception {
    try (var db = TransitTestStorage.open(temp)) {
      var company = db.company("TEST");
      var op = db.operator(company, "OP", "#123456");
      var line = db.line(op, "L", "Line", "#123456");
      var route = db.route(line, "EX", RoutePatternType.LOCAL, RouteOperationType.OPERATION);
      db.stops(route, new String[] {"STOP", "OP:S:A:1"}, new String[] {"STOP", "OP:S:B:1"});
      var storage = db.provider();
      var repo = storage.routeStops();
      var scope = new Scope(Set.of(company.id()), Set.of(company.id()));
      var target =
          EditorRoutes.find(storage, route.id(), scope, () -> repo.listByRoute(route.id()))
              .orElseThrow();
      var directory = new StationDirectory(null, ignored -> {});
      directory.reload(storage);
      var rules =
          new EditorRoutes.Rules(directory.snapshot(), mock(RailGraphService.class), rows -> true);
      var cache = new RouteDefinitionCache(ignored -> {});
      assertTrue(cache.refresh(storage, op, line, route).isPresent());
      for (int i = 0; i < 2; i++) {
        var remove = new StopChange.Remove(i);
        assertTrue(target.changed(remove, scope, rules).isEmpty());
        var draft =
            target.draft(
                UUID.randomUUID(),
                remove,
                target,
                scope,
                rules.directory(),
                Instant.now().plusSeconds(60).getEpochSecond());
        assertTrue(
            EditorRoutes.commit(storage, company.ownerIdentityId(), () -> scope, draft, rules)
                .isEmpty());
        assertTrue(repo.stopReceipt(draft.id(), company.ownerIdentityId()).isEmpty());
      }
      assertEquals(target.stops(), repo.listByRoute(route.id()));
      assertTrue(cache.refresh(storage, op, line, route).isPresent());
      var three =
          new EditorRoutes.Target(
              company,
              op,
              line,
              route,
              new StopChange.Add(1, "OP:S:C:1", RouteStopPassType.PASS)
                  .apply(target)
                  .orElseThrow());
      assertEquals(
          2, three.changed(new StopChange.Remove(1), scope, rules).orElseThrow().stops().size());
    }
  }

  @Test
  void editsOnlyStationsAndRollsBackOnDuplicateReceipt(@TempDir Path temp) throws Exception {
    try (var db = TransitTestStorage.open(temp)) {
      var company = db.company("TEST");
      var identity = company.ownerIdentityId();
      var op = db.operator(company, "OP", "#123456");
      var line = db.line(op, "L", "Line", "#123456");
      var route = db.route(line, "EX", RoutePatternType.LOCAL, RouteOperationType.OPERATION);
      db.station(op, "A", "甲站");
      db.station(op, "B", "乙站");
      db.stops(
          route,
          new String[] {"PASS", "OP:D:X:1", "CRET OP:D:X:1"},
          new String[] {"STOP", "OP:S:A:1", "CHANGE:OP:L"},
          new String[] {"TERMINATE", null, "DYNAMIC:OP:S:B"});
      var storage = db.provider();
      var repo = storage.routeStops();
      var scope = new Scope(Set.of(company.id()), Set.of(company.id()));
      var target =
          EditorRoutes.find(storage, route.id(), scope, () -> repo.listByRoute(route.id()))
              .orElseThrow();
      var directory = new StationDirectory(null, ignored -> {});
      directory.reload(storage);
      var graph = mock(RailGraphService.class);
      var world = UUID.randomUUID();
      var node = NodeId.of("OP:S:B:1");
      var point =
          new SignRailNode(
              node, NodeType.STATION, new Vector(0, 0, 0), Optional.empty(), Optional.empty());
      var snap =
          new RailGraphService.RailGraphSnapshot(
              new SimpleRailGraph(Map.of(node, point), Map.of(), Set.of()), Instant.EPOCH);
      when(graph.snapshotAll()).thenReturn(Map.of(world, snap));
      var rules =
          new EditorRoutes.Rules(
              directory.snapshot(), graph, rows -> StopChange.anchor(rows.getFirst()));
      var add = new StopChange.Add(2, node.value(), RouteStopPassType.STOP);
      var changes =
          List.of(
              new StopChange.Remove(0),
              new StopChange.Remove(1),
              new StopChange.Move(1, 0),
              new StopChange.Move(1, 1),
              new StopChange.Move(2, 3),
              new StopChange.SetType(1, RouteStopPassType.STOP),
              new StopChange.SetType(0, RouteStopPassType.STOP),
              new StopChange.Add(4, node.value(), RouteStopPassType.STOP),
              new StopChange.Add(1, "OP:S:FAKE:1", RouteStopPassType.STOP));
      for (var change : changes) {
        assertTrue(target.changed(change, scope, rules).isEmpty(), change.toString());
      }
      var edits = target.data(scope, directory.snapshot(), true).body().getAsJsonArray("stops");
      assertEquals("anchor", edits.get(0).getAsJsonObject().get("edit").getAsString());
      assertEquals("keep", edits.get(1).getAsJsonObject().get("edit").getAsString());
      assertEquals("station", edits.get(2).getAsJsonObject().get("edit").getAsString());
      var candidate = target.changed(add, scope, rules).orElseThrow();
      long expires = Instant.now().plusSeconds(60).getEpochSecond();
      var draft =
          target.draft(UUID.randomUUID(), add, candidate, scope, rules.directory(), expires);
      when(graph.snapshotAll()).thenReturn(Map.of(world, snap, UUID.randomUUID(), snap));
      assertTrue(EditorRoutes.commit(storage, identity, () -> scope, draft, rules).isEmpty());
      when(graph.snapshotAll()).thenReturn(Map.of(world, snap));
      when(graph.isServingRetainedStaleSnapshot(world)).thenReturn(true);
      assertTrue(EditorRoutes.commit(storage, identity, () -> scope, draft, rules).isEmpty());
      when(graph.isServingRetainedStaleSnapshot(world)).thenReturn(false);
      assertTrue(
          EditorRoutes.commit(
                  storage, identity, () -> new Scope(scope.readable(), Set.of()), draft, rules)
              .isEmpty());
      assertTrue(repo.stopReceipt(draft.id(), identity).isEmpty());
      var saved = EditorRoutes.commit(storage, identity, () -> scope, draft, rules).orElseThrow();
      assertEquals(saved.stops(), repo.listByRoute(route.id()));
      assertEquals(List.of(0, 1, 2, 3), saved.stops().stream().map(RouteStop::sequence).toList());
      assertEquals(
          "#3 OP:S:B:1 STOP", repo.stopReceipt(draft.id(), identity).orElseThrow().after());
      assertTrue(repo.stopReceipt(draft.id(), UUID.randomUUID()).isEmpty());
      assertTrue(EditorRoutes.commit(storage, identity, () -> scope, draft, rules).isEmpty());
      var move = new StopChange.Move(2, 1);
      var moved = saved.changed(move, scope, rules).orElseThrow();
      assertEquals(target.stops().get(1).notes(), moved.stops().get(2).notes());
      assertEquals(target.stops().get(2).notes(), moved.stops().get(3).notes());
      var duplicate = saved.draft(draft.id(), move, moved, scope, rules.directory(), expires);
      assertThrows(
          StorageException.class,
          () -> EditorRoutes.commit(storage, identity, () -> scope, duplicate, rules));
      assertEquals(saved.stops(), repo.listByRoute(route.id()));
      var dwell = moved.changed(new StopChange.Dwell(1, 37), scope, rules).orElseThrow();
      var pass =
          dwell
              .changed(new StopChange.SetType(1, RouteStopPassType.PASS), scope, rules)
              .orElseThrow();
      assertEquals(0, pass.stops().get(1).plannedDwellSeconds());
      var end =
          pass.changed(new StopChange.SetType(1, RouteStopPassType.TERMINATE), scope, rules)
              .orElseThrow();
      assertEquals(37, end.stops().get(1).plannedDwellSeconds());
      var removed = end.changed(new StopChange.Remove(1), scope, rules).orElseThrow();
      assertEquals(3, removed.stops().size());
      assertEquals(target.stops().get(1).notes(), removed.stops().get(1).notes());
    }
  }
}
