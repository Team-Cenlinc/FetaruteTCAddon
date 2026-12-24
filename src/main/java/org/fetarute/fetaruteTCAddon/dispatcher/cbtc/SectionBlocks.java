package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.time.Instant;
import java.util.Map;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.control.EdgeOverrideRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeOverrideRecord;

/** 原预览可能依赖选区外的绕行路径，因此比较整个有效封锁集合。复用图服务的不可变覆盖表， 只有表被替换、临时封锁到期或时钟回退时才重算。 */
final class SectionBlocks {
  private final EdgeOverrideRailGraph initial;
  private Map<EdgeId, RailEdgeOverrideRecord> checked;
  private Instant checkedAt = Instant.MIN;
  private Instant expires = Instant.MIN;

  SectionBlocks(EdgeOverrideRailGraph initial) {
    this.initial = initial;
  }

  void validate(
      Map<EdgeId, RailEdgeOverrideRecord> overrides, Instant now, TrainObservations.Budget budget) {
    budget.check();
    if (checked == overrides && !now.isBefore(checkedAt) && now.isBefore(expires)) {
      return;
    }
    var active =
        new EdgeOverrideRailGraph(initial.delegate(), overrides, now).overrideBlockedEdges();
    if (!initial.overrideBlockedEdges().equals(active)) {
      throw new IllegalStateException("block-changed");
    }
    Instant next = Instant.MAX;
    for (var edge : active) {
      budget.check();
      var record = overrides.get(edge);
      if (!record.blockedManual() && record.blockedUntil().orElseThrow().isBefore(next)) {
        next = record.blockedUntil().orElseThrow();
      }
    }
    checked = overrides;
    checkedAt = now;
    expires = next;
    budget.check();
  }
}
