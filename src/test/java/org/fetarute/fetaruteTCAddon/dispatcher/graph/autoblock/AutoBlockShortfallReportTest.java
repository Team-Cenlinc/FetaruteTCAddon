package org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.ExploredRailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.junit.jupiter.api.Test;

/** 少切汇报以组好的图为准：方案被组图放弃要报冲突，被跨股道过滤的区间不报。 */
class AutoBlockShortfallReportTest {

  private static final NodeId A = NodeId.of("OP:S:AAA:1");
  private static final NodeId B = NodeId.of("OP:S:BBB:1");
  private static final EdgeId AB = EdgeId.undirected(A, B);
  private static final RailBlockPos ANCHOR = new RailBlockPos(100, 64, 0);
  private static final NodeId AUTO = AutoBlockIds.nodeIdFor("world", ANCHOR);
  private static final RailEdgeFootprint FOOTPRINT =
      new RailEdgeFootprint(
          RailEdgeFootprint.CURRENT_FORMAT_VERSION, true, Set.of(new RailFootprintCell(0, 64, 0)));
  private static final AutoBlockShortfall NOTHING_PLACED =
      new AutoBlockShortfall(
          1, 0, Set.of(AutoBlockShortfall.Reason.SIGNED), Optional.of(new RailBlockPos(5, 64, 0)));

  @Test
  void anUnsplitSectionStillInTheGraphIsReported() {
    Map<EdgeId, ExploredRailEdge> explored =
        Map.of(
            AB,
            new ExploredRailEdge(202, FOOTPRINT, Optional.empty(), Optional.of(NOTHING_PLACED)));

    List<AutoBlockShortfallReport> reports =
        AutoBlockShortfallReport.collect(explored, graphWith(AB));

    assertEquals(List.of(new AutoBlockShortfallReport(AB, 202, NOTHING_PLACED)), reports);
  }

  @Test
  void aSplitTheGraphDidNotApplyIsReportedAsAConflict() {
    Map<EdgeId, ExploredRailEdge> explored =
        Map.of(AB, new ExploredRailEdge(202, FOOTPRINT, Optional.of(split()), Optional.empty()));

    AutoBlockShortfall shortfall =
        AutoBlockShortfallReport.collect(explored, graphWith(AB)).get(0).shortfall();

    assertEquals(1, shortfall.wanted());
    assertEquals(0, shortfall.placed());
    assertEquals(Set.of(AutoBlockShortfall.Reason.ANCHOR_CONFLICT), shortfall.reasons());
    assertEquals(Optional.of(ANCHOR), shortfall.location());
  }

  @Test
  void aConflictPointsAtTheSharedBlockPointNotTheFirstOne() {
    NodeId c = NodeId.of("OP:S:CCC:1");
    NodeId d = NodeId.of("OP:S:DDD:1");
    RailBlockPos shared = new RailBlockPos(200, 64, 0);
    AutoBlockSplit.Anchor sharedAnchor =
        new AutoBlockSplit.Anchor(AutoBlockIds.nodeIdFor("world", shared), shared);
    AutoBlockSplit twoPoints =
        new AutoBlockSplit(
            A,
            List.of(new AutoBlockSplit.Anchor(AUTO, ANCHOR), sharedAnchor),
            List.of(100, 100, 100),
            List.of(Set.of(), Set.of(), Set.of()));
    AutoBlockSplit onePoint =
        new AutoBlockSplit(
            c, List.of(sharedAnchor), List.of(100, 100), List.of(Set.of(), Set.of()));
    Map<EdgeId, ExploredRailEdge> explored =
        Map.of(
            AB,
            new ExploredRailEdge(300, FOOTPRINT, Optional.of(twoPoints)),
            EdgeId.undirected(c, d),
            new ExploredRailEdge(200, FOOTPRINT, Optional.of(onePoint)));

    List<AutoBlockShortfallReport> reports =
        AutoBlockShortfallReport.collect(explored, graphWith(AB, EdgeId.undirected(c, d)));

    assertEquals(2, reports.size());
    reports.forEach(
        report ->
            assertEquals(Optional.of(shared), report.shortfall().location(), "两条区间都指向重叠的闭塞点"));
    assertEquals(
        List.of(1, 2),
        reports.stream().map(report -> report.shortfall().wanted()).sorted().toList());
  }

  @Test
  void anAppliedSplitIsReportedOnlyWhenItFellShort() {
    AutoBlockShortfall partial =
        new AutoBlockShortfall(2, 1, Set.of(AutoBlockShortfall.Reason.NO_ROOM), Optional.empty());
    RailGraph applied = graphWith(EdgeId.undirected(A, AUTO), EdgeId.undirected(AUTO, B));

    assertTrue(
        AutoBlockShortfallReport.collect(
                Map.of(AB, new ExploredRailEdge(202, FOOTPRINT, Optional.of(split()))), applied)
            .isEmpty());
    assertEquals(
        List.of(new AutoBlockShortfallReport(AB, 202, partial)),
        AutoBlockShortfallReport.collect(
            Map.of(
                AB,
                new ExploredRailEdge(202, FOOTPRINT, Optional.of(split()), Optional.of(partial))),
            applied));
  }

  @Test
  void aSectionFilteredOutOfTheGraphIsNotReported() {
    Map<EdgeId, ExploredRailEdge> explored =
        Map.of(
            AB,
            new ExploredRailEdge(
                202, FOOTPRINT, Optional.of(split()), Optional.of(NOTHING_PLACED)));

    assertTrue(AutoBlockShortfallReport.collect(explored, graphWith()).isEmpty());
  }

  private static AutoBlockSplit split() {
    return new AutoBlockSplit(
        A,
        List.of(new AutoBlockSplit.Anchor(AUTO, ANCHOR)),
        List.of(101, 101),
        List.of(Set.of(), Set.of()));
  }

  private static RailGraph graphWith(EdgeId... edges) {
    Set<EdgeId> present = Set.of(edges);
    RailGraph graph = mock(RailGraph.class);
    when(graph.findEdge(any()))
        .thenAnswer(
            invocation ->
                present.contains(invocation.<EdgeId>getArgument(0))
                    ? Optional.of(mock(RailEdge.class))
                    : Optional.empty());
    return graph;
  }
}
