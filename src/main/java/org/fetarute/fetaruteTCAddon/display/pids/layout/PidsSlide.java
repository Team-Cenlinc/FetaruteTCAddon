package org.fetarute.fetaruteTCAddon.display.pids.layout;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsFonts;
import org.w3c.dom.Element;

/** 轮播副页的有序图层。只声明如何画已有视图，时机与优先级始终由轮播器决定。 */
public record PidsSlide(List<Layer> layers, Variant variant) {
  /** 副页整体排版方式。点阵页的文字与图形共用两像素灯距。 */
  public enum Variant {
    STANDARD,
    ROUND,
    MATRIX
  }

  public boolean round() {
    return variant == Variant.ROUND;
  }

  public boolean matrix() {
    return variant == Variant.MATRIX;
  }

  /** 兼容仅在副页启用灯阵的旧样式，主页仍可使用连续像素。 */
  public int dotPitch() {
    return matrix() ? 2 : 1;
  }

  /** 兼容原有的圆标开关。 */
  public PidsSlide(List<Layer> layers, boolean round) {
    this(layers, round ? Variant.ROUND : Variant.STANDARD);
  }

  /** 未指定变体的样式包保留原有方形组件。 */
  public PidsSlide(List<Layer> layers) {
    this(layers, false);
  }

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

  /**
   * 车头朝向、空位等级及分段来自运行时。分行目的地随车厢行移动。
   *
   * @param color 分行实心段和轮廓的颜色，默认跟随色牌。空位页始终按余座分级。
   * @param outline 空位页以等级色点亮轮廓、底边和余座数，省略时保留实心反白
   * @param dotPitch 车厢灯点中心距，1 为连续像素，2 为与屏幕原点对齐的隔点灯阵
   * @param centerInk 按实际笔画居中车内数字与分段去向，省略时沿用字体排版宽度
   */
  public record Cars(
      int y,
      int inset,
      int height,
      int gap,
      CarLabel label,
      String color,
      boolean centerInk,
      int dotPitch,
      boolean outline)
      implements Layer {
    /** 旧样式省略颜色及对齐设置时沿用原有显示方式。 */
    public Cars(int y, int inset, int height, int gap, CarLabel label) {
      this(y, inset, height, gap, label, "{train.badge.color}", false, 1, false);
    }

    /** 紧凑页只重排车厢位置和尺寸，保留样式包中的车色和标注方式。 */
    public Cars withGeometry(int top, int margin, int carHeight, int spacing) {
      return new Cars(top, margin, carHeight, spacing, label, color, centerInk, dotPitch, outline);
    }

    public Cars {
      if (dotPitch != 1 && dotPitch != 2) {
        throw new IllegalArgumentException("车厢 dot-pitch 仅接受 1 或 2");
      }
      if (!PidsElementCompiler.isBadgeColor(color) && !PidsElementCompiler.isPaletteColor(color)) {
        throw new IllegalArgumentException("未知分行车厢颜色 " + color);
      }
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
      if (titleSize != 10 && titleSize != 12 && titleSize != 20 && titleSize != 24) {
        throw new IllegalArgumentException("notice 标题字号应为 10、12、20 或 24");
      }
    }
  }

  private static final Notice DEFAULT_NOTICE = new Notice(false, 24);

  /**
   * 按车头起算的序号与该节空位数。无座车厢保留空心外观，空位数显示横线。
   *
   * @param uniform 按最宽的标注统一缩小整列字号，避免长编组中同排数字大小不同
   */
  public record CarLabel(int size, PidsElement.Text text, boolean uniform) {
    /** 默认只在当前车厢放不下文字时缩小，兼容已有模板。 */
    public CarLabel(int size, PidsElement.Text text) {
      this(size, text, false);
    }

    public String resolve(int number, String vacant) {
      return text.resolve(key -> key.equals("car.number") ? Integer.toString(number) : vacant);
    }
  }

  private static CarLabel carLabel(int size, String source, boolean uniform) {
    if (size != 10 && size != 12 && size != 20 && size != 24) {
      throw new IllegalArgumentException("车厢字号应为 10、12、20 或 24");
    }
    return new CarLabel(
        size,
        PidsElement.compile(
            source, PidsElement.Align.CENTER, Set.of("car.number", "car.vacant")::contains),
        uniform);
  }

  private static final Cars STANDARD = new Cars(44, 8, 24, 4, carLabel(12, "{car.vacant}", false));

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

  /** 旧版 matrix 模板以地图像素标注尺寸。只在读包时换算一次，运行中的布局统一以灯为单位。 */
  PidsSlide matrixFallback() {
    return new PidsSlide(layers.stream().map(PidsSlide::toCells).toList(), Variant.MATRIX);
  }

  private static Layer toCells(Layer layer) {
    if (layer instanceof PidsElement e) {
      int h = e.text().isPresent() ? logicalFont(e.height()) : cells(e.height());
      var text = e.text().map(t -> t.withOverflow(logicalFont(t.minimum()), t.wordOverflow()));
      return new PidsElement(
          cells(e.x()),
          cells(e.y()),
          cells(e.width()),
          h,
          e.index(),
          e.condition(),
          e.color(),
          text,
          e.arrivalFill(),
          e.content());
    }
    if (layer instanceof Cars c) {
      var label = new CarLabel(logicalFont(c.label.size()), c.label.text(), c.label.uniform());
      return new Cars(
          cells(c.y),
          cells(c.inset),
          Math.max(12, c.height / 2),
          cells(c.gap),
          label,
          c.color,
          c.centerInk,
          1,
          c.outline);
    }
    if (layer instanceof Notice n) {
      return new Notice(n.right, logicalFont(n.titleSize));
    }
    return layer;
  }

  private static int cells(int px) {
    return (px + 1) / 2;
  }

  private static int logicalFont(int px) {
    int size = px / 2;
    while (size > 10 && !PidsFonts.supports(size)) {
      size--;
    }
    return Math.max(10, size);
  }

  /** 逐页检查绑定与组件作用域，避免无效副页直到列车临近才报错。 */
  static PidsSlide compile(Kind kind, Element root, PidsStyleSheet sheet, int pitch) {
    Variant variant =
        switch (root.getAttribute("variant")) {
          case "" -> Variant.STANDARD;
          case "round" -> Variant.ROUND;
          case "matrix" -> Variant.MATRIX;
          default -> throw new IllegalArgumentException("未知副页变体");
        };
    if (!root.getTagName().equals("slide")
        || root.getAttributes().getLength() != (variant == Variant.STANDARD ? 0 : 1)) {
      throw new IllegalArgumentException("根元素应为 slide，仅可选用 variant=round 或 matrix");
    }
    if (pitch == 2) {
      if (variant == Variant.ROUND) {
        throw new IllegalArgumentException("整屏灯阵不能使用 round 副页");
      }
      variant = Variant.MATRIX;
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
        layers.add(cars(child, kind, sheet, variant, pitch));
      } else if (tag.equals("notice") && (kind == Kind.PASSING || kind == Kind.COURTESY)) {
        var attrs = sheet.properties(child);
        String side = attrs.getOrDefault("icon-side", "left");
        if (!Set.of("left", "right").contains(side)
            || !Set.of("icon-side", "title-size").containsAll(attrs.keySet())) {
          throw new IllegalArgumentException("notice 仅支持 icon-side=left/right 和 title-size");
        }
        layers.add(
            new Notice(
                side.equals("right"),
                number(attrs, "title-size", DEFAULT_NOTICE.titleSize / pitch)));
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
    var slide = new PidsSlide(layers, variant);
    return pitch == 1 && slide.matrix() ? slide.matrixFallback() : slide;
  }

  /** 空位页可指定每节车上的文字。分行页的标注由实际分段和去向决定。 */
  private static Cars cars(
      Element list, Kind kind, PidsStyleSheet sheet, Variant variant, int canvasPitch) {
    var attrs = sheet.properties(list);
    int pitch = number(attrs, "dot-pitch", variant == Variant.MATRIX ? 2 : STANDARD.dotPitch);
    if (variant == Variant.MATRIX && pitch != 2) {
      throw new IllegalArgumentException("点阵副页的车厢灯距必须为 2");
    }
    // 局部灯距以画布格为单位，整屏灯阵在输出时统一展开。
    pitch /= canvasPitch;
    String color = attrs.getOrDefault("color", STANDARD.color);
    if (kind != Kind.DIVISION && attrs.containsKey("color")) {
      throw new IllegalArgumentException("仅分行页允许指定 car-list 颜色");
    }
    if (kind != Kind.VACANCY && attrs.containsKey("fill")) {
      throw new IllegalArgumentException("仅空位页允许指定 car-list 填充方式");
    }
    boolean outline =
        switch (attrs.getOrDefault("fill", "solid")) {
          case "outline" -> true;
          case "solid" -> false;
          default -> throw new IllegalArgumentException("车厢 fill 仅接受 solid 或 outline");
        };
    boolean centerInk =
        switch (attrs.getOrDefault("center-ink", "false")) {
          case "true" -> true;
          case "false" -> false;
          default -> throw new IllegalArgumentException("center-ink 仅接受 true 或 false");
        };
    if (!Set.of("y", "inset", "height", "gap", "items", "color", "center-ink", "dot-pitch", "fill")
            .containsAll(attrs.keySet())
        || !attrs.getOrDefault("items", "{train.cars}").equals("{train.cars}")) {
      throw new IllegalArgumentException("car-list 属性或集合无效");
    }
    var children = PidsStylePack.children(list);
    CarLabel label = canvasPitch == 2 ? carLabel(10, "{car.vacant}", false) : STANDARD.label;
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
      if (!Set.of("size", "fit").containsAll(style.keySet())
          || text.getElementsByTagName("*").getLength() != 0) {
        throw new IllegalArgumentException("车厢文字仅可设置字号和缩放方式");
      }
      boolean uniform =
          switch (style.getOrDefault("fit", "individual")) {
            case "uniform" -> true;
            case "individual" -> false;
            default -> throw new IllegalArgumentException("车厢文字 fit 仅接受 individual 或 uniform");
          };
      label = carLabel(number(style, "size", label.size()), text.getTextContent().strip(), uniform);
    }
    return new Cars(
        number(attrs, "y", STANDARD.y / canvasPitch),
        number(attrs, "inset", STANDARD.inset / canvasPitch),
        number(attrs, "height", STANDARD.height / canvasPitch),
        number(attrs, "gap", STANDARD.gap / canvasPitch),
        label,
        color,
        centerInk,
        pitch,
        outline);
  }

  private static int number(Map<String, String> attrs, String key, int fallback) {
    return attrs.containsKey(key) ? PidsStylePack.number(attrs.get(key)) : fallback;
  }

  /** 同一个通用模板必须能放入包内所有采用它的尺寸。 */
  void validate(Kind kind, PidsLayout layout) {
    if (matrix() && (layout.tileCols() < 3 || layout.tileRows() != 1)) {
      throw new IllegalArgumentException("点阵副页需要至少三块地图宽的单行横屏");
    }
    // 点阵分行页在站台线和括号之下还需两行十格字。
    int clearance = kind == Kind.DIVISION ? (matrix() ? 28 : 44) : (matrix() ? 3 : 5);
    int width = layout.width() / dotPitch();
    int height = layout.height() / dotPitch();
    for (var layer : layers) {
      if (layer instanceof PidsElement e
          && (e.x() + e.width() > width || e.y() + e.height() > height)) {
        throw new IllegalArgumentException(kind + " 副页组件超出 " + layout.id());
      }
      if (matrix() && layer instanceof Notice notice && notice.titleSize() > 12) {
        throw new IllegalArgumentException("灯阵安全标题仅支持 10 或 12 格");
      }
      if (layer instanceof Cars cars && cars.y + cars.height + clearance > height) {
        throw new IllegalArgumentException(kind + " 车厢图超出 " + layout.id());
      }
    }
  }
}
