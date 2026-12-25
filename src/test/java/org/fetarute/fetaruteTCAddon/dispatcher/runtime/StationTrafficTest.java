package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import java.time.Instant;
import java.util.ArrayList;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.junit.jupiter.api.Test;

/** 运行时沿用现成的距离与扣停事实，重复监督同一段不重复通知。 */
class StationTrafficTest {
  @Test
  void onlyTransitionsReachObservers() {
    var stops = TestServices.minimal(new ArrayList<>(), Instant::now).stationStops();
    var hub = new StationStopObserverHub(null);
    var observer = mock(StationStopObserver.class);
    hub.register("pids", observer);
    stops.setObserver(hub);
    var node = NodeId.of("OP:S:AAA:1");
    for (int i = 0; i < 100; i++) {
      stops.observeApproach("T", "OP:L:R", 2, node, true);
    }
    verify(observer).onStationApproach("T", "OP:L:R", 2, node.value(), true);
    var first =
        RuntimeStopState.hardStop(
            "T", HardStopReason.SAFETY_STATE_UNAVAILABLE, "cbtc", Instant.now());
    stops.observeHold("T", null, first);
    stops.observeHold("T", first, first);
    stops.observeHold("T", first, null);
    verify(observer).onTrainHoldChanged("T", true);
    verify(observer).onTrainHoldChanged("T", false);
    // 扣车时间可能超过站牌保留期，放行时重申一次当前进站目标。
    verify(observer, times(2)).onStationApproach("T", "OP:L:R", 2, node.value(), true);
    stops.observeApproach("T", "OP:L:R", 2, node, false);
    verify(observer).onStationApproach("T", "OP:L:R", 2, node.value(), false);
    hub.unregister("pids");
    stops.observeApproach("T", "OP:L:R", 2, node, true);
    verifyNoMoreInteractions(observer);
  }
}
