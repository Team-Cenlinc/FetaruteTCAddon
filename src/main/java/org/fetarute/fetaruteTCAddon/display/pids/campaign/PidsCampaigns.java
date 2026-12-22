package org.fetarute.fetaruteTCAddon.display.pids.campaign;

import java.util.List;
import org.fetarute.fetaruteTCAddon.display.pids.campaign.anniversary.AnniversaryCampaign;

/** 已登记的活动页，按登记顺序轮流。新增或撤下一项活动只改这里的一行。 */
public final class PidsCampaigns {

  private static final List<PidsCampaign> REGISTERED = List.of(new AnniversaryCampaign());

  private PidsCampaigns() {}

  /** 全部已登记的活动。 */
  public static List<PidsCampaign> registered() {
    return REGISTERED;
  }
}
