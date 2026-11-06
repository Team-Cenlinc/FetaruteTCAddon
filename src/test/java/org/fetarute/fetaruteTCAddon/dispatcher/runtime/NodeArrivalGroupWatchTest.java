package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.events.SignActionEvent;
import java.util.OptionalDouble;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.TrainCartsAutoBlockTrackProbe;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.StopAlignment;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/** 哪些牌子要等车头到节点：只看轨道，TCC 轨道上的实体牌子同样提前触发。 */
class NodeArrivalGroupWatchTest {

  private final SignActionEvent event = mock(SignActionEvent.class);
  private final RailPiece piece = mock(RailPiece.class);
  private final NodeArrivalWait.GroupWatch watch = new NodeArrivalWait.GroupWatch();

  @BeforeEach
  void setUp() {
    when(event.hasGroup()).thenReturn(true);
    when(event.hasRails()).thenReturn(true);
    when(event.getRailPiece()).thenReturn(piece);
  }

  @Test
  void aTccRailIsMeasuredWhateverKindOfSignIsOnIt() {
    try (MockedStatic<TrainCartsAutoBlockTrackProbe> probe =
            mockStatic(TrainCartsAutoBlockTrackProbe.class);
        MockedStatic<StopAlignment> alignment = mockStatic(StopAlignment.class)) {
      probe.when(() -> TrainCartsAutoBlockTrackProbe.isTcc(piece)).thenReturn(true);
      alignment
          .when(() -> StopAlignment.headToNodeOnRail(any(), any()))
          .thenReturn(OptionalDouble.of(141.0));

      assertEquals(141.0, watch.headToNode(event).getAsDouble(), 1e-9);
    }
  }

  @Test
  void anOrdinaryRailNeverWaits() {
    try (MockedStatic<TrainCartsAutoBlockTrackProbe> probe =
        mockStatic(TrainCartsAutoBlockTrackProbe.class)) {
      probe.when(() -> TrainCartsAutoBlockTrackProbe.isTcc(piece)).thenReturn(false);

      assertTrue(watch.headToNode(event).isEmpty());
    }
  }

  /** 量不出就按到了算：抛出去这列车的事件就再也处理不了。 */
  @Test
  void aFailedMeasurementCountsAsArrived() {
    try (MockedStatic<TrainCartsAutoBlockTrackProbe> probe =
            mockStatic(TrainCartsAutoBlockTrackProbe.class);
        MockedStatic<StopAlignment> alignment = mockStatic(StopAlignment.class)) {
      probe.when(() -> TrainCartsAutoBlockTrackProbe.isTcc(piece)).thenReturn(true);
      alignment
          .when(() -> StopAlignment.headToNodeOnRail(any(), any()))
          .thenThrow(new IllegalStateException("derailed"));

      assertTrue(watch.headToNode(event).isEmpty());
    }
  }
}
