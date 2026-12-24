package org.fetarute.fetaruteTCAddon.dispatcher.graph.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.dispatcher.cbtc.SectionDiagnostics;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interaction.NodeClickRepeats;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 一次挥手可能来方块和空气两条事件：调试棒选点不能被连发带偏。 */
class GraphDebugStickRepeatTest {

  private static final NodeId EAST_NODE = NodeId.of("OP:S:EAST:1");
  private static final NodeId WEST_NODE = NodeId.of("OP:S:WEST:1");

  private final World world = mock(World.class);
  private final Player player = mock(Player.class);
  private final Map<NamespacedKey, Object> playerData = new HashMap<>();
  private final AtomicLong now = new AtomicLong(1_000L);
  private final SectionDiagnostics diagnostics = mock(SectionDiagnostics.class);
  private GraphDebugStickListener listener;
  private int firstSelections;

  @BeforeEach
  void setUp() {
    UUID worldId = UUID.randomUUID();
    when(world.getUID()).thenReturn(worldId);
    when(world.getBlockAt(anyInt(), anyInt(), anyInt()))
        .thenAnswer(
            call -> {
              Block block = mock(Block.class);
              when(block.getLocation())
                  .thenReturn(
                      new Location(
                          world,
                          call.<Integer>getArgument(0),
                          call.<Integer>getArgument(1),
                          call.<Integer>getArgument(2)));
              return block;
            });
    SignNodeRegistry registry = new SignNodeRegistry();
    registry.put(worldId, "world", 2, 64, 0, station(EAST_NODE));
    registry.put(worldId, "world", -3, 64, 0, station(WEST_NODE));

    PersistentDataContainer data = mock(PersistentDataContainer.class);
    when(data.get(any(NamespacedKey.class), eq(PersistentDataType.STRING)))
        .thenAnswer(call -> playerData.get(call.getArgument(0)));
    doAnswer(call -> playerData.put(call.getArgument(0), call.getArgument(2)))
        .when(data)
        .set(any(NamespacedKey.class), eq(PersistentDataType.STRING), anyString());
    doAnswer(call -> playerData.remove(call.getArgument(0)))
        .when(data)
        .remove(any(NamespacedKey.class));
    when(player.getPersistentDataContainer()).thenReturn(data);
    when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    when(player.getWorld()).thenReturn(world);
    when(player.hasPermission("fetarute.graph.query")).thenReturn(true);

    ItemStack stick = mock(ItemStack.class);
    when(stick.getType()).thenReturn(Material.STICK);
    ItemMeta meta = mock(ItemMeta.class);
    when(stick.getItemMeta()).thenReturn(meta);
    PersistentDataContainer stickData = mock(PersistentDataContainer.class);
    when(meta.getPersistentDataContainer()).thenReturn(stickData);
    when(stickData.has(any(NamespacedKey.class), eq(PersistentDataType.BYTE))).thenReturn(true);
    PlayerInventory inventory = mock(PlayerInventory.class);
    when(player.getInventory()).thenReturn(inventory);
    when(inventory.getItemInMainHand()).thenReturn(stick);

    FetaruteTCAddon plugin = mock(FetaruteTCAddon.class);
    when(plugin.getSectionDiagnostics()).thenReturn(Optional.of(diagnostics));
    when(plugin.namespace()).thenReturn("fetarutetcaddon");
    LocaleManager locale = mock(LocaleManager.class);
    when(locale.component(anyString())).thenReturn(Component.empty());
    when(locale.component(anyString(), anyMap()))
        .thenAnswer(
            call -> {
              if ("command.graph.debugstick.select.first".equals(call.getArgument(0))) {
                firstSelections++;
              }
              return Component.empty();
            });
    listener =
        new GraphDebugStickListener(
            plugin,
            registry,
            mock(RailGraphService.class),
            locale,
            new NodeClickRepeats(now::get),
            message -> {});
  }

  private static SignNodeDefinition station(NodeId node) {
    return new SignNodeDefinition(node, NodeType.STATION, Optional.empty(), Optional.empty());
  }

  private void lookEast() {
    when(player.getEyeLocation()).thenReturn(new Location(world, 0.5, 64.5, 0.5, -90f, 0f));
  }

  private void lookWest() {
    when(player.getEyeLocation()).thenReturn(new Location(world, 0.5, 64.5, 0.5, 90f, 0f));
  }

  private PlayerInteractEvent event(Action action, Block clicked) {
    PlayerInteractEvent event = mock(PlayerInteractEvent.class);
    when(event.getAction()).thenReturn(action);
    when(event.getHand()).thenReturn(EquipmentSlot.HAND);
    when(event.getPlayer()).thenReturn(player);
    when(event.getClickedBlock()).thenReturn(clicked);
    when(event.useInteractedBlock()).thenReturn(Event.Result.DEFAULT);
    return event;
  }

  private PlayerInteractEvent air() {
    return event(Action.LEFT_CLICK_AIR, null);
  }

  /** 选点的那次方块事件后紧跟一条空气事件，不能把同一个点当成第二个点。 */
  @Test
  void aRepeatRightAfterSelectingKeepsTheSelection() {
    lookEast();
    Block ground = mock(Block.class);
    when(ground.getX()).thenReturn(9);
    when(ground.getY()).thenReturn(64);
    when(ground.getZ()).thenReturn(0);

    listener.onLeftClick(event(Action.LEFT_CLICK_BLOCK, ground));
    listener.onLeftClick(event(Action.LEFT_CLICK_BLOCK, ground));

    assertEquals(1, firstSelections);
    assertEquals(2, playerData.size(), "还选着第一个点（节点与世界）");
  }

  /** 选完第二个点后紧跟一条空气事件，不能把终点又选成新的起点。 */
  @Test
  void aRepeatRightAfterTheSecondPointDoesNotStartANewSelection() {
    lookEast();
    listener.onLeftClick(air());
    now.addAndGet(1_000L);
    lookWest();
    listener.onLeftClick(air());
    assertTrue(playerData.isEmpty(), "两个点都选好，选择清空");

    listener.onLeftClick(air());

    assertTrue(playerData.isEmpty());
    assertEquals(1, firstSelections);
    verify(diagnostics).select(player, EAST_NODE, WEST_NODE);
    verifyNoMoreInteractions(diagnostics);
  }

  /** 隔了一阵再点，才是新的一次选点。 */
  @Test
  void clickingAgainLaterStartsANewSelection() {
    lookEast();
    listener.onLeftClick(air());
    now.addAndGet(1_000L);
    lookWest();
    listener.onLeftClick(air());
    now.addAndGet(1_000L);

    listener.onLeftClick(air());

    assertEquals(2, firstSelections);
  }
}
