package org.fetarute.fetaruteTCAddon.display.pids.campaign;

import org.fetarute.fetaruteTCAddon.display.pids.PidsSettings;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsVocabulary;

/**
 * 站台屏的限时活动页（如周年宣传页）。
 *
 * <p>活动期间各种屏都放：站台屏、多站台屏与停站屏排在宣传页清单之后，每轮一次；车站统屏与线路运行状况屏每轮插播一次。 何时放由 {@code pids.yml} 的 {@code
 * campaigns.periods.<id>} 定，文案在语言文件 {@code pids.board.campaign.<id>.*}。
 *
 * <p>一项活动集中在自己的子包里，在 {@link PidsCampaigns} 登记一行；活动结束后删掉子包、登记行、配置块与文案块即可，通用部分不动。
 */
public interface PidsCampaign {

  /** 活动标识：配置与语言文件里的键，小写。 */
  String id();

  /**
   * 这项活动此刻的画面。
   *
   * @param vocabulary 读文案（{@link PidsVocabulary#campaignText}、{@link PidsVocabulary#campaignNames}）
   * @param period 配置的活动时段
   */
  PidsCampaignArt art(PidsVocabulary vocabulary, PidsSettings.CampaignSettings.Period period);
}
