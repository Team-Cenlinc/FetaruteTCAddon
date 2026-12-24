package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphInterlockingSupport;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPathFinder;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RouteProgressRegistry.RouteProgressEntry;

/**
 * 识别旧存档中“交路还在等下一站，车体却已在该站出站区间”的矛盾。
 *
 * <p>位置不能证明已办完停车，只能阻止向过期目标起步。建图查询只发生在恢复现场时，不在正常信号周期按车寻路。站台本身、跨站长编组及折返共用边都不足以认定错位。
 */
final class StartupStationGuard {
  static final String REASON = "startup-station-index-mismatch";

  private StartupStationGuard() {}

  /** 空版本表示必须人工核验。只有冻结前已确认的原车、原站台对位允许等本次停妥回调。 */
  record Hold(Optional<String> alignment) {
    static final Hold LOCKED = new Hold(Optional.empty());

    /** 仅在恢复时核实全列位于本站相邻边。重试可以收紧保护，不能将冷启动扣停变为可恢复。 */
    static Hold forRebuild(
        Hold previous,
        Optional<String> marker,
        RouteProgressEntry progress,
        LiveBodyReleaseFloor.Coverage coverage,
        Object frozenOwner,
        RuntimeTrainHandle train) {
      if (marker.isEmpty()
          || frozenOwner == null
          || frozenOwner != train.physicalRuntimeIdentity()
          || (previous != null && !previous.alignment().equals(marker))
          || progress.nextTarget().isEmpty()
          || !coverage.complete()
          || coverage.edges().isEmpty()) {
        return LOCKED;
      }
      NodeId platform = progress.nextTarget().orElseThrow();
      for (EdgeId edge : coverage.edges()) {
        if (!edge.a().equals(platform) && !edge.b().equals(platform)) {
          return LOCKED;
        }
      }
      return new Hold(marker);
    }

    /** 不以静止或超时推断到站。只在 AutoStation 回报停妥时核对原交路、下标、车次版本与股道。 */
    boolean accepts(RuntimeTrainHandle train, NodeId platform, RouteProgressEntry progress) {
      if (alignment.isEmpty()
          || progress == null
          || progress.routeUuid() == null
          || !progress.nextTarget().equals(Optional.of(platform))) {
        return false;
      }
      var properties = train.properties();
      return TrainTagHelper.readIntTag(properties, RouteProgressRegistry.TAG_ROUTE_INDEX)
              .equals(Optional.of(progress.currentIndex()))
          && TrainTagHelper.readTagValue(properties, RouteProgressRegistry.TAG_ROUTE_ID)
              .equals(Optional.of(progress.routeUuid().toString()))
          && alignment.equals(RouteProgressRegistry.alignmentMarker(properties, progress));
    }
  }

  /** 已核对身份的扣停列车在启动时已撤销授权。静止时不重复下发，外力使其移动时立即制停。 */
  static boolean blocks(RuntimeTrainHandle train, Map<String, Hold> holds, String ownerKey) {
    if (holds.isEmpty() || !holds.containsKey(ownerKey)) {
      return false;
    }
    if (train.isMoving()) {
      train.stopHard();
    }
    return true;
  }

  /** 只有全部实占边沿出站路径连续，且至少延伸到第一个区间点之后，才有独立于站台的证据。 */
  static boolean beyondNextStop(
      RouteDefinition route,
      int index,
      RouteDefinitionCache definitions,
      RailGraph graph,
      RailGraphPathFinder finder,
      Collection<RailFootprintCell> cells,
      LiveBodyReleaseFloor.Coverage coverage) {
    var nodes = route.waypoints();
    if (!coverage.complete() || index < 0 || index + 2 >= nodes.size()) {
      return false;
    }
    var current = nodes.get(index);
    var station = nodes.get(index + 1);
    var target = nodes.get(index + 2);
    if (current.equals(target)
        || graph.findNode(station).filter(n -> n.type() == NodeType.STATION).isEmpty()
        || definitions
            .findStop(route.id(), index + 1)
            .filter(stop -> stop.passType() == RouteStopPassType.STOP)
            .isEmpty()) {
      return false;
    }
    // 只压着站台邻边或仍覆盖当前锚点的车无需寻路。
    boolean beyondPlatform = false;
    for (var edge : coverage.edges()) {
      if (edge.a().equals(current) || edge.b().equals(current)) {
        return false;
      }
      if (!edge.a().equals(station) && !edge.b().equals(station)) {
        beyondPlatform = true;
      }
    }
    if (!beyondPlatform) {
      return false;
    }
    var options = RailGraphPathFinder.Options.shortestDistance();
    var inbound = finder.shortestPath(graph, current, station, options);
    if (inbound.isEmpty() || inbound.get().edges().isEmpty()) {
      return false;
    }
    var approach = inbound.get().edges();
    for (var edge : approach) {
      if (coverage.edges().contains(edge.id())) {
        return false;
      }
    }
    var outbound = finder.shortestPath(graph, station, target, options);
    if (outbound.isEmpty()) {
      return false;
    }
    var path = outbound.get();
    if (path.edges().size() < 2
        || path.edges().get(0).id().equals(approach.get(approach.size() - 1).id())) {
      return false;
    }
    int matched = 0;
    for (int i = 0; i < path.edges().size(); i++) {
      if (i > 0) {
        var id = path.nodes().get(i);
        var node = graph.findNode(id);
        if (node.isEmpty() || !PassageCheckpoint.simpleIntermediate(graph, id, node.get())) {
          return false;
        }
      }
      if (coverage.edges().contains(path.edges().get(i).id())) {
        if (++matched == coverage.edges().size()) {
          return i > 0 && confirmsExit(graph, cells, path.edges().get(0).id());
        }
      } else if (matched > 0) {
        return false;
      }
    }
    return false;
  }

  /** 调用前已核对所有候选边都在同一段连续出站路径上。车厢恰在区间点时，足迹索引可能同时命中 两条相邻边；这种观测不能单独证明越站，另须有一节车厢唯一命中站台邻边之外的区间。 */
  private static boolean confirmsExit(
      RailGraph graph, Collection<RailFootprintCell> cells, EdgeId platformEdge) {
    if (!(graph instanceof RailGraphInterlockingSupport support)) {
      return false;
    }
    var state = support.interlockingState();
    boolean confirmed = false;
    for (var cell : cells) {
      var edges = state.edgesForCell(cell);
      if (edges.size() == 1) {
        confirmed |= !edges.contains(platformEdge);
      } else if (edges.size() == 2) {
        var iterator = edges.iterator();
        var a = iterator.next();
        var b = iterator.next();
        if (!a.a().equals(b.a())
            && !a.a().equals(b.b())
            && !a.b().equals(b.a())
            && !a.b().equals(b.b())) {
          return false;
        }
      } else {
        return false;
      }
    }
    return confirmed;
  }
}
