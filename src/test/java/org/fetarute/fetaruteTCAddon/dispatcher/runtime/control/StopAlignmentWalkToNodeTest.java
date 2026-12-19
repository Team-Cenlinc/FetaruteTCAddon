package org.fetarute.fetaruteTCAddon.dispatcher.runtime.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import org.bukkit.block.Block;
import org.junit.jupiter.api.Test;

/**
 * 判断走没走到节点，用的是照 TrainCarts {@code TrackWalkingPoint#moveFindRail}
 * 写的假轨道：不在目标轨道上时一段段往前走，超过上限就返回；走到目标轨道后朝节点走， 不管方向，每次走的是离节点的直线距离，所以车头已过节点时会越走越远。
 */
class StopAlignmentWalkToNodeTest {

  private final Block before = mock(Block.class);
  private final Block target = mock(Block.class);
  private final Block after = mock(Block.class);

  /** 一条直线：{@code before} 到 100，{@code target} 到 382，节点在 241，{@code after} 到 500。 */
  private final class FakeWalk implements StopAlignment.NodeWalk {
    private static final double BOUNDARY = 100.0;
    private static final double NODE = 241.0;
    private static final double SEGMENT_END = 382.0;
    private static final double LINE_END = 500.0;

    private double position;
    private double moved;
    private boolean called;

    private FakeWalk(double position) {
      this.position = position;
    }

    @Override
    public void findRail(Block rail, double maxBlocks) {
      called = true;
      while (railBlock() != rail && position < LINE_END) {
        double next =
            position < BOUNDARY ? BOUNDARY : position < SEGMENT_END ? SEGMENT_END : LINE_END;
        moved += next - position;
        position = next;
        if (moved > maxBlocks) {
          return;
        }
      }
      if (railBlock() != rail) {
        return;
      }
      for (int i = 0; i < 10; i++) {
        double distance = Math.abs(NODE - position);
        if (distance < 1e-4) {
          return;
        }
        double step = Math.min(distance, SEGMENT_END - position);
        moved += step;
        position += step;
        if (step < 1e-4) {
          return;
        }
      }
    }

    @Override
    public Block railBlock() {
      return position < BOUNDARY ? before : position < SEGMENT_END ? target : after;
    }

    @Override
    public double distanceToNode(Block rail) {
      assertEquals(target, rail);
      assertEquals(target, railBlock(), "别的轨道类型不认识这个方块，不能在别的轨道上量");
      return Math.abs(NODE - position);
    }
  }

  private boolean walkFrom(double position) {
    FakeWalk walk = new FakeWalk(position);
    boolean reached = StopAlignment.walkToNode(walk, target);
    assertTrue(walk.called);
    return reached;
  }

  @Test
  void onTheRailWellBeforeTheNode() {
    assertTrue(walkFrom(100.0), "路程超过上限也算走到");
  }

  /** 前轮先进这段轨道，车厢中心还差前轮距：实服车型 wheelDistance 到 50，前轮距到 25。 */
  @Test
  void theHeadCentreMayStillBeBehindTheRailByTheFrontWheelDistance() {
    assertTrue(walkFrom(behindTheRail(8.25)));
    assertTrue(walkFrom(behindTheRail(9.5)));
    assertTrue(walkFrom(behindTheRail(25.0)));
  }

  private static double behindTheRail(double blocks) {
    return 100.0 - blocks;
  }

  @Test
  void farBehindTheRailIsNotOnThisRail() {
    assertFalse(walkFrom(0.0));
  }

  /** 车头刚过节点：越走越远，走完也不算走到。 */
  @Test
  void justPastTheNodeDoesNotCount() {
    assertFalse(walkFrom(241.05));
    assertFalse(walkFrom(250.0));
  }

  @Test
  void leftTheRailDoesNotCount() {
    assertFalse(walkFrom(400.0));
  }

  @Test
  void exactlyAtTheNodeCounts() {
    assertTrue(walkFrom(241.0));
  }

  /** 停车位置标可能在远处：放宽往前找的距离，就能从这段轨道之前一路走到节点。 */
  @Test
  void aLongerSearchReachesARailFarAhead() {
    FakeWalk walk = new FakeWalk(0.0);
    assertTrue(StopAlignment.walkToNode(walk, target, MARK_SEARCH));
    assertEquals(241.0, walk.moved, 1e-9);
  }

  /** 放宽了往前找的距离，车头已过节点照样不算走到（不会顺着这段轨道往前走、还当找到了）。 */
  @Test
  void aLongerSearchStillRejectsAHeadPastTheNode() {
    FakeWalk walk = new FakeWalk(250.0);
    assertFalse(StopAlignment.walkToNode(walk, target, MARK_SEARCH));
    assertFalse(StopAlignment.walkToNode(new FakeWalk(241.05), target, MARK_SEARCH));
  }

  @Test
  void aLongerSearchStillHonoursItsOwnLimit() {
    assertFalse(StopAlignment.walkToNode(new FakeWalk(0.0), target, 50.0));
  }

  /** 与停车对位往前找标志的距离相同。 */
  private static final double MARK_SEARCH = 2.0 * StopMarks.SEARCH_BLOCKS;
}
