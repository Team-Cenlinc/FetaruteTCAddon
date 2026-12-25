package org.fetarute.fetaruteTCAddon.display.pids.render;

import java.util.List;
import org.fetarute.fetaruteTCAddon.display.pids.campaign.PidsCampaignArt;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsNotice;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsNoticeView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Arrival;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Badge;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Names;

/** 圆标副页沿用地铁主页的首班区域和说明区，车厢页为编组图留出更高的下半屏。 */
final class PidsRoundSlidePainter {
  private final PidsRenderer.Painter p;
  private final PidsTheme theme;
  private final int width;

  PidsRoundSlidePainter(PidsRenderer.Painter p, int width) {
    this.p = p;
    this.theme = p.theme();
    this.width = width;
  }

  /** 横屏的标题、译名从主页终点列起笔，左侧图标始终保留 48 像素安全区。 */
  void notice(PidsNoticeView view, boolean right, int titleSize, int bottom) {
    int color = view.notice().warning() ? theme.amber() : theme.info();
    if (width == 128) {
      icon(view.notice(), 34, 14, color);
      p.fit(view.title().primary(), 6, 86, 116, titleSize, theme.text(), 1);
      p.fit(view.title().secondary(), 6, 115, 116, 12, theme.muted(), 1);
      p.fill(0, 144, width, bottom - 144, theme.panel());
      p.fit(view.body().primary(), 6, 162, 116, 12, theme.text(), 1);
      int y = 186;
      for (String line : p.wordLines(view.body().secondary(), 10, 116, 3)) {
        p.fit(line, 6, y, 116, 10, theme.muted(), 1);
        y += 14;
      }
      return;
    }
    icon(view.notice(), right ? width - 68 : 8, 8, color);
    int x = right ? 12 : 78;
    p.fit(view.title().primary(), x, 10, width - 90, titleSize, theme.text(), 0);
    p.fit(view.title().secondary(), x, 44, width - 90, 20, theme.muted(), 0);
    message(view.body(), bottom, theme.panel(), theme.text(), theme.muted());
  }

  /** 活动标志与圆标占同一格。品牌和日期共用右缘，正文仍来自活动的本地化文案。 */
  void campaign(PidsCampaignArt.Branded art, int bottom) {
    int accent = art.paintLogo(p, 8, 8, 60);
    p.fit(art.title().primary(), 78, 8, width - 196, 30, theme.text(), 0);
    p.fit(art.title().secondary(), 78, 44, width - 196, 20, theme.muted(), 0);
    p.centeredLine(art.brand(), width - 108, 23, 96, 20, accent, 2);
    p.centeredLine(art.period(), width - 108, 54, 96, 12, theme.muted(), 2);
    message(art.body(), bottom, theme.panel(), theme.text(), theme.muted());
  }

  /** 禁乘时整条黄底保留给安全指令，不能被活动文案、站台号或倒计时占用。 */
  void maintenance(List<Names> labels) {
    int yellow = theme.amber();
    icon(PidsNotice.PASSING, 8, 8, yellow);
    p.fit(labels.get(0).primary(), 78, 7, width - 218, 30, yellow, 0);
    p.fit(labels.get(0).secondary(), 78, 44, width - 218, 20, theme.text(), 0);
    p.fit(labels.get(2).primary(), width - 132, 12, 120, 24, theme.text(), 2);
    p.fit(labels.get(2).secondary(), width - 132, 46, 120, 12, theme.text(), 2);
    message(labels.get(1), 128, yellow, PidsTheme.INK, PidsTheme.INK);
  }

  private void icon(PidsNotice notice, int x, int y, int color) {
    p.disc(x, y, 60, color);
    PidsRenderer.drawNoticeIcon(p, notice, x + 6, y + 6, PidsTheme.textOn(color));
  }

  private void message(Names body, int bottom, int background, int ink, int muted) {
    p.fill(0, 76, width, bottom - 76, background);
    p.fit(body.primary(), 12, 81, width - 24, 20, ink, 0);
    p.fit(body.secondary(), 12, 106, width - 24, 12, muted, 0);
  }

  /** 车厢图上方使用主页的倒计时组件，使实时角标和状态切换在翻页时保持一致。 */
  void train(Badge badge, Names title, Arrival arrival, Names minutes) {
    p.fill(0, 0, width, 42, theme.panel());
    p.lineBadge(8, 4, 34, 34, badge.code(), badge.color(), badge.hollow());
    p.fit(title.primary(), 50, 4, width - 178, 20, theme.text(), 0);
    p.fit(title.secondary(), 50, 27, width - 178, 10, theme.muted(), 0);
    p.arrivalCell(width - 120, 1, 112, 40, arrival, minutes);
  }
}
