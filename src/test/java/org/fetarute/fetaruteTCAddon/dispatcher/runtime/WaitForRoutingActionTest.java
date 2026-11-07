package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** TC 寻路期间发车先等着，寻路完成才定方向。 */
class WaitForRoutingActionTest {

  private final AtomicBoolean routing = new AtomicBoolean(true);
  private final AtomicInteger launches = new AtomicInteger();
  private final AtomicInteger holds = new AtomicInteger();
  private final WaitForRoutingAction action =
      new WaitForRoutingAction(routing::get, launches::incrementAndGet) {
        @Override
        void holdTrain() {
          holds.incrementAndGet();
        }
      };

  @Test
  void itHoldsTheTrainWhileTrainCartsIsRouting() {
    assertFalse(action.update());

    assertEquals(1, holds.get());
    assertEquals(0, launches.get());
  }

  @Test
  void itLaunchesOnceRoutingIsDone() {
    routing.set(false);

    assertTrue(action.update());

    assertEquals(0, holds.get());
    assertEquals(1, launches.get());
  }

  /** 寻路迟迟不结束时不能把车一直扣着。 */
  @Test
  void itStopsWaitingAtTheLimit() {
    for (int tick = 0; tick < WaitForRoutingAction.MAX_WAIT_TICKS; tick++) {
      assertTrue(action.keepWaiting(), "第 " + tick + " tick 还在等");
    }

    assertFalse(action.keepWaiting());
  }
}
