package org.fetarute.fetaruteTCAddon.drive.session;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPathFinder;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.LayoverRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.StopAlignment;
import org.fetarute.fetaruteTCAddon.drive.seat.CabSeats;

/**
 * 终点站待命车下一趟由哪一端驾驶：从待命登记取所在节点（还在终点站停站、没转入待命时用停站的车站节点），找出下一趟离开时的出口——尽头式站台就是唯一那条区间的另一端，其余按列车下一趟车次
 * （交路绑定）的下一个途经点沿线路图找——再判哪一端朝出口：图上有区间足迹时看车头、车尾压在哪条区间上（沿轨道，灯泡线与大弯道也不会反）， 认不出时交给 {@link
 * CabSeats#terminalDeparture} 按车头、车尾哪一端离出口节点直线近判定。查不到的一律当作要到派车才知道。只在服务器主线程调用。
 */
final class TerminalCabEnd {

  private static final RailGraphPathFinder PATH_FINDER = new RailGraphPathFinder();

  private TerminalCabEnd() {}

  /**
   * @return 列车不在待命、图里查不到、或分不出时为 {@link CabSeats.Departure#EITHER}
   */
  static CabSeats.Departure of(FetaruteTCAddon plugin, MinecartGroup group) {
    return of(plugin, group, null);
  }

  /**
   * @param stationNode 列车停站所在的车站节点（终点站开门后、还没转入待命时用）；可为 {@code null}
   * @return 列车不在待命也不在终点站停站、图里查不到、或分不出时为 {@link CabSeats.Departure#EITHER}
   */
  static CabSeats.Departure of(FetaruteTCAddon plugin, MinecartGroup group, NodeId stationNode) {
    if (group == null || !group.isValid() || group.isEmpty() || group.getWorld() == null) {
      return CabSeats.Departure.EITHER;
    }
    String trainName = group.getProperties().getTrainName();
    Optional<NodeId> node =
        plugin
            .getLayoverRegistry()
            .flatMap(registry -> registry.get(trainName))
            .map(LayoverRegistry.LayoverCandidate::locationNodeId)
            .or(() -> Optional.ofNullable(stationNode));
    RailGraphService graphs = plugin.getRailGraphService();
    if (node.isEmpty() || graphs == null) {
      return CabSeats.Departure.EITHER;
    }
    Optional<RailGraph> graph =
        graphs
            .getNetworkSnapshot(group.getWorld().getUID())
            .map(RailGraphService.RailGraphSnapshot::graph);
    if (graph.isEmpty()) {
      return CabSeats.Departure.EITHER;
    }
    Set<RailEdge> edges = graph.get().edgesFrom(node.get());
    Optional<NodeId> exitNode;
    if (edges.size() == 1) {
      RailEdge edge = edges.iterator().next();
      exitNode = Optional.of(edge.from().equals(node.get()) ? edge.to() : edge.from());
    } else {
      // 贯通式站台、站后折返线：下一趟的车次已经定了（交路绑定），按它的下一个途经点沿线路图找出口。
      exitNode = exitToward(plugin, graph.get(), node.get(), trainName);
    }
    if (exitNode.isEmpty()) {
      return CabSeats.terminalDeparture(edges.size(), Double.NaN, Double.NaN, group.size());
    }
    Vector exit = graph.get().findNode(exitNode.get()).map(RailNode::worldPosition).orElse(null);
    if (exit == null) {
      return CabSeats.Departure.EITHER;
    }
    Vector head = StopAlignment.head(group);
    Vector tail = group.tail().getEntity().getLocation().toVector();
    if (group.size() >= 2) {
      Optional<CabSeats.Departure> alongTrack =
          alongTrack(graph.get(), node.get(), exitNode.get(), head, tail);
      if (alongTrack.isPresent()) {
        return alongTrack.get();
      }
    }
    return CabSeats.terminalDeparture(1, head.distance(exit), tail.distance(exit), group.size());
  }

  /** 车头或车尾所在的一段轨道属于哪边。 */
  enum Side {
    /** 去出口的那条区间。 */
    EXIT,
    /** 待命节点的别的区间。 */
    OTHER,
    /** 认不出：不在这几条区间上，或正压在节点上（几条区间共用）。 */
    UNKNOWN
  }

  /**
   * 沿轨道判哪一端朝出口：看车头、车尾压着的方块落在待命节点哪条区间的足迹上。灯泡线、超过 180° 的弯上，离出口节点直线近的一端不一定是沿轨道近的一端。
   *
   * @return 图没有足迹索引或两端认不出时为空，照旧按直线距离
   */
  private static Optional<CabSeats.Departure> alongTrack(
      RailGraph graph, NodeId node, NodeId exitNode, Vector head, Vector tail) {
    try {
      Optional<RailInterlockingState> index = RailGraphService.cellIndexOf(graph);
      if (index.isEmpty()) {
        return Optional.empty();
      }
      EdgeId exitEdge = EdgeId.undirected(node, exitNode);
      Set<EdgeId> others = new HashSet<>();
      for (RailEdge edge : graph.edgesFrom(node)) {
        EdgeId id = EdgeId.undirected(edge.from(), edge.to());
        if (!id.equals(exitEdge)) {
          others.add(id);
        }
      }
      RailInterlockingState state = index.get();
      return decide(
          side(state::edgesForCell, head, exitEdge, others),
          side(state::edgesForCell, tail, exitEdge, others));
    } catch (RuntimeException ex) {
      return Optional.empty();
    }
  }

  /**
   * 一端所在的轨道属于哪边：取这节车所在的方块，及其下面一格（车厢位置略高于轨道方块时）。纯计算。
   *
   * @param edgesAt 一个方块上压着哪些区间（区间号已规范成无向）
   */
  static Side side(
      Function<RailFootprintCell, Set<EdgeId>> edgesAt,
      Vector position,
      EdgeId exitEdge,
      Set<EdgeId> others) {
    if (position == null) {
      return Side.UNKNOWN;
    }
    int x = (int) Math.floor(position.getX());
    int y = (int) Math.floor(position.getY());
    int z = (int) Math.floor(position.getZ());
    boolean onExit = false;
    boolean onOther = false;
    for (RailFootprintCell cell :
        List.of(new RailFootprintCell(x, y, z), new RailFootprintCell(x, y - 1, z))) {
      Set<EdgeId> edges = edgesAt.apply(cell);
      if (edges == null) {
        continue;
      }
      for (EdgeId edge : edges) {
        if (edge.equals(exitEdge)) {
          onExit = true;
        } else if (others.contains(edge)) {
          onOther = true;
        }
      }
    }
    if (onExit == onOther) {
      return Side.UNKNOWN;
    }
    return onExit ? Side.EXIT : Side.OTHER;
  }

  /** 两端各在哪边时由哪一端驾驶：一端在去出口的区间上、另一端不在，就是这一端；一端在别的区间上、另一端不在，就是另一端。两端在同一边或都认不出时为空。纯计算。 */
  static Optional<CabSeats.Departure> decide(Side head, Side tail) {
    if (head == Side.EXIT && tail != Side.EXIT) {
      return Optional.of(CabSeats.Departure.HEAD);
    }
    if (tail == Side.EXIT && head != Side.EXIT) {
      return Optional.of(CabSeats.Departure.TAIL);
    }
    if (head == Side.OTHER && tail == Side.UNKNOWN) {
      return Optional.of(CabSeats.Departure.TAIL);
    }
    if (tail == Side.OTHER && head == Side.UNKNOWN) {
      return Optional.of(CabSeats.Departure.HEAD);
    }
    return Optional.empty();
  }

  /**
   * 下一趟出发时离开待命节点的第一个图节点：取列车下一趟车次（交路绑定）交路上第一个不是待命节点的途经点，沿最短路走出去的第一步。
   *
   * @return 列车没有下一趟、交路查不到或走不到时为空
   */
  private static Optional<NodeId> exitToward(
      FetaruteTCAddon plugin, RailGraph graph, NodeId from, String trainName) {
    Optional<NodeId> toward =
        plugin
            .getTimetableService()
            .flatMap(timetables -> timetables.nextDepartureOf(trainName))
            .flatMap(due -> plugin.findRouteDefinitionById(due.trip().routeId()))
            .flatMap(
                route ->
                    route.waypoints().stream()
                        .filter(waypoint -> !waypoint.equals(from))
                        .findFirst());
    if (toward.isEmpty()) {
      return Optional.empty();
    }
    return PATH_FINDER
        .shortestPath(graph, from, toward.get(), RailGraphPathFinder.Options.shortestDistance())
        .filter(path -> path.nodes().size() >= 2)
        .map(path -> path.nodes().get(1));
  }
}
