package org.fetarute.fetaruteTCAddon.inspector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class InspectorConfigTest {

  @Test
  void depotSelectorMatchesDepotOrSingleTrack() {
    YamlConfiguration yaml = new YamlConfiguration();
    yaml.set("depots", List.of("SURC:D:LWN", "SURC:D:OFL:1"));
    InspectorConfig config = InspectorConfig.from(yaml, message -> {});

    assertTrue(config.accepts("SURC:D:LWN:2"));
    assertTrue(config.accepts("surc:d:lwn:6"));
    assertTrue(config.accepts("SURC:D:OFL:1"));
    assertFalse(config.accepts("SURC:D:OFL:2"));
    assertFalse(config.accepts("SURC:D:LWNX:1"));
    assertFalse(config.accepts("SURC:D:HHU:3"));
    assertFalse(InspectorConfig.defaults().accepts("SURC:D:LWN:2"), "默认不开任何车库");
  }

  @Test
  void pointsFollowTheAvailableTime() {
    InspectorConfig config = InspectorConfig.defaults();
    assertEquals(8, config.pointsFor(240));
    assertEquals(8, config.pointsFor(96));
    assertEquals(4, config.pointsFor(50));
    assertEquals(3, config.pointsFor(36));
    assertEquals(0, config.pointsFor(35));
    assertEquals(0, config.pointsFor(-5));
  }

  @Test
  void soundLayersParseAndRejectTypos() {
    assertEquals(
        new InspectorConfig.SoundLayer("block.chain.hit", 1.0f, 0.8f, 2),
        InspectorConfig.SoundLayer.parse("block.chain.hit 1.0 0.8 2"));
    assertEquals(
        new InspectorConfig.SoundLayer("block.anvil.land", 0.25f, 2.0f, 0),
        InspectorConfig.SoundLayer.parse("  BLOCK.ANVIL.LAND   0.25 2.0 "));
    assertNull(InspectorConfig.SoundLayer.parse("block.anvil.land"));
    assertNull(InspectorConfig.SoundLayer.parse("block.anvil.land loud 2.0"));
    assertNull(InspectorConfig.SoundLayer.parse("block.anvil.land 0.2 0"));
    assertNull(InspectorConfig.SoundLayer.parse(null));
  }

  @Test
  void badSoundKeepsTheDefaultAndWarns() {
    YamlConfiguration yaml = new YamlConfiguration();
    yaml.set("knock-sounds.loose", List.of("block.chain.hit nope 1"));
    yaml.set("knock-sounds.normal", List.of("block.bell.use 1 1"));
    List<String> warnings = new ArrayList<>();
    InspectorConfig config = InspectorConfig.from(yaml, warnings::add);

    assertEquals(1, warnings.size());
    assertEquals(2, config.knockSounds().get(KnockSound.LOOSE).size());
    assertEquals("block.bell.use", config.knockSounds().get(KnockSound.NORMAL).get(0).sound());
    assertEquals(2, config.knockSounds().get(KnockSound.DAMAGED).size());
  }

  @Test
  void defaultsMatchTheTemplate() throws Exception {
    try (var in = getClass().getClassLoader().getResourceAsStream("config.yml");
        var reader = new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8)) {
      YamlConfiguration yaml = YamlConfiguration.loadConfiguration(reader);
      List<String> warnings = new ArrayList<>();
      InspectorConfig parsed =
          InspectorConfig.from(yaml.getConfigurationSection("inspector"), warnings::add);
      assertTrue(warnings.isEmpty());
      assertEquals(InspectorConfig.defaults(), parsed);
    }
  }
}
