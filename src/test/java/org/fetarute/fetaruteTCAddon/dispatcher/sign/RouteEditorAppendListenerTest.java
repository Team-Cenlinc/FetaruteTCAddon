package org.fetarute.fetaruteTCAddon.dispatcher.sign;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/** 按住右键连发时，同一节点只追加一次。 */
class RouteEditorAppendListenerTest {

  @Test
  void lastLineMatchIsTreatedAsAlreadyAppended() {
    assertTrue(RouteEditorAppendListener.endsWithLine(List.of("A\nB"), "B"));
  }

  @Test
  void otherPositionsDoNotCount() {
    assertFalse(RouteEditorAppendListener.endsWithLine(List.of("A\nB"), "A"));
    assertFalse(RouteEditorAppendListener.endsWithLine(List.of(), "A"));
    assertFalse(RouteEditorAppendListener.endsWithLine(List.of(""), "A"));
  }

  /** 隔了一阵再点要提示，紧跟着的连发不提示。 */
  @Test
  void onlyARepeatAfterAPauseIsDeliberate() {
    assertTrue(RouteEditorAppendListener.isDeliberateRepeat(null, 1_000L));
    assertTrue(RouteEditorAppendListener.isDeliberateRepeat(1_000L, 2_000L));
    assertFalse(RouteEditorAppendListener.isDeliberateRepeat(1_000L, 1_200L));
  }

  /** 新起一页后最后一页可能还是空的，要看到前一页的末行。 */
  @Test
  void blankTailAndEmptyLastPageAreSkipped() {
    assertTrue(RouteEditorAppendListener.endsWithLine(List.of("A\nB\n  \n"), "B"));
    assertTrue(RouteEditorAppendListener.endsWithLine(List.of("A\nB", ""), "B"));
  }

  /** 一次按键收到好几个对空气的右键事件：悬空的 TCC 节点只追加一次，也只提示一次。 */
  @Test
  void repeatedAirClicksOnAFloatingNodeAppendOnce() {
    Scene scene = new Scene();

    scene.listener.onRightClickSignOrRail(scene.airClick());
    scene.listener.onRightClickSignOrRail(scene.airClick());
    scene.listener.onRightClickSignOrRail(scene.airClick());

    assertEquals(List.of("SURN:S:LOR:1"), scene.pages());
    verify(scene.item, times(1)).setItemMeta(any());
    verify(scene.player, times(1)).sendMessage(any(Component.class));
  }

  /** 准星上没有节点：不写书，也不提示。 */
  @Test
  void aClickWithNoNodeOnTheSightLineDoesNothing() {
    Scene scene = new Scene();
    scene.eye(new Location(scene.world, 0.5, 64.5, 0.5, 90.0f, 0.0f));

    scene.listener.onRightClickSignOrRail(scene.airClick());

    assertTrue(scene.pages().isEmpty());
    verify(scene.item, never()).setItemMeta(any());
    verify(scene.player, never()).sendMessage(any(Component.class));
  }

  /** 玩家朝东站着，东边三格悬着一个 TCC 节点，手里是运行图编辑书。 */
  private static final class Scene {
    final World world = mock(World.class);
    final Player player = mock(Player.class, Mockito.RETURNS_DEEP_STUBS);
    final ItemStack item = mock(ItemStack.class);
    final List<Component> pages = new ArrayList<>();
    final RouteEditorAppendListener listener;

    Scene() {
      UUID worldId = UUID.randomUUID();
      when(world.getUID()).thenReturn(worldId);
      when(world.getName()).thenReturn("world");
      Block air = mock(Block.class);
      Block rail = mock(Block.class);
      when(rail.getWorld()).thenReturn(world);
      Location railLocation = new Location(world, 3, 64, 0);
      when(rail.getLocation()).thenReturn(railLocation);
      when(rail.getX()).thenReturn(3);
      when(rail.getY()).thenReturn(64);
      when(rail.getZ()).thenReturn(0);
      when(air.getWorld()).thenReturn(world);
      when(air.getLocation()).thenReturn(new Location(world, 0, 0, 0));
      when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenReturn(air);
      when(world.getBlockAt(3, 64, 0)).thenReturn(rail);

      SignNodeRegistry registry = new SignNodeRegistry();
      registry.put(
          rail,
          new SignNodeDefinition(
              NodeId.of("SURN:S:LOR:1"), NodeType.STATION, Optional.empty(), Optional.empty()));

      FetaruteTCAddon plugin = mock(FetaruteTCAddon.class, Mockito.RETURNS_DEEP_STUBS);
      when(plugin.namespace()).thenReturn("fetarutetcaddon");
      LocaleManager locale = mock(LocaleManager.class);
      when(locale.component(anyString())).thenReturn(Component.text("type"));
      when(locale.component(anyString(), anyMap())).thenReturn(Component.text("message"));

      BookMeta meta = mock(BookMeta.class);
      when(meta.pages()).thenAnswer(ignored -> List.copyOf(pages));
      doAnswer(
              invocation -> {
                List<Component> written = invocation.getArgument(0);
                pages.clear();
                pages.addAll(written);
                return meta;
              })
          .when(meta)
          .pages(Mockito.<List<Component>>any());
      PersistentDataContainer data = mock(PersistentDataContainer.class);
      when(data.has(any(), Mockito.eq(PersistentDataType.BYTE))).thenReturn(true);
      when(meta.getPersistentDataContainer()).thenReturn(data);
      when(item.getType()).thenReturn(Material.WRITABLE_BOOK);
      when(item.getItemMeta()).thenReturn(meta);

      when(player.getInventory().getItemInMainHand()).thenReturn(item);
      when(player.rayTraceBlocks(6.0)).thenReturn(null);
      when(player.getUniqueId()).thenReturn(UUID.randomUUID());
      when(player.getName()).thenReturn("tester");
      eye(new Location(world, 0.5, 64.5, 0.5, -90.0f, 0.0f));
      listener = new RouteEditorAppendListener(plugin, registry, locale, ignored -> {});
    }

    void eye(Location eye) {
      when(player.getEyeLocation()).thenReturn(eye);
    }

    PlayerInteractEvent airClick() {
      PlayerInteractEvent event = mock(PlayerInteractEvent.class);
      when(event.getAction()).thenReturn(Action.RIGHT_CLICK_AIR);
      when(event.getHand()).thenReturn(EquipmentSlot.HAND);
      when(event.getPlayer()).thenReturn(player);
      return event;
    }

    List<String> pages() {
      return pages.stream().map(PlainTextComponentSerializer.plainText()::serialize).toList();
    }
  }
}
