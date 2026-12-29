package org.fetarute.fetaruteTCAddon.call;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.company.api.StationDirectory;
import org.fetarute.fetaruteTCAddon.display.pids.PidsPlatformSelection;
import org.fetarute.fetaruteTCAddon.display.pids.PidsStationKey;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsScreen;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsDirectory;

/** 一次叫车对话框的查询范围。方向键仅在成员站内唯一，按钮必须同时保留该站及其股道、线路筛选。 命令入口没有屏幕，始终只查询指定车站。 */
record CallMenu(Optional<UUID> screenId, String name, List<Target> targets) {
  CallMenu {
    targets = List.copyOf(targets);
  }

  /** 未设单字场标时使用配置棍的场区代码，同一运营商有多个站时包含站码。 */
  record Target(CallService.Scope scope, Optional<String> area) {
    String prefix() {
      return area.map(value -> "[" + value + "] ").orElse("");
    }
  }

  record Choice(Target target, CallService.CallOption option) {}

  static CallMenu single(String name, PidsStationKey station, Set<String> platforms) {
    return new CallMenu(
        Optional.empty(),
        name,
        List.of(new Target(new CallService.Scope(station, platforms, Set.of()), Optional.empty())));
  }

  /** 打开和点击都现取屏幕。PIDS 主数据按周期更新，已移出枢纽的站还须用当前车站目录剔除。 */
  static Optional<CallMenu> screen(FetaruteTCAddon plugin, UUID id) {
    var service = plugin.getPidsService();
    if (service.isEmpty()) {
      return Optional.empty();
    }
    var pids = service.get();
    var live =
        pids.find(id)
            .filter(
                screen ->
                    screen.mode() == PidsScreen.Mode.LIVE
                        && screen.station().isPresent()
                        && !pids.isLineStatus(screen)
                        && !pids.isSignalbox(screen));
    if (live.isEmpty()) {
      return Optional.empty();
    }
    var screen = live.get();
    var anchor = screen.station().orElseThrow();
    var group = live.filter(PidsScreen::stationGroup).flatMap(pids::stationGroupOf);
    if (group.isEmpty()) {
      // 仅选择其他场时，不得将空的本场投影解释成“原站全部”。
      String name =
          plugin
              .getCallService()
              .map(calls -> calls.stationName(anchor))
              .orElse(anchor.stationCode());
      return PidsPlatformSelection.selectedAt(screen.platforms(), anchor)
          .map(
              tracks ->
                  new CallMenu(
                      Optional.of(id),
                      name,
                      List.of(
                          new Target(
                              new CallService.Scope(anchor, tracks, screen.lines()),
                              Optional.empty()))));
    }
    return plugin
        .getStationDirectory()
        .map(StationDirectory::snapshot)
        .flatMap(
            snapshot ->
                snapshot
                    .findStation(anchor.operatorCode(), anchor.stationCode())
                    .flatMap(station -> snapshot.groupOfStation(station.id()))
                    .map(current -> grouped(screen, group.get(), current)));
  }

  private static CallMenu grouped(
      PidsScreen screen, PidsDirectory.StationGroup group, StationDirectory.GroupEntry current) {
    var members =
        current.members().stream()
            .map(
                entry ->
                    new PidsStationKey(entry.station().operator().code(), entry.station().code()))
            .collect(java.util.stream.Collectors.toSet());
    var targets =
        group.members().stream()
            .filter(members::contains)
            .flatMap(
                station ->
                    PidsPlatformSelection.selectedAt(screen.platforms(), station).stream()
                        .map(
                            tracks -> {
                              var owner = group.owner(station);
                              var label =
                                  owner.badge().map(badge -> badge.label()).orElse(owner.area());
                              return new Target(
                                  new CallService.Scope(station, tracks, screen.lines()),
                                  Optional.of(label));
                            }))
            .toList();
    return new CallMenu(Optional.of(screen.id()), group.name().primary(), targets);
  }

  /** 先逐场过滤再分页，重名方向不会合并，车源不足的场不会占用按钮。 */
  List<Choice> choices(CallService calls, UUID player, Instant now) {
    return targets.stream()
        .flatMap(
            target ->
                calls.options(target.scope(), Optional.of(player), now).stream()
                    .filter(option -> option.verdict().outcome() != CallRules.Outcome.NO_SOURCE)
                    .map(option -> new Choice(target, option)))
        .toList();
  }

  /** 屏幕拆除、切换模式、成员离组或筛选改变后拒绝旧按钮，不向其他场兜底。 */
  static boolean stillSelected(FetaruteTCAddon plugin, Optional<UUID> screenId, Target target) {
    return screenId.isEmpty()
        || screen(plugin, screenId.get())
            .filter(menu -> menu.targets().contains(target))
            .isPresent();
  }
}
