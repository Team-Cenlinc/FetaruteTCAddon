package org.fetarute.fetaruteTCAddon.command;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.debug.PendingRebuildDiagnostics;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.parser.standard.IntegerParser;

/** 待重建明细查询；只读且分页，不加载区块，不提供绕过重建的手动解封入口。 */
public final class FtaGraphRebuildCommand {
  private final FetaruteTCAddon plugin;

  public FtaGraphRebuildCommand(FetaruteTCAddon plugin) {
    this.plugin = plugin;
  }

  public void register(CommandManager<CommandSender> manager) {
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("rebuild")
            .literal("list")
            .permission("fetarute.graph.query")
            .optional("page", IntegerParser.integerParser(1))
            .handler(ctx -> send(ctx.sender(), ctx.<Integer>optional("page").orElse(1))));
  }

  /** 玩家查看所在世界，控制台查看所有已载入世界；每页最多十条区间与原因。 */
  private void send(CommandSender sender, int requestedPage) {
    var locale = plugin.getLocaleManager();
    var graphs = plugin.getRailGraphService();
    if (graphs == null) {
      sender.sendMessage(locale.component("command.graph.rebuild.empty"));
      return;
    }
    List<World> worlds =
        sender instanceof Player player
            ? List.of(player.getWorld())
            : plugin.getServer().getWorlds();
    record Row(World world, PendingRebuildDiagnostics.Entry entry) {}
    var rows =
        worlds.stream()
            .flatMap(
                world ->
                    PendingRebuildDiagnostics.inspect(graphs, world.getUID()).stream()
                        .map(entry -> new Row(world, entry)))
            .toList();
    if (rows.isEmpty()) {
      sender.sendMessage(locale.component("command.graph.rebuild.empty"));
      return;
    }
    int pages = (rows.size() + 9) / 10;
    int page = Math.min(requestedPage, pages);
    sender.sendMessage(
        locale.component(
            "command.graph.rebuild.header",
            Map.of(
                "count",
                String.valueOf(rows.size()),
                "page",
                String.valueOf(page),
                "pages",
                String.valueOf(pages))));
    for (Row row : rows.subList((page - 1) * 10, Math.min(page * 10, rows.size()))) {
      var entry = row.entry();
      String positions =
          entry.positions().stream()
              .limit(3)
              .map(cell -> cell.x() + ", " + cell.y() + ", " + cell.z())
              .collect(Collectors.joining("; "));
      sender.sendMessage(
          locale.component(
              "command.graph.rebuild.entry",
              Map.of(
                  "world",
                  row.world().getName(),
                  "from",
                  entry.edge().map(edge -> edge.a().value()).orElse("?"),
                  "to",
                  entry.edge().map(edge -> edge.b().value()).orElse("?"),
                  "reason",
                  locale.text("command.graph.rebuild.reason." + entry.reason()),
                  "cause",
                  entry.cause().map(node -> node.value()).orElse("-"),
                  "positions",
                  positions.isEmpty() ? "-" : positions,
                  "positions_count",
                  String.valueOf(entry.positions().size()),
                  "since",
                  entry
                      .firstSeen()
                      .map(time -> time.toString())
                      .orElse(locale.text("command.graph.rebuild.unknown-time")))));
    }
    sender.sendMessage(
        locale
            .component("command.graph.rebuild.hint")
            .clickEvent(ClickEvent.suggestCommand("/fta graph build ")));
    if (page < pages) {
      sender.sendMessage(
          locale
              .component("command.graph.rebuild.next")
              .clickEvent(ClickEvent.runCommand("/fta graph rebuild list " + (page + 1))));
    }
  }
}
