package org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.GraphSwitchScope;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;

/**
 * 换一个世界的图之前，哪列车会挡住切换。
 *
 * <p>换物理联锁资源时不能有列车还占着旧资源，但别的世界的车和这次切换没有关系。占用资源不带世界，只能按列车判断，判不清的一律算有关：
 *
 * <ul>
 *   <li>占着新旧图里的节点或区间：有关。跨世界开过来的车也靠这条挡住。
 *   <li>只占着道岔、联锁这类冲突资源：看不出属于哪个世界，算有关。
 *   <li>占着的节点和区间都不在新旧图里：在别的世界，无关。
 * </ul>
 *
 * <p>两个世界有同名节点时会多挡一些，不会放错。
 */
public final class GraphSwitchClaims {

  private GraphSwitchClaims() {}

  /**
   * @param claims 全服的占用
   * @param scope 这次切换涉及的节点和区间
   * @return 挡住这次切换的列车（按名字排第一的）；没有时为空
   */
  public static Optional<String> blockingTrain(
      Collection<OccupancyClaim> claims, GraphSwitchScope scope) {
    if (claims.isEmpty()) {
      return Optional.empty();
    }
    Map<String, List<OccupancyResource>> byTrain = new TreeMap<>();
    for (OccupancyClaim claim : claims) {
      byTrain
          .computeIfAbsent(claim.trainName(), ignored -> new ArrayList<>())
          .add(claim.resource());
    }
    if (!scope.complete()) {
      return Optional.of(byTrain.keySet().iterator().next());
    }
    Set<OccupancyResource> here = resourcesOf(scope);
    return byTrain.entrySet().stream()
        .filter(train -> mayTouch(train.getValue(), here))
        .map(Map.Entry::getKey)
        .findFirst();
  }

  private static boolean mayTouch(List<OccupancyResource> held, Set<OccupancyResource> here) {
    boolean onTrack = false;
    for (OccupancyResource resource : held) {
      if (resource.kind() == ResourceKind.CONFLICT) {
        continue;
      }
      onTrack = true;
      if (here.contains(resource)) {
        return true;
      }
    }
    return !onTrack;
  }

  private static Set<OccupancyResource> resourcesOf(GraphSwitchScope scope) {
    Set<OccupancyResource> resources = new HashSet<>();
    for (NodeId node : scope.nodes()) {
      resources.add(OccupancyResource.forNode(node));
    }
    for (EdgeId edge : scope.edges()) {
      resources.add(OccupancyResource.forEdge(edge));
    }
    return resources;
  }
}
