package org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdgeMetadata;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.geometry.RailTrackGeometrySources;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;

/**
 * 自动闭塞点组成的"有名区间"：两端是有名字的节点，中间串着一个或多个闭塞点。
 *
 * <p>运维、合并与对外 API 都按有名区间看待它（例如限速写在 A–B 上），图里实际是 A–N₁–…–B 的一串子区间。闭塞点度数不是 2
 * 时（图被改坏或半截合并）认不出区间，这些闭塞点不属于任何有名区间。
 */
public final class AutoBlockSpans {

  private AutoBlockSpans() {}

  /**
   * 一个有名区间。
   *
   * @param namedEdge 两端有名节点组成的区间 ID
   * @param nodes 从 {@code namedEdge.a()} 到 {@code namedEdge.b()} 依次经过的节点（含两端）
   * @param subEdges 依次经过的子区间
   * @param lengthBlocks 子区间长度之和
   */
  public record Span(
      EdgeId namedEdge, List<NodeId> nodes, List<EdgeId> subEdges, int lengthBlocks) {
    public Span {
      Objects.requireNonNull(namedEdge, "namedEdge");
      nodes = List.copyOf(nodes);
      subEdges = List.copyOf(subEdges);
    }

    /** 中间的闭塞点。 */
    public List<NodeId> autoBlocks() {
      return nodes.subList(1, nodes.size() - 1);
    }
  }

  /** 是否自动闭塞点。 */
  public static boolean isAutoBlock(RailGraph graph, NodeId nodeId) {
    return graph.findNode(nodeId).map(node -> node.type() == NodeType.AUTO_BLOCK).orElse(false);
  }

  /** 叫车只在普通轨自动点落车。两条相邻边都要有该格的普通轨凭据；TCC 的虚拟点可能位于长连接中部， 直接按所属轨道段生成会错位。返回本方向的车身边，供选点与实车生成复核净空。 */
  public static Optional<RailEdge> entryApproach(RailGraph graph, NodeId point, NodeId behind) {
    var anchor = AutoBlockIds.tryParseAnchorBlock(point);
    var edges = graph.edgesFrom(point);
    if (anchor.isEmpty() || edges.size() != 2 || !isAutoBlock(graph, point)) {
      return Optional.empty();
    }
    var pos = anchor.get();
    var cell = new RailFootprintCell(pos.x(), pos.y(), pos.z());
    for (RailEdge edge : edges) {
      var geometry = graph.trackGeometry().get(edge.id());
      if (graph.isBlocked(edge.id())
          || geometry == null
          || !RailTrackGeometrySources.NO_TCC.equals(geometry.cells().get(cell))) {
        return Optional.empty();
      }
    }
    return graph.findEdge(EdgeId.undirected(behind, point));
  }

  /** 图里全部有名区间，按区间 ID 索引。 */
  public static Map<EdgeId, Span> byNamedEdge(RailGraph graph) {
    Objects.requireNonNull(graph, "graph");
    Map<EdgeId, Span> spans = new HashMap<>();
    Set<NodeId> visited = new HashSet<>();
    for (RailNode node : graph.nodes()) {
      if (node.type() != NodeType.AUTO_BLOCK || visited.contains(node.id())) {
        continue;
      }
      spanThrough(graph, node.id(), visited).ifPresent(span -> spans.put(span.namedEdge(), span));
    }
    return Map.copyOf(spans);
  }

  /** 子区间到所属有名区间的映射；不在任何有名区间里的区间不出现。 */
  public static Map<EdgeId, EdgeId> namedEdgeBySubEdge(RailGraph graph) {
    Map<EdgeId, EdgeId> mapping = new HashMap<>();
    byNamedEdge(graph)
        .values()
        .forEach(span -> span.subEdges().forEach(edge -> mapping.put(edge, span.namedEdge())));
    return Map.copyOf(mapping);
  }

  /**
   * 有名区间合成的一条区间：两端有名节点、总长度、两端元数据，限速取各子区间的最小值（子区间一般相同）。
   *
   * <p>给运维命令与对外 API 展示用；运行时仍按子区间走。
   */
  public static Optional<RailEdge> spanEdge(RailGraph graph, EdgeId namedEdge) {
    Objects.requireNonNull(namedEdge, "namedEdge");
    Span span = byNamedEdge(graph).get(EdgeId.undirected(namedEdge.a(), namedEdge.b()));
    if (span == null) {
      return Optional.empty();
    }
    return Optional.of(foldedEdge(graph, span));
  }

  /** 把有名区间合成为一条区间。 */
  public static RailEdge foldedEdge(RailGraph graph, Span span) {
    double baseSpeedLimit = Double.NaN;
    for (EdgeId edgeId : span.subEdges()) {
      double limit = graph.findEdge(edgeId).map(RailEdge::baseSpeedLimit).orElse(0.0);
      baseSpeedLimit = Double.isNaN(baseSpeedLimit) ? limit : Math.min(baseSpeedLimit, limit);
    }
    EdgeId namedEdge = span.namedEdge();
    return new RailEdge(
        namedEdge,
        namedEdge.a(),
        namedEdge.b(),
        span.lengthBlocks(),
        Double.isNaN(baseSpeedLimit) ? 0.0 : baseSpeedLimit,
        true,
        Optional.of(
            new RailEdgeMetadata(
                graph.findNode(namedEdge.a()).flatMap(RailNode::waypointMetadata),
                graph.findNode(namedEdge.b()).flatMap(RailNode::waypointMetadata))));
  }

  /**
   * 运维看到的区间序列：路径上同一有名区间的子区间合成一条（两端有名节点、总长度）。
   *
   * <p>限速、封锁等覆盖要写在有名区间上，重建图后闭塞点换了也不会变成孤儿。路径里可能有空项（调用方逐项判空），原样保留。
   *
   * @param graph 路径所在的图
   * @param edges 路径依次经过的区间
   */
  public static List<RailEdge> foldPath(RailGraph graph, List<RailEdge> edges) {
    Objects.requireNonNull(edges, "edges");
    Map<EdgeId, EdgeId> namedBySub = namedEdgeBySubEdge(graph);
    if (namedBySub.isEmpty()) {
      return edges;
    }
    Map<EdgeId, Span> spans = byNamedEdge(graph);
    List<RailEdge> folded = new ArrayList<>(edges.size());
    EdgeId previousNamed = null;
    for (RailEdge edge : edges) {
      EdgeId named = edge == null ? null : namedBySub.get(edge.id());
      if (named == null) {
        folded.add(edge);
      } else if (!named.equals(previousNamed)) {
        folded.add(foldedEdge(graph, spans.get(named)));
      }
      previousNamed = named;
    }
    return Collections.unmodifiableList(folded);
  }

  /**
   * 两端有名节点之间的走法：直连区间为两端两个节点，有名区间为依次经过的节点。按区间 ID 索引，序列从 {@code a()} 一端排起。
   *
   * <p>合并时用来判断同一对端点在新旧两张图里是不是同一种走法。
   */
  public static Map<EdgeId, List<NodeId>> representations(RailGraph graph) {
    Map<EdgeId, List<NodeId>> result = new HashMap<>();
    for (RailEdge edge : graph.edges()) {
      if (!isAutoBlock(graph, edge.from()) && !isAutoBlock(graph, edge.to())) {
        result.put(edge.id(), List.of(edge.id().a(), edge.id().b()));
      }
    }
    byNamedEdge(graph).forEach((namedEdge, span) -> result.put(namedEdge, span.nodes()));
    return Map.copyOf(result);
  }

  private static Optional<Span> spanThrough(RailGraph graph, NodeId start, Set<NodeId> visited) {
    List<RailEdge> startEdges = new ArrayList<>(graph.edgesFrom(start));
    visited.add(start);
    if (startEdges.size() != 2) {
      return Optional.empty();
    }
    List<NodeId> left = new ArrayList<>();
    List<EdgeId> leftEdges = new ArrayList<>();
    List<NodeId> right = new ArrayList<>();
    List<EdgeId> rightEdges = new ArrayList<>();
    if (!walk(graph, start, startEdges.get(0), visited, left, leftEdges)
        || !walk(graph, start, startEdges.get(1), visited, right, rightEdges)) {
      return Optional.empty();
    }
    NodeId leftEnd = left.get(left.size() - 1);
    NodeId rightEnd = right.get(right.size() - 1);
    if (leftEnd.equals(rightEnd)) {
      return Optional.empty();
    }
    // 序列：左端 … start … 右端
    List<NodeId> nodes = new ArrayList<>(left);
    Collections.reverse(nodes);
    nodes.add(start);
    nodes.addAll(right);
    List<EdgeId> edges = new ArrayList<>(leftEdges);
    Collections.reverse(edges);
    edges.addAll(rightEdges);
    EdgeId namedEdge = EdgeId.undirected(leftEnd, rightEnd);
    if (!namedEdge.a().equals(nodes.get(0))) {
      Collections.reverse(nodes);
      Collections.reverse(edges);
    }
    int length = 0;
    for (EdgeId edgeId : edges) {
      length += graph.findEdge(edgeId).map(RailEdge::lengthBlocks).orElse(0);
    }
    return Optional.of(new Span(namedEdge, nodes, edges, length));
  }

  /**
   * 从闭塞点沿一条边走到第一个有名节点。
   *
   * @param nodes 依次经过的节点（不含起点），最后一个是有名节点
   * @return 走到有名节点为 true；途中闭塞点度数不是 2 或绕回为 false
   */
  private static boolean walk(
      RailGraph graph,
      NodeId start,
      RailEdge firstEdge,
      Set<NodeId> visited,
      List<NodeId> nodes,
      List<EdgeId> edges) {
    NodeId previous = start;
    RailEdge edge = firstEdge;
    while (true) {
      NodeId next = edge.from().equals(previous) ? edge.to() : edge.from();
      nodes.add(next);
      edges.add(edge.id());
      if (!isAutoBlock(graph, next)) {
        return true;
      }
      if (!visited.add(next)) {
        return false;
      }
      List<RailEdge> nextEdges = new ArrayList<>(graph.edgesFrom(next));
      if (nextEdges.size() != 2) {
        return false;
      }
      RailEdge current = edge;
      edge = nextEdges.get(0).id().equals(current.id()) ? nextEdges.get(1) : nextEdges.get(0);
      previous = next;
    }
  }
}
