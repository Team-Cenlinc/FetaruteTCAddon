package org.fetarute.fetaruteTCAddon.dispatcher.graph;

import java.util.Objects;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;

/**
 * 一个待重建的轨道方块：调度图在这里与现场不符，足迹含它的区间在重建重新走过之前封锁。
 *
 * <p>来源有两种：TCC 改轨（{@code cause} 为空），以及有交路在用的节点牌子变化（{@code cause} 是那个节点）。后者在牌子按原样放回时随之撤销；
 * 两种都在重建重新走过该方块、或生效图里已没有区间经过它时撤销。
 *
 * @param cell 足迹方块
 * @param cause 引起它的节点牌子；TCC 改轨时为空
 */
public record PendingRebuildCell(RailFootprintCell cell, Optional<NodeId> cause) {

  public PendingRebuildCell {
    Objects.requireNonNull(cell, "cell");
    cause = cause == null ? Optional.empty() : cause;
  }

  /** TCC 改轨记下的方块。 */
  public static PendingRebuildCell trackEdit(RailFootprintCell cell) {
    return new PendingRebuildCell(cell, Optional.empty());
  }

  /** 节点牌子变化记下的方块。 */
  public static PendingRebuildCell signChange(RailFootprintCell cell, NodeId node) {
    return new PendingRebuildCell(cell, Optional.of(Objects.requireNonNull(node, "node")));
  }
}
