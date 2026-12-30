package org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn;

import com.bergerkiller.bukkit.common.entity.CommonEntityType;
import com.bergerkiller.bukkit.tc.TrainCarts;
import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartMemberStore;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.controller.components.RailState;
import com.bergerkiller.bukkit.tc.controller.spawnable.SpawnableGroup;
import com.bergerkiller.bukkit.tc.controller.spawnable.SpawnableGroup.SpawnLocationList;
import com.bergerkiller.bukkit.tc.controller.spawnable.SpawnableGroup.SpawnMode;
import com.bergerkiller.bukkit.tc.utils.TrackWalkingPoint;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.EntityType;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.company.model.Route;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.coupler.CarTags;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.CompositeSpawnPattern;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockIds;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.TrainCartsAutoBlockTrackProbe;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.TrainCartsRailBlockAccess;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.route.DynamicStopMatcher;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteCouplingDirectives;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDestinationResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteLineChanges;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RouteProgressRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainSpawnTagInitializer;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainTagHelper;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.SpawnMotionTags;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.CouplingPlanner;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.fetarute.fetaruteTCAddon.integration.tcc.TccNodePositions;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;

/**
 * TrainCarts 实际出车实现：查找锚点轨道并生成物理编组，再把可失败的 tags/warm-up 初始化延后交给上层事务执行。
 *
 * <p>注意：本类不负责闭塞门控与队列；上层 TicketAssigner 决定“何时允许 spawn”。
 */
public final class TrainCartsDepotSpawner implements DepotSpawner {

  private static final long DEPOT_CHUNK_TICKET_TICKS = 200L;

  /** 车库和区间生成共用的预加载票，覆盖后续发车重试。 */
  private static final long PRELOAD_TICKET_TICKS = 600L;

  /** TrainCarts 生成时每节车周围加载几圈区块（{@code SpawnLocationList#loadChunks}）。 */
  static final int TC_SPAWN_CHUNK_RADIUS = 2;

  /** 区间生成点附近这么多格内有玩家就不生成：车不能凭空出现在玩家眼前。 */
  public static final double ENTRY_PLAYER_RADIUS_BLOCKS = 48.0D;

  private static final long OFFLINE_PROBE_COOLDOWN_MILLIS = 60_000L;
  private static final long OFFLINE_WARN_COOLDOWN_MILLIS = 600_000L;

  private final FetaruteTCAddon plugin;
  private final SignNodeRegistry signNodeRegistry;
  private final Consumer<String> debugLogger;
  private volatile org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyManager
      occupancyManager;
  private final Set<String> keepChunksLoadedWarnedPatterns = ConcurrentHashMap.newKeySet();
  private volatile ConsistArbiter consistArbiter = ConsistArbiter.NONE;

  /** 每个车库上次探测离线编组的时间；键是车库节点，数量受车库数限制。 */
  private final Map<String, Long> offlineProbeAtMillis = new ConcurrentHashMap<>();

  /** 每个车库上次就离线编组告警的时间。 */
  private final Map<String, Long> offlineWarnAtMillis = new ConcurrentHashMap<>();

  /** 车库与区间生成共用同一批加载请求，避免不同票据重复加载。 */
  private final Map<SpawnChunk, CompletableFuture<?>> chunkLoads = new HashMap<>();

  private record SpawnChunk(UUID worldId, int x, int z) {}

  /**
   * 开服主线程预先完成普通矿车控制器的类加载和 BKCommonLib 的首次实体类生成。
   *
   * <p>只构造未入世的句柄与未绑定的控制器，不调用 spawn、不注册编组，也不触碰车库区块。 仅在插件启用时执行，重载和每班预测都不重复。若依赖库不支持提前初始化，仍由 TrainCarts
   * 在实际生成时处理。
   *
   * @param world 已加载的世界，供实体构造器取得世界上下文
   */
  public static void prepareMinecart(World world) {
    try {
      MinecartMemberStore.createController(TrainCarts.plugin, EntityType.MINECART);
      CommonEntityType.MINECART.createNMSHookEntity(world.getSpawnLocation());
    } catch (RuntimeException | LinkageError error) {
      Bukkit.getLogger().warning("无法提前初始化矿车控制器: " + error);
    }
  }

  public TrainCartsDepotSpawner(
      FetaruteTCAddon plugin, SignNodeRegistry signNodeRegistry, Consumer<String> debugLogger) {
    this.plugin = Objects.requireNonNull(plugin, "plugin");
    this.signNodeRegistry = Objects.requireNonNull(signNodeRegistry, "signNodeRegistry");
    this.debugLogger = debugLogger != null ? debugLogger : message -> {};
  }

  /**
   * 注入占用管理器（用于 DYNAMIC depot 时优先选择空闲轨道）。
   *
   * @param manager 占用管理器（可为 null）
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "OccupancyManager 是调度层共享服务句柄；Depot 选线需要读取同一运行时占用状态，不能复制。")
  public void setOccupancyManager(
      org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyManager manager) {
    this.occupancyManager = manager;
  }

  /**
   * 注入车型裁决：route 绑了编组方案时按方案选编组，并把车种等标签写到新车上。
   *
   * @param arbiter 车型裁决；为 null 时恢复旧规则
   */
  public void setConsistArbiter(ConsistArbiter arbiter) {
    this.consistArbiter = arbiter == null ? ConsistArbiter.NONE : arbiter;
  }

  @Override
  public Optional<DepotSpawner.MaterializedSpawn> spawn(
      StorageProvider provider, SpawnTicket ticket, String trainName, Instant now) {
    if (provider == null || ticket == null || ticket.service() == null || trainName == null) {
      return Optional.empty();
    }
    SpawnService service = ticket.service();
    Optional<Route> routeOpt = provider.routes().findById(service.routeId());
    if (routeOpt.isEmpty()) {
      return Optional.empty();
    }
    Route route = routeOpt.get();

    // 解析 depot nodeId（可能是 DYNAMIC）：与派票器同一口径校验已选股道
    Optional<String> depotSpecOpt =
        SpawnDirectiveParser.effectiveDepotSpec(
            service.depotNodeId(), ticket.selectedDepotNodeId());
    if (depotSpecOpt.isEmpty()) {
      debugLogger.accept(
          "自动发车失败: 出库写法无效或已选股道不在允许集合内 spec="
              + service.depotNodeId()
              + " selected="
              + ticket.selectedDepotNodeId().orElse("-"));
      return Optional.empty();
    }
    String depotSpec = depotSpecOpt.get();
    Optional<DepotInfo> depotInfoOpt = resolveDepotInfo(depotSpec);
    if (depotInfoOpt.isEmpty()) {
      debugLogger.accept("自动发车失败: 未找到 depot 牌子 spec=" + depotSpec);
      return Optional.empty();
    }
    DepotInfo depotInfo = depotInfoOpt.get();
    NodeId depotId = depotInfo.nodeId;
    World world = Bukkit.getWorld(depotInfo.worldId());
    if (world == null) {
      debugLogger.accept("自动发车失败: depot 世界未加载 worldId=" + depotInfo.worldId());
      return Optional.empty();
    }
    loadNearbyChunks(world, depotInfo.x(), depotInfo.z(), 4, plugin, DEPOT_CHUNK_TICKET_TICKS);
    Block signBlock = world.getBlockAt(depotInfo.x(), depotInfo.y(), depotInfo.z());
    if (!DepotSpawnPattern.signPresent(signBlock, depotId)) {
      debugLogger.accept("自动发车失败: 车库牌子不存在 @ " + depotInfo.locationText());
      return Optional.empty();
    }

    ConsistArbiter.SpawnChoice choice = chooseConsist(ticket);
    if (choice.kind() == ConsistArbiter.SpawnChoice.Kind.BLOCKED) {
      debugLogger.accept("自动发车失败: 编组方案里没有能出的车型 route=" + route.code() + " " + choice.reason());
      return Optional.empty();
    }
    // 编组来源：票上按编组方案选定的车型 > route 的 spawn_train_pattern > 车库牌子第 4 行（兜底）
    Optional<String> patternOpt =
        choice
            .pattern()
            .or(() -> DepotSpawnPattern.fromRoute(route))
            .or(() -> DepotSpawnPattern.at(signBlock, depotId));
    if (patternOpt.isEmpty()) {
      debugLogger.accept(
          "自动发车失败: 缺少 spawn pattern route=" + route.code() + " depot=" + depotId.value());
      return Optional.empty();
    }
    TrainCarts trainCarts = TrainCarts.plugin;
    if (trainCarts == null) {
      return Optional.empty();
    }
    String pattern =
        choice.kind() == ConsistArbiter.SpawnChoice.Kind.LEGACY
            ? beforeJoin(provider, route, patternOpt.get(), trainCarts)
            : patternOpt.get();
    Optional<CompositeSpawnPattern.Parsed> parsed =
        CompositeSpawnPattern.parse(trainCarts, pattern);
    if (parsed.isEmpty()) {
      debugLogger.accept("自动发车失败: pattern 无效 pattern=" + pattern);
      return Optional.empty();
    }
    SpawnableGroup spawnable = parsed.get().group();

    TrainCartsRailBlockAccess access = new TrainCartsRailBlockAccess(world);
    Set<RailBlockPos> anchors = findAnchorRails(access, depotInfo);
    if (anchors.isEmpty()) {
      debugLogger.accept("自动发车失败: depot 附近无轨道 node=" + depotId.value());
      return Optional.empty();
    }
    warnAboutOfflineGroupsNearDepot(world, anchors, depotId);
    Optional<MinecartGroup> spawnedOpt = spawnAtAnchors(world, spawnable, anchors);
    if (spawnedOpt.isEmpty()) {
      debugLogger.accept("自动发车失败: spawn 失败 node=" + depotId.value());
      return Optional.empty();
    }

    MinecartGroup group = spawnedOpt.get();
    // 必须在本 tick 内（TrainCarts 首个物理 tick 之前）设置，否则未开启常驻加载的出库车会立刻被卸载。
    applySpawnPhysics(group.getProperties(), pattern, depotId);
    CarTags.stampSpawnOrigins(group, parsed.get().parts(), parsed.get().partSizes());
    return Optional.of(
        new DepotSpawner.MaterializedSpawn(
            group,
            () ->
                initializeMaterializedSpawn(
                    group,
                    ticket,
                    service,
                    depotId,
                    pattern,
                    route,
                    provider,
                    trainName,
                    now,
                    choice.tags(),
                    0)));
  }

  @Override
  public Optional<DepotSpawner.MaterializedSpawn> spawnAtEntry(
      StorageProvider provider,
      SpawnTicket ticket,
      String trainName,
      DepotSpawner.EntrySpawn entry,
      Instant now) {
    if (provider == null
        || ticket == null
        || ticket.service() == null
        || trainName == null
        || entry == null) {
      return Optional.empty();
    }
    SpawnService service = ticket.service();
    Optional<Route> routeOpt = provider.routes().findById(service.routeId());
    if (routeOpt.isEmpty()) {
      return Optional.empty();
    }
    Route route = routeOpt.get();
    World world = Bukkit.getWorld(entry.worldId());
    if (world == null) {
      debugLogger.accept("区间生成失败: 世界未加载 node=" + entry.node().value());
      return Optional.empty();
    }
    Optional<DepotInfo> location = entryLocation(entry, world);
    if (location.isEmpty()) {
      debugLogger.accept("区间生成失败: 未找到有效区间点 node=" + entry.node().value());
      return Optional.empty();
    }
    DepotInfo info = location.get();
    double limit = ENTRY_PLAYER_RADIUS_BLOCKS * ENTRY_PLAYER_RADIUS_BLOCKS;
    Vector center = new Vector(info.x() + 0.5D, info.y() + 0.5D, info.z() + 0.5D);
    for (org.bukkit.entity.Player player : world.getPlayers()) {
      if (player.getLocation().toVector().distanceSquared(center) <= limit) {
        debugLogger.accept("区间生成推迟: 生成点附近有玩家 node=" + entry.node().value());
        return Optional.empty();
      }
    }
    ConsistArbiter.SpawnChoice choice = chooseConsist(ticket);
    if (choice.kind() == ConsistArbiter.SpawnChoice.Kind.BLOCKED) {
      debugLogger.accept("区间生成失败: 编组方案里没有能出的车型 route=" + route.code() + " " + choice.reason());
      return Optional.empty();
    }
    Optional<String> patternOpt =
        choice
            .pattern()
            .or(() -> DepotSpawnPattern.fromRoute(route))
            .or(() -> depotSignPattern(service.depotNodeId()))
            .or(() -> destroyDepotSignPattern(provider, route));
    if (patternOpt.isEmpty()) {
      debugLogger.accept(
          "区间生成失败: 缺少 spawn pattern（交路未写 spawn_train_pattern，首站与收尾都不是车库）route=" + route.code());
      return Optional.empty();
    }
    String pattern = patternOpt.get();
    TrainCarts trainCarts = TrainCarts.plugin;
    if (trainCarts == null) {
      return Optional.empty();
    }
    Optional<CompositeSpawnPattern.Parsed> parsed =
        CompositeSpawnPattern.parse(trainCarts, pattern);
    if (parsed.isEmpty()) {
      debugLogger.accept("区间生成失败: pattern 无效 pattern=" + pattern);
      return Optional.empty();
    }
    SpawnableGroup spawnable = parsed.get().group();
    if (entry.virtualApproach().isPresent()
        && !(spawnable.getTotalLength() + OnDemandTrip.BODY_MARGIN_BLOCKS
            < entry.virtualApproach().get().lengthBlocks())) {
      debugLogger.accept("区间生成失败: 实际编组超过已核验入边 node=" + entry.node().value());
      return Optional.empty();
    }
    // 区间点离玩家远，车身那一带常常没加载；TrainCarts 生成时会在主线程把每节车周围的区块同步读进来，几十个区块会卡服。
    // 还有没加载的就先在后台加载并挂票，这一次不生成，发车侧稍后再试。
    if (preloadChunks(
            world,
            entryBodyChunks(
                info.x(), info.z(), entry.towardX(), entry.towardZ(), spawnable.getTotalLength()),
            false)
        != ChunkStatus.READY) {
      debugLogger.accept("区间生成推迟: 车身一带的区块在后台加载 node=" + entry.node().value());
      return Optional.empty();
    }
    loadNearbyChunks(world, info.x(), info.z(), 4, plugin, DEPOT_CHUNK_TICKET_TICKS);
    TrainCartsRailBlockAccess access = new TrainCartsRailBlockAccess(world);
    Set<RailBlockPos> anchors =
        entry.virtualApproach().isPresent()
            ? virtualEntryAnchor(access, world, new RailBlockPos(info.x(), info.y(), info.z()))
            : findAnchorRails(access, info);
    if (anchors.isEmpty()) {
      debugLogger.accept("区间生成失败: 区间点附近无轨道 node=" + entry.node().value());
      return Optional.empty();
    }
    Optional<MinecartGroup> spawnedOpt =
        spawnHeadAtAnchors(world, spawnable, anchors, entry.towardX(), entry.towardZ());
    if (spawnedOpt.isEmpty()) {
      debugLogger.accept("区间生成失败: 区间点后方放不下整列车或已有车 node=" + entry.node().value());
      return Optional.empty();
    }
    MinecartGroup group = spawnedOpt.get();
    applySpawnPhysics(group.getProperties(), pattern, entry.node());
    CarTags.stampSpawnOrigins(group, parsed.get().parts(), parsed.get().partSizes());
    return Optional.of(
        new DepotSpawner.MaterializedSpawn(
            group,
            () ->
                initializeMaterializedSpawn(
                    group,
                    ticket,
                    service,
                    entry.node(),
                    pattern,
                    route,
                    provider,
                    trainName,
                    now,
                    choice.tags(),
                    entry.index())));
  }

  /** 自动点来自已核验的本世界快照，实体牌仍须实际登记在同一个世界。 */
  private Optional<DepotInfo> entryLocation(EntrySpawn entry, World world) {
    if (entry.virtualApproach().isPresent()) {
      return AutoBlockIds.tryParseAnchorBlock(entry.node())
          .filter(pos -> AutoBlockIds.nodeIdFor(world.getName(), pos).equals(entry.node()))
          .map(
              pos ->
                  new DepotInfo(
                      entry.node(),
                      entry.worldId(),
                      pos.x(),
                      pos.y(),
                      pos.z(),
                      entry.node().value()));
    }
    return signNodeRegistry.snapshotInfos().values().stream()
        .filter(
            info ->
                info != null && info.definition() != null && entry.worldId().equals(info.worldId()))
        .filter(info -> entry.node().equals(info.definition().nodeId()))
        .map(
            info ->
                new DepotInfo(
                    entry.node(),
                    entry.worldId(),
                    info.x(),
                    info.y(),
                    info.z(),
                    info.locationText()))
        .findFirst();
  }

  /** 实体化前只认锚点本格的唯一普通轨，不向相邻股道搜索，也不沿用建图时的牌面和岔路状态。 */
  static Set<RailBlockPos> virtualEntryAnchor(
      TrainCartsRailBlockAccess access, World world, RailBlockPos anchor) {
    if (access.uniqueRailAtPosition(anchor).filter(anchor::equals).isEmpty()) {
      return Set.of();
    }
    RailPiece piece = RailPiece.create(world.getBlockAt(anchor.x(), anchor.y(), anchor.z()));
    return TrainCartsAutoBlockTrackProbe.regular(piece)
            && new TrainCartsAutoBlockTrackProbe(access).eligible(piece)
        ? Set.of(anchor)
        : Set.of();
  }

  /**
   * 写了联挂（COPL）的主干按旧规则出车时只出联挂之前的那一段：route 上写的是联挂之后的完整写法（编表的要求），按表时票上已经是编表推好的那一段。 推法与编表相同（{@link
   * CouplingPlanner#beforeJoin}）；没写联挂或推不出时照原写法。
   */
  private String beforeJoin(
      StorageProvider provider, Route route, String pattern, TrainCarts trainCarts) {
    try {
      List<RouteStop> stops = provider.routeStops().listByRoute(route.id());
      if (stops.stream().noneMatch(stop -> RouteCouplingDirectives.couple(stop).isPresent())) {
        return pattern;
      }
      Map<String, Route> byCode = new HashMap<>();
      Map<String, List<RouteStop>> stopsByCode = new HashMap<>();
      List<RouteCouplingDirectives.RouteRef> lineRoutes = new ArrayList<>();
      for (Route other : provider.routes().listByLine(route.lineId())) {
        String code = other.code().toLowerCase(Locale.ROOT);
        List<RouteStop> otherStops =
            other.id().equals(route.id()) ? stops : provider.routeStops().listByRoute(other.id());
        byCode.putIfAbsent(code, other);
        stopsByCode.putIfAbsent(code, otherStops);
        lineRoutes.add(
            new RouteCouplingDirectives.RouteRef(
                other.code(), RouteCouplingDirectives.groupOf(other.metadata()), otherStops));
      }
      Optional<String> kept =
          CouplingPlanner.beforeJoin(
              new RouteCouplingDirectives.RouteRef(
                  route.code(), RouteCouplingDirectives.groupOf(route.metadata()), stops),
              pattern,
              lineRoutes,
              code -> {
                String key = code.toLowerCase(Locale.ROOT);
                Route other = byCode.get(key);
                List<RouteStop> otherStops = stopsByCode.getOrDefault(key, List.of());
                return Optional.ofNullable(other)
                    .flatMap(DepotSpawnPattern::fromRoute)
                    .or(
                        () ->
                            otherStops.isEmpty()
                                ? Optional.empty()
                                : SpawnDirectiveParser.findDirectiveTarget(
                                        otherStops.get(0), "CRET")
                                    .flatMap(this::depotSignPattern));
              },
              composite ->
                  CompositeSpawnPattern.parse(trainCarts, composite)
                      .map(CompositeSpawnPattern.Parsed::partSizes));
      kept.ifPresent(
          value ->
              debugLogger.accept(
                  "出车按联挂之前的编组 route=" + route.code() + " pattern=" + pattern + " -> " + value));
      return kept.orElse(pattern);
    } catch (RuntimeException ex) {
      debugLogger.accept("推联挂之前的编组失败 route=" + route.code() + " error=" + ex);
      return pattern;
    }
  }

  /** 交路收尾 DSTY 那个车库牌子第 4 行的编组（回库交路首站不是车库，借它回的那个车库的）；没有 DSTY 或读不到时为空。 */
  private Optional<String> destroyDepotSignPattern(StorageProvider provider, Route route) {
    try {
      List<RouteStop> stops = provider.routeStops().listByRoute(route.id());
      for (int i = stops.size() - 1; i >= 0; i--) {
        Optional<String> target = SpawnDirectiveParser.findDirectiveTarget(stops.get(i), "DSTY");
        if (target.isPresent()) {
          return depotSignPattern(target.get());
        }
      }
    } catch (RuntimeException ex) {
      debugLogger.accept("区间生成读回库车库编组失败 route=" + route.code() + " error=" + ex);
    }
    return Optional.empty();
  }

  /** 车库牌子第 4 行的编组（区间生成没有车库牌子可读时，借首站车库的）；不是车库或读不到时为空。 */
  private Optional<String> depotSignPattern(String depotSpec) {
    try {
      Optional<DepotInfo> depot = resolveDepotInfo(depotSpec);
      if (depot.isEmpty()) {
        return Optional.empty();
      }
      World world = Bukkit.getWorld(depot.get().worldId());
      if (world == null) {
        return Optional.empty();
      }
      Block block = world.getBlockAt(depot.get().x(), depot.get().y(), depot.get().z());
      return DepotSpawnPattern.at(block, depot.get().nodeId());
    } catch (RuntimeException ex) {
      return Optional.empty();
    }
  }

  /**
   * 车头放在锚点、车身向后铺（{@link SpawnMode#REVERSE}），面朝下一个节点。
   *
   * <p>两个方向里取与“去下一个节点”同向的那个；后方放不下整列车或已有车时换下一个锚点。
   */
  private static Optional<MinecartGroup> spawnHeadAtAnchors(
      World world,
      SpawnableGroup spawnable,
      Set<RailBlockPos> anchors,
      double towardX,
      double towardZ) {
    for (RailBlockPos anchor : anchors) {
      Block railBlock = world.getBlockAt(anchor.x(), anchor.y(), anchor.z());
      RailPiece piece = RailPiece.create(railBlock);
      if (piece == null || piece.isNone()) {
        continue;
      }
      RailState state = RailState.getSpawnState(piece);
      if (state == null || state.motionVector() == null) {
        continue;
      }
      Vector direction = state.motionVector().clone();
      double dot = direction.getX() * towardX + direction.getZ() * towardZ;
      if (!Double.isFinite(dot) || Math.abs(dot) < 1.0e-6) {
        continue;
      }
      if (dot < 0.0) {
        direction.multiply(-1.0);
      }
      SpawnLocationList locations =
          spawnable.findSpawnLocations(piece, direction, SpawnMode.REVERSE);
      if (locations == null) {
        continue;
      }
      locations.loadChunks();
      if (locations.isOccupied()) {
        continue;
      }
      MinecartGroup group = spawnable.spawn(locations);
      if (group != null) {
        return Optional.of(group);
      }
    }
    return Optional.empty();
  }

  /** 问车型裁决；裁决本身出错时按旧规则取编组，不因为它停发。票上指定了车型的除外：改出别的车型就对不上表了。 */
  ConsistArbiter.SpawnChoice chooseConsist(SpawnTicket ticket) {
    try {
      return consistArbiter.chooseSpawn(ticket);
    } catch (RuntimeException | LinkageError ex) {
      if (ticket.consist().isPresent() || OnDemandTrip.isExtra(ticket.serviceTripId())) {
        debugLogger.accept("车型裁决异常，指定车型的票不出车: ticket=" + ticket.id() + " error=" + ex);
        return ConsistArbiter.SpawnChoice.blocked("consist-arbiter-error");
      }
      debugLogger.accept("车型裁决异常，按旧规则取编组: ticket=" + ticket.id() + " error=" + ex);
      return ConsistArbiter.SpawnChoice.legacy();
    }
  }

  private void initializeMaterializedSpawn(
      MinecartGroup group,
      SpawnTicket ticket,
      SpawnService service,
      NodeId depotId,
      String pattern,
      Route route,
      StorageProvider provider,
      String trainName,
      Instant now,
      Map<String, String> consistTags,
      int entryIndex) {
    if (group.getProperties() != null) {
      initializeSpawnOwner(group.getProperties(), trainName);
      group.getProperties().clearDestinationRoute();
      group.getProperties().clearDestination();
      addTags(
          group.getProperties(),
          ticket.id(),
          service,
          depotId,
          pattern,
          route,
          provider,
          now,
          entryIndex);
      stampMotion(group.getProperties(), consistTags);
      TrainTagHelper.writeTag(
          group.getProperties(),
          RouteProgressRegistry.TAG_ROUTE_INDEX,
          String.valueOf(Math.max(0, entryIndex)));
      TrainTagHelper.writeTag(
          group.getProperties(),
          RouteProgressRegistry.TAG_ROUTE_UPDATED_AT,
          String.valueOf((now == null ? Instant.now() : now).toEpochMilli()));
    }
  }

  /** 先写编组方案的车型标签，再按车型写加减速标签（{@link SpawnMotionTags}）：驾驶员接管时按调度控车同一组加减速开车。只读写标签、不会抛出，失败只留调试日志。 */
  private void stampMotion(
      com.bergerkiller.bukkit.tc.properties.TrainProperties properties,
      Map<String, String> consistTags) {
    ConfigManager configManager = plugin.getConfigManager();
    SpawnMotionTags.Outcome outcome =
        SpawnMotionTags.stampWithConsist(
            properties, configManager == null ? null : configManager.current(), consistTags);
    if (outcome == SpawnMotionTags.Outcome.FAILED) {
      debugLogger.accept("出车写入加减速标签失败 train=" + properties.getTrainName());
    }
  }

  /**
   * 出库点附近还有离线（已卸载）编组时留下证据，但仍然放行。
   *
   * <p>TrainCarts 的占用检查只看已加载的车，看不到躺在离线存储里的车。新车在同一锚点生成后，那些车苏醒时会同坐标复原。
   * 这里只按区块粒度观测，不拦截：拦截一旦误判会让整个车库永久停发，而该现象的根因（出库车未常驻加载）已在 {@link #ensureKeepChunksLoaded}
   * 处理，本层留待有实测数据再决定是否升级为拦截。
   */
  private void warnAboutOfflineGroupsNearDepot(
      World world, Set<RailBlockPos> anchors, NodeId depotId) {
    try {
      TrainCarts trainCarts = TrainCarts.plugin;
      if (trainCarts == null || trainCarts.getOfflineGroups() == null) {
        return;
      }
      // 快照要加锁并拷贝全部离线编组，而出库重试可能每几秒一次：按车库冷却后再取。
      long now = System.currentTimeMillis();
      Long lastProbe = offlineProbeAtMillis.get(depotId.value());
      if (lastProbe != null
          && now - lastProbe >= 0L
          && now - lastProbe < OFFLINE_PROBE_COOLDOWN_MILLIS) {
        return;
      }
      offlineProbeAtMillis.put(depotId.value(), now);
      List<int[]> blocks = new java.util.ArrayList<>();
      for (RailBlockPos anchor : anchors) {
        blocks.add(new int[] {anchor.x(), anchor.z()});
      }
      Set<Long> footprint = OfflineSpawnFootprint.chunksAround(blocks, 2);
      List<OfflineSpawnFootprint.OfflineGroupView> views = new java.util.ArrayList<>();
      com.bergerkiller.bukkit.common.offline.OfflineWorld offlineWorld =
          com.bergerkiller.bukkit.common.offline.OfflineWorld.of(world);
      for (com.bergerkiller.bukkit.tc.offline.train.OfflineGroupWorld groupWorld :
          trainCarts.getOfflineGroups().createSnapshot()) {
        if (!offlineWorld.equals(groupWorld.getWorld())) {
          continue;
        }
        for (com.bergerkiller.bukkit.tc.offline.train.OfflineGroup group : groupWorld) {
          Set<Long> chunks = new java.util.HashSet<>();
          for (com.bergerkiller.bukkit.tc.offline.train.OfflineMember member : group.members) {
            chunks.add(OfflineSpawnFootprint.chunkKey(member.cx, member.cz));
          }
          views.add(new OfflineSpawnFootprint.OfflineGroupView(group.name, chunks));
        }
      }
      List<String> nearby = OfflineSpawnFootprint.groupsIn(views, footprint);
      Long lastWarn = offlineWarnAtMillis.get(depotId.value());
      boolean warnDue =
          lastWarn == null || now - lastWarn < 0L || now - lastWarn >= OFFLINE_WARN_COOLDOWN_MILLIS;
      if (!nearby.isEmpty() && warnDue) {
        offlineWarnAtMillis.put(depotId.value(), now);
        plugin
            .getLogger()
            .warning(
                "出库点附近存在离线（已卸载）的编组，新出库车可能与其叠放；它们苏醒时会同坐标复原。请确认是否为遗留的幽灵车并清理 depot="
                    + depotId.value()
                    + " groups="
                    + nearby);
      }
    } catch (RuntimeException | LinkageError ex) {
      debugLogger.accept("出库点离线编组探测失败 depot=" + depotId.value() + " error=" + ex);
    }
  }

  /**
   * 写上出车物理属性（{@link SpawnPhysicsProperties}：关摩擦、重力、碰撞，常驻加载取最小范围）；写不上、或写完仍未常驻加载时按 pattern 去重后告警一次。
   */
  private void applySpawnPhysics(
      com.bergerkiller.bukkit.tc.properties.TrainProperties properties,
      String pattern,
      NodeId spawnNode) {
    warnIfKeepChunksLoadedOnlyWhenMoving();
    if (SpawnPhysicsProperties.apply(properties) && keepsChunksLoaded(properties)) {
      return;
    }
    if (keepChunksLoadedWarnedPatterns.add("failed|" + pattern)) {
      plugin
          .getLogger()
          .warning(
              "无法为出车写入物理属性（摩擦、重力、碰撞、常驻加载），该车可能被 TrainCarts 卸载并冻结在出车点 pattern="
                  + pattern
                  + " node="
                  + spawnNode.value());
    }
  }

  /**
   * TrainCarts 配置 {@code keepChunksLoadedOnlyWhenMoving=true} 时，静止且不在等待动作中的车 {@code canUnload()} 仍为
   * true： 刚出库的车在首个物理 tick 恰好是这种状态，强制常驻加载会静默失效。只在首次出库时告警一次。
   */
  private void warnIfKeepChunksLoadedOnlyWhenMoving() {
    try {
      if (com.bergerkiller.bukkit.tc.TCConfig.keepChunksLoadedOnlyWhenMoving
          && keepChunksLoadedWarnedPatterns.add("only-when-moving")) {
        plugin
            .getLogger()
            .warning(
                "TrainCarts 配置 keepChunksLoadedOnlyWhenMoving=true：静止的出库车仍会被卸载，强制常驻加载对刚出库的车不会生效。"
                    + "请在 TrainCarts 的 config.yml 中将其改为 false。");
      }
    } catch (RuntimeException | LinkageError ex) {
      debugLogger.accept("读取 TrainCarts keepChunksLoadedOnlyWhenMoving 失败 error=" + ex);
    }
  }

  private static boolean keepsChunksLoaded(
      com.bergerkiller.bukkit.tc.properties.TrainProperties properties) {
    try {
      return properties != null && properties.isKeepingChunksLoaded();
    } catch (RuntimeException | LinkageError ex) {
      return false;
    }
  }

  /**
   * 保证出库车常驻加载区块。
   *
   * <p>TrainCarts 对未开启 keepChunksLoaded 的车，只要其 5x5 区块区内有未加载区块就会立刻卸载；出库口附近无人时车在第一个物理 tick 就被冻结。FTA
   * 的占用模型假设受管列车一直被模拟，因此不依赖存档配置，出库时一律开启。
   *
   * <p>本方法在返回 {@code MaterializedSpawn} 之前调用，而物理编组此刻已经存在：按出库事务约定，可失败的初始化不得冒泡，否则出库会被当作抛异常重试， 无 tag
   * 的编组成为堵在出库锚点的无主幽灵车。因此任何 {@link RuntimeException} / {@link LinkageError} 都在此吞掉并按“未开启”返回。
   *
   * @return 本次是否由本方法开启（false 表示原本就是开启的，或读取/设置失败）
   */
  public static boolean ensureKeepChunksLoaded(
      com.bergerkiller.bukkit.tc.properties.TrainProperties properties) {
    try {
      if (properties == null || properties.isKeepingChunksLoaded()) {
        return false;
      }
      properties.setKeepChunksLoaded(true);
      return true;
    } catch (RuntimeException | LinkageError ex) {
      return false;
    }
  }

  /**
   * 初始化新生成列车的运行时 owner。
   *
   * <p>此操作发生在上层用正式列车名提交发车授权之前；TrainCarts 名称与 FTA owner tag 必须作为同一个初始化边界写入，避免 spawn pattern 中继承的旧
   * tag 被首个信号 tick 误判为手动改名。
   */
  static void initializeSpawnOwner(
      com.bergerkiller.bukkit.tc.properties.TrainProperties properties, String trainName) {
    Objects.requireNonNull(properties, "properties");
    if (trainName == null || trainName.isBlank()) {
      throw new IllegalArgumentException("trainName 不能为空");
    }
    String owner = trainName.trim();
    TrainSpawnTagInitializer.initializeOwner(properties, owner);
  }

  private static Optional<SignNodeRegistry.SignNodeInfo> findDepotNode(
      SignNodeRegistry registry, NodeId nodeId) {
    return registry.snapshotInfos().values().stream()
        .filter(info -> info != null && info.definition() != null)
        .filter(info -> nodeId.equals(info.definition().nodeId()))
        .filter(info -> info.definition().nodeType() == NodeType.DEPOT)
        .findFirst();
  }

  private static Set<RailBlockPos> findAnchorRails(
      TrainCartsRailBlockAccess access, DepotInfo depotInfo) {
    RailBlockPos center = new RailBlockPos(depotInfo.x(), depotInfo.y(), depotInfo.z());
    Set<RailBlockPos> anchors = access.findNearestRailBlocks(center, 2);
    if (!anchors.isEmpty()) {
      return anchors;
    }
    return access.findNearestRailBlocks(center, 4);
  }

  /** 自动与手动出库共用的实体生成步骤。按候选锚点尝试，车身完整落轨且未被占用才生成。 */
  public static Optional<MinecartGroup> spawnAtAnchors(
      World world, SpawnableGroup spawnable, Set<RailBlockPos> anchors) {
    for (RailBlockPos anchor : anchors) {
      Optional<MinecartGroup> spawned = spawnAtAnchor(world, spawnable, anchor);
      if (spawned.isPresent()) {
        return spawned;
      }
    }
    return Optional.empty();
  }

  private static Optional<MinecartGroup> spawnAtAnchor(
      World world, SpawnableGroup spawnable, RailBlockPos anchor) {
    if (world == null || spawnable == null || anchor == null) {
      return Optional.empty();
    }
    Block railBlock = world.getBlockAt(anchor.x(), anchor.y(), anchor.z());
    RailPiece piece = RailPiece.create(railBlock);
    if (piece == null || piece.isNone()) {
      return Optional.empty();
    }
    RailState state = RailState.getSpawnState(piece);
    if (state == null) {
      return Optional.empty();
    }
    if (state.motionVector() == null || spawnable.getMembers().isEmpty()) {
      return Optional.empty();
    }
    double tailLength = spawnable.getMembers().getFirst().getLength();
    Optional<SpawnLocationList> candidate = depotLocations(spawnable, state, tailLength);
    if (candidate.isEmpty() || !candidate.get().can_move) {
      Optional<SpawnLocationList> reverse =
          depotLocations(spawnable, state.cloneAndInvertMotion(), tailLength);
      if (candidate.isEmpty() || reverse.filter(list -> list.can_move).isPresent()) {
        candidate = reverse;
      }
    }
    if (candidate.isEmpty()) {
      return Optional.empty();
    }
    SpawnLocationList locations = candidate.get();
    locations.loadChunks();
    if (locations.isOccupied()) {
      return Optional.empty();
    }
    MinecartGroup group = spawnable.spawn(locations);
    return Optional.ofNullable(group);
  }

  /**
   * 加载 depot 周边区块，并持有短期 chunk ticket 防止立刻卸载。
   *
   * <p>该方法会在 {@code holdTicks} 后自动释放 ticket。
   */
  private static void loadNearbyChunks(
      World world,
      int blockX,
      int blockZ,
      int blockRadius,
      org.bukkit.plugin.Plugin plugin,
      long holdTicks) {
    if (world == null || blockRadius < 0) {
      return;
    }
    int chunkRadius = Math.max(0, (blockRadius + 15) >> 4);
    int baseChunkX = blockX >> 4;
    int baseChunkZ = blockZ >> 4;
    java.util.Set<Long> ticketed = new java.util.HashSet<>();
    for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
      for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
        int cx = baseChunkX + dx;
        int cz = baseChunkZ + dz;
        if (!world.isChunkLoaded(cx, cz)) {
          world.getChunkAt(cx, cz);
        }
        if (plugin != null && holdTicks > 0L) {
          if (world.addPluginChunkTicket(cx, cz, plugin)) {
            ticketed.add(chunkKey(cx, cz));
          }
        }
      }
    }
    if (plugin != null && holdTicks > 0L && !ticketed.isEmpty()) {
      Bukkit.getScheduler()
          .runTaskLater(
              plugin,
              () -> {
                for (long key : ticketed) {
                  int cx = (int) (key >> 32);
                  int cz = (int) key;
                  world.removePluginChunkTicket(cx, cz, plugin);
                }
              },
              holdTicks);
    }
  }

  /**
   * 区间生成时 TrainCarts 要加载的区块：车头在区间点、车身沿来车方向（{@code toward} 的反方向）铺开，每节车周围 {@link
   * #TC_SPAWN_CHUNK_RADIUS} 圈。车身按直线估计，弯道上偏出去的少数区块仍由 TrainCarts 当场加载。
   *
   * @param x 区间点方块 X
   * @param z 区间点方块 Z
   * @param towardX 去下一个节点的水平方向 X 分量（不必是单位向量）；与 Z 都为 0 时按区间点周围一个车长估计
   * @param towardZ 同上，Z 分量
   * @param bodyLength 车长（格）
   * @return 区块键（见 {@link #chunkKey}）
   */
  static Set<Long> entryBodyChunks(
      int x, int z, double towardX, double towardZ, double bodyLength) {
    double length = Double.isFinite(bodyLength) ? Math.max(0.0, bodyLength) : 0.0;
    Set<Long> chunks = new java.util.HashSet<>();
    double norm = Math.hypot(towardX, towardZ);
    if (!(norm > 1.0E-6)) {
      int radius = (((int) Math.ceil(length) + 15) >> 4) + TC_SPAWN_CHUNK_RADIUS;
      addChunkSquare(chunks, x >> 4, z >> 4, radius);
      return chunks;
    }
    double backX = -towardX / norm;
    double backZ = -towardZ / norm;
    for (double along = 0.0; ; along += 8.0) {
      double at = Math.min(along, length);
      int cx = ((int) Math.floor(x + 0.5 + backX * at)) >> 4;
      int cz = ((int) Math.floor(z + 0.5 + backZ * at)) >> 4;
      addChunkSquare(chunks, cx, cz, TC_SPAWN_CHUNK_RADIUS);
      if (at >= length) {
        return chunks;
      }
    }
  }

  private static void addChunkSquare(Set<Long> chunks, int cx, int cz, int radius) {
    for (int dx = -radius; dx <= radius; dx++) {
      for (int dz = -radius; dz <= radius; dz++) {
        chunks.add(chunkKey(cx + dx, cz + dz));
      }
    }
  }

  static long chunkKey(int cx, int cz) {
    return (((long) cx) << 32) ^ (cz & 0xffffffffL);
  }

  /** 预报时只异步加载。到点时仍按原规则，仅在共享区受保护时推迟冷车库出车。 */
  @Override
  public ChunkStatus preloadDepotChunks(NodeId depot, boolean forecast) {
    if (!forecast
        && plugin.getSectionDiagnostics().filter(d -> !d.protectedNodes().isEmpty()).isEmpty()) {
      return ChunkStatus.READY;
    }
    var info =
        signNodeRegistry
            .findByNodeId(depot, null)
            .filter(i -> i.definition().nodeType() == NodeType.DEPOT);
    if (info.isEmpty()) {
      return ChunkStatus.READY;
    }
    var anchor = info.get();
    var world = Bukkit.getWorld(anchor.worldId());
    if (world == null) {
      return ChunkStatus.READY;
    }
    Set<Long> chunks = new java.util.HashSet<>();
    addChunkSquare(chunks, anchor.x() >> 4, anchor.z() >> 4, TC_SPAWN_CHUNK_RADIUS);
    return preloadChunks(world, chunks, forecast);
  }

  /** 仅主线程读写请求表。失败留给实际出车消费，同一批多个区块失败只计一次。 预取时也短暂留住已加载的区块，避免到点前卸载。未完成的请求与预取票共用时间上限。 */
  ChunkStatus preloadChunks(World world, Set<Long> chunks, boolean forecast) {
    ChunkStatus status = ChunkStatus.READY;
    for (long key : chunks) {
      int cx = (int) (key >> 32);
      int cz = (int) key;
      SpawnChunk chunk = new SpawnChunk(world.getUID(), cx, cz);
      if (world.isChunkLoaded(cx, cz)) {
        chunkLoads.remove(chunk);
        if (forecast) {
          holdChunk(world, cx, cz, PRELOAD_TICKET_TICKS);
        }
        continue;
      }
      CompletableFuture<?> loading = chunkLoads.get(chunk);
      if (loading == null) {
        try {
          // 不在 Paper 共享的 future 上设置超时。
          loading =
              world
                  .getChunkAtAsync(cx, cz)
                  .thenAccept(Objects::requireNonNull)
                  .orTimeout(PRELOAD_TICKET_TICKS * 50, TimeUnit.MILLISECONDS);
        } catch (RuntimeException ex) {
          loading = CompletableFuture.failedFuture(ex);
        }
        chunkLoads.put(chunk, loading);
        watchChunk(world, chunk, loading);
      }
      if (loading.isCompletedExceptionally()) {
        if (!forecast) {
          chunkLoads.remove(chunk, loading);
        }
        status = ChunkStatus.FAILED;
      } else if (status == ChunkStatus.READY) {
        status = ChunkStatus.LOADING;
      }
    }
    return status;
  }

  /** 成功后保留区块，失败后限时保留结果，取消的车次不会遗留请求。旧回调不得删除后续重试。 */
  private void watchChunk(World world, SpawnChunk chunk, CompletableFuture<?> loading) {
    loading.whenComplete(
        (ignored, error) -> {
          if (!plugin.isEnabled()) {
            return;
          }
          if (error != null) {
            Bukkit.getScheduler()
                .runTaskLater(
                    plugin,
                    () -> {
                      chunkLoads.remove(chunk, loading);
                    },
                    PRELOAD_TICKET_TICKS);
            return;
          }
          Runnable hold =
              () -> {
                if (chunkLoads.remove(chunk, loading)) {
                  holdChunk(world, chunk.x(), chunk.z(), PRELOAD_TICKET_TICKS);
                }
              };
          if (Bukkit.isPrimaryThread()) {
            hold.run();
          } else {
            Bukkit.getScheduler().runTask(plugin, hold);
          }
        });
  }

  /** 给已加载的区块挂插件票，到时摘掉；已经挂着本插件的票就不动（摘票归挂票的那一方）。 */
  private void holdChunk(World world, int cx, int cz, long holdTicks) {
    if (!world.isChunkLoaded(cx, cz) || !world.addPluginChunkTicket(cx, cz, plugin)) {
      return;
    }
    Bukkit.getScheduler()
        .runTaskLater(plugin, () -> world.removePluginChunkTicket(cx, cz, plugin), holdTicks);
  }

  /** TC 从尾车向车头布置编组。先反向量出锚点后方能否容纳半节尾车， 再由 TC 沿同一条轨道放置全列。端部对齐失败时不能退回会越界的中心对齐。 */
  static Optional<SpawnLocationList> depotLocations(
      SpawnableGroup group, RailState state, double tailLength) {
    if (!Double.isFinite(tailLength) || tailLength <= 0) {
      return Optional.empty();
    }
    // TCC 端点向外走可能原地反复命中自身（CYCLIC_PATH）。先用控制点确认轨端，
    // 再让 TC 由车尾边缘向前量整列；不能把一般的循环或断轨当成可出车的端点。
    if (TrainCartsAutoBlockTrackProbe.isTcc(state.railPiece())
        && TccNodePositions.isEndpoint(state.railPiece(), state.positionLocation().toVector())) {
      return Optional.ofNullable(group.findSpawnLocations(state, SpawnMode.DEFAULT_EDGE));
    }
    TrackWalkingPoint behind = new TrackWalkingPoint(state.cloneAndInvertMotion());
    return depotSpawnMode(behind, tailLength).map(mode -> group.findSpawnLocations(state, mode));
  }

  /** 仅明确走到轨端时将锚点视作车尾边缘，轨道导航异常时放弃这个方向。 */
  static Optional<SpawnMode> depotSpawnMode(TrackWalkingPoint behind, double tailLength) {
    behind.skipFirst();
    if (behind.move(tailLength / 2.0)) {
      return Optional.of(SpawnMode.DEFAULT);
    }
    return behind.failReason == TrackWalkingPoint.FailReason.NO_RAIL
        ? Optional.of(SpawnMode.DEFAULT_EDGE)
        : Optional.empty();
  }

  private static void addTags(
      com.bergerkiller.bukkit.tc.properties.TrainProperties properties,
      UUID runId,
      SpawnService service,
      NodeId depotId,
      String spawnPattern,
      Route route,
      StorageProvider provider,
      Instant now,
      int entryIndex) {
    if (properties == null || runId == null || service == null || route == null) {
      return;
    }
    TrainSpawnTagInitializer.replaceLifecycleTags(
        properties,
        spawnTags(runId, service, depotId, spawnPattern, route, provider, now, entryIndex));
  }

  /**
   * 出库车的生命周期标签。
   *
   * <p>线路标签（{@code FTA_OPERATOR_CODE}/{@code FTA_LINE_CODE}）是列车对乘客运营的线路：首站有效 CHANGE
   * 的目标（定义书第一站之前的起步线路，见 {@link RouteLineChanges#entryLine}），没有时为交路自身的线路。 CHANGE
   * 是“抵达该站后”执行的，出库车没有抵达首站，所以要在这里就写成目标线路；交路代码与管理归属（交路组、时刻表）不受影响。
   */
  static Map<String, String> spawnTags(
      UUID runId,
      SpawnService service,
      NodeId depotId,
      String spawnPattern,
      Route route,
      StorageProvider provider,
      Instant now) {
    return spawnTags(runId, service, depotId, spawnPattern, route, provider, now, 0);
  }

  /**
   * 同上，交路进度从 {@code entryIndex} 起算（区间生成）：线路标签取到这个下标为止的有效 CHANGE。
   *
   * @param entryIndex 生成点在交路节点表里的下标；车库出车为 0
   */
  static Map<String, String> spawnTags(
      UUID runId,
      SpawnService service,
      NodeId depotId,
      String spawnPattern,
      Route route,
      StorageProvider provider,
      Instant now,
      int entryIndex) {
    Instant ts = now == null ? Instant.now() : now;
    List<RouteStop> stops =
        provider == null ? List.of() : provider.routeStops().listByRoute(route.id());
    RouteLineChanges.LineRef line =
        RouteLineChanges.entryLine(
            stops,
            Math.max(0, entryIndex),
            new RouteLineChanges.LineRef(service.operatorCode(), service.lineCode()));
    Map<String, String> tags = new HashMap<>();
    tags.put("FTA_RUN_ID", runId.toString());
    tags.put(TrainSpawnTagInitializer.TAG_TRAIN_UID, runId.toString());
    tags.put("FTA_ROUTE_ID", service.routeId().toString());
    tags.put("FTA_ROUTE_CODE", service.routeCode());
    tags.put("FTA_LINE_CODE", line.lineCode());
    tags.put("FTA_OPERATOR_CODE", line.operatorCode());
    tags.put("FTA_PATTERN", route.patternType().name());
    tags.put("FTA_DEPOT_ID", depotId != null ? depotId.value() : "");
    tags.put(TrainSpawnTagInitializer.TAG_SPAWN_ORIGIN_PENDING, "true");
    tags.put(TrainSpawnTagInitializer.TAG_MATERIALIZED_ROLLBACK_PENDING, "true");
    tags.put("FTA_SPAWN_PATTERN", spawnPattern);
    tags.put("FTA_RUN_AT", String.valueOf(ts.toEpochMilli()));
    tags.put("FTA_DEST_CODE", "");
    tags.put("FTA_DEST_NAME", "");

    RouteDestinationResolver.resolve(
            stops, Optional.ofNullable(provider), route.name(), route.code())
        .ifPresent(
            dest -> {
              tags.put("FTA_DEST_CODE", dest.code());
              tags.put("FTA_DEST_NAME", dest.name());
            });
    return tags;
  }

  /**
   * 解析 depot 规范并返回 DepotInfo。
   *
   * <p>支持：
   *
   * <ul>
   *   <li>普通 nodeId：如 "SURC:D:OFL:1"
   *   <li>DYNAMIC 规范：如 "DYNAMIC:SURC:D:OFL" 或 "DYNAMIC:SURC:D:OFL:[1:3]"
   * </ul>
   */
  private Optional<DepotInfo> resolveDepotInfo(String depotSpec) {
    if (depotSpec == null || depotSpec.isBlank()) {
      return Optional.empty();
    }

    // 检查是否是 DYNAMIC depot
    if (SpawnDirectiveParser.isDynamicTarget(depotSpec)) {
      return resolveDynamicDepotInfo(depotSpec);
    }

    // 普通 depot：精确匹配 nodeId
    NodeId nodeId = NodeId.of(depotSpec);
    return findDepotNode(signNodeRegistry, nodeId)
        .map(
            info ->
                new DepotInfo(
                    nodeId, info.worldId(), info.x(), info.y(), info.z(), info.locationText()));
  }

  /**
   * 为 DYNAMIC depot 规范查找可用的 depot 轨道。
   *
   * <p>解析 "DYNAMIC:OP:D:DEPOT" 或 "DYNAMIC:OP:D:DEPOT:[1:3]" 格式， 选择第一个可用（空闲）的轨道。
   */
  private Optional<DepotInfo> resolveDynamicDepotInfo(String dynamicSpec) {
    var parsed = SpawnDirectiveParser.dynamicDepot(dynamicSpec);
    if (parsed.isEmpty()) {
      debugLogger.accept("DYNAMIC depot: 定义无效 spec=" + dynamicSpec);
      return Optional.empty();
    }
    var spec = parsed.get();
    List<SignNodeRegistry.SignNodeInfo> inRange =
        signNodeRegistry.snapshotInfos().values().stream()
            .filter(info -> info != null && info.definition() != null)
            .filter(info -> info.definition().nodeType() == NodeType.DEPOT)
            .filter(info -> DynamicStopMatcher.matches(info.definition().nodeId(), spec))
            .sorted(
                java.util.Comparator.comparing(
                    (SignNodeRegistry.SignNodeInfo info) -> info.definition().nodeId(),
                    DynamicStopMatcher.TRACK_ORDER))
            .toList();
    if (inRange.isEmpty()) {
      debugLogger.accept("DYNAMIC depot: 集合内无节点 spec=" + dynamicSpec);
      return Optional.empty();
    }

    // 占用检查：优先选择空闲轨道
    var mgr = this.occupancyManager;
    SignNodeRegistry.SignNodeInfo selected = null;
    if (mgr != null) {
      // Pass 1: 优先选择未被占用的轨道
      for (SignNodeRegistry.SignNodeInfo info : inRange) {
        NodeId nodeId = info.definition().nodeId();
        if (!mgr.isNodeOccupied(nodeId)) {
          selected = info;
          debugLogger.accept(
              "DYNAMIC depot: 选择空闲轨道 spec="
                  + dynamicSpec
                  + " selected="
                  + nodeId.value()
                  + " (free)");
          break;
        }
      }
    }

    // Pass 2: 无空闲轨道或无 occupancyManager 时，选择第一个（排队等待）
    if (selected == null) {
      selected = inRange.get(0);
      debugLogger.accept(
          "DYNAMIC depot: 选择轨道 spec="
              + dynamicSpec
              + " selected="
              + selected.definition().nodeId()
              + (mgr != null ? " (all occupied, fallback)" : ""));
    }

    return Optional.of(
        new DepotInfo(
            selected.definition().nodeId(),
            selected.worldId(),
            selected.x(),
            selected.y(),
            selected.z(),
            selected.locationText()));
  }

  private record DepotInfo(NodeId nodeId, UUID worldId, int x, int y, int z, String locationText) {}
}
