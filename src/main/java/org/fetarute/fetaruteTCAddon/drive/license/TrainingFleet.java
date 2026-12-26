package org.fetarute.fetaruteTCAddon.drive.license;

import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import com.bergerkiller.bukkit.tc.properties.TrainPropertiesStore;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteCouplingDirectives;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RouteProgressRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainSpawnTagInitializer;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainTagHelper;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverStationStop;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.StopAlignment;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.RouteSpawnServices;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SimpleTicketAssigner;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnDirectiveParser;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnManager;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnService;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnTicket;
import org.fetarute.fetaruteTCAddon.drive.DrivePermissions;
import org.fetarute.fetaruteTCAddon.drive.session.DriveSession;
import org.fetarute.fetaruteTCAddon.drive.session.DriveSessionManager;
import org.fetarute.fetaruteTCAddon.drive.session.TrainingReturn;

/** 新手教程专车。主线程按票号追踪从排队到回收的全过程。车名仅供定位，不能作为接管或销毁依据。 训练不借用运营车，不写入叫车恢复表。若关服时未能回收，启动后只清理仍带同一训练标记的实体。 */
public final class TrainingFleet {
  private final FetaruteTCAddon plugin;
  private final LicenseService licenses;
  private final Map<UUID, Lesson> lessons = new HashMap<>();
  private final Map<UUID, Instant> cooldown = new HashMap<>();

  /** 仅统计仍有实体或离线编组的遗留训练车，键为票号，值为交路。 */
  private Map<UUID, UUID> orphanRoutes = new HashMap<>();

  private Instant nextSweep = Instant.EPOCH;
  private boolean recovered;

  TrainingFleet(FetaruteTCAddon plugin, LicenseService licenses) {
    this.plugin = plugin;
    this.licenses = licenses;
  }

  private TrainingConfig settings() {
    return licenses.config().training();
  }

  /** 每张票只能从排队进入一次待接；取消与实体化相撞时，晚到的车直接进入回收。 */
  static final class Lesson {
    final UUID ticket;
    final UUID owner;
    final UUID route;
    Instant deadline;
    Optional<String> name = Optional.empty();
    Optional<Location> depotReturn = Optional.empty();
    Optional<DriverStationStop> lastStop = Optional.empty();
    boolean notified;
    boolean boarded;
    boolean retiring;

    Lesson(UUID ticket, UUID owner, UUID route, Instant now, TrainingConfig settings) {
      this.ticket = ticket;
      this.owner = owner;
      this.route = route;
      deadline = now.plusSeconds(settings.tutorialWaitSeconds());
    }

    boolean live(Instant now) {
      return !retiring && now.isBefore(deadline);
    }

    boolean dispatch(String train, Instant now, TrainingConfig config) {
      if (name.isPresent()) {
        return false;
      }
      name = Optional.of(train);
      if (!live(now)) {
        retiring = true;
        return false;
      }
      deadline = now.plusSeconds(config.tutorialWaitSeconds());
      return true;
    }

    boolean board(Instant now, TrainingConfig config) {
      if (!live(now) || boarded || name.isEmpty()) {
        return false;
      }
      boarded = true;
      deadline = now.plus(Duration.ofMinutes(config.tutorialMinutes()));
      return true;
    }
  }

  /** 申请一次训练专车；重复点击不刷新时限，也不重排。 */
  public LicenseService.Reply request(Player player, String code) {
    UUID id = player.getUniqueId();
    DriveSessionManager drive = plugin.getDriveSessionManager();
    if (!eligible(player) || drive.crewDuty().busy(id).isPresent()) {
      return reply("need-tutorial");
    }
    if (!drive.driverTasksOpen()
        || drive.tasks().congestionProtection().open(Instant.now())
        || !plugin.getConfigManager().current().spawnSettings().enabled()
        || plugin.getSpawnTicketAssigner().isEmpty()
        || plugin.getRuntimeDispatchService().isEmpty()) {
      return reply("unavailable");
    }
    Optional<RouteDefinitionCache> cache = plugin.getRouteDefinitionCache();
    Optional<SpawnManager> manager = plugin.getSpawnManager();
    RouteId key = RouteId.of(code.trim());
    if (!settings().allowsTutorial(key) || cache.isEmpty() || manager.isEmpty()) {
      return reply("invalid");
    }
    Optional<UUID> route = cache.get().findUuid(key);
    if (route.isEmpty() || !available(cache.get(), route.get())) {
      return reply("invalid");
    }
    Instant now = Instant.now();
    Optional<SpawnService> service =
        RouteSpawnServices.forRoute(
            manager.get(),
            cache.get(),
            company ->
                plugin
                    .getStationDirectory()
                    .flatMap(directory -> directory.snapshot().company(company))
                    .map(record -> record.code()),
            route.get(),
            plugin.getLogger()::fine);
    if (service.isEmpty()) {
      return reply("unavailable");
    }
    // 启动后首个巡检之前也不能绕过离线编组限额。
    if (!recovered && !recover(now)) {
      return reply("unavailable");
    }
    UUID ticket = UUID.randomUUID();
    String outcome = reserve(ticket, id, route.get(), now);
    if (!outcome.equals("queued")) {
      return reply(outcome);
    }
    try {
      manager.get().requeue(SpawnTicket.tutorial(ticket, service.get(), now));
    } catch (RuntimeException failure) {
      lessons.get(ticket).retiring = true;
      plugin.getLogger().warning("训练车出票失败 " + ticket + " " + failure);
      return reply("unavailable");
    }
    return new LicenseService.Reply(
        "drive.license.train.queued",
        Map.of(
            "route",
            code,
            "depot",
            service.get().depotNodeId(),
            "seconds",
            String.valueOf(settings().tutorialWaitSeconds())));
  }

  private boolean eligible(Player player) {
    DriveSessionManager drive = plugin.getDriveSessionManager();
    return drive != null
        && player != null
        && player.isOnline()
        && player.hasPermission(DrivePermissions.BASE)
        && player.hasPermission(DrivePermissions.TUTORIAL)
        && licenses.canTrainOnRoute(player.getUniqueId())
        && drive.tutorials().requested(player.getUniqueId());
  }

  /** 训练场只允许从车库新建编组；回库、临时书本和候车复用交路不能当作车源。 */
  boolean available(RouteDefinitionCache cache, UUID route) {
    Optional<RouteDefinition> definition = cache.findById(route);
    return definition.isPresent()
        && settings().allowsTutorial(definition.get().id())
        && definition.get().waypoints().size() > 1
        && cache.listStops(definition.get().id()).stream()
            .noneMatch(
                stop ->
                    RouteCouplingDirectives.rawDecouple(stop).isPresent()
                        || RouteCouplingDirectives.rawCouple(stop).isPresent())
        && plugin
            .getCouplerService()
            .filter(c -> c.coupling().participatesInCoupling(route))
            .isEmpty()
        && cache
            .findRecord(route)
            .filter(
                record ->
                    record.route().operationType() != RouteOperationType.RETURN
                        && record.route().bookSource().isEmpty())
            .isPresent()
        && cache
            .findStop(definition.get().id(), 0)
            .flatMap(stop -> SpawnDirectiveParser.findDirectiveTarget(stop, "CRET"))
            .isPresent();
  }

  private static LicenseService.Reply reply(String key) {
    return LicenseService.Reply.of("drive.license.train." + key);
  }

  String reserve(UUID ticket, UUID owner, UUID route, Instant now) {
    if (lessons.values().stream().anyMatch(lesson -> lesson.owner.equals(owner))) {
      return "exists";
    }
    if (now.isBefore(cooldown.getOrDefault(owner, Instant.EPOCH))) {
      return "cooldown";
    }
    if (lessons.size() + orphanRoutes.size() >= settings().tutorialLimit()
        || orphanRoutes.containsValue(route)
        || lessons.values().stream().anyMatch(lesson -> lesson.route.equals(route))) {
      return "busy";
    }
    lessons.put(ticket, new Lesson(ticket, owner, route, now, settings()));
    cooldown.put(owner, now.plusSeconds(settings().tutorialCooldownSeconds()));
    return "queued";
  }

  /** 发车侧真正出库前复查，排队期间取消的票即使仍在队列中也不能生成。 */
  public boolean pending(SpawnTicket ticket) {
    Lesson lesson = lessons.get(ticket.id());
    return ticket.tutorial()
        && lesson != null
        && lesson.name.isEmpty()
        && lesson.live(Instant.now())
        && lesson.route.equals(ticket.service().routeId())
        && plugin
            .getRouteDefinitionCache()
            .filter(cache -> available(cache, lesson.route))
            .isPresent()
        && plugin.getDriveSessionManager().driverTasksOpen()
        && eligible(plugin.getServer().getPlayer(lesson.owner));
  }

  /** 实体化事务提交后才允许上车。 */
  public void dispatched(SpawnTicket ticket, String name) {
    Lesson lesson = lessons.get(ticket.id());
    if (lesson != null && ticket.tutorial() && lesson.route.equals(ticket.service().routeId())) {
      lesson.dispatch(name, Instant.now(), settings());
    }
  }

  /** 只在车头实体可用后通知一次，派车回调先于实体可见时在下次巡检重试。 */
  private void notifyReady(Lesson lesson, TrainProperties train, Player player, Instant now) {
    var group = train.getHolder();
    if (group == null || !group.isValid() || group.isEmpty()) {
      return;
    }
    Location location = group.head().getEntity().getLocation();
    lesson.depotReturn = TrainingReturn.beside(location, StopAlignment.travel(group));
    player.sendMessage(
        plugin
            .getLocaleManager()
            .component(
                "drive.license.train.ready",
                Map.of(
                    "train", train.getTrainName(),
                    "world", group.getWorld().getName(),
                    "x", String.valueOf(location.getBlockX()),
                    "y", String.valueOf(location.getBlockY()),
                    "z", String.valueOf(location.getBlockZ()),
                    "seconds",
                        String.valueOf(
                            Math.max(1, Duration.between(now, lesson.deadline).toSeconds())))));
    lesson.notified = true;
  }

  /** 手动就座和自动送入驾驶室共用同一张待接票。 */
  public Optional<String> waitingTrain(UUID owner) {
    return lessons.values().stream()
        .filter(l -> l.owner.equals(owner) && !l.boarded && l.live(Instant.now()))
        .findFirst()
        .flatMap(l -> l.name);
  }

  /** 校验持票人、物理车、交路与接车阶段。 */
  public Optional<UUID> permit(Player player, TrainProperties train, boolean boarded) {
    if (!eligible(player)) {
      return Optional.empty();
    }
    return TrainSpawnTagInitializer.tutorialTicket(train)
        .map(lessons::get)
        .filter(
            l ->
                l.owner.equals(player.getUniqueId())
                    && l.live(Instant.now())
                    && l.boarded == boarded)
        .filter(l -> l.name.filter(train.getTrainName()::equals).isPresent())
        .filter(
            l ->
                TrainTagHelper.readUuidTag(train, RouteProgressRegistry.TAG_ROUTE_ID)
                    .filter(l.route::equals)
                    .isPresent())
        .filter(
            l ->
                plugin
                    .findRouteDefinitionById(l.route)
                    .map(RouteDefinition::id)
                    .filter(settings()::allowsTutorial)
                    .isPresent())
        .map(l -> l.ticket);
  }

  /** 只在控车链路建立后撤销车库扣车。 */
  public void boarded(UUID ticket, TrainProperties train) {
    Lesson lesson = lessons.get(ticket);
    if (lesson != null && matches(lesson, train) && lesson.board(Instant.now(), settings())) {
      // 玩家可能已在车库等候，在首轮出车通知前就坐下。
      if (!lesson.notified) {
        var group = train.getHolder();
        if (group != null && group.isValid() && !group.isEmpty()) {
          lesson.depotReturn =
              TrainingReturn.beside(
                  group.head().getEntity().getLocation(), StopAlignment.travel(group));
        }
      }
      plugin
          .getRuntimeDispatchService()
          .ifPresent(
              dispatch ->
                  dispatch.releaseDepartureGate(
                      lesson.name.orElseThrow(), SimpleTicketAssigner.DRIVER_PICKUP_GATE));
    }
  }

  /** 到达收车点时先标记，下一次巡检再操作实体，避免在 TrainCarts 物理回调里销毁。 */
  public void retire(UUID ticket) {
    Lesson lesson = lessons.get(ticket);
    if (lesson != null) {
      lesson.retiring = true;
    }
  }

  /** 手动退出和终点交还都可能先于回收巡检。保留本次训练最后停靠的站，重试送客时仍可使用。 */
  public void ended(UUID ticket, Optional<DriverStationStop> stop) {
    Lesson lesson = lessons.get(ticket);
    if (lesson != null) {
      lesson.retiring = true;
      lesson.lastStop = stop;
    }
  }

  void quit(UUID owner) {
    lessons.values().stream().filter(l -> l.owner.equals(owner)).forEach(l -> l.retiring = true);
  }

  void shutdown() {
    lessons.values().forEach(l -> l.retiring = true);
    tickLessons(Instant.now());
  }

  /** 每半秒检查超时。撤票失败可能表示实体化已经开始，须继续占名额直到事务结束。 */
  void tickLessons(Instant now) {
    cooldown.values().removeIf(until -> !now.isBefore(until));
    for (Lesson lesson : List.copyOf(lessons.values())) {
      try {
        maintain(lesson, now);
      } catch (RuntimeException failure) {
        lesson.retiring = true;
        plugin.getLogger().warning("训练车回收待重试 " + lesson.ticket + " " + failure);
      }
    }
  }

  /** 恢复失败时禁止新申请，避免把一次读不到属性误判为全场空闲。 */
  void tick(Instant now) {
    tickLessons(now);
    if (!now.isBefore(nextSweep)) {
      recover(now);
    }
  }

  /** 先登记全部遗留票据，再尝试送客、收车。离线车和未能安全送客的列车继续占用限额。 */
  private boolean recover(Instant now) {
    nextSweep = now.plusSeconds(30);
    try {
      recoverTrains(List.copyOf(TrainPropertiesStore.getAll()));
      recovered = true;
    } catch (RuntimeException | LinkageError failure) {
      recovered = false;
      plugin.getLogger().warning("训练车遗留检查失败，稍后重试 " + failure);
    }
    return recovered;
  }

  void recoverTrains(List<TrainProperties> trains) {
    Map<UUID, UUID> routes = new HashMap<>();
    Map<UUID, TrainProperties> orphans = new HashMap<>();
    for (TrainProperties train : trains) {
      Optional<UUID> ticket = TrainSpawnTagInitializer.tutorialTicket(train);
      if (ticket.isEmpty()
          || lessons.containsKey(ticket.get())
          || !TrainTagHelper.hasGroup(train)) {
        continue;
      }
      routes.put(
          ticket.get(),
          TrainTagHelper.readUuidTag(train, RouteProgressRegistry.TAG_ROUTE_ID).orElseThrow());
      orphans.put(ticket.get(), train);
    }
    orphanRoutes = routes;
    orphans.forEach(
        (ticket, train) -> {
          if (plugin
              .getDriveSessionManager()
              .reclaimTutorial(train, ticket, Optional.empty(), Optional.empty())) {
            orphanRoutes.remove(ticket);
          }
        });
  }

  private void maintain(Lesson lesson, Instant now) {
    DriveSessionManager drive = plugin.getDriveSessionManager();
    Player player = plugin.getServer().getPlayer(lesson.owner);
    boolean driving = drive.isDriving(lesson.owner);
    boolean lostSession =
        lesson.boarded
            && drive
                .sessionOf(lesson.owner)
                .flatMap(DriveSession::tutorialDrive)
                .filter(lesson.ticket::equals)
                .isEmpty();
    if (!lesson.live(now)
        || !eligible(player)
        || !drive.driverTasksOpen()
        || lostSession
        || driving != lesson.boarded
        || plugin
            .findRouteDefinitionById(lesson.route)
            .map(RouteDefinition::id)
            .filter(settings()::allowsTutorial)
            .isEmpty()) {
      lesson.retiring = true;
    }
    if (lesson.name.isEmpty()) {
      plugin
          .getSpawnTicketAssigner()
          .ifPresent(
              assigner -> {
                if ((lesson.retiring && assigner.withdraw(lesson.ticket))
                    || !assigner.isTicketLive(lesson.ticket)) {
                  finish(lesson, player);
                }
              });
      return;
    }
    String name = lesson.name.get();
    Optional<TrainProperties> found =
        Optional.of(name)
            .filter(TrainPropertiesStore::exists)
            .map(TrainPropertiesStore::get)
            .filter(train -> matches(lesson, train));
    if (found.isEmpty()) {
      // 改名时不能释放名额再生成一列，先按票号确认旧实体是否仍在。
      found =
          TrainPropertiesStore.getAll().stream()
              .filter(train -> matches(lesson, train))
              .findFirst();
      if (found.isEmpty()) {
        // 出车回调与属性可见之间保留名额，不能在此时再申请第二辆。
        if (lesson.retiring || lesson.notified || lesson.boarded) {
          finish(lesson, player);
        }
        return;
      }
      lesson.retiring = true;
      lesson.name = found.map(TrainProperties::getTrainName);
    }
    if (!lesson.retiring && !lesson.boarded) {
      // 重载等情况丢了车库扣车锁，不能任由无人驾驶的训练车开走。
      if (plugin.getRuntimeDispatchService().filter(d -> d.hasDepartureGate(name)).isEmpty()) {
        lesson.retiring = true;
      } else if (!lesson.notified) {
        notifyReady(lesson, found.get(), player, now);
      }
    }
    if (lesson.retiring
        && drive.reclaimTutorial(found.get(), lesson.ticket, lesson.depotReturn, lesson.lastStop)) {
      finish(lesson, player);
    }
  }

  private static boolean matches(Lesson lesson, TrainProperties train) {
    return TrainSpawnTagInitializer.tutorialTicket(train).filter(lesson.ticket::equals).isPresent();
  }

  private void finish(Lesson lesson, Player player) {
    lessons.remove(lesson.ticket);
    if (player != null) {
      player.sendMessage(plugin.getLocaleManager().component("drive.license.train.closed"));
    }
  }
}
