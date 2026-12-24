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

  public PidsCommuterPainter(PidsRenderer renderer, PidsLayout layout, PidsView.Labels labels) {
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
          f.platform(track, 9, 9);
          f.p.fill(94, 14, 1, 24, f.t.outline());
          f.p.fill(9, 51, width - 18, 1, f.t.outline());
          f.pair(messages.get(0), 106, 12, width - 205, 20, yellow, false);
          if (messages.size() > 2) {
            f.pair(messages.get(2), width - 96, 16, 86, 12, f.t.text(), true);
          }
          f.pair(messages.get(1), 9, 63, width / 2 - 15, 30, yellow, false);
          f.pair(labels.caption("safe"), width / 2, 67, width / 2 - 10, 20, f.t.text(), true);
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
          int y = more ? 48 : 66;
          if (art.isPresent()) {
            var ad = art.get();
            int accent = ad.paintLogo(f.p, 10, y, 36);
            f.left(ad.brand(), 54, y + 2, 86, 20, accent);
            f.left(title.primary(), 143, y + 2, 63, 20, f.t.text());
            f.left(title.secondary(), 55, y + 25, 86, 10, f.t.muted());
            f.left(ad.period(), 141, y + 25, 74, 10, f.t.muted());
            f.pair(body, 217, y + 2, width - 226, 20, f.t.text(), true);
          } else {
            int split = width * 2 / 5;
            f.pair(title, 9, y, split - 13, 24, changed ? f.t.amber() : f.t.text(), false);
            if (changed) {
              f.right(
                  board.rows().get(0).platform().number(),
                  split,
                  y - 2,
                  width - split - 85,
                  36,
                  f.t.text());
              f.pair(labels.platform(), width - 68, y + 4, 58, 12, f.t.text(), true);
            } else {
              f.pair(body, split, y + 2, width - split - 9, 20, f.t.text(), true);
            }
          }
          if (more) {
            f.rule(91);
            f.next(board.rows().get(1));
          }
        });
  }

  /** 使用已有座位等级，未配置座位时显示横线并从合计中排除。 */
  public BufferedImage seats(PidsView board, Row lead, PidsVacancyView seats) {
    return paint(
        board.theme(),
        f -> {
          f.header(lead, board);
          f.caption(labels.caption("seats"), seats.front());
          var cars = seats.cars();
          int count = cars.size();
          boolean reverse =
              seats.front().orElse(PidsVacancyView.Front.LEFT) == PidsVacancyView.Front.RIGHT;
          int total = 0;
          boolean known = false;
          for (int i = 0; i < count; i++) {
            var car = cars.get(i);
            int slot = reverse ? count - i - 1 : i;
            int x = 9 + (width - 15) * slot / count;
            int w = 9 + (width - 15) * (slot + 1) / count - x - 3;
            boolean none = car.level() == PidsVacancyView.Level.NONE;
            if (!none) {
              known = true;
              total += car.vacant();
            }
            if (w < 2) {
              continue;
            }
            int c = PidsRenderer.levelColor(f.t, car.level());
            f.p.fill(x, 64, w, 28, c);
            f.p.fill(x + 1, 65, w - 2, none ? 26 : 23, f.t.background());
            f.center(none ? "—" : Integer.toString(car.vacant()), x + 1, 66, w - 2, 20, f.t.text());
          }
          int span = (width - 150) / 3;
          if (known) {
            Names sum = labels.caption("total");
            String n = Integer.toString(total);
            f.pair(
                new Names(
                    sum.primary().replace("<count>", n), sum.secondary().replace("<count>", n)),
                9,
                98,
                135,
                12,
                f.t.text(),
                false);
          }
          var names = List.of(seats.labels().many(), seats.labels().some(), seats.labels().few());
          for (int i = 0; i < 3; i++) {
            int x = 150 + i * span;
            f.p.fill(x, 100, 8, 8, List.of(f.t.green(), f.t.amber(), f.t.red()).get(i));
            f.pair(names.get(i), x + 12, 98, span - 14, 12, f.t.text(), false);
          }
        });
  }

  /** 复用联挂、分行的实线、虚线和断开间隔，车号按车头起算。 */
  public BufferedImage division(PidsView board, Row lead, PidsDivisionView parts) {
    return paint(
        board.theme(),
        f -> {
          f.header(lead, board);
          f.caption(parts.title(), parts.front());
          boolean right = parts.front().filter(PidsVacancyView.Front.RIGHT::equals).isPresent();
          var cars =
              layout.slides().get(PidsSlide.Kind.DIVISION).layers().stream()
                  .filter(PidsSlide.Cars.class::isInstance)
                  .map(PidsSlide.Cars.class::cast)
                  .findFirst()
                  .orElseThrow();
          var style = new PidsSlide.Cars(65, 9, 18, 3, cars.label());
          var spans =
              renderer.drawDividedTrain(
                  f.p, parts.segments(), parts.badge().color(), right, 9, width - 9, style, true);
          renderer.drawSegmentLabels(f.p, parts.segments(), spans, 84, 9, width - 9);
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
      int first = Math.min(w, p.width(n.primary(), 12));
      left(n.primary(), x, y, first, 12, color);
      left(n.secondary(), x + first + 6, y + 2, w - first - 6, 10, t.muted());
    }

    String time(Row r) {
      if (r.departure().isPresent()) {
        return r.departure().get();
      }
      return r.arrival().mode() == PidsView.ArrivalMode.COUNTDOWN
          ? r.arrival().minutes() + " " + labels.minutes().primary()
          : "--";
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

    void platform(String number, int x, int y) {
      center(number, x, y, 31, 24, t.text());
      pair(labels.platform(), x + 33, y, 48, 12, t.text(), false);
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

    void header(Row r, PidsView view) {
      left(time(r), 8, 9, 72, 24, t.text());
      p.fill(84, 8, 37, 24, r.badge().color());
      center(r.badge().code(), 85, 10, 35, 20, PidsTheme.textOn(r.badge().color()));
      pair(type(r), 131, 5, 63, 20, t.text(), false);
      pair(r.destination().terminus(), 198, 5, width - 289, 20, t.text(), false);
      if (layout.has(PidsLayout.Commuter.NUMBERED)
          && !r.platform().changed()
          && !r.platform().hollow()) {
        platform(String.join("/", view.platforms()), width - 80, 8);
      } else {
        pair(status(r), width - 87, 7, 78, 12, tone(r), true);
      }
      rule(41);
    }

    void next(Row r) {
      pair(labels.caption("next"), 9, 98, 57, 12, t.text(), false);
      left(time(r), 72, 98, 58, 20, t.text());
      pair(type(r), 135, 98, 65, 12, t.text(), false);
      pair(r.destination().terminus(), 207, 98, width - 299, 12, t.text(), false);
      pair(status(r), width - 88, 98, 79, 12, tone(r), true);
    }

    void caption(Names title, Optional<PidsVacancyView.Front> front) {
      boolean left = front.filter(PidsVacancyView.Front.LEFT::equals).isPresent();
      inline(title, left ? 84 : 9, 47, width - 93, t.text());
      front.ifPresent(
          dir -> inline(labels.caption("front"), left ? 9 : width - 73, 47, 67, t.text()));
    }

    void lead(Row r) {
      int bg = r.badge().color(), ink = PidsTheme.textOn(bg);
      p.fill(0, 0, 128, 102, bg);
      p.fill(6, 6, 34, 19, ink);
      center(r.badge().code(), 6, 9, 34, 12, bg);
      left(type(r).primary(), 45, 8, 34, 12, ink);
      right(type(r).secondary(), 80, 10, 42, 10, ink);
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
      if (view.rows().isEmpty()) {
        pair(view.emptyMessages().getFirst(), x + 8, 65, half - 16, 12, t.muted(), false);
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
          center(line.primary(), left, 9 + i * 39, room, 20, PidsTheme.DARK.amber());
          center(line.secondary(), left, 30 + i * 39, room, 10, PidsTheme.PAPER);
        }
        return;
      }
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
      left(type(r).primary(), left + 34, 69, 38, 12, ink);
      left(type(r).secondary(), left + 74, 70, room - 74, 10, ink);
      if (view.rows().size() > 1) {
        var n = view.rows().get(1);
        left(time(n), x + 7, 95, 57, 12, t.text());
        if (half > 200) {
          left(type(n).primary(), x + 132, 95, 49, 12, t.text());
          left(type(n).secondary(), x + 132, 109, 49, 10, t.muted());
        } else {
          inline(type(n), x + 7, 109, 57, t.muted());
        }
        pair(n.destination().terminus(), x + 68, 95, Math.min(60, half - 135), 12, t.text(), false);
        pair(status(n), x + half - 65, 95, 58, 12, tone(n), true);
      }
    }
  }
}
