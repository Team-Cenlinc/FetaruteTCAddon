package org.fetarute.fetaruteTCAddon.dispatcher.runtime.autoblock;

import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailPathFootprintRasterizer;

/**
 * 根据同一条真实 RailPath 上的里程判定自动闭塞点越过。
 *
 * <p>数据库只保留锚点方块，无法知道方块内的精确锚点。这里求出整条路径与该方块相交的全部里程范围：正向必须通过最后一个出口，反向必须通过第一个出口。
 * 即使急弯、回头或同一路径多次穿过同一方块，也不会把较早的一次接近当作已经越点。误差只会延迟推进，不会提前释放尾部保护。
 *
 * <p>调用方必须先证明两个样本属于同一轨道方块与同一条路径。不能唯一投影、路径改变或单 tick 沿轨道距离超过上限时均不触发，不能回退为直线位移或最近轨道列表。
 */
public final class AutoBlockCrossing {

  /** 单 tick 沿实际轨道的距离上限；不能用急弯两端的直线距离替代。 */
  public static final double MAX_STEP_BLOCKS = 8.0;

  private AutoBlockCrossing() {}

  /**
   * 判定两个世界坐标样本是否越过锚点的全部可能位置。
   *
   * @param path 两个样本共用的实际路径
   * @param railBlock 路径相对坐标的世界原点
   * @param previous 上一 tick 车头世界坐标
   * @param current 本 tick 车头世界坐标
   * @param anchorBlock 持久化的锚点方块
   * @return 有唯一的路径定位且已通过保守边界时为 true
   */
  public static boolean crossed(
      RailPath path,
      RailBlockPos railBlock,
      Vector previous,
      Vector current,
      RailBlockPos anchorBlock) {
    OptionalDouble from = locate(path, railBlock, previous);
    OptionalDouble to = locate(path, railBlock, current);
    Optional<AnchorRange> range = range(path, railBlock, anchorBlock);
    return from.isPresent()
        && to.isPresent()
        && range.isPresent()
        && crossingDistance(range.orElseThrow(), from.getAsDouble(), to.getAsDouble()).isPresent();
  }

  /** 复用图层的唯一投影规则；坐标不是该路径上的唯一位置时不猜测里程。 */
  static OptionalDouble locate(RailPath path, RailBlockPos railBlock, Vector position) {
    Objects.requireNonNull(path, "path");
    Objects.requireNonNull(railBlock, "railBlock");
    Objects.requireNonNull(position, "position");
    if (!Double.isFinite(path.getTotalDistance()) || path.getTotalDistance() <= 0.0) {
      return OptionalDouble.empty();
    }
    Vector relative =
        position.clone().subtract(new Vector(railBlock.x(), railBlock.y(), railBlock.z()));
    return RailPathFootprintRasterizer.locate(path, relative)
        .map(location -> OptionalDouble.of(location.distanceFromStart()))
        .orElseGet(OptionalDouble::empty);
  }

  /** 锚点方块在路径上的所有可能里程的保守包络，允许中间存在不在该方块内的弯道。 */
  record AnchorRange(double first, double last) {}

  /**
   * 求整条路径与锚点方块相交的最早、最晚里程。
   *
   * <p>逐线段使用三轴区间裁剪，保留闭区间边界，并向外舍入浮点端点；贴面或多次进入同一方块只会扩大包络。没有交点或路径包含非有限坐标时返回空。
   */
  static Optional<AnchorRange> range(
      RailPath path, RailBlockPos railBlock, RailBlockPos anchorBlock) {
    Objects.requireNonNull(path, "path");
    Objects.requireNonNull(railBlock, "railBlock");
    Objects.requireNonNull(anchorBlock, "anchorBlock");
    double first = Double.POSITIVE_INFINITY;
    double last = Double.NEGATIVE_INFINITY;
    double distance = 0.0;
    for (RailPath.Segment segment : path.getSegments()) {
      if (!Double.isFinite(segment.l) || !finite(segment.p0) || !finite(segment.p1)) {
        return Optional.empty();
      }
      double[] interval = {0.0, 1.0};
      if (clip(interval, segment.p0.x, segment.p1.x, (double) anchorBlock.x() - railBlock.x())
          && clip(interval, segment.p0.y, segment.p1.y, (double) anchorBlock.y() - railBlock.y())
          && clip(interval, segment.p0.z, segment.p1.z, (double) anchorBlock.z() - railBlock.z())) {
        first = Math.min(first, Math.max(0.0, Math.nextDown(distance + segment.l * interval[0])));
        last = Math.max(last, Math.nextUp(distance + segment.l * interval[1]));
      }
      distance += segment.l;
      if (!Double.isFinite(distance)) {
        return Optional.empty();
      }
    }
    if (first > last || distance <= 0.0) {
      return Optional.empty();
    }
    return Optional.of(new AnchorRange(first, Math.min(distance, last)));
  }

  /** 沿一个坐标轴把线段参数裁进闭合的单位方块区间，平行贴面时保留整段。 */
  private static boolean clip(double[] interval, double start, double end, double minimum) {
    double lower = Math.nextDown(minimum);
    double upper = Math.nextUp(minimum + 1.0);
    double delta = end - start;
    if (delta == 0.0) {
      return start >= lower && start <= upper;
    }
    double from = (lower - start) / delta;
    double to = (upper - start) / delta;
    interval[0] = Math.max(interval[0], Math.nextDown(Math.min(from, to)));
    interval[1] = Math.min(interval[1], Math.nextUp(Math.max(from, to)));
    return interval[0] <= interval[1];
  }

  private static boolean finite(RailPath.Point point) {
    return Double.isFinite(point.x) && Double.isFinite(point.y) && Double.isFinite(point.z);
  }

  /** 返回从上一样本到保守越点边界的行进距离，供同 tick 多个事件按实际走向排序。 */
  static OptionalDouble crossingDistance(AnchorRange range, double previous, double current) {
    double step = current - previous;
    if (!Double.isFinite(step) || step == 0.0 || Math.abs(step) > MAX_STEP_BLOCKS) {
      return OptionalDouble.empty();
    }
    if (step > 0.0 && previous < range.last && current >= range.last) {
      return OptionalDouble.of(range.last - previous);
    }
    if (step < 0.0 && previous > range.first && current <= range.first) {
      return OptionalDouble.of(previous - range.first);
    }
    return OptionalDouble.empty();
  }
}
