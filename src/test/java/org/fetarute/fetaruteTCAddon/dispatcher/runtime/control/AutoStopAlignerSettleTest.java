package org.fetarute.fetaruteTCAddon.dispatcher.runtime.control;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Optional;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.AutoStopAligner.Alignment;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.AutoStopAligner.Settle;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.AutoStopAligner.Step;
import org.junit.jupiter.api.Test;

/** AutoStation 与区间点停车共用的停妥判定。 */
class AutoStopAlignerSettleTest {

  private static final Alignment CENTERED = new Alignment(40, null, true);

  @Test
  void autoStopSettlesAfterThreeStillTicks() {
    FakeProbe probe = new FakeProbe();
    Settle settle = new Settle(CENTERED, 200);
    probe.moving = true;
    assertEquals(Step.WAITING, settle.tick(probe, false, true));
    probe.moving = false;
    assertEquals(Step.WAITING, settle.tick(probe, false, true));
    assertEquals(Step.WAITING, settle.tick(probe, false, true));
    assertEquals(Step.SETTLED, settle.tick(probe, false, true));
  }

  /** 静止但对位动作还挂着（限速被压到 0 走不完）：静止够久才开始计停稳。 */
  @Test
  void pendingAlignmentCountsOnlyAfterLongStill() {
    FakeProbe probe = new FakeProbe();
    probe.pending = true;
    Settle settle = new Settle(CENTERED, 200);
    for (int i = 0; i < 21; i++) {
      assertEquals(Step.WAITING, settle.tick(probe, false, true), "tick " + i);
    }
    assertEquals(Step.SETTLED, settle.tick(probe, false, true));
  }

  /** 停短时朝停车点再开过去，最多三次，之后原地停妥。 */
  @Test
  void shortStopRealignsAtMostThreeTimes() {
    FakeProbe probe = new FakeProbe();
    probe.offset = -(AutoStopAligner.AUTO_REALIGN_SHORT_BLOCKS + 1.0);
    Settle settle = new Settle(CENTERED, 200);
    int realigned = 0;
    Step step;
    do {
      step = settle.tick(probe, false, true);
      if (step == Step.REALIGNED) {
        realigned++;
      }
    } while (step == Step.WAITING || step == Step.REALIGNED);
    assertEquals(Step.SETTLED, step);
    assertEquals(3, realigned);
    assertEquals(3, probe.realignCalls);
  }

  /** 调度把限速压到 0 时不前移。 */
  @Test
  void noRealignWhileSpeedLimitIsHeldAtZero() {
    FakeProbe probe = new FakeProbe();
    probe.offset = -5.0;
    probe.speedLimit = 0.0;
    Settle settle = new Settle(CENTERED, 200);
    settle.tick(probe, false, true);
    settle.tick(probe, false, true);
    assertEquals(Step.SETTLED, settle.tick(probe, false, true));
    assertEquals(0, probe.realignCalls);
  }

  /** 驾驶员停车：停稳一拍即可，但停得太靠前时一直等到超时。 */
  @Test
  void driverStopNeedsAlignmentOrTimesOut() {
    FakeProbe probe = new FakeProbe();
    assertEquals(Step.SETTLED, new Settle(null, 10).tick(probe, true, true));
    Settle shortDriver = new Settle(null, 3);
    assertEquals(Step.WAITING, shortDriver.tick(probe, true, false));
    assertEquals(Step.WAITING, shortDriver.tick(probe, true, false));
    assertEquals(Step.TIMED_OUT, shortDriver.tick(probe, true, false));
  }

  /** 车头没到节点、被压着走不了：不算停妥也不超时，一直等到走到为止。 */
  @Test
  void waitsShortOfTheNodeWhileHeldEvenPastTheTimeout() {
    FakeProbe probe = new FakeProbe();
    probe.speedLimit = 0.0;
    FakeHold hold = new FakeHold(30.0);
    Settle settle = new Settle(CENTERED, 5, hold);
    for (int i = 0; i < 300; i++) {
      assertEquals(Step.WAITING, settle.tick(probe, false, true), "tick " + i);
    }
    assertEquals(0, probe.realignCalls);

    hold.headToNode = 0.0;
    settle.tick(probe, false, true);
    settle.tick(probe, false, true);
    assertEquals(Step.SETTLED, settle.tick(probe, false, true));
    assertEquals(0, hold.gaveUpCalls);
  }

  /** 车还在开、已过等停稳的上限：车头没到节点就接着等，不按超时开门。 */
  @Test
  void keepsWaitingPastTheTimeoutWhileStillMovingShortOfTheNode() {
    FakeProbe probe = new FakeProbe();
    probe.moving = true;
    Settle settle = new Settle(CENTERED, 5, new FakeHold(30.0));
    for (int i = 0; i < 300; i++) {
      assertEquals(Step.WAITING, settle.tick(probe, false, true), "tick " + i);
    }
    assertEquals(0, probe.realignCalls);
  }

  /** 放行了却停着：再开过去，最多三次，之后只等不再开。 */
  @Test
  void movesOnWhenFreeToGoAtMostThreeTimes() {
    FakeProbe probe = new FakeProbe();
    Settle settle = new Settle(CENTERED, 5, new FakeHold(30.0));
    for (int i = 0; i < 100; i++) {
      assertEquals(Step.WAITING, settle.tick(probe, false, true), "tick " + i);
    }
    assertEquals(3, probe.realignCalls);
  }

  /** 还在开、对位动作还排着时不重复下发。 */
  @Test
  void doesNotMoveOnWhileTheAlignmentIsStillRunning() {
    FakeProbe probe = new FakeProbe();
    probe.pending = true;
    Settle settle = new Settle(CENTERED, 5, new FakeHold(30.0));
    for (int i = 0; i < 100; i++) {
      assertEquals(Step.WAITING, settle.tick(probe, false, true), "tick " + i);
    }
    assertEquals(0, probe.realignCalls);
  }

  /** 等太久还到不了：放弃一次，照常结束，不让一列车永远卡住。 */
  @Test
  void givesUpOnceAfterTheCeiling() {
    FakeProbe probe = new FakeProbe();
    probe.speedLimit = 0.0;
    FakeHold hold = new FakeHold(30.0);
    Settle settle = new Settle(CENTERED, 5, hold);
    Step step;
    int ticks = 0;
    do {
      step = settle.tick(probe, false, true);
      ticks++;
    } while (step == Step.WAITING && ticks < 7000);
    assertEquals(Step.SETTLED, step);
    assertEquals(1, hold.gaveUpCalls);
  }

  /** 放弃之后又放行、停短前移：再次停稳时不重复放弃。 */
  @Test
  void givesUpOnlyOnceEvenIfItRealignsAfterwards() {
    FakeProbe probe = new FakeProbe();
    probe.speedLimit = 0.0;
    probe.offset = -5.0;
    FakeHold hold = new FakeHold(30.0);
    Settle settle = new Settle(CENTERED, 5, hold);
    for (int i = 0; i < 5900; i++) {
      assertEquals(Step.WAITING, settle.tick(probe, false, true), "tick " + i);
    }
    probe.speedLimit = 0.4;
    probe.pending = true;
    int realigned = 0;
    Step step;
    do {
      step = settle.tick(probe, false, true);
      if (step == Step.REALIGNED) {
        realigned++;
      }
    } while (step == Step.WAITING || step == Step.REALIGNED);
    assertEquals(Step.SETTLED, step);
    assertEquals(3, realigned);
    assertEquals(1, hold.gaveUpCalls);
  }

  /** 离节点不到两格算到了；驾驶员自己停车，不等节点。 */
  @Test
  void closeEnoughAndDriverStopsDoNotWaitForTheNode() {
    FakeProbe probe = new FakeProbe();
    Settle close = new Settle(CENTERED, 200, new FakeHold(1.5));
    close.tick(probe, false, true);
    close.tick(probe, false, true);
    assertEquals(Step.SETTLED, close.tick(probe, false, true));

    assertEquals(Step.SETTLED, new Settle(null, 10, new FakeHold(30.0)).tick(probe, true, true));
  }

  /** 复现车头离 TCC 节点 19.4 格时被硬停。超时不能推进交路，解锁后仍须真正到达。 */
  @Test
  void blockedApproachCannotTimeOutIntoAnArrival() {
    FakeProbe probe = new FakeProbe();
    FakeHold hold = new FakeHold(19.4);
    hold.blocked = true;
    Settle settle = new Settle(CENTERED, 5, hold);
    for (int tick = 0; tick < 6100; tick++) {
      assertEquals(Step.WAITING, settle.tick(probe, false, true));
    }
    assertEquals(0, probe.realignCalls);
    hold.blocked = false;
    probe.speedLimit = 0;
    for (int tick = 0; tick < 10; tick++) {
      assertEquals(Step.WAITING, settle.tick(probe, false, true));
    }
    assertEquals(0, hold.gaveUpCalls);
    hold.headToNode = 0;
    for (int tick = 0; tick < 2; tick++) {
      settle.tick(probe, false, true);
    }
    assertEquals(Step.SETTLED, settle.tick(probe, false, true));
  }

  private static final class FakeHold implements AutoStopAligner.NodeHold {
    double headToNode;
    int gaveUpCalls;
    boolean blocked;

    @Override
    public boolean approachBlocked() {
      return blocked;
    }

    FakeHold(double headToNode) {
      this.headToNode = headToNode;
    }

    @Override
    public double headToNode() {
      return headToNode;
    }

    @Override
    public void gaveUp(double headToNode) {
      gaveUpCalls++;
    }
  }

  private static final class FakeProbe implements Settle.Probe {
    boolean moving;
    boolean pending;
    double speedLimit = 0.4;
    double offset;
    int realignCalls;

    @Override
    public boolean moving() {
      return moving;
    }

    @Override
    public boolean alignmentPending() {
      return pending;
    }

    @Override
    public double speedLimit() {
      return speedLimit;
    }

    @Override
    public double offset(Alignment alignment) {
      return offset;
    }

    @Override
    public Optional<Alignment> realign(Alignment alignment) {
      realignCalls++;
      return Optional.of(new Alignment(20, null, true));
    }

    @Override
    public void dropStaleLaunches() {}
  }
}
