package org.fetarute.fetaruteTCAddon.passport;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.entity.Player;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistPlanService;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;

/** 旅行护照聊天页。图鉴按键排序，成就按配置顺序显示，隐藏项在解锁前不展示条件。 */
record PassportView(String section, int page) {
  private static final int SIZE = 7;

  void show(
      Player player,
      LocaleManager locale,
      AchievementBook book,
      Passport p,
      Optional<ConsistPlanService> plans) {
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
                  "" + p.operators().size())));
      if (p.missingDistances() > 0) {
        player.sendMessage(
            locale.component("passport.missing", Map.of("count", "" + p.missingDistances())));
      }
      link(player, locale, "achievements", count + " / " + book.rules().size());
      link(player, locale, "career", p.career().roles() + " / 4");
      link(player, locale, "stations", "" + p.stations().size());
      link(player, locale, "lines", "" + p.lines().size());
      link(player, locale, "models", "" + p.models().size());
      link(player, locale, "variants", "" + p.variants().size());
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
      rules = rules.stream().filter(r -> r.metric().career()).toList();
    }
    boolean achievements = career || section.equals("achievements");
    List<String> entries =
        switch (section) {
          case "stations" -> p.stations().stream().sorted().toList();
          case "lines" -> p.lines().stream().sorted().toList();
          case "models" -> p.models().keySet().stream().sorted().toList();
          case "variants" -> p.variants().keySet().stream().sorted().toList();
          default -> List.of();
        };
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
        if (section.equals("models") || section.equals("variants")) {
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
          player.sendMessage(
              locale.component(
                  cars.isPresent() ? "passport.formation" : "passport.vehicle",
                  Map.of(
                      "model",
                      label,
                      "cars",
                      cars.map(Object::toString).orElse(""),
                      "count",
                      "" + vehicle.rides())));
        } else {
          player.sendMessage(Component.text("  " + key));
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

  private static void link(Player player, LocaleManager locale, String section, String value) {
    player.sendMessage(
        locale
            .component("passport." + section)
            .append(Component.text("  " + value + "  ›"))
            .clickEvent(ClickEvent.runCommand("/fta passport " + section)));
  }
}
