package org.fetarute.fetaruteTCAddon.company.api;

import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.fetarute.fetaruteTCAddon.call.PendingCallRecord;
import org.fetarute.fetaruteTCAddon.company.model.Line;
import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.company.model.Route;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.model.Station;
import org.fetarute.fetaruteTCAddon.company.model.StationSidingPool;
import org.fetarute.fetaruteTCAddon.company.repository.OperatorHistoryRepository;
import org.fetarute.fetaruteTCAddon.company.repository.OperatorRepository.DuplicateCodeException;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphComponentIndex;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailComponentCautionRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeOverrideRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.LineSpawnMetadata;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableNodes;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableRouteMetadata;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignTextParser;
import org.fetarute.fetaruteTCAddon.display.pids.PidsStationKey;
import org.fetarute.fetaruteTCAddon.display.pids.bulletin.PidsBulletin;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsScreen;
import org.fetarute.fetaruteTCAddon.passport.AchievementLineRename;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;

/** 生成可复核的改码清单。保留实体 UUID 与建图快照，只迁移当前节点、人工区间覆盖和结构化运营引用。 确认时在同一事务内重新生成清单，拒绝预览后新增的直通交路、占码或停靠表变更。 */
public final class OperatorRenameService {
  private final StorageProvider storage;

  private final Optional<Path> dataFolder;

  public OperatorRenameService(StorageProvider storage) {
    this(storage, Optional.empty());
  }

  /** 插件命令传入数据目录，一并核对本服成就规则与回库白名单。 */
  public OperatorRenameService(StorageProvider storage, Optional<Path> dataFolder) {
    this.dataFolder = dataFolder;
    this.storage = storage;
  }

  /** 旧值也参与比较，防止确认时覆盖同事刚改过的配置。 */
  public record Plan(
      Operator operator,
      String code,
      boolean crossCompany,
      Map<RailNodeRecord, RailNodeRecord> nodes,
      Map<RailEdgeOverrideRecord, RailEdgeOverrideRecord> overrides,
      Map<RouteStop, RouteStop> stops,
      Map<Route, Route> accessRoutes,
      Map<Station, Station> stations,
      Map<Line, Line> lines,
      Map<PidsScreen, PidsScreen> screens,
      Map<PidsBulletin, PidsBulletin> bulletins,
      Map<TimetableNodes, TimetableNodes> timetables,
      Map<PendingCallRecord, PendingCallRecord> calls,
      Set<OperatorHistoryRepository.Change> history,
      Map<RailComponentCautionRecord, RailComponentCautionRecord> cautions,
      Optional<AchievementLineRename> achievements,
      InspectorRename inspector,
      Set<UUID> routes,
      Set<String> conflicts) {
    public Plan {
      nodes = Map.copyOf(nodes);
      overrides = Map.copyOf(overrides);
      stops = Map.copyOf(stops);
      accessRoutes = Map.copyOf(accessRoutes);
      stations = Map.copyOf(stations);
      lines = Map.copyOf(lines);
      screens = Map.copyOf(screens);
      bulletins = Map.copyOf(bulletins);
      timetables = Map.copyOf(timetables);
      calls = Map.copyOf(calls);
      history = Set.copyOf(history);
      cautions = Map.copyOf(cautions);
      routes = Set.copyOf(routes);
      conflicts = Set.copyOf(conflicts);
    }

    public boolean canApply(boolean admin) {
      return conflicts.isEmpty() && (admin || !crossCompany);
    }
  }

  /** 旧库重码时无法仅按首段安全改写引用，在生成改码清单前拒绝整个操作。 */
  public static final class AmbiguousSourceException extends StorageException {
    private AmbiguousSourceException(String code) {
      super("原运营商代码有歧义或为系统保留字，无法改码: " + code);
    }
  }

  /** 先验证源代码全服唯一，节点牌和直通交路都只按代码匹配，不查询建牌人或为牌子分配公司。 */
  public Plan preview(UUID operatorId, String code) {
    if (!Operator.validCode(code)) {
      throw new IllegalArgumentException("无效的运营商代码");
    }
    var index = OperatorCodeIndex.load(storage);
    String newKey = Operator.codeKey(code);
    if (index.unique().containsKey(newKey) || index.ambiguous().contains(newKey)) {
      throw new DuplicateCodeException(code);
    }
    Map<UUID, Operator> operators =
        index.all().stream().collect(Collectors.toMap(Operator::id, o -> o));
    Operator op = java.util.Objects.requireNonNull(operators.get(operatorId), "运营商已删除");
    if (Operator.reservedCode(op.code())
        || index.ambiguous().contains(Operator.codeKey(op.code()))) {
      throw new AmbiguousSourceException(op.code());
    }
    var refs = new OperatorCodeReferences(op, code);
    List<Line> lines = storage.lines().listAll();
    List<Station> stations = storage.stations().listAll();
    List<RouteStop> stops = storage.routeStops().listAll();
    Map<UUID, UUID> lineOwners =
        lines.stream().collect(Collectors.toMap(Line::id, Line::operatorId));
    var allRoutes = storage.routes().listAll();
    Map<UUID, UUID> routeOwners =
        allRoutes.stream().collect(Collectors.toMap(r -> r.id(), r -> lineOwners.get(r.lineId())));
    Set<UUID> affected = new HashSet<>();
    Set<UUID> routes = new HashSet<>();
    routeOwners.forEach(
        (id, owner) -> {
          if (operatorId.equals(owner)) {
            routes.add(id);
          }
        });
    Map<RouteStop, RouteStop> stopChanges = new HashMap<>();
    Set<UUID> ownStations =
        stations.stream()
            .filter(s -> s.operatorId().equals(operatorId))
            .map(Station::id)
            .collect(Collectors.toSet());
    for (var s : stops) {
      var updated =
          new RouteStop(
              s.routeId(),
              s.sequence(),
              s.stationId(),
              s.waypointNodeId().map(refs::node),
              s.dwellSeconds(),
              s.passType(),
              s.notes().map(refs::notes));
      if (!s.equals(updated)) {
        stopChanges.put(s, updated);
      }
      if (!s.equals(updated) || s.stationId().filter(ownStations::contains).isPresent()) {
        affected.add(routeOwners.get(s.routeId()));
        routes.add(s.routeId());
      }
    }
    Map<Station, Station> stationChanges = new HashMap<>();
    for (var s : stations) {
      var pools =
          s.sidingPools().stream()
              .map(
                  p ->
                      new StationSidingPool(
                          p.poolId(),
                          p.candidateNodes().stream().map(refs::node).toList(),
                          p.selectionPolicy(),
                          p.capacity(),
                          p.fallbackPolicy()))
              .toList();
      var binding = s.graphNodeId().map(refs::node);
      if (!pools.equals(s.sidingPools()) || !binding.equals(s.graphNodeId())) {
        affected.add(s.operatorId());
        stationChanges.put(
            s,
            new Station(
                s.id(),
                s.code(),
                s.operatorId(),
                s.primaryLineId(),
                s.name(),
                s.secondaryName(),
                s.world(),
                s.location(),
                binding,
                s.amenities(),
                pools,
                s.metadata(),
                s.createdAt(),
                s.updatedAt()));
      }
    }
    Map<Line, Line> lineChanges = new HashMap<>();
    for (var l : lines) {
      if (!l.metadata().containsKey(LineSpawnMetadata.KEY_DEPOTS)) {
        continue;
      }
      var metadata = new HashMap<>(l.metadata());
      metadata.computeIfPresent(LineSpawnMetadata.KEY_DEPOTS, (k, v) -> depots(v, refs::node));
      if (!metadata.equals(l.metadata())) {
        affected.add(l.operatorId());
        routeOwners.forEach(
            (id, owner) -> {
              if (owner.equals(l.operatorId())) {
                routes.add(id);
              }
            });
        lineChanges.put(
            l,
            new Line(
                l.id(),
                l.code(),
                l.operatorId(),
                l.name(),
                l.secondaryName(),
                l.serviceType(),
                l.color(),
                l.status(),
                l.spawnFreqBaselineSec(),
                metadata,
                l.createdAt(),
                l.updatedAt()));
      }
    }
    Set<String> conflicts = new HashSet<>();
    var nodes = nodeChanges(refs, conflicts, storage.railNodes().listAll());
    var overrides = overrideChanges(nodes, conflicts);
    var pids = new PidsOperatorRename(op, code, index);
    var screens = pids.screens(storage.pidsScreens().listAll(), conflicts);
    var bulletins = pids.bulletins(storage.pidsBulletins().listAll());
    Map<TimetableNodes, TimetableNodes> timetables = new HashMap<>();
    var tables = storage.timetables().listNodes();
    var tableOwners =
        tables.stream().collect(Collectors.toMap(TimetableNodes::id, TimetableNodes::operatorId));
    var company = storage.companies().findById(op.companyId()).orElseThrow().code();
    Map<Route, Route> accessRoutes = new HashMap<>();
    for (var route : allRoutes) {
      var metadata = new HashMap<>(route.metadata());
      for (String key :
          List.of(
              TimetableRouteMetadata.KEY_CREATE_ROUTE, TimetableRouteMetadata.KEY_RETURN_ROUTE)) {
        TimetableRouteMetadata.read(metadata, key)
            .filter(ref -> company.equalsIgnoreCase(ref.company()) && refs.matches(ref.operator()))
            .ifPresent(
                ref ->
                    metadata.put(
                        key,
                        new TimetableRouteMetadata.RouteRef(
                                ref.company(), code, ref.line(), ref.route())
                            .format()));
      }
      if (!metadata.equals(route.metadata())) {
        accessRoutes.put(
            route,
            new Route(
                route.id(),
                route.code(),
                route.lineId(),
                route.name(),
                route.secondaryName(),
                route.patternType(),
                route.operationType(),
                route.distanceMeters(),
                route.runtimeSeconds(),
                metadata,
                route.createdAt(),
                route.updatedAt()));
        affected.add(routeOwners.get(route.id()));
        routes.add(route.id());
      }
    }
    for (var table : tables) {
      var updated =
          table.mapNodes(
              refs::node,
              (id, path) -> {
                String[] parts = path.split("/", -1);
                if (parts.length >= 3
                    && refs.matches(parts[1])
                    && (tableOwners.containsKey(id)
                        ? operatorId.equals(tableOwners.get(id))
                        : company.equalsIgnoreCase(parts[0]))) {
                  parts[1] = code;
                  return String.join("/", parts);
                }
                return path;
              });
      if (!updated.equals(table)) {
        timetables.put(table, updated);
        affected.add(table.operatorId());
        table
            .routes()
            .forEach(
                r -> {
                  routes.add(r.baseRouteId());
                  routes.add(r.routeId());
                });
      }
    }
    Map<PendingCallRecord, PendingCallRecord> calls = new HashMap<>();
    for (var call : storage.pendingCalls().listAll()) {
      UUID owner = lineOwners.get(call.lineId());
      var updated =
          call.mapReferences(
              station -> {
                boolean placeholder =
                    station.stationCode().equals("EXTRA")
                        && call.directionKey().startsWith("EXTRA:");
                boolean rename =
                    placeholder
                        ? operatorId.equals(owner) && refs.matches(station.operatorCode())
                        : refs.matches(station.operatorCode());
                return rename ? new PidsStationKey(code, station.stationCode()) : station;
              },
              refs::node,
              operatorCode -> refs.matches(operatorCode) ? code : operatorCode);
      if (!updated.equals(call)) {
        calls.put(call, updated);
        affected.add(owner);
      }
    }
    var mapper = new OperatorHistoryRename(op, code);
    var history = storage.operatorHistory().preview(mapper::passport, mapper::crew);
    var cautions = cautionChanges(nodes, conflicts);
    var achievements =
        dataFolder.flatMap(
            folder ->
                AchievementLineRename.preview(
                    folder,
                    line -> {
                      String[] parts = line.split(":", -1);
                      return parts.length == 2 && refs.matches(parts[0].strip())
                          ? code + ":" + parts[1].strip()
                          : line;
                    }));
    boolean external =
        pids.involvesOtherCompany(screens.keySet())
            || affected.stream()
                .anyMatch(
                    id ->
                        !operators.containsKey(id)
                            || !operators.get(id).companyId().equals(op.companyId()));
    return new Plan(
        op,
        code,
        external,
        nodes,
        overrides,
        stopChanges,
        accessRoutes,
        stationChanges,
        lineChanges,
        screens,
        bulletins,
        timetables,
        calls,
        history,
        cautions,
        achievements,
        InspectorRename.preview(storage.inspectorDepots(), dataFolder, refs, conflicts),
        routes,
        conflicts);
  }

  /** 保留禁用的车库、权重、旧字段拼写和扩展属性。 */
  private static Object depots(Object value, UnaryOperator<String> mapper) {
    if (value instanceof String s) {
      return mapper.apply(s);
    }
    if (value instanceof List<?> list) {
      return list.stream().map(v -> depots(v, mapper)).toList();
    }
    if (value instanceof Map<?, ?> map) {
      Map<Object, Object> copy = new LinkedHashMap<>(map);
      for (String key : List.of("nodeId", "node", "id")) {
        if (map.get(key) instanceof String s && !s.isBlank()) {
          copy.put(key, mapper.apply(s));
          break;
        }
      }
      return copy;
    }
    return value;
  }

  private static Map<RailNodeRecord, RailNodeRecord> nodeChanges(
      OperatorCodeReferences refs, Set<String> conflicts, List<RailNodeRecord> nodes) {
    Set<String> taken = new HashSet<>();
    nodes.forEach(n -> taken.add(n.nodeId().value().toLowerCase(java.util.Locale.ROOT)));
    Map<RailNodeRecord, RailNodeRecord> result = new HashMap<>();
    for (var n : nodes) {
      if (n.nodeType() != NodeType.STATION
          && n.nodeType() != NodeType.DEPOT
          && n.nodeType() != NodeType.WAYPOINT) {
        continue;
      }
      String id = refs.node(n.nodeId().value());
      if (id.equals(n.nodeId().value())) {
        continue;
      }
      if (!taken.add(id.toLowerCase(java.util.Locale.ROOT))) {
        conflicts.add(id);
      }
      var def = SignTextParser.parseWaypointLike(id, n.nodeType()).orElseThrow();
      result.put(
          n,
          new RailNodeRecord(
              n.worldId(),
              def.nodeId(),
              n.nodeType(),
              n.x(),
              n.y(),
              n.z(),
              def.trainCartsDestination(),
              def.waypointMetadata(),
              n.doorDirection()));
    }
    return result;
  }

  /** 分量限速以最小节点名为键。改名可能改变排序，必须在原分量内重新取最小值。 */
  private Map<RailComponentCautionRecord, RailComponentCautionRecord> cautionChanges(
      Map<RailNodeRecord, RailNodeRecord> nodes, Set<String> conflicts) {
    Map<RailComponentCautionRecord, RailComponentCautionRecord> result = new HashMap<>();
    for (UUID world :
        nodes.keySet().stream().map(RailNodeRecord::worldId).collect(Collectors.toSet())) {
      var cautions = storage.railComponentCautions().listByWorld(world);
      if (cautions.isEmpty()) {
        continue;
      }
      var built = storage.railSnapshotNodes().listByWorld(world);
      var graph =
          RailGraphService.buildGraphFromRecords(
              built.isEmpty() ? storage.railNodes().listByWorld(world) : built,
              storage.railEdges().listByWorld(world));
      Map<String, String> ids = new HashMap<>();
      nodes.forEach(
          (old, next) -> {
            if (world.equals(old.worldId())) {
              ids.put(old.nodeId().value(), next.nodeId().value());
            }
          });
      Map<String, String> minima = new HashMap<>();
      RailGraphComponentIndex.fromGraph(graph)
          .snapshot()
          .forEach(
              (id, component) ->
                  minima.merge(
                      component,
                      ids.getOrDefault(id.value(), id.value()),
                      java.util.function.BinaryOperator.minBy(String::compareTo)));
      Set<String> taken = new HashSet<>();
      for (var row : cautions) {
        String key =
            minima.getOrDefault(
                row.componentKey(), ids.getOrDefault(row.componentKey(), row.componentKey()));
        if (!taken.add(key)) {
          conflicts.add(key);
        }
        if (!key.equals(row.componentKey())) {
          result.put(
              row,
              new RailComponentCautionRecord(
                  world, key, row.cautionSpeedBlocksPerSecond(), row.updatedAt()));
        }
      }
    }
    return result;
  }

  private Map<RailEdgeOverrideRecord, RailEdgeOverrideRecord> overrideChanges(
      Map<RailNodeRecord, RailNodeRecord> nodes, Set<String> conflicts) {
    Map<UUID, Map<NodeId, NodeId>> ids = new HashMap<>();
    nodes.forEach(
        (a, b) ->
            ids.computeIfAbsent(a.worldId(), k -> new HashMap<>()).put(a.nodeId(), b.nodeId()));
    Map<RailEdgeOverrideRecord, RailEdgeOverrideRecord> result = new HashMap<>();
    ids.forEach(
        (world, changes) -> {
          Set<EdgeId> taken = new HashSet<>();
          for (var o : storage.railEdgeOverrides().listByWorld(world)) {
            var edge = o.edgeId();
            NodeId a = changes.getOrDefault(edge.a(), edge.a()),
                b = changes.getOrDefault(edge.b(), edge.b());
            if (a.equals(b)) {
              conflicts.add(edge.toString());
              continue;
            }
            var id = EdgeId.undirected(a, b);
            if (!taken.add(id)) {
              conflicts.add(id.toString());
            }
            if (!edge.equals(id)) {
              result.put(
                  o,
                  new RailEdgeOverrideRecord(
                      world,
                      id,
                      o.speedLimitBlocksPerSecond(),
                      o.tempSpeedLimitBlocksPerSecond(),
                      o.tempSpeedLimitUntil(),
                      o.blockedManual(),
                      o.blockedUntil(),
                      o.updatedAt()));
            }
          }
        });
    return result;
  }

  /** 调用方在主线程写牌并负责失败补偿。数据库提交前必须再次核对权限和清单。 */
  public void commit(Plan plan, boolean admin, Runnable writeSigns) {
    storage
        .transactionManager()
        .execute(
            () -> {
              Operator o = plan.operator();
              if (!plan.canApply(admin) || !plan.equals(preview(o.id(), plan.code()))) {
                throw new StorageException("改码预览已失效");
              }
              storage
                  .operators()
                  .save(
                      new Operator(
                          o.id(),
                          plan.code(),
                          o.companyId(),
                          o.name(),
                          o.secondaryName(),
                          o.colorTheme(),
                          o.priority(),
                          o.description(),
                          o.metadata(),
                          o.createdAt(),
                          Instant.now()));
              plan.stations().values().forEach(storage.stations()::save);
              plan.lines().values().forEach(storage.lines()::save);
              plan.accessRoutes().values().forEach(storage.routes()::save);
              storage.routeStops().updateReferences(plan.stops().values());
              plan.screens().values().forEach(storage.pidsScreens()::save);
              plan.bulletins().values().forEach(storage.pidsBulletins()::save);
              storage.timetables().renameNodes(plan.timetables());
              storage.operatorHistory().apply(plan.history());
              plan.inspector().apply(storage.inspectorDepots());
              var cautions = storage.railComponentCautions();
              plan.cautions()
                  .keySet()
                  .forEach(old -> cautions.delete(old.worldId(), old.componentKey()));
              plan.cautions().values().forEach(cautions::upsert);
              plan.calls().values().forEach(storage.pendingCalls()::save);
              storage.railNodes().renameNodes(plan.nodes());
              plan.overrides()
                  .forEach(
                      (old, next) -> {
                        storage.railEdgeOverrides().delete(old.worldId(), old.edgeId());
                        storage.railEdgeOverrides().upsert(next);
                      });
              writeSigns.run();
              return true;
            });
  }
}
