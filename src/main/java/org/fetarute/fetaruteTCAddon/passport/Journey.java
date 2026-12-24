package org.fetarute.fetaruteTCAddon.passport;

import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPathFinder;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteTerminals;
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

  static OptionalLong meters(
      Optional<RailGraph> graph, List<NodeId> nodes, StationStopEvent from, StationStopEvent to) {
    if (graph.isEmpty()
        || from.stopIndex() < 0
        || to.stopIndex() >= nodes.size()
        || from.stopIndex() >= to.stopIndex()) {
      return OptionalLong.empty();
    }
    var finder = new RailGraphPathFinder();
    NodeId last = NodeId.of(from.nodeId());
    long sum = 0;
    for (int i = from.stopIndex() + 1; i <= to.stopIndex(); i++) {
      NodeId next = i == to.stopIndex() ? NodeId.of(to.nodeId()) : nodes.get(i);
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
