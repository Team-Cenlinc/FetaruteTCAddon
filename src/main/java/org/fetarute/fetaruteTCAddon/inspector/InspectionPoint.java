package org.fetarute.fetaruteTCAddon.inspector;

import java.util.ArrayList;
import java.util.List;

/**
 * 车上的一个检查点。
 *
 * @param kind 位置
 * @param car 第几节车（0 起，从车头数）
 * @param left 在列车前进方向的左侧
 * @param spot 检查点中心
 * @param sideX 从轨道中心线到点的横向偏移 X，供判断玩家是否站在同侧
 * @param sideZ 从轨道中心线到点的横向偏移 Z
 */
record InspectionPoint(
    Kind kind, int car, boolean left, InspectorWorld.Spot spot, double sideX, double sideZ) {

  /** 检查点的位置。 */
  enum Kind {
    /** 转向架。 */
    BOGIE,
    /** 车下设备。 */
    UNDERFRAME,
    /** 车钩处（相邻两节车之间）。 */
    COUPLER
  }

  /** 转向架、车下设备的中心比车厢实体位置高出多少格（实体位置在轨面）。 */
  private static final double LOW_HEIGHT = 0.6;

  private static final double NEAR_REACH = 3.5;
  private static final double SAME_SIDE_REACH = 4.5;

  /** 车钩的中心比车厢实体位置高出多少格。 */
  private static final double COUPLER_HEIGHT = 0.9;

  /**
   * 整列车的点池：车厢两侧分开算，这样敲完必须绕车。每节两台转向架 × 左右、车下设备 × 左右，相邻两节之间的车钩 × 左右。
   *
   * @param train 列车
   * @param settings 车体外侧偏移与客户端点击箱尺寸
   */
  static List<InspectionPoint> layout(InspectorWorld.Train train, InspectorConfig settings) {
    double sideOffset = settings.sideOffsetBlocks();
    List<InspectionPoint> points = new ArrayList<>();
    List<InspectorWorld.Car> cars = train.cars();
    // 左侧 = 前进方向逆时针转 90 度（y 轴向上、z 轴向南时为 (fz, -fx)）
    double leftX = train.forwardZ() * sideOffset;
    double leftZ = -train.forwardX() * sideOffset;
    for (int i = 0; i < cars.size(); i++) {
      InspectorWorld.Car car = cars.get(i);
      for (boolean left : new boolean[] {true, false}) {
        double sx = left ? leftX : -leftX;
        double sz = left ? leftZ : -leftZ;
        points.add(at(Kind.BOGIE, i, left, car.frontWheel(), sx, sz, LOW_HEIGHT));
        points.add(at(Kind.UNDERFRAME, i, left, car.center(), sx, sz, LOW_HEIGHT));
        points.add(at(Kind.BOGIE, i, left, car.rearWheel(), sx, sz, LOW_HEIGHT));
        if (i + 1 < cars.size()) {
          InspectorWorld.Spot middle = middle(car.center(), cars.get(i + 1).center());
          points.add(at(Kind.COUPLER, i, left, middle, sx, sz, COUPLER_HEIGHT));
        }
      }
    }
    // 同一车轮可能回退到车心，偏心转向架也可能贴近相邻车钩。抽题前统一消除相交点，
    // 保留从车头开始的教学顺序，避免出现两个任务共用一个点击区域。
    List<InspectionPoint> distinct = new ArrayList<>();
    for (InspectionPoint point : points) {
      if (separated(point.spot(), distinct, settings)) {
        distinct.add(point);
      }
    }
    return List.copyOf(distinct);
  }

  /** 只有同侧的明确命中可以从走道多够一格。横向偏移与玩家到轨道中心线的向量同向，才算同侧。 */
  boolean reachableFrom(InspectorWorld.Spot eye, InspectorConfig settings) {
    double lateral = (eye.x() - spot.x() + sideX) * sideX + (eye.z() - spot.z() + sideZ) * sideZ;
    return withinReach(eye, spot, settings, lateral > 0.0 ? SAME_SIDE_REACH : NEAR_REACH);
  }

  /**
   * 眼睛到客户端 Interaction 点击箱最近表面的距离。车底点低于视线，按中心算会拒绝已够到箱体的点击。 与 {@code InspectionMarks#show}
   * 一致，中心上下各半高，水平两个方向各半宽。
   */
  static boolean withinReach(
      InspectorWorld.Spot eye, InspectorWorld.Spot center, InspectorConfig settings) {
    return withinReach(eye, center, settings, NEAR_REACH);
  }

  private static boolean withinReach(
      InspectorWorld.Spot eye, InspectorWorld.Spot center, InspectorConfig settings, double reach) {
    if (!eye.world().equals(center.world())) {
      return false;
    }
    double halfWidth = settings.hitboxWidth() / 2.0;
    double dx = Math.max(0.0, Math.abs(eye.x() - center.x()) - halfWidth);
    double dy = Math.max(0.0, Math.abs(eye.y() - center.y()) - settings.hitboxHeight() / 2.0);
    double dz = Math.max(0.0, Math.abs(eye.z() - center.z()) - halfWidth);
    return dx * dx + dy * dy + dz * dz <= reach * reach;
  }

  /** Interaction 是轴对齐的方柱，斜轨也按世界坐标比较。最小间距半格，给发光方块留出轮廓。 */
  private static boolean separated(
      InspectorWorld.Spot spot, List<InspectionPoint> placed, InspectorConfig settings) {
    double width = Math.max(0.5, settings.hitboxWidth());
    double height = Math.max(0.5, settings.hitboxHeight());
    for (InspectionPoint point : placed) {
      InspectorWorld.Spot other = point.spot();
      if (Math.abs(spot.x() - other.x()) <= width
          && Math.abs(spot.z() - other.z()) <= width
          && Math.abs(spot.y() - other.y()) <= height) {
        return false;
      }
    }
    return true;
  }

  private static InspectionPoint at(
      Kind kind, int car, boolean left, InspectorWorld.Spot spot, double dx, double dz, double up) {
    return new InspectionPoint(
        kind,
        car,
        left,
        new InspectorWorld.Spot(spot.world(), spot.x() + dx, spot.y() + up, spot.z() + dz),
        dx,
        dz);
  }

  private static InspectorWorld.Spot middle(InspectorWorld.Spot a, InspectorWorld.Spot b) {
    return new InspectorWorld.Spot(
        a.world(), (a.x() + b.x()) / 2.0, (a.y() + b.y()) / 2.0, (a.z() + b.z()) / 2.0);
  }
}
