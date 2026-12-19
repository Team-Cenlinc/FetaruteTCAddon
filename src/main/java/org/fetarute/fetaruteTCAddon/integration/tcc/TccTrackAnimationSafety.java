package org.fetarute.fetaruteTCAddon.integration.tcc;

import com.bergerkiller.bukkit.coasters.CoasterRailType;
import com.bergerkiller.bukkit.coasters.tracks.TrackConnection;
import com.bergerkiller.bukkit.coasters.tracks.TrackConnectionState;
import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import com.bergerkiller.bukkit.coasters.tracks.TrackNodeAnimationState;
import com.bergerkiller.bukkit.coasters.tracks.TrackNodeReference;
import com.bergerkiller.bukkit.coasters.tracks.TrackNodeState;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import java.util.List;

/**
 * 自动闭塞边界的 TCC 动画稳定性检查。
 *
 * <p>本类直接引用 TCC API，仅在调用方已确认 TCC 轨道类型后调用。检查结果不缓存，避免编辑动画后继续使用旧的稳定性判断。
 */
public final class TccTrackAnimationSafety {

  private TccTrackAnimationSafety() {}

  /**
   * 判断轨道所属控制点及其两层邻居的所有动画是否保持几何与连接不变。
   *
   * <p>{@link TrackNodeState#equals(Object)}
   * 比较位置、朝向与轨道方块，不比较牌子；连接仅比较端点，不比较轨道对象。只改变牌子内容或对象的动画不属于轨道变化。
   *
   * @param piece 已确认类型为 TCC 的当前轨道段
   * @return 能读到控制点且所有动画均保持几何与连接不变时为 true
   */
  public static boolean isStable(RailPiece piece) {
    CoasterRailType type = (CoasterRailType) piece.type();
    List<TrackNode> nodes = type.getNodes(piece.block());
    if (nodes.isEmpty()) {
      return false;
    }
    for (TrackNode node : TccTrackDependencies.affectedNodes(nodes)) {
      if (changesTrack(node)) {
        return false;
      }
    }
    return true;
  }

  private static boolean changesTrack(TrackNode node) {
    if (!node.hasAnimationStates()) {
      return false;
    }
    TrackNodeState current = node.getState();
    List<TrackConnection> connections = node.getConnections();
    for (TrackNodeAnimationState animation : node.getAnimationStates()) {
      if (!current.equals(animation.state)
          || !sameConnections(connections, animation.connections)) {
        return true;
      }
    }
    return false;
  }

  /** 两条连接允许交换顺序；多岔口的连接顺序还决定优先出口，必须保留，与 TCC 的动画判定一致。 */
  private static boolean sameConnections(
      List<TrackConnection> current, TrackConnectionState[] saved) {
    if (current.size() != saved.length) {
      return false;
    }
    if (saved.length == 2) {
      return (sameEndpoints(current.get(0), saved[0]) && sameEndpoints(current.get(1), saved[1]))
          || (sameEndpoints(current.get(0), saved[1]) && sameEndpoints(current.get(1), saved[0]));
    }
    for (int i = 0; i < saved.length; i++) {
      if (!sameEndpoints(current.get(i), saved[i])) {
        return false;
      }
    }
    return true;
  }

  private static boolean sameEndpoints(TrackConnection current, TrackConnectionState saved) {
    return (sameNode(current.getNodeA(), saved.node_a)
            && sameNode(current.getNodeB(), saved.node_b))
        || (sameNode(current.getNodeA(), saved.node_b)
            && sameNode(current.getNodeB(), saved.node_a));
  }

  /** 活节点按身份匹配，防止同坐标的零距离控制点被当成同一路径；离线位置引用沿用 TCC 的引用解析语义。 */
  private static boolean sameNode(TrackNode current, TrackNodeReference saved) {
    return saved instanceof TrackNode ? current == saved : current.isReference(saved);
  }
}
