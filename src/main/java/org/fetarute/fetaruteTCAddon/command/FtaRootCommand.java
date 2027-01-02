package org.fetarute.fetaruteTCAddon.command;

import com.mojang.brigadier.arguments.StringArgumentType;
import io.leangen.geantyref.TypeToken;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.brigadier.BrigadierSetting;
import org.incendo.cloud.brigadier.CloudBrigadierManager;
import org.incendo.cloud.parser.standard.StringParser;
import org.incendo.cloud.suggestion.Suggestion;

/**
 * Bukkit 原生命令入口，负责将 /fta 转发到 Cloud 命令系统并提供基础 Tab 补全。
 *
 * <p>当 Cloud 未就绪时回退为帮助输出，保证控制台与玩家侧的最小可用性。
 */
public final class FtaRootCommand implements CommandExecutor, TabCompleter {

  private final FetaruteTCAddon plugin;
  private final CommandManager<CommandSender> commandManager;
  private final FtaInfoCommand infoCommand;

  public FtaRootCommand(
      FetaruteTCAddon plugin,
      CommandManager<CommandSender> commandManager,
      FtaInfoCommand infoCommand) {
    this.plugin = plugin;
    this.commandManager = commandManager;
    this.infoCommand = infoCommand;
  }

  /**
   * 原版客户端的 word 和 string 都会在冒号或汉字处截断裸参数。让客户端从首个字符串起接收整段， 由 Cloud
   * 按原命令树拆分参数、处理引号、权限与补全。此时中间节点也可能是客户端解析的终点。
   */
  public static <C> void configureBrigadier(CloudBrigadierManager<C, ?> brigadier) {
    brigadier.registerMapping(
        new TypeToken<StringParser<C>>() {},
        mapping -> mapping.toConstant(StringArgumentType.greedyString()).cloudSuggestions());
    brigadier.settings().set(BrigadierSetting.FORCE_EXECUTABLE, true);
  }

  @Override
  public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
    if (commandManager == null) {
      if (args.length == 0 && infoCommand != null) {
        infoCommand.sendHelp(sender);
        return true;
      }
      if (infoCommand != null) {
        infoCommand.sendHelp(sender);
      }
      return true;
    }
    String root = command != null ? command.getName() : label;
    String input = args.length == 0 ? root : (root + " " + String.join(" ", args));
    commandManager
        .commandExecutor()
        .executeCommand(sender, input)
        .exceptionally(
            ex -> {
              if (plugin != null) {
                plugin.getLogger().warning("命令执行失败: " + ex.getMessage());
              }
              return null;
            });
    return true;
  }

  @Override
  public List<String> onTabComplete(
      CommandSender sender, Command command, String alias, String[] args) {
    if (commandManager != null) {
      String root = command != null ? command.getName() : alias;
      StringBuilder input = new StringBuilder(root);
      if (args.length > 0) {
        input.append(" ").append(String.join(" ", args));
      }
      if (args.length == 0 || (args.length > 0 && args[args.length - 1].isEmpty())) {
        if (input.length() == 0 || input.charAt(input.length() - 1) != ' ') {
          input.append(' ');
        }
      }
      try {
        return commandManager
            .suggestionFactory()
            .suggest(sender, input.toString())
            .join()
            .list()
            .stream()
            .map(Suggestion::suggestion)
            .distinct()
            .toList();
      } catch (RuntimeException ignored) {
        return List.of();
      }
    }

    List<String> options = new ArrayList<>();
    options.add("info");
    options.add("help");
    options.add("company");
    options.add("operator");
    if (sender instanceof org.bukkit.entity.Player && sender.hasPermission("fetarute.editor")) {
      options.add("editor");
    }
    options.add("line");
    options.add("route");
    options.add("station");
    options.add("pids");
    options.add("signal");
    if (sender.hasPermission("fetarute.depot.spawn") || sender.hasPermission("fetarute.admin")) {
      options.add("depot");
    }
    if (sender.hasPermission("fetarute.graph") || sender.hasPermission("fetarute.admin")) {
      options.add("graph");
    }
    if (sender.hasPermission("fetarute.speed") || sender.hasPermission("fetarute.admin")) {
      options.add("speed");
    }
    if (sender.hasPermission("fetarute.graph.sign") || sender.hasPermission("fetarute.admin")) {
      options.add("node");
    }
    if (sender.hasPermission("fetarute.occupancy") || sender.hasPermission("fetarute.admin")) {
      options.add("occupancy");
    }
    if (sender.hasPermission("fetarute.eta") || sender.hasPermission("fetarute.admin")) {
      options.add("eta");
    }
    if (sender.hasPermission("fetarute.train.config")
        || sender.hasPermission("fetarute.train.debug")
        || sender.hasPermission(FtaTrainCommand.SKIP_PERMISSION)
        || sender.hasPermission("fetarute.admin")) {
      options.add("train");
    }
    if (sender.hasPermission("fetarute.template") || sender.hasPermission("fetarute.admin")) {
      options.add("template");
    }
    if (sender.hasPermission("fetarute.timetable") || sender.hasPermission("fetarute.admin")) {
      options.add("timetable");
    }
    if (sender.hasPermission("fetarute.reload")) {
      options.add("reload");
    }

    if (args.length == 0) {
      return options;
    }
    if (args.length == 1) {
      String prefix = args[0].toLowerCase(Locale.ROOT);
      options.removeIf(opt -> !opt.startsWith(prefix));
      return options;
    }
    return List.of();
  }
}
