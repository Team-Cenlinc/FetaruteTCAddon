package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import com.bergerkiller.bukkit.tc.controller.MinecartGroupStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.World;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;

/** 根据已提交的有向行车计划发现前后车。每秒只看每车前 12 条边，按世界及有向边首段建临时索引， 不遍历全图、不查库、不加载区块。候选只触发只读踏勘，不能代表准入或复活上次封锁。 */
final class SectionAutoPilot {
  private static final int MAX_EDGES = 12;
  private static final long BUDGET_NS = 1_000_000;

  record Leg(UUID world, NodeId from, NodeId to) {}

  record Candidate(UUID world, NodeId from, NodeId to) {}

  private final Map<Leg, String> heads = new HashMap<>();
  private final Map<String, Leg> first = new LinkedHashMap<>();
  private final Map<String, List<NodeId>> paths = new HashMap<>();

  /** 同一条首边上已出现多车时不能据此推断谁在前。 */
  void observe(UUID world, String train, List<NodeId> path) {
    if (path.size() < 2) {
      return;
    }
    var leg = new Leg(world, path.get(0), path.get(1));
    heads.merge(leg, train, (a, b) -> "");
    first.put(train, leg);
    paths.put(train, path);
  }

  /** 入口保留一条边，出口至少两条。反向、分支、重复路径与不能给前车留出交接空间的选段不参与。 */
  Optional<Candidate> candidate(String train, RailGraph graph, World world) {
    Leg start = first.get(train);
    if (start == null) {
      return Optional.empty();
    }
    var station = stationCandidate(train, start, graph, world);
    if (station.isPresent() || !train.equals(heads.get(start))) {
      return station;
    }
    if (paths.get(train).size() < 5) {
      return Optional.empty();
    }
    var path = paths.get(train);
    int limit = Math.min(MAX_EDGES, path.size() - 1);
    int end = -1;
    int leader = -1;
    for (int i = 0; i <= limit; i++) {
      NodeId id = path.get(i);
      var node = graph.findNode(id);
      if (node.isEmpty()
          || graph.edgesFrom(id).size() > 2
          || !SectionPlan.eligible(node.get(), true) && !SectionPlan.eligible(node.get(), false)) {
        break;
      }
      for (int j = 0; j < i; j++) {
        if (path.get(j).equals(id)) {
          return Optional.empty();
        }
      }
      if (SectionPlan.eligible(node.get(), true)) {
        end = i;
      }
      if (i > 0 && !SectionPlan.eligible(node.get(), false)) {
        break;
      }
      if (i < limit && heads.containsKey(new Leg(start.world(), path.get(i + 1), id))) {
        return Optional.empty();
      }
      if (i > 0 && i < limit) {
        String ahead = heads.get(new Leg(start.world(), id, path.get(i + 1)));
        if (ahead != null) {
          if (ahead.isEmpty() || ahead.equals(train)) {
            return Optional.empty();
          }
          leader = i;
        }
      }
    }
    if (end < 4
        || leader < 1
        || end - leader < 3
        || !SectionPlan.eligible(graph.findNode(start.from()).orElseThrow(), true)) {
      return Optional.empty();
    }
    // 仅已配对的车查加载状态。空洞不能跨过，远端未加载时可缩短到仍满足出口余量的有名节点。
    // 踏勘仍须逐格复查邻列、轨迹和区块版本；这里绝不获取区块句柄。
    int loadedEnd = -1;
    for (int i = 0; i <= end; i++) {
      var anchor = graph.findNode(path.get(i)).orElseThrow();
      var position = anchor.worldPosition();
      if (position == null
          || !world.isChunkLoaded(position.getBlockX() >> 4, position.getBlockZ() >> 4)) {
        break;
      }
      if (i >= leader + 3 && SectionPlan.eligible(anchor, true)) {
        loadedEnd = i;
      }
    }
    return loadedEnd < 0
        ? Optional.empty()
        : Optional.of(new Candidate(start.world(), start.from(), path.get(loadedEnd)));
  }

  /** 同边车只用于触发踏勘，车序由逐节投影决定。首边相同时只能沿唯一入边向前补一个固定保护点。 */
  private Optional<Candidate> stationCandidate(
      String train, Leg start, RailGraph graph, World world) {
    List<NodeId> path = paths.get(train);
    boolean same = heads.get(start).isEmpty();
    int offset = same ? 0 : 1;
    if (graph.findNode(path.get(offset)).filter(n -> n.type() == NodeType.STATION).isEmpty()) {
      return Optional.empty();
    }
    var ids = new ArrayList<NodeId>(5);
    if (same) {
      for (var edge : graph.edgesFrom(start.from())) {
        var other = edge.from().equals(start.from()) ? edge.to() : edge.from();
        if (!other.equals(start.to())) {
          ids.add(other);
        }
      }
      if (ids.size() != 1) {
        return Optional.empty();
      }
    }
    ids.addAll(path.subList(0, Math.min(path.size(), offset + 4)));
    // 短窗口只补全唯一无分岔的出口作踏勘候选。正式准入另核整段声明顺序和本拍实际申请。
    while (ids.size() < 5) {
      var last = ids.getLast();
      var prior = ids.get(ids.size() - 2);
      int count = ids.size();
      for (var edge : graph.edgesFrom(last)) {
        var other = edge.from().equals(last) ? edge.to() : edge.from();
        if (!other.equals(prior)) {
          ids.add(other);
        }
      }
      if (ids.size() != count + 1) {
        return Optional.empty();
      }
    }
    if (!same) {
      String leader = heads.get(new Leg(start.world(), ids.get(1), ids.get(2)));
      if (leader == null || leader.isEmpty() || leader.equals(train)) {
        return Optional.empty();
      }
    }
    var nodes = new ArrayList<RailNode>(5);
    for (int i = 0; i < ids.size(); i++) {
      var id = ids.get(i);
      if (ids.indexOf(id) != i
          || graph.edgesFrom(id).size() > 2
          || i > 0 && heads.containsKey(new Leg(start.world(), id, ids.get(i - 1)))) {
        return Optional.empty();
      }
      var node = graph.findNode(id);
      if (node.isEmpty()) {
        return Optional.empty();
      }
      var pos = node.get().worldPosition();
      if (pos == null || !world.isChunkLoaded(pos.getBlockX() >> 4, pos.getBlockZ() >> 4)) {
        return Optional.empty();
      }
      nodes.add(node.get());
    }
    return SectionPlan.stationSpan(nodes)
        ? Optional.of(new Candidate(start.world(), ids.getFirst(), ids.getLast()))
        : Optional.empty();
  }

  /** 只读缓存的有效期与正式观测分开，超预算时放弃本轮，不放宽初选条件。 */
  static Optional<Candidate> discover(FetaruteTCAddon plugin, Set<Candidate> cooling) {
    var runtime = plugin.getRuntimeDispatchService();
    // 启动核验和迟加载重建时不读取上轮列车计划，也不触碰 TC 编组列表。
    if (runtime.isEmpty() || runtime.get().captureReadyStartupRecoveryEpoch().isEmpty()) {
      return Optional.empty();
    }
    long start = System.nanoTime();
    Instant now = Instant.now();
    Instant since = now.minusSeconds(2);
    var index = new SectionAutoPilot();
    for (var group : MinecartGroupStore.getGroups()) {
      if (System.nanoTime() - start > BUDGET_NS) {
        return Optional.empty();
      }
      if (group == null || !group.isValid() || group.isEmpty()) {
        continue;
      }
      String name = group.getProperties().getTrainName();
      runtime
          .get()
          .peekForwardMovementPlan(name, since, now)
          .ifPresent(
              plan ->
                  index.observe(
                      group.getWorld().getUID(),
                      name,
                      plan.expandedPathPlan().expandedPathNodes()));
    }
    for (var entry : index.first.entrySet()) {
      if (System.nanoTime() - start > BUDGET_NS) {
        break;
      }
      World world = plugin.getServer().getWorld(entry.getValue().world());
      if (world == null) {
        continue;
      }
      var snapshot = plugin.getRailGraphService().getSnapshot(world);
      if (snapshot.isEmpty()) {
        continue;
      }
      var candidate = index.candidate(entry.getKey(), snapshot.get().graph(), world);
      if (candidate.isPresent()
          && !cooling.contains(candidate.get())
          && System.nanoTime() - start <= BUDGET_NS) {
        return candidate;
      }
    }
    return Optional.empty();
  }
}
