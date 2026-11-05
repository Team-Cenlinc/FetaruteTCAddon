package org.fetarute.fetaruteTCAddon.dispatcher.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;

/**
 * 找出比两端直线距离还短的区间：轨道不可能比直线短，这样的长度只能是旧版本量偏了。
 *
 * <p>真实牌子的节点坐标是牌子方块，离轨道有几格，所以留了余量。
 */
public final class RailGraphLengthAudit {

  private static final double TOLERANCE_BLOCKS = 8.0;

  private RailGraphLengthAudit() {}

  /**
   * @param graph 调度图
   * @return 长度明显短于直线距离的区间；任一端读不到节点时不算
   */
  public static List<RailEdge> tooShort(RailGraph graph) {
    List<RailEdge> found = new ArrayList<>();
    for (RailEdge edge : graph.edges()) {
      Optional<RailNode> from = graph.findNode(edge.from());
      Optional<RailNode> to = graph.findNode(edge.to());
      if (from.isEmpty() || to.isEmpty()) {
        continue;
      }
      Vector fromPosition = from.get().worldPosition();
      Vector toPosition = to.get().worldPosition();
      if (fromPosition != null
          && toPosition != null
          && edge.lengthBlocks() + TOLERANCE_BLOCKS < fromPosition.distance(toPosition)) {
        found.add(edge);
      }
    }
    return List.copyOf(found);
  }
}
