package org.fetarute.fetaruteTCAddon.integration.tcc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.coasters.events.CoasterAfterChangeNodeEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterBeforeChangeNodeEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterDeleteNodeEvent;
import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import com.bergerkiller.bukkit.coasters.tracks.TrackNodeSign;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** TCC 摘停车位置标不触发 destroy：按节点改动前后的牌子作废停车位置标缓存。 */
class TccStopMarkSignListenerTest {

  private final AtomicInteger invalidated = new AtomicInteger();
  private final List<Runnable> nextTick = new ArrayList<>();
  private final TccStopMarkSignListener listener =
      new TccStopMarkSignListener(invalidated::incrementAndGet, nextTick::add);

  private static TrackNodeSign sign(String... lines) {
    TrackNodeSign sign = mock(TrackNodeSign.class);
    when(sign.getLines()).thenReturn(lines);
    return sign;
  }

  private static TrackNode node(TrackNodeSign... signs) {
    TrackNode node = mock(TrackNode.class);
    when(node.getSigns()).thenReturn(signs);
    return node;
  }

  private static CoasterBeforeChangeNodeEvent changing(TrackNode node) {
    CoasterBeforeChangeNodeEvent event = mock(CoasterBeforeChangeNodeEvent.class);
    when(event.getNode()).thenReturn(node);
    return event;
  }

  private static CoasterAfterChangeNodeEvent changed(TrackNode node) {
    CoasterAfterChangeNodeEvent event = mock(CoasterAfterChangeNodeEvent.class);
    when(event.getNode()).thenReturn(node);
    return event;
  }

  /** 摘牌：改之前节点上还挂着停车位置标，下一 tick 作废（当 tick TCC 还没同步给 TrainCarts）。 */
  @Test
  void removingAStopMarkInvalidatesOnTheNextTick() {
    TrackNode node = node(sign("[+train]", "stopmark", "car:4", ""));

    listener.onNodeChanging(changing(node));
    assertEquals(0, invalidated.get(), "当 tick 不作废");
    when(node.getSigns()).thenReturn(new TrackNodeSign[0]);
    listener.onNodeChanged(changed(node));
    nextTick.forEach(Runnable::run);

    assertEquals(1, invalidated.get(), "改前改后两次事件只作废一次");
    assertEquals(1, nextTick.size());
  }

  /** 删节点：删除事件时牌子还在。 */
  @Test
  void deletingANodeWithAStopMarkInvalidates() {
    CoasterDeleteNodeEvent event = mock(CoasterDeleteNodeEvent.class);
    TrackNode node = node(sign("[train]", "StopMark ", "car:*"));
    when(event.getNode()).thenReturn(node);

    listener.onNodeDeleted(event);
    nextTick.forEach(Runnable::run);

    assertEquals(1, invalidated.get());
  }

  /** 新挂上的停车位置标在改之后的事件里看到。 */
  @Test
  void addingAStopMarkInvalidates() {
    TrackNode node = node();
    listener.onNodeChanging(changing(node));
    assertTrue(nextTick.isEmpty());

    TrackNodeSign added = sign("[+train]", "stopmark");
    when(node.getSigns()).thenReturn(new TrackNodeSign[] {added});
    listener.onNodeChanged(changed(node));
    nextTick.forEach(Runnable::run);

    assertEquals(1, invalidated.get());
  }

  /** 拖动不带停车位置标的节点、改别的牌子：不作废。 */
  @Test
  void nodesWithoutStopMarksAreIgnored() {
    TrackNode node = node(sign("[+train]", "waypoint", "SURN:PTK:GPT:1:00"), sign("short"));
    listener.onNodeChanging(changing(node));
    listener.onNodeChanged(changed(node));
    listener.onNodeChanged(changed(node(null, sign((String[]) null))));
    when(node.getSigns()).thenReturn(null);
    listener.onNodeChanged(changed(node));

    assertTrue(nextTick.isEmpty());
    assertEquals(0, invalidated.get());
  }

  /** 作废执行后再改，照常再排一次。 */
  @Test
  void laterChangesScheduleAgainAfterTheInvalidationRan() {
    TrackNode node = node(sign("[+train]", "stopmark", "car:4"));
    listener.onNodeChanged(changed(node));
    nextTick.forEach(Runnable::run);
    nextTick.clear();

    listener.onNodeChanged(changed(node));
    nextTick.forEach(Runnable::run);

    assertEquals(2, invalidated.get());
  }

  /** 排不上（插件停用中）时不留下标记，之后的改动还能排。 */
  @Test
  void failedSchedulingDoesNotBlockLaterInvalidation() {
    List<Runnable> accepted = new ArrayList<>();
    AtomicInteger calls = new AtomicInteger();
    TccStopMarkSignListener flaky =
        new TccStopMarkSignListener(
            invalidated::incrementAndGet,
            task -> {
              if (calls.getAndIncrement() == 0) {
                throw new IllegalStateException("plugin disabled");
              }
              accepted.add(task);
            });
    TrackNode node = node(sign("[+train]", "stopmark", "car:4"));

    assertThrows(IllegalStateException.class, () -> flaky.onNodeChanged(changed(node)));
    flaky.onNodeChanged(changed(node));
    accepted.forEach(Runnable::run);

    assertEquals(1, invalidated.get());
    assertFalse(accepted.isEmpty());
  }
}
