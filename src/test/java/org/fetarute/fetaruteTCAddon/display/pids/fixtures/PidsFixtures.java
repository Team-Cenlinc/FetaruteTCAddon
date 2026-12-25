package org.fetarute.fetaruteTCAddon.display.pids.fixtures;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.fetarute.fetaruteTCAddon.display.pids.PidsSettings;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayout;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayoutParser;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayoutRegistry;

/** 站台屏测试夹具。 */
public final class PidsFixtures {

  private PidsFixtures() {}

  /**
   * 读取并解析内置布局。
   *
   * @throws IllegalStateException 布局有问题（内置布局必须合法）
   */
  public static PidsLayout builtInLayout(String id) {
    String original = PidsLayoutRegistry.MIRRORED.get(id);
    if (original != null) {
      return PidsLayoutRegistry.mirror(id, builtInLayout(original));
    }
    return parse(id, builtInText(id));
  }

  /**
   * 读取内置布局、按 {@code edit} 改写文本后解析，用来模拟用户在内置布局上改出的自定义布局。
   *
   * @throws IllegalStateException 改写后的布局有问题，或改写没有改动任何内容
   */
  public static PidsLayout builtInLayout(String id, UnaryOperator<String> edit) {
    String text = builtInText(id);
    String edited = edit.apply(text);
    if (edited.equals(text)) {
      throw new IllegalStateException("改写没有改动内置布局 " + id);
    }
    return parse(id, edited);
  }

  private static String builtInText(String id) {
    String path = "pids/layouts/" + id + ".yml";
    try (InputStream stream = PidsFixtures.class.getClassLoader().getResourceAsStream(path)) {
      if (stream == null) {
        throw new IllegalStateException("缺少内置布局 " + path);
      }
      return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException ex) {
      throw new IllegalStateException("读取内置布局失败 " + path, ex);
    }
  }

  private static PidsLayout parse(String id, String text) {
    YamlConfiguration yaml = new YamlConfiguration();
    try {
      yaml.loadFromString(text);
    } catch (InvalidConfigurationException ex) {
      throw new IllegalStateException("布局 " + id + " 不是合法的 YAML", ex);
    }
    PidsLayoutParser.Result result = PidsLayoutParser.parse(id, yaml);
    return result
        .layout()
        .orElseThrow(() -> new IllegalStateException(id + " 有问题: " + result.problems()));
  }

  /**
   * 换掉活动时段，其余照旧。内置模板配了当下要办的活动，代码里的默认值不带活动，比较两者时先把时段换成一样的。
   *
   * @param base 原配置
   * @param periods 活动时段
   */
  public static PidsSettings withCampaignPeriods(
      PidsSettings base, Map<String, PidsSettings.CampaignSettings.Period> periods) {
    return new PidsSettings(
        base.configVersion(),
        base.enabled(),
        base.render(),
        base.pages(),
        new PidsSettings.CampaignSettings(base.campaigns().hallSeconds(), periods),
        base.specialServices(),
        base.limits(),
        base.font(),
        base.layout(),
        base.appearance(),
        base.broadcast());
  }
}
