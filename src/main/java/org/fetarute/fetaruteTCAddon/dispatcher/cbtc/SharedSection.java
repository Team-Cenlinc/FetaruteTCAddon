package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.ToDoubleBiFunction;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SectionIndication;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.AuthorizationPurpose;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ClaimRole;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyClaim;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyRequest;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ResourceIntent;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ResourceKind;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SectionFence;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.TrainNameNormalizer;

/**
 * 正式账本的一次本地封闭试验。首尾固定区、单线和 CONFLICT 从不共享。每轮按前车尾端计算速度上界， 运行时即使原本是 STOP 也要重新经过正常的信号判定、acquire
 * 和令牌提交才能发车。 丢失任一车的证据就冻结整批，关闭会话和删除 claim 均不会解除封锁。
 */
final class SharedSection implements SectionFence {
  private record Permit(
      ShadowFrame.Train train,
      double tail,
      int first,
      Optional<SectionIndication.Limit> limit,
      boolean coversNext,
      boolean boundedByExit) {
    /** 车序交接的首帧仍须保留前一帧的上限，车载显示与执行读取同一份约束。 */
    double speed() {
      return limit.isPresent() ? limit.get().capBps() : Double.POSITIVE_INFINITY;
    }

    double room(MovingAuthority.Grant grant) {
      double distance = grant.end() - train.head();
      return limit.isPresent() ? Math.min(distance, limit.get().blocks()) : distance;
    }

    double cap(MovingAuthority.Grant grant) {
      return Math.min(speed(), grant.capBps().orElse(Double.POSITIVE_INFINITY));
    }
  }

  /** 许可和取得许可时的现场版本一起发布。下一拍核验期间，旧许可仍须满足原来的条件。 */
  private record Frame(
      MovingAuthority.Batch batch,
      FixedReplay.Frame fixed,
      Map<String, Permit> permits,
      BooleanSupplier current,
      double brakeFraction,
      boolean braking) {
    long at() {
      return batch.sampledAt();
    }

    long tick() {
      return batch.sequence();
    }
  }

  private final SectionRoster roster;
  private final Map<OccupancyResource, Integer> protectedOffsets;
  private final SectionPath path;
  private final Set<String> names = new HashSet<>();
  private final Map<String, SectionIndication> positions = new HashMap<>();
  private final Set<String> followers;
  private final Set<OccupancyResource> resources;
  private final TrainObservations.Identities identities = new TrainObservations.Identities();
  private final Set<OccupancyResource> downstream = new HashSet<>();
  private final NodeId exitNode;
  private volatile boolean revoked;
  private final LongSupplier clock;
  private volatile Optional<Frame> live = Optional.empty();
  // 若超时发生在本拍已换帧、尚未完成整批下发时，只能退到上一次完整的制动边界。
  private Optional<Frame> previous = Optional.empty();
  // 仅用于阻止提前释放。锁闭时最后一次完整车位不能给速度、共享、授权或重新申请提供证据。
  private volatile Map<String, Permit> lastPositions = Map.of();

  /** 重启时日志只有节点顺序，现场确认与交接则直接复用选路索引。 */
  SharedSection(SectionRoster roster, LongSupplier clock) {
    this(roster, clock, new SectionPath(roster.nodes()));
  }

  SharedSection(SectionRoster roster, LongSupplier clock, SectionPath path) {
    if (!path.names.equals(roster.nodes())) {
      throw new IllegalArgumentException("section-path");
    }
    this.path = path;
    this.roster = roster;
    this.clock = clock;
    // 名单只装载一次，车序表同时就是跨区逻辑车名索引。实车授权仍精确匹配原名。
    var following = new HashSet<String>();
    for (var member : roster.members()) {
      identities.add(member);
      names.add(member.name());
      String key = TrainNameNormalizer.normalizeKey(member.name());
      if (!positions.isEmpty()) {
        following.add(key);
      }
      positions.put(
          key,
          new SectionIndication(
              positions.size() + 1, roster.members().size(), true, Optional.empty()));
    }
    followers = Set.copyOf(following);
    exitNode = NodeId.of(path.names.get(roster.exit()));
    protectedOffsets = LinkedHashMap.newLinkedHashMap(2 * roster.exit() - 1);
    for (int i = 1; i < roster.exit(); i++) {
      protectedOffsets.put(path.nodeKeys.get(i), i);
      protectedOffsets.put(path.edgeKeys.get(i), i);
    }
    protectedOffsets.put(path.nodeKeys.get(roster.exit()), roster.exit());
    for (int i = roster.exit(); i < path.edges.size(); i++) {
      downstream.add(path.edgeKeys.get(i));
      downstream.add(path.nodeKeys.get(i + 1));
    }
    resources = Collections.unmodifiableSet(protectedOffsets.keySet());
  }

  /** 当前共享区内尚有前车的逻辑车名。封锁时保留车序，只有正式交接才改变名单。 */
  Set<String> followers() {
    return followers;
  }

  /** 前车交接时只换名单。剩余成员沿用同一帧的期限与速度上限，不给新首车提前提速。 */
  SharedSection following() {
    var frame = live;
    if (frame.isEmpty() || frame.get().braking() || !fresh(frame.get())) {
      throw new IllegalStateException("section-handoff");
    }
    var next = new SharedSection(roster.following(), clock, path);
    next.live = frame;
    next.lastPositions = lastPositions;
    return next;
  }

  /** 原名单重新确认时，等待首帧的锁闭窗口也要保留车身，不继承任何行车许可。 */
  SharedSection lockedReplacement(SectionPath surveyed) {
    var replacement = new SharedSection(roster, clock, surveyed);
    replacement.lastPositions = lastPositions;
    return replacement;
  }

  SectionRoster roster() {
    return roster;
  }

  /** 前车保守尾端尚未出清时，后车的移动界限必在独占出口之前。固定申请只需到出口节点，不能抢占出口边。站间共享另外受站界约束，直至交接均不得越站。失效帧不提供普通区间的裁剪依据。 */
  Optional<NodeId> followingStop(String name) {
    if (!followers.contains(TrainNameNormalizer.normalizeKey(name))) {
      return Optional.empty();
    }
    return roster.stationSpan() || livePermit(name).filter(Permit::boundedByExit).isPresent()
        ? Optional.of(exitNode)
        : Optional.empty();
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

  void freeze() {
    live = Optional.empty();
    previous = Optional.empty();
  }

  /** 超时只允许在原许可内制动。拒绝二次超时、撤权、跳拍以及跨越旧帧截止时间的读取。 */
  Optional<MovingAuthority.Batch> brake(
      long tick,
      long version,
      ToDoubleBiFunction<Integer, ShadowFrame.Train> speed,
      TrainObservations observations) {
    var published = live.orElse(null);
    // 续权中途被预算打断时已经撤下了可执行帧。只有本轮超时处理能取回制动基线。
    var base = published == null || published.tick() == tick ? previous.orElse(null) : published;
    if (base == null
        || base.braking()
        || base.tick() + 1 != tick
        || base.batch().version() != version
        || base.batch().grants().size() != names.size()
        || !valid(base)
        || (published != null && published != base && !fresh(published))) {
      return Optional.empty();
    }
    var limited = HashMap.<String, Permit>newHashMap(names.size());
    for (int i = 0; i < names.size(); i++) {
      var grant = base.batch().grants().get(i);
      var train = grant.train();
      var permit = base.permits().get(train.name());
      double actual = speed.applyAsDouble(i, train);
      if (!Double.isFinite(actual) || actual < 0) {
        return Optional.empty();
      }
      // 旧行车界限已扣过最坏延迟。司机重新接收指示时里程表重置，另扣一段保守位移。
      double seconds = BrakeTrial.MAX_GAP_NANOS / 1e9;
      double room = Math.max(0, permit.room(grant) - train.travelDuring(seconds));
      double cap = permit.cap(grant);
      var body = permit;
      if (published != null && published != base) {
        // 下发后超时不能冲掉本拍更近的终点、更低的速度或已经观察到的车头。
        body = published.permits().get(train.name());
        var newer = published.batch().grants().get(i);
        room = Math.min(room, Math.max(0, body.room(newer)));
        cap = Math.min(cap, body.cap(newer));
      }
      cap = Math.min(cap, Math.max(0, Math.min(actual, train.speed()) - train.decel() / 20));
      if (!train.fixed().requiresActiveMovementAuthority()) {
        cap = 0;
      } else if (!observations.holdsToken(train, base.fixed())) {
        return Optional.empty();
      }
      var limit =
          new SectionIndication.Limit(
              room, Math.min(cap, train.brakingLimit(room, base.brakeFraction())));
      limited.put(
          train.name(),
          new Permit(
              body.train().head() > train.head() ? body.train() : train,
              Math.min(permit.tail(), body.tail()),
              permit.first(),
              Optional.of(limit),
              false,
              permit.boundedByExit()));
    }
    var restricted =
        new Frame(
            base.batch(),
            base.fixed(),
            Map.copyOf(limited),
            base.current(),
            base.brakeFraction(),
            true);
    if ((published != null && published != base && !fresh(published))
        || !valid(restricted)
        || live.orElse(null) != published) {
      return Optional.empty();
    }
    live = Optional.of(restricted);
    lastPositions = restricted.permits();
    previous = Optional.empty();
    return Optional.of(base.batch());
  }

  /** 车载制动和保护任务仍需读取原截止时间内的限制，账本交接则必须有完整监督帧。 */
  boolean limitsValid() {
    return fresh(live.orElse(null));
  }

  boolean active() {
    return live.isPresent();
  }

  @Override
  public boolean fresh() {
    var frame = live.orElse(null);
    return frame != null && !frame.braking() && fresh(frame);
  }

  /** 同步检查期间也可能撤权或交接，读完现场再确认返回的仍是本帧。 */
  private boolean fresh(Frame frame) {
    return valid(frame) && live.orElse(null) == frame;
  }

  /** 候选帧尚未发布，只核对其自身的版本和时效。现场检查用时计入许可年龄。 */
  private boolean valid(Frame frame) {
    return frame != null && timely(frame) && frame.current().getAsBoolean() && timely(frame);
  }

  /** 过期或已撤权的帧不再触碰现场，复核结束时仍须在同一有效期内。 */
  private boolean timely(Frame frame) {
    long age = clock.getAsLong() - frame.at();
    return !revoked && age >= 0 && age < BrakeTrial.MAX_GAP_NANOS;
  }

  @Override
  public boolean member(String train) {
    return train != null && names.contains(train);
  }

  @Override
  public boolean coversTrain(String train) {
    return member(train) || positions.containsKey(TrainNameNormalizer.normalizeKey(train));
  }

  @Override
  public boolean conflictsWith(SectionFence other) {
    return !(other instanceof SharedSection gate)
        || !java.util.Collections.disjoint(positions.keySet(), gate.positions.keySet())
        || !java.util.Collections.disjoint(path.edgeSet, gate.path.edgeSet)
        || !java.util.Collections.disjoint(resources, gate.resources)
        || identities.overlaps(gate.identities);
  }

  @Override
  public boolean protects(OccupancyResource resource) {
    return protectedOffsets.containsKey(resource);
  }

  /** 固定窗口可能先于车尾跨过接缝。只复用本轮监督的保守尾端和实测车头，不把前方制动距离算作车体。 */
  @Override
  public boolean coversBody(String train, OccupancyResource resource) {
    if (resource.kind() != ResourceKind.EDGE || !member(train)) {
      return false;
    }
    var i = protectedOffsets.get(resource);
    var permit = lastPositions.get(train);
    return i != null
        && permit != null
        && permit.tail() <= roster.ends().get(i)
        && permit.train().head() >= roster.ends().get(i - 1);
  }

  /** 令牌未签发前只求同向跟驰的上界，不使用后车当前的红灯推断空间，也不预测前车会继续走。 */
  void renew(
      ShadowFrame source,
      MovingAuthority.Batch batch,
      double fraction,
      BooleanSupplier current,
      TrainObservations.Budget budget) {
    var old = live.orElse(null);
    boolean success = false;
    try {
      if (revoked
          || (old == null && previous.isPresent())
          || batch.grants().size() != roster.members().size()
          || source.sequence() != batch.sequence()
          || source.sampledAt() != batch.sampledAt()
          || !(fraction > 0 && fraction <= 1)
          || (old != null
              && (old.tick() + (old.braking() ? 2 : 1) != batch.sequence()
                  || (old.braking() && !fresh(old))
                  || batch.sampledAt() <= old.at()
                  || batch.sampledAt() - old.at() >= BrakeTrial.MAX_GAP_NANOS))) {
        throw new IllegalArgumentException("section-continuity");
      }
      if (roster.stationSpan()) {
        var frontGrant = batch.grants().getFirst();
        var rearGrant = batch.grants().getLast();
        double clearance =
            StationSpan.clearance(
                Math.max(
                    frontGrant.train().head() - frontGrant.train().tail(),
                    rearGrant.train().head() - rearGrant.train().tail()));
        double end = roster.ends().get(roster.exit() - 1) - clearance;
        if (frontGrant.tail() <= roster.ends().getFirst() + clearance
            || !(source.stationBoundary().orElseThrow() <= end)
            || rearGrant.through() >= end
            || rearGrant.train().head() >= end) {
          throw new IllegalArgumentException("station-clearance");
        }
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
        var first = path.offsets.get(evidence.plan().directedEdges().getFirst().edgeId());
        if (first == null) {
          throw new IllegalArgumentException("section-edge");
        }
        Optional<SectionIndication.Limit> limit = Optional.empty();
        if (i > 0) {
          var p = source.predict(t, Optional.of(front), ahead, SignalAspect.PROCEED);
          double room = Math.max(0, p.remaining() - source.stopMargin());
          double speed =
              p.aspect() == SignalAspect.STOP
                  ? 0
                  : Math.min(p.speedCap().orElse(0), t.brakingLimit(room, fraction));
          limit = Optional.of(new SectionIndication.Limit(room, speed));
        }
        // 首车前端可能已过牌，中心仍在入边。只缓存上一帧已有的覆盖证据，不提前推进进度。
        boolean coversNext =
            first + 1 < roster.exit()
                && t.head() >= roster.ends().get(first)
                && g.end() > roster.ends().get(first)
                && t.fixed().requiresActiveMovementAuthority();
        boolean boundedByExit =
            i > 0 && (roster.stationSpan() || ahead <= roster.ends().get(roster.exit() - 1));
        permits.put(t.name(), new Permit(t, g.tail(), first, limit, coversNext, boundedByExit));
        ahead = source.followingBoundary(g.tail());
        front = t.name();
      }
      budget.check();
      var frame =
          new Frame(
              batch,
              source.fixedReplay().orElseThrow(),
              Map.copyOf(permits),
              current,
              fraction,
              false);
      // 图版本和成员复核也占用本拍预算。整帧通过前，外部只能读到旧许可或封锁。
      if (!valid(frame)
          || (old != null && old.braking() && !fresh(old))
          || live.orElse(null) != old) {
        throw new IllegalArgumentException("section-stale");
      }
      budget.check();
      previous = live;
      live = Optional.of(frame);
      lastPositions = frame.permits();
      success = true;
    } catch (TrainObservations.BudgetExceeded timeout) {
      // 外层只可尝试将原帧转为制动，不能把半帧当成新的放行依据。
      if (old != null && !old.braking() && live.orElse(null) == old) {
        previous = live;
        live = Optional.empty();
        success = true;
      }
      throw timeout;
    } finally {
      if (!success) {
        freeze();
      }
    }
  }

  /** 仅向本区成员展示正式车序。别名或过期帧只能显示封锁，不外推前车位置。 */
  Optional<SectionIndication> indication(String name) {
    var locked = positions.get(TrainNameNormalizer.normalizeKey(name));
    if (locked == null) {
      return Optional.empty();
    }
    var permit = livePermit(name);
    return permit.isEmpty()
        ? Optional.of(locked)
        : Optional.of(
            new SectionIndication(locked.position(), locked.count(), false, permit.get().limit()));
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
      return positions.containsKey(TrainNameNormalizer.normalizeKey(name))
          ? 0
          : Double.POSITIVE_INFINITY;
    }
    var permit = livePermit(name);
    return permit.isPresent() ? permit.get().speed() : 0;
  }

  /** 监督下发一次读取同一帧的时效与车速。失效必须撤销整批，不能作为有效零速继续续期。 */
  double requiredSpeed(String name) {
    var permit = livePermit(name);
    if (permit.isEmpty()) {
      throw new IllegalArgumentException("section-invalidated");
    }
    return permit.get().speed();
  }

  private Optional<Permit> livePermit(String name) {
    var frame = live.orElse(null);
    if (!fresh(frame)) {
      return Optional.empty();
    }
    return Optional.ofNullable(frame.permits().get(name));
  }

  /** 正式窗口必须走本帧同一有向路径。分支、跳边、倒序、拆分别名和解锁申请均不获得共享资格。 */
  @Override
  public boolean permits(OccupancyRequest request) {
    if (!request.hasMovementRequiredResources()) {
      return true;
    }
    String name = request.trainName();
    if (!member(name)) {
      if (positions.containsKey(TrainNameNormalizer.normalizeKey(name))) {
        return false;
      }
      for (var resource : request.resourceList()) {
        if ((protects(resource) || (path.edgeSet.contains(resource) && !fresh()))
            && request.intentFor(resource).hardAuthority()) {
          return false;
        }
      }
      return true;
    }
    return matchesPath(request);
  }

  /** 正式申请和只读前瞻都必须与本帧的起点、方向和交路一致。只读请求本身没有可授权的资源。 */
  private boolean matchesPath(OccupancyRequest request) {
    String name = request.trainName();
    var frame = live.orElse(null);
    var ctx = request.directedContext().orElse(null);
    if (!fresh(frame)
        || frame.braking()
        || (request.purpose() != AuthorizationPurpose.RUNTIME_MOVE
            && !(roster.stationSpan()
                && request.purpose() == AuthorizationPurpose.STATION_DEPARTURE))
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
    int first = permit.first();
    if (!roster.nodes().get(first).equals(steps.getFirst().fromNode().value())) {
      // 过牌事件先于下一帧。申请起点、实际进度与上一帧已覆盖的紧邻内节点必须三者一致。
      var from = steps.getFirst().fromNode();
      if (!permit.coversNext()
          || !roster.nodes().get(first + 1).equals(from.value())
          || ctx.lastPassedGraphNode().filter(from::equals).isEmpty()
          || ctx.effectiveFromNode().filter(from::equals).isEmpty()) {
        return false;
      }
      first++;
    }
    if (request.purpose() == AuthorizationPurpose.STATION_DEPARTURE
        && (ctx.lastPassedGraphNode().filter(steps.getFirst().fromNode()::equals).isEmpty()
            || ctx.effectiveFromNode().filter(steps.getFirst().fromNode()::equals).isEmpty())) {
      return false;
    }
    if (permit.boundedByExit() && followers.contains(ctx.trainKey())) {
      // 预告可以描述后续进路。仅拒绝越过共享界限的硬申请，绝不豁免独占边。
      if (first >= roster.exit()) {
        return false;
      }
      for (var resource : request.resourceList()) {
        if (downstream.contains(resource) && request.intentFor(resource).hardAuthority()) {
          return false;
        }
      }
    }
    int count = Math.min(steps.size(), roster.ends().size() - first);
    // 路径离开试验区后绕回相同物理边，不能用第一次经过的证据再次申请。
    for (int j = count; j < steps.size(); j++) {
      if (path.offsets.containsKey(steps.get(j).edgeId())) {
        return false;
      }
    }
    for (int j = 0; j < count; j++) {
      var step = steps.get(j);
      int i = first + j;
      if (!ctx.expandedPathNodes().get(j).equals(step.fromNode())
          || !ctx.expandedPathNodes().get(j + 1).equals(step.toNode())
          || path.offsets.getOrDefault(step.edgeId(), -1) != i
          || !roster.nodes().get(i).equals(step.fromNode().value())
          || !roster.nodes().get(i + 1).equals(step.toNode().value())) {
        return false;
      }
    }
    for (var resource : request.resourceList()) {
      var i = protectedOffsets.get(resource);
      if (i != null && request.intentFor(resource).hardAuthority()) {
        int end = first + count;
        if (i < first || i > end || (i == end && resource.kind() == ResourceKind.EDGE)) {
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
        && fresh()
        && (request.intentFor(resource).hardAuthority()
            // 预告会把车尾保护也改写成 LOOKAHEAD_PREVIEW。后车压在同一段时，
            // 不能把它再次当作前方零距离的固定障碍。实际间距仍由本帧移动界限约束。
            || (request.intentFor(resource) == ResourceIntent.LOOKAHEAD_PREVIEW
                && !request.hasMovementRequiredResources()
                && matchesPath(request)));
  }
}
