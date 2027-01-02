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
      var edits =
          target.data(scope, directory.snapshot(), true, false).body().getAsJsonArray("stops");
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

  private static StopChange batch(String edits) throws Exception {
    var json =
        EditorJson.parse(
            """
      {"body":{"action":"route.stop.batch","routeId":"route","baseRevision":"rev","changes":[%s]}}"""
                .formatted(edits));
    return StopChange.parse(json.getAsJsonObject("body"));
  }

  @Test
  void rejectsNestedAndUnboundedChanges() {
    for (String row :
        List.of(
            "",
            """
        {"action":"route.stop.batch","changes":[]}
        """,
            """
        {"action":"route.stop.setDwell","sequence":0,"seconds":30,"notes":"CHANGE"}
        """,
            String.join(
                ",",
                Collections.nCopies(21, "{\"action\":\"route.stop.remove\",\"sequence\":1}")))) {
      assertThrows(IllegalArgumentException.class, () -> batch(row));
    }
    for (String invalid :
        List.of(
            "OP:D:A:[1]", "OP:S:A", "OP:S:A:[2,2]", "OP:S:A:[1-200]", "OP:S:A:[1] CHANGE:OP:B")) {
      assertThrows(
          IllegalArgumentException.class,
          () ->
              batch(
                  """
        {"action":"route.stop.setPlatform","sequence":0,"dynamic":"%s"}"""
                      .formatted(invalid)));
    }
  }

  private static RailGraphService.RailGraphSnapshot platforms(String... ids) {
    Map<NodeId, RailNode> nodes = new HashMap<>();
    for (String id : ids) {
      var key = NodeId.of(id);
      nodes.put(
          key,
          new SignRailNode(
              key, NodeType.STATION, new Vector(0, 0, 0), Optional.empty(), Optional.empty()));
    }
    return new RailGraphService.RailGraphSnapshot(
        new SimpleRailGraph(nodes, Map.of(), Set.of()), Instant.EPOCH);
  }

  /** 以移动后的行号选台、改停时，预览之后任一候选失效都不能部分提交。 */
  @Test
  void replaysBatchAgainstLockedStops(@TempDir Path temp) throws Exception {
    try (var db = TransitTestStorage.open(temp)) {
      var co = db.company("TEST");
      var op = db.operator(co, "OP", "#123456");
      var line = db.line(op, "L", "Line", "#123456");
      var route = db.route(line, "EX", RoutePatternType.LOCAL, RouteOperationType.OPERATION);
      db.station(op, "A", "甲站");
      db.station(op, "B", "乙站");
      db.stops(
          route,
          new String[] {"STOP", "OP:S:A:1"},
          new String[] {"STOP", "OP:S:B:1", "CHANGE:OP:L"});
      var storage = db.provider();
      var repo = storage.routeStops();
      var scope = new Scope(Set.of(co.id()), Set.of(co.id()));
      var target =
          EditorRoutes.find(storage, route.id(), scope, () -> repo.listByRoute(route.id()))
              .orElseThrow();
      var directory = new StationDirectory(null, ignored -> {});
      directory.reload(storage);
      var graph = mock(RailGraphService.class);
      var world = UUID.randomUUID();
      var snap = platforms("OP:S:A:1", "OP:S:A:2", "OP:S:B:1");
      when(graph.snapshotAll()).thenReturn(Map.of(world, snap));
      var rules = new EditorRoutes.Rules(directory.snapshot(), graph, rows -> true);
      assertTrue(
          target.changed(StopChange.Platform.parse(0, "OP:S:B:1", false), scope, rules).isEmpty());
      assertTrue(
          target.changed(StopChange.Platform.parse(1, "OP:S:B:1", false), scope, rules).isEmpty());
      assertTrue(
          target
              .changed(
                  new StopChange.Batch(
                      List.of(new StopChange.Move(0, 1), new StopChange.Move(1, 0))),
                  scope,
                  rules)
              .isEmpty());
      var change =
          batch(
              """
        {"action":"route.stop.move","sequence":0,"toSequence":1},
        {"action":"route.stop.setPlatform","sequence":1,"nodeId":"OP:S:A:2"},
        {"action":"route.stop.setDwell","sequence":1,"seconds":42},
        {"action":"route.stop.setPlatform","sequence":1,"dynamic":"OP:S:A:[1,2]"},
        {"action":"route.stop.setType","sequence":1,"passType":"TERMINATE"}
        """);
      var changed =
          target
              .changed(
                  change,
                  scope,
                  new EditorRoutes.Rules(
                      directory.snapshot(),
                      graph,
                      rows -> rows.getLast().passType() == RouteStopPassType.TERMINATE))
              .orElseThrow();
      var draft =
          target.draft(
              UUID.randomUUID(),
              change,
              changed,
              scope,
              directory.snapshot(),
              Instant.now().plusSeconds(60).getEpochSecond());
      assertTrue(draft.to().contains("42s"));
      assertTrue(draft.to().contains("DYNAMIC:OP:S:A:"));
      assertFalse(draft.to().contains("CHANGE"));
      var owner = co.ownerIdentityId();
      when(graph.snapshotAll())
          .thenReturn(
              Map.of(world, platforms("OP:S:A:2"), UUID.randomUUID(), platforms("OP:S:A:1")));
      assertTrue(EditorRoutes.commit(storage, owner, () -> scope, draft, rules).isEmpty());
      assertTrue(repo.stopReceipt(draft.id(), owner).isEmpty());
      assertEquals(target.stops(), repo.listByRoute(route.id()));
      when(graph.snapshotAll()).thenReturn(Map.of(world, snap));
      var saved = EditorRoutes.commit(storage, owner, () -> scope, draft, rules).orElseThrow();
      assertEquals(saved.stops(), repo.listByRoute(route.id()));
      assertEquals(42, saved.stops().getLast().plannedDwellSeconds());
      assertEquals(target.stops().getLast().notes(), saved.stops().getFirst().notes());
      assertTrue(
          saved
              .data(scope, directory.snapshot(), true, true)
              .body()
              .getAsJsonArray("stops")
              .get(1)
              .getAsJsonObject()
              .has("dynamic"));
      assertFalse(
          saved
              .data(scope, directory.snapshot(), true, false)
              .body()
              .toString()
              .contains("dynamic"));
      assertEquals(draft.to(), repo.stopReceipt(draft.id(), owner).orElseThrow().after());
      assertTrue(EditorRoutes.commit(storage, owner, () -> scope, draft, rules).isEmpty());
      var fixed =
          saved
              .changed(StopChange.Platform.parse(1, "OP:S:A:1", false), scope, rules)
              .orElseThrow()
              .stops()
              .getLast();
      assertEquals(Optional.of("OP:S:A:1"), fixed.waypointNodeId());
      assertTrue(fixed.notes().isEmpty());
    }
  }
}
