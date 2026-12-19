package org.fetarute.fetaruteTCAddon.dispatcher.graph.persist;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.geometry.RailTrackGeometry;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;

/** 持久化区间记录；轨道几何凭据独立于联锁目录，用于启动与换图认证。 */
public record RailEdgeRecord(
    UUID worldId,
    EdgeId edgeId,
    int lengthBlocks,
    double baseSpeedLimit,
    boolean bidirectional,
    Set<RailFootprintCell> footprintCells,
    java.util.Optional<RailTrackGeometry> trackGeometry) {

  /** 兼容旧快照：缺少几何凭据时保留为空，启动认证不能因此放行。 */
  public RailEdgeRecord(
      UUID worldId,
      EdgeId edgeId,
      int lengthBlocks,
      double baseSpeedLimit,
      boolean bidirectional,
      Set<RailFootprintCell> footprintCells) {
    this(
        worldId,
        edgeId,
        lengthBlocks,
        baseSpeedLimit,
        bidirectional,
        footprintCells,
        java.util.Optional.empty());
  }

  /**
   * 不带足迹的构造：保留给测试与不关心足迹的调用点。
   *
   * <p>空足迹或空几何凭据均表示没有对应证据，不能解释为轨道确实不存在，也不能在载入时用现场信息补写为旧距离背书。
   */
  public RailEdgeRecord(
      UUID worldId, EdgeId edgeId, int lengthBlocks, double baseSpeedLimit, boolean bidirectional) {
    this(worldId, edgeId, lengthBlocks, baseSpeedLimit, bidirectional, Set.of());
  }

  public RailEdgeRecord {
    Objects.requireNonNull(trackGeometry, "trackGeometry");
    footprintCells = footprintCells == null ? Set.of() : Set.copyOf(footprintCells);
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(edgeId, "edgeId");
    if (lengthBlocks < 0) {
      throw new IllegalArgumentException("lengthBlocks 不能为负");
    }
  }
}
