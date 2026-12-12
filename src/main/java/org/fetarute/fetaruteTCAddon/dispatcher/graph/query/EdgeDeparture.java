package org.fetarute.fetaruteTCAddon.dispatcher.graph.query;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;

/**
 * 区间在节点处离开的方向：按建图时记下的区间足迹（区间实际压过的轨道方块），取离节点不远的那一小段定方向。
 *
 * <p>两个节点的连线在长弯上会指偏，弧超过 180° 时甚至指反；足迹贴着轨道，弯道、斜向轨道与 TCC 任意角度的轨道都一样。只认这条区间独有的方块：
 * 节点自己那段轨道各条区间都压着，拿它们的重心当起点；离节点水平超过 {@link #RADIUS_BLOCKS} 格、上下超过 {@link #VERTICAL_BLOCKS} 格的不看。
 *
 * <p>图没有方块到区间的索引（旧图、取证不完整）、这条区间在附近没有足迹、方块太少或重心离起点太近时为空，调用方照旧按节点连线算。
 */
public final class EdgeDeparture {

  /** 只看节点附近多远（格，水平）的足迹：够定方向，又不至于把弯道后面的轨道算进来。 */
  static final double RADIUS_BLOCKS = 12.0;

  /** 足迹与节点上下最多差多少格：节点牌子可能在轨道下面一两格，坡道上的轨道也会高出一些。 */
  static final int VERTICAL_BLOCKS = 4;

  /** 至少要有这么多块独有的方块才算数。 */
  static final int MIN_CELLS = 3;

  /** 定方向只用沿足迹离节点最近的这么多块独有方块。 */
  static final int NEAREST_CELLS = 8;

  /** 独有方块的重心离起点至少这么远（格）才算数，再近方向就不可靠了。 */
  static final double MIN_SPAN_BLOCKS = 1.5;

  private record Departure(NodeId node, NodeId neighbour) {}

  /** 快照回收时一起释放，缓存值不引用图；调用方只拿到向量副本。 */
  private static final Map<RailGraph, Map<Departure, Optional<Vector>>> DIRECTIONS =
      java.util.Collections.synchronizedMap(new WeakHashMap<>());

  private EdgeDeparture() {}

  /**
   * 区间 {@code node—neighbour} 在 {@code node} 处离开的方向（X/Z 平面单位向量）。
   *
   * @param neighbour 图上与 {@code node} 直接相连的节点
   * @return 两者不直接相连、图没有足迹索引或附近足迹不够时为空
   */
  public static Optional<Vector> direction(RailGraph graph, NodeId node, NodeId neighbour) {
    if (graph == null || node == null || neighbour == null || node.equals(neighbour)) {
      return Optional.empty();
    }
    try {
      return DIRECTIONS
          .computeIfAbsent(graph, ignored -> new ConcurrentHashMap<>())
          .computeIfAbsent(
              new Departure(node, neighbour), ignored -> calculate(graph, node, neighbour))
          .map(Vector::clone);
    } catch (RuntimeException ex) {
      return Optional.empty();
    }
  }

  private static Optional<Vector> calculate(RailGraph graph, NodeId node, NodeId neighbour) {
    Optional<RailInterlockingState> index = RailGraphService.cellIndexOf(graph);
    if (index.isEmpty()) {
      return Optional.empty();
    }
    Optional<Vector> origin = graph.findNode(node).map(RailNode::worldPosition);
    if (origin.isEmpty()) {
      return Optional.empty();
    }
    EdgeId target = EdgeId.undirected(node, neighbour);
    Set<EdgeId> others = new HashSet<>();
    boolean linked = false;
    for (RailEdge edge : graph.edgesFrom(node)) {
      EdgeId id = EdgeId.undirected(edge.from(), edge.to());
      if (id.equals(target)) {
        linked = true;
      } else {
        others.add(id);
      }
    }
    if (!linked) {
      return Optional.empty();
    }
    return direction(index.get().footprintCellsByEdge(), origin.get(), target, others);
  }

  /**
   * 纯计算：在 {@code origin} 附近找压着 {@code target} 的足迹方块，独有的（不同时压着 {@code others}）定终点，与 {@code others}
   * 共有的（节点自己那段轨道）定起点；没有共有方块时起点就是 {@code origin}。
   *
   * @param footprints 每个区间覆盖的方块（区间号已规范成无向）
   * @param origin 节点位置
   * @param target 要定方向的区间
   * @param others 节点的其余区间
   * @return X/Z 平面单位向量；证据不够时为空
   */
  static Optional<Vector> direction(
      Map<EdgeId, Set<RailFootprintCell>> footprints,
      Vector origin,
      EdgeId target,
      Set<EdgeId> others) {
    if (footprints == null || origin == null || target == null) {
      return Optional.empty();
    }

    double radiusSquared = RADIUS_BLOCKS * RADIUS_BLOCKS;
    int originX = (int) Math.floor(origin.getX());
    int originY = (int) Math.floor(origin.getY());
    int originZ = (int) Math.floor(origin.getZ());
    Set<RailFootprintCell> own = new LinkedHashSet<>();
    Set<RailFootprintCell> shared = new LinkedHashSet<>();
    for (RailFootprintCell cell : footprints.getOrDefault(target, Set.of())) {
      double dx = cell.x() - originX;
      double dz = cell.z() - originZ;
      if (dx * dx + dz * dz > radiusSquared || Math.abs(cell.y() - originY) > VERTICAL_BLOCKS) {
        continue;
      }
      if (others.stream()
          .anyMatch(edge -> footprints.getOrDefault(edge, Set.of()).contains(cell))) {
        shared.add(cell);
      } else {
        own.add(cell);
      }
    }
    if (own.size() < MIN_CELLS) {
      return Optional.empty();
    }
    if (!shared.isEmpty()) {
      // 只保留与最近足迹三维连通的共有格，排除在另一层再次重叠的远端。
      Set<RailFootprintCell> connected = connectedFromOrigin(own, shared, origin);
      shared.retainAll(connected);
      // 独有足迹可能与道岔共有段隔一格，保留它们供三维最近点回退。
    }
    double startX = origin.getX();
    double startZ = origin.getZ();
    if (!shared.isEmpty()) {
      startX = shared.stream().mapToDouble(cell -> cell.x() + 0.5).average().orElse(startX);
      startZ = shared.stream().mapToDouble(cell -> cell.z() + 0.5).average().orElse(startZ);
    }
    List<RailFootprintCell> nearest = nearestAlongTrack(own, shared, origin);
    if (nearest.size() < MIN_CELLS) {
      return Optional.empty();
    }
    double sumX = 0.0;
    double sumZ = 0.0;
    for (RailFootprintCell cell : nearest) {
      sumX += cell.x() + 0.5;
      sumZ += cell.z() + 0.5;
    }
    double dx = sumX / nearest.size() - startX;
    double dz = sumZ / nearest.size() - startZ;
    double length = Math.sqrt(dx * dx + dz * dz);
    if (!(length >= MIN_SPAN_BLOCKS)) {
      return Optional.empty();
    }
    return Optional.of(new Vector(dx / length, 0.0, dz / length));
  }

  /**
   * 沿足迹从节点往外数，取最先走到的 {@link #NEAREST_CELLS} 块：从挨着节点自己那段轨道的方块起（没有共有方块时从离起点最近的一块起），
   * 每次走到相邻（含斜向、上下）的方块。按轨道上的先后而不是直线远近取：区间在附近折回（发卡弯）时，回头那一段离节点也很近，按直线取会把方向拉偏。
   */
  private static List<RailFootprintCell> nearestAlongTrack(
      Set<RailFootprintCell> own, Set<RailFootprintCell> shared, Vector origin) {
    Deque<RailFootprintCell> frontier = new ArrayDeque<>();
    Set<RailFootprintCell> seen = new HashSet<>();
    for (RailFootprintCell anchor : shared) {
      for (RailFootprintCell next : adjacent(anchor)) {
        if (own.contains(next) && seen.add(next)) {
          frontier.add(next);
        }
      }
    }
    if (frontier.isEmpty()) {
      RailFootprintCell closest = nearest(own, origin).orElseThrow();
      seen.add(closest);
      frontier.add(closest);
    }
    List<RailFootprintCell> out = new ArrayList<>(NEAREST_CELLS);
    while (!frontier.isEmpty() && out.size() < NEAREST_CELLS) {
      RailFootprintCell cell = frontier.poll();
      out.add(cell);
      for (RailFootprintCell next : adjacent(cell)) {
        if (own.contains(next) && seen.add(next)) {
          frontier.add(next);
        }
      }
    }
    return out;
  }

  /** 在节点附近按三维足迹连通性区分重叠的上下层。 */
  private static Set<RailFootprintCell> connectedFromOrigin(
      Set<RailFootprintCell> own, Set<RailFootprintCell> shared, Vector origin) {
    Set<RailFootprintCell> remaining = new LinkedHashSet<>(shared);
    remaining.addAll(own);
    RailFootprintCell start = nearest(remaining, origin).orElseThrow();
    Set<RailFootprintCell> connected = new HashSet<>();
    Deque<RailFootprintCell> queue = new ArrayDeque<>();
    queue.add(start);
    remaining.remove(start);
    while (!queue.isEmpty()) {
      RailFootprintCell cell = queue.remove();
      connected.add(cell);
      for (var next : adjacent(cell)) {
        if (remaining.remove(next)) {
          queue.add(next);
        }
      }
    }
    return connected;
  }

  /** 比较方块中心到节点的三维距离，避免把同一水平位置上的另一层当成起点。 */
  private static Optional<RailFootprintCell> nearest(Set<RailFootprintCell> cells, Vector origin) {
    return cells.stream()
        .min(
            java.util.Comparator.comparingDouble(
                cell -> {
                  double dx = cell.x() + 0.5 - origin.getX();
                  double dy = cell.y() + 0.5 - origin.getY();
                  double dz = cell.z() + 0.5 - origin.getZ();
                  return dx * dx + dy * dy + dz * dz;
                }));
  }

  /** 四周 26 个相邻方块。 */
  private static List<RailFootprintCell> adjacent(RailFootprintCell cell) {
    List<RailFootprintCell> out = new ArrayList<>(26);
    for (int dx = -1; dx <= 1; dx++) {
      for (int dy = -1; dy <= 1; dy++) {
        for (int dz = -1; dz <= 1; dz++) {
          if (dx != 0 || dy != 0 || dz != 0) {
            out.add(new RailFootprintCell(cell.x() + dx, cell.y() + dy, cell.z() + dz));
          }
        }
      }
    }
    return out;
  }
}
