package org.fetarute.fetaruteTCAddon.dispatcher.sign;

import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.rails.RailLookup;
import com.bergerkiller.bukkit.tc.rails.RailLookup.TrackedSign;
import java.util.Optional;
import org.bukkit.block.Block;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;

/**
 * 按轨道方块查节点牌子：TCC 节点牌子没有牌子方块，只能经 TrainCarts 从轨道上找。
 *
 * <p>查不清时一律按“还在”算，调用方都是拿结果决定要不要删注册，宁可留着旧记录。
 */
public final class NodeSignRailLookup {

  private NodeSignRailLookup() {}

  /** 这个轨道方块上挂着这个节点的牌子（真实或虚拟）。 */
  public static boolean signOnRail(Block rail, NodeId nodeId) {
    return find(rail, nodeId, false);
  }

  /** 这个轨道方块上挂着这个节点的虚拟牌子。 */
  public static boolean virtualSignOnRail(Block rail, NodeId nodeId) {
    return find(rail, nodeId, true);
  }

  /**
   * 这个轨道方块上这个节点的虚拟牌子，用来读牌子内容。
   *
   * @return 查不到或查询出错时为空：调用方要的是内容，这里不能按“还在”算
   */
  public static Optional<TrackedSign> findVirtualSign(Block rail, NodeId nodeId) {
    try {
      RailPiece piece = RailPiece.create(rail);
      if (piece == null || piece.isNone()) {
        return Optional.empty();
      }
      TrackedSign[] signs = RailLookup.discoverSignsAtRailPiece(piece);
      if (signs == null) {
        return Optional.empty();
      }
      for (TrackedSign sign : signs) {
        if (sign != null
            && !sign.isRealSign()
            && GraphSignParsers.parse(sign)
                .filter(definition -> definition.nodeId().equals(nodeId))
                .isPresent()) {
          return Optional.of(sign);
        }
      }
      return Optional.empty();
    } catch (RuntimeException | LinkageError ex) {
      return Optional.empty();
    }
  }

  private static boolean find(Block rail, NodeId nodeId, boolean virtualOnly) {
    try {
      RailPiece piece = RailPiece.create(rail);
      if (piece == null || piece.isNone()) {
        return false;
      }
      // 编辑事件前后 TC 的缓存可能还没刷新，必须重新发现牌子
      TrackedSign[] signs = RailLookup.discoverSignsAtRailPiece(piece);
      if (signs == null) {
        return true;
      }
      for (TrackedSign sign : signs) {
        if (sign == null) {
          return true;
        }
        if (virtualOnly && sign.isRealSign()) {
          continue;
        }
        if (GraphSignParsers.parse(sign)
            .filter(definition -> definition.nodeId().equals(nodeId))
            .isPresent()) {
          return true;
        }
      }
      return false;
    } catch (RuntimeException | LinkageError ex) {
      return true;
    }
  }
}
