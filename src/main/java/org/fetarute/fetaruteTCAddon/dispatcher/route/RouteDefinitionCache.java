package org.fetarute.fetaruteTCAddon.dispatcher.route;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.fetarute.fetaruteTCAddon.company.api.OperatorCodeIndex;
import org.fetarute.fetaruteTCAddon.company.model.Line;
import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.company.model.Route;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.model.Station;
import org.fetarute.fetaruteTCAddon.company.repository.LineRepository;
import org.fetarute.fetaruteTCAddon.company.repository.RouteRepository;
import org.fetarute.fetaruteTCAddon.company.repository.RouteStopRepository;
import org.fetarute.fetaruteTCAddon.company.repository.StationRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.DynamicStopMatcher.DynamicSpec;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;

/**
 * RouteDefinition 的内存缓存，负责从数据库恢复线路节点序列，并提供 code 组合检索。
 *
 * <p>RouteStop 会按 sequence 排序；优先使用 {@code waypointNodeId}，其次使用 Station.graphNodeId。
 */
public final class RouteDefinitionCache {

  private final java.util.concurrent.atomic.AtomicLong revision =
      new java.util.concurrent.atomic.AtomicLong();
  private final Consumer<String> debugLogger;
  private final Consumer<String> invalidDefinitionLogger;
  private final ConcurrentMap<UUID, RouteDefinition> cache = new ConcurrentHashMap<>();
  private final ConcurrentMap<RouteCodeKey, RouteDefinition> codeCache = new ConcurrentHashMap<>();
  private final ConcurrentMap<String, List<RouteStop>> stopCache = new ConcurrentHashMap<>();
  private final ConcurrentMap<UUID, RouteEntry> entryCache = new ConcurrentHashMap<>();
  private final ConcurrentMap<String, UUID> uuidByRouteKey = new ConcurrentHashMap<>();
  private volatile Set<String> ambiguousOperators = Set.of();
  private final List<Runnable> changeListeners = new CopyOnWriteArrayList<>();

  public RouteDefinitionCache(Consumer<String> debugLogger) {
    this(debugLogger, debugLogger);
  }

  /**
   * @param debugLogger 缓存加载诊断
   * @param invalidDefinitionLogger 存量非法定义的告警；生产环境应使用不受 debug 开关控制的日志
   */
  public RouteDefinitionCache(
      Consumer<String> debugLogger, Consumer<String> invalidDefinitionLogger) {
    this.debugLogger = debugLogger != null ? debugLogger : message -> {};
    this.invalidDefinitionLogger =
        invalidDefinitionLogger != null ? invalidDefinitionLogger : this.debugLogger;
  }

  /** 根据 routeId 获取缓存定义。 */
  public Optional<RouteDefinition> findById(UUID routeId) {
    Objects.requireNonNull(routeId, "routeId");
    return Optional.ofNullable(cache.get(routeId));
  }

  /** 旧库同码时禁止按裸代码反查，优先级回退也不能绕过此检查。 */
  public boolean ambiguousOperator(String code) {
    return code != null && ambiguousOperators.contains(Operator.codeKey(code));
  }

  /** 根据 operator/line/route code 获取缓存定义。 */
  public Optional<RouteDefinition> findByCodes(
      String operatorCode, String lineCode, String routeCode) {
    RouteCodeKey key = RouteCodeKey.of(operatorCode, lineCode, routeCode);
    if (key == null) {
      return Optional.empty();
    }
    return Optional.ofNullable(codeCache.get(key));
  }

  /** 返回 RouteDefinition 全量快照（只读）。 */
  public Map<UUID, RouteDefinition> snapshot() {
    return Map.copyOf(cache);
  }

  /**
   * 交路所属的运营商、线路与交路实体（与 {@link #findById} 同时写入、同时移除）。
   *
   * <p>运营类型（{@code pattern_type}）、交路阶段（{@code operation_type}）与所属线路都从这里取，不必再查库。
   */
  public Optional<RouteRecord> findRecord(UUID routeId) {
    if (routeId == null) {
      return Optional.empty();
    }
    return Optional.ofNullable(entryCache.get(routeId)).map(RouteEntry::record);
  }

  /**
   * 全部交路条目：每条交路的定义、归属与停靠表是同一次写入的，彼此一致。
   *
   * <p>要同时用到这三样时读这里，不要分别调 {@link #snapshot}、{@link #findRecord}、{@link #listStops}——
   * 三次读之间缓存可能被刷新，拿到的会是不同版本。
   */
  public Collection<RouteEntry> entries() {
    return List.copyOf(entryCache.values());
  }

  /** 按 UUID 一次读取定义、交路属性和停靠表，避免换图时混用两个版本的授权信息。 */
  public Optional<RouteEntry> findEntry(UUID routeId) {
    return Optional.ofNullable(entryCache.get(routeId));
  }

  /** 由 {@link RouteDefinition#id()} 反查交路 UUID。 */
  public Optional<UUID> findUuid(RouteId routeId) {
    if (routeId == null || routeId.value() == null) {
      return Optional.empty();
    }
    return Optional.ofNullable(uuidByRouteKey.get(normalizeRouteId(routeId.value())));
  }

  /**
   * 注册缓存变更监听：{@link #reload}、{@link #refresh}、{@link #remove}、{@link #clear} 之后同步回调。
   *
   * <p>车站索引靠它在交路变化时立即重算停靠线路；回调里抛的异常只记日志，不影响缓存本身。
   */
  public void addChangeListener(Runnable listener) {
    if (listener != null) {
      changeListeners.add(listener);
    }
  }

  /** 移除变更监听。 */
  public void removeChangeListener(Runnable listener) {
    changeListeners.remove(listener);
  }

  /** 获取指定线路的 RouteStop 列表（按 sequence 排序）。 */
  /**
   * 获取 Route 的有效 RouteStop 列表（与 waypoints 索引对齐）。
   *
   * <p>返回的列表只包含有 nodeId 的 RouteStop，索引与 {@link RouteDefinition#waypoints()} 一一对应。
   */
  public List<RouteStop> listStops(RouteId routeId) {
    if (routeId == null || routeId.value() == null) {
      return List.of();
    }
    return stopCache.getOrDefault(normalizeRouteId(routeId.value()), List.of());
  }

  /**
   * 按 waypoints 索引获取对应的 RouteStop。
   *
   * <p>索引与 {@link RouteDefinition#waypoints()} 对齐：{@code findStop(routeId, i)} 返回 {@code
   * waypoints().get(i)} 对应的 RouteStop。
   *
   * @param routeId 路线 ID
   * @param waypointIndex waypoints 数组的索引
   * @return 对应的 RouteStop，找不到时返回 empty
   */
  public Optional<RouteStop> findStop(RouteId routeId, int waypointIndex) {
    if (routeId == null || waypointIndex < 0) {
      return Optional.empty();
    }
    List<RouteStop> stops = listStops(routeId);
    if (waypointIndex >= stops.size()) {
      return Optional.empty();
    }
    return Optional.ofNullable(stops.get(waypointIndex));
  }

  /** 清空所有缓存。 */
  public void clear() {
    ambiguousOperators = Set.of();
    cache.clear();
    codeCache.clear();
    stopCache.clear();
    entryCache.clear();
    uuidByRouteKey.clear();
    fireChanged();
  }

  /**
   * 从数据库加载所有 Route 与 RouteStop，构建节点序列缓存。
   *
   * <p>仅保留节点数量不少于 2 的线路。
   */
  public void reload(StorageProvider provider) {
    Objects.requireNonNull(provider, "provider");

    OperatorCodeIndex operators = OperatorCodeIndex.load(provider);
    LineRepository lines = provider.lines();
    RouteRepository routes = provider.routes();
    RouteStopRepository routeStops = provider.routeStops();
    StationRepository stations = provider.stations();

    // 先在旁边建好，再整体替换：重载期间其他线程读到的是新旧混合，但不会读到空缓存或半条交路。
    Map<UUID, List<Route>> books =
        routes.listBookRoutes().stream()
            .collect(java.util.stream.Collectors.groupingBy(Route::lineId));
    Staging staging = new Staging();
    List<String> disabled = new ArrayList<>();
    int loaded = 0;
    for (Operator operator : operators.all()) {
      boolean ambiguous = operators.ambiguous().contains(Operator.codeKey(operator.code()));
      for (Line line : lines.listByOperator(operator.id())) {
        if (line == null) {
          continue;
        }
        List<Route> byLine = new ArrayList<>(routes.listByLine(line.id()));
        byLine.addAll(books.getOrDefault(line.id(), List.of()));
        for (Route route : byLine) {
          if (route == null) {
            continue;
          }
          List<RouteStop> stops = routeStops.listByRoute(route.id());
          Optional<RouteDefinition> definitionOpt =
              buildDefinition(operator, line, route, stops, stations, ambiguous, disabled::add);
          if (definitionOpt.isEmpty()) {
            continue;
          }
          RouteDefinition definition = definitionOpt.get();
          // 使用 filterStopsWithNodeId 保持 stopCache 索引与 waypoints 对齐
          List<RouteStop> aligned =
              List.copyOf(filterStopsWithNodeId(sortedStops(stops), stations));
          staging.put(definition, operator, line, route, aligned, ambiguous);
          loaded++;
        }
      }
    }
    ambiguousOperators = operators.ambiguous();
    replaceContents(stopCache, staging.stops);
    replaceContents(cache, staging.definitions);
    replaceContents(codeCache, staging.codes);
    replaceContents(uuidByRouteKey, staging.uuids);
    replaceContents(entryCache, staging.entries);
    debugLogger.accept("加载 RouteDefinition 缓存完成: routes=" + loaded);
    if (!disabled.isEmpty()) {
      invalidDefinitionLogger.accept(
          "有 " + disabled.size() + " 条交路因停靠点写法无效已停用，修正后重载即可恢复: " + String.join("；", disabled));
    }
    fireChanged();
  }

  /**
   * 按指定 Route 增量刷新缓存。
   *
   * <p>若节点数量不足，会移除已有缓存。
   */
  public Optional<RouteDefinition> refresh(
      StorageProvider provider, Operator operator, Line line, Route route) {
    Objects.requireNonNull(provider, "provider");
    Objects.requireNonNull(operator, "operator");
    Objects.requireNonNull(line, "line");
    Objects.requireNonNull(route, "route");
    boolean ambiguous = ambiguousOperator(operator.code());
    List<RouteStop> stops = provider.routeStops().listByRoute(route.id());
    StationRepository stations = provider.stations();
    Optional<RouteDefinition> definitionOpt =
        buildDefinition(
            operator,
            line,
            route,
            stops,
            stations,
            ambiguous,
            reason -> invalidDefinitionLogger.accept("交路因停靠点写法无效已停用: " + reason));
    RouteCodeKey codeKey = RouteCodeKey.of(operator.code(), line.code(), route.code());
    if (definitionOpt.isPresent()) {
      RouteDefinition definition = definitionOpt.get();
      cache.put(route.id(), definition);
      if (codeKey != null && !ambiguous) {
        codeCache.put(codeKey, definition);
      }
      // 使用 filterStopsWithNodeId 保持 stopCache 索引与 waypoints 对齐
      List<RouteStop> aligned = List.copyOf(filterStopsWithNodeId(sortedStops(stops), stations));
      String routeKey = normalizeRouteId(definition.id().value());
      stopCache.put(routeKey, aligned);
      uuidByRouteKey.put(routeKey, route.id());
      entryCache.put(
          route.id(),
          new RouteEntry(route.id(), definition, new RouteRecord(operator, line, route), aligned));
    } else {
      cache.remove(route.id());
      if (codeKey != null) {
        codeCache.remove(codeKey);
      }
      String routeKey = normalizeRouteId(routeKey(operator, line, route, ambiguous));
      stopCache.remove(routeKey);
      entryCache.remove(route.id());
      uuidByRouteKey.remove(routeKey);
    }
    fireChanged();
    return definitionOpt;
  }

  /** 从缓存中移除指定 Route 定义。 */
  public void remove(Operator operator, Line line, Route route) {
    if (operator == null || line == null || route == null) {
      return;
    }
    cache.remove(route.id());
    RouteCodeKey codeKey = RouteCodeKey.of(operator.code(), line.code(), route.code());
    if (codeKey != null) {
      codeCache.remove(codeKey);
    }
    String routeKey =
        normalizeRouteId(routeKey(operator, line, route, ambiguousOperator(operator.code())));
    stopCache.remove(routeKey);
    entryCache.remove(route.id());
    uuidByRouteKey.remove(routeKey);
    fireChanged();
  }

  private static <K, V> void replaceContents(ConcurrentMap<K, V> target, Map<K, V> next) {
    target.keySet().retainAll(next.keySet());
    target.putAll(next);
  }

  /** 重载时在旁边建的新内容。 */
  private static final class Staging {
    private final Map<UUID, RouteDefinition> definitions = new HashMap<>();
    private final Map<RouteCodeKey, RouteDefinition> codes = new HashMap<>();
    private final Map<String, List<RouteStop>> stops = new HashMap<>();
    private final Map<String, UUID> uuids = new HashMap<>();
    private final Map<UUID, RouteEntry> entries = new HashMap<>();

    private void put(
        RouteDefinition definition,
        Operator operator,
        Line line,
        Route route,
        List<RouteStop> aligned,
        boolean ambiguous) {
      definitions.put(route.id(), definition);
      RouteCodeKey codeKey = RouteCodeKey.of(operator.code(), line.code(), route.code());
      if (codeKey != null && !ambiguous) {
        codes.put(codeKey, definition);
      }
      String routeKey = normalizeRouteId(definition.id().value());
      stops.put(routeKey, aligned);
      uuids.put(routeKey, route.id());
      entries.put(
          route.id(),
          new RouteEntry(route.id(), definition, new RouteRecord(operator, line, route), aligned));
    }
  }

  /**
   * 一条交路的定义、归属与停靠表（同一次写入）。
   *
   * @param routeId 交路 UUID
   * @param definition 交路定义
   * @param record 归属与交路实体
   * @param stops 与 {@code definition.waypoints()} 下标对齐的停靠表（即 {@link #listStops} 的返回值）
   */
  public record RouteEntry(
      UUID routeId, RouteDefinition definition, RouteRecord record, List<RouteStop> stops) {
    public RouteEntry {
      Objects.requireNonNull(routeId, "routeId");
      Objects.requireNonNull(definition, "definition");
      Objects.requireNonNull(record, "record");
      stops = List.copyOf(stops);
    }
  }

  /** 每次发布变更递增。后台预览只在同一缓存实例、同一修订号上生效，确认时无需重新散列全体交路。 */
  public long revision() {
    return revision.get();
  }

  private void fireChanged() {
    revision.incrementAndGet();
    for (Runnable listener : changeListeners) {
      try {
        listener.run();
      } catch (RuntimeException ex) {
        debugLogger.accept("RouteDefinition 变更监听失败: " + ex);
      }
    }
  }

  /**
   * 交路的归属与实体快照。
   *
   * @param operator 所属运营商
   * @param line 所属线路
   * @param route 交路实体（含 {@code patternType} 运营类型与 {@code operationType} 交路阶段）
   */
  public record RouteRecord(Operator operator, Line line, Route route) {
    public RouteRecord {
      Objects.requireNonNull(operator, "operator");
      Objects.requireNonNull(line, "line");
      Objects.requireNonNull(route, "route");
    }
  }

  /**
   * 构建单条 RouteDefinition，并统计解析过程中的异常情况用于日志输出。
   *
   * <p>优先使用 waypoint nodeId；若为站点，则读取 Station.graphNodeId。
   *
   * @param disabled 因写法无效停用整条交路时，收到“交路码（第 N 个停靠点 原因）”一句
   */
  private Optional<RouteDefinition> buildDefinition(
      Operator operator,
      Line line,
      Route route,
      List<RouteStop> stops,
      StationRepository stations,
      boolean ambiguous,
      Consumer<String> disabled) {
    if (operator == null || line == null || route == null) {
      return Optional.empty();
    }
    if (stops == null || stops.isEmpty()) {
      debugLogger.accept(
          "跳过线路定义(无停靠): route="
              + route.code()
              + " id="
              + route.id()
              + " op="
              + operator.code()
              + " line="
              + line.code());
      return Optional.empty();
    }
    List<RouteStop> sorted = sortedStops(stops);
    List<NodeId> nodes = new ArrayList<>();
    int totalStops = sorted.size();
    int waypointStops = 0;
    int stationStops = 0;
    int dynamicStops = 0;
    int missingStation = 0;
    int missingStationGraph = 0;
    for (RouteStop stop : sorted) {
      if (stop == null) {
        continue;
      }
      if (DynamicStopMatcher.isDynamicStop(stop)
          && DynamicStopMatcher.parseDynamicSpec(stop).isEmpty()) {
        debugLogger.accept(
            "停用线路定义(无效 DYNAMIC): route="
                + route.code()
                + " id="
                + route.id()
                + " sequence="
                + stop.sequence()
                + " reason=invalid-dynamic-syntax notes="
                + stop.notes().orElse(""));
        disabled.accept(
            RouteCodeKey.formatRouteId(operator.code(), line.code(), route.code(), route.id())
                + "（第 "
                + stop.sequence()
                + " 个停靠点 DYNAMIC 写法无效: "
                + stop.notes().orElse("").replace('\n', ' ').trim()
                + "）");
        return Optional.empty();
      }
      Optional<NodeId> nodeIdOpt = resolveNodeId(stop, stations);
      if (stop.waypointNodeId().isPresent()) {
        waypointStops++;
      } else if (stop.stationId().isPresent()) {
        stationStops++;
        if (nodeIdOpt.isEmpty()) {
          Optional<Station> stationOpt = stations.findById(stop.stationId().get());
          if (stationOpt.isEmpty()) {
            missingStation++;
          } else if (stationOpt.get().graphNodeId().isEmpty()) {
            missingStationGraph++;
          }
        }
      } else if (DynamicStopMatcher.isDynamicStop(stop)) {
        dynamicStops++;
      }
      nodeIdOpt.ifPresent(nodes::add);
    }
    // 临时交路按保存的站序恢复进度，丢失任一节点都不能缩短路径后继续运行。
    if (route.bookSource().isPresent() && nodes.size() != totalStops) {
      disabled.accept(route.code() + "（一次性交路节点不完整）");
      return Optional.empty();
    }
    if (nodes.size() < 2) {
      debugLogger.accept(
          "跳过线路定义(节点不足): route="
              + route.code()
              + " id="
              + route.id()
              + " op="
              + operator.code()
              + " line="
              + line.code()
              + " stops="
              + totalStops
              + " resolved="
              + nodes.size()
              + " waypointStops="
              + waypointStops
              + " stationStops="
              + stationStops
              + " dynamicStops="
              + dynamicStops
              + " missingStation="
              + missingStation
              + " missingStationGraph="
              + missingStationGraph);
      return Optional.empty();
    }
    // 停靠表和 UUID 反查都用 RouteId 作键，旧库同码运营商必须连这两张表一起隔离。
    RouteId routeKey = RouteId.of(routeKey(operator, line, route, ambiguous));
    RouteLifecycleMode lifecycleMode = RouteDefinition.resolveMode(sorted);
    RouteMetadata metadata =
        RouteMetadata.of(operator.code(), line.code(), route.code(), route.name());
    return Optional.of(new RouteDefinition(routeKey, nodes, Optional.of(metadata), lifecycleMode));
  }

  private List<RouteStop> sortedStops(List<RouteStop> stops) {
    if (stops == null || stops.isEmpty()) {
      return List.of();
    }
    List<RouteStop> sorted = new ArrayList<>(stops);
    sorted.sort(Comparator.comparingInt(RouteStop::sequence));
    return sorted;
  }

  /**
   * 过滤并返回只有有效 nodeId 的 RouteStop（与 waypoints 索引对齐）。
   *
   * <p>RouteStop 只有在 waypointNodeId 存在或 stationId 对应的 Station 有 graphNodeId 或 DYNAMIC 可解析时， 才会加入
   * waypoints；此处使用相同的判定逻辑以保持索引一致。
   *
   * @param stops 原始 RouteStop 列表（已排序）
   * @param stations Station 仓库（用于解析 stationId → graphNodeId）
   * @return 与 waypoints 索引对齐的有效 RouteStop 列表
   */
  private List<RouteStop> filterStopsWithNodeId(List<RouteStop> stops, StationRepository stations) {
    if (stops == null || stops.isEmpty()) {
      return List.of();
    }
    List<RouteStop> result = new ArrayList<>();
    for (RouteStop stop : stops) {
      if (stop == null) {
        continue;
      }
      Optional<NodeId> nodeIdOpt = resolveNodeId(stop, stations);
      if (nodeIdOpt.isPresent()) {
        result.add(stop);
      }
    }
    return result;
  }

  private Optional<NodeId> resolveNodeId(RouteStop stop, StationRepository stations) {
    if (stop == null) {
      return Optional.empty();
    }
    if (stop.waypointNodeId().isPresent()) {
      return Optional.of(NodeId.of(stop.waypointNodeId().get()));
    }
    if (stop.stationId().isPresent()) {
      Optional<Station> stationOpt = stations.findById(stop.stationId().get());
      if (stationOpt.isEmpty()) {
        return Optional.empty();
      }
      Station station = stationOpt.get();
      if (station.graphNodeId().isEmpty()) {
        return Optional.empty();
      }
      return Optional.of(NodeId.of(station.graphNodeId().get()));
    }
    // 尝试从 DYNAMIC 指令解析占位 NodeId
    Optional<DynamicSpec> specOpt = DynamicStopMatcher.parseDynamicSpec(stop);
    if (specOpt.isPresent()) {
      DynamicSpec spec = specOpt.get();
      return Optional.of(NodeId.of(spec.toPlaceholderNodeId()));
    }
    return Optional.empty();
  }

  private static String routeKey(Operator operator, Line line, Route route, boolean ambiguous) {
    return ambiguous
        ? route.id().toString()
        : RouteCodeKey.formatRouteId(operator.code(), line.code(), route.code(), route.id());
  }

  private record RouteCodeKey(String operatorCode, String lineCode, String routeCode) {

    static RouteCodeKey of(String operatorCode, String lineCode, String routeCode) {
      String operator = normalize(operatorCode);
      String line = normalize(lineCode);
      String route = normalize(routeCode);
      if (operator == null || line == null || route == null) {
        return null;
      }
      return new RouteCodeKey(operator, line, route);
    }

    static String formatRouteId(
        String operatorCode, String lineCode, String routeCode, UUID fallback) {
      String operator = trim(operatorCode);
      String line = trim(lineCode);
      String route = trim(routeCode);
      if (operator == null || line == null || route == null) {
        return fallback != null ? fallback.toString() : "UNKNOWN";
      }
      return operator + ":" + line + ":" + route;
    }

    private static String normalize(String raw) {
      String trimmed = trim(raw);
      if (trimmed == null) {
        return null;
      }
      return trimmed.toLowerCase(java.util.Locale.ROOT);
    }

    private static String trim(String raw) {
      if (raw == null) {
        return null;
      }
      String trimmed = raw.trim();
      if (trimmed.isEmpty()) {
        return null;
      }
      return trimmed;
    }

    @Override
    public String toString() {
      return operatorCode + ":" + lineCode + ":" + routeCode;
    }
  }

  private static String normalizeRouteId(String raw) {
    if (raw == null || raw.isBlank()) {
      return "";
    }
    return raw.trim().toLowerCase(java.util.Locale.ROOT);
  }
}
