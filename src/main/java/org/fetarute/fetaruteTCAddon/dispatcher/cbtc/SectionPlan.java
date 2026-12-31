package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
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
    SectionPath path,
    Map<UUID, String> routes,
    Set<String> reverse,
    long length) {

  static final int MAX_LENGTH = 8192;

  /** 选路返回的每条物理边必须和登记顺序相符，再供采集和账本共用。 */
  SectionPlan(
      List<RailNode> nodes,
      List<EdgeId> edges,
      Map<UUID, String> routes,
      Set<String> reverse,
      long length) {
    this(
        nodes,
        new SectionPath(nodes.stream().map(n -> n.id().value()).toList()),
        routes,
        reverse,
        length);
    if (!path.edges.equals(edges)) {
      throw new IllegalArgumentException("section-path");
    }
  }

  SectionPlan {
    nodes = List.copyOf(nodes);
    if (nodes.size() != path.names.size()) {
      throw new IllegalArgumentException("section-path");
    }
    for (int i = 0; i < nodes.size(); i++) {
      if (!nodes.get(i).id().value().equals(path.names.get(i))) {
        throw new IllegalArgumentException("section-path");
      }
    }
    routes = Map.copyOf(routes);
    reverse = Set.copyOf(reverse);
  }

  List<EdgeId> edges() {
    return path.edges;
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
    return canObserve() && independent(graph, edges(), check);
  }

  private static boolean independent(RailGraph graph, List<EdgeId> edges, Runnable check) {
    if (edges.isEmpty()) {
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
    return canObserve() && certified(graph, edges(), Optional.of(world), check);
  }

  /** 编表以图快照为准，现场还必须与所选世界一致。两者都须有完整联锁覆盖且全部边独立。 */
  static boolean certified(
      RailGraph graph, List<EdgeId> edges, Optional<UUID> world, Runnable check) {
    if (!(graph instanceof RailGraphSectionSupport)
        || !(graph instanceof RailGraphInterlockingSupport support)) {
      return false;
    }
    var state = support.interlockingState();
    return state != null
        && state.worldId().isPresent()
        && (world.isEmpty() || state.worldId().equals(world))
        && state.coverage().complete()
        && state.expectedEdges().containsAll(edges)
        && independent(graph, edges, check);
  }

  /** 两站之间共用原有边，入口一条和出口两条仍由原图固定保护。无需把里程采样点写回图中。 */
  boolean stationSpan() {
    return stationSpan(nodes);
  }

  static boolean stationSpan(List<RailNode> nodes) {
    int exit = nodes.size() - 3;
    if (exit < 2
        || !StationSpan.withinWindow(nodes, n -> n.type() == NodeType.AUTO_BLOCK)
        || nodes.get(1).type() != NodeType.STATION
        || nodes.get(exit).type() != NodeType.STATION) {
      return false;
    }
    for (int i = 0; i < nodes.size(); i++) {
      // 固定保护边也可以由建图产生。两个站台身份已在上方单独核对，其他位置不许借自动点越过岔路。
      if (nodes.get(i).type() != NodeType.AUTO_BLOCK
          && !eligible(nodes.get(i), i <= 1 || i >= exit)) {
        return false;
      }
    }
    return true;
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
    if (path.totalLengthBlocks() > MAX_LENGTH || path.nodes().size() > StationSpan.MAX_NODES) {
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
      boolean declared = !stations || directions.declaresSpan(points, stops, nodes);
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
            int direction = directions.passage(a, b).direction();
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
    private final Map<Leg, Passage> legs = new HashMap<>();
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

    /** 只缓存每条交路腿在选区内连续经过的首尾下标，既查反向车，又能验证未明写的图节点。 */
    private record Passage(int from, int to) {
      static final Passage NONE = new Passage(-1, -1);

      int direction() {
        return Integer.compare(to, from);
      }
    }

    /** 交路实际展开后必须按顺序覆盖入口、整个站间和两条出口边，且每个车站都须明写。 普通通过点可以只在图中存在，动态选台、缺边或中途离开选区的走行不能拼成声明。 */
    boolean declaresSpan(List<NodeId> points, List<RouteStop> stops, List<RailNode> nodes) {
      int through = 0;
      for (int i = 1; i < points.size(); i++) {
        NodeId from = points.get(i - 1);
        NodeId to = points.get(i);
        var leg = passage(from, to);
        if (leg.direction() <= 0
            || leg.from() != 0 && leg.from() != through
            || !stops.isEmpty()
                && (DynamicStopMatcher.isDynamicStop(stops.get(i - 1))
                    || DynamicStopMatcher.isDynamicStop(stops.get(i)))) {
          through = 0;
          continue;
        }
        through = leg.to();
        for (int j = leg.from(); j <= leg.to(); j++) {
          var node = nodes.get(j);
          if (node.type() == NodeType.STATION && !node.id().equals(from) && !node.id().equals(to)
              || j > 1
                  && j < nodes.size() - 3
                  && node.id().equals(to)
                  && !stops.isEmpty()
                  && stops.get(i).passType() != RouteStopPassType.PASS) {
            through = 0;
            break;
          }
        }
        if (through == nodes.size() - 1) {
          return true;
        }
      }
      return false;
    }

    Passage passage(NodeId from, NodeId to) {
      if (from.equals(to)) {
        return Passage.NONE;
      }
      var id = EdgeId.undirected(from, to);
      if (graph.findEdge(id).isPresent()) {
        return graph.isBlocked(id) ? Passage.NONE : step(from, to);
      }
      var leg = new Leg(from, to);
      if (legs.size() >= 32768 && !legs.containsKey(leg)) {
        throw new IllegalArgumentException("direction-budget");
      }
      return legs.computeIfAbsent(leg, this::expand);
    }

    private Passage expand(Leg leg) {
      var path = finder.shortestPath(graph, leg.from(), leg.to(), options);
      if (path.isEmpty()) {
        return Passage.NONE;
      }
      var nodes = path.get().nodes();
      int first = -1;
      int last = -1;
      for (int i = 1; i < nodes.size(); i++) {
        var part = step(nodes.get(i - 1), nodes.get(i));
        if (part.direction() < 0) {
          return part;
        }
        if (part.direction() > 0) {
          if (first < 0) {
            first = part.from();
          } else if (last != part.from()) {
            throw new IllegalArgumentException("discontinuous " + leg);
          }
          last = part.to();
        }
      }
      return first < 0 ? Passage.NONE : new Passage(first, last);
    }

    private Passage step(NodeId a, NodeId b) {
      var left = offsets.get(a);
      var right = offsets.get(b);
      return left != null && right != null && Math.abs(left - right) == 1
          ? new Passage(left, right)
          : Passage.NONE;
    }
  }
}
