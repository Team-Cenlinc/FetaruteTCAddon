package org.fetarute.fetaruteTCAddon.dispatcher.runtime.autoblock;

import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailPathFootprintRasterizer;

/**
 * 沿轨道到自动闭塞点还有多远：量到锚点方块的入口，停车控车靠它在红色闭塞点前停住。
 *
 * <p>锚点方块在路径上的里程包络与 {@link AutoBlockCrossing} 相同。{@link AutoBlockCrossingDetector}
 * 要车头越过包络的出口才判越点（沿里程增大方向是最后一个出口，反向是第一个出口），这里量的是包络的入口（沿里程增大方向取第一个入口，反向取最后一个入口）。
 * 入口到越点线的余量由实际路径决定，擦过方块角时可能接近零。量不出时的坐标估算以方块最小角为准，反向行驶时可能靠近出口。
 *
 * <p>已过入口、还没越过出口的一段（车头在锚点方块里）按 0 算：已到停车点，但检测器还没判越过，不推进节点。越过出口以后同样为 0。
 *
 * <p>位置在路径上不能唯一定位、路径不经过锚点方块、或行进方向与所在线段垂直分不出走向时量不出，调用方退回原来的估算，不猜。
 */
public final class AutoBlockApproach {

  /** 行进方向与线段方向夹角的余弦小于这个值时分不出走向。 */
  private static final double MIN_DIRECTION_COSINE = 1.0e-6;

  private AutoBlockApproach() {}

  /**
   * 从 {@code position} 沿 {@code motion} 方向、沿路径走到锚点方块入口的距离。
   *
   * @param path 所在轨道段的路径
   * @param rail 路径相对坐标的世界原点（这段轨道的轨道方块）
   * @param position 现在的位置（世界坐标）
   * @param motion 行进方向（世界坐标系，长度不限）
   * @param anchorBlock 自动闭塞点的锚点方块
   * @return 沿路径到锚点方块入口的距离（格）；已过入口（含在锚点方块里、已越过、锚点在身后）为 0；量不出为空
   */
  public static OptionalDouble toAnchorEntry(
      RailPath path, RailBlockPos rail, Vector position, Vector motion, RailBlockPos anchorBlock) {
    Objects.requireNonNull(path, "path");
    Objects.requireNonNull(rail, "rail");
    Objects.requireNonNull(anchorBlock, "anchorBlock");
    if (position == null
        || motion == null
        || !Double.isFinite(path.getTotalDistance())
        || path.getTotalDistance() <= 0.0) {
      return OptionalDouble.empty();
    }
    // 与 AutoBlockCrossing.locate 同一投影规则；这里还要线段序号定走向
    Vector relative = position.clone().subtract(new Vector(rail.x(), rail.y(), rail.z()));
    Optional<RailPathFootprintRasterizer.PathLocation> location =
        RailPathFootprintRasterizer.locate(path, relative);
    Optional<AutoBlockCrossing.AnchorRange> range =
        AutoBlockCrossing.range(path, rail, anchorBlock);
    if (location.isEmpty() || range.isEmpty()) {
      return OptionalDouble.empty();
    }
    RailPath.Segment[] segments = path.getSegments();
    int index = location.get().segmentIndex();
    if (index < 0 || index >= segments.length) {
      return OptionalDouble.empty();
    }
    double direction = direction(segments[index], motion);
    if (Double.isNaN(direction)) {
      return OptionalDouble.empty();
    }
    double here = location.get().distanceFromStart();
    AutoBlockCrossing.AnchorRange anchor = range.get();
    // 量到入口而不是检测器的出口：停车目标要在越点判定线之前（见类说明）
    return OptionalDouble.of(
        direction > 0.0
            ? Math.max(0.0, anchor.first() - here)
            : Math.max(0.0, here - anchor.last()));
  }

  /**
   * @return 沿里程增大方向走为正、反向为负；分不出时为 {@code NaN}
   */
  private static double direction(RailPath.Segment segment, Vector motion) {
    double length = motion.length();
    if (!(length > 0.0) || !Double.isFinite(length) || segment.mot == null) {
      return Double.NaN;
    }
    double cosine =
        (segment.mot.getX() * motion.getX()
                + segment.mot.getY() * motion.getY()
                + segment.mot.getZ() * motion.getZ())
            / length;
    if (!Double.isFinite(cosine) || Math.abs(cosine) < MIN_DIRECTION_COSINE) {
      return Double.NaN;
    }
    return cosine;
  }
}
