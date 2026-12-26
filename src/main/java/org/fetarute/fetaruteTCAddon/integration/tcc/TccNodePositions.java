package org.fetarute.fetaruteTCAddon.integration.tcc;

import com.bergerkiller.bukkit.coasters.CoasterRailType;
import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import java.util.Comparator;
import java.util.Optional;
import org.bukkit.block.Block;
import org.bukkit.util.Vector;

/** 读 TCC 轨道段上节点的真实坐标。本类直接引用 TCC API，仅在调用方已确认 TCC 轨道类型后调用。 */
public final class TccNodePositions {

  private static final double CENTER = 0.5;

  private TccNodePositions() {}

  /** 出库锚点必须落在唯一、只有一条连接的控制点上。同格多点或偏离节点时不能推定车尾位于轨端。 */
  public static boolean isEndpoint(RailPiece piece, Vector anchor) {
    var nodes = ((CoasterRailType) piece.type()).getNodes(piece.block());
    return nodes.size() == 1
        && nodes.getFirst().getConnections().size() == 1
        && nodes.getFirst().getPosition().distanceSquared(anchor) < 1.0e-10;
  }

  /** 只读区间核验需要唯一的无岔控制点。同格多点、潜在分支都不能用最近点消歧。 */
  public static Optional<Vector> unique(RailPiece piece) {
    var nodes = ((CoasterRailType) piece.type()).getNodes(piece.block());
    if (nodes.size() != 1 || nodes.getFirst().getConnections().size() > 2) {
      return Optional.empty();
    }
    return Optional.of(nodes.getFirst().getPosition().clone());
  }

  /**
   * @param piece 已确认类型为 TCC 的轨道段
   * @return 节点的世界坐标；一格挂着几个节点时取离方块中心最近的，没有节点时为空
   */
  public static Optional<Vector> of(RailPiece piece) {
    Block block = piece.block();
    Vector center = new Vector(block.getX() + CENTER, block.getY() + CENTER, block.getZ() + CENTER);
    return ((CoasterRailType) piece.type())
        .getNodes(block).stream()
            .map(TrackNode::getPosition)
            .min(Comparator.comparingDouble(position -> position.distanceSquared(center)))
            .map(Vector::clone);
  }
}
