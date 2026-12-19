package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.events.SignActionEvent;
import com.bergerkiller.bukkit.tc.signactions.SignActionType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class NodeArrivalWaitTest {

  private static final Object TRAIN = new Object();
  private static final Object OTHER_TRAIN = new Object();

  private final Map<SignActionEvent, OptionalDouble> left = new HashMap<>();
  private final Map<SignActionEvent, Object> trains = new HashMap<>();
  private final List<BooleanSupplier> tasks = new ArrayList<>();
  private final List<String> handled = new ArrayList<>();
  private final List<String> logs = new ArrayList<>();
  private final List<RuntimeException> errors = new ArrayList<>();
  private boolean gone = false;
  private boolean moving = true;
  private double speedLimit = 0.4;
  private boolean schedulerAvailable = true;
  private int measurements = 0;

  private final NodeArrivalWait wait =
      new NodeArrivalWait(
          new NodeArrivalWait.TrainWatch() {
            @Override
            public OptionalDouble headToNode(SignActionEvent event) {
              measurements++;
              return left.getOrDefault(event, OptionalDouble.empty());
            }

            @Override
            public Object train(SignActionEvent event) {
              return trains.get(event);
            }

            @Override
            public boolean gone(SignActionEvent ignored) {
              return gone;
            }

            @Override
            public boolean moving(SignActionEvent ignored) {
              return moving;
            }

            @Override
            public double speedLimit(SignActionEvent ignored) {
              return speedLimit;
            }

            @Override
            public String label(SignActionEvent ignored) {
              return "train=t sign=s";
            }
          },
          task -> {
            if (!schedulerAvailable) {
              return false;
            }
            tasks.add(task);
            return true;
          },
          logs::add,
          (message, ex) -> errors.add(ex));

  private SignActionEvent event(Object train, double blocksToNode) {
    SignActionEvent event = mock(SignActionEvent.class);
    trains.put(event, train);
    left.put(event, OptionalDouble.of(blocksToNode));
    return event;
  }

  private boolean defer(SignActionEvent event, String name) {
    return wait.deferUntilArrived(event, () -> handled.add(name));
  }

  private boolean tick() {
    return tasks.get(0).getAsBoolean();
  }

  /** 普通轨道车头就压在牌子上：调用方当场处理。 */
  @Test
  void nothingToWaitForWhenTheHeadIsAtTheNode() {
    SignActionEvent ordinary = event(TRAIN, 0.0);
    left.remove(ordinary);
    assertFalse(defer(ordinary, "ordinary"));
    assertFalse(defer(event(TRAIN, NodeArrivalWait.ARRIVED_BLOCKS), "close"));
    assertTrue(tasks.isEmpty());
    assertTrue(handled.isEmpty());
  }

  @Test
  void handledOnceWhenTheHeadReachesTheNode() {
    SignActionEvent station = event(TRAIN, 2.0);
    assertTrue(defer(station, "station"));
    assertFalse(tick());
    assertTrue(handled.isEmpty());

    left.put(station, OptionalDouble.of(0.5));
    speedLimit = 1.0;

    assertTrue(tick(), "处理完就结束");
    assertEquals(List.of("station"), handled);
  }

  /** 车头过了节点、走到下一段轨道时量不出距离，也算到了。 */
  @Test
  void passingTheNodeBetweenTwoTicksCountsAsArrived() {
    SignActionEvent station = event(TRAIN, 2.0);
    defer(station, "station");
    left.remove(station);

    assertTrue(tick());
    assertEquals(List.of("station"), handled);
  }

  /** 先到的没处理完，后到的不插队，哪怕车头已经过了后到的节点；同一列车只跑一个任务。 */
  @Test
  void eventsOfOneTrainStayInOrder() {
    SignActionEvent first = event(TRAIN, 3.0);
    defer(first, "first");

    assertTrue(defer(event(TRAIN, 0.0), "second"), "前面还排着，到了也要排队");
    assertEquals(1, tasks.size());
    assertFalse(tick());
    assertTrue(handled.isEmpty());

    left.put(first, OptionalDouble.empty());
    speedLimit = 1.0;

    assertTrue(tick());
    assertEquals(List.of("first", "second"), handled);
  }

  @Test
  void anotherTrainIsNotHeldUp() {
    defer(event(TRAIN, 141.0), "held");

    assertFalse(defer(event(OTHER_TRAIN, 0.0), "free"));
  }

  /** 处理完一轮后队列要清掉，下一个到了节点的事件当场处理。 */
  @Test
  void aFinishedQueueLeavesNothingBehind() {
    SignActionEvent station = event(TRAIN, 2.0);
    defer(station, "station");
    left.put(station, OptionalDouble.of(0.0));
    tick();

    assertFalse(defer(event(TRAIN, 0.0), "next"));
    assertEquals(1, tasks.size());
  }

  /** 车已经停着时来的事件（拆挂后重新触发本站牌子）当场处理，没有“走到”可等。 */
  @Test
  void aStationaryTrainIsHandledRightAway() {
    moving = false;

    assertFalse(defer(event(TRAIN, 141.0), "retrigger"));
    assertTrue(tasks.isEmpty());
  }

  /** 限速放开却停着：走不到节点时不能一直等下去。 */
  @Test
  void aTrainStoppedShortIsHandledWhereItStands() {
    defer(event(TRAIN, 141.0), "station");
    moving = false;
    for (int i = 0; i < NodeArrivalWait.STOPPED_TICKS - 1; i++) {
      assertFalse(tick());
    }
    assertTrue(handled.isEmpty());

    assertTrue(tick());
    assertEquals(List.of("station"), handled);
    assertTrue(logs.stream().anyMatch(log -> log.contains("等不到")), "留一条日志，实服上看得出是没等到");
  }

  /** 被限速压住是在等放行：5 秒后还要等，等够上限才就地处理。 */
  @Test
  void aTrainHeldByItsSpeedLimitWaitsMuchLonger() {
    defer(event(TRAIN, 141.0), "depot");
    moving = false;
    speedLimit = 0.0;
    for (int i = 0; i < NodeArrivalWait.HELD_TICKS - 1; i++) {
      assertFalse(tick());
    }
    assertTrue(handled.isEmpty());

    assertTrue(tick());
    assertEquals(List.of("depot"), handled);
  }

  /** 放行那一刻车还没动起来，不能因为之前压了很久就当场处理。 */
  @Test
  void releasingAHeldTrainDoesNotFireBeforeItMoves() {
    defer(event(TRAIN, 141.0), "depot");
    moving = false;
    speedLimit = 0.0;
    for (int i = 0; i < NodeArrivalWait.STOPPED_TICKS * 2; i++) {
      tick();
    }

    speedLimit = 0.4;

    assertFalse(tick());
    assertTrue(handled.isEmpty());
  }

  @Test
  void movingAgainRestartsTheStoppedCount() {
    defer(event(TRAIN, 141.0), "station");
    moving = false;
    for (int i = 0; i < NodeArrivalWait.STOPPED_TICKS - 1; i++) {
      tick();
    }
    moving = true;
    tick();
    moving = false;

    assertFalse(tick());
    assertTrue(handled.isEmpty());
  }

  @Test
  void aGoneTrainDropsItsEventsAndSaysSo() {
    defer(event(TRAIN, 141.0), "station");
    gone = true;

    assertTrue(tick());
    assertTrue(handled.isEmpty());
    assertTrue(logs.stream().anyMatch(log -> log.contains("丢弃")));

    gone = false;
    assertTrue(defer(event(TRAIN, 141.0), "next"), "同一列车还能再排");
    assertEquals(2, tasks.size());
  }

  /** 排不上时不能吞掉事件：调用方当场处理，也不留下卡住后面事件的队列。 */
  @Test
  void withoutASchedulerTheCallerHandlesIt() {
    schedulerAvailable = false;
    assertFalse(defer(event(TRAIN, 141.0), "first"));
    assertFalse(defer(event(TRAIN, 0.0), "second"));
  }

  /** 一个事件出错不能卡住后面的事件，而且要报出来。 */
  @Test
  void aFailingHandlerDoesNotBlockTheNextEventAndIsReported() {
    SignActionEvent first = event(TRAIN, 2.0);
    wait.deferUntilArrived(
        first,
        () -> {
          throw new IllegalStateException("boom");
        });
    defer(event(TRAIN, 0.0), "second");
    left.put(first, OptionalDouble.of(0.0));

    assertTrue(tick());

    assertEquals(List.of("second"), handled);
    assertEquals(1, errors.size());
    assertEquals("boom", errors.get(0).getMessage());
  }

  /** 处理时要恢复事件当时的动作类型：事件对象留到后面才用，TC 可能已经改过它。 */
  @Test
  void theActionIsRestoredBeforeHandling() {
    SignActionEvent station = event(TRAIN, 2.0);
    when(station.getAction()).thenReturn(SignActionType.GROUP_ENTER);
    defer(station, "station");
    left.put(station, OptionalDouble.of(0.0));

    tick();

    verify(station).setAction(SignActionType.GROUP_ENTER);
  }

  /** 道岔、自动闭塞点和列车卸载时：排着的事件按顺序当场处理，任务下一拍收尾。 */
  @Test
  void flushHandlesEverythingInOrderAndTheTaskThenEnds() {
    SignActionEvent first = event(TRAIN, 141.0);
    defer(first, "first");
    defer(event(TRAIN, 141.0), "second");

    wait.flush(first);

    assertEquals(List.of("first", "second"), handled);
    assertTrue(tick());
    assertFalse(defer(event(TRAIN, 0.0), "next"), "队列已清");
  }

  @Test
  void flushingATrainWithNothingQueuedDoesNothing() {
    wait.flushTrain(TRAIN);
    wait.flushTrain(null);
    assertTrue(handled.isEmpty());
  }

  /** 离节点还远时不用每 tick 走一遍轨道。 */
  @Test
  void farFromTheNodeItDoesNotMeasureEveryTick() {
    defer(event(TRAIN, 141.0), "station");
    measurements = 0;

    tick();
    assertEquals(1, measurements, "第一拍量一次");
    for (int i = 0; i < NodeArrivalWait.MAX_SKIP_TICKS; i++) {
      tick();
    }
    assertEquals(1, measurements, "隔满上限之前不再量");

    tick();
    assertEquals(2, measurements);
  }

  /** 按限速算要走很久，但限速一放高就要马上再量，不能错过节点。 */
  @Test
  void aRaisedSpeedLimitMeasuresRightAway() {
    defer(event(TRAIN, 141.0), "station");
    tick();
    measurements = 0;

    speedLimit = 1.0;
    tick();

    assertEquals(1, measurements);
  }
}
