package org.fetarute.fetaruteTCAddon.dispatcher.graph;

import java.util.Objects;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;

/**
 * 换一个世界的图时涉及的节点和区间：新旧两张图的并集。
 *
 * @param nodes 新旧图里的节点
 * @param edges 新旧图里的区间
 * @param complete 旧图的范围读全了；旧图已撤下且没留下范围时为 false，这时无法判断占用属于哪个世界
 */
public record GraphSwitchScope(Set<NodeId> nodes, Set<EdgeId> edges, boolean complete) {

  public GraphSwitchScope {
    nodes = Set.copyOf(Objects.requireNonNull(nodes, "nodes"));
    edges = Set.copyOf(Objects.requireNonNull(edges, "edges"));
  }
}
