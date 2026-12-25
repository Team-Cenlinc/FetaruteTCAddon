package org.fetarute.fetaruteTCAddon.passport;

import java.util.Arrays;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.fetarute.fetaruteTCAddon.utils.BookLayout;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.fetarute.fetaruteTCAddon.utils.PackModel;

/** 可转交的旅行护照。实体成书仅有使用说明，任何时候都不往背包、讲台或掉落物写入个人资料。 */
final class PassportItem {
  private final NamespacedKey marker;

  PassportItem(Plugin plugin) {
    marker = new NamespacedKey(plugin, "travel_passport");
  }

  /** 只看专用标记，铁砧改名、操作许可证和其他成书不会误触发。 */
  boolean matches(ItemStack item) {
    return item != null
        && item.getType() == Material.WRITTEN_BOOK
        && item.getPersistentDataContainer().has(marker, PersistentDataType.BYTE);
  }

  boolean heldBy(Player player) {
    var inventory = player.getInventory();
    return matches(inventory.getItemInMainHand()) || matches(inventory.getItemInOffHand());
  }

  /** 已有一本时不重复发放。背包满时不替换玩家物品，也不在地上生成掉落物。 */
  void issue(Player player, LocaleManager locale) {
    var inventory = player.getInventory();
    if (Arrays.stream(inventory.getContents()).anyMatch(this::matches)) {
      player.sendMessage(locale.component("passport.book.already"));
      return;
    }
    int slot = inventory.firstEmpty();
    if (slot < 0) {
      player.sendMessage(locale.component("passport.book.full"));
      return;
    }
    ItemStack item = new ItemStack(Material.WRITTEN_BOOK);
    BookMeta meta = (BookMeta) item.getItemMeta();
    meta.title(locale.component("passport.book.title"));
    meta.author(locale.component("passport.book.author"));
    meta.displayName(locale.component("passport.summary"));
    meta.lore(List.of(locale.component("passport.book.lore")));
    meta.setGeneration(BookMeta.Generation.TATTERED);
    BookLayout.readingPages(locale.component("passport.book.notice"))
        .forEach(pageContent -> meta.addPages(pageContent));
    meta.getPersistentDataContainer().set(marker, PersistentDataType.BYTE, (byte) 1);
    PackModel.mark(meta, "passport");
    if (!item.setItemMeta(meta)) {
      throw new IllegalStateException("无法为旅行护照设置物品元数据");
    }
    inventory.setItem(slot, item);
    player.sendMessage(locale.component("passport.book.issued"));
  }
}
