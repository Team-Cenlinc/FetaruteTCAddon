package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;

/** 站间共享的静态条件。编表只能估计容量，实车仍须重新踏勘、核对编组与办理交接。 */
public final class StationSpan {
  private StationSpan() {}

  /** 按有名区间计的选段窗口，入口一边、出口两边各占一个位置。 */
  static final int MAX_EDGES = 12;

  /** 与逐边踏勘和恢复共用原有物理节点上限。 */
  static final int MAX_NODES = 512;

  /** 自动点只细分站间，不额外消耗有名区间名额。固定保护仍计三条实际边。 */
  static <T> boolean withinWindow(List<T> nodes, java.util.function.Predicate<T> automatic) {
    int size = nodes.size();
    if (size > MAX_NODES) {
      return false;
    }
    int count = 4;
    for (int i = 2; i < size - 3; i++) {
      if (!automatic.test(nodes.get(i)) && ++count > MAX_EDGES) {
        return false;
      }
    }
    return true;
  }

  /** 出口最后一条固定边至少保留的距离（格）。 */
  static final int HANDOVER = 16;

  /** 站台保护范围包含最长车身和交接余量，按现场与编表各自量得的长度计算。 */
  public static double clearance(double length) {
    return length + HANDOVER;
  }

  /** 对已按交路顺序展开的站间核验一条入口边、全部共享边和两条出口边。只读当前图，不寻路。 */
  public static boolean supported(RailGraph graph, List<NodeId> path, long length) {
    if (length <= 0
        || path.size() < 5
        || path.size() > MAX_NODES
        || new HashSet<>(path).size() != path.size()) {
      return false;
    }
    List<RailNode> nodes = new ArrayList<>(path.size());
    List<EdgeId> edges = new ArrayList<>(path.size() - 1);
    int[] distances = new int[path.size() - 1];
    long total = 0;
    for (int i = 0; i < path.size(); i++) {
      NodeId id = path.get(i);
      var node = graph.findNode(id);
      if (node.isEmpty() || graph.edgesFrom(id).size() > 2) {
        return false;
      }
      nodes.add(node.get());
      if (i > 0) {
        EdgeId edge = EdgeId.undirected(path.get(i - 1), id);
        var rail = graph.findEdge(edge);
        if (rail.isEmpty() || graph.isBlocked(edge) || rail.get().lengthBlocks() <= 0) {
          return false;
        }
        edges.add(edge);
        distances[i - 1] = rail.get().lengthBlocks();
        total += distances[i - 1];
      }
    }
    return SectionPlan.stationSpan(nodes)
        && total <= SectionPlan.MAX_LENGTH
        && distances[0] > length
        && distances[distances.length - 1] >= HANDOVER
        && distances[distances.length - 2] + (long) distances[distances.length - 1]
            >= clearance(length)
        && SectionPlan.certified(graph, edges, Optional.empty(), () -> {});
  }
}
