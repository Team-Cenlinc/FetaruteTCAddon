package org.fetarute.fetaruteTCAddon.dispatcher.eta.model;

import java.util.Objects;
import org.fetarute.fetaruteTCAddon.dispatcher.eta.EtaConfidence;

/**
 * 进站（Arriving/Approaching）判定。
 *
 * <p>你们约定：Approaching=Arriving。
 *
 * <p>MVP 规则：
 *
 * <ul>
 *   <li>remainingEdgeCount <= 2 且剩余不超过 {@value #ARRIVING_MAX_BLOCKS} 格视为
 *       arriving：一条区间可能很长，只数区间数，车刚出站就会报即将到站
 *   <li>若被 hardStop 阻塞则否决 arriving
 * </ul>
 */
public final class ArrivingClassifier {

  /** 离目标站超过这个距离不算进站。 */
  static final double ARRIVING_MAX_BLOCKS = 128.0;

  public record Arriving(boolean arriving, EtaConfidence confidence) {
    public Arriving {
      Objects.requireNonNull(confidence, "confidence");
    }
  }

  /**
   * @param remainingEdgeCount 到目标站还剩几条区间
   * @param remainingBlocks 到目标站还剩多少格
   * @param blockedByHardStop 被停车信号挡着
   */
  public Arriving classify(
      int remainingEdgeCount, double remainingBlocks, boolean blockedByHardStop) {
    if (blockedByHardStop) {
      return new Arriving(false, EtaConfidence.MED);
    }
    if (remainingEdgeCount <= 0) {
      return new Arriving(true, EtaConfidence.HIGH);
    }
    if (remainingEdgeCount <= 2 && remainingBlocks <= ARRIVING_MAX_BLOCKS) {
      return new Arriving(true, EtaConfidence.HIGH);
    }
    return new Arriving(false, EtaConfidence.MED);
  }
}
