package org.fetarute.fetaruteTCAddon.integration.tcc;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Supplier;
import org.bukkit.World;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService.CellPlacement;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyClaim;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResourceResolver;

/**
 * 普通轨和 TCC 编辑许可：受影响的有名区间、端点或共享冲突资源仍有占用/授权时拒绝修改。
 *
 * <p>仅查询现有 claim，不释放或改写占用。范围与待重建封锁一致；定位证据不完整时检查该世界的全部图资源， 已失效且无生效图可查时，有任何 claim 都不能证明编辑安全。
 */
public final class TccTrackEditGuard implements BiPredicate<World, Set<RailFootprintCell>> {

  private final RailGraphService graphs;
  private final Supplier<List<OccupancyClaim>> claims;

  private final Supplier<List<String>> protectedNodes;

  public TccTrackEditGuard(RailGraphService graphs, Supplier<List<OccupancyClaim>> claims) {
    this(graphs, claims, List::of);
  }

  /** 恢复中的共享区即使尚未重新建立固定占用，也不能在其保护范围内施工。 */
  public TccTrackEditGuard(
      RailGraphService graphs,
      Supplier<List<OccupancyClaim>> claims,
      Supplier<List<String>> protectedNodes) {
    this.protectedNodes = Objects.requireNonNull(protectedNodes);
    this.graphs = Objects.requireNonNull(graphs, "graphs");
    this.claims = Objects.requireNonNull(claims, "claims");
  }

  /**
   * @return 仅在受影响范围不存在占用或授权时允许编辑
   */
  @Override
  public boolean test(World world, Set<RailFootprintCell> cells) {
    List<OccupancyClaim> currentClaims = claims.get();
    var roster = protectedNodes.get();
    if (currentClaims.isEmpty() && roster.isEmpty()) {
      return true;
    }
    var snapshot = graphs.getSnapshot(world);
    if (snapshot.isEmpty()) {
      return graphs.getStaleState(world).isEmpty() && roster.isEmpty();
    }
    RailGraph graph = snapshot.get().graph();
    boolean uncertain =
        cells.stream()
            .anyMatch(
                cell ->
                    graphs.placementOf(world.getUID(), cell) == CellPlacement.MAY_TOUCH_UNINDEXED);
    Set<EdgeId> affected =
        uncertain
            ? graph.edges().stream()
                .map(edge -> edge.id())
                .collect(java.util.stream.Collectors.toSet())
            : graphs.edgesAffectedByCells(world.getUID(), cells);
    Set<OccupancyResource> resources = new HashSet<>();
    // 孤立节点没有边索引，仍可能持有列车的原地保护，不能因此放过该节点的编辑。
    graph.nodes().stream()
        .filter(
            node -> {
              var position = node.worldPosition();
              return uncertain
                  || cells.contains(
                      new RailFootprintCell(
                          position.getBlockX(), position.getBlockY(), position.getBlockZ()));
            })
        .forEach(node -> resources.add(OccupancyResource.forNode(node.id())));
    for (EdgeId edge : affected) {
      resources.add(OccupancyResource.forEdge(edge));
      resources.add(OccupancyResource.forNode(edge.a()));
      resources.add(OccupancyResource.forNode(edge.b()));
      graph
          .findEdge(edge)
          .ifPresent(
              found -> resources.addAll(OccupancyResourceResolver.resourcesForEdge(graph, found)));
    }
    if (roster.stream()
        .anyMatch(
            id -> uncertain || resources.contains(OccupancyResource.forNode(NodeId.of(id))))) {
      return false;
    }
    return currentClaims.stream().noneMatch(claim -> resources.contains(claim.resource()));
  }
}
