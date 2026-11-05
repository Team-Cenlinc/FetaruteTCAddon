package org.fetarute.fetaruteTCAddon.dispatcher.graph.build;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

class NodeSegmentDistanceTest {

  private static final double Y = 0.0625;

  /** 节点两侧连接长度不同：只算朝 walker 那一侧。 */
  @Test
  void onlyTheSideTowardsThePositionCounts() {
    RailPath path = RailPath.create(new Vector(-19.5, Y, 0.5), new Vector(1.0, Y, 0.5));

    assertEquals(20.0, NodeSegmentDistance.toRailBlockCenter(path, -19.5, Y, 0.5), 1.0e-9);
    assertEquals(0.5, NodeSegmentDistance.toRailBlockCenter(path, 1.0, Y, 0.5), 1.0e-9);
  }

  /** 弯道量路程，不量直线距离。 */
  @Test
  void curvesMeasureAlongThePath() {
    RailPath path =
        RailPath.create(
            new Vector(0.5, Y, 0.5), new Vector(10.5, Y, 0.5), new Vector(10.5, Y, 10.5));

    assertEquals(20.0, NodeSegmentDistance.toRailBlockCenter(path, 10.5, Y, 10.5), 1.0e-9);
  }

  /** 节点改过轨道方块：方块中心不在节点上，要按节点真实坐标量。 */
  @Test
  void anExplicitNodePositionWins() {
    RailPath path = RailPath.create(new Vector(-20.0, Y, 0.5), new Vector(20.0, Y, 0.5));

    assertEquals(30.0, NodeSegmentDistance.between(path, 20.0, Y, 0.5, -10.0, Y, 0.5), 1.0e-9);
    assertEquals(19.5, NodeSegmentDistance.toRailBlockCenter(path, 20.0, Y, 0.5), 1.0e-9);
  }

  @Test
  void positionAtTheNodeIsZeroAndEmptyPathIsZero() {
    RailPath path = RailPath.create(new Vector(-5.0, Y, 0.5), new Vector(5.0, Y, 0.5));

    assertEquals(0.0, NodeSegmentDistance.toRailBlockCenter(path, 0.5, Y, 0.5), 1.0e-9);
    assertEquals(0.0, NodeSegmentDistance.toRailBlockCenter(RailPath.EMPTY, 3.0, Y, 0.5), 1.0e-9);
  }
}
