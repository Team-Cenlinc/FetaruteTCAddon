package org.fetarute.fetaruteTCAddon.passport;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.properties.TrainPropertiesStore;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.bukkit.Bukkit;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.company.api.PlayerIdentityService;
import org.fetarute.fetaruteTCAddon.company.model.IdentityAuthType;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistKey;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteLineChanges;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationPassThrough;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationStopEvent;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationStopObserver;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainTagHelper;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.ShuntingRegistry;
import org.fetarute.fetaruteTCAddon.drive.driver.record.DriveTaskRecord;
import org.fetarute.fetaruteTCAddon.drive.seat.SeatLocator;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;
import org.fetarute.fetaruteTCAddon.utils.ConfigUpdater;

/** 旅行护照的主线程入口。停靠时只读取当前列车、交路与图快照； 同一后台队列按事件先后计算里程、结算、查询，事务提交后再回主线程通知在线玩家。 */
public final class PassportService implements Listener, StationStopObserver, AutoCloseable {
  private static final String FILE = "achievements.yml";
  private final FetaruteTCAddon plugin;
  private final Set<UUID> queries = new HashSet<>();
  private RideSessions sessions = new RideSessions();
  private AchievementBook book = new AchievementBook(List.of(), Map.of());
  private ExecutorService writer;

  public PassportService(FetaruteTCAddon plugin) {
    this.plugin = plugin;
    reload();
  }

  /** 换连接池前排空旧写队列。配置不合法时继续使用最近一次成功读取的规则。 */
  public void reload() {
    close();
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
              .loadCatalog("achievements", AchievementBook.VERSION, AchievementBook::parse);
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
    writer.shutdown();
    try {
      if (!writer.awaitTermination(5, TimeUnit.SECONDS)) {
        plugin.getLogger().warning("旅行护照写入超时，取消排队任务数：" + writer.shutdownNow().size());
      }
    } catch (InterruptedException ex) {
      writer.shutdownNow();
      Thread.currentThread().interrupt();
    }
  }

  @Override
  public void onStationDeparture(StationStopEvent event) {
    observe(event, false);
  }

  @Override
  public void onStationArrival(StationStopEvent event) {
    observe(event, true);
  }

  @Override
  public void onTrainReleased(String trainName, String reason) {
    sessions.release(trainName);
  }

  private void observe(StationStopEvent event, boolean arrival) {
    if (StationPassThrough.active()) {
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
    }
    if (!arrival) {
      var variant =
          TrainTagHelper.readTagValue(properties, ConsistKey.TRAIN_TAG).flatMap(ConsistKey::of);
      sessions.depart(event, variant, passengers.keySet());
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
    var serviceLine =
        RouteLineChanges.lineAt(
            routeStops,
            ride.departure().stopIndex(),
            new RouteLineChanges.LineRef(route.get().operator().code(), route.get().line().code()));
    String operator = serviceLine.operatorCode().toUpperCase(Locale.ROOT);
    String line = operator + ":" + serviceLine.lineCode().toUpperCase(Locale.ROOT);
    String origin = Journey.station(ride.departure()).orElseThrow();
    String destination = Journey.station(event).orElseThrow();
    var provider = plugin.getStorageManager().provider().orElseThrow();
    var rules = book.withPlans(plugin.getConsistPlanService());
    writer.execute(
        () -> {
          OptionalLong distance;
          try {
            distance = Journey.meters(graph, stops, ride.departure(), event);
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
                    operator,
                    line,
                    route.get().operator().companyId(),
                    ride.variant(),
                    passenger.getValue(),
                    ride.seconds(),
                    distance);
            settle(provider, rules, id, passengers.get(id), Optional.of(leg), Optional.empty());
          }
        });
  }

  /** 只响应已经持久化的成绩。数据库统一补算所有未入账的班次，无需假设异步通知有序。 */
  public void onDutyRecorded(DriveTaskRecord record) {
    if (plugin.getStorageManager().isReady()) {
      reconcile(record.playerId(), record.playerName(), Optional.empty());
    }
  }

  /** 同一玩家最多排队一份查询；与写入共用队列，避免到站后立刻查询仍读到旧进度。 */
  public void open(Player player, String section, int page) {
    UUID id = player.getUniqueId();
    if (!plugin.getStorageManager().isReady()) {
      player.sendMessage(plugin.getLocaleManager().component("passport.unavailable"));
      return;
    }
    if (!queries.add(id)) {
      return;
    }
    reconcile(id, player.getName(), Optional.of(new PassportView(section, page)));
  }

  private void reconcile(UUID id, String name, Optional<PassportView> view) {
    var provider = plugin.getStorageManager().provider().orElseThrow();
    var rules = book.withPlans(plugin.getConsistPlanService());
    writer.execute(() -> settle(provider, rules, id, name, Optional.empty(), view));
  }

  private void settle(
      StorageProvider provider,
      AchievementBook rules,
      UUID id,
      String name,
      Optional<Passport.Leg> leg,
      Optional<PassportView> view) {
    try {
      var identity =
          new PlayerIdentityService(provider.playerIdentities())
              .getOrCreate(id, Optional.of(name), IdentityAuthType.ONLINE);
      var result = provider.passports().settle(identity.id(), leg, rules);
      if (view.isEmpty() && result.earned().isEmpty()) {
        return;
      }
      respond(
          id,
          view.isPresent(),
          player -> {
            var locale = plugin.getLocaleManager();
            for (var rule : result.earned()) {
              player.sendMessage(
                  locale.component(
                      "passport.unlock",
                      Map.of("name", rule.name(), "description", rule.description())));
            }
            if (!result.earned().isEmpty()) {
              player.playSound(player.getLocation(), "ui.toast.challenge_complete", 0.5f, 1f);
            }
            view.ifPresent(
                v ->
                    v.show(
                        player, locale, rules, result.passport(), plugin.getConsistPlanService()));
          });
    } catch (RuntimeException ex) {
      plugin.getLogger().warning("旅行护照结算失败：" + id + " " + ex);
      if (view.isPresent()) {
        respond(
            id,
            true,
            p -> p.sendMessage(plugin.getLocaleManager().component("passport.unavailable")));
      }
    }
  }

  private void respond(UUID id, boolean query, java.util.function.Consumer<Player> display) {
    if (!plugin.isEnabled()) {
      return;
    }
    Bukkit.getScheduler()
        .runTask(
            plugin,
            () -> {
              if (query) {
                queries.remove(id);
              }
              Optional.ofNullable(Bukkit.getPlayer(id)).ifPresent(display);
            });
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
    sessions.leaveExcept(event.getPlayer().getUniqueId(), Optional.empty());
  }
}
