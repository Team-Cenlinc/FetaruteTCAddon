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
 */
record InspectionPoint(Kind kind, int car, boolean left, InspectorWorld.Spot spot) {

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

  /** 车钩的中心比车厢实体位置高出多少格。 */
  private static final double COUPLER_HEIGHT = 0.9;

  /**
   * 整列车的点池：车厢两侧分开算，这样敲完必须绕车。每节两台转向架 × 左右、车下设备 × 左右，相邻两节之间的车钩 × 左右。
   *
   * @param train 列车
   * @param sideOffset 检查点离轨道中心线多少格（车体外缘再往外一点）
   */
  static List<InspectionPoint> layout(InspectorWorld.Train train, double sideOffset) {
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
        points.add(
            new InspectionPoint(
                Kind.BOGIE, i, left, shifted(car.frontWheel(), sx, sz, LOW_HEIGHT)));
        points.add(
            new InspectionPoint(
                Kind.UNDERFRAME, i, left, shifted(car.center(), sx, sz, LOW_HEIGHT)));
        points.add(
            new InspectionPoint(Kind.BOGIE, i, left, shifted(car.rearWheel(), sx, sz, LOW_HEIGHT)));
        if (i + 1 < cars.size()) {
          InspectorWorld.Spot middle = middle(car.center(), cars.get(i + 1).center());
          points.add(
              new InspectionPoint(Kind.COUPLER, i, left, shifted(middle, sx, sz, COUPLER_HEIGHT)));
        }
      }
    }
    return List.copyOf(points);
  }

  private static InspectorWorld.Spot shifted(
      InspectorWorld.Spot spot, double dx, double dz, double up) {
    return new InspectorWorld.Spot(spot.world(), spot.x() + dx, spot.y() + up, spot.z() + dz);
  }

  private static InspectorWorld.Spot middle(InspectorWorld.Spot a, InspectorWorld.Spot b) {
    return new InspectorWorld.Spot(
        a.world(), (a.x() + b.x()) / 2.0, (a.y() + b.y()) / 2.0, (a.z() + b.z()) / 2.0);
  }
}
