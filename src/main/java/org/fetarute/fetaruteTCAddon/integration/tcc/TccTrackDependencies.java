package org.fetarute.fetaruteTCAddon.integration.tcc;

import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** TCC 控制点变化对轨道形状的依赖范围，供编辑保护与自动闭塞候选检查共用。 */
public final class TccTrackDependencies {

  private TccTrackDependencies() {}

  /**
   * 收集种子及其两层连接邻居，按控制点对象身份去重。
   *
   * <p>移动控制点会改变相邻节点的切线，因此影响不止于直接相连的轨道；必须同时包含第二层邻居。按层展开确保多种子、环形线路或先发现较长路径时不会漏掉两层内的节点。
   * 同坐标的不同控制点仍保留各自身份，不按位置合并。
   *
   * @param seeds 需要检查的控制点集合，不得包含 null
   * @return 按首次发现顺序排列的不可变节点列表，不改变输入集合或轨道连接
   */
  public static List<TrackNode> affectedNodes(Collection<TrackNode> seeds) {
    Objects.requireNonNull(seeds, "seeds");
    Set<TrackNode> visited = Collections.newSetFromMap(new IdentityHashMap<>());
    List<TrackNode> affected = new ArrayList<>();
    List<TrackNode> frontier = new ArrayList<>(seeds);
    for (int depth = 0; depth <= 2 && !frontier.isEmpty(); depth++) {
      List<TrackNode> next = new ArrayList<>();
      for (TrackNode node : frontier) {
        Objects.requireNonNull(node, "node");
        if (!visited.add(node)) {
          continue;
        }
        affected.add(node);
        if (depth < 2) {
          next.addAll(node.getNeighbours());
        }
      }
      frontier = next;
    }
    return List.copyOf(affected);
  }
}
