package org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPath;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPathFinder;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;

/**
 * 出车前查交路在叠加运维封锁后是否走得通。
 *
 * <p>出车后调度在叠加了封锁（几何核验、待重建、手动与限时封锁）的路网上逐段找路，找不到就当场停车，一步不走；健康监控过几分钟清掉，再出替补，如此循环。
 * 出车把关用的路网不叠加封锁，看不出来。这里按调度同样的找法把整条交路先走一遍：相邻两点直接相连算通，否则在叠加封锁的图上找最短路。
 *
 * <p>只认封锁挡住的：允许穿过封锁区间能找到路、不允许就找不到的那一段。两种都找不到（节点不在图里、DYNAMIC 停靠未选定）不归这里管，照旧交给原来的流程。
 */
final class RouteBlockageCheck {

  /** 交路上走不通的一段：相邻的两个停靠点。 */
  record Blocked(NodeId from, NodeId to) {
    Blocked {
      Objects.requireNonNull(from, "from");
      Objects.requireNonNull(to, "to");
    }
  }

  private static final RailGraphPathFinder.Options AROUND_BLOCKS =
      RailGraphPathFinder.Options.shortestDistance();

  private static final RailGraphPathFinder.Options THROUGH_BLOCKS =
      new RailGraphPathFinder.Options(AROUND_BLOCKS.costModel(), true);

  private RouteBlockageCheck() {}

  /**
   * 从出车位置起第一段被封锁挡住的。
   *
   * @param graph 叠加了运维封锁的运行时路网（与调度控车用的同一种）
   * @param waypoints 出车用的交路停靠点
   * @param startIndex 出车所在的停靠点序号
   * @param finder 最短路
   */
  static Optional<Blocked> firstBlocked(
      RailGraph graph, List<NodeId> waypoints, int startIndex, RailGraphPathFinder finder) {
    Objects.requireNonNull(graph, "graph");
    Objects.requireNonNull(waypoints, "waypoints");
    Objects.requireNonNull(finder, "finder");
    for (int i = Math.max(0, startIndex); i + 1 < waypoints.size(); i++) {
      NodeId from = waypoints.get(i);
      NodeId to = waypoints.get(i + 1);
      if (from == null || to == null || from.equals(to) || directlyConnected(graph, from, to)) {
        continue;
      }
      if (usable(finder.shortestPath(graph, from, to, AROUND_BLOCKS))) {
        continue;
      }
      if (usable(finder.shortestPath(graph, from, to, THROUGH_BLOCKS))) {
        return Optional.of(new Blocked(from, to));
      }
    }
    return Optional.empty();
  }

  /** 调度先看两点间有没有直接相连的区间，有就不再找路（封锁与否另由占用与授权管）。 */
  private static boolean directlyConnected(RailGraph graph, NodeId from, NodeId to) {
    for (RailEdge edge : graph.edgesFrom(from)) {
      if ((edge.from().equals(from) && edge.to().equals(to))
          || (edge.from().equals(to) && edge.to().equals(from))) {
        return true;
      }
    }
    return false;
  }

  /** 调度只认至少一条区间的路。 */
  private static boolean usable(Optional<RailGraphPath> path) {
    return path.isPresent() && path.get().nodes().size() >= 2 && !path.get().edges().isEmpty();
  }
}
