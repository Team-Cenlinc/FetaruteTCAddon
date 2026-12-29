package org.fetarute.fetaruteTCAddon.display.pids.layout;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Names;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Row;

/**
 * 一条已排版的 XML 绘制指令。容器、重复与 CSS 在读包时展开，运行时只读当前屏幕过滤后的视图。
 *
 * @param index 到发行下标，-1 表示屏幕级内容，不依赖列车
 * @param text 经过宽度裁切的文字
 * @param arrivalFill 所属到发行在载客进站和样式指定的停靠状态下使用线路底色和对比文字
 * @param content 普通图文或由当前班次提供数据的专用组件
 */
public record PidsElement(
    int x,
    int y,
    int width,
    int height,
    int index,
    Condition condition,
    String color,
    Optional<Text> text,
    boolean arrivalFill,
    Content content)
    implements PidsLayout.Widget, PidsSlide.Layer {
  public enum Content {
    BASIC,
    LINE_BADGE,
    GROUP_PLATFORM,
    ARRIVAL_CELL
  }

  public enum Condition {
    ALWAYS,
    EMPTY,
    OCCUPIED,
    GROUPED,
    SINGLE_STATION,
    BRAND,
    NO_BRAND,
    CANCELLED,
    COUNTDOWN,
    NO_COUNTDOWN,
    SCHEDULED,
    UNSCHEDULED,
    MIXED_LINES,
    SINGLE_LINE
  }

  public enum Align {
    LEFT,
    CENTER,
    RIGHT
  }

  /** 固定文字与白名单字段分段编译，运行中的站名、爱称等不会被二次解释为模板。 */
  public record Text(List<Part> parts, Align align, int minimum, boolean wordOverflow) {
    /** 普通文本保持逐字省略；副语言可按单词边界省略。 */
    Text withOverflow(int size, boolean words) {
      return new Text(parts, align, size, words);
    }

    public Text {
      parts = List.copyOf(parts);
    }

    public String resolve(PidsView view, Optional<Row> train) {
      return resolve(key -> Field.find(key).resolve(view, train));
    }

    /** 按当前页面的白名单读取字段，字段内容不作为 XML 或模板再次解析。 */
    public String resolve(Function<String, String> fields) {
      StringBuilder result = new StringBuilder();
      for (Part part : parts) {
        result.append(part.field() ? fields.apply(part.value()) : part.value());
      }
      return result.toString();
    }
  }

  public record Part(String value, boolean field) {}

  private enum Field {
    UNIT("minutes.primary"),
    UNIT_SECONDARY("minutes.secondary"),
    PAGE("page.number"),
    PAGES("page.count"),
    HEADER_ARRIVAL("header.arrival.primary"),
    HEADER_ARRIVAL_SECONDARY("header.arrival.secondary"),
    HEADER_LINE("header.line.primary"),
    HEADER_LINE_SECONDARY("header.line.secondary"),
    HEADER_DESTINATION("header.destination.primary"),
    HEADER_DESTINATION_SECONDARY("header.destination.secondary"),
    HEADER_PLATFORM("header.platform.primary"),
    HEADER_PLATFORM_SECONDARY("header.platform.secondary"),
    HEADER_DEPARTURES("header.departures.primary"),
    HEADER_DEPARTURES_SECONDARY("header.departures.secondary"),
    HEADER_DEPARTURE("header.departure.primary"),
    HEADER_DEPARTURE_SECONDARY("header.departure.secondary"),
    HEADER_SERVICE("header.service.primary"),
    HEADER_SERVICE_SECONDARY("header.service.secondary"),
    HEADER_STATUS("header.status.primary"),
    HEADER_STATUS_SECONDARY("header.status.secondary"),
    HEADER_VIA("train.via.primary"),
    HEADER_VIA_SECONDARY("train.via.secondary"),
    CLOCK("clock"),
    STATION("station.primary"),
    STATION_SECONDARY("station.secondary"),
    PLATFORMS("platforms"),
    CALL("call.primary"),
    CALL_SECONDARY("call.secondary"),
    EMPTY("empty.primary"),
    EMPTY_SECONDARY("empty.secondary"),
    OPERATOR("train.operator"),
    LINE("train.line.code"),
    TYPE("train.type.primary"),
    TYPE_SECONDARY("train.type.secondary"),
    TYPE_SECONDARY_OR_VIA("train.type.secondary-or-via"),
    END("train.destination.primary"),
    END_SECONDARY("train.destination.secondary"),
    BRAND("train.brand.primary"),
    BRAND_SECONDARY("train.brand.secondary"),
    PLATFORM("train.platform"),
    PLATFORM_COMPANY("train.platform.company"),
    PLATFORM_AREA("train.platform.area"),
    DEPARTURE("train.departure"),
    DEPARTURE_OR_ETA("train.departure-or-eta"),
    ETA_SHORT("train.eta.short"),
    MINUTES("train.eta.minutes"),
    STATUS("train.status.primary"),
    STATUS_SECONDARY("train.status.secondary");

    private final String key;

    Field(String key) {
      this.key = key;
    }

    private static final java.util.Map<String, Field> BY_KEY =
        java.util.Arrays.stream(values())
            .collect(
                java.util.stream.Collectors.toUnmodifiableMap(f -> f.key, Function.identity()));

    static Field find(String name) {
      return Optional.ofNullable(BY_KEY.get(name))
          .orElseThrow(() -> new IllegalArgumentException("未知绑定 " + name));
    }

    public String resolve(PidsView view, Optional<Row> train) {
      return switch (this) {
        case UNIT -> view.labels().minutes().primary();
        case UNIT_SECONDARY -> view.labels().minutes().secondary();
        case PAGE -> Integer.toString(view.pageNumber());
        case PAGES -> Integer.toString(view.pageCount());
        case HEADER_ARRIVAL -> view.labels().headerArrival().primary();
        case HEADER_ARRIVAL_SECONDARY -> view.labels().headerArrival().secondary();
        case HEADER_LINE -> view.labels().headerLine().primary();
        case HEADER_LINE_SECONDARY -> view.labels().headerLine().secondary();
        case HEADER_DESTINATION -> view.labels().headerDestination().primary();
        case HEADER_DESTINATION_SECONDARY -> view.labels().headerDestination().secondary();
        case HEADER_PLATFORM -> view.labels().platform().primary();
        case HEADER_PLATFORM_SECONDARY -> view.labels().platform().secondary();
        case HEADER_DEPARTURES -> view.labels().caption("departures").primary();
        case HEADER_DEPARTURES_SECONDARY -> view.labels().caption("departures").secondary();
        case HEADER_DEPARTURE -> view.labels().caption("departure").primary();
        case HEADER_DEPARTURE_SECONDARY -> view.labels().caption("departure").secondary();
        case HEADER_SERVICE -> view.labels().caption("service").primary();
        case HEADER_SERVICE_SECONDARY -> view.labels().caption("service").secondary();
        case HEADER_STATUS -> view.labels().caption("status").primary();
        case HEADER_STATUS_SECONDARY -> view.labels().caption("status").secondary();
        case HEADER_VIA -> train.orElseThrow().via().map(Names::primary).orElse("");
        case HEADER_VIA_SECONDARY -> train.orElseThrow().via().map(Names::secondary).orElse("");
        case CLOCK -> view.clock();
        case STATION -> view.station().map(Names::primary).orElse("");
        case STATION_SECONDARY -> view.station().map(Names::secondary).orElse("");
        case PLATFORMS -> String.join(" / ", view.platforms());
        case CALL -> view.callHint().map(Names::primary).orElse("");
        case CALL_SECONDARY -> view.callHint().map(Names::secondary).orElse("");
        case EMPTY -> view.rows().isEmpty() ? view.emptyMessages().get(0).primary() : "";
        case EMPTY_SECONDARY -> view.rows().isEmpty()
            ? view.emptyMessages().get(0).secondary()
            : "";
        case OPERATOR -> train.orElseThrow().badge().operator().orElse("");
        case LINE -> train.orElseThrow().badge().code();
        case TYPE -> train.orElseThrow().badge().type().orElse("");
        case TYPE_SECONDARY -> train.orElseThrow().badge().secondaryType();
        case TYPE_SECONDARY_OR_VIA -> train.orElseThrow().secondaryTypeOrVia();
        case END -> train.orElseThrow().destination().terminus().primary();
        case END_SECONDARY -> train.orElseThrow().destination().terminus().secondary();
        case BRAND -> train.orElseThrow().destination().brand().map(Names::primary).orElse("");
        case BRAND_SECONDARY -> train
            .orElseThrow()
            .destination()
            .brand()
            .map(Names::secondary)
            .orElse("");
        case PLATFORM -> train.orElseThrow().platform().number();
        case PLATFORM_COMPANY -> train
            .orElseThrow()
            .platform()
            .owner()
            .map(PidsView.PlatformOwner::company)
            .orElse("");
        case PLATFORM_AREA -> train
            .orElseThrow()
            .platform()
            .owner()
            .map(PidsView.PlatformOwner::area)
            .orElse("");
        case DEPARTURE -> train.orElseThrow().departure().orElse("");
        case DEPARTURE_OR_ETA -> train.orElseThrow().departureOrEta(view.labels().minutes());
        case ETA_SHORT -> train.map(row -> row.etaShort(view.labels().minutes())).orElse("--");
        case MINUTES -> train
            .map(Row::arrival)
            .filter(a -> a.mode() == PidsView.ArrivalMode.COUNTDOWN)
            .map(a -> Integer.toString(a.minutes()))
            .orElse("");
        case STATUS -> train
            .orElseThrow()
            .arrival()
            .status()
            .map(label -> label.text().primary())
            .orElse("");
        case STATUS_SECONDARY -> train
            .orElseThrow()
            .arrival()
            .status()
            .map(label -> label.text().secondary())
            .orElse("");
      };
    }
  }

  private static final Pattern TOKEN = Pattern.compile("\\{([^{}]+)}|[^{}]+");

  /** 编译 XML 文字及白名单字段，行外禁止引用班次。 */
  public static Text compile(String value, Align align, boolean inRow) {
    return compile(
        value,
        align,
        name -> {
          if (!inRow && name.startsWith("train.")) {
            throw new IllegalArgumentException("train 只能在 repeat 中使用");
          }
          return Field.BY_KEY.containsKey(name);
        });
  }

  static Text compile(String value, Align align, Predicate<String> allowed) {
    if (value.isBlank() || value.length() > 512) {
      throw new IllegalArgumentException("text 需要 1–512 字符");
    }
    var matcher = TOKEN.matcher(value);
    List<Part> parts = new ArrayList<>();
    int pos = 0;
    while (pos < value.length()) {
      if (!matcher.region(pos, value.length()).lookingAt()) {
        throw new IllegalArgumentException("绑定括号不匹配 " + value);
      }
      if (matcher.group(1) == null) {
        parts.add(new Part(matcher.group(), false));
      } else {
        String name = matcher.group(1).strip();
        if (!allowed.test(name)) {
          throw new IllegalArgumentException("当前页面不支持绑定 " + name);
        }
        parts.add(new Part(name, true));
      }
      pos = matcher.end();
    }
    return new Text(parts, align, 0, false);
  }

  /** 空班次连同底板一起跳过，取消、到站与倒计时按实际显示模式判断。 */
  public boolean visible(PidsView view, Optional<Row> row) {
    return switch (condition) {
      case ALWAYS -> true;
      case EMPTY -> view.rows().isEmpty();
      case OCCUPIED -> !view.rows().isEmpty();
      case GROUPED -> view.grouped();
      case SINGLE_STATION -> !view.grouped();
      case MIXED_LINES -> view.mixedLines();
      case SINGLE_LINE -> !view.mixedLines();
      case BRAND -> row.orElseThrow().destination().brand().isPresent();
      case NO_BRAND -> row.orElseThrow().destination().brand().isEmpty();
      case CANCELLED -> row.orElseThrow().destination().struck();
      case SCHEDULED -> row.orElseThrow().departure().isPresent();
      case UNSCHEDULED -> row.orElseThrow().departure().isEmpty();
      case NO_COUNTDOWN -> row.orElseThrow().arrival().mode() != PidsView.ArrivalMode.COUNTDOWN;
      case COUNTDOWN -> row.orElseThrow().arrival().mode() == PidsView.ArrivalMode.COUNTDOWN;
    };
  }
}
