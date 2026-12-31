package org.fetarute.fetaruteTCAddon.editor;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.configuration.MemoryConfiguration;
import org.fetarute.fetaruteTCAddon.command.CompanyAccessChecker;
import org.fetarute.fetaruteTCAddon.company.api.StationDirectory;
import org.fetarute.fetaruteTCAddon.company.model.CompanyMember;
import org.fetarute.fetaruteTCAddon.company.model.MemberRole;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.company.model.RoutePatternType;
import org.fetarute.fetaruteTCAddon.company.repository.RouteRepository.CatalogEntry;
import org.fetarute.fetaruteTCAddon.storage.TransitTestStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 目录不接收网页指定的权限范围，游标只对创建它的会话和那版目录有效。 */
class EditorCatalogTest {
  private final StationDirectory.Snapshot empty = StationDirectory.detachedSnapshot();
  private final UUID company = UUID.randomUUID();
  private final CatalogEntry one =
      new CatalogEntry(company, UUID.randomUUID(), "TEST", "OP", "L", "EX");
  private final CatalogEntry two =
      new CatalogEntry(company, UUID.randomUUID(), "TEST", "OP", "L", "LOCAL");

  @Test
  void listsNewRouteBeforeItHasStops(@TempDir Path directory) throws Exception {
    try (var db = TransitTestStorage.open(directory)) {
      var owner = db.company("TEST");
      var operator = db.operator(owner, "OP", "#123456");
      var line = db.line(operator, "L", "Line", "#123456");
      var route = db.route(line, "EX", RoutePatternType.LOCAL, RouteOperationType.OPERATION);
      assertEquals(
          List.of(new CatalogEntry(owner.id(), route.id(), "TEST", "OP", "L", "EX")),
          db.provider().routes().listCatalog());
      var names = new StationDirectory(null, ignored -> {});
      names.reload(db.provider());
      var row =
          new EditorCatalog()
              .list(new JsonObject(), db.provider().routes().listCatalog(), names.snapshot(), 0)
              .body()
              .getAsJsonArray("routes")
              .get(0)
              .getAsJsonObject();
      assertEquals("Line", row.get("lineName").getAsString());
      assertEquals("#123456", row.get("color").getAsString());
      assertEquals(operator.name(), row.get("operatorName").getAsString());
    }
  }

  /** 会话线程只接收管理员标志，重新查询可见范围时必须观察到撤权。 */
  @Test
  void reloadsCompanyScopeWithoutBukkitPlayer(@TempDir Path directory) throws Exception {
    try (var db = TransitTestStorage.open(directory)) {
      var first = db.company("TEST");
      var second = db.company("OTHER");
      var id = first.ownerIdentityId();
      var storage = db.provider();
      var members = storage.companyMembers();
      members.save(
          new CompanyMember(
              first.id(), id, Set.of(MemberRole.MANAGER), Instant.now(), Optional.empty()));
      var initial = CompanyAccessChecker.companyScope(false, storage, id);
      assertEquals(Set.of(first.id()), initial.managed());
      var admin = CompanyAccessChecker.companyScope(true, storage, id);
      assertEquals(Set.of(first.id(), second.id()), admin.managed());
      assertEquals(initial, initial.intersect(admin));
      members.delete(first.id(), id);
      var revoked = initial.intersect(CompanyAccessChecker.companyScope(false, storage, id));
      assertTrue(revoked.readable().isEmpty());
      assertTrue(revoked.managed().isEmpty());
    }
  }

  @Test
  void checksBothInitialAndCurrentAccess() {
    var rows = List.of(one, two);
    assertEquals(rows, EditorCatalog.visible(rows, Set.of(company), Set.of(company)));
    assertTrue(EditorCatalog.visible(rows, Set.of(), Set.of(company)).isEmpty());
    assertTrue(EditorCatalog.visible(rows, Set.of(company), Set.of()).isEmpty());
  }

  @Test
  void cursorRequiresSameSnapshotAndSession() {
    EditorCatalog catalog = new EditorCatalog();
    var rows = List.of(one, two);
    JsonObject query = new JsonObject();
    query.addProperty("limit", 1);
    var page = catalog.list(query, rows, empty, 0).body();
    assertEquals(1, page.getAsJsonArray("routes").size());
    assertFalse(page.toString().contains(company.toString()));
    query.addProperty("cursor", page.get("nextCursor").getAsString());
    assertEquals("error", new EditorCatalog().list(query, rows, empty, 1).type());
    assertEquals(
        "STALE_CURSOR",
        catalog.list(query, List.of(two), empty, 1).body().get("code").getAsString());
    assertEquals("error", catalog.list(query, rows, empty, Duration.ofMinutes(1).toNanos()).type());
    var last = catalog.list(query, rows, empty, 2).body();
    assertTrue(last.toString().contains("LOCAL"));
    assertFalse(last.has("nextCursor"));
    assertEquals("error", catalog.list(query, rows, empty, 3).type());
  }

  @Test
  void refusesInvalidParametersAndAmbiguousJson() throws Exception {
    var catalog = new EditorCatalog();
    for (String raw : List.of("{\"limit\":101}", "{\"limit\":\"25\"}", "{\"company\":\"TEST\"}")) {
      var query = EditorJson.parse(raw);
      assertThrows(IllegalArgumentException.class, () -> catalog.list(query, List.of(), empty, 0));
    }
    assertThrows(IllegalArgumentException.class, () -> EditorJson.parse("{\"v\":1,\"\\u0076\":2}"));
    assertThrows(IllegalArgumentException.class, () -> EditorJson.decode("Zg==", 4));
  }

  @Test
  void insecureTransportIsRestrictedToExplicitLoopbackTests() {
    var config = new MemoryConfiguration();
    assertTrue(EditorSettings.read(config).isEmpty());
    config.set("editor.enabled", true);
    config.set("editor.site", "https://editor.example");
    config.set("editor.relay", "https://relay.example/");
    var settings = EditorSettings.read(config).orElseThrow();
    assertEquals("wss://relay.example/v2/ws", settings.socket().toString());
    assertFalse(settings.trustedLogin());
    config.set("editor.relay", "http://127.0.0.1:18987");
    assertThrows(IllegalArgumentException.class, () -> EditorSettings.read(config));
    config.set("editor.local-test", true);
    assertEquals("ws", EditorSettings.read(config).orElseThrow().socket().getScheme());
    for (String invalid :
        List.of(
            "http://example.com",
            "http://127.0.0.1.example",
            "https://a@b",
            "https://b/x",
            "https://b?q",
            "https://b/#x")) {
      config.set("editor.relay", invalid);
      assertThrows(IllegalArgumentException.class, () -> EditorSettings.read(config));
    }
  }
}
