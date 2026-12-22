package org.fetarute.fetaruteTCAddon.call;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.model.Route;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistPlanService;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteCouplingDirectives;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache.RouteRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TerminalKeyResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.DepotSpawnPattern;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnDirectiveParser;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;

/** 加开单独占一份交路快照。沿用正式交路的存储与运行时索引，使出库、逐站推进、ETA 和站牌看到同一份停靠表。 */
public final class ExtraRouteBook {
  private ExtraRouteBook() {}

  /** 仅支持从车库到车库的一次性任务，不允许加解编把临时车转交给其他交路。 */
  public static boolean complete(List<RouteStop> stops) {
    return stops.size() >= 2
        && depot(stops.get(0), "CRET")
        && depot(stops.get(stops.size() - 1), "DSTY")
        && stops.stream()
            .noneMatch(
                stop ->
                    RouteCouplingDirectives.rawCouple(stop).isPresent()
                        || RouteCouplingDirectives.rawDecouple(stop).isPresent());
  }

  private static boolean depot(RouteStop stop, String directive) {
    return SpawnDirectiveParser.findDirectiveTarget(stop, directive)
        .filter(
            target ->
                SpawnDirectiveParser.dynamicDepot(target).isPresent()
                    || (target.split(":").length == 4
                        && TerminalKeyResolver.isDepotNode(NodeId.of(target))))
        .isPresent();
  }

  /** 只继承车型与旅客种别。原交路的经由、里程、运行时分和自动排班参数不适用于新路径。 */
  static Route snapshot(Route source, UUID id, Instant now) {
    Map<String, Object> metadata = new HashMap<>();
    metadata.put("extra_book_source", source.id().toString());
    metadata.put("spawn_enabled", false);
    for (String key :
        List.of(ConsistPlanService.ROUTE_METADATA_KEY, DepotSpawnPattern.ROUTE_METADATA_KEY)) {
      if (source.metadata().containsKey(key)) {
        metadata.put(key, source.metadata().get(key));
      }
    }
    return new Route(
        id,
        Route.bookCode(id),
        source.lineId(),
        source.name(),
        source.secondaryName(),
        source.patternType(),
        RouteOperationType.OPERATION,
        Optional.empty(),
        Optional.empty(),
        metadata,
        now,
        now);
  }

  /** 以解析时新建的 UUID 保存整本书。拒绝复用已有交路的主键，避免仓库的 upsert 改写原表。 */
  static Optional<RouteRecord> install(
      StorageProvider storage,
      RouteDefinitionCache cache,
      RouteRecord base,
      List<RouteStop> stops,
      Instant now) {
    if (!complete(stops) || base.route().bookSource().isPresent()) {
      return Optional.empty();
    }
    UUID id = stops.get(0).routeId();
    for (int i = 0; i < stops.size(); i++) {
      if (!id.equals(stops.get(i).routeId()) || stops.get(i).sequence() != i) {
        return Optional.empty();
      }
    }
    Route route = snapshot(base.route(), id, now);
    boolean inserted =
        storage
            .transactionManager()
            .execute(
                () -> {
                  if (storage.routes().findById(id).isPresent()
                      || storage
                          .routes()
                          .findByLineAndCode(route.lineId(), route.code())
                          .isPresent()) {
                    return false;
                  }
                  storage.routes().save(route);
                  stops.forEach(storage.routeStops()::save);
                  return true;
                });
    if (!inserted) {
      return Optional.empty();
    }
    RouteRecord record = new RouteRecord(base.operator(), base.line(), route);
    boolean ready = false;
    try {
      ready =
          cache
              .refresh(storage, base.operator(), base.line(), route)
              .filter(def -> def.waypoints().size() == stops.size())
              .isPresent();
      return ready ? Optional.of(record) : Optional.empty();
    } finally {
      if (!ready) {
        remove(storage, cache, record);
      }
    }
  }

  /** 删除前同时核对缓存与库中的快照身份。只在撤单或确认票和车均已消失后调用。 */
  static void remove(StorageProvider storage, RouteDefinitionCache cache, RouteRecord record) {
    Route route = record.route();
    if (route.bookSource().isEmpty()) {
      return;
    }
    boolean removed =
        storage
            .transactionManager()
            .execute(
                () -> {
                  // 查不到待派记录才能删，读库异常交由事务回滚，等待下次扫描。
                  if (storage.pendingCalls().listAll().stream()
                      .anyMatch(call -> call.id().equals(route.id()))) {
                    return false;
                  }
                  var stored = storage.routes().findById(route.id());
                  if (stored.isEmpty()) {
                    return true;
                  }
                  if (!stored.get().bookSource().equals(route.bookSource())) {
                    return false;
                  }
                  storage.routeStops().deleteAll(route.id());
                  storage.routes().delete(route.id());
                  return true;
                });
    if (removed) {
      cache.remove(record.operator(), record.line(), route);
    }
  }
}
