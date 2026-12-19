package org.fetarute.fetaruteTCAddon.inspector;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.fetarute.fetaruteTCAddon.drive.inventory.CrewMenuHolder;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.fetarute.fetaruteTCAddon.utils.PackModel;

/**
 * 列检员菜单（F，三排 27 格）：呼叫信号员、本班情况、下岗（点两次）、试听三种敲击声。
 *
 * <p>贴图：呼叫沿用站长的 {@code station/call}，下岗沿用驾驶台的“结束驾驶”（{@code panel/end · end_confirm}），试听是 {@code
 * inspector/listen_<声音>}。
 */
final class InspectorMenu {

  static final int SIZE = 27;

  /** 菜单上的按钮。 */
  enum Action {
    CALL(2),
    INFO(4),
    OFF(8),
    LISTEN_NORMAL(20),
    LISTEN_LOOSE(22),
    LISTEN_DAMAGED(24);

    private final int slot;

    Action(int slot) {
      this.slot = slot;
    }

    int slot() {
      return slot;
    }

    static Optional<Action> at(int slot) {
      for (Action action : values()) {
        if (action.slot == slot) {
          return Optional.of(action);
        }
      }
      return Optional.empty();
    }
  }

  private static final class Holder implements CrewMenuHolder {
    private final BiConsumer<Player, Integer> clicked;
    private final Consumer<Player> closed;
    private Inventory inventory;

    Holder(BiConsumer<Player, Integer> clicked, Consumer<Player> closed) {
      this.clicked = clicked;
      this.closed = closed;
    }

    @Override
    public void onMenuClick(Player player, int slot) {
      clicked.accept(player, slot);
    }

    @Override
    public void onMenuClosed(Player player) {
      closed.accept(player);
    }

    @Override
    public Inventory getInventory() {
      return inventory;
    }
  }

  private InspectorMenu() {}

  /** 新建菜单窗口。 */
  static Inventory create(
      LocaleManager locale,
      InspectorDisplay.Snapshot snapshot,
      boolean offConfirm,
      BiConsumer<Player, Integer> clicked,
      Consumer<Player> closed) {
    Holder holder = new Holder(clicked, closed);
    Inventory inventory =
        Bukkit.createInventory(holder, SIZE, locale.component("inspector.menu.title"));
    holder.inventory = inventory;
    render(inventory, locale, snapshot, offConfirm);
    return inventory;
  }

  /** 按此刻的样子刷新按钮。 */
  static void render(
      Inventory inventory,
      LocaleManager locale,
      InspectorDisplay.Snapshot snapshot,
      boolean offConfirm) {
    inventory.setItem(
        Action.CALL.slot(),
        item(
            locale,
            Material.LIGHT_BLUE_DYE,
            "station/call",
            "inspector.menu.call",
            "inspector.menu.hint.call",
            Map.of(),
            false));
    inventory.setItem(
        Action.INFO.slot(),
        item(
            locale,
            Material.BOOK,
            null,
            "inspector.menu.info",
            "inspector.menu.hint.info",
            Map.of(
                "depot", snapshot.depot(),
                "trains", String.valueOf(snapshot.trains()),
                "points", String.valueOf(snapshot.points()),
                "grade", snapshot.grade()),
            false));
    inventory.setItem(
        Action.OFF.slot(),
        item(
            locale,
            offConfirm ? Material.RED_DYE : Material.LIGHT_GRAY_DYE,
            offConfirm ? "drive/panel/end_confirm" : "drive/panel/end",
            offConfirm ? "inspector.menu.off-confirm" : "inspector.menu.off",
            "inspector.menu.hint.off",
            Map.of(),
            offConfirm));
    listen(inventory, locale, Action.LISTEN_NORMAL, KnockSound.NORMAL, Material.LIME_DYE);
    listen(inventory, locale, Action.LISTEN_LOOSE, KnockSound.LOOSE, Material.YELLOW_DYE);
    listen(inventory, locale, Action.LISTEN_DAMAGED, KnockSound.DAMAGED, Material.RED_DYE);
  }

  private static void listen(
      Inventory inventory, LocaleManager locale, Action action, KnockSound sound, Material icon) {
    inventory.setItem(
        action.slot(),
        item(
            locale,
            icon,
            "inspector/listen_" + sound.key(),
            "inspector.menu.listen." + sound.key(),
            "inspector.menu.hint.listen." + sound.key(),
            Map.of(),
            false));
  }

  private static ItemStack item(
      LocaleManager locale,
      Material material,
      String model,
      String nameKey,
      String hintKey,
      Map<String, String> values,
      boolean glint) {
    ItemStack stack = new ItemStack(material);
    ItemMeta meta = stack.getItemMeta();
    meta.displayName(locale.component(nameKey, values).decoration(TextDecoration.ITALIC, false));
    meta.lore(List.of(locale.component(hintKey, values).decoration(TextDecoration.ITALIC, false)));
    if (model != null) {
      PackModel.mark(meta, model);
    }
    if (glint) {
      meta.setEnchantmentGlintOverride(true);
    }
    if (!stack.setItemMeta(meta)) {
      throw new IllegalStateException("无法为列检菜单按钮 " + nameKey + " 设置物品元数据");
    }
    return stack;
  }
}
