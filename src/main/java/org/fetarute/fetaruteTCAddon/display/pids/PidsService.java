package org.fetarute.fetaruteTCAddon.display.pids;

import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.api.FetaruteApi;
import org.fetarute.fetaruteTCAddon.api.event.TimetableTripAssignedEvent;
import org.fetarute.fetaruteTCAddon.api.event.TimetableTripCancelledEvent;
import org.fetarute.fetaruteTCAddon.api.event.TrainPlatformAssignedEvent;
import org.fetarute.fetaruteTCAddon.api.graph.GraphApi;
import org.fetarute.fetaruteTCAddon.company.api.ControlZoneDirectory;
import org.fetarute.fetaruteTCAddon.company.model.Company;
import org.fetarute.fetaruteTCAddon.dispatcher.cbtc.SectionDiagnostics;
import org.fetarute.fetaruteTCAddon.dispatcher.eta.runtime.TrainRuntimeSnapshot;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.GraphWorker;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationStopObserverHub;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyManager;
import org.fetarute.fetaruteTCAddon.display.pids.announce.PidsAnnouncer;
import org.fetarute.fetaruteTCAddon.display.pids.announce.PidsPlatformChanges;
import org.fetarute.fetaruteTCAddon.display.pids.bulletin.PidsBulletin;
import org.fetarute.fetaruteTCAddon.display.pids.bulletin.PidsBulletinBoard;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayout;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayoutRegistry;
import org.fetarute.fetaruteTCAddon.display.pids.map.PidsContent;
import org.fetarute.fetaruteTCAddon.display.pids.map.PidsFrameCache;
import org.fetarute.fetaruteTCAddon.display.pids.map.PidsFrameSource;
import org.fetarute.fetaruteTCAddon.display.pids.map.PidsFrames;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsBulletinTypesetter;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsFonts;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsRenderer;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsFacing;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsScreen;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsScreenRegistry;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsWallFinder;
import org.fetarute.fetaruteTCAddon.display.pids.view.ApiPidsDirectory;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsDirectory;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsLineStatusViews;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsViewBuilder;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsVocabulary;
import org.fetarute.fetaruteTCAddon.display.pids.yard.PidsYardZones;
import org.fetarute.fetaruteTCAddon.display.pids.yard.TrainCartsYardTrains;
import org.fetarute.fetaruteTCAddon.display.pids.yard.YardArea;
import org.fetarute.fetaruteTCAddon.display.pids.yard.YardProvider;
import org.fetarute.fetaruteTCAddon.display.pids.yard.YardScope;
import org.fetarute.fetaruteTCAddon.signaller.console.ConsoleTarget;
import org.fetarute.fetaruteTCAddon.signaller.console.SignalboxConsole;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.fetarute.fetaruteTCAddon.utils.LoggerManager;

/**
 * 站台屏服务：屏幕表、内容、安装与拆除、附近车站识别、管理权限。
 *
 * <p>随插件启动与 {@code /fta reload} 整体重建（公开 API 实例与配置都会换）；地图显示每次现取服务实例，不持有旧的。
 *
 * <p>屏幕表启动时整表读入；读失败时不判定“未注册”、也不清理孤立展示框，避免存储故障时把所有屏幕当孤儿拆掉。
 */
public final class PidsService {

  private static final long DIRECTORY_REFRESH_TICKS = 20L * 60;

  /** 还原未登记屏幕时找展示框的半径；内置最大屏幕为 5 列。 */
  private static final int ORPHAN_REACH = 8;

  /** 安装结果。 */
  public enum Outcome {
    INSTALLED,
    /** 地面或天花板上的展示框。 */
    UNSUPPORTED_FACING,
    /** 墙上凑不出布局尺寸的空展示框矩形。 */
    NO_ROOM,
    /** 附近识别出的车站不归玩家的公司管，或没识别出车站且玩家没有管理权限。 */
    NO_PERMISSION,
    /** 达到 {@code limits.max-screens}。 */
    LIMIT_REACHED,
    STORAGE_UNAVAILABLE,
    /** BKC 配置关闭了展示框地图显示。 */
    MAP_UNAVAILABLE
  }

  /**
   * @param outcome 结果
   * @param screen 安装成功时的屏幕
   */
  public record InstallResult(Outcome outcome, Optional<PidsScreen> screen) {}

  private final JavaPlugin plugin;
  private final PidsSettings settings;
  private final PidsLayoutRegistry layouts;
  private final LoggerManager logger;
  private final StorageProvider storage;
  private final FetaruteApi api;
  private final InstantSource clock = InstantSource.system();

  /** 站场图的占用标记与列车位置在多长时间内由各块屏幕共用（纳秒）。 */
  private static final long YARD_SHARE_NANOS = 500_000_000L;

  /** 运营商补全缓存的有效期。 */
  private static final long OPERATOR_SUGGESTION_TTL_MILLIS = 30_000L;

  /** 补全用的“能管理的运营商”，按玩家缓存（见 {@link #manageableOperatorsForSuggestions}）。 */
  private final Map<UUID, CachedOperators> operatorSuggestions = new ConcurrentHashMap<>();

  private final PidsScreenRegistry registry = new PidsScreenRegistry();
  private final PidsBulletinBoard bulletins = new PidsBulletinBoard();
  private final ApiPidsDirectory directory;
  private final PidsSnapshotProvider snapshots;
  private final PidsLiveUpdates traffic;
  private final Optional<StationStopObserverHub> stopHub;
  private BukkitTask trafficTask;

  /** 控制区目录：站场图屏绑控制区时查成员与名称；不在本插件里运行（测试）时为空目录。 */
  private final ControlZoneDirectory controlZones;

  /** 最近的站台变更：站台屏的行与站台广播共用。 */
  private final PidsPlatformChanges platformChanges = new PidsPlatformChanges();

  /** 线路运行状况：车次取消或重新绑定时作废其取消缓存。 */
  private final PidsLineStatusProvider lineStatuses;

  private final PidsComposer composer;
  private final PidsItems items;
  private final PidsFrames frames;
  private final PidsAccess access;
  private final PidsAnnouncer announcer;

  /** 调色板帧：能复用的进共享缓存（上限约等于 65 块 3×5 统屏或 340 块 1×3 站台屏的整帧），缓存里没有的交渲染线程画；渲染线程随服务一起关闭。 */
  private final PidsFrameSource frameSource;

  private final Listener cancellationListener = new CancellationListener();

  /** 本次运行中拆除的屏幕：区块加载时只自动还原这些屏幕的展示框。 */
  private final Set<UUID> removedThisRun = ConcurrentHashMap.newKeySet();

  /** 信号员控制台的数据与点击的去处；信号员模块未接入时为 {@link SignalboxConsole#NONE}。 */
  private volatile SignalboxConsole signalboxConsole = SignalboxConsole.NONE;

  private volatile boolean loaded;
  private volatile boolean directoryFailing;
  private BukkitTask directoryTask;

  /**
   * @param storage 存储；不可用时为空，此时不加载屏幕、不能安装
   */
  public PidsService(
      JavaPlugin plugin,
      PidsSettings settings,
      PidsLayoutRegistry layouts,
      LocaleManager locale,
      LoggerManager logger,
      Optional<StorageProvider> storage,
      FetaruteApi api) {
    this.plugin = Objects.requireNonNull(plugin, "plugin");
    this.settings = Objects.requireNonNull(settings, "settings");
    this.layouts = Objects.requireNonNull(layouts, "layouts");
    this.logger = Objects.requireNonNull(logger, "logger");
    this.frameSource =
        new PidsFrameSource(
            new PidsFrameCache(16L * 1024 * 1024),
            PidsService::shared,
            () -> GraphWorker.start("FTA-PIDS-Render", logger::warn),
            logger::warn);
    this.storage = storage.orElse(null);
    this.api = Objects.requireNonNull(api, "api");
    this.directory =
        new ApiPidsDirectory(
            api.operators(),
            api.lines(),
            api.stations(),
            api.routes(),
            api.graph(),
            () ->
                storage
                    .map(
                        provider ->
                            provider.companies().listAll().stream()
                                .collect(
                                    java.util.stream.Collectors.toUnmodifiableMap(
                                        Company::id,
                                        company ->
                                            new PidsDirectory.CompanyLabel(
                                                company.name(), company.code()))))
                    .orElseGet(Map::of),
            logger::warn);
    this.controlZones =
        plugin instanceof FetaruteTCAddon addon
            ? addon.getControlZoneDirectory()
            : new ControlZoneDirectory();
    this.snapshots =
        new PidsSnapshotProvider(
            api.eta(),
            api.timetables(),
            api.routes(),
            () -> settings,
            clock,
            logger::debug,
            platformChanges);
    if (plugin instanceof FetaruteTCAddon addon) {
      // 调度服务与交路缓存可能晚于站台屏就绪，每次现取
      java.util.function.Function<String, Optional<UUID>> routeUuid =
          routeId ->
              addon
                  .getRouteDefinitionCache()
                  .flatMap(
                      routes ->
                          routes.findUuid(
                              org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId.of(routeId)));
      this.snapshots.setTripServices(
          new PidsTripServices(
              addon::getTimetableService,
              routeUuid,
              name -> addon.getCallService().flatMap(calls -> calls.extraType(name))));
      this.snapshots.setSkippedRows(
          PidsSnapshotProvider.SkippedRows.byRouteUuid(
              routeUuid,
              (train, uuid, stopSequence) ->
                  addon
                      .getRuntimeDispatchService()
                      .map(
                          dispatch ->
                              dispatch
                                  .stationStops()
                                  .stopSkips()
                                  .skipped(train, uuid, stopSequence))
                      .orElse(false)));
    }
    stopHub =
        plugin instanceof FetaruteTCAddon addon ? addon.getStationStopHub() : Optional.empty();
    traffic =
        new PidsLiveUpdates(
            clock,
            platformChanges,
            this::approachBlocked,
            this::sampledAt,
            snapshots::confirmedArrival);
    this.lineStatuses =
        new PidsLineStatusProvider(api.trains(), api.timetables(), directory, logger::debug);
    this.composer =
        new PidsComposer(
            registry,
            () -> loaded,
            layouts,
            this::snapshot,
            new PidsViewBuilder(directory, new PidsVocabulary(locale::text)),
            directory,
            new PidsRenderer(
                PidsFonts.builtIn(settings.font().cjkGlyphs(), settings.font().detectGlyphs())),
            locale::text,
            PidsService::worldTime,
            () -> settings,
            clock,
            ZoneId.systemDefault(),
            lineStatuses,
            bulletins);
    if (plugin instanceof FetaruteTCAddon addon) {
      // 叫车：线路开放叫车、此刻能叫时空行写提示（要写空行时才判定）；叫来的车状态写“叫车”
      composer.setCalls(
          screen ->
              addon
                  .getCallService()
                  .flatMap(
                      calls ->
                          screen
                              .station()
                              .map(
                                  station ->
                                      new PidsViewBuilder.Calls(
                                          () ->
                                              calls.callableAt(
                                                  station, screen.localPlatforms(), screen.lines()),
                                          calls.calledTrainNames(),
                                          calls.extraTrainNames())))
                  .orElse(PidsViewBuilder.Calls.NONE));
      // 站场图：几何取自调度图快照、在异步任务里算；占用与列车位置在主线程现取，半秒内各屏共用
      composer.setYards(
          new YardProvider(
              worldId ->
                  Optional.ofNullable(addon.getRailGraphService())
                      .flatMap(graphs -> graphs.getSnapshot(worldId))
                      .map(RailGraphService.RailGraphSnapshot::graph),
              () ->
                  Optional.ofNullable(addon.getOccupancyManager())
                      .map(OccupancyManager::snapshotClaims)
                      .orElse(List.of()),
              new TrainCartsYardTrains(
                  addon::getTimetableService,
                  (operator, line) ->
                      directory.line(operator, line).map(PidsDirectory.LineStyle::color)),
              stationId -> directory.stationName(stationId).map(PidsView.Names::primary),
              task -> plugin.getServer().getScheduler().runTaskAsynchronously(plugin, task),
              System::nanoTime,
              YARD_SHARE_NANOS));
    }
    composer.setControlZones(
        (operator, code) ->
            signalboxConsole
                .transientZone(operator, code)
                .map(
                    found ->
                        new PidsYardZones.Zone(
                            found.name(),
                            Optional.of(found.subtitle()).filter(text -> !text.isBlank()),
                            new YardScope(operator, found.members())))
                .or(() -> directoryZone(operator, code)));
    this.items = new PidsItems(plugin, locale);
    this.frames = new PidsFrames(plugin);
    this.access = new PidsAccess(storage, () -> api.operators().listAllOperators(), logger::warn);
    this.announcer =
        PidsAnnouncer.create(
            plugin, registry::all, this::snapshot, directory, locale::text, () -> settings, clock);
  }

  /**
   * 读入屏幕表并开始定时重建名称目录（异步）。
   *
   * <p>读表失败（含某一行数据无法解析）不抛出：屏幕表保持“未读入”，既不判定未登记，也不还原任何展示框。
   */
  public void start() {
    if (storage == null) {
      logger.warn("存储不可用，站台屏未加载");
    } else {
      try {
        registry.replaceAll(storage.pidsScreens().listAll());
        loaded = true;
        logger.info("站台屏已加载: " + registry.size() + " 块");
      } catch (RuntimeException ex) {
        logger.warn("读取站台屏失败，本次不判定未登记屏幕: " + ex);
      }
      try {
        bulletins.replaceAll(storage.pidsBulletins().listAll());
        if (bulletins.size() > 0) {
          logger.info("站台屏公告已加载: " + bulletins.size() + " 条");
        }
      } catch (RuntimeException ex) {
        logger.warn("读取站台屏公告失败，本次不显示公告: " + ex);
      }
    }
    directoryTask =
        Bukkit.getScheduler()
            .runTaskTimerAsynchronously(
                plugin, this::refreshDirectory, 0L, DIRECTORY_REFRESH_TICKS);
    flushTraffic();
    announcer.setApproachBlocked(traffic::approachBlocked);
    announcer.start();
    Bukkit.getPluginManager().registerEvents(cancellationListener, plugin);
    stopHub.ifPresent(
        hub -> {
          trafficTask = Bukkit.getScheduler().runTaskTimer(plugin, this::flushTraffic, 1L, 1L);
          hub.register("pids", traffic);
        });
  }

  /**
   * 接过重载前实例的状态（在 {@link #start()} 之前）：广播的已听记录与最近的站台变更，免得站内玩家重听、屏幕上的站台变更消失。
   *
   * @param previous 重载前的服务（已停止）
   */
  public void continueFrom(PidsService previous) {
    announcer.continueFrom(previous.announcer);
    platformChanges.absorb(previous.platformChanges);
    snapshots.continueFrom(previous.snapshots);
  }

  /** 信号员要取消这列车：删车之前调用，它的取消行按当前晚点顺延显示，见 {@link PidsSnapshotProvider#holdCancelled}。 */
  public void holdCancelled(String trainName) {
    snapshots.holdCancelled(trainName);
  }

  /** 作废取消行缓存：车次取消、重新绑定或越站之后调用，站台屏、站台广播与线路运行状况屏下一次取数即可看到。 */
  public void invalidateCancellations() {
    snapshots.invalidateCancellations();
    lineStatuses.invalidateCancellations();
  }

  /**
   * 一条线路此刻的运行状况，与线路运行状况屏同一份汇总（每分钟汇总一次）；可在任意线程调用（只读 HTTP 接口用）。
   *
   * @param operatorCode 运营商代码
   * @param lineCode 线路代码（不分大小写）
   * @return 线路不在名称目录里（筹建中、代码不对、目录还没建好）时为空
   */
  public Optional<org.fetarute.fetaruteTCAddon.display.pids.view.PidsLineStatus> lineStatus(
      String operatorCode, String lineCode) {
    if (operatorCode == null || lineCode == null) {
      return Optional.empty();
    }
    return directory.operatorLines(operatorCode).stream()
        .filter(line -> line.chip().code().equalsIgnoreCase(lineCode))
        .findFirst()
        .map(line -> lineStatuses.statusOf(line, clock.instant()));
  }

  public void stop() {
    stopHub.ifPresent(hub -> hub.unregister("pids"));
    if (trafficTask != null) {
      trafficTask.cancel();
      trafficTask = null;
    }
    if (directoryTask != null) {
      directoryTask.cancel();
      directoryTask = null;
    }
    announcer.stop();
    frameSource.stop();
    HandlerList.unregisterAll(cancellationListener);
  }

  /** 改码事务提交后在主线程接收已落库的屏幕与公告，不重复写库、不重新安装地图。 名称目录会读取全服线路，在后台与周期刷新串行执行，防止改码前的旧目录后完成并覆盖新目录。 */
  public void afterOperatorRename(
      Collection<PidsScreen> screens, Collection<PidsBulletin> notices) {
    notices.forEach(bulletins::put);
    screens.forEach(registry::put);
    operatorSuggestions.clear();
    invalidateOperatorData();
    plugin
        .getServer()
        .getScheduler()
        .runTaskAsynchronously(
            plugin,
            () -> {
              refreshDirectory();
              invalidateOperatorData();
            });
  }

  private void invalidateOperatorData() {
    snapshots.invalidateSnapshots();
    snapshots.invalidateCancellations();
    lineStatuses.invalidateOperatorCodes();
  }

  /** 重建名称目录；连续失败只在第一次告警，恢复后再失败会再次告警。 */
  private synchronized void refreshDirectory() {
    try {
      directory.refresh();
      directoryFailing = false;
    } catch (RuntimeException ex) {
      if (!directoryFailing) {
        logger.warn("站台屏名称目录重建失败，沿用上一份: " + ex);
      }
      directoryFailing = true;
    }
  }

  /** 地图显示的检查间隔。 */
  public int checkIntervalTicks() {
    return settings.render().checkIntervalTicks();
  }

  /** 见 {@link PidsComposer#content}。 */
  public Optional<PidsContent> content(Optional<UUID> screenId, int width, int height) {
    return composer.content(screenId, width, height);
  }

  /**
   * 内容的调色板帧：同一内容在各屏间共享，缓存里没有才渲染、换算。尺寸与要求不符时返回空数组（画面不变）。
   *
   * @param content 内容
   * @param width 宽（像素）
   * @param height 高（像素）
   * @return 只读的帧，长度为 {@code width × height}；渲染尺寸不符时为空数组
   */
  public byte[] frame(PidsContent content, int width, int height) {
    return frameSource.frame(content, width, height);
  }

  /** 同 {@link #frame}，但缓存里没有的帧交给站台屏的渲染线程画、换算，不占主线程（见 {@link PidsFrameSource#frameLater}）。 */
  public CompletableFuture<byte[]> frameLater(PidsContent content, int width, int height) {
    return frameSource.frameLater(content, width, height);
  }

  /** 进共享帧缓存的内容。站场图车一动就是新帧、以后不会再用：不进共享缓存，免得把各站台屏可复用的帧挤掉； 控制台的选中与按钮状态随点击当拍变化，也不进共享缓存，免得串屏或滞后。 */
  private static boolean shared(Object key) {
    return !(key instanceof PidsComposer.YardKey || key instanceof PidsComposer.SignalboxKey);
  }

  public PidsItems items() {
    return items;
  }

  public PidsLayoutRegistry layouts() {
    return layouts;
  }

  public ApiPidsDirectory directory() {
    return directory;
  }

  public PidsComposer composer() {
    return composer;
  }

  /** 站台广播。 */
  public PidsAnnouncer announcer() {
    return announcer;
  }

  public PidsSettings settings() {
    return settings;
  }

  /**
   * 车站的到发快照：与站台屏同一份（按 {@code render.snapshot-ttl-seconds} 缓存）。
   *
   * @param station 车站
   */
  public PidsSnapshot snapshot(PidsStationKey station) {
    return traffic.project(snapshots.snapshot(station));
  }

  /** 当前站的到发版本。只在合并事件后推进，供地图会话提前检查内容。 */
  public long trafficRevision(PidsStationKey station) {
    return traffic.revision(station);
  }

  /** 只读现成采样的时刻，不强制触发采样。 */
  private Optional<Instant> sampledAt(String train) {
    return sample(train).map(TrainRuntimeSnapshot::updatedAt);
  }

  private Optional<TrainRuntimeSnapshot> sample(String train) {
    if (!(plugin instanceof FetaruteTCAddon addon) || addon.getEtaService() == null) {
      return Optional.empty();
    }
    return addon.getEtaService().getRuntimeSnapshot(train);
  }

  /** 与到发通知同拍读取已发布的车序，启动、重载或冻结恢复后也使用当前名单。 */
  private void flushTraffic() {
    Set<String> followers =
        plugin instanceof FetaruteTCAddon addon
            ? addon
                .getSectionDiagnostics()
                .map(SectionDiagnostics::followingTrains)
                .orElse(Set.of())
            : Set.of();
    traffic.flush(followers);
  }

  /** 对照当前实际扣停和前站停靠，避免短站距时在前站尚未放行就高亮下一站。 */
  private boolean approachBlocked(PidsRow row) {
    if (!(plugin instanceof FetaruteTCAddon addon) || row.trainName().isEmpty()) {
      return false;
    }
    String train = row.trainName().get();
    return addon
            .getRuntimeDispatchService()
            .flatMap(runtime -> runtime.getActiveStopState(train))
            .filter(state -> !state.routineStop())
            .isPresent()
        || addon
            .getStationPresence()
            .flatMap(presence -> presence.lastStop(train))
            .filter(stop -> stop.arrival() && stop.routeKey().equalsIgnoreCase(row.routeId()))
            // 漏收发车时，交路进度已经越过上一站的采样也能解除抑制。
            .filter(
                stop ->
                    sample(train)
                        .filter(current -> current.updatedAt().isAfter(stop.at()))
                        .map(
                            current ->
                                current.routeIndex() == stop.stopIndex()
                                    && current.routeId().value().equalsIgnoreCase(stop.routeKey()))
                        .orElse(true))
            .isPresent();
  }

  /** 丢掉到发快照缓存：叫车之后站台屏尽快显示叫来的车。 */
  public void invalidateSnapshots() {
    snapshots.invalidateSnapshots();
  }

  public Optional<PidsScreen> find(UUID id) {
    return registry.find(id);
  }

  public List<PidsScreen> screens() {
    return registry.all();
  }

  /**
   * 按完整 ID 或 ID 前缀（至少 4 位）找屏幕。
   *
   * @return 匹配的屏幕；多于一块表示前缀不唯一
   */
  public List<PidsScreen> matchIdOrPrefix(String raw) {
    if (raw == null || raw.isBlank()) {
      return List.of();
    }
    String prefix = raw.trim().toLowerCase(Locale.ROOT);
    try {
      return registry.find(UUID.fromString(prefix)).stream().toList();
    } catch (IllegalArgumentException ignored) {
      // 不是完整 UUID，按前缀找
    }
    if (prefix.length() < 4) {
      return List.of();
    }
    return registry.all().stream().filter(s -> s.id().toString().startsWith(prefix)).toList();
  }

  /** 唯一匹配的屏幕（见 {@link #matchIdOrPrefix}）。 */
  public Optional<PidsScreen> findByIdOrPrefix(String raw) {
    List<PidsScreen> matches = matchIdOrPrefix(raw);
    return matches.size() == 1 ? Optional.of(matches.get(0)) : Optional.empty();
  }

  /** 展示框属于哪块屏幕：先查位置索引，再看框里的地图物品（孤立展示框只能靠后者认出）。 */
  public Optional<UUID> screenOf(ItemFrame frame) {
    Optional<UUID> indexed =
        PidsFacing.of(frame.getFacing())
            .flatMap(
                facing ->
                    registry.findByFrame(
                        new PidsScreenRegistry.FrameKey(
                            frame.getWorld().getUID(), PidsFrames.position(frame), facing)))
            .map(PidsScreen::id);
    return indexed.isPresent() ? indexed : PidsFrames.screenIdOf(frame.getItem());
  }

  /**
   * 用安装纸在一面空展示框墙上装屏幕：找矩形、识别附近车站、写库、铺地图。
   *
   * @param player 安装的玩家（用于权限判断）
   * @param clicked 玩家点的展示框
   * @param layout 安装纸上的布局
   */
  public InstallResult install(Player player, ItemFrame clicked, PidsLayout layout) {
    Optional<PidsFacing> facing = PidsFacing.of(clicked.getFacing());
    if (facing.isEmpty()) {
      return new InstallResult(Outcome.UNSUPPORTED_FACING, Optional.empty());
    }
    if (storage == null) {
      return new InstallResult(Outcome.STORAGE_UNAVAILABLE, Optional.empty());
    }
    if (registry.size() >= settings.limits().maxScreens()) {
      return new InstallResult(Outcome.LIMIT_REACHED, Optional.empty());
    }
    UUID worldId = clicked.getWorld().getUID();
    Map<PidsScreen.Position, ItemFrame> wall =
        PidsFrames.wallAround(clicked, Math.max(layout.tileRows(), layout.tileCols()) + 1);
    Optional<PidsScreen.Position> anchor =
        PidsWallFinder.findAnchor(
            PidsFrames.position(clicked),
            facing.get(),
            layout.tileRows(),
            layout.tileCols(),
            position -> {
              ItemFrame frame = wall.get(position);
              return frame != null
                  && PidsFrames.isEmpty(frame)
                  && registry
                      .findByFrame(new PidsScreenRegistry.FrameKey(worldId, position, facing.get()))
                      .isEmpty();
            });
    if (anchor.isEmpty()) {
      return new InstallResult(Outcome.NO_ROOM, Optional.empty());
    }
    PidsScreen.Position center =
        PidsScreen.center(anchor.get(), facing.get(), layout.tileRows(), layout.tileCols());
    List<PidsPlatformNode> nearby =
        nearby(worldId, center).platforms().stream().map(PidsNearby.Platform::node).toList();
    Optional<PidsStationKey> station = nearby.stream().findFirst().map(PidsPlatformNode::station);
    // 附近没有车站（例如挂在大厅里的线路运行状况屏）：装上时就绑安装者能管理的第一个运营商，屏幕从一开始就有归属，
    // 别家公司的管理者配置不了、也拆不了；以后可在菜单里换成自己能管理的其他运营商。
    Optional<String> operator =
        station.isEmpty() && layout.lineStatus().isPresent()
            ? manageableOperators(player).stream().findFirst()
            : Optional.empty();
    if (station.isPresent()
        ? !canManage(player, station)
        : !access.canManageOperator(player, operator)) {
      return new InstallResult(Outcome.NO_PERMISSION, Optional.empty());
    }
    Set<String> platforms =
        station
            .map(
                found ->
                    PidsPlatformSelection.nearest(
                        nearby, found, PidsPlatformSelection.limit(layout)))
            .orElse(Set.of());
    UUID id = UUID.randomUUID();
    ItemStack mapItem;
    try {
      mapItem = frames.mapItem(id);
    } catch (RuntimeException ex) {
      logger.warn("无法创建站台屏地图（BKC 是否关闭了展示框地图显示？）: " + ex);
      return new InstallResult(Outcome.MAP_UNAVAILABLE, Optional.empty());
    }
    Instant now = now();
    PidsScreen screen =
        new PidsScreen(
            id,
            worldId,
            anchor.get(),
            facing.get(),
            layout.tileRows(),
            layout.tileCols(),
            layout.id(),
            station,
            operator,
            platforms,
            Set.of(),
            PidsScreen.Appearance.AUTO,
            PidsScreen.Mode.TEST_CARD,
            now,
            now);
    if (!save(screen)) {
      return new InstallResult(Outcome.STORAGE_UNAVAILABLE, Optional.empty());
    }
    PidsFrames.fill(screen.frames().stream().map(wall::get).toList(), mapItem);
    return new InstallResult(Outcome.INSTALLED, Optional.of(screen));
  }

  /** 写库并更新屏幕表；写库失败时屏幕表不变。 */
  public boolean save(PidsScreen screen) {
    if (storage == null) {
      return false;
    }
    try {
      storage.pidsScreens().save(screen);
    } catch (StorageException ex) {
      logger.warn("保存站台屏失败: " + ex.getMessage());
      return false;
    }
    registry.put(screen);
    return true;
  }

  /** 删库、移出屏幕表，并还原已加载区块里的展示框；未加载的等区块加载时再还原（仅限本次运行中拆除的）。 */
  public boolean remove(PidsScreen screen) {
    if (storage == null) {
      return false;
    }
    try {
      storage.pidsScreens().delete(screen.id());
    } catch (StorageException ex) {
      logger.warn("删除站台屏失败: " + ex.getMessage());
      return false;
    }
    registry.remove(screen.id());
    removedThisRun.add(screen.id());
    PidsFrames.loadedFrames(screen).forEach(PidsFrames::restore);
    return true;
  }

  /**
   * 还原刚加载的区块里、本次运行中已拆除的屏幕的展示框。
   *
   * <p>只认本次运行中拆除的：换了存储后端、回滚了数据库或把世界拷到别的服时，库里查不到的屏幕不一定是拆掉的， 自动摘地图无法挽回。这类展示框显示“未登记”测试卡，由管理员用配置棍手动还原。
   */
  public void cleanOrphans(Collection<? extends Entity> entities) {
    if (removedThisRun.isEmpty()) {
      return;
    }
    for (Entity entity : entities) {
      if (entity instanceof ItemFrame frame) {
        PidsFrames.screenIdOf(frame.getItem())
            .filter(removedThisRun::contains)
            .filter(id -> registry.find(id).isEmpty())
            .ifPresent(id -> PidsFrames.restore(frame));
      }
    }
  }

  /**
   * 立即还原一组未登记的站台屏展示框：以玩家点的那个为中心，取附近放着同一屏幕地图的展示框。
   *
   * @return 还原的个数；屏幕表未读入或这块屏幕仍有登记时为 0
   */
  public int restoreOrphan(ItemFrame clicked) {
    Optional<UUID> id = PidsFrames.screenIdOf(clicked.getItem());
    if (!loaded || id.isEmpty() || registry.find(id.get()).isPresent()) {
      return 0;
    }
    List<ItemFrame> cluster =
        PidsFrames.wallAround(clicked, ORPHAN_REACH).values().stream()
            .filter(frame -> PidsFrames.screenIdOf(frame.getItem()).equals(id))
            .toList();
    cluster.forEach(PidsFrames::restore);
    return cluster.size();
  }

  /** 位置附近的站台节点（来自调度图快照）。 */
  public PidsNearby nearby(UUID worldId, PidsScreen.Position center) {
    return new PidsNearby(
        api.graph()
            .getSnapshot(worldId)
            .map(snapshot -> PidsNearby.of(snapshot.nodes(), center, PidsNearby.RADIUS).platforms())
            .orElse(List.of()));
  }

  /** 世界调度图里的全部车站，离屏幕由近到远（补全车站参数用）。结果按世界与屏幕位置缓存几秒：补全逐键查询同一块屏幕，不必每次遍历全图排序。 */
  public List<PidsStationKey> stationsByDistance(UUID worldId, PidsScreen.Position center) {
    long now = clock.millis();
    StationsByDistance cached = stationsByDistance;
    if (cached != null
        && cached.worldId().equals(worldId)
        && cached.center().equals(center)
        && cached.expiresAtMillis() > now) {
      return cached.stations();
    }
    List<PidsStationKey> stations =
        api.graph()
            .getSnapshot(worldId)
            .map(
                snapshot ->
                    PidsNearby.of(snapshot.nodes(), center, Double.POSITIVE_INFINITY).stations())
            .orElse(List.of());
    stationsByDistance =
        new StationsByDistance(
            worldId, center, now + STATIONS_BY_DISTANCE_TTL_MILLIS, List.copyOf(stations));
    return stations;
  }

  /** 车站补全缓存的有效期。 */
  private static final long STATIONS_BY_DISTANCE_TTL_MILLIS = 5_000L;

  /** 最近一次按距离排好的车站（见 {@link #stationsByDistance}）。 */
  private volatile StationsByDistance stationsByDistance;

  private record StationsByDistance(
      UUID worldId,
      PidsScreen.Position center,
      long expiresAtMillis,
      List<PidsStationKey> stations) {}

  /** 调度图里某个车站的全部站台。 */
  public List<String> platformsOf(UUID worldId, PidsStationKey station) {
    return api.graph()
        .getSnapshot(worldId)
        .map(GraphApi.GraphSnapshot::nodes)
        .map(nodes -> PidsNearby.platformsOf(nodes, station))
        .orElse(List.of());
  }

  /** 仅车站到发页允许合屏。站台、控制台和线路状况页继续使用原绑定。 */
  public Optional<PidsDirectory.StationGroup> stationGroupOf(PidsScreen screen) {
    if (pagesOf(screen).stream().noneMatch(PidsScreenPages::stationBoard)) {
      return Optional.empty();
    }
    return screen.station().flatMap(directory::stationGroup);
  }

  /** 菜单和命令补全共用一次图查询，保留同号站台所属的成员站。 */
  public List<PidsPlatformNode> groupPlatforms(
      PidsScreen screen, PidsDirectory.StationGroup group) {
    return api.graph()
        .getSnapshot(screen.worldId())
        .map(snapshot -> PidsNearby.groupPlatforms(snapshot.nodes(), group.members()))
        .orElse(List.of());
  }

  /** 单站沿用裸号，合屏按场区补全。 */
  public List<String> filterablePlatforms(PidsScreen screen) {
    var group = stationGroupOf(screen).filter(ignored -> screen.stationGroup());
    if (group.isEmpty()) {
      return screen
          .station()
          .map(station -> platformsOf(screen.worldId(), station))
          .orElse(List.of());
    }
    return groupPlatforms(screen, group.get()).stream()
        .map(node -> group.get().owner(node.station()).area() + ":" + node.platform())
        .toList();
  }

  /** 屏幕的主布局（不存在时退回同尺寸内置布局）。 */
  public Optional<PidsLayout> layoutOf(PidsScreen screen) {
    return layouts.resolve(screen.layoutId(), screen.tileRows(), screen.tileCols());
  }

  /** 屏幕轮流显示的布局，主布局在前（见 {@link PidsScreenPages#resolve}）。 */
  public List<PidsLayout> pagesOf(PidsScreen screen) {
    return PidsScreenPages.resolve(screen, layouts);
  }

  /** 屏幕布局的名称，组合翻页时依次列出；布局都不存在时写主布局 ID。 */
  public String layoutNames(PidsScreen screen) {
    List<PidsLayout> pages = pagesOf(screen);
    return pages.isEmpty() ? screen.layoutId() : PidsComposer.layoutNames(pages);
  }

  /**
   * 屏幕的线路过滤可选的线路：只显示线路运行状况的屏为屏幕所属运营商的线路（绑车站或只绑运营商都行），其余（含与到发组合翻页的）为停靠本站的线路。
   *
   * @return 线路运行状况屏没有运营商、其余屏没绑车站时为空
   */
  public List<PidsView.LineChip> filterableLines(PidsScreen screen) {
    if (isLineStatus(screen)) {
      return screen
          .operatorCode()
          .map(operator -> PidsLineStatusViews.operatorLineChips(directory, operator))
          .orElse(List.of());
    }
    if (screen.stationGroup() && stationGroupOf(screen).isPresent()) {
      return directory.groupLines(screen.station().orElseThrow());
    }
    return screen.station().map(directory::linesServing).orElse(List.of());
  }

  /**
   * 线路运行状况屏菜单里可选的运营商：当前的、附近车站的，以及玩家能管理的公司的运营商，按代码排序，最多 {@code limit} 个。
   *
   * @param sender 打开菜单的人
   */
  public List<String> operatorChoices(CommandSender sender, PidsScreen screen, int limit) {
    java.util.LinkedHashSet<String> choices = new java.util.LinkedHashSet<>();
    screen.operatorCode().ifPresent(choices::add);
    nearby(screen.worldId(), screen.center()).stations().stream()
        .map(PidsStationKey::operatorCode)
        .forEach(choices::add);
    choices.addAll(manageableOperators(sender));
    return choices.stream().limit(limit).toList();
  }

  /** 玩家能管理的公司的运营商代码（大写），按代码排序；有管理权限时为全部运营商。 */
  public List<String> manageableOperators(CommandSender sender) {
    Predicate<UUID> manageable = access.manageableCompanies(sender);
    return api.operators().listAllOperators().stream()
        .filter(operator -> manageable.test(operator.companyId()))
        .map(operator -> operator.code().toUpperCase(java.util.Locale.ROOT))
        .sorted()
        .distinct()
        .toList();
  }

  /** 补全用的“能管理的运营商”：按玩家缓存 30 秒，逐键补全时不每次读成员身份；授权判断仍走实时的 {@link #manageableOperators}。 */
  public List<String> manageableOperatorsForSuggestions(CommandSender sender) {
    if (!(sender instanceof Player player)) {
      return manageableOperators(sender);
    }
    long now = clock.millis();
    CachedOperators cached = operatorSuggestions.get(player.getUniqueId());
    if (cached != null && cached.expiresAtMillis() > now) {
      return cached.codes();
    }
    List<String> codes = manageableOperators(sender);
    operatorSuggestions.put(
        player.getUniqueId(), new CachedOperators(now + OPERATOR_SUGGESTION_TTL_MILLIS, codes));
    return codes;
  }

  private record CachedOperators(long expiresAtMillis, List<String> codes) {}

  /** 屏幕有线路运行状况页（只显示状况，或与到发组合翻页）：可以按运营商轮播。 */
  public boolean hasLineStatus(PidsScreen screen) {
    return pagesOf(screen).stream().anyMatch(layout -> layout.lineStatus().isPresent());
  }

  /**
   * 能加进按运营商轮播的运营商：与屏幕所属运营商同一公司的运营商（大写代码，按代码排序）；屏幕没有运营商或查不到公司时为空。
   *
   * <p>取自名称目录（内存），与显示时认的运营商同一口径。
   */
  public List<String> rotationChoices(PidsScreen screen) {
    return screen
        .operatorCode()
        .flatMap(directory::companyOfOperator)
        .map(directory::operatorsOfCompany)
        .orElse(List.of());
  }

  /** 屏幕所属的公司换了（改绑车站或运营商）：轮播清单里不再是同一公司的去掉，只剩一家时回到不轮播。 */
  public PidsScreen keepRotationInCompany(PidsScreen screen) {
    if (screen.rotation().isEmpty()) {
      return screen;
    }
    List<String> choices = rotationChoices(screen);
    List<String> kept = screen.rotation().stream().filter(choices::contains).toList();
    if (kept.equals(screen.rotation())) {
      return screen;
    }
    return screen.withRotation(kept.size() > 1 ? kept : List.of(), now());
  }

  /** 屏幕只显示线路运行状况（各布局都带状况表组件）：不按站台显示，站台选择不起作用。 */
  public boolean isLineStatus(PidsScreen screen) {
    List<PidsLayout> pages = pagesOf(screen);
    return !pages.isEmpty() && pages.stream().allMatch(layout -> layout.lineStatus().isPresent());
  }

  /** 主布局是站场图（只有一页，不能组合翻页）。 */
  public boolean isYard(PidsScreen screen) {
    return layoutOf(screen).flatMap(PidsLayout::yard).isPresent();
  }

  /** 主布局是信号员控制台（{@code signalbox-*}）：右键是按、左键是取消选择，不叫车。 */
  public boolean isSignalbox(PidsScreen screen) {
    return layoutOf(screen).map(PidsLayout::signalbox).orElse(false);
  }

  /**
   * 接入信号员控制台：控制台每秒最多取一次控制区的数据，玩家点击时把点到的东西交回去。
   *
   * @param console 信号员模块；null 恢复默认（控制台写“控制台未就绪”，点击无效）
   */
  public void setSignalboxConsole(SignalboxConsole console) {
    SignalboxConsole shown = console == null ? SignalboxConsole.NONE : console;
    this.signalboxConsole = shown;
    composer.setSignalboxConsole(shown);
  }

  /** 当前接入的信号员控制台（未接入时为 {@link SignalboxConsole#NONE}）。 */
  public SignalboxConsole signalboxConsole() {
    return signalboxConsole;
  }

  /** 见 {@link PidsComposer#signalboxTarget}。 */
  public ConsoleTarget signalboxTarget(PidsComposer.SignalboxKey key, int x, int y) {
    return composer.signalboxTarget(key, x, y);
  }

  /**
   * 玩家在控制台上点了一下：交给信号员模块（控制台位置取屏幕中间那块地图所在方块的中心）。
   *
   * @param player 点击的玩家
   * @param screenId 被点的屏幕
   * @param target 点到的东西（左键一律是取消选择）
   * @return 交出去了（屏幕应当拍重画）；屏幕不存在、不在运行显示、不是控制台、没绑控制区或世界未加载时为 false
   */
  public boolean pressSignalbox(Player player, UUID screenId, ConsoleTarget target) {
    Optional<PidsScreen> found = registry.find(screenId);
    if (found.isEmpty()) {
      return false;
    }
    PidsScreen screen = found.get();
    if (screen.mode() != PidsScreen.Mode.LIVE
        || screen.zone().isEmpty()
        || screen.operatorCode().isEmpty()
        || !isSignalbox(screen)) {
      return false;
    }
    World world = Bukkit.getWorld(screen.worldId());
    if (world == null) {
      return false;
    }
    PidsScreen.Position center = screen.center();
    Location console = new Location(world, center.x() + 0.5, center.y() + 0.5, center.z() + 0.5);
    try {
      signalboxConsole.press(
          player,
          console,
          screen.id(),
          screen.workstation(),
          screen.operatorCode().get(),
          screen.zone().get(),
          target);
    } catch (RuntimeException ex) {
      logger.warn("信号员控制台处理点击失败: " + ex);
      return false;
    }
    return true;
  }

  /** 控制区目录里的一片（站场图屏、控制台绑定的控制区）。 */
  private Optional<PidsYardZones.Zone> directoryZone(String operator, String code) {
    return controlZones
        .find(operator, code)
        .map(
            found ->
                new PidsYardZones.Zone(
                    found.zone().name(),
                    found.zone().secondaryName(),
                    new YardScope(
                        found.operatorCode(),
                        found.members().stream()
                            .map(m -> new YardArea.Member(m.kind(), m.code()))
                            .toList())));
  }

  /** 屏幕所属运营商名下的控制区，按代码排序；屏幕没有所属运营商时为空。 */
  public List<ControlZoneDirectory.Zone> zoneChoices(PidsScreen screen) {
    return screen.operatorCode().map(controlZones::listByOperator).orElse(List.of());
  }

  /** 按运营商代码与控制区代码查找（都不分大小写）。 */
  public Optional<ControlZoneDirectory.Zone> findZone(String operatorCode, String zoneCode) {
    return controlZones.find(operatorCode, zoneCode);
  }

  /** 屏幕所用布局对站台数的上限（见 {@link PidsPlatformSelection#limit}）；布局缺失时按车站统屏处理。 */
  public OptionalInt platformLimit(PidsScreen screen) {
    return layoutOf(screen).map(PidsPlatformSelection::limit).orElse(OptionalInt.empty());
  }

  /** 公告表。 */
  public PidsBulletinBoard bulletins() {
    return bulletins;
  }

  /**
   * 写库并更新公告表，站台屏下一次检查即按新内容显示。
   *
   * @return 存储不可用或写库失败时为 false（公告表不变）
   */
  public boolean saveBulletin(PidsBulletin bulletin) {
    if (storage == null) {
      return false;
    }
    try {
      storage.pidsBulletins().save(bulletin);
    } catch (StorageException ex) {
      logger.warn("保存站台屏公告失败: " + ex.getMessage());
      return false;
    }
    bulletins.put(bulletin);
    return true;
  }

  /** 删库并移出公告表，站台屏下一次检查即不再显示。 */
  public boolean removeBulletin(PidsBulletin bulletin) {
    if (storage == null) {
      return false;
    }
    try {
      storage.pidsBulletins().delete(bulletin.id());
    } catch (StorageException ex) {
      logger.warn("删除站台屏公告失败: " + ex.getMessage());
      return false;
    }
    bulletins.remove(bulletin.id());
    return true;
  }

  /**
   * 公告在一种布局上的排版。
   *
   * @param layout 布局
   * @param result 排版结果
   */
  public record BulletinFit(PidsLayout layout, PidsBulletinTypesetter.Result result) {}

  /** 公告在会显示它的布局上各排成几页：取本运营商在用的、会轮播公告的布局；本运营商还没有这样的屏幕时取会轮播公告的内置布局 （不拿别人的自定义布局卡住发布）。按布局编号排序。 */
  public List<BulletinFit> bulletinFits(PidsBulletin bulletin) {
    Map<String, PidsLayout> used = new TreeMap<>();
    for (PidsScreen screen : registry.all()) {
      boolean ours =
          screen.station().map(s -> s.operatorCode().equals(bulletin.operatorCode())).orElse(false);
      if (ours) {
        layoutOf(screen)
            .filter(PidsComposer::showsBulletins)
            .ifPresent(layout -> used.put(layout.id(), layout));
      }
    }
    if (used.isEmpty()) {
      layouts.all().stream()
          // 对调出的布局与原布局排版公告相同（公告页占满全屏），不重复列出
          .filter(layout -> PidsLayoutRegistry.BUILT_IN.contains(layout.id()))
          .filter(layout -> !PidsLayoutRegistry.MIRRORED.containsKey(layout.id()))
          .filter(PidsComposer::showsBulletins)
          .forEach(layout -> used.put(layout.id(), layout));
    }
    return used.values().stream()
        .map(layout -> new BulletinFit(layout, composer.typeset(layout, bulletin)))
        .toList();
  }

  /** 见 {@link PidsAccess#canManageCompany}。 */
  public boolean canManageCompany(CommandSender sender, UUID companyId) {
    return access.canManageCompany(sender, companyId);
  }

  /** 见 {@link PidsAccess#manageableCompanies}。 */
  public Predicate<UUID> manageableCompanies(CommandSender sender) {
    return access.manageableCompanies(sender);
  }

  /** 见 {@link PidsAccess#canManage}。 */
  public boolean canManage(CommandSender sender, Optional<PidsStationKey> station) {
    return access.canManage(sender, station);
  }

  /** 见 {@link PidsAccess#canManageOperator}。 */
  public boolean canManageOperator(CommandSender sender, String operatorCode) {
    return access.canManageOperator(sender, Optional.of(operatorCode));
  }

  /** 能否管理这块屏幕（配置、拆除、查看信息）：按屏幕所属运营商判断；车站与运营商都没绑的屏幕只有管理权限才能动。 */
  public boolean canManage(CommandSender sender, PidsScreen screen) {
    return access.canManageOperator(sender, screen.operatorCode());
  }

  /** 见 {@link PidsAccess#canUseTools}。 */
  public boolean canUseTools(CommandSender sender) {
    return access.canUseTools(sender);
  }

  /** 屏幕的修改时刻；SQLite 按毫秒存，截到毫秒以免读回后不相等。 */
  public Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MILLIS);
  }

  private static OptionalLong worldTime(UUID worldId) {
    World world = Bukkit.getWorld(worldId);
    return world == null ? OptionalLong.empty() : OptionalLong.of(world.getTime());
  }

  /**
   * 公开事件：车次取消或重新绑定（取消之后又有车接上）时作废取消行缓存，站台屏、站台广播与线路运行状况屏的下一次取数即可看到；
   * 站台改了（已定的站台变了，或没能停到计划站台）交给站台广播播报“改在 N 站台”。
   */
  private final class CancellationListener implements Listener {
    @EventHandler(priority = EventPriority.MONITOR)
    public void onCancelled(TimetableTripCancelledEvent event) {
      snapshots.invalidateCancellations();
      lineStatuses.invalidateCancellations();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onAssigned(TimetableTripAssignedEvent event) {
      snapshots.invalidateCancellations();
      lineStatuses.invalidateCancellations();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlatform(TrainPlatformAssignedEvent event) {
      Optional<String> from =
          switch (event.getReason()) {
            case CHANGED -> event.getPreviousPlatform();
            case CHANGED_FROM_PLAN -> event.getPlannedPlatform();
            case ASSIGNED -> Optional.empty();
          };
      from.ifPresent(
          previous -> {
            platformChanges.record(
                event.getTrainName(),
                event.getNodeId(),
                previous,
                event.getPlatform(),
                clock.instant());
          });
    }
  }
}
