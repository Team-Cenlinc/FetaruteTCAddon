package org.fetarute.fetaruteTCAddon.passport;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPathFinder;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.DynamicStopMatcher;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteTerminals;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchService;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationStopEvent;

/** 只在后台展开交路。使用实际股道替代首尾占位符，沿中间途经点分段求和，缺边时整个区间不计里程。 */
final class Journey {
  private Journey() {}

  /** 与站牌保持一致，出库首个载客站和回库运营终点都可计入。只接受停靠表中实际停车的车站本体。 */
  static boolean passengerStop(RouteOperationType type, List<RouteStop> stops, int index) {
    if (index < 0 || index >= stops.size()) {
      return false;
    }
    RouteStop stop = stops.get(index);
    return stop.stops()
        && RouteTerminals.isStationStop(stop)
        && !RouteTerminals.beforeService(stops, index)
        && !RouteTerminals.outOfService(type, stops, index);
  }

  static Optional<String> station(StationStopEvent event) {
    return RouteTerminals.stationRefOfNode(event.nodeId())
        .map(
            ref ->
                (ref.operatorCode() + ":" + ref.stationCode()).toUpperCase(java.util.Locale.ROOT));
  }

  /** 读取发车前已选定的动态股道。即使选中的是占位股道，也需用调度覆盖记录确认。 */
  static Map<Integer, NodeId> selectedPlatforms(
      RuntimeDispatchService dispatch,
      StationStopEvent from,
      RouteDefinition route,
      List<RouteStop> stops) {
    Map<Integer, NodeId> selected = new HashMap<>();
    var nodes = dispatch.resolveEffectiveWaypointsForEvent(from.trainName(), route);
    for (int i = from.stopIndex() + 1; i < Math.min(stops.size(), nodes.size()); i++) {
      if (DynamicStopMatcher.isDynamicStop(stops.get(i))
          && dispatch.hasEffectiveNode(from.trainName(), route, i)) {
        selected.put(i, nodes.get(i));
      }
    }
    return selected;
  }

  /** 中间动态站缺少实际股道时标记里程缺失，避免用占位股道给玩家计入错误里程。 */
  static OptionalLong meters(
      Optional<RailGraph> graph,
      List<NodeId> nodes,
      List<RouteStop> stops,
      RideSessions.Completed ride,
      StationStopEvent to) {
    StationStopEvent from = ride.departure();
    if (graph.isEmpty()
        || from.stopIndex() < 0
        || to.stopIndex() >= nodes.size()
        || to.stopIndex() >= stops.size()
        || from.stopIndex() >= to.stopIndex()) {
      return OptionalLong.empty();
    }
    var finder = new RailGraphPathFinder();
    NodeId last = NodeId.of(from.nodeId());
    long sum = 0;
    for (int i = from.stopIndex() + 1; i <= to.stopIndex(); i++) {
      NodeId next;
      if (i == to.stopIndex()) {
        next = NodeId.of(to.nodeId());
      } else if (ride.platforms().containsKey(i)) {
        next = ride.platforms().get(i);
      } else if (DynamicStopMatcher.isDynamicStop(stops.get(i))
          && !DynamicStopMatcher.isFixedDepotDirectiveTarget(nodes.get(i).value(), stops.get(i))) {
        return OptionalLong.empty();
      } else {
        next = nodes.get(i);
      }
      if (last.equals(next)) {
        continue;
      }
      var path =
          finder.shortestPath(
              graph.get(), last, next, RailGraphPathFinder.Options.shortestDistance());
      if (path.isEmpty()) {
        return OptionalLong.empty();
      }
      sum += path.get().totalLengthBlocks();
      last = next;
    }
    return OptionalLong.of(sum);
  }
}
