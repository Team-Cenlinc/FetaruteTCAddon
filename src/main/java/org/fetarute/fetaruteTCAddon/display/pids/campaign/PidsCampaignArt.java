package org.fetarute.fetaruteTCAddon.display.pids.campaign;

import org.fetarute.fetaruteTCAddon.display.pids.render.PidsCanvas;

/**
 * 一项活动的画面：文案等内容加画法。
 *
 * <p>实现须按值比较（用 record）：屏幕内容不变时不重绘，靠的就是 {@code equals}。
 */
public interface PidsCampaignArt {

  /**
   * 画在色带以上的区域；色带、时钟与底色由渲染器负责。
   *
   * @param canvas 画布
   * @param width 画布宽
   * @param bottom 可用区域的底边（色带顶边）
   */
  void paint(PidsCanvas canvas, int width, int bottom);
}
