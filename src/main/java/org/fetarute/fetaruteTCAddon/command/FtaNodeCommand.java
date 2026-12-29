package org.fetarute.fetaruteTCAddon.command;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.NodeSignDefinitionParser;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.NodeSignLines;
import org.fetarute.fetaruteTCAddon.integration.tcc.TccNodeSignEditor;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.parser.standard.StringParser;
import org.incendo.cloud.suggestion.SuggestionProvider;

/**
 * /fta node：给 TCC 编辑器里选中的节点写 FTA 牌子，以及给分岔节点写寻路道岔牌子。
 *
 * <p>TCC 没装时本类照常注册，只在执行时提示；调用 {@link TccNodeSignEditor} 之前必须确认 TCC 已启用，否则会加载不到它引用的类。
 */
public final class FtaNodeCommand {

  private static final String PERMISSION = "fetarute.graph.sign";
  private static final List<String> DOORS =
      List.of("N", "E", "S", "W", "NE", "NW", "SE", "SW", "BOTH", "NONE");

  private final FetaruteTCAddon plugin;

  public FtaNodeCommand(FetaruteTCAddon plugin) {
    this.plugin = Objects.requireNonNull(plugin, "plugin");
  }

  /** 注册 /fta node 相关命令。 */
  public void register(CommandManager<CommandSender> manager) {
    SuggestionProvider<CommandSender> id = CommandSuggestionProviders.placeholder("\"<nodeId>\"");
    SuggestionProvider<CommandSender> doors =
        SuggestionProvider.blockingStrings((ctx, input) -> DOORS);

    manager.command(
        set(manager, "waypoint")
            .required("id", StringParser.quotedStringParser(), id)
            .handler(
                ctx ->
                    writeNode(
                        (Player) ctx.sender(),
                        NodeSignLines.waypoint(ctx.<String>get("id")),
                        "command.graph.sign.waypoint.invalid-id",
                        ctx.<String>get("id"))));
    manager.command(
        set(manager, "autostation")
            .required("id", StringParser.quotedStringParser(), id)
            .required("door", StringParser.stringParser(), doors)
            .handler(
                ctx -> {
                  Player player = (Player) ctx.sender();
                  String door = ctx.get("door");
                  if (!NodeSignLines.validDoor(door)) {
                    player.sendMessage(
                        locale().component("command.node.invalid-door", Map.of("door", door)));
                    return;
                  }
                  writeNode(
                      player,
                      NodeSignLines.autoStation(ctx.<String>get("id"), door),
                      "command.graph.sign.autostation.invalid-id",
                      ctx.<String>get("id"));
                }));
    manager.command(
        set(manager, "depot")
            .required("id", StringParser.quotedStringParser(), id)
            .optional(
                "pattern",
                StringParser.stringParser(),
                CommandSuggestionProviders.placeholder("<spawnPattern>"))
            .handler(
                ctx ->
                    writeNode(
                        (Player) ctx.sender(),
                        NodeSignLines.depot(
                            ctx.<String>get("id"), ctx.<String>optional("pattern").orElse(null)),
                        "command.graph.sign.depot.invalid-id",
                        ctx.<String>get("id"))));
    manager.command(
        set(manager, "stopmark")
            .required(
                "car",
                StringParser.quotedStringParser(),
                CommandSuggestionProviders.placeholder("\"car:4\""))
            .optional(
                "door",
                StringParser.quotedStringParser(),
                CommandSuggestionProviders.placeholder("\"door:1\""))
            .handler(
                ctx -> {
                  Player player = (Player) ctx.sender();
                  Optional<String[]> lines =
                      NodeSignLines.stopMark(
                          ctx.<String>get("car"), ctx.<String>optional("door").orElse(null));
                  if (lines.isEmpty()) {
                    player.sendMessage(locale().component("command.node.invalid-stopmark"));
                    return;
                  }
                  write(player, lines.get(), false);
                }));
    manager.command(set(manager, "switcher").handler(ctx -> writeSwitchers((Player) ctx.sender())));
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("node")
            .literal("clear")
            .senderType(Player.class)
            .permission(PERMISSION)
            .handler(ctx -> clear((Player) ctx.sender())));
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("node")
            .literal("info")
            .senderType(Player.class)
            .permission(PERMISSION)
            .handler(ctx -> info((Player) ctx.sender())));
  }

  private static org.incendo.cloud.Command.Builder<Player> set(
      CommandManager<CommandSender> manager, String kind) {
    return manager
        .commandBuilder("fta")
        .literal("node")
        .literal("set")
        .literal(kind)
        .senderType(Player.class)
        .permission(PERMISSION);
  }

  private void writeNode(Player player, Optional<String[]> lines, String invalidKey, String rawId) {
    if (lines.isEmpty()) {
      player.sendMessage(locale().component(invalidKey, Map.of("id", rawId)));
      return;
    }
    write(player, lines.get(), true);
  }

  private void write(Player player, String[] lines, boolean oneNodeOnly) {
    Optional<Plugin> coasters = coasters(player);
    if (coasters.isEmpty()) {
      return;
    }
    TccNodeSignEditor.Result result =
        TccNodeSignEditor.set(coasters.get(), player, lines, oneNodeOnly);
    report(player, result, "command.node.done");
  }

  private void writeSwitchers(Player player) {
    Optional<Plugin> coasters = coasters(player);
    if (coasters.isEmpty()) {
      return;
    }
    TccNodeSignEditor.SwitcherResult result =
        TccNodeSignEditor.setSwitchers(coasters.get(), player);
    report(player, result.result(), "command.node.switcher-done");
    TccNodeSignEditor.Outcome outcome = result.result().outcome();
    if (outcome != TccNodeSignEditor.Outcome.DONE
        && outcome != TccNodeSignEditor.Outcome.UNCHANGED) {
      return;
    }
    LocaleManager locale = locale();
    if (result.plain() > 0) {
      player.sendMessage(
          locale.component(
              "command.node.switcher-skipped-plain",
              Map.of("count", String.valueOf(result.plain()))));
    }
    if (result.conditional() > 0) {
      player.sendMessage(
          locale.component(
              "command.node.switcher-skipped-conditional",
              Map.of("count", String.valueOf(result.conditional()))));
    }
  }

  private void clear(Player player) {
    Optional<Plugin> coasters = coasters(player);
    if (coasters.isEmpty()) {
      return;
    }
    TccNodeSignEditor.Result result = TccNodeSignEditor.clear(coasters.get(), player);
    if (result.outcome() == TccNodeSignEditor.Outcome.UNCHANGED) {
      player.sendMessage(locale().component("command.node.nothing-to-clear"));
      return;
    }
    report(player, result, "command.node.cleared");
  }

  private void report(Player player, TccNodeSignEditor.Result result, String doneKey) {
    LocaleManager locale = locale();
    switch (result.outcome()) {
      case NO_SELECTION -> player.sendMessage(locale.component("command.node.no-selection"));
      case NO_JUNCTION -> player.sendMessage(locale.component("command.node.no-junction"));
      case ONE_NODE_ONLY -> player.sendMessage(
          locale.component(
              "command.node.one-node-only", Map.of("count", String.valueOf(result.selected()))));
      case ANIMATED -> player.sendMessage(locale.component("command.node.animated"));
      case AMBIGUOUS -> player.sendMessage(locale.component("command.node.ambiguous"));
      case UNCHANGED -> player.sendMessage(locale.component("command.node.unchanged"));
      case FAILED -> player.sendMessage(locale.component("command.node.failed"));
      case DONE -> {
        player.sendMessage(
            locale.component(doneKey, Map.of("count", String.valueOf(result.changed()))));
        player.sendMessage(locale.component("command.node.rebuild-hint"));
      }
    }
  }

  private void info(Player player) {
    Optional<Plugin> coasters = coasters(player);
    if (coasters.isEmpty()) {
      return;
    }
    List<TccNodeSignEditor.NodeSigns> nodes = TccNodeSignEditor.selected(coasters.get(), player);
    LocaleManager locale = locale();
    if (nodes.isEmpty()) {
      player.sendMessage(locale.component("command.node.no-selection"));
      return;
    }
    for (TccNodeSignEditor.NodeSigns node : nodes) {
      player.sendMessage(
          locale.component(
              "command.node.info-node",
              Map.of(
                  "x", String.valueOf(node.x()),
                  "y", String.valueOf(node.y()),
                  "z", String.valueOf(node.z()),
                  "count", String.valueOf(node.signs().size()))));
      Block rail = player.getWorld().getBlockAt(node.x(), node.y(), node.z());
      Optional<String> registeredId =
          plugin.getSignNodeRegistry().get(rail).map(definition -> definition.nodeId().value());
      for (String[] lines : node.signs()) {
        boolean registered =
            registeredId.isPresent()
                && NodeSignDefinitionParser.parseLines(lines)
                    .filter(parsed -> parsed.nodeId().value().equals(registeredId.get()))
                    .isPresent();
        player.sendMessage(
            locale.component(
                registered ? "command.node.info-sign-registered" : "command.node.info-sign",
                Map.of("lines", String.join(" | ", lines))));
      }
    }
  }

  private Optional<Plugin> coasters(Player player) {
    Plugin coasters = plugin.getServer().getPluginManager().getPlugin("TCCoasters");
    if (coasters == null || !coasters.isEnabled()) {
      player.sendMessage(locale().component("command.node.no-tcc"));
      return Optional.empty();
    }
    return Optional.of(coasters);
  }

  private LocaleManager locale() {
    return plugin.getLocaleManager();
  }
}
