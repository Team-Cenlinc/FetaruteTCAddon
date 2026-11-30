package org.fetarute.fetaruteTCAddon.dispatcher.graph;

import java.util.Objects;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockShortfall;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockSplit;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint;

/**
 * 轨道探索阶段生成的区间证据。
 *
 * @param lengthBlocks 全部成功候选中的最短区间长度
 * @param footprint 全部成功候选实际轨迹的物理足迹并集
 * @param autoBlockSplit 自动闭塞切分方案；只有各候选走的是同一条轨迹时才给出，组图时在跨股道过滤之后执行
 * @param autoBlockShortfall 按间隔没切够闭塞点时的情况；与方案并存时表示切了一部分
 */
public record ExploredRailEdge(
    int lengthBlocks,
    RailEdgeFootprint footprint,
    Optional<AutoBlockSplit> autoBlockSplit,
    Optional<AutoBlockShortfall> autoBlockShortfall) {

  public ExploredRailEdge {
    if (lengthBlocks <= 0) {
      throw new IllegalArgumentException("lengthBlocks 必须为正数");
    }
    Objects.requireNonNull(footprint, "footprint");
    Objects.requireNonNull(autoBlockSplit, "autoBlockSplit");
    Objects.requireNonNull(autoBlockShortfall, "autoBlockShortfall");
  }

  /** 切够了或不需要切的区间证据。 */
  public ExploredRailEdge(
      int lengthBlocks, RailEdgeFootprint footprint, Optional<AutoBlockSplit> autoBlockSplit) {
    this(lengthBlocks, footprint, autoBlockSplit, Optional.empty());
  }

  /** 不切分的区间证据。 */
  public ExploredRailEdge(int lengthBlocks, RailEdgeFootprint footprint) {
    this(lengthBlocks, footprint, Optional.empty());
  }

  /** 换一份足迹（例如按世界级完整性降级），切分方案不变。 */
  public ExploredRailEdge withFootprint(RailEdgeFootprint replacement) {
    return new ExploredRailEdge(lengthBlocks, replacement, autoBlockSplit, autoBlockShortfall);
  }
}
