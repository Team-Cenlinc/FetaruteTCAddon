package org.fetarute.fetaruteTCAddon.dispatcher.graph.sync;

import java.util.HashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService.CellPlacement;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;

/**
 * 把节点牌子的变化落到生效图的足迹方块上：把这些方块记为待重建，就封锁了变化处的区间。
 *
 * <ul>
 *   <li>图里的节点（拆掉的牌子、换了位置的旧位置）：与它相连的每条区间，各取足迹里离节点最近的方块；
 *   <li>新位置（新放的牌子、换了位置的新位置）：附近足迹方块里离它最近的那些。
 * </ul>
 *
 * <p>真牌子挂在轨道下方或旁边，记录的是牌子方块；TCC 虚拟牌子记录的就是轨道方块。所以都在节点位置 {@link #SIGN_REACH_BLOCKS} 格内找。
 */
final class SignChangeLocator {

  /** 节点位置到它所挂轨道的最远距离（格）。 */
  static final int SIGN_REACH_BLOCKS = 3;

  private SignChangeLocator() {}

  /**
   * 图里节点相连区间上离它最近的足迹方块。
   *
   * @return 要封锁的方块；节点不在图里或没有相连区间时为空集合；相连区间的足迹没进方块索引、或在附近找不到时为空（判不了）
   */
  static Optional<Set<RailFootprintCell>> cellsOfGraphNode(
      RailGraphService service, UUID worldId, RailGraph graph, NodeId node) {
    Optional<RailNode> railNode = graph.findNode(node);
    if (railNode.isEmpty()) {
      return Optional.of(Set.of());
    }
    Set<RailEdge> edges = graph.edgesFrom(node);
    if (edges.isEmpty()) {
      return Optional.of(Set.of());
    }
    Optional<RailInterlockingState> index = RailGraphService.cellIndexOf(graph);
    if (index.isEmpty()) {
      return Optional.empty();
    }
    RailFootprintCell center = blockOf(railNode.get().worldPosition());
    Set<RailFootprintCell> cells = new HashSet<>();
    for (RailEdge edge : edges) {
      EdgeId edgeId = EdgeId.undirected(edge.id().a(), edge.id().b());
      if (!service.isEdgeIndexed(worldId, edgeId)) {
        return Optional.empty();
      }
      Set<RailFootprintCell> nearest =
          nearestCells(center, cell -> index.get().edgesForCell(cell).contains(edgeId));
      if (nearest.isEmpty()) {
        return Optional.empty();
      }
      cells.addAll(nearest);
    }
    return Optional.of(Set.copyOf(cells));
  }

  /**
   * 新位置附近离它最近的足迹方块。
   *
   * @return 要封锁的方块；附近没有区间时为空集合；附近可能有足迹没进方块索引的区间时为空（判不了）
   */
  static Optional<Set<RailFootprintCell>> cellsNear(
      RailGraphService service, UUID worldId, RailGraph graph, int x, int y, int z) {
    RailFootprintCell center = new RailFootprintCell(x, y, z);
    Optional<RailInterlockingState> index = RailGraphService.cellIndexOf(graph);
    Set<RailFootprintCell> nearest =
        index
            .map(state -> nearestCells(center, cell -> !state.edgesForCell(cell).isEmpty()))
            .orElse(Set.of());
    if (!nearest.isEmpty()) {
      return Optional.of(nearest);
    }
    return service.placementOf(worldId, center) == CellPlacement.MAY_TOUCH_UNINDEXED
        ? Optional.empty()
        : Optional.of(Set.of());
  }

  /** {@link #SIGN_REACH_BLOCKS} 格内满足条件、离中心最近的方块（并列的都要）。 */
  private static Set<RailFootprintCell> nearestCells(
      RailFootprintCell center, Predicate<RailFootprintCell> accepted) {
    Set<RailFootprintCell> nearest = new HashSet<>();
    int best = Integer.MAX_VALUE;
    for (int dx = -SIGN_REACH_BLOCKS; dx <= SIGN_REACH_BLOCKS; dx++) {
      for (int dy = -SIGN_REACH_BLOCKS; dy <= SIGN_REACH_BLOCKS; dy++) {
        for (int dz = -SIGN_REACH_BLOCKS; dz <= SIGN_REACH_BLOCKS; dz++) {
          int distance = dx * dx + dy * dy + dz * dz;
          if (distance > best) {
            continue;
          }
          RailFootprintCell cell =
              new RailFootprintCell(center.x() + dx, center.y() + dy, center.z() + dz);
          if (!accepted.test(cell)) {
            continue;
          }
          if (distance < best) {
            nearest.clear();
            best = distance;
          }
          nearest.add(cell);
        }
      }
    }
    return Set.copyOf(nearest);
  }

  private static RailFootprintCell blockOf(Vector position) {
    Objects.requireNonNull(position, "position");
    return new RailFootprintCell(position.getBlockX(), position.getBlockY(), position.getBlockZ());
  }
}
