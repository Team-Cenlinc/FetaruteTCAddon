package org.fetarute.fetaruteTCAddon.display.pids.render;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import org.fetarute.fetaruteTCAddon.display.pids.campaign.PidsCampaignArt;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsElement;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayout;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayout.ArrivalStyle;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayout.BadgeStyle;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayout.Column;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayout.Departures;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayout.DestinationStyle;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayout.HighlightArrangement;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayout.PlatformStyle;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayout.RowStyle;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayout.TextStyle;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsSlide;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsSlide.Cars;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsSlide.Kind;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsSlide.Part;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsBulletinView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsCampaignView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsDivisionView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsFollowingView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsLineStatusView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsNotice;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsNoticeView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsStopListView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsTestCard;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsVacancyView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Arrival;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Label;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Names;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Tone;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsYardView;
import org.fetarute.fetaruteTCAddon.display.pids.view.SignalboxView;
import org.fetarute.fetaruteTCAddon.signaller.console.ConsoleTarget;

/**
 * 把 {@link PidsView} 按 {@link PidsLayout} 画成一帧 RGB 图像。
 *
 * <p>纯函数：同样的布局与视图得到同样的像素，不依赖服务器，单元测试可直接比对。关闭抗锯齿、只用纯色：地图调色板没有半透明， 灰阶边缘量化后会变成杂色。
 * 每个单元格只在自己的范围内绘制，长文字不会压到相邻列。
 */
public final class PidsRenderer {

  /** 空心框、分隔线与删除线的粗细。 */
  private static final int STROKE = 2;

  /** 场标与 Classic 的站台号方块等高。 */
  private static final int PLATFORM_BADGE_SIZE = 28;

  /** 空心“计划”框的左右内边距。 */
  private static final int BOX_PADDING = 4;

  /** 空位页：左右留白与顶部留白。 */
  private static final int VACANCY_INSET = 8;

  private static final int VACANCY_TOP = 4;

  /** 空位页：到站分钟数字号。像素字体只有 10、12 的倍数，40 号数字墨迹高 28 像素，与终点两行合起来最接近。 */
  private static final int VACANCY_NUMBER = 40;

  /** 空位页：站台线离车厢的距离与粗细。 */
  private static final int VACANCY_PLATFORM_GAP = 3;

  private static final int VACANCY_PLATFORM = 2;

  /** 空位页：底行（提示与图例）顶边、图例色块边长。 */
  private static final int VACANCY_FOOT_TOP = 88;

  private static final int VACANCY_CHIP = 8;

  /** 解编页：站台线与分段括号之间的空隙。 */
  private static final int DIVISION_BRACKET_GAP = 3;

  /** 解编页：分段括号的高度（两端竖线连底边）。 */
  private static final int DIVISION_BRACKET = 4;

  /** 空位页首行的色牌样式（布局没有到发表时用）。 */
  private static final BadgeStyle VACANCY_BADGE = new BadgeStyle(42, 28, 24, 12, 10, 1, 0);

  private static final String DASH = "—";

  /** 一块地图的边长。 */
  private static final int TILE = 128;

  /** 实时角标为 10×10 像素，最低位在左。圆点靠近数字，双弧朝左上方展开。 */
  private static final int[] SIGNAL = {
    0b1111000000, 0b0001110000, 0b0000011000, 0b0000001100, 0b1110000110,
    0b0011100010, 0b0000100011, 0b0000110001, 0b1100010001, 0b1100010001
  };

  private static final int CARD_TITLE = 20;
  private static final int CARD_TEXT = 12;
  private static final int CARD_SMALL = 10;

  private static final int CARD_INSET = 4;

  /** 宣传页图标块边长与其中图标的边长。 */
  private static final int NOTICE_BLOCK = 64;

  private static final int NOTICE_ICON = 48;

  private static final int NOTICE_INSET = 8;
  private static final int NOTICE_GAP = 4;
  private static final int NOTICE_BODY_LINES = 2;

  /** 布局没有线路色带组件时，活动页底边色带的高度。 */
  private static final int CAMPAIGN_BAND = 8;

  private final PidsFonts fonts;

  public PidsRenderer(PidsFonts fonts) {
    this.fonts = Objects.requireNonNull(fonts, "fonts");
  }

  /**
   * 工程车临站提示。横屏三段各占一张地图，窄屏纵向排列；按实际字宽降档，禁乘提示不与广告轮换。
   *
   * @param labels 依次为列车用途、禁乘提示、现场动作
   */
  public BufferedImage renderMaintenance(PidsLayout layout, List<Names> labels) {
    return renderMaintenance(layout, labels, PidsTheme.DARK);
  }

  /** 灯阵的禁乘警示沿用当前日夜主题，熄灯色和警示色与其他轮播页相同。 */
  public BufferedImage renderMaintenance(PidsLayout layout, List<Names> labels, PidsTheme theme) {
    int pitch = layout.slides().get(Kind.PASSING).dotPitch();
    int width = layout.width() / pitch;
    int height = layout.height() / pitch;
    return paint(
        width,
        height,
        pitch,
        theme,
        layout.boldFrom(),
        p -> {
          if (layout.slides().get(Kind.PASSING).matrix()) {
            var matrix = new PidsMatrixSlidePainter(p, width);
            matrix.maintenance(labels);
            return;
          }
          if (layout.slides().get(Kind.PASSING).round()
              && width >= 3 * TILE
              && height == TILE
              && labels.size() == 3) {
            new PidsRoundSlidePainter(p, width).maintenance(labels);
            return;
          }
          boolean horizontal = width >= 3 * TILE;
          int band = Math.max(0, height / TILE / 2 - 1) * TILE;
          for (int i = 0; i < labels.size(); i++) {
            Names label = labels.get(i);
            int centerX = horizontal ? (width / TILE / 2 + i - 1) * TILE + TILE / 2 : width / 2;
            int centerY =
                horizontal
                    ? height / 2
                    : height >= 2 * TILE
                        ? band
                            + switch (i) {
                              case 0 -> 40;
                              case 1 -> 96;
                              default -> 184;
                            }
                        : (2 * i + 1) * height / 6;
            int size = horizontal || height >= 2 * TILE ? 24 : 12;
            if (p.width(label.primary(), size) > TILE - 8) {
              size = 12;
            }
            int color = i == 2 ? theme.text() : theme.amber();
            p.textCentered(
                p.ellipsize(label.primary(), size, TILE - 8),
                size,
                centerX,
                centerY - size / 2 - 7,
                color);
            p.textCentered(
                p.ellipsizeWords(label.secondary(), 10, TILE - 8),
                10,
                centerX,
                centerY + size / 2 - 3,
                theme.text());
          }
          for (int x = -8; x < width; x += 16) {
            for (int y = 0; y < 8; y++) {
              p.fill(x + 7 - y, y, 8, 1, theme.amber());
              p.fill(x + 7 - y, height - 8 + y, 8, 1, theme.amber());
            }
          }
        });
  }

  /** 渲染一帧。 */
  public BufferedImage render(PidsLayout layout, PidsView view) {
    Objects.requireNonNull(layout, "layout");
    Objects.requireNonNull(view, "view");
    return paint(
        layout.canvasWidth(),
        layout.canvasHeight(),
        layout.dotPitch(),
        view.theme(),
        layout.boldFrom(),
        painter -> {
          for (PidsLayout.Widget widget : layout.widgets()) {
            drawWidget(painter, widget, view);
          }
        });
  }

  /**
   * 渲染测试卡：白底，按地图画格线并在每块右下角写编号（行优先、从 1 起），左上角写标题与说明，底部写提示。
   *
   * <p>编号让装屏的人一眼看出展示框顺序是否正确。说明各行放不下时折行；窄屏（2×1）标题改用正文字号。
   */
  public BufferedImage renderTestCard(PidsTestCard card) {
    Objects.requireNonNull(card, "card");
    int width = card.tileCols() * TILE;
    int height = card.tileRows() * TILE;
    PidsTheme theme = PidsTheme.LIGHT;
    return paint(
        width,
        height,
        theme,
        PidsLayout.DEFAULT_BOLD_FROM,
        p -> {
          for (int col = 1; col < card.tileCols(); col++) {
            p.fill(col * TILE, 0, 1, height, theme.outline());
          }
          for (int row = 1; row < card.tileRows(); row++) {
            p.fill(0, row * TILE, width, 1, theme.outline());
          }
          for (int row = 0; row < card.tileRows(); row++) {
            for (int col = 0; col < card.tileCols(); col++) {
              p.regularRight(
                  Integer.toString(row * card.tileCols() + col + 1),
                  CARD_SMALL,
                  (col + 1) * TILE - CARD_INSET,
                  (row + 1) * TILE - CARD_SMALL - CARD_INSET,
                  theme.muted());
            }
          }
          int maxWidth = width - CARD_INSET * 4;
          // 只有一块地图宽的屏（2×1）放不下大标题：改用正文字号，说明各行折行写完
          int titleSize =
              p.width(card.title().primary(), CARD_TITLE) <= maxWidth ? CARD_TITLE : CARD_TEXT;
          p.text(
              p.ellipsize(card.title().primary(), titleSize, maxWidth),
              titleSize,
              CARD_INSET * 2,
              CARD_INSET * 2,
              theme.text());
          p.regular(
              p.ellipsizeWords(card.title().secondary(), CARD_SMALL, maxWidth),
              CARD_SMALL,
              CARD_INSET * 2,
              CARD_INSET * 2 + titleSize + 3,
              theme.muted(),
              false);
          int top = CARD_INSET * 2 + titleSize + CARD_SMALL + 8;
          int hintTop = height - CARD_SMALL - CARD_TEXT - 6;
          lines:
          for (String line : card.lines()) {
            for (String part : wrapChars(p, line, CARD_TEXT, maxWidth)) {
              if (top + CARD_TEXT > hintTop - 2) {
                break lines;
              }
              p.text(part, CARD_TEXT, CARD_INSET * 2, top, theme.text());
              top += CARD_TEXT + 2;
            }
          }
          p.text(
              p.ellipsize(card.hint(), CARD_TEXT, maxWidth),
              CARD_TEXT,
              CARD_INSET * 2,
              hintTop,
              theme.amber());
        });
  }

  /**
   * 渲染宣传页或安全提示页，尺寸与布局相同。
   *
   * <p>第一块地图放图标（宣传页用信息色、安全提示页用警示色的方块，图标颜色按底色取深浅），最后一块放说明（中文一行、英文按词最多两行），
   * 中间各块放标题；只有一两块地图时省掉说明。只有一块地图宽的竖屏（2×1）改为自上而下排（{@link #drawPortraitNotice}）。
   * 色带取布局里的线路色带组件，与主页同一位置、同一配色，翻页时色带不动。
   */
  public BufferedImage renderNotice(PidsLayout layout, PidsNoticeView view) {
    Objects.requireNonNull(layout, "layout");
    Objects.requireNonNull(view, "view");
    Kind kind = view.notice().warning() ? Kind.PASSING : Kind.COURTESY;
    int width = layout.width() / layout.slides().get(kind).dotPitch();
    Optional<PidsLayout.LineBand> band = lineBand(layout);
    int content = band.map(PidsLayout.LineBand::y).orElse(layout.height());
    boolean withBody = layout.tileCols() >= 3;
    PidsTheme theme = view.theme();
    return slide(
        layout,
        kind,
        theme,
        view.bandColors(),
        names(Map.of("title", view.title(), "body", view.body())),
        (p, layer) -> {
          var notice = (PidsSlide.Notice) layer;
          int titleSize = notice.titleSize();
          if (layout.slides().get(kind).matrix()) {
            new PidsMatrixSlidePainter(p, width).notice(view, notice.right(), titleSize);
            return;
          }
          if (layout.slides().get(kind).round() && (width >= 3 * TILE || content >= 240)) {
            new PidsRoundSlidePainter(p, width).notice(view, notice.right(), titleSize, content);
            return;
          }
          if (layout.tileCols() == 1) {
            drawPortraitNotice(p, view, width, content, titleSize);
            return;
          }
          int blockColor = view.notice().warning() ? theme.amber() : theme.info();
          int blockX = (notice.right() ? width - TILE : 0) + (TILE - NOTICE_BLOCK) / 2;
          int blockY = (content - NOTICE_BLOCK) / 2;
          p.fill(blockX, blockY, NOTICE_BLOCK, NOTICE_BLOCK, blockColor);
          int inset = (NOTICE_BLOCK - NOTICE_ICON) / 2;
          drawNoticeIcon(
              p, view.notice(), blockX + inset, blockY + inset, PidsTheme.textOn(blockColor));

          int titleX = (notice.right() ? 0 : TILE) + NOTICE_INSET;
          int titleWidth = width - TILE * (withBody ? 2 : 1) - NOTICE_INSET * 2;
          int titleTop = (content - (titleSize + NOTICE_GAP + CARD_TEXT)) / 2;
          p.text(
              p.ellipsize(view.title().primary(), titleSize, titleWidth),
              titleSize,
              titleX,
              titleTop,
              theme.text());
          p.regular(
              p.ellipsizeWords(view.title().secondary(), CARD_TEXT, titleWidth),
              CARD_TEXT,
              titleX,
              titleTop + titleSize + NOTICE_GAP,
              theme.muted(),
              false);

          if (withBody) {
            int bodyX = width - (notice.right() ? 2 : 1) * TILE + NOTICE_INSET;
            int bodyWidth = TILE - NOTICE_INSET * 2;
            List<String> lines =
                wordLines(view.body().secondary(), CARD_SMALL, bodyWidth, NOTICE_BODY_LINES, p);
            int height =
                CARD_TEXT + NOTICE_GAP + lines.size() * CARD_SMALL + (lines.size() - 1) * 2;
            int top = (content - height) / 2;
            p.text(
                p.ellipsize(view.body().primary(), CARD_TEXT, bodyWidth),
                CARD_TEXT,
                bodyX,
                top,
                theme.text());
            int lineTop = top + CARD_TEXT + NOTICE_GAP;
            for (String line : lines) {
              p.regular(line, CARD_SMALL, bodyX, lineTop, theme.muted(), false);
              lineTop += CARD_SMALL + 2;
            }
          }
        });
  }

  /**
   * 渲染活动页，尺寸与布局相同：画面由活动自己画（{@link PidsCampaignView#art()}），色带与时钟在这里画。
   *
   * <p>布局有线路色带组件时色带与主页同一位置；没有的（车站统屏、线路运行状况屏）画在底边，没有颜色可画时留空。 要写时间时写在布局时钟组件的位置。
   */
  public BufferedImage renderCampaign(PidsLayout layout, PidsCampaignView view) {
    Objects.requireNonNull(layout, "layout");
    Objects.requireNonNull(view, "view");
    var band = lineBand(layout).orElseGet(() -> campaignBand(layout));
    return slide(
        layout,
        Kind.CAMPAIGN,
        view.theme(),
        view.bandColors(),
        key -> {
          if (key.equals("clock")) {
            return view.clock();
          }
          if (!(view.art() instanceof PidsCampaignArt.Captioned copy)) {
            return "";
          }
          return switch (key) {
            case "brand" -> copy.brand();
            case "period" -> copy.period();
            case "title.primary" -> copy.title().primary();
            case "title.secondary" -> copy.title().secondary();
            case "body.primary" -> copy.body().primary();
            case "body.secondary" -> copy.body().secondary();
            default -> throw new IllegalArgumentException("未知活动字段 " + key);
          };
        },
        (p, layer) -> {
          if (layer == Part.CAMPAIGN_ART) {
            if (layout.slides().get(Kind.CAMPAIGN).round()
                && layout.tileCols() >= 3
                && layout.tileRows() == 1
                && view.art() instanceof PidsCampaignArt.Branded art) {
              new PidsRoundSlidePainter(p, layout.width()).campaign(art, band.y());
            } else {
              view.art()
                  .paint(
                      p, layout.width() / layout.slides().get(Kind.CAMPAIGN).dotPitch(), band.y());
            }
          } else if (!view.clock().isEmpty()) {
            layout.widgets().stream()
                .filter(PidsLayout.Clock.class::isInstance)
                .map(PidsLayout.Clock.class::cast)
                .forEach(clock -> drawClock(p, clock, view.clock()));
          }
        });
  }

  /**
   * 排一条公告：发布时检查长度与站台屏分页共用，量宽与画法一致。
   *
   * @param layout 屏幕布局
   * @param label 标签（横屏标题要让出它的宽度）
   * @param title 标题
   * @param body 正文
   */
  public PidsBulletinTypesetter.Result typesetBulletin(
      PidsLayout layout, Names label, Names title, Names body) {
    Objects.requireNonNull(layout, "layout");
    int boldFrom = layout.boldFrom();
    PidsBulletinTypesetter.Measure measure =
        (text, size, primary) -> {
          if (text == null || text.isEmpty()) {
            return 0;
          }
          int extra = primary && boldFrom > 0 && size >= boldFrom ? 1 : 0;
          return fonts.width(fonts.fontFor(text, size), text) + extra;
        };
    int labelWidth =
        Math.max(
            measure.width(label.primary(), PidsBulletinPainter.LABEL, true),
            measure.width(label.secondary(), PidsBulletinPainter.LABEL_SECONDARY, false));
    return new PidsBulletinTypesetter(measure)
        .typeset(
            layout,
            title.primary(),
            title.secondary(),
            body.primary(),
            body.secondary(),
            labelWidth);
  }

  /** 渲染公告页的一页（{@link PidsBulletinPainter}），色带取布局里的线路色带组件，与主页同一位置、同一配色。 */
  public BufferedImage renderBulletin(PidsLayout layout, PidsBulletinView view) {
    Objects.requireNonNull(layout, "layout");
    Objects.requireNonNull(view, "view");
    var fields = names(Map.of("label", view.label(), "title", view.title()));
    return slide(
        layout,
        Kind.BULLETIN,
        view.theme(),
        view.bandColors(),
        key ->
            switch (key) {
              case "page.number" -> Integer.toString(view.index() + 1);
              case "page.count" -> Integer.toString(view.pages());
              default -> fields.apply(key);
            },
        (p, layer) -> {
          var painter = new PidsBulletinPainter(p);
          if (layer == Part.BULLETIN_HEADER) {
            painter.drawHeader(layout, view);
          } else {
            painter.drawBody(layout, view);
          }
        });
  }

  /** 基础组件与自适应组件共用画布，副页只看本次快照，不能修改轮播状态。 */
  private BufferedImage slide(
      PidsLayout layout,
      Kind kind,
      PidsTheme theme,
      List<Integer> colors,
      Function<String, String> fields,
      BiConsumer<Painter, PidsSlide.Layer> draw) {
    var slide = layout.slides().get(kind);
    int pitch = slide.dotPitch();
    return paint(
        layout.width() / pitch,
        layout.height() / pitch,
        pitch,
        theme,
        layout.boldFrom(),
        p -> {
          for (var layer : slide.layers()) {
            if (layer instanceof PidsElement e) {
              drawPrimitive(p, e, Optional.empty(), text -> text.resolve(fields));
            } else if (layer == Part.LINE_BAND) {
              var band = lineBand(layout);
              if (band.isPresent()) {
                drawLineBand(p, band.get(), colors);
              } else if (kind == Kind.CAMPAIGN && !colors.isEmpty()) {
                drawLineBand(p, campaignBand(layout), colors);
              }
            } else {
              draw.accept(p, layer);
            }
          }
        });
  }

  private static PidsLayout.LineBand campaignBand(PidsLayout layout) {
    int pitch = layout.slides().get(Kind.CAMPAIGN).dotPitch();
    return new PidsLayout.LineBand(
        0,
        (layout.height() - CAMPAIGN_BAND) / pitch,
        layout.width() / pitch,
        CAMPAIGN_BAND / pitch);
  }

  /** 名称取自主副语言对，缺少副名时不重复主名。 */
  private static Function<String, String> names(Map<String, Names> values) {
    return key -> {
      Names pair = values.get(key.substring(0, key.lastIndexOf('.')));
      return key.endsWith(".primary") ? pair.primary() : pair.secondary();
    };
  }

  private static Function<String, String> trainFields(
      PidsView.Badge badge, Arrival arrival, Names minutes, int count, Map<String, Names> labels) {
    var fields = new java.util.HashMap<>(labels);
    fields.put("type", new Names(badge.type().orElse(""), badge.secondaryType()));
    fields.put("status", arrival.status().map(Label::text).orElse(new Names("", "")));
    fields.put("minutes", minutes);
    var localized = names(fields);
    return key ->
        switch (key) {
          case "line.code" -> badge.code();
          case "cars.count" -> Integer.toString(count);
          case "eta.minutes" -> arrival.mode() == PidsView.ArrivalMode.COUNTDOWN
              ? Integer.toString(arrival.minutes())
              : "";
          default -> localized.apply(key);
        };
  }

  /** 按字逐个排、放不下就换行（站名、编号这类不按空格断的行）；一个字也放不下时照样占一行。 */
  private static List<String> wrapChars(Painter p, String text, int size, int maxWidth) {
    List<String> lines = new ArrayList<>();
    StringBuilder line = new StringBuilder();
    text.codePoints()
        .forEach(
            codePoint -> {
              String next = line + Character.toString(codePoint);
              if (!line.isEmpty() && p.width(next, size) > maxWidth) {
                lines.add(line.toString());
                line.setLength(0);
              }
              line.appendCodePoint(codePoint);
            });
    if (!line.isEmpty()) {
      lines.add(line.toString());
    }
    return lines;
  }

  /**
   * 竖屏（只有一块地图宽，如 2×1 停站屏）的宣传页、安全提示页：图标块、标题、说明自上而下居中排开，整体在色带以上竖向居中。
   *
   * @param content 色带顶边（没有色带时为画布高）
   */
  private void drawPortraitNotice(
      Painter p, PidsNoticeView view, int width, int content, int titleSize) {
    PidsTheme theme = p.theme();
    int textWidth = width - NOTICE_INSET * 2;
    List<String> body =
        wordLines(view.body().secondary(), CARD_SMALL, textWidth, NOTICE_BODY_LINES, p);
    int bodyHeight = body.isEmpty() ? 0 : body.size() * CARD_SMALL + (body.size() - 1) * 2;
    int height =
        NOTICE_BLOCK
            + NOTICE_INSET
            + titleSize
            + NOTICE_GAP
            + CARD_TEXT
            + NOTICE_INSET
            + CARD_TEXT
            + NOTICE_GAP
            + bodyHeight;
    int top = Math.max(NOTICE_INSET, (content - height) / 2);
    int center = width / 2;

    int blockColor = view.notice().warning() ? theme.amber() : theme.info();
    int blockX = center - NOTICE_BLOCK / 2;
    p.fill(blockX, top, NOTICE_BLOCK, NOTICE_BLOCK, blockColor);
    int inset = (NOTICE_BLOCK - NOTICE_ICON) / 2;
    drawNoticeIcon(p, view.notice(), blockX + inset, top + inset, PidsTheme.textOn(blockColor));

    int y = top + NOTICE_BLOCK + NOTICE_INSET;
    p.textCentered(
        p.ellipsize(view.title().primary(), titleSize, textWidth),
        titleSize,
        center,
        y,
        theme.text());
    y += titleSize + NOTICE_GAP;
    regularCentered(
        p, p.ellipsizeWords(view.title().secondary(), CARD_TEXT, textWidth), CARD_TEXT, center, y);
    y += CARD_TEXT + NOTICE_INSET;
    p.textCentered(
        p.ellipsize(view.body().primary(), CARD_TEXT, textWidth),
        CARD_TEXT,
        center,
        y,
        theme.text());
    y += CARD_TEXT + NOTICE_GAP;
    for (String line : body) {
      regularCentered(p, line, CARD_SMALL, center, y);
      y += CARD_SMALL + 2;
    }
  }

  /** 次要色常规字，水平居中。 */
  private static void regularCentered(Painter p, String text, int size, int center, int top) {
    p.regular(text, size, center - p.regularWidth(text, size) / 2, top, p.theme().muted(), false);
  }

  /**
   * 空位页（站台屏轮播的一页）：参照长岛铁路站台屏的车厢拥挤度示意图。
   *
   * <ul>
   *   <li>第一行：线路色牌与终点（与主页首行相同）；右侧多久到达：分钟数与“分 / min”，或进站、停靠中。
   *   <li>列车：每节车厢一个圆角矩形，按座位情况着色（充足绿、较少琥珀、紧张红，没有座位的空心），块内写空位数；
   *       车头一节在前进方向一端挖一个小窗。车厢宽度有上限，编组短时不拉宽、整列居中。
   *   <li>站台线：车厢下方一条线。
   *   <li>底行：左侧提示“请优先考虑较空的车厢”，右侧图例。色带与主页同一位置。
   * </ul>
   *
   * <p>不知道列车在屏幕上的朝向时，车头画在左侧。色牌样式取布局到发表首行的样式，与主页一致。
   */
  public BufferedImage renderVacancy(PidsLayout layout, PidsVacancyView view) {
    Objects.requireNonNull(layout, "layout");
    Objects.requireNonNull(view, "view");
    int width = layout.width() / layout.slides().get(Kind.VACANCY).dotPitch();
    BadgeStyle badgeStyle =
        layout
            .departures()
            .filter(d -> !d.rows().isEmpty())
            .map(d -> d.rows().get(0).badge())
            .orElse(VACANCY_BADGE);
    boolean frontRight = view.front().filter(PidsVacancyView.Front.RIGHT::equals).isPresent();
    var labels = view.labels();
    var fields =
        trainFields(
            view.badge(),
            view.arrival(),
            labels.minutes(),
            view.cars().size(),
            Map.of(
                "destination",
                view.destination(),
                "advice",
                labels.advice(),
                "many",
                labels.many(),
                "some",
                labels.some(),
                "few",
                labels.few()));
    return slide(
        layout,
        Kind.VACANCY,
        view.theme(),
        view.bandColors(),
        fields,
        (p, layer) -> {
          if (layer == Part.TRAIN_HEADER) {
            if (layout.slides().get(Kind.VACANCY).matrix()) {
              new PidsMatrixSlidePainter(p, width)
                  .train(view.badge(), view.destination(), view.arrival(), labels.minutes());
              return;
            }
            if (layout.slides().get(Kind.VACANCY).round() && width >= 3 * TILE) {
              new PidsRoundSlidePainter(p, width)
                  .train(view.badge(), view.destination(), view.arrival(), labels.minutes());
              return;
            }
            int left = VACANCY_INSET;
            int right = width - VACANCY_INSET;
            drawBadgeAt(p, left, VACANCY_TOP, badgeStyle, view.badge());
            int destinationRight =
                drawStackedArrival(
                    p,
                    view.arrival(),
                    view.labels().minutes(),
                    new TextStyle(CARD_TITLE, CARD_SMALL, 2),
                    VACANCY_NUMBER,
                    NOTICE_GAP,
                    0,
                    right,
                    VACANCY_TOP);
            int destX = left + badgeStyle.width() + VACANCY_INSET;
            int destWidth = destinationRight - VACANCY_INSET - destX;
            p.text(
                p.ellipsize(view.destination().primary(), CARD_TITLE, destWidth),
                CARD_TITLE,
                destX,
                VACANCY_TOP,
                p.theme.text());
            p.regular(
                p.ellipsizeWords(view.destination().secondary(), CARD_SMALL, destWidth),
                CARD_SMALL,
                destX,
                VACANCY_TOP + CARD_TITLE + 2,
                p.theme.muted(),
                false);
          } else if (layer == Part.LEGEND) {
            if (p.matrix) {
              new PidsMatrixSlidePainter(p, width).legend(labels);
            } else {
              drawVacancyFoot(p, labels, VACANCY_INSET, width - VACANCY_INSET);
            }
          } else if (layer instanceof Cars cars) {
            int left = cars.inset(), right = width - left;
            drawTrain(p, view.cars(), frontRight, left, right, cars);
            drawPlatformLine(p, cars, width);
          }
        });
  }

  /**
   * 解编页（站台屏轮播的一页，与空位页同一位置）：下一班列车在本站或前方某站分行（分开运行）时，画出整列车并按去向分段。
   *
   * <ul>
   *   <li>第一行：线路色牌与标题（“本次列车在 XX 分行”，中英两行，放不下改小一号再省略）；右侧多久到达，与空位页相同。色牌、标题与多久到达三者上下居中对齐。
   *   <li>列车：与空位页同一画法（等宽圆角车厢、车头小窗、短编组居中）。留下继续本交路的一段用线路色实心，解下另走的一段空心描线路色， 不靠颜色区分。
   *   <li>站台线：车厢下方一条线。
   *   <li>分段：站台线下方每段一个括号，括号下写这一段开往哪里（中英两行，对着这一段居中，相邻两段挤不下时往两边让）。色带与主页同一位置。
   * </ul>
   */
  public BufferedImage renderDivision(PidsLayout layout, PidsDivisionView view) {
    Objects.requireNonNull(layout, "layout");
    Objects.requireNonNull(view, "view");
    int width = layout.width() / layout.slides().get(Kind.DIVISION).dotPitch();
    BadgeStyle badgeStyle =
        layout
            .departures()
            .filter(d -> !d.rows().isEmpty())
            .map(d -> d.rows().get(0).badge())
            .orElse(VACANCY_BADGE);
    boolean frontRight = view.front().filter(PidsVacancyView.Front.RIGHT::equals).isPresent();
    var fields =
        trainFields(
            view.badge(),
            view.arrival(),
            view.minutes(),
            view.cars(),
            Map.of("title", view.title()));
    return slide(
        layout,
        Kind.DIVISION,
        view.theme(),
        view.bandColors(),
        fields,
        (p, layer) -> {
          if (layer == Part.TRAIN_HEADER) {
            if (layout.slides().get(Kind.DIVISION).matrix()) {
              new PidsMatrixSlidePainter(p, width)
                  .train(view.badge(), view.title(), view.arrival(), view.minutes());
              return;
            }
            if (layout.slides().get(Kind.DIVISION).round() && width >= 3 * TILE) {
              new PidsRoundSlidePainter(p, width)
                  .train(view.badge(), view.title(), view.arrival(), view.minutes());
              return;
            }
            int left = VACANCY_INSET;
            int right = width - VACANCY_INSET;
            // 色牌、标题（中英两行）与多久到达（中英两行）三者上下居中对齐
            int arrivalHeight = CARD_TITLE + 2 + CARD_SMALL;
            int headerHeight = Math.max(badgeStyle.height(), arrivalHeight);
            int center = VACANCY_TOP + headerHeight / 2;
            drawBadgeAt(p, left, center - badgeStyle.height() / 2, badgeStyle, view.badge());
            int titleRight =
                drawStackedArrival(
                    p,
                    view.arrival(),
                    view.minutes(),
                    new TextStyle(CARD_TITLE, CARD_SMALL, 2),
                    VACANCY_NUMBER,
                    NOTICE_GAP,
                    0,
                    right,
                    center - arrivalHeight / 2);
            int titleX = left + badgeStyle.width() + VACANCY_INSET;
            int titleWidth = titleRight - VACANCY_INSET - titleX;
            int titleSize =
                p.width(view.title().primary(), CARD_TITLE) <= titleWidth ? CARD_TITLE : CARD_TEXT;
            boolean english = !view.title().secondary().isBlank();
            int titleHeight = titleSize + (english ? 2 + CARD_SMALL : 0);
            int titleTop = center - titleHeight / 2;
            p.text(
                p.ellipsize(view.title().primary(), titleSize, titleWidth),
                titleSize,
                titleX,
                titleTop,
                p.theme.text());
            if (english) {
              p.regular(
                  p.ellipsizeWords(view.title().secondary(), CARD_SMALL, titleWidth),
                  CARD_SMALL,
                  titleX,
                  titleTop + titleSize + 2,
                  p.theme.muted(),
                  false);
            }
          } else if (layer instanceof Cars cars) {
            int left = cars.inset(), right = width - left;
            var spans =
                drawDividedTrain(
                    p, view.segments(), view.badge(), frontRight, left, right, cars, false);
            int below = drawPlatformLine(p, cars, width);
            if (layout.slides().get(Kind.DIVISION).matrix()) {
              new PidsMatrixSlidePainter(p, width)
                  .segments(view.segments(), spans, below, left, right);
            } else {
              drawSegmentLabels(p, view.segments(), spans, below, left, right, cars.centerInk());
            }
          }
        });
  }

  /** 车厢行与站台线共用边距，返回分段括号的起点。 */
  private int drawPlatformLine(Painter p, Cars cars, int width) {
    if (p.matrix) {
      int y = cars.y() + cars.height() + 2;
      p.fill(cars.inset(), y, width - 2 * cars.inset(), 1, p.theme.muted());
      return y + 1;
    }
    int y = cars.y() + cars.height() + VACANCY_PLATFORM_GAP;
    if (cars.dotPitch() == 1) {
      p.fill(cars.inset(), y, width - 2 * cars.inset(), VACANCY_PLATFORM, p.theme.muted());
    } else {
      for (int x = cars.inset() + cars.inset() % 2; x < width - cars.inset(); x += 2) {
        p.fill(x, y + y % 2, 1, 1, p.theme.muted());
      }
    }
    return y + VACANCY_PLATFORM;
  }

  /**
   * 分段示意图与空位页共用车厢几何。留下的一段实心，解下的一段空心，二者共用样式指定的颜色。
   *
   * @return 各段在屏幕上的左右缘（与 {@code segments} 同序）
   */
  List<int[]> drawDividedTrain(
      Painter p,
      List<PidsDivisionView.Segment> segments,
      PidsView.Badge badge,
      boolean frontRight,
      int left,
      int right,
      Cars style,
      boolean numbered) {
    int count = segments.stream().mapToInt(PidsDivisionView.Segment::cars).sum();
    List<int[]> spans = new ArrayList<>();
    if (count <= 0) {
      return spans;
    }
    int splits = (int) segments.stream().filter(PidsDivisionView.Segment::gapBefore).count();
    var strip = PidsCarStrip.fit(left, right, count, splits, style);
    int carWidth = strip.width();
    if (carWidth < 2 * style.dotPitch()) {
      return spans;
    }
    int background = p.theme.background();
    int color =
        switch (style.color()) {
          case "{train.line.color}" -> badge.lineColor();
          case "{train.badge.color}" -> badge.color();
          default -> paletteColor(p.theme, style.color());
        };
    // 空心段只有 1 像素描边，车色与底色对比不足时改用正文色。
    int stroke = contrast(color, background) >= 3.0 ? color : p.theme.text();
    int index = 0;
    int offset = 0;
    for (PidsDivisionView.Segment segment : segments) {
      if (segment.gapBefore() && index > 0) {
        offset += strip.split();
      }
      int spanLeft = Integer.MAX_VALUE;
      int spanRight = Integer.MIN_VALUE;
      for (int k = 0; k < segment.cars(); k++, index++) {
        int x = strip.x(index, offset, frontRight);
        spanLeft = Math.min(spanLeft, x);
        spanRight = Math.max(spanRight, x + carWidth);
        int outline =
            switch (segment.style()) {
              case SOLID -> color;
              case HOLLOW, DASHED -> stroke;
              case INACTIVE -> p.theme.muted();
            };
        boolean solid = segment.style() == PidsDivisionView.Style.SOLID;
        strip.body(p, x, segment.style(), outline);
        if (numbered) {
          String number = Integer.toString(index + 1);
          int ink = solid ? strip.ink(p, color) : p.theme.text();
          if (index == 0) {
            p.carWindow(strip, x, frontRight, ink, number, 12);
          }
          if (strip.labelFits(p, number, 12)) {
            p.carLabel(number, 12, x, carWidth, style, ink);
          }
        } else if (index == 0) {
          strip.window(p, x, frontRight, solid ? background : outline, 0, 0);
        }
        strip.finish(p, x);
      }
      spans.add(new int[] {spanLeft, spanRight});
    }
    return spans;
  }

  /** 两色的对比度（WCAG 口径）。 */
  private static double contrast(int first, int second) {
    double a = PidsTheme.relativeLuminance(first);
    double b = PidsTheme.relativeLuminance(second);
    return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
  }

  /** 站台线下方每段一个括号，括号下写这一段开往哪里；相邻两段挤不下时从左往右依次让开，仍放不下就省略。 */
  void drawSegmentLabels(
      Painter p,
      List<PidsDivisionView.Segment> segments,
      List<int[]> spans,
      int below,
      int left,
      int right,
      boolean centerInk) {
    if (spans.size() != segments.size()) {
      return;
    }
    int bracketTop = below + DIVISION_BRACKET_GAP;
    for (int[] span : spans) {
      int x0 = span[0] + 1;
      int x1 = span[1] - 1;
      p.fill(x0, bracketTop, 1, DIVISION_BRACKET, p.theme.muted());
      p.fill(x1 - 1, bracketTop, 1, DIVISION_BRACKET, p.theme.muted());
      p.fill(x0, bracketTop + DIVISION_BRACKET - 1, x1 - x0, 1, p.theme.muted());
    }
    // 屏幕上从左往右排：车头在右时段的顺序与屏幕顺序相反
    List<Integer> order = new ArrayList<>();
    for (int i = 0; i < spans.size(); i++) {
      order.add(i);
    }
    order.sort(java.util.Comparator.comparingInt(i -> spans.get(i)[0]));
    int top = below + DIVISION_BRACKET_GAP + DIVISION_BRACKET + 8;
    int cursor = left;
    for (int n = 0; n < order.size(); n++) {
      int i = order.get(n);
      PidsView.Names names = segments.get(i).destination();
      int share = n + 1 < order.size() ? spans.get(order.get(n + 1))[0] - cursor : right - cursor;
      // 不伸过屏幕右缘：前面的标签已把起点推到靠右时，这一段只剩到右缘的宽度
      int maxWidth = Math.min(Math.max(share, spans.get(i)[1] - spans.get(i)[0]), right - cursor);
      if (maxWidth <= 0) {
        continue;
      }
      String primary = p.ellipsize(names.primary(), CARD_TEXT, maxWidth);
      String secondary = p.ellipsizeWords(names.secondary(), CARD_SMALL, maxWidth);
      int labelWidth = Math.max(p.width(primary, CARD_TEXT), p.regularWidth(secondary, CARD_SMALL));
      int center = (spans.get(i)[0] + spans.get(i)[1]) / 2;
      int x = Math.max(cursor, Math.min(center - labelWidth / 2, right - labelWidth));
      if (centerInk) {
        p.aligned(primary, CARD_TEXT, x, top, labelWidth, CARD_TEXT, p.theme.text(), 1);
        p.aligned(
            secondary,
            CARD_SMALL,
            x,
            top + CARD_TEXT + 2,
            labelWidth,
            CARD_SMALL,
            p.theme.muted(),
            1,
            false);
      } else {
        int primaryX = x + (labelWidth - p.width(primary, CARD_TEXT)) / 2;
        int secondaryX = x + (labelWidth - p.regularWidth(secondary, CARD_SMALL)) / 2;
        p.text(primary, CARD_TEXT, primaryX, top, p.theme.text());
        p.regular(secondary, CARD_SMALL, secondaryX, top + CARD_TEXT + 2, p.theme.muted(), false);
      }
      cursor = x + labelWidth + VACANCY_INSET;
    }
  }

  /**
   * 多久到达，与左侧中英文两行等高：
   *
   * <ul>
   *   <li>分钟数与英文同基线，自中文字顶写到英文字底；其后“分 / min”上下叠放。分钟数伸过 {@code left} 时改用单位的字号， 仍放不下就不写单位、只写数字（空位页与
   *       2×1 停站屏共用）。
   *   <li>进站、停靠中：提示中英文上下叠放、靠右。
   *   <li>取消、回库不写。
   * </ul>
   *
   * @param unit 单位与提示的字号（上下叠放）
   * @param numberSize 分钟数字号
   * @param gap 分钟数与单位的间距
   * @param left 分钟数不能伸过的左缘
   * @param right 右缘
   * @param top 两行的顶边
   * @return 占用区域的左缘
   */
  int drawStackedArrival(
      Painter p,
      Arrival arrival,
      Names minutes,
      TextStyle unit,
      int numberSize,
      int gap,
      int left,
      int right,
      int top) {
    int secondaryTop = top + unit.size() + unit.gap();
    switch (arrival.mode()) {
      case COUNTDOWN -> {
        String number = Integer.toString(arrival.minutes());
        int color = p.color(arrival.minutesTone());
        int baseline = secondaryTop + p.baseline(minutes.secondary(), unit.secondarySize());
        int unitWidth =
            Math.max(
                p.width(minutes.primary(), unit.size()),
                p.regularWidth(minutes.secondary(), unit.secondarySize()));
        for (int size : List.of(numberSize, unit.size())) {
          int numberRight = right - unitWidth - gap;
          int numberLeft = numberRight - p.width(number, size);
          if (numberLeft >= left) {
            p.text(minutes.primary(), unit.size(), right - unitWidth, top, p.theme.text());
            p.regular(
                minutes.secondary(),
                unit.secondarySize(),
                right - unitWidth,
                secondaryTop,
                p.theme.muted(),
                false);
            p.textRight(number, size, numberRight, baseline - p.baseline(number, size), color);
            return numberLeft;
          }
        }
        p.textRight(number, numberSize, right, baseline - p.baseline(number, numberSize), color);
        return right - p.width(number, numberSize);
      }
      case HIGHLIGHT -> {
        Names text = arrival.status().map(Label::text).orElse(new Names("", ""));
        int width =
            Math.max(
                p.width(text.primary(), unit.size()),
                p.regularWidth(text.secondary(), unit.secondarySize()));
        // 中英文按墨迹右缘对齐：中文字形右边自带留白，按步进宽度对齐时英文会多伸出一两个像素
        p.textInkRight(text.primary(), unit.size(), right, top, p.theme.text());
        p.regularInkRight(
            text.secondary(), unit.secondarySize(), right, secondaryTop, p.theme.muted());
        return right - width;
      }
      default -> {
        return right;
      }
    }
  }

  /** 列车示意图：各节等宽的圆角矩形，按座位情况着色、块内写空位数；车头一节在前进方向一端挖一个小窗。 短编组整列居中。 */
  private void drawTrain(
      Painter p,
      List<PidsVacancyView.Car> cars,
      boolean frontRight,
      int left,
      int right,
      Cars style) {
    int count = cars.size();
    if (count == 0) {
      return;
    }
    var strip = PidsCarStrip.fit(left, right, count, 0, style);
    int carWidth = strip.width();
    if (carWidth < 2 * style.dotPitch()) {
      return;
    }
    var label = style.label();
    int rowSize = label.size();
    if (label.uniform()) {
      // 按最宽的车厢标注选择同一字号，避免一位数和两位数在同一排忽大忽小。
      for (int i = 0; i < count; i++) {
        String value = label.resolve(i + 1, vacantText(cars.get(i)));
        rowSize = Math.min(rowSize, strip.labelSize(p, value, rowSize));
      }
    }
    for (int i = 0; i < count; i++) {
      int x = strip.x(i, 0, frontRight);
      PidsVacancyView.Car car = cars.get(i);
      int color = levelColor(p.theme, car.level());
      boolean hollow = car.level() == PidsVacancyView.Level.NONE;
      boolean outlined = hollow || style.outline();
      strip.body(
          p, x, outlined ? PidsDivisionView.Style.HOLLOW : PidsDivisionView.Style.SOLID, color);
      if (!hollow && outlined) {
        strip.sill(p, x, color);
      }
      String vacant = vacantText(car);
      String seats = label.resolve(i + 1, vacant);
      int size = p.matrix ? strip.labelSize(p, seats, rowSize) : rowSize;
      if (!strip.labelFits(p, seats, size)) {
        seats = vacant;
        size =
            p.matrix ? strip.labelSize(p, seats, rowSize) : label.uniform() ? rowSize : CARD_TEXT;
      }
      if (i == 0) {
        int window = outlined ? color : p.theme.background();
        if (size == 5) {
          strip.window(p, x, frontRight, window, seats.length() * 4 - 1, 5);
        } else {
          p.carWindow(strip, x, frontRight, window, seats, size);
        }
      }
      if (strip.labelFits(p, seats, size)) {
        p.carLabel(
            seats,
            size,
            x,
            carWidth,
            style,
            hollow ? p.theme.muted() : outlined ? color : strip.ink(p, color));
      }
      strip.finish(p, x);
    }
  }

  /** 预排版与实际绘制使用相同的空位占位符。 */
  private static String vacantText(PidsVacancyView.Car car) {
    return car.level() == PidsVacancyView.Level.NONE ? "-" : Integer.toString(car.vacant());
  }

  /** 图元和分行车厢在绘制时共用当前昼夜主题，显式 RGB 则保持原值。 */
  private static int paletteColor(PidsTheme theme, String color) {
    return switch (color) {
      case "text" -> theme.text();
      case "muted" -> theme.muted();
      case "panel" -> theme.panel();
      case "outline" -> theme.outline();
      case "background" -> theme.background();
      case "red" -> theme.red();
      case "amber" -> theme.amber();
      case "info" -> theme.info();
      case "green" -> theme.green();
      default -> Integer.parseInt(color.substring(1), 16);
    };
  }

  static int levelColor(PidsTheme theme, PidsVacancyView.Level level) {
    return switch (level) {
      case MANY -> theme.green();
      case SOME -> theme.amber();
      case FEW -> theme.red();
      case NONE -> theme.outline();
    };
  }

  /** 底行：左侧提示（中英文叠放），右侧图例（色块 + 中英文叠放），从右往左排。 */
  private void drawVacancyFoot(Painter p, PidsVacancyView.Labels labels, int left, int right) {
    int top = VACANCY_FOOT_TOP;
    int x = right;
    List<Names> names = List.of(labels.few(), labels.some(), labels.many());
    List<PidsVacancyView.Level> levels =
        List.of(PidsVacancyView.Level.FEW, PidsVacancyView.Level.SOME, PidsVacancyView.Level.MANY);
    for (int i = 0; i < names.size(); i++) {
      Names item = names.get(i);
      int itemWidth =
          Math.max(
              p.width(item.primary(), CARD_SMALL), p.regularWidth(item.secondary(), CARD_SMALL));
      x -= itemWidth;
      p.text(item.primary(), CARD_SMALL, x, top, p.theme.text());
      p.regular(item.secondary(), CARD_SMALL, x, top + CARD_SMALL + 2, p.theme.muted(), false);
      x -= VACANCY_CHIP + 3;
      p.fill(x, top + 1, VACANCY_CHIP, VACANCY_CHIP, levelColor(p.theme, levels.get(i)));
      x -= VACANCY_INSET;
    }
    int adviceWidth = x - left;
    p.text(
        p.ellipsize(labels.advice().primary(), CARD_TEXT, adviceWidth),
        CARD_TEXT,
        left,
        top,
        p.theme.text());
    p.regular(
        p.ellipsizeWords(labels.advice().secondary(), CARD_SMALL, adviceWidth),
        CARD_SMALL,
        left,
        top + CARD_TEXT + 2,
        p.theme.muted(),
        false);
  }

  /** 布局里的线路色带（宣传页、空位页与主页同一位置）。 */
  private static Optional<PidsLayout.LineBand> lineBand(PidsLayout layout) {
    return layout.widgets().stream()
        .filter(PidsLayout.LineBand.class::isInstance)
        .map(PidsLayout.LineBand.class::cast)
        .findFirst();
  }

  /** 在灯阵画布上将 48 格的矢量图标直接栅格化为 24 格，文字不参与坐标变换。 */
  static void matrixNoticeIcon(Painter p, PidsNotice notice, int x, int y, int rgb) {
    var saved = p.g.getTransform();
    try {
      p.g.translate(x, y);
      p.g.scale(0.5, 0.5);
      drawNoticeIcon(p, notice, 0, 0, rgb);
    } finally {
      p.g.setTransform(saved);
    }
  }

  /** 48×48 像素图标，坐标都是整数，笔画与像素对齐。 */
  static void drawNoticeIcon(Painter p, PidsNotice notice, int x, int y, int rgb) {
    switch (notice) {
      case ORDER -> {
        // 上方向左、下方向右的两支箭头：先下后上
        p.triangle(new int[] {x + 3, x + 15, x + 15}, new int[] {y + 13, y + 4, y + 22}, rgb);
        p.fill(x + 15, y + 9, 29, 9, rgb);
        p.triangle(new int[] {x + 45, x + 33, x + 33}, new int[] {y + 35, y + 26, y + 44}, rgb);
        p.fill(x + 4, y + 31, 29, 9, rgb);
      }
      case QUEUE -> {
        for (int i = 0; i < 3; i++) {
          p.fill(x + 4 + i * 16, y + 7, 8, 8, rgb);
          p.fill(x + 1 + i * 16, y + 19, 14, 22, rgb);
        }
      }
      case DOORS -> {
        p.fill(x + 4, y + 4, 17, 40, rgb);
        p.fill(x + 27, y + 4, 17, 40, rgb);
        p.fill(x + 23, y + 18, 2, 12, rgb);
      }
      case CHECK -> {
        // 立在杆上的方向牌，牌面一支向右的箭头：确认终点
        p.fill(x + 2, y + 6, 44, 3, rgb);
        p.fill(x + 2, y + 27, 44, 3, rgb);
        p.fill(x + 2, y + 6, 3, 24, rgb);
        p.fill(x + 43, y + 6, 3, 24, rgb);
        p.fill(x + 10, y + 16, 16, 4, rgb);
        p.triangle(new int[] {x + 26, x + 36, x + 26}, new int[] {y + 11, y + 18, y + 25}, rgb);
        p.fill(x + 21, y + 30, 6, 12, rgb);
        p.fill(x + 13, y + 41, 22, 3, rgb);
      }
      case GAP -> {
        // 站台与车厢地板之间的空隙，上方向下的箭头指着它：注意间隙
        p.fill(x + 22, y + 2, 4, 12, rgb);
        p.triangle(new int[] {x + 15, x + 33, x + 24}, new int[] {y + 14, y + 14, y + 24}, rgb);
        p.fill(x + 2, y + 30, 17, 14, rgb);
        p.fill(x + 29, y + 26, 17, 18, rgb);
      }
      case PASSING -> {
        p.fill(x + 20, y + 4, 8, 28, rgb);
        p.fill(x + 20, y + 36, 8, 8, rgb);
      }
    }
  }

  /** 英文按词排成最多 {@code maxLines} 行，放不下的部分在最后一行省略。 */
  private List<String> wordLines(String text, int size, int maxWidth, int maxLines, Painter p) {
    List<String> lines = new ArrayList<>();
    String rest = text.strip();
    while (!rest.isEmpty() && lines.size() < maxLines - 1) {
      int cut = rest.length();
      while (p.regularWidth(rest.substring(0, cut), size) > maxWidth) {
        int space = rest.lastIndexOf(' ', cut - 1);
        if (space <= 0) {
          break;
        }
        cut = space;
      }
      if (p.regularWidth(rest.substring(0, cut), size) > maxWidth) {
        break;
      }
      lines.add(rest.substring(0, cut).strip());
      rest = rest.substring(cut).strip();
    }
    if (!rest.isEmpty()) {
      lines.add(p.ellipsizeWords(rest, size, maxWidth));
    }
    return lines;
  }

  BufferedImage paint(
      int width, int height, PidsTheme theme, int boldFrom, Consumer<Painter> body) {
    return paint(width, height, 1, theme, boldFrom, body);
  }

  /** 字形测量、裁剪和图层合成都在逻辑画布上完成。连续像素直接复用成图，点阵只在输出时展开一次。 */
  private BufferedImage paint(
      int width, int height, int pitch, PidsTheme theme, int boldFrom, Consumer<Painter> body) {
    BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = image.createGraphics();
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
      g.setRenderingHint(
          RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
      g.setRenderingHint(
          RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
      Painter painter = new Painter(g, theme, boldFrom, pitch > 1);
      painter.fill(0, 0, width, height, theme.background());
      body.accept(painter);
    } finally {
      g.dispose();
    }
    return pitch == 1 ? image : expandDots(image, pitch, theme.background());
  }

  /** 新建的 RGB 画布连续存储。每格写入一个地图像素，格间始终保留主题的熄灯色。 */
  private static BufferedImage expandDots(BufferedImage cells, int pitch, int background) {
    int width = cells.getWidth() * pitch;
    var output = new BufferedImage(width, cells.getHeight() * pitch, BufferedImage.TYPE_INT_RGB);
    int[] src = ((DataBufferInt) cells.getRaster().getDataBuffer()).getData();
    int[] dst = ((DataBufferInt) output.getRaster().getDataBuffer()).getData();
    Arrays.fill(dst, background);
    int index = 0;
    for (int y = 0; y < cells.getHeight(); y++) {
      int row = y * pitch * width;
      for (int x = 0; x < width; x += pitch) {
        dst[row + x] = src[index++];
      }
    }
    return output;
  }

  /**
   * 渲染 2×1 停站屏：站台号、时钟、停站表（{@link PidsStopListPainter}）与线路色带（布局校验不许停站屏带其他组件）。
   *
   * <p>停站多时按布局的每页行数取 {@link PidsStopListView#page()} 这一页。
   */
  public BufferedImage renderStopList(PidsLayout layout, PidsStopListView view) {
    Objects.requireNonNull(layout, "layout");
    Objects.requireNonNull(view, "view");
    return renderStopListPage(
        layout,
        view.theme(),
        view.platforms(),
        view.clock(),
        view.bandColors(),
        (painter, list) -> painter.draw(list, view));
  }

  /** 渲染 2×1 停站屏的后续列车页：站台号、时钟、色带与停站表页相同，停站表组件的位置改画后续几班车。 */
  public BufferedImage renderFollowing(PidsLayout layout, PidsFollowingView view) {
    Objects.requireNonNull(layout, "layout");
    Objects.requireNonNull(view, "view");
    return renderStopListPage(
        layout,
        view.theme(),
        view.platforms(),
        view.clock(),
        view.bandColors(),
        (painter, list) -> painter.drawFollowing(list, view));
  }

  /** 渲染线路运行状况屏：时钟与状况表（{@link PidsLineStatusPainter}；布局校验不许状况屏带其他组件）。 */
  public BufferedImage renderLineStatus(PidsLayout layout, PidsLineStatusView view) {
    Objects.requireNonNull(layout, "layout");
    Objects.requireNonNull(view, "view");
    return paint(
        layout.width(),
        layout.height(),
        view.theme(),
        layout.boldFrom(),
        p -> {
          for (PidsLayout.Widget widget : layout.widgets()) {
            if (widget instanceof PidsLayout.Clock clock) {
              drawClock(p, clock, view.clock());
            } else if (widget instanceof PidsLayout.LineStatus status) {
              new PidsLineStatusPainter(p).draw(layout, status, view);
            }
          }
        });
  }

  /** 渲染站场图屏：站名、时钟、站场图与图例（{@link PidsYardPainter}；布局校验不许站场图屏带其他组件）。 */
  public BufferedImage renderYard(PidsLayout layout, PidsYardView view) {
    Objects.requireNonNull(layout, "layout");
    Objects.requireNonNull(view, "view");
    return paint(
        layout.width(),
        layout.height(),
        view.theme(),
        layout.boldFrom(),
        p -> {
          PidsYardPainter yard = new PidsYardPainter(p);
          for (PidsLayout.Widget widget : layout.widgets()) {
            if (widget instanceof PidsLayout.Clock clock) {
              drawClock(p, clock, view.clock());
            } else if (widget instanceof PidsLayout.StationTitle title) {
              drawStationTitle(p, title, view.title());
            } else if (widget instanceof PidsLayout.Yard diagram) {
              yard.draw(diagram, view);
            } else if (widget instanceof PidsLayout.YardLegend legend) {
              yard.drawLegend(legend, view);
            }
          }
        });
  }

  /**
   * 渲染信号员控制台（{@code signalbox-*} 布局）：站场图屏的站名、时钟、站场图之外，标题栏另画模式牌、值守者、呼叫牌与临时提示，
   * 站场图上叠画计划进路、排列中的进路、入口信号与可改停的股道，下面是列车表与操作按钮（{@link PidsSignalboxPainter}）。
   *
   * <p>没有控制台数据时只画站场图，列车表的位置写说明。
   */
  public BufferedImage renderSignalbox(PidsLayout layout, SignalboxView view) {
    Objects.requireNonNull(layout, "layout");
    Objects.requireNonNull(view, "view");
    PidsSignalboxPlan plan =
        PidsSignalboxPlan.of(layout, view, new PidsTextMeasure(fonts, layout.boldFrom()));
    return paint(
        layout.width(),
        layout.height(),
        view.yard().theme(),
        layout.boldFrom(),
        p -> {
          PidsYardPainter yard = new PidsYardPainter(p);
          PidsSignalboxPainter console = new PidsSignalboxPainter(p, plan);
          for (PidsLayout.Widget widget : layout.widgets()) {
            if (widget instanceof PidsLayout.Clock clock) {
              drawClock(p, clock, view.yard().clock());
            } else if (widget instanceof PidsLayout.StationTitle title) {
              drawStationTitle(p, title, view.yard().title());
            } else if (widget instanceof PidsLayout.Yard diagram) {
              yard.draw(diagram, view.yard(), console.overlay(yard));
            } else if (widget instanceof PidsLayout.YardLegend legend) {
              yard.drawLegend(legend, view.yard());
            } else if (widget instanceof PidsLayout.TrainList list) {
              console.drawTrainList(list);
            } else if (widget instanceof PidsLayout.SignalButtons buttons) {
              console.drawButtons(buttons);
            }
          }
          console.drawHeader();
        });
  }

  /**
   * 信号员控制台上 ({@code x}, {@code y}) 处右键点到的东西。与 {@link #renderSignalbox} 用同一份版面推出，不依赖画的过程。
   *
   * @param layout 布局
   * @param view 屏幕上正显示的一帧
   * @param x 整块屏幕的像素横坐标
   * @param y 整块屏幕的像素纵坐标
   */
  public ConsoleTarget signalboxTarget(PidsLayout layout, SignalboxView view, int x, int y) {
    Objects.requireNonNull(layout, "layout");
    Objects.requireNonNull(view, "view");
    return PidsSignalboxPlan.of(layout, view, new PidsTextMeasure(fonts, layout.boldFrom()))
        .target(x, y);
  }

  /** 停站屏的一页：按布局画站台号（不写“站台”二字）、时钟、色带，停站表组件交给 {@code body}。 */
  private BufferedImage renderStopListPage(
      PidsLayout layout,
      PidsTheme theme,
      List<String> platforms,
      String clockText,
      List<Integer> bandColors,
      BiConsumer<PidsStopListPainter, PidsLayout.StopList> body) {
    return paint(
        layout.width(),
        layout.height(),
        theme,
        layout.boldFrom(),
        p -> {
          for (PidsLayout.Widget widget : layout.widgets()) {
            if (widget instanceof PidsLayout.Platform platform) {
              drawPlatform(p, platform, platforms, new Names("", ""));
            } else if (widget instanceof PidsLayout.LineBand band) {
              drawLineBand(p, band, bandColors);
            } else if (widget instanceof PidsLayout.Clock clock) {
              drawClock(p, clock, clockText);
            } else if (widget instanceof PidsLayout.StopList list) {
              body.accept(new PidsStopListPainter(this, p), list);
            }
          }
        });
  }

  private void drawWidget(Painter p, PidsLayout.Widget widget, PidsView view) {
    if (widget instanceof PidsLayout.Platform platform) {
      drawPlatform(p, platform, view.platforms(), view.labels().platform());
    } else if (widget instanceof PidsLayout.Clock clock) {
      drawClock(p, clock, view.clock());
    } else if (widget instanceof PidsLayout.LineBand band) {
      drawLineBand(p, band, view.bandColors());
    } else if (widget instanceof PidsLayout.StationTitle title) {
      view.station().ifPresent(names -> drawStationTitle(p, title, names));
    } else if (widget instanceof PidsLayout.LineStrip strip) {
      drawLineStrip(p, strip, view.lines());
    } else if (widget instanceof Departures departures) {
      drawDepartures(p, departures, view);
    } else if (widget instanceof PidsElement element) {
      drawElement(p, element, view);
    }
  }

  /** 绑定只读本屏已过滤的行。没有对应班次时连同该行的静态装饰一起跳过。 */
  private void drawElement(Painter p, PidsElement element, PidsView view) {
    if (element.index() >= view.rows().size()) {
      return;
    }
    Optional<PidsView.Row> row =
        element.index() < 0 ? Optional.empty() : Optional.of(view.rows().get(element.index()));
    if (!element.visible(view, row)) {
      return;
    }
    if (element.content() == PidsElement.Content.ARRIVAL_CELL) {
      p.arrivalCell(
          element.x(),
          element.y(),
          element.width(),
          element.height(),
          row.orElseThrow().arrival(),
          view.labels().minutes());
      return;
    }
    if (element.content() == PidsElement.Content.LINE_BADGE) {
      var train = row.orElseThrow();
      var badge = train.badge();
      p.lineBadge(
          element.x(),
          element.y(),
          element.width(),
          element.height(),
          badge.code(),
          element.arrivalFill() ? train.arrival().inkOnHighlight(badge.color()) : badge.color(),
          badge.hollow());
      return;
    }
    if (element.content() == PidsElement.Content.GROUP_PLATFORM) {
      p.groupPlatform(element, row.orElseThrow());
      return;
    }
    drawPrimitive(p, element, row, text -> text.resolve(view, row));
  }

  private void drawPrimitive(
      Painter p,
      PidsElement element,
      Optional<PidsView.Row> row,
      Function<PidsElement.Text, String> resolve) {
    int color =
        switch (element.color()) {
          case "{train.line.color}" -> row.orElseThrow().badge().lineColor();
          case "{train.badge.color}" -> row.orElseThrow().badge().color();
          case "{train.badge.ink}" -> PidsTheme.textOn(row.orElseThrow().badge().color());
          case "{train.status.color}" -> row.orElseThrow()
              .arrival()
              .status()
              .map(label -> p.color(label.tone()))
              .orElse(p.theme.text());
          default -> paletteColor(p.theme, element.color());
        };
    if (element.arrivalFill()) {
      var arrival = row.orElseThrow().arrival();
      if (element.text().isPresent()) {
        color = arrival.inkOnHighlight(color);
      } else if (element.color().equals("background") || element.color().equals("panel")) {
        color = arrival.highlightColor().orElse(color);
      }
    }
    if (element.text().isEmpty()) {
      p.fill(element.x(), element.y(), element.width(), element.height(), color);
      return;
    }
    var text = element.text().get();
    int size = element.height();
    String source = resolve.apply(text);
    // 按实际像素字体逐档缩小，固定原盒子的中心线，最小字号仍过宽才省略。
    while (size > text.minimum() && text.minimum() > 0 && p.width(source, size) > element.width()) {
      do {
        size--;
      } while (size > text.minimum() && !PidsFonts.supports(size));
    }
    String value =
        text.wordOverflow()
            ? p.ellipsizeWords(source, size, element.width())
            : p.ellipsize(source, size, element.width());
    if (value.isEmpty()) {
      return;
    }
    int align =
        switch (text.align()) {
          case LEFT -> 0;
          case CENTER -> 1;
          case RIGHT -> 2;
        };
    var clip = p.g.getClip();
    try {
      p.g.clipRect(element.x(), element.y(), element.width(), element.height());
      p.aligned(
          value, size, element.x(), element.y(), element.width(), element.height(), color, align);
    } finally {
      p.g.setClip(clip);
    }
  }

  private static void drawClock(Painter p, PidsLayout.Clock clock, String text) {
    if (clock.align() == PidsLayout.Align.RIGHT) {
      p.textRight(text, clock.size(), clock.x(), clock.y(), p.theme.text());
    } else {
      p.text(text, clock.size(), clock.x(), clock.y(), p.theme.text());
    }
  }

  // ─── 站台号、色带、站名、换乘条 ───────────────────────────────────────────────

  /** 色带按线路条数等分；没有线路时铺面板色。 */
  private void drawLineBand(Painter p, PidsLayout.LineBand band, List<Integer> colors) {
    if (colors.isEmpty()) {
      p.fill(band.x(), band.y(), band.width(), band.height(), p.theme.panel());
      return;
    }
    int segment = band.width() / colors.size();
    for (int i = 0; i < colors.size(); i++) {
      int x = band.x() + i * segment;
      int width = i == colors.size() - 1 ? band.x() + band.width() - x : segment;
      p.fill(x, band.y(), width, band.height(), colors.get(i));
    }
  }

  /** 每个站台一个反白方块，按布局的每行个数排开，至多 {@code max} 个；标签跟在最后一行方块下面，标签字号为 0 时不写。 */
  private void drawPlatform(
      Painter p, PidsLayout.Platform platform, List<String> numbers, Names caption) {
    List<String> platforms = numbers.subList(0, Math.min(numbers.size(), platform.max()));
    if (platforms.isEmpty()) {
      return;
    }
    int box = platform.box();
    boolean right = platform.align() == PidsLayout.Align.RIGHT;
    for (int i = 0; i < platforms.size(); i++) {
      int column = i % platform.perRow();
      int x;
      if (right) {
        // 靠右：每行最后一个方块贴右缘（最后一行不满时也贴右缘）
        int row = i / platform.perRow();
        int inRow = Math.min(platform.perRow(), platforms.size() - row * platform.perRow());
        x = platform.x() - (inRow - column) * (box + platform.gap()) + platform.gap();
      } else {
        x = platform.x() + column * (box + platform.gap());
      }
      int y = platform.y() + (i / platform.perRow()) * (box + platform.gap());
      p.fill(x, y, box, box, p.theme.inverseBackground());
      // 站台号原字号放不下时（如“12”“A1”）改用 12 号，仍放不下再省略
      String label = platforms.get(i);
      int size = platform.numberSize();
      if (p.width(label, size) > box - STROKE && size > CARD_TEXT) {
        size = CARD_TEXT;
      }
      p.textCentered(
          p.ellipsize(label, size, box - STROKE),
          size,
          x + box / 2,
          y + (box - size) / 2,
          p.theme.inverseText());
    }
    if (platform.label().size() <= 0) {
      return;
    }
    int rows = (platforms.size() + platform.perRow() - 1) / platform.perRow();
    int top = platform.y() + rows * box + (rows - 1) * platform.gap() + platform.labelGap();
    if (right) {
      // 靠右的标签往左伸：最多伸到画布左缘，放不下时省略
      TextStyle style = platform.label();
      p.textInkRight(
          p.ellipsize(caption.primary(), style.size(), platform.x()),
          style.size(),
          platform.x(),
          top,
          p.theme.text());
      if (style.hasSecondary() && !caption.secondary().isEmpty()) {
        p.regularInkRight(
            p.ellipsizeWords(caption.secondary(), style.secondarySize(), platform.x()),
            style.secondarySize(),
            platform.x(),
            top + style.size() + style.gap(),
            p.theme.muted());
      }
      return;
    }
    p.stacked(caption, platform.label(), platform.x(), top, p.theme.text(), p.theme.muted());
  }

  private void drawStationTitle(Painter p, PidsLayout.StationTitle title, Names names) {
    int baseline = title.y() + p.baseline(names.primary(), title.sizes().get(0));
    int secondaryWidth = p.regularWidth(names.secondary(), title.secondarySize());
    int gap = names.secondary().isEmpty() ? 0 : title.gap();
    int size =
        title.sizes().stream()
            .filter(
                candidate ->
                    p.width(names.primary(), candidate) + gap + secondaryWidth <= title.width())
            .findFirst()
            .orElse(title.sizes().getLast());
    String primary = p.ellipsize(names.primary(), size, title.width());
    p.textAtBaseline(
        primary, p.font(names.primary(), size), title.x(), baseline, p.theme.text(), p.bold(size));
    // 长枢纽名先用尽主标题的候选字号，再缩小译名。余宽不足时按词截断，始终避开时钟。
    int offset = p.width(primary, size) + gap;
    int room = title.width() - offset;
    if (!names.secondary().isBlank() && room > 0) {
      int secondarySize = p.fittedSize(names.secondary(), room, title.secondarySize());
      p.textAtBaseline(
          p.ellipsizeWords(names.secondary(), secondarySize, room),
          p.font(names.secondary(), secondarySize),
          title.x() + offset,
          baseline,
          p.theme.muted(),
          false);
    }
  }

  private void drawLineStrip(Painter p, PidsLayout.LineStrip strip, List<PidsView.LineChip> lines) {
    if (lines.isEmpty()) {
      return;
    }
    int segment = strip.width() / lines.size();
    for (int i = 0; i < lines.size(); i++) {
      PidsView.LineChip line = lines.get(i);
      int x = strip.x() + i * segment;
      int width = i == lines.size() - 1 ? strip.x() + strip.width() - x : segment;
      p.fill(x, strip.y(), width, strip.bandHeight(), line.color());
      int chipX = x + strip.inset();
      int tickTop = strip.y() + strip.bandHeight();
      p.fill(
          chipX + strip.tickOffset(), tickTop, strip.tickWidth(), strip.tickHeight(), line.color());
      int chipTop = tickTop + strip.tickHeight();
      int codeWidth = p.width(line.code(), strip.chipSize());
      int chipWidth = codeWidth + strip.chipPadding() * 2;
      p.fill(chipX, chipTop, chipWidth, strip.chipHeight(), line.color());
      p.text(
          line.code(),
          strip.chipSize(),
          chipX + strip.chipPadding(),
          chipTop + (strip.chipHeight() - strip.chipSize()) / 2,
          PidsTheme.textOn(line.color()));
      int nameX = chipX + chipWidth + strip.nameGap();
      p.clip(x, chipTop, width, strip.chipHeight());
      p.inline(
          line.name(),
          strip.name(),
          nameX,
          chipTop + (strip.chipHeight() - strip.name().size()) / 2,
          x + width - nameX,
          p.theme.text(),
          p.theme.muted());
      p.unclip();
    }
  }

  // ─── 到发表 ─────────────────────────────────────────────────────────────────

  private void drawDepartures(Painter p, Departures departures, PidsView view) {
    departures.header().ifPresent(header -> drawHeader(p, departures, header, view.labels()));
    int y = departures.firstRowY();
    int messageIndex = 0;
    for (int i = 0; i < departures.rowCapacity(); i++) {
      RowStyle style = departures.styleOf(i);
      if (style.divider() > 0) {
        p.fill(departures.x(), y, departures.width(), style.divider(), p.theme.panel());
      }
      int top = y + style.divider();
      int height = style.height() - style.divider();
      if (style.panel()) {
        p.fill(departures.x(), top, departures.width(), height, p.theme.panel());
      }
      Cell cell = new Cell(departures, style, top, height);
      if (i < view.rows().size()) {
        drawRow(p, cell, view.rows().get(i), view.labels());
      } else if (messageIndex < view.emptyMessages().size()) {
        drawNoMoreTrains(p, cell, view.emptyMessages().get(messageIndex));
        messageIndex++;
      }
      y += style.height() + style.gap();
    }
  }

  private void drawHeader(
      Painter p, Departures departures, PidsLayout.Header header, PidsView.Labels labels) {
    PidsLayout.Columns columns = departures.columns();
    int top = departures.y() + (header.height() - header.label().size()) / 2;
    drawHeaderLabel(p, departures, columns.badge(), header, labels.headerLine(), top);
    drawHeaderLabel(p, departures, columns.destination(), header, labels.headerDestination(), top);
    columns
        .platform()
        .ifPresent(
            column -> drawHeaderLabel(p, departures, column, header, labels.headerPlatform(), top));
    drawHeaderLabel(p, departures, columns.arrival(), header, labels.headerArrival(), top);
  }

  private void drawHeaderLabel(
      Painter p,
      Departures departures,
      Column column,
      PidsLayout.Header header,
      Names label,
      int top) {
    int x = departures.x() + column.x() + header.inset();
    p.inline(
        label,
        header.label(),
        x,
        top,
        column.width() - header.inset(),
        p.theme.muted(),
        p.theme.muted());
  }

  private void drawRow(Painter p, Cell cell, PidsView.Row row, PidsView.Labels labels) {
    PidsLayout.Columns columns = cell.departures.columns();
    p.clip(cell.columnX(columns.badge()), cell.top, columns.badge().width(), cell.height);
    drawBadge(p, cell, columns.badge(), cell.style.badge(), row.badge());
    p.clip(
        cell.columnX(columns.destination()), cell.top, columns.destination().width(), cell.height);
    drawDestination(p, cell, columns.destination(), cell.style.destination(), row.destination());
    if (columns.platform().isPresent()) {
      Column column = columns.platform().get();
      p.clip(cell.columnX(column), cell.top, column.width(), cell.height);
      drawPlatformCell(p, cell, column, cell.style.platform(), row.platform(), labels.platform());
    }
    p.clip(cell.columnX(columns.arrival()), cell.top, columns.arrival().width(), cell.height);
    drawArrival(p, cell, columns.arrival(), cell.style.arrival(), row.arrival(), labels.minutes());
    p.unclip();
  }

  private void drawBadge(
      Painter p, Cell cell, Column column, BadgeStyle style, PidsView.Badge badge) {
    int x =
        style.inset() < 0
            ? cell.columnX(column) + (column.width() - style.width()) / 2
            : cell.columnX(column) + style.inset();
    drawBadgeAt(p, x, cell.top + (cell.height - style.height()) / 2, style, badge);
  }

  void drawBadgeAt(Painter p, int x, int y, BadgeStyle style, PidsView.Badge badge) {
    if (p.theme.roundLineBadges()) {
      p.lineBadge(x, y, style.width(), style.height(), badge.code(), badge.color(), badge.hollow());
      return;
    }
    int ink;
    if (badge.hollow()) {
      p.outline(x, y, style.width(), style.height(), badge.color());
      ink = badge.color();
    } else {
      p.fill(x, y, style.width(), style.height(), badge.color());
      ink = PidsTheme.textOn(badge.color());
    }
    int codeWidth = badge.type().isPresent() ? style.codeWidth() : style.width();
    p.textCentered(
        badge.code(),
        style.codeSize(),
        x + codeWidth / 2,
        y + (style.height() - style.codeSize()) / 2,
        ink);
    if (badge.type().isEmpty()) {
      return;
    }
    p.fill(x + codeWidth, y, STROKE, style.height(), ink);
    int typeX = x + codeWidth + STROKE;
    int typeWidth = style.width() - codeWidth - STROKE;
    List<String> chars =
        badge.type().get().codePoints().limit(2).mapToObj(Character::toString).toList();
    int block = chars.size() * style.typeSize() + (chars.size() - 1) * style.typeGap();
    int charTop = y + (style.height() - block) / 2;
    for (String ch : chars) {
      p.textCentered(ch, style.typeSize(), typeX + typeWidth / 2, charTop, ink);
      charTop += style.typeSize() + style.typeGap();
    }
  }

  private void drawDestination(
      Painter p, Cell cell, Column column, DestinationStyle style, PidsView.Destination dest) {
    int x = cell.columnX(column) + style.inset();
    int available = column.width() - style.inset();
    int primaryColor = dest.tone() == Tone.MUTED ? p.theme.muted() : p.color(dest.tone());
    int secondaryColor = p.theme.muted();
    TextStyle text = style.text();
    Names names = dest.names();
    if (style.inline()) {
      int top = cell.top + (cell.height - text.size()) / 2;
      int room = available - p.width(names.primary(), text.size()) - text.gap();
      p.inline(
          names.primary(),
          secondary(names, dest, text, room),
          text,
          x,
          top,
          available,
          primaryColor,
          secondaryColor,
          dest.struck());
      return;
    }
    Secondary second = secondary(names, dest, text, available);
    if (p.width(names.primary(), text.size()) <= available) {
      p.stackedIn(
          names.primary(),
          second,
          text,
          x,
          cell,
          available,
          primaryColor,
          secondaryColor,
          dest.struck());
      return;
    }
    if (style.wrap()) {
      Optional<List<String>> lines =
          splitInTwo(
              p.font(names.primary(), text.size()),
              names.primary(),
              available - (p.bold(text.size()) ? 1 : 0));
      if (lines.isPresent() && text.size() * 2 + text.gap() <= cell.height) {
        int top = cell.top + (cell.height - text.size() * 2 - text.gap()) / 2;
        p.text(lines.get().get(0), text.size(), x, top, primaryColor, dest.struck());
        p.text(
            lines.get().get(1),
            text.size(),
            x,
            top + text.size() + text.gap(),
            primaryColor,
            dest.struck());
        return;
      }
    }
    if (style.fallbackSize() > 0) {
      TextStyle fallback = new TextStyle(style.fallbackSize(), text.secondarySize(), text.gap());
      if (p.width(names.primary(), style.fallbackSize()) <= available || !style.wrap()) {
        p.stackedIn(
            names.primary(),
            second,
            fallback,
            x,
            cell,
            available,
            primaryColor,
            secondaryColor,
            dest.struck());
        return;
      }
      List<String> lines =
          greedyTwoLines(
              p.font(names.primary(), style.fallbackSize()),
              names.primary(),
              available - (p.bold(style.fallbackSize()) ? 1 : 0));
      int secondaryHeight =
          text.hasSecondary() && !second.isEmpty() ? text.gap() + text.secondarySize() : 0;
      int block = style.fallbackSize() * 2 + text.gap() + secondaryHeight;
      int top = cell.top + (cell.height - block) / 2;
      p.text(lines.get(0), style.fallbackSize(), x, top, primaryColor, dest.struck());
      top += style.fallbackSize() + text.gap();
      p.text(lines.get(1), style.fallbackSize(), x, top, primaryColor, dest.struck());
      if (secondaryHeight > 0) {
        top += style.fallbackSize() + text.gap();
        p.secondary(
            second,
            text.secondarySize(),
            x,
            top,
            text.gap(),
            available,
            secondaryColor,
            dest.struck());
      }
      return;
    }
    p.stackedIn(
        names.primary(),
        second,
        text,
        x,
        cell,
        available,
        primaryColor,
        secondaryColor,
        dest.struck());
  }

  /** 终点英文那一格写什么：轮到备注、且备注在 {@code room} 宽度里放得下时写备注，否则写英文名。 */
  private Secondary secondary(Names names, PidsView.Destination dest, TextStyle text, int room) {
    if (!text.hasSecondary()) {
      return new Secondary.Text(names.secondary());
    }
    return dest.remark()
        .flatMap(remark -> PidsRemarkLayout.fit(fonts, remark, text.secondarySize(), room))
        .<Secondary>map(Secondary.Remark::new)
        .orElseGet(() -> new Secondary.Text(names.secondary()));
  }

  /** 中文名下面（或后面）那一格：英文名，或排好的备注。 */
  private sealed interface Secondary {

    boolean isEmpty();

    /** 英文名。 */
    record Text(String text) implements Secondary {
      @Override
      public boolean isEmpty() {
        return text.isEmpty();
      }
    }

    /** 排好的备注。 */
    record Remark(List<PidsRemarkLayout.Placed> parts) implements Secondary {
      public Remark {
        parts = List.copyOf(parts);
      }

      @Override
      public boolean isEmpty() {
        return parts.isEmpty();
      }
    }
  }

  private void drawNoMoreTrains(Painter p, Cell cell, Names message) {
    Column column = cell.departures.columns().destination();
    DestinationStyle style = cell.style.destination();
    int x = cell.columnX(column) + style.inset();
    int available = cell.departures.width() - column.x() - style.inset();
    p.clip(x, cell.top, available, cell.height);
    if (style.inline()) {
      p.inline(
          message,
          style.text(),
          x,
          cell.top + (cell.height - style.text().size()) / 2,
          available,
          p.theme.muted(),
          p.theme.muted());
    } else {
      p.stackedIn(
          message, style.text(), x, cell, available, p.theme.muted(), p.theme.muted(), false);
    }
    p.unclip();
  }

  private void drawPlatformCell(
      Painter p,
      Cell cell,
      Column column,
      PlatformStyle style,
      PidsView.PlatformCell platform,
      Names label) {
    int x = cell.columnX(column) + style.inset();
    int y = cell.top + (cell.height - style.box()) / 2;
    int numberColor;
    if (platform.hollow()) {
      p.outline(x, y, style.box(), style.box(), p.theme.outline());
      numberColor = p.theme.muted();
    } else if (platform.changed()) {
      p.fill(x, y, style.box(), style.box(), p.theme.amber());
      numberColor = PidsTheme.textOn(p.theme.amber());
    } else {
      p.fill(x, y, style.box(), style.box(), p.theme.inverseBackground());
      numberColor = p.theme.inverseText();
    }
    p.textCentered(
        platform.number(),
        style.size(),
        x + style.box() / 2,
        y + (style.box() - style.size()) / 2,
        numberColor);
    if (platform.owner().isPresent()) {
      var owner = platform.owner().get();
      int left = x + style.box() + style.gap();
      int room = cell.columnX(column) + column.width() - left - 4;
      int center = cell.top + cell.height / 2;
      p.platformOwner(owner, left, center, room, p.theme.text(), p.theme.muted());
    } else if (style.labelSize() > 0) {
      // “站台”与方块底边对齐：像素字形的最后一行墨迹就在基线那一行，让它与方块最后一行同高。
      p.text(
          label.primary(),
          style.labelSize(),
          x + style.box() + style.gap(),
          y + style.box() - 1 - p.baseline(label.primary(), style.labelSize()),
          p.theme.muted());
    }
  }

  private void drawArrival(
      Painter p, Cell cell, Column column, ArrivalStyle style, Arrival arrival, Names unit) {
    int cellX = cell.columnX(column);
    int left = cellX + style.inset();
    int right = cellX + column.width() - style.insetRight();
    switch (arrival.mode()) {
      case HIGHLIGHT -> {
        p.fill(cellX, cell.top, column.width(), cell.height, p.theme.inverseBackground());
        arrival
            .status()
            .ifPresent(
                label ->
                    drawHighlight(
                        p,
                        cell,
                        style,
                        label,
                        left,
                        right,
                        p.theme.inverseText(),
                        p.theme.inverseMuted()));
      }
      case DASH -> {
        if (style.dash()) {
          int numberTop = cell.top + (cell.height - style.numberSize()) / 2;
          int width = p.width(DASH, style.numberSize());
          int box = Math.max(style.numberBox(), width);
          int x = style.numberAlign() == PidsLayout.Align.RIGHT ? left + box - width : left;
          p.text(DASH, style.numberSize(), x, numberTop, p.theme.muted());
          arrival
              .status()
              .ifPresent(
                  label ->
                      drawStatus(
                          p,
                          cell,
                          style,
                          label,
                          left,
                          right,
                          numberTop + p.baseline(DASH, style.numberSize()),
                          box));
        } else {
          arrival
              .status()
              .ifPresent(
                  label ->
                      drawHighlight(
                          p,
                          cell,
                          style,
                          label,
                          left,
                          right,
                          p.color(label.tone()),
                          p.color(label.tone())));
        }
      }
      case COUNTDOWN -> drawCountdown(p, cell, style, arrival, unit, left, right);
    }
  }

  private void drawCountdown(
      Painter p, Cell cell, ArrivalStyle style, Arrival arrival, Names unit, int left, int right) {
    String number = Integer.toString(arrival.minutes());
    int numberColor = arrival.minutesTone() == Tone.MUTED ? p.theme.muted() : p.theme.text();
    int width = p.width(number, style.numberSize());
    int box = Math.max(style.numberBox(), width);
    int numberTop = cell.top + (cell.height - style.numberSize()) / 2;
    int numberX = style.numberAlign() == PidsLayout.Align.RIGHT ? left + box - width : left;
    p.text(number, style.numberSize(), numberX, numberTop, numberColor);
    int baseline = numberTop + p.baseline(number, style.numberSize());
    int unitX = left + box + style.numberGap();
    int unitWidth;
    if (style.unitStacked()) {
      unitWidth =
          p.stackedIn(
              unit,
              style.unit(),
              unitX,
              cell,
              Integer.MAX_VALUE,
              numberColor,
              p.theme.muted(),
              false);
    } else {
      int size = style.unit().size();
      p.textAtBaseline(
          unit.primary(), p.font(unit.primary(), size), unitX, baseline, numberColor, p.bold(size));
      unitWidth = p.width(unit.primary(), size);
    }
    int group = box + style.numberGap() + unitWidth;
    arrival
        .status()
        .ifPresent(label -> drawStatus(p, cell, style, label, left, right, baseline, group));
  }

  /** 状态：叠放时靠右、竖向居中；同行时只显示中文，从 {@code statusOffset} 起与数字基线对齐。 */
  private void drawStatus(
      Painter p,
      Cell cell,
      ArrivalStyle style,
      Label label,
      int left,
      int right,
      int baseline,
      int groupWidth) {
    int primaryColor = p.color(label.tone());
    int secondaryColor = label.tone() == Tone.NORMAL ? p.theme.muted() : primaryColor;
    TextStyle text = style.status();
    if (style.statusStacked()) {
      if (label.boxed()) {
        int width = p.width(label.text().primary(), text.size()) + BOX_PADDING * 2;
        int top = cell.top + (cell.height - text.size() - STROKE * 2) / 2;
        drawBoxed(p, label.text().primary(), text.size(), right - width, top, primaryColor);
        return;
      }
      int available = right - left - groupWidth - style.numberGap();
      Names names = fit(p, label, text, available, true);
      p.stackedRight(names, text, right, cell, primaryColor, secondaryColor);
      return;
    }
    int x = left + Math.max(style.statusOffset(), groupWidth + style.numberGap());
    String primary = label.text().primary();
    if (label.boxed()) {
      int top = baseline - p.baseline(primary, text.size()) - STROKE;
      drawBoxed(p, primary, text.size(), x, top, p.theme.muted());
      return;
    }
    String fitted = fit(p, label, text, right - x, false).primary();
    p.textAtBaseline(
        fitted, p.font(fitted, text.size()), x, baseline, primaryColor, p.bold(text.size()));
  }

  /** 状态放进可用宽度：先全称，再短写法，再去掉中文与数字间的空格（“晚点12分”），仍放不下才省略。 */
  private Names fit(Painter p, Label label, TextStyle text, int available, boolean secondary) {
    List<Names> written =
        label.compact().map(c -> List.of(label.text(), c)).orElse(List.of(label.text()));
    List<Names> candidates = new ArrayList<>(written);
    for (Names names : written) {
      candidates.add(new Names(names.primary().replace(" ", ""), names.secondary()));
    }
    for (Names candidate : candidates) {
      boolean primaryFits = p.width(candidate.primary(), text.size()) <= available;
      boolean secondaryFits =
          !secondary
              || !text.hasSecondary()
              || candidate.secondary().isEmpty()
              || p.regularWidth(candidate.secondary(), text.secondarySize()) <= available;
      if (primaryFits && secondaryFits) {
        return candidate;
      }
    }
    Names last = candidates.get(candidates.size() - 1);
    return new Names(
        p.ellipsize(last.primary(), text.size(), available),
        secondary && text.hasSecondary()
            ? p.ellipsizeWords(last.secondary(), text.secondarySize(), available)
            : last.secondary());
  }

  private void drawBoxed(Painter p, String text, int size, int x, int top, int textColor) {
    int width = p.width(text, size) + BOX_PADDING * 2;
    p.outline(x, top, width, size + STROKE * 2, p.theme.outline());
    p.text(text, size, x + BOX_PADDING, top + STROKE, textColor);
  }

  /** 整格提示：中文在左；英文在中文下方左对齐、靠右，或紧跟中文、基线对齐。 */
  private void drawHighlight(
      Painter p,
      Cell cell,
      ArrivalStyle style,
      Label label,
      int left,
      int right,
      int primaryColor,
      int secondaryColor) {
    TextStyle text = style.highlight();
    Names names = label.text();
    if (style.highlightArrangement() == HighlightArrangement.STACKED) {
      p.stackedLeft(names, text, left, right - left, cell, primaryColor, secondaryColor);
      return;
    }
    int top = cell.top + (cell.height - text.size()) / 2;
    if (style.highlightArrangement() == HighlightArrangement.INLINE) {
      p.inline(names, text, left, top, right - left, primaryColor, secondaryColor);
      return;
    }
    int primaryWidth = p.text(names.primary(), text.size(), left, top, primaryColor);
    boolean secondaryFits =
        primaryWidth + text.gap() + p.regularWidth(names.secondary(), text.secondarySize())
            <= right - left;
    if (text.hasSecondary() && !names.secondary().isEmpty() && secondaryFits) {
      int secondaryTop = cell.top + (cell.height - text.secondarySize()) / 2;
      p.regularRight(names.secondary(), text.secondarySize(), right, secondaryTop, secondaryColor);
    }
  }

  // ─── 断行 ───────────────────────────────────────────────────────────────────

  /** 在“·”处（没有时从中间）断成两行；两行都放得下才返回。 */
  private Optional<List<String>> splitInTwo(Font font, String text, int maxWidth) {
    int dot = text.indexOf('·');
    String first;
    String second;
    if (dot > 0 && dot < text.length() - 1) {
      first = text.substring(0, dot).strip();
      second = text.substring(dot + 1).strip();
    } else {
      int count = text.codePointCount(0, text.length());
      int middle = text.offsetByCodePoints(0, (count + 1) / 2);
      first = text.substring(0, middle).strip();
      second = text.substring(middle).strip();
    }
    if (fonts.width(font, first) <= maxWidth && fonts.width(font, second) <= maxWidth) {
      return Optional.of(List.of(first, second));
    }
    return Optional.empty();
  }

  /** 第一行尽量多放，余下放第二行，超出时省略。 */
  private List<String> greedyTwoLines(Font font, String text, int maxWidth) {
    int end = text.length();
    while (end > 0 && fonts.width(font, text.substring(0, end)) > maxWidth) {
      end = text.offsetByCodePoints(end, -1);
    }
    String first = text.substring(0, end).strip();
    String rest = text.substring(end).strip();
    return List.of(first, fonts.ellipsize(font, rest, maxWidth));
  }

  // ─── 绘制辅助 ───────────────────────────────────────────────────────────────

  /** 一行在到发表中的位置。 */
  private record Cell(Departures departures, RowStyle style, int top, int height) {

    int columnX(Column column) {
      return departures.x() + column.x();
    }
  }

  /**
   * 一帧的绘制状态：画笔、配色、字体与仿粗体规则。
   *
   * <p>主文字（中文名、数字）从 {@code boldFrom} 字号起仿粗体，宽度多 1 像素；次要文字（英文副名）始终常规。量宽、省略、右对齐都按同一规则，
   * 加粗不会把右对齐的文字吃进边界。
   */
  final class Painter implements PidsCanvas {
    private final Graphics2D g;
    private final PidsTheme theme;
    private final PidsTextMeasure measure;

    final boolean matrix;

    private Painter(Graphics2D g, PidsTheme theme, int boldFrom, boolean matrix) {
      this.matrix = matrix;
      this.g = g;
      this.theme = theme;
      this.measure = new PidsTextMeasure(fonts, boldFrom);
    }

    @Override
    public PidsTheme theme() {
      return theme;
    }

    /** 量文字的尺子（与算点击区共用）。 */
    PidsTextMeasure measure() {
      return measure;
    }

    int color(Tone tone) {
      return switch (tone) {
        case NORMAL -> theme.text();
        case MUTED -> theme.muted();
        case AMBER -> theme.amber();
        case RED -> theme.red();
      };
    }

    /** 纯 ASCII 用拉丁版，其余用中文版。 */
    Font font(String text, int size) {
      return fonts.fontFor(text, size);
    }

    /** 主文字在这个字号是否仿粗体。 */
    boolean bold(int size) {
      return measure.bold(size);
    }

    /** 主文字宽度（含仿粗体多出的 1 像素）。 */
    @Override
    public int width(String text, int size) {
      return measure.width(text, size);
    }

    /** 次要文字宽度。 */
    @Override
    public int regularWidth(String text, int size) {
      return measure.regularWidth(text, size);
    }

    int baseline(String text, int size) {
      return fonts.baseline(font(text, size));
    }

    /** 主文字超宽时省略。 */
    @Override
    public String ellipsize(String text, int size, int maxWidth) {
      return measure.ellipsize(text, size, maxWidth);
    }

    /** 次要文字（英文）超宽时按词省略。 */
    @Override
    public String ellipsizeWords(String text, int size, int maxWidth) {
      return fonts.ellipsizeWords(font(text, size), text, maxWidth);
    }

    /** XML 统屏把号码和方块一起居中。未设场标时把余宽全部留给公司名和场区码。 */
    void groupPlatform(PidsElement element, PidsView.Row train) {
      var platform = train.platform();
      if (platform.owner().isEmpty()) {
        return;
      }
      var owner = platform.owner().get();
      int numberWidth = 32;
      int offset = numberWidth + 6;
      int inset =
          owner.badge().isPresent() ? (element.width() - offset - PLATFORM_BADGE_SIZE) / 2 : 0;
      int x = element.x() + inset;
      int center = element.y() + element.height() / 2;
      int ink = element.arrivalFill() ? train.arrival().inkOnHighlight(theme.text()) : theme.text();
      int muted =
          element.arrivalFill() ? train.arrival().inkOnHighlight(theme.muted()) : theme.muted();
      centeredLine(platform.number(), x, center, numberWidth, 24, ink, 1);
      platformOwner(owner, x + offset, center, element.width() - inset - offset, ink, muted);
    }

    /** 三种统屏共用场标。只画一个方块，沿用站台所属运营商配色，字形按着色边界居中。 */
    void platformOwner(
        PidsView.PlatformOwner owner, int x, int center, int room, int ink, int muted) {
      if (owner.badge().isPresent()) {
        var badge = owner.badge().get();
        int side = PLATFORM_BADGE_SIZE;
        fill(x, center - side / 2, side, side, badge.color());
        outline(x, center - side / 2, side, side, ink);
        centeredLine(badge.label(), x, center, side, 20, PidsTheme.textOn(badge.color()), 1);
        return;
      }
      fit(companyLabel(owner, room, 10), x, center - 13, room, 12, ink, 0);
      fit(areaLabel(owner, room, 10), x, center + 2, room, 10, muted, 0);
    }

    /** 全名缩至最小字号仍太长时，优先显示可完整放下的登记公司代码。 */
    String companyLabel(PidsView.PlatformOwner owner, int room, int minimum) {
      String code = owner.companyCode();
      return !code.isBlank()
              && width(owner.company(), minimum) > room
              && width(code, minimum) <= room
          ? code
          : owner.company();
    }

    /** 超长场区码保留首尾，避免同前缀的两个场区截成相同文字。 */
    String areaLabel(PidsView.PlatformOwner owner, int room, int minimum) {
      String area = owner.area();
      int count = area.codePointCount(0, area.length());
      if (width(area, minimum) <= room) {
        return area;
      }
      for (int keep = count - 1; keep >= 2; keep--) {
        int head = area.offsetByCodePoints(0, keep / 2);
        int tail = area.offsetByCodePoints(area.length(), -(keep - keep / 2));
        String shortened = area.substring(0, head) + "…" + area.substring(tail);
        if (width(shortened, minimum) <= room) {
          return shortened;
        }
      }
      return area;
    }

    void fit(String s, int x, int y, int w, int size, int color, int align) {
      if (s.isBlank() || w <= 0) {
        return;
      }
      int font = fittedSize(s, w, size);
      String value = ellipsizeWords(s, font, w);
      aligned(value, font, x, y, w, size, color, align);
    }

    /** 先缩字再按可见笔画计算双语块高度。不同字号的块共享同一中线，缺少译名时主行独立居中。 */
    void centeredBlock(
        PidsView.Names names,
        int x,
        int cy,
        int w,
        int size,
        int color,
        int secondaryColor,
        int align) {
      if (w <= 0) {
        return;
      }
      var primary = fittedInk(names.primary(), w, size);
      var secondary = fittedInk(names.secondary(), w, 10);
      int gap = primary.height() == 0 || secondary.height() == 0 ? 0 : 3;
      int top = cy - (primary.height() + gap + secondary.height()) / 2;
      primary.draw(x, top, w, color, align);
      secondary.draw(x, top + primary.height() + gap, w, secondaryColor, align);
    }

    /** 警示牌按可见笔画的下缘对齐。bottom 是留白的第一行，副行有下伸笔画时也不能侵入留白。 */
    void bottomBlock(
        PidsView.Names names, int x, int bottom, int w, int size, int color, int align) {
      if (w <= 0) {
        return;
      }
      var primary = fittedInk(names.primary(), w, size);
      var secondary = fittedInk(names.secondary(), w, 10);
      int reserve = secondary.height() == 0 ? 0 : Math.max(12, secondary.height() + 2);
      primary.draw(x, bottom - reserve - primary.height(), w, color, align);
      secondary.draw(x, bottom - secondary.height(), w, theme.muted(), align);
    }

    /** 整行数字或文字按实际着色范围垂直居中，横向仍遵循列的对齐方式。 */
    void centeredLine(String value, int x, int cy, int w, int size, int color, int align) {
      if (w <= 0 || value.isBlank()) {
        return;
      }
      var line = fittedInk(value, w, size);
      line.draw(x, cy - line.height() / 2, w, color, align);
    }

    private InkLine fittedInk(String value, int w, int size) {
      int actual = fittedSize(value, w, size);
      return new InkLine(ellipsizeWords(value, actual, w), actual, bold(actual));
    }

    /** 只在当前帧使用的已排版行，测量与绘制共用字体、字重和字形边界。 */
    private final class InkLine {
      private final String value;
      private final Font face;
      private final java.awt.Rectangle ink;
      private final boolean heavy;

      InkLine(String value, int size, boolean heavy) {
        this.value = value;
        face = font(value, size);
        ink = fonts.pixelBounds(face, value);
        this.heavy = heavy;
      }

      int height() {
        return value.isBlank() ? 0 : ink.height;
      }

      void draw(int x, int top, int w, int color, int align) {
        if (!value.isBlank()) {
          int space = Math.max(0, w - ink.width - (heavy ? 1 : 0));
          textAtBaseline(value, face, x + space * align / 2 - ink.x, top - ink.y, color, heavy);
        }
      }
    }

    /** 车头小窗避开实际绘制的车号或余座，长编组缩字后仍保留窗口。 */
    void carWindow(PidsCarStrip strip, int x, boolean right, int color, String label, int size) {
      var line = fittedInk(label, strip.width() - 2, size);
      strip.window(this, x, right, color, line.ink.width + (line.heavy ? 1 : 0), line.height());
    }

    /** 车号和余座共用车厢内框，点阵字体按着色边界消除数字两侧留白的差异。 */
    private void carLabel(String value, int size, int x, int width, Cars style, int color) {
      if (size == 5 || (style.dotPitch() == 2 && size < 20)) {
        PidsCarStrip.smallDigits(this, value, x, width, style, color);
      } else if (style.centerInk()) {
        aligned(value, size, x, style.y(), width, style.height(), color, 1);
      } else {
        textCentered(value, size, x + width / 2, style.y() + (style.height() - size) / 2, color);
      }
    }

    /** XML 与组合页面共用实际像素边界，避免时间、双语状态和车种因字形边距错列。 */
    private void aligned(String value, int size, int x, int y, int w, int h, int color, int align) {
      aligned(value, size, x, y, w, h, color, align, bold(size));
    }

    private void aligned(
        String value, int size, int x, int y, int w, int h, int color, int align, boolean heavy) {
      var line = new InkLine(value, size, heavy);
      int top =
          align == 1
              ? Math.floorDiv(h - line.height(), 2)
              : (h - size) / 2 + fonts.fittedBaseline(line.face, line.ink) + line.ink.y;
      line.draw(x, y + top, w, color, align);
    }

    int fittedSize(String s, int w, int size) {
      int font = size;
      while (font > 10 && width(s, font) > w) {
        do {
          font--;
        } while (font > 10 && !PidsFonts.supports(font));
      }
      return font;
    }

    /** 进站文字按字形右缘对齐，避免主副语言的字形留白不同造成错位。 */
    private void arrivalText(String value, int right, int top, int width, int size, int ink) {
      int font = fittedSize(value, width, size);
      textInkRight(ellipsizeWords(value, font, width), font, right, top + (size - font) / 2, ink);
    }

    /** 按整数倍绘制实时角标，保留两道波纹之间的空隙。 */
    private void signal(int x, int y, int scale, int ink) {
      for (int row = 0; row < SIGNAL.length; row++) {
        int mask = SIGNAL[row];
        while (mask != 0) {
          int column = Integer.numberOfTrailingZeros(mask);
          fill(x + column * scale, y + row * scale, scale, scale, ink);
          mask &= mask - 1;
        }
      }
    }

    /** 分钟和双语单位共用右缘。进站时反白，窄格优先完整显示改站、通过等提示。 */
    void arrivalCell(int x, int y, int w, int h, Arrival arrival, Names unit) {
      int mid = y + h / 2;
      boolean highlight = arrival.mode() == PidsView.ArrivalMode.HIGHLIGHT;
      var label = arrival.status();
      int room = w;
      if (label.isPresent()) {
        var status = label.get();
        boolean split =
            arrival.mode() == PidsView.ArrivalMode.COUNTDOWN
                && (w >= 108 || (status.boxed() && w >= 76));
        int timeWidth = w >= 108 ? 48 : 38;
        int area = split ? w - timeWidth : w;
        int background = arrival.highlightColor().orElse(theme.info());
        int ink = color(status.tone());
        if (highlight) {
          ink = arrival.inkOnHighlight(theme.background());
          fill(x, y, w, h, background);
        }
        int size = h >= 52 ? 30 : h >= 34 ? 20 : 12;
        int top = mid - (size + 12) / 2;
        if (arrival.highlightColor().isPresent() || theme.timing() == PidsTheme.Timing.SIGNAL) {
          // 与下方 20 像素单位栏的可见右缘对齐，窄格优先给长译文留空间。
          int inset = Math.min(4, Math.max(0, area - width(status.text().secondary(), 10)));
          int right = x + area - inset;
          arrivalText(status.text().primary(), right, top, area - inset, size, ink);
          arrivalText(status.text().secondary(), right, top + size + 2, area - inset, 10, ink);
        } else {
          fit(status.text().primary(), x, top, area, size, ink, 1);
          fit(status.text().secondary(), x, top + size + 2, area, 10, ink, 1);
        }
        if (!split) {
          return;
        }
        room = timeWidth;
      }
      if (arrival.mode() != PidsView.ArrivalMode.COUNTDOWN) {
        fit("-", x, mid - 10, w, 20, theme.muted(), 1);
        return;
      }
      int ink = arrival.minutesTone() == Tone.MUTED ? theme.muted() : theme.info();
      int size = h >= 50 ? 48 : h >= 40 ? 36 : h >= 32 ? 24 : 20;
      boolean largeUnit = h >= 50 && room >= 80;
      int units = largeUnit ? 32 : 20;
      int right = x + w;
      String digits = Integer.toString(arrival.minutes());
      if (theme.timing() == PidsTheme.Timing.SIGNAL && label.isEmpty() && room >= 44) {
        int scale = largeUnit ? 2 : 1;
        int numberRight = right - units - 2;
        int available = room - units - 2;
        // 计划切到实时也不移动数字，留白足够时再加角标。
        int reserve = (SIGNAL.length + 2) * scale;
        int font = fittedSize(digits, available - reserve, size);
        String value = ellipsizeWords(digits, font, available);
        Font face = font(value, font);
        var bounds = fonts.pixelBounds(face, value);
        int visible = bounds.width + (bold(font) ? 1 : 0);
        int numberLeft = numberRight - visible;
        int numberTop = y + (h - bounds.height) / 2;
        // 按缩字后的真实字形定位，圆点靠近首位数字的左上角。窄行内不能越过分隔线。
        if (arrival.live() && visible + reserve <= available) {
          int signalTop = Math.max(y, numberTop - 2 * scale);
          signal(numberLeft - reserve, signalTop, scale, ink);
        }
        textAtBaseline(value, face, numberLeft - bounds.x, numberTop - bounds.y, ink, bold(font));
        arrivalText(
            unit.primary(),
            right - 4,
            mid - (largeUnit ? 17 : 12),
            units - 4,
            largeUnit ? 20 : 12,
            ink);
        arrivalText(
            unit.secondary(),
            right - 4,
            mid + (largeUnit ? 5 : 2),
            units - 4,
            largeUnit ? 12 : 10,
            ink);
        return;
      }
      fit(digits, right - room, mid - size / 2, room - units - 2, size, ink, 2);
      fit(
          unit.primary(),
          right - units,
          mid - (largeUnit ? 17 : 12),
          units,
          largeUnit ? 20 : 12,
          ink,
          1);
      fit(
          unit.secondary(),
          right - units,
          mid + (largeUnit ? 5 : 2),
          units,
          largeUnit ? 12 : 10,
          ink,
          1);
    }

    /** 线路标取短边作直径，按字形外框能否放进圆内选字号。取消班次仅画外圈。 */
    void lineBadge(int x, int y, int w, int h, String code, int color, boolean hollow) {
      boolean round = theme.roundLineBadges();
      int diameter = Math.min(w, h);
      if (round) {
        x += (w - diameter) / 2;
        y += (h - diameter) / 2;
        w = diameter;
        h = diameter;
        if (hollow) {
          g.setColor(new Color(color));
          g.drawOval(x, y, diameter - 1, diameter - 1);
        } else {
          disc(x, y, diameter, color);
        }
      } else if (hollow) {
        outline(x, y, w, h, color);
      } else {
        fill(x, y, w, h, color);
      }
      int inset = hollow ? 4 : 2;
      // 圆标按直径统一字号上限，再为放不下的代码缩字。40 像素圆使用 20 号，60 像素圆使用 30 号。
      int size = Math.min(48, round ? Math.max(10, (diameter - 2) * 3 / 5) : h - inset);
      int room = 0;
      for (; size >= 10; size--) {
        if (!PidsFonts.supports(size)) {
          continue;
        }
        room =
            round
                ? (int)
                    Math.sqrt(Math.max(0, (diameter - inset) * (diameter - inset) - size * size))
                : w - inset;
        if (size == 10 || width(code, size) <= room) {
          break;
        }
      }
      if (size >= 10 && room > 0) {
        centeredCode(code, size, room, x, y, w, h, hollow ? color : PidsTheme.textOn(color));
      }
    }

    /** 号牌的可用字宽和色块尺寸分别计算，缩字或省略后仍按整个色块居中。 */
    void centeredCode(String code, int size, int room, int x, int y, int w, int h, int color) {
      int actual = fittedSize(code, room, size);
      aligned(ellipsize(code, actual, room), actual, x, y, w, h, color, 1);
    }

    /**
     * 以像素中心到圆心的距离决定每行宽度。坐标放大两倍以表示偶数直径的半像素圆心，保证上下、左右完全镜像。 Java2D 无抗锯齿填圆会漏掉上切线，不能让不同直径的圆标共用同一套对齐坐标。
     */
    void disc(int x, int y, int diameter, int rgb) {
      g.setColor(new Color(rgb));
      for (int row = 0; row < diameter; row++) {
        int dy = 2 * row + 1 - diameter;
        int span = (int) Math.sqrt(diameter * diameter - dy * dy);
        int inset = (diameter - span) / 2;
        g.fillRect(x + inset, y + row, diameter - 2 * inset, 1);
      }
    }

    void fill(int x, int y, int width, int height, int rgb) {
      if (width <= 0 || height <= 0) {
        return;
      }
      g.setColor(new Color(rgb));
      g.fillRect(x, y, width, height);
    }

    @Override
    public void shape(Shape shape, int rgb) {
      g.setColor(new Color(rgb));
      g.fill(shape);
    }

    /** 见 {@link PidsRenderer#wordLines}。 */
    @Override
    public List<String> wordLines(String text, int size, int maxWidth, int maxLines) {
      return PidsRenderer.this.wordLines(text, size, maxWidth, maxLines, this);
    }

    /** 填充三角形（像素图标的箭头）。 */
    void triangle(int[] xs, int[] ys, int rgb) {
      g.setColor(new Color(rgb));
      g.fillPolygon(xs, ys, 3);
    }

    /**
     * 像素直线（Bresenham），每一步画一个 {@code thickness} 见方的方块；两端相同时画一个点。
     *
     * <p>不抗锯齿：地图只有调色板颜色，混色会变成杂色。
     */
    void line(int x0, int y0, int x1, int y1, int thickness, int rgb) {
      g.setColor(new Color(rgb));
      int half = (thickness - 1) / 2;
      int dx = Math.abs(x1 - x0);
      int dy = -Math.abs(y1 - y0);
      int stepX = x0 < x1 ? 1 : -1;
      int stepY = y0 < y1 ? 1 : -1;
      int error = dx + dy;
      int x = x0;
      int y = y0;
      while (true) {
        g.fillRect(x - half, y - half, thickness, thickness);
        if (x == x1 && y == y1) {
          return;
        }
        int doubled = 2 * error;
        if (doubled >= dy) {
          error += dy;
          x += stepX;
        }
        if (doubled <= dx) {
          error += dx;
          y += stepY;
        }
      }
    }

    void outline(int x, int y, int width, int height, int rgb) {
      fill(x, y, width, STROKE, rgb);
      fill(x, y + height - STROKE, width, STROKE, rgb);
      fill(x, y, STROKE, height, rgb);
      fill(x + width - STROKE, y, STROKE, height, rgb);
    }

    void clip(int x, int y, int width, int height) {
      g.setClip(x, y, Math.max(0, width), Math.max(0, height));
    }

    void unclip() {
      g.setClip(null);
    }

    /** 主文字，以文本框顶边定位，返回宽度。 */
    @Override
    public int text(String text, int size, int x, int top, int rgb) {
      return text(text, size, x, top, rgb, false);
    }

    int text(String text, int size, int x, int top, int rgb, boolean struck) {
      return draw(text, size, x, top, rgb, struck, bold(size));
    }

    /** 次要文字，以文本框顶边定位，返回宽度。 */
    @Override
    public int regular(String text, int size, int x, int top, int rgb, boolean struck) {
      return draw(text, size, x, top, rgb, struck, false);
    }

    private int draw(String text, int size, int x, int top, int rgb, boolean struck, boolean bold) {
      if (text == null || text.isEmpty()) {
        return 0;
      }
      Font font = font(text, size);
      textAtBaseline(text, font, x, top + fonts.baseline(font), rgb, bold);
      int width = fonts.width(font, text) + (bold ? 1 : 0);
      if (struck) {
        fill(x, top + size / 2 - STROKE / 2, width, STROKE, rgb);
      }
      return width;
    }

    /** 按基线绘制；仿粗体时向右错 1 像素再画一次。 */
    void textAtBaseline(String text, Font font, int x, int baseline, int rgb, boolean bold) {
      if (text == null || text.isEmpty()) {
        return;
      }
      g.setFont(font);
      g.setColor(new Color(rgb));
      g.drawString(text, x, baseline);
      if (bold) {
        g.drawString(text, x + 1, baseline);
      }
    }

    @Override
    public void textCentered(String text, int size, int centerX, int top, int rgb) {
      text(text, size, centerX - width(text, size) / 2, top, rgb);
    }

    void textRight(String text, int size, int right, int top, int rgb) {
      text(text, size, right - width(text, size), top, rgb);
    }

    void regularRight(String text, int size, int right, int top, int rgb) {
      regular(text, size, right - regularWidth(text, size), top, rgb, false);
    }

    /** 主文字按墨迹右缘对齐到 {@code right}（中英文上下叠放时两行右缘对齐，见 {@link PidsFonts#trailing}）。 */
    void textInkRight(String text, int size, int right, int top, int rgb) {
      textRight(text, size, right + fonts.trailing(font(text, size), text), top, rgb);
    }

    /** 次要文字按墨迹右缘对齐到 {@code right}。 */
    void regularInkRight(String text, int size, int right, int top, int rgb) {
      regularRight(text, size, right + fonts.trailing(font(text, size), text), top, rgb);
    }

    /** 中英文上下叠放，返回较宽一行的宽度。 */
    int stacked(Names names, TextStyle style, int x, int top, int primaryRgb, int secondaryRgb) {
      int width = text(names.primary(), style.size(), x, top, primaryRgb);
      if (style.hasSecondary() && !names.secondary().isEmpty()) {
        width =
            Math.max(
                width,
                regular(
                    names.secondary(),
                    style.secondarySize(),
                    x,
                    top + style.size() + style.gap(),
                    secondaryRgb,
                    false));
      }
      return width;
    }

    /** 在行内竖向居中叠放；中文、英文各自超宽时省略（英文按词）。返回较宽一行的宽度。 */
    int stackedIn(
        Names names,
        TextStyle style,
        int x,
        Cell cell,
        int maxWidth,
        int primaryRgb,
        int secondaryRgb,
        boolean struck) {
      return stackedIn(
          names.primary(),
          new Secondary.Text(names.secondary()),
          style,
          x,
          cell,
          maxWidth,
          primaryRgb,
          secondaryRgb,
          struck);
    }

    /** 同上，下面那一格可以是备注。 */
    int stackedIn(
        String primary,
        Secondary second,
        TextStyle style,
        int x,
        Cell cell,
        int maxWidth,
        int primaryRgb,
        int secondaryRgb,
        boolean struck) {
      boolean secondary = style.hasSecondary() && !second.isEmpty();
      int block = style.size() + (secondary ? style.gap() + style.secondarySize() : 0);
      int top = cell.top + (cell.height - block) / 2;
      int width =
          text(
              ellipsize(primary, style.size(), maxWidth), style.size(), x, top, primaryRgb, struck);
      if (secondary) {
        width =
            Math.max(
                width,
                secondary(
                    second,
                    style.secondarySize(),
                    x,
                    top + style.size() + style.gap(),
                    style.gap(),
                    maxWidth,
                    secondaryRgb,
                    struck));
      }
      return width;
    }

    /**
     * 画英文那一格：英文名超宽时按词省略；备注已按宽度排好。返回宽度。
     *
     * @param headroom 这一格上方到上一行文字之间空着的像素（备注色块向上伸出时要留 1 像素）
     */
    int secondary(
        Secondary second,
        int size,
        int x,
        int top,
        int headroom,
        int maxWidth,
        int rgb,
        boolean struck) {
      return switch (second) {
        case Secondary.Text plain -> regular(
            ellipsizeWords(plain.text(), size, maxWidth), size, x, top, rgb, struck);
        case Secondary.Remark remark -> remark(remark.parts(), size, x, top, headroom, rgb);
      };
    }

    /** 备注：标签画成色块反白（字色按底色亮度取黑白），其后是次要色文字。返回宽度。 */
    int remark(
        List<PidsRemarkLayout.Placed> parts, int size, int x, int top, int headroom, int rgb) {
      int lift = Math.max(0, Math.min(PidsRemarkLayout.TAG_PAD_Y, headroom - 1));
      int cursor = x;
      for (int i = 0; i < parts.size(); i++) {
        PidsRemarkLayout.Placed part = parts.get(i);
        if (i > 0) {
          cursor += PidsRemarkLayout.PART_GAP;
        }
        int tagWidth = regularWidth(part.tag(), size);
        fill(
            cursor - PidsRemarkLayout.TAG_PAD,
            top - lift,
            tagWidth + PidsRemarkLayout.TAG_PAD * 2,
            size + PidsRemarkLayout.TAG_PAD_Y + lift,
            part.color());
        regular(part.tag(), size, cursor, top, PidsTheme.textOn(part.color()), false);
        cursor += tagWidth + PidsRemarkLayout.TAG_PAD;
        if (!part.text().isEmpty()) {
          cursor += PidsRemarkLayout.TAG_GAP;
          cursor += regular(part.text(), size, cursor, top, rgb, false);
        }
      }
      return cursor - x;
    }

    /** 在行内竖向居中叠放、靠右对齐。 */
    void stackedRight(
        Names names, TextStyle style, int right, Cell cell, int primaryRgb, int secondaryRgb) {
      boolean secondary = style.hasSecondary() && !names.secondary().isEmpty();
      int block = style.size() + (secondary ? style.gap() + style.secondarySize() : 0);
      int top = cell.top + (cell.height - block) / 2;
      textRight(names.primary(), style.size(), right, top, primaryRgb);
      if (secondary) {
        regularRight(
            names.secondary(),
            style.secondarySize(),
            right,
            top + style.size() + style.gap(),
            secondaryRgb);
      }
    }

    /** 中英文上下叠放、左对齐，整块竖向居中；英文放不下（宽或高）时只写中文。 */
    void stackedLeft(
        Names names,
        TextStyle style,
        int left,
        int maxWidth,
        Cell cell,
        int primaryRgb,
        int secondaryRgb) {
      boolean secondary =
          style.hasSecondary()
              && !names.secondary().isEmpty()
              && style.size() + style.gap() + style.secondarySize() <= cell.height
              && regularWidth(names.secondary(), style.secondarySize()) <= maxWidth;
      int block = style.size() + (secondary ? style.gap() + style.secondarySize() : 0);
      int top = cell.top + (cell.height - block) / 2;
      text(names.primary(), style.size(), left, top, primaryRgb);
      if (secondary) {
        regular(
            names.secondary(),
            style.secondarySize(),
            left,
            top + style.size() + style.gap(),
            secondaryRgb,
            false);
      }
    }

    /** 中英文同行、基线对齐；放不下时先去掉英文，再省略中文。 */
    void inline(
        Names names,
        TextStyle style,
        int x,
        int top,
        int maxWidth,
        int primaryRgb,
        int secondaryRgb) {
      inline(names, style, x, top, maxWidth, primaryRgb, secondaryRgb, false);
    }

    void inline(
        Names names,
        TextStyle style,
        int x,
        int top,
        int maxWidth,
        int primaryRgb,
        int secondaryRgb,
        boolean struck) {
      inline(
          names.primary(),
          new Secondary.Text(names.secondary()),
          style,
          x,
          top,
          maxWidth,
          primaryRgb,
          secondaryRgb,
          struck);
    }

    /** 同上，后面那一格可以是备注（已按剩余宽度排好）。 */
    void inline(
        String primary,
        Secondary second,
        TextStyle style,
        int x,
        int top,
        int maxWidth,
        int primaryRgb,
        int secondaryRgb,
        boolean struck) {
      int primaryWidth = width(primary, style.size());
      if (style.hasSecondary() && !second.isEmpty()) {
        int total = primaryWidth + style.gap() + secondaryWidth(second, style.secondarySize());
        if (total <= maxWidth) {
          text(primary, style.size(), x, top, primaryRgb, struck);
          int baseline = top + baseline(primary, style.size());
          int secondaryTop = baseline - baseline(secondaryText(second), style.secondarySize());
          // 与中文名同一行，上方没有文字
          secondary(
              second,
              style.secondarySize(),
              x + primaryWidth + style.gap(),
              secondaryTop,
              Integer.MAX_VALUE,
              maxWidth,
              secondaryRgb,
              struck);
          return;
        }
      }
      text(ellipsize(primary, style.size(), maxWidth), style.size(), x, top, primaryRgb, struck);
    }

    /** 英文那一格的宽度。 */
    int secondaryWidth(Secondary second, int size) {
      return switch (second) {
        case Secondary.Text plain -> regularWidth(plain.text(), size);
        case Secondary.Remark remark -> PidsRemarkLayout.width(fonts, remark.parts(), size);
      };
    }

    /** 定基线用的文字：英文名，或备注的第一个标签。 */
    private String secondaryText(Secondary second) {
      return switch (second) {
        case Secondary.Text plain -> plain.text();
        case Secondary.Remark remark -> remark.parts().get(0).tag();
      };
    }
  }
}
