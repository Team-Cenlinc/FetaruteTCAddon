package org.fetarute.fetaruteTCAddon.display.pids.render;

import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsSlide.Cars;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsRenderer.Painter;

/** 空位和分行页共用的车厢行。分段括号和车头小窗与车身使用同一组像素坐标。 */
record PidsCarStrip(int start, int length, int width, int gap, int split, Cars style) {
  private static final int FULL_TRAIN = 8;

  /** 短编组按八节车的宽度居中，拆开的车段之间再留出三倍车间距。 */
  static PidsCarStrip fit(int left, int right, int count, int splits, Cars style) {
    int available = right - left;
    int gap = style.gap();
    int slots = Math.max(count, FULL_TRAIN);
    int width = (available - (slots - 1) * gap) / slots;
    if (width < 6 && count > 0) {
      gap = 1;
      width = (available - (count - 1) * gap) / count;
    }
    int split = Math.max(1, gap) * 3;
    if (splits > 0) {
      width = Math.min(width, (available - (count - 1) * gap - splits * split) / count);
    }
    int length = count * width + (count - 1) * gap + splits * split;
    int start = left + (available - length) / 2;
    return new PidsCarStrip(start, length, width, gap, split, style);
  }

  /** 车头朝右时镜像车厢位置，数字和文字本身不翻转。 */
  int x(int index, int offset, boolean right) {
    int slot = index * (width + gap) + offset;
    return start + (right ? length - slot - width : slot);
  }

  /** 在车头一端开窗，车号占到窗位时优先保留数字四周的空白。 */
  void window(Painter p, int x, boolean right, int color, int inkWidth, int inkHeight) {
    int inset = 3;
    int w = Math.min(6, width / 4);
    int h = 5;
    if (style.centerInk() && inkWidth > 0 && (width - inkWidth) / 2 <= inset + w) {
      int clearance = (style.height() - inkHeight) / 2 - inset - 1;
      // 窄车厢上方只够一条线时，改用数字外侧的方窗，保留原来的边距。
      int side = (width - inkWidth) / 2 - inset - 1;
      if (clearance < 3 && side >= 3) {
        w = Math.min(w, side);
        h = Math.min(h, w);
      } else {
        h = Math.max(1, Math.min(h, clearance));
      }
    }
    p.fill(right ? x + width - inset - w : x + inset, style.y() + inset, w, h, color);
  }
}
