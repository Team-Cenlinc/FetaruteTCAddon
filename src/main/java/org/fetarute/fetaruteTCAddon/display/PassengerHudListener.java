package org.fetarute.fetaruteTCAddon.display;

import java.util.function.Consumer;
import java.util.function.Predicate;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.player.PlayerKickEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.fetarute.fetaruteTCAddon.api.event.DriveSessionEndedEvent;
import org.fetarute.fetaruteTCAddon.api.event.GuardDutyEndedEvent;

/** 乘客三块 HUD 共用的退出事件。清理与各自的模板刷新周期无关，岗位结束时再核对一次乘车状态。 */
final class PassengerHudListener implements Listener {
  private final Plugin plugin;
  private final Predicate<Player> aboard;
  private final Consumer<Player> clear;

  PassengerHudListener(Plugin plugin, Predicate<Player> aboard, Consumer<Player> clear) {
    this.plugin = plugin;
    this.aboard = aboard;
    this.clear = clear;
  }

  /** TrainCarts 换座也会先下车，等下一 tick 骑乘关系稳定后再判断。 */
  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onDismount(EntityDismountEvent event) {
    if (event.getEntity() instanceof Player player) {
      Bukkit.getScheduler()
          .runTask(
              plugin,
              () -> {
                if (player.isOnline()) {
                  clearIfOffTrain(player);
                }
              });
    }
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onDriverEnd(DriveSessionEndedEvent event) {
    event.getPlayer().ifPresent(this::clearIfOffTrain);
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onGuardEnd(GuardDutyEndedEvent event) {
    event.getPlayer().ifPresent(this::clearIfOffTrain);
  }

  private void clearIfOffTrain(Player player) {
    if (!aboard.test(player)) {
      clear.accept(player);
    }
  }

  @EventHandler
  public void onQuit(PlayerQuitEvent event) {
    clear.accept(event.getPlayer());
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onKick(PlayerKickEvent event) {
    clear.accept(event.getPlayer());
  }
}
