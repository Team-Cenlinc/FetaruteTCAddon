package org.fetarute.fetaruteTCAddon.display.pids.view;

import java.util.List;
import java.util.Objects;
import org.fetarute.fetaruteTCAddon.display.pids.campaign.PidsCampaignArt;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsTheme;

/**
 * 活动页：画面由活动自己画，色带与时钟同其他页面。
 *
 * <p>纯数据，{@code equals} 即是否需要重绘。
 *
 * @param theme 配色
 * @param art 活动的画面（按值比较）
 * @param clock 当前时间；空串表示不画（站台屏的宣传页都不写时间，车站统屏与线路运行状况屏照写）
 * @param bandColors 色带颜色；为空时没有色带组件的布局不画色带
 */
public record PidsCampaignView(
    PidsTheme theme, PidsCampaignArt art, String clock, List<Integer> bandColors) {

  public PidsCampaignView {
    Objects.requireNonNull(theme, "theme");
    Objects.requireNonNull(art, "art");
    Objects.requireNonNull(clock, "clock");
    bandColors = List.copyOf(bandColors);
  }
}
