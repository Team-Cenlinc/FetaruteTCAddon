package org.fetarute.fetaruteTCAddon.dispatcher.graph;

import java.time.Instant;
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
 * @param firstSeen 同一位置和原因首次被记录的时间；旧库迁移时为空
 */
public record PendingRebuildCell(
    RailFootprintCell cell, Optional<NodeId> cause, Optional<Instant> firstSeen) {

  /** 新编辑记录当前时间；旧库没有时间时必须显式传空，不能伪造为启动时间。 */
  public PendingRebuildCell(RailFootprintCell cell, Optional<NodeId> cause) {
    this(cell, cause, Optional.of(Instant.now()));
  }

  public PendingRebuildCell {
    Objects.requireNonNull(cell, "cell");
    cause = cause == null ? Optional.empty() : cause;
    Objects.requireNonNull(firstSeen, "firstSeen");
  }

  /** 同一位置与原因是同一条待重建记录，连续编辑不会覆盖第一次记录的时间。 */
  @Override
  public boolean equals(Object other) {
    return other instanceof PendingRebuildCell pending
        && cell.equals(pending.cell)
        && cause.equals(pending.cause);
  }

  @Override
  public int hashCode() {
    return Objects.hash(cell, cause);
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
