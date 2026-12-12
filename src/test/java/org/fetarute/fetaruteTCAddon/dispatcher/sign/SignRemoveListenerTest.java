package org.fetarute.fetaruteTCAddon.dispatcher.sign;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.SignActionHeader;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Sign;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.WallSign;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

class SignRemoveListenerTest {

  private static final NodeId WAYPOINT = NodeId.of("SURN:PTK:GPT:1:00");

  @Test
  void doesNotRemoveRegistryWhenBreakCancelled() {
    SignNodeRegistry registry = new SignNodeRegistry();
    LocaleManager locale = mock(LocaleManager.class);
    SignRemoveListener listener = new SignRemoveListener(registry, locale, message -> {});
    Block block = mockBlock();

    registry.put(block, waypoint());

    BlockBreakEvent event = mock(BlockBreakEvent.class);
    when(event.isCancelled()).thenReturn(true);
    when(event.getBlock()).thenReturn(block);

    listener.onBlockBreak(event);

    assertTrue(registry.get(block).isPresent());
    verify(locale, never()).component(eq("sign.removed"), anyMap());
  }

  @Test
  void removesRegistryAndNotifiesPlayerWhenBreakAllowed() {
    SignNodeRegistry registry = new SignNodeRegistry();
    LocaleManager locale = mock(LocaleManager.class);
    SignRemoveListener listener = new SignRemoveListener(registry, locale, message -> {});
    Block block = mockBlock();

    registry.put(block, waypoint());

    Player player = mock(Player.class);
    BlockBreakEvent event = mock(BlockBreakEvent.class);
    when(event.isCancelled()).thenReturn(false);
    when(event.getBlock()).thenReturn(block);
    when(event.getPlayer()).thenReturn(player);
    when(locale.component(eq("sign.type.waypoint"))).thenReturn(Component.text("区间点"));
    when(locale.component(eq("sign.removed"), anyMap())).thenReturn(Component.text("removed"));

    try (MockedStatic<NodeSignRailLookup> lookup = mockStatic(NodeSignRailLookup.class)) {
      lookup.when(() -> NodeSignRailLookup.virtualSignOnRail(block, WAYPOINT)).thenReturn(false);

      listener.onBlockBreak(event);
    }

    assertTrue(registry.get(block).isEmpty());
    verify(player).sendMessage(Component.text("removed"));
  }

  @Test
  void removesAttachedNodeSignWhenSupportBlockBroken() {
    SignNodeRegistry registry = new SignNodeRegistry();
    LocaleManager locale = mock(LocaleManager.class);
    SignRemoveListener listener = new SignRemoveListener(registry, locale, message -> {});

    World world = mockWorld();
    Block supportBlock = mockBlockAt(world, 0, 64, 0);
    Block signBlock = mockBlockAt(world, 1, 64, 0);

    // supportBlock 右侧有一个 wall sign，且该 sign 依附于 supportBlock
    when(supportBlock.getRelative(BlockFace.EAST)).thenReturn(signBlock);
    BlockFace[] neighborFaces =
        new BlockFace[] {
          BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.WEST
        };
    for (BlockFace face : neighborFaces) {
      Block other = mock(Block.class);
      when(other.getBlockData()).thenReturn(mock(BlockData.class));
      when(supportBlock.getRelative(face)).thenReturn(other);
    }

    WallSign wallSign = mock(WallSign.class);
    when(wallSign.getFacing()).thenReturn(BlockFace.EAST);
    when(signBlock.getBlockData()).thenReturn(wallSign);
    when(signBlock.getRelative(BlockFace.WEST)).thenReturn(supportBlock);

    registry.put(signBlock, waypoint());

    Player player = mock(Player.class);
    BlockBreakEvent event = mock(BlockBreakEvent.class);
    when(event.isCancelled()).thenReturn(false);
    when(event.getBlock()).thenReturn(supportBlock);
    when(event.getPlayer()).thenReturn(player);
    when(locale.component(eq("sign.type.waypoint"))).thenReturn(Component.text("区间点"));
    when(locale.component(eq("sign.removed"), anyMap())).thenReturn(Component.text("removed"));

    try (MockedStatic<NodeSignRailLookup> lookup = mockStatic(NodeSignRailLookup.class)) {
      lookup
          .when(() -> NodeSignRailLookup.virtualSignOnRail(signBlock, WAYPOINT))
          .thenReturn(false);

      listener.onBlockBreak(event);
    }

    assertTrue(registry.get(signBlock).isEmpty());
    verify(player, times(1)).sendMessage(Component.text("removed"));
  }

  /** TCC 节点按轨道方块注册：轨道方块恰好是实体方块（半砖、地毯格）时打掉它，虚拟牌子还在，注册与存储都不能删。 */
  @Test
  void keepsTccNodeRegistrationWhenItsRailBlockIsBroken() {
    SignNodeRegistry registry = new SignNodeRegistry();
    LocaleManager locale = mock(LocaleManager.class);
    SignNodeStorageSynchronizer storage = mock(SignNodeStorageSynchronizer.class);
    SignRemoveListener listener = new SignRemoveListener(registry, locale, message -> {}, storage);
    Block rail = mockBlock();
    for (BlockFace face :
        new BlockFace[] {
          BlockFace.UP,
          BlockFace.DOWN,
          BlockFace.NORTH,
          BlockFace.SOUTH,
          BlockFace.EAST,
          BlockFace.WEST
        }) {
      Block other = mock(Block.class);
      when(other.getBlockData()).thenReturn(mock(BlockData.class));
      when(rail.getRelative(face)).thenReturn(other);
    }
    registry.put(rail, waypoint());

    Player player = mock(Player.class);
    BlockBreakEvent event = mock(BlockBreakEvent.class);
    when(event.isCancelled()).thenReturn(false);
    when(event.getBlock()).thenReturn(rail);
    when(event.getPlayer()).thenReturn(player);

    try (MockedStatic<NodeSignRailLookup> lookup = mockStatic(NodeSignRailLookup.class)) {
      lookup.when(() -> NodeSignRailLookup.virtualSignOnRail(rail, WAYPOINT)).thenReturn(true);

      listener.onBlockBreak(event);
    }

    assertTrue(registry.get(rail).isPresent());
    verify(storage, never()).delete(any(), any());
    verify(player, never()).sendMessage(any(Component.class));
  }

  /** 打掉的实体牌子写着这个节点（这里写在背面）：照常清理，不去问轨道上有没有虚拟牌子。 */
  @Test
  void removesARealSignNamingTheNodeOnEitherSide() {
    SignNodeRegistry registry = new SignNodeRegistry();
    LocaleManager locale = mock(LocaleManager.class);
    SignNodeStorageSynchronizer storage = mock(SignNodeStorageSynchronizer.class);
    SignRemoveListener listener = new SignRemoveListener(registry, locale, message -> {}, storage);
    Block block = mockBlock();
    Sign sign = mock(Sign.class);
    SignSide blank = side("", "", "", "");
    SignSide back = side("[train]", "waypoint", WAYPOINT.value(), "");
    when(sign.getSide(Side.FRONT)).thenReturn(blank);
    when(sign.getSide(Side.BACK)).thenReturn(back);
    when(block.getState()).thenReturn(sign);
    registry.put(block, waypoint());

    Player player = mock(Player.class);
    BlockBreakEvent event = mock(BlockBreakEvent.class);
    when(event.isCancelled()).thenReturn(false);
    when(event.getBlock()).thenReturn(block);
    when(event.getPlayer()).thenReturn(player);
    when(locale.component(eq("sign.type.waypoint"))).thenReturn(Component.text("区间点"));
    when(locale.component(eq("sign.removed"), anyMap())).thenReturn(Component.text("removed"));
    SignActionHeader header = mock(SignActionHeader.class);
    when(header.isTrain()).thenReturn(true);

    try (MockedStatic<SignActionHeader> headers = mockStatic(SignActionHeader.class);
        MockedStatic<NodeSignRailLookup> lookup = mockStatic(NodeSignRailLookup.class)) {
      headers.when(() -> SignActionHeader.parse("[train]")).thenReturn(header);
      lookup.when(() -> NodeSignRailLookup.virtualSignOnRail(block, WAYPOINT)).thenReturn(true);

      listener.onBlockBreak(event);

      lookup.verify(() -> NodeSignRailLookup.virtualSignOnRail(any(), any()), never());
    }

    assertTrue(registry.get(block).isEmpty());
    verify(storage).delete(eq(block), any());
    verify(player).sendMessage(Component.text("removed"));
  }

  private static SignNodeDefinition waypoint() {
    return new SignNodeDefinition(
        WAYPOINT, NodeType.WAYPOINT, Optional.of("dest"), Optional.empty());
  }

  private static SignSide side(String... lines) {
    SignSide side = mock(SignSide.class);
    for (int i = 0; i < lines.length; i++) {
      when(side.line(i)).thenReturn(Component.text(lines[i]));
    }
    return side;
  }

  private Block mockBlock() {
    return mockBlockAt(mockWorld(), 1, 64, 2);
  }

  private World mockWorld() {
    World world = mock(World.class);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    when(world.getName()).thenReturn("world");
    return world;
  }

  private Block mockBlockAt(World world, int x, int y, int z) {
    Location location = mock(Location.class);
    when(location.getWorld()).thenReturn(world);
    when(location.getBlockX()).thenReturn(x);
    when(location.getBlockY()).thenReturn(y);
    when(location.getBlockZ()).thenReturn(z);

    Block block = mock(Block.class);
    when(block.getLocation()).thenReturn(location);
    when(block.getWorld()).thenReturn(world);
    return block;
  }
}
