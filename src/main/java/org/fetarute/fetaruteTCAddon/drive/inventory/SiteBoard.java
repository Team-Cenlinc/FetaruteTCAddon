package org.fetarute.fetaruteTCAddon.drive.inventory;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;

/** 站长与列检员共用的只读任务板。每个窗口绑定创建它的监听器，避免跨岗位响应点击。 */
public final class SiteBoard implements Listener {
  private static final int SIZE = 54;

  /** 一处作业地点，点击时重新检查玩家位置和权限。 */
  public record Entry(boolean staffed, Map<String, String> values, Consumer<Player> start) {
    public Entry {
      values = Map.copyOf(values);
    }
  }

  private static final class Holder implements InventoryHolder {
    private final SiteBoard owner;
    private final List<Entry> entries;
    private Inventory inventory;

    Holder(SiteBoard owner, List<Entry> entries) {
      this.owner = owner;
      this.entries = List.copyOf(entries);
    }

    @Override
    public Inventory getInventory() {
      return inventory;
    }
  }

  private final String prefix;

  /**
   * @param prefix 岗位语言文件中任务板的键前缀
   */
  public SiteBoard(String prefix) {
    this.prefix = prefix;
  }

  /** 仅在打开窗口时生成物品，按已有排序显示前六行。 */
  public void open(Player player, LocaleManager locale, List<Entry> all) {
    Holder holder = new Holder(this, all.subList(0, Math.min(SIZE, all.size())));
    Inventory inventory = Bukkit.createInventory(holder, SIZE, locale.component(prefix + ".title"));
    holder.inventory = inventory;
    for (int slot = 0; slot < holder.entries.size(); slot++) {
      inventory.setItem(slot, item(locale, holder.entries.get(slot)));
    }
    player.openInventory(inventory);
  }

  private ItemStack item(LocaleManager locale, Entry entry) {
    Map<String, String> values = entry.values();
    ItemStack stack = new ItemStack(entry.staffed() ? Material.LIME_DYE : Material.GRAY_DYE);
    ItemMeta meta = stack.getItemMeta();
    meta.displayName(
        locale.component(prefix + ".station", values).decoration(TextDecoration.ITALIC, false));
    meta.lore(
        List.of(
            locale.component(prefix + ".detail", values).decoration(TextDecoration.ITALIC, false),
            locale.component(prefix + ".hint", values).decoration(TextDecoration.ITALIC, false)));
    if (!stack.setItemMeta(meta)) {
      throw new IllegalStateException("无法为岗位任务板设置物品元数据");
    }
    return stack;
  }

  @EventHandler(priority = EventPriority.LOWEST)
  public void onClick(InventoryClickEvent event) {
    if (!(event.getView().getTopInventory().getHolder() instanceof Holder holder)) {
      return;
    }
    event.setCancelled(true);
    if (holder.owner != this) {
      return;
    }
    if (event.getWhoClicked() instanceof Player player
        && event.getClickedInventory() == event.getView().getTopInventory()
        && event.getClick() == ClickType.LEFT
        && event.getSlot() < holder.entries.size()) {
      player.closeInventory();
      holder.entries.get(event.getSlot()).start().accept(player);
    }
  }

  @EventHandler(priority = EventPriority.LOWEST)
  public void onDrag(InventoryDragEvent event) {
    if (event.getView().getTopInventory().getHolder() instanceof Holder) {
      event.setCancelled(true);
    }
  }
}
