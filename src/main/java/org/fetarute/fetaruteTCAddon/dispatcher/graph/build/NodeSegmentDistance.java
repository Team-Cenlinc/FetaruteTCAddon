package org.fetarute.fetaruteTCAddon.dispatcher.graph.build;

import com.bergerkiller.bukkit.tc.controller.components.RailPath;

/**
 * 轨道段内两个位置沿路径的距离。
 *
 * <p>TCC 节点默认落在所属轨道方块内，取路径上离方块中心最近的点作为节点位置。节点改过轨道方块时误差不超过半条连接。
 */
final class NodeSegmentDistance {

  private static final double CENTER = 0.5;

  private NodeSegmentDistance() {}

  /**
   * @param path 轨道段路径，点相对轨道方块原点
   * @param x 位置相对轨道方块原点的坐标，{@code y}、{@code z} 同
   * @return 沿路径到节点的距离；路径没有线段时为 0
   */
  static double toRailBlockCenter(RailPath path, double x, double y, double z) {
    RailPath.Point[] points = path.getPoints();
    if (points.length < 2) {
      return 0.0;
    }
    return Math.abs(mileage(points, x, y, z) - mileage(points, CENTER, CENTER, CENTER));
  }

  /** 路径上离给定位置最近的点，从路径起点量起的里程。 */
  private static double mileage(RailPath.Point[] points, double x, double y, double z) {
    double travelled = 0.0;
    double best = 0.0;
    double bestSquared = Double.MAX_VALUE;
    for (int index = 0; index + 1 < points.length; index++) {
      RailPath.Point from = points[index];
      RailPath.Point to = points[index + 1];
      double dx = to.x - from.x;
      double dy = to.y - from.y;
      double dz = to.z - from.z;
      double lengthSquared = dx * dx + dy * dy + dz * dz;
      double theta =
          lengthSquared <= 0.0
              ? 0.0
              : Math.clamp(
                  ((x - from.x) * dx + (y - from.y) * dy + (z - from.z) * dz) / lengthSquared,
                  0.0,
                  1.0);
      double ox = from.x + dx * theta - x;
      double oy = from.y + dy * theta - y;
      double oz = from.z + dz * theta - z;
      double squared = ox * ox + oy * oy + oz * oz;
      double length = Math.sqrt(lengthSquared);
      if (squared < bestSquared) {
        bestSquared = squared;
        best = travelled + length * theta;
      }
      travelled += length;
    }
    return best;
  }
}
