package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

import com.bergerkiller.bukkit.common.entity.type.CommonMinecart;
import com.bergerkiller.bukkit.common.wrappers.LongHashSet;
import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Minecart;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverInterrupt;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.RecordingControlAuthority;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** {@link TrainCartsRuntimeHandle} 的实时轨道足迹回归测试。 */
@DisplayName("TrainCartsRuntimeHandle 实时轨道足迹")
class TrainCartsRuntimeHandleTest {

  /** 过牌回调可能在一次物理更新的第五分之一步执行，调度必须读整拍速度。 */
  @Test
  void usesWholeTickSpeedDuringPhysicsSubsteps() {
    MinecartGroup group;
    try (var ignored = mockConstruction(LongHashSet.class)) {
      group = mock(MinecartGroup.class);
    }
    var head = member(mock(World.class), mock(PersistentDataContainer.class));
    when(group.head()).thenAnswer(invocation -> head);
    when(head.getRealSpeed()).thenReturn(120 / 72.0);
    assertEquals(120 / 72.0, new TrainCartsRuntimeHandle(group).currentSpeedBlocksPerTick());
  }

  /** 共享停车保留当前位置，其他强停仍撤销位移。两者都必须立即停车并保留驾驶动作。 */
  @Test
  void hardStopsPreserveReasonForDriver() {
    MinecartGroup group;
    try (var ignored = mockConstruction(LongHashSet.class)) {
      group = mock(MinecartGroup.class);
    }
    var properties = mock(TrainProperties.class);
    when(group.getProperties()).thenReturn(properties);
    var authority = new RecordingControlAuthority().control(properties);
    var handle = new TrainCartsRuntimeHandle(group, authority);
    handle.stopForSection();
    handle.stopHard();
    verify(group).stop(false);
    verify(group).stop(true);
    verify(group, never()).getActions();
    assertEquals(
        List.of(DriverInterrupt.SECTION_STOP, DriverInterrupt.EMERGENCY_INSTANT),
        authority.interrupts());
  }

  /** 属性属于整列，实体可能分区块落盘。车头更新而车尾缺失或仍是旧版时不能采信。 */
  @Test
  void departureProofRequiresEveryLiveCartInTheSameWorld() {
    MinecartGroup group;
    try (var ignored = mockConstruction(LongHashSet.class)) {
      group = mock(MinecartGroup.class);
    }
    var world = mock(World.class);
    var properties = mock(TrainProperties.class);
    when(group.getWorld()).thenReturn(world);
    when(group.isValid()).thenReturn(true);
    when(group.size()).thenReturn(2);
    when(group.getProperties()).thenReturn(properties);
    when(properties.size()).thenReturn(2);
    var head = mock(PersistentDataContainer.class);
    var tail = mock(PersistentDataContainer.class);
    var carts = List.of(member(world, head), member(world, tail));
    when(group.iterator()).thenAnswer(inv -> carts.iterator());
    var handle = new TrainCartsRuntimeHandle(group);
    handle.saveStationDepartureProof("current");
    var key =
        Objects.requireNonNull(NamespacedKey.fromString("fetarutetcaddon:station_departure_v1"));
    verify(head).set(key, PersistentDataType.STRING, "current");
    verify(tail).set(key, PersistentDataType.STRING, "current");
    when(head.get(key, PersistentDataType.STRING)).thenReturn("current");
    assertTrue(handle.stationDepartureProof().isEmpty());
    when(tail.get(key, PersistentDataType.STRING)).thenReturn("old", "current");
    assertTrue(handle.stationDepartureProof().isEmpty());
    assertEquals(Optional.of("current"), handle.stationDepartureProof());
    when(properties.size()).thenReturn(3);
    assertTrue(handle.stationDepartureProof().isEmpty());
    when(properties.size()).thenReturn(2);
    when(group.getWorld()).thenReturn(mock(World.class));
    assertTrue(handle.stationDepartureProof().isEmpty());
  }

  private static MinecartMember<?> member(World world, PersistentDataContainer data) {
    MinecartMember<?> member = mock(MinecartMember.class);
    CommonMinecart<?> wrapper = mock(CommonMinecart.class);
    var cart = mock(Minecart.class);
    doReturn(wrapper).when(member).getEntity();
    doReturn(cart).when(wrapper).getEntity();
    when(cart.getWorld()).thenReturn(world);
    when(cart.isValid()).thenReturn(true);
    when(cart.getPersistentDataContainer()).thenReturn(data);
    return member;
  }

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

  /** TCC 的接口在连接中点，方向是中点的切线。LAC 往 LOR 车头朝东北，连接中点却偏南：出口是沿行进方向那头时，要取车头朝东北的方向，否则起动校正把车调头开回来路。 */
  @Test
  @DisplayName("长段轨道上取车头朝出口那头的行进方向")
  void onALongSectionTheHeadsOwnDirectionTowardTheExitIsUsed() {
    assertEquals(
        Optional.of(BlockFace.NORTH_EAST),
        TrainCartsRuntimeHandle.sectionEndTowardJunction(
            0.0, 40_000.0, BlockFace.NORTH_EAST, BlockFace.SOUTH_WEST));
  }

  @Test
  @DisplayName("出口在身后那头时朝反方向")
  void anExitBehindTheHeadIsReachedByGoingBack() {
    assertEquals(
        Optional.of(BlockFace.SOUTH_WEST),
        TrainCartsRuntimeHandle.sectionEndTowardJunction(
            40_000.0, 0.0, BlockFace.NORTH_EAST, BlockFace.SOUTH_WEST));
  }

  /** 分岔的另一条分支：两头都不是这个接口，这里判不了。 */
  @Test
  @DisplayName("出口不在当前路径上时判不了")
  void anExitOnAnotherBranchIsNotDecidedHere() {
    assertEquals(
        Optional.empty(),
        TrainCartsRuntimeHandle.sectionEndTowardJunction(
            900.0, 900.0, BlockFace.NORTH_EAST, BlockFace.SOUTH_WEST));
  }

  /** 普通轨道的接口就在脚下：接口的方向和车头一致，保持原样。 */
  @Test
  @DisplayName("接口离车够远才另算方向")
  void onlyAFarJunctionNeedsTheDirectionWorkedOut() {
    assertFalse(TrainCartsRuntimeHandle.junctionFarFromTrain(1.0));
    assertFalse(TrainCartsRuntimeHandle.junctionFarFromTrain(16.0));
    assertTrue(TrainCartsRuntimeHandle.junctionFarFromTrain(16.5));
  }

  /** U 形轨道上两个接口的方向可能朝同一边，只有位置分得清从哪头进来。 */
  @Test
  @DisplayName("长段轨道按刚走进来时的位置判接口")
  void aLongSectionIsEnteredThroughTheNearbyJunction() {
    assertEquals(
        Optional.of("1"),
        TrainCartsRuntimeHandle.enteredByPosition(
            List.of(
                new TrainCartsRuntimeHandle.JunctionGap("1", 0.5),
                new TrainCartsRuntimeHandle.JunctionGap("2", 10_000.0))));
    assertEquals(
        Optional.of("2"),
        TrainCartsRuntimeHandle.enteredByPosition(
            List.of(
                new TrainCartsRuntimeHandle.JunctionGap("1", 10_000.0),
                new TrainCartsRuntimeHandle.JunctionGap("2", 0.5))));
  }

  /** 普通轨道的接口都在脚下：位置分不出来，交给方向判断。 */
  @Test
  @DisplayName("接口都在脚下时不按位置判")
  void junctionsUnderTheTrainAreNotDecidedByPosition() {
    assertEquals(
        Optional.empty(),
        TrainCartsRuntimeHandle.enteredByPosition(
            List.of(
                new TrainCartsRuntimeHandle.JunctionGap("1", 0.1),
                new TrainCartsRuntimeHandle.JunctionGap("2", 1.0))));
  }

  /** 两个接口都离得远：不知道从哪进来的，同样交给方向判断。 */
  @Test
  @DisplayName("接口都离得远时不按位置判")
  void junctionsFarAwayAreNotDecidedByPosition() {
    assertEquals(
        Optional.empty(),
        TrainCartsRuntimeHandle.enteredByPosition(
            List.of(
                new TrainCartsRuntimeHandle.JunctionGap("1", 900.0),
                new TrainCartsRuntimeHandle.JunctionGap("2", 10_000.0))));
  }

  /** 车已在目的地这段轨道上：过了节点就只有身后那头走得到。 */
  @Test
  @DisplayName("只有一头走得到节点就朝那头")
  void theWayThatReachesTheNodeWins() {
    assertEquals(
        Optional.of(BlockFace.SOUTH),
        TrainCartsRuntimeHandle.pickWalkedDirection(
            OptionalDouble.empty(), OptionalDouble.of(30.0), BlockFace.NORTH, BlockFace.SOUTH));
    assertEquals(
        Optional.of(BlockFace.NORTH),
        TrainCartsRuntimeHandle.pickWalkedDirection(
            OptionalDouble.of(30.0), OptionalDouble.empty(), BlockFace.NORTH, BlockFace.SOUTH));
  }

  @Test
  @DisplayName("两头都到时取近的，一样近不调头")
  void theNearerWayWinsAndATieKeepsGoing() {
    assertEquals(
        Optional.of(BlockFace.SOUTH),
        TrainCartsRuntimeHandle.pickWalkedDirection(
            OptionalDouble.of(90.0), OptionalDouble.of(30.0), BlockFace.NORTH, BlockFace.SOUTH));
    assertEquals(
        Optional.of(BlockFace.NORTH),
        TrainCartsRuntimeHandle.pickWalkedDirection(
            OptionalDouble.of(30.0), OptionalDouble.of(30.0), BlockFace.NORTH, BlockFace.SOUTH));
  }

  @Test
  @DisplayName("两头都走不到时为空")
  void noWayReachesTheNode() {
    assertEquals(
        Optional.empty(),
        TrainCartsRuntimeHandle.pickWalkedDirection(
            OptionalDouble.empty(), OptionalDouble.empty(), BlockFace.NORTH, BlockFace.SOUTH));
  }

  /** 日志里的现场：轨道方块 (144,75)，车头在 (145,67)。 */
  @Test
  @DisplayName("车离轨道方块够远才算长段轨道")
  void aTrainFarFromItsRailBlockIsOnALongSection() {
    assertTrue(TrainCartsRuntimeHandle.farFromRailBlock(144, 75, 145, 67));
    assertTrue(TrainCartsRuntimeHandle.farFromRailBlock(144, 75, 150, 75));
    assertFalse(TrainCartsRuntimeHandle.farFromRailBlock(144, 75, 145, 76));
    assertFalse(TrainCartsRuntimeHandle.farFromRailBlock(144, 75, 146, 73));
  }

  /** TCC 一段可上百格：走完这一段才超限，段尾的节点也算走到了。 */
  @Test
  @DisplayName("长段轨道走完才超限时仍能走到段尾的节点")
  void aLongSectionStillReachesTheNodeAtItsEnd() {
    assertEquals(Optional.of("LOR"), walkToNode(64.0, new double[] {150.0}, "LOR"));
  }

  @Test
  @DisplayName("超过上限还没有节点就不再往前走")
  void theSearchStopsPastTheLimitWithoutANode() {
    assertEquals(
        Optional.empty(), walkToNode(64.0, new double[] {30.0, 70.0, 90.0}, null, null, "FAR"));
  }

  @Test
  @DisplayName("轨道到头也没有节点时为空")
  void aTrackThatEndsHasNoNode() {
    assertEquals(Optional.empty(), walkToNode(64.0, new double[] {10.0, 20.0}, null, null));
  }

  @Test
  @DisplayName("取走到的第一个节点")
  void theFirstNodeReachedWins() {
    assertEquals(Optional.of("NEAR"), walkToNode(64.0, new double[] {10.0, 20.0}, "NEAR", "FAR"));
  }

  /**
   * @param walked 走完每一段后的累计路程
   * @param nodes 每一段上的节点
   */
  private static Optional<String> walkToNode(double limit, double[] walked, String... nodes) {
    int[] section = {-1};
    return TrainCartsRuntimeHandle.firstNodeWithin(
        limit,
        () -> ++section[0] < walked.length,
        () -> walked[section[0]],
        () -> nodes[section[0]]);
  }

  private static TrainCartsRuntimeHandle.SearchedRoute route(
      BlockFace direction, double walked, double routed, boolean reverses) {
    return new TrainCartsRuntimeHandle.SearchedRoute(
        direction, walked, OptionalDouble.of(routed), reverses);
  }

  @Test
  @DisplayName("退路并上整条路径：TCC 的方块链只有节点方块，盖不住连接中段的车身")
  void fallbackAddsTheWholePathToTheTrackedRailBlocks() {
    LiveRailFootprintObservation observation =
        TrainCartsRuntimeHandle.withTrackedRailBlocks(
            Set.of(new RailFootprintCell(10, 64, 0), new RailFootprintCell(20, 64, 0)),
            List.of(new RailBlockPos(0, 64, 0)));

    assertTrue(observation.available());
    assertEquals(
        Set.of(
            new RailFootprintCell(0, 64, 0),
            new RailFootprintCell(10, 64, 0),
            new RailFootprintCell(20, 64, 0)),
        observation.cells().orElseThrow());
  }

  @Test
  @DisplayName("路径没有光栅化结果时退路就是方块链")
  void fallbackWithoutPathCellsIsTheTrackedRailBlocks() {
    LiveRailFootprintObservation observation =
        TrainCartsRuntimeHandle.withTrackedRailBlocks(
            Set.of(), List.of(new RailBlockPos(0, 64, 0)));

    assertEquals(Set.of(new RailFootprintCell(0, 64, 0)), observation.cells().orElseThrow());
  }

  @Test
  @DisplayName("方块链缺失时即使有路径也不给出清空证明")
  void fallbackStaysFailClosedWithoutTrackedRailBlocks() {
    LiveRailFootprintObservation observation =
        TrainCartsRuntimeHandle.withTrackedRailBlocks(
            Set.of(new RailFootprintCell(10, 64, 0)), List.of());

    assertFalse(observation.available());
  }
}
