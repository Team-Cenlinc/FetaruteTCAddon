package org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.ExploredRailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.junit.jupiter.api.Test;

/** 组图时执行切分：子区间首尾相接、长度与足迹取自方案；只合并重名点两侧，方向错误时保留原边。 */
class AutoBlockSplitterTest {

  private static final NodeId A = NodeId.of("A");
  private static final NodeId B = NodeId.of("B");
  private static final NodeId C = NodeId.of("C");
  private static final NodeId D = NodeId.of("D");
  private static final RailBlockPos BLOCK_1 = new RailBlockPos(100, 64, 0);
  private static final RailBlockPos BLOCK_2 = new RailBlockPos(200, 64, 0);
  private static final NodeId N1 = AutoBlockIds.nodeIdFor("world", BLOCK_1);
  private static final NodeId N2 = AutoBlockIds.nodeIdFor("world", BLOCK_2);

  @Test
  void splitReplacesTheEdgeWithChainedSubEdges() {
    EdgeId ab = EdgeId.undirected(A, B);
    AutoBlockSplit split =
        new AutoBlockSplit(
            A,
            List.of(anchor(N1, BLOCK_1), anchor(N2, BLOCK_2)),
            List.of(100, 101, 99),
            List.of(cells(0, 100), cells(100, 200), cells(200, 300)));
    ExploredRailEdge edge =
        new ExploredRailEdge(300, footprint(true, 0, 100, 200, 300), Optional.of(split));

    AutoBlockSplitter.Result result = AutoBlockSplitter.apply(Map.of(ab, edge), Set.of(A, B));

    assertFalse(result.edges().containsKey(ab));
    assertEquals(
        Set.of(EdgeId.undirected(A, N1), EdgeId.undirected(N1, N2), EdgeId.undirected(N2, B)),
        result.edges().keySet());
    assertSubEdge(result, A, N1, 100, cells(0, 100));
    assertSubEdge(result, N1, N2, 101, cells(100, 200));
    assertSubEdge(result, N2, B, 99, cells(200, 300));
    assertEquals(Map.of(N1, BLOCK_1, N2, BLOCK_2), result.autoNodes());
  }

  @Test
  void splitStartingFromTheOtherEndpointFollowsItsOrientation() {
    EdgeId ab = EdgeId.undirected(A, B);
    AutoBlockSplit split =
        new AutoBlockSplit(
            B, List.of(anchor(N1, BLOCK_1)), List.of(10, 290), List.of(cells(1), cells(2)));
    ExploredRailEdge edge = new ExploredRailEdge(300, footprint(true, 1, 2), Optional.of(split));

    AutoBlockSplitter.Result result = AutoBlockSplitter.apply(Map.of(ab, edge), Set.of(A, B));

    assertSubEdge(result, B, N1, 10, cells(1));
    assertSubEdge(result, N1, A, 290, cells(2));
  }

  @Test
  void subEdgesInheritParentCompletenessAndFormatVersion() {
    EdgeId ab = EdgeId.undirected(A, B);
    AutoBlockSplit split =
        new AutoBlockSplit(
            A, List.of(anchor(N1, BLOCK_1)), List.of(150, 150), List.of(cells(1), cells(2)));
    RailEdgeFootprint parent = new RailEdgeFootprint(7, false, cells(1, 2));
    ExploredRailEdge edge = new ExploredRailEdge(300, parent, Optional.of(split));

    AutoBlockSplitter.Result result = AutoBlockSplitter.apply(Map.of(ab, edge), Set.of(A, B));

    result
        .edges()
        .values()
        .forEach(
            subEdge -> {
              assertFalse(subEdge.footprint().complete());
              assertEquals(7, subEdge.footprint().formatVersion());
            });
  }

  @Test
  void anchorUsedByTwoSplitsLeavesBothEdgesUnsplit() {
    EdgeId ab = EdgeId.undirected(A, B);
    EdgeId cd = EdgeId.undirected(C, D);
    ExploredRailEdge abEdge = splitEdge(A, N1, BLOCK_1);
    ExploredRailEdge cdEdge = splitEdge(C, N1, BLOCK_1);

    AutoBlockSplitter.Result result =
        AutoBlockSplitter.apply(Map.of(ab, abEdge, cd, cdEdge), Set.of(A, B, C, D));

    assertEquals(Set.of(ab, cd), result.edges().keySet());
    assertEquals(300, result.edges().get(ab).lengthBlocks());
    assertEquals(abEdge.footprint(), result.edges().get(ab).footprint());
    assertTrue(result.autoNodes().isEmpty());
  }

  @Test
  void consecutiveConflictsPreserveReverseOrderAndAllFootprints() {
    var block3 = new RailBlockPos(300, 64, 0);
    var block4 = new RailBlockPos(400, 64, 0);
    var n3 = AutoBlockIds.nodeIdFor("world", block3);
    var n4 = AutoBlockIds.nodeIdFor("world", block4);
    var plan =
        new AutoBlockSplit(
            B,
            List.of(
                anchor(N1, BLOCK_1), anchor(N2, BLOCK_2), anchor(n3, block3), anchor(n4, block4)),
            List.of(99, 100, 101, 98, 102),
            List.of(
                cells(0, 100), cells(100, 200), cells(200, 300), cells(300, 400), cells(400, 500)));
    var result =
        AutoBlockSplitter.apply(
            Map.of(
                EdgeId.undirected(A, B),
                new ExploredRailEdge(
                    500, footprint(true, 0, 100, 200, 300, 400, 500), Optional.of(plan)),
                EdgeId.undirected(C, D),
                splitEdge(C, N2, BLOCK_2)),
            Set.of(A, B, C, D, n3));
    assertEquals(Set.of(N1, n4), result.autoNodes().keySet());
    assertEquals(4, result.edges().size());
    assertSubEdge(result, B, N1, 99, cells(0, 100));
    assertSubEdge(result, N1, n4, 299, cells(100, 200, 300, 400));
    assertSubEdge(result, n4, A, 102, cells(400, 500));
    assertSubEdge(result, C, D, 300, cells(1, 2));
  }

  @Test
  void sharedAnchorDoesNotStopUnrelatedSplits() {
    EdgeId ab = EdgeId.undirected(A, B);
    EdgeId cd = EdgeId.undirected(C, D);
    EdgeId ef = EdgeId.undirected(NodeId.of("E"), NodeId.of("F"));

    AutoBlockSplitter.Result result =
        AutoBlockSplitter.apply(
            Map.of(
                ab,
                splitEdge(A, N1, BLOCK_1),
                cd,
                splitEdge(C, N1, BLOCK_1),
                ef,
                splitEdge(NodeId.of("E"), N2, BLOCK_2)),
            Set.of(A, B, C, D, NodeId.of("E"), NodeId.of("F")));

    assertFalse(result.edges().containsKey(ef));
    assertEquals(Map.of(N2, BLOCK_2), result.autoNodes());
  }

  @Test
  void anchorCollidingWithExistingNodeLeavesEdgeUnsplit() {
    EdgeId ab = EdgeId.undirected(A, B);

    AutoBlockSplitter.Result result =
        AutoBlockSplitter.apply(Map.of(ab, splitEdge(A, N1, BLOCK_1)), Set.of(A, B, N1));

    assertEquals(Set.of(ab), result.edges().keySet());
    assertTrue(result.autoNodes().isEmpty());
  }

  @Test
  void splitWhoseStartIsNotAnEndpointLeavesEdgeUnsplit() {
    EdgeId ab = EdgeId.undirected(A, B);

    AutoBlockSplitter.Result result =
        AutoBlockSplitter.apply(Map.of(ab, splitEdge(C, N1, BLOCK_1)), Set.of(A, B));

    assertEquals(Set.of(ab), result.edges().keySet());
    assertEquals(300, result.edges().get(ab).lengthBlocks());
    assertTrue(result.autoNodes().isEmpty());
  }

  @Test
  void resultEdgesNeverCarryASplit() {
    EdgeId ab = EdgeId.undirected(A, B);
    EdgeId cd = EdgeId.undirected(C, D);
    EdgeId bc = EdgeId.undirected(B, C);

    AutoBlockSplitter.Result result =
        AutoBlockSplitter.apply(
            Map.of(
                ab,
                splitEdge(A, N1, BLOCK_1),
                cd,
                splitEdge(C, N1, BLOCK_1),
                bc,
                new ExploredRailEdge(5, footprint(true, 9))),
            Set.of(A, B, C, D));

    assertTrue(result.edges().values().stream().allMatch(edge -> edge.autoBlockSplit().isEmpty()));
    assertEquals(5, result.edges().get(bc).lengthBlocks());
  }

  private static ExploredRailEdge splitEdge(NodeId from, NodeId anchor, RailBlockPos block) {
    AutoBlockSplit split =
        new AutoBlockSplit(
            from, List.of(anchor(anchor, block)), List.of(150, 150), List.of(cells(1), cells(2)));
    return new ExploredRailEdge(300, footprint(true, 1, 2), Optional.of(split));
  }

  private static void assertSubEdge(
      AutoBlockSplitter.Result result,
      NodeId from,
      NodeId to,
      int length,
      Set<RailFootprintCell> expectedCells) {
    ExploredRailEdge subEdge = result.edges().get(EdgeId.undirected(from, to));
    assertEquals(length, subEdge.lengthBlocks(), from + " → " + to);
    assertEquals(expectedCells, subEdge.footprint().cells(), from + " → " + to);
    assertTrue(subEdge.footprint().complete(), "完整的原区间切出完整的子区间");
    assertTrue(subEdge.autoBlockSplit().isEmpty());
  }

  private static AutoBlockSplit.Anchor anchor(NodeId nodeId, RailBlockPos block) {
    return new AutoBlockSplit.Anchor(nodeId, block);
  }

  private static RailEdgeFootprint footprint(boolean complete, int... xs) {
    return new RailEdgeFootprint(RailEdgeFootprint.CURRENT_FORMAT_VERSION, complete, cells(xs));
  }

  private static Set<RailFootprintCell> cells(int... xs) {
    Set<RailFootprintCell> cells = new java.util.TreeSet<>();
    for (int x : xs) {
      cells.add(new RailFootprintCell(x, 64, 0));
    }
    return cells;
  }
}
