package org.fetarute.fetaruteTCAddon.display.pids.campaign.anniversary;

import java.awt.BasicStroke;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.util.List;
import java.util.Objects;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsCanvas;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsTheme;

/**
 * 周年宣传页的画法。
 *
 * <ul>
 *   <li>横屏（1×3、1×4）：第一块地图放标志，其后是标题一组（名称、标题、英文），最后是致谢一组（中文、英文、活动月份），两组顶边、底边对齐；
 *       四块以上时两组合起来放在后几块正中；只有两块时不写致谢。
 *   <li>竖屏（一块宽）：标志、标题一组、致谢一组自上而下居中；高度放不下时只写标题一组。
 *   <li>大屏（车站统屏、线路运行状况屏的 5 块宽）：标志用原尺寸，标题一组与它等高；下一行左列写活动月份、右列写致谢，两列左缘与上面对齐。
 * </ul>
 *
 * <p>标志按官网标志的矢量路径画，尺寸取原图的一半或原尺寸，笔画正好是整数像素；深底用浅色标志、浅底用深色标志。 点缀色取标志的青绿，浅底上加深才看得清；线路色只表示真实线路，这里不用。
 */
final class AnniversaryPainter {

  private static final int TILE = 128;

  /** 标志原图的边长与笔画粗细。 */
  private static final int LOGO_ART = 144;

  private static final float LOGO_STROKE = 12f;

  /** 一块地图里的标志：原图的一半。 */
  private static final int LOGO = LOGO_ART / 2;

  private static final int TITLE = 36;
  private static final int TEXT = 12;
  private static final int SMALL = 10;
  private static final int GAP = 4;
  private static final int INSET = 8;

  /** 标题一组的高度：名称、标题、英文。 */
  private static final int STACK = TEXT + GAP + TITLE + GAP + TEXT;

  /** 四块以上时标题与致谢两组的间距。 */
  private static final int WIDE_GAP = 56;

  /** 竖屏：标志与标题、标题与致谢、致谢与活动月份的间距。 */
  private static final int PORTRAIT_LOGO_GAP = 10;

  private static final int PORTRAIT_BODY_GAP = 14;
  private static final int PORTRAIT_PERIOD_GAP = 10;

  private static final int BODY_LINES = 2;
  private static final int LINE_GAP = 2;

  /** 大屏：标题、名称与英文、正文英文的字号，标志与文字、标题与下一行的间距，画面至少要多高。 */
  private static final int HALL_TITLE = 72;

  private static final int HALL_TEXT = 24;
  private static final int HALL_SMALL = 20;
  private static final int HALL_GAP = 40;
  private static final int HALL_LINE_GAP = 8;
  private static final int HALL_HEIGHT =
      LOGO_ART + HALL_GAP + HALL_TEXT + HALL_LINE_GAP + HALL_SMALL;
  private static final int HALL_TILES = 5;

  /**
   * 标志与点缀的颜色。
   *
   * @param plate 标志底形
   * @param strokes 标志笔画
   * @param accent 点缀色（标志里的短横、名称与活动月份）
   */
  private record Ink(int plate, int strokes, int accent) {}

  private static final Ink ON_DARK = new Ink(0xE6E6E6, 0x1A1A1A, 0x00A99D);
  private static final Ink ON_LIGHT = new Ink(0x333333, 0xFFFFFF, 0x00776E);

  /** 标志底形。 */
  private static final Shape PLATE = plate();

  /** 标志笔画：f、e 与句点，坐标为原图像素。 */
  private static final List<Shape> STROKES =
      List.of(
          curve(61.94, 27, 44.47, 27, 27, 27, 27, 56.12, 27, 108.53),
          line(102.71, 73.59, 79.42, 73.59),
          curve(73.59, 79.41, 73.59, 96.88, 79.41, 102.7, 102.71, 102.7),
          curve(102.71, 50.29, 79.42, 50.29, 73.59, 56.11, 73.59, 67.76),
          line(126, 102.71, 114.35, 102.71));

  /** 标志里用点缀色的短横。 */
  private static final Shape ACCENT = line(56.12, 61.94, 38.65, 61.94);

  private final PidsCanvas p;
  private final PidsTheme theme;
  private final Ink ink;

  AnniversaryPainter(PidsCanvas canvas) {
    this.p = Objects.requireNonNull(canvas, "canvas");
    this.theme = canvas.theme();
    this.ink = PidsTheme.textOn(theme.background()) == PidsTheme.PAPER ? ON_DARK : ON_LIGHT;
  }

  /**
   * @param texts 文案
   * @param width 画布宽
   * @param content 色带顶边
   */
  void draw(AnniversaryArt texts, int width, int content) {
    if (width <= TILE) {
      drawPortrait(texts, width, content);
    } else if (width >= HALL_TILES * TILE && content >= HALL_HEIGHT) {
      drawHall(texts, width, content);
    } else {
      drawWide(texts, width, content);
    }
  }

  private void drawWide(AnniversaryArt texts, int width, int content) {
    drawLogo((TILE - LOGO) / 2, (content - LOGO) / 2, LOGO);
    int top = (content - STACK) / 2;
    int columns = width / TILE;
    int bodyWidth = TILE - INSET * 2;
    int titleWidth = p.width(texts.title().primary(), TITLE);
    boolean spread = columns > 3;
    int titleX =
        spread
            ? Math.max(
                TILE + INSET, TILE + (width - TILE - (titleWidth + WIDE_GAP + bodyWidth)) / 2)
            : TILE + INSET;
    int bodyX = spread ? titleX + titleWidth + WIDE_GAP : width - TILE + INSET;
    boolean withBody = columns >= 3;
    int room = (withBody ? bodyX : width) - INSET - titleX;
    p.regular(p.ellipsizeWords(texts.brand(), TEXT, room), TEXT, titleX, top, ink.accent(), false);
    p.text(
        p.ellipsize(texts.title().primary(), TITLE, room),
        TITLE,
        titleX,
        top + TEXT + GAP,
        theme.text());
    p.regular(
        p.ellipsizeWords(texts.title().secondary(), TEXT, room),
        TEXT,
        titleX,
        top + STACK - TEXT,
        theme.muted(),
        false);
    if (!withBody) {
      return;
    }
    p.text(p.ellipsize(texts.body().primary(), TEXT, bodyWidth), TEXT, bodyX, top, theme.text());
    int lineTop = top + TEXT + GAP;
    for (String line : p.wordLines(texts.body().secondary(), SMALL, bodyWidth, BODY_LINES)) {
      p.regular(line, SMALL, bodyX, lineTop, theme.muted(), false);
      lineTop += SMALL + LINE_GAP;
    }
    p.regular(
        p.ellipsize(texts.period(), SMALL, bodyWidth),
        SMALL,
        bodyX,
        top + STACK - SMALL,
        ink.accent(),
        false);
  }

  private void drawPortrait(AnniversaryArt texts, int width, int content) {
    int room = width - INSET * 2;
    int center = width / 2;
    List<String> body = p.wordLines(texts.body().secondary(), SMALL, room, BODY_LINES);
    int bodyHeight = TEXT + GAP + Math.max(0, body.size() * (SMALL + LINE_GAP) - LINE_GAP);
    int full =
        LOGO
            + PORTRAIT_LOGO_GAP
            + STACK
            + PORTRAIT_BODY_GAP
            + bodyHeight
            + PORTRAIT_PERIOD_GAP
            + SMALL;
    boolean whole = full <= content;
    int y = (content - (whole ? full : STACK)) / 2;
    if (whole) {
      drawLogo(center - LOGO / 2, y, LOGO);
      y += LOGO + PORTRAIT_LOGO_GAP;
    }
    centered(p.ellipsizeWords(texts.brand(), TEXT, room), TEXT, center, y, ink.accent());
    y += TEXT + GAP;
    p.textCentered(
        p.ellipsize(texts.title().primary(), TITLE, room), TITLE, center, y, theme.text());
    y += TITLE + GAP;
    centered(
        p.ellipsizeWords(texts.title().secondary(), TEXT, room), TEXT, center, y, theme.muted());
    if (!whole) {
      return;
    }
    y += TEXT + PORTRAIT_BODY_GAP;
    p.textCentered(p.ellipsize(texts.body().primary(), TEXT, room), TEXT, center, y, theme.text());
    int lineTop = y + TEXT + GAP;
    for (String line : body) {
      centered(line, SMALL, center, lineTop, theme.muted());
      lineTop += SMALL + LINE_GAP;
    }
    centered(
        p.ellipsize(texts.period(), SMALL, room),
        SMALL,
        center,
        y + bodyHeight + PORTRAIT_PERIOD_GAP,
        ink.accent());
  }

  private void drawHall(AnniversaryArt texts, int width, int content) {
    int widest =
        Math.max(
            p.width(texts.title().primary(), HALL_TITLE),
            Math.max(
                p.regularWidth(texts.title().secondary(), HALL_TEXT),
                Math.max(
                    p.width(texts.body().primary(), HALL_TEXT),
                    p.regularWidth(texts.body().secondary(), HALL_SMALL))));
    int room = Math.min(widest, width - INSET * 2 - LOGO_ART - HALL_GAP);
    int left = (width - LOGO_ART - HALL_GAP - room) / 2;
    int top = (content - HALL_HEIGHT) / 2;
    int x = left + LOGO_ART + HALL_GAP;
    drawLogo(left, top, LOGO_ART);
    p.text(p.ellipsize(texts.brand(), HALL_TEXT, room), HALL_TEXT, x, top, ink.accent());
    p.text(
        p.ellipsize(texts.title().primary(), HALL_TITLE, room),
        HALL_TITLE,
        x,
        top + (LOGO_ART - HALL_TITLE) / 2,
        theme.text());
    p.regular(
        p.ellipsizeWords(texts.title().secondary(), HALL_TEXT, room),
        HALL_TEXT,
        x,
        top + LOGO_ART - HALL_TEXT,
        theme.muted(),
        false);
    int row = top + LOGO_ART + HALL_GAP;
    int second = row + HALL_TEXT + HALL_LINE_GAP;
    p.text(p.ellipsize(texts.body().primary(), HALL_TEXT, room), HALL_TEXT, x, row, theme.text());
    p.regular(
        p.ellipsizeWords(texts.body().secondary(), HALL_SMALL, room),
        HALL_SMALL,
        x,
        second,
        theme.muted(),
        false);
    p.regular(
        p.ellipsize(texts.period(), HALL_SMALL, LOGO_ART + HALL_GAP - INSET),
        HALL_SMALL,
        left,
        second,
        ink.accent(),
        false);
  }

  private void centered(String text, int size, int center, int top, int rgb) {
    p.regular(text, size, center - p.regularWidth(text, size) / 2, top, rgb, false);
  }

  /** 标志：左上角在 ({@code x}, {@code y})，边长 {@code size}。底形绕中心缩 1 像素，免得曲线顶点在边缘单独凸出一个像素。 */
  int drawLogo(int x, int y, int size) {
    AffineTransform place = AffineTransform.getTranslateInstance(x, y);
    place.scale((double) size / LOGO_ART, (double) size / LOGO_ART);
    double trim = 1 - 1.0 / size;
    double center = LOGO_ART / 2.0;
    AffineTransform plate = new AffineTransform(place);
    plate.translate(center, center);
    plate.scale(trim, trim);
    plate.translate(-center, -center);
    p.shape(plate.createTransformedShape(PLATE), ink.plate());
    BasicStroke pen = new BasicStroke(LOGO_STROKE, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER);
    for (Shape stroke : STROKES) {
      p.shape(place.createTransformedShape(pen.createStrokedShape(stroke)), ink.strokes());
    }
    p.shape(place.createTransformedShape(pen.createStrokedShape(ACCENT)), ink.accent());
    return ink.accent();
  }

  private static Shape plate() {
    Path2D path = new Path2D.Double();
    path.moveTo(144, 72);
    path.curveTo(144, 126, 126, 144, 72, 144);
    path.curveTo(27, 144, 0, 117, 0, 72);
    path.curveTo(0, 18, 18, 0, 72, 0);
    path.curveTo(117, 0, 144, 27, 144, 72);
    path.closePath();
    return path;
  }

  private static Shape line(double x0, double y0, double x1, double y1) {
    Path2D path = new Path2D.Double();
    path.moveTo(x0, y0);
    path.lineTo(x1, y1);
    return path;
  }

  /** 一段三次曲线，其后可再接一个直线终点。 */
  private static Shape curve(double x0, double y0, double... points) {
    Path2D path = new Path2D.Double();
    path.moveTo(x0, y0);
    path.curveTo(points[0], points[1], points[2], points[3], points[4], points[5]);
    if (points.length > 6) {
      path.lineTo(points[6], points[7]);
    }
    return path;
  }
}
