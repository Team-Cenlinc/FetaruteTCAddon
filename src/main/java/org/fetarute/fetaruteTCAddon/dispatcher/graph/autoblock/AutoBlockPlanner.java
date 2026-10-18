package org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 在一条区间里挑自动闭塞点的位置（纯计算）。
 *
 * <p>输入是一次行走依次经过的轨道段：每段的起点距离与能否放点。区间长度超过间隔才切，切成 ⌈长度/间隔⌉ 段，目标位置等分区间；
 * 每个目标在它前后半个间隔内找最近的合格段，把位置收进段内（离段两端至少 {@link #PIECE_MARGIN_BLOCKS} 格）。相邻闭塞点之间、 闭塞点与区间两端之间至少隔 {@link
 * AutoBlockSettings#minGapBlocks()}；找不到合格位置的目标直接放弃，宁可少切。
 */
public final class AutoBlockPlanner {

  /** 闭塞点离所在轨道段两端的最小距离（格）：段边界上的点按方块反查时会落到相邻段。 */
  public static final double PIECE_MARGIN_BLOCKS = 0.5;

  private AutoBlockPlanner() {}

  /**
   * 一段轨道。
   *
   * @param entryDistance 行走进入该段时的累计长度
   * @param exitDistance 离开该段时的累计长度（最后一段取区间长度）
   * @param eligible 能否在段内放闭塞点
   */
  public record Piece(double entryDistance, double exitDistance, boolean eligible) {}

  /**
   * 选中的闭塞点。
   *
   * @param pieceIndex 所在轨道段的下标
   * @param distance 离区间起点的距离
   */
  public record Cut(int pieceIndex, double distance) {}

  /**
   * 挑选闭塞点。
   *
   * <p>第一段与最后一段是两端节点自己的轨道，不放点。
   *
   * @param pieces 行走依次经过的轨道段
   * @param length 区间长度
   * @param settings 间隔配置；关闭时不切
   * @return 按距离递增的闭塞点；不需要或切不了时为空
   */
  public static List<Cut> plan(List<Piece> pieces, double length, AutoBlockSettings settings) {
    Objects.requireNonNull(pieces, "pieces");
    Objects.requireNonNull(settings, "settings");
    int spacing = settings.spacingBlocks();
    if (!settings.enabled() || !(length > spacing) || pieces.size() < 3) {
      return List.of();
    }
    int segments = (int) Math.ceil(length / spacing);
    double step = length / segments;
    double minGap = settings.minGapBlocks();
    double halfWindow = spacing / 2.0;
    List<Cut> cuts = new ArrayList<>();
    // 一段轨道只放一个点：两个点同在一段时，两头不相邻的子区间会共享这一段的足迹，凭空多出联锁冲突区。
    java.util.Set<Integer> usedPieces = new java.util.HashSet<>();
    double previous = 0.0;
    for (int index = 1; index < segments; index++) {
      double target = index * step;
      double low = Math.max(previous + minGap, target - halfWindow);
      double high = Math.min(length - minGap, target + halfWindow);
      Cut best = null;
      double bestOffset = Double.MAX_VALUE;
      for (int pieceIndex = 1; pieceIndex < pieces.size() - 1; pieceIndex++) {
        Piece piece = pieces.get(pieceIndex);
        if (!piece.eligible() || usedPieces.contains(pieceIndex)) {
          continue;
        }
        double from = Math.max(low, piece.entryDistance() + PIECE_MARGIN_BLOCKS);
        double to = Math.min(high, piece.exitDistance() - PIECE_MARGIN_BLOCKS);
        if (from > to) {
          continue;
        }
        double position = Math.min(Math.max(target, from), to);
        double offset = Math.abs(position - target);
        if (offset < bestOffset) {
          bestOffset = offset;
          best = new Cut(pieceIndex, position);
        }
      }
      if (best != null) {
        cuts.add(best);
        usedPieces.add(best.pieceIndex());
        previous = best.distance();
      }
    }
    return List.copyOf(cuts);
  }

  /**
   * 把闭塞点位置换成各子区间的整数长度。
   *
   * <p>按累计位置取整再相减，不会因为逐段取整让总长漂移：只要相邻位置（含两端）取整后至少相差 1 格，总和就等于区间长度。 {@link #plan} 的最小间距远大于 1
   * 格，满足这个前提；不满足时每段仍至少记 1 格，总和会略大于区间长度。
   *
   * @param distances 按递增排列的闭塞点位置
   * @param lengthBlocks 区间长度
   * @return 子区间长度，个数比闭塞点多一个
   */
  public static List<Integer> segmentLengths(List<Double> distances, int lengthBlocks) {
    Objects.requireNonNull(distances, "distances");
    List<Integer> lengths = new ArrayList<>(distances.size() + 1);
    long previous = 0L;
    for (double distance : distances) {
      long rounded = Math.round(distance);
      lengths.add((int) Math.max(1L, rounded - previous));
      previous = rounded;
    }
    lengths.add((int) Math.max(1L, lengthBlocks - previous));
    return List.copyOf(lengths);
  }
}
