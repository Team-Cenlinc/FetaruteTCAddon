package org.fetarute.fetaruteTCAddon.dispatcher.runtime.autoblock;

import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;

/**
 * 锚点里程包络的缓存（见 {@link AutoBlockCrossing#range}）：同一锚点、同一轨道方块、点列相同的路径，结果相同。
 *
 * <p>TrainCarts 每次取轨道逻辑都可能给出新的 {@link RailPath} 对象，所以按点列（{@link RailPath#equals}）比较，不按对象身份。
 * 缓存随所属的图代次一起丢弃，不跨图使用。
 */
final class AnchorRangeCache {

  private record Entry(
      RailPath path, RailBlockPos rail, Optional<AutoBlockCrossing.AnchorRange> range) {}

  private final Map<NodeId, Entry> entries = new HashMap<>();

  /**
   * @param anchor 自动闭塞点
   * @param anchorBlock 它的锚点方块
   * @param path 经过的路径
   * @param rail 路径相对坐标的世界原点（所在轨道方块）
   * @return 锚点方块在这条路径上的里程包络；路径不经过锚点方块时为空
   */
  Optional<AutoBlockCrossing.AnchorRange> rangeOf(
      NodeId anchor, RailBlockPos anchorBlock, RailPath path, RailBlockPos rail) {
    Objects.requireNonNull(anchor, "anchor");
    Entry cached = entries.get(anchor);
    if (cached == null || !cached.rail.equals(rail) || !cached.path.equals(path)) {
      cached = new Entry(path, rail, AutoBlockCrossing.range(path, rail, anchorBlock));
      entries.put(anchor, cached);
    }
    return cached.range;
  }
}
