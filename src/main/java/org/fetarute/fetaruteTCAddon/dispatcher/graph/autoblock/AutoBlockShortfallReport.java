package org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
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
   * <p>沿用有名区间反查实设点。部分冲突时只报没有保留的点，跨股道过滤后整条不在图中的区间不报。
   *
   * @param explored 探索到的区间证据
   * @param graph 用这些证据组好的图
   * @return 按区间排序的少切清单
   */
  public static List<AutoBlockShortfallReport> collect(
      Map<EdgeId, ExploredRailEdge> explored, RailGraph graph) {
    Objects.requireNonNull(explored, "explored");
    Objects.requireNonNull(graph, "graph");
    var spans = AutoBlockSpans.byNamedEdge(graph);
    List<AutoBlockShortfallReport> reports = new ArrayList<>();
    explored.forEach(
        (edgeId, edge) ->
            missing(edgeId, edge, graph, spans)
                .ifPresent(
                    shortfall ->
                        reports.add(
                            new AutoBlockShortfallReport(edgeId, edge.lengthBlocks(), shortfall))));
    reports.sort(Comparator.comparing(AutoBlockShortfallReport::edge));
    return List.copyOf(reports);
  }

  private static Optional<AutoBlockShortfall> missing(
      EdgeId edgeId,
      ExploredRailEdge edge,
      RailGraph graph,
      Map<EdgeId, AutoBlockSpans.Span> spans) {
    var span = spans.get(edgeId);
    if (span == null && graph.findEdge(edgeId).isEmpty()) {
      return Optional.empty();
    }
    var split = edge.autoBlockSplit();
    if (split.isEmpty()) {
      return edge.autoBlockShortfall();
    }
    var anchors = split.get().anchors();
    int placed = span == null ? 0 : span.autoBlocks().size();
    if (placed == anchors.size()) {
      return edge.autoBlockShortfall();
    }
    Set<NodeId> retained = span == null ? Set.of() : Set.copyOf(span.autoBlocks());
    var missing =
        anchors.stream().filter(anchor -> !retained.contains(anchor.nodeId())).findFirst();
    Set<AutoBlockShortfall.Reason> reasons = EnumSet.of(AutoBlockShortfall.Reason.ANCHOR_CONFLICT);
    edge.autoBlockShortfall().ifPresent(partial -> reasons.addAll(partial.reasons()));
    int wanted = edge.autoBlockShortfall().map(AutoBlockShortfall::wanted).orElse(anchors.size());
    return Optional.of(
        new AutoBlockShortfall(
            wanted, placed, reasons, missing.map(AutoBlockSplit.Anchor::anchorBlock)));
  }
}
