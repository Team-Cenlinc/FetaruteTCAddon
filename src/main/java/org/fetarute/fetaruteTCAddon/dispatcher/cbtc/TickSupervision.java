package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyManager;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager.MovementOwnership;

/** 封闭试验前的逐 tick 只读监督。检查车尾到受限终点间的固定占用、前一帧终点及本帧建议速度。 不持有可执行的授权，不能以失联、观察中断或版本变化作为释放凭据。 */
final class TickSupervision {
  static final int REQUIRED_FRAMES = 3;
  private final SimpleOccupancyManager manager;
  private final List<Double> ends;
  private final List<OccupancyResource> edges;
  private final List<OccupancyResource> nodes;
  private Optional<ShadowFrame.Result> previous = Optional.empty();
  private final SectionPlan plan;
  private Optional<MovingAuthority> ranges = Optional.empty();
  private long version = -1;
  private int handedOver;

  /** 只有正式账本已交接前车，才对齐剩余车辆的上一帧。人数偶然减少不能替代交接凭据。 */
  void handover(ShadowFrame.Train front) {
    var prior = previous.orElseThrow().predictions();
    if (handedOver != 0 || prior.size() < 3 || !prior.getFirst().train().equals(front)) {
      throw new IllegalArgumentException("handover order");
    }
    handedOver = 1;
    version = -1;
    System.arraycopy(furthestTailEdge, 1, furthestTailEdge, 0, prior.size() - 1);
  }

  private long eligibleFrames;
  private long consecutive;
  private long interruptions;
  private long conflicts;
  private long overruns;
  private long afterFixedStop;
  private long afterShadowStop;
  private long braking;
  private long sharedEdges;
  private long longConsists;
  private long tailCrossings;
  // 车尾投影容许极小回摆。连续列序内只记首次越过的界线，断样后从实际位置重新起算。
  private int[] furthestTailEdge = new int[0];
  private long longest;
  private double minGap = Double.POSITIVE_INFINITY;

  TickSupervision(SimpleOccupancyManager manager, SectionPlan plan, Map<EdgeId, Double> measured) {
    this.manager = manager;
    this.plan = plan;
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
    edges = plan.path().edgeKeys;
    nodes = plan.path().nodeKeys;
  }

  /** 仅在原图独立性及现场踏勘都已通过的分段会话启用，普通观察不分配范围。 */
  MovingAuthority trackRanges(double fraction) {
    var moving = new MovingAuthority(plan, ends, fraction);
    ranges = Optional.of(moving);
    return moving;
  }

  /** 点名和批量监督共用三帧连续性。本轮固定令牌仍必须单独核对。 */
  boolean eligible(long tick) {
    return eligibleFrames >= REQUIRED_FRAMES
        && previous.isPresent()
        && previous.get().sequence() == tick;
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
        && previous.isPresent()
        && previous.get().fresh(now);
  }

  /** 只取当前完整帧的唯一同名列车。三帧连续有效后才能点名，STOP 或无正限速时不交给执行层。 */
  Optional<ShadowFrame.Prediction> candidate(String name, long tick) {
    if (!eligible(tick)) {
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
    handedOver = 0;
    ranges.ifPresent(MovingAuthority::invalidate);
    consecutive = 0;
    eligibleFrames = 0;
    version = -1;
  }

  /** 断样仍打断试验和新准入的三帧资格。旧批次只供已有共享区核验车序和保护范围。 */
  void retainBaseline(MovingAuthority.Batch batch) {
    interrupt();
    ranges.orElseThrow().retainBaseline(batch);
  }

  /** 诊断计数按列车帧累计；越过上一轮推演终点只表示差异，不等价于实车越过正式授权。 */
  record Stats(
      long consecutive,
      long interruptions,
      long conflicts,
      long overruns,
      long afterFixedStop,
      long afterShadowStop,
      long braking) {}

  Stats stats() {
    return new Stats(
        consecutive, interruptions, conflicts, overruns, afterFixedStop, afterShadowStop, braking);
  }

  /** 分段试用按相邻车对和车尾实际越过的边界计数。出清仅表示车体位置，不解除固定占用。 */
  record Coverage(
      long longest,
      long longConsists,
      long sharedEdges,
      long tailCrossings,
      java.util.OptionalDouble minimumGap) {}

  Coverage coverage() {
    return new Coverage(
        longest,
        longConsists,
        sharedEdges,
        tailCrossings,
        Double.isFinite(minGap)
            ? java.util.OptionalDouble.of(minGap)
            : java.util.OptionalDouble.empty());
  }

  /** 前后两次读版本必须一致。全轮成功后才累计；无固定授权证据的跟驰预测不可混入。 */
  void check(long expected, ShadowFrame.Result result, TrainObservations.Budget budget) {
    check(expected, result, budget, Double.NaN);
  }

  /** 整批权限与占用同版本发布，任何一列未通过核验都不暴露部分结果。 */
  void check(
      long expected, ShadowFrame.Result result, TrainObservations.Budget budget, double margin) {
    boolean accepted = false;
    try {
      var predictions = result.predictions();
      if (expected != manager.version()
          || predictions.isEmpty()
          || !result.fresh(budget.clock().getAsLong())) {
        throw new IllegalArgumentException("stale-ledger");
      }
      int offset = handedOver;
      handedOver = 0;
      var before =
          previous.filter(
              r ->
                  r.sequence() + 1 == result.sequence()
                      && r.fresh(result.sampledAt())
                      && r.predictions().size() == predictions.size() + offset);
      if (offset > 0 && before.isEmpty()) {
        throw new IllegalArgumentException("handover continuity");
      }
      int past = 0;
      int fixedStop = 0;
      int shadowStop = 0;
      int brake = 0;
      int shared = 0;
      int large = 0;
      int crossings = 0;
      double gap = minGap;
      int frontEdge = edges.size();
      boolean strictContinuity =
          before.isPresent()
              && result.sampledAt() - before.get().sampledAt() < BrakeTrial.MAX_GAP_NANOS;
      if (furthestTailEdge.length < predictions.size()) {
        furthestTailEdge = new int[predictions.size()];
      }
      var batch = ranges.map(r -> r.prepare(manager, result, margin, expected, offset, budget));
      var coOwners = batch.map(MovingAuthority.Batch::sharedOwners).orElse(Map.of());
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
        int first = edgeAt(train.tail());
        verifyRange(train, first, p.limit(), coOwners, budget);
        if (i > 0) {
          gap = Math.min(gap, ahead - train.head());
          // 正好压在边界时两边都受保护，不能归为已在同边内部跟驰。
          if (train.head() > (frontEdge == 0 ? 0 : ends.get(frontEdge - 1))
              && ahead < ends.get(frontEdge)) {
            shared++;
          }
        }
        frontEdge = first;
        if (!strictContinuity) {
          furthestTailEdge[i] = first;
        } else if (first > furthestTailEdge[i]) {
          crossings += first - furthestTailEdge[i];
          furthestTailEdge[i] = first;
        }
        if (WaitComparison.Totals.longTrain(train)) {
          large++;
        }
        if (before.isPresent()) {
          var old = before.get().predictions().get(i + offset);
          if (!TrainObservations.continuous(
              old.train(), train, result.sampledAt() - before.get().sampledAt())) {
            throw new IllegalArgumentException("identity " + train.name());
          }
          if (train.head() > old.limit()) {
            // STOP 的展示终点固定在旧车头。制动中的位移单列统计，仍打断封闭试验的连续资格。
            if (old.train().fixed() == SignalAspect.STOP) {
              fixedStop++;
            } else if (old.aspect() == SignalAspect.STOP) {
              shadowStop++;
            } else {
              past++;
            }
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
      longest = Math.max(longest, consecutive);
      sharedEdges += shared;
      longConsists += large;
      tailCrossings += crossings;
      minGap = gap;
      if (batch.isPresent()) {
        ranges.orElseThrow().publish(batch.get());
      }
      previous = Optional.of(result);
      version = expected;
      // 只读观察允许较稀疏的帧，试验则需连续三帧满足更严格时限，越界后重新建立基线。
      if (!strictContinuity) {
        eligibleFrames = 0;
      }
      eligibleFrames = past + fixedStop + shadowStop > 0 ? 0 : eligibleFrames + 1;
      afterFixedStop += fixedStop;
      afterShadowStop += shadowStop;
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
  private int edgeAt(double position) {
    return SectionPlan.edgeAt(ends, position);
  }

  private void verifyRange(
      ShadowFrame.Train train,
      int first,
      double through,
      Map<OccupancyResource, Set<String>> coOwners,
      TrainObservations.Budget budget) {
    if (train.tail() == 0) {
      verifyOwner(nodes.getFirst(), train.name(), false, budget);
    }
    for (int i = first; i < edges.size(); i++) {
      double start = i == 0 ? 0 : ends.get(i - 1);
      var shared = coOwners.get(edges.get(i));
      if (shared == null || !shared.contains(train.name())) {
        verifyOwner(
            edges.get(i),
            train.name(),
            through > Math.max(start, train.head()) && ends.get(i) > train.head(),
            budget);
      }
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
