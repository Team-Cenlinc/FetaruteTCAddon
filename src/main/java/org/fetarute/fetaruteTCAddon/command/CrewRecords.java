package org.fetarute.fetaruteTCAddon.command;

import java.util.Optional;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;

/** 各岗位的记录查询共用同一套存储就绪检查与主线程回调。 */
final class CrewRecords {
  private CrewRecords() {}

  /** 在异步线程查库，回主线程回复。存储未就绪时直接提示。 */
  static <T> void queryAsync(
      FetaruteTCAddon plugin,
      CommandSender sender,
      java.util.function.Function<StorageProvider, T> query,
      java.util.function.Consumer<T> reply) {
    runAsync(plugin, sender, query, reply, "drive.command.records.unavailable");
  }

  /** 岗位管理操作与查询共用就绪检查，错误也只在主线程回复。 */
  static <T> void runAsync(
      FetaruteTCAddon plugin,
      CommandSender sender,
      java.util.function.Function<StorageProvider, T> query,
      java.util.function.Consumer<T> reply,
      String failureKey) {
    Optional<StorageProvider> provider =
        plugin.getStorageManager() == null || !plugin.getStorageManager().isReady()
            ? Optional.empty()
            : plugin.getStorageManager().provider();
    if (provider.isEmpty()) {
      sender.sendMessage(plugin.getLocaleManager().component(failureKey));
      return;
    }
    Bukkit.getScheduler()
        .runTaskAsynchronously(
            plugin,
            () -> {
              T result;
              try {
                result = query.apply(provider.get());
              } catch (RuntimeException ex) {
                plugin.getLogger().warning("岗位存储操作失败: " + ex);
                if (plugin.isEnabled()) {
                  Bukkit.getScheduler()
                      .runTask(
                          plugin,
                          () ->
                              sender.sendMessage(plugin.getLocaleManager().component(failureKey)));
                }
                return;
              }
              if (plugin.isEnabled()) {
                Bukkit.getScheduler().runTask(plugin, () -> reply.accept(result));
              }
            });
  }
}
