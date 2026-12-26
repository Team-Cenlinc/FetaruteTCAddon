package org.fetarute.fetaruteTCAddon.drive.license;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.TrainCarts;
import com.bergerkiller.bukkit.tc.offline.train.OfflineGroupManager;
import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import com.bergerkiller.bukkit.tc.properties.TrainPropertiesStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachment;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.company.model.Route;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.coupler.CoupleService;
import org.fetarute.fetaruteTCAddon.coupler.CouplerService;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchService;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainSpawnTagInitializer;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnService;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnTicket;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.TicketAssigner;
import org.fetarute.fetaruteTCAddon.drive.DrivePermissions;
import org.fetarute.fetaruteTCAddon.drive.session.DriveSessionManager;
import org.fetarute.fetaruteTCAddon.drive.tutorial.DriveTutorials;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("新手教程训练场")
class TrainingFleetTest {
  private final UUID ticket = UUID.randomUUID();
  private final UUID owner = UUID.randomUUID();
  private final UUID route = UUID.randomUUID();
  private static final Instant NOW = Instant.parse("2026-12-26T00:00:00Z");

  @Test
  @DisplayName("旧配置、空列表、裸代码、通配和错误类型都不能开放调度车，路考名单也不授权")
  void closedByDefault() throws Exception {
    for (String setting :
        List.of(
            "",
            "tutorial-routes: []",
            "tutorial-routes: ['UP', '*', 'OP:TEST:*', 'OP::UP']",
            "tutorial-routes: 'OP:TEST:UP'")) {
      YamlConfiguration yaml = new YamlConfiguration();
      yaml.loadFromString("routes: [UP]\n" + setting);
      List<String> warnings = new ArrayList<>();
      TrainingConfig config = TrainingConfig.from(yaml, warnings::add);
      assertTrue(config.allowsRoute("up"));
      assertFalse(config.allowsTutorial(RouteId.of("OP:TEST:UP")));
      assertTrue(config.tutorialRoutes().isEmpty());
      assertEquals(setting.isEmpty() || setting.endsWith("[]"), warnings.isEmpty());
    }
  }

  private LicenseConfig config() {
    YamlConfiguration yaml = new YamlConfiguration();
    yaml.set("training.tutorial-routes", List.of(" OP:TEST:UP ", "op:test:up", "OP:TEST:DOWN"));
    yaml.set("training.tutorial-limit", 2);
    return LicenseConfig.from(yaml, message -> fail(message));
  }

  @Test
  @DisplayName("训练交路不按显示线路和裸交路码匹配，原路考练习规则不变")
  void exactRoutes() {
    TrainingConfig settings = config().training();
    assertEquals(List.of("OP:TEST:UP", "OP:TEST:DOWN"), settings.tutorialRoutes());
    assertTrue(settings.allowsTutorial(RouteId.of("op:test:up")));
    assertFalse(settings.allowsTutorial(RouteId.of("OP:LINE:UP")));
    assertFalse(settings.allowsTutorial(RouteId.of("OTHER:TEST:UP")));
    assertTrue(settings.allowsRoute("ANY"));
  }

  @Test
  @DisplayName("排队、正在撤票和回收均占用名额，不能换交路刷车")
  void bounded() {
    LicenseService service = mock(LicenseService.class);
    when(service.config()).thenReturn(config());
    TrainingFleet fleet = new TrainingFleet(mock(FetaruteTCAddon.class), service);
    assertEquals("queued", fleet.reserve(ticket, owner, route, NOW));
    assertEquals("exists", fleet.reserve(UUID.randomUUID(), owner, UUID.randomUUID(), NOW));
    assertEquals("busy", fleet.reserve(UUID.randomUUID(), UUID.randomUUID(), route, NOW));
    assertFalse(fleet.cancel(UUID.randomUUID()));
    assertTrue(fleet.cancel(owner));
    assertFalse(fleet.cancel(owner));
    assertEquals("exists", fleet.reserve(UUID.randomUUID(), owner, route, NOW.plusSeconds(80)));
    assertEquals(
        "queued", fleet.reserve(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), NOW));
    assertEquals(
        "busy", fleet.reserve(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), NOW));
  }

  @Test
  @DisplayName("放弃见习考试时撤销预约与临时权限，撤票确认前保留名额，确认后仍有冷却")
  void abandonLearner() {
    FetaruteTCAddon plugin = mock(FetaruteTCAddon.class);
    when(plugin.namespace()).thenReturn("fetarutetcaddon");
    when(plugin.getName()).thenReturn("FetaruteTCAddon");
    DriveSessionManager drive = mock(DriveSessionManager.class);
    DriveTutorials tutorials = mock(DriveTutorials.class);
    when(drive.tutorials()).thenReturn(tutorials);
    when(plugin.getDriveSessionManager()).thenReturn(drive);
    when(plugin.getServer()).thenReturn(mock(Server.class));
    TicketAssigner assigner = mock(TicketAssigner.class);
    when(plugin.getSpawnTicketAssigner()).thenReturn(Optional.of(assigner));
    when(assigner.withdraw(ticket)).thenReturn(true);
    Player player = mock(Player.class);
    PermissionAttachment attachment = mock(PermissionAttachment.class);
    when(player.getUniqueId()).thenReturn(owner);
    when(player.addAttachment(plugin)).thenReturn(attachment);
    LicenseService licenses = new LicenseService(plugin, () -> drive, config());
    TrainingFleet fleet = licenses.trainingFleet();
    licenses.beginExam(
        player,
        new LicenseService.Exam(
            "learner", LicenseClass.Exam.TUTORIAL, NOW.plusSeconds(600), false));
    assertFalse(licenses.grantedNodes(owner).isEmpty());
    assertEquals("queued", fleet.reserve(ticket, owner, route, NOW));
    try (var bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(() -> Bukkit.getPlayer(owner)).thenReturn(player);
      assertEquals("drive.license.abandon.exam", licenses.abandon(player).key());
    }
    verify(tutorials).cancel(owner);
    verify(attachment).remove();
    assertTrue(licenses.grantedNodes(owner).isEmpty());
    assertEquals("drive.license.abandon.none", licenses.abandon(player).key());
    assertEquals("exists", fleet.reserve(UUID.randomUUID(), owner, route, NOW));
    fleet.tickLessons(NOW.plusSeconds(1));
    verify(assigner).withdraw(ticket);
    assertEquals("cooldown", fleet.reserve(UUID.randomUUID(), owner, route, NOW.plusSeconds(59)));
    assertEquals("queued", fleet.reserve(UUID.randomUUID(), owner, route, NOW.plusSeconds(60)));
    assertEquals("drive.license.abandon.tutorial", licenses.abandon(player).key());
  }

  @Test
  @DisplayName("申请人离线后先撤票，实体化事务未结束时保留名额，撤票后仍有个人冷却")
  void withdrawAndCooldown() {
    FetaruteTCAddon plugin = mock(FetaruteTCAddon.class);
    LicenseService service = mock(LicenseService.class);
    when(service.config()).thenReturn(config());
    when(plugin.getDriveSessionManager()).thenReturn(mock(DriveSessionManager.class));
    TicketAssigner assigner = mock(TicketAssigner.class);
    when(plugin.getSpawnTicketAssigner()).thenReturn(Optional.of(assigner));
    when(assigner.isTicketLive(ticket)).thenReturn(true);
    when(assigner.withdraw(ticket)).thenReturn(false, true);
    TrainingFleet fleet = new TrainingFleet(plugin, service);
    assertEquals("queued", fleet.reserve(ticket, owner, route, NOW));
    when(plugin.getServer()).thenReturn(mock(Server.class));
    fleet.tickLessons(NOW.plusSeconds(1));
    verify(assigner).withdraw(ticket);
    assertEquals("exists", fleet.reserve(UUID.randomUUID(), owner, route, NOW.plusSeconds(1)));
    fleet.tickLessons(NOW.plusSeconds(2));
    assertEquals("cooldown", fleet.reserve(UUID.randomUUID(), owner, route, NOW.plusSeconds(59)));
    assertEquals("queued", fleet.reserve(UUID.randomUUID(), owner, route, NOW.plusSeconds(60)));
  }

  @Test
  @DisplayName("迟到的派车回调只记录待回收车辆，不能重开接车窗口")
  void expiredTicket() {
    TrainingConfig config = TrainingConfig.defaults();
    TrainingFleet.Lesson pending = new TrainingFleet.Lesson(ticket, owner, route, NOW, config);
    assertFalse(pending.dispatch("train", NOW.plusSeconds(300), config));
    assertTrue(pending.retiring);
    assertEquals(Optional.of("train"), pending.name);
    assertFalse(pending.board(NOW.plusSeconds(301)));
  }

  @Test
  @DisplayName("排队、接车各限五分钟，已接车的学员可持续练习，撤销仍立即生效")
  void deadlines() {
    TrainingConfig config = TrainingConfig.defaults();
    TrainingFleet.Lesson lesson = new TrainingFleet.Lesson(ticket, owner, route, NOW, config);
    assertFalse(lesson.board(NOW));
    assertTrue(lesson.dispatch("train", NOW.plusSeconds(250), config));
    assertFalse(lesson.dispatch("other", NOW.plusSeconds(260), config));
    assertTrue(lesson.live(NOW.plusSeconds(549)));
    TrainingFleet.Lesson unattended = new TrainingFleet.Lesson(ticket, owner, route, NOW, config);
    assertTrue(unattended.dispatch("train", NOW.plusSeconds(250), config));
    assertFalse(unattended.live(NOW.plusSeconds(550)));
    assertFalse(unattended.board(NOW.plusSeconds(550)));
    assertTrue(lesson.board(NOW.plusSeconds(540)));
    assertFalse(lesson.board(NOW.plusSeconds(600)));
    assertTrue(lesson.live(NOW.plusSeconds(86400)));
    lesson.retiring = true;
    assertFalse(lesson.live(NOW.plusSeconds(86400)));
  }

  @Test
  @DisplayName("首次安装默认等五分钟，原有短时限仍生效，最长十分钟")
  void configuredWait() {
    YamlConfiguration yaml = new YamlConfiguration();
    assertEquals(300, TrainingConfig.defaults().tutorialWaitSeconds());
    for (int value : List.of(90, 300, 600, 3600)) {
      yaml.set("tutorial-wait-seconds", value);
      assertEquals(
          Math.min(600, value),
          TrainingConfig.from(yaml, message -> fail(message)).tutorialWaitSeconds());
    }
  }

  private RouteDefinitionCache.RouteEntry trainingEntry(FetaruteTCAddon plugin) {
    RouteDefinitionCache cache = mock(RouteDefinitionCache.class);
    RouteDefinition definition =
        new RouteDefinition(
            RouteId.of("OP:TEST:UP"),
            List.of(NodeId.of("OP:D:YARD:1"), NodeId.of("OP:S:END:1")),
            Optional.empty());
    Route entity = mock(Route.class);
    when(entity.operationType()).thenReturn(RouteOperationType.OPERATION);
    RouteDefinitionCache.RouteRecord record = mock(RouteDefinitionCache.RouteRecord.class);
    when(record.route()).thenReturn(entity);
    RouteStop depot = mock(RouteStop.class);
    when(depot.notes()).thenReturn(Optional.of("CRET OP:D:YARD:1"));
    var entry =
        new RouteDefinitionCache.RouteEntry(
            route, definition, record, List.of(depot, mock(RouteStop.class)));
    when(plugin.getRouteDefinitionCache()).thenReturn(Optional.of(cache));
    when(cache.findEntry(route)).thenReturn(Optional.of(entry));
    when(cache.entries()).thenReturn(List.of(entry));
    return entry;
  }

  @Test
  @DisplayName("交路开关优先于 YAML，独立于周期发车，不完整的授权不能放行")
  void routeSwitchOverridesLegacyList() {
    FetaruteTCAddon plugin = mock(FetaruteTCAddon.class);
    LicenseService licenses = mock(LicenseService.class);
    when(licenses.config()).thenReturn(LicenseConfig.defaults());
    var entry = trainingEntry(plugin);
    Route entity = entry.record().route();
    TrainingFleet fleet = new TrainingFleet(plugin, licenses);
    assertTrue(fleet.routes().isEmpty());
    when(entity.metadata()).thenReturn(Map.of("training", true, "spawn_enabled", false));
    assertEquals(List.of("OP:TEST:UP"), fleet.routes());
    when(licenses.config()).thenReturn(config());
    assertEquals(List.of("OP:TEST:UP"), fleet.routes());
    when(entity.metadata()).thenReturn(Map.of("training", false));
    assertFalse(fleet.enabled(route));
    assertTrue(fleet.routes().isEmpty());
    when(entity.metadata()).thenReturn(Map.of("training", "bad"));
    assertTrue(fleet.routes().isEmpty());
    when(entity.metadata()).thenReturn(Map.of());
    assertEquals(List.of("OP:TEST:UP"), fleet.routes());
    when(entity.operationType()).thenReturn(RouteOperationType.RETURN);
    assertTrue(fleet.routes().isEmpty());
    assertFalse(
        config().training().allowsTutorial(RouteId.of(route.toString()), Map.of("training", true)));
  }

  @Test
  @DisplayName("排队期间关闭训练开关立即拒绝出库，并在巡检中撤票")
  void disableWhilePending() {
    FetaruteTCAddon plugin = mock(FetaruteTCAddon.class);
    LicenseService licenses = mock(LicenseService.class);
    when(licenses.config()).thenReturn(config());
    when(licenses.hasTutorialQualification(owner)).thenReturn(true);
    var entry = trainingEntry(plugin);
    DriveSessionManager drive = mock(DriveSessionManager.class);
    when(plugin.getDriveSessionManager()).thenReturn(drive);
    when(drive.driverTasksOpen()).thenReturn(true);
    DriveTutorials tutorials = mock(DriveTutorials.class);
    when(drive.tutorials()).thenReturn(tutorials);
    when(tutorials.requested(owner)).thenReturn(true);
    Player player = mock(Player.class);
    when(player.isOnline()).thenReturn(true);
    when(player.hasPermission(anyString())).thenReturn(true);
    when(player.getUniqueId()).thenReturn(owner);
    Server server = mock(Server.class);
    when(plugin.getServer()).thenReturn(server);
    when(server.getPlayer(owner)).thenReturn(player);
    TicketAssigner assigner = mock(TicketAssigner.class);
    when(plugin.getSpawnTicketAssigner()).thenReturn(Optional.of(assigner));
    when(assigner.withdraw(ticket)).thenReturn(true);
    when(plugin.getLocaleManager()).thenReturn(mock(LocaleManager.class));
    TrainingFleet fleet = new TrainingFleet(plugin, licenses);
    SpawnService service = mock(SpawnService.class);
    when(service.routeId()).thenReturn(route);
    Instant now = Instant.now();
    SpawnTicket spawn = SpawnTicket.tutorial(ticket, service, now);
    assertEquals("queued", fleet.reserve(ticket, owner, route, now));
    assertTrue(fleet.pending(spawn));
    when(entry.record().route().metadata()).thenReturn(Map.of("training", false));
    assertFalse(fleet.pending(spawn));
    fleet.tickLessons(now.plusSeconds(1));
    verify(assigner).withdraw(ticket);
    assertEquals("cooldown", fleet.reserve(UUID.randomUUID(), owner, route, now.plusSeconds(2)));
  }

  @Test
  @DisplayName("专车只从独立车库出发，不能解编、联挂或作为其他交路的联挂支线")
  void independentRouteOnly() {
    FetaruteTCAddon plugin = mock(FetaruteTCAddon.class);
    LicenseService licenses = mock(LicenseService.class);
    when(licenses.config()).thenReturn(config());
    TrainingFleet fleet = new TrainingFleet(plugin, licenses);
    var entry = trainingEntry(plugin);
    RouteStop depot = entry.stops().getFirst();
    RouteStop end = entry.stops().getLast();
    when(depot.notes()).thenReturn(Optional.empty());
    assertFalse(fleet.available(entry));
    when(depot.notes()).thenReturn(Optional.of("CRET OP:D:YARD:1"));
    assertTrue(fleet.available(entry));
    for (String directive : List.of("DECP REAR:1:IDLE", "COPL FROM:DOWN")) {
      when(end.notes()).thenReturn(Optional.of(directive));
      assertFalse(fleet.available(entry), directive);
    }
    when(end.notes()).thenReturn(Optional.empty());
    CouplerService coupler = mock(CouplerService.class);
    CoupleService coupling = mock(CoupleService.class);
    when(plugin.getCouplerService()).thenReturn(Optional.of(coupler));
    when(coupler.coupling()).thenReturn(coupling);
    assertTrue(fleet.available(entry));
    when(coupling.participatesInCoupling(route)).thenReturn(true);
    assertFalse(fleet.available(entry));
  }

  @Test
  @DisplayName("训练票重排仍有身份，不能变成管理员加开")
  void retry() {
    SpawnTicket original = SpawnTicket.tutorial(ticket, mock(SpawnService.class), NOW);
    SpawnTicket retry =
        original.blockedUntil(NOW.plusSeconds(5), "busy").withRetry(NOW.plusSeconds(10), "retry");
    assertTrue(retry.tutorial());
    assertFalse(retry.manualExtra());
    assertEquals(ticket, retry.id());
  }

  @Test
  @DisplayName("重启后离线训练车占用交路及全服名额，送客失败继续占位，回收成功才释放")
  void orphanReservationsSurviveUntilReclaimed() {
    FetaruteTCAddon plugin = mock(FetaruteTCAddon.class);
    LicenseService licenses = mock(LicenseService.class);
    when(licenses.config()).thenReturn(config());
    DriveSessionManager drive = mock(DriveSessionManager.class);
    when(plugin.getDriveSessionManager()).thenReturn(drive);
    TrainingFleet fleet = new TrainingFleet(plugin, licenses);
    TrainProperties old = train(ticket, route);
    TrainCarts tc = mock(TrainCarts.class);
    OfflineGroupManager offline = mock(OfflineGroupManager.class);
    when(old.getTrainCarts()).thenReturn(tc);
    when(tc.getOfflineGroups()).thenReturn(offline);
    when(offline.contains("train")).thenReturn(true);
    fleet.recoverTrains(List.of(old));
    assertEquals("busy", fleet.reserve(UUID.randomUUID(), owner, route, NOW));
    assertEquals("queued", fleet.reserve(UUID.randomUUID(), owner, UUID.randomUUID(), NOW));
    assertEquals(
        "busy", fleet.reserve(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), NOW));
    when(drive.reclaimTutorial(old, ticket, Optional.empty(), Optional.empty()))
        .thenReturn(false, true);
    fleet.recoverTrains(List.of(old));
    assertEquals("busy", fleet.reserve(UUID.randomUUID(), UUID.randomUUID(), route, NOW));
    fleet.recoverTrains(List.of(old));
    assertEquals("queued", fleet.reserve(UUID.randomUUID(), UUID.randomUUID(), route, NOW));
  }

  @Test
  @DisplayName("没有实体或离线编组的属性模板不占训练场名额")
  void templatesDoNotOccupyYard() {
    LicenseService licenses = mock(LicenseService.class);
    when(licenses.config()).thenReturn(config());
    TrainingFleet fleet = new TrainingFleet(mock(FetaruteTCAddon.class), licenses);
    TrainProperties template = train(ticket, route);
    TrainCarts tc = mock(TrainCarts.class);
    when(template.getTrainCarts()).thenReturn(tc);
    when(tc.getOfflineGroups()).thenReturn(mock(OfflineGroupManager.class));
    fleet.recoverTrains(List.of(template));
    assertEquals("queued", fleet.reserve(ticket, owner, route, NOW));
  }

  private TrainProperties train(UUID uid, UUID actualRoute) {
    TrainProperties properties = mock(TrainProperties.class);
    when(properties.hasTags()).thenReturn(true);
    when(properties.getTrainName()).thenReturn("train");
    when(properties.getTags())
        .thenReturn(
            List.of(
                "FTA_TUTORIAL=" + ticket + "/" + route,
                "FTA_TRAIN_UID=" + uid,
                "FTA_ROUTE_ID=" + actualRoute));
    return properties;
  }

  @Test
  @DisplayName("同名替代车、换了交路的车及普通车不能按训练车销毁")
  void strictIdentity() {
    assertEquals(
        Optional.of(ticket), TrainSpawnTagInitializer.tutorialTicket(train(ticket, route)));
    assertTrue(TrainSpawnTagInitializer.tutorialTicket(train(UUID.randomUUID(), route)).isEmpty());
    assertTrue(TrainSpawnTagInitializer.tutorialTicket(train(ticket, UUID.randomUUID())).isEmpty());
    assertTrue(TrainSpawnTagInitializer.tutorialTicket(mock(TrainProperties.class)).isEmpty());
  }

  @Test
  @DisplayName("只有主动进入教程的申请人可接自己的车，退出后收回许可")
  void ownerAndStage() {
    FetaruteTCAddon plugin = mock(FetaruteTCAddon.class);
    LicenseService service = mock(LicenseService.class);
    when(service.config()).thenReturn(config());
    DriveSessionManager drive = mock(DriveSessionManager.class);
    DriveTutorials tutorials = mock(DriveTutorials.class);
    when(plugin.getDriveSessionManager()).thenReturn(drive);
    when(drive.tutorials()).thenReturn(tutorials);
    when(service.hasTutorialQualification(any())).thenReturn(true);
    when(tutorials.requested(any())).thenReturn(true);
    var entry = trainingEntry(plugin);
    Player player = mock(Player.class);
    when(player.isOnline()).thenReturn(true);
    when(player.getUniqueId()).thenReturn(owner);
    when(player.hasPermission(DrivePermissions.BASE)).thenReturn(true);
    when(player.hasPermission(DrivePermissions.TUTORIAL)).thenReturn(true);
    TrainingFleet fleet = new TrainingFleet(plugin, service);
    TrainProperties train = train(ticket, route);
    assertEquals("queued", fleet.reserve(ticket, owner, route, Instant.now()));
    assertTrue(fleet.permit(player, train, false).isEmpty());
    SpawnService spawnService = mock(SpawnService.class);
    when(spawnService.routeId()).thenReturn(route);
    SpawnTicket spawn = SpawnTicket.tutorial(ticket, spawnService, Instant.now());
    fleet.dispatched(spawn, "train");
    Server server = mock(Server.class);
    when(plugin.getServer()).thenReturn(server);
    when(server.getPlayer(owner)).thenReturn(player);
    when(drive.driverTasksOpen()).thenReturn(true);
    var dispatch = mock(RuntimeDispatchService.class);
    when(plugin.getRuntimeDispatchService()).thenReturn(Optional.of(dispatch));
    when(dispatch.renewDepartureGate("train", "driver-pickup")).thenReturn(true);
    try (var store = mockStatic(TrainPropertiesStore.class)) {
      store.when(() -> TrainPropertiesStore.exists("train")).thenReturn(true);
      store.when(() -> TrainPropertiesStore.get("train")).thenReturn(train);
      fleet.tickLessons(Instant.now().plusSeconds(190));
      verify(dispatch).renewDepartureGate("train", "driver-pickup");
    }
    assertEquals(Optional.of("train"), fleet.waitingTrain(owner));
    assertEquals(Optional.of(ticket), fleet.permit(player, train, false));
    when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    assertTrue(fleet.permit(player, train, false).isEmpty());
    when(player.getUniqueId()).thenReturn(owner);
    when(entry.record().route().metadata()).thenReturn(Map.of("training", false));
    assertTrue(fleet.permit(player, train, false).isEmpty());
    when(entry.record().route().metadata()).thenReturn(Map.of("training", true));
    fleet.boarded(ticket, train);
    assertTrue(fleet.permit(player, train, false).isEmpty());
    assertEquals(Optional.of(ticket), fleet.permit(player, train, true));
    when(tutorials.requested(owner)).thenReturn(false);
    assertTrue(fleet.permit(player, train, true).isEmpty());
    when(tutorials.requested(owner)).thenReturn(true);
    when(entry.record().route().metadata()).thenReturn(Map.of("training", false));
    assertTrue(fleet.permit(player, train, true).isEmpty());
    fleet.retire(ticket);
    when(entry.record().route().metadata()).thenReturn(Map.of("training", true));
    assertTrue(fleet.permit(player, train, true).isEmpty());
    assertEquals("busy", fleet.reserve(UUID.randomUUID(), UUID.randomUUID(), route, Instant.now()));
  }
}
