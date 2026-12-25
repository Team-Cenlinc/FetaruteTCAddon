package org.fetarute.fetaruteTCAddon.command;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.drive.DrivePermissions;
import org.fetarute.fetaruteTCAddon.drive.crew.InspectorRecordCodec;
import org.fetarute.fetaruteTCAddon.drive.crew.InspectorShift;
import org.fetarute.fetaruteTCAddon.drive.driver.record.DriveTaskRecord;
import org.fetarute.fetaruteTCAddon.inspector.InspectorService;
import org.fetarute.fetaruteTCAddon.interlink.ServerIdentity;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.parser.standard.StringParser;
import org.incendo.cloud.permission.Permission;
import org.incendo.cloud.suggestion.SuggestionProvider;

/**
 * {@code /fta inspector}：列检员上岗、下岗与概况。
 *
 * <ul>
 *   <li>on：在附近的可作业车库上岗
 *   <li>off：下岗，手上的这一列按原样出库
 *   <li>next：提前结束休息，排下一列
 *   <li>status：各列检员的车库与作业数
 *   <li>depots：当前可作业的车库与股道；管理员可用 add、remove、set 修改 SQL 名单
 * </ul>
 */
public final class FtaInspectorCommand {

  private final FetaruteTCAddon plugin;

  public FtaInspectorCommand(FetaruteTCAddon plugin) {
    this.plugin = Objects.requireNonNull(plugin, "plugin");
  }

  /** 注册 {@code /fta inspector}。 */
  public void register(CommandManager<CommandSender> manager) {
    Objects.requireNonNull(manager, "manager");
    Permission inspector = Permission.of(InspectorService.PERMISSION);
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("inspector")
            .literal("tasks")
            .permission(inspector)
            .handler(
                ctx -> {
                  if (ctx.sender() instanceof Player player) {
                    plugin.openInspectorBoard(player);
                  } else {
                    ctx.sender().sendMessage(locale().component("inspector.command.player-only"));
                  }
                }));
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("inspector")
            .literal("stats")
            .permission(inspector)
            .handler(ctx -> handleStats(ctx.sender())));
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("inspector")
            .literal("answer")
            .required("question", StringParser.stringParser())
            .required("choice", StringParser.stringParser())
            .permission(inspector)
            .handler(
                ctx -> {
                  if (ctx.sender() instanceof Player player) {
                    service()
                        .ifPresent(
                            found ->
                                found.answer(
                                    player.getUniqueId(), ctx.get("question"), ctx.get("choice")));
                  }
                }));
    Permission either = Permission.anyOf(List.of(inspector, Permission.of(DrivePermissions.ADMIN)));
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("inspector")
            .literal("on")
            .permission(inspector)
            .handler(ctx -> handleOn(ctx.sender())));
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("inspector")
            .literal("off")
            .permission(inspector)
            .handler(ctx -> handleOff(ctx.sender())));
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("inspector")
            .literal("next")
            .permission(inspector)
            .handler(ctx -> handleNext(ctx.sender())));
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("inspector")
            .literal("status")
            .permission(either)
            .handler(ctx -> handleStatus(ctx.sender())));
    for (String literal : List.of("depot", "depots")) {
      var depots = manager.commandBuilder("fta").literal("inspector").literal(literal);
      manager.command(depots.permission(either).handler(ctx -> handleDepots(ctx.sender())));
      manager.command(
          depots.literal("list").permission(either).handler(ctx -> handleDepots(ctx.sender())));
      var admin = Permission.of(DrivePermissions.ADMIN);
      manager.command(
          depots
              .literal("add")
              .permission(admin)
              .required("node", StringParser.quotedStringParser(), suggestions(false))
              .handler(ctx -> edit(ctx.sender(), Optional.empty(), Optional.of(ctx.get("node")))));
      manager.command(
          depots
              .literal("remove")
              .permission(admin)
              .required("node", StringParser.quotedStringParser(), suggestions(true))
              .handler(ctx -> edit(ctx.sender(), Optional.of(ctx.get("node")), Optional.empty())));
      manager.command(
          depots
              .literal("set")
              .permission(admin)
              .required("old", StringParser.quotedStringParser(), suggestions(true))
              .required("node", StringParser.quotedStringParser(), suggestions(false))
              .handler(
                  ctx ->
                      edit(
                          ctx.sender(),
                          Optional.of(ctx.get("old")),
                          Optional.of(ctx.get("node")))));
    }
  }

  /** 新增只建议已建图的车库，删除可选已拆牌的旧代码。 */
  private SuggestionProvider<CommandSender> suggestions(boolean stored) {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          if (!ctx.sender().hasPermission(DrivePermissions.ADMIN)) {
            return List.of();
          }
          String prefix = input.lastRemainingToken().replace("\"", "").toUpperCase(Locale.ROOT);
          List<String> values = new java.util.ArrayList<>();
          if (prefix.isEmpty()) {
            values.add("<operator:D:depot[:track]>");
          }
          service()
              .ifPresent(
                  current ->
                      (stored
                              ? current.roster().selectors().stream().sorted()
                              : current.depotCandidates().stream())
                          .filter(key -> key.startsWith(prefix))
                          .limit(20L - values.size())
                          .map(key -> "\"" + key + "\"")
                          .forEach(values::add));
          return values;
        });
  }

  /** 先在主线程校验图节点，再按读取到的版本异步提交整笔增删改，成功才发布。 */
  private void edit(CommandSender sender, Optional<String> old, Optional<String> replacement) {
    var active = service();
    if (active.isEmpty() || active.get().roster().revision() == 0) {
      sender.sendMessage(locale().component("inspector.command.depots.unavailable"));
      return;
    }
    var current = active.get();
    var before = current.roster();
    Set<String> next = new TreeSet<>(before.selectors());
    if (old.isPresent() && !next.remove(old.get().toUpperCase(Locale.ROOT))) {
      sender.sendMessage(locale().component("inspector.command.depots.missing"));
      return;
    }
    if (replacement.isPresent()) {
      String key = replacement.get().toUpperCase(Locale.ROOT);
      if (!current.depotCandidates().contains(key)) {
        sender.sendMessage(locale().component("inspector.command.depots.unknown"));
        return;
      }
      if (next.stream()
          .anyMatch(
              item ->
                  key.equals(item) || key.startsWith(item + ":") || item.startsWith(key + ":"))) {
        sender.sendMessage(locale().component("inspector.command.depots.overlap"));
        return;
      }
      next.add(key);
    }
    if (next.equals(before.selectors())) {
      sender.sendMessage(locale().component("inspector.command.depots.overlap"));
      return;
    }
    String server = ServerIdentity.id().orElse("");
    CrewRecords.runAsync(
        plugin,
        sender,
        provider -> provider.inspectorDepots().replace(server, before.revision(), next),
        result -> {
          if (server.equals(ServerIdentity.id().orElse(""))) {
            service().filter(s -> s == current).ifPresent(s -> s.applyRoster(result.snapshot()));
          }
          sender.sendMessage(
              locale()
                  .component(
                      result.applied()
                          ? "inspector.command.depots.saved"
                          : "inspector.command.depots.conflict",
                      Map.of("before", old.orElse("—"), "after", replacement.orElse("—"))));
        },
        "inspector.command.depots.unavailable");
  }

  private LocaleManager locale() {
    return plugin.getLocaleManager();
  }

  private Optional<InspectorService> service() {
    return plugin.getInspectorService();
  }

  /** 只读本人最近十班，数据库查询与明细解析都在异步线程完成。 */
  private void handleStats(CommandSender sender) {
    if (!(sender instanceof Player player)) {
      sender.sendMessage(locale().component("inspector.command.player-only"));
      return;
    }
    java.util.UUID id = player.getUniqueId();
    CrewRecords.queryAsync(
        plugin,
        sender,
        provider ->
            provider
                .driveTaskRecords()
                .listByPlayerAndMode(id, DriveTaskRecord.MODE_INSPECTOR, 10)
                .stream()
                .map(InspectorRecordCodec::summary)
                .toList(),
        rows -> {
          sender.sendMessage(
              locale()
                  .component(rows.isEmpty() ? "inspector.stats.empty" : "inspector.stats.header"));
          for (Map<String, String> row : rows) {
            sender.sendMessage(locale().component("inspector.stats.line", row));
          }
        });
  }

  private void handleOn(CommandSender sender) {
    if (!(sender instanceof Player player)) {
      sender.sendMessage(locale().component("inspector.command.player-only"));
      return;
    }
    service()
        .ifPresentOrElse(
            found ->
                found.startDuty(
                    player.getUniqueId(),
                    player.getName(),
                    player.hasPermission(InspectorService.PERMISSION)),
            () -> sender.sendMessage(locale().component("inspector.command.unavailable")));
  }

  private void handleOff(CommandSender sender) {
    if (!(sender instanceof Player player)) {
      sender.sendMessage(locale().component("inspector.command.player-only"));
      return;
    }
    Optional<InspectorService> service = service();
    if (service.isEmpty()
        || !service.get().endDuty(player.getUniqueId(), InspectorShift.EndReason.OFF_DUTY)) {
      sender.sendMessage(locale().component("inspector.command.not-on-duty"));
    }
  }

  private void handleNext(CommandSender sender) {
    if (!(sender instanceof Player player)) {
      sender.sendMessage(locale().component("inspector.command.player-only"));
      return;
    }
    service()
        .ifPresentOrElse(
            found -> found.next(player.getUniqueId()),
            () -> sender.sendMessage(locale().component("inspector.command.unavailable")));
  }

  private void handleStatus(CommandSender sender) {
    Optional<InspectorService> service = service();
    if (service.isEmpty()) {
      sender.sendMessage(locale().component("inspector.command.unavailable"));
      return;
    }
    List<InspectorService.DutyStatus> duties = service.get().status();
    if (duties.isEmpty()) {
      sender.sendMessage(locale().component("inspector.command.status.empty"));
      return;
    }
    sender.sendMessage(locale().component("inspector.command.status.header"));
    for (InspectorService.DutyStatus duty : duties) {
      sender.sendMessage(
          locale()
              .component(
                  "inspector.command.status.line",
                  Map.of(
                      "player",
                      duty.player(),
                      "depot",
                      duty.depot(),
                      "trains",
                      String.valueOf(duty.trains()),
                      "train",
                      duty.train().isEmpty() ? "-" : duty.train())));
    }
  }

  private void handleDepots(CommandSender sender) {
    Optional<InspectorService> service = service();
    if (service.isEmpty()) {
      sender.sendMessage(locale().component("inspector.command.unavailable"));
      return;
    }
    if (service.get().roster().revision() == 0) {
      sender.sendMessage(locale().component("inspector.command.depots.unavailable"));
      return;
    }
    if (sender.hasPermission(DrivePermissions.ADMIN)) {
      sender.sendMessage(
          locale()
              .component(
                  "inspector.command.depots.manage",
                  Map.of(
                      "nodes",
                      String.join("、", new TreeSet<>(service.get().roster().selectors())))));
    }
    List<InspectorService.DepotStatus> depots = service.get().depots();
    if (depots.isEmpty()) {
      sender.sendMessage(locale().component("inspector.command.depots.no-tracks"));
      return;
    }
    sender.sendMessage(locale().component("inspector.command.depots.header"));
    for (InspectorService.DepotStatus depot : depots) {
      sender.sendMessage(
          locale()
              .component(
                  "inspector.command.depots.line",
                  Map.of(
                      "depot",
                      depot.depot(),
                      "tracks",
                      depot.tracks().stream()
                          .map(String::valueOf)
                          .collect(Collectors.joining(locale().text("inspector.track-separator"))),
                      "inspectors",
                      String.valueOf(depot.inspectors()))));
    }
  }
}
