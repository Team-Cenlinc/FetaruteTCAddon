package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import org.bukkit.block.BlockFace;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** {@link TrainCartsRuntimeHandle} 的实时轨道足迹回归测试。 */
@DisplayName("TrainCartsRuntimeHandle 实时轨道足迹")
class TrainCartsRuntimeHandleTest {

  @Test
  @DisplayName("完整 tracked rail block 证据应在 RailPath 不可用时保守覆盖全部方块")
  void completeTrackedRailBlocksProvidePhysicalFootprintWhenRailPathsAreUnavailable() {
    LiveRailFootprintObservation observation =
        TrainCartsRuntimeHandle.trackedRailBlockFootprint(
            List.of(
                new RailBlockPos(502, 74, 996),
                new RailBlockPos(501, 74, 996),
                new RailBlockPos(502, 74, 996)));

    assertTrue(observation.available());
    assertEquals(
        Set.of(new RailFootprintCell(501, 74, 996), new RailFootprintCell(502, 74, 996)),
        observation.cells().orElseThrow());
  }

  @Test
  @DisplayName("缺失 tracked rail block 不能伪造物理清空证明")
  void missingTrackedRailBlocksRemainFailClosed() {
    LiveRailFootprintObservation observation =
        TrainCartsRuntimeHandle.trackedRailBlockFootprint(List.of());

    assertFalse(observation.available());
    assertEquals(
        LiveRailFootprintObservation.FailureReason.FOOTPRINT_EMPTY, observation.failureReason());
  }

  /** 车头不在寻路节点上：不折返的一头里取走到节点加寻路距离最短的那个方向，寻不到路的一头不算。 */
  @Test
  @DisplayName("车头不在寻路节点上：不折返的一头里取总距离最短的")
  void launchHeadsForTheNearestNodeOnTheShortestOnwardRoute() {
    TrainCartsRuntimeHandle.SearchedRoute ahead = route(BlockFace.EAST, 23.0, 180.0, false);
    TrainCartsRuntimeHandle.SearchedRoute behind = route(BlockFace.WEST, 42.0, 300.0, false);
    TrainCartsRuntimeHandle.SearchedRoute lost =
        new TrainCartsRuntimeHandle.SearchedRoute(
            BlockFace.NORTH, 5.0, OptionalDouble.empty(), false);

    assertEquals(
        Optional.of(BlockFace.EAST),
        TrainCartsRuntimeHandle.pickSearchedDirection(List.of(behind, lost, ahead)));
    assertTrue(
        TrainCartsRuntimeHandle.pickSearchedDirection(List.of(lost)).isEmpty(), "哪头都寻不到路：交给回退判定");
  }

  /** 停在站台上、站点节点在车头身后（车身底下），前方 64 格内没有节点：只找到身后那个，从它去目的地要原路穿过车身往前——往前开，不往后开。 */
  @Test
  @DisplayName("只找到身后要折返的节点：往它的反方向开")
  void aNodeBehindWhoseRouteTurnsBackSendsTheTrainForward() {
    assertEquals(
        Optional.of(BlockFace.NORTH),
        TrainCartsRuntimeHandle.pickSearchedDirection(
            List.of(route(BlockFace.SOUTH, 9.0, 87.0, true))));
    assertEquals(
        Optional.of(BlockFace.NORTH),
        TrainCartsRuntimeHandle.pickSearchedDirection(
            List.of(
                route(BlockFace.SOUTH, 9.0, 87.0, true),
                route(BlockFace.NORTH, 60.0, 30.0, false))),
        "前方也找到不折返的节点：照常往前");
  }

  /** 走进节点经过的接口：直轨上是身后那头，进道岔时是进岔那头（往北的岔线不是进来的接口）。 */
  @Test
  @DisplayName("走进节点经过的接口取朝外方向与行进方向最相反的那个")
  void theEnteredJunctionIsTheOneFacingAgainstTheMotion() {
    List<TrainCartsRuntimeHandle.JunctionFace> straight =
        List.of(
            new TrainCartsRuntimeHandle.JunctionFace("n", 0, -1),
            new TrainCartsRuntimeHandle.JunctionFace("s", 0, 1));
    assertEquals(Optional.of("n"), TrainCartsRuntimeHandle.enteredThrough(straight, 0, 1), "往南走进来");

    List<TrainCartsRuntimeHandle.JunctionFace> switcher =
        List.of(
            new TrainCartsRuntimeHandle.JunctionFace("w", -1, 0),
            new TrainCartsRuntimeHandle.JunctionFace("e", 1, 0),
            new TrainCartsRuntimeHandle.JunctionFace("n", 0, -1));
    assertEquals(Optional.of("w"), TrainCartsRuntimeHandle.enteredThrough(switcher, 1, 0), "往东进岔");
    assertTrue(TrainCartsRuntimeHandle.enteredThrough(straight, 0, 0).isEmpty(), "没有行进方向：读不出");
  }

  /** 走到下一站要先绕开再折回去：连线指向来路，只有沿轨道走才知道该往哪头开。 */
  @Test
  void theWayThatReachesTheNodeWinsOverTheStraightLine() {
    OptionalDouble neverGetsThere = OptionalDouble.empty();

    assertEquals(
        Optional.of(BlockFace.NORTH_EAST),
        TrainCartsRuntimeHandle.pickWalkedDirection(
            OptionalDouble.of(282.0), neverGetsThere, BlockFace.NORTH_EAST, BlockFace.SOUTH_WEST),
        "目的地在前方");
    assertEquals(
        Optional.of(BlockFace.SOUTH_WEST),
        TrainCartsRuntimeHandle.pickWalkedDirection(
            neverGetsThere, OptionalDouble.of(119.0), BlockFace.NORTH_EAST, BlockFace.SOUTH_WEST),
        "目的地在身后：要调头");
    assertTrue(
        TrainCartsRuntimeHandle.pickWalkedDirection(
                neverGetsThere, neverGetsThere, BlockFace.NORTH_EAST, BlockFace.SOUTH_WEST)
            .isEmpty(),
        "两头都走不到：交给后面的猜测");
  }

  /** 环线两头都走得到：取近的那头，一样近不调头。 */
  @Test
  void onALoopTheNearerWayWins() {
    assertEquals(
        Optional.of(BlockFace.SOUTH),
        TrainCartsRuntimeHandle.pickWalkedDirection(
            OptionalDouble.of(300.0), OptionalDouble.of(100.0), BlockFace.NORTH, BlockFace.SOUTH));
    assertEquals(
        Optional.of(BlockFace.NORTH),
        TrainCartsRuntimeHandle.pickWalkedDirection(
            OptionalDouble.of(100.0), OptionalDouble.of(300.0), BlockFace.NORTH, BlockFace.SOUTH));
    assertEquals(
        Optional.of(BlockFace.NORTH),
        TrainCartsRuntimeHandle.pickWalkedDirection(
            OptionalDouble.of(100.0), OptionalDouble.of(100.0), BlockFace.NORTH, BlockFace.SOUTH));
  }

  /** TCC 一段就可能上百格：不能因为一段超过普通轨道的寻路距离就放弃。 */
  @Test
  void aLongConnectionIsWalkedToItsNode() {
    FakeTrack track = new FakeTrack(List.of(141.0, 141.0), 1);

    assertEquals(OptionalDouble.of(282.0), TrainCartsRuntimeHandle.walkUntilNode(track));
  }

  @Test
  void aTrackThatEndsNeverReachesTheNode() {
    FakeTrack track = new FakeTrack(List.of(40.0, 80.0), -1);

    assertEquals(OptionalDouble.empty(), TrainCartsRuntimeHandle.walkUntilNode(track));
    assertEquals(3, track.steps, "走完两段再试一次才知道到头");
  }

  @Test
  void theWalkStopsAtTheDistanceLimit() {
    FakeTrack track =
        new FakeTrack(List.of(TrainCartsRuntimeHandle.TRACK_WALK_MAX_BLOCKS + 1.0), 0);

    assertEquals(OptionalDouble.empty(), TrainCartsRuntimeHandle.walkUntilNode(track));
  }

  /** 普通轨道一格一段：走不到也不能无休止地走下去。 */
  @Test
  void theWalkStopsAtTheSectionLimit() {
    List<Double> blockBySection =
        java.util.Collections.nCopies(TrainCartsRuntimeHandle.TRACK_WALK_MAX_SECTIONS + 50, 1.0);
    FakeTrack track = new FakeTrack(blockBySection, -1);

    assertEquals(OptionalDouble.empty(), TrainCartsRuntimeHandle.walkUntilNode(track));
    assertEquals(TrainCartsRuntimeHandle.TRACK_WALK_MAX_SECTIONS, track.steps);
  }

  @Test
  void aRailMatchesItsNodeExactlyOrJustAboveARealSign() {
    SignNodeRegistry.SignNodeInfo node =
        new SignNodeRegistry.SignNodeInfo(
            new SignNodeDefinition(
                NodeId.of("SURN:S:LOR:1"),
                NodeType.STATION,
                Optional.empty(),
                Optional.empty(),
                Optional.empty()),
            UUID.randomUUID(),
            "world",
            247,
            120,
            172);

    assertTrue(TrainCartsRuntimeHandle.railAtNode(247, 120, 172, node), "TCC 节点登记的就是轨道");
    assertTrue(TrainCartsRuntimeHandle.railAtNode(247, 122, 172, node), "实体牌子在轨道下方两格");
    assertFalse(TrainCartsRuntimeHandle.railAtNode(190, 100, -29, node), "别的站");
    assertFalse(TrainCartsRuntimeHandle.railAtNode(247, 124, 172, node), "正上方另一层的轨道");
    assertFalse(TrainCartsRuntimeHandle.railAtNode(249, 120, 172, node), "旁边的并行线");
    assertFalse(TrainCartsRuntimeHandle.railAtNode(247, 120, 174, node), "旁边的并行线");
  }

  /** 一段段走的假轨道：{@code sections} 是每段的长度，{@code nodeAt} 是走到第几段（0 起）时到节点。 */
  private static final class FakeTrack implements TrainCartsRuntimeHandle.TrackSteps {
    private final List<Double> sections;
    private final int nodeAt;
    private int section = -1;
    private double walked;
    private int steps;

    FakeTrack(List<Double> sections, int nodeAt) {
      this.sections = sections;
      this.nodeAt = nodeAt;
    }

    @Override
    public boolean next() {
      steps++;
      section++;
      if (section >= sections.size()) {
        return false;
      }
      walked += sections.get(section);
      return true;
    }

    @Override
    public boolean atNode() {
      return section == nodeAt;
    }

    @Override
    public double walked() {
      return walked;
    }
  }

  private static TrainCartsRuntimeHandle.SearchedRoute route(
      BlockFace direction, double walked, double routed, boolean reverses) {
    return new TrainCartsRuntimeHandle.SearchedRoute(
        direction, walked, OptionalDouble.of(routed), reverses);
  }
}
