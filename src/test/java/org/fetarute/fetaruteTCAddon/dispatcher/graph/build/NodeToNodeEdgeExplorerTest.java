package org.fetarute.fetaruteTCAddon.dispatcher.graph.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.SignActionHeader;
import com.bergerkiller.bukkit.tc.controller.components.RailJunction;
import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.controller.components.RailState;
import com.bergerkiller.bukkit.tc.rails.RailLookup.TrackedSign;
import com.bergerkiller.bukkit.tc.rails.type.RailTypeRegular;
import com.bergerkiller.bukkit.tc.utils.TrackWalkingPoint;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.ExploredRailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockSettings;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockShortfall;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockSplitter;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockTrackProbe;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.NodeToNodeEdgeExplorer.WalkerStep;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

final class NodeToNodeEdgeExplorerTest {

  private static final NodeId START = NodeId.of("OP:S:A:3");
  private static final NodeId OTHER = NodeId.of("SWITCHER:world:-141:90:367");
  private static final double LIMIT = 4096.0;

  @Test
  void anyUnresolvedTraversalEvidencePermanentlyDowngradesPhysicalCoverage() {
    NodeToNodeEdgeExplorer explorer =
        new NodeToNodeEdgeExplorer(mock(World.class), Map.of(), message -> {});
    assertTrue(explorer.hasCompleteFootprintEvidence());

    explorer.markFootprintEvidenceIncomplete("invalid-anchor-rail:A");

    assertFalse(explorer.hasCompleteFootprintEvidence());
  }

  @Test
  void walkerBeyondLimitWithoutNodeIsUnterminated() {
    assertEquals(
        WalkerStep.UNTERMINATED, NodeToNodeEdgeExplorer.classifyStep(START, null, 4096.4, LIMIT));
  }

  @Test
  void arrivalOnTheStepThatCrossesTheLimitIsStillAnEdge() {
    assertEquals(
        WalkerStep.ARRIVED, NodeToNodeEdgeExplorer.classifyStep(START, OTHER, 4096.4, LIMIT));
  }

  @Test
  void returningToOwnAnchorIsNotAnArrival() {
    assertEquals(
        WalkerStep.CONTINUE, NodeToNodeEdgeExplorer.classifyStep(START, START, 100.0, LIMIT));
    assertEquals(
        WalkerStep.UNTERMINATED, NodeToNodeEdgeExplorer.classifyStep(START, START, 4097.0, LIMIT));
  }

  @Test
  void walkerWithinLimitContinues() {
    assertEquals(
        WalkerStep.CONTINUE, NodeToNodeEdgeExplorer.classifyStep(START, null, LIMIT, LIMIT));
  }

  @Test
  void defaultLimitIsFarAboveOrdinarySectionLength() {
    assertEquals(4096, EdgeExploreMode.nodeToNode().maxDistanceBlocks());
  }

  @Test
  void unterminatedDirectionsKeepEachLegAndDoNotDowngradeCoverage() {
    NodeToNodeEdgeExplorer explorer =
        new NodeToNodeEdgeExplorer(mock(World.class), Map.of(), message -> {});
    UnterminatedDirection otherLeg =
        new UnterminatedDirection(OTHER, new RailBlockPos(-150, 90, 900));
    UnterminatedDirection startEast =
        new UnterminatedDirection(START, new RailBlockPos(10, 90, 190));
    UnterminatedDirection startWest =
        new UnterminatedDirection(START, new RailBlockPos(-400, 90, 190));

    explorer.recordUnterminatedDirection(otherLeg);
    explorer.recordUnterminatedDirection(startEast);
    explorer.recordUnterminatedDirection(startWest);
    explorer.recordUnterminatedDirection(startEast);

    assertTrue(explorer.hasCompleteFootprintEvidence());
    assertEquals(List.of(startWest, startEast, otherLeg), explorer.unterminatedDirections());
  }

  @Test
  void buildOutcomeDefaultsAndCopiesUnterminatedDirections() {
    RailGraphBuildResult result = mock(RailGraphBuildResult.class);
    RailGraphBuildOutcome withoutDirections =
        new RailGraphBuildOutcome(result, RailGraphBuildCompletion.COMPLETE, null, null);
    assertEquals(List.of(), withoutDirections.unterminatedDirections());

    List<UnterminatedDirection> directions =
        new java.util.ArrayList<>(
            List.of(new UnterminatedDirection(START, new RailBlockPos(0, 90, 0))));
    RailGraphBuildOutcome outcome =
        new RailGraphBuildOutcome(result, RailGraphBuildCompletion.COMPLETE, null, directions);
    directions.clear();
    assertEquals(1, outcome.unterminatedDirections().size());
  }

  @Test
  void zeroLengthWarningNamesBothNodesAndAnchors() {
    String warning =
        NodeToNodeEdgeExplorer.zeroLengthWarning(
            NodeId.of("SWITCHER:world:-673:41:735"),
            new RailBlockPos(-673, 41, 735),
            NodeId.of("OP:S:B:2"),
            null);
    assertTrue(warning.contains("SWITCHER:world:-673:41:735 (-673, 41, 735)"));
    assertTrue(warning.contains("OP:S:B:2 (?)"));
  }

  @Test
  void adjacentRailsAreOneBlockApartEvenWhenWalkerStartsAtJunctionBoundary() throws Exception {
    assertZeroWalkerDistanceEdge(1, 0);
  }

  @Test
  void differentNodesSharingAnAnchorKeepTheirEdgeAndWarnOnce() throws Exception {
    assertZeroWalkerDistanceEdge(0, 1);
  }

  private static void assertZeroWalkerDistanceEdge(int targetX, int expectedWarnings)
      throws Exception {
    World world = mock(World.class);
    Block start = mock(Block.class);
    Block target = mock(Block.class);
    when(target.getX()).thenReturn(targetX);
    when(world.getBlockAt(0, 0, 0)).thenReturn(start);
    RailPiece piece = mock(RailPiece.class);
    when(piece.getJunctions()).thenReturn(List.of());
    RailState state = mock(RailState.class);
    when(state.clone()).thenReturn(state);
    when(state.position()).thenReturn(new RailPath.Position());
    when(state.railBlock()).thenReturn(start);
    RailPath path = RailPath.create(new Vector(0.2, 0.5, 0.5), new Vector(0.8, 0.5, 0.5));
    List<String> warnings = new ArrayList<>();
    NodeToNodeEdgeExplorer explorer =
        new NodeToNodeEdgeExplorer(
            world,
            Map.of(new RailBlockPos(targetX, 0, 0), OTHER),
            Set.of(),
            EdgeExploreMode.NODE_TO_NODE_MAX_DISTANCE,
            ignored -> {},
            warnings::add);
    explorer.addNode(START, Set.of(new RailBlockPos(0, 0, 0)));

    try (MockedStatic<RailPiece> pieces = mockStatic(RailPiece.class);
        MockedStatic<RailState> states = mockStatic(RailState.class);
        MockedConstruction<TrackWalkingPoint> walkers =
            mockConstruction(
                TrackWalkingPoint.class,
                (walker, context) -> {
                  // TC 的行走状态为公开 final 字段；测试替身不运行实际世界轨道初始化。
                  var stateField = TrackWalkingPoint.class.getField("state");
                  assertTrue(stateField.trySetAccessible());
                  stateField.set(walker, state);
                  walker.currentRailPath = path;
                  when(walker.moveFull())
                      .thenAnswer(
                          ignored -> {
                            when(state.railBlock()).thenReturn(target);
                            return true;
                          });
                })) {
      pieces.when(() -> RailPiece.create(start)).thenReturn(piece);
      states.when(() -> RailState.getSpawnState(piece)).thenReturn(state);
      explorer.step(Long.MAX_VALUE, 10);
    }

    var edge = explorer.getExploredEdges().get(EdgeId.undirected(START, OTHER));
    assertEquals(1, edge.lengthBlocks());
    assertEquals(
        targetX == 0
            ? Set.of(new RailFootprintCell(0, 0, 0))
            : Set.of(new RailFootprintCell(0, 0, 0), new RailFootprintCell(1, 0, 0)),
        edge.footprint().cells());
    assertTrue(edge.footprint().complete());
    assertEquals(expectedWarnings, warnings.size(), "相邻轨道不告警；真实共享锚点两个方向只告警一次");
  }

  /** 两个 TCC 节点直连：walker 一步就从起点段出口进了对端段入口，长度全在两头那两段里。 */
  @Test
  void directlyConnectedTccNodesMeasureTheWholeConnection() throws Exception {
    assertEquals(47, measureDirectConnection(ignored -> Optional.empty()));
  }

  /** 读得到节点坐标时不看方块中心：节点在 x=10，起点段只算 14 格，对端段投影到入口算 0。 */
  @Test
  void aReadableNodePositionIsUsedInsteadOfTheBlockCenter() throws Exception {
    assertEquals(
        14, measureDirectConnection(ignored -> Optional.of(new Vector(10.0, 0.0625, 0.5))));
  }

  /** 节点段跨到节点另一侧的部分不算进本区间，否则相邻区间的足迹大段重合，被当成物理冲突。 */
  @Test
  void aTccFootprintStopsAtTheNodes() throws Exception {
    Set<RailFootprintCell> cells =
        exploreDirectConnection(
                ignored -> Optional.empty(),
                RailPath.create(new Vector(-30.0, 0.0625, 0.5), new Vector(24.0, 0.0625, 0.5)),
                RailPath.create(new Vector(-23.0, 0.0625, 0.5), new Vector(30.0, 0.0625, 0.5)))
            .footprint()
            .cells();

    assertTrue(cells.contains(new RailFootprintCell(0, 0, 0)), () -> cells.toString());
    assertTrue(cells.contains(new RailFootprintCell(47, 0, 0)), () -> cells.toString());
    assertEquals(48, cells.size(), () -> cells.toString());
  }

  private static int measureDirectConnection(
      java.util.function.Function<RailPiece, Optional<Vector>> positions) throws Exception {
    return exploreDirectConnection(
            positions,
            RailPath.create(new Vector(0.5, 0.0625, 0.5), new Vector(24.0, 0.0625, 0.5)),
            RailPath.create(new Vector(-23.0, 0.0625, 0.5), new Vector(0.5, 0.0625, 0.5)))
        .lengthBlocks();
  }

  private static ExploredRailEdge exploreDirectConnection(
      java.util.function.Function<RailPiece, Optional<Vector>> positions,
      RailPath startPath,
      RailPath targetPath)
      throws Exception {
    return exploreDirectConnection(positions, startPath, targetPath, AutoBlockSettings.disabled());
  }

  /** 两个 TCC 节点直连、中间没有别的轨道段：按间隔该切却切不了，少切记录要一路带到区间证据上，并给出核对位置。 */
  @Test
  void directlyConnectedTccNodesReportNoInteriorTrack() throws Exception {
    ExploredRailEdge edge =
        exploreDirectConnection(
            ignored -> Optional.empty(),
            RailPath.create(new Vector(0.5, 0.0625, 0.5), new Vector(24.0, 0.0625, 0.5)),
            RailPath.create(new Vector(-23.0, 0.0625, 0.5), new Vector(0.5, 0.0625, 0.5)),
            new AutoBlockSettings(true, AutoBlockSettings.MIN_SPACING_BLOCKS));

    assertTrue(edge.autoBlockSplit().isEmpty());
    AutoBlockShortfall shortfall = edge.autoBlockShortfall().orElseThrow();
    assertEquals(1, shortfall.wanted());
    assertEquals(0, shortfall.placed());
    assertEquals(Set.of(AutoBlockShortfall.Reason.NO_INTERIOR_TRACK), shortfall.reasons());
    assertTrue(
        Set.of(new RailBlockPos(0, 0, 0), new RailBlockPos(47, 0, 0))
            .contains(shortfall.location().orElseThrow()),
        () -> "核对位置应是两端节点之一的轨道方块: " + shortfall.location());
  }

  private static ExploredRailEdge exploreDirectConnection(
      java.util.function.Function<RailPiece, Optional<Vector>> positions,
      RailPath startPath,
      RailPath targetPath,
      AutoBlockSettings autoBlock)
      throws Exception {
    World world = mock(World.class);
    Block start = mock(Block.class);
    Block target = mock(Block.class);
    when(target.getX()).thenReturn(47);
    when(world.getBlockAt(0, 0, 0)).thenReturn(start);
    RailPiece piece = mock(RailPiece.class);
    when(piece.getJunctions()).thenReturn(List.of());
    // 两个方向的 walker 各有各的状态。两个节点相距 47 格，分界在 24 格处：起点段走到 24，对端段从 24 走到 47。
    RailState state = mock(RailState.class);
    RailState reversed = mock(RailState.class);
    when(state.clone()).thenReturn(reversed);
    for (RailState each : List.of(state, reversed)) {
      when(each.position()).thenReturn(new RailPath.Position());
      when(each.railBlock()).thenReturn(start);
      when(each.railPiece()).thenReturn(piece);
      when(each.positionLocation()).thenReturn(new Location(world, 24.0, 0.0625, 0.5));
    }
    NodeToNodeEdgeExplorer explorer =
        new NodeToNodeEdgeExplorer(
            world,
            Map.of(new RailBlockPos(47, 0, 0), OTHER),
            Set.of(),
            EdgeExploreMode.NODE_TO_NODE_MAX_DISTANCE,
            ignored -> {},
            ignored -> {},
            autoBlock,
            AutoBlockTrackProbe.NONE);
    explorer.spansConnections(ignored -> true);
    explorer.nodePositions(positions);
    explorer.addNode(START, Set.of(new RailBlockPos(0, 0, 0)));

    try (MockedStatic<RailPiece> pieces = mockStatic(RailPiece.class);
        MockedStatic<RailState> states = mockStatic(RailState.class);
        MockedConstruction<TrackWalkingPoint> walkers =
            mockConstruction(
                TrackWalkingPoint.class,
                (walker, context) -> {
                  var stateField = TrackWalkingPoint.class.getField("state");
                  assertTrue(stateField.trySetAccessible());
                  RailState own = (RailState) context.arguments().get(0);
                  stateField.set(walker, own);
                  walker.currentRailPath = startPath;
                  when(walker.moveFull())
                      .thenAnswer(
                          ignored -> {
                            when(own.railBlock()).thenReturn(target);
                            walker.currentRailPath = targetPath;
                            return true;
                          });
                })) {
      pieces.when(() -> RailPiece.create(start)).thenReturn(piece);
      states.when(() -> RailState.getSpawnState(piece)).thenReturn(state);
      explorer.step(Long.MAX_VALUE, 10);
    }

    return explorer.getExploredEdges().get(EdgeId.undirected(START, OTHER));
  }

  /** 道岔从西邻轨经起点向东、从东邻轨直接向东，都与起点向东的直轨相同。中途绕行仍须放弃切分。 */
  @ParameterizedTest
  @CsvSource({"-1,false", "1,false", "-1,true", "1,true"})
  void switcherApproachIsOutsideTheSection(int neighborX, boolean detour) throws Exception {
    World world = mock(World.class);
    when(world.getName()).thenReturn("Towny");
    when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
    Block start = mock(Block.class);
    Block adjacent = mock(Block.class);
    when(adjacent.getX()).thenReturn(neighborX);
    when(start.getRelative(any(BlockFace.class))).thenReturn(start);
    when(start.getRelative(neighborX < 0 ? BlockFace.WEST : BlockFace.EAST)).thenReturn(adjacent);
    when(world.getBlockAt(0, 0, 0)).thenReturn(start);
    RailPiece piece = mock(RailPiece.class);
    RailPiece neighbor = mock(RailPiece.class);
    when(piece.block()).thenReturn(start);
    when(neighbor.block()).thenReturn(adjacent);
    var regular = mock(RailTypeRegular.class);
    when(piece.type()).thenReturn(regular);
    when(neighbor.type()).thenReturn(regular);
    RailState direct = mock(RailState.class);
    RailState fallback = mock(RailState.class);
    when(direct.clone()).thenReturn(direct);
    when(direct.position()).thenReturn(new RailPath.Position());
    when(fallback.cloneAndInvertMotion()).thenReturn(fallback);
    var origin = new RailBlockPos(0, 0, 0);
    var probe = mock(AutoBlockTrackProbe.class);
    when(probe.resolvesUniquely(any(), any())).thenReturn(true);
    var explorer =
        new NodeToNodeEdgeExplorer(
            world,
            Map.of(origin, OTHER, new RailBlockPos(48, 0, 0), START),
            Set.of(OTHER),
            LIMIT,
            ignored -> {},
            ignored -> {},
            new AutoBlockSettings(true, 32),
            probe);
    explorer.addNode(OTHER, Set.of(origin));
    RailPath path = RailPath.create(new Vector(0.1, 0.5, 0.5), new Vector(0.9, 0.5, 0.5));
    try (var pieces = mockStatic(RailPiece.class);
        var states = mockStatic(RailState.class);
        var walkers =
            mockConstruction(
                TrackWalkingPoint.class,
                (walker, context) -> {
                  // TC 第一次 moveFull 原地报告起点。分别从 0 和相邻轨道启动，到 48 停止。
                  boolean approach = context.arguments().get(0) == fallback;
                  var state = mock(RailState.class);
                  var stateField = TrackWalkingPoint.class.getField("state");
                  assertTrue(stateField.trySetAccessible());
                  stateField.set(walker, state);
                  walker.currentRailPath = path;
                  var block = mock(Block.class);
                  int from = approach ? neighborX : 0;
                  var x = new AtomicInteger(from);
                  when(state.railBlock()).thenReturn(block);
                  when(state.railPiece()).thenReturn(piece);
                  when(block.getX()).thenAnswer(call -> x.get());
                  when(block.getZ())
                      .thenAnswer(call -> approach && detour && x.get() == 20 ? 1 : 0);
                  var steps = new AtomicInteger();
                  when(walker.moveFull())
                      .thenAnswer(
                          call -> {
                            int step = steps.getAndIncrement();
                            x.set(from + step);
                            walker.movedTotal = step;
                            return x.get() <= 48;
                          });
                })) {
      pieces.when(() -> RailPiece.create(start)).thenReturn(piece);
      pieces.when(() -> RailPiece.create(adjacent)).thenReturn(neighbor);
      states.when(() -> RailState.getSpawnState(piece)).thenReturn(direct);
      states.when(() -> RailState.getSpawnState(neighbor)).thenReturn(fallback);
      explorer.step(Long.MAX_VALUE);
      assertEquals(4, walkers.constructed().size());
    }
    var edge = explorer.getExploredEdges().get(EdgeId.undirected(START, OTHER));
    assertEquals(48 - Math.max(0, neighborX), edge.lengthBlocks());
    assertTrue(
        edge.footprint().cells().contains(new RailFootprintCell(neighborX, 0, 0)),
        "联锁仍保留每条探索候选的原始足迹");
    if (detour) {
      assertTrue(edge.autoBlockSplit().isEmpty());
      assertTrue(
          edge.autoBlockShortfall()
              .orElseThrow()
              .reasons()
              .contains(AutoBlockShortfall.Reason.TRACKS_DIFFER));
    } else {
      assertTrue(edge.autoBlockSplit().isPresent(), () -> edge.autoBlockShortfall().toString());
      assertEquals(1, edge.autoBlockSplit().orElseThrow().anchors().size());
      var split = AutoBlockSplitter.apply(explorer.getExploredEdges(), Set.of(OTHER, START));
      var anchor = edge.autoBlockSplit().orElseThrow().anchors().get(0).nodeId();
      var near = split.edges().get(EdgeId.undirected(OTHER, anchor)).footprint().cells();
      var far = split.edges().get(EdgeId.undirected(START, anchor)).footprint().cells();
      var entrance = new RailFootprintCell(Math.min(0, neighborX), 0, 0);
      assertTrue(near.contains(entrance), "切分后道岔端仍须包含所有入口足迹");
      assertFalse(far.contains(entrance), "入口不属于另一端");
      var union = new HashSet<>(near);
      union.addAll(far);
      assertEquals(edge.footprint().cells(), union);
    }
  }

  /** 走到的 TCC 分岔上一块道岔牌子都没有就记下它的轨道方块；挂了寻路道岔、或不是 TCC 轨道都不记。 */
  @Test
  void aTccJunctionWithoutASwitcherSignIsListed() throws Exception {
    assertEquals(
        List.of(new RailBlockPos(47, 0, 0)), exploreIntoJunction(true).missingSwitcherJunctions());
    assertEquals(
        List.of(), exploreIntoJunction(true, sign("switcher", "")).missingSwitcherJunctions());
    assertEquals(List.of(), exploreIntoJunction(false).missingSwitcherJunctions());
  }

  /** 寻路道岔与写了条件或 tag 的道岔都算挂了；节点牌子不扳道岔，不算。 */
  @Test
  void onlyASwitcherSignCountsAsSwitchingTheJunction() {
    assertFalse(NodeToNodeEdgeExplorer.junctionWithoutSwitcher(2, new TrackedSign[0]));
    assertTrue(NodeToNodeEdgeExplorer.junctionWithoutSwitcher(3, new TrackedSign[0]));
    assertTrue(NodeToNodeEdgeExplorer.junctionWithoutSwitcher(3, null));
    assertTrue(
        NodeToNodeEdgeExplorer.junctionWithoutSwitcher(
            3, new TrackedSign[] {sign("waypoint", "OP:S:A:1")}));
    assertFalse(
        NodeToNodeEdgeExplorer.junctionWithoutSwitcher(
            3, new TrackedSign[] {sign("switcher", "")}));
    assertFalse(
        NodeToNodeEdgeExplorer.junctionWithoutSwitcher(
            4, new TrackedSign[] {sign("waypoint", "OP:S:A:1"), sign("switcher", "tag")}));
  }

  private static TrackedSign sign(String action, String thirdLine) {
    SignActionHeader header = mock(SignActionHeader.class);
    when(header.isTrain()).thenReturn(true);
    TrackedSign sign = mock(TrackedSign.class);
    when(sign.getHeader()).thenReturn(header);
    when(sign.getLine(1)).thenReturn(action);
    when(sign.getLine(2)).thenReturn(thirdLine);
    when(sign.getLine(3)).thenReturn("");
    return sign;
  }

  /** 从普通段出发一步走进对端节点：对端是三岔的轨道段，挂着给定的牌子。 */
  private static NodeToNodeEdgeExplorer exploreIntoJunction(boolean tcc, TrackedSign... signs)
      throws Exception {
    World world = mock(World.class);
    Block start = mock(Block.class);
    Block target = mock(Block.class);
    when(target.getX()).thenReturn(47);
    when(world.getBlockAt(0, 0, 0)).thenReturn(start);
    RailPiece piece = mock(RailPiece.class);
    when(piece.getJunctions()).thenReturn(List.of());
    RailPiece junction = mock(RailPiece.class);
    when(junction.getJunctions())
        .thenReturn(
            List.of(
                new RailJunction("1", new RailPath.Position()),
                new RailJunction("2", new RailPath.Position()),
                new RailJunction("3", new RailPath.Position())));
    when(junction.signs()).thenReturn(signs);
    RailState state = mock(RailState.class);
    RailState reversed = mock(RailState.class);
    when(state.clone()).thenReturn(reversed);
    for (RailState each : List.of(state, reversed)) {
      when(each.position()).thenReturn(new RailPath.Position());
      when(each.railBlock()).thenReturn(start);
      when(each.railPiece()).thenReturn(piece);
      when(each.positionLocation()).thenReturn(new Location(world, 24.0, 0.0625, 0.5));
    }
    NodeToNodeEdgeExplorer explorer =
        new NodeToNodeEdgeExplorer(
            world,
            Map.of(new RailBlockPos(47, 0, 0), OTHER),
            Set.of(),
            EdgeExploreMode.NODE_TO_NODE_MAX_DISTANCE,
            ignored -> {},
            ignored -> {},
            AutoBlockSettings.disabled(),
            AutoBlockTrackProbe.NONE);
    explorer.spansConnections(ignored -> tcc);
    explorer.nodePositions(ignored -> Optional.empty());
    explorer.addNode(START, Set.of(new RailBlockPos(0, 0, 0)));

    try (MockedStatic<RailPiece> pieces = mockStatic(RailPiece.class);
        MockedStatic<RailState> states = mockStatic(RailState.class);
        MockedConstruction<TrackWalkingPoint> walkers =
            mockConstruction(
                TrackWalkingPoint.class,
                (walker, context) -> {
                  var stateField = TrackWalkingPoint.class.getField("state");
                  assertTrue(stateField.trySetAccessible());
                  RailState own = (RailState) context.arguments().get(0);
                  stateField.set(walker, own);
                  walker.currentRailPath =
                      RailPath.create(new Vector(0.5, 0.0625, 0.5), new Vector(24.0, 0.0625, 0.5));
                  when(walker.moveFull())
                      .thenAnswer(
                          ignored -> {
                            when(own.railBlock()).thenReturn(target);
                            when(own.railPiece()).thenReturn(junction);
                            walker.currentRailPath =
                                RailPath.create(
                                    new Vector(-23.0, 0.0625, 0.5), new Vector(0.5, 0.0625, 0.5));
                            return true;
                          });
                })) {
      pieces.when(() -> RailPiece.create(start)).thenReturn(piece);
      states.when(() -> RailState.getSpawnState(piece)).thenReturn(state);
      explorer.step(Long.MAX_VALUE, 10);
    }
    return explorer;
  }

  /** 步数只在几何距离不足一格时兜底：原版斜线轨道每块只有约 0.707 格，按步数取大值会把斜线区间放大约 41%。 */
  @Test
  void railStepsOnlyFloorASubBlockDistance() {
    assertEquals(141.4, NodeToNodeEdgeExplorer.measuredDistance(141.4, 200), 1.0e-9, "斜线按几何长度");
    assertEquals(35.0, NodeToNodeEdgeExplorer.measuredDistance(35.0, 35), 1.0e-9);
    assertEquals(1.0, NodeToNodeEdgeExplorer.measuredDistance(0.0, 1), 1.0e-9, "从接点出发跨进相邻轨道算一格");
    assertEquals(1.0, NodeToNodeEdgeExplorer.measuredDistance(0.3, 2), 1.0e-9);
    assertEquals(0.0, NodeToNodeEdgeExplorer.measuredDistance(0.0, 0), 1.0e-9);
  }
}
