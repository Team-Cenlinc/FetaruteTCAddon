package org.fetarute.fetaruteTCAddon.integration.tcc;

import com.bergerkiller.bukkit.coasters.TCCoasters;
import com.bergerkiller.bukkit.coasters.rails.TrackRailsSection;
import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import com.bergerkiller.bukkit.coasters.tracks.TrackNodeState;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.geometry.RailTrackGeometrySources;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;

/**
 * 从 TCC 已载入的世界轨道索引读取几何摘要，不扫描磁盘，不加载 Minecraft 区块。
 *
 * <p>足迹位置上的所有轨道（含后来新增的平交）及两层控制点依赖均参与摘要。连接排序后编码，正常扳道不会产生失效； 同坐标节点保留各自记录，重启后不依赖 Java
 * 对象身份或集合迭代顺序。牌子文本与轨道装饰对象不参与几何判断。
 *
 * <p>节点只取位置与轨道方块，不取朝向（只影响车身侧倾，轨道线形已由生成线段覆盖）；也不带 TCC、TC 的版本号：升级插件不改轨道，不该让整网重建。
 */
public final class TccTrackGeometryReader {
  private TccTrackGeometryReader() {}

  public static String read(Plugin plugin, World world, RailFootprintCell cell) {
    if (!(plugin instanceof TCCoasters coasters)) {
      throw new IllegalArgumentException("轨道几何来源不是 TCCoasters");
    }
    var rails = coasters.getCoasterWorld(world).getRails();
    var atPosition = rails.findAtBlock(world.getBlockAt(cell.x(), cell.y(), cell.z()));
    List<TrackNode> roots = new ArrayList<>();
    List<String> paths = new ArrayList<>();
    atPosition
        .values()
        .forEach(element -> element.options().forEach(section -> paths.addAll(path(section))));
    atPosition.values().forEach(section -> roots.add(section.node()));
    rails
        .findAtRails(cell.x(), cell.y(), cell.z())
        .forEach(
            section -> {
              section.getNodes().forEach(roots::add);
              paths.addAll(path(section));
            });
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
    String input =
        // 版本号：长度或足迹的量法变了就加一，旧图的凭据随之作废，区间封锁到重建
        "tcc-geometry-v3|"
            + Double.toHexString(coasters.getSmoothness())
            + "|"
            + records
            + "|"
            + paths.stream().distinct().sorted().toList();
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
   * 以全部生成线段的无向集合编码几何；扳道只改变半段路径配对，不改变摘要。
   *
   * <p>不能哈希拼接后的整条路径：TCC 为道岔生成的主路径与备用路径会随选中连接重新配对。所有选项包含每条连接的半段，拆为世界坐标线段后既可消除配对与方向差异，又能识别旧轨道缓存。
   */
  private static List<String> path(TrackRailsSection section) {
    var points = section.path.getPoints();
    List<String> segments = new ArrayList<>();
    for (int i = 1; i < points.length; i++) {
      var a = points[i - 1];
      var b = points[i];
      String from =
          vector(new Vector(a.x + section.rails.x, a.y + section.rails.y, a.z + section.rails.z));
      String to =
          vector(new Vector(b.x + section.rails.x, b.y + section.rails.y, b.z + section.rails.z));
      segments.add(from.compareTo(to) <= 0 ? from + "/" + to : to + "/" + from);
    }
    return segments;
  }

  private static String vector(Vector vector) {
    if (!Double.isFinite(vector.getX())
        || !Double.isFinite(vector.getY())
        || !Double.isFinite(vector.getZ())) {
      throw new IllegalArgumentException("轨道几何含非有限坐标");
    }
    return Double.toHexString(vector.getX())
        + ","
        + Double.toHexString(vector.getY())
        + ","
        + Double.toHexString(vector.getZ());
  }
}
