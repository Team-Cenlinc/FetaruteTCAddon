package org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock;

import java.util.Objects;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;

/**
 * 自动闭塞点的节点 ID：{@code AUTO:<世界名>:x:y:z}，坐标是锚点所在的方块。
 *
 * <p>写法与 switcher 节点（{@code SWITCHER:<世界名>:x:y:z}）一致：同一几何重建得到同一 ID，运维与日志里能看出位置。锚点方块不一定是 TrainCarts
 * 的轨道方块（TCC 一段轨道只挂在节点的轨道方块上），所属轨道段在运行时按方块位置反查。
 */
public final class AutoBlockIds {

  public static final String PREFIX = "AUTO:";

  private AutoBlockIds() {}

  /** 生成锚点方块对应的节点 ID。 */
  public static NodeId nodeIdFor(String worldName, RailBlockPos anchorBlock) {
    Objects.requireNonNull(worldName, "worldName");
    Objects.requireNonNull(anchorBlock, "anchorBlock");
    return NodeId.of(
        PREFIX + worldName + ":" + anchorBlock.x() + ":" + anchorBlock.y() + ":" + anchorBlock.z());
  }

  /** 是否自动闭塞点的 ID。 */
  public static boolean isAutoBlock(NodeId nodeId) {
    return nodeId != null && nodeId.value() != null && nodeId.value().startsWith(PREFIX);
  }

  /** 从 ID 回解析锚点方块；不是自动闭塞点或格式不对时为空。 */
  public static Optional<RailBlockPos> tryParseAnchorBlock(NodeId nodeId) {
    if (!isAutoBlock(nodeId)) {
      return Optional.empty();
    }
    String[] parts = nodeId.value().split(":");
    if (parts.length < 5) {
      return Optional.empty();
    }
    try {
      return Optional.of(
          new RailBlockPos(
              Integer.parseInt(parts[parts.length - 3]),
              Integer.parseInt(parts[parts.length - 2]),
              Integer.parseInt(parts[parts.length - 1])));
    } catch (NumberFormatException ex) {
      return Optional.empty();
    }
  }
}
