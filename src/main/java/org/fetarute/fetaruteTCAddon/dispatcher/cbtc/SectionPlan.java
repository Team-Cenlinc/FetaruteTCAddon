package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphInterlockingSupport;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphSectionSupport;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailEdgeCostModels;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPathFinder;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointKind;
import org.fetarute.fetaruteTCAddon.dispatcher.route.DynamicStopMatcher;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache.RouteEntry;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResourceResolver;

/** 选区在现有图上的候选路径。只读计算，不调用占用预览或办理进路。 路径中的普通区间点可以出现在交路里，也可以只在图里；按实际有向边匹配两种写法。 */
record SectionPlan(
    List<RailNode> nodes,
    List<EdgeId> edges,
    Map<UUID, String> routes,
    Set<String> reverse,
    long length) {

  SectionPlan {
    nodes = List.copyOf(nodes);
    edges = List.copyOf(edges);
    routes = Map.copyOf(routes);
    reverse = Set.copyOf(reverse);
  }

  /** 没有已确认的正向区段或存在反向共用的可能时，只允许查看预览。 */
  boolean canObserve() {
    return !routes.isEmpty() && reverse.isEmpty();
  }

  /** 实测累计里程的左侧边。位置正好在节点时保留前一条边，避免车尾压线提前释放。 */
  static int edgeAt(List<Double> ends, double distance) {
    int i = java.util.Collections.binarySearch(ends, distance);
    return i < 0 ? -i - 1 : i;
  }

  /** 覆盖范围的远端压在接缝时，两侧都要有保护。选区最后一个节点没有下一条边。 */
  static int lastCoveredEdge(List<Double> ends, double position) {
    int edge = edgeAt(ends, position);
    return edge + 1 < ends.size() && position >= ends.get(edge) ? edge + 1 : edge;
  }

  /** 核验原图上的全部边资源。覆盖视图可能未透传冲突组接口，不能只在包装图上判断。 */
  boolean independent(RailGraph graph, Runnable check) {
    if (!canObserve() || edges.isEmpty()) {
      return false;
    }
    for (var edge : edges) {
      check.run();
      var rail = graph.findEdge(edge);
      if (rail.isEmpty()
          || OccupancyResourceResolver.resourcesForEdge(graph, rail.get()).size() != 1) {
        return false;
      }
    }
    check.run();
    return true;
  }

  /** 实车启用还须有本世界完整的物理联锁证据。旧图没有单线或足迹数据时不能以空冲突表放行。 */
  boolean supportsMoving(RailGraph graph, UUID world, Runnable check) {
    if (!(graph instanceof RailGraphSectionSupport)
        || !(graph instanceof RailGraphInterlockingSupport support)) {
      return false;
    }
    var state = support.interlockingState();
    return state != null
        && state.worldId().filter(world::equals).isPresent()
        && state.coverage().complete()
        && state.expectedEdges().containsAll(edges)
        && independent(graph, check);
  }

  /** 中间一条站间边共用，入口一条和出口两条仍由原图固定保护。无需把里程采样点写回图中。 */
  boolean stationSpan() {
    return stationSpan(nodes);
  }

  static boolean stationSpan(List<RailNode> nodes) {
    return nodes.size() == 5
        && nodes.get(1).type() == NodeType.STATION
        && nodes.get(2).type() == NodeType.STATION
        && nodes.stream().allMatch(node -> eligible(node, true));
  }

  /** 一般选区站点只可作为边界，内部只接受普通区间点和既有自动闭塞点。 */
  static boolean eligible(RailNode node, boolean end) {
    return switch (node.type()) {
      case AUTO_BLOCK -> !end;
      case WAYPOINT -> node.waypointMetadata()
          .map(m -> m.kind() == WaypointKind.INTERVAL)
          .orElse(false);
      case STATION -> end;
      default -> false;
    };
  }

  /** 规划只给出候选。道岔两侧的独立边不能拼成已核实的行车路径，直连边也要核对端点。 */
  static SectionPlan inspect(
      RailGraph graph, NodeId from, NodeId to, Collection<RouteEntry> definitions) {
    if (from.equals(to)) {
      throw new IllegalArgumentException("same");
    }
    RailGraphPathFinder finder = new RailGraphPathFinder();
    // 独立选项复用相同代价模型，避免读写行车共用的最短路缓存。
    var path =
        finder
            .shortestPath(
                graph,
                from,
                to,
                new RailGraphPathFinder.Options(
                    RailEdgeCostModels.lengthPlusIntervalBlocks(), false))
            .orElseThrow(() -> new IllegalArgumentException("disconnected " + from + " → " + to));
    if (path.totalLengthBlocks() > 8192 || path.nodes().size() > 512) {
      throw new IllegalArgumentException("limit");
    }
    List<RailNode> nodes = new ArrayList<>();
    Map<NodeId, Integer> offsets = new HashMap<>();
    for (NodeId id : path.nodes()) {
      RailNode node = graph.findNode(id).orElseThrow();
      if (graph.edgesFrom(id).size() > 2) {
        throw new IllegalArgumentException("boundary " + id + " @ " + node.worldPosition());
      }
      offsets.put(id, nodes.size());
      nodes.add(node);
    }
    boolean stations = stationSpan(nodes);
    if (!stations) {
      for (int i = 0; i < nodes.size(); i++) {
        if (!eligible(nodes.get(i), i == 0 || i == nodes.size() - 1)) {
          throw new IllegalArgumentException("boundary " + nodes.get(i).id());
        }
      }
    }
    List<EdgeId> edges = path.edges().stream().map(RailEdge::id).toList();
    if (graph instanceof RailGraphInterlockingSupport support) {
      for (EdgeId edge : edges) {
        if (!support.zoneKeysForEdge(edge).isEmpty()) {
          throw new IllegalArgumentException("interlocking " + edge);
        }
      }
    }
    Map<UUID, String> uses = new HashMap<>();
    Set<String> reverse = new TreeSet<>();
    var directions = new Directions(graph, offsets);
    for (var entry : definitions) {
      var route = entry.definition();
      var points = route.waypoints();
      var stops = entry.stops();
      if (stops.size() != points.size() && !stops.isEmpty()) {
        throw new IllegalArgumentException("stops " + route.id());
      }
      boolean declared =
          !stations || java.util.Collections.indexOfSubList(points, path.nodes()) >= 0;
      List<NodeId> previous = List.of();
      for (int i = 0; i < points.size(); i++) {
        if (Thread.currentThread().isInterrupted()) {
          throw new CancellationException();
        }
        var next =
            stops.isEmpty()
                ? List.of(points.get(i))
                : directions.candidates(points.get(i), stops.get(i));
        boolean forward = !previous.isEmpty() && !next.isEmpty();
        for (var a : previous) {
          for (var b : next) {
            int direction = directions.direction(a, b);
            if (direction < 0) {
              reverse.add(route.id().value());
            }
            if (direction <= 0) {
              forward = false;
            }
          }
        }
        if (forward && declared) {
          uses.putIfAbsent(entry.routeId(), route.id().value());
        }
        previous = next;
      }
    }
    return new SectionPlan(nodes, edges, uses, reverse, path.totalLengthBlocks());
  }

  /** 仅后台预览使用。每对有向声明点至多展开一次，保留方向，禁止借用行车缓存。 即使两端都是选区外的车站，也要检查展开后是否穿越了选区的任一条边。 */
  private static final class Directions {
    private record Leg(NodeId from, NodeId to) {}

    private final RailGraph graph;
    private final Map<NodeId, Integer> offsets;
    private final Map<Leg, Integer> legs = new HashMap<>();
    private final Map<DynamicStopMatcher.DynamicSpec, List<NodeId>> platforms = new HashMap<>();
    private final RailGraphPathFinder finder = new RailGraphPathFinder();
    private final RailGraphPathFinder.Options options;
    private int remaining = 1_000_000;

    Directions(RailGraph graph, Map<NodeId, Integer> offsets) {
      this.graph = graph;
      this.offsets = offsets;
      var costs = RailEdgeCostModels.lengthPlusIntervalBlocks();
      options =
          new RailGraphPathFinder.Options(
              (view, edge, a, b) -> {
                if (--remaining < 0) {
                  throw new IllegalArgumentException("direction-budget");
                }
                if ((remaining & 255) == 0 && Thread.currentThread().isInterrupted()) {
                  throw new CancellationException();
                }
                return costs.cost(view, edge, a, b);
              },
              false);
    }

    /** 动态占位符不能当作已选站台。只有所有组合都正向才列为正向，任一反向就禁止观察。 */
    List<NodeId> candidates(NodeId point, RouteStop stop) {
      if (!DynamicStopMatcher.isDynamicStop(stop)
          || DynamicStopMatcher.isFixedDepotDirectiveTarget(point.value(), stop)) {
        return List.of(point);
      }
      var spec =
          DynamicStopMatcher.parseDynamicSpec(stop)
              .orElseThrow(() -> new IllegalArgumentException("dynamic " + point));
      return platforms.computeIfAbsent(
          spec,
          key ->
              DynamicStopMatcher.candidateNodes(
                  key,
                  graph,
                  message -> {
                    throw new IllegalArgumentException("direction-budget");
                  }));
    }

    int direction(NodeId from, NodeId to) {
      if (from.equals(to)) {
        return 0;
      }
      var id = EdgeId.undirected(from, to);
      if (graph.findEdge(id).isPresent()) {
        return graph.isBlocked(id) ? 0 : step(from, to);
      }
      if (legs.size() >= 32768) {
        throw new IllegalArgumentException("direction-budget");
      }
      return legs.computeIfAbsent(new Leg(from, to), this::expand);
    }

    private int expand(Leg leg) {
      var path = finder.shortestPath(graph, leg.from(), leg.to(), options);
      if (path.isEmpty()) {
        return 0;
      }
      var nodes = path.get().nodes();
      for (int i = 1; i < nodes.size(); i++) {
        int direction = step(nodes.get(i - 1), nodes.get(i));
        if (direction != 0) {
          return direction;
        }
      }
      return 0;
    }

    private int step(NodeId a, NodeId b) {
      var left = offsets.get(a);
      var right = offsets.get(b);
      return left != null && right != null && Math.abs(left - right) == 1 ? right - left : 0;
    }
  }
}
