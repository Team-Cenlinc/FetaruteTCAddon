package org.fetarute.fetaruteTCAddon.dispatcher.runtime.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainTagHelper;
import org.junit.jupiter.api.Test;

class TrainConfigResolverTest {

  @Test
  void resolvesFromTagsWhenPresent() {
    TagStore store =
        new TagStore(
            "FTA_TRAIN_TYPE=DMU", "FTA_TRAIN_ACCEL_BPS2=0.55", "FTA_TRAIN_DECEL_BPS2=0.75");
    TrainConfigResolver resolver = new TrainConfigResolver();
    TrainConfig config = resolver.resolve(store.properties(), defaultConfig());

    assertEquals(TrainType.DMU, config.type());
    assertEquals(0.55, config.accelBps2());
    assertEquals(0.75, config.decelBps2());
  }

  /** 旁路和实车共用默认车型、出车模板、用户覆盖与限速规则。 */
  @Test
  void snapshotAgreesWithLiveTags() {
    var resolver = new TrainConfigResolver();
    var config = defaultConfig();
    for (var source : List.of("spawn", "user")) {
      var tags =
          Map.of(
              "FTA_TRAIN_TYPE",
              "DMU",
              "FTA_TRAIN_ACCEL_BPS2",
              "bad",
              "FTA_TRAIN_DECEL_BPS2",
              "0.75",
              "FTA_TRAIN_CONFIG_SOURCE",
              source,
              "FTA_TRAIN_MAX_BPS",
              "18.5");
      var store =
          new TagStore(
              tags.entrySet().stream()
                  .map(e -> e.getKey() + "=" + e.getValue())
                  .toArray(String[]::new));
      var snapshot = resolver.resolveSnapshot(tags, config);
      assertEquals(resolver.resolve(store.properties(), config), snapshot);
      var defaults = config.trainConfigSettings().forType(TrainType.DMU);
      assertEquals(defaults.accelBps2(), snapshot.accelBps2());
      assertEquals(source.equals("spawn") ? defaults.decelBps2() : 0.75, snapshot.decelBps2());
      assertEquals(18.5, snapshot.capped(24));
    }
  }

  @Test
  void writeConfigUpdatesTags() {
    TagStore store = new TagStore();
    TrainConfigResolver resolver = new TrainConfigResolver();
    TrainConfig config = new TrainConfig(TrainType.EMU, 0.8, 1.0);

    resolver.writeConfig(store.properties(), config, Optional.empty(), Optional.of(1.2));

    assertEquals(
        Optional.of("EMU"),
        TrainTagHelper.readTagValue(store.properties(), TrainConfigResolver.TAG_TRAIN_TYPE));
    assertEquals(
        Optional.of("0.8"),
        TrainTagHelper.readTagValue(store.properties(), TrainConfigResolver.TAG_TRAIN_ACCEL_BPS2));
    assertEquals(
        Optional.of("1.2"),
        TrainTagHelper.readTagValue(store.properties(), TrainConfigResolver.TAG_TRAIN_DECEL_BPS2));
    assertTrue(
        TrainTagHelper.readTagValue(store.properties(), TrainConfigResolver.TAG_TRAIN_CONFIG_AT)
            .isPresent());
  }

  @Test
  void readsTheConsistMaxSpeedTag() {
    TrainConfigResolver resolver = new TrainConfigResolver();
    TrainConfig capped =
        resolver.resolve(new TagStore("FTA_TRAIN_MAX_BPS=18.5").properties(), defaultConfig());
    assertEquals(java.util.OptionalDouble.of(18.5), capped.maxSpeedBps());
    assertEquals(18.5, capped.capped(22.0));
    assertEquals(10.0, capped.capped(10.0));

    TrainConfig free = resolver.resolve(new TagStore().properties(), defaultConfig());
    assertTrue(free.maxSpeedBps().isEmpty());
    assertEquals(22.0, free.capped(22.0));
  }

  private static ConfigManager.ConfigView defaultConfig() {
    return new ConfigManager.ConfigView(
        10,
        false,
        "zh_CN",
        new ConfigManager.StorageSettings(
            ConfigManager.StorageBackend.SQLITE,
            new ConfigManager.SqliteSettings("data/fetarute.sqlite"),
            Optional.empty(),
            new ConfigManager.PoolSettings(5, 30000, 600000, 1800000)),
        new ConfigManager.GraphSettings(8.0, 6, 2),
        new ConfigManager.AutoStationSettings("BLOCK_NOTE_BLOCK_BELL", 1.0f, 1.2f),
        new ConfigManager.RuntimeSettings(
            10,
            10,
            2,
            1,
            1,
            3,
            4.0,
            6.0,
            3.5,
            true,
            SpeedCurveType.PHYSICS,
            1.0,
            0.0,
            0.2,
            60,
            true,
            true,
            2.0,
            8.0,
            0.15,
            1.0,
            1.0,
            3,
            true,
            10,
            Optional.empty(),
            false,
            10,
            Optional.empty(),
            false,
            10,
            Optional.empty()),
        new ConfigManager.SpawnSettings(false, 20, 200, 1, 5, 5, 40, 10, 2.0),
        new ConfigManager.TrainConfigSettings(
            "emu",
            Map.of(
                TrainType.EMU, new ConfigManager.TrainTypeSettings(0.8, 1.0),
                TrainType.DMU, new ConfigManager.TrainTypeSettings(0.7, 0.9),
                TrainType.DIESEL_PUSH_PULL, new ConfigManager.TrainTypeSettings(0.6, 0.8),
                TrainType.ELECTRIC_LOCO, new ConfigManager.TrainTypeSettings(0.9, 1.1))),
        new ConfigManager.ReclaimSettings(false, 3600L, 100, 60L),
        ConfigManager.HealthSettings.defaults());
  }

  private static final class TagStore {
    private final TrainProperties properties;
    private final List<String> tags;

    private TagStore(String... initial) {
      this.tags = new ArrayList<>(Arrays.asList(initial));
      this.properties = mock(TrainProperties.class);
      when(properties.hasTags()).thenAnswer(inv -> !tags.isEmpty());
      when(properties.getTags()).thenAnswer(inv -> List.copyOf(tags));
      doAnswer(
              inv -> {
                tags.addAll(extractTags(inv.getArgument(0)));
                return null;
              })
          .when(properties)
          .addTags(any(String[].class));
      doAnswer(
              inv -> {
                tags.removeAll(extractTags(inv.getArgument(0)));
                return null;
              })
          .when(properties)
          .removeTags(any(String[].class));
    }

    private TrainProperties properties() {
      return properties;
    }

    private static List<String> extractTags(Object arg) {
      if (arg == null) {
        return List.of();
      }
      if (arg instanceof String[] values) {
        return Arrays.asList(values);
      }
      if (arg instanceof String value) {
        return List.of(value);
      }
      return List.of();
    }
  }
}
