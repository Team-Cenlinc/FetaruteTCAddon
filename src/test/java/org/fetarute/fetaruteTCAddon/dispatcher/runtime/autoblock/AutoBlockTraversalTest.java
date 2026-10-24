package org.fetarute.fetaruteTCAddon.dispatcher.runtime.autoblock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.controller.components.RailState;
import com.bergerkiller.bukkit.tc.rails.logic.RailLogic;
import com.bergerkiller.bukkit.tc.rails.type.RailType;
import com.bergerkiller.bukkit.tc.utils.TrackWalkingPoint;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;

/** 使用真实 RailState/RailPath 运动，仅替换 TC 的世界轨道连接查询。 */
class AutoBlockTraversalTest {

  @Test
  void forwardTraversalThroughANeighborRailStillCrossesTheAnchor() throws Exception {
    assertNeighborCrossing(false);
  }

  @Test
  void reverseTraversalThroughANeighborRailStillCrossesTheAnchor() throws Exception {
    assertNeighborCrossing(true);
  }

  private static void assertNeighborCrossing(boolean reverse) throws Exception {
    World world = mock(World.class);
    when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
    RailPath path = RailPath.create(new Vector(0, 0.5, 0.5), new Vector(1, 0.5, 0.5));
    int fromX = reverse ? 1 : 0;
    int toX = reverse ? 0 : 1;
    double fromDistance = reverse ? 0.4 : 0.6;
    double toDistance = reverse ? 0.6 : 0.4;
    double motion = reverse ? -1 : 1;
    RailState previous = state(world, path, fromX, fromX + fromDistance, motion);
    RailState current = state(world, path, toX, toX + toDistance, motion);
    RailState entry = state(world, path, toX, 1.0, motion);

    try (MockedConstruction<TrackWalkingPoint> walkers =
        mockConstruction(
            TrackWalkingPoint.class,
            (walker, context) -> {
              RailState initial = ((RailState) context.arguments().get(0)).clone();
              var field = TrackWalkingPoint.class.getField("state");
              assertTrue(field.trySetAccessible());
              field.set(walker, initial);
              walker.currentRailPath = path;
              when(walker.moveFull())
                  .thenAnswer(
                      ignored -> {
                        if (initial.position().motX * motion <= 0
                            || initial.railBlock().getX() != fromX) {
                          return false;
                        }
                        initial.setTo(entry);
                        walker.currentRailPath = path;
                        walker.movedTotal = 0.4;
                        return true;
                      });
            })) {
      var result =
          AutoBlockTraversal.between(
              new AutoBlockTraversal.Sample(
                  path, new RailBlockPos(fromX, 64, 0), fromDistance, previous),
              new AutoBlockTraversal.Sample(
                  path, new RailBlockPos(toX, 64, 0), toDistance, current));
      assertTrue(result.isPresent(), "相邻轨道重走成功应保留越点能力");
      var passages = result.orElseThrow();
      assertEquals(2, passages.size());
      var first = passages.get(0);
      var range = AutoBlockCrossing.range(path, first.rail(), first.rail()).orElseThrow();
      assertTrue(AutoBlockCrossing.crossingDistance(range, first.from(), first.to()).isPresent());
      assertEquals(fromX + fromDistance, previous.position().posX, 1.0e-12, "只能在副本上重走");
    }
  }

  /** 构造服务端无关的真实 TC 状态；路径移动与克隆均执行 TC 生产代码。 */
  private static RailState state(World world, RailPath path, int railX, double x, double motion) {
    Block block = mock(Block.class);
    when(block.getX()).thenReturn(railX);
    when(block.getY()).thenReturn(64);
    when(block.getWorld()).thenReturn(world);
    RailLogic logic = mock(RailLogic.class);
    when(logic.getPath()).thenReturn(path);
    RailType type = mock(RailType.class);
    when(type.getLogic(any(RailState.class))).thenReturn(logic);
    RailPiece piece = mock(RailPiece.class);
    when(piece.block()).thenReturn(block);
    when(piece.world()).thenReturn(world);
    when(piece.type()).thenReturn(type);
    RailState state = new RailState();
    state.setRailPiece(piece);
    state.position().setLocation(new Location(world, x, 64.5, 0.5));
    state.position().setMotion(new Vector(motion, 0, 0));
    return state;
  }
}
