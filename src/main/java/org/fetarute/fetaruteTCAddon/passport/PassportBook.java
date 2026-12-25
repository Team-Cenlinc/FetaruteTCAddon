package org.fetarute.fetaruteTCAddon.passport;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import net.kyori.adventure.inventory.Book;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.fetarute.fetaruteTCAddon.company.api.StationDirectory;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistPlanService;
import org.fetarute.fetaruteTCAddon.display.hud.HudTextWidth;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;

/**
 * 持有人当次打开的只读书页。目录使用原版书内跳页，翻页不会触发数据库查询。
 *
 * <p>原版书页宽 114 像素、高 14 行。为书边留白，每页至多十行条目，长名称可悬停查看。 成就章最多印八页，其余各章最多印七页，过长的收藏按聊天页大小对齐续读，限制单次打开的物品包大小。
 */
record PassportBook(
    LocaleManager locale,
    AchievementBook rules,
    Passport data,
    Optional<ConsistPlanService> plans,
    StationDirectory.Snapshot directory) {
  private static final int WIDTH = 108;
  private static final int CHAPTER_PAGES = PassportView.SIZE;
  private static final String PREFIX = "passport.book.";

  /** 目录在第一页，先确定每章的实际起始页，再把目录与正文合成一本书。 */
  Book render(String holder) {
    List<Component> contents = new ArrayList<>();
    List<Component> pages = new ArrayList<>();
    contents.add(locale.component("passport.summary"));
    contents.add(line(Component.text(holder, NamedTextColor.BLACK)));
    contents.add(Component.empty());
    contents.add(index("journey", "", 2));
    pages.add(journey());
    contents.add(index("career", data.career().roles() + "/" + CareerProgress.ROLE_COUNT, 3));
    pages.add(career());
    for (String section :
        List.of("achievements", "stations", "lines", "patterns", "models", "variants")) {
      boolean achievements = section.equals("achievements");
      List<String> keys = PassportView.entries(section, data);
      int size = achievements ? rules.rules().size() : keys.size();
      String count =
          switch (section) {
            case "achievements" -> rules.rules().stream()
                    .filter(r -> data.unlocked().contains(r.id()))
                    .count()
                + "/"
                + size;
            case "stations" -> Integer.toString(PassportStamp.count(data.stations()));
            case "lines" -> Integer.toString(PassportStamp.count(data.lines()));
            default -> Integer.toString(size);
          };
      contents.add(index(section, count, pages.size() + 2));
      chapter(pages, section, keys, size);
    }
    contents.add(Component.empty());
    contents.add(text("hint"));
    pages.add(0, page(contents));
    return Book.book(text("title"), text("author"), pages);
  }

  private Component index(String section, String count, int page) {
    return line(text(section).append(Component.text("  " + count, NamedTextColor.DARK_GRAY)))
        .clickEvent(ClickEvent.changePage(page));
  }

  private Component journey() {
    List<Component> rows = heading("journey");
    rows.add(value("rides", data.rides()));
    rows.add(value("stops", data.stops()));
    rows.add(value("longest", data.longest()));
    rows.add(value("operators", PassportStamp.count(data.operators())));
    rows.add(Component.empty());
    rows.add(value("minutes", data.seconds() / 60));
    rows.add(value("distance", String.format(Locale.ROOT, "%.3f", data.meters() / 1000.0)));
    if (data.missingDistances() > 0) {
      rows.add(value("missing", data.missingDistances()));
    }
    return page(rows);
  }

  private Component career() {
    var c = data.career();
    List<Component> rows = heading("career");
    rows.add(value("driver", c.driverTrips()));
    rows.add(value("grade", c.driverS()));
    rows.add(value("guard", c.guardTrips()));
    rows.add(value("grade", c.guardS()));
    rows.add(value("signaller", c.signallerTrains()));
    rows.add(value("pre", c.preRouted()));
    rows.add(value("master", c.stationSignals()));
    rows.add(value("watch", c.departureWatches()));
    rows.add(value("inspector", c.inspectedTrains()));
    rows.add(value("quiz", c.inspectorQuizRight()));
    rows.add(Component.empty());
    rows.add(text("awards").clickEvent(ClickEvent.runCommand("/fta passport career")));
    return page(rows);
  }

  /** 每页七个车站或线路印章，或五个两行的成就、车辆条目。 */
  private void chapter(List<Component> pages, String section, List<String> keys, int size) {
    boolean stamps = section.equals("stations") || section.equals("lines");
    int perPage = stamps ? 7 : 5;
    int end = Math.min(size, perPage * (section.equals("achievements") ? 8 : CHAPTER_PAGES));
    for (int start = 0; start < Math.max(1, end); start += perPage) {
      List<Component> rows = heading(section);
      if (size == 0) {
        rows.add(text("empty"));
      }
      for (int i = start; i < Math.min(end, start + perPage); i++) {
        if (stamps) {
          rows.add(
              line(
                  Component.text("◆ ", NamedTextColor.DARK_RED)
                      .append(
                          Component.text(
                              PassportView.stamp(section, keys.get(i), directory, locale),
                              NamedTextColor.BLACK))));
        } else if (section.equals("achievements")) {
          achievement(rows, rules.rules().get(i));
        } else {
          var vehicle = PassportView.rideEntry(section, data, keys.get(i), plans, locale);
          rows.add(line(Component.text(vehicle.get("model"), NamedTextColor.DARK_AQUA)));
          rows.add(
              line(
                  locale.component(
                      PREFIX + (vehicle.get("cars").isEmpty() ? "vehicle" : "formation"),
                      vehicle)));
        }
      }
      if (end < size && start + perPage == end) {
        rows.add(
            text("more")
                .clickEvent(
                    ClickEvent.runCommand(
                        "/fta passport " + section + " " + (end / PassportView.SIZE + 1))));
      }
      pages.add(page(rows));
    }
  }

  /** 未解锁的隐藏项不构造名称、进度或说明，避免悬停文本泄露目标。 */
  private void achievement(List<Component> rows, AchievementBook.Rule rule) {
    boolean done = data.unlocked().contains(rule.id());
    if (!done && rule.hidden()) {
      rows.add(text("hidden"));
      rows.add(Component.empty());
      return;
    }
    Component name =
        Component.text(
            (done ? "◆ " : "◇ ") + rule.name(),
            done ? NamedTextColor.DARK_GREEN : NamedTextColor.BLACK);
    Component info = plain(rule.description());
    rows.add(line(name).hoverEvent(plain(rule.name()).appendNewline().append(info)));
    rows.add(
        done
            ? line(info.color(NamedTextColor.DARK_GRAY))
            : line(Component.text(
                    "  " + rule.progress(data) + " / " + rule.target(), NamedTextColor.DARK_GRAY))
                .hoverEvent(info));
  }

  private List<Component> heading(String section) {
    List<Component> rows = new ArrayList<>();
    rows.add(
        text(section)
            .append(Component.text("  «", NamedTextColor.DARK_RED))
            .clickEvent(ClickEvent.changePage(1)));
    rows.add(Component.empty());
    return rows;
  }

  private Component value(String key, Object value) {
    return line(locale.component(PREFIX + key, Map.of("value", value.toString())));
  }

  private Component text(String key) {
    return locale.component(PREFIX + key);
  }

  private static Component page(List<Component> rows) {
    return Component.join(JoinConfiguration.newlines(), rows);
  }

  private static Component plain(String value) {
    return Component.text(value.replace('\n', ' ').replace('\r', ' '));
  }

  private static Component line(Component content) {
    if (HudTextWidth.width(content) <= WIDTH) {
      return content;
    }
    return HudTextWidth.truncate(content, WIDTH).hoverEvent(content);
  }
}
