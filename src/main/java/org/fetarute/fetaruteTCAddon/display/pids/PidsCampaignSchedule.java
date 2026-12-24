package org.fetarute.fetaruteTCAddon.display.pids;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.display.pids.campaign.PidsCampaign;

/**
 * 某一时刻的活动页安排：哪些活动正在进行，以及已开始的活动时段（组合翻页停住的时间从中数）。
 *
 * <p>关了宣传页（{@code render.notices} 留空或副页停留为 0）时活动页一律不放；登记了但没配时段的活动、配了但没登记的活动都不算。
 *
 * @param active 正在进行的活动，按登记顺序
 * @param windows 已开始的活动时段，按先后合并成互不重叠的几段（含已结束的）
 */
record PidsCampaignSchedule(List<Running> active, List<PidsCarousel.Window> windows) {

  static final PidsCampaignSchedule NONE = new PidsCampaignSchedule(List.of(), List.of());

  PidsCampaignSchedule {
    active = List.copyOf(active);
    windows = List.copyOf(windows);
  }

  /**
   * 一项进行中的活动。
   *
   * @param campaign 活动
   * @param period 配置的时段
   */
  record Running(PidsCampaign campaign, PidsSettings.CampaignSettings.Period period) {}

  /**
   * @param settings 当前配置
   * @param registered 已登记的活动
   * @param zone 服务器时区（活动按日历日起止）
   * @param now 当前时刻
   */
  static PidsCampaignSchedule of(
      PidsSettings settings, List<PidsCampaign> registered, ZoneId zone, Instant now) {
    PidsSettings.RenderSettings render = settings.render();
    if (render.slideNoticeSeconds() <= 0 || render.notices().isEmpty()) {
      return NONE;
    }
    LocalDate today = LocalDate.ofInstant(now, zone);
    List<Running> active = new ArrayList<>();
    List<PidsCarousel.Window> started = new ArrayList<>();
    for (PidsCampaign campaign : registered) {
      PidsSettings.CampaignSettings.Period period =
          settings.campaigns().periods().get(campaign.id());
      if (period == null || today.isBefore(period.start())) {
        continue;
      }
      if (period.contains(today)) {
        active.add(new Running(campaign, period));
      }
      started.add(
          new PidsCarousel.Window(
              period.start().atStartOfDay(zone).toInstant(),
              period.end().plusDays(1).atStartOfDay(zone).toInstant()));
    }
    return new PidsCampaignSchedule(active, merged(started));
  }

  /** 正在进行的活动的标识，按登记顺序。 */
  List<String> activeIds() {
    return active.stream().map(running -> running.campaign().id()).toList();
  }

  /** 按标识找正在进行的活动。 */
  Optional<Running> find(String id) {
    return active.stream().filter(running -> running.campaign().id().equals(id)).findFirst();
  }

  /** 按开始时刻排好，重叠或首尾相接的并成一段。 */
  private static List<PidsCarousel.Window> merged(List<PidsCarousel.Window> windows) {
    List<PidsCarousel.Window> sorted =
        windows.stream().sorted(Comparator.comparing(PidsCarousel.Window::start)).toList();
    List<PidsCarousel.Window> out = new ArrayList<>();
    for (PidsCarousel.Window window : sorted) {
      int last = out.size() - 1;
      if (last >= 0 && !window.start().isAfter(out.get(last).end())) {
        PidsCarousel.Window previous = out.get(last);
        out.set(
            last,
            new PidsCarousel.Window(
                previous.start(),
                window.end().isAfter(previous.end()) ? window.end() : previous.end()));
      } else {
        out.add(window);
      }
    }
    return out;
  }
}
