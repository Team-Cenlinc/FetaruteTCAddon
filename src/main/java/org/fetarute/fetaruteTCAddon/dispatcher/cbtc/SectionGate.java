package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.dispatcher.cbtc.SectionAuthorityReplay.Revision;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ClaimRole;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyDecision;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyRequest;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResourceResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ResourceKind;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.TrainNameNormalizer;

/** 一次离线区间回放的固定进路与候车顺序。只记录已验证输入，实际方向锁、队列和占用仍由 SimpleOccupancyManager 判定。随区间状态一起发布，后台或跨服不能按车名撤销授权。 */
final class SectionGate {
  /** 本地办理凭据。授权使用对象身份校验，旧版本、拆编别名及远端复制件不能用于续行或释放。 */
  record Pass(Revision issued, String uid, OccupancyRequest request) {
    /** 同一会话每次成功提交只发一份凭据；远端引用该编号不获得本地释放权。 */
    String grantId() {
      return issued.session() + ":" + issued.number();
    }
  }

  private final Map<String, Pass> active;
  private final Map<String, Pass> waiting;
  private final Set<String> identities;
  private final boolean inside;
  private final boolean draining;

  SectionGate() {
    this(Map.of(), Map.of(), Set.of());
  }

  private SectionGate(
      Map<String, Pass> active, Map<String, Pass> waiting, Set<OccupancyResource> internal) {
    this.active = active;
    this.waiting = waiting;
    var ids = new HashSet<String>();
    active.values().forEach(pass -> ids.add(pass.uid()));
    waiting.values().forEach(pass -> ids.add(pass.uid()));
    identities = Set.copyOf(ids);
    draining =
        waiting.values().stream()
            .anyMatch(pass -> pass.request().resources().stream().anyMatch(internal::contains));
    inside =
        active.values().stream()
            .anyMatch(pass -> pass.request().resources().stream().anyMatch(internal::contains));
  }

  /** 已有固定车申请区内资源时，封住新入口，直至该批固定申请办理或撤回。 */
  boolean draining() {
    return draining;
  }

  boolean inside() {
    return inside;
  }

  boolean reserved(ShadowFrame.Train train) {
    if (identities.isEmpty()) {
      return false;
    }
    String name = TrainNameNormalizer.normalizeKey(train.name());
    return reservedName(name)
        || train.service().uid().filter(identities::contains).isPresent()
        || train.service().run().filter(identities::contains).isPresent();
  }

  Collection<Pass> candidates() {
    return waiting.values();
  }

  boolean reservedName(String name) {
    return active.containsKey(name) || waiting.containsKey(name);
  }

  Optional<Pass> waiter(String name) {
    return Optional.ofNullable(waiting.get(TrainNameNormalizer.normalizeKey(name)));
  }

  boolean owns(Pass pass) {
    return active.get(key(pass)) == pass;
  }

  boolean queued(Pass pass) {
    return waiting.get(key(pass)) == pass;
  }

  private static String key(Pass pass) {
    return TrainNameNormalizer.normalizeKey(pass.request().trainName());
  }

  /** 先排队后取得时，必须仍是原车、原方向和原窗口。改变请求必须先退队，不能借旧票插队。 */
  boolean accepts(Pass pass, Optional<Pass> previous) {
    if (pass.uid().isBlank()) {
      return false;
    }
    String name = key(pass);
    var old = active.get(name);
    if (previous.isPresent()) {
      if (old != previous.get() || !old.uid().equals(pass.uid())) {
        return false;
      }
      var before = old.request();
      var next = pass.request();
      return before.trainName().equals(next.trainName())
          && before.routeId().equals(next.routeId())
          && before.purpose() == next.purpose()
          && !next.now().isBefore(before.now())
          && continues(before, next)
          && next.resources().containsAll(before.resources())
          && next.corridorDirections()
              .entrySet()
              .containsAll(before.corridorDirections().entrySet())
          && next.directedContext()
              .map(c -> c.switcherPathSignatures())
              .orElse(Map.of())
              .entrySet()
              .containsAll(
                  before
                      .directedContext()
                      .map(c -> c.switcherPathSignatures())
                      .orElse(Map.of())
                      .entrySet());
    }
    if (old != null) {
      return false;
    }
    var queued = waiting.get(name);
    if (queued == null) {
      return !identities.contains(pass.uid());
    }
    return queued.uid().equals(pass.uid())
        && !pass.request().now().isBefore(queued.request().now())
        && queued
            .request()
            .withDirectedOccupancyVersion(pass.issued().number() - 1)
            .withSchedulingMetadata(pass.request().now(), queued.request().priority())
            .equals(pass.request());
  }

  /** 仅在固定进路或队列变更时复制该区间的少量申请。维持首次入队顺序，不按车名重新排序。 */
  SectionGate enqueue(Pass pass, Set<OccupancyResource> internal) {
    var next = new LinkedHashMap<>(waiting);
    if (next.putIfAbsent(key(pass), pass) != null) {
      throw new IllegalArgumentException("already queued");
    }
    return new SectionGate(active, Collections.unmodifiableMap(next), internal);
  }

  SectionGate admit(Pass pass, Set<OccupancyResource> internal) {
    var next = new LinkedHashMap<>(active);
    next.put(key(pass), pass);
    return new SectionGate(
        Collections.unmodifiableMap(next), without(waiting, key(pass)), internal);
  }

  SectionGate remove(Pass pass, Set<OccupancyResource> internal) {
    String name = key(pass);
    if (owns(pass)) {
      return new SectionGate(without(active, name), waiting, internal);
    }
    if (waiting.get(name) != pass) {
      throw new IllegalArgumentException("stale queue");
    }
    return new SectionGate(active, without(waiting, name), internal);
  }

  private static Map<String, Pass> without(Map<String, Pass> source, String name) {
    if (!source.containsKey(name)) {
      return source;
    }
    var next = new LinkedHashMap<>(source);
    next.remove(name);
    return Collections.unmodifiableMap(next);
  }

  /** 入区和优先出清必须有完整的有向固定窗口，不能拿孤立的冲突键或不相连的边和节点充当出口。 */
  static boolean hasExit(OccupancyRequest request) {
    if (request.directedContext().isEmpty()) {
      return false;
    }
    var path = request.directedContext().orElseThrow();
    var nodes = path.expandedPathNodes();
    var edges = path.directedEdges();
    if (path.progressVersion() < 0
        || path.currentIndex() < 0
        || edges.isEmpty()
        || nodes.size() != edges.size() + 1
        || Set.copyOf(nodes).size() != nodes.size()
        || path.currentNode().filter(nodes.getFirst()::equals).isEmpty()) {
      return false;
    }
    var resources = Set.copyOf(request.resources());
    for (int i = 0; i < edges.size(); i++) {
      var step = edges.get(i);
      if (!nodes.get(i).equals(step.fromNode())
          || !nodes.get(i + 1).equals(step.toNode())
          || !step.edgeId().equals(EdgeId.undirected(step.fromNode(), step.toNode()))
          || !step.coveredBy(resources)) {
        return false;
      }
    }
    return true;
  }

  /** 续行只能沿旧窗口剩余的有向边继续，并在末端延伸。即使方向标签未变也不能倒走、 从承诺路径中间分岔或回到已走过的节点。无旧路径的初始占用只接受从已持有节点起步。 */
  private static boolean continues(OccupancyRequest old, OccupancyRequest next) {
    if (old.directedContext().isEmpty()) {
      return next.directedContext().isEmpty()
          ? old.resources().equals(next.resources())
          : hasExit(next)
              && old.resources()
                  .contains(
                      OccupancyResource.forNode(
                          next.directedContext().orElseThrow().expandedPathNodes().getFirst()))
              && old.resources().stream().noneMatch(r -> r.kind() == ResourceKind.EDGE);
    }
    if (!hasExit(old) || !hasExit(next)) {
      return false;
    }
    var prior = old.directedContext().orElseThrow();
    var current = next.directedContext().orElseThrow();
    var nodes = prior.expandedPathNodes();
    var path = current.expandedPathNodes();
    int start = nodes.indexOf(path.getFirst());
    if (start < 0
        || current.currentIndex() < prior.currentIndex()
        || current.progressVersion() < prior.progressVersion()
        || (start > 0 && current.progressVersion() == prior.progressVersion())
        || path.size() < nodes.size() - start
        || !nodes.subList(start, nodes.size()).equals(path.subList(0, nodes.size() - start))) {
      return false;
    }
    var held = Set.copyOf(old.resources());
    for (int i = nodes.size() - start; i < path.size(); i++) {
      if (held.contains(OccupancyResource.forNode(path.get(i)))) {
        return false;
      }
    }
    return true;
  }

  /** 已有冲突区及具体走行资源，续行还要新增出口，不能靠反复续原凭据占据优先级。 */
  static boolean extendsOccupied(OccupancyRequest old, OccupancyRequest request) {
    return old.resources().stream().anyMatch(r -> r.kind() == ResourceKind.CONFLICT)
        && hasExit(request)
        && old.resources()
            .contains(
                OccupancyResource.forNode(
                    request.directedContext().orElseThrow().expandedPathNodes().getFirst()))
        && request.directedContext().orElseThrow().directedEdges().stream()
            .anyMatch(step -> !old.resources().contains(OccupancyResource.forEdge(step.edgeId())));
  }

  /** 只为外车的实体资源阻塞让位。方向不明、对向方向锁、联锁冲突和单纯的排队均不构成理由。 */
  static boolean blockedExit(OccupancyRequest request, OccupancyDecision decision) {
    // 入口、区中和出口有不同的调度含义，不能仅凭「有个 NODE/EDGE 被占」允许越过。
    var end = request.directedContext().orElseThrow().directedEdges().getLast();
    var edge = OccupancyResource.forEdge(end.edgeId());
    var node = OccupancyResource.forNode(end.toNode());
    return !decision.allowed()
        && !decision.conflictRelease()
        && !decision.blockers().isEmpty()
        && decision.blockers().stream()
            .allMatch(
                c ->
                    (c.resource().equals(edge) || c.resource().equals(node))
                        && (c.role() == ClaimRole.MOVEMENT_REQUIRED
                            || c.role() == ClaimRole.PHYSICAL_FOOTPRINT
                            || c.role() == ClaimRole.PROTECTIVE_RETAIN));
  }

  /** 物理联锁只允许全局队首办理。直接使用原队列排序快照，避免给每个非队首重复排序及核查。 单线同向和道岔签名可能允许并行，仍交回原管理器逐笔预检。 */
  Collection<Pass> contenders(SimpleOccupancyManager manager) {
    if (waiting.size() < 2) {
      return candidates();
    }
    var behind = new HashSet<String>();
    for (var queue : manager.snapshotQueues()) {
      if (OccupancyResourceResolver.isInterlockingConflict(queue.resource())) {
        for (int i = 1; i < queue.entries().size(); i++) {
          behind.add(TrainNameNormalizer.normalizeKey(queue.entries().get(i).trainName()));
        }
      }
    }
    if (behind.isEmpty()) {
      return candidates();
    }
    return waiting.values().stream().filter(p -> !behind.contains(key(p))).toList();
  }

  void addRequests(List<OccupancyRequest> target) {
    active.values().forEach(p -> target.add(p.request()));
    waiting.values().forEach(p -> target.add(p.request()));
  }

  void seed(Map<String, OccupancyRequest> target) {
    active.forEach((name, p) -> target.put(name, p.request()));
  }

  List<OccupancyRequest> queuedRequests() {
    return waiting.values().stream().map(Pass::request).toList();
  }

  /**
   * 在隔离副本重现实际阻塞。仅当排队者被续行者已有的硬占用挡住，才交给原 canEnter 记录等待关系。 随后的 acquire
   * 自行判定是否让出队位，绝不直接释放资源、清方向锁或授予冲突释放特权。
   */
  void proveWaits(SimpleOccupancyManager manager, Pass incumbent) {
    for (var waiter : waiting.values()) {
      var request = waiter.request();
      var decision = manager.canEnterPreview(request);
      if (!decision.allowed()
          && decision.blockers().stream()
              .anyMatch(
                  claim ->
                      claim.role() == ClaimRole.MOVEMENT_REQUIRED
                          && claim.trainName().equals(incumbent.request().trainName())
                          && incumbent.request().resources().contains(claim.resource()))) {
        manager.canEnter(request);
      }
    }
  }
}
