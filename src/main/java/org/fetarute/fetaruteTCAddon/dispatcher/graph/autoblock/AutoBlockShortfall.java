package org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;

/**
 * 一条长区间没能按间隔切够闭塞点：应切几个、切了几个、为什么。
 *
 * <p>只对 TCC 区间记：普通轨道本来就不切。建图结束后汇报给管理员，便于到现场核对是改轨道还是改牌子。
 *
 * @param wanted 按间隔应切的闭塞点个数
 * @param placed 实际切出的个数，少于 {@code wanted}
 * @param reasons 没切成的原因，至少一个
 * @param location 现场核对的位置：第一个没切成的目标所在轨道段的轨道方块，或冲突的闭塞点方块；说不出具体位置时为空
 */
public record AutoBlockShortfall(
    int wanted, int placed, Set<Reason> reasons, Optional<RailBlockPos> location) {

  /** 没切成的原因。 */
  public enum Reason {
    /** 两端节点之间没有别的轨道段：整段都是两端节点自己的轨道。 */
    NO_INTERIOR_TRACK,
    /** 目标附近是普通轨道。 */
    NOT_TCC,
    /** 目标附近的轨道段是道岔。 */
    JUNCTION,
    /** 目标附近的轨道段上有牌子。 */
    SIGNED,
    /** 目标附近的轨道段有动画，或读不出能否放点。 */
    UNSTABLE,
    /** 目标附近能放点的轨道段都已放了点，或离相邻闭塞点、区间两端太近。 */
    NO_ROOM,
    /** 目标附近每个位置的锚点方块按位置都反查不回这一段轨道：可能有平行或交叉轨道穿过同一方块，也可能这个方块查不到轨道、归到了相邻的段，或区块未加载。 */
    ANCHOR_AMBIGUOUS,
    /** 轨道段的路径不够长，走不到目标位置。 */
    PATH_SHORT,
    /** 两个方向走出的中间轨迹不同，按其中一条切会漏掉另一条。 */
    TRACKS_DIFFER,
    /** 有一次行走没取全轨迹。 */
    FOOTPRINT_INCOMPLETE,
    /** 闭塞点与别的区间的闭塞点或已有节点重叠。 */
    ANCHOR_CONFLICT
  }

  public AutoBlockShortfall {
    Objects.requireNonNull(reasons, "reasons");
    Objects.requireNonNull(location, "location");
    if (wanted <= 0 || placed < 0 || placed >= wanted) {
      throw new IllegalArgumentException("应切个数必须为正且多于实际切出的个数");
    }
    if (reasons.isEmpty()) {
      throw new IllegalArgumentException("至少要有一个原因");
    }
    reasons = java.util.Collections.unmodifiableSet(EnumSet.copyOf(reasons));
  }

  /** 加一个原因、改实际个数，其余不变。 */
  public AutoBlockShortfall dropped(Reason reason, int remaining) {
    Objects.requireNonNull(reason, "reason");
    EnumSet<Reason> merged = EnumSet.copyOf(reasons);
    merged.add(reason);
    return new AutoBlockShortfall(wanted, remaining, merged, location);
  }
}
