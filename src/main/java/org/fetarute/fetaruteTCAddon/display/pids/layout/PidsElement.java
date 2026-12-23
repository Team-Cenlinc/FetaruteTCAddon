package org.fetarute.fetaruteTCAddon.display.pids.layout;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Names;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Row;

/**
 * 一条已排版的 XML 绘制指令。容器、重复与 CSS 在读包时展开，运行时只读当前屏幕过滤后的视图。
 *
 * @param index 到发行下标，-1 表示屏幕级内容，不依赖列车
 * @param text 空时填充矩形，否则绘制经过宽度裁切的文字
 */
public record PidsElement(
    int x,
    int y,
    int width,
    int height,
    int index,
    Condition condition,
    String color,
    Optional<Text> text)
    implements PidsLayout.Widget {
  public enum Condition {
    ALWAYS,
    EMPTY,
    BRAND,
    NO_BRAND,
    CANCELLED,
    COUNTDOWN
  }

  public enum Align {
    LEFT,
    CENTER,
    RIGHT
  }

  /** 固定文字与白名单字段分段编译，运行中的站名、爱称等不会被二次解释为模板。 */
  public record Text(List<Part> parts, Align align) {
    public Text {
      parts = List.copyOf(parts);
    }

    public String resolve(PidsView view, Optional<Row> train) {
      StringBuilder result = new StringBuilder();
      for (Part part : parts) {
        result.append(part.resolve(view, train));
      }
      return result.toString();
    }
  }

  public sealed interface Part permits Literal, Field {
    String resolve(PidsView view, Optional<Row> train);
  }

  private record Literal(String value) implements Part {
    @Override
    public String resolve(PidsView view, Optional<Row> train) {
      return value;
    }
  }

  /** 主副语言跟随数据本身，副名缺失时留空，避免复制主语言。 */
  private enum Field implements Part {
    UNIT("minutes.primary"),
    UNIT_SECONDARY("minutes.secondary"),
    PAGE("page.number"),
    PAGES("page.count"),
    CLOCK("clock"),
    STATION("station.primary"),
    STATION_SECONDARY("station.secondary"),
    PLATFORMS("platforms"),
    EMPTY("empty.primary"),
    EMPTY_SECONDARY("empty.secondary"),
    LINE("train.line.code"),
    TYPE("train.type.primary"),
    TYPE_SECONDARY("train.type.secondary"),
    END("train.destination.primary"),
    END_SECONDARY("train.destination.secondary"),
    BRAND("train.brand.primary"),
    BRAND_SECONDARY("train.brand.secondary"),
    PLATFORM("train.platform"),
    MINUTES("train.eta.minutes"),
    STATUS("train.status.primary"),
    STATUS_SECONDARY("train.status.secondary");

    private final String key;

    Field(String key) {
      this.key = key;
    }

    @Override
    public String resolve(PidsView view, Optional<Row> train) {
      return switch (this) {
        case UNIT -> view.labels().minutes().primary();
        case UNIT_SECONDARY -> view.labels().minutes().secondary();
        case PAGE -> Integer.toString(view.pageNumber());
        case PAGES -> Integer.toString(view.pageCount());
        case CLOCK -> view.clock();
        case STATION -> view.station().map(Names::primary).orElse("");
        case STATION_SECONDARY -> view.station().map(Names::secondary).orElse("");
        case PLATFORMS -> String.join(" / ", view.platforms());
        case EMPTY -> view.rows().isEmpty() ? view.emptyMessages().get(0).primary() : "";
        case EMPTY_SECONDARY -> view.rows().isEmpty()
            ? view.emptyMessages().get(0).secondary()
            : "";
        case LINE -> train.orElseThrow().badge().code();
        case TYPE -> train.orElseThrow().badge().type().orElse("");
        case TYPE_SECONDARY -> train.orElseThrow().badge().secondaryType();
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
        parts.add(new Literal(matcher.group()));
      } else {
        String name = matcher.group(1).strip();
        if (!inRow && name.startsWith("train.")) {
          throw new IllegalArgumentException("train 只能在 repeat 中使用");
        }
        parts.add(
            java.util.Arrays.stream(Field.values())
                .filter(f -> f.key.equals(name))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("未知绑定 " + name)));
      }
      pos = matcher.end();
    }
    return new Text(parts, align);
  }

  /** 空班次连同底板一起跳过，取消、到站与倒计时按实际显示模式判断。 */
  public boolean visible(PidsView view, Optional<Row> row) {
    return switch (condition) {
      case ALWAYS -> true;
      case EMPTY -> view.rows().isEmpty();
      case BRAND -> row.orElseThrow().destination().brand().isPresent();
      case NO_BRAND -> row.orElseThrow().destination().brand().isEmpty();
      case CANCELLED -> row.orElseThrow().destination().struck();
      case COUNTDOWN -> row.orElseThrow().arrival().mode() == PidsView.ArrivalMode.COUNTDOWN;
    };
  }
}
