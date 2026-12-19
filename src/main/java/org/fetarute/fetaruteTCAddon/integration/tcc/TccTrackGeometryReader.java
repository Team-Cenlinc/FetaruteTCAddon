package org.fetarute.fetaruteTCAddon.integration.tcc;

import com.bergerkiller.bukkit.coasters.TCCoasters;
import com.bergerkiller.bukkit.coasters.tracks.TrackConnection;
import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import com.bergerkiller.bukkit.coasters.tracks.TrackNodeState;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.geometry.RailTrackGeometrySources;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;

/**
 * 从 TCC 已载入的世界轨道索引读取几何摘要，不扫描磁盘，不加载 Minecraft 区块。
 *
 * <p>足迹位置上的所有轨道（含后来新增的平交）及两层控制点依赖均参与摘要。连接排序后编码，同坐标节点保留各自记录，重启后不依赖 Java
 * 对象身份或集合迭代顺序。牌子文本与轨道装饰对象不参与几何判断。
 *
 * <p>线形按每条连接整条取点，从位置较小的一端排到另一端，与道岔扳向、连接的存储方向都无关。不取 TCC 为道岔生成的轨道段：扳道会把选中的连接挪到连接表最前，
 * 道岔两侧半段的配对先后随之颠倒，而 TCC 生成轨道段时从一端起逐段二分取点，倒过来取的点在弯道上不一样，扳一次道摘要就变。代价是 TCC 内部的轨道段缓存过期时这里看不出来。
 *
 * <p>节点只取位置与轨道方块，不取朝向（只影响车身侧倾，轨道线形已由取点覆盖）；也不带 TCC、TC 的版本号：升级插件不改轨道，不该让整网重建。
 */
public final class TccTrackGeometryReader {

  /** 每条连接等分取点的段数。TCC 的连接是三次曲线，四个点就能定形，多取是为了不依赖这一点。 */
  static final int CURVE_SAMPLES = 32;

  /** 取点坐标的精度（格的倒数）：几何没变时两种存储方向算出的末位浮点差会被抹掉，真实改轨远大于它。 */
  static final double CURVE_GRID = 4096.0;

  private TccTrackGeometryReader() {}

  public static String read(Plugin plugin, World world, RailFootprintCell cell) {
    if (!(plugin instanceof TCCoasters coasters)) {
      throw new IllegalArgumentException("轨道几何来源不是 TCCoasters");
    }
    var rails = coasters.getCoasterWorld(world).getRails();
    List<TrackNode> roots = new ArrayList<>();
    rails
        .findAtBlock(world.getBlockAt(cell.x(), cell.y(), cell.z()))
        .values()
        .forEach(section -> roots.add(section.node()));
    rails
        .findAtRails(cell.x(), cell.y(), cell.z())
        .forEach(section -> section.getNodes().forEach(roots::add));
    if (roots.isEmpty()) {
      return RailTrackGeometrySources.NO_TCC;
    }
    List<String> records = new ArrayList<>();
    for (TrackNode node : TccTrackDependencies.affectedNodes(roots)) {
      List<String> connections = new ArrayList<>();
      node.getConnections()
          .forEach(connection -> connections.add(state(connection.getOtherNode(node).getState())));
      Collections.sort(connections);
      List<String> animations = new ArrayList<>();
      for (var animation : node.getAnimationStates()) {
        List<String> ends = new ArrayList<>();
        for (var connection : animation.connections) {
          List<String> pair =
              new ArrayList<>(
                  List.of(
                      vector(connection.node_a.getPosition()),
                      vector(connection.node_b.getPosition())));
          Collections.sort(pair);
          ends.add(pair.toString());
        }
        Collections.sort(ends);
        animations.add(state(animation.state) + ends);
      }
      Collections.sort(animations);
      records.add(state(node.getState()) + connections + animations);
    }
    Collections.sort(records);
    List<String> curves = new ArrayList<>();
    Set<TrackConnection> sampled = Collections.newSetFromMap(new IdentityHashMap<>());
    for (TrackNode root : roots) {
      for (TrackConnection connection : root.getConnections()) {
        if (sampled.add(connection)) {
          curves.add(curve(connection));
        }
      }
    }
    Collections.sort(curves);
    String input =
        // 版本号：长度或足迹的量法变了就加一，旧图的凭据随之作废，区间封锁到重建
        "tcc-geometry-v4|"
            + Double.toHexString(coasters.getSmoothness())
            + "|"
            + records
            + "|"
            + curves;
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("JVM 缺少 SHA-256", ex);
    }
  }

  private static String state(TrackNodeState state) {
    return vector(state.position) + "/" + state.railBlock;
  }

  /**
   * 一条连接的线形：按参数等分取点，从位置较小的那一端排起。
   *
   * <p>不用 TCC 生成轨道段的自适应取点：它在平滑精度下一条长弯要试上万次，而建图时每个足迹方块都要在主线程读一次摘要。
   */
  private static String curve(TrackConnection connection) {
    boolean fromA =
        state(connection.getNodeA().getState()).compareTo(state(connection.getNodeB().getState()))
            <= 0;
    List<String> points = new ArrayList<>(CURVE_SAMPLES + 1);
    for (int i = 0; i <= CURVE_SAMPLES; i++) {
      int step = fromA ? i : CURVE_SAMPLES - i;
      points.add(gridPoint(connection.getPosition((double) step / CURVE_SAMPLES)));
    }
    return points.toString();
  }

  private static String gridPoint(Vector vector) {
    requireFinite(vector);
    return Math.round(vector.getX() * CURVE_GRID)
        + ","
        + Math.round(vector.getY() * CURVE_GRID)
        + ","
        + Math.round(vector.getZ() * CURVE_GRID);
  }

  private static void requireFinite(Vector vector) {
    if (!Double.isFinite(vector.getX())
        || !Double.isFinite(vector.getY())
        || !Double.isFinite(vector.getZ())) {
      throw new IllegalArgumentException("轨道几何含非有限坐标");
    }
  }

  private static String vector(Vector vector) {
    requireFinite(vector);
    return Double.toHexString(vector.getX())
        + ","
        + Double.toHexString(vector.getY())
        + ","
        + Double.toHexString(vector.getZ());
  }
}
