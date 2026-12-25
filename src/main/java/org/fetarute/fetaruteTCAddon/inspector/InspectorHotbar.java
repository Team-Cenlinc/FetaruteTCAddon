package org.fetarute.fetaruteTCAddon.inspector;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;
import org.fetarute.fetaruteTCAddon.drive.inventory.ClientClock;
import org.fetarute.fetaruteTCAddon.drive.inventory.CrewHotbar;
import org.fetarute.fetaruteTCAddon.drive.inventory.HotbarRewriter;
import org.fetarute.fetaruteTCAddon.drive.inventory.InputSignal;
import org.fetarute.fetaruteTCAddon.drive.inventory.UseClicks;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.fetarute.fetaruteTCAddon.utils.PackModel;

/**
 * 列检员的快捷栏：在岗时发往客户端的快捷栏换成作业按钮，背包本身不动（与车掌、站长同一套数据包层改写）。F 开菜单。
 *
 * <p>贴图键为 {@code
 * fetarute:inspector/<键>}；没装材质包时检车锤显示铁镐，另两格按染料颜色区分。其余几格空着，空手可以开门。检车锤与处理是按住的动作，每个右键包都报上去；防护是按一下的动作，按住时的重发不算再按。改写规则在主线程换、在网络线程读。
 */
final class InspectorHotbar implements CrewHotbar {

  /** 快捷栏上的按钮。 */
  enum Button {
    HAMMER(0),
    TREAT(1),
    PROTECT(2);

    private final int slot;

    Button(int slot) {
      this.slot = slot;
    }

    int slot() {
      return slot;
    }

    static Optional<Button> fromSlot(int slot) {
      for (Button button : values()) {
        if (button.slot == slot) {
          return Optional.of(button);
        }
      }
      return Optional.empty();
    }
  }

  /** 主线程上处理一个右键包。 */
  @FunctionalInterface
  interface Pressed {

    /**
     * @param player 玩家
     * @param button 选中的按钮
     * @param entityId 点到的实体编号；没点到实体时为 -1
     * @param fresh 这是新按下（不是按住时的重发）
     * @param at 收到这个包时客户端时钟的读数（毫秒）
     */
    void accept(Player player, Button button, int entityId, boolean fresh, long at);
  }

  private record Installed(
      InspectorDisplay.View view, List<ItemStack> items, HotbarRewriter<ItemStack> rewriter) {}

  /** 两个右键包相隔超过这么久算新按下（按住时客户端每 4 tick 重发）。 */
  private static final long FRESH_PRESS_GAP_MILLIS = 8L * ClientClock.MILLIS_PER_TICK;

  private final Plugin plugin;
  private final Supplier<LocaleManager> locale;
  private final Pressed pressed;
  private final Consumer<Player> openMenu;
  private final ToLongFunction<UUID> clock;
  private final Map<UUID, Installed> installed = new ConcurrentHashMap<>();
  private final Map<UUID, Long> lastUseMillis = new ConcurrentHashMap<>();
  private final Map<UUID, Integer> menus = new ConcurrentHashMap<>();
  private final Map<UUID, Integer> usedEntity = new ConcurrentHashMap<>();

  InspectorHotbar(
      Plugin plugin,
      Supplier<LocaleManager> locale,
      Pressed pressed,
      Consumer<Player> openMenu,
      ToLongFunction<UUID> clock) {
    this.plugin = plugin;
    this.locale = locale;
    this.pressed = pressed;
    this.openMenu = openMenu;
    this.clock = clock;
  }

  /** 记下菜单开着（上半部分的格数）或已关（0）：菜单按钮的点击才放行到服务器。 */
  void setMenuOpen(UUID player, int topSize) {
    if (topSize > 0) {
      menus.put(player, topSize);
    } else {
      menus.remove(player);
    }
  }

  /** 按此刻的样子装上或换掉快捷栏（主线程）；样子没变时不动。 */
  void show(Player player, InspectorDisplay.View view) {
    Installed current = installed.get(player.getUniqueId());
    if (current != null && current.view().equals(view)) {
      return;
    }
    LocaleManager manager = locale.get();
    if (manager == null) {
      return;
    }
    List<ItemStack> items = build(manager, view);
    UUID id = player.getUniqueId();
    // 菜单下半部分也有九格快捷栏。窗口高度在开关菜单时变化，不能在安装时固定为零。
    installed.put(
        id, new Installed(view, items, new HotbarRewriter<>(items, () -> menuTopSize(id))));
    player.updateInventory();
  }

  /** 让看得见这名列检员的玩家看到他手里选中的那一格，而不是他背包里的真实物品。 */
  void showHand(Player player) {
    Installed current = installed.get(player.getUniqueId());
    if (current != null) {
      showHand(player, current.items().get(player.getInventory().getHeldItemSlot()));
    }
  }

  private static void showHand(Player player, ItemStack item) {
    for (Player viewer : player.getTrackedBy()) {
      viewer.sendEquipmentChange(player, EquipmentSlot.HAND, item);
    }
  }

  /** 撤下快捷栏，换回玩家自己的物品（主线程）。 */
  void remove(Player player) {
    UUID id = player.getUniqueId();
    if (installed.remove(id) != null) {
      player.updateInventory();
      showHand(player, player.getInventory().getItemInMainHand());
    }
    lastUseMillis.remove(id);
    menus.remove(id);
    usedEntity.remove(id);
  }

  /** 撤下全部（插件停用）。 */
  void removeAll() {
    for (UUID id : List.copyOf(installed.keySet())) {
      Player online = Bukkit.getPlayer(id);
      if (online != null) {
        remove(online);
      } else {
        installed.remove(id);
      }
    }
  }

  @Override
  public boolean isOnDuty(UUID playerId) {
    return playerId != null && installed.containsKey(playerId);
  }

  @Override
  public Optional<HotbarRewriter<ItemStack>> rewriterFor(UUID playerId) {
    return Optional.ofNullable(playerId).map(installed::get).map(Installed::rewriter);
  }

  @Override
  public int menuTopSize(UUID playerId) {
    return playerId == null ? 0 : menus.getOrDefault(playerId, 0);
  }

  @Override
  public boolean allowsBlockUse(int heldSlot) {
    return Button.fromSlot(heldSlot).isEmpty();
  }

  @Override
  public void onUseEntity(Player player, int entityId) {
    usedEntity.put(player.getUniqueId(), entityId);
  }

  @Override
  public void onInput(Player player, InputSignal signal) {
    UUID id = player.getUniqueId();
    switch (signal) {
      case SWAP_HANDS -> Bukkit.getScheduler().runTask(plugin, () -> openMenu.accept(player));
      case USE, USE_ON_BLOCK, USE_ENTITY -> {
        // 时刻在收到数据包时按客户端时钟读：网络抖动不把按住读成两次按下
        long now = clock.applyAsLong(id);
        Long previous = lastUseMillis.put(id, now);
        boolean fresh = UseClicks.fresh(previous, now, FRESH_PRESS_GAP_MILLIS);
        Integer taken = signal == InputSignal.USE_ENTITY ? usedEntity.remove(id) : null;
        int entityId = taken == null ? -1 : taken;
        // 选中的是哪一格留到主线程上看：切换快捷栏的数据包那时已经处理过
        Bukkit.getScheduler()
            .runTask(
                plugin,
                () ->
                    Button.fromSlot(player.getInventory().getHeldItemSlot())
                        .ifPresent(button -> pressed.accept(player, button, entityId, fresh, now)));
      }
      case RELEASE_USE -> lastUseMillis.remove(id);
      default -> Bukkit.getScheduler().runTask(plugin, player::updateInventory);
    }
  }

  /** 按快捷栏槽位顺序构建九格。 */
  static List<ItemStack> build(LocaleManager locale, InspectorDisplay.View view) {
    List<ItemStack> items = new ArrayList<>(9);
    for (int slot = 0; slot < 9; slot++) {
      items.add(
          Button.fromSlot(slot)
              .map(button -> build(locale, button, view))
              .orElseGet(() -> new ItemStack(Material.AIR)));
    }
    return items;
  }

  private static ItemStack build(LocaleManager locale, Button button, InspectorDisplay.View view) {
    ItemStack stack = new ItemStack(materialOf(button, view));
    ItemMeta meta = stack.getItemMeta();
    String name = button.name().toLowerCase(Locale.ROOT);
    meta.displayName(
        locale
            .component("inspector.button." + name + (lit(button, view) ? "-on" : ""))
            .decoration(TextDecoration.ITALIC, false));
    meta.lore(
        List.of(
            locale
                .component("inspector.button.hint." + name)
                .decoration(TextDecoration.ITALIC, false)));
    PackModel.mark(meta, modelKey(button, view));
    if (lit(button, view)) {
      meta.setEnchantmentGlintOverride(true);
    }
    if (!stack.setItemMeta(meta)) {
      throw new IllegalStateException("无法为列检按钮 " + button + " 设置物品元数据");
    }
    return stack;
  }

  /** 贴图键（{@code fetarute:} 之后的部分）。 */
  static String modelKey(Button button, InspectorDisplay.View view) {
    String base = "inspector/" + button.name().toLowerCase(Locale.ROOT);
    return lit(button, view) ? base + "_on" : base;
  }

  /** 这一格此刻亮着：只有防护。按住动作的进度写在 Boss 栏，换物品会让手里的物品抖一下。 */
  static boolean lit(Button button, InspectorDisplay.View view) {
    return button == Button.PROTECT && view.protecting();
  }

  /** 没装材质包时的物品。 */
  static Material materialOf(Button button, InspectorDisplay.View view) {
    return switch (button) {
      case HAMMER -> Material.IRON_PICKAXE;
      case TREAT -> Material.GREEN_DYE;
      case PROTECT -> view.protecting() ? Material.CYAN_DYE : Material.LIGHT_BLUE_DYE;
    };
  }
}
