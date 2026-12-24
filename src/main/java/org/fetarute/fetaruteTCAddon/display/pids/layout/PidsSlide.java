package org.fetarute.fetaruteTCAddon.display.pids.layout;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.w3c.dom.Element;

/** 轮播副页的有序图层。只声明如何画已有视图，时机与优先级始终由轮播器决定。 */
public record PidsSlide(List<Layer> layers) {
  public PidsSlide {
    layers = List.copyOf(layers);
  }

  public sealed interface Layer permits Part, Cars, Notice, PidsElement {}

  /** 自适应组件继承当前画布、色带、时钟和语言。 */
  public enum Part implements Layer {
    BULLETIN_HEADER,
    BULLETIN_BODY,
    CAMPAIGN_ART,
    CLOCK,
    TRAIN_HEADER,
    LEGEND,
    LINE_BAND
  }

  /** 车头朝向、空位等级及分段来自运行时。分行目的地随车厢行移动。 */
  public record Cars(int y, int inset, int height, int gap, CarLabel label, boolean centerInk)
      implements Layer {
    /** 旧版布局按字体度量居中。 */
    public Cars(int y, int inset, int height, int gap, CarLabel label) {
      this(y, inset, height, gap, label, false);
    }

    /** 紧凑页调整位置时保留原有的标注方式。 */
    public Cars withGeometry(int top, int margin, int carHeight, int spacing) {
      return new Cars(top, margin, carHeight, spacing, label, centerInk);
    }

    public Cars {
      if (label.size() > height
          || y < 0
          || inset < 0
          || gap < 0
          || height < 12
          || height > 64
          || gap > 16
          || inset > 48) {
        throw new IllegalArgumentException("car-list 高度 12–64，间距至多 16，边距至多 48");
      }
    }
  }

  /** 横屏可将图标移到右侧。安全页的标题和说明始终由运行时提供。 */
  public record Notice(boolean right, int titleSize) implements Layer {
    public Notice {
      if (titleSize != 12 && titleSize != 20 && titleSize != 24) {
        throw new IllegalArgumentException("notice 标题字号应为 12、20 或 24");
      }
    }
  }

  private static final Notice DEFAULT_NOTICE = new Notice(false, 24);

  /** 按车头起算的序号与该节空位数。无座车厢保留空心外观，空位数显示横线。 */
  public record CarLabel(int size, PidsElement.Text text) {
    public String resolve(int number, String vacant) {
      return text.resolve(key -> key.equals("car.number") ? Integer.toString(number) : vacant);
    }
  }

  private static CarLabel carLabel(int size, String source) {
    if (size != 10 && size != 12 && size != 20 && size != 24) {
      throw new IllegalArgumentException("车厢字号应为 10、12、20 或 24");
    }
    return new CarLabel(
        size,
        PidsElement.compile(
            source, PidsElement.Align.CENTER, Set.of("car.number", "car.vacant")::contains));
  }

  private static final Cars STANDARD = new Cars(44, 8, 24, 4, carLabel(12, "{car.vacant}"));

  /** 文件名对应一种运行时视图。缺少模板时使用与旧版相同的组件序列。 */
  public enum Kind {
    COURTESY(Set.of("title", "body"), DEFAULT_NOTICE, Part.LINE_BAND),
    PASSING(Set.of("title", "body"), DEFAULT_NOTICE, Part.LINE_BAND),
    BULLETIN(Set.of("title", "label"), Part.BULLETIN_HEADER, Part.BULLETIN_BODY, Part.LINE_BAND),
    CAMPAIGN(Set.of("title", "body"), Part.CAMPAIGN_ART, Part.LINE_BAND, Part.CLOCK),
    VACANCY(
        Set.of("destination", "advice", "many", "some", "few", "minutes", "status", "type"),
        Part.TRAIN_HEADER,
        STANDARD,
        Part.LEGEND,
        Part.LINE_BAND),
    DIVISION(
        Set.of("title", "minutes", "status", "type"), Part.TRAIN_HEADER, STANDARD, Part.LINE_BAND);

    private final Set<String> names;
    private final PidsSlide fallback;

    Kind(Set<String> names, Layer... layers) {
      this.names = names;
      fallback = new PidsSlide(List.of(layers));
    }

    boolean allows(String key) {
      int dot = key.lastIndexOf('.');
      if (dot > 0 && names.contains(key.substring(0, dot))) {
        return key.endsWith(".primary") || key.endsWith(".secondary");
      }
      return switch (this) {
        case BULLETIN -> key.equals("page.number") || key.equals("page.count");
        case CAMPAIGN -> Set.of("clock", "brand", "period").contains(key);
        case VACANCY, DIVISION -> Set.of("line.code", "cars.count", "eta.minutes").contains(key);
        default -> false;
      };
    }
  }

  /** 延迟到枚举常量完成构造，避免从 ZIP 和 YAML 两种入口触发循环初始化。 */
  private static class Defaults {
    private static final Map<Kind, PidsSlide> DEFAULTS =
        Map.copyOf(
            Arrays.stream(Kind.values())
                .collect(java.util.stream.Collectors.toMap(k -> k, k -> k.fallback)));
  }

  static Map<Kind, PidsSlide> defaults() {
    return Defaults.DEFAULTS;
  }

  /** 逐页检查绑定与组件作用域，避免无效副页直到列车临近才报错。 */
  static PidsSlide compile(Kind kind, Element root, PidsStyleSheet sheet) {
    if (!root.getTagName().equals("slide") || root.hasAttributes()) {
      throw new IllegalArgumentException("根元素应为无属性的 slide");
    }
    List<Layer> layers = new ArrayList<>();
    List<Map<String, Object>> elements = new ArrayList<>();
    var compiler = new PidsElementCompiler(sheet, elements, Optional.of(kind));
    Set<String> seen = new HashSet<>();
    for (Element child : PidsStylePack.children(root)) {
      String tag = child.getTagName();
      if (PidsElementCompiler.supports(child)) {
        compiler.add(child);
        for (var entry : elements) {
          layers.add((PidsElement) entry.get("element"));
        }
        elements.clear();
        continue;
      }
      if (!seen.add(tag) || (!tag.equals("car-list") && !PidsStylePack.children(child).isEmpty())) {
        throw new IllegalArgumentException("重复或嵌套组件 " + tag);
      }
      if (tag.equals("car-list") && (kind == Kind.VACANCY || kind == Kind.DIVISION)) {
        layers.add(cars(child, kind, sheet));
      } else if (tag.equals("notice") && (kind == Kind.PASSING || kind == Kind.COURTESY)) {
        var attrs = sheet.properties(child);
        String side = attrs.getOrDefault("icon-side", "left");
        if (!Set.of("left", "right").contains(side)
            || !Set.of("icon-side", "title-size").containsAll(attrs.keySet())) {
          throw new IllegalArgumentException("notice 仅支持 icon-side=left/right 和 title-size");
        }
        layers.add(
            new Notice(
                side.equals("right"), number(attrs, "title-size", DEFAULT_NOTICE.titleSize)));
      } else {
        Part part = Part.valueOf(tag.replace('-', '_').toUpperCase(Locale.ROOT));
        if (!kind.fallback.layers.contains(part)
            || child.hasAttributes()
            || !tag.equals(tag.toLowerCase(Locale.ROOT).replace('_', '-'))) {
          throw new IllegalArgumentException("不支持的组件或属性 " + tag);
        }
        layers.add(part);
      }
    }
    if (layers.isEmpty()) {
      throw new IllegalArgumentException("副页不能为空");
    }
    if (kind == Kind.PASSING
        && (!(layers.get(0) instanceof Notice)
            || layers.size() > 2
            || (layers.size() == 2 && layers.get(1) != Part.LINE_BAND))) {
      throw new IllegalArgumentException("通过页必须保留安全提示 notice，不能覆盖");
    }
    if (kind == Kind.BULLETIN && !layers.contains(Part.BULLETIN_BODY)) {
      throw new IllegalArgumentException("公告需保留 bulletin-body 分页正文");
    }
    if ((kind == Kind.DIVISION || kind == Kind.VACANCY) && !seen.contains("car-list")) {
      throw new IllegalArgumentException("车厢页缺少 car-list");
    }
    return new PidsSlide(layers);
  }

  /** 空位页可指定每节车上的文字。分行页的标注由实际分段和去向决定。 */
  private static Cars cars(Element list, Kind kind, PidsStyleSheet sheet) {
    var attrs = sheet.properties(list);
    boolean centerInk =
        switch (attrs.getOrDefault("center-ink", "false")) {
          case "true" -> true;
          case "false" -> false;
          default -> throw new IllegalArgumentException("center-ink 仅接受 true 或 false");
        };
    if (!Set.of("y", "inset", "height", "gap", "items", "center-ink").containsAll(attrs.keySet())
        || !attrs.getOrDefault("items", "{train.cars}").equals("{train.cars}")) {
      throw new IllegalArgumentException("car-list 属性或集合无效");
    }
    var children = PidsStylePack.children(list);
    CarLabel label = STANDARD.label;
    if (!children.isEmpty()) {
      if (kind != Kind.VACANCY
          || children.size() != 1
          || !children.get(0).getTagName().equals("car")) {
        throw new IllegalArgumentException("仅空位页可提供一个 car 模板");
      }
      var car = children.get(0);
      var props = sheet.properties(car);
      var contents = PidsStylePack.children(car);
      if (!Set.of("color").containsAll(props.keySet())
          || !props.getOrDefault("color", "{car.level.color}").equals("{car.level.color}")
          || contents.size() != 1
          || !contents.get(0).getTagName().equals("text")) {
        throw new IllegalArgumentException("car 保留空位等级颜色且应有一个 text");
      }
      var text = contents.get(0);
      var style = sheet.properties(text);
      if (!Set.of("size").containsAll(style.keySet())
          || text.getElementsByTagName("*").getLength() != 0) {
        throw new IllegalArgumentException("车厢文字仅可设置字号");
      }
      label = carLabel(number(style, "size", 12), text.getTextContent().strip());
    }
    return new Cars(
        number(attrs, "y", STANDARD.y),
        number(attrs, "inset", STANDARD.inset),
        number(attrs, "height", STANDARD.height),
        number(attrs, "gap", STANDARD.gap),
        label,
        centerInk);
  }

  private static int number(Map<String, String> attrs, String key, int fallback) {
    return attrs.containsKey(key) ? PidsStylePack.number(attrs.get(key)) : fallback;
  }

  /** 同一个通用模板必须能放入包内所有采用它的尺寸。 */
  void validate(Kind kind, PidsLayout layout) {
    for (var layer : layers) {
      if (layer instanceof PidsElement e
          && (e.x() + e.width() > layout.width() || e.y() + e.height() > layout.height())) {
        throw new IllegalArgumentException(kind + " 副页组件超出 " + layout.id());
      }
      if (layer instanceof Cars cars
          && cars.y + cars.height + (kind == Kind.DIVISION ? 44 : 5) > layout.height()) {
        throw new IllegalArgumentException(kind + " 车厢图超出 " + layout.id());
      }
    }
  }
}
