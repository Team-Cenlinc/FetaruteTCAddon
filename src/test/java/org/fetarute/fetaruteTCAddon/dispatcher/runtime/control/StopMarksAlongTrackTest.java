package org.fetarute.fetaruteTCAddon.dispatcher.runtime.control;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockAccess;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.StopMarkSign;
import org.junit.jupiter.api.Test;

/** 停车位置标的前后与远近沿股道量：发卡弯后面的标志直线投影落在车站后方，沿股道看仍在前方。 */
class StopMarksAlongTrackTest {

  /** 按给定连接组成的轨道，每段 1 格。 */
  private static final class Track implements RailBlockAccess {
    private final Map<RailBlockPos, Set<RailBlockPos>> links = new HashMap<>();

    void connect(RailBlockPos a, RailBlockPos b) {
      links.computeIfAbsent(a, k -> new HashSet<>()).add(b);
      links.computeIfAbsent(b, k -> new HashSet<>()).add(a);
    }

    @Override
    public boolean isRail(RailBlockPos pos) {
      return links.containsKey(pos);
    }

    @Override
    public Set<RailBlockPos> neighbors(RailBlockPos pos) {
      return links.getOrDefault(pos, Set.of());
    }
  }

  private static RailBlockPos pos(int x, int z) {
    return new RailBlockPos(x, 64, z);
  }

  private static StopMarks.Mark mark(int x, int z) {
    return new StopMarks.Mark(
        pos(x, z),
        new Vector(x + 0.5, 64.0, z + 0.5),
        StopMarkSign.parse("carriage:4", "").orElseThrow());
  }

  /** 车站在 (0,0)；往东 6 格后掉头（发卡弯）沿 z=2 往西回来，标志在回头那段的 x=-3；往西是另一块标志。 */
  private static List<StopMarks.Mark> scanHairpin() {
    Track track = new Track();
    for (int x = -10; x < 6; x++) {
      track.connect(pos(x, 0), pos(x + 1, 0));
    }
    track.connect(pos(6, 0), pos(6, 1));
    track.connect(pos(6, 1), pos(6, 2));
    for (int x = 6; x > -8; x--) {
      track.connect(pos(x, 2), pos(x - 1, 2));
    }
    Map<RailBlockPos, List<StopMarks.Mark>> marks =
        Map.of(pos(-3, 2), List.of(mark(-3, 2)), pos(-5, 0), List.of(mark(-5, 0)));
    return StopMarks.scan(
            track,
            pos(0, 0),
            StopMarks.SEARCH_BLOCKS,
            p -> new StopMarks.RailSigns(false, marks.getOrDefault(p, List.of())),
            p -> true)
        .marks();
  }

  @Test
  void aMarkBeyondAHairpinIsAheadAlongTheTrack() {
    Vector station = new Vector(0.5, 64.0, 0.5);

    StopMarks.Selected east =
        StopMarks.select(scanHairpin(), station, new Vector(1, 0, 0), 4).orElseThrow();
    StopMarks.Selected west =
        StopMarks.select(scanHairpin(), station, new Vector(-1, 0, 0), 4).orElseThrow();

    assertEquals(pos(-3, 2), east.mark().rail(), "往东开：直线投影在车站后方 3 格，沿股道在前方");
    assertEquals(17.0, east.aheadBlocks(), 1e-9, "6 + 2 + 9 格");
    assertEquals(pos(-5, 0), west.mark().rail(), "往西开：发卡弯那块沿股道在身后，不能当成前方 3 格");
    assertEquals(5.0, west.aheadBlocks(), 1e-9);
  }

  @Test
  void marksWithoutAScanPositionFallBackToProjection() {
    Vector station = new Vector(0.5, 64.0, 0.5);

    assertEquals(
        -3.0, StopMarks.aheadOf(mark(-3, 2), station, new Vector(1, 0, 0)), 1e-9, "没扫描过：按直线投影");
    StopMarks.Mark sideways = mark(-3, 2).along(new Vector(0, 0, 1), 17.0);
    assertEquals(
        -3.0,
        StopMarks.aheadOf(sideways, station, new Vector(1, 0, 0)),
        1e-9,
        "出发那一步与行进方向垂直：说不清前后，按直线投影");
  }
}
