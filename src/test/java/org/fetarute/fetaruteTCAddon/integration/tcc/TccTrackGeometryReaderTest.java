package org.fetarute.fetaruteTCAddon.integration.tcc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import com.bergerkiller.bukkit.coasters.TCCoasters;
import com.bergerkiller.bukkit.coasters.rails.TrackRailsSection;
import com.bergerkiller.bukkit.coasters.rails.TrackRailsSectionsAtPosition;
import com.bergerkiller.bukkit.coasters.rails.TrackRailsWorld;
import com.bergerkiller.bukkit.coasters.rails.single.TrackRailsSingleNodeElement;
import com.bergerkiller.bukkit.coasters.tracks.TrackConnection;
import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import com.bergerkiller.bukkit.coasters.tracks.TrackNodeState;
import com.bergerkiller.bukkit.coasters.world.CoasterWorld;
import com.bergerkiller.bukkit.common.bases.IntVector3;
import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.plugin.PluginManager;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.geometry.RailTrackGeometrySources;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/** 三岔道岔：节点 J 连着干线 T 与两条支线 L、R。连接的线形按它自己存储的 A→B 参数化，另加 z 向弯度；TCC 为道岔生成的轨道段随扳向重新配对、 从另一头取点，点跟着变。 */
class TccTrackGeometryReaderTest {
  private static final RailFootprintCell CELL = new RailFootprintCell(0, 64, 0);

  private World world;
  private TCCoasters coasters;
  private TrackRailsSectionsAtPosition at;
  private TrackRailsSingleNodeElement element;
  private TrackNode junction;
  private TrackNode trunk;
  private TrackNode left;
  private TrackNode right;

  @BeforeEach
  void setUp() {
    world = mock(World.class);
    Block block = mock(Block.class);
    when(world.getBlockAt(0, 64, 0)).thenReturn(block);
    coasters = mock(TCCoasters.class);
    when(coasters.getSmoothness()).thenReturn(10000.0);
    CoasterWorld coasterWorld = mock(CoasterWorld.class);
    TrackRailsWorld rails = mock(TrackRailsWorld.class);
    when(coasters.getCoasterWorld(world)).thenReturn(coasterWorld);
    when(coasterWorld.getRails()).thenReturn(rails);
    at = mock(TrackRailsSectionsAtPosition.class);
    element = mock(TrackRailsSingleNodeElement.class);
    when(rails.findAtBlock(block)).thenReturn(at);
    junction = node(0, 64, 0);
    trunk = node(-20, 64, 0);
    left = node(20, 64, -6);
    right = node(20, 64, 6);
    when(element.node()).thenReturn(junction);
    when(at.values()).thenReturn(List.of(element));
  }

  /**
   * 扳道把选中的连接挪到最前，TCC 重新配对半段：轨道几何没变，摘要不能变。
   *
   * <p>道岔轨道段（{@code options()}）的点随扳向变化，读取器不该读它；这里照样给出变化的点，谁把它加回摘要这条就会失败。
   */
  @Test
  void switchingAJunctionKeepsTheDigest() {
    TrackConnection toTrunk = connection(junction, trunk, 0.0);
    TrackConnection toLeft = connection(junction, left, -3.0);
    TrackConnection toRight = connection(junction, right, 3.0);
    link(trunk, toTrunk);
    link(left, toLeft);
    link(right, toRight);
    try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(Bukkit::getPluginManager).thenReturn(mock(PluginManager.class));
      link(junction, toTrunk, toLeft, toRight);
      doReturn(
              List.of(
                  section(new Vector(-1, 0, 0), new Vector(0, 0, 0), new Vector(1, 0, -0.3)),
                  section(new Vector(1, 0, 0.3), new Vector(0, 0, 0), new Vector(-1, 0, 0))))
          .when(element)
          .options();
      String before = read();

      link(junction, toRight, toTrunk, toLeft);
      doReturn(
              List.of(
                  section(new Vector(1, 0, 0.3), new Vector(0, 0, 0.01), new Vector(-1, 0, 0)),
                  section(new Vector(1, 0, -0.3), new Vector(0, 0, -0.01), new Vector(-1, 0, 0))))
          .when(element)
          .options();
      assertEquals(before, read(), "扳到 R：轨道段重新配对、取点变了，几何没变");

      link(junction, toLeft, toRight, toTrunk);
      doReturn(
              List.of(
                  section(new Vector(1, 0, -0.3), new Vector(0, 0, 0.02), new Vector(-1, 0, 0)),
                  section(new Vector(-1, 0, 0), new Vector(0, 0, 0.02), new Vector(1, 0, 0.3))))
          .when(element)
          .options();
      assertEquals(before, read(), "再扳到 L");
    }
    verify(world, never()).getChunkAt(anyInt(), anyInt());
  }

  /** 一条连接两端对调存储（A=R、B=J），走的还是同一条线：摘要不变。 */
  @Test
  void swappedStorageDirectionKeepsTheDigest() {
    TrackConnection toTrunk = connection(junction, trunk, 0.0);
    TrackConnection toLeft = connection(junction, left, -3.0);
    TrackConnection toRight = connection(junction, right, 3.0);
    link(trunk, toTrunk);
    link(left, toLeft);
    link(right, toRight);
    link(junction, toTrunk, toLeft, toRight);
    String before = read();

    TrackConnection swapped = connection(right, junction, 3.0);
    link(right, swapped);
    link(junction, toTrunk, toLeft, swapped);

    assertEquals(before, read());
  }

  /** 弯度变了、节点挪了，都是改轨。 */
  @Test
  void aDifferentBendOrAMovedNodeChangesTheDigest() {
    TrackConnection toTrunk = connection(junction, trunk, 0.0);
    TrackConnection toLeft = connection(junction, left, -3.0);
    TrackConnection toRight = connection(junction, right, 3.0);
    link(trunk, toTrunk);
    link(left, toLeft);
    link(right, toRight);
    link(junction, toTrunk, toLeft, toRight);
    String before = read();

    TrackConnection bentMore = connection(junction, left, -4.0);
    link(left, bentMore);
    link(junction, toTrunk, bentMore, toRight);
    String bent = read();
    assertNotEquals(before, bent, "弯度");

    TrackNode moved = node(20, 64, -7);
    TrackConnection toMoved = connection(junction, moved, -3.0);
    link(moved, toMoved);
    link(junction, toTrunk, toMoved, toRight);
    String afterMove = read();
    assertNotEquals(before, afterMove, "节点挪动");
    assertNotEquals(bent, afterMove);
  }

  @Test
  void aBlockWithoutTccTrackIsNoTcc() {
    when(at.values()).thenReturn(List.of());

    assertEquals(RailTrackGeometrySources.NO_TCC, read());
    verify(world, never()).getChunkAt(anyInt(), anyInt());
  }

  private String read() {
    return TccTrackGeometryReader.read(coasters, world, CELL);
  }

  private static TrackNode node(double x, double y, double z) {
    TrackNode node = mock(TrackNode.class);
    when(node.getState())
        .thenReturn(TrackNodeState.create(new Vector(x, y, z), new Vector(0, 1, 0), null));
    return node;
  }

  /** 线形按这条连接自己存储的 A→B 参数化：A + (B−A)t，再加 z 向弯度 bend·t(1−t)。两端对调、弯度同号时是同一条线。 */
  private static TrackConnection connection(TrackNode a, TrackNode b, double bend) {
    TrackConnection connection = mock(TrackConnection.class);
    when(connection.getNodeA()).thenReturn(a);
    when(connection.getNodeB()).thenReturn(b);
    when(connection.getOtherNode(a)).thenReturn(b);
    when(connection.getOtherNode(b)).thenReturn(a);
    Vector from = a.getState().position.clone();
    Vector to = b.getState().position.clone();
    when(connection.getPosition(anyDouble()))
        .thenAnswer(
            invocation -> {
              double t = invocation.getArgument(0);
              return from.clone()
                  .add(to.clone().subtract(from).multiply(t))
                  .add(new Vector(0.0, 0.0, bend * t * (1.0 - t)));
            });
    return connection;
  }

  /** 节点的连接按给定顺序（扳道改的就是这个顺序），邻居取各连接的另一端。 */
  private static void link(TrackNode node, TrackConnection... connections) {
    List<TrackNode> neighbours = new ArrayList<>();
    for (TrackConnection connection : connections) {
      neighbours.add(connection.getOtherNode(node));
    }
    when(node.getConnections()).thenReturn(List.of(connections));
    when(node.getNeighbours()).thenReturn(neighbours);
  }

  private static TrackRailsSection section(Vector... points) {
    return mock(
        TrackRailsSection.class,
        withSettings()
            .useConstructor(new IntVector3(0, 64, 0), RailPath.create(points), true)
            .defaultAnswer(CALLS_REAL_METHODS));
  }
}
