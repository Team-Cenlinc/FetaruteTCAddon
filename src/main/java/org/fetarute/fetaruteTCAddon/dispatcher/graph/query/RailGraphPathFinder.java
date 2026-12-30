package org.fetarute.fetaruteTCAddon.dispatcher.graph.query;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.WeakHashMap;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockIds;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.control.EdgeOverrideRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.network.RailNetwork;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;

/**
 * 在 {@link RailGraph} 上进行最短路查询的工具类。
 *
 * <p>当前实现基于 Dijkstra：对无向稀疏图在诊断场景下足够稳定，同时允许通过 {@link Options#costModel()} 替换代价模型，
 * 为后续“按时间最短/按距离最短/按权重”扩展预留接口。
 *
 * <p>注意：本类不负责解释代价值的单位；单位由 {@link RailEdgeCostModel} 的实现定义（blocks/meters/ms 等）。
 *
 * <h2>等长平局规则（跨进程确定）</h2>
 *
 * <p>多条最短路代价相等（差值不超过 {@code 1e-9}）时，<b>先取区间数最少的</b>；区间数也相同，<b>从终点倒推，每一步在其中取 {@link NodeId}
 * 自然序最小的前驱</b>；同一前驱经多条区间到达时取 {@link org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId} 自然序最小者。
 *
 * <p>区间数优先是为了剪刀渡线：直股是一条区间，穿菱形是"斜线—菱形中心—斜线"三条，图上按轨道步数计长度时两者可以恰好等长。 只比节点序时规划会穿菱形，
 * 而实车沿直股开出，规划路径上的菱形资源永远等不到"经过即释放"，占用一直挂到列车销毁。 少一条区间就少过一组道岔，更接近列车实际走的那条。 建图量长偏短时穿菱形甚至会严格更短，所以 {@link
 * Options#shortestDistance()} 的代价每条区间另加 1 格，把这种情形拉回平局。
 *
 * <p>结果只取决于图的内容，与 {@link RailGraph#edgesFrom} 的遍历顺序无关——若用严格 {@code <} 松弛、优先队列只比距离，等长时"先遍历到的邻居赢"，而
 * {@code Set.copyOf} 的遍历顺序每个 JVM 随机一次，环两股道之类的等长备选就会每次重启换一条。
 *
 * <p>节点序这一层只为可复现，不表达运营偏好（例如"优先 1 道"）：它在简单会让环上恰好选中较小的股道号，但一旦股道两侧还有别的节点，选中的是"靠终点一侧节点 id
 * 较小"的那一条。需要按语义选股道的地方必须显式钉住途经节点（如 DYNAMIC 选台结果），不能依赖平局。
 */
public final class RailGraphPathFinder {

  /** 判定两条路径代价"相等"的容差；与松弛、出队判定共用，保证三处口径一致。 */
  static final double COST_EPSILON = 1e-9;

  /** 每张图快照最多记住多少对起讫点的结果。 */
  private static final int MEMO_LIMIT_PER_GRAPH = 4096;

  /**
   * 最短距离查询的结果，按图快照分开记。
   *
   * <p>运行时每个信号周期都要把交路相邻途经点展开成路径，同一对节点每辆车每轮都重跑一遍搜索。图快照不可变（重建即换新实例）， 运维覆盖视图只在其上加封锁，所以“快照 + 此刻被覆盖封锁的边
   * + 起讫点”相同，结果就相同。快照不再被引用时整张表随之回收。 只记 {@link Options#shortestDistance()}：其他代价模型可能读运行时状态。
   *
   * <p>可在任意线程读写：外层与每张图的表都是同步包装，后台预热写入、主线程查询互不干扰。两个线程同时未命中时各搜一遍、先后写入同一结果， 搜索只取决于图内容，写哪一份都一样。
   */
  private static final Map<RailGraph, Map<MemoKey, Optional<RailGraphPath>>> MEMO =
      Collections.synchronizedMap(new WeakHashMap<>());

  /** 最短路查询选项。 */
  public record Options(RailEdgeCostModel costModel, boolean allowBlockedEdges) {
    public Options {
      Objects.requireNonNull(costModel, "costModel");
    }

    /**
     * 距离最短（以 blocks 计，每条区间另加 1 格抵掉建图量长的少算，见 {@link
     * RailEdgeCostModels#lengthPlusIntervalBlocks()}），并默认跳过被封锁的边。
     */
    public static Options shortestDistance() {
      return SHORTEST_DISTANCE;
    }
  }

  /** {@link Options#shortestDistance()} 的唯一实例；记忆只认它。 */
  private static final Options SHORTEST_DISTANCE =
      new Options(RailEdgeCostModels.lengthPlusIntervalBlocks(), false);

  /**
   * 计算从 {@code from} 到 {@code to} 的最短路径。
   *
   * <p>默认行为不穿越被封锁的边；若需要把封锁边也纳入计算，可在 {@link Options#allowBlockedEdges()} 中显式开启。
   *
   * @return empty 表示不可达或输入节点不存在
   */
  public Optional<RailGraphPath> shortestPath(
      RailGraph graph, NodeId from, NodeId to, Options options) {
    Objects.requireNonNull(graph, "graph");
    Objects.requireNonNull(from, "from");
    Objects.requireNonNull(to, "to");
    Objects.requireNonNull(options, "options");

    if (options != SHORTEST_DISTANCE) {
      return search(graph, from, to, options);
    }
    MemoSlot slot = memoSlot(graph);
    if (slot == null) {
      return search(graph, from, to, options);
    }
    Map<MemoKey, Optional<RailGraphPath>> memo =
        MEMO.computeIfAbsent(slot.snapshot(), ignored -> newMemo());
    MemoKey key = new MemoKey(from, to, slot.overrideBlocked());
    Optional<RailGraphPath> remembered = memo.get(key);
    if (remembered != null) {
      return remembered;
    }
    Optional<RailGraphPath> result = search(graph, from, to, options);
    memo.put(key, result);
    return result;
  }

  /**
   * 这张图上这对起讫点的最短距离结果是否已经记住（只查不算，也不改变淘汰顺序）。
   *
   * <p>供预热统计与测试判断命中；与 {@link #shortestPath} 用同一套键，覆盖视图按此刻被覆盖封锁的边区分。
   */
  public static boolean remembers(RailGraph graph, NodeId from, NodeId to) {
    if (graph == null || from == null || to == null) {
      return false;
    }
    MemoSlot slot = memoSlot(graph);
    if (slot == null) {
      return false;
    }
    Map<MemoKey, Optional<RailGraphPath>> memo = MEMO.get(slot.snapshot());
    return memo != null && memo.containsKey(new MemoKey(from, to, slot.overrideBlocked()));
  }

  /** 每张图快照最多记住多少对起讫点；预热据此给运行时留出余量，免得自己把自己挤掉。 */
  public static int memoCapacityPerGraph() {
    return MEMO_LIMIT_PER_GRAPH;
  }

  /**
   * 记忆落在哪张表、带哪组覆盖封锁；不可记忆的图实现返回 {@code null}。
   *
   * <p>跨世界路网的视图同样不可变（路网重建即换新视图），按视图记忆。
   */
  private static MemoSlot memoSlot(RailGraph graph) {
    if (graph instanceof SimpleRailGraph || graph instanceof RailNetwork.View) {
      return new MemoSlot(graph, Set.of());
    }
    if (graph instanceof EdgeOverrideRailGraph view
        && (view.delegate() instanceof SimpleRailGraph
            || view.delegate() instanceof RailNetwork.View)) {
      return new MemoSlot(view.delegate(), view.overrideBlockedEdges());
    }
    return null;
  }

  private record MemoSlot(RailGraph snapshot, Set<EdgeId> overrideBlocked) {}

  private static Map<MemoKey, Optional<RailGraphPath>> newMemo() {
    return Collections.synchronizedMap(
        new LinkedHashMap<>(16, 0.75f, true) {
          @Override
          protected boolean removeEldestEntry(Map.Entry<MemoKey, Optional<RailGraphPath>> eldest) {
            return size() > MEMO_LIMIT_PER_GRAPH;
          }
        });
  }

  private Optional<RailGraphPath> search(RailGraph graph, NodeId from, NodeId to, Options options) {
    if (graph.findNode(from).isEmpty() || graph.findNode(to).isEmpty()) {
      return Optional.empty();
    }

    if (from.equals(to)) {
      return Optional.of(new RailGraphPath(from, to, List.of(from), List.of(), 0L));
    }

    Map<NodeId, Double> dist = new HashMap<>();
    Map<NodeId, Integer> hops = new HashMap<>();
    Map<NodeId, NodeId> prev = new HashMap<>();
    Map<NodeId, RailEdge> prevEdge = new HashMap<>();
    // 距离相同再比节点：出队顺序只取决于图内容，不取决于入队先后。
    PriorityQueue<Entry> queue =
        new PriorityQueue<>(
            Comparator.comparingDouble(Entry::distance).thenComparing(Entry::nodeId));

    dist.put(from, 0.0);
    hops.put(from, 0);
    queue.add(new Entry(from, 0.0));

    while (!queue.isEmpty()) {
      Entry currentEntry = queue.poll();
      if (currentEntry == null) {
        continue;
      }
      NodeId current = currentEntry.nodeId();
      Double currentBest = dist.get(current);
      if (currentBest == null || Math.abs(currentBest - currentEntry.distance()) > COST_EPSILON) {
        continue;
      }
      if (current.equals(to)) {
        break;
      }

      for (RailEdge edge : graph.edgesFrom(current)) {
        if (edge == null) {
          continue;
        }
        if (!options.allowBlockedEdges() && graph.isBlocked(edge.id())) {
          continue;
        }
        NodeId neighbor = current.equals(edge.from()) ? edge.to() : edge.from();
        if (neighbor == null) {
          continue;
        }
        OptionalDouble costOpt = options.costModel().cost(graph, edge, current, neighbor);
        if (costOpt.isEmpty()) {
          continue;
        }
        double cost = costOpt.getAsDouble();
        if (!Double.isFinite(cost) || cost <= 0.0) {
          continue;
        }
        double nextDistance = currentBest + cost;
        if (!Double.isFinite(nextDistance) || nextDistance < 0.0) {
          continue;
        }

        Double bestKnown = dist.get(neighbor);
        int nextHops = hops.get(current) + (AutoBlockIds.isAutoBlock(neighbor) ? 0 : 1);
        if (bestKnown == null || nextDistance + COST_EPSILON < bestKnown) {
          dist.put(neighbor, nextDistance);
          hops.put(neighbor, nextHops);
          prev.put(neighbor, current);
          prevEdge.put(neighbor, edge);
          queue.add(new Entry(neighbor, nextDistance));
        } else if (nextDistance <= bestKnown + COST_EPSILON
            && prefersPredecessor(
                prev,
                nextHops,
                current,
                edge,
                hops.get(neighbor),
                prev.get(neighbor),
                prevEdge.get(neighbor))) {
          // 等长平局：只换前驱与区间数，不改距离、不重复入队。代价恒为正，所以 neighbor 的全部最短前驱
          // 都严格比它先出队（区间数随之确定），它出队（或作为终点结束搜索）时前驱已是最终的最优者。
          hops.put(neighbor, nextHops);
          prev.put(neighbor, current);
          prevEdge.put(neighbor, edge);
        }
      }
    }

    if (!dist.containsKey(to)) {
      return Optional.empty();
    }

    List<NodeId> nodesReversed = new ArrayList<>();
    List<RailEdge> edgesReversed = new ArrayList<>();
    NodeId current = to;
    nodesReversed.add(current);
    while (!current.equals(from)) {
      RailEdge edge = prevEdge.get(current);
      NodeId parent = prev.get(current);
      if (edge == null || parent == null) {
        return Optional.empty();
      }
      edgesReversed.add(edge);
      current = parent;
      nodesReversed.add(current);
    }

    List<NodeId> nodes = new ArrayList<>(nodesReversed.size());
    for (int i = nodesReversed.size() - 1; i >= 0; i--) {
      nodes.add(nodesReversed.get(i));
    }

    List<RailEdge> edges = new ArrayList<>(edgesReversed.size());
    for (int i = edgesReversed.size() - 1; i >= 0; i--) {
      edges.add(edgesReversed.get(i));
    }

    long totalLengthBlocks = 0L;
    for (RailEdge edge : edges) {
      if (edge == null) {
        continue;
      }
      int length = edge.lengthBlocks();
      if (length > 0) {
        totalLengthBlocks += length;
      }
    }
    return Optional.of(new RailGraphPath(from, to, nodes, edges, totalLengthBlocks));
  }

  /** 等长平局时，候选前驱是否优于已记录的前驱：先比区间数，再比节点，同节点再比区间。 */
  private static boolean prefersPredecessor(
      Map<NodeId, NodeId> previous,
      int candidateHops,
      NodeId candidate,
      RailEdge candidateEdge,
      Integer recordedHops,
      NodeId recorded,
      RailEdge recordedEdge) {
    if (recordedHops == null || recorded == null || recordedEdge == null) {
      return false;
    }
    if (candidateHops != recordedHops) {
      return candidateHops < recordedHops;
    }
    int byNode =
        namedPredecessor(previous, candidate).compareTo(namedPredecessor(previous, recorded));
    if (byNode != 0) {
      return byNode < 0;
    }
    return candidateEdge.id().compareTo(recordedEdge.id()) < 0;
  }

  /** 只在等价、同有名区间数的平局中回看原节点。自动点坐标的字典序不应改变原进路。 */
  private static NodeId namedPredecessor(Map<NodeId, NodeId> previous, NodeId node) {
    while (AutoBlockIds.isAutoBlock(node) && previous.containsKey(node)) {
      node = previous.get(node);
    }
    return node;
  }

  private record MemoKey(NodeId from, NodeId to, Set<EdgeId> overrideBlocked) {}

  private record Entry(NodeId nodeId, double distance) {
    private Entry {
      Objects.requireNonNull(nodeId, "nodeId");
      if (!Double.isFinite(distance) || distance < 0.0) {
        throw new IllegalArgumentException("distance 不能为负");
      }
    }
  }
}
