package org.fetarute.fetaruteTCAddon.display.pids.campaign.anniversary;

import java.util.Objects;
import org.fetarute.fetaruteTCAddon.display.pids.campaign.PidsCampaignArt;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsCanvas;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Names;

/**
 * 十周年宣传页的文案，画法见 {@link AnniversaryPainter}。
 *
 * @param brand 标题上方的名称
 * @param title 标题（中英）
 * @param body 致谢（中英）
 * @param period 活动月份
 */
record AnniversaryArt(String brand, Names title, Names body, String period)
    implements PidsCampaignArt.Branded {

  AnniversaryArt {
    Objects.requireNonNull(brand, "brand");
    Objects.requireNonNull(title, "title");
    Objects.requireNonNull(body, "body");
    Objects.requireNonNull(period, "period");
  }

  @Override
  public int paintLogo(PidsCanvas canvas, int x, int y, int size) {
    return new AnniversaryPainter(canvas).drawLogo(x, y, size);
  }

  @Override
  public void paint(PidsCanvas canvas, int width, int bottom) {
    new AnniversaryPainter(canvas).draw(this, width, bottom);
  }
}
