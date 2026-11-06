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
  private boolean gone = false;
  private boolean moving = true;
  private boolean schedulerAvailable = true;

  private final NodeArrivalWait wait =
      new NodeArrivalWait(
          new NodeArrivalWait.TrainWatch() {
            @Override
            public OptionalDouble headToNode(SignActionEvent event) {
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
          },
          task -> {
            if (!schedulerAvailable) {
              return false;
            }
            tasks.add(task);
            return true;
          },
          logs::add);

  private SignActionEvent event(Object train, double blocksToNode) {
    SignActionEvent event = mock(SignActionEvent.class);
    trains.put(event, train);
    left.put(event, OptionalDouble.of(blocksToNode));
    return event;
  }

  private boolean defer(SignActionEvent event, String name) {
    return wait.deferUntilArrived(event, () -> handled.add(name));
  }

  /** 普通牌子车头就压在牌子上：调用方当场处理。 */
  @Test
  void nothingToWaitForWhenTheHeadIsAtTheNode() {
    SignActionEvent real = event(TRAIN, 0.0);
    left.remove(real);
    assertFalse(defer(real, "real"));
    assertFalse(defer(event(TRAIN, NodeArrivalWait.ARRIVED_BLOCKS), "close"));
    assertTrue(tasks.isEmpty());
    assertTrue(handled.isEmpty());
  }

  @Test
  void handledOnceWhenTheHeadReachesTheNode() {
    SignActionEvent station = event(TRAIN, 141.0);
    assertTrue(defer(station, "station"));
    assertFalse(tasks.get(0).getAsBoolean());
    assertTrue(handled.isEmpty());

    left.put(station, OptionalDouble.of(0.5));

    assertTrue(tasks.get(0).getAsBoolean(), "处理完就结束");
    assertEquals(List.of("station"), handled);
  }

  /** 车头过了节点、走到下一段轨道时量不出距离，也算到了。 */
  @Test
  void passingTheNodeBetweenTwoTicksCountsAsArrived() {
    SignActionEvent station = event(TRAIN, 141.0);
    defer(station, "station");
    left.remove(station);

    assertTrue(tasks.get(0).getAsBoolean());
    assertEquals(List.of("station"), handled);
  }

  /** 先到的没处理完，后到的不插队，哪怕车头已经过了后到的节点；同一列车只跑一个任务。 */
  @Test
  void eventsOfOneTrainStayInOrder() {
    SignActionEvent first = event(TRAIN, 3.0);
    defer(first, "first");

    assertTrue(defer(event(TRAIN, 0.0), "second"), "前面还排着，到了也要排队");
    assertEquals(1, tasks.size());
    assertFalse(tasks.get(0).getAsBoolean());
    assertTrue(handled.isEmpty());

    left.put(first, OptionalDouble.empty());

    assertTrue(tasks.get(0).getAsBoolean());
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
    SignActionEvent station = event(TRAIN, 141.0);
    defer(station, "station");
    left.put(station, OptionalDouble.of(0.0));
    tasks.get(0).getAsBoolean();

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

  /** 走不到节点时不能一直等下去。 */
  @Test
  void aTrainStoppedShortIsHandledWhereItStands() {
    defer(event(TRAIN, 141.0), "station");
    moving = false;
    for (int i = 0; i < NodeArrivalWait.STOPPED_TICKS - 1; i++) {
      assertFalse(tasks.get(0).getAsBoolean());
    }
    assertTrue(handled.isEmpty());

    assertTrue(tasks.get(0).getAsBoolean());
    assertEquals(List.of("station"), handled);
    assertEquals(1, logs.size(), "留一条日志，实服上看得出是没等到");
  }

  @Test
  void movingAgainRestartsTheStoppedCount() {
    defer(event(TRAIN, 141.0), "station");
    moving = false;
    for (int i = 0; i < NodeArrivalWait.STOPPED_TICKS - 1; i++) {
      tasks.get(0).getAsBoolean();
    }
    moving = true;
    tasks.get(0).getAsBoolean();
    moving = false;

    assertFalse(tasks.get(0).getAsBoolean());
    assertTrue(handled.isEmpty());
  }

  @Test
  void aGoneTrainDropsItsEvents() {
    defer(event(TRAIN, 141.0), "station");
    gone = true;

    assertTrue(tasks.get(0).getAsBoolean());
    assertTrue(handled.isEmpty());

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

  /** 一个事件出错不能卡住这列车后面的事件。 */
  @Test
  void aFailingHandlerDoesNotBlockTheNextEvent() {
    SignActionEvent first = event(TRAIN, 141.0);
    wait.deferUntilArrived(
        first,
        () -> {
          throw new IllegalStateException("boom");
        });
    defer(event(TRAIN, 0.0), "second");
    left.put(first, OptionalDouble.of(0.0));

    assertTrue(tasks.get(0).getAsBoolean());

    assertEquals(List.of("second"), handled);
    assertEquals(1, logs.size());
  }

  /** 处理时要恢复事件当时的动作类型：事件对象留到后面才用，TC 可能已经改过它。 */
  @Test
  void theActionIsRestoredBeforeHandling() {
    SignActionEvent station = event(TRAIN, 141.0);
    when(station.getAction()).thenReturn(SignActionType.GROUP_ENTER);
    defer(station, "station");
    left.put(station, OptionalDouble.of(0.0));

    tasks.get(0).getAsBoolean();

    verify(station).setAction(SignActionType.GROUP_ENTER);
  }
}
