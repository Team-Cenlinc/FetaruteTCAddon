package org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 少切原因按枚举名取文案：每个原因都要有文案，否则汇报里回落成英文枚举名。 */
class AutoBlockShortfallLangTest {

  private static final String PREFIX = "command.graph.build.auto-block-shortfall.";

  @ParameterizedTest
  @ValueSource(strings = {"lang/zh_CN.yml", "lang/en_US.yml"})
  void everyReasonHasText(String resource) throws Exception {
    YamlConfiguration lang = new YamlConfiguration();
    try (var reader =
        new InputStreamReader(
            AutoBlockShortfallLangTest.class.getClassLoader().getResourceAsStream(resource),
            StandardCharsets.UTF_8)) {
      lang.load(reader);
    }
    List<String> missing = new ArrayList<>();
    for (String key : List.of("header", "entry", "more", "separator")) {
      if (lang.getString(PREFIX + key) == null) {
        missing.add(key);
      }
    }
    for (AutoBlockShortfall.Reason reason : AutoBlockShortfall.Reason.values()) {
      String key = "reason." + reason.name().toLowerCase(Locale.ROOT);
      if (lang.getString(PREFIX + key) == null) {
        missing.add(key);
      }
    }
    assertEquals(List.of(), missing, resource);
  }
}
