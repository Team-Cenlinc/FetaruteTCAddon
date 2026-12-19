package org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.ExploredRailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;

/**
 * 组图时执行自动闭塞切分：把带方案的区间换成首尾相接的子区间，并给出新增的闭塞点。
 *
 * <p>同一个闭塞点出现在两条区间的方案里（两条区间共用一段轨道），或与已有节点重名时，涉及的区间一律不切：这种几何下闭塞点该连向哪条区间说不清，
 * 宁可保持原来的长区间。子区间足迹的完整性跟随原区间。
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
    Map<NodeId, Integer> uses = new HashMap<>();
    edges
        .values()
        .forEach(
            edge ->
                edge.autoBlockSplit()
                    .ifPresent(
                        split ->
                            split
                                .anchors()
                                .forEach(anchor -> uses.merge(anchor.nodeId(), 1, Integer::sum))));
    Set<NodeId> unusable = new HashSet<>();
    uses.forEach(
        (nodeId, count) -> {
          if (count > 1 || existingNodes.contains(nodeId)) {
            unusable.add(nodeId);
          }
        });

    Map<EdgeId, ExploredRailEdge> result = new HashMap<>();
    Map<NodeId, RailBlockPos> autoNodes = new HashMap<>();
    for (Map.Entry<EdgeId, ExploredRailEdge> entry : edges.entrySet()) {
      EdgeId edgeId = entry.getKey();
      ExploredRailEdge edge = entry.getValue();
      Optional<List<NodeId>> sequence =
          edge.autoBlockSplit()
              .filter(
                  split ->
                      split.anchors().stream()
                          .noneMatch(anchor -> unusable.contains(anchor.nodeId())))
              .flatMap(split -> otherEnd(edgeId, split.from()).map(split::nodeSequence));
      if (sequence.isEmpty()) {
        result.put(edgeId, new ExploredRailEdge(edge.lengthBlocks(), edge.footprint()));
        continue;
      }
      AutoBlockSplit split = edge.autoBlockSplit().orElseThrow();
      List<NodeId> nodes = sequence.get();
      RailEdgeFootprint parent = edge.footprint();
      for (int index = 0; index + 1 < nodes.size(); index++) {
        result.put(
            EdgeId.undirected(nodes.get(index), nodes.get(index + 1)),
            new ExploredRailEdge(
                split.lengths().get(index),
                new RailEdgeFootprint(
                    parent.formatVersion(), parent.complete(), split.cells().get(index))));
      }
      split.anchors().forEach(anchor -> autoNodes.put(anchor.nodeId(), anchor.anchorBlock()));
    }
    return new Result(result, autoNodes);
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
