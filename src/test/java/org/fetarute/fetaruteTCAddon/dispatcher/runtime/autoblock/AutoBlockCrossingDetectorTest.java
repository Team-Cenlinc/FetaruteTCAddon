package org.fetarute.fetaruteTCAddon.dispatcher.runtime.autoblock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.junit.jupiter.api.Test;

/** 越过检测的区块查找与最近经过的轨道方块。 */
class AutoBlockCrossingDetectorTest {

  @Test
  void chunkSearchCoversAnchorOnTheLastRowOfThePreviousChunk() {
    // 锚点在区块 0 的最后一排（x=15，中心 15.5），触发面 16.5 落在区块 1；越过那一 tick 前后两个车头都在区块 1。
    Vector previous = new Vector(16.1, 64.0, 0.5);
    Vector current = new Vector(16.5, 64.0, 0.5);
    assertTrue(AutoBlockCrossing.crossed(previous, current, AutoBlockCrossing.center(15, 64, 0)));

    List<int[]> chunks = AutoBlockCrossingDetector.chunksNear(previous, current);

    assertTrue(chunks.stream().anyMatch(chunk -> chunk[0] == 0 && chunk[1] == 0));
    assertTrue(chunks.stream().anyMatch(chunk -> chunk[0] == 1 && chunk[1] == 0));
  }

  @Test
  void chunkSearchHandlesNegativeCoordinates() {
    List<int[]> chunks =
        AutoBlockCrossingDetector.chunksNear(
            new Vector(-0.4, 64, -0.4), new Vector(-0.2, 64, -0.2));

    assertTrue(chunks.stream().anyMatch(chunk -> chunk[0] == -1 && chunk[1] == -1));
    assertTrue(chunks.stream().anyMatch(chunk -> chunk[0] == 0 && chunk[1] == 0));
  }

  @Test
  void recentRailsKeepNewestFirstWithoutDuplicatesAndAreCapped() {
    RailBlockPos a = new RailBlockPos(1, 64, 0);
    RailBlockPos b = new RailBlockPos(2, 64, 0);
    RailBlockPos c = new RailBlockPos(3, 64, 0);
    RailBlockPos d = new RailBlockPos(4, 64, 0);
    RailBlockPos e = new RailBlockPos(5, 64, 0);

    List<RailBlockPos> rails = List.of(a);
    rails = AutoBlockCrossingDetector.withRecentRail(rails, a);
    assertEquals(List.of(a), rails);
    rails = AutoBlockCrossingDetector.withRecentRail(rails, b);
    rails = AutoBlockCrossingDetector.withRecentRail(rails, c);
    rails = AutoBlockCrossingDetector.withRecentRail(rails, a);
    assertEquals(List.of(a, c, b), rails);
    rails = AutoBlockCrossingDetector.withRecentRail(rails, d);
    rails = AutoBlockCrossingDetector.withRecentRail(rails, e);

    assertEquals(AutoBlockCrossingDetector.RECENT_RAILS, rails.size());
    assertEquals(List.of(e, d, a, c), rails);
  }
}
