package org.fetarute.fetaruteTCAddon.passport;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.properties.TrainPropertiesStore;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.bukkit.Bukkit;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.company.api.StationDirectory;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistKey;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteLineChanges;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.PlatformResolution;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationPassThrough;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationStopEvent;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationStopObserver;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainTagHelper;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.ShuntingRegistry;
import org.fetarute.fetaruteTCAddon.drive.driver.record.DriveTaskRecord;
import org.fetarute.fetaruteTCAddon.drive.seat.SeatLocator;
import org.fetarute.fetaruteTCAddon.interlink.ServerIdentity;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;
import org.fetarute.fetaruteTCAddon.utils.ConfigUpdater;

/** 旅行护照的主线程入口。停靠时只读取当前列车、交路与图快照； 同一后台队列按事件先后计算里程、结算、查询，事务提交后再回主线程通知在线玩家。 */
public final class PassportService implements Listener, StationStopObserver, AutoCloseable {
  static final String FILE = "achievements.yml";
  private final FetaruteTCAddon plugin;
  private final PassportItem item;
  private final PassportView.Queries queries = new PassportView.Queries();
  private RideSessions sessions = new RideSessions();
  private AchievementBook book = new AchievementBook(List.of(), Map.of());
  private ExecutorService writer;
  private PassportWrites writes;
  private java.util.concurrent.CompletableFuture<Void> lastRide =
      java.util.concurrent.CompletableFuture.completedFuture(null);

  /** 所有区间由单线程按提交顺序结算，最后一批完成后再核对待补记区间。 */
  public boolean savingRides() {
    return !lastRide.isDone() || writes.hasPending();
  }

  public PassportService(FetaruteTCAddon plugin) {
    this.plugin = plugin;
    this.item = new PassportItem(plugin);
    reload();
  }

  /** 只换后续结算使用的规则，不中断其他线路的旅行会话。 */
  public void afterOperatorRename(AchievementLineRename change) {
    book = change.rules();
  }

  /** 换连接池前排空旧写队列。配置不合法时继续使用最近一次成功读取的规则。 */
  public void reload() {
    close();
    writes = new PassportWrites();
    writer =
        Executors.newSingleThreadExecutor(
            task -> {
              Thread thread = new Thread(task, "FTA-Passport");
              thread.setDaemon(true);
              return thread;
            });
    try {
      book =
          ConfigUpdater.forFile(
                  plugin.getDataFolder(),
                  FILE,
                  () -> plugin.getResource(FILE),
                  plugin.getLoggerManager())
              .loadCatalog(
                  "achievements",
                  AchievementBook.VERSION,
                  AchievementBook::migrateRoles,
                  AchievementBook::parse);
    } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
      plugin.getLogger().warning("成就配置加载失败，沿用原规则：" + ex);
    }
  }

  @Override
  public void close() {
    sessions = new RideSessions();
    queries.clear();
    if (writer == null) {
      return;
    }
    var retiring = writes;
    writer.execute(() -> retiring.flush(plugin.getLogger()::warning));
    writer.shutdown();
    var retiringWriter = writer;
    writer = null;
    try {
      if (!retiringWriter.awaitTermination(5, TimeUnit.SECONDS)) {
        plugin.getLogger().warning("旅行护照写入超时，取消排队任务数：" + retiringWriter.shutdownNow().size());
      }
    } catch (InterruptedException ex) {
      retiringWriter.shutdownNow();
      Thread.currentThread().interrupt();
    }
  }

  @Override
  public void onStationDeparture(StationStopEvent event) {
    observe(event, false, Optional.empty());
  }

  /** 换号时先终止上一趟旅程。新交路从折返站起算，即使下一站为通过站也保留这次发车。 */
  @Override
  public void onLayoverDeparture(String previousTrainName, StationStopEvent event) {
    sessions.release(previousTrainName);
    observe(event, false, Optional.of(previousTrainName));
  }

  @Override
  public void onStationArrival(StationStopEvent event) {
    observe(event, true, Optional.empty());
  }

  @Override
  public void onTrainReleased(String trainName, String reason) {
    sessions.release(trainName);
  }

  @Override
  public void onPlatformResolved(PlatformResolution resolution) {
    sessions.resolved(resolution);
  }

  private void observe(
      StationStopEvent event, boolean arrival, Optional<String> previousTrainName) {
    if (StationPassThrough.active()) {
      if (arrival) {
        sessions.passed(event);
      }
      return;
    }
    String train = event.trainName();
    var routes = plugin.getRouteDefinitionCache();
    var route = routes.flatMap(cache -> event.routeUuid().flatMap(cache::findRecord));
    var definition = routes.flatMap(cache -> event.routeUuid().flatMap(cache::findById));
    if (route.isEmpty()
        || definition.isEmpty()
        || ShuntingRegistry.isShunting(train)
        || Journey.station(event).isEmpty()
        || !plugin.getStorageManager().isReady()
        || !TrainPropertiesStore.exists(train)) {
      sessions.release(train);
      return;
    }
    var routeStops = routes.orElseThrow().listStops(definition.get().id());
    if (!Journey.passengerStop(
        route.get().route().operationType(), routeStops, event.stopIndex())) {
      // 通过站不能消耗前一站的发车记录。
      if (arrival) {
        sessions.passed(event);
      }
      return;
    }
    var properties = TrainPropertiesStore.get(train);
    MinecartGroup group = properties.getHolder();
    if (group == null || !group.isValid()) {
      sessions.release(train);
      return;
    }
    Map<UUID, String> passengers = new HashMap<>();
    for (var member : group) {
      com.bergerkiller.bukkit.common.entity.CommonEntity<?> entity = member.getEntity();
      for (Player player : entity.getPlayerPassengers()) {
        passengers.put(player.getUniqueId(), player.getName());
      }
    }
    if (!passengers.isEmpty()) {
      plugin.trainCrew(train).forEach(passengers::remove);
      // 折返改名和乘务会话交接并非同一步，旧名下的司机、车掌同样不能作为乘客入账。
      previousTrainName
          .filter(old -> !old.equalsIgnoreCase(train))
          .ifPresent(old -> plugin.trainCrew(old).forEach(passengers::remove));
    }
    if (!arrival) {
      var variant =
          TrainTagHelper.readTagValue(properties, ConsistKey.TRAIN_TAG).flatMap(ConsistKey::of);
      var selected =
          passengers.isEmpty()
              ? Map.<Integer, NodeId>of()
              : plugin
                  .getRuntimeDispatchService()
                  .map(
                      dispatch ->
                          Journey.selectedPlatforms(dispatch, event, definition.get(), routeStops))
                  .orElseGet(Map::of);
      sessions.depart(event, variant, passengers.keySet(), selected);
      return;
    }
    var completed = sessions.arrive(event, passengers.keySet());
    if (completed.isEmpty()) {
      return;
    }
    var ride = completed.get();
    var graph =
        plugin
            .getRailGraphService()
            .getNetworkSnapshot(group.getWorld().getUID())
            .map(snapshot -> snapshot.graph());
    var stops = definition.get().waypoints();
    String server = ServerIdentity.id().orElse("");
    var serviceLine =
        RouteLineChanges.lineAt(
            routeStops,
            ride.departure().stopIndex(),
            new RouteLineChanges.LineRef(route.get().operator().code(), route.get().line().code()));
    String operator = serviceLine.operatorCode().toUpperCase(Locale.ROOT);
    String line = operator + ":" + serviceLine.lineCode().toUpperCase(Locale.ROOT);
    var provider = plugin.getStorageManager().provider().orElseThrow();
    var rules = currentBook();
    String origin =
        PassportStamp.boundStation(
            Journey.station(ride.departure()).orElseThrow(),
            routeStops.get(ride.departure().stopIndex()).stationId(),
            rules.directory());
    String destination =
        PassportStamp.boundStation(
            Journey.station(event).orElseThrow(),
            routeStops.get(event.stopIndex()).stationId(),
            rules.directory());
    var target = writes;
    lastRide =
        java.util.concurrent.CompletableFuture.runAsync(
            () -> {
              OptionalLong distance;
              try {
                distance = Journey.meters(graph, stops, routeStops, ride, event);
              } catch (RuntimeException ex) {
                plugin.getLogger().warning("旅行里程计算失败：" + ex);
                distance = OptionalLong.empty();
              }
              for (var passenger : ride.riders().entrySet()) {
                UUID id = passenger.getKey();
                var leg =
                    new Passport.Leg(
                        origin,
                        destination,
                        route.get().operator().code(),
                        line,
                        route.get().route().patternType(),
                        route.get().operator().companyId(),
                        ride.variant(),
                        server,
                        passenger.getValue(),
                        event.stopIndex(),
                        ride.seconds(),
                        distance);
                settle(
                    target,
                    provider,
                    rules,
                    id,
                    passengers.get(id),
                    Optional.of(leg),
                    Optional.empty());
              }
            },
            writer);
  }

  /** 只响应已经持久化的成绩。数据库统一补算所有未入账的班次，无需假设异步通知有序。 */
  public void onDutyRecorded(DriveTaskRecord record) {
    if (plugin.getStorageManager().isReady()) {
      reconcile(record.playerId(), record.playerName(), Optional.empty());
    }
  }

  /** 领取或补领空白护照，不需要访问数据库。 */
  public void issue(Player player) {
    item.issue(player, plugin.getLocaleManager());
  }

  /** 右键只查当前持有人的档案。空气交互可能已禁止方块操作，单独判断手中物品是否可用。 */
  @EventHandler(priority = EventPriority.HIGHEST)
  public void onRead(PlayerInteractEvent event) {
    if (!event.getAction().isRightClick()
        || event.useItemInHand() == Event.Result.DENY
        || !item.matches(event.getItem())) {
      return;
    }
    event.setCancelled(true);
    Player player = event.getPlayer();
    if (!canRead(player)) {
      return;
    }
    open(player, "book", 1);
  }

  private boolean canRead(Player player) {
    var drive = plugin.getDriveSessionManager();
    if (drive != null && drive.isProtected(player.getUniqueId())) {
      return false;
    }
    if (!player.hasPermission("fetarute.passport")) {
      player.sendMessage(plugin.getLocaleManager().component("error.no-permission"));
      return false;
    }
    return true;
  }

  /** 同一玩家最多排队一份查询；与写入共用队列，避免到站后立刻查询仍读到旧进度。 */
  public void open(Player player, String section, int page) {
    UUID id = player.getUniqueId();
    if (!plugin.getStorageManager().isReady()) {
      player.sendMessage(plugin.getLocaleManager().component("passport.unavailable"));
      return;
    }
    queries
        .begin(id, section, page)
        .ifPresent(view -> reconcile(id, player.getName(), Optional.of(view)));
  }

  private void reconcile(UUID id, String name, Optional<PassportView> view) {
    var provider = plugin.getStorageManager().provider().orElseThrow();
    var rules = currentBook();
    var target = writes;
    writer.execute(() -> settle(target, provider, rules, id, name, Optional.empty(), view));
  }

  private void settle(
      PassportWrites target,
      StorageProvider provider,
      AchievementBook rules,
      UUID id,
      String name,
      Optional<Passport.Leg> leg,
      Optional<PassportView> view) {
    var earned = new ArrayList<AchievementBook.Rule>();
    Optional<Passport> result;
    try {
      result = Optional.of(target.settle(provider, rules, id, name, leg, earned::addAll));
    } catch (RuntimeException ex) {
      plugin.getLogger().warning("旅行护照结算失败：" + id + " " + ex);
      result = Optional.empty();
    }
    if (plugin.isEnabled() && (view.isPresent() || !earned.isEmpty())) {
      var snapshot = result;
      Bukkit.getScheduler()
          .runTask(plugin, () -> respond(target, id, view, rules, snapshot, earned));
    }
  }

  /** 只投递当前连接池的结果。解锁提示取决于已提交的区间，查询失败不影响这些提示。 */
  private void respond(
      PassportWrites target,
      UUID id,
      Optional<PassportView> view,
      AchievementBook rules,
      Optional<Passport> result,
      List<AchievementBook.Rule> earned) {
    if (target != writes) {
      return;
    }
    var requested = view.filter(v -> queries.complete(id, v));
    Player player = Bukkit.getPlayer(id);
    if (player == null) {
      return;
    }
    var locale = plugin.getLocaleManager();
    for (var rule : earned) {
      player.sendMessage(
          locale.component(
              "passport.unlock", Map.of("name", rule.name(), "description", rule.description())));
    }
    if (!earned.isEmpty()) {
      player.playSound(player.getLocation(), "ui.toast.challenge_complete", 0.5f, 1f);
    }
    if (requested.isEmpty() || !player.hasPermission("fetarute.passport")) {
      return;
    }
    var page = requested.get();
    if (page.section().equals("book") && (!item.heldBy(player) || !canRead(player))) {
      return;
    }
    if (result.isEmpty()) {
      player.sendMessage(locale.component("passport.unavailable"));
      return;
    }
    page.show(player, locale, rules, result.get(), rules.plans(), rules.directory());
  }

  private AchievementBook currentBook() {
    return book.withCatalog(
        plugin.getConsistPlanService(),
        plugin
            .getStationDirectory()
            .map(StationDirectory::snapshot)
            .orElseGet(StationDirectory::detachedSnapshot));
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onDismount(EntityDismountEvent event) {
    if (event.getEntity() instanceof Player player) {
      Bukkit.getScheduler()
          .runTask(
              plugin,
              () ->
                  sessions.leaveExcept(
                      player.getUniqueId(),
                      SeatLocator.locate(player).map(seat -> seat.trainName())));
    }
  }

  @EventHandler
  public void onQuit(PlayerQuitEvent event) {
    queries.cancel(event.getPlayer().getUniqueId());
    sessions.leaveExcept(event.getPlayer().getUniqueId(), Optional.empty());
  }
}
