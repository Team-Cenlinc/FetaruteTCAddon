package org.fetarute.fetaruteTCAddon.dispatcher.runtime.autoblock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import java.util.Optional;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.junit.jupiter.api.Test;

/** 锚点里程包络按路径点列命中缓存：TrainCarts 每次可能给出新的 RailPath 对象。 */
class AnchorRangeCacheTest {

  private static final NodeId ANCHOR = NodeId.of("AUTO:world:10:64:0");
  private static final RailBlockPos ANCHOR_BLOCK = new RailBlockPos(10, 64, 0);
  private static final RailBlockPos RAIL = new RailBlockPos(0, 64, 0);

  @Test
  void equalPathFromAnotherObjectHitsTheCache() {
    AnchorRangeCache cache = new AnchorRangeCache();
    RailPath first = straight(30.0);
    RailPath second = straight(30.0);
    assertNotSame(first, second);
    assertEquals(first, second, "前提：RailPath 按点列判等");

    Optional<AutoBlockCrossing.AnchorRange> range =
        cache.rangeOf(ANCHOR, ANCHOR_BLOCK, first, RAIL);

    assertTrue(range.isPresent());
    assertSame(range, cache.rangeOf(ANCHOR, ANCHOR_BLOCK, second, RAIL));
  }

  @Test
  void differentPathOrRailIsRecomputed() {
    AnchorRangeCache cache = new AnchorRangeCache();
    Optional<AutoBlockCrossing.AnchorRange> range =
        cache.rangeOf(ANCHOR, ANCHOR_BLOCK, straight(30.0), RAIL);

    assertNotSame(range, cache.rangeOf(ANCHOR, ANCHOR_BLOCK, straight(25.0), RAIL));
    assertEquals(
        Optional.empty(),
        cache.rangeOf(ANCHOR, ANCHOR_BLOCK, straight(30.0), new RailBlockPos(0, 70, 0)),
        "换了轨道方块，锚点方块不在这条路径上");
  }

  private static RailPath straight(double endX) {
    return RailPath.create(new Vector(-20.0, 0.5, 0.5), new Vector(endX, 0.5, 0.5));
  }
}
