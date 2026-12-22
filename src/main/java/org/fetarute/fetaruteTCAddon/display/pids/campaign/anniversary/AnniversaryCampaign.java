package org.fetarute.fetaruteTCAddon.display.pids.campaign.anniversary;

import org.fetarute.fetaruteTCAddon.display.pids.PidsSettings;
import org.fetarute.fetaruteTCAddon.display.pids.campaign.PidsCampaign;
import org.fetarute.fetaruteTCAddon.display.pids.campaign.PidsCampaignArt;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsVocabulary;

/**
 * Fetarute 十周年宣传页：标志、标题、致谢与活动月份。
 *
 * <p>文案在语言文件 {@code pids.board.campaign.anniversary.*}；月份取活动第一天，写进 {@code period} 的 {@code <year>}、
 * {@code <month>}。
 */
public final class AnniversaryCampaign implements PidsCampaign {

  /** 配置与语言文件里的键。 */
  public static final String ID = "anniversary";

  private static final String YEAR = "<year>";
  private static final String MONTH = "<month>";

  @Override
  public String id() {
    return ID;
  }

  @Override
  public PidsCampaignArt art(
      PidsVocabulary vocabulary, PidsSettings.CampaignSettings.Period period) {
    return new AnniversaryArt(
        vocabulary.campaignText(ID, "brand"),
        vocabulary.campaignNames(ID, "title"),
        vocabulary.campaignNames(ID, "body"),
        vocabulary
            .campaignText(ID, "period")
            .replace(YEAR, Integer.toString(period.start().getYear()))
            .replace(MONTH, Integer.toString(period.start().getMonthValue())));
  }
}
