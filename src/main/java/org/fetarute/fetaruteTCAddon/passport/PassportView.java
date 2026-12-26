package org.fetarute.fetaruteTCAddon.passport;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.entity.Player;
import org.fetarute.fetaruteTCAddon.company.api.StationDirectory;
import org.fetarute.fetaruteTCAddon.company.model.RoutePatternType;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistPlanService;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;

/** 旅行护照查询结果。图鉴按键排序，成就按配置顺序显示，隐藏项在解锁前不展示条件。 */
record PassportView(String section, int page) {
  static final int SIZE = 7;

  /** 主线程每人只保留一个请求。重载或退出后，即使再次查询同一页，旧回调也不能消费新请求。 */
  static final class Queries {
    private final Map<UUID, PassportView> pending = new HashMap<>();

    Optional<PassportView> begin(UUID player, String section, int page) {
      var view = new PassportView(section, page);
      return pending.putIfAbsent(player, view) == null ? Optional.of(view) : Optional.empty();
    }

    boolean complete(UUID player, PassportView request) {
      // 两次查询的页码和章节可能完全相同，必须按请求实例匹配。
      if (pending.get(player) != request) {
        return false;
      }
      pending.remove(player);
      return true;
    }

    void cancel(UUID player) {
      pending.remove(player);
    }

    void clear() {
      pending.clear();
    }
  }

  void show(
      Player player,
      LocaleManager locale,
      AchievementBook book,
      Passport p,
      Optional<ConsistPlanService> plans,
      StationDirectory.Snapshot directory) {
    if (section.equals("book")) {
      player.openBook(new PassportBook(locale, book, p, plans, directory).render(player.getName()));
      return;
    }
    player.sendMessage(locale.component("passport." + section));
    if (section.equals("summary")) {
      long count = book.rules().stream().filter(r -> p.unlocked().contains(r.id())).count();
      player.sendMessage(
          locale.component(
              "passport.stats",
              Map.of(
                  "rides",
                  "" + p.rides(),
                  "stops",
                  "" + p.stops(),
                  "km",
                  String.format(Locale.ROOT, "%.3f", p.meters() / 1000.0),
                  "minutes",
                  "" + p.seconds() / 60,
                  "longest",
                  "" + p.longest(),
                  "operators",
                  "" + PassportStamp.count(p.operators()))));
      if (p.missingDistances() > 0) {
        player.sendMessage(
            locale.component("passport.missing", Map.of("count", "" + p.missingDistances())));
      }
      link(player, locale, "achievements", count + " / " + book.rules().size());
      link(player, locale, "career", p.career().roles() + " / " + CareerProgress.ROLE_COUNT);
      link(player, locale, "stations", "" + PassportStamp.count(p.stations()));
      link(player, locale, "lines", "" + PassportStamp.count(p.lines()));
      link(player, locale, "patterns", "" + p.patterns().size());
      link(player, locale, "models", "" + p.models().size());
      link(player, locale, "variants", "" + p.variants().size());
      player.sendMessage(
          locale
              .component("passport.book.claim")
              .clickEvent(ClickEvent.runCommand("/fta passport book")));
      return;
    }
    boolean career = section.equals("career");
    var rules = book.rules();
    if (career) {
      var c = p.career();
      player.sendMessage(
          locale.component(
              "passport.career-stats",
              Map.of(
                  "driver",
                  "" + c.driverTrips(),
                  "driver_s",
                  "" + c.driverS(),
                  "guard",
                  "" + c.guardTrips(),
                  "guard_s",
                  "" + c.guardS(),
                  "trains",
                  "" + c.signallerTrains(),
                  "pre",
                  "" + c.preRouted(),
                  "signals",
                  "" + c.stationSignals(),
                  "watch",
                  "" + c.departureWatches())));
      player.sendMessage(
          locale.component(
              "passport.career-inspector",
              Map.of("trains", "" + c.inspectedTrains(), "quiz", "" + c.inspectorQuizRight())));
      rules = rules.stream().filter(r -> r.metric().career()).toList();
    }
    boolean achievements = career || section.equals("achievements");
    List<String> entries = entries(section, p);
    int size = achievements ? rules.size() : entries.size();
    int pages = Math.max(1, (size + SIZE - 1) / SIZE);
    int current = Math.min(page, pages);
    if (size == 0) {
      player.sendMessage(locale.component("passport.empty"));
    }
    for (int i = (current - 1) * SIZE; i < Math.min(size, current * SIZE); i++) {
      if (achievements) {
        var rule = rules.get(i);
        boolean done = p.unlocked().contains(rule.id());
        if (!done && rule.hidden()) {
          player.sendMessage(locale.component("passport.hidden"));
        } else {
          player.sendMessage(
              locale.component(
                  done ? "passport.done" : "passport.progress",
                  Map.of(
                      "name",
                      rule.name(),
                      "description",
                      rule.description(),
                      "value",
                      "" + rule.progress(p),
                      "target",
                      "" + rule.target())));
        }
      } else {
        String key = entries.get(i);
        if (section.equals("models") || section.equals("variants") || section.equals("patterns")) {
          var values = rideEntry(section, p, key, plans, locale);
          player.sendMessage(
              locale.component(
                  values.get("cars").isEmpty() ? "passport.vehicle" : "passport.formation",
                  values));
        } else {
          player.sendMessage(Component.text("  " + stamp(section, key, directory, locale)));
        }
      }
    }
    String command = "/fta passport " + section + " ";
    Component nav =
        locale.component("passport.summary").clickEvent(ClickEvent.runCommand("/fta passport"));
    if (current > 1) {
      nav =
          nav.append(
              Component.text("   ◀").clickEvent(ClickEvent.runCommand(command + (current - 1))));
    }
    nav = nav.append(Component.text("  " + current + " / " + pages));
    if (current < pages) {
      nav =
          nav.append(
              Component.text("  ▶").clickEvent(ClickEvent.runCommand(command + (current + 1))));
    }
    player.sendMessage(nav);
  }

  /** 书册与聊天页共用同一顺序，超出册页容量时可从聊天页继续。 */
  static List<String> entries(String section, Passport p) {
    return switch (section) {
      case "stations" -> p.stations().stream().sorted(PassportStamp.ORDER).toList();
      case "lines" -> p.lines().stream().sorted(PassportStamp.ORDER).toList();
      case "patterns" -> p.patterns().keySet().stream().sorted().map(Enum::name).toList();
      case "models" -> p.models().keySet().stream().sorted().toList();
      case "variants" -> p.variants().keySet().stream().sorted().toList();
      default -> List.of();
    };
  }

  /** 印章按主数据的现名显示。英文界面优先使用副名，歧义或撤销的记录只显示原代码。 */
  static String stamp(
      String section, String key, StationDirectory.Snapshot directory, LocaleManager locale) {
    String raw = PassportStamp.code(key);
    String[] codes = raw.split(":", 2);
    if (codes.length != 2) {
      return raw;
    }
    boolean english = "en_US".equalsIgnoreCase(locale.getCurrentLocale());
    if (section.equals("stations")) {
      return directory
          .uniqueStation(PassportStamp.company(key), codes[0], codes[1])
          .map(StationDirectory.StationEntry::station)
          .map(station -> displayName(station.name(), station.secondaryName(), english))
          .filter(name -> !name.isBlank())
          .orElse(raw);
    }
    return directory
        .uniqueLine(PassportStamp.company(key), codes[0], codes[1])
        .map(StationDirectory.LineAtStation::line)
        .map(line -> displayName(line.name(), line.secondaryName(), english))
        .filter(name -> !name.isBlank())
        .orElse(raw);
  }

  private static String displayName(String primary, Optional<String> secondary, boolean english) {
    return english || primary.isBlank()
        ? secondary.filter(name -> !name.isBlank()).orElse(primary)
        : primary;
  }

  /** 车种沿用交路枚举译名，车型只返回公开资料，内部编组键不能作为缺省车名。 */
  static Map<String, String> rideEntry(
      String section,
      Passport p,
      String key,
      Optional<ConsistPlanService> plans,
      LocaleManager locale) {
    if (section.equals("patterns")) {
      var pattern = RoutePatternType.valueOf(key);
      return Map.of(
          "model",
          locale.enumText("enum.route-pattern-type", pattern),
          "cars",
          "",
          "count",
          p.patterns().get(pattern).toString());
    }
    var collection = section.equals("models") ? p.models() : p.variants();
    var vehicle = collection.get(key);
    String label =
        plans
            .flatMap(plan -> plan.passengerName(vehicle.companyId(), vehicle.pattern()))
            .orElseGet(() -> locale.text("passport.unnamed"));
    var cars =
        plans
            .filter(ignored -> section.equals("variants"))
            .flatMap(plan -> plan.passengerCars(vehicle.companyId(), vehicle.pattern()));
    return Map.of(
        "model",
        label,
        "cars",
        cars.map(Object::toString).orElse(""),
        "count",
        "" + vehicle.rides());
  }

  private static void link(Player player, LocaleManager locale, String section, String value) {
    player.sendMessage(
        locale
            .component("passport." + section)
            .append(Component.text("  " + value + "  ›"))
            .clickEvent(ClickEvent.runCommand("/fta passport " + section)));
  }
}
