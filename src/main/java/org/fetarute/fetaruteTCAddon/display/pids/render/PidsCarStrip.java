package org.fetarute.fetaruteTCAddon.display.pids.render;

import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsSlide.Cars;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsRenderer.Painter;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsDivisionView.Style;

/** 空位和分行页共用的车厢行。车宽、描边、间距和车头小窗都以整颗灯为单位， 返回的坐标与当前画布一致，便于分段括号直接使用车身边缘。 */
record PidsCarStrip(int start, int length, int width, int gap, int split, Cars style) {
  private static final int FULL_TRAIN = 8;

  /** 短编组按八节车的宽度居中，拆开的车段之间再留出三倍车间距。 */
  static PidsCarStrip fit(int left, int right, int count, int splits, Cars style) {
    int pitch = style.dotPitch();
    int first = (left + pitch - 1) / pitch;
    int available = right / pitch - first;
    int gap = (style.gap() + pitch - 1) / pitch;
    int slots = Math.max(count, FULL_TRAIN);
    int width = (available - (slots - 1) * gap) / slots;
    if (width * pitch < 6) {
      gap = 1;
      width = (available - (count - 1) * gap) / count;
    }
    int split = Math.max(1, gap) * 3;
    if (splits > 0) {
      width = Math.min(width, (available - (count - 1) * gap - splits * split) / count);
    }
    int length = count * width + (count - 1) * gap + splits * split;
    int start = first + (available - length) / 2;
    return new PidsCarStrip(
        start * pitch, length * pitch, width * pitch, gap * pitch, split * pitch, style);
  }

  /** 车头朝右时镜像车厢位置，数字和文字本身不翻转。 */
  int x(int index, int offset, boolean right) {
    int slot = index * (width + gap) + offset;
    return start + (right ? length - slot - width : slot);
  }

  /** 点阵车身用熄灯显示反白数字，避免引入额外的灯色。 */
  int ink(Painter p, int color) {
    return p.matrix || style.dotPitch() == 2 ? p.theme().background() : PidsTheme.textOn(color);
  }

  /** 紧凑页的顶边可能是奇数像素，第一排灯仍与屏幕原点同相。 */
  private int top() {
    return style.y() + style.y() % style.dotPitch();
  }

  /** 高度不足整排灯时舍去最后一行，不覆盖相邻图层。 */
  private int height() {
    return (style.y() + style.height() - top()) / style.dotPitch() * style.dotPitch();
  }

  /** 有座车厢多点亮一排底边，无座车厢保持单线轮廓。 */
  void sill(Painter p, int x, int color) {
    int d = style.dotPitch();
    p.fill(x + d, top() + height() - 2 * d, width - 2 * d, d, color);
  }

  /** 轮廓和圆角均占一颗灯，虚线每亮两颗空一颗。 */
  void body(Painter p, int x, Style shape, int color) {
    int d = style.dotPitch();
    int y = top();
    int h = height();
    int background = p.theme().background();
    if (shape == Style.SOLID || shape == Style.HOLLOW) {
      p.fill(x, y, width, h, color);
      if (shape == Style.HOLLOW) {
        p.fill(x + d, y + d, width - 2 * d, h - 2 * d, background);
      }
    } else {
      for (int i = 0; i < width / d; i++) {
        if (i % 3 != 2) {
          p.fill(x + i * d, y, d, d, color);
          p.fill(x + i * d, y + h - d, d, d, color);
        }
      }
      for (int j = 0; j < h / d; j++) {
        if (j % 3 != 2) {
          p.fill(x, y + j * d, d, d, color);
          p.fill(x + width - d, y + j * d, d, d, color);
        }
      }
    }
    p.fill(x, y, d, d, background);
    p.fill(x + width - d, y, d, d, background);
    p.fill(x, y + h - d, d, d, background);
    p.fill(x + width - d, y + h - d, d, d, background);
  }

  /** 小窗与居中的数字之间保留一行车身底色。 */
  void window(Painter p, int x, boolean right, int color, int inkWidth, int inkHeight) {
    int d = style.dotPitch();
    int inset = p.matrix ? 1 : d == 2 ? 2 : 3;
    int w = Math.min(p.matrix ? 3 : 6, width / 4 / d * d);
    int h = p.matrix ? 2 : d == 2 ? 4 : 5;
    if (style.centerInk() && inkWidth > 0 && (width - inkWidth) / 2 <= inset + w) {
      int clearance = (style.height() - inkHeight) / 2 - inset - d;
      // 窄车厢上方只够一条线时，改用数字外侧的方窗，保留原来的边距与点阵规则。
      int side = (width - inkWidth) / 2 - inset - d;
      if (!p.matrix && d == 1 && clearance < 3 && side >= 3) {
        w = Math.min(w, side);
        h = Math.min(h, w);
      } else {
        h = Math.max(d, Math.min(h, clearance / d * d));
      }
    }
    p.fill(right ? x + width - inset - w : x + inset, top() + inset, w, h, color);
  }

  /** 最后留出灯间暗缝，车内数字与外框共用同一个网格。 */
  void finish(Painter p, int x) {
    if (style.dotPitch() == 1) {
      return;
    }
    int background = p.theme().background();
    for (int col = x + 1; col < x + width; col += 2) {
      p.fill(col, style.y(), 1, style.height(), background);
    }
    for (int row = style.y() + 1 - style.y() % 2; row < style.y() + style.height(); row += 2) {
      p.fill(x, row, width, 1, background);
    }
  }

  // 窄车厢只有九列灯，两位数占七列。逐行记录三位掩码，避免对小字号字体隔行采样而断笔。
  private static final String[] DIGITS = {
    "75557", "26227", "71747", "71717", "55711", "74717", "74757", "71111", "75757", "75717"
  };

  /** 原生十格字体放不下时，用三列五行的独立数字字模，保留两列车身边框。 */
  int labelSize(Painter p, String value, int requested) {
    if (requested == 5) {
      return requested;
    }
    int size = p.fittedSize(value, width - 2, requested);
    return p.matrix && p.width(value, size) > width - 2 ? 5 : size;
  }

  /** 点阵小字只支持车号、余座和横线。带前缀的模板缩至小字时回退到余座数。 */
  boolean labelFits(Painter p, String value, int size) {
    if (size == 5 || (style.dotPitch() == 2 && size < 20)) {
      return value.length() * 4 - 1 <= width / style.dotPitch() - 2
          && (value.equals("-") || value.chars().allMatch(Character::isDigit));
    }
    return p.width(value, size) <= width - 2;
  }

  /** 最小数字按 3×5 灯绘制，空位未知时以同宽横线代替。 */
  static void smallDigits(Painter p, String value, int x, int width, Cars style, int color) {
    int columns = value.length() * 4 - 1;
    int d = style.dotPitch();
    int left = x + d * ((width / d - columns) / 2);
    int top = style.y() + style.y() % d + d * ((style.height() / d - 5) / 2);
    for (int i = 0; i < value.length(); i++) {
      int digit = Character.digit(value.charAt(i), 10);
      String rows = digit >= 0 ? DIGITS[digit] : "00700";
      for (int row = 0; row < 5; row++) {
        int bits = rows.charAt(row) - '0';
        for (int col = 0; col < 3; col++) {
          if ((bits & (4 >> col)) != 0) {
            p.fill(left + d * (4 * i + col), top + d * row, 1, 1, color);
          }
        }
      }
    }
  }
}
