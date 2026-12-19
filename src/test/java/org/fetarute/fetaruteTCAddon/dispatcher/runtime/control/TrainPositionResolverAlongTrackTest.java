package org.fetarute.fetaruteTCAddon.dispatcher.runtime.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.controller.components.RailState;
import java.util.Optional;
import java.util.OptionalLong;
import org.bukkit.Location;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeTrainHandle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 进站靠这段距离刹车：车头进入下一节点的轨道段后沿轨道量，不再按坐标估算。 */
class TrainPositionResolverAlongTrackTest {

  private static final NodeId FROM = NodeId.of("OP:S:AAA:1");
  private static final NodeId TO = NodeId.of("OP:S:BBB:1");
  private static final long EDGE = 282L;

  private final RuntimeTrainHandle train = mock(RuntimeTrainHandle.class);
  private final RailGraph graph = mock(RailGraph.class);
  private final RailState state = mock(RailState.class);

  private void node(NodeId id, Vector position) {
    RailNode node = mock(RailNode.class);
    when(node.worldPosition()).thenReturn(position);
    when(graph.findNode(id)).thenReturn(Optional.of(node));
  }

  @BeforeEach
  void setUp() {
    when(train.railState()).thenReturn(Optional.of(state));
    node(FROM, new Vector(0, 64, 0));
    node(TO, new Vector(100, 64, 0));
    // 弯道上车头离起点的直线距离已超过弦长：按坐标估算会得出“已到节点”。
    Location head = mock(Location.class);
    when(head.toVector()).thenReturn(new Vector(130, 64, 0));
    when(state.positionLocation()).thenReturn(head);
  }

  @Test
  void theMeasuredDistanceWinsOverTheCoordinateEstimate() {
    TrainPositionResolver.PositionResult result =
        TrainPositionResolver.resolve(
            train, graph, FROM, TO, EDGE, (rail, ignored, next, edge) -> OptionalLong.of(141L));

    assertEquals(141L, result.distanceToNextBlocks().getAsLong());
    assertEquals(0.5, result.edgeProgressRatio().getAsDouble(), 0.01);
  }

  /** 车头还在当前节点之前时量出的比区间长：进度为 0，距离按区间长度封顶（与按坐标估算一样不超过区间长度）。 */
  @Test
  void aMeasuredDistanceLongerThanTheEdgeStaysInRange() {
    TrainPositionResolver.PositionResult result =
        TrainPositionResolver.resolve(
            train,
            graph,
            FROM,
            TO,
            EDGE,
            (rail, ignored, next, edge) -> OptionalLong.of(EDGE + 10));

    assertEquals(0.0, result.edgeProgressRatio().getAsDouble(), 1e-9);
    assertEquals(EDGE, result.distanceToNextBlocks().getAsLong());
  }

  /** 沿轨道走的上限按区间长度定：把区间长度交给量距离的一方。 */
  @Test
  void theEdgeLengthIsHandedToTheMeasurement() {
    long[] handed = {-1L};
    TrainPositionResolver.resolve(
        train,
        graph,
        FROM,
        TO,
        EDGE,
        (rail, ignored, next, edge) -> {
          handed[0] = edge;
          return OptionalLong.empty();
        });

    assertEquals(EDGE, handed[0]);
  }

  @Test
  void withoutAMeasurementItFallsBackToCoordinates() {
    TrainPositionResolver.PositionResult result =
        TrainPositionResolver.resolve(
            train, graph, FROM, TO, EDGE, (rail, ignored, next, edge) -> OptionalLong.empty());

    assertEquals(0L, result.distanceToNextBlocks().getAsLong());
  }

  /** 真实入口：普通轨道量不了，不走沿轨道这条路，也不能抛异常。 */
  @Test
  void theRealEntryFallsBackOnOrdinaryRails() {
    TrainPositionResolver.PositionResult result =
        TrainPositionResolver.resolve(train, graph, FROM, TO, EDGE);

    assertEquals(0L, result.distanceToNextBlocks().getAsLong());
  }
}
