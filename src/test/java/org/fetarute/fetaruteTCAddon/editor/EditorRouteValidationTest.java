package org.fetarute.fetaruteTCAddon.editor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.command.CompanyAccessChecker.Scope;
import org.fetarute.fetaruteTCAddon.command.FtaRouteCommand;
import org.fetarute.fetaruteTCAddon.company.api.StationDirectory;
import org.fetarute.fetaruteTCAddon.company.model.*;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.*;
import org.fetarute.fetaruteTCAddon.dispatcher.node.*;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RouteProgressRegistry;
import org.fetarute.fetaruteTCAddon.storage.TransitTestStorage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

/** 在真实图、进度表和 SQLite 上验证编辑器预览与事务复核共用的交路约束。 */
class EditorRouteValidationTest {
  private final NodeId a = NodeId.of("OP:S:A:1");
  private final NodeId b1 = NodeId.of("OP:S:B:1");
  private final NodeId b2 = NodeId.of("OP:S:B:2");
  private final NodeId c = NodeId.of("OP:S:C:1");
  private final World world = mock(World.class);
  private final RailGraphService graph = new RailGraphService();
  private final RouteProgressRegistry progress = new RouteProgressRegistry();
  private final RouteDefinitionCache cache = new RouteDefinitionCache(ignored -> {});
  private TransitTestStorage db;
  private EditorRoutes.Target target;
  private Scope scope;
  private EditorRoutes.Rules rules;

  @BeforeEach
  void prepare(@TempDir Path temp) throws Exception {
    db = TransitTestStorage.open(temp);
    var company = db.company("TEST");
    var op = db.operator(company, "OP", "#123456");
    var line = db.line(op, "L", "Line", "#123456");
    var route = db.route(line, "EX", RoutePatternType.LOCAL, RouteOperationType.OPERATION);
    for (String code : List.of("A", "B", "C")) {
      db.station(op, code, code);
    }
    db.stops(
        route,
        new String[] {"STOP", a.value()},
        new String[] {"STOP", b1.value()},
        new String[] {"STOP", c.value()});
    var storage = db.provider();
    scope = new Scope(Set.of(company.id()), Set.of(company.id()));
    target =
        EditorRoutes.find(
                storage, route.id(), scope, () -> storage.routeStops().listByRoute(route.id()))
            .orElseThrow();
    cache.refresh(storage, op, line, route).orElseThrow();
    var directory = new StationDirectory(null, ignored -> {});
    directory.reload(storage);
    var plugin = mock(FetaruteTCAddon.class);
    var server = mock(Server.class);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    when(server.getWorlds()).thenReturn(List.of(world));
    when(plugin.getServer()).thenReturn(server);
    when(plugin.namespace()).thenReturn("fetarutetcaddon");
    when(plugin.getRailGraphService()).thenReturn(graph);
    when(plugin.getRouteDefinitionCache()).thenReturn(Optional.of(cache));
    when(plugin.getRouteProgressRegistry()).thenReturn(Optional.of(progress));
    var command = new FtaRouteCommand(plugin);
    rules =
        new EditorRoutes.Rules(
            directory.snapshot(), graph, rows -> command.validEditorStops(storage, rows));
  }

  @AfterEach
  void close() throws Exception {
    db.close();
  }

  private void connect(EdgeId... links) {
    Map<NodeId, RailNode> nodes = new HashMap<>();
    for (var id : List.of(a, b1, b2, c)) {
      nodes.put(
          id,
          new SignRailNode(
              id, NodeType.STATION, new Vector(0, 0, 0), Optional.empty(), Optional.empty()));
    }
    Map<EdgeId, RailEdge> edges = new HashMap<>();
    for (var id : links) {
      edges.put(id, new RailEdge(id, id.a(), id.b(), 10, 10, true, Optional.empty()));
    }
    graph.putSnapshot(world, new SimpleRailGraph(nodes, edges, Set.of()), Instant.now());
  }

  private EditorRoutes.Draft preview(StopChange change) {
    var next = target.changed(change, scope, rules).orElseThrow();
    return target.draft(
        UUID.randomUUID(),
        change,
        next,
        scope,
        rules.directory(),
        Instant.now().plusSeconds(60).getEpochSecond());
  }

  private Optional<EditorRoutes.Target> commit(EditorRoutes.Draft draft) {
    return EditorRoutes.commit(
        db.provider(), target.company().ownerIdentityId(), () -> scope, draft, rules);
  }

  private void assertRejected(EditorRoutes.Draft draft) {
    assertTrue(target.changed(draft.change(), scope, rules).isEmpty());
    assertTrue(commit(draft).isEmpty());
    var repo = db.provider().routeStops();
    assertEquals(target.stops(), repo.listByRoute(target.route().id()));
    assertTrue(repo.stopReceipt(draft.id(), target.company().ownerIdentityId()).isEmpty());
  }

  @Test
  void cannotSpliceDisconnectedPlatformsAfterGraphChange() {
    connect(EdgeId.undirected(a, b1), EdgeId.undirected(a, b2), EdgeId.undirected(b2, c));
    var draft =
        preview(new StopChange.Batch(List.of(StopChange.Platform.parse(1, "OP:S:B:[1,2]", true))));
    connect(EdgeId.undirected(a, b1), EdgeId.undirected(b2, c));
    assertRejected(draft);
  }

  @Test
  void trainEnteringAfterPreviewBlocksStructureButAllowsDwell() {
    connect(EdgeId.undirected(a, b1), EdgeId.undirected(b1, c));
    var draft = preview(new StopChange.Batch(List.of(new StopChange.Remove(0))));
    var id = target.route().id();
    var definition = cache.findById(id).orElseThrow();
    progress.recordArrival("train", id, definition, 1, b1, null, Instant.now());
    assertRejected(draft);
    progress.remove("train");
    assertTrue(target.changed(draft.change(), scope, rules).isPresent());
    progress.recordArrival("legacy", null, definition, 1, b1, null, Instant.now());
    assertRejected(draft);
    assertTrue(target.changed(new StopChange.Dwell(1, 35), scope, rules).isPresent());
    var dwell = preview(new StopChange.Batch(List.of(new StopChange.Dwell(1, 35))));
    assertEquals(35, commit(dwell).orElseThrow().stops().get(1).plannedDwellSeconds());
  }
}
