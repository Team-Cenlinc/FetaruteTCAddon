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

/**
 * 对不发送逐节点编辑事件的 TCC 历史回放、磁盘重载与全局曲线精度修改执行前置保护。
 *
 * <p>原版 {@code execute ... run}、{@code return run} 把后面整条当命令转交执行（可多层嵌套），转交的 TCC 命令按同一规则判。 {@code
 * execute as <别人>} 时 TCC 按被指定的人判权限，所以转交的命令只要发送者能用这个原版根命令就判，不看他自己有没有 TCC 权限。
 *
 * <p>只能拦住经玩家输入（含点击牌子）、控制台、RCON 与命令方块发出的命令。插件用 {@code Bukkit.dispatchCommand}、{@code
 * Player.performCommand} 直接执行的命令与数据包函数里的命令不触发这些事件，Paper 也没有在这类命令执行前通知的事件，这里拦不住。
 */
public final class TccTrackCommandGuard implements Listener {

  private static final Set<String> UNBOUNDED_EDITS = Set.of("undo", "redo", "load", "reload");

  /** 把 {@code run} 之后整条当命令转交执行的原版根命令。 */
  private static final Set<String> REDIRECTING_ROOTS =
      Set.of("execute", "minecraft:execute", "return", "minecraft:return");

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
    String[] words = normalized.split("\\s+");
    boolean judged =
        changesGeometryAt(words, 0)
            ? mayUse.test(sender)
            : forwardsGeometryChange(words) && mayRedirect(sender, words[0]);
    if (!judged) {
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

  /**
   * 经 {@code execute}/{@code return} 的 {@code run} 转交的命令里有没有改轨的 TCC 命令。
   *
   * <p>只有原版这两个根命令才看 {@code run}，别的命令参数里出现 {@code run} 不算。{@code run} 也可能是玩家名之类的参数，所以每个 {@code run}
   * 之后都当一条命令判一次，宁可多判；嵌套的转交也就一并判到了。
   */
  private boolean forwardsGeometryChange(String[] words) {
    if (!REDIRECTING_ROOTS.contains(words[0])) {
      return false;
    }
    for (int i = 1; i < words.length - 1; i++) {
      if (words[i].equals("run") && changesGeometryAt(words, i + 1)) {
        return true;
      }
    }
    return false;
  }

  /** 发送者能不能用这个原版转交根命令：用不了时命令本身会被拒，不必让图失效。 */
  private static boolean mayRedirect(CommandSender sender, String root) {
    String name = root.startsWith("minecraft:") ? root.substring("minecraft:".length()) : root;
    return sender.hasPermission("minecraft.command." + name);
  }

  /** 从第 {@code start} 个词起是不是改轨的 TCC 命令：撤销、重做、载入、重载，或带了值的 smoothness。 */
  private boolean changesGeometryAt(String[] words, int start) {
    if (words.length - start < 2) {
      return false;
    }
    String sub = words[start + 1];
    boolean edits =
        UNBOUNDED_EDITS.contains(sub) || (sub.equals("smoothness") && words.length - start >= 3);
    return edits && ownsCommand.test(words[start]);
  }
}
