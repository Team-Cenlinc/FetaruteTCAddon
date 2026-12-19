package org.fetarute.fetaruteTCAddon.dispatcher.graph.debug;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.junit.jupiter.api.Test;

/** 调试棒预览只向有查询权限的操作者发粒子，无需访问现场轨道或安排定时任务。 */
class GraphDebugStickAutoBlockTest {
  private final Player player = mock(Player.class);
  private final RailGraphService service = mock(RailGraphService.class);
  private final PlayerInteractEvent event = mock(PlayerInteractEvent.class);

  @Test
  void previewDrawsTheAnchorBlockOnlyForTheOperator() {
    GraphDebugStickListener listener = listener();
    when(player.hasPermission("fetarute.graph.query")).thenReturn(true);
    World world = mock(World.class);
    UUID worldId = UUID.randomUUID();
    when(world.getUID()).thenReturn(worldId);
    when(player.getWorld()).thenReturn(world);
    when(player.getLocation()).thenReturn(new Location(world, 10, 64, 0));
    NodeId auto = NodeId.of("AUTO:world:10:64:0");
    var node =
        new SignRailNode(
            auto, NodeType.AUTO_BLOCK, new Vector(10, 64, 0), Optional.empty(), Optional.empty());
    when(service.getSnapshot(worldId))
        .thenReturn(
            Optional.of(
                new RailGraphService.RailGraphSnapshot(
                    new SimpleRailGraph(Map.of(auto, node), Map.of(), Set.of()), Instant.EPOCH)));

    listener.onPreviewAutoBlocks(event);

    verify(event).setCancelled(true);
    verify(player, times(8))
        .spawnParticle(
            eq(Particle.DUST),
            anyDouble(),
            anyDouble(),
            anyDouble(),
            eq(1),
            eq(0.0),
            eq(0.0),
            eq(0.0),
            eq(0.0),
            any(Particle.DustOptions.class));
    verify(world, never()).getBlockAt(any(int.class), any(int.class), any(int.class));
  }

  @Test
  void carryingTheStickDoesNotGrantQueryPermission() {
    GraphDebugStickListener listener = listener();

    listener.onPreviewAutoBlocks(event);

    verify(service, never()).getSnapshot(any(UUID.class));
    verify(event, never()).setCancelled(true);
  }

  private GraphDebugStickListener listener() {
    FetaruteTCAddon plugin = mock(FetaruteTCAddon.class);
    when(plugin.namespace()).thenReturn("fetarutetcaddon");
    LocaleManager locale = mock(LocaleManager.class);
    when(locale.component(anyString(), anyMap())).thenReturn(Component.empty());
    when(locale.component(anyString())).thenReturn(Component.empty());
    when(locale.enumText(anyString(), any())).thenReturn("状态");
    ItemStack stick = mock(ItemStack.class);
    when(stick.getType()).thenReturn(Material.STICK);
    ItemMeta meta = mock(ItemMeta.class);
    when(stick.getItemMeta()).thenReturn(meta);
    PersistentDataContainer data = mock(PersistentDataContainer.class);
    when(meta.getPersistentDataContainer()).thenReturn(data);
    when(data.has(any(NamespacedKey.class), eq(PersistentDataType.BYTE))).thenReturn(true);
    PlayerInventory inventory = mock(PlayerInventory.class);
    when(player.getInventory()).thenReturn(inventory);
    when(inventory.getItemInMainHand()).thenReturn(stick);
    when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    when(player.isSneaking()).thenReturn(true);
    when(event.getPlayer()).thenReturn(player);
    when(event.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
    when(event.getHand()).thenReturn(EquipmentSlot.HAND);
    return new GraphDebugStickListener(
        plugin, mock(SignNodeRegistry.class), service, locale, message -> {});
  }
}
