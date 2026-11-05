package org.fetarute.fetaruteTCAddon.dispatcher.graph.build;

import com.bergerkiller.bukkit.tc.controller.components.RailPath;

/** 轨道段内两个位置沿路径的距离。 */
final class NodeSegmentDistance {

  private static final double CENTER = 0.5;

  private NodeSegmentDistance() {}

  /**
   * 到路径上离方块中心最近的点：读不到节点坐标时的退路，节点默认落在所属轨道方块内。
   *
   * @see #between
   */
  static double toRailBlockCenter(RailPath path, double x, double y, double z) {
    return between(path, x, y, z, CENTER, CENTER, CENTER);
  }

  /**
   * @param path 轨道段路径，所有坐标都相对轨道方块原点
   * @param x 位置坐标，{@code y}、{@code z} 同
   * @param nodeX 节点坐标，{@code nodeY}、{@code nodeZ} 同
   * @return 两点投影到路径上之后沿路径的距离；路径没有线段时为 0
   */
  static double between(
      RailPath path, double x, double y, double z, double nodeX, double nodeY, double nodeZ) {
    RailPath.Segment[] segments = path.getSegments();
    return Math.abs(mileage(segments, x, y, z) - mileage(segments, nodeX, nodeY, nodeZ));
  }

  /** 路径上离给定位置最近的点，从路径起点量起的里程。 */
  private static double mileage(RailPath.Segment[] segments, double x, double y, double z) {
    double travelled = 0.0;
    double best = 0.0;
    double bestSquared = Double.MAX_VALUE;
    for (RailPath.Segment segment : segments) {
      if (segment.isZeroLength()) {
        continue;
      }
      double theta = Math.clamp(segment.calcTheta(x, y, z), 0.0, 1.0);
      double squared = segment.calcDistanceSquared(x, y, z, theta);
      if (squared < bestSquared) {
        bestSquared = squared;
        best = travelled + segment.l * theta;
      }
      travelled += segment.l;
    }
    return best;
  }
}
