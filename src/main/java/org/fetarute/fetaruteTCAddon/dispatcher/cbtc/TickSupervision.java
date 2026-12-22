package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyManager;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager.MovementOwnership;

/** 封闭试验前的逐 tick 只读监督。检查车尾到受限终点间的固定占用、前一帧终点及本帧建议速度。 不持有可执行的授权，不能以失联、观察中断或版本变化作为释放凭据。 */
final class TickSupervision {
  private final SimpleOccupancyManager manager;
  private final List<Double> ends;
  private final List<OccupancyResource> edges;
  private final List<OccupancyResource> nodes;
  private Optional<ShadowFrame.Result> previous = Optional.empty();
  private long version = -1;
  private long eligibleFrames;
  private long consecutive;
  private long interruptions;
  private long conflicts;
  private long overruns;
  private long braking;

  TickSupervision(SimpleOccupancyManager manager, SectionPlan plan, Map<EdgeId, Double> measured) {
    this.manager = manager;
    if (!plan.canObserve()
        || plan.edges().isEmpty()
        || plan.nodes().size() != plan.edges().size() + 1) {
      throw new IllegalArgumentException("section");
    }
    ends = plan.edges().stream().map(measured::get).toList();
    double start = 0;
    for (var end : ends) {
      if (end == null || !Double.isFinite(end) || end <= start) {
        throw new IllegalArgumentException("measure");
      }
      start = end;
    }
    edges = plan.edges().stream().map(OccupancyResource::forEdge).toList();
    nodes = plan.nodes().stream().map(node -> OccupancyResource.forNode(node.id())).toList();
  }

  /** 在采样之前取得正式占用版本。观察过程中替换占用管理器必须重建会话。 */
  long begin(OccupancyManager current) {
    if (manager != current) {
      throw new IllegalStateException("manager-changed");
    }
    return manager.version();
  }

  /** 查询只展示同一账本仍然有效的结果，版本变化不影响已累计的历史统计。 */
  boolean current(OccupancyManager current, long now) {
    return manager == current
        && manager.version() == version
        && previous.filter(r -> r.fresh(now)).isPresent();
  }

  /** 只取当前完整帧的唯一同名列车。三帧连续有效后才能点名，STOP 或无正限速时不交给执行层。 */
  Optional<ShadowFrame.Prediction> candidate(String name, long tick) {
    if (eligibleFrames < 3 || previous.isEmpty() || previous.get().sequence() != tick) {
      return Optional.empty();
    }
    Optional<ShadowFrame.Prediction> found = Optional.empty();
    for (var p : previous.get().predictions()) {
      if (!p.train().name().equals(name)) {
        continue;
      }
      double speed = p.speedCap().orElse(0);
      if (found.isPresent()
          || !Double.isFinite(speed)
          || speed <= 0
          || p.train().speed() <= 0
          || p.aspect() == SignalAspect.STOP
          || p.train().fixed() == SignalAspect.STOP
          || p.remaining() <= 0
          || p.limit() <= p.train().head()) {
        return Optional.empty();
      }
      found = Optional.of(p);
    }
    return found;
  }

  /** 断样后只清除观察连续性，新的首帧不追溯上一段观察的里程。 */
  void interrupt() {
    if (previous.isPresent()) {
      interruptions++;
    }
    previous = Optional.empty();
    consecutive = 0;
    eligibleFrames = 0;
    version = -1;
  }

  /** 诊断计数按列车帧累计；越过上一轮推演终点只表示差异，不等价于实车越过正式授权。 */
  record Stats(long consecutive, long interruptions, long conflicts, long overruns, long braking) {}

  Stats stats() {
    return new Stats(consecutive, interruptions, conflicts, overruns, braking);
  }

  /** 前后两次读版本必须一致。全轮成功后才累计；无固定授权证据的跟驰预测不可混入。 */
  void check(long expected, ShadowFrame.Result result, TrainObservations.Budget budget) {
    boolean accepted = false;
    try {
      var predictions = result.predictions();
      if (expected != manager.version()
          || predictions.isEmpty()
          || !result.fresh(budget.clock().getAsLong())) {
        throw new IllegalArgumentException("stale-ledger");
      }
      var before =
          previous.filter(
              r ->
                  r.sequence() + 1 == result.sequence()
                      && r.fresh(result.sampledAt())
                      && r.predictions().size() == predictions.size());
      int past = 0;
      int brake = 0;
      double ahead = Double.POSITIVE_INFINITY;
      for (int i = 0; i < predictions.size(); i++) {
        budget.check();
        var p = predictions.get(i);
        var train = p.train();
        if (p.fixedEnd().isEmpty()
            || !Double.isFinite(p.fixedEnd().getAsDouble())
            || !Double.isFinite(p.limit())
            || train.tail() < 0
            || p.limit() < train.head()
            || p.limit() > ends.getLast()
            || p.limit() > p.fixedEnd().getAsDouble()
            || p.limit() >= ahead
            || (train.fixed() == SignalAspect.STOP && p.aspect() != SignalAspect.STOP)) {
          throw new IllegalArgumentException("range " + train.name());
        }
        verifyRange(train, p.limit(), budget);
        if (before.isPresent()) {
          var old = before.get().predictions().get(i);
          if (!TrainObservations.continuous(
              old.train(), train, result.sampledAt() - before.get().sampledAt())) {
            throw new IllegalArgumentException("identity " + train.name());
          }
          if (train.head() > old.limit()) {
            past++;
          }
        }
        if (train.speed()
            > (p.aspect() == SignalAspect.STOP
                ? 0
                : p.speedCap().orElse(Double.POSITIVE_INFINITY))) {
          brake++;
        }
        ahead = train.tail();
      }
      budget.check();
      if (manager.version() != expected) {
        throw new IllegalArgumentException("ledger-changed");
      }
      if (before.isEmpty()) {
        interrupt();
      }
      consecutive++;
      previous = Optional.of(result);
      version = expected;
      // 只读观察允许较稀疏的帧，试验则需连续三帧满足更严格时限，越界后重新建立基线。
      if (before.isEmpty()
          || result.sampledAt() - before.get().sampledAt() >= BrakeTrial.MAX_GAP_NANOS) {
        eligibleFrames = 0;
      }
      eligibleFrames = past > 0 ? 0 : eligibleFrames + 1;
      overruns += past;
      braking += brake;
      accepted = true;
    } finally {
      if (!accepted) {
        interrupt();
      }
    }
  }

  /** 用实测分边里程定位首边，压线时包含两侧边及节点。只查询本车保护覆盖的资源。 */
  private void verifyRange(
      ShadowFrame.Train train, double through, TrainObservations.Budget budget) {
    int found = java.util.Collections.binarySearch(ends, train.tail());
    int first = found < 0 ? -found - 1 : found;
    if (train.tail() == 0) {
      verifyOwner(nodes.getFirst(), train.name(), false, budget);
    }
    for (int i = first; i < edges.size(); i++) {
      double start = i == 0 ? 0 : ends.get(i - 1);
      verifyOwner(
          edges.get(i),
          train.name(),
          through > Math.max(start, train.head()) && ends.get(i) > train.head(),
          budget);
      if (ends.get(i) > through) {
        break;
      }
      verifyOwner(nodes.get(i + 1), train.name(), ends.get(i) > train.head(), budget);
    }
  }

  private void verifyOwner(
      OccupancyResource resource, String name, boolean required, TrainObservations.Budget budget) {
    budget.check();
    var owner = manager.movementOwnership(resource, name);
    if (owner == MovementOwnership.FOREIGN) {
      conflicts++;
      throw new IllegalArgumentException("fixed-conflict " + resource.key());
    }
    if (required && owner != MovementOwnership.REQUIRED) {
      throw new IllegalArgumentException("missing-claim " + resource.key());
    }
  }
}
