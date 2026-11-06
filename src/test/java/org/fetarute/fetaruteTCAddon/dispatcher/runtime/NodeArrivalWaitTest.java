package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import com.bergerkiller.bukkit.tc.events.SignActionEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class NodeArrivalWaitTest {

  private final SignActionEvent event = mock(SignActionEvent.class);
  private final List<BooleanSupplier> tasks = new ArrayList<>();
  private final AtomicInteger runs = new AtomicInteger();
  private OptionalDouble left = OptionalDouble.of(141.0);
  private boolean gone = false;
  private boolean moving = true;
  private NodeArrivalWait wait;

  private final NodeArrivalWait.TrainWatch watch =
      new NodeArrivalWait.TrainWatch() {
        @Override
        public OptionalDouble headToNode(SignActionEvent ignored) {
          return left;
        }

        @Override
        public boolean gone(SignActionEvent ignored) {
          return gone;
        }

        @Override
        public boolean moving(SignActionEvent ignored) {
          return moving;
        }
      };

  @BeforeEach
  void setUp() {
    wait =
        new NodeArrivalWait(
            watch,
            task -> {
              tasks.add(task);
              return true;
            });
  }

  private boolean schedule() {
    return wait.runWhenArrived("train|node", event, runs::incrementAndGet);
  }

  /** 普通牌子车头就压在牌子上：调用方当场做。 */
  @Test
  void nothingToWaitForWhenTheHeadIsAtTheNode() {
    left = OptionalDouble.empty();
    assertFalse(schedule());
    left = OptionalDouble.of(NodeArrivalWait.ARRIVED_BLOCKS);
    assertFalse(schedule());
    assertTrue(tasks.isEmpty());
  }

  @Test
  void runsOnceWhenTheHeadReachesTheNode() {
    assertTrue(schedule());
    assertFalse(tasks.get(0).getAsBoolean());
    assertEquals(0, runs.get());

    left = OptionalDouble.of(0.5);

    assertTrue(tasks.get(0).getAsBoolean(), "做完就结束");
    assertEquals(1, runs.get());
  }

  /** 车头过了节点、走到下一段轨道时查不到距离，也算到了。 */
  @Test
  void passingTheNodeBetweenTwoTicksCountsAsArrived() {
    schedule();
    left = OptionalDouble.empty();

    assertTrue(tasks.get(0).getAsBoolean());
    assertEquals(1, runs.get());
  }

  /** 牌子事件可能来两次（编组与车头各一次），只排一次。 */
  @Test
  void aSecondEventWhileWaitingDoesNotScheduleAgain() {
    assertTrue(schedule());
    assertTrue(schedule());
    assertEquals(1, tasks.size());
  }

  /** 走不到节点时不能一直等下去。 */
  @Test
  void aTrainStoppedShortActsWhereItStands() {
    schedule();
    moving = false;
    for (int i = 0; i < NodeArrivalWait.STOPPED_TICKS - 1; i++) {
      assertFalse(tasks.get(0).getAsBoolean());
    }
    assertEquals(0, runs.get());

    assertTrue(tasks.get(0).getAsBoolean());
    assertEquals(1, runs.get());
  }

  @Test
  void movingAgainRestartsTheStoppedCount() {
    schedule();
    moving = false;
    for (int i = 0; i < NodeArrivalWait.STOPPED_TICKS - 1; i++) {
      tasks.get(0).getAsBoolean();
    }
    moving = true;
    tasks.get(0).getAsBoolean();
    moving = false;

    assertFalse(tasks.get(0).getAsBoolean());
    assertEquals(0, runs.get());
  }

  @Test
  void aGoneTrainDropsTheWaitAndAllowsANewOne() {
    schedule();
    gone = true;

    assertTrue(tasks.get(0).getAsBoolean());
    assertEquals(0, runs.get());

    gone = false;
    assertTrue(schedule(), "同名的新车还能再排");
    assertEquals(2, tasks.size());
  }

  /** 排不上时不能吞掉：调用方当场做。 */
  @Test
  void withoutASchedulerTheCallerActsNow() {
    NodeArrivalWait noScheduler = new NodeArrivalWait(watch, task -> false);

    assertFalse(noScheduler.runWhenArrived("train|node", event, runs::incrementAndGet));
    assertFalse(noScheduler.runWhenArrived("train|node", event, runs::incrementAndGet));
  }
}
