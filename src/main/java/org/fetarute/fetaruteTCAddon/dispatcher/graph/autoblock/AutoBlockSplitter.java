package org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.ExploredRailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;

/**
 * 组图时执行自动闭塞切分：把带方案的区间换成首尾相接的子区间，并给出新增的闭塞点。
 *
 * <p>同一锚点被多条走行使用或与已有节点重名时，所有涉及的走行都跳过该点。只沿各自原有的轨迹合并相邻片段， 不连接不同走行，也不丢弃重叠部分的联锁足迹。
 */
public final class AutoBlockSplitter {

  private AutoBlockSplitter() {}

  /**
   * 切分结果。
   *
   * @param edges 切分后的全部区间（未切的原样保留，均不再带方案）
   * @param autoNodes 新增的闭塞点及其锚点方块
   */
  public record Result(Map<EdgeId, ExploredRailEdge> edges, Map<NodeId, RailBlockPos> autoNodes) {
    public Result {
      edges = Map.copyOf(edges);
      autoNodes = Map.copyOf(autoNodes);
    }
  }

  /**
   * 执行切分。
   *
   * @param edges 已通过跨股道过滤的区间证据
   * @param existingNodes 图里已有的节点
   */
  public static Result apply(Map<EdgeId, ExploredRailEdge> edges, Set<NodeId> existingNodes) {
    Objects.requireNonNull(edges, "edges");
    Objects.requireNonNull(existingNodes, "existingNodes");
    Set<NodeId> seen = new HashSet<>();
    Set<NodeId> unusable = new HashSet<>();
    for (var edge : edges.values()) {
      if (edge.autoBlockSplit().isEmpty()) {
        continue;
      }
      for (var anchor : edge.autoBlockSplit().get().anchors()) {
        NodeId id = anchor.nodeId();
        if (existingNodes.contains(id) || !seen.add(id)) {
          unusable.add(id);
        }
      }
    }

    Map<EdgeId, ExploredRailEdge> result = new HashMap<>();
    Map<NodeId, RailBlockPos> autoNodes = new HashMap<>();
    for (Map.Entry<EdgeId, ExploredRailEdge> entry : edges.entrySet()) {
      EdgeId edgeId = entry.getKey();
      ExploredRailEdge edge = entry.getValue();
      var plan = edge.autoBlockSplit();
      var end =
          plan.filter(
                  split -> split.anchors().stream().anyMatch(a -> !unusable.contains(a.nodeId())))
              .flatMap(split -> otherEnd(edgeId, split.from()));
      if (end.isEmpty()) {
        result.put(edgeId, new ExploredRailEdge(edge.lengthBlocks(), edge.footprint()));
        continue;
      }
      AutoBlockSplit split = plan.orElseThrow();
      NodeId from = split.from();
      int first = 0;
      for (int i = 0; i < split.anchors().size(); i++) {
        var anchor = split.anchors().get(i);
        if (unusable.contains(anchor.nodeId())) {
          continue;
        }
        result.put(
            EdgeId.undirected(from, anchor.nodeId()), segment(edge.footprint(), split, first, i));
        autoNodes.put(anchor.nodeId(), anchor.anchorBlock());
        from = anchor.nodeId();
        first = i + 1;
      }
      result.put(
          EdgeId.undirected(from, end.get()),
          segment(edge.footprint(), split, first, split.anchors().size()));
    }
    return new Result(result, autoNodes);
  }

  /** 两个保留节点之间的连续片段（含首尾）。仅在跳过锚点时合并足迹，完整性仍由父区间决定。 */
  private static ExploredRailEdge segment(
      RailEdgeFootprint parent, AutoBlockSplit split, int first, int last) {
    int length = split.lengths().get(first);
    Set<RailFootprintCell> cells = split.cells().get(first);
    if (first < last) {
      cells = new HashSet<>(cells);
      for (int i = first + 1; i <= last; i++) {
        length = Math.addExact(length, split.lengths().get(i));
        cells.addAll(split.cells().get(i));
      }
    }
    return new ExploredRailEdge(
        length, new RailEdgeFootprint(parent.formatVersion(), parent.complete(), cells));
  }

  private static Optional<NodeId> otherEnd(EdgeId edgeId, NodeId from) {
    if (edgeId.a().equals(from)) {
      return Optional.of(edgeId.b());
    }
    if (edgeId.b().equals(from)) {
      return Optional.of(edgeId.a());
    }
    return Optional.empty();
  }
}
