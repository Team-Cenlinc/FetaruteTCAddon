package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import com.bergerkiller.bukkit.tc.controller.MinecartGroupStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.World;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphInterlockingSupport;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;

/**
 * 根据已提交的有向行车计划发现前后车。每秒按首边配对，站间最多 12 个有名区间，按世界及有向边首段建临时索引， 不遍历全图、不查库、不加载区块。候选只触发只读踏勘，不能代表准入或复活上次封锁。
 */
final class SectionAutoPilot {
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
    if (start == null || first.size() < 2) {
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
    int limit = Math.min(StationSpan.MAX_EDGES, path.size() - 1);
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
      if (i < limit && obstructed(graph, id, path.get(i + 1))) {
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

  /** 选段止于封锁或联锁边之前。这里只查图索引，正式踏勘仍核验单线、全部占用资源和物理覆盖。 */
  private static boolean obstructed(RailGraph graph, NodeId from, NodeId to) {
    var edge = EdgeId.undirected(from, to);
    return graph.isBlocked(edge)
        || graph instanceof RailGraphInterlockingSupport support
            && !support.zoneKeysForEdge(edge).isEmpty();
  }

  /** 从入站边或站间首边寻找同向前车。短窗口仅沿唯一邻边补齐到达站和两条固定出口边，不能补发许可。 */
  private Optional<Candidate> stationCandidate(
      String train, Leg start, RailGraph graph, World world) {
    List<NodeId> path = paths.get(train);
    boolean same = heads.get(start).isEmpty();
    boolean inbound =
        !same && graph.findNode(start.to()).filter(n -> n.type() == NodeType.STATION).isPresent();
    if (!inbound
        && graph.findNode(start.from()).filter(n -> n.type() == NodeType.STATION).isEmpty()) {
      return Optional.empty();
    }
    var ids = new ArrayList<NodeId>();
    if (!inbound) {
      var prior = continuation(graph, start.from(), start.to());
      if (prior.isEmpty()) {
        return Optional.empty();
      }
      ids.add(prior.get());
    }
    int prefix = ids.size();
    var nodes = new ArrayList<RailNode>();
    boolean paired = same;
    int exit = -1;
    var seen = new HashSet<NodeId>();
    int named = 4; // 站间本身、入口一边、出口两边。
    long length = 0;
    for (int i = 0; i < StationSpan.MAX_NODES; i++) {
      if (i >= prefix) {
        if (i - prefix < path.size()) {
          ids.add(path.get(i - prefix));
        } else {
          var next = continuation(graph, ids.getLast(), ids.get(i - 2));
          if (next.isEmpty()) {
            return Optional.empty();
          }
          ids.add(next.get());
        }
      }
      NodeId id = ids.get(i);
      var node = graph.findNode(id);
      if (node.isEmpty() || !seen.add(id) || graph.edgesFrom(id).size() > 2) {
        return Optional.empty();
      }
      nodes.add(node.get());
      if (i > 0) {
        NodeId before = ids.get(i - 1);
        var edge = graph.findEdge(EdgeId.undirected(before, id));
        if (edge.isEmpty()) {
          return Optional.empty();
        }
        length += edge.get().lengthBlocks();
        if (length > SectionPlan.MAX_LENGTH
            || heads.containsKey(new Leg(start.world(), id, before))
            || obstructed(graph, before, id)) {
          return Optional.empty();
        }
        if (i > 1 && exit < 0) {
          String ahead = heads.get(new Leg(start.world(), before, id));
          if (ahead != null && !ahead.equals(train) && !(same && i == 2)) {
            if (paired || ahead.isEmpty()) {
              return Optional.empty();
            }
            paired = true;
          }
          if (node.get().type() == NodeType.STATION) {
            if (!paired) {
              return Optional.empty();
            }
            exit = i;
          } else {
            if (node.get().type() != NodeType.AUTO_BLOCK) {
              named++;
            }
            if (named > StationSpan.MAX_EDGES || !SectionPlan.eligible(node.get(), false)) {
              return Optional.empty();
            }
          }
        }
      }
      if (exit >= 0 && i == exit + 2) {
        if (!SectionPlan.stationSpan(nodes)) {
          return Optional.empty();
        }
        for (var anchor : nodes) {
          var pos = anchor.worldPosition();
          if (pos == null || !world.isChunkLoaded(pos.getBlockX() >> 4, pos.getBlockZ() >> 4)) {
            return Optional.empty();
          }
        }
        return Optional.of(new Candidate(start.world(), ids.getFirst(), id));
      }
    }
    return Optional.empty();
  }

  /** 只补全无分岔的另一条边，不向图外寻路。 */
  private static Optional<NodeId> continuation(RailGraph graph, NodeId at, NodeId previous) {
    var edges = graph.edgesFrom(at);
    if (edges.size() == 2) {
      for (var edge : edges) {
        NodeId other = edge.from().equals(at) ? edge.to() : edge.from();
        if (!other.equals(previous)) {
          return Optional.of(other);
        }
      }
    }
    return Optional.empty();
  }

  /** 只读缓存的有效期与正式观测分开，超预算时放弃本轮，不放宽初选条件。 */
  static Optional<Candidate> discover(
      FetaruteTCAddon plugin, Set<Candidate> cooling, TrainObservations.Budget budget) {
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
      if (budget.expired() || System.nanoTime() - start > BUDGET_NS) {
        return Optional.empty();
      }
      if (group == null || !group.isValid() || group.isEmpty()) {
        continue;
      }
      String name = group.getProperties().getTrainName();
      if (runtime.get().isSectionProtected(name)) {
        continue;
      }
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
      if (budget.expired() || System.nanoTime() - start > BUDGET_NS) {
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
          && !budget.expired()
          && System.nanoTime() - start <= BUDGET_NS) {
        return candidate;
      }
    }
    return Optional.empty();
  }
}
