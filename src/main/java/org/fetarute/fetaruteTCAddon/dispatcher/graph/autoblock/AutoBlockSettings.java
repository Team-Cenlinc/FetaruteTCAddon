package org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock;

/**
 * 自动闭塞点的建图配置（{@code graph.auto-block}）。
 *
 * @param enabled 是否在长 TCC 区间里自动生成闭塞点
 * @param spacingBlocks 目标间隔（格）：区间长度超过它才切，切出的各段尽量等长
 */
public record AutoBlockSettings(boolean enabled, int spacingBlocks) {

  /** 默认间隔：放了区间点的线路，区间一般都比它短，开启后只切没放区间点的长区间。 */
  public static final int DEFAULT_SPACING_BLOCKS = 128;

  /** 间隔下限：再短的闭塞分区比列车还短，只会增加节点数。 */
  public static final int MIN_SPACING_BLOCKS = 32;

  public AutoBlockSettings {
    if (spacingBlocks < MIN_SPACING_BLOCKS) {
      throw new IllegalArgumentException("spacingBlocks 不能小于 " + MIN_SPACING_BLOCKS);
    }
  }

  /** 默认配置：开启，间隔 {@link #DEFAULT_SPACING_BLOCKS} 格。 */
  public static AutoBlockSettings defaults() {
    return new AutoBlockSettings(true, DEFAULT_SPACING_BLOCKS);
  }

  /** 关闭自动闭塞点（单测、增补等不切区间的场景）。 */
  public static AutoBlockSettings disabled() {
    return new AutoBlockSettings(false, DEFAULT_SPACING_BLOCKS);
  }

  /** 相邻闭塞点之间、闭塞点与区间两端之间的最小距离（格）：间隔的四分之一。 */
  public double minGapBlocks() {
    return spacingBlocks / 4.0;
  }
}
