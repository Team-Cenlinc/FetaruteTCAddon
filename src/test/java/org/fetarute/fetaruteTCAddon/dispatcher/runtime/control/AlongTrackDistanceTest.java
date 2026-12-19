package org.fetarute.fetaruteTCAddon.dispatcher.runtime.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.OptionalDouble;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.junit.jupiter.api.Test;

/** 一段段往前走量到下一节点，途经各段的尾程记进缓存；走不到、超上限时为空，量不出的也记下。 */
class AlongTrackDistanceTest {

  private static final AlongTrackDistance.Target TARGET =
      new AlongTrackDistance.Target(new UUID(0L, 1L), true, new RailBlockPos(99, 64, 0));

  @Test
  void editsAndSnapshotChangesDropOnlyThatWorld() {
    var service = new org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService();
    var world = org.mockito.Mockito.mock(org.bukkit.World.class);
    UUID id = UUID.randomUUID();
    org.mockito.Mockito.when(world.getUID()).thenReturn(id);
    var initial = AlongTrackDistance.cache(id);
    service.recordTrackSourceChange(UUID.randomUUID());
    assertSame(initial, AlongTrackDistance.cache(id));
    service.recordTrackSourceChange(id);
    var edited = AlongTrackDistance.cache(id);
    assertNotSame(initial.tails, edited.tails);
    assertNotSame(initial.targetRails, edited.targetRails);
    service.putSnapshot(
        world,
        new org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph(
            java.util.Map.of(), java.util.Map.of(), java.util.Set.of()),
        java.time.Instant.EPOCH);
    var activated = AlongTrackDistance.cache(id);
    assertNotSame(edited, activated);
    Object token = new Object();
    service.beginTrackSourceEdit(id, token);
    var dragging = AlongTrackDistance.cache(id);
    assertNotSame(activated, dragging);
    service.endTrackSourceEdit(id, token);
    assertNotSame(dragging, AlongTrackDistance.cache(id));
  }

  private final AtomicLong clock = new AtomicLong();
  private final AlongTrackDistance.TimedCache<AlongTrackDistance.TailKey, Double> tails =
      new AlongTrackDistance.TimedCache<>(clock::get);

  /**
   * 一条直线上首尾相接的轨道段，往 x 增大方向走：第 i 段从上一段的终点到 {@code ends[i]}，轨道方块是 {@code (i, 64, 0)}。目标在第 {@code
   * targetIndex} 段的 {@code target} 处。
   */
  private static final class Line implements AlongTrackDistance.Pieces {
    private final double[] ends;
    private final double target;
    private double position;
    private int index;
    private int advances;
    private int junction = -1;

    @Override
    public boolean atJunction() {
      return index == junction;
    }

    private Line(double[] ends, double target, double head) {
      this.ends = ends;
      this.target = target;
      this.position = head;
      while (index < ends.length - 1 && head >= ends[index]) {
        index++;
      }
    }

    @Override
    public RailBlockPos rail() {
      return new RailBlockPos(index, 64, 0);
    }

    @Override
    public OptionalDouble toTarget(boolean headPiece) {
      if (target >= position) {
        return OptionalDouble.of(target - position);
      }
      return headPiece ? OptionalDouble.of(0.0) : OptionalDouble.empty();
    }

    @Override
    public double toEnd() {
      return ends[index] - position;
    }

    @Override
    public AlongTrackDistance.Exit exit() {
      return AlongTrackDistance.Exit.of(rail(), ends[index], 64.0, 0.0);
    }

    @Override
    public boolean advance() {
      if (index + 1 >= ends.length) {
        return false;
      }
      position = ends[index];
      index++;
      advances++;
      return true;
    }
  }

  private static final double[] THREE = {10.0, 30.0, 60.0};

  private OptionalDouble measure(Line line, int targetIndex, double limit) {
    return AlongTrackDistance.measure(
        line, TARGET, new RailBlockPos(targetIndex, 64, 0), limit, tails);
  }

  @Test
  void aLapBackToAMissedTargetIsTooLongEvenWhenCached() {
    double[] loop = {20, 90, 220};
    assertTrue(measure(new Line(loop, 200, 5), 2, AlongTrackDistance.walkLimit(128)).isEmpty());
    assertTrue(measure(new Line(loop, 200, 8), 2, AlongTrackDistance.walkLimit(128)).isEmpty());
  }

  @Test
  void intermediateSwitchDoesNotCertifyOrCacheItsCurrentBranch() {
    Line line = new Line(THREE, 45, 5);
    line.junction = 1;
    assertTrue(measure(line, 2, 100).isEmpty());
    assertEquals(0, tails.size());
  }

  @Test
  void targetSwitchCanBeMeasuredButNotReusedAfterSwitching() {
    Line line = new Line(THREE, 45, 5);
    line.junction = 2;
    assertEquals(40, measure(line, 2, 100).orElseThrow(), 1e-9);
    assertEquals(0, tails.size());
  }

  @Test
  void movingCloserAfterExceedingTheBudgetAllowsAnotherAttempt() {
    assertTrue(measure(new Line(THREE, 31, 1), 2, 25).isEmpty());
    assertEquals(22, measure(new Line(THREE, 31, 9), 2, 25).orElseThrow(), 1e-9);
  }

  @Test
  void onTheTargetPieceItMeasuresOnThePiece() {
    Line line = new Line(THREE, 45.0, 35.0);
    assertEquals(10.0, measure(line, 2, 1000.0).getAsDouble(), 1e-9);
    assertEquals(0, line.advances);
  }

  @Test
  void itWalksAcrossPiecesToTheTarget() {
    Line line = new Line(THREE, 45.0, 5.0);
    assertEquals(40.0, measure(line, 2, 1000.0).getAsDouble(), 1e-9);
    assertEquals(2, line.advances);
  }

  @Test
  void anotherCallOnTheSamePieceUsesTheCache() {
    measure(new Line(THREE, 45.0, 5.0), 2, 1000.0);
    Line again = new Line(THREE, 45.0, 7.0);
    assertEquals(38.0, measure(again, 2, 1000.0).getAsDouble(), 1e-9);
    assertEquals(0, again.advances, "同一段同一出口不再重走");
  }

  @Test
  void theNextPieceUsesTheTailRecordedOnTheWay() {
    measure(new Line(THREE, 45.0, 5.0), 2, 1000.0);
    Line next = new Line(THREE, 45.0, 12.0);
    assertEquals(33.0, measure(next, 2, 1000.0).getAsDouble(), 1e-9);
    assertEquals(0, next.advances, "途经的段一次走完都记下了");
  }

  /** 超过上限的不用，但尾程是轨道本身的长度，照样记下。 */
  @Test
  void aTotalOverTheLimitIsNotUsedButTheTailsAreKept() {
    assertTrue(measure(new Line(THREE, 45.0, 5.0), 2, 30.0).isEmpty());
    Line again = new Line(THREE, 45.0, 7.0);
    assertEquals(38.0, measure(again, 2, 1000.0).getAsDouble(), 1e-9);
    assertEquals(0, again.advances);
  }

  @Test
  void theWalkStopsAtTheLimit() {
    double[] longPieces = {10.0, 300.0, 600.0};
    Line line = new Line(longPieces, 450.0, 5.0);
    assertTrue(measure(line, 2, 100.0).isEmpty());
    assertEquals(1, line.advances, "走过上限就不再往前走");
  }

  @Test
  void aFailedWalkIsRememberedUntilItExpires() {
    double[] noTarget = {10.0, 30.0};
    assertTrue(measure(new Line(noTarget, 45.0, 5.0), 5, 1000.0).isEmpty());

    Line again = new Line(noTarget, 45.0, 6.0);
    assertTrue(measure(again, 5, 1000.0).isEmpty());
    assertEquals(0, again.advances, "量不出的也记下，不每次重走");

    clock.addAndGet(AlongTrackDistance.CACHE_TTL_NANOS);
    Line expired = new Line(noTarget, 45.0, 6.0);
    assertTrue(measure(expired, 5, 1000.0).isEmpty());
    assertEquals(1, expired.advances, "过期后重走");
  }

  @Test
  void aTargetThatCannotBeMeasuredOnALaterPieceIsEmpty() {
    assertTrue(measure(new Line(THREE, 25.0, 5.0), 2, 1000.0).isEmpty());
  }

  @Test
  void onTheHeadPieceATargetBehindCountsAsPassed() {
    assertEquals(0.0, measure(new Line(THREE, 31.0, 35.0), 2, 1000.0).getAsDouble(), 0.0);
  }

  @Test
  void tooManyPiecesIsEmpty() {
    double[] fine = new double[AlongTrackDistance.MAX_PIECES + 10];
    for (int i = 0; i < fine.length; i++) {
      fine[i] = i + 1.0;
    }
    Line line = new Line(fine, fine.length - 0.5, 0.5);
    assertTrue(measure(line, fine.length - 1, 10_000.0).isEmpty());
    assertEquals(AlongTrackDistance.MAX_PIECES - 1, line.advances);
  }

  @Test
  void piecesThatDoNotMoveStopTheWalk() {
    double[] stuck = {10.0, 10.0, 10.0, 10.0, 10.0, 10.0, 10.0, 20.0};
    assertTrue(measure(new Line(stuck, 15.0, 5.0), 7, 1000.0).isEmpty());
  }

  @Test
  void aFewPiecesThatDoNotMoveAreTolerated() {
    double[] brief = {10.0, 10.0, 10.0, 10.0, 20.0};
    assertEquals(10.0, measure(new Line(brief, 15.0, 5.0), 4, 1000.0).getAsDouble(), 1e-9);
  }

  @Test
  void anUnmeasurablePieceEndIsEmpty() {
    double[] broken = {Double.NaN, 30.0, 60.0};
    assertTrue(measure(new Line(broken, 45.0, 5.0), 2, 1000.0).isEmpty());
  }

  @Test
  void theWalkLimitFollowsTheEdgeLength() {
    assertEquals(0.0, AlongTrackDistance.walkLimit(0L), 0.0);
    assertEquals(0.0, AlongTrackDistance.walkLimit(-5L), 0.0);
    assertEquals(
        100.0 + AlongTrackDistance.WALK_SLACK_BLOCKS, AlongTrackDistance.walkLimit(100L), 0.0);
    assertEquals(AlongTrackDistance.MAX_WALK_BLOCKS, AlongTrackDistance.walkLimit(100_000L), 0.0);
  }

  @Test
  void theCacheForgetsExpiredEntries() {
    AlongTrackDistance.TimedCache<String, Double> cache =
        new AlongTrackDistance.TimedCache<>(clock::get);
    cache.put("a", 1.0);
    clock.addAndGet(AlongTrackDistance.CACHE_TTL_NANOS - 1);
    assertEquals(1.0, cache.get("a"));
    clock.addAndGet(1);
    assertNull(cache.get("a"));
  }

  @Test
  void aFullCacheDoesNotGrowWithoutBound() {
    AlongTrackDistance.TimedCache<Integer, Double> cache =
        new AlongTrackDistance.TimedCache<>(clock::get);
    for (int i = 0; i <= AlongTrackDistance.MAX_CACHE_ENTRIES; i++) {
      cache.put(i, 0.0);
    }
    assertEquals(AlongTrackDistance.MAX_CACHE_ENTRIES, cache.size());
    assertNull(cache.get(0));
    assertEquals(0.0, cache.get(1));
  }
}
