package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.route.DynamicStopMatcher;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RouteProgressRegistry.RouteProgressEntry;

/**
 * 已停在动态终点的列车在重启时没有选台缓存。终到索引只证明到站，不能把声明的占位股道当成实停股道。 仅接纳全编组进度一致且车体覆盖唯一符合本站规则的站台；边的端点只用来核验股道，不能单独推进索引。
 */
record DynamicTerminalCheckpoint(
    RouteProgressEntry previous,
    RouteDefinition route,
    TrainProperties properties,
    NodeId node,
    Instant arrived,
    boolean migrated)
    implements StartupProgress {
  static final String TAG = "FTA_TERM_PLATFORM";

  /** 在真实到达事件处写入，与进度时间戳一并失效；不在信号 tick 或待命登记时推测。 */
  static void save(TrainProperties properties, NodeId node, Instant now) {
    TrainTagHelper.writeTag(properties, TAG, now.toEpochMilli() + "@" + node.value());
  }

  /** 旧版没有实停标记，仅允许把停稳、全编组身份一致且压着终到站牌的既有终到记录迁入。 */
  static Optional<StartupProgress> verify(
      RouteProgressEntry previous,
      RouteDefinition route,
      TrainProperties properties,
      RouteDefinitionCache definitions,
      RailGraph graph,
      LiveBodyReleaseFloor.Coverage body,
      Instant now,
      RuntimeTrainHandle train,
      Set<RailFootprintCell> cells) {
    int index = previous.currentIndex();
    if (!body.complete()
        || previous.routeUuid() == null
        || !previous.routeId().equals(route.id())
        || index != route.waypoints().size() - 1) {
      return Optional.empty();
    }
    var stop =
        definitions
            .findStop(route.id(), index)
            .filter(s -> s.routeId().equals(previous.routeUuid()) && s.stops());
    var spec = stop.flatMap(DynamicStopMatcher::parseDynamicSpec);
    if (spec.isEmpty()) {
      return Optional.empty();
    }
    var tags =
        TrainTagHelper.uniformTags(
            properties,
            Set.of(
                TAG,
                "FTA_RUN_ID",
                "FTA_RUN_AT",
                TrainSpawnTagInitializer.TAG_TRAIN_UID,
                RouteProgressRegistry.TAG_TRAIN_NAME,
                RouteProgressRegistry.TAG_ROUTE_INDEX,
                RouteProgressRegistry.TAG_ROUTE_UPDATED_AT,
                RouteProgressRegistry.TAG_ROUTE_ID));
    if (tags.isEmpty()
        || !previous
            .routeUuid()
            .toString()
            .equals(tags.get().get(RouteProgressRegistry.TAG_ROUTE_ID))
        || !String.valueOf(index).equals(tags.get().get(RouteProgressRegistry.TAG_ROUTE_INDEX))) {
      return Optional.empty();
    }
    String epoch = tags.get().getOrDefault(RouteProgressRegistry.TAG_ROUTE_UPDATED_AT, "");
    long millis;
    try {
      millis = Long.parseLong(epoch);
    } catch (NumberFormatException bad) {
      return Optional.empty();
    }
    if (millis <= 0 || millis > now.toEpochMilli()) {
      return Optional.empty();
    }
    var candidate = uniqueStation(body, spec.get(), graph);
    if (candidate.isEmpty()) {
      return Optional.empty();
    }
    boolean legacy = !tags.get().containsKey(TAG);
    if (legacy) {
      if (!legacyArrival(
          tags.get(),
          previous.trainName(),
          millis,
          train,
          graph.findNode(candidate.get()).orElseThrow(),
          cells)) {
        return Optional.empty();
      }
    } else if (!(epoch + "@" + candidate.get().value()).equals(tags.get().get(TAG))) {
      return Optional.empty();
    }
    return Optional.of(
        new DynamicTerminalCheckpoint(
            previous, route, properties, candidate.get(), Instant.ofEpochMilli(millis), legacy));
  }

  /** 车体必须覆盖实停股道站牌所在竖列，不能只在与站台相邻的区间上。缺失和过期标记不能互相替代。 */
  private static boolean legacyArrival(
      Map<String, String> tags,
      String name,
      long arrival,
      RuntimeTrainHandle train,
      RailNode station,
      Set<RailFootprintCell> cells) {
    String run = tags.getOrDefault("FTA_RUN_ID", "");
    if (run.isBlank()
        || !run.equals(tags.get(TrainSpawnTagInitializer.TAG_TRAIN_UID))
        || !name.equals(tags.get(RouteProgressRegistry.TAG_TRAIN_NAME))
        || train.isMoving()
        || !(Math.abs(train.currentSpeedBlocksPerTick()) < 0.001)
        || !"".equals(train.properties().getDestination())) {
      return false;
    }
    try {
      long started = Long.parseLong(tags.getOrDefault("FTA_RUN_AT", ""));
      if (started <= 0 || started >= arrival) {
        return false;
      }
    } catch (NumberFormatException invalid) {
      return false;
    }
    var pos = station.worldPosition();
    return pos != null
        && cells.stream()
            .anyMatch(
                cell ->
                    cell.x() == pos.getBlockX()
                        && cell.z() == pos.getBlockZ()
                        && Math.abs(cell.y() - pos.getBlockY()) <= 2);
  }

  /** 只查当前车体所覆盖的边，不遍历全图，不从站码猜测站台。 */
  static Optional<NodeId> uniqueStation(
      LiveBodyReleaseFloor.Coverage body, DynamicStopMatcher.DynamicSpec spec, RailGraph graph) {
    if (!body.complete()) {
      return Optional.empty();
    }
    Optional<NodeId> matched = Optional.empty();
    for (var edge : body.edges()) {
      for (NodeId node : java.util.List.of(edge.a(), edge.b())) {
        if (!DynamicStopMatcher.matches(node, spec)
            || graph.findNode(node).filter(n -> n.type() == NodeType.STATION).isEmpty()) {
          continue;
        }
        if (matched.isPresent() && !matched.get().equals(node)) {
          return Optional.empty();
        }
        matched = Optional.of(node);
      }
    }
    return matched;
  }

  /** 在全局实占重建提交后恢复到站锚点，不重放站牌或触发新的班次。 */
  @Override
  public void restore(RouteProgressRegistry registry, Instant now, Consumer<String> log) {
    if (migrated) {
      save(properties, node, arrived);
    }
    registry.recordArrival(
        previous.trainName(),
        previous.routeUuid(),
        route,
        previous.currentIndex(),
        node,
        properties,
        arrived);
    log.accept(
        "SMART_DYNAMIC_TERMINAL_RESTORED train="
            + previous.trainName()
            + " node="
            + node.value()
            + " migrated="
            + migrated);
  }
}
