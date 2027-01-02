package org.fetarute.fetaruteTCAddon.dispatcher.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockIds;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockShortfall;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockSplit;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.junit.jupiter.api.Test;

final class ExploredRailEdgeAccumulatorTest {

  private static final RailFootprintCell START = new RailFootprintCell(0, 64, 0);
  private static final RailFootprintCell MIDDLE_1 = new RailFootprintCell(1, 64, 0);
  private static final RailFootprintCell MIDDLE_2 = new RailFootprintCell(2, 64, 0);
  private static final RailFootprintCell END = new RailFootprintCell(3, 64, 0);
  private static final RailFootprintCell DETOUR = new RailFootprintCell(2, 64, 5);

  @Test
  void oneUncapturedCandidateMakesMergedPhysicalFootprintIncomplete() {
    RailFootprintCell captured = new RailFootprintCell(1, 64, 1);
    RailFootprintCell partial = new RailFootprintCell(2, 64, 2);
    ExploredRailEdgeAccumulator accumulator = new ExploredRailEdgeAccumulator();
    accumulator.recordCandidate(12, Set.of(captured), true);
    accumulator.recordCandidate(18, Set.of(partial), false);

    ExploredRailEdge result = accumulator.snapshot(true);

    assertEquals(12, result.lengthBlocks());
    assertEquals(Set.of(captured, partial), result.footprint().cells());
    assertFalse(result.footprint().complete());
  }

  @Test
  void incompleteTraversalEvidenceCannotPublishCapturedCandidateAsExact() {
    ExploredRailEdgeAccumulator accumulator = new ExploredRailEdgeAccumulator();
    accumulator.recordCandidate(12, Set.of(new RailFootprintCell(1, 64, 1)), true);

    assertFalse(accumulator.snapshot(false).footprint().complete());
  }

  @Test
  void singleCandidateKeepsItsSplit() {
    AutoBlockSplit split = split(200);
    ExploredRailEdgeAccumulator accumulator = new ExploredRailEdgeAccumulator();
    accumulator.recordCandidate(
        200, Set.of(START, MIDDLE_1, END), true, Optional.of(split), Set.of(MIDDLE_1));

    assertEquals(Optional.of(split), accumulator.snapshot(true).autoBlockSplit());
  }

  @Test
  void identicalInteriorKeepsTheShortestCandidatesSplit() {
    // 两个方向走同一条线：后一条少记了起点节点自己的轨道段，但中间轨迹相同
    AutoBlockSplit longer = split(210);
    AutoBlockSplit shorter = split(200);
    ExploredRailEdgeAccumulator accumulator = new ExploredRailEdgeAccumulator();
    accumulator.recordCandidate(
        210,
        Set.of(START, MIDDLE_1, MIDDLE_2, END),
        true,
        Optional.of(longer),
        Set.of(MIDDLE_1, MIDDLE_2));
    accumulator.recordCandidate(
        200,
        Set.of(MIDDLE_1, MIDDLE_2, END),
        true,
        Optional.of(shorter),
        Set.of(MIDDLE_2, MIDDLE_1));

    ExploredRailEdge result = accumulator.snapshot(true);

    assertEquals(200, result.lengthBlocks());
    assertEquals(Optional.of(shorter), result.autoBlockSplit());
  }

  @Test
  void reverseWinnerKeepsTheOtherCandidatesEntranceAtTheCorrectEnd() {
    var forward = split(210);
    var reverse =
        new AutoBlockSplit(
            NodeId.of("B"),
            forward.anchors(),
            List.of(100, 100),
            List.of(Set.of(END, MIDDLE_1), Set.of(MIDDLE_1)));
    var accumulator = new ExploredRailEdgeAccumulator();
    accumulator.recordEndpoint(forward.from(), Set.of(START));
    accumulator.recordEndpoint(reverse.from(), Set.of(END));
    accumulator.recordCandidate(
        210, Set.of(START, MIDDLE_1, END), true, Optional.of(forward), Set.of(MIDDLE_1));
    accumulator.recordCandidate(
        200, Set.of(MIDDLE_1, END), true, Optional.of(reverse), Set.of(MIDDLE_1));

    var kept = accumulator.snapshot(true).autoBlockSplit().orElseThrow();
    assertEquals(reverse.from(), kept.from());
    assertEquals(reverse.lengths(), kept.lengths());
    assertEquals(List.of(Set.of(END, MIDDLE_1), Set.of(MIDDLE_1, START)), kept.cells());
  }

  @Test
  void shortestSplitIsKeptRegardlessOfArrivalOrder() {
    AutoBlockSplit shorter = split(200);
    AutoBlockSplit longer = split(210);
    AutoBlockSplit tie = split(200);
    ExploredRailEdgeAccumulator accumulator = new ExploredRailEdgeAccumulator();
    accumulator.recordCandidate(
        200, Set.of(START, MIDDLE_1, END), true, Optional.of(shorter), Set.of(MIDDLE_1));
    accumulator.recordCandidate(
        210, Set.of(START, MIDDLE_1, END), true, Optional.of(longer), Set.of(MIDDLE_1));
    accumulator.recordCandidate(
        200, Set.of(START, MIDDLE_1, END), true, Optional.of(tie), Set.of(MIDDLE_1));

    assertSame(shorter, accumulator.snapshot(true).autoBlockSplit().orElseThrow(), "等长时保留先到的");
  }

  @Test
  void differingInteriorDropsTheSplit() {
    ExploredRailEdgeAccumulator accumulator = new ExploredRailEdgeAccumulator();
    accumulator.recordCandidate(
        200,
        Set.of(START, MIDDLE_1, MIDDLE_2, END),
        true,
        Optional.of(split(200)),
        Set.of(MIDDLE_1, MIDDLE_2));
    accumulator.recordCandidate(
        220,
        Set.of(START, MIDDLE_1, DETOUR, END),
        true,
        Optional.of(split(220)),
        Set.of(MIDDLE_1, DETOUR));

    ExploredRailEdge result = accumulator.snapshot(true);

    assertTrue(result.autoBlockSplit().isEmpty());
    assertEquals(200, result.lengthBlocks());
    assertEquals(Set.of(START, MIDDLE_1, MIDDLE_2, DETOUR, END), result.footprint().cells());
  }

  @Test
  void uncapturedCandidateDropsTheSplit() {
    ExploredRailEdgeAccumulator accumulator = new ExploredRailEdgeAccumulator();
    accumulator.recordCandidate(
        200, Set.of(START, MIDDLE_1, END), true, Optional.of(split(200)), Set.of(MIDDLE_1));
    accumulator.recordCandidate(
        210, Set.of(START, MIDDLE_1, END), false, Optional.of(split(210)), Set.of(MIDDLE_1));

    assertTrue(accumulator.snapshot(true).autoBlockSplit().isEmpty());
  }

  @Test
  void candidateWithoutCellsCountsAsUncapturedAndDropsTheSplit() {
    ExploredRailEdgeAccumulator accumulator = new ExploredRailEdgeAccumulator();
    accumulator.recordCandidate(200, Set.of(), true, Optional.of(split(200)), Set.of());

    assertTrue(accumulator.snapshot(true).autoBlockSplit().isEmpty());
  }

  @Test
  void candidateRecordedWithoutInteriorCountsAsDifferentTrack() {
    ExploredRailEdgeAccumulator accumulator = new ExploredRailEdgeAccumulator();
    accumulator.recordCandidate(
        200, Set.of(START, MIDDLE_1, END), true, Optional.of(split(200)), Set.of(MIDDLE_1));
    accumulator.recordCandidate(210, Set.of(START, MIDDLE_1, END), true);

    assertTrue(accumulator.snapshot(true).autoBlockSplit().isEmpty());
  }

  @Test
  void aSplitDroppedForDifferentTracksIsReportedAsAShortfall() {
    ExploredRailEdgeAccumulator accumulator = new ExploredRailEdgeAccumulator();
    accumulator.recordCandidate(
        200,
        Set.of(START, MIDDLE_1, MIDDLE_2, END),
        true,
        Optional.of(split(200)),
        Set.of(MIDDLE_1, MIDDLE_2));
    accumulator.recordCandidate(
        220,
        Set.of(START, MIDDLE_1, DETOUR, END),
        true,
        Optional.of(split(220)),
        Set.of(MIDDLE_1, DETOUR));

    AutoBlockShortfall shortfall = accumulator.snapshot(true).autoBlockShortfall().orElseThrow();

    assertEquals(1, shortfall.wanted());
    assertEquals(0, shortfall.placed());
    assertEquals(Set.of(AutoBlockShortfall.Reason.TRACKS_DIFFER), shortfall.reasons());
    assertEquals(
        Optional.of(new RailBlockPos(100, 64, 0)), shortfall.location(), "方案切够了时核对位置取它的闭塞点");
  }

  @Test
  void aSplitDroppedForAnUncapturedWalkIsReportedAsAShortfall() {
    ExploredRailEdgeAccumulator accumulator = new ExploredRailEdgeAccumulator();
    accumulator.recordCandidate(
        200, Set.of(START, MIDDLE_1, END), true, Optional.of(split(200)), Set.of(MIDDLE_1));
    accumulator.recordCandidate(
        210, Set.of(START, MIDDLE_1, END), false, Optional.of(split(210)), Set.of(MIDDLE_1));

    assertEquals(
        Set.of(AutoBlockShortfall.Reason.FOOTPRINT_INCOMPLETE),
        accumulator.snapshot(true).autoBlockShortfall().orElseThrow().reasons());
  }

  @Test
  void theShortestCandidatesShortfallTravelsWithItsSplit() {
    AutoBlockShortfall partial =
        new AutoBlockShortfall(2, 1, Set.of(AutoBlockShortfall.Reason.SIGNED), Optional.empty());
    ExploredRailEdgeAccumulator accumulator = new ExploredRailEdgeAccumulator();
    accumulator.recordCandidate(
        210, Set.of(START, MIDDLE_1, END), true, Optional.of(split(210)), Set.of(MIDDLE_1));
    accumulator.recordCandidate(
        200,
        Set.of(START, MIDDLE_1, END),
        true,
        Optional.of(split(200)),
        Optional.of(partial),
        Set.of(MIDDLE_1));

    ExploredRailEdge result = accumulator.snapshot(true);

    assertEquals(
        200, result.autoBlockSplit().orElseThrow().lengths().stream().mapToInt(i -> i).sum());
    assertEquals(Optional.of(partial), result.autoBlockShortfall());
  }

  @Test
  void aDroppedPartialSplitKeepsItsReasonsAndCountsNothingPlaced() {
    AutoBlockShortfall partial =
        new AutoBlockShortfall(2, 1, Set.of(AutoBlockShortfall.Reason.SIGNED), Optional.empty());
    ExploredRailEdgeAccumulator accumulator = new ExploredRailEdgeAccumulator();
    accumulator.recordCandidate(
        200,
        Set.of(START, MIDDLE_1, MIDDLE_2, END),
        true,
        Optional.of(split(200)),
        Optional.of(partial),
        Set.of(MIDDLE_1, MIDDLE_2));
    accumulator.recordCandidate(
        220,
        Set.of(START, MIDDLE_1, DETOUR, END),
        true,
        Optional.of(split(220)),
        Set.of(MIDDLE_1, DETOUR));

    AutoBlockShortfall shortfall = accumulator.snapshot(true).autoBlockShortfall().orElseThrow();

    assertEquals(2, shortfall.wanted());
    assertEquals(0, shortfall.placed());
    assertEquals(
        Set.of(AutoBlockShortfall.Reason.SIGNED, AutoBlockShortfall.Reason.TRACKS_DIFFER),
        shortfall.reasons());
    assertEquals(
        Optional.of(new RailBlockPos(100, 64, 0)), shortfall.location(), "少切记录说不出位置时同样取闭塞点");
  }

  private static AutoBlockSplit split(int length) {
    RailBlockPos anchor = new RailBlockPos(length / 2, 64, 0);
    return new AutoBlockSplit(
        NodeId.of("A"),
        List.of(new AutoBlockSplit.Anchor(AutoBlockIds.nodeIdFor("world", anchor), anchor)),
        List.of(length / 2, length - length / 2),
        List.of(Set.of(START, MIDDLE_1), Set.of(MIDDLE_1, END)));
  }
}
