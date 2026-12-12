package org.fetarute.fetaruteTCAddon.coupler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.coasters.CoasterRailType;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.controller.components.RailState;
import com.bergerkiller.bukkit.tc.rails.type.RailType;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.junit.jupiter.api.Test;

/** TCC 上车厢与走行点实际压着的方块，以及按它查区间。 */
class CarCellsTest {

  @Test
  void aSegmentCoversEveryBlockItPassesIncludingClippedCorners() {
    Set<RailFootprintCell> straight = new TreeSet<>();
    CarCells.addSegment(straight, new Vector(0.5, 64.5, 0.5), new Vector(3.5, 64.5, 0.5));
    assertEquals(Set.of(cell(0, 0), cell(1, 0), cell(2, 0), cell(3, 0)), straight);

    Set<RailFootprintCell> diagonal = new TreeSet<>();
    CarCells.addSegment(diagonal, new Vector(0.2, 64.5, 0.3), new Vector(1.8, 64.5, 1.3));
    assertEquals(Set.of(cell(0, 0), cell(1, 0), cell(1, 1)), diagonal, "斜穿过 (1, 0) 的一角：两头的方块之外它也算");

    Set<RailFootprintCell> point = new TreeSet<>();
    CarCells.addSegment(point, new Vector(5.5, 64.5, 5.5), new Vector(5.5, 64.5, 5.5));
    assertEquals(Set.of(cell(5, 5)), point, "同一点只记它所在的方块");

    Set<RailFootprintCell> broken = new TreeSet<>();
    CarCells.addSegment(broken, new Vector(Double.NaN, 64, 0), new Vector(1, 64, 0));
    assertTrue(broken.isEmpty());
  }

  @Test
  void theBodyRunsFromEndToEndThroughTheWheels() {
    Vector center = new Vector(10.5, 64.5, 0.5);
    Vector east = new Vector(2, 0, 0);

    assertEquals(
        Set.of(
            cell(7, 0), cell(8, 0), cell(9, 0), cell(10, 0), cell(11, 0), cell(12, 0), cell(13, 0)),
        CarCells.body(center, east, 3.0, List.of()));

    Set<RailFootprintCell> curved =
        CarCells.body(
            new Vector(0.5, 64.5, 0.5),
            new Vector(1, 0, 0),
            4.0,
            List.of(new Vector(3.5, 64.5, 2.5), new Vector(-2.5, 64.5, 2.5)));
    assertTrue(curved.contains(cell(0, 0)), "中心");
    assertTrue(curved.contains(cell(3, 2)), "弯道上的轮对");
    assertTrue(curved.contains(cell(-3, 2)), "弯道上的轮对");
    assertTrue(curved.contains(cell(4, 0)), "端部");
    assertTrue(curved.contains(cell(-4, 0)), "端部");

    assertTrue(CarCells.body(center, new Vector(0, 0, 0), 3.0, List.of()).isEmpty(), "没有朝向");
    assertTrue(CarCells.body(center, east, Double.NaN, List.of()).isEmpty());
  }

  /** 停在 TCC 道岔附近支线上的车：轨道方块是道岔节点的方块，连着进路；按车身实际压着的方块查才知道它不在进路上。 */
  @Test
  void aCarStandingOnATccBranchIsNoLongerTakenForTheSwitch() {
    EdgeId depotToSwitch = edge("D", "SW");
    EdgeId switchToPlatform = edge("SW", "P");
    EdgeId switchToOtherDepot = edge("SW", "D2");
    Set<EdgeId> route = Set.of(depotToSwitch, switchToPlatform);
    RailFootprintCell switchBlock = cell(0, 0);
    RailFootprintCell sharedNearSwitch = cell(2, 0);
    RailFootprintCell branchOnly = cell(10, 3);
    Map<RailFootprintCell, Set<EdgeId>> index =
        Map.of(
            switchBlock, Set.of(depotToSwitch, switchToPlatform, switchToOtherDepot),
            sharedNearSwitch, Set.of(switchToPlatform, switchToOtherDepot),
            branchOnly, Set.of(switchToOtherDepot));
    Function<RailFootprintCell, Set<EdgeId>> edgesForCell =
        cell -> index.getOrDefault(cell, Set.of());

    Set<EdgeId> oldWay = CarCells.edgesUnder(edgesForCell, switchBlock, Set.of());
    assertFalse(
        ApproachRules.obstacleOffRoute(route, Set.of(depotToSwitch), oldWay), "只按轨道方块：当成压着进路");

    Set<EdgeId> onBranch = CarCells.edgesUnder(edgesForCell, switchBlock, Set.of(branchOnly));
    assertEquals(Set.of(switchToOtherDepot), onBranch);
    assertTrue(
        ApproachRules.obstacleOffRoute(route, Set.of(depotToSwitch), onBranch), "车身全在支线上：不挡路");

    Set<EdgeId> overhanging =
        CarCells.edgesUnder(edgesForCell, switchBlock, Set.of(branchOnly, sharedNearSwitch));
    assertFalse(
        ApproachRules.obstacleOffRoute(route, Set.of(depotToSwitch), overhanging),
        "车身伸过道岔口压到进路上：照样挡路");

    Set<RailFootprintCell> unknown = new HashSet<>(Set.of(cell(50, 50)));
    assertEquals(
        index.get(switchBlock),
        CarCells.edgesUnder(edgesForCell, switchBlock, unknown),
        "实际位置一个区间也查不到：照旧按轨道方块");
  }

  /** 碰到的车：车身有一格查不到区间（那段进路没进足迹索引）时并上轨道方块的结果，不把它当成不挡路。 */
  @Test
  void aHitCarOverAnUnindexedRouteStillBlocks() {
    EdgeId depotToSwitch = edge("D", "SW");
    EdgeId switchToPlatform = edge("SW", "P");
    EdgeId switchToOtherDepot = edge("SW", "D2");
    Set<EdgeId> route = Set.of(depotToSwitch, switchToPlatform);
    RailFootprintCell switchBlock = cell(0, 0);
    RailFootprintCell onUnindexedPlatformEdge = cell(6, 0);
    RailFootprintCell branchOnly = cell(10, 3);
    Map<RailFootprintCell, Set<EdgeId>> index =
        Map.of(
            switchBlock, Set.of(depotToSwitch, switchToPlatform, switchToOtherDepot),
            branchOnly, Set.of(switchToOtherDepot));
    Function<RailFootprintCell, Set<EdgeId>> edgesForCell =
        cell -> index.getOrDefault(cell, Set.of());

    Set<EdgeId> partlyUnknown =
        CarCells.edgesUnderBody(
            edgesForCell, switchBlock, Set.of(onUnindexedPlatformEdge, branchOnly));
    assertFalse(
        ApproachRules.obstacleOffRoute(route, Set.of(depotToSwitch), partlyUnknown),
        "车身有一格查不到：并上轨道方块，照样挡路");

    Set<EdgeId> allKnown = CarCells.edgesUnderBody(edgesForCell, switchBlock, Set.of(branchOnly));
    assertEquals(Set.of(switchToOtherDepot), allKnown, "车身每格都查得到：只用车身的结果");
    assertEquals(
        index.get(switchBlock),
        CarCells.edgesUnderBody(edgesForCell, switchBlock, Set.of()),
        "普通轨道：按轨道方块");
  }

  @Test
  void onlyTccRailCountsAsTcc() {
    RailState tcc = mock(RailState.class);
    RailPiece tccPiece = mock(RailPiece.class);
    when(tccPiece.type()).thenReturn(mock(CoasterRailType.class));
    when(tcc.railPiece()).thenReturn(tccPiece);
    RailState vanilla = mock(RailState.class);
    RailPiece vanillaPiece = mock(RailPiece.class);
    when(vanillaPiece.type()).thenReturn(mock(RailType.class));
    when(vanilla.railPiece()).thenReturn(vanillaPiece);

    assertTrue(CarCells.onTcc(tcc));
    assertFalse(CarCells.onTcc(vanilla));
    assertFalse(CarCells.onTcc((RailState) null));
  }

  private static RailFootprintCell cell(int x, int z) {
    return new RailFootprintCell(x, 64, z);
  }

  private static EdgeId edge(String a, String b) {
    return EdgeId.undirected(NodeId.of(a), NodeId.of(b));
  }
}
