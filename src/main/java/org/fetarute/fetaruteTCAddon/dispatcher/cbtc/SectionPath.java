package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;

/** 按行进顺序索引一条选区的固定资源。后台选路时构建，恢复封锁时从日志的有序节点重建。 只保存图上的键，不缓存占用、车序、出清线或许可。正反向即使经过相同物理边也不能互换。 */
final class SectionPath {
  final List<String> names;
  final List<EdgeId> edges;
  final List<OccupancyResource> nodeKeys;
  final List<OccupancyResource> edgeKeys;
  final Map<EdgeId, Integer> offsets;
  final Set<OccupancyResource> edgeSet;

  SectionPath(List<String> names) {
    this.names = List.copyOf(names);
    var nodes = this.names.stream().map(NodeId::of).toList();
    var ids = new ArrayList<EdgeId>(nodes.size());
    Map<EdgeId, Integer> positions = HashMap.newHashMap(nodes.size());
    for (int i = 1; i < nodes.size(); i++) {
      var edge = EdgeId.undirected(nodes.get(i - 1), nodes.get(i));
      ids.add(edge);
      positions.put(edge, i - 1);
    }
    edges = List.copyOf(ids);
    nodeKeys = nodes.stream().map(OccupancyResource::forNode).toList();
    edgeKeys = edges.stream().map(OccupancyResource::forEdge).toList();
    offsets = Collections.unmodifiableMap(positions);
    edgeSet = Set.copyOf(edgeKeys);
  }

  /** 顺序确定全部有向位置和无向资源键。计划比较不依赖索引对象的实例身份。 */
  @Override
  public boolean equals(Object other) {
    return other instanceof SectionPath path && names.equals(path.names);
  }

  @Override
  public int hashCode() {
    return names.hashCode();
  }
}
