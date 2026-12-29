package org.fetarute.fetaruteTCAddon.display.pids.render;

import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import org.fetarute.fetaruteTCAddon.display.pids.campaign.PidsCampaignArt;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayout;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsSlide;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsDivisionView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsStopListView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsVacancyView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Names;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Row;

/** 通勤屏的跨行组件。一次渲染只使用一帧不可变数据，左右两栏各自按站台取车。 */
public final class PidsCommuterPainter {
  private final PidsRenderer renderer;
  private final PidsLayout layout;
  private final int width;
  private final PidsView.Labels labels;
  private final boolean translated;

  public PidsCommuterPainter(PidsRenderer renderer, PidsLayout layout, PidsView.Labels labels) {
    this(renderer, layout, labels, false);
  }

  /** 单行车种的语言在提交渲染时确定，异步绘制时不再读时钟。 */
  public PidsCommuterPainter(
      PidsRenderer renderer, PidsLayout layout, PidsView.Labels labels, boolean translated) {
    this.translated = translated;
    this.renderer = renderer;
    this.layout = layout;
    this.labels = labels;
    width = layout.width();
  }

  /** 双站台的一侧。警示只抢占本侧，另一个站台继续报车。 */
  public record Side(PidsView board, List<Names> warning) {
    public Side {
      warning = List.copyOf(warning);
    }
  }

  private BufferedImage paint(PidsTheme theme, Consumer<Frame> body) {
    return renderer.paint(
        width, layout.height(), theme, layout.boldFrom(), p -> body.accept(new Frame(p)));
  }

  /** 按站牌投影的左右顺序绘制，单股道绑定保留另一侧空位。 */
  public BufferedImage island(PidsTheme theme, List<Side> sides) {
    return paint(
        theme,
        f -> {
          for (int i = 0; i < sides.size(); i++) {
            f.side(sides.get(i), i == 1);
          }
          if (layout.has(PidsLayout.Commuter.ISLAND_ETA)) {
            f.p.fill(width / 2 - 1, 33, 2, 95, theme.outline());
          } else {
            f.p.fill(width / 2 - 1, 92, 1, 30, theme.outline());
          }
        });
  }

  /** 通过与禁乘使用固定黑黄配色，不接受活动页和昼夜配色覆盖。 */
  public BufferedImage warning(String track, List<Names> messages) {
    return paint(
        PidsTheme.DARK,
        f -> {
          int yellow = f.t.amber();
          f.stripes(0, width);
          // 数字按双语标题区居中。40 号单个数字着色高 28 像素，较宽的号码按列宽缩字。
          int headerTop = 13, headerBottom = 43, bodyBottom = 107;
          f.p.centeredLine(track, 9, (headerTop + headerBottom) / 2, 31, 40, f.t.text(), 1);
          f.p.bottomBlock(labels.platform(), 42, headerBottom, 48, 12, f.t.text(), 0);
          f.p.fill(94, headerTop, 1, headerBottom - headerTop, f.t.outline());
          f.rule(51);
          f.p.bottomBlock(messages.get(0), 106, headerBottom, width - 205, 20, yellow, 0);
          if (messages.size() > 2) {
            f.p.bottomBlock(messages.get(2), width - 95, headerBottom, 86, 12, f.t.text(), 2);
          }
          f.p.bottomBlock(messages.get(1), 9, bodyBottom, width / 2 - 15, 30, yellow, 0);
          f.p.bottomBlock(
              labels.caption("safe"), width / 2, bodyBottom, width / 2 - 9, 20, f.t.text(), 2);
        });
  }

  /** 停站与后续页共用头部，页数包含最后一张后续页。 */
  public BufferedImage portrait(PidsStopListView view, Row lead, List<Row> following, int pages) {
    return paint(
        view.theme(),
        f -> {
          f.lead(lead);
          var list = layout.stopList().orElseThrow();
          boolean next = !following.isEmpty();
          Names title = labels.caption(next ? "next" : "stops");
          f.inline(title, 6, 105, 91, f.t.text());
          if (next) {
            for (int i = 0; i < following.size(); i++) {
              f.following(following.get(i), 125 + i * 64);
            }
          } else {
            new PidsStopListPainter(renderer, f.p).drawBody(list, view, true);
          }
          if (pages > 1) {
            f.right((next ? pages : view.page() + 1) + "/" + pages, 98, 108, 25, 10, f.t.muted());
          }
        });
  }

  /** 内容行可显示活动、通知或进站广播。没有后续车时内容在剩余区域居中。 */
  public BufferedImage message(
      PidsView board,
      Names title,
      Names body,
      Optional<PidsCampaignArt.Branded> art,
      boolean changed) {
    return paint(
        board.theme(),
        f -> {
          f.header(board.rows().get(0), board);
          boolean more = board.rows().size() > 1;
          int cy = more ? 66 : 85;
          if (art.isPresent()) {
            var ad = art.get();
            int accent = ad.paintLogo(f.p, 9, cy - 18, 36);
            int bottom = cy + 15;
            f.p.bottomBlock(
                new Names(ad.brand(), title.secondary()), 54, bottom, 86, 20, accent, 0);
            f.p.bottomBlock(
                new Names(title.primary(), ad.period()), 143, bottom, 72, 20, f.t.text(), 0);
            f.p.bottomBlock(body, 217, bottom, width - 226, 20, f.t.text(), 2);
          } else {
            int split = width * 2 / 5;
            if (changed) {
              f.block(title, 9, cy, split - 13, 24, f.t.amber(), false);
              int label =
                  Math.min(
                      58,
                      Math.max(
                          f.p.width(labels.platform().primary(), 12),
                          f.p.width(labels.platform().secondary(), 10)));
              int labelX = width - 9 - label;
              f.p.centeredLine(
                  board.rows().getFirst().platform().number(),
                  split,
                  cy,
                  labelX - split - 10,
                  40,
                  f.t.text(),
                  2);
              f.block(labels.platform(), labelX, cy, label, 12, f.t.text(), true);
            } else if (title.equals(labels.caption("incoming"))) {
              f.block(title, 9, cy, split - 13, 24, f.t.text(), false);
              f.block(body, split, cy, width - split - 9, 20, f.t.text(), true);
            } else {
              f.p.bottomBlock(title, 9, cy + 17, split - 13, 24, f.t.text(), 0);
              f.p.bottomBlock(body, split, cy + 17, width - split - 9, 20, f.t.text(), 2);
            }
          }
          if (more) {
            f.rule(91);
            f.next(board.rows().get(1));
          }
        });
  }

  /** 每节车只标剩余座位，未配置座位时显示横线。底部三列同宽，分别标出座位等级。 */
  public BufferedImage seats(PidsView board, Row lead, PidsVacancyView seats) {
    return paint(
        board.theme(),
        f -> {
          f.header(lead, board);
          f.caption(labels.caption("seats"), seats.front());
          var cars = seats.cars();
          boolean right = seats.front().filter(PidsVacancyView.Front.RIGHT::equals).isPresent();
          var style = carStyle(PidsSlide.Kind.VACANCY).withGeometry(64, 9, 24, 3);
          var strip = PidsCarStrip.fit(style.inset(), width - style.inset(), cars.size(), 0, style);
          int w = strip.width();
          // 长编组用同一字号给两位余座和首节小窗留出间隔。
          int size = w < 32 && cars.stream().anyMatch(car -> car.vacant() >= 10) ? 12 : 20;
          for (int i = 0; i < cars.size() && w >= 2; i++) {
            var car = cars.get(i);
            int x = strip.x(i, 0, right);
            boolean none = car.level() == PidsVacancyView.Level.NONE;
            int c = PidsRenderer.levelColor(f.t, car.level());
            f.p.fill(x, 64, w, 28, c);
            f.p.fill(x + 1, 65, w - 2, none ? 26 : 23, f.t.background());
            String label = none ? "—" : Integer.toString(car.vacant());
            if (i == 0) {
              f.p.carWindow(strip, x, right, f.t.text(), label, size);
            }
            f.p.centeredLine(label, x + 1, none ? 78 : 76, w - 2, size, f.t.text(), 1);
          }
          var names = List.of(seats.labels().many(), seats.labels().some(), seats.labels().few());
          var colors = List.of(f.t.green(), f.t.amber(), f.t.red());
          for (int i = 0; i < names.size(); i++) {
            var name = names.get(i);
            int span = (width - 18) / names.size();
            int labelWidth =
                Math.min(
                    span - 12,
                    Math.max(f.p.width(name.primary(), 12), f.p.width(name.secondary(), 10)));
            int x = 9 + (width - 18 - labelWidth - 12) * i / (names.size() - 1);
            f.p.fill(x, 100, 8, 8, colors.get(i));
            f.block(name, x + 12, 110, labelWidth, 12, f.t.text(), false);
          }
        });
  }

  /** 紧凑车厢页复用样式包的车色和小窗规则，两页均按八节车的基准宽度居中。 */
  private PidsSlide.Cars carStyle(PidsSlide.Kind kind) {
    return layout.slides().get(kind).layers().stream()
        .filter(PidsSlide.Cars.class::isInstance)
        .map(PidsSlide.Cars.class::cast)
        .findFirst()
        .orElseThrow();
  }

  /** 复用联挂、分行的实线、虚线和断开间隔，车号按车头起算。 */
  public BufferedImage division(PidsView board, Row lead, PidsDivisionView parts) {
    return paint(
        board.theme(),
        f -> {
          f.header(lead, board);
          f.caption(parts.title(), parts.front());
          boolean right = parts.front().filter(PidsVacancyView.Front.RIGHT::equals).isPresent();
          var style = carStyle(PidsSlide.Kind.DIVISION).withGeometry(65, 9, 18, 3);
          var spans =
              renderer.drawDividedTrain(
                  f.p, parts.segments(), parts.badge(), right, 9, width - 9, style, true);
          renderer.drawSegmentLabels(
              f.p, parts.segments(), spans, 84, 9, width - 9, style.centerInk());
        });
  }

  /** 所有列按实际像素宽度缩字，到最小字号才省略，绝不借用邻列。 */
  private final class Frame {
    private final PidsRenderer.Painter p;
    private final PidsTheme t;

    Frame(PidsRenderer.Painter p) {
      this.p = p;
      t = p.theme();
    }

    void text(String s, int x, int y, int w, int size, int color, int align) {
      p.fit(s, x, y, w, size, color, align);
    }

    void left(String s, int x, int y, int w, int size, int color) {
      text(s, x, y, w, size, color, 0);
    }

    void center(String s, int x, int y, int w, int size, int color) {
      text(s, x, y, w, size, color, 1);
    }

    void right(String s, int x, int y, int w, int size, int color) {
      text(s, x, y, w, size, color, 2);
    }

    void pair(Names n, int x, int y, int w, int size, int color, boolean end) {
      text(n.primary(), x, y, w, size, color, end ? 2 : 0);
      text(n.secondary(), x, y + size + 1, w, 10, t.muted(), end ? 2 : 0);
    }

    void inline(Names n, int x, int y, int w, int color) {
      int size = 12;
      int first = Math.min(w, p.width(n.primary(), size));
      left(n.primary(), x, y, first, size, color);
      left(n.secondary(), x + first + 6, y + size - 10, w - first - 6, 10, t.muted());
    }

    /** 单行只放一个车种名或当页经由。译名缺失时保持主语言，避免翻出空格。 */
    String service(Row row) {
      var name = type(row);
      String primary = name.primary();
      String secondary = name.secondary();
      String current =
          primary.isBlank() || (translated && !secondary.isBlank()) ? secondary : primary;
      return row.destination().remark().flatMap(PidsView.Remark::firstVia).orElse(current);
    }

    /** 与横屏和车站表格的发车栏使用相同的终到规则。 */
    String time(Row r) {
      return r.departureOrEta(labels.minutes());
    }

    Names type(Row r) {
      return new Names(r.badge().type().orElse(""), r.badge().secondaryType());
    }

    Names status(Row r) {
      return r.arrival().status().map(PidsView.Label::text).orElse(new Names("", ""));
    }

    int tone(Row r) {
      return r.arrival().status().map(s -> p.color(s.tone())).orElse(t.text());
    }

    void rule(int y) {
      p.fill(9, y, width - 18, 1, t.outline());
    }

    /** 相邻的数字、分隔线和双语说明按整组内容对齐，cy 是该区域的竖向中点。 */
    void block(Names names, int x, int cy, int w, int size, int color, boolean end) {
      p.centeredBlock(names, x, cy, w, size, color, t.muted(), end ? 2 : 0);
    }

    void platform(String number, int x, int cy) {
      p.centeredLine(number, x, cy, 31, 24, t.text(), 1);
      block(labels.platform(), x + 33, cy, 48, 12, t.text(), true);
    }

    void stripes(int x, int w) {
      for (int y = 0; y < 5; y++) {
        for (int i = 0; i < w; i++) {
          if ((i + y) % 16 < 8) {
            p.fill(x + i, y, 1, 1, t.amber());
            p.fill(x + i, 127 - y, 1, 1, t.amber());
          }
        }
      }
    }

    /** 到发、宣传、分行与车厢页复用同一表头。车种、终点和右侧列与后续行同轴。 */
    void header(Row r, PidsView view) {
      p.centeredLine(time(r), 9, 20, 71, 24, t.text(), 0);
      p.fill(84, 8, 37, 24, r.badge().color());
      p.centeredCode(r.badge().code(), 20, 35, 84, 8, 37, 24, PidsTheme.textOn(r.badge().color()));
      block(type(r), 131, 20, 63, 20, t.text(), false);
      block(r.destination().terminus(), 198, 20, width - 292, 20, t.text(), false);
      if (layout.has(PidsLayout.Commuter.NUMBERED)
          && !r.platform().changed()
          && !r.platform().hollow()) {
        platform(String.join("/", view.platforms()), width - 90, 20);
      } else {
        block(status(r), width - 88, 20, 79, 12, tone(r), true);
      }
      rule(41);
    }

    void next(Row r) {
      block(labels.caption("next"), 9, 110, 57, 12, t.text(), false);
      p.centeredLine(time(r), 72, 110, 55, 20, t.text(), 0);
      block(type(r), 131, 110, 63, 12, t.text(), false);
      block(r.destination().terminus(), 198, 110, width - 292, 12, t.text(), false);
      block(status(r), width - 88, 110, 79, 12, tone(r), true);
    }

    void caption(Names title, Optional<PidsVacancyView.Front> front) {
      boolean left = front.filter(PidsVacancyView.Front.LEFT::equals).isPresent();
      int x = left ? 84 : 9;
      int roomForTitle = width - (front.isPresent() ? 93 : 18);
      // 联挂标题含编组长度和去向，长标题分行，不挤占车头标记或车厢上边框。
      if (p.width(title.primary(), 12) + 6 + p.width(title.secondary(), 10) > roomForTitle) {
        p.centeredLine(title.primary(), x, 48, roomForTitle, 12, t.text(), 0);
        p.centeredLine(title.secondary(), x, 59, roomForTitle, 10, t.muted(), 0);
      } else {
        inline(title, x, 47, roomForTitle, t.text());
      }
      if (front.isPresent()) {
        var name = labels.caption("front");
        int room = Math.min(66, p.width(name.primary(), 12) + 6 + p.width(name.secondary(), 10));
        inline(name, left ? 9 : width - 9 - room, 47, room, t.text());
      }
    }

    void lead(Row r) {
      int bg = r.badge().color(), ink = PidsTheme.textOn(bg);
      p.fill(0, 0, 128, 102, bg);
      p.fill(6, 6, 34, 19, ink);
      p.centeredCode(r.badge().code(), 12, 34, 6, 6, 34, 19, bg);
      p.centeredLine(service(r), 45, 15, 77, 12, ink, 2);
      left(r.destination().terminus().primary(), 6, 29, 116, 24, ink);
      left(r.destination().terminus().secondary(), 6, 55, 116, 10, ink);
      p.fill(6, 70, 116, 1, ink);
      left(time(r), 6, 77, 55, 20, ink);
      right(status(r).primary(), 63, 74, 59, 12, ink);
      right(status(r).secondary(), 63, 88, 59, 10, ink);
    }

    void following(Row r, int y) {
      if (y > 125) {
        p.fill(6, y - 2, 116, 1, t.outline());
      }
      left(time(r), 6, y + 3, 58, 20, t.text());
      pair(type(r), 65, y, 57, 12, t.text(), true);
      boolean alert =
          r.arrival()
              .status()
              .filter(s -> s.tone() != PidsView.Tone.NORMAL || r.destination().struck())
              .isPresent();
      pair(r.destination().terminus(), 6, y + 29, alert ? 60 : 116, 12, t.text(), false);
      if (alert) {
        pair(status(r), 68, y + 29, 54, 12, tone(r), true);
      }
    }

    /** 站台号始终贴近股道。警示只能覆盖本站台的内容区，不能盖住号码。 */
    void metroSide(Side side, boolean right, int x, int half) {
      var view = side.board();
      int edge = right ? x + half - 40 : x;
      int caption = right ? edge - 52 : edge + 47;
      p.fill(edge, 0, 40, 32, t.text());
      center(view.platforms().getFirst(), edge, 1, 40, 30, t.background());
      text(labels.platform().primary(), caption, 3, 44, 12, t.text(), right ? 2 : 0);
      text(labels.platform().secondary(), caption, 17, 44, 10, t.muted(), right ? 2 : 0);
      p.fill(x, 32, half, 1, t.outline());
      if (!side.warning().isEmpty()) {
        p.fill(x, 33, half, 95, PidsTheme.DARK.background());
        int pitch = 95 / side.warning().size();
        for (int i = 0; i < side.warning().size(); i++) {
          var line = side.warning().get(i);
          int y = 33 + i * pitch + (pitch - 31) / 2;
          center(line.primary(), x + 6, y, half - 12, 20, PidsTheme.DARK.amber());
          center(line.secondary(), x + 6, y + 21, half - 12, 10, PidsTheme.PAPER);
        }
        return;
      }
      view.callHint().ifPresent(hint -> pair(hint, x + 8, 96, half - 16, 12, t.info(), false));
      if (view.rows().isEmpty()) {
        pair(
            view.emptyMessages().getFirst(),
            x + 8,
            view.callHint().isPresent() ? 48 : 65,
            half - 16,
            12,
            t.muted(),
            false);
        return;
      }
      var first = view.rows().getFirst();
      boolean wide = half > 200;
      boolean crowded =
          first.arrival().minutes() > 9
              && p.width(first.destination().terminus().primary(), 20) > 80;
      int diameter = wide ? (crowded ? 36 : 42) : (crowded ? 32 : 36);
      int start = x + 8 + diameter + 7;
      for (int i = 0; i < Math.min(2, view.rows().size()); i++) {
        var row = view.rows().get(i);
        boolean lead = i == 0;
        var arrival = row.arrival();
        if (!lead || arrival.highlightColor().isPresent()) {
          p.fill(
              x, lead ? 33 : 88, half, lead ? 55 : 40, arrival.highlightColor().orElse(t.panel()));
        }
        int cy = lead ? 61 : 108;
        int size = lead ? diameter : 28;
        var badge = row.badge();
        p.lineBadge(
            x + 8 + (diameter - size) / 2,
            cy - size / 2,
            size,
            size,
            badge.code(),
            arrival.inkOnHighlight(badge.color()),
            badge.hollow());
        int cell =
            switch (arrival.mode()) {
              case HIGHLIGHT -> 48;
              case DASH -> 68;
              case COUNTDOWN -> arrival
                  .status()
                  .map(label -> label.boxed() ? 76 : 68)
                  .orElse(!lead || (arrival.minutes() > 9 && !crowded) ? 60 : 48);
            };
        // 窄屏的两位数需同时放下角标和分钟，不挤占长站名的最后一个字。
        if (t.timing() == PidsTheme.Timing.SIGNAL && arrival.minutes() > 9) {
          cell = Math.max(cell, 56);
        }
        int end = x + half - 6 - cell;
        var dest = row.destination().terminus();
        left(
            dest.primary(),
            start,
            lead ? (wide ? 37 : 40) : 91,
            end - start - 3,
            lead ? (wide ? 30 : 24) : 20,
            arrival.inkOnHighlight(p.color(row.destination().tone())));
        left(
            dest.secondary(),
            start,
            lead ? (wide ? 70 : 68) : 114,
            end - start - 3,
            lead ? 12 : 10,
            arrival.inkOnHighlight(t.muted()));
        int height = lead ? 40 : 32;
        p.arrivalCell(end, cy - height / 2, cell, height, arrival, labels.minutes());
      }
    }

    /** 站台号固定在靠股道的外缘，空屏和分侧警示也保留号码。 */
    void side(Side side, boolean right) {
      var view = side.board();
      boolean metro = layout.has(PidsLayout.Commuter.ISLAND_ETA);
      int half = width / 2;
      int x = right ? half : 0;
      if (metro) {
        metroSide(side, right, x, half);
        return;
      }
      int gutter = 50;
      int base = right ? x : gutter;
      int edge = right ? width - gutter : 0;
      center(view.platforms().getFirst(), edge + 2, 10, 46, 40, t.text());
      center(labels.platform().primary(), edge, 53, gutter, 12, t.text());
      center(labels.platform().secondary(), edge, 67, gutter, 10, t.text());
      int room = half - gutter - 14;
      int left = base + 7;
      if (!side.warning().isEmpty()) {
        p.fill(base, 0, half - gutter, 128, PidsTheme.DARK.background());
        for (int i = 0; i < side.warning().size(); i++) {
          var line = side.warning().get(i);
          int cy = (2 * i + 1) * 64 / side.warning().size();
          // 通过提示只有两组，窄栏的长译名可以换行。三组工程车警示仍各占三分之一。
          if (side.warning().size() == 2 && p.width(line.secondary(), 10) > room) {
            var lines =
                new PidsBulletinTypesetter((text, size, primary) -> p.width(text, size))
                    .wrap(line.secondary(), 10, room, false);
            if (lines.size() >= 2) {
              p.centeredLine(line.primary(), left, cy - 11, room, 20, PidsTheme.DARK.amber(), 1);
              p.centeredLine(lines.getFirst(), left, cy + 5, room, 10, PidsTheme.PAPER, 1);
              p.centeredLine(
                  String.join(" ", lines.subList(1, lines.size())),
                  left,
                  cy + 16,
                  room,
                  10,
                  PidsTheme.PAPER,
                  1);
              continue;
            }
          }
          p.centeredBlock(line, left, cy, room, 20, PidsTheme.DARK.amber(), PidsTheme.PAPER, 1);
        }
        return;
      }
      view.callHint().ifPresent(hint -> pair(hint, x + 7, 97, half - 14, 12, t.text(), false));
      if (view.rows().isEmpty()) {
        pair(view.emptyMessages().get(0), left, 25, room, 12, t.muted(), false);
        return;
      }

      var r = view.rows().getFirst();
      int bg = r.badge().color(), ink = PidsTheme.textOn(bg);
      p.fill(base, 0, half - gutter, 87, bg);
      left(time(r), left, 6, 55, 20, ink);
      right(status(r).primary(), left + 57, 3, room - 57, 12, ink);
      right(status(r).secondary(), left + 57, 16, room - 57, 10, ink);
      left(r.destination().terminus().primary(), left, 28, room, 24, ink);
      left(r.destination().terminus().secondary(), left, 54, room, 10, ink);
      left(r.badge().code(), left, 69, 30, 12, ink);
      right(service(r), left + 34, 69, room - 34, 12, ink);
      if (view.rows().size() > 1) {
        var n = view.rows().get(1);
        // 后续班次共用 12 + 1 + 10 像素的两行。窄屏车种与终点译名同高。
        int top = 97;
        left(time(n), x + 7, top, 57, 12, t.text());
        if (half > 200) {
          pair(
              new Names(type(n).primary(), n.secondaryTypeOrVia()),
              x + 132,
              top,
              49,
              12,
              t.text(),
              false);
        } else {
          left(service(n), x + 7, top + 13, 57, 10, t.muted());
        }
        pair(
            n.destination().terminus(), x + 68, top, Math.min(60, half - 135), 12, t.text(), false);
        pair(status(n), x + half - 65, top, 58, 12, tone(n), true);
      }
    }
  }
}
