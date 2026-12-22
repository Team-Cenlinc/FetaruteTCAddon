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
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.AuthorizationPurpose;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ClaimRole;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.HeadwayRule;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyClaim;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyRequest;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ResourceIntent;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspectPolicy;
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
    baseline = seed(this.fixed.requests, Map.of());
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
        && !fixedNames.contains(key(request))
        && !state.tokens().containsKey(key(request))
        && !state.retained().containsKey(key(request))
        && (state.tokens().isEmpty() || !touchesInternal(request))
        && hard(request)
        && clean(baseline, request)
        && (state.manager() == baseline || clean(state.manager(), request));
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
      require(!fixedInside && train.tail() >= 0 && train.head() <= ahead && train.fixed() != null);
      var name = TrainNameNormalizer.normalizeKey(train.name());
      var window =
          Optional.ofNullable(inputs.remove(name))
              .orElseThrow(() -> new IllegalArgumentException("missing window"));
      var request = window.request();
      identify(train, request, ids, cars);
      var old = pending.remove(name);
      require(!fixedNames.contains(name) && (old != null || !retained.containsKey(name)));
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
      var bounded = frame.predict(train, leader, Math.min(ahead, window.hardEnd()), train.fixed());
      if (old != null) {
        require(
            old.downstreamLimit().isEmpty()
                && continuous(old, train, frame.sampledAt(), now)
                && progress(request) >= old.progress()
                && (train.head() <= old.end() || braking(old, train, bounded, frame.sampledAt())));
      }
      double end = bounded.aspect() == SignalAspect.STOP ? train.head() : bounded.limit();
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
      manager = retained.isEmpty() ? baseline : seed(fixed.related(retained.values()), retained);
    }
    return new State(
        manager, Map.copyOf(tokens), Collections.unmodifiableMap(retained), transferred);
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
            && request.unresolvedDirectionKeys().isEmpty()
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
      List<OccupancyRequest> fixed, Map<String, OccupancyRequest> retained) {
    var manager =
        new SimpleOccupancyManager(
            HeadwayRule.fixed(Duration.ZERO), SignalAspectPolicy.defaultPolicy());
    for (var request : fixed) {
      require(
          hard(request)
              && clean(manager, request)
              && manager.acquire(request).allowed()
              && manager.holdsHardAuthority(request));
    }
    for (var request : retained.values()) {
      require(clean(manager, request) && manager.acquire(request).allowed());
      if (request.resources().stream().anyMatch(r -> request.intentFor(r).hardAuthority())) {
        require(manager.holdsHardAuthority(request));
      }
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

  private static boolean hard(OccupancyRequest request) {
    return request.unresolvedDirectionKeys().isEmpty()
        && request.purpose() != AuthorizationPurpose.CONFLICT_CLEARING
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
