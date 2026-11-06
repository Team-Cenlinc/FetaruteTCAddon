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
 *   <li>remainingEdgeCount <= 2 且车头离站牌不超过 {@value #ARRIVING_MAX_BLOCKS} 格视为
 *       arriving，两个条件取晚的：一般线路进站前有节点，区间数说了算；一条区间很长时，只数区间数车刚出站就会报即将到站
 *   <li>若被 hardStop 阻塞则否决 arriving
 * </ul>
 */
public final class ArrivingClassifier {

  /** 车头离站牌超过这个距离不算进站。 */
  static final double ARRIVING_MAX_BLOCKS = 128.0;

  public record Arriving(boolean arriving, EtaConfidence confidence) {
    public Arriving {
      Objects.requireNonNull(confidence, "confidence");
    }
  }

  /**
   * @param remainingEdgeCount 到目标站还剩几条区间
   * @param remainingBlocks 车中心到站牌还剩多少格：列车按车中心对准站牌停车
   * @param trainLengthBlocks 车长；车头比车中心少走半个车长，不知道车长时传 0
   * @param blockedByHardStop 被停车信号挡着
   */
  public Arriving classify(
      int remainingEdgeCount,
      double remainingBlocks,
      double trainLengthBlocks,
      boolean blockedByHardStop) {
    if (blockedByHardStop) {
      return new Arriving(false, EtaConfidence.MED);
    }
    if (remainingEdgeCount <= 0) {
      return new Arriving(true, EtaConfidence.HIGH);
    }
    double headRemaining = remainingBlocks - Math.max(0.0, trainLengthBlocks) / 2.0;
    if (remainingEdgeCount <= 2 && headRemaining <= ARRIVING_MAX_BLOCKS) {
      return new Arriving(true, EtaConfidence.HIGH);
    }
    return new Arriving(false, EtaConfidence.MED);
  }
}
