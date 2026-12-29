package org.fetarute.fetaruteTCAddon.display.pids;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.fetarute.fetaruteTCAddon.command.CommandUx;
import org.fetarute.fetaruteTCAddon.company.api.ControlZoneDirectory;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayout;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayoutRegistry;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayoutRegistry.Style;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsScreen;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;

/**
 * 配置棍的聊天菜单、屏幕信息与拆除确认。
 *
 * <p>样式和页码按钮只浏览布局，具体配置走 {@code /fta pids set <屏幕> ...}，写入后重新发送菜单。选中项为青色加粗，线路按线路色显示。
 */
public final class PidsStickMenu {

  /** 菜单里列出的附近车站个数（不含已绑定的）。 */
  private static final int NEARBY_STATIONS = 5;

  /** 线路运行状况屏菜单里列出的运营商个数。 */
  private static final int OPERATOR_CHOICES = 8;

  /** 样式和布局分别分页，避免安装更多样式包后聊天按钮挤占整屏。 */
  private static final int CHOICES = 4;

  private final LocaleManager locale;

  public PidsStickMenu(LocaleManager locale) {
    this.locale = Objects.requireNonNull(locale, "locale");
  }

  /** 管这块屏幕的命令：信号员控制台归 {@code /fta signal console}，其余站台屏归 {@code /fta pids}。 */
  public static String command(PidsService service, PidsScreen screen) {
    return service.isSignalbox(screen) ? "/fta signal console" : "/fta pids";
  }

  /**
   * 发送配置菜单。信号员控制台只列它用得上的几行（运营商、控制区、布局、外观、中心工位、模式与拆除），点了执行 {@code /fta signal console}
   * 的命令；布局一行只列同一种屏幕（站台屏或控制台）的布局。
   */
  public void open(CommandSender sender, PidsService service, PidsScreen screen) {
    open(sender, service, screen, Optional.empty(), 1);
  }

  /** 点击样式或翻页只重发选择区。浏览不写屏幕配置，只有点击具体布局才走原有的 set 命令。 */
  public void open(
      CommandSender sender,
      PidsService service,
      PidsScreen screen,
      Optional<String> style,
      int page) {
    boolean console = service.isSignalbox(screen);
    String root = command(service, screen);
    String set = root + " set " + screen.id() + " ";
    sender.sendMessage(locale.component("pids.menu.header", headerValues(service, screen)));
    if (style.isPresent()) {
      layoutRows(service.layouts(), screen, console, root, style, page)
          .forEach(sender::sendMessage);
      return;
    }
    if (!console) {
      stationRow(sender, service, screen, set);
    }
    rows(sender, service, screen, set, console);
  }

  private void stationRow(
      CommandSender sender, PidsService service, PidsScreen screen, String set) {
    Component stations = label("pids.menu.station");
    List<PidsStationKey> candidates = new ArrayList<>();
    screen.station().ifPresent(candidates::add);
    service.nearby(screen.worldId(), screen.center()).stations().stream()
        .filter(station -> !candidates.contains(station))
        .limit(NEARBY_STATIONS)
        .forEach(candidates::add);
    for (PidsStationKey station : candidates) {
      stations =
          stations.append(
              button(
                  stationName(service, station),
                  screen.station().equals(Optional.of(station)),
                  null,
                  set
                      + "station "
                      + CommandUx.suggestion(station.operatorCode(), false)
                      + " "
                      + CommandUx.suggestion(station.stationCode(), false)));
    }
    stations = stations.append(suggest(locale.text("pids.menu.station-manual"), set + "station "));
    sender.sendMessage(stations);
  }

  private void rows(
      CommandSender sender, PidsService service, PidsScreen screen, String set, boolean console) {
    boolean lineStatus = service.isLineStatus(screen);
    boolean yard = service.isYard(screen);
    if (lineStatus || yard) {
      // 线路运行状况屏可以不绑车站、只绑运营商（例如挂在大厅里）；站场图屏只绑运营商时再选控制区。
      Component operators = label("pids.menu.operator");
      for (String operator : service.operatorChoices(sender, screen, OPERATOR_CHOICES)) {
        operators =
            operators.append(
                button(
                    service
                        .directory()
                        .operatorName(operator)
                        .map(PidsView.Names::primary)
                        .orElse(operator),
                    screen.station().isEmpty()
                        && screen.operatorCode().equals(Optional.of(operator)),
                    null,
                    set + "operator " + CommandUx.suggestion(operator, false)));
      }
      operators =
          operators.append(suggest(locale.text("pids.menu.station-manual"), set + "operator "));
      sender.sendMessage(operators);
    }
    if (!console) {
      rotationRow(service, screen, set).ifPresent(sender::sendMessage);
    }
    if (yard) {
      sender.sendMessage(zoneRow(service, screen, set));
    } else if (screen.station().isPresent() && !lineStatus) {
      sender.sendMessage(platformRow(service, screen, screen.station().get(), set));
      sender.sendMessage(lineRow(service, screen, set));
    } else if (lineStatus && screen.operatorCode().isPresent()) {
      sender.sendMessage(lineRow(service, screen, set));
    } else {
      sender.sendMessage(
          label(lineStatus ? "pids.menu.line" : "pids.menu.platform")
              .append(
                  locale.component(
                      lineStatus ? "pids.menu.need-binding" : "pids.menu.need-station")));
    }

    layoutRows(service.layouts(), screen, console, command(service, screen), Optional.empty(), 1)
        .forEach(sender::sendMessage);

    Component appearance = label("pids.menu.appearance");
    for (PidsScreen.Appearance value : PidsScreen.Appearance.values()) {
      String name = value.name().toLowerCase(Locale.ROOT);
      appearance =
          appearance.append(
              button(
                  locale.text("pids.menu.appearance-" + name),
                  screen.appearance() == value,
                  null,
                  set + "appearance " + name));
    }
    sender.sendMessage(appearance);

    if (console) {
      sender.sendMessage(
          label("pids.menu.workstation")
              .append(
                  button(
                      locale.text("pids.menu.workstation-on"),
                      screen.workstation(),
                      null,
                      set + "workstation on"))
              .append(
                  button(
                      locale.text("pids.menu.workstation-off"),
                      !screen.workstation(),
                      null,
                      set + "workstation off"))
              .append(Component.space())
              .append(locale.component("pids.menu.workstation-hint")));
    }

    boolean live = screen.mode() == PidsScreen.Mode.LIVE;
    sender.sendMessage(
        label("pids.menu.actions")
            .append(
                button(
                    locale.text(live ? "pids.menu.back-to-test-card" : "pids.menu.go-live"),
                    false,
                    null,
                    set + "mode " + (live ? "test" : "live")))
            .append(
                button(
                        locale.text("pids.menu.remove"),
                        false,
                        null,
                        command(service, screen) + " remove " + screen.id())
                    .color(NamedTextColor.RED)));
  }

  /** 发送屏幕信息（配置棍左键、{@code /fta pids info}、{@code /fta signal console info}）。 */
  public void info(CommandSender sender, PidsService service, PidsScreen screen) {
    sender.sendMessage(locale.component("pids.info.header", headerValues(service, screen)));
    sender.sendMessage(
        locale.component(
            "pids.info.binding",
            Map.of(
                "station",
                bindingText(locale, service, screen),
                "platforms",
                platforms(screen),
                "lines",
                screen.lines().isEmpty()
                    ? locale.text("pids.menu.all")
                    : String.join("、", screen.lines()),
                "appearance",
                locale.text(
                    "pids.menu.appearance-"
                        + screen.appearance().name().toLowerCase(Locale.ROOT)))));
    if (!screen.rotation().isEmpty()) {
      sender.sendMessage(
          locale.component(
              "pids.info.rotation", Map.of("operators", String.join(" → ", screen.rotation()))));
    }
    screen
        .zone()
        .ifPresent(
            code ->
                sender.sendMessage(
                    locale.component(
                        "pids.info.zone",
                        Map.of(
                            "zone",
                            screen
                                .operatorCode()
                                .flatMap(operator -> service.findZone(operator, code))
                                .map(zone -> zone.zone().name() + "（" + code + "）")
                                .orElse(code)))));
    if (service.isSignalbox(screen) && screen.workstation()) {
      sender.sendMessage(locale.component("pids.info.workstation"));
    }
    sender.sendMessage(
        locale.component(
            "pids.info.location",
            Map.of(
                "world",
                Optional.ofNullable(Bukkit.getWorld(screen.worldId()))
                    .map(World::getName)
                    .orElse(screen.worldId().toString()),
                "x",
                Integer.toString(screen.anchor().x()),
                "y",
                Integer.toString(screen.anchor().y()),
                "z",
                Integer.toString(screen.anchor().z()),
                "facing",
                locale.text("pids.facing." + screen.facing().name().toLowerCase(Locale.ROOT)))));
  }

  /** 拆除前确认。 */
  public void promptRemove(CommandSender sender, PidsService service, PidsScreen screen) {
    String command = command(service, screen) + " remove " + screen.id() + " confirm";
    sender.sendMessage(
        locale
            .component("pids.remove.confirm", Map.of("id", PidsComposer.shortId(screen.id())))
            .append(
                locale
                    .component("pids.remove.confirm-button")
                    .clickEvent(ClickEvent.runCommand(command))
                    .hoverEvent(
                        HoverEvent.showText(Component.text(command, NamedTextColor.GRAY)))));
  }

  private Component platformRow(
      PidsService service, PidsScreen screen, PidsStationKey station, String set) {
    Component row = label("pids.menu.platform");
    List<String> platforms = service.platformsOf(screen.worldId(), station);
    if (platforms.isEmpty()) {
      return row.append(locale.component("pids.menu.no-platforms"));
    }
    // 站台屏与多站台屏左上角写站台号，不能选“全部”；“全部”只给车站统屏
    if (service.platformLimit(screen).isEmpty()) {
      row =
          row.append(
              button(
                  locale.text("pids.menu.all"),
                  screen.platforms().isEmpty(),
                  null,
                  set + "platform all"));
    }
    for (String platform : platforms) {
      row =
          row.append(
              button(
                  platform,
                  screen.platforms().contains(platform),
                  null,
                  set + "platform " + CommandUx.suggestion(platform, false)));
    }
    return row;
  }

  /** 屏幕绑定的说明：“车站名（OP:CODE）”、“运营商名（OP，不绑车站）”或“未绑定”。 */
  static String bindingText(LocaleManager locale, PidsService service, PidsScreen screen) {
    if (screen.station().isPresent()) {
      PidsStationKey station = screen.station().get();
      return stationName(service, station) + "（" + station + "）";
    }
    return screen
        .operatorCode()
        .map(
            operator ->
                locale
                    .text("command.pids.list.operator-only")
                    .replace(
                        "<operator>",
                        service
                            .directory()
                            .operatorName(operator)
                            .map(PidsView.Names::primary)
                            .orElse(operator))
                    .replace("<code>", operator))
        .orElseGet(() -> locale.text("command.pids.list.unbound"));
  }

  /** 站场图屏的控制区：不绑定，或屏幕所属运营商名下的控制区之一。 */
  private Component zoneRow(PidsService service, PidsScreen screen, String set) {
    Component row = label("pids.menu.zone");
    if (screen.operatorCode().isEmpty()) {
      return row.append(locale.component("pids.menu.need-binding"));
    }
    row =
        row.append(
            button(
                locale.text("pids.menu.zone-none"),
                screen.zone().isEmpty(),
                null,
                set + "zone " + PidsScreen.NONE));
    for (ControlZoneDirectory.Zone zone : service.zoneChoices(screen)) {
      row =
          row.append(
              button(
                  zone.zone().name(),
                  screen.zone().equals(Optional.of(zone.code())),
                  null,
                  set + "zone " + CommandUx.suggestion(zone.code(), false)));
    }
    return row.append(suggest(locale.text("pids.menu.station-manual"), set + "zone "));
  }

  /** 先按屏幕尺寸和类型过滤，再用样式包分组。首次打开定位实际主布局所在页；旧聊天按钮指向已卸载的包时回到当前组。 组合翻页始终在同一组同一页中选择，已选序号仍按全屏的播放顺序标示。 */
  List<Component> layoutRows(
      PidsLayoutRegistry registry,
      PidsScreen screen,
      boolean console,
      String root,
      Optional<String> style,
      int page) {
    String browse = root + " menu " + screen.id() + " ";
    String set = root + " set " + screen.id() + " ";
    Map<Style, List<PidsLayout>> groups = new LinkedHashMap<>();
    for (var layout : registry.all()) {
      if (layout.signalbox() == console && PidsScreenPages.fits(screen, layout)) {
        groups.computeIfAbsent(registry.style(layout), ignored -> new ArrayList<>()).add(layout);
      }
    }
    if (groups.isEmpty()) {
      return List.of();
    }
    List<Component> rows = new ArrayList<>();
    var styles = List.copyOf(groups.keySet());
    var active = registry.resolve(screen.layoutId(), screen.tileRows(), screen.tileCols());
    var requested = style.flatMap(id -> styles.stream().filter(s -> s.id().equals(id)).findFirst());
    var current =
        requested
            .or(() -> active.map(registry::style).filter(groups::containsKey))
            .orElse(styles.getFirst());
    if (styles.size() > 1) {
      rows.add(styleTabs(styles, current, browse));
    }
    var choices = groups.get(current);
    int last = (choices.size() - 1) / CHOICES + 1;
    int number =
        requested.isPresent()
            ? Math.clamp(page, 1, last)
            : active.map(choices::indexOf).orElse(0) / CHOICES + 1;
    String jump = browse + CommandUx.suggestion(current.id(), false) + " ";
    Component layouts = label("pids.menu.layout");
    if (number > 1) {
      layouts = layouts.append(button("‹", false, null, jump + (number - 1)));
    }
    var candidates = console ? List.<PidsLayout>of() : PidsScreenPages.candidates(screen, registry);
    Component pages = label("pids.menu.pages");
    boolean hasPages = false;
    for (var layout :
        choices.subList((number - 1) * CHOICES, Math.min(choices.size(), number * CHOICES))) {
      String name = layoutLabel(current, layout);
      layouts =
          layouts.append(
              choice(
                  name,
                  layout.name(),
                  active.filter(layout::equals).isPresent(),
                  set + "layout " + CommandUx.suggestion(layout.id(), false)));
      if (candidates.contains(layout)) {
        int index = screen.pageLayoutIds().indexOf(layout.id());
        pages =
            pages.append(
                choice(
                    index < 0 ? name : (index + 1) + "·" + name,
                    layout.name(),
                    index >= 0,
                    set + "page " + CommandUx.suggestion(layout.id(), false)));
        hasPages = true;
      }
    }
    if (number < last) {
      layouts = layouts.append(button("›", false, null, jump + (number + 1)));
    }
    rows.add(layouts);
    if (hasPages) {
      rows.add(pages.hoverEvent(HoverEvent.showText(locale.component("pids.menu.pages-hint"))));
    }
    return List.copyOf(rows);
  }

  /** 标签按样式分段，翻到相邻段时定位该段的首个样式，浏览期间不切换实际屏幕。 */
  private Component styleTabs(List<Style> styles, Style current, String browse) {
    int start = styles.indexOf(current) / CHOICES * CHOICES;
    int end = Math.min(start + CHOICES, styles.size());
    Component tabs = label("pids.menu.style");
    if (start > 0) {
      tabs =
          tabs.append(
              button(
                  "‹",
                  false,
                  null,
                  browse + CommandUx.suggestion(styles.get(start - CHOICES).id(), false)));
    }
    for (var tab : styles.subList(start, end)) {
      tabs =
          tabs.append(
              choice(
                  tab.name(),
                  tab.name(),
                  tab.equals(current),
                  browse + CommandUx.suggestion(tab.id(), false)));
    }
    if (end < styles.size()) {
      tabs =
          tabs.append(
              button("›", false, null, browse + CommandUx.suggestion(styles.get(end).id(), false)));
    }
    return tabs;
  }

  /** 同尺寸同样式下只写变体。第三方包保留作者给页面取的名字。 */
  private String layoutLabel(Style style, PidsLayout layout) {
    String name = layout.name();
    String prefix = style.name() + " · ";
    String local = name.startsWith(prefix) ? name.substring(prefix.length()) : name;
    if (style.id().equals("_yaml")) {
      return local;
    }
    String key =
        switch (layout.id()) {
          case "platform-1x3", "platform-1x4", "commuter--platform-1x3-a" -> "left";
          case "platform-1x3-right",
              "platform-1x4-right",
              "commuter--platform-1x3-a-right" -> "right";
          case "platform-group-1x3", "platform-group-1x4" -> "multi";
          case "commuter--platform-1x3",
              "commuter--platform-1x4",
              "metro--platform-1x3",
              "metro--platform-1x4" -> "plain";
          case "commuter--island-1x3",
              "commuter--island-1x4",
              "metro--island-1x3",
              "metro--island-1x4" -> "island";
          case "station-3x5", "commuter--station-3x5", "metro--station-3x5" -> "station";
          case "status-3x5", "commuter--status-3x5", "metro--status-3x5" -> "status";
          case "yard-3x5", "yard-4x8" -> "yard";
          case "platform-2x1", "commuter--platform-2x1", "metro--platform-2x1" -> "stops";
          default -> "";
        };
    return key.isEmpty() ? local : locale.text("pids.menu.variant-" + key);
  }

  /** 限制窄聊天框内的按钮长度，悬停仍可查看全名和稳定 ID。 */
  private static Component choice(String name, String fullName, boolean selected, String command) {
    String title = name.replaceAll("[\\p{Cntrl}\\p{Zl}\\p{Zp}]", " ");
    String shortName =
        title.codePointCount(0, title.length()) > 9
            ? title.substring(0, title.offsetByCodePoints(0, 8)) + "…"
            : title;
    return button(shortName, selected, null, command, fullName + "\n" + command);
  }

  /** 按运营商轮播：有线路运行状况页、绑了车站或运营商的屏幕，列同一公司的运营商（轮播中的按轮播顺序在前），点一次加入、再点一次去掉。 不轮播时屏幕所属的运营商显示为选中。 */
  private Optional<Component> rotationRow(PidsService service, PidsScreen screen, String set) {
    Optional<String> own = screen.operatorCode();
    List<String> choices = service.rotationChoices(screen);
    if (!service.hasLineStatus(screen) || own.isEmpty() || choices.size() < 2) {
      return Optional.empty();
    }
    List<String> selected = screen.rotation().isEmpty() ? List.of(own.get()) : screen.rotation();
    List<String> shown = new ArrayList<>(selected.stream().filter(choices::contains).toList());
    choices.stream().filter(code -> !shown.contains(code)).forEach(shown::add);
    Component row = label("pids.menu.rotation");
    for (String operator : shown) {
      row =
          row.append(
              button(
                  service
                      .directory()
                      .operatorName(operator)
                      .map(PidsView.Names::primary)
                      .orElse(operator),
                  selected.contains(operator),
                  null,
                  set + "rotate " + CommandUx.suggestion(operator, false)));
    }
    return Optional.of(
        row.append(Component.space()).append(locale.component("pids.menu.rotation-hint")));
  }

  /** 线路过滤：线路运行状况屏列屏幕所属运营商的线路，其余列停靠本站的线路。 */
  private Component lineRow(PidsService service, PidsScreen screen, String set) {
    Component row = label("pids.menu.line");
    List<PidsView.LineChip> lines = service.filterableLines(screen);
    if (lines.isEmpty()) {
      return row.append(locale.component("pids.menu.no-lines"));
    }
    row =
        row.append(
            button(locale.text("pids.menu.all"), screen.lines().isEmpty(), null, set + "line all"));
    for (PidsView.LineChip line : lines) {
      row =
          row.append(
              button(
                  line.code(),
                  screen.lines().contains(line.code().toUpperCase(Locale.ROOT)),
                  TextColor.color(line.color()),
                  set + "line " + CommandUx.suggestion(line.code(), false)));
    }
    return row;
  }

  private Map<String, String> headerValues(PidsService service, PidsScreen screen) {
    return Map.of(
        "id",
        PidsComposer.shortId(screen.id()),
        "layout",
        service.layoutNames(screen),
        "size",
        screen.tileRows() + "×" + screen.tileCols(),
        "mode",
        locale.text(
            screen.mode() == PidsScreen.Mode.LIVE
                ? "pids.menu.mode-live"
                : "pids.menu.mode-test-card"));
  }

  private String platforms(PidsScreen screen) {
    return platformsText(locale, screen);
  }

  /** “全部站台”或“站台 1、4”。 */
  static String platformsText(LocaleManager locale, PidsScreen screen) {
    return screen.platforms().isEmpty()
        ? locale.text("pids.test-card.all-platforms")
        : locale
            .text("pids.test-card.platforms")
            .replace("<platforms>", String.join("、", screen.platforms()));
  }

  private Component label(String key) {
    return locale.component(key).append(Component.text("：", NamedTextColor.GRAY));
  }

  /** 选中项青色加粗；未选中时用给定颜色（线路色）或灰色。点击执行命令。 */
  private static Component button(String text, boolean selected, TextColor color, String command) {
    return button(text, selected, color, command, command);
  }

  /** 为缩写的布局选项保留完整悬浮提示，命令文本独立生成。 */
  private static Component button(
      String text, boolean selected, TextColor color, String command, String tooltip) {
    TextColor shown = selected ? NamedTextColor.AQUA : color == null ? NamedTextColor.GRAY : color;
    Component button = Component.text("[" + text + "]", shown);
    if (selected) {
      button = button.decorate(TextDecoration.BOLD);
    }
    return Component.space()
        .append(
            button
                .clickEvent(ClickEvent.runCommand(command))
                .hoverEvent(HoverEvent.showText(Component.text(tooltip, NamedTextColor.GRAY))));
  }

  /** 点击后把命令填进输入框，由玩家补全参数。 */
  private static Component suggest(String text, String command) {
    return Component.space()
        .append(
            Component.text("[" + text + "]", NamedTextColor.DARK_AQUA)
                .clickEvent(ClickEvent.suggestCommand(command))
                .hoverEvent(HoverEvent.showText(Component.text(command, NamedTextColor.GRAY))));
  }

  /** 车站中文名；名称目录还没有时用站码。 */
  static String stationName(PidsService service, PidsStationKey station) {
    return service
        .directory()
        .stationName(station.toString())
        .map(PidsView.Names::primary)
        .orElse(station.stationCode());
  }
}
