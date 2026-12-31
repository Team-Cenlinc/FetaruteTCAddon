package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.MovementAuthorizationToken;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeStopState;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.MovementPlanSnapshot;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.TrainNameNormalizer;

/** 现场只读回放。主线程从选区列车现有的信号链取证，后台只核对不可变路径和已持有的硬资源。 固定信号和既有授权同时限制结果。旧票据、缺证、跨界及未对齐的进路不能用跟驰预测补全。 */
final class FixedReplay {
  @FunctionalInterface
  interface Lookup {
    Optional<MovementAuthorizationToken> peek(String name, Instant now);
  }

  /** 封存本轮计划和仍有实占支持的授权。STOP 可没有令牌，保留它是为了限制后车。 */
  static final class Evidence {
    private final MovementPlanSnapshot plan;
    private final Optional<MovementAuthorizationToken> token;
    private final Optional<RuntimeStopState> hold;
    private volatile boolean pathVerified;

    private Evidence(
        MovementPlanSnapshot plan,
        Optional<MovementAuthorizationToken> token,
        Optional<RuntimeStopState> hold) {
      this.plan = plan;
      this.token = token;
      this.hold = hold;
    }

    MovementPlanSnapshot plan() {
      return plan;
    }

    Optional<MovementAuthorizationToken> token() {
      return token;
    }

    Optional<RuntimeStopState> hold() {
      return hold;
    }

    Evidence(MovementPlanSnapshot plan, Optional<MovementAuthorizationToken> token) {
      this(plan, token, Optional.empty());
    }

    double end(ShadowFrame.Train train, Map<EdgeId, Double> ends, double length) {
      if (train.fixed() == SignalAspect.STOP) {
        return train.head();
      }
      var held = token.orElseThrow(() -> missing(train));
      int count = held.authorizedEdgeCount();
      var nodes = plan.expandedPathNodes();
      var edges = plan.directedEdges();
      if (!held.active()
          || !held.hasPhysicalAuthorityBoundary()
          || held.committedDestination().isEmpty()
          || !held.trainName().equals(train.name())
          || !TrainNameNormalizer.sameLogicalTrain(plan.trainKey(), train.name())
          || plan.routeIndex() != train.routeIndex()
          || plan.routeId().filter(id -> id.value().equals(train.routeCode())).isEmpty()
          || train.fixed() != held.aspect()
          || count > edges.size()
          || nodes.size() != edges.size() + 1
          || !nodes.getFirst().equals(held.fromNode())
          || !held.authorityEndNode().orElseThrow().equals(nodes.get(count))) {
        throw missing(train);
      }
      if (!pathVerified) {
        verifyPath(held, train);
      }
      double limit = 0;
      // 完整授权已在 verifyPath 核验。里程只读到本选区出口，选区外不猜弧长。
      for (int i = 0; i < count && limit < length; i++) {
        var point = ends.get(edges.get(i).edgeId());
        if (point == null || !Double.isFinite(point) || point <= limit || point > length) {
          throw missing(train);
        }
        limit = point;
      }
      if (limit < train.head()) {
        throw missing(train);
      }
      return limit;
    }

    /** 仅复用不可变计划与令牌之间的逐边覆盖证明。后台回放或同步监督完整核对后才发布成功结果， 不缓存现场持有权、信号、车头里程或本次选区的授权终点。 */
    private void verifyPath(MovementAuthorizationToken held, ShadowFrame.Train train) {
      var hard = Set.copyOf(held.resources());
      var planned = Set.copyOf(plan.movementRequiredResources());
      var edges = plan.directedEdges();
      var nodes = plan.expandedPathNodes();
      for (int i = 0; i < held.authorizedEdgeCount(); i++) {
        var step = edges.get(i);
        if (!step.fromNode().equals(nodes.get(i))
            || !step.toNode().equals(nodes.get(i + 1))
            || !step.edgeId().equals(EdgeId.undirected(step.fromNode(), step.toNode()))
            || !step.coveredBy(hard)
            || !step.coveredBy(planned)) {
          throw missing(train);
        }
      }
      pathVerified = true;
    }
  }

  /** 无服务器句柄的后台输入，边终点里程在整次预览期间复用。 */
  record Frame(
      Map<EdgeId, Double> ends, Map<UUID, Evidence> evidence, OptionalDouble compareMargin) {
    Frame {
      ends = Map.copyOf(ends);
      evidence = Map.copyOf(evidence);
    }

    double end(ShadowFrame.Train train, double length) {
      var captured = evidence.get(train.headId());
      if (captured == null) {
        throw missing(train);
      }
      return captured.end(train, ends, length);
    }
  }

  private final Lookup lookup;
  private final Optional<WaitComparison.Source> comparison;
  private Frame previous;
  private final Map<UUID, Evidence> sampled = new HashMap<>();

  FixedReplay(Map<EdgeId, Double> ends, Lookup lookup) {
    this(ends, lookup, Optional.empty());
  }

  FixedReplay(Map<EdgeId, Double> ends, Lookup lookup, Optional<WaitComparison.Source> comparison) {
    this.comparison = comparison;
    var compareMargin =
        comparison.isPresent()
            ? OptionalDouble.of(comparison.get().margin())
            : OptionalDouble.empty();
    previous = new Frame(ends, Map.of(), compareMargin);
    this.lookup = lookup;
  }

  void reset() {
    sampled.clear();
  }

  void capture(ShadowFrame.Train train, MovementPlanSnapshot plan, Instant now) {
    if (train.fixed() == null) {
      throw missing(train);
    }
    Optional<MovementAuthorizationToken> token = Optional.empty();
    if (train.fixed() != SignalAspect.STOP) {
      token = lookup.peek(train.name(), now);
      if (token.isEmpty()) {
        throw missing(train);
      }
      // 每拍先查实占。只有同一车头仍持有原令牌和原计划才可沿用覆盖证明，停车证据必须重采。
      var prior = previous.evidence().get(train.headId());
      if (prior != null && prior.plan() == plan && prior.token().orElse(null) == token.get()) {
        sampled.put(train.headId(), prior);
        return;
      }
    }
    Optional<RuntimeStopState> hold =
        comparison.isPresent() && train.fixed() == SignalAspect.STOP
            ? comparison.get().capture(train, plan, now)
            : Optional.empty();
    sampled.put(train.headId(), new Evidence(plan, token, hold));
  }

  /** 点名时只绑定刚刚通过 current 复核的那份采样，不能按车名另取更新后的令牌。 */
  Optional<MovementAuthorizationToken> token(UUID headId) {
    return Optional.ofNullable(sampled.get(headId)).flatMap(Evidence::token);
  }

  /** 每拍重新核实令牌。只有所有车头及其计划、令牌证据对象都没变才复用不可变前瞻，车位与停车证据不跨拍缓存。 */
  Frame snapshot() {
    if (!sampled.equals(previous.evidence())) {
      previous = new Frame(previous.ends(), sampled, previous.compareMargin());
    }
    return previous;
  }

  /** 降级不能借用本拍半份采集结果或新换发的令牌。查询同时复核固定实占。 */
  boolean holdsToken(ShadowFrame.Train train, Frame frame) {
    var evidence = frame.evidence().get(train.headId());
    return evidence != null
        && evidence.token().isPresent()
        && lookup.peek(train.name(), Instant.now()).orElse(null) == evidence.token().get();
  }

  /** 领取和显示时再核一次持有者。原计划、车次与信号由原有编组采样器检查。 */
  boolean current(Instant now, TrainObservations.Budget budget) {
    for (var evidence : sampled.values()) {
      budget.check();
      if (evidence.hold().isPresent() && !comparison.orElseThrow().current(evidence.hold().get())) {
        return false;
      }
      if (evidence.token().isPresent()) {
        var old = evidence.token().get();
        if (lookup.peek(old.trainName(), now).filter(token -> token == old).isEmpty()) {
          return false;
        }
      }
    }
    return true;
  }

  private static IllegalArgumentException missing(ShadowFrame.Train train) {
    return new IllegalArgumentException("authority " + train.name());
  }
}
