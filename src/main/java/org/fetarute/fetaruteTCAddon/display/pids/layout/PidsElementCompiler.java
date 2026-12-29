package org.fetarute.fetaruteTCAddon.display.pids.layout;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsFonts;
import org.w3c.dom.Element;

/** 将固定像素的行、列和叠放容器展开到地图坐标。只允许一层到发循环，限制单页展开量。 */
final class PidsElementCompiler {
  private static final Set<String> TAGS =
      Set.of(
          "arrival-cell",
          "group-platform",
          "line-badge",
          "text",
          "rect",
          "line",
          "row",
          "column",
          "stack",
          "repeat",
          "spacer");

  /** 通用图元与分行车厢接受相同的主题色及六位 RGB 色值。 */
  static boolean isPaletteColor(String color) {
    return Set.of(
                "text", "background", "panel", "muted", "amber", "red", "green", "info", "outline")
            .contains(color)
        || color.matches("#[0-9a-fA-F]{6}");
  }

  /** 这两种绑定只依赖色牌，分行页无需构造完整到发记录。 */
  static boolean isBadgeColor(String color) {
    return color.equals("{train.line.color}") || color.equals("{train.badge.color}");
  }

  private final PidsStyleSheet sheet;
  private final List<Map<String, Object>> target;
  private final Optional<PidsSlide.Kind> slide;
  private int budget = 1024;
  private boolean paged;
  private boolean repeated;

  PidsElementCompiler(PidsStyleSheet sheet, List<Map<String, Object>> target) {
    this(sheet, target, Optional.empty());
  }

  PidsElementCompiler(
      PidsStyleSheet sheet, List<Map<String, Object>> target, Optional<PidsSlide.Kind> slide) {
    this.slide = slide;
    this.sheet = sheet;
    this.target = target;
  }

  static boolean supports(Element element) {
    return TAGS.contains(element.getTagName());
  }

  private record Extent(int width, int height) {}

  void add(Element root) {
    emit(root, 0, 0, -1, false);
  }

  private Extent emit(Element element, int left, int top, int index, boolean arrivalFill) {
    String tag = element.getTagName();
    if (!supports(element) || --budget < 0) {
      throw new IllegalArgumentException("不支持的基础组件或超出展开上限 " + tag);
    }
    var attrs = sheet.properties(element);
    int dx = take(attrs, "x", 0), dy = take(attrs, "y", 0);
    int x = left + dx, y = top + dy;
    int width = take(attrs, "width", 0), height = take(attrs, "height", 0);
    if (tag.equals("row") || tag.equals("column") || tag.equals("stack") || tag.equals("repeat")) {
      boolean repeat = tag.equals("repeat");
      int gap = take(attrs, "gap", 0);
      int count = 1, offset = 0;
      if (repeat) {
        if (slide.isPresent()
            || index >= 0
            || !"{departures}".equals(attrs.remove("items"))
            || !value(attrs, "as", "train").equals("train")) {
          throw new IllegalArgumentException("repeat 仅支持一层 {departures}，变量名 train");
        }
        arrivalFill =
            switch (value(attrs, "arrival-fill", "none")) {
              case "none" -> false;
              case "line" -> true;
              default -> throw new IllegalArgumentException("arrival-fill 仅支持 none 或 line");
            };
        count = take(attrs, "limit", 0);
        offset = take(attrs, "offset", 0);
        if (offset + count > 32 || (offset != 0 && attrs.containsKey("page-seconds"))) {
          throw new IllegalArgumentException("offset + limit 不得超过 32，分页时 offset 必须为 0");
        }
        if (paged || (repeated && attrs.containsKey("page-seconds"))) {
          throw new IllegalArgumentException("分页布局仅允许一个 repeat");
        }
        repeated = true;
        if (attrs.containsKey("page-seconds")) {
          int seconds = take(attrs, "page-seconds", 0);
          if (seconds == 0) {
            throw new IllegalArgumentException("page-seconds 必须大于 0");
          }
          paged = true;
          target.add(Map.of("element", new PidsLayout.Pagination(count, seconds)));
        }
        if (count < 1 || count > 32 || height == 0) {
          throw new IllegalArgumentException("repeat 需要 limit 1–32 和单行 height");
        }
      }
      int usedW = 0, usedH = 0;
      var children = PidsStylePack.children(element);
      if (children.isEmpty()) {
        throw new IllegalArgumentException(tag + " 需要子组件");
      }
      for (int i = 0; i < count; i++) {
        int cursorX = 0, cursorY = repeat ? i * (height + gap) : 0;
        for (Element child : children) {
          Extent childSize =
              emit(child, x + cursorX, y + cursorY, repeat ? offset + i : index, arrivalFill);
          if (repeat && childSize.height() > height) {
            throw new IllegalArgumentException("repeat 子组件超出单行高度");
          }
          usedW = Math.max(usedW, cursorX + childSize.width());
          usedH = Math.max(usedH, cursorY + childSize.height());
          if (tag.equals("row")) {
            cursorX = usedW + gap;
          }
          if (tag.equals("column")) {
            cursorY = usedH + gap;
          }
        }
      }
      if (repeat) {
        height = count * height + (count - 1) * gap;
      }
      if ((width > 0 && usedW > width) || (height > 0 && usedH > height)) {
        throw new IllegalArgumentException(tag + " 子组件超出容器");
      }
      width = Math.max(usedW, width);
      height = Math.max(usedH, height);
    } else if (tag.equals("spacer")) {
      requireLeaf(element, false);
    } else {
      boolean isText = tag.equals("text");
      var content =
          switch (tag) {
            case "line-badge" -> PidsElement.Content.LINE_BADGE;
            case "group-platform" -> PidsElement.Content.GROUP_PLATFORM;
            case "arrival-cell" -> PidsElement.Content.ARRIVAL_CELL;
            default -> PidsElement.Content.BASIC;
          };
      if (content == PidsElement.Content.GROUP_PLATFORM
          && (index < 0 || width < 80 || height < 28 || attrs.containsKey("color"))) {
        throw new IllegalArgumentException("group-platform 仅用于到发循环，至少 80×28，颜色由场标和主题提供");
      }
      if (content == PidsElement.Content.ARRIVAL_CELL
          && (index < 0 || width < 48 || height < 24 || attrs.containsKey("color"))) {
        throw new IllegalArgumentException("arrival-cell 仅用于到发循环，至少 48×24，颜色由主题提供");
      }
      if (content == PidsElement.Content.LINE_BADGE
          && (index < 0 || width < 20 || height < 20 || attrs.containsKey("color"))) {
        throw new IllegalArgumentException("line-badge 仅用于到发循环，宽高至少 20，颜色由班次提供");
      }
      requireLeaf(element, isText);
      Optional<PidsElement.Text> text = Optional.empty();
      if (isText) {
        String body = element.getTextContent().strip();
        if (!body.isEmpty() && attrs.containsKey("value")) {
          throw new IllegalArgumentException("text 正文与 value 只能选一项");
        }
        int size = take(attrs, "size", 12);
        if (!PidsFonts.supports(size) || size > 120 || height != 0) {
          throw new IllegalArgumentException("text 高度由 size 指定，限 10 或 12 的整数倍且不超过 120");
        }
        height = size;
        int minSize = take(attrs, "min-size", size);
        if (minSize > size || minSize < 10 || !PidsFonts.supports(minSize)) {
          throw new IllegalArgumentException("min-size 必须为不超过 size 的有效字号");
        }
        boolean words =
            switch (value(attrs, "overflow", "ellipsis")) {
              case "ellipsis" -> false;
              case "words" -> true;
              default -> throw new IllegalArgumentException("overflow 只能为 ellipsis 或 words");
            };
        var align =
            PidsElement.Align.valueOf(value(attrs, "align", "left").toUpperCase(Locale.ROOT));
        String source = value(attrs, "value", body);
        text =
            Optional.of(
                (slide.isPresent()
                        ? PidsElement.compile(source, align, slide.get()::allows)
                        : PidsElement.compile(source, align, index >= 0))
                    .withOverflow(minSize, words));
      } else if (tag.equals("line")) {
        if (width == 0) {
          width = 1;
        }
        if (height == 0) {
          height = 1;
        }
      }
      if (width <= 0 || height <= 0) {
        throw new IllegalArgumentException(tag + " 缺少正尺寸");
      }
      String color = value(attrs, "color", isText ? "text" : "panel");
      if (!isPaletteColor(color)
          && !(index >= 0
              && (isBadgeColor(color)
                  || Set.of("{train.badge.ink}", "{train.status.color}").contains(color)))) {
        throw new IllegalArgumentException("未知颜色或当前没有班次 " + color);
      }
      var when =
          PidsElement.Condition.valueOf(
              value(attrs, "when", "always").toUpperCase(Locale.ROOT).replace('-', '_'));
      boolean boardCondition =
          when == PidsElement.Condition.EMPTY || when == PidsElement.Condition.OCCUPIED;
      boolean anyScope =
          when == PidsElement.Condition.GROUPED || when == PidsElement.Condition.SINGLE_STATION;
      if (when != PidsElement.Condition.ALWAYS
          && (slide.isPresent() || (!anyScope && (index < 0) != boardCondition))) {
        throw new IllegalArgumentException("条件与绑定范围不符 " + when);
      }
      target.add(
          Map.of(
              "element",
              new PidsElement(
                  x, y, width, height, index, when, color, text, arrivalFill, content)));
    }
    if (!attrs.isEmpty()) {
      throw new IllegalArgumentException(tag + " 未知属性 " + attrs.keySet());
    }
    return new Extent(dx + width, dy + height);
  }

  private static void requireLeaf(Element element, boolean allowText) {
    if (element.getElementsByTagName("*").getLength() != 0
        || (!allowText && !element.getTextContent().isBlank())) {
      throw new IllegalArgumentException(element.getTagName() + " 不允许嵌套内容");
    }
  }

  private static String value(Map<String, String> attrs, String key, String fallback) {
    return Optional.ofNullable(attrs.remove(key)).orElse(fallback);
  }

  private static int take(Map<String, String> attrs, String key, int fallback) {
    return attrs.containsKey(key) ? PidsStylePack.number(attrs.remove(key)) : fallback;
  }
}
