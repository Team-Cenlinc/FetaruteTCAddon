package org.fetarute.fetaruteTCAddon.display.pids.view;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsTheme;

/**
 * 一块屏幕此刻要显示的内容：文字已定稿、颜色已解析，渲染器只负责摆放。
 *
 * <p>是纯数据，{@code equals} 即脏标记：与上一次相同就不必重绘。
 *
 * @param theme 配色
 * @param clock 当前时间（{@code HH:mm}）
 * @param platforms 站台号方块里写的站台，按站台号排序；车站统屏为空
 * @param station 站名；站台屏不显示时可为空
 * @param lines 本站停靠线路（换乘条）
 * @param bandColors 线路色带：本站台停靠线路的颜色，色带按条数等分；为空时用面板色
 * @param rows 到发行，按到站先后排列，条数不超过布局行数
 * @param labels 固定文案
 * @param pageNumber 当前到发页，从 1 起算
 * @param pageCount 过滤后的总页数，空屏也为 1
 * @param callHint 可用空位里的独立叫车提示，供紧凑横屏和双站台分栏使用
 * @param emptyMessages 到发表空行依次写的话：第一个空行写第一条，以此类推，写完为止；缺省只写“暂无后续列车”。 开放叫车时，没有车写“暂无后续列车”与叫车提示，
 *     后面还有车可乘时空行只写叫车提示，只剩终到、通过的车时写“暂无后续列车，可右键本屏叫车”
 */
public record PidsView(
    PidsTheme theme,
    String clock,
    List<String> platforms,
    Optional<Names> station,
    List<LineChip> lines,
    List<Integer> bandColors,
    List<Row> rows,
    Labels labels,
    List<Names> emptyMessages,
    int pageNumber,
    int pageCount,
    Optional<Names> callHint) {

  public PidsView(
      PidsTheme theme,
      String clock,
      List<String> platforms,
      Optional<Names> station,
      List<LineChip> lines,
      List<Integer> bandColors,
      List<Row> rows,
      Labels labels,
      List<Names> emptyMessages) {
    this(
        theme,
        clock,
        platforms,
        station,
        lines,
        bandColors,
        rows,
        labels,
        emptyMessages,
        1,
        1,
        Optional.empty());
  }

  public PidsView {
    Objects.requireNonNull(theme, "theme");
    Objects.requireNonNull(clock, "clock");
    platforms = List.copyOf(platforms);
    station = station == null ? Optional.empty() : station;
    lines = List.copyOf(lines);
    bandColors = List.copyOf(bandColors);
    rows = List.copyOf(rows);
    Objects.requireNonNull(labels, "labels");
    Objects.requireNonNull(callHint, "callHint");
    emptyMessages =
        emptyMessages == null || emptyMessages.isEmpty()
            ? List.of(labels.noMoreTrains())
            : List.copyOf(emptyMessages);
  }

  /** 空行只写“暂无后续列车”。 */
  public PidsView(
      PidsTheme theme,
      String clock,
      List<String> platforms,
      Optional<Names> station,
      List<LineChip> lines,
      List<Integer> bandColors,
      List<Row> rows,
      Labels labels) {
    this(theme, clock, platforms, station, lines, bandColors, rows, labels, List.of());
  }

  /** 仅合屏有班次时展示场区列，空屏无需单独占用列头。 */
  public boolean grouped() {
    return !rows.isEmpty() && rows.getFirst().platform().owner().isPresent();
  }

  /** 文字色调。 */
  public enum Tone {
    /** 正文（英文为次要色）。 */
    NORMAL,
    /** 次要色。 */
    MUTED,
    /** 琥珀（晚点）。 */
    AMBER,
    /** 红（严重晚点、取消）。 */
    RED
  }

  /**
   * 中英文名称。
   *
   * @param primary 中文
   * @param secondary 英文；可为空串
   */
  public record Names(String primary, String secondary) {

    public Names {
      Objects.requireNonNull(primary, "primary");
      secondary = secondary == null ? "" : secondary;
    }
  }

  /**
   * 一段中英文文字及其色调。
   *
   * @param text 文字
   * @param tone 色调
   * @param boxed 是否加空心框（“计划”）
   * @param compact 位置放不下全称时改用的短写法（如“严重晚点 6 分”→“晚点 6 分”，色调不变）
   */
  public record Label(Names text, Tone tone, boolean boxed, Optional<Names> compact) {

    public Label {
      Objects.requireNonNull(text, "text");
      Objects.requireNonNull(tone, "tone");
      compact = compact == null ? Optional.empty() : compact;
    }

    /** 不加框、没有短写法。 */
    public static Label of(Names text, Tone tone) {
      return new Label(text, tone, false, Optional.empty());
    }

    /** 加空心框。 */
    public static Label boxed(Names text, Tone tone) {
      return new Label(text, tone, true, Optional.empty());
    }

    /** 带上短写法。 */
    public Label withCompact(Names shorter) {
      return new Label(text, tone, boxed, Optional.of(shorter));
    }
  }

  /**
   * 换乘条上的一条线路。
   *
   * @param code 线路代码
   * @param color 线路色
   * @param name 线路名
   */
  public record LineChip(String code, int color, Names name) {}

  /** 仅比较本页实际显示的线路。车种、取消空心框和工程车警示底色不改变线路身份。 */
  public boolean mixedLines() {
    for (int i = 1; i < rows.size(); i++) {
      Badge first = rows.getFirst().badge();
      Badge next = rows.get(i).badge();
      if (!first.code().equalsIgnoreCase(next.code()) || first.lineColor() != next.lineColor()) {
        return true;
      }
    }
    return false;
  }

  /**
   * 线路色牌。
   *
   * @param code 线路代码；回库时为“—”
   * @param type 类型（各停、快速等）；为空时只画代码
   * @param color 色牌底色；回库时为空心框色
   * @param lineColor 屏底色带使用的原线路色，不随工程车警示色变化
   * @param hollow 空心（取消、回库）
   * @param secondaryType 用于副语言行的种别名，未指定时为空串
   * @param operator 合屏时的线路运营商代码，供自定义样式区分同号线路，内置样式不显示
   */
  public record Badge(
      String code,
      Optional<String> type,
      int color,
      boolean hollow,
      int lineColor,
      String secondaryType,
      Optional<String> operator) {
    public Badge(
        String code,
        Optional<String> type,
        int color,
        boolean hollow,
        int lineColor,
        String secondaryType) {
      this(code, type, color, hollow, lineColor, secondaryType, Optional.empty());
    }

    public Badge(String code, Optional<String> type, int color, boolean hollow, int lineColor) {
      this(code, type, color, hollow, lineColor, "");
    }

    /** 普通色牌直接沿用线路色。 */
    public Badge(String code, Optional<String> type, int color, boolean hollow) {
      this(code, type, color, hollow, color);
    }

    public Badge {
      Objects.requireNonNull(code, "code");
      type = type == null ? Optional.empty() : type;
      Objects.requireNonNull(secondaryType, "secondaryType");
      Objects.requireNonNull(operator, "operator");
    }
  }

  /**
   * 终点。
   *
   * @param terminus 纯终点或特殊用途文案
   * @param brand 可选双语特急爱称，包含表定编号
   * @param tone 色调；{@link Tone#MUTED} 时中英文都用次要色
   * @param struck 划掉（取消）
   * @param remark 此刻英文那一格改写的备注；不轮到备注、或这一行没有备注时为空
   */
  public record Destination(
      Names terminus, Tone tone, boolean struck, Optional<Remark> remark, Optional<Names> brand) {
    public Destination(Names terminus, Tone tone, boolean struck, Optional<Remark> remark) {
      this(terminus, tone, struck, remark, Optional.empty());
    }

    /** Classic 的两行。保留旧配置的副行爱称；有译名时各语言独立显示，模板仍能直接读取纯终点。 */
    public Names names() {
      if (brand.isEmpty()) {
        return terminus;
      }
      Names title = brand.get();
      boolean bilingual = !title.secondary().isBlank();
      String primary =
          bilingual ? terminus.primary() + " · " + title.primary() : terminus.primary();
      String secondary = bilingual ? title.secondary() : title.primary();
      return new Names(
          primary,
          secondary + (terminus.secondary().isBlank() ? "" : " · " + terminus.secondary()));
    }

    public Destination {
      Objects.requireNonNull(terminus, "terminus");
      Objects.requireNonNull(brand, "brand");
      Objects.requireNonNull(tone, "tone");
      remark = remark == null ? Optional.empty() : remark;
    }

    /** 没有备注。 */
    public Destination(Names names, Tone tone, boolean struck) {
      this(names, tone, struck, Optional.empty());
    }
  }

  /**
   * 终点下面英文那一格轮换出来的备注：几段“标签 + 文字”，按要紧程度排列（末班车、直通、经由）。
   *
   * <p>放不下时渲染器从最后一段起删减：先把多个经由站减到一个，再把直通线路名换成线路代码，再整段去掉；只剩一段还放不下时截断文字。 一段也放不下就照常写英文。
   *
   * @param parts 各段，至少一段
   * @param firstVia 当页首个有效经由站，含本地化标签，供窄栏单独显示
   */
  public record Remark(List<RemarkPart> parts, Optional<String> firstVia) {

    /** 手工组合的备注默认不指定经由，避免从翻译后的标签反推内容类型。 */
    public Remark(List<RemarkPart> parts) {
      this(parts, Optional.empty());
    }

    public Remark {
      Objects.requireNonNull(firstVia, "firstVia");
      parts = List.copyOf(parts);
      if (parts.isEmpty()) {
        throw new IllegalArgumentException("备注至少要有一段");
      }
    }
  }

  /**
   * 备注里的一段。
   *
   * @param tag 标签（色块反白）
   * @param color 标签底色；字色按底色亮度取黑白
   * @param items 标签后的文字（经由站名、直通线路名），用顿号连接；可为空
   * @param compact 放不下时的短写法（直通写线路代码）；只对单条文字适用
   */
  public record RemarkPart(String tag, int color, List<String> items, Optional<String> compact) {

    public RemarkPart {
      Objects.requireNonNull(tag, "tag");
      items = List.copyOf(items);
      compact = compact == null ? Optional.empty() : compact;
    }
  }

  /** 到站格的形态。 */
  public enum ArrivalMode {
    /** 分钟数加单位，右侧（或其后）为状态。 */
    COUNTDOWN,
    /** 整格提示（进站、通过、停靠中），反白。 */
    HIGHLIGHT,
    /** 没有到站时间（取消、回库）；状态为可选的提示。 */
    DASH
  }

  /**
   * 到站与状态。
   *
   * @param mode 形态
   * @param minutes 分钟数；仅 {@link ArrivalMode#COUNTDOWN} 有意义
   * @param minutesTone 分钟数的色调（计划班次为次要色）
   * @param status 状态或提示
   * @param highlightColor 到发提示的线路底色，未指定时沿用主题提示色
   * @param live 倒计时来自在途列车，允许显示实时信号角标
   */
  public record Arrival(
      ArrivalMode mode,
      int minutes,
      Tone minutesTone,
      Optional<Label> status,
      OptionalInt highlightColor,
      boolean live) {
    public Arrival(ArrivalMode mode, int minutes, Tone minutesTone, Optional<Label> status) {
      this(mode, minutes, minutesTone, status, OptionalInt.empty(), false);
    }

    /** 只用于已关联在途列车的分钟格，状态接管时不再绘制角标。 */
    public static Arrival liveCountdown(int minutes) {
      return new Arrival(
          ArrivalMode.COUNTDOWN, minutes, Tone.NORMAL, Optional.empty(), OptionalInt.empty(), true);
    }

    /** 载客进站或样式指定的停靠状态使用本班线路色，保留各自的双语文案。 */
    public static Arrival lineHighlight(Names text, int lineColor) {
      return new Arrival(
          ArrivalMode.HIGHLIGHT,
          0,
          Tone.NORMAL,
          Optional.of(Label.of(text, Tone.NORMAL)),
          OptionalInt.of(lineColor),
          false);
    }

    /** 线路色行的文字和圆标共用同一对比色，昼夜切换时保持不变。 */
    public int inkOnHighlight(int fallback) {
      return highlightColor.isPresent() ? PidsTheme.textOn(highlightColor.getAsInt()) : fallback;
    }

    public Arrival {
      Objects.requireNonNull(highlightColor, "highlightColor");
      Objects.requireNonNull(mode, "mode");
      Objects.requireNonNull(minutesTone, "minutesTone");
      status = status == null ? Optional.empty() : status;
    }
  }

  /** 单字场标沿用成员站运营商的主题色，独立于本班列车的线路色。 */
  public record PlatformBadge(String label, int color) {}

  /** 站台所属公司和场区。指定场标后，代码与全名仅留给配置菜单和自定义样式。 */
  public record PlatformOwner(
      String company, String area, String companyCode, Optional<PlatformBadge> badge) {
    public PlatformOwner(String company, String area, String companyCode) {
      this(company, area, companyCode, Optional.empty());
    }
  }

  /**
   * 站台。
   *
   * @param number 站台号；未知或待定为“-”
   * @param hollow 空心（取消、站台待定）
   * @param changed 站台变更过（方块用琥珀色）
   * @param owner 仅合屏显示，按停靠站确定，与班次的线路归属独立
   */
  public record PlatformCell(
      String number, boolean hollow, boolean changed, Optional<PlatformOwner> owner) {
    public PlatformCell(String number, boolean hollow, boolean changed) {
      this(number, hollow, changed, Optional.empty());
    }

    public PlatformCell {
      Objects.requireNonNull(number, "number");
      Objects.requireNonNull(owner, "owner");
    }

    /** 没有变更的站台。 */
    public PlatformCell(String number, boolean hollow) {
      this(number, hollow, false);
    }
  }

  /**
   * 到发行。
   *
   * @param badge 线路色牌
   * @param destination 终点
   * @param platform 站台
   * @param arrival 到站与状态
   * @param departure 本站表定发车时刻，按屏幕时区格式化
   * @param via 主班次的经由站
   * @param terminating 本站终到。和没有表定时刻的加开车分开处理，避免把到达倒计时写进发车栏
   */
  public record Row(
      Badge badge,
      Destination destination,
      PlatformCell platform,
      Arrival arrival,
      Optional<String> departure,
      Optional<Names> via,
      boolean terminating) {
    /** 带经由的普通发车行。 */
    public Row(
        Badge badge,
        Destination destination,
        PlatformCell platform,
        Arrival arrival,
        Optional<String> departure,
        Optional<Names> via) {
      this(badge, destination, platform, arrival, departure, via, false);
    }

    /** 发车栏只对缺少时刻的非终到班次回退到预计分钟数。 */
    public String departureOrEta(Names minutes) {
      return terminating ? "—" : departure.orElseGet(() -> etaShort(minutes));
    }

    /** 到站短文案保留终到班次的预计到达时间，供到站栏独立使用。 */
    public String etaShort(Names minutes) {
      return arrival.mode() == ArrivalMode.COUNTDOWN
          ? arrival.minutes() + " " + minutes.primary()
          : "--";
    }

    /** 普通到发行无需查询经由站。 */
    public Row(
        Badge badge,
        Destination destination,
        PlatformCell platform,
        Arrival arrival,
        Optional<String> departure) {
      this(badge, destination, platform, arrival, departure, Optional.empty());
    }

    /** 未关联时刻表的行不显示表定时间。 */
    public Row(Badge badge, Destination destination, PlatformCell platform, Arrival arrival) {
      this(badge, destination, platform, arrival, Optional.empty());
    }

    /** 仅在备注相位且本班有经由时借用车种译名栏，终点、爱称和状态始终保留。 */
    public String secondaryTypeOrVia() {
      return destination.remark().flatMap(Remark::firstVia).orElse(badge.secondaryType());
    }

    public Row {
      Objects.requireNonNull(via, "via");
      Objects.requireNonNull(departure, "departure");
      Objects.requireNonNull(badge, "badge");
      Objects.requireNonNull(destination, "destination");
      Objects.requireNonNull(platform, "platform");
      Objects.requireNonNull(arrival, "arrival");
    }
  }

  /**
   * 固定文案（中英文）。
   *
   * @param platform “站台 / Platform”
   * @param minutes “分 / min”
   * @param noMoreTrains “暂无后续列车 / No further trains”
   * @param headerLine 表头“线路”
   * @param headerDestination 表头“终点”
   * @param headerPlatform 表头“站台”
   * @param headerArrival 表头“到站”
   */
  public record Labels(
      Names platform,
      Names minutes,
      Names noMoreTrains,
      Names headerLine,
      Names headerDestination,
      Names headerPlatform,
      Names headerArrival,
      java.util.Map<String, Names> commuter) {
    public Labels {
      commuter = java.util.Map.copyOf(commuter);
    }

    /** 保留只提供经典表头的视图。 */
    public Labels(
        Names platform,
        Names minutes,
        Names noMoreTrains,
        Names line,
        Names destination,
        Names track,
        Names arrival) {
      this(platform, minutes, noMoreTrains, line, destination, track, arrival, java.util.Map.of());
    }

    /** 经典视图没有提供的扩展标题留空。 */
    public Names caption(String key) {
      return commuter.getOrDefault(key, new Names("", ""));
    }
  }
}
