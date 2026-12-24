package org.fetarute.fetaruteTCAddon.passport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.gson.Gson;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.fetarute.fetaruteTCAddon.company.api.PlayerIdentityService;
import org.fetarute.fetaruteTCAddon.company.model.IdentityAuthType;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistInspection;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistInspector;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistPlan;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistPlanService;
import org.fetarute.fetaruteTCAddon.storage.TransitTestStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PassportTest {
  private final UUID company = UUID.randomUUID();

  private Passport.Leg leg(String variant, int count) {
    return leg(company, variant, count);
  }

  private Passport.Leg leg(UUID companyId, String variant, int count) {
    return new Passport.Leg(
        "OP:A",
        "OP:B",
        "OP",
        "OP:L",
        companyId,
        Optional.of(variant),
        count,
        40,
        OptionalLong.of(500));
  }

  @Test
  void namesArePublicKeysAreNot(@TempDir Path dir) throws Exception {
    try (var storage = TransitTestStorage.open(dir)) {
      var op = storage.operator(storage.company("FTA"), "OP", "#ff0000");
      var provider = storage.provider();
      var inspector = mock(ConsistInspector.class);
      for (String pattern : java.util.List.of("1SH_A8", "2SH_A8", "internal")) {
        when(inspector.inspect(pattern))
            .thenReturn(
                new ConsistInspection(
                    true, pattern.startsWith("2") ? 16 : 8, 96, Map.of(), OptionalInt.empty()));
      }
      provider
          .consistPlans()
          .save(
              new ConsistPlan(
                  UUID.randomUUID(),
                  op.id(),
                  "plan",
                  "1 1SH_A8 | name=SH A8\n1 2SH_A8 | name=SH A8\n1 internal",
                  Instant.EPOCH,
                  Instant.EPOCH));
      var plans =
          new ConsistPlanService(
              () -> Optional.of(provider),
              inspector,
              () -> new ConfigManager.TrainConfigSettings("metro", Map.of()),
              msg -> {});
      plans.reload();
      assertEquals(Optional.of("SH A8"), plans.passengerName(op.companyId(), "1sh_a8"));
      assertEquals(Optional.of("SH A8"), plans.passengerName(op.companyId(), "2sh_a8"));
      assertEquals(Optional.of(8), plans.passengerCars(op.companyId(), "1sh_a8"));
      assertEquals(Optional.of(16), plans.passengerCars(op.companyId(), "2sh_a8"));
      assertTrue(plans.passengerName(op.companyId(), "internal").isEmpty());
      assertTrue(plans.passengerName(company, "1sh_a8").isEmpty());
      var grouped =
          new AchievementBook(java.util.List.of(), Map.of(), Optional.of(plans))
              .group(
                  Map.of(
                      "1sh_a8", new Passport.Vehicle(1, op.companyId(), "1sh_a8"),
                      "2sh_a8", new Passport.Vehicle(2, op.companyId(), "2sh_a8")));
      assertEquals(1, grouped.size());
      assertEquals(3, grouped.values().iterator().next().rides());
    }
  }

  @Test
  void restartAndRetroactiveAwards(@TempDir Path dir) throws Exception {
    var config = new YamlConfiguration();
    config.load(Path.of("src/main/resources/achievements.yml").toFile());
    var book = AchievementBook.parse(config);
    UUID identity;
    try (var storage = TransitTestStorage.open(dir)) {
      var provider = storage.provider();
      identity =
          new PlayerIdentityService(provider.playerIdentities())
              .getOrCreate(UUID.randomUUID(), Optional.of("Rider"), IdentityAuthType.ONLINE)
              .id();
      var repo = provider.passports();
      var first = repo.settle(identity, Optional.of(leg("a", 1)), book);
      assertEquals(1, first.earned().size());
      assertEquals("first-ride", first.earned().getFirst().id());
      assertTrue(repo.settle(identity, Optional.of(leg("a", 2)), book).earned().isEmpty());
    }
    try (var storage = TransitTestStorage.open(dir)) {
      var repo = storage.provider().passports();
      config.set("achievements.fan.name", "专程体验");
      config.set("achievements.fan.condition.type", "RIDES");
      config.set("achievements.fan.condition.train-model", "A");
      config.set("achievements.fan.condition.target", 1);
      var plans = mock(ConsistPlanService.class);
      when(plans.passengerName(company, "a")).thenReturn(Optional.of("A"));
      var extra = AchievementBook.parse(config).withPlans(Optional.of(plans));
      var result = repo.settle(identity, Optional.empty(), extra);
      assertEquals("fan", result.earned().getFirst().id());
      assertTrue(repo.settle(identity, Optional.empty(), extra).earned().isEmpty());
      var p = result.passport();
      assertEquals(2, p.stops());
      assertEquals(1, p.rides());
      assertEquals(2, p.longest());
      assertEquals(1000, p.meters());
      assertEquals(80, p.seconds());
      assertEquals(2, p.stations().size());
      assertEquals(1, p.models().size());
      assertEquals(1, p.variants().values().iterator().next().rides());
      assertThrows(
          RuntimeException.class, () -> repo.settle(UUID.randomUUID(), Optional.empty(), extra));
    }
  }

  private AchievementBook modelRules(ConsistPlanService plans) throws Exception {
    var yaml = new YamlConfiguration();
    yaml.loadFromString(
        """
        config-version: 2
        achievements:
          twice:
            name: 体验两次 Alpha
            condition: {type: RIDES, train-model: Alpha, target: 2}
          pattern:
            name: 同一编组两次
            condition: {type: RIDES, variant: P, target: 2}
          two-models:
            name: 两种车型
            condition: {type: UNIQUE_MODELS, target: 2}
        """);
    return AchievementBook.parse(yaml).withPlans(Optional.of(plans));
  }

  @Test
  void companyScopedVariantsSurviveLegacyReadAndRegroupByCurrentPublicName() throws Exception {
    var other = UUID.randomUUID();
    var plans = mock(ConsistPlanService.class);
    when(plans.passengerName(company, "p")).thenReturn(Optional.of("Alpha"));
    when(plans.passengerName(other, "p")).thenReturn(Optional.of("Bravo"));
    var book = modelRules(plans);
    var first = Passport.empty().update(Optional.of(leg("p", 1)), book);
    var gson = new Gson();
    var json = gson.toJsonTree(first).getAsJsonObject();
    var variants = json.getAsJsonObject("variants");
    variants.add("p", variants.remove(variants.keySet().iterator().next()));
    var restored = gson.fromJson(json, Passport.class);
    var second = restored.update(Optional.of(leg(other, "p", 1)), book);
    assertEquals(2, second.variants().size());
    assertEquals(2, second.models().size());
    assertTrue(second.models().values().stream().allMatch(v -> v.rides() == 1));
    assertTrue(second.unlocked().contains("two-models"));
    assertTrue(second.unlocked().contains("pattern"));
    assertFalse(second.unlocked().contains("twice"));
    assertEquals(second, gson.fromJson(gson.toJson(second), Passport.class));
    when(plans.passengerName(other, "p")).thenReturn(Optional.of(" ALPHA "));
    var renamed = second.update(Optional.empty(), book);
    assertEquals(2, renamed.variants().size());
    assertEquals(1, renamed.models().size());
    assertTrue(renamed.unlocked().contains("twice"));
    assertTrue(renamed.unlocked().contains("two-models"));
  }

  @Test
  void unnamedPatternCannotMatchOrMergeWithPublicName() throws Exception {
    var plans = mock(ConsistPlanService.class);
    when(plans.passengerName(company, "p")).thenReturn(Optional.of("Alpha"));
    var book = modelRules(plans);
    var p =
        Passport.empty()
            .update(Optional.of(leg("alpha", 1)), book)
            .update(Optional.of(leg("p", 1)), book);
    assertEquals(2, p.models().size());
    assertTrue(p.unlocked().contains("two-models"));
    assertFalse(p.unlocked().contains("twice"));
    assertTrue(p.update(Optional.of(leg("p", 1)), book).unlocked().contains("twice"));
  }

  @Test
  void familiesKeepSeparateVariantsAndRejectInvalidFilters() throws Exception {
    var yaml = new YamlConfiguration();
    yaml.loadFromString(
        """
      config-version: 2
      families:
        A: [a, red]
      achievements:
        fan:
          name: 爱好者
          condition: {type: RIDES, target: 2, train-model: A}
      """);
    var plans = mock(ConsistPlanService.class);
    when(plans.passengerName(company, "a")).thenReturn(Optional.of("A"));
    var book = AchievementBook.parse(yaml).withPlans(Optional.of(plans));
    var p =
        Passport.empty()
            .update(Optional.of(leg("a", 1)), book)
            .update(Optional.of(leg("red", 1)), book);
    assertEquals(2, p.variants().size());
    assertEquals(1, p.models().size());
    assertTrue(p.unlocked().contains("fan"));
    yaml.set("achievements.fan.condition.type", "STOPS");
    assertThrows(IllegalArgumentException.class, () -> AchievementBook.parse(yaml));
  }
}
