package org.fetarute.fetaruteTCAddon.command;

import java.util.regex.Pattern;
import org.bukkit.command.CommandSender;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.RemoteServerCommandEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.plugin.RegisteredListener;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;

/**
 * TrainCarts 在 LOWEST 阶段就会把选择器展开为多次 dispatchCommand。此时若只检查 Cloud 收到的车名，第二列起可能已经执行。必须在 TrainCarts
 * 启用前登记，且只约束越站命令。
 */
public final class TrainSkipSelectorGuard implements Listener {
  private static final Pattern ACTION =
      Pattern.compile("(?i)^/?(?:fetarutetcaddon:)?fta\\s+train\\s+(?:un)?skip\\s+");
  private static final Pattern FORWARDED =
      Pattern.compile("(?i)\\s+run\\s+/?(?:fetarutetcaddon:)?fta\\s+train\\s+(?:un)?skip\\s+");
  private static final Pattern SELECTOR = Pattern.compile("(?i)@p?train(?:\\[|\\s|[\"']|$)");

  /** 在 onLoad 按 Bukkit HandlerList 的同优先级登记顺序抢先检查原文。监听随插件停用统一注销。 */
  public void register(FetaruteTCAddon plugin) {
    listen(
        plugin,
        PlayerCommandPreprocessEvent.getHandlerList(),
        (listener, event) -> {
          var command = (PlayerCommandPreprocessEvent) event;
          check(plugin, command, command.getPlayer(), command.getMessage());
        });
    EventExecutor server =
        (listener, event) -> {
          var command = (ServerCommandEvent) event;
          check(plugin, command, command.getSender(), command.getCommand());
        };
    listen(plugin, ServerCommandEvent.getHandlerList(), server);
    listen(plugin, RemoteServerCommandEvent.getHandlerList(), server);
  }

  private void listen(FetaruteTCAddon plugin, HandlerList handlers, EventExecutor executor) {
    handlers.register(new RegisteredListener(this, executor, EventPriority.LOWEST, plugin, true));
  }

  private static void check(
      FetaruteTCAddon plugin, Cancellable event, CommandSender sender, String command) {
    if (rejects(command)) {
      event.setCancelled(true);
      if (sender.hasPermission(FtaTrainCommand.SKIP_PERMISSION)) {
        sender.sendMessage(plugin.getLocaleManager().component("command.train.skip.single"));
      }
    }
  }

  /** 包含引号内的选择器和原版 execute / return run 转交的命令，普通聊天参数不受影响。 */
  static boolean rejects(String command) {
    if (!hasSelector(command)) {
      return false;
    }
    String text = command.stripLeading();
    return ACTION.matcher(text).find()
        || (text.matches("(?is)^/?(?:minecraft:)?(?:execute|return)\\s+.*")
            && FORWARDED.matcher(text).find());
  }

  static boolean hasSelector(String argument) {
    return argument.indexOf('@') >= 0 && SELECTOR.matcher(argument).find();
  }
}
