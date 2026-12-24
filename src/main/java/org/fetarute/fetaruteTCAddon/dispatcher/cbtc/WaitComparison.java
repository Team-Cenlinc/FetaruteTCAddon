package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeStopState;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ClaimRole;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.MovementPlanSnapshot;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyClaim;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ResourceKind;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;

/** 逐对比较固定闭塞停车与假设的车尾跟驰。只量原车静止时具备起步空间的窗口，不模拟起步之后的轨迹， 也不把该窗口当作到站节省时间。全部状态随诊断会话销毁。 */
final class WaitComparison {
  private WaitComparison() {}

  /** 选区边和内部节点的索引只建一次。端点、冲突资源和区外资源始终不能归入跟驰等待。 */
  static final class Source {
    private record Point(OccupancyResource resource, int edge, double end) {}

    // 与固定授权只读回放的资源上限对齐，拒绝在主线程遍历异常大的窗口。
    private static final int MAX_WINDOW = 256;
    private final Predicate<String> inhibited;
    private final double margin;

    private final Map<String, Point> points = new HashMap<>();
    private final Map<EdgeId, Integer> offsets = new HashMap<>();
    private final Function<String, Optional<RuntimeStopState>> stops;
    private final Function<OccupancyResource, List<OccupancyClaim>> claims;

    Source(
        SectionPlan plan,
        Map<EdgeId, Double> ends,
        double margin,
        Predicate<String> inhibited,
        Function<String, Optional<RuntimeStopState>> stops,
        Function<OccupancyResource, List<OccupancyClaim>> claims) {
      this.margin = margin;
      this.inhibited = inhibited;
      this.stops = stops;
      this.claims = claims;
      for (int i = 0; i < plan.edges().size(); i++) {
        var edge = plan.edges().get(i);
        offsets.put(edge, i);
        double end = ends.get(edge);
        add(OccupancyResource.forEdge(edge), i, end);
        if (i + 1 < plan.edges().size()) {
          add(OccupancyResource.forNode(plan.nodes().get(i + 1).id()), i, end);
        }
      }
    }

    double margin() {
      return margin;
    }

    private void add(OccupancyResource resource, int edge, double end) {
      points.put(resource.toString(), new Point(resource, edge, end));
    }

    /** 禁动与普通占用等待可以分开更新。采集与异步领取均需排除仍有独立禁动的列车。 */
    private Optional<RuntimeStopState> eligibleStop(String train) {
      return inhibited.test(train) ? Optional.empty() : stops.apply(train);
    }

    /** 展开路径可超出本轮前进申请。仅采信当前必须取得的资源，且至少有一条整边。 */
    Optional<RuntimeStopState> capture(
        ShadowFrame.Train train, MovementPlanSnapshot plan, Instant now) {
      if (!stopped(train) || plan.directedEdges().isEmpty()) {
        return Optional.empty();
      }
      var state = eligibleStop(train.name());
      if (state.isEmpty()) {
        return Optional.empty();
      }
      var stop = state.get();
      var first = offsets.get(plan.directedEdges().getFirst().edgeId());
      if (first == null
          || !stop.trainName().equals(train.name())
          || stop.enteredAt().isAfter(now)
          || stop.invalidatesAuthority()
          || stop.releaseCondition()
              != RuntimeStopState.ReleaseCondition.BLOCKING_RESOURCES_RELEASED_OR_TRANSFERRED
          || !(stop.reasonCode().equals("BLOCKED_BY_OCCUPANCY")
              || stop.reasonCode().equals("PROTECTIVE_RETAIN_HOLD"))
          || plan.movementRequiredResources().size() > MAX_WINDOW
          || stop.blockers().isEmpty()
          || stop.blockers().size() > 16) {
        return Optional.empty();
      }
      boolean edge = false;
      for (var blocker : stop.blockers()) {
        var point = points.get(blocker.resource());
        if (point == null
            || point.edge() < first
            || point.end() <= train.head()
            || !plan.movementRequiredResources().contains(point.resource())
            || !live(point.resource(), blocker, stop.enteredAt())) {
          return Optional.empty();
        }
        edge |= point.resource().kind() == ResourceKind.EDGE;
      }
      return edge ? state : Optional.empty();
    }

    /** 同一停车生命周期要求对象未换，资源也没有被释放、转手或降为排队角色。 */
    boolean current(RuntimeStopState stop) {
      if (eligibleStop(stop.trainName()).filter(s -> s == stop).isEmpty()) {
        return false;
      }
      for (var blocker : stop.blockers()) {
        if (!live(points.get(blocker.resource()).resource(), blocker, stop.enteredAt())) {
          return false;
        }
      }
      return true;
    }

    /** 正常刷新保留 acquiredAt。同名车在停因登记后重新拿到资源，不得沿用上次阻塞的证据。 */
    private boolean live(
        OccupancyResource resource, RuntimeStopState.Blocker blocker, Instant enteredAt) {
      var held = claims.apply(resource);
      if (held.size() != 1) {
        return false;
      }
      var claim = held.getFirst();
      return (claim.role() == ClaimRole.MOVEMENT_REQUIRED
              || claim.role() == ClaimRole.PROTECTIVE_RETAIN
              || claim.role() == ClaimRole.PHYSICAL_FOOTPRINT)
          && !claim.acquiredAt().isAfter(enteredAt)
          && claim.role().name().equals(blocker.role())
          && claim.trainName().equals(blocker.owner());
    }
  }

  private static boolean stopped(ShadowFrame.Train train) {
    return train.fixed() == SignalAspect.STOP && train.speed() < 0.001;
  }

  /** 后台只读取同帧不可变证据。直接前车即使正在前进也不预支位移。 */
  record Sample(
      ShadowFrame.Train front,
      ShadowFrame.Train rear,
      Optional<RuntimeStopState> hold,
      boolean room) {
    static Sample of(
        ShadowFrame frame,
        ShadowFrame.Train front,
        ShadowFrame.Train rear,
        Optional<RuntimeStopState> evidence,
        double margin) {
      var hold = evidence;
      if (hold.isPresent()) {
        for (var blocker : hold.get().blockers()) {
          if (!front.name().equals(blocker.owner())) {
            hold = Optional.empty();
            break;
          }
        }
      }
      boolean room = false;
      if (hold.isPresent()) {
        var moving =
            frame.predict(
                rear,
                Optional.of(front.name()),
                front.tail(),
                SignalAspect.PROCEED,
                Math.max(margin, frame.stopMargin()));
        room = moving.aspect() != SignalAspect.STOP && moving.speedCap().orElse(0) > 0;
      }
      return new Sample(front, rear, hold, room);
    }

    boolean follows(Sample prior) {
      return same(front, prior.front)
          && same(rear, prior.rear)
          && Math.abs(rear.head() - prior.rear.head()) <= 0.01
          && Math.abs(rear.tail() - prior.rear.tail()) <= 0.01;
    }

    private static boolean same(ShadowFrame.Train a, ShadowFrame.Train b) {
      return a.headId().equals(b.headId())
          && a.name().equals(b.name())
          && a.route().equals(b.route())
          && a.service().equals(b.service());
    }
  }

  /** 输入已按车头从前到后排列。每列静止后车最多取一对，首车无从比较。结果由 ShadowFrame.Result 统一封存。 */
  static Map<UUID, Sample> evaluate(
      ShadowFrame frame, List<ShadowFrame.Train> order, FixedReplay.Frame fixed) {
    if (fixed.compareMargin().isEmpty() || order.size() < 2) {
      return Map.of();
    }
    Map<UUID, Sample> pairs = new HashMap<>();
    for (int i = 1; i < order.size(); i++) {
      var rear = order.get(i);
      if (stopped(rear)) {
        var hold = fixed.evidence().get(rear.headId()).hold();
        pairs.put(
            rear.headId(),
            Sample.of(frame, order.get(i - 1), rear, hold, fixed.compareMargin().getAsDouble()));
      }
    }
    return pairs;
  }

  /** 统计单位为列车纳秒。保护跨度包含端部余量，不能当作模型标称车长。 */
  static final class Counter {
    private long waiting;
    private long opportunity;

    private void add(long elapsed, boolean room) {
      waiting += elapsed;
      if (room) {
        opportunity += elapsed;
      }
    }

    double seconds() {
      return waiting / 1e9;
    }

    double potential() {
      return opportunity / 1e9;
    }
  }

  /** 只保留上一轮和固定数量的计数器。载入、超时和丢帧均不补算中间等待。 */
  static final class Totals {
    final Counter all = new Counter();
    final Counter longFront = new Counter();
    final Counter longRear = new Counter();
    private final int cadence;
    private final long maxGap;
    private long unattributed;

    Totals() {
      this(false);
    }

    /** 普通回放每四 tick 一次，分段试用逐 tick 采样，后者也遵守封闭试验的失联上限。 */
    Totals(boolean supervised) {
      cadence = supervised ? 1 : TrainObservations.SAMPLE_TICKS;
      maxGap = supervised ? BrakeTrial.MAX_GAP_NANOS : ShadowFrame.MAX_AGE_NANOS;
    }

    private long sequence;
    private long sampledAt;
    private Map<UUID, Sample> previous = Map.of();

    double unknownSeconds() {
      return unattributed / 1e9;
    }

    void resetContinuity() {
      previous = Map.of();
    }

    void accept(ShadowFrame.Result result) {
      long elapsed = result.sampledAt() - sampledAt;
      if (result.sequence() - sequence == cadence && elapsed > 0 && elapsed < maxGap) {
        for (var item : result.waits().entrySet()) {
          var sample = item.getValue();
          var prior = previous.get(item.getKey());
          if (prior == null || !sample.follows(prior)) {
            continue;
          }
          if (sample.hold().isEmpty()
              || prior.hold().isEmpty()
              || sample.hold().get() != prior.hold().get()) {
            unattributed += elapsed;
            continue;
          }
          boolean room = sample.room() && prior.room();
          all.add(elapsed, room);
          if (longTrain(sample.front()) && longTrain(prior.front())) {
            longFront.add(elapsed, room);
          }
          if (longTrain(sample.rear()) && longTrain(prior.rear())) {
            longRear.add(elapsed, room);
          }
        }
      }
      previous = result.waits();
      sequence = result.sequence();
      sampledAt = result.sampledAt();
    }

    static boolean longTrain(ShadowFrame.Train train) {
      return train.head() - train.tail() >= 64;
    }
  }
}
