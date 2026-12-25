package org.fetarute.fetaruteTCAddon.display.pids.layout;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsTheme;
import org.w3c.dom.Element;

/** 地图组件用的 CSS 子集。元素规则先于类规则，同级按源文件顺序，XML 属性最后覆盖。 */
final class PidsStyleSheet {
  private static final Pattern RULE = Pattern.compile("\\s*(\\.?[a-z][a-z0-9-]*)\\s*\\{([^{}]*)}");
  private final Map<String, Map<String, String>> tags = new HashMap<>();
  private final List<Rule> classes = new ArrayList<>();

  private record Rule(String name, Map<String, String> values) {}

  PidsStyleSheet(String css) {
    String text = css.replaceAll("(?s)/\\*.*?\\*/", "").strip();
    var matcher = RULE.matcher(text);
    int start = 0;
    int rules = 0;
    while (start < text.length()) {
      if (!matcher.region(start, text.length()).lookingAt()) {
        throw new IllegalArgumentException("style.css 无法解析，字符位置 " + start);
      }
      if (++rules > 512) {
        throw new IllegalArgumentException("CSS 最多 512 条规则");
      }
      String key = matcher.group(1);
      Map<String, String> values = new HashMap<>();
      for (String part : matcher.group(2).split(";")) {
        if (part.isBlank()) {
          continue;
        }
        String[] pair = part.split(":", 2);
        if (pair.length != 2 || !pair[0].strip().matches("[a-z][a-z0-9-]*") || pair[1].isBlank()) {
          throw new IllegalArgumentException("无效 CSS 声明 " + part);
        }
        values.put(pair[0].strip(), pair[1].strip());
      }
      if (key.startsWith(".")) {
        classes.add(new Rule(key.substring(1), values));
      } else {
        tags.computeIfAbsent(key, ignored -> new HashMap<>()).putAll(values);
      }
      start = matcher.end();
    }
  }

  /** 按标签和类名合并样式；拼错类名时直接指出，避免悄悄使用默认值。 */
  Map<String, String> properties(Element element) {
    Map<String, String> result = new HashMap<>(tags.getOrDefault(element.getTagName(), Map.of()));
    String names = element.getAttribute("class").strip();
    if (!names.isEmpty()) {
      Set<String> selectors = new HashSet<>(List.of(names.split("\\s+")));
      Set<String> missing = new HashSet<>(selectors);
      for (Rule rule : classes) {
        if (selectors.contains(rule.name())) {
          missing.remove(rule.name());
          result.putAll(rule.values());
        }
      }
      if (!missing.isEmpty()) {
        throw new IllegalArgumentException("未定义的类 " + missing);
      }
    }
    var attrs = element.getAttributes();
    for (int i = 0; i < attrs.getLength(); i++) {
      var attr = attrs.item(i);
      if (!attr.getNodeName().equals("class")) {
        result.put(attr.getNodeName(), attr.getNodeValue());
      }
    }
    return result;
  }

  /** 日夜调色板只在加载时合成，绘制路径无需查 CSS。 */
  PidsTheme theme(
      boolean dark, boolean roundLineBadges, PidsTheme.Timing timing, boolean boardingLineFill) {
    String name = dark ? "dark" : "light";
    PidsTheme base = dark ? PidsTheme.DARK : PidsTheme.LIGHT;
    Map<String, Integer> colors = new HashMap<>();
    for (Rule rule : classes) {
      if (!rule.name().equals(name)) {
        continue;
      }
      rule.values()
          .forEach(
              (key, value) -> {
                if (!value.matches("#[0-9a-fA-F]{6}")) {
                  throw new IllegalArgumentException("颜色需为 #RRGGBB " + value);
                }
                if (!Set.of(
                        "background",
                        "panel",
                        "text",
                        "muted",
                        "outline",
                        "inverse-background",
                        "inverse-text",
                        "inverse-muted",
                        "amber",
                        "red",
                        "info",
                        "green")
                    .contains(key)) {
                  throw new IllegalArgumentException("未知调色板颜色 " + key);
                }
                colors.put(key, Integer.parseInt(value.substring(1), 16));
              });
    }
    return new PidsTheme(
        colors.getOrDefault("background", base.background()),
        colors.getOrDefault("panel", base.panel()),
        colors.getOrDefault("text", base.text()),
        colors.getOrDefault("muted", base.muted()),
        colors.getOrDefault("outline", base.outline()),
        colors.getOrDefault("inverse-background", base.inverseBackground()),
        colors.getOrDefault("inverse-text", base.inverseText()),
        colors.getOrDefault("inverse-muted", base.inverseMuted()),
        colors.getOrDefault("amber", base.amber()),
        colors.getOrDefault("red", base.red()),
        colors.getOrDefault("info", base.info()),
        colors.getOrDefault("green", base.green()),
        roundLineBadges,
        timing,
        boardingLineFill);
  }
}
