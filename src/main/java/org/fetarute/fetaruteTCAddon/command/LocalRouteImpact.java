package org.fetarute.fetaruteTCAddon.command;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphComponentIndex;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphLocalEdit;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPathFinder;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache.RouteEntry;

/**
 * 单次局部预览的交路影响分析，仅在后台使用。按距离寻路只经过未封锁、长度为正的边。
 *
 * <p>去掉发生变化的边后，若一片区域只在一个顶点接触改动，区域内的最短路不可能从这里出去再回来。
 * 两个以上接点则可能出现新捷径，即使旧路径没用到改动边，也要比较。平局选择有方向性，去重时保留起讫顺序。
 */
final class LocalRouteImpact {
  private record Leg(NodeId from, NodeId to) {}

  private final RailGraphLocalEdit edit;
  private final RailGraphComponentIndex unchanged;
  private final Set<String> multipleExits = new HashSet<>();
  private final RailGraphPathFinder finder = new RailGraphPathFinder();
  private final Set<Leg> checked = new HashSet<>();
  private final Set<Leg> checkedConnectivity = new HashSet<>();
  private RailGraphComponentIndex before;
  private RailGraphComponentIndex after;

  private LocalRouteImpact(RailGraphLocalEdit edit, Set<EdgeId> changes) {
    this.edit = edit;
    unchanged =
        RailGraphComponentIndex.fromGraph(
            edit.original(),
            edge -> !changes.contains(edge.id()) && passable(edit.original(), edge));
    Map<String, NodeId> first = new HashMap<>();
    for (var edge : changes) {
      for (var node : java.util.List.of(edge.a(), edge.b())) {
        String key = unchanged.componentKey(node);
        if (key != null && !first.computeIfAbsent(key, ignored -> node).equals(node)) {
          multipleExits.add(key);
        }
      }
    }
  }

  /** 直接引用另由 RouteNodeUsage 检查。纯足迹或几何变化不改变距离路径。 */
  static void validate(RailGraphLocalEdit edit, Collection<RouteEntry> routes) {
    Set<EdgeId> changes = new HashSet<>();
    for (var id : edit.touchedEdges()) {
      if (!usableEdge(edit.original(), id).equals(usableEdge(edit.graph(), id))) {
        changes.add(id);
      }
    }
    if (changes.isEmpty()
        && edit.removed().isEmpty()
        && edit.graph().nodes().size() == edit.original().nodes().size()) {
      return;
    }
    var impact = new LocalRouteImpact(edit, changes);
    for (var route : routes) {
      boolean foreign = !route.record().operator().code().equalsIgnoreCase(edit.operator());
      if (!foreign && edit.explored().isPresent()) {
        continue;
      }
      var stops = route.definition().waypoints();
      for (int i = 1; i < stops.size(); i++) {
        var leg = new Leg(stops.get(i - 1), stops.get(i));
        if (impact.changed(leg, foreign)) {
          throw new IllegalArgumentException(
              "会改变在用交路 "
                  + route.definition().id().value()
                  + " 的区间 "
                  + leg.from()
                  + " ↔ "
                  + leg.to());
        }
      }
    }
  }

  /** 单删对本运营商只检查是否断路。跨区域时才需要旧图和新图的可通行分量。 */
  private boolean changed(Leg leg, boolean foreign) {
    if (!(foreign ? checked : checkedConnectivity).add(leg)) {
      return false;
    }
    String key = unchanged.componentKey(leg.from());
    if (key != null
        && key.equals(unchanged.componentKey(leg.to()))
        && edit.graph().findNode(leg.from()).isPresent()
        && edit.graph().findNode(leg.to()).isPresent()) {
      if (!foreign || !multipleExits.contains(key)) {
        return false;
      }
    } else {
      if (before == null) {
        before =
            RailGraphComponentIndex.fromGraph(
                edit.original(), edge -> passable(edit.original(), edge));
        after =
            RailGraphComponentIndex.fromGraph(edit.graph(), edge -> passable(edit.graph(), edge));
      }
      boolean was = connected(before, leg);
      boolean now = connected(after, leg);
      if (!foreign || !was || !now) {
        return foreign ? was != now : was && !now;
      }
    }
    var options = RailGraphPathFinder.Options.shortestDistance();
    return !finder
        .shortestPath(edit.original(), leg.from(), leg.to(), options)
        .equals(finder.shortestPath(edit.graph(), leg.from(), leg.to(), options));
  }

  private static boolean connected(RailGraphComponentIndex index, Leg leg) {
    String key = index.componentKey(leg.from());
    return key != null && key.equals(index.componentKey(leg.to()));
  }

  private static Optional<RailEdge> usableEdge(RailGraph graph, EdgeId id) {
    return graph.findEdge(id).filter(edge -> passable(graph, edge));
  }

  private static boolean passable(RailGraph graph, RailEdge edge) {
    return edge.lengthBlocks() > 0 && !graph.isBlocked(edge.id());
  }
}
