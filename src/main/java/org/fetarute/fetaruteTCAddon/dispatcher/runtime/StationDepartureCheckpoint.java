package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RouteProgressRegistry.RouteProgressEntry;
import org.fetarute.fetaruteTCAddon.interlink.ServerIdentity;

/**
 * TrainProperties 和车厢实体可能来自不同保存时刻。停稳时记住旧版本，放行时才把这一次相邻 STOP 的进度变更写入实体。只读最近一次，不能串联记录跳站，不能用实体坐标替代停车办理。
 */
record StationDepartureCheckpoint(
    TrainProperties properties,
    RouteProgressEntry previous,
    RouteDefinition route,
    NodeId node,
    Instant arrived)
    implements StartupProgress {

  private static final String RUN = "FTA_RUN_ID";
  private static final Set<String> PROOF_KEYS =
      Set.of(
          TrainSpawnTagInitializer.TAG_TRAIN_UID,
          RUN,
          TrainCartsTimetableDutyStore.TAG_DUTY,
          RouteProgressRegistry.TAG_ROUTE_ID,
          RouteProgressRegistry.TAG_ROUTE_INDEX,
          RouteProgressRegistry.TAG_ROUTE_UPDATED_AT);

  /** 作用域与时间戳必须来自同一次编组读取，不能把两次读到的不同车次拼成恢复依据。 */
  private record Snapshot(String scope, long epoch) {
    String prefix() {
      return scope + "|" + epoch + "|";
    }
  }

  /** 只在同一停站会话中持有。取消停站或仅经过站台都没有离站记录。 */
  static Optional<Runnable> prepare(
      RuntimeTrainHandle train,
      NodeId station,
      RouteDefinition route,
      RouteProgressEntry previous,
      RouteDefinitionCache definitions,
      RouteProgressRegistry registry,
      Consumer<String> log) {
    int index = previous.currentIndex();
    var before = snapshot(train, previous, route, definitions, index);
    if (before.isEmpty() || !previous.nextTarget().equals(Optional.of(station))) {
      return Optional.empty();
    }
    return Optional.of(
        () -> {
          try {
            var current = registry.get(previous.trainName());
            var after = snapshot(train, previous, route, definitions, index + 1);
            if (current.isPresent()
                && current.get().routeId().equals(previous.routeId())
                && previous.routeUuid().equals(current.get().routeUuid())
                && registry
                    .arrivalNodeAt(previous.trainName(), index + 1)
                    .equals(Optional.of(station))
                && after.isPresent()
                && after.get().epoch() > before.get().epoch()
                && before.get().scope().equals(after.get().scope())) {
              train.saveStationDepartureProof(before.get().prefix() + after.get().epoch());
            }
          } catch (RuntimeException | LinkageError ex) {
            log.accept(
                "SMART_STATION_PROOF_WRITE_FAILED train=" + previous.trainName() + " error=" + ex);
          }
        });
  }

  /** 调用方已证明全列位于紧邻 STOP 的出站侧。仍须核对旧版号、全列身份和此次出站记录。 */
  static Optional<StartupProgress> verify(
      RuntimeTrainHandle train,
      RouteProgressEntry previous,
      RouteDefinition route,
      RouteDefinitionCache definitions,
      Instant now,
      Consumer<String> log) {
    try {
      // 首轮重建失败后，冻结期真实经过的节点优先于实体里的旧出站记录。
      if (!previous
          .lastPassedGraphNode()
          .equals(Optional.of(route.waypoints().get(previous.currentIndex())))) {
        return Optional.empty();
      }
      var proof = train.stationDepartureProof();
      if (proof.isEmpty()) {
        return Optional.empty();
      }
      var saved = snapshot(train, previous, route, definitions, previous.currentIndex());
      if (saved.isEmpty()) {
        return Optional.empty();
      }
      String prefix = saved.get().prefix();
      if (!proof.get().startsWith(prefix)) {
        return Optional.empty();
      }
      long arrived = Long.parseLong(proof.get().substring(prefix.length()));
      if (arrived <= saved.get().epoch() || arrived > now.toEpochMilli()) {
        return Optional.empty();
      }
      return Optional.of(
          new StationDepartureCheckpoint(
              train.properties(),
              previous,
              route,
              route.waypoints().get(previous.currentIndex() + 1),
              Instant.ofEpochMilli(arrived)));
    } catch (RuntimeException | LinkageError ex) {
      log.accept("SMART_STATION_PROOF_READ_FAILED train=" + previous.trainName() + " error=" + ex);
      return Optional.empty();
    }
  }

  /** 停站前后及重建时使用同一校验。身份、服务日、交路、相邻三点或编组长度变化均使记录失效。 */
  private static Optional<Snapshot> snapshot(
      RuntimeTrainHandle train,
      RouteProgressEntry previous,
      RouteDefinition route,
      RouteDefinitionCache definitions,
      int expectedIndex) {
    int i = previous.currentIndex();
    var nodes = route.waypoints();
    if (i < 0
        || i + 2 >= nodes.size()
        || previous.routeUuid() == null
        || !previous.routeId().equals(route.id())
        || !previous.nextTarget().equals(Optional.of(nodes.get(i + 1)))
        || definitions
            .findStop(route.id(), i + 1)
            .filter(
                stop ->
                    stop.routeId().equals(previous.routeUuid())
                        && stop.passType() == RouteStopPassType.STOP
                        && stop.notes().filter(s -> !s.isBlank()).isEmpty())
            .isEmpty()) {
      return Optional.empty();
    }
    var p = train.properties();
    var tags = TrainTagHelper.uniformTags(p, PROOF_KEYS).orElseGet(Map::of);
    var world = train.worldId();
    if (world == null
        || (world.getLeastSignificantBits() == 0 && world.getMostSignificantBits() == 0)
        || !previous.routeUuid().toString().equals(tags.get(RouteProgressRegistry.TAG_ROUTE_ID))
        || !Integer.toString(expectedIndex)
            .equals(tags.get(RouteProgressRegistry.TAG_ROUTE_INDEX))) {
      return Optional.empty();
    }
    var uid = tags.getOrDefault(TrainSpawnTagInitializer.TAG_TRAIN_UID, "");
    var run = tags.getOrDefault(RUN, "");
    long epoch;
    try {
      epoch = Long.parseLong(tags.getOrDefault(RouteProgressRegistry.TAG_ROUTE_UPDATED_AT, ""));
      if (epoch <= 0
          || !UUID.fromString(uid).toString().equals(uid)
          || !UUID.fromString(run).toString().equals(run)) {
        return Optional.empty();
      }
    } catch (IllegalArgumentException invalidTag) {
      return Optional.empty();
    }
    var fields =
        List.of(
            ServerIdentity.id().orElse(""),
            world.toString(),
            uid,
            run,
            tags.getOrDefault(TrainCartsTimetableDutyStore.TAG_DUTY, ""),
            Integer.toString(p.size()),
            previous.routeUuid().toString(),
            route.id().value(),
            Integer.toString(i),
            nodes.get(i).value(),
            nodes.get(i + 1).value(),
            nodes.get(i + 2).value());
    if (fields.stream().anyMatch(field -> field.contains("|"))) {
      return Optional.empty();
    }
    return Optional.of(new Snapshot(String.join("|", fields), epoch));
  }

  @Override
  public void restore(RouteProgressRegistry registry, Instant now, Consumer<String> log) {
    int next = previous.currentIndex() + 1;
    registry.recordArrival(
        previous.trainName(), previous.routeUuid(), route, next, node, properties, arrived);
    log.accept(
        "SMART_STARTUP_STATION_RESTORED train="
            + previous.trainName()
            + " previousIndex="
            + previous.currentIndex()
            + " index="
            + next
            + " node="
            + node.value());
  }
}
