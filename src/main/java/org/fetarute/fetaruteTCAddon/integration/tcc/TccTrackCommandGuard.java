package org.fetarute.fetaruteTCAddon.integration.tcc;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.RemoteServerCommandEvent;
import org.bukkit.event.server.ServerCommandEvent;

/** 对不发送逐节点编辑事件的 TCC 历史回放、磁盘重载与全局曲线精度修改执行前置保护。 */
public final class TccTrackCommandGuard implements Listener {

  private static final Set<String> UNBOUNDED_EDITS = Set.of("undo", "redo", "load", "reload");
  private final Predicate<String> ownsCommand;
  private final Predicate<CommandSender> mayUse;
  private final BooleanSupplier hasClaims;
  private final BooleanSupplier invalidate;
  private final Consumer<CommandSender> denied;
  private final Consumer<CommandSender> persistenceFailed;

  /**
   * @param ownsCommand 检查实际注册的根命令是否属于 TCC，兼容别名与命名空间
   * @param mayUse 检查发送者是否具有 TCC 使用权限，避免无权限命令使图失效
   * @param hasClaims 是否仍有列车占用或授权；历史可能跨世界，不能仅检查当前世界
   * @param invalidate 命令执行前持久化全部受影响世界的失效状态并更新来源版本；任一世界未持久化时返回 false
   * @param denied 向发送者解释拒绝原因
   * @param persistenceFailed 向发送者解释存储失效保护未成功，命令已经取消
   */
  public TccTrackCommandGuard(
      Predicate<String> ownsCommand,
      Predicate<CommandSender> mayUse,
      BooleanSupplier hasClaims,
      BooleanSupplier invalidate,
      Consumer<CommandSender> denied,
      Consumer<CommandSender> persistenceFailed) {
    this.ownsCommand = Objects.requireNonNull(ownsCommand, "ownsCommand");
    this.mayUse = Objects.requireNonNull(mayUse, "mayUse");
    this.hasClaims = Objects.requireNonNull(hasClaims, "hasClaims");
    this.invalidate = Objects.requireNonNull(invalidate, "invalidate");
    this.denied = Objects.requireNonNull(denied, "denied");
    this.persistenceFailed = Objects.requireNonNull(persistenceFailed, "persistenceFailed");
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void onPlayerCommand(PlayerCommandPreprocessEvent event) {
    if (!event.isCancelled() && !allow(event.getPlayer(), event.getMessage())) {
      event.setCancelled(true);
    }
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void onServerCommand(ServerCommandEvent event) {
    if (!event.isCancelled() && !allow(event.getSender(), event.getCommand())) {
      event.setCancelled(true);
    }
  }

  /** RCON 使用独立 HandlerList，不能仅监听其父类 ServerCommandEvent。 */
  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void onRemoteCommand(RemoteServerCommandEvent event) {
    onServerCommand(event);
  }

  private boolean allow(CommandSender sender, String command) {
    String normalized = command.strip().toLowerCase(Locale.ROOT);
    if (normalized.startsWith("/")) {
      normalized = normalized.substring(1);
    }
    String[] words = normalized.split("\\s+", 3);
    boolean changesGeometry =
        words.length >= 2
            && (UNBOUNDED_EDITS.contains(words[1])
                || (words[1].equals("smoothness") && words.length == 3));
    if (!changesGeometry || !ownsCommand.test(words[0]) || !mayUse.test(sender)) {
      return true;
    }
    if (hasClaims.getAsBoolean()) {
      denied.accept(sender);
      return false;
    }
    if (!invalidate.getAsBoolean()) {
      persistenceFailed.accept(sender);
      return false;
    }
    return true;
  }
}
