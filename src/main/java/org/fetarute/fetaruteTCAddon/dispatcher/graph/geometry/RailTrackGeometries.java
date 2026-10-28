package org.fetarute.fetaruteTCAddon.dispatcher.graph.geometry;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.*;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;

/** 不访问现场的几何凭据组装：重新探索的边只认新证据，保留的旧边不能被重新背书。 */
public final class RailTrackGeometries {
  private RailTrackGeometries() {}

  /** 把本次实际采集的方块摘要附到指定区间；足迹缺失或任一摘要缺失时不生成凭据。 */
  public static RailGraph captured(
      RailGraph graph, Map<RailFootprintCell, String> samples, Set<EdgeId> explored) {
    Map<EdgeId, RailTrackGeometry> geometries = new HashMap<>(graph.trackGeometry());
    Map<EdgeId, Set<RailFootprintCell>> footprints =
        RailGraphService.cellIndexOf(graph)
            .map(RailInterlockingState::footprintCellsByEdge)
            .orElse(Map.of());
    for (EdgeId edge : explored) {
      geometries.remove(edge);
      Set<RailFootprintCell> cells = footprints.getOrDefault(edge, Set.of());
      if (cells.isEmpty() || !samples.keySet().containsAll(cells)) {
        continue;
      }
      Map<RailFootprintCell, String> values = new HashMap<>();
      cells.forEach(cell -> values.put(cell, samples.get(cell)));
      geometries.put(edge, new RailTrackGeometry(values));
    }
    return with(graph, geometries);
  }

  /**
   * 按新旧区间来源合并凭据；本次重走但缺证据时不能退回旧凭据。
   *
   * <p>局部合并若仍选择旧的较短距离，不能拿本次更长路径的几何为旧距离背书；此时保持缺证据，须完整重建。
   */
  public static Map<EdgeId, RailTrackGeometry> merged(
      RailGraph base, RailGraph update, Map<EdgeId, RailEdge> selected) {
    Map<EdgeId, RailTrackGeometry> result = new HashMap<>(base.trackGeometry());
    update.edges().forEach(edge -> result.remove(edge.id()));
    update
        .edges()
        .forEach(
            edge -> {
              RailEdge chosen = selected.get(edge.id());
              RailTrackGeometry geometry = update.trackGeometry().get(edge.id());
              if (chosen != null
                  && chosen.lengthBlocks() == edge.lengthBlocks()
                  && geometry != null) {
                result.put(edge.id(), geometry);
              }
            });
    return Map.copyOf(result);
  }

  /** 保持图拓扑、封锁与联锁，仅替换不可变几何凭据。 */
  public static RailGraph with(RailGraph graph, Map<EdgeId, RailTrackGeometry> geometries) {
    var nodes = graph.nodes().stream().collect(Collectors.toMap(node -> node.id(), node -> node));
    var edges = graph.edges().stream().collect(Collectors.toMap(edge -> edge.id(), edge -> edge));
    var blocked = edges.keySet().stream().filter(graph::isBlocked).collect(Collectors.toSet());
    var interlocking =
        graph instanceof RailGraphInterlockingSupport support
            ? support.interlockingState()
            : RailInterlockingState.unavailable();
    return new SimpleRailGraph(nodes, edges, blocked, interlocking, geometries);
  }
}
