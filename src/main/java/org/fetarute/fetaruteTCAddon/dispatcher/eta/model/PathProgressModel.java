package org.fetarute.fetaruteTCAddon.dispatcher.eta.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPath;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPathFinder;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;

/**
 * 路径进度模型：从“线路定义 + 当前索引 + 目标”推导剩余边列表。
 *
 * <p>核心原则：edge-first。
 *
 * <ul>
 *   <li>route 的 waypoints 是“有序节点列表”（用于确定方向）。
 *   <li>若相邻 waypoint 在图中不直连，使用最短路补全（与占用请求构建逻辑一致）。
 * </ul>
 */
public final class PathProgressModel {

  private final RailGraphPathFinder pathFinder = new RailGraphPathFinder();

  /**
   * 剩余路径。
   *
   * @param remainingNodes 剩余节点（首个为列车刚经过的节点）
   * @param remainingEdges 剩余边
   * @param firstEdgeRemainingBlocks 列车已在首边上行驶了一段时首边的剩余长度；为空表示按整条边计
   */
  public record PathProgress(
      List<NodeId> remainingNodes,
      List<RailEdge> remainingEdges,
      OptionalDouble firstEdgeRemainingBlocks) {
    public PathProgress {
      remainingNodes = remainingNodes == null ? List.of() : List.copyOf(remainingNodes);
      remainingEdges = remainingEdges == null ? List.of() : List.copyOf(remainingEdges);
      firstEdgeRemainingBlocks =
          firstEdgeRemainingBlocks == null ? OptionalDouble.empty() : firstEdgeRemainingBlocks;
    }

    public PathProgress(List<NodeId> remainingNodes, List<RailEdge> remainingEdges) {
      this(remainingNodes, remainingEdges, OptionalDouble.empty());
    }

    public int remainingEdgeCount() {
      return remainingEdges.size();
    }

    /** 到目标还剩多少格：第一条区间扣掉已经走过的部分。 */
    public double remainingBlocks() {
      double total = 0.0;
      for (int index = 0; index < remainingEdges.size(); index++) {
        total +=
            index == 0 && firstEdgeRemainingBlocks.isPresent()
                ? firstEdgeRemainingBlocks.getAsDouble()
                : remainingEdges.get(index).lengthBlocks();
      }
      return total;
    }
  }

  /** 计算到目标节点的剩余路径（从 currentIndex->currentIndex+1 开始）。 */
  public Optional<PathProgress> remainingToNode(
      RailGraph graph, RouteDefinition route, int currentIndex, NodeId target) {
    return remainingToNode(graph, route, currentIndex, target, null);
  }

  /**
   * 计算到目标节点的剩余路径，支持从中间图节点开始。
   *
   * <p>若 lastPassedGraphNode 不为 null 且在展开路径中，则从该节点开始计算剩余路径， 这样可以在列车经过中间 waypoint（不在 route 定义中）时正确减少
   * remainingEdgeCount。
   *
   * @param graph 调度图
   * @param route 线路定义
   * @param currentIndex 当前 route waypoint 索引
   * @param target 目标节点
   * @param lastPassedGraphNode 列车经过的最后一个图节点（可为 null）
   */
  public Optional<PathProgress> remainingToNode(
      RailGraph graph,
      RouteDefinition route,
      int currentIndex,
      NodeId target,
      NodeId lastPassedGraphNode) {
    Objects.requireNonNull(graph, "graph");
    Objects.requireNonNull(route, "route");
    Objects.requireNonNull(target, "target");

    List<NodeId> waypoints = route.waypoints();
    if (waypoints.isEmpty() || currentIndex < 0 || currentIndex >= waypoints.size() - 1) {
      return Optional.empty();
    }

    // 找到目标在 waypoint 中的位置（若不存在则无法定位）。
    for (int i = currentIndex + 1; i < waypoints.size(); i++) {
      if (target.equals(waypoints.get(i))) {
        return remainingToIndex(graph, waypoints, currentIndex, i, lastPassedGraphNode);
      }
    }
    return Optional.empty();
  }

  /**
   * 按下标计算到目标的剩余路径。
   *
   * <p>调用方已经知道目标在交路里的下标时用它：同一节点在交路里出现两次、或目标节点换成了 DYNAMIC 选中的股道时， 按节点找下标都会找错。
   *
   * @param graph 调度图
   * @param waypoints 节点序列（可以是运行时实际节点，目标下标处也可以换成候选股道）
   * @param currentIndex 列车当前下标
   * @param targetIndex 目标下标，须大于 {@code currentIndex}
   * @param lastPassedGraphNode 列车经过的最后一个图节点（可为 null）
   */
  public Optional<PathProgress> remainingToIndex(
      RailGraph graph,
      List<NodeId> waypoints,
      int currentIndex,
      int targetIndex,
      NodeId lastPassedGraphNode) {
    Objects.requireNonNull(graph, "graph");
    Objects.requireNonNull(waypoints, "waypoints");
    if (currentIndex < 0 || targetIndex <= currentIndex || targetIndex >= waypoints.size()) {
      return Optional.empty();
    }

    List<NodeId> segmentWaypoints = new ArrayList<>();
    for (int i = currentIndex; i <= targetIndex; i++) {
      segmentWaypoints.add(waypoints.get(i));
    }

    List<NodeId> expandedNodes = expand(graph, segmentWaypoints);
    if (expandedNodes.isEmpty() || expandedNodes.size() < 2) {
      return Optional.empty();
    }

    // 若指定了 lastPassedGraphNode，从该节点开始截取剩余路径
    if (lastPassedGraphNode != null) {
      int passedIndex = -1;
      for (int i = 0; i < expandedNodes.size(); i++) {
        if (lastPassedGraphNode.equals(expandedNodes.get(i))) {
          passedIndex = i;
          break;
        }
      }
      if (passedIndex > 0 && passedIndex < expandedNodes.size() - 1) {
        expandedNodes = expandedNodes.subList(passedIndex, expandedNodes.size());
      }
    }

    if (expandedNodes.size() < 2) {
      return Optional.empty();
    }

    List<RailEdge> edges = resolveEdges(graph, expandedNodes);
    if (edges.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(new PathProgress(List.copyOf(expandedNodes), edges));
  }

  private List<NodeId> expand(RailGraph graph, List<NodeId> nodes) {
    List<NodeId> expanded = new ArrayList<>();
    expanded.add(nodes.get(0));
    for (int i = 0; i < nodes.size() - 1; i++) {
      NodeId from = nodes.get(i);
      NodeId to = nodes.get(i + 1);
      if (findEdge(graph, from, to).isPresent()) {
        expanded.add(to);
        continue;
      }
      Optional<RailGraphPath> pathOpt =
          pathFinder.shortestPath(graph, from, to, RailGraphPathFinder.Options.shortestDistance());
      if (pathOpt.isEmpty()) {
        return List.of();
      }
      List<NodeId> segment = pathOpt.get().nodes();
      for (int j = 1; j < segment.size(); j++) {
        expanded.add(segment.get(j));
      }
    }
    return List.copyOf(expanded);
  }

  private List<RailEdge> resolveEdges(RailGraph graph, List<NodeId> nodes) {
    List<RailEdge> edges = new ArrayList<>();
    for (int i = 0; i < nodes.size() - 1; i++) {
      Optional<RailEdge> edge = findEdge(graph, nodes.get(i), nodes.get(i + 1));
      if (edge.isEmpty()) {
        return List.of();
      }
      edges.add(edge.get());
    }
    return List.copyOf(edges);
  }

  private Optional<RailEdge> findEdge(RailGraph graph, NodeId from, NodeId to) {
    for (RailEdge edge : graph.edgesFrom(from)) {
      if (edge.from().equals(from) && edge.to().equals(to)) {
        return Optional.of(edge);
      }
      if (edge.from().equals(to) && edge.to().equals(from)) {
        return Optional.of(edge);
      }
    }
    return Optional.empty();
  }
}
