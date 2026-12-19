package org.fetarute.fetaruteTCAddon.coupler;

import com.bergerkiller.bukkit.common.bases.IntVector3;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import com.bergerkiller.bukkit.tc.controller.components.RailState;
import com.bergerkiller.bukkit.tc.controller.components.RailTrackerMember;
import com.bergerkiller.bukkit.tc.controller.components.WheelTrackerMember;
import com.bergerkiller.bukkit.tc.utils.BlockIterator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.TrainCartsAutoBlockTrackProbe;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;

/**
 * 车厢与走行点在 TCC 轨道上实际压着的方块。
 *
 * <p>TrainCarts 的轨道方块在 TCC 上整段挂在节点自己的轨道方块上：一段从前一条连接的中点延伸到后一条连接的中点，不代表车厢或走行点在哪。调度图里 TCC
 * 区间的足迹按轨道路径实际经过的方块记，所以 TCC 上按实际位置取方块去对。普通轨道不走这里，照旧按轨道方块。只在服务器主线程使用。
 */
final class CarCells {

  /** 两点相距不到这么多格时当作同一点。 */
  private static final double SAME_POINT_BLOCKS = 1.0e-6;

  private CarCells() {}

  /** 这段轨道是不是 TCC 轨道；读不出时为否。 */
  static boolean onTcc(RailState state) {
    try {
      return state != null && TrainCartsAutoBlockTrackProbe.isTcc(state.railPiece());
    } catch (RuntimeException | LinkageError ex) {
      return false;
    }
  }

  /** 车厢是不是在 TCC 轨道上；读不出时为否。 */
  static boolean onTcc(MinecartMember<?> member) {
    try {
      RailTrackerMember tracker = member == null ? null : member.getRailTracker();
      return tracker != null && onTcc(tracker.getState());
    } catch (RuntimeException | LinkageError ex) {
      return false;
    }
  }

  /** 坐标所在的方块（向下取整）。纯计算。 */
  static RailFootprintCell cellAt(Vector at) {
    return new RailFootprintCell(
        (int) Math.floor(at.getX()), (int) Math.floor(at.getY()), (int) Math.floor(at.getZ()));
  }

  /** 把 {@code from} 到 {@code to} 这段直线经过的方块（含两头所在的方块）记进 {@code cells}；坐标不是有限数时什么也不记。纯计算。 */
  static void addSegment(Set<RailFootprintCell> cells, Vector from, Vector to) {
    if (!finite(from) || !finite(to)) {
      return;
    }
    cells.add(cellAt(from));
    cells.add(cellAt(to));
    Vector delta = to.clone().subtract(from);
    double length = delta.length();
    if (!(length > SAME_POINT_BLOCKS)) {
      return;
    }
    delta.multiply(1.0 / length);
    // 与调度图足迹同一套逐线段方块遍历（RailPathFootprintRasterizer），斜穿方块角的那一格也算上
    BlockIterator iterator =
        new BlockIterator(
            from.getX(),
            from.getY(),
            from.getZ(),
            delta.getX(),
            delta.getY(),
            delta.getZ(),
            length);
    while (iterator.next()) {
      IntVector3 block = iterator.block();
      cells.add(new RailFootprintCell(block.x, block.y, block.z));
    }
  }

  /** TCC 上车厢中心所在的方块；普通轨道或读不出时为空。 */
  static Set<RailFootprintCell> centerOnTcc(MinecartMember<?> member) {
    if (!onTcc(member)) {
      return Set.of();
    }
    Optional<Vector> center = CarEnds.center(member);
    if (center.isEmpty() || !finite(center.get())) {
      return Set.of();
    }
    return Set.of(cellAt(center.get()));
  }

  /** TCC 上车身沿车长压着的方块（{@link #body(Vector, Vector, double, List)}）；普通轨道或读不出中心、朝向时为空。 */
  static Set<RailFootprintCell> bodyOnTcc(MinecartMember<?> member) {
    if (!onTcc(member)) {
      return Set.of();
    }
    Optional<Vector> center = CarEnds.center(member);
    Optional<Vector> forward = CarEnds.forward(member);
    if (center.isEmpty() || forward.isEmpty()) {
      return Set.of();
    }
    return body(center.get(), forward.get(), CarEnds.halfLength(member), wheels(member));
  }

  /** 车厢两个轮对的位置（在轨道上）；读不出的略过。 */
  private static List<Vector> wheels(MinecartMember<?> member) {
    List<Vector> out = new ArrayList<>(2);
    try {
      WheelTrackerMember wheels = member.getWheels();
      if (wheels != null) {
        addWheel(out, wheels.front());
        addWheel(out, wheels.back());
      }
    } catch (RuntimeException | LinkageError ex) {
      // 读不出的轮对略过，只按中心、两端与读出来的轮对
      return out;
    }
    return out;
  }

  private static void addWheel(List<Vector> out, WheelTrackerMember.Wheel wheel) {
    Vector at = wheel == null ? null : wheel.getAbsolutePosition();
    if (finite(at)) {
      out.add(at.clone());
    }
  }

  /**
   * 车身沿车长压着的方块：车厢中心、轮对与两个端部（中心沿朝向各偏半车长）按朝向排好，相邻两点之间连直线取方块。纯计算。
   *
   * <p>弯道上端部不在轨道上，取到的方块会多出几格轨道外的，只会让车身多压几个区间（判挡路时偏保守）。
   *
   * @param center 车厢中心
   * @param forward 车厢朝向
   * @param halfLength 半车长（格）
   * @param wheels 轮对的位置，可为空表
   * @return 坐标不是有限数时为空
   */
  static Set<RailFootprintCell> body(
      Vector center, Vector forward, double halfLength, List<Vector> wheels) {
    if (!finite(center)
        || !finite(forward)
        || !(forward.lengthSquared() > 0.0)
        || !Double.isFinite(halfLength)) {
      return Set.of();
    }
    Vector unit = forward.clone().normalize();
    double half = Math.max(0.0, halfLength);
    List<Vector> points = new ArrayList<>();
    points.add(center.clone());
    points.add(center.clone().add(unit.clone().multiply(half)));
    points.add(center.clone().subtract(unit.clone().multiply(half)));
    for (Vector wheel : wheels) {
      if (wheel != null && finite(wheel)) {
        points.add(wheel.clone());
      }
    }
    points.sort(Comparator.comparingDouble(point -> point.clone().subtract(center).dot(unit)));
    Set<RailFootprintCell> cells = new TreeSet<>();
    for (int i = 1; i < points.size(); i++) {
      addSegment(cells, points.get(i - 1), points.get(i));
    }
    return cells;
  }

  /**
   * 车厢压着的区间。纯计算。
   *
   * @param edgesForCell 方块 → 足迹覆盖它的区间
   * @param rail 车厢所在的轨道方块
   * @param actual TCC 上车厢实际压着的方块；普通轨道为空
   * @return 按实际压着的方块查到的区间；普通轨道，或实际压着的方块一个区间也查不到（足迹与实际位置差了一格之类）时，照旧按轨道方块查
   */
  static Set<EdgeId> edgesUnder(
      Function<RailFootprintCell, Set<EdgeId>> edgesForCell,
      RailFootprintCell rail,
      Set<RailFootprintCell> actual) {
    Set<EdgeId> edges = new HashSet<>();
    for (RailFootprintCell cell : actual) {
      edges.addAll(edgesForCell.apply(cell));
    }
    if (!edges.isEmpty()) {
      return Set.copyOf(edges);
    }
    return edgesForCell.apply(rail);
  }

  /**
   * 碰到的车压着的区间。纯计算。
   *
   * <p>车身每一格都查得到区间时只用车身的结果；有一格查不到（那段区间可能没进足迹索引，或车端直线外推离开了轨道），就再并上按轨道方块查到的，
   * 宁可多算挡路，不把压在没进索引的进路上的车放过去。
   *
   * @param body TCC 上车身压着的方块；普通轨道为空，照旧按轨道方块查
   */
  static Set<EdgeId> edgesUnderBody(
      Function<RailFootprintCell, Set<EdgeId>> edgesForCell,
      RailFootprintCell rail,
      Set<RailFootprintCell> body) {
    if (body.isEmpty()) {
      return edgesForCell.apply(rail);
    }
    Set<EdgeId> edges = new HashSet<>();
    boolean everyCellKnown = true;
    for (RailFootprintCell cell : body) {
      Set<EdgeId> at = edgesForCell.apply(cell);
      if (at.isEmpty()) {
        everyCellKnown = false;
      } else {
        edges.addAll(at);
      }
    }
    if (!everyCellKnown) {
      edges.addAll(edgesForCell.apply(rail));
    }
    return Set.copyOf(edges);
  }

  private static boolean finite(Vector at) {
    return at != null
        && Double.isFinite(at.getX())
        && Double.isFinite(at.getY())
        && Double.isFinite(at.getZ());
  }
}
