package org.fetarute.fetaruteTCAddon.dispatcher.graph.explore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.coasters.CoasterRailType;
import com.bergerkiller.bukkit.coasters.objects.TrackObject;
import com.bergerkiller.bukkit.coasters.objects.TrackObjectType;
import com.bergerkiller.bukkit.coasters.tracks.TrackConnection;
import com.bergerkiller.bukkit.coasters.tracks.TrackConnectionState;
import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import com.bergerkiller.bukkit.coasters.tracks.TrackNodeAnimationState;
import com.bergerkiller.bukkit.coasters.tracks.TrackNodeReference;
import com.bergerkiller.bukkit.coasters.tracks.TrackNodeSign;
import com.bergerkiller.bukkit.coasters.tracks.TrackNodeState;
import com.bergerkiller.bukkit.common.bases.IntVector3;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.rails.RailLookup.TrackedSign;
import com.bergerkiller.bukkit.tc.rails.type.RailType;
import com.bergerkiller.bukkit.tc.rails.type.RailTypeRegular;
import java.util.List;
import java.util.Optional;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Rail;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockShortfall;
import org.junit.jupiter.api.Test;

/** 自动闭塞候选必须避开 TCC 动画会改变的轨道。 */
final class TrainCartsAutoBlockTrackProbeTest {

  @Test
  void excludesRailWhoseNodeHasAnAnimationThatMovesItsPosition() {
    TrackNode node = mock(TrackNode.class);
    TrackNodeState current =
        TrackNodeState.create(new Vector(8.5, 64, 0.5), new Vector(0, 1, 0), null);
    when(node.getState()).thenReturn(current);
    when(node.hasAnimationStates()).thenReturn(true);
    when(node.getAnimationStates())
        .thenReturn(
            List.of(
                TrackNodeAnimationState.create(
                    "raised",
                    current.changePosition(new Vector(8.5, 68, 0.5)),
                    TrackConnectionState.EMPTY)));
    assertFalse(probe().eligible(railWithNodes(node)), "可升降的轨道即使当前无道岔、无牌子，也不能成为自动闭塞边界");
  }

  @Test
  void excludesRailTwoConnectionsAwayFromAnAnimatedNode() {
    TrackNode root = mock(TrackNode.class);
    TrackNode neighbour = mock(TrackNode.class);
    TrackNode animated = mock(TrackNode.class);
    TrackNodeState current =
        TrackNodeState.create(new Vector(24.5, 64, 0.5), new Vector(0, 1, 0), null);
    when(animated.getState()).thenReturn(current);
    when(animated.hasAnimationStates()).thenReturn(true);
    when(animated.getAnimationStates())
        .thenReturn(
            List.of(
                TrackNodeAnimationState.create(
                    "raised",
                    current.changePosition(new Vector(24.5, 68, 0.5)),
                    TrackConnectionState.EMPTY)));
    when(root.getNeighbours()).thenReturn(List.of(neighbour));
    when(neighbour.getNeighbours()).thenReturn(List.of(root, animated));
    when(animated.getNeighbours()).thenReturn(List.of(neighbour));

    assertFalse(probe().eligible(railWithNodes(root)), "移动控制点会改变邻居的切线，必须排除两条连接范围内的自动闭塞边界");
  }

  @Test
  void excludesAnimationThatChangesConnectionsWithoutMovingTheNode() {
    TrackNode node = nodeAt(8.5);
    TrackNode original = nodeAt(16.5);
    TrackNode replacement = nodeAt(24.5);
    TrackConnection currentConnection = connection(node, original);
    TrackNodeAnimationState animation =
        TrackNodeAnimationState.create(
            "switched",
            node.getState(),
            new TrackConnectionState[] {TrackConnectionState.create(node, replacement, List.of())});
    when(node.getConnections()).thenReturn(List.of(currentConnection));
    when(node.getNeighbours()).thenReturn(List.of(original));
    when(node.hasAnimationStates()).thenReturn(true);
    when(node.getAnimationStates()).thenReturn(List.of(animation));

    assertFalse(probe().eligible(railWithNodes(node)), "动画即使不移动控制点，只切换连接，也不能成为自动闭塞边界");
  }

  @Test
  void excludesSwitchingToADifferentNodeAtTheSamePosition() {
    TrackNode node = nodeAt(8.5);
    TrackNode original = nodeAt(16.5);
    TrackNode replacement = nodeAt(16.5);
    TrackConnection connection = connection(node, original);
    TrackConnectionState[] saved = {TrackConnectionState.create(node, replacement, List.of())};
    when(node.getConnections()).thenReturn(List.of(connection));
    when(node.getNeighbours()).thenReturn(List.of(original));
    animate(node, node.getState(), saved);

    assertFalse(probe().eligible(railWithNodes(node)), "同坐标的不同控制点可能连接不同线路，不能按坐标视为同一端点");
  }

  @Test
  void allowsAStaticRailWithNoAnimations() {
    assertTrue(probe().eligible(railWithNodes(nodeAt(8.5))));
  }

  @Test
  void allowsAnimationThatOnlyChangesSigns() {
    TrackNode node = nodeAt(8.5);
    TrackNodeState target =
        node.getState().changeSigns(new TrackNodeSign[] {mock(TrackNodeSign.class)});
    animate(node, target, TrackConnectionState.EMPTY);

    assertTrue(probe().eligible(railWithNodes(node)), "仅牌子内容变化不应被当作轨道几何变化");
  }

  @Test
  void allowsObjectOnlyAnimationWithTheSameTwoConnectionsInReverseOrder() {
    TrackNode node = nodeAt(8.5);
    TrackNode left = nodeAt(0.5);
    TrackNode right = nodeAt(16.5);
    TrackConnection first = connection(node, left);
    TrackConnection second = connection(node, right);
    TrackObject object = new TrackObject(mock(TrackObjectType.class), 1.5, false);
    TrackConnectionState[] saved = {
      TrackConnectionState.create(right, node, List.of(object)),
      TrackConnectionState.create(node, left, List.of())
    };
    when(node.getConnections()).thenReturn(List.of(first, second));
    when(node.getNeighbours()).thenReturn(List.of(left, right));
    animate(node, node.getState(), saved);

    assertTrue(probe().eligible(railWithNodes(node)), "端点与几何保持不变时，轨道对象和双连接顺序不影响候选资格");
  }

  @Test
  void allowsUnchangedConnectionsSavedAsPositionReferences() {
    TrackNode node = nodeAt(8.5);
    TrackNode neighbour = nodeAt(16.5);
    TrackConnection connection = connection(node, neighbour);
    TrackConnectionState[] saved = {
      TrackConnectionState.createDereferenced(
          node.getPosition(), neighbour.getPosition(), List.of())
    };
    when(node.getConnections()).thenReturn(List.of(connection));
    when(node.getNeighbours()).thenReturn(List.of(neighbour));
    animate(node, node.getState(), saved);

    assertTrue(probe().eligible(railWithNodes(node)));
  }

  @Test
  void excludesAnimationThatOnlyChangesOrientation() {
    TrackNode node = nodeAt(8.5);
    animate(
        node, node.getState().changeOrientation(new Vector(1, 0, 0)), TrackConnectionState.EMPTY);

    assertFalse(probe().eligible(railWithNodes(node)));
  }

  @Test
  void excludesAnimationThatOnlyChangesTheRailBlock() {
    TrackNode node = nodeAt(8.5);
    animate(node, node.getState().changeRail(new IntVector3(8, 63, 0)), TrackConnectionState.EMPTY);

    assertFalse(probe().eligible(railWithNodes(node)));
  }

  @Test
  void excludesAnimationThatRemovesAConnection() {
    TrackNode node = nodeAt(8.5);
    TrackNode neighbour = nodeAt(16.5);
    TrackConnection connection = connection(node, neighbour);
    when(node.getConnections()).thenReturn(List.of(connection));
    when(node.getNeighbours()).thenReturn(List.of(neighbour));
    animate(node, node.getState(), TrackConnectionState.EMPTY);

    assertFalse(probe().eligible(railWithNodes(node)));
  }

  @Test
  void checksEveryAnimationAndDoesNotCacheEarlierEligibility() {
    TrackNode node = nodeAt(8.5);
    RailPiece rail = railWithNodes(node);
    TrainCartsAutoBlockTrackProbe probe = probe();
    animate(node, node.getState(), TrackConnectionState.EMPTY);
    assertTrue(probe.eligible(rail));
    TrackNodeAnimationState unchanged = node.getAnimationStates().getFirst();
    TrackNodeAnimationState changed =
        TrackNodeAnimationState.create(
            "raised",
            node.getState().changePosition(new Vector(8.5, 68, 0.5)),
            TrackConnectionState.EMPTY);
    when(node.getAnimationStates()).thenReturn(List.of(unchanged, changed));

    assertFalse(probe.eligible(rail));
  }

  @Test
  void inspectsEveryNodeReportedForTheRailPiece() {
    TrackNode staticNode = nodeAt(8.5);
    TrackNode animated = nodeAt(16.5);
    animate(
        animated,
        animated.getState().changePosition(new Vector(16.5, 68, 0.5)),
        TrackConnectionState.EMPTY);

    assertFalse(probe().eligible(railWithNodes(staticNode, animated)));
  }

  @Test
  void excludesDirectNeighboursOfAConnectionAnimation() {
    TrackNode root = nodeAt(8.5);
    TrackNode neighbour = nodeAt(16.5);
    TrackConnection connection = connection(root, neighbour);
    when(root.getNeighbours()).thenReturn(List.of(neighbour));
    when(neighbour.getNeighbours()).thenReturn(List.of(root));
    when(neighbour.getConnections()).thenReturn(List.of(connection));
    animate(neighbour, neighbour.getState(), TrackConnectionState.EMPTY);

    assertFalse(probe().eligible(railWithNodes(root)));
  }

  @Test
  void doesNotExcludeTheWholeConnectedComponent() {
    TrackNode root = nodeAt(0.5);
    TrackNode first = nodeAt(8.5);
    TrackNode second = nodeAt(16.5);
    TrackNode third = nodeAt(24.5);
    when(root.getNeighbours()).thenReturn(List.of(first));
    when(first.getNeighbours()).thenReturn(List.of(root, second));
    when(second.getNeighbours()).thenReturn(List.of(first, third));
    when(third.getNeighbours()).thenReturn(List.of(second));
    animate(
        third,
        third.getState().changePosition(new Vector(24.5, 68, 0.5)),
        TrackConnectionState.EMPTY);

    assertTrue(probe().eligible(railWithNodes(root)), "三条连接之外的动画不属于候选轨道的局部依赖范围");
  }

  @Test
  void excludesUnresolvedTccRailAndUnreadableAnimationApis() {
    TrainCartsAutoBlockTrackProbe probe = probe();
    assertFalse(probe.eligible(railWithNodes()));
    RailPiece rail = railWithNodes(nodeAt(8.5));
    CoasterRailType type = (CoasterRailType) rail.type();
    when(type.getNodes(rail.block())).thenThrow(new NoSuchMethodError("unsupported TCC API"));

    assertFalse(probe.eligible(rail));
  }

  /** 普通平轨的 TC 可选扳向不是实际连接，核对本格、侧线与牌子，不触发区块加载。 */
  @Test
  void levelOrdinaryTrackChecksActualSidesAndSigns() {
    RailPiece piece = mock(RailPiece.class);
    var type = mock(RailTypeRegular.class);
    World world = mock(World.class);
    Block block = mock(Block.class);
    Rail rail = mock(Rail.class);
    when(piece.type()).thenReturn(type);
    when(piece.block()).thenReturn(block);
    when(piece.signs()).thenReturn(new TrackedSign[0]);
    when(block.getBlockData()).thenReturn(rail);
    when(rail.getShape()).thenReturn(Rail.Shape.EAST_WEST);
    when(block.getWorld()).thenReturn(world);
    when(block.getY()).thenReturn(64);
    Block side = mock(Block.class);
    when(world.getBlockAt(
            org.mockito.ArgumentMatchers.anyInt(),
            org.mockito.ArgumentMatchers.anyInt(),
            org.mockito.ArgumentMatchers.anyInt()))
        .thenReturn(side);
    var probe = probe();
    assertEquals(Optional.of(AutoBlockShortfall.Reason.ANCHOR_AMBIGUOUS), probe.blocker(piece));
    when(world.isChunkLoaded(
            org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt()))
        .thenReturn(true);
    assertTrue(probe.eligible(piece));
    Rail neighbour = mock(Rail.class);
    when(side.getBlockData()).thenReturn(neighbour);
    when(neighbour.getShape()).thenReturn(Rail.Shape.EAST_WEST);
    assertTrue(probe.eligible(piece));
    when(neighbour.getShape()).thenReturn(Rail.Shape.ASCENDING_NORTH);
    assertEquals(Optional.of(AutoBlockShortfall.Reason.JUNCTION), probe.blocker(piece));
    when(neighbour.getShape()).thenReturn(Rail.Shape.NORTH_SOUTH);
    assertFalse(probe.eligible(piece));
    when(neighbour.getShape()).thenReturn(Rail.Shape.EAST_WEST);
    when(rail.getShape()).thenReturn(Rail.Shape.NORTH_WEST);
    assertFalse(probe.eligible(piece));
    when(rail.getShape()).thenReturn(Rail.Shape.EAST_WEST);
    var sign = mock(TrackedSign.class);
    when(piece.signs()).thenReturn(new TrackedSign[] {sign});
    assertEquals(Optional.of(AutoBlockShortfall.Reason.SIGNED), probe.blocker(piece));
  }

  @Test
  void retainsTheExistingExclusionForSignsAndUnknownRails() {
    TrainCartsAutoBlockTrackProbe probe = probe();
    RailPiece rail = railWithNodes(nodeAt(8.5));
    when(rail.signs()).thenReturn(new TrackedSign[] {mock(TrackedSign.class)});
    assertFalse(probe.eligible(rail));
    assertEquals(Optional.of(AutoBlockShortfall.Reason.SIGNED), probe.blocker(rail));
    when(rail.type()).thenReturn(mock(RailType.class));
    assertFalse(probe.eligible(rail));
    assertEquals(Optional.of(AutoBlockShortfall.Reason.UNSUPPORTED), probe.blocker(rail));
    assertFalse(probe.eligible(null));
    assertFalse(probe.eligible(RailPiece.NONE));
  }

  @Test
  void namesWhyATrackPieceCannotHoldABlockPoint() {
    TrainCartsAutoBlockTrackProbe probe = probe();
    TrackNode node = nodeAt(8.5);
    RailPiece rail = railWithNodes(node);
    assertEquals(Optional.empty(), probe.blocker(rail));

    animate(
        node, node.getState().changePosition(new Vector(8.5, 68, 0.5)), TrackConnectionState.EMPTY);
    assertEquals(Optional.of(AutoBlockShortfall.Reason.UNSTABLE), probe.blocker(rail));
  }

  private static void animate(
      TrackNode node, TrackNodeState target, TrackConnectionState[] connections) {
    TrackNodeAnimationState animation =
        TrackNodeAnimationState.create("target", target, connections);
    when(node.hasAnimationStates()).thenReturn(true);
    when(node.getAnimationStates()).thenReturn(List.of(animation));
  }

  private static TrackNode nodeAt(double x) {
    TrackNode node = mock(TrackNode.class);
    TrackNodeState state = TrackNodeState.create(new Vector(x, 64, 0.5), new Vector(0, 1, 0), null);
    when(node.getState()).thenReturn(state);
    when(node.getPosition()).thenReturn(state.position);
    when(node.isReference(any(TrackNodeReference.class))).thenCallRealMethod();
    return node;
  }

  private static TrackConnection connection(TrackNode first, TrackNode second) {
    TrackConnection connection = mock(TrackConnection.class);
    when(connection.getNodeA()).thenReturn(first);
    when(connection.getNodeB()).thenReturn(second);
    return connection;
  }

  private static TrainCartsAutoBlockTrackProbe probe() {
    return new TrainCartsAutoBlockTrackProbe(mock(TrainCartsRailBlockAccess.class));
  }

  private static RailPiece railWithNodes(TrackNode... nodes) {
    Block block = mock(Block.class);
    CoasterRailType type = mock(CoasterRailType.class);
    when(type.getNodes(block)).thenReturn(List.of(nodes));
    RailPiece piece = mock(RailPiece.class);
    when(piece.type()).thenReturn(type);
    when(piece.block()).thenReturn(block);
    when(piece.signs()).thenReturn(new TrackedSign[0]);
    return piece;
  }
}
