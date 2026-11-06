package org.fetarute.fetaruteTCAddon.dispatcher.graph.interaction;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongSupplier;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;

/**
 * 分辨同一下点击连发的事件。
 *
 * <p>一次挥手可能同时来方块事件和空气事件（服务端与客户端的射线有差别），创造模式按住左键也会连发；对同一节点紧跟着的事件只算一次，否则刚选完就成了第二个点。
 */
public final class NodeClickRepeats {

  /** 同一节点隔不到这么久（毫秒）的事件算连发；按住不放时一直算。 */
  static final long WINDOW_MILLIS = 300L;

  private record LastClick(NodeId node, long atMillis) {}

  private final LongSupplier clock;
  private final Map<UUID, LastClick> lastClicks = new HashMap<>();

  public NodeClickRepeats() {
    this(System::currentTimeMillis);
  }

  /**
   * @param clock 当前时刻（毫秒）
   */
  public NodeClickRepeats(LongSupplier clock) {
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  /**
   * 记下这次点击。
   *
   * @return 这次是上一次点击的连发，不该再处理
   */
  public boolean repeated(UUID player, NodeId node) {
    long now = clock.getAsLong();
    LastClick last = lastClicks.put(player, new LastClick(node, now));
    return last != null && last.node().equals(node) && now - last.atMillis() < WINDOW_MILLIS;
  }
}
