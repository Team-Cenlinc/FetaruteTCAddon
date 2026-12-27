package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SectionIndication;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.AuthorizationPurpose;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ClaimRole;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyClaim;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyRequest;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ResourceKind;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SectionFence;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.TrainNameNormalizer;

/**
 * 正式账本的一次本地封闭试验。首尾固定区、单线和 CONFLICT 从不共享。每轮按前车尾端计算速度上界， 运行时即使原本是 STOP 也要重新经过正常的信号判定、acquire
 * 和令牌提交才能发车。 丢失任一车的证据就冻结整批，关闭会话和删除 claim 均不会解除封锁。
 */
final class SharedSection implements SectionFence {
  private record Permit(ShadowFrame.Train train, int first, double speed, double room) {}

  private record Frame(long at, long tick, Map<String, Permit> permits) {}

  private final SectionRoster roster;
  private final Map<OccupancyResource, Integer> protectedOffsets = new HashMap<>();
  private final Map<EdgeId, Integer> offsets = new HashMap<>();
  private final Set<String> names;
  private final Set<String> logical;
  private final Map<String, Integer> positions = new HashMap<>();
  private final Set<String> followers;
  private final Set<OccupancyResource> edges = new java.util.HashSet<>();
  private final Set<OccupancyResource> resources;
  private volatile boolean revoked;
  private java.util.function.BooleanSupplier synchronizedFrame = () -> true;
  private final LongSupplier clock;
  private volatile Optional<Frame> live = Optional.empty();

  SharedSection(SectionRoster roster, LongSupplier clock) {
    this.roster = roster;
    this.clock = clock;
    this.names =
        roster.members().stream()
            .map(SectionRoster.Member::name)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
    logical =
        names.stream()
            .map(TrainNameNormalizer::normalizeKey)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
    for (var member : roster.members()) {
      positions.put(TrainNameNormalizer.normalizeKey(member.name()), positions.size() + 1);
    }
    followers =
        roster.members().stream()
            .skip(1)
            .map(member -> TrainNameNormalizer.normalizeKey(member.name()))
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
    var nodes = roster.nodes();
    for (int i = 0; i < roster.ends().size(); i++) {
      var from = NodeId.of(nodes.get(i));
      var edge = EdgeId.undirected(from, NodeId.of(nodes.get(i + 1)));
      offsets.put(edge, i);
      edges.add(OccupancyResource.forEdge(edge));
      if (i > 0 && i < roster.exit()) {
        protectedOffsets.put(OccupancyResource.forEdge(edge), i);
      }
      if (i > 0 && i <= roster.exit()) {
        protectedOffsets.put(OccupancyResource.forNode(from), i);
      }
    }
    resources = Set.copyOf(protectedOffsets.keySet());
  }

  /** 当前共享区内尚有前车的逻辑车名。封锁时保留车序，只有正式交接才改变名单。 */
  Set<String> followers() {
    return followers;
  }

  /** 前车已移交固定闭塞。只继承同一帧剩余成员的上限，不给新首车提前提速。 */
  void inherit(SharedSection old) {
    if (!old.fresh() || !old.roster.following().equals(roster)) {
      throw new IllegalStateException("section-handoff");
    }
    synchronizedFrame = old.synchronizedFrame;
    live = old.live;
  }

  SectionRoster roster() {
    return roster;
  }

  Set<OccupancyResource> resources() {
    return resources;
  }

  @Override
  public void revoke() {
    revoked = true;
    freeze();
  }

  boolean revoked() {
    return revoked;
  }

  void bind(java.util.function.BooleanSupplier current) {
    synchronizedFrame = current;
  }

  void freeze() {
    synchronizedFrame = () -> true;
    live = Optional.empty();
  }

  boolean active() {
    return live.isPresent();
  }

  @Override
  public boolean fresh() {
    var f = live.orElse(null);
    if (f == null) {
      return false;
    }
    long age = clock.getAsLong() - f.at();
    return !revoked
        && age >= 0
        && age < BrakeTrial.MAX_GAP_NANOS
        && synchronizedFrame.getAsBoolean();
  }

  @Override
  public boolean member(String train) {
    return train != null && names.contains(train);
  }

  @Override
  public boolean coversTrain(String train) {
    return member(train) || logical.contains(TrainNameNormalizer.normalizeKey(train));
  }

  @Override
  public boolean protects(OccupancyResource resource) {
    return protectedOffsets.containsKey(resource);
  }

  /** 令牌未签发前只求同向跟驰的上界，不使用后车当前的红灯推断空间，也不预测前车会继续走。 */
  void renew(
      ShadowFrame source,
      MovingAuthority.Batch batch,
      double fraction,
      TrainObservations.Budget budget) {
    var old = live;
    boolean success = false;
    try {
      if (revoked
          || batch.grants().size() != roster.members().size()
          || source.sequence() != batch.sequence()
          || source.sampledAt() != batch.sampledAt()
          || !(fraction > 0 && fraction <= 1)
          || old.filter(
                  f ->
                      f.tick() + 1 != batch.sequence()
                          || batch.sampledAt() <= f.at()
                          || batch.sampledAt() - f.at() >= BrakeTrial.MAX_GAP_NANOS)
              .isPresent()) {
        throw new IllegalArgumentException("section-continuity");
      }
      var permits = new HashMap<String, Permit>();
      double ahead = Double.POSITIVE_INFINITY;
      String front = "";
      for (int i = 0; i < batch.grants().size(); i++) {
        budget.check();
        var g = batch.grants().get(i);
        var t = g.train();
        if (!roster.members().get(i).matches(t)
            || g.through() >= ahead
            || t.head() >= ahead
            || !Double.isFinite(g.tail())
            || g.tail() > t.tail()
            || g.tail() < 0) {
          throw new IllegalArgumentException("section-order");
        }
        var evidence = source.fixedReplay().orElseThrow().evidence().get(t.headId());
        if (evidence == null || evidence.plan().directedEdges().isEmpty()) {
          throw new IllegalArgumentException("section-plan");
        }
        var first = offsets.get(evidence.plan().directedEdges().getFirst().edgeId());
        if (first == null) {
          throw new IllegalArgumentException("section-edge");
        }
        double speed = Double.POSITIVE_INFINITY;
        double room = 0;
        if (i > 0) {
          var p = source.predict(t, Optional.of(front), ahead, SignalAspect.PROCEED);
          room = Math.max(0, p.remaining() - source.stopMargin());
          speed =
              p.aspect() == SignalAspect.STOP
                  ? 0
                  : Math.min(p.speedCap().orElse(0), Math.sqrt(2 * t.decel() * fraction * room));
          if (!Double.isFinite(speed)) {
            throw new IllegalArgumentException("section-brake");
          }
        }
        permits.put(t.name(), new Permit(t, first, speed, room));
        ahead = g.tail();
        front = t.name();
      }
      budget.check();
      live = Optional.of(new Frame(batch.sampledAt(), batch.sequence(), Map.copyOf(permits)));
      if (!fresh()) {
        throw new IllegalArgumentException("section-stale");
      }
      success = true;
    } finally {
      if (!success) {
        freeze();
      }
    }
  }

  /** 仅向本区成员展示正式车序。别名或过期帧只能显示封锁，不外推前车位置。 */
  Optional<SectionIndication> indication(String name) {
    Integer position = positions.get(TrainNameNormalizer.normalizeKey(name));
    if (position == null) {
      return Optional.empty();
    }
    var permit = live.filter(frame -> fresh()).map(frame -> frame.permits().get(name));
    Optional<SectionIndication.Limit> limit =
        permit
            .filter(p -> Double.isFinite(p.speed()))
            .map(p -> new SectionIndication.Limit(p.room(), p.speed()));
    return Optional.of(new SectionIndication(position, positions.size(), permit.isEmpty(), limit));
  }

  /** 控制台只对当前两列车都在正式车序内、且实际允许共用的内部资源消除重复占用提示。 */
  boolean sharedClaim(String train, OccupancyClaim claim) {
    return fresh()
        && member(train)
        && member(claim.trainName())
        && protects(claim.resource())
        && shareable(claim.role());
  }

  private static boolean shareable(ClaimRole role) {
    return role == ClaimRole.MOVEMENT_REQUIRED
        || role == ClaimRole.PROTECTIVE_RETAIN
        || role == ClaimRole.PHYSICAL_FOOTPRINT
        || role == ClaimRole.HOLD_ONLY;
  }

  /** 每次下发时再夹紧，不能被同 tick 稍后的周期下发或健康监控重发覆盖。 */
  double speed(String name) {
    if (!member(name)) {
      return logical.contains(TrainNameNormalizer.normalizeKey(name))
          ? 0
          : Double.POSITIVE_INFINITY;
    }
    var frame = live.orElse(null);
    return frame != null && fresh() ? frame.permits().get(name).speed() : 0;
  }

  /** 正式窗口必须走本帧同一有向路径。分支、跳边、倒序、拆分别名和解锁申请均不获得共享资格。 */
  @Override
  public boolean permits(OccupancyRequest request) {
    if (!request.hasMovementRequiredResources()) {
      return true;
    }
    String name = request.trainName();
    if (!member(name)) {
      if (logical.contains(TrainNameNormalizer.normalizeKey(name))) {
        return false;
      }
      for (var resource : request.resourceList()) {
        if ((protects(resource) || (edges.contains(resource) && !fresh()))
            && request.intentFor(resource).hardAuthority()) {
          return false;
        }
      }
      return true;
    }
    var frame = live.orElse(null);
    var ctx = request.directedContext().orElse(null);
    if (frame == null
        || !fresh()
        || request.purpose() != AuthorizationPurpose.RUNTIME_MOVE
        || ctx == null
        || ctx.directedEdges().isEmpty()
        || ctx.expandedPathNodes().size() != ctx.directedEdges().size() + 1
        || !request.unresolvedDirectionKeys().isEmpty()
        || !ctx.trainKey().equals(TrainNameNormalizer.normalizeKey(name))) {
      return false;
    }
    var permit = frame.permits().get(name);
    var t = permit.train();
    if (permit.speed() <= 0
        || ctx.currentIndex() != t.routeIndex()
        || !ctx.routeId().equals(request.routeId())
        || request.routeId().filter(r -> r.value().equals(t.routeCode())).isEmpty()) {
      return false;
    }
    var steps = ctx.directedEdges();
    int count = Math.min(steps.size(), roster.ends().size() - permit.first());
    // 路径离开试验区后绕回相同物理边，不能用第一次经过的证据再次申请。
    for (int j = count; j < steps.size(); j++) {
      if (offsets.containsKey(steps.get(j).edgeId())) {
        return false;
      }
    }
    for (int j = 0; j < count; j++) {
      var step = steps.get(j);
      int i = permit.first() + j;
      if (!ctx.expandedPathNodes().get(j).equals(step.fromNode())
          || !ctx.expandedPathNodes().get(j + 1).equals(step.toNode())
          || offsets.getOrDefault(step.edgeId(), -1) != i
          || !roster.nodes().get(i).equals(step.fromNode().value())
          || !roster.nodes().get(i + 1).equals(step.toNode().value())) {
        return false;
      }
    }
    for (var resource : request.resourceList()) {
      var i = protectedOffsets.get(resource);
      if (i != null && request.intentFor(resource).hardAuthority()) {
        int end = permit.first() + count;
        if (i < permit.first() || i > end || (i == end && resource.kind() == ResourceKind.EDGE)) {
          return false;
        }
      }
    }
    return true;
  }

  @Override
  public boolean shares(
      OccupancyRequest request, OccupancyResource resource, OccupancyClaim other) {
    return protects(resource)
        && member(request.trainName())
        && member(other.trainName())
        && !request.trainName().equals(other.trainName())
        && other.resource().equals(resource)
        && shareable(other.role())
        && request.intentFor(resource).hardAuthority()
        && fresh();
  }
}
