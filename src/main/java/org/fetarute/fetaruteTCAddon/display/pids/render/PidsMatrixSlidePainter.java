package org.fetarute.fetaruteTCAddon.display.pids.render;

import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsRenderer.Painter;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsDivisionView.Segment;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsNoticeView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsVacancyView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Arrival;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.ArrivalMode;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Badge;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Names;

/** 单行灯阵副页。所有位置、字高和线宽以灯珠计量，地图像素由整帧输出时统一映射。 */
final class PidsMatrixSlidePainter {
  private static final int TEXT = 10;
  private final Painter p;
  private final int width;
  private final PidsTheme theme;

  PidsMatrixSlidePainter(Painter p, int width) {
    this.p = p;
    this.width = width;
    this.theme = p.theme();
  }

  /** 先按设计字号省略，再居中，禁止退到小于十行灯的字号。 */
  private void line(String value, int x, int cy, int room, int size, int color, int align) {
    if (room > 0 && !value.isBlank()) {
      p.centeredLine(p.ellipsize(value, size, room), x, cy, room, size, color, align);
    }
  }

  private void pair(Names text, int x, int cy, int room, int color, int align) {
    boolean single = text.secondary().isBlank();
    line(text.primary(), x, single ? cy : cy - 5, room, TEXT, color, align);
    line(text.secondary(), x, cy + 6, room, TEXT, color, align);
  }

  /** 线路与车种、双语目的地、到达信息共用两条行中线。倒计时的单位不随位数平移。 */
  void train(Badge badge, Names title, Arrival arrival, Names minutes) {
    int left = 3;
    var service = new Names(badge.code(), badge.type().orElse(""));
    int codeWidth =
        Math.max(
            22,
            Math.min(
                46,
                Math.max(p.width(service.primary(), TEXT), p.width(service.secondary(), TEXT))));
    pair(service, left, 10, codeWidth, theme.green(), 1);
    int right = width - 4;
    if (arrival.mode() == ArrivalMode.COUNTDOWN) {
      String number = Integer.toString(arrival.minutes());
      int unit = Math.max(p.width(minutes.primary(), TEXT), p.width(minutes.secondary(), TEXT));
      pair(minutes, right - unit, 10, unit, theme.text(), 1);
      right -= unit + 2;
      int titleRoom = right - left - codeWidth - 7;
      int size =
          number.length() > 2
                  || (number.length() == 2
                      && p.width(title.secondary(), TEXT) > titleRoom - p.width(number, 20))
              ? TEXT
              : 20;
      int digits = p.width(number, size);
      line(number, right - digits, 10, digits, size, p.color(arrival.minutesTone()), 2);
      right -= digits;
    } else if (arrival.status().isPresent()) {
      var status = arrival.status().orElseThrow();
      int room =
          Math.min(
              58,
              Math.max(
                  p.width(status.text().primary(), TEXT),
                  p.width(status.text().secondary(), TEXT)));
      right -= room;
      pair(status.text(), right, 10, room, p.color(status.tone()), 2);
    }
    int x = left + codeWidth + 4;
    pair(title, x, 10, right - x - 3, theme.text(), 0);
  }

  /** 未自定义图例时，每个余座等级占屏宽的三分之一。 */
  void legend(PidsVacancyView.Labels labels) {
    int column = width / 3;
    pair(labels.many(), 0, 50, column, theme.green(), 1);
    pair(labels.some(), column, 50, column, theme.amber(), 1);
    pair(labels.few(), 2 * column, 50, width - 2 * column, theme.red(), 1);
  }

  /** 分段括号直接跟随车身。两段之间以相邻车组中心的中点为界，给较短的车组也留出站名宽度。 */
  void segments(List<Segment> parts, List<int[]> spans, int below, int left, int right) {
    if (spans.size() != parts.size()) {
      return;
    }
    int y = below + 1;
    var order =
        IntStream.range(0, spans.size())
            .boxed()
            .sorted(Comparator.comparingInt(i -> spans.get(i)[0]))
            .toList();
    int start = left;
    for (int n = 0; n < order.size(); n++) {
      int index = order.get(n);
      int[] span = spans.get(index);
      p.fill(span[0], y, 1, 2, theme.muted());
      p.fill(span[1] - 1, y, 1, 2, theme.muted());
      p.fill(span[0], y + 1, span[1] - span[0], 1, theme.muted());
      int center = center(span);
      int end =
          n + 1 < order.size() ? (center + center(spans.get(order.get(n + 1)))) / 2 - 1 : right;
      int room = end - start;
      if (room > 0) {
        var part = parts.get(index);
        Names full = part.destination();
        Names shortName = part.terminus().orElse(full);
        String primary =
            p.width(full.primary(), TEXT) <= room ? full.primary() : shortName.primary();
        String secondary =
            shortName.secondary().isBlank() ? full.secondary() : shortName.secondary();
        int w = Math.min(room, Math.max(p.width(primary, TEXT), p.width(secondary, TEXT)));
        int x = Math.max(start, Math.min(center - w / 2, end - w));
        pair(new Names(primary, secondary), x, y + 12, w, theme.text(), 1);
      }
      start = end + 3;
    }
  }

  private static int center(int[] span) {
    return (span[0] + span[1]) / 2;
  }

  /** 安全图标和两种语言的警示均由系统直接绘制，模板不能用图层覆盖警示。 */
  void notice(PidsNoticeView view, boolean right, int titleSize) {
    int block = view.notice().warning() ? theme.amber() : theme.info();
    int iconX = right ? width - 36 : 4;
    p.fill(iconX, 16, 32, 32, block);
    PidsRenderer.matrixNoticeIcon(p, view.notice(), iconX + 4, 20, theme.background());
    int x = right ? 5 : 42;
    int room = width - 48;
    int size = Math.max(TEXT, titleSize);
    line(view.title().primary(), x, 8, room, size, block, 0);
    line(view.title().secondary(), x, 20, room, TEXT, block, 0);
    line(view.body().primary(), x, 33, room, TEXT, theme.text(), 0);
    int cy = 45;
    for (String text : p.wordLines(view.body().secondary(), TEXT, room, 2)) {
      line(text, x, cy, room, TEXT, theme.text(), 0);
      cy += 11;
    }
  }

  /** 禁乘警示沿用上下斜纹，三列文字也按整颗灯排列。 */
  void maintenance(List<Names> labels) {
    for (int i = 0; i < labels.size(); i++) {
      int x = width * i / labels.size();
      int room = width * (i + 1) / labels.size() - x;
      pair(labels.get(i), x + 1, 32, room - 2, theme.amber(), 1);
    }
    for (int x = -4; x < width; x += 8) {
      for (int y = 0; y < 4; y++) {
        p.fill(x + 4 - y, y, 4, 1, theme.amber());
        p.fill(x + y, 60 + y, 4, 1, theme.amber());
      }
    }
  }
}
