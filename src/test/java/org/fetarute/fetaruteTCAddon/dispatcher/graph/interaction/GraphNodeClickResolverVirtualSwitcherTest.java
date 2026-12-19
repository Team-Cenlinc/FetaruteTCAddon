package org.fetarute.fetaruteTCAddon.dispatcher.graph.interaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.SignActionHeader;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.rails.RailLookup;
import com.bergerkiller.bukkit.tc.rails.RailLookup.TrackedSign;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/** TCC 道岔节点不进注册表：调试棒、限速棒、运行图编辑书按轨道方块上的虚拟道岔牌子选中它。 */
class GraphNodeClickResolverVirtualSwitcherTest {

  private static final int X = 12;
  private static final int Y = 65;
  private static final int Z = -3;
  private static final NodeId SWITCHER = NodeId.of("SWITCHER:world:12:65:-3");

  @Test
  void aVirtualPathfindingSwitcherOnTheRailIsFound() {
    World world = world(true);
    Block rail = rail(world);
    RailPiece piece = piece(rail);
    TrackedSign conditional = switcher(piece, false, "express");
    TrackedSign pathfinding = switcher(piece, false, "");

    try (MockedStatic<RailPiece> pieces = mockStatic(RailPiece.class);
        MockedStatic<RailLookup> lookup = mockStatic(RailLookup.class)) {
      pieces.when(() -> RailPiece.create(rail)).thenReturn(piece);
      lookup
          .when(() -> RailLookup.discoverSignsAtRailPiece(piece))
          .thenReturn(new TrackedSign[] {conditional, pathfinding});

      Optional<SignNodeDefinition> found = GraphNodeClickResolver.virtualSwitcherAt(rail);

      assertEquals(Optional.of(SWITCHER), found.map(SignNodeDefinition::nodeId));
      assertEquals(Optional.of(NodeType.SWITCHER), found.map(SignNodeDefinition::nodeType));
    }
  }

  /** 实体道岔牌子照旧按点中的牌子或轨道附近的牌子解析，这里不认，选点结果不变。 */
  @Test
  void aRealSwitcherSignIsNotPickedUpHere() {
    RailPiece piece = piece(rail(world(true)));

    assertTrue(
        GraphNodeClickResolver.virtualSwitcherOf(new TrackedSign[] {switcher(piece, true, "")})
            .isEmpty());
    assertTrue(GraphNodeClickResolver.virtualSwitcherOf(null).isEmpty());
  }

  /** 轨道一圈的区块没全加载时不查：TrainCarts 查牌子柱会同步加载区块。 */
  @Test
  void unloadedChunksAroundTheRailAreNotQueried() {
    Block rail = rail(world(false));

    try (MockedStatic<RailPiece> pieces = mockStatic(RailPiece.class)) {
      assertTrue(GraphNodeClickResolver.virtualSwitcherAt(rail).isEmpty());
      pieces.verifyNoInteractions();
    }
  }

  /** 视线逐格查：注册表里没有时认这格轨道上的虚拟道岔牌子；注册表里有的节点照旧优先。 */
  @Test
  void theSightProbeFallsBackToTheVirtualSwitcher() {
    World world = world(true);
    Block rail = rail(world);
    when(world.getBlockAt(X, Y, Z)).thenReturn(rail);
    RailPiece piece = piece(rail);
    TrackedSign pathfinding = switcher(piece, false, "");
    SignNodeRegistry registry = new SignNodeRegistry();

    try (MockedStatic<RailPiece> pieces = mockStatic(RailPiece.class);
        MockedStatic<RailLookup> lookup = mockStatic(RailLookup.class)) {
      pieces.when(() -> RailPiece.create(rail)).thenReturn(piece);
      lookup
          .when(() -> RailLookup.discoverSignsAtRailPiece(piece))
          .thenReturn(new TrackedSign[] {pathfinding});
      GraphNodeClickResolver.SightProbe probe = GraphNodeClickResolver.probeOf(world, registry);

      assertEquals(Optional.of(SWITCHER), probe.nodeAt(X, Y, Z).map(SignNodeDefinition::nodeId));

      SignNodeDefinition waypoint =
          new SignNodeDefinition(
              NodeId.of("SURC:PPK:GPT:1:00"),
              NodeType.WAYPOINT,
              Optional.empty(),
              Optional.empty());
      registry.put(rail, waypoint);
      assertEquals(Optional.of(waypoint), probe.nodeAt(X, Y, Z));
    }
  }

  private static World world(boolean chunksLoaded) {
    World world = mock(World.class);
    when(world.getName()).thenReturn("world");
    when(world.getUID()).thenReturn(UUID.randomUUID());
    when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(chunksLoaded);
    return world;
  }

  private static Block rail(World world) {
    Block rail = mock(Block.class);
    when(rail.getWorld()).thenReturn(world);
    when(rail.getX()).thenReturn(X);
    when(rail.getY()).thenReturn(Y);
    when(rail.getZ()).thenReturn(Z);
    when(rail.getLocation()).thenReturn(new Location(world, X, Y, Z));
    return rail;
  }

  private static RailPiece piece(Block rail) {
    RailPiece piece = mock(RailPiece.class);
    when(piece.block()).thenReturn(rail);
    return piece;
  }

  /** TrainCarts 跟踪到的 switcher 牌子；第三行写了条件就是条件道岔。 */
  private static TrackedSign switcher(RailPiece piece, boolean real, String condition) {
    TrackedSign sign = mock(TrackedSign.class);
    SignActionHeader header = mock(SignActionHeader.class);
    when(header.isTrain()).thenReturn(true);
    when(sign.getHeader()).thenReturn(header);
    when(sign.getLine(1)).thenReturn("switcher");
    when(sign.getLine(2)).thenReturn(condition);
    when(sign.getLine(3)).thenReturn("");
    when(sign.isRealSign()).thenReturn(real);
    when(sign.getRail()).thenReturn(piece);
    return sign;
  }
}
