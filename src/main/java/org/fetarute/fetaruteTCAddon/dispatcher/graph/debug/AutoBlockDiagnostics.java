package org.fetarute.fetaruteTCAddon.dispatcher.graph.debug;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockSpans;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeOverrideRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;

/**
 * 自动闭塞点的只读现场诊断。
 *
 * <p>仅在运维请求时扫描当前快照，不探测或加载轨道区块。空间距离只用于排列候选；所属区间与长度始终来自图的邻接关系，不能用最近的轨道推断。
 */
public final class AutoBlockDiagnostics {
  private final RailGraphService service;

  public AutoBlockDiagnostics(RailGraphService service) {
    this.service = Objects.requireNonNull(service, "service");
  }

  /** 子区间当前的封锁来源；开放不代表已获得列车运动授权。 */
  public enum Status {
    OPEN,
    PENDING_REBUILD,
    GEOMETRY_UNVERIFIED,
    SNAPSHOT_BLOCKED,
    MANUAL_BLOCKED,
    TEMPORARY_BLOCKED
  }

  /** 自动点一侧的实际邻接子区间；不预设列车行驶方向。 */
  public record Segment(NodeId neighbour, int lengthBlocks, Status status) {}

  /** 锚点方块是保守触发范围，不是对曲线上精确触发面的可视化。 */
  public record Point(
      NodeId nodeId, RailBlockPos anchor, Optional<EdgeId> namedEdge, List<Segment> segments) {
    public Point {
      segments = List.copyOf(segments);
    }

    /** 是否至少一侧因施工、失效或运维覆盖被封锁。 */
    public boolean blocked() {
      return segments.stream().anyMatch(segment -> segment.status() != Status.OPEN);
    }
  }

  /** 附近实际命中总数与按距离截断后的明细，便于提示展示上限。 */
  public record Report(Instant builtAt, int total, List<Point> points) {
    public Report {
      points = List.copyOf(points);
    }
  }

  /**
   * 读取指定球形范围内的自动点。
   *
   * @param worldId 只查询该世界的生效图
   * @param origin 查询中心；仅用于空间筛选
   * @param radius 非负半径（格）
   * @param limit 最大明细数量；调用方应设定固定上限以控制粒子与聊天开销
   * @param now 运维 TTL 封锁的判断时间
   * @return 无快照时为空；有快照但无自动点时返回空明细
   */
  public Optional<Report> nearby(
      UUID worldId, Vector origin, double radius, int limit, Instant now) {
    Objects.requireNonNull(origin, "origin");
    Objects.requireNonNull(now, "now");
    if (!Double.isFinite(radius) || radius < 0 || limit <= 0) {
      throw new IllegalArgumentException("半径必须非负且有限，数量上限必须为正");
    }
    return service
        .getSnapshot(worldId)
        .map(
            snapshot -> {
              RailGraph graph = snapshot.graph();
              List<RailNode> nearby =
                  graph.nodes().stream()
                      .filter(node -> node.type() == NodeType.AUTO_BLOCK)
                      .filter(
                          node -> node.worldPosition().distanceSquared(origin) <= radius * radius)
                      .sorted(
                          Comparator.comparingDouble(
                                  (RailNode node) -> node.worldPosition().distanceSquared(origin))
                              .thenComparing(node -> node.id().value()))
                      .toList();
              Map<EdgeId, EdgeId> namedBySub = AutoBlockSpans.namedEdgeBySubEdge(graph);
              Set<EdgeId> pending = service.pendingRebuildBlockedEdges(worldId);
              Set<EdgeId> unverified = service.trackGeometryBlockedEdges(worldId);
              Map<EdgeId, RailEdgeOverrideRecord> overrides = service.edgeOverrides(worldId);
              List<Point> points =
                  nearby.stream()
                      .limit(limit)
                      .map(
                          node -> {
                            Vector position = node.worldPosition();
                            List<Segment> segments =
                                graph.edgesFrom(node.id()).stream()
                                    .map(
                                        edge ->
                                            new Segment(
                                                edge.id().a().equals(node.id())
                                                    ? edge.id().b()
                                                    : edge.id().a(),
                                                edge.lengthBlocks(),
                                                status(
                                                    graph,
                                                    edge.id(),
                                                    pending,
                                                    unverified,
                                                    overrides,
                                                    now)))
                                    .sorted(
                                        Comparator.comparing(
                                            segment -> segment.neighbour().value()))
                                    .toList();
                            Optional<EdgeId> named =
                                graph.edgesFrom(node.id()).stream()
                                    .map(edge -> namedBySub.get(edge.id()))
                                    .filter(Objects::nonNull)
                                    .findFirst();
                            return new Point(
                                node.id(),
                                new RailBlockPos(
                                    position.getBlockX(),
                                    position.getBlockY(),
                                    position.getBlockZ()),
                                named,
                                segments);
                          })
                      .toList();
              return new Report(snapshot.builtAt(), nearby.size(), points);
            });
  }

  /** 待重建不能由手动解封覆盖；快照封锁也独立于带 TTL 的运维记录。 */
  private static Status status(
      RailGraph graph,
      EdgeId edge,
      Set<EdgeId> pending,
      Set<EdgeId> unverified,
      Map<EdgeId, RailEdgeOverrideRecord> overrides,
      Instant now) {
    if (pending.contains(edge)) {
      return Status.PENDING_REBUILD;
    }
    if (unverified.contains(edge)) {
      return Status.GEOMETRY_UNVERIFIED;
    }
    if (graph.isBlocked(edge)) {
      return Status.SNAPSHOT_BLOCKED;
    }
    RailEdgeOverrideRecord override = overrides.get(edge);
    if (override == null) {
      return Status.OPEN;
    }
    if (override.blockedManual()) {
      return Status.MANUAL_BLOCKED;
    }
    return override.isBlockedTtlActive(now) ? Status.TEMPORARY_BLOCKED : Status.OPEN;
  }
}
