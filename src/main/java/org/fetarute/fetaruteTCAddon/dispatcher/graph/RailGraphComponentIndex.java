package org.fetarute.fetaruteTCAddon.dispatcher.graph;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;

/**
 * 调度图连通分量索引：将每个节点映射到其所属分量的稳定 key。
 *
 * <p>当前 key 策略：取该连通分量内字典序最小的 {@link NodeId#value()} 作为 componentKey，便于人工识别与配置。
 */
public final class RailGraphComponentIndex {

  private final Map<NodeId, String> byNode;

  private RailGraphComponentIndex(Map<NodeId, String> byNode) {
    this.byNode = byNode;
  }

  public static RailGraphComponentIndex fromGraph(RailGraph graph) {
    return fromGraph(graph, edge -> true);
  }

  /** 只沿满足条件的无向边分组。孤立节点仍自成一组，便于区分不可达与节点不存在。 */
  public static RailGraphComponentIndex fromGraph(RailGraph graph, Predicate<RailEdge> include) {
    Objects.requireNonNull(graph, "graph");
    Objects.requireNonNull(include, "include");
    Map<NodeId, String> componentByNode = new HashMap<>();
    Set<NodeId> visited = new HashSet<>();
    for (RailNode node : graph.nodes()) {
      if (node == null || node.id() == null) {
        continue;
      }
      NodeId seed = node.id();
      if (!visited.add(seed)) {
        continue;
      }

      Set<NodeId> componentNodes = new HashSet<>();
      ArrayDeque<NodeId> queue = new ArrayDeque<>();
      componentNodes.add(seed);
      queue.add(seed);
      while (!queue.isEmpty()) {
        NodeId current = queue.poll();
        for (RailEdge edge : graph.edgesFrom(current)) {
          if (edge == null || !include.test(edge)) {
            continue;
          }
          NodeId neighbor = current.equals(edge.from()) ? edge.to() : edge.from();
          if (neighbor == null) {
            continue;
          }
          if (componentNodes.add(neighbor)) {
            queue.add(neighbor);
          }
        }
      }

      visited.addAll(componentNodes);
      String componentKey = minKey(componentNodes);
      for (NodeId id : componentNodes) {
        if (id == null) {
          continue;
        }
        componentByNode.put(id, componentKey);
      }
    }
    return new RailGraphComponentIndex(Map.copyOf(componentByNode));
  }

  public String componentKey(NodeId nodeId) {
    Objects.requireNonNull(nodeId, "nodeId");
    return byNode.get(nodeId);
  }

  public Map<NodeId, String> snapshot() {
    return Map.copyOf(byNode);
  }

  /**
   * 返回连通分量的数量。
   *
   * @return 连通分量数
   */
  public int componentCount() {
    return (int) byNode.values().stream().distinct().count();
  }

  private static String minKey(Set<NodeId> nodes) {
    String min = null;
    for (NodeId id : nodes) {
      if (id == null || id.value() == null) {
        continue;
      }
      String raw = id.value();
      if (min == null || raw.compareTo(min) < 0) {
        min = raw;
      }
    }
    return min != null ? min : "unknown";
  }
}
