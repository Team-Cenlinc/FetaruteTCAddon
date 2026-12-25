package org.fetarute.fetaruteTCAddon.passport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.api.StationDirectory;
import org.fetarute.fetaruteTCAddon.company.model.RoutePatternType;
import org.fetarute.fetaruteTCAddon.storage.TransitTestStorage;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 用两家同码运营商验证新印章、旧档迁移和图鉴回退，不依赖主数据的加载顺序。 */
class PassportStampTest {
  private final UUID player = UUID.randomUUID();
  private final PassportWrites writer = new PassportWrites();
  private final LocaleManager locale = mock(LocaleManager.class);

  private AchievementBook catalog(TransitTestStorage storage) {
    var directory = new StationDirectory(null, ignored -> {});
    directory.reload(storage.provider());
    return new AchievementBook(List.of(), Map.of())
        .withCatalog(Optional.empty(), directory.snapshot());
  }

  private Passport travel(
      TransitTestStorage storage, AchievementBook book, UUID company, String routeOperator) {
    var leg =
        new Passport.Leg(
            "OP:A",
            "OP:B",
            routeOperator,
            "OP:L",
            RoutePatternType.RAPID,
            company,
            Optional.of("model"),
            "test",
            UUID.randomUUID(),
            1,
            10,
            OptionalLong.of(300));
    return writer.settle(
        storage.provider(), book, player, "Rider", Optional.of(leg), ignored -> {});
  }

  @Test
  void stampsAndNamesAreScopedEvenWhenEveryCodeIsShared(@TempDir Path dir) throws Exception {
    try (var storage = TransitTestStorage.open(dir)) {
      var alpha = storage.company("Alpha");
      var beta = storage.company("Beta");
      for (var company : List.of(alpha, beta)) {
        var op = storage.operator(company, "OP", "#ff0000");
        storage.station(op, "A", company.code() + " Central");
        storage.station(op, "B", company.code() + " North");
        storage.line(op, "L", company.code() + " Line", "#ff0000");
      }
      var book = catalog(storage);
      travel(storage, book, alpha.id(), "OP");
      travel(storage, book, beta.id(), "OP");
      var p = travel(storage, book, alpha.id(), "OP");
      assertEquals(3, p.rides());
      assertEquals(4, p.stations().size());
      assertEquals(2, p.lines().size());
      assertEquals(2, p.operators().size());
      for (var company : List.of(alpha, beta)) {
        String prefix = company.id() + "/OP:";
        assertTrue(p.stations().contains(prefix + "A"));
        assertTrue(p.lines().contains(prefix + "L"));
        assertEquals(
            company.code() + " Central",
            PassportView.stamp("stations", prefix + "A", book.directory(), locale));
        assertEquals(
            company.code() + " Line",
            PassportView.stamp("lines", prefix + "L", book.directory(), locale));
      }
      assertEquals(
          "OP:A",
          PassportView.stamp("stations", UUID.randomUUID() + "/OP:A", book.directory(), locale));
      var rule =
          new AchievementBook.Rule(
              "badge",
              "线路",
              "",
              false,
              AchievementBook.Metric.UNIQUE_LINES,
              2,
              Optional.empty(),
              Optional.empty(),
              Optional.empty(),
              Set.of("OP:L", "OP:M"));
      assertEquals(1, rule.progress(p));
    }
  }

  @Test
  void onlyUniqueLegacyCodesMigrateAndPersist(@TempDir Path dir) throws Exception {
    try (var storage = TransitTestStorage.open(dir);
        var db = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("transit.sqlite"));
        var sql = db.createStatement()) {
      var alpha = storage.company("Alpha");
      var beta = storage.company("Beta");
      var one = storage.operator(alpha, "OP", "#ff0000");
      var two = storage.operator(beta, "OP", "#ff0000");
      storage.operator(beta, "ONLY", "#ff0000");
      storage.station(one, "A", "Alpha Central");
      var betaCentral = storage.station(two, "A", "Beta Central");
      storage.station(two, "B", "Beta North");
      storage.line(one, "L", "Alpha Line", "#ff0000");
      storage.line(two, "L", "Beta Line", "#ff0000");
      storage.line(one, "M", "Alpha Metro", "#ff0000");
      var book = catalog(storage);
      writer.settle(storage.provider(), book, player, "Rider", Optional.empty(), ignored -> {});
      assertEquals(
          beta.id() + "/OP:A",
          PassportStamp.boundStation("OP:A", Optional.of(betaCentral.id()), book.directory()));
      assertEquals(
          "OP:B",
          PassportStamp.boundStation("OP:B", Optional.of(betaCentral.id()), book.directory()));
      sql.execute(
          """
          UPDATE fta_travel_passports SET progress=json_set(progress,
              '$.stations', json_array('OP:A','OP:B','OP:GONE'),
              '$.lines', json_array('OP:L','OP:M'),
              '$.operators', json_array('OP','ONLY'))
          """);
      var p =
          writer.settle(storage.provider(), book, player, "Rider", Optional.empty(), ignored -> {});
      assertEquals(Set.of("OP:A", beta.id() + "/OP:B", "OP:GONE"), p.stations());
      assertEquals(Set.of("OP:L", alpha.id() + "/OP:M"), p.lines());
      assertEquals(Set.of("OP", beta.id() + "/ONLY"), p.operators());
      assertEquals("OP:A", PassportView.stamp("stations", "OP:A", book.directory(), locale));
      assertEquals("OP:L", PassportView.stamp("lines", "OP:L", book.directory(), locale));
      assertEquals(
          "Beta North",
          PassportView.stamp("stations", beta.id() + "/OP:B", book.directory(), locale));
      var detached = new AchievementBook(List.of(), Map.of());
      assertEquals(
          p,
          writer.settle(
              storage.provider(), detached, player, "Rider", Optional.empty(), ignored -> {}));
      var next = travel(storage, book, beta.id(), "OP");
      assertTrue(next.stations().contains("OP:A"));
      assertTrue(next.lines().contains("OP:L"));
      assertEquals(3, PassportStamp.count(next.stations()));
      assertEquals(2, PassportStamp.count(next.lines()));
      assertEquals(2, PassportStamp.count(next.operators()));
    }
  }

  @Test
  void throughServiceUsesTheVisitedCompanyAndKeepsTheVehiclesOwner(@TempDir Path dir)
      throws Exception {
    try (var storage = TransitTestStorage.open(dir)) {
      var home = storage.company("Home");
      var host = storage.company("Host");
      var op = storage.operator(host, "OP", "#ff0000");
      storage.station(op, "A", "Central");
      storage.station(op, "B", "North");
      storage.line(op, "L", "Express", "#ff0000");
      var p = travel(storage, catalog(storage), home.id(), "HOME");
      assertEquals(Set.of(host.id() + "/OP:A", host.id() + "/OP:B"), p.stations());
      assertEquals(Set.of(host.id() + "/OP:L"), p.lines());
      assertEquals(Set.of(host.id() + "/OP"), p.operators());
      assertEquals(home.id(), p.variants().values().iterator().next().companyId());
    }
  }
}
