package org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

/**
 * 在一条区间里挑自动闭塞点的位置（纯计算）。
 *
 * <p>输入是一次行走依次经过的轨道段：每段的起点距离与能否放点。区间长度超过间隔才切，切成 ⌈长度/间隔⌉ 段，目标位置等分区间；
 * 每个目标在它前后半个间隔内找合格段，把位置收进段内（离段两端至少 {@link #PIECE_MARGIN_BLOCKS} 格）。相邻闭塞点之间、 闭塞点与区间两端之间至少隔 {@link
 * AutoBlockSettings#minGapBlocks()}。
 *
 * <p>位置交给 {@link AnchorCheck} 核对现场（锚点方块能否反查回这一段）。离目标最近的位置不行，就按离目标由近到远逐格换位置、换段再试；
 * 窗口里都不行才放弃这个目标，宁可少切，并记下原因。
 */
public final class AutoBlockPlanner {

  /** 闭塞点离所在轨道段两端的最小距离（格）：段边界上的点按方块反查时会落到相邻段。 */
  public static final double PIECE_MARGIN_BLOCKS = 0.5;

  /** TC 换段时沿运动方向前移一个浮点刻度，给一格轨段两侧余量相交的判定留出坐标尾差。 */
  private static final double PIECE_LENGTH_EPSILON = 1.0e-8;

  /** 换位置重试的步长（格）：锚点按方块记，挪一格就换一个方块。 */
  static final double RETRY_STEP_BLOCKS = 1.0;

  private AutoBlockPlanner() {}

  /**
   * 一段轨道。
   *
   * @param entryDistance 行走进入该段时的累计长度
   * @param exitDistance 离开该段时的累计长度（最后一段取区间长度）
   * @param blocker 不能在段内放点的原因；能放时为空
   */
  public record Piece(
      double entryDistance, double exitDistance, Optional<AutoBlockShortfall.Reason> blocker) {

    public Piece {
      Objects.requireNonNull(blocker, "blocker");
    }

    /** TC 在轨段交界略微前移。普通平轨按一格定中心，弯道、坡道和残段不能据此放点。 */
    public static Piece regular(double entry, double exit) {
      return Math.abs(exit - entry - 1.0) < 1.0e-4
          ? new Piece(entry, entry + 1.0, Optional.empty())
          : new Piece(entry, exit, Optional.of(AutoBlockShortfall.Reason.UNSUPPORTED));
    }

    /** 只给本包测试用：不能放点的段一律按带牌子计，汇报原因不准，正式代码要写明原因。 */
    Piece(double entryDistance, double exitDistance, boolean eligible) {
      this(
          entryDistance,
          exitDistance,
          eligible ? Optional.empty() : Optional.of(AutoBlockShortfall.Reason.SIGNED));
    }

    /** 能否在段内放点。 */
    public boolean eligible() {
      return blocker.isEmpty();
    }
  }

  /**
   * 选中的闭塞点。
   *
   * @param pieceIndex 所在轨道段的下标
   * @param distance 离区间起点的距离
   */
  public record Cut(int pieceIndex, double distance) {}

  /** 核对一个候选位置在现场能不能放点。 */
  @FunctionalInterface
  public interface AnchorCheck {

    /** 不核对，位置都算能放。 */
    AnchorCheck ACCEPT_ALL = (pieceIndex, distance) -> Optional.empty();

    /**
     * @param pieceIndex 位置所在轨道段的下标
     * @param distance 离区间起点的距离
     * @return 不能放的原因；能放时为空
     */
    Optional<AutoBlockShortfall.Reason> reject(int pieceIndex, double distance);
  }

  /**
   * 规划结果。
   *
   * @param cuts 按距离递增的闭塞点
   * @param wanted 按间隔应切的个数；不需要切时为 0
   * @param reasons 没切成的目标的原因；切够了为空
   * @param firstMissedPiece 第一个没切成的目标所在的轨道段下标
   */
  public record Plan(
      List<Cut> cuts,
      int wanted,
      Set<AutoBlockShortfall.Reason> reasons,
      OptionalInt firstMissedPiece) {

    static final Plan NONE = new Plan(List.of(), 0, Set.of(), OptionalInt.empty());

    public Plan {
      cuts = List.copyOf(cuts);
      // 顺序不在这里保留：汇报时由 AutoBlockShortfall 按枚举顺序排。
      reasons = Set.copyOf(reasons);
      Objects.requireNonNull(firstMissedPiece, "firstMissedPiece");
    }

    /** 少切了。 */
    public boolean shortfall() {
      return cuts.size() < wanted;
    }
  }

  /**
   * 挑选闭塞点，不核对现场；只给本包测试用。
   *
   * @see #plan(List, double, AutoBlockSettings, AnchorCheck)
   */
  static List<Cut> plan(List<Piece> pieces, double length, AutoBlockSettings settings) {
    return plan(pieces, length, settings, AnchorCheck.ACCEPT_ALL).cuts();
  }

  /**
   * 挑选闭塞点。
   *
   * <p>第一段与最后一段是两端节点自己的轨道，不放点。
   *
   * @param pieces 行走依次经过的轨道段
   * @param length 区间长度
   * @param settings 间隔配置；关闭时不切
   * @param check 核对候选位置
   * @return 切分结果与少切的原因
   */
  public static Plan plan(
      List<Piece> pieces, double length, AutoBlockSettings settings, AnchorCheck check) {
    Objects.requireNonNull(pieces, "pieces");
    Objects.requireNonNull(settings, "settings");
    Objects.requireNonNull(check, "check");
    int spacing = settings.spacingBlocks();
    if (!settings.enabled() || !(length > spacing) || pieces.isEmpty()) {
      return Plan.NONE;
    }
    int segments = (int) Math.ceil(length / spacing);
    double step = length / segments;
    if (pieces.size() < 3) {
      return new Plan(
          List.of(),
          segments - 1,
          EnumSet.of(AutoBlockShortfall.Reason.NO_INTERIOR_TRACK),
          OptionalInt.of(pieceAt(pieces, step)));
    }
    double minGap = settings.minGapBlocks();
    double halfWindow = spacing / 2.0;
    List<Cut> cuts = new ArrayList<>();
    Set<AutoBlockShortfall.Reason> reasons = EnumSet.noneOf(AutoBlockShortfall.Reason.class);
    OptionalInt firstMissed = OptionalInt.empty();
    // 一段轨道只放一个点：两个点同在一段时，两头不相邻的子区间会共享这一段的足迹，凭空多出联锁冲突区。
    java.util.Set<Integer> usedPieces = new java.util.HashSet<>();
    double previous = 0.0;
    for (int index = 1; index < segments; index++) {
      double target = index * step;
      double low = Math.max(previous + minGap, target - halfWindow);
      double high = Math.min(length - minGap, target + halfWindow);
      Set<AutoBlockShortfall.Reason> blocked = EnumSet.noneOf(AutoBlockShortfall.Reason.class);
      Cut chosen = null;
      for (Cut candidate : candidates(pieces, usedPieces, target, low, high, blocked)) {
        Optional<AutoBlockShortfall.Reason> rejected =
            check.reject(candidate.pieceIndex(), candidate.distance());
        if (rejected.isEmpty()) {
          chosen = candidate;
          break;
        }
        blocked.add(rejected.get());
      }
      if (chosen == null) {
        // 窗口里一个段都没碰到：前一个闭塞点挪远了或离区间末端太近，同样是没有余地。
        reasons.addAll(blocked.isEmpty() ? EnumSet.of(AutoBlockShortfall.Reason.NO_ROOM) : blocked);
        if (firstMissed.isEmpty()) {
          firstMissed = OptionalInt.of(pieceAt(pieces, target));
        }
        continue;
      }
      cuts.add(chosen);
      usedPieces.add(chosen.pieceIndex());
      previous = chosen.distance();
    }
    return new Plan(cuts, segments - 1, reasons, firstMissed);
  }

  /**
   * 一个目标在窗口内的全部候选位置，按离目标由近到远排列（同样近时下标小的段在前）。
   *
   * <p>每个合格段先给离目标最近的位置，再按 {@link #RETRY_STEP_BLOCKS} 逐格铺满段在窗口内的部分。与窗口重叠却给不出位置的段把原因记进 {@code
   * blocked}：不能放点的记它的原因，已放过点或收进段内后没有余地的记 {@link AutoBlockShortfall.Reason#NO_ROOM}。
   */
  private static List<Cut> candidates(
      List<Piece> pieces,
      Set<Integer> usedPieces,
      double target,
      double low,
      double high,
      Set<AutoBlockShortfall.Reason> blocked) {
    List<Cut> candidates = new ArrayList<>();
    if (low > high) {
      return candidates;
    }
    // 轨段按里程连续排列，普通轨一格一段，逐目标只看本窗口。
    int start = 1;
    int end = pieces.size() - 1;
    while (start < end) {
      int mid = (start + end) >>> 1;
      if (pieces.get(mid).exitDistance() <= low) {
        start = mid + 1;
      } else {
        end = mid;
      }
    }
    for (int pieceIndex = start; pieceIndex < pieces.size() - 1; pieceIndex++) {
      Piece piece = pieces.get(pieceIndex);
      if (piece.entryDistance() >= high) {
        break;
      }
      if (!piece.eligible()) {
        blocked.add(piece.blocker().orElseThrow());
        continue;
      }
      double from = piece.entryDistance() + PIECE_MARGIN_BLOCKS;
      double to = piece.exitDistance() - PIECE_MARGIN_BLOCKS;
      if (from > to && from - to <= PIECE_LENGTH_EPSILON) {
        // 只补回被舍入误差挤掉的中点，再按原窗口与最小间距筛选。
        from = (from + to) / 2.0;
        to = from;
      }
      from = Math.max(low, from);
      to = Math.min(high, to);
      if (usedPieces.contains(pieceIndex) || from > to) {
        blocked.add(AutoBlockShortfall.Reason.NO_ROOM);
        continue;
      }
      double nearest = Math.min(Math.max(target, from), to);
      candidates.add(new Cut(pieceIndex, nearest));
      for (double position = from; position <= to; position += RETRY_STEP_BLOCKS) {
        if (Math.abs(position - nearest) >= RETRY_STEP_BLOCKS / 2) {
          candidates.add(new Cut(pieceIndex, position));
        }
      }
    }
    candidates.sort(
        Comparator.comparingDouble((Cut cut) -> Math.abs(cut.distance() - target))
            .thenComparingInt(Cut::pieceIndex));
    return candidates;
  }

  /** 距离落在哪一段；超出末尾时取最后一段。 */
  private static int pieceAt(List<Piece> pieces, double distance) {
    for (int index = 0; index < pieces.size(); index++) {
      if (distance < pieces.get(index).exitDistance()) {
        return index;
      }
    }
    return pieces.size() - 1;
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
