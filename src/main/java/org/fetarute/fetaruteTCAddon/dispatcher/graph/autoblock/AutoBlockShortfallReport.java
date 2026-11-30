package org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.ExploredRailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;

/**
 * 建图后汇报的一条少切区间。
 *
 * @param edge 探索到的原区间（两端是牌子节点）
 * @param lengthBlocks 原区间长度
 * @param shortfall 少切的情况
 */
public record AutoBlockShortfallReport(
    EdgeId edge, int lengthBlocks, AutoBlockShortfall shortfall) {

  public AutoBlockShortfallReport {
    Objects.requireNonNull(edge, "edge");
    Objects.requireNonNull(shortfall, "shortfall");
  }

  /**
   * 按组好的图核对每条区间实际切成了什么，列出少切的。
   *
   * <p>以组好的图为准，不以方案为准：原区间还在图里而方案里的闭塞点不在，说明组图时因闭塞点与别的区间或节点重叠整段没切；原区间与切出的子区间都不在图里， 说明区间被跨股道过滤掉了，不汇报。
   *
   * @param explored 探索到的区间证据
   * @param graph 用这些证据组好的图
   * @return 按区间排序的少切清单
   */
  public static List<AutoBlockShortfallReport> collect(
      Map<EdgeId, ExploredRailEdge> explored, RailGraph graph) {
    Objects.requireNonNull(explored, "explored");
    Objects.requireNonNull(graph, "graph");
    // 与组图切分同一个判法：一个闭塞点出现在两条区间的方案里就是重叠
    Map<NodeId, Integer> anchorUses = new HashMap<>();
    explored
        .values()
        .forEach(
            edge ->
                edge.autoBlockSplit()
                    .ifPresent(
                        split ->
                            split
                                .anchors()
                                .forEach(
                                    anchor -> anchorUses.merge(anchor.nodeId(), 1, Integer::sum))));
    List<AutoBlockShortfallReport> reports = new ArrayList<>();
    explored.forEach(
        (edgeId, edge) ->
            missing(edgeId, edge, graph, anchorUses)
                .ifPresent(
                    shortfall ->
                        reports.add(
                            new AutoBlockShortfallReport(edgeId, edge.lengthBlocks(), shortfall))));
    reports.sort(Comparator.comparing(AutoBlockShortfallReport::edge));
    return List.copyOf(reports);
  }

  private static Optional<AutoBlockShortfall> missing(
      EdgeId edgeId, ExploredRailEdge edge, RailGraph graph, Map<NodeId, Integer> anchorUses) {
    boolean unsplit = graph.findEdge(edgeId).isPresent();
    Optional<AutoBlockSplit> split = edge.autoBlockSplit();
    if (split.isEmpty()) {
      return unsplit ? edge.autoBlockShortfall() : Optional.empty();
    }
    List<AutoBlockSplit.Anchor> anchors = split.get().anchors();
    if (!unsplit) {
      boolean applied =
          graph
              .findEdge(EdgeId.undirected(split.get().from(), anchors.get(0).nodeId()))
              .isPresent();
      return applied ? edge.autoBlockShortfall() : Optional.empty();
    }
    // 核对位置指向重叠的那个闭塞点；找不出是哪一个时退回第一个
    AutoBlockSplit.Anchor conflicting =
        anchors.stream()
            .filter(
                anchor ->
                    anchorUses.getOrDefault(anchor.nodeId(), 0) > 1
                        || graph.findNode(anchor.nodeId()).isPresent())
            .findFirst()
            .orElse(anchors.get(0));
    Set<AutoBlockShortfall.Reason> reasons = EnumSet.of(AutoBlockShortfall.Reason.ANCHOR_CONFLICT);
    edge.autoBlockShortfall().ifPresent(partial -> reasons.addAll(partial.reasons()));
    int wanted = edge.autoBlockShortfall().map(AutoBlockShortfall::wanted).orElse(anchors.size());
    return Optional.of(
        new AutoBlockShortfall(wanted, 0, reasons, Optional.of(conflicting.anchorBlock())));
  }
}
