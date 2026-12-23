package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import java.time.Instant;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPathFinder;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointKind;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RouteProgressRegistry.RouteProgressEntry;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.fetarute.fetaruteTCAddon.interlink.ServerIdentity;

/** 把最近一次中间点经过事件随编组保存，供冷启动核验。交路索引只记上一个声明点，单靠它会把已经出清的站台重新占住。记录只补回经过事实，不代表到站、出清或任何可执行授权。 */
record PassageCheckpoint(String trainName, int index, NodeId node) implements StartupProgress {
  static final String TAG = "FTA_GRAPH_PASSAGE";

  /** 启动核验只能穿过普通区间点或自动点，不能借用道岔或咽喉推断方向。 */
  static boolean simpleIntermediate(RailGraph graph, NodeId id, RailNode node) {
    return graph.edgesFrom(id).size() == 2
        && (node.type() == NodeType.AUTO_BLOCK
            || node.type() == NodeType.WAYPOINT
                && node.waypointMetadata()
                    .filter(m -> m.kind() == WaypointKind.INTERVAL)
                    .isPresent());
  }

  /** 现场占用已原子提交才发布；失败重试重新核对实占，不能复用上一次的候选。 */
  @Override
  public void restore(RouteProgressRegistry registry, Instant now, Consumer<String> log) {
    if (registry.updateLastPassedGraphNode(trainName, node, now)) {
      log.accept(
          "SMART_STARTUP_PASSAGE_RESTORED train="
              + trainName
              + " index="
              + index
              + " node="
              + node);
    }
  }

  /** 只有经过事件写入。换车次、跨服、换世界、交路变更或同索引重新提交都会使原记录失配。 */
  static void record(
      RuntimeTrainHandle train,
      Optional<RouteProgressEntry> progress,
      SignNodeDefinition definition) {
    var properties = train.properties();
    var prefix =
        progress
            .filter(
                entry ->
                    definition.nodeType() == NodeType.WAYPOINT
                        || definition.nodeType() == NodeType.AUTO_BLOCK)
            .flatMap(entry -> prefix(train, entry, false));
    if (prefix.isEmpty()) {
      TrainTagHelper.removeTagKey(properties, TAG);
      return;
    }
    TrainTagHelper.writeTag(properties, TAG, prefix.get() + definition.nodeId().value());
  }

  private static Optional<String> prefix(
      RuntimeTrainHandle train, RouteProgressEntry entry, boolean verifyConsist) {
    if (entry.routeUuid() == null || entry.nextTarget().isEmpty()) {
      return Optional.empty();
    }
    TrainProperties properties = train.properties();
    var uid = TrainTagHelper.readUuidTag(properties, TrainSpawnTagInitializer.TAG_TRAIN_UID);
    var epoch = TrainTagHelper.readLongTag(properties, RouteProgressRegistry.TAG_ROUTE_UPDATED_AT);
    UUID world = train.worldId();
    String server = ServerIdentity.id().orElse("");
    if (uid.isEmpty()
        || epoch.isEmpty()
        || world == null
        || (world.getMostSignificantBits() == 0L && world.getLeastSignificantBits() == 0L)
        || server.contains("|")
        || entry.routeId().value().contains("|")
        || entry.nextTarget().get().value().contains("|")) {
      return Optional.empty();
    }
    if (verifyConsist
        && !(uniform(properties, TrainSpawnTagInitializer.TAG_TRAIN_UID, uid.get())
            && uniform(properties, RouteProgressRegistry.TAG_ROUTE_ID, entry.routeUuid())
            && uniform(properties, RouteProgressRegistry.TAG_ROUTE_INDEX, entry.currentIndex())
            && uniform(properties, RouteProgressRegistry.TAG_ROUTE_UPDATED_AT, epoch.get()))) {
      return Optional.empty();
    }
    return Optional.of(
        server
            + "|"
            + world
            + "|"
            + uid.get()
            + "|"
            + entry.routeUuid()
            + "|"
            + entry.routeId().value()
            + "|"
            + entry.currentIndex()
            + "|"
            + epoch.get()
            + "|"
            + entry.nextTarget().get().value()
            + "|");
  }

  private static boolean uniform(TrainProperties properties, String key, Object value) {
    return TrainTagHelper.everyCartHasOnly(properties, key, key + "=" + value);
  }

  /** 只接受同一交路段上的连续实占，最前一条边必须是存档点的出边。逐格检查可避免部分失配 被其它车厢的有效命中掩盖。没有存档、联锁缺证、跨界或经过复杂节点时沿用旧的保守保护。 */
  static Optional<StartupProgress> verify(
      RuntimeTrainHandle train,
      RouteProgressEntry entry,
      RouteDefinition route,
      RailGraph graph,
      RailGraphPathFinder finder,
      Collection<RailFootprintCell> cells,
      LiveBodyReleaseFloor.Coverage coverage,
      Consumer<String> log) {
    int index = entry.currentIndex();
    if (!coverage.complete()
        || index < 0
        || index + 1 >= route.waypoints().size()
        || !entry.nextTarget().equals(Optional.of(route.waypoints().get(index + 1)))
        || !entry.routeId().equals(route.id())
        || !entry.lastPassedGraphNode().equals(Optional.of(route.waypoints().get(index)))) {
      return Optional.empty();
    }
    var properties = train.properties();
    var value = TrainTagHelper.readTagValue(properties, TAG);
    if (value.isEmpty()) {
      return Optional.empty();
    }
    var prefix = prefix(train, entry, true);
    if (prefix.isEmpty()
        || !value.get().startsWith(prefix.get())
        || !uniform(properties, TAG, value.get())) {
      return Optional.empty();
    }
    NodeId passed = NodeId.of(value.get().substring(prefix.get().length()));
    var candidate =
        finder.shortestPath(
            graph,
            route.waypoints().get(index),
            route.waypoints().get(index + 1),
            RailGraphPathFinder.Options.shortestDistance());
    if (candidate.isEmpty()) {
      return Optional.empty();
    }
    var path = candidate.get();
    int position = path.nodes().indexOf(passed);
    int first = position + 1 - coverage.edges().size();
    if (position <= 0
        || position >= path.edges().size()
        || first < 0
        || coverage.edges().isEmpty()) {
      return Optional.empty();
    }
    for (int i = 0; i < path.nodes().size(); i++) {
      NodeId id = path.nodes().get(i);
      var node = graph.findNode(id);
      if (node.isEmpty()
          || node.get().type() == NodeType.PORTAL
          || node.get().type() == NodeType.SWITCHER) {
        return Optional.empty();
      }
      if (i == 0 || i == path.edges().size()) {
        continue;
      }
      if (!simpleIntermediate(graph, id, node.get())) {
        return Optional.empty();
      }
    }
    if (!coverage.uniquelyLocated(graph, cells)) {
      return Optional.empty();
    }
    for (int i = first; i <= position; i++) {
      if (!coverage.edges().contains(path.edges().get(i).id())) {
        log.accept(
            "SMART_STARTUP_PASSAGE_REJECTED train="
                + entry.trainName()
                + " index="
                + index
                + " node="
                + passed
                + " next="
                + entry.nextTarget().orElseThrow()
                + " reason=body-mismatch missingEdge="
                + path.edges().get(i).id());
        return Optional.empty();
      }
    }
    return Optional.of(new PassageCheckpoint(entry.trainName(), index, passed));
  }
}
