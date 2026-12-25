package org.fetarute.fetaruteTCAddon.passport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.fetarute.fetaruteTCAddon.company.api.PlayerIdentityService;
import org.fetarute.fetaruteTCAddon.company.model.IdentityAuthType;
import org.fetarute.fetaruteTCAddon.company.model.RoutePatternType;
import org.fetarute.fetaruteTCAddon.drive.crew.InspectorRecordCodec;
import org.fetarute.fetaruteTCAddon.drive.crew.InspectorScore;
import org.fetarute.fetaruteTCAddon.drive.crew.InspectorShift;
import org.fetarute.fetaruteTCAddon.drive.crew.SignallerRecordCodec;
import org.fetarute.fetaruteTCAddon.drive.crew.SignallerScore;
import org.fetarute.fetaruteTCAddon.drive.crew.SignallerShift;
import org.fetarute.fetaruteTCAddon.drive.crew.StationMasterRecordCodec;
import org.fetarute.fetaruteTCAddon.drive.crew.StationMasterScore;
import org.fetarute.fetaruteTCAddon.drive.crew.StationMasterShift;
import org.fetarute.fetaruteTCAddon.drive.driver.record.DriveTaskRecord;
import org.fetarute.fetaruteTCAddon.storage.TransitTestStorage;
import org.fetarute.fetaruteTCAddon.utils.ConfigUpdater;
import org.fetarute.fetaruteTCAddon.utils.LoggerManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CareerProgressTest {
  private static final Path TEMPLATE = Path.of("src/main/resources/achievements.yml");
  private final UUID player = UUID.randomUUID();
  private final Instant end = Instant.parse("2026-10-12T08:00:00Z");

  @Test
  void upgradesInlineConditionsWithoutOverwritingCustomRules(@TempDir Path dir) throws Exception {
    String yaml = Files.readString(TEMPLATE);
    var file = dir.resolve("achievements.yml");
    Files.writeString(
        file,
        yaml.substring(0, yaml.indexOf("  driver-first:"))
                .replace("config-version: 6", "config-version: 1")
                .replace("初次启程", "我的首程")
            + """
          local:
            name: 本地成就
            condition: {type: RIDES, target: 2}
        """);
    loadCatalog(dir);
    var config = new YamlConfiguration();
    config.load(file.toFile());
    var book = AchievementBook.parse(config);
    assertEquals("我的首程", config.getString("achievements.first-ride.name"));
    assertEquals(2, config.getInt("achievements.local.condition.target"));
    assertEquals(22, book.rules().stream().filter(r -> r.metric().career()).count());
    assertEquals(41, book.rules().size());
  }

  @ParameterizedTest
  @ValueSource(ints = {4, 5})
  void migrateBuiltInRolesWithoutResettingCustomSettings(int version, @TempDir Path dir)
      throws Exception {
    var file = dir.resolve("achievements.yml");
    var yaml = new YamlConfiguration();
    yaml.load(TEMPLATE.toFile());
    yaml.set("config-version", version);
    yaml.set("achievements.all-roles.condition.target", 4);
    yaml.set("achievements.all-roles.hidden", true);
    yaml.set(
        "achievements.all-roles.description",
        version == 4 ? "司机、车掌、信号员和站长各完成至少一次有效作业" : "在任意四个岗位各完成至少一次有效作业");
    if (version == 4) {
      yaml.set("achievements.five-roles", null);
    } else {
      yaml.set("achievements.five-roles.name", "全岗通");
    }
    yaml.save(file.toFile());
    loadCatalog(dir);
    yaml.load(file.toFile());
    assertTrue(yaml.getBoolean("achievements.all-roles.hidden"));
    assertEquals(3, yaml.getInt("achievements.all-roles.condition.target"));
    assertEquals("全岗专家", yaml.getString("achievements.five-roles.name"));
    assertEquals(5, yaml.getInt("achievements.five-roles.condition.target"));
    yaml.set("config-version", version);
    yaml.set("achievements.all-roles.condition.target", 2);
    yaml.set("achievements.five-roles.name", "自定义称号");
    yaml.save(file.toFile());
    loadCatalog(dir);
    yaml.load(file.toFile());
    assertEquals(2, yaml.getInt("achievements.all-roles.condition.target"));
    assertEquals("自定义称号", yaml.getString("achievements.five-roles.name"));
  }

  private AchievementBook loadCatalog(Path dir) throws Exception {
    return ConfigUpdater.forFile(
            dir.toFile(),
            "achievements.yml",
            () -> CareerProgressTest.class.getResourceAsStream("/achievements.yml"),
            new LoggerManager(Logger.getAnonymousLogger()))
        .loadCatalog(
            "achievements",
            AchievementBook.VERSION,
            AchievementBook::migrateRoles,
            AchievementBook::parse);
  }

  @Test
  void migrationPreservesFourSpaceIndentationContentAndQuotedScalars(@TempDir Path dir)
      throws Exception {
    var file = dir.resolve("achievements.yml");
    String original =
        """
        config-version: 1
        families:
            base: [base, red]
        achievements:
            local:
                name: '[旅客] 初次启程'
                description: '第 1 站 #1'
                condition: {type: STOPS, target: 3}
            driver-first:
                enabled: false
        """;
    Files.writeString(file, original);
    var book = loadCatalog(dir);
    assertEquals(original, Files.readString(dir.resolve("achievements.yml.bak")));
    assertEquals(40, book.rules().size());
    assertEquals("base", book.families().get("red"));
    var local = book.rules().getFirst();
    assertEquals("local", local.id());
    assertEquals("[旅客] 初次启程", local.name());
    assertEquals("第 1 站 #1", local.description());
    assertEquals(3, local.target());
    assertFalse(book.rules().stream().anyMatch(r -> r.id().equals("driver-first")));
    assertEquals(book, loadCatalog(dir));
    assertEquals(original, Files.readString(dir.resolve("achievements.yml.bak")));
  }

  @Test
  void invalidUpgradeDoesNotReplaceFileOrBackup(@TempDir Path dir) throws Exception {
    var file = dir.resolve("achievements.yml");
    String invalid =
        """
        config-version: 1
        achievements:
          local:
            name: 无效条件
            condition: {type: DRIVER_TRIPS, target: 0}
        """;
    Files.writeString(file, invalid);
    assertThrows(IllegalArgumentException.class, () -> loadCatalog(dir));
    assertEquals(invalid, Files.readString(file));
    assertFalse(Files.exists(dir.resolve("achievements.yml.bak")));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "enabled: 'false'",
        "hidden: 'true'",
        "train-model: SH A8",
        "variant: SH_A8",
        "enabeld: false"
      })
  void invalidFlagsOrMisplacedFilterCannotReplaceCatalog(String field, @TempDir Path dir)
      throws Exception {
    var file = dir.resolve("achievements.yml");
    String original =
        """
        config-version: 1
        achievements:
          fan:
            name: 列车爱好者
            FIELD
            condition: {type: RIDES, target: 1}
        """
            .replace("FIELD", field);
    Files.writeString(file, original);
    assertThrows(IllegalArgumentException.class, () -> loadCatalog(dir));
    assertEquals(original, Files.readString(file));
    assertFalse(Files.exists(dir.resolve("achievements.yml.bak")));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "config-version: '4'",
        "families: [a, b]",
        "families: {a: red}",
        "families: {a: [true]}",
        "achievements.fan.condition.variant: true",
        "achievements.fan.condition.train-model: [A]"
      })
  void malformedTypesAreRejected(String input) throws Exception {
    var yaml = new YamlConfiguration();
    yaml.loadFromString(
        "config-version: 6\nachievements: {fan: {name: A, condition: {type: RIDES, target: 1}}}");
    var patch = new YamlConfiguration();
    patch.loadFromString(input);
    String key = input.substring(0, input.indexOf(':'));
    yaml.set(key, patch.get(key));
    assertThrows(IllegalArgumentException.class, () -> AchievementBook.parse(yaml));
  }

  @Test
  void firstCreationAndSameVersionCustomCatalog(@TempDir Path dir) throws Exception {
    assertEquals(40, loadCatalog(dir).rules().size());
    var file = dir.resolve("achievements.yml");
    assertEquals(Files.readString(TEMPLATE), Files.readString(file));
    String custom = "config-version: 6\nachievements: {}\n";
    Files.writeString(file, custom);
    assertTrue(loadCatalog(dir).rules().isEmpty());
    assertEquals(custom, Files.readString(file));
  }

  @Test
  void oldPassportRetainsPassengerProgress() {
    var gson = new Gson();
    var json = gson.toJsonTree(Passport.empty()).getAsJsonObject();
    json.remove("patterns");
    json.remove("career");
    json.remove("cursors");
    json.addProperty("stops", 51);
    Passport restored = gson.fromJson(json, Passport.class);
    assertEquals(51, restored.stops());
    assertTrue(restored.patterns().isEmpty());
    assertEquals(CareerProgress.EMPTY, restored.career());
  }

  @Test
  void inspectorQuizDoesNotCountAsCompletedInspection() {
    var quiz =
        CareerProgress.EMPTY.include(
            "INSPECTOR",
            "QUIT",
            "S",
            "{\"quizRight\":30,\"incomplete\":1,\"protectionTimeouts\":1}");
    assertEquals(0, quiz.roles());
    assertEquals(30, quiz.inspectorQuizRight());
    var old = quiz.include("INSPECTOR", "QUIT", "A", "{\"trains\":1}");
    assertEquals(1, old.roles());
    assertEquals(30, old.inspectorQuizRight());
  }

  @Test
  void automatedWorkAndUnfinishedTasksDoNotUnlockRoles() {
    var progress =
        CareerProgress.EMPTY
            .include("MANUAL", "ABANDONED", "S", "{}")
            .include("GUARD", "FAILED", "S", "{}")
            .include("OTHER", "COMPLETED", "S", "{}")
            .include(
                "SIGNALLER",
                "OFF_DUTY",
                "S",
                "{\"trainsHandled\":5,\"autoRouted\":2,\"autoPassed\":3}")
            .include("STATION_MASTER", "OFF_DUTY", "S", "{\"autoSignals\":9}");
    assertEquals(CareerProgress.EMPTY, progress);
  }

  @Test
  void creditsOnceAcrossReopenAndRecordRetention(@TempDir Path dir) throws Exception {
    var yaml = new YamlConfiguration();
    yaml.load(TEMPLATE.toFile());
    var book = AchievementBook.parse(yaml);
    UUID identity;
    try (var storage = TransitTestStorage.open(dir)) {
      var provider = storage.provider();
      identity =
          new PlayerIdentityService(provider.playerIdentities())
              .ensureIdentity(player, Optional.of("Player"), IdentityAuthType.ONLINE)
              .id();
      var records = provider.driveTaskRecords();
      records.save(trip("MANUAL", "COMPLETED", "S"));
      records.save(trip("ATO", "COMPLETED", "A"));
      records.save(trip("MANUAL", "FAILED", "S"));
      records.save(trip("GUARD", "COMPLETED", "S"));
      records.save(trip("GUARD", "INTERRUPTED", "S"));
      var repo = provider.passports();
      var two = repo.settle(identity, Optional.empty(), book);
      assertFalse(two.passport().unlocked().contains("all-roles"));
      var signals =
          new SignallerShift(
              player,
              "Player",
              "OP",
              "Z",
              end.minusSeconds(60),
              end,
              SignallerShift.Counts.builder()
                  .trainsHandled(8)
                  .autoRouted(2)
                  .autoPassed(3)
                  .preRouted(2)
                  .build(),
              SignallerShift.EndReason.OFF_DUTY);
      records.save(
          SignallerRecordCodec.record(
              UUID.randomUUID(),
              "test",
              signals,
              SignallerScore.evaluate(signals),
              ZoneOffset.UTC));
      var three = repo.settle(identity, Optional.empty(), book);
      assertTrue(three.passport().unlocked().contains("all-roles"));
      assertFalse(three.passport().unlocked().contains("five-roles"));
      var station =
          new StationMasterShift(
              player,
              "Player",
              "OP",
              "A",
              end.minusSeconds(60),
              end,
              new StationMasterShift.Counts(4, 3, 0, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, 0),
              StationMasterShift.EndReason.QUIT,
              false,
              false);
      records.save(
          StationMasterRecordCodec.record(
              UUID.randomUUID(),
              "test",
              station,
              StationMasterScore.evaluate(station),
              ZoneOffset.UTC));
      var four = repo.settle(identity, Optional.empty(), book);
      assertFalse(four.passport().unlocked().contains("five-roles"));
      var inspector =
          new InspectorShift(
              player,
              "Player",
              "OP:D:YARD",
              end.minusSeconds(60),
              end,
              new InspectorShift.Counts(10, 100, 0, 0, 0, 0, 1, 0, 1, 0, 0, 0, 0, 30),
              InspectorShift.EndReason.OFF_DUTY);
      records.save(
          InspectorRecordCodec.record(
              UUID.randomUUID(),
              "test",
              inspector,
              InspectorScore.evaluate(inspector),
              ZoneOffset.UTC));
      var result = repo.settle(identity, Optional.empty(), book);
      assertEquals(new CareerProgress(2, 1, 1, 1, 3, 2, 4, 2, 10, 30), result.passport().career());
      assertEquals(4, result.earned().size());
      assertEquals(9, result.passport().unlocked().size());
      assertTrue(
          result
              .passport()
              .unlocked()
              .containsAll(
                  java.util.List.of(
                      "five-roles", "inspector-first", "inspector-ten", "inspector-quiz")));
      assertTrue(result.passport().unlocked().contains("all-roles"));
      assertEquals(0, result.passport().rides());
      assertTrue(repo.settle(identity, Optional.empty(), book).earned().isEmpty());
      var other =
          provider.playerIdentities().listAll().stream()
              .filter(p -> !p.id().equals(identity))
              .findFirst()
              .orElseThrow();
      assertEquals(
          CareerProgress.EMPTY,
          repo.settle(other.id(), Optional.empty(), book).passport().career());
    }
    try (var storage = TransitTestStorage.open(dir)) {
      var repo = storage.provider().passports();
      assertTrue(repo.settle(identity, Optional.empty(), book).earned().isEmpty());
      var records = storage.provider().driveTaskRecords();
      assertEquals(8, records.deleteFinishedBefore(end.plusSeconds(1)));
      records.save(trip("MANUAL", "COMPLETED", "S"));
      var result = repo.settle(identity, Optional.empty(), book);
      assertEquals(3, result.passport().career().driverTrips());
      assertEquals(2, result.passport().career().driverS());
      assertTrue(result.earned().isEmpty());
      var leg =
          new Passport.Leg(
              "OP:A",
              "OP:B",
              "OP",
              "OP:L",
              RoutePatternType.LOCAL,
              UUID.randomUUID(),
              Optional.empty(),
              "test",
              UUID.randomUUID(),
              1,
              60,
              OptionalLong.empty());
      var passenger = repo.settle(identity, Optional.of(leg), book);
      assertEquals(result.passport().career(), passenger.passport().career());
      assertFalse(passenger.earned().isEmpty());
    }
  }

  private DriveTaskRecord trip(String mode, String state, String grade) {
    return new DriveTaskRecord(
        UUID.randomUUID(),
        "test",
        player,
        "Player",
        UUID.randomUUID(),
        "001",
        LocalDate.of(2026, 10, 12),
        "R",
        "T",
        mode,
        state,
        90,
        grade,
        end.minusSeconds(60),
        end,
        "{}");
  }
}
