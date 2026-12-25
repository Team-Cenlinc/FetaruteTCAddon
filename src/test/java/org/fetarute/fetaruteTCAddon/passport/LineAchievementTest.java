package org.fetarute.fetaruteTCAddon.passport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.fetarute.fetaruteTCAddon.company.model.RoutePatternType;
import org.fetarute.fetaruteTCAddon.utils.ConfigUpdater;
import org.fetarute.fetaruteTCAddon.utils.LoggerManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 按发站线路去重，既能收单线首乘章，也能收指定线网的联章。 */
class LineAchievementTest {
  private final UUID company = UUID.randomUUID();

  private Passport travel(Passport p, String line, AchievementBook rules) {
    String operator = line.split(":")[0];
    var leg =
        new Passport.Leg(
            operator + ":A",
            operator + ":B",
            operator,
            line,
            RoutePatternType.LOCAL,
            company,
            Optional.empty(),
            "local",
            UUID.randomUUID(),
            1,
            30,
            OptionalLong.of(100));
    return p.update(Optional.of(leg), rules);
  }

  @Test
  void versionTwoUpgradesWithPortableGoalsAndReconcilesHistory(@TempDir Path dir) throws Exception {
    String original =
        """
        config-version: 2
        achievements:
          first-ride:
            name: 首次乘车
            condition: {type: STOPS, target: 2}
        """;
    Path file = dir.resolve("achievements.yml");
    Files.writeString(file, original);
    var book =
        ConfigUpdater.forFile(
                dir.toFile(),
                "achievements.yml",
                () -> getClass().getResourceAsStream("/achievements.yml"),
                new LoggerManager(Logger.getAnonymousLogger()))
            .loadCatalog(
                "achievements",
                AchievementBook.VERSION,
                AchievementBook::migrateRoles,
                AchievementBook::parse);
    assertEquals(40, book.rules().size());
    assertTrue(book.rules().stream().allMatch(r -> r.lines().isEmpty()));
    assertEquals(original, Files.readString(dir.resolve("achievements.yml.bak")));
    var empty = new AchievementBook(java.util.List.of(), java.util.Map.of());
    var one = travel(Passport.empty(), "OP:A", empty).update(Optional.empty(), book);
    assertTrue(one.unlocked().isEmpty());
    var again = travel(one, "OP:A", book);
    assertEquals(Set.of("first-ride"), again.unlocked());
    var two = travel(again, "OP:B", book);
    assertFalse(two.unlocked().contains("line-hopper"));
    var three = travel(two, "OTHER:A", empty);
    assertTrue(three.update(Optional.empty(), book).unlocked().contains("line-hopper"));
  }

  @Test
  void specificNetworkIgnoresOtherOperatorsAndRepeatRides() throws Exception {
    var book = condition("type: UNIQUE_LINES, lines: ['op:a', 'OP:B'], target: 2");
    var data = travel(Passport.empty(), "OTHER:B", book);
    data = travel(data, "OP:A", book);
    data = travel(data, "OP:A", book);
    assertEquals(1, book.rules().getFirst().progress(data));
    assertTrue(data.unlocked().isEmpty());
    assertEquals(Set.of("badge"), travel(data, "OP:B", book).unlocked());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "type: UNIQUE_PATTERNS, target: 6",
        "type: UNIQUE_PATTERNS, service-pattern: RAPID, target: 1",
        "type: RIDES, service-pattern: unknown, target: 1",
        "type: RIDES, service-pattern: RAPID, variant: a, target: 1",
        "type: RIDES, service-pattern: RAPID, train-model: a, target: 1",
        "type: UNIQUE_LINES, lines: [], target: 1",
        "type: UNIQUE_LINES, lines: ['OP:A'], target: 2",
        "type: UNIQUE_LINES, lines: ['OP:A','op:a'], target: 1",
        "type: UNIQUE_LINES, lines: ['OP:'], target: 1",
        "type: UNIQUE_LINES, lines: ['OP:L:R'], target: 1",
        "type: UNIQUE_LINES, lines: [true], target: 1",
        "type: UNIQUE_LINES, lines: 'OP:A', target: 1",
        "type: RIDES, lines: ['OP:A'], target: 1"
      })
  void invalidFiltersAreRejected(String config) {
    assertThrows(IllegalArgumentException.class, () -> condition(config));
  }

  private AchievementBook condition(String config) throws Exception {
    var yaml = new YamlConfiguration();
    yaml.loadFromString(
        "config-version: 6\nachievements:\n  badge:\n    name: 线路联章\n    condition: {"
            + config
            + "}\n");
    return AchievementBook.parse(yaml);
  }
}
