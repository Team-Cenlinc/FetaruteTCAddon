package org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;

/**
 * 一条区间的自动闭塞切分方案：探索阶段按行走证据算好，组图时在跨股道过滤之后才执行。
 *
 * <p>顺序从 {@code from} 一端排起。子区间 i 连接第 i-1 与第 i 个点（两端节点算在内），长度与足迹都取自同一次行走：闭塞点所在那段轨道的足迹
 * 同时计入两侧子区间，与牌子节点所在轨道段的处理一致——共享端点的单簇重叠不会生成联锁冲突区。
 *
 * @param from 行走起点节点（区间的一端）
 * @param anchors 依次经过的闭塞点
 * @param lengths 子区间长度，个数比闭塞点多一个，总和等于区间长度
 * @param cells 子区间足迹，个数同 {@code lengths}
 */
public record AutoBlockSplit(
    NodeId from, List<Anchor> anchors, List<Integer> lengths, List<Set<RailFootprintCell>> cells) {

  /**
   * 闭塞点。
   *
   * <p>只记锚点所在方块：节点表的坐标是整数，精确位置落库后留不住；运行时以方块中心加余量判定越过，见 {@code AutoBlockCrossing}。
   *
   * @param nodeId 节点 ID（{@link AutoBlockIds}）
   * @param anchorBlock 锚点所在方块
   */
  public record Anchor(NodeId nodeId, RailBlockPos anchorBlock) {
    public Anchor {
      Objects.requireNonNull(nodeId, "nodeId");
      Objects.requireNonNull(anchorBlock, "anchorBlock");
    }
  }

  public AutoBlockSplit {
    Objects.requireNonNull(from, "from");
    anchors = List.copyOf(Objects.requireNonNull(anchors, "anchors"));
    lengths = List.copyOf(Objects.requireNonNull(lengths, "lengths"));
    Objects.requireNonNull(cells, "cells");
    if (anchors.isEmpty()) {
      throw new IllegalArgumentException("切分方案至少要有一个闭塞点");
    }
    if (lengths.size() != anchors.size() + 1 || cells.size() != lengths.size()) {
      throw new IllegalArgumentException("子区间个数必须比闭塞点多一个");
    }
    if (lengths.stream().anyMatch(length -> length == null || length <= 0)) {
      throw new IllegalArgumentException("子区间长度必须为正数");
    }
    List<Set<RailFootprintCell>> frozen = new ArrayList<>(cells.size());
    for (Set<RailFootprintCell> segment : cells) {
      frozen.add(java.util.Collections.unmodifiableSet(new TreeSet<>(segment)));
    }
    cells = List.copyOf(frozen);
  }

  /** 从 {@code from} 一端起依次经过的全部节点：两端节点加中间的闭塞点。 */
  public List<NodeId> nodeSequence(NodeId to) {
    Objects.requireNonNull(to, "to");
    List<NodeId> sequence = new ArrayList<>(anchors.size() + 2);
    sequence.add(from);
    anchors.forEach(anchor -> sequence.add(anchor.nodeId()));
    sequence.add(to);
    return List.copyOf(sequence);
  }
}
