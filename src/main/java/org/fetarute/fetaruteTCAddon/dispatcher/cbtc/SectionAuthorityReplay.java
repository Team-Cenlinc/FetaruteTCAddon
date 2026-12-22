package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.cbtc.SectionGate.Pass;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.AuthorizationPurpose;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ClaimRole;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.CorridorDirection;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyClaim;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyRequest;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ResourceIntent;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ResourceKind;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.TrainNameNormalizer;

/**
 * P2 离线单区间事务回放。一个实例只代表一个服务器、世界和一条已核验的单向路径。
 *
 * <p>内部按有序里程核对不重叠范围，固定资源交由隔离的占用管理器判定。两部分全部成功才一起替换。 不接受运行中的管理器，不发布事件，不产生运行时可执行令牌。整轮重放用于故障注入，不在行车
 * tick 调用。
 */
final class SectionAuthorityReplay {
  /** 同一世界重建、同图重启或跨服均不可重用旧版本。 */
  record Revision(String server, UUID world, long graph, UUID session, long number) {}

  /** 同轮固定进路允许的最远里程。停车点、封锁、入口和出口限制由回放输入给出，不能用远端 destination 代替。 */
  record Window(OccupancyRequest request, double hardEnd) {}

  /** 偏移从该有向边入口计算，不取整到下一节点。保护上界还包括尚未证实撤销的旧授权。 */
  record Token(
      Revision revision,
      ShadowFrame.Train train,
      EdgeId edge,
      double offset,
      double end,
      double protectedThrough,
      SignalAspect aspect,
      boolean exitHeld,
      long progress,
      OccupancyRequest request,
      long sampledAt,
      OptionalDouble downstreamLimit) {}

  /** 已拿到下一条固定边的列车逐帧提交跨界实测。仍占用内部时必须保留两侧保护。 */
  record Crossing(Token previous, ShadowFrame.Train observed, Window downstream) {}

  /** 把预览使用的全部输入封存，提交时重新检查时效和占用版本。 */
  record Round(
      Revision expected, ShadowFrame frame, List<Window> windows, List<Crossing> crossings) {
    Round {
      windows = List.copyOf(windows);
      crossings = List.copyOf(crossings);
    }
  }

  private record State(
      SimpleOccupancyManager manager,
      Map<String, Token> tokens,
      Map<String, OccupancyRequest> retained,
      Optional<Token> transferred) {}

  private final SectionPlan plan;
  private final List<Double> ends;
  private final Set<OccupancyResource> internal;
  private final FixedIndex fixed;
  private final SimpleOccupancyManager baseline;
  private final Map<OccupancyResource, Double> clearance;
  private final boolean fixedInside;
  private final Set<String> fixedNames = new HashSet<>();
  private Revision revision;
  private State state;
  private SectionGate gate = new SectionGate();
  // 每个仍在等待的入区申请最多被临时让位一次。按凭据身份区分取消后重排的同名列车。
  private final Set<Pass> deferred = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
  private Optional<Advice> advice = Optional.empty();
  private long sequence = -1;
  private long sampledAt;
  private boolean frozen;

  /** 只接受逐边累计实测弧长。首尾节点、冲突资源及所有区外资源始终保持固定语义。 */
  SectionAuthorityReplay(
      String server,
      UUID world,
      long graph,
      SectionPlan plan,
      List<Double> measuredEnds,
      List<OccupancyRequest> fixed,
      Map<OccupancyResource, Double> clearance) {
    if (server.isBlank()
        || graph < 0
        || !plan.canObserve()
        || measuredEnds.isEmpty()
        || measuredEnds.size() != plan.edges().size()
        || plan.nodes().size() != measuredEnds.size() + 1) {
      throw new IllegalArgumentException("section");
    }
    this.plan = plan;
    this.ends = List.copyOf(measuredEnds);
    this.fixed = new FixedIndex(fixed);
    for (var request : this.fixed.requests) {
      require(fixedNames.add(key(request)));
    }
    revision = new Revision(server, Objects.requireNonNull(world), graph, UUID.randomUUID(), 0);
    Set<NodeId> visited = new HashSet<>();
    Set<OccupancyResource> shared = new HashSet<>();
    double previous = 0;
    for (int i = 0; i < plan.nodes().size(); i++) {
      var node = plan.nodes().get(i);
      boolean endpoint = i == 0 || i == ends.size();
      if (!visited.add(node.id()) || !SectionPlan.eligible(node, endpoint)) {
        throw new IllegalArgumentException("boundary");
      }
      if (!endpoint) {
        shared.add(OccupancyResource.forNode(node.id()));
      }
      if (i > 0) {
        double end = ends.get(i - 1);
        var edge = EdgeId.undirected(plan.nodes().get(i - 1).id(), node.id());
        if (!edge.equals(plan.edges().get(i - 1))
            || !Double.isFinite(end)
            || end <= previous
            || end > 8192) {
          throw new IllegalArgumentException("geometry");
        }
        previous = end;
        shared.add(OccupancyResource.forEdge(edge));
      }
    }
    internal = Set.copyOf(shared);
    // 出口资源的实测出清线在会话开始时封存，不能由请求方在交接中缩短。
    this.clearance = Map.copyOf(clearance);
    this.clearance.forEach(
        (resource, point) ->
            require(
                !internal.contains(resource) && Double.isFinite(point) && point >= ends.getLast()));
    fixedInside = this.fixed.requests.stream().anyMatch(this::touchesInternal);
    baseline = seed(this.fixed.requests, Map.of(), List.of());
    state = new State(baseline, Map.of(), Map.of(), Optional.empty());
  }

  synchronized Revision revision() {
    return revision;
  }

  /** 只有上轮已提交的实例可证明交接来源，预览令牌没有释放权。 */
  synchronized Optional<Token> token(String name) {
    return Optional.ofNullable(state.tokens().get(TrainNameNormalizer.normalizeKey(name)));
  }

  synchronized List<OccupancyClaim> claims() {
    // 诊断按需展开，不在每轮为每个共享资源重复建立和遍历整列持有者。
    var claims = new ArrayList<>(baseline.snapshotClaims());
    if (state.manager() != baseline) {
      for (var claim : state.manager().snapshotClaims()) {
        if (!fixedNames.contains(TrainNameNormalizer.normalizeKey(claim.trainName()))) {
          claims.add(claim);
        }
      }
    }
    for (var token : state.tokens().values()) {
      var request = token.request();
      var roles = new LinkedHashMap<OccupancyResource, ClaimRole>();
      for (var resource : request.resources()) {
        if (internal.contains(resource)) {
          roles.put(resource, ClaimRole.fromIntent(request.intentFor(resource)));
        }
      }
      // 正式窗口可省略后方边。即使车头已交给固定区，也必须显示车尾实占和保留范围。
      for (int i = edgeAt(token.train().tail()); i < ends.size(); i++) {
        roles.putIfAbsent(
            OccupancyResource.forEdge(plan.edges().get(i)), ClaimRole.PHYSICAL_FOOTPRINT);
        if (ends.get(i) > token.protectedThrough() || i + 1 == ends.size()) {
          break;
        }
        roles.putIfAbsent(
            OccupancyResource.forNode(plan.nodes().get(i + 1).id()), ClaimRole.PHYSICAL_FOOTPRINT);
        if (Double.compare(ends.get(i), token.protectedThrough()) == 0) {
          break;
        }
      }
      roles.forEach(
          (resource, role) ->
              claims.add(
                  new OccupancyClaim(
                      resource,
                      request.trainName(),
                      request.routeId(),
                      request.now(),
                      Duration.ZERO,
                      Optional.empty(),
                      role)));
    }
    return List.copyOf(claims);
  }

  /** 固定请求走原有只读判定。同名、大小写和 TC 分裂别名也不能穿透已有里程保护。 */
  synchronized boolean canEnterFixed(OccupancyRequest request) {
    return !frozen
        && !gate.reservedName(key(request))
        && !fixedNames.contains(key(request))
        && !state.tokens().containsKey(key(request))
        && !state.retained().containsKey(key(request))
        && (state.tokens().isEmpty() || !touchesInternal(request))
        && hard(request)
        && clean(baseline, request)
        && (state.manager() == baseline || clean(state.manager(), request));
  }

  /** 固定、范围和排队变更共用 revision。仅办理当前会话的本地请求，不借用传输层的确认消息。 */
  synchronized Optional<Pass> queueFixed(Revision expected, String uid, OccupancyRequest request) {
    var pass = new Pass(nextRevision(), uid, request);
    if (!eligible(expected, pass, Optional.empty()) || !SectionGate.hasExit(request)) {
      return Optional.empty();
    }
    try {
      var next = gate.enqueue(pass, internal);
      var manager = rebuild(next, state.retained(), Optional.empty());
      if (!manager.hasQueueEntry(request.trainName())) {
        return Optional.empty();
      }
      publish(next, manager);
      return Optional.of(pass);
    } catch (IllegalArgumentException rejected) {
      return Optional.empty();
    }
  }

  /** 严格预检和办理走同一条路径。预检只操作隔离副本，不能签发可用于解锁的凭据。 */
  synchronized boolean previewFixed(
      Revision expected, String uid, OccupancyRequest request, Optional<Pass> previous) {
    return prepareFixed(expected, new Pass(nextRevision(), uid, request), previous).isPresent();
  }

  synchronized Optional<Pass> acquireFixed(
      Revision expected, String uid, OccupancyRequest request, Optional<Pass> previous) {
    var pass = new Pass(nextRevision(), uid, request);
    var manager = prepareFixed(expected, pass, previous);
    if (manager.isEmpty()) {
      return Optional.empty();
    }
    publish(gate.admit(pass, internal), manager.get());
    return Optional.of(pass);
  }

  private boolean eligible(Revision expected, Pass pass, Optional<Pass> previous) {
    var request = pass.request();
    String name = key(request);
    return !frozen
        && revision.equals(expected)
        && hard(request)
        && request
            .directedContext()
            .map(
                path ->
                    path.occupancyVersion() == expected.number()
                        && path.trainKey().equals(name)
                        && path.routeId().equals(request.routeId()))
            .orElse(true)
        && !fixedNames.contains(name)
        && !state.tokens().containsKey(name)
        && !state.retained().containsKey(name)
        && gate.accepts(pass, previous)
        && state.tokens().values().stream().noneMatch(t -> sameIdentity(t, pass.uid()))
        && state.transferred().filter(t -> sameIdentity(t, pass.uid())).isEmpty();
  }

  private static boolean sameIdentity(Token token, String uid) {
    var service = token.train().service();
    return service.uid().filter(uid::equals).isPresent()
        || service.run().filter(uid::equals).isPresent();
  }

  private Optional<SimpleOccupancyManager> prepareFixed(
      Revision expected, Pass pass, Optional<Pass> previous) {
    var request = pass.request();
    if (!eligible(expected, pass, previous)
        || (!state.tokens().isEmpty() && touchesInternal(request))) {
      return Optional.empty();
    }
    try {
      var manager = rebuild(gate, state.retained(), Optional.of(request));
      if (previous.isPresent() && SectionGate.extendsOccupied(previous.get().request(), request)) {
        gate.proveWaits(manager, previous.get());
      }
      if (!take(manager, request)) {
        return Optional.empty();
      }
      if (previous.isPresent() && !gate.candidates().isEmpty()) {
        // 续行时原仲裁可能撤过排队者的若干位次。恢复仍在等待的申请，避免丢失其余冲突队列。
        manager = rebuild(gate.admit(pass, internal), state.retained(), Optional.empty());
      }
      return Optional.of(manager);
    } catch (IllegalArgumentException rejected) {
      return Optional.empty();
    }
  }

  /** 退队不撤销实占。固定进路须提供完整出清资源集合，不能借此办理范围车的尾部释放。 */
  synchronized boolean releaseFixed(Revision expected, Pass pass, Set<OccupancyResource> cleared) {
    if (frozen
        || !revision.equals(expected)
        || (gate.owns(pass)
            ? !cleared.equals(Set.copyOf(pass.request().resources()))
            : !cleared.isEmpty())) {
      return false;
    }
    try {
      var next = gate.remove(pass, internal);
      var manager = rebuild(next, state.retained(), Optional.empty());
      publish(next, manager);
      return true;
    } catch (IllegalArgumentException rejected) {
      return false;
    }
  }

  private void publish(SectionGate next, SimpleOccupancyManager manager) {
    deferred.removeIf(p -> !next.queued(p));
    gate = next;
    state = new State(manager, state.tokens(), state.retained(), state.transferred());
    revision = nextRevision();
  }

  /** 只重建受影响的固定申请及其依赖。纯里程更新沿用已验证管理器，不逐帧回放或复制队列。 */
  private SimpleOccupancyManager rebuild(
      SectionGate traffic,
      Map<String, OccupancyRequest> retained,
      Optional<OccupancyRequest> extra) {
    var inputs = new ArrayList<>(retained.values());
    traffic.addRequests(inputs);
    extra.ifPresent(inputs::add);
    if (inputs.isEmpty()) {
      return baseline;
    }
    var held = new LinkedHashMap<>(retained);
    traffic.seed(held);
    return seed(fixed.related(inputs), held, traffic.queuedRequests());
  }

  /** 保护范围按实际边界截取。压线还算占用，同一边上的不同车主独立保留，查询不改变账本。 */
  record Range(String owner, double from, double through) {}

  synchronized List<Range> ranges(EdgeId edge) {
    int i = plan.edges().indexOf(edge);
    if (i < 0) {
      return List.of();
    }
    double start = i == 0 ? 0 : ends.get(i - 1);
    double end = ends.get(i);
    var result = new ArrayList<Range>();
    for (var token : state.tokens().values()) {
      if (token.train().tail() > end || token.protectedThrough() < start) {
        continue;
      }
      result.add(
          new Range(
              token.train().name(),
              Math.max(0, token.train().tail() - start),
              Math.min(end, token.protectedThrough()) - start));
    }
    result.sort(java.util.Comparator.comparingDouble(Range::from));
    return List.copyOf(result);
  }

  /** 只有当前账本中的原件能证明该轮仍可使用，过期、冻结、交接或 STOP 均不撤销保护。 */
  synchronized boolean usable(Token token, long now) {
    long age = now - token.sampledAt();
    return !frozen
        && age >= 0
        && age < ShadowFrame.MAX_AGE_NANOS
        && token.aspect().requiresActiveMovementAuthority()
        && state.tokens().get(key(token.request())) == token;
  }

  /** 已持有固定区的列车请求续行。原占用必须是新申请的子集，禁止靠短窗口覆盖原进路。 */
  record Exit(Pass holder, OccupancyRequest request) {}

  enum Reason {
    CLEAR_OCCUPIED,
    QUEUE,
    BLOCKED_EXIT
  }

  /** 建议没有释放权。提交时以同一版本从头核验候选，不能直接执行预览。 */
  record Choice(String train, Reason reason, List<String> deferred) {}

  private record Candidate(
      Pass pass, SimpleOccupancyManager manager, Reason reason, List<Pass> deferred) {}

  private record Advice(Revision revision, boolean improved, Optional<Choice> result) {}

  /** 只缓存最近一份没有外部续行输入的建议。候车申请及其时间在回放中已封存，冻结或版本变化后不复用。 对照组仅看可直接办理的队列，改进组先试出清，最后再试让位。提交始终重新核验。 */
  synchronized Optional<Choice> recommend(Revision expected, List<Exit> exits, boolean improved) {
    if (frozen || !revision.equals(expected)) {
      return Optional.empty();
    }
    if (exits.isEmpty() && advice.isPresent()) {
      var cached = advice.get();
      if (cached.improved() == improved && cached.revision().equals(expected)) {
        return cached.result();
      }
    }
    var result =
        choose(expected, exits, improved)
            .map(
                c ->
                    new Choice(
                        c.pass().request().trainName(),
                        c.reason(),
                        c.deferred().stream().map(p -> p.request().trainName()).toList()));
    if (exits.isEmpty()) {
      advice = Optional.of(new Advice(expected, improved, result));
    }
    return result;
  }

  /** 每次仅提交一条完整进路，下一条须以新版本重排。优先级不能替代实体出清。 */
  synchronized Optional<Pass> dispatch(Revision expected, List<Exit> exits) {
    var result = choose(expected, exits, true);
    if (result.isEmpty()) {
      return Optional.empty();
    }
    var candidate = result.get();
    var next = gate.admit(candidate.pass(), internal);
    deferred.addAll(candidate.deferred());
    publish(next, candidate.manager());
    return Optional.of(candidate.pass());
  }

  /** 候车输入是局部回放冻结的进路意图。只更新试算版本，沿用原路径与首见时刻，并重新办理全部资源。 */
  private OccupancyRequest pendingRequest(Pass waiter) {
    return waiter.request().withDirectedOccupancyVersion(revision.number());
  }

  private Optional<Candidate> choose(Revision expected, List<Exit> exits, boolean improved) {
    if (frozen || !revision.equals(expected)) {
      return Optional.empty();
    }
    if (improved) {
      // 同一批候选的调用顺序不影响出清次序。先办理更早取得区内进路的列车。
      var ordered = new ArrayList<>(exits);
      ordered.sort(java.util.Comparator.comparingLong(e -> e.holder().issued().number()));
      for (var exit : ordered) {
        var held = exit.holder();
        if (!gate.owns(held) || !SectionGate.extendsOccupied(held.request(), exit.request())) {
          continue;
        }
        var pass = new Pass(nextRevision(), held.uid(), exit.request());
        var manager = prepareFixed(expected, pass, Optional.of(held));
        if (manager.isPresent()) {
          return Optional.of(new Candidate(pass, manager.get(), Reason.CLEAR_OCCUPIED, List.of()));
        }
      }
    }
    if (gate.candidates().isEmpty()) {
      return Optional.empty();
    }
    try {
      return chooseWaiting(expected, improved);
    } catch (IllegalArgumentException rejected) {
      return Optional.empty();
    }
  }

  /** 先试正常办理。仅当全部可竞争车都不能走时，在私有副本逐轮让出出口受阻的队位。 */
  private Optional<Candidate> chooseWaiting(Revision expected, boolean improved) {
    var trial = state.manager();
    Set<Pass> removed = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    while (true) {
      var blocked = new ArrayList<Pass>();
      for (var waiter : gate.contenders(trial)) {
        if (removed.contains(waiter)
            || (!state.tokens().isEmpty() && touchesInternal(waiter.request()))) {
          continue;
        }
        var request = pendingRequest(waiter);
        var decision = trial.canEnterPreview(request);
        if (decision.allowed() && !decision.conflictRelease() && decision.blockers().isEmpty()) {
          var pass = new Pass(nextRevision(), waiter.uid(), request);
          if (removed.isEmpty()) {
            var manager = prepareFixed(expected, pass, Optional.empty());
            if (manager.isPresent()) {
              return Optional.of(new Candidate(pass, manager.get(), Reason.QUEUE, List.of()));
            }
          } else if (eligible(expected, pass, Optional.empty())) {
            // 在完整原队列上复核真正挡住胜者的车。仅共享冲突区、排在后方或签名兼容均不消耗让位次数。
            var proof = rebuild(gate, state.retained(), Optional.empty());
            var displaced = yieldBlockers(proof, request, removed::contains);
            if (!displaced.isEmpty() && take(proof, request)) {
              var restored =
                  rebuild(gate.admit(pass, internal), state.retained(), Optional.empty());
              return Optional.of(new Candidate(pass, restored, Reason.BLOCKED_EXIT, displaced));
            }
          }
        } else if (improved
            && !deferred.contains(waiter)
            && SectionGate.blockedExit(request, decision)) {
          blocked.add(waiter);
        }
      }
      if (blocked.isEmpty()) {
        return Optional.empty();
      }
      if (removed.isEmpty()) {
        trial = rebuild(gate, state.retained(), Optional.empty());
      }
      for (var waiter : blocked) {
        removed.add(waiter);
        trial.removeQueueEntries(waiter.request().trainName(), waiter.request().resources());
      }
    }
  }

  /** 每轮必须移除至少一个可证的队位，总次数不超过副本中的队位数。新队首必须重新核验， 遇到实体占用、未证实等待或方向锁立即放弃整个副本。 */
  private List<Pass> yieldBlockers(
      SimpleOccupancyManager trial,
      OccupancyRequest request,
      java.util.function.Predicate<Pass> allowed) {
    var displaced = new java.util.LinkedHashSet<Pass>();
    while (true) {
      var decision = trial.canEnterPreview(request);
      if (decision.allowed() && !decision.conflictRelease() && decision.blockers().isEmpty()) {
        return List.copyOf(displaced);
      }
      if (decision.conflictRelease() || decision.blockers().isEmpty()) {
        return List.of();
      }
      for (var blocker : decision.blockers()) {
        var waiting = gate.waiter(blocker.trainName()).filter(allowed);
        if (blocker.role() != ClaimRole.QUEUE_POSITION
            || waiting.isEmpty()
            || !trial.yieldQueuePosition(blocker.resource(), blocker.trainName()).removed()) {
          return List.of();
        }
        displaced.add(waiting.get());
      }
    }
  }

  private static boolean take(SimpleOccupancyManager manager, OccupancyRequest request) {
    var decision = manager.acquire(request);
    return manager.staleQueueCleanupCount() == 0
        && decision.allowed()
        && !decision.conflictRelease()
        && decision.blockers().isEmpty()
        && manager.holdsHardAuthority(request);
  }

  private boolean touchesInternal(OccupancyRequest request) {
    return request.resources().stream().anyMatch(internal::contains);
  }

  /** 出清区间后，只有当前固定接管凭据可继续提交下游样本。 */
  synchronized Optional<Token> transferred() {
    return state.transferred();
  }

  /** 失联、封锁、进路或图变化只冻结扩权，保留原账本供核对。 */
  synchronized void freeze() {
    frozen = true;
  }

  synchronized Optional<Map<String, Token>> preview(Round round, long now) {
    return prepare(round, now).map(State::tokens);
  }

  /** 同版本竞争只有第一轮可提交。预览结果不能直接成为授权，失败也不清理历史占用。 */
  synchronized boolean commit(Round round, long now) {
    var next = prepare(round, now);
    if (next.isEmpty()) {
      return false;
    }
    state = next.get();
    revision = nextRevision();
    sequence = round.frame().sequence();
    sampledAt = round.frame().sampledAt();
    return true;
  }

  private Revision nextRevision() {
    return new Revision(
        revision.server(),
        revision.world(),
        revision.graph(),
        revision.session(),
        revision.number() + 1);
  }

  private Optional<State> prepare(Round round, long now) {
    var frame = round.frame();
    long age = now - frame.sampledAt();
    if (frozen
        || !revision.equals(round.expected())
        || frame.sequence() <= sequence
        || age < 0
        || age >= ShadowFrame.MAX_AGE_NANOS
        || (sequence >= 0 && frame.sampledAt() - sampledAt <= 0)
        || Double.compare(frame.length(), ends.getLast()) != 0
        || frame.trains().size() != round.windows().size()) {
      return Optional.empty();
    }
    try {
      return Optional.of(replay(round, now));
    } catch (IllegalArgumentException rejected) {
      return Optional.empty();
    }
  }

  private State replay(Round round, long now) {
    var frame = round.frame();
    var pending = new HashMap<>(state.tokens());
    var retained = new LinkedHashMap<>(state.retained());
    var inputs = new HashMap<String, Window>();
    for (var window : round.windows()) {
      require(inputs.put(key(window.request()), window) == null);
    }
    var tokens = new HashMap<String, Token>();
    var ids = new TrainObservations.Identities();
    Set<UUID> cars = new HashSet<>();
    var next = nextRevision();
    double ahead = frame.length();
    Optional<String> leader = Optional.empty();
    var transferred = state.transferred();
    // 同一出口只允许一个交接序列。缺少区外样本时保留固定占用和身份，绝不按超时释放。
    require(round.crossings().size() <= 1);
    if (transferred.isPresent() && round.crossings().isEmpty()) {
      var held = transferred.get();
      identify(held.train(), held.request(), ids, cars);
    }
    for (var proof : round.crossings()) {
      var old = proof.previous();
      var train = proof.observed();
      var name = TrainNameNormalizer.normalizeKey(train.name());
      require(transferred.isPresent() ? transferred.get() == old : pending.remove(name) == old);
      var request = proof.downstream().request();
      var held =
          Optional.ofNullable(retained.get(name))
              .orElseThrow(() -> new IllegalArgumentException("missing exit protection"));
      require(old.exitHeld());
      identify(train, request, ids, cars);
      validatePath(request, train);
      var edge = exitEdge(request).orElseThrow(() -> new IllegalArgumentException("exit"));
      double hardEnd = proof.downstream().hardEnd();
      require(
          exitEdge(old.request()).filter(edge::equals).isPresent()
              && continuous(old, train, frame.sampledAt(), now)
              && train.head() <= old.downstreamLimit().orElse(old.end())
              && train.fixed() != null
              && train.fixed().requiresActiveMovementAuthority()
              && progress(request) >= old.progress()
              && Double.isFinite(hardEnd)
              && hardEnd > frame.length()
              && train.head() <= hardEnd);
      var authority = frame.predict(train, Optional.empty(), hardEnd, train.fixed());
      require(authority.aspect().requiresActiveMovementAuthority());
      var external = exitRequest(request);
      // 交接只续期已有固定资源，不得在最后一帧夹带未办理的新进路或偷换方向。
      if (!sameProtection(held, external)) {
        // 后窗自然滚动只允许删除已经出清的入口保护，方向和剩余资源必须完全一致。
        var entry = OccupancyResource.forNode(plan.nodes().getFirst().id());
        require(
            train.tail() > 0
                && held.resources().contains(entry)
                && held.intentFor(entry) == ResourceIntent.PROTECTIVE_RETAIN
                && !external.resources().contains(entry));
        var intents = new HashMap<>(held.resourceIntents());
        intents.put(entry, ResourceIntent.LOOKAHEAD_PREVIEW);
        require(
            sameProtection(
                held.withResourceIntents(intents).withoutLookaheadPreviewResources(), external));
        retained.put(name, external);
      }
      var receipt =
          new Token(
              next,
              train,
              old.edge(),
              old.offset(),
              old.end(),
              frame.length(),
              SignalAspect.STOP,
              true,
              progress(request),
              request,
              frame.sampledAt(),
              OptionalDouble.of(authority.limit()));
      if (train.tail() <= frame.length()) {
        tokens.put(name, receipt);
        ahead = train.tail();
        leader = Optional.of(train.name());
      } else if (external.resources().stream()
          .allMatch(r -> train.tail() > clearance.getOrDefault(r, Double.POSITIVE_INFINITY))) {
        retained.remove(name);
        transferred = Optional.empty();
      } else {
        transferred = Optional.of(receipt);
      }
    }
    // 按车头降序只比较直接前车。先核对旧保护的上界，再提交新范围，不逐车扫描所有共享者。
    for (var train : frame.ordered()) {
      require(
          !fixedInside
              && !gate.inside()
              && !gate.reserved(train)
              && train.tail() >= 0
              && train.head() <= ahead
              && train.fixed() != null);
      var name = TrainNameNormalizer.normalizeKey(train.name());
      var window =
          Optional.ofNullable(inputs.remove(name))
              .orElseThrow(() -> new IllegalArgumentException("missing window"));
      var request = window.request();
      identify(train, request, ids, cars);
      var old = pending.remove(name);
      require(
          !fixedNames.contains(name)
              && (old != null || (!gate.draining() && !retained.containsKey(name))));
      require(
          Double.isFinite(window.hardEnd())
              && window.hardEnd() >= train.head()
              && window.hardEnd() <= frame.length());
      validatePath(request, train);
      var nextEdge = exitEdge(request);
      if (Double.compare(window.hardEnd(), frame.length()) == 0) {
        var exit = OccupancyResource.forNode(plan.nodes().getLast().id());
        require(request.resources().contains(exit) && request.intentFor(exit).hardAuthority());
      }
      var bounded = frame.replay(train, leader, ahead, window.hardEnd());
      if (old != null) {
        require(
            old.downstreamLimit().isEmpty()
                && continuous(old, train, frame.sampledAt(), now)
                && progress(request) >= old.progress()
                && (train.head() <= old.end() || braking(old, train, bounded, frame.sampledAt())));
      }
      double end = bounded.limit();
      boolean exitHeld =
          Double.compare(window.hardEnd(), frame.length()) == 0
              && leader.isEmpty()
              && train.head() >= (ends.size() == 1 ? 0 : ends.get(ends.size() - 2))
              && bounded.aspect() != SignalAspect.STOP
              && nextEdge.isPresent();
      double through =
          Math.max(exitHeld ? frame.length() : end, old == null ? end : old.protectedThrough());
      require(leader.isEmpty() || through < ahead);
      int i = edgeAt(end);
      double start = i == 0 ? 0 : ends.get(i - 1);
      tokens.put(
          name,
          new Token(
              next,
              train,
              plan.edges().get(i),
              end - start,
              end,
              through,
              bounded.aspect(),
              exitHeld,
              progress(request),
              request,
              frame.sampledAt(),
              OptionalDouble.empty()));
      ahead = train.tail();
      leader = Optional.of(train.name());
      var held = retained.get(name);
      if (request.resources().stream().anyMatch(r -> !internal.contains(r))) {
        var external = exitRequest(request);
        if (held == null || !sameProtection(held, external)) {
          require(held == null || covers(held, external, train.tail()));
          // 新增外部资源必须经过现有队列，不得通过重建时先写 claim 抢在队头前面。
          require(
              clean(state.manager(), external)
                  || (old != null && exitHeld && canClearRange(train, external)));
          retained.put(name, external);
        }
      } else {
        require(held == null);
      }
    }
    require(pending.isEmpty() && inputs.isEmpty());
    // 已发布的固定管理器只读。仅当所有者或保护发生变化才在隔离实例中重新校验固定集合。
    var manager = state.manager();
    if (!retained.equals(state.retained())) {
      manager = rebuild(gate, retained, Optional.empty());
    }
    return new State(
        manager, Map.copyOf(tokens), Collections.unmodifiableMap(retained), transferred);
  }

  /** 已占区间的先行车要出区，入口排队者却在等这列车尾部下的同一条边。仅在副本让出环内的队位。 最终固定申请仍由原管理器重验方向和全部硬资源。排队者的次序保留在正式回放状态中。 */
  private boolean canClearRange(ShadowFrame.Train incumbent, OccupancyRequest exit) {
    if (gate.candidates().isEmpty()) {
      return false;
    }
    var tailEdge = OccupancyResource.forEdge(plan.edges().get(edgeAt(incumbent.tail())));
    var trial = rebuild(gate, state.retained(), Optional.of(exit));
    return !yieldBlockers(trial, exit, waiter -> waiter.request().resources().contains(tailEdge))
        .isEmpty();
  }

  /** 离线样本采用刚性编组，禁止把投影容差、静止漂移或车体缩短当成出清。 */
  private boolean continuous(Token old, ShadowFrame.Train train, long sample, long now) {
    // 相邻采样足够近也可能在后台排队期间失效，旧授权必须覆盖到提交时刻。
    long age = now - old.sampledAt();
    if (age < 0 || age >= ShadowFrame.MAX_AGE_NANOS) {
      return false;
    }
    var before = old.train();
    double elapsed = (sample - old.sampledAt()) / 1e9;
    double step = train.head() - before.head();
    return TrainObservations.continuous(before, train, sample - old.sampledAt())
        && (train.routeIndex() == before.routeIndex()
            || (train.routeIndex() - before.routeIndex() == 1
                && edgeAt(train.head()) > edgeAt(before.head())))
        && train.speed() <= before.speed() + before.accel() * elapsed + 1e-7
        && before.routeCode().equals(train.routeCode())
        && step >= 0
        && train.tail() >= before.tail()
        && Math.abs(step - (train.tail() - before.tail())) <= 1e-7
        && (Math.max(train.speed(), before.speed()) > 0 || train.tail() <= before.tail())
        && step <= Math.max(before.speed(), train.speed()) * elapsed + 1e-7;
  }

  /** STOP 后的制动轨迹只作观测。不能把保留里程重新当作可执行的前进授权。 */
  private static boolean braking(
      Token old, ShadowFrame.Train train, ShadowFrame.Prediction bounded, long now) {
    var before = old.train();
    double elapsed = (now - old.sampledAt()) / 1e9;
    return old.aspect() == SignalAspect.STOP
        && bounded.aspect() == SignalAspect.STOP
        && train.speed() < before.speed()
        && train.speed() <= Math.max(0, before.speed() - before.decel() * elapsed) + 1e-7
        && train.head() - before.head() <= (before.speed() + train.speed()) * elapsed / 2 + 1e-7
        && train.head() + train.speed() * train.speed() / (2 * train.decel())
            <= old.protectedThrough() + 1e-7;
  }

  private static long progress(OccupancyRequest request) {
    return request.directedContext().orElseThrow().progressVersion();
  }

  /** 仅已严格出清的入口节点可随正式后窗缩短而降为保护或移除。 */
  private boolean covers(OccupancyRequest old, OccupancyRequest request, double tail) {
    var entry = OccupancyResource.forNode(plan.nodes().getFirst().id());
    return request.corridorDirections().entrySet().containsAll(old.corridorDirections().entrySet())
        && old.resources().stream()
            .allMatch(
                r ->
                    (tail > 0 && r.equals(entry))
                        || (request.resources().contains(r)
                            && (!old.intentFor(r).hardAuthority()
                                || request.intentFor(r).hardAuthority())));
  }

  /** 忽略采样时刻及版本，方向、路径签名或资源用途变化时不能复用旧的固定判定。 */
  private static boolean sameProtection(OccupancyRequest old, OccupancyRequest request) {
    // 构造器按首次遇到资源的顺序追加。经过节点后顺序会变化，冲突顺位则必须独立核对。
    if (old.resources().size() != request.resources().size()) {
      return false;
    }
    if (!old.resources().equals(request.resources())
        && !Set.copyOf(old.resources()).containsAll(request.resources())) {
      return false;
    }
    return old.resources().stream().allMatch(r -> old.intentFor(r) == request.intentFor(r))
        && old.corridorDirections().equals(request.corridorDirections())
        && old.conflictEntryOrders().equals(request.conflictEntryOrders())
        && old.priority() == request.priority()
        && old.directedContext()
            .orElseThrow()
            .switcherPathSignatures()
            .equals(request.directedContext().orElseThrow().switcherPathSignatures())
        && old.directedContext()
            .orElseThrow()
            .singleConflictDirections()
            .equals(request.directedContext().orElseThrow().singleConflictDirections());
  }

  private static void identify(
      ShadowFrame.Train train,
      OccupancyRequest request,
      TrainObservations.Identities ids,
      Set<UUID> cars) {
    require(train.service().identity().filter(id -> !id.isBlank()).isPresent());
    ids.add(
        ObservedConsist.Binding.bind(
            Optional.empty(), train.name(), train.route(), train.service(), request.now()));
    for (var car : train.cars()) {
      require(cars.add(car));
    }
  }

  private int edgeAt(double point) {
    int i = java.util.Collections.binarySearch(ends, point);
    return i < 0 ? -i - 1 : i;
  }

  /** 只接受本轮完整、有向的硬窗口。拒绝漏边、换向、跳点及用预览或解锁资源拼出的授权。 */
  private void validatePath(OccupancyRequest request, ShadowFrame.Train train) {
    require(
        request.conflictReleaseHints().isEmpty()
            && knownDirections(request)
            && request.resources().stream()
                .allMatch(
                    r ->
                        request.intentFor(r).hardAuthority()
                            || request.intentFor(r) == ResourceIntent.PROTECTIVE_RETAIN)
            && request.purpose() == AuthorizationPurpose.RUNTIME_MOVE
            && train.name().equals(request.trainName())
            && train.routeCode().equals(plan.routes().get(train.route())));
    var path = request.directedContext().orElseThrow(() -> new IllegalArgumentException("plan"));
    require(
        path.occupancyVersion() == revision.number()
            && path.progressVersion() >= 0
            && path.trainKey().equals(key(request))
            && path.routeId().equals(request.routeId())
            && request.routeId().filter(id -> id.value().equals(train.routeCode())).isPresent()
            && path.currentIndex() >= 0
            && path.currentIndex() == train.routeIndex()
            && path.expandedPathNodes().size() == path.directedEdges().size() + 1);
    var resources = Set.copyOf(request.resources());
    require(resources.size() == request.resources().size() && !resources.isEmpty());
    int start = edgeAt(train.head());
    require(
        !path.expandedPathNodes().isEmpty()
            && path.expandedPathNodes().getFirst().equals(plan.nodes().get(start).id()));
    require(path.directedEdges().size() >= ends.size() - start);
    for (int i = start; i < ends.size(); i++) {
      int j = i - start;
      var step = path.directedEdges().get(j);
      // 车后资源可缺省或仅作保留。车头起至出口的边和内部通过点必须有硬授权。
      var edge = OccupancyResource.forEdge(plan.edges().get(i));
      require(resources.contains(edge) && request.intentFor(edge).hardAuthority());
      if (i > 0) {
        var node = OccupancyResource.forNode(plan.nodes().get(i).id());
        require(resources.contains(node) && request.intentFor(node).hardAuthority());
      }
      require(
          step.edgeId().equals(plan.edges().get(i))
              && step.fromNode().equals(plan.nodes().get(i).id())
              && step.toNode().equals(plan.nodes().get(i + 1).id())
              && step.fromNode().equals(path.expandedPathNodes().get(j))
              && step.toNode().equals(path.expandedPathNodes().get(j + 1)));
    }
  }

  private Optional<EdgeId> exitEdge(OccupancyRequest request) {
    var path = request.directedContext().orElseThrow();
    var exit = plan.nodes().getLast().id();
    int i = path.expandedPathNodes().indexOf(exit);
    if (i < 0 || i >= path.directedEdges().size()) {
      return Optional.empty();
    }
    var step = path.directedEdges().get(i);
    var outgoing = OccupancyResource.forEdge(step.edgeId());
    if (!request.resources().contains(outgoing) || !request.intentFor(outgoing).hardAuthority()) {
      return Optional.empty();
    }
    var hardResources = new HashSet<OccupancyResource>();
    for (var resource : request.resources()) {
      if (request.intentFor(resource).hardAuthority()) {
        hardResources.add(resource);
      }
    }
    // 只要本轮提出固定出边，就不能靠漏报下游站台或把它降为保留资源来绕过占用。
    require(step.coveredBy(hardResources));
    return i == path.directedEdges().size() - 1
            && plan.nodes().stream().noneMatch(n -> n.id().equals(step.toNode()))
            && step.fromNode().equals(exit)
            && step.toNode().equals(path.expandedPathNodes().get(i + 1))
            && !step.toNode().equals(exit)
            && step.edgeId().equals(EdgeId.undirected(exit, step.toNode()))
            && !internal.contains(outgoing)
        ? Optional.of(step.edgeId())
        : Optional.empty();
  }

  /** 移除内部共享需求后完整保留下一区域的固定资源、冲突和方向证据。 */
  private OccupancyRequest exitRequest(OccupancyRequest request) {
    var intents = new HashMap<>(request.resourceIntents());
    for (var resource : request.resources()) {
      if (!internal.contains(resource)) {
        continue;
      }
      intents.put(resource, ResourceIntent.LOOKAHEAD_PREVIEW);
    }
    return request.withResourceIntents(intents).withoutLookaheadPreviewResources();
  }

  /**
   * 按资源索引不可变的初始固定申请。变化时只重放与选区有共同资源的申请及其传递依赖。
   *
   * <p>同一个申请的边、站台、方向及冲突不能分开重放。按原始下标恢复办理顺序，避免改变原有队列判定。
   */
  static final class FixedIndex {
    private final List<OccupancyRequest> requests;
    private final Map<OccupancyResource, List<Integer>> owners = new HashMap<>();

    FixedIndex(List<OccupancyRequest> requests) {
      this.requests = List.copyOf(requests);
      for (int i = 0; i < this.requests.size(); i++) {
        for (var resource : this.requests.get(i).resources()) {
          owners.computeIfAbsent(resource, ignored -> new ArrayList<>()).add(i);
        }
      }
    }

    List<OccupancyRequest> related(Iterable<OccupancyRequest> changes) {
      if (requests.isEmpty()) {
        return List.of();
      }
      var pending = new ArrayDeque<OccupancyResource>();
      changes.forEach(request -> pending.addAll(request.resources()));
      var seen = new HashSet<OccupancyResource>();
      var selected = new TreeSet<Integer>();
      while (!pending.isEmpty()) {
        var resource = pending.removeFirst();
        if (seen.add(resource)) {
          for (int index : owners.getOrDefault(resource, List.of())) {
            if (selected.add(index)) {
              pending.addAll(requests.get(index).resources());
            }
          }
        }
      }
      return selected.stream().map(requests::get).toList();
    }
  }

  private static SimpleOccupancyManager seed(
      List<OccupancyRequest> fixed,
      Map<String, OccupancyRequest> retained,
      List<OccupancyRequest> waiting) {
    var held = new ArrayList<>(fixed);
    fixed.forEach(request -> require(hard(request)));
    held.addAll(retained.values());
    var manager = SimpleOccupancyManager.forReplay(held, waiting);
    for (var request : retained.values()) {
      for (var resource : request.resources()) {
        if (request.intentFor(resource) == ResourceIntent.PROTECTIVE_RETAIN) {
          require(
              manager.claimsOn(resource).stream()
                  .anyMatch(
                      claim ->
                          claim.trainName().equals(request.trainName())
                              && claim.role() == ClaimRole.PROTECTIVE_RETAIN));
        }
      }
    }
    return manager;
  }

  /** 跨入单线前要求有确定的方向。无边界闭环仍由原占用层按严格互斥处理。 */
  private static boolean knownDirections(OccupancyRequest request) {
    if (!request.unresolvedDirectionKeys().isEmpty()) {
      return false;
    }
    for (var resource : request.resources()) {
      if (resource.kind() != ResourceKind.CONFLICT
          || !resource.key().startsWith("single:")
          || resource.key().contains(":cycle:")) {
        continue;
      }
      var direction =
          request.corridorDirections().getOrDefault(resource.key(), CorridorDirection.UNKNOWN);
      if (direction == CorridorDirection.UNKNOWN
          || request
              .directedContext()
              .map(path -> path.singleConflictDirections().get(resource.key()))
              .filter(hint -> hint != direction)
              .isPresent()) {
        return false;
      }
    }
    return true;
  }

  private static boolean hard(OccupancyRequest request) {
    return knownDirections(request)
        && request.purpose() != AuthorizationPurpose.CONFLICT_CLEARING
        && request.purpose() != AuthorizationPurpose.UNLOCK_RESERVATION
        && !request.resources().isEmpty()
        && request.conflictReleaseHints().isEmpty()
        && request.resources().stream().allMatch(r -> request.intentFor(r).hardAuthority());
  }

  private static boolean clean(SimpleOccupancyManager manager, OccupancyRequest request) {
    var decision = manager.canEnterPreview(request);
    return decision.allowed() && !decision.conflictRelease() && decision.blockers().isEmpty();
  }

  private static String key(OccupancyRequest request) {
    return TrainNameNormalizer.normalizeKey(request.trainName());
  }

  private static void require(boolean ok) {
    if (!ok) {
      throw new IllegalArgumentException("incomplete authority");
    }
  }
}
