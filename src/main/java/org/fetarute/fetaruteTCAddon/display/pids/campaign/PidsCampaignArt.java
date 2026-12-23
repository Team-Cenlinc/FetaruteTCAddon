package org.fetarute.fetaruteTCAddon.display.pids.campaign;

import org.fetarute.fetaruteTCAddon.display.pids.render.PidsCanvas;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Names;

/**
 * 一项活动的画面：文案等内容加画法。
 *
 * <p>实现须按值比较（用 record）：屏幕内容不变时不重绘，靠的就是 {@code equals}。
 */
public interface PidsCampaignArt {

  /** 有本地化文案的活动可由样式包重新排版。纯图形活动继续使用原画。 */
  interface Captioned extends PidsCampaignArt {
    String brand();

    Names title();

    Names body();

    String period();
  }

  /** 可嵌入横屏一行的活动图文，返回品牌文字使用的强调色。 */
  interface Branded extends Captioned {
    int paintLogo(PidsCanvas canvas, int x, int y, int size);
  }

  /**
   * 画在色带以上的区域；色带、时钟与底色由渲染器负责。
   *
   * @param canvas 画布
   * @param width 画布宽
   * @param bottom 可用区域的底边（色带顶边）
   */
  void paint(PidsCanvas canvas, int width, int bottom);
}
