package org.fetarute.fetaruteTCAddon.dispatcher.runtime.autoblock;

import java.util.Objects;
import org.bukkit.util.Vector;

/**
 * 判定车头这一 tick 是否越过了自动闭塞点（纯计算）。
 *
 * <p>节点表只存锚点所在方块，真实锚点在方块内、离方块中心不超过 √3/2 格。以方块中心为准、沿本 tick 位移方向再往前 {@link #TRIGGER_MARGIN_BLOCKS}
 * 格作为触发面，车头触发时一定已经过了真实锚点：图里的距离从锚点量起，早触发会让尾部保护少算车身， 晚一两格只会偏保守。用本 tick 的实际位移判方向，倒车、往返都按真实走向判断。
 */
public final class AutoBlockCrossing {

  /** 触发面在方块中心前方的距离（格）：大于方块中心到方块内任一点的最远距离。 */
  public static final double TRIGGER_MARGIN_BLOCKS = 1.0;

  /** 单 tick 位移超过它视为传送或重新放置，不判越过。 */
  public static final double MAX_STEP_BLOCKS = 8.0;

  /** 锚点离本 tick 行进线的最大横向距离（格）：远于它说明不在这条行进线上。 */
  public static final double MAX_LATERAL_BLOCKS = 2.0;

  private AutoBlockCrossing() {}

  /**
   * 判定越过。
   *
   * @param previous 上一 tick 车头位置
   * @param current 本 tick 车头位置
   * @param anchorCenter 锚点方块中心
   * @return 本 tick 越过触发面为 true
   */
  public static boolean crossed(Vector previous, Vector current, Vector anchorCenter) {
    Objects.requireNonNull(previous, "previous");
    Objects.requireNonNull(current, "current");
    Objects.requireNonNull(anchorCenter, "anchorCenter");
    Vector step = current.clone().subtract(previous);
    double length = step.length();
    if (!(length > 1.0e-6) || length > MAX_STEP_BLOCKS) {
      return false;
    }
    Vector direction = step.multiply(1.0 / length);
    Vector fromPrevious = anchorCenter.clone().subtract(previous);
    double along = fromPrevious.dot(direction);
    double before = -along;
    double after = length - along;
    if (!(before < TRIGGER_MARGIN_BLOCKS && after >= TRIGGER_MARGIN_BLOCKS)) {
      return false;
    }
    double lateralSquared = fromPrevious.lengthSquared() - along * along;
    return lateralSquared <= MAX_LATERAL_BLOCKS * MAX_LATERAL_BLOCKS;
  }

  /** 锚点方块的中心。 */
  public static Vector center(int x, int y, int z) {
    return new Vector(x + 0.5, y + 0.5, z + 0.5);
  }
}
