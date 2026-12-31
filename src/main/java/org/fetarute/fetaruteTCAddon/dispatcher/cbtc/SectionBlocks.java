package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.time.Instant;
import java.util.Map;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.control.EdgeOverrideRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeOverrideRecord;

/** 原预览可能依赖选区外的绕行路径，因此比较所有相关分量的有效封锁集合。复用图服务的不可变覆盖表， 只有表被替换、临时封锁到期或时钟回退时才重算。 */
final class SectionBlocks {
  private final EdgeOverrideRailGraph initial;
  private final java.util.function.Predicate<EdgeId> relevant;
  private Map<EdgeId, RailEdgeOverrideRecord> checked;
  private Instant checkedAt = Instant.MIN;
  private Instant expires = Instant.MIN;

  SectionBlocks(EdgeOverrideRailGraph initial) {
    this(initial, edge -> true);
  }

  SectionBlocks(EdgeOverrideRailGraph initial, java.util.function.Predicate<EdgeId> relevant) {
    this.initial = initial;
    this.relevant = relevant;
  }

  /** 采样后至实际扣车或发放许可之间，还要排除封锁到期及系统时间回退。 */
  boolean current(Instant now) {
    return !now.isBefore(checkedAt) && now.isBefore(expires);
  }

  /** 未完成本轮封锁核验时，只认可上轮已核销且尚未过期的同一张表。 */
  boolean verified(Map<EdgeId, RailEdgeOverrideRecord> overrides, Instant now) {
    return checked == overrides && current(now);
  }

  void validate(
      Map<EdgeId, RailEdgeOverrideRecord> overrides, Instant now, TrainObservations.Budget budget) {
    budget.check();
    if (verified(overrides, now)) {
      return;
    }
    var active =
        new EdgeOverrideRailGraph(initial.delegate(), overrides, now).overrideBlockedEdges();
    var before = initial.overrideBlockedEdges();
    if (before.stream().anyMatch(edge -> !active.contains(edge) && relevant.test(edge))
        || active.stream().anyMatch(edge -> !before.contains(edge) && relevant.test(edge))) {
      throw new IllegalStateException("block-changed");
    }
    Instant next = Instant.MAX;
    for (var edge : active) {
      budget.check();
      var record = overrides.get(edge);
      if (relevant.test(edge)
          && !record.blockedManual()
          && record.blockedUntil().orElseThrow().isBefore(next)) {
        next = record.blockedUntil().orElseThrow();
      }
    }
    checked = overrides;
    checkedAt = now;
    expires = next;
    budget.check();
  }
}
