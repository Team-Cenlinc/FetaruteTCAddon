package org.fetarute.fetaruteTCAddon.drive.license;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.TrainCarts;
import com.bergerkiller.bukkit.tc.offline.train.OfflineGroupManager;
import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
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
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainSpawnTagInitializer;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnService;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnTicket;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.TicketAssigner;
import org.fetarute.fetaruteTCAddon.drive.DrivePermissions;
import org.fetarute.fetaruteTCAddon.drive.session.DriveSessionManager;
import org.fetarute.fetaruteTCAddon.drive.tutorial.DriveTutorials;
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
    fleet.quit(owner);
    assertEquals("exists", fleet.reserve(UUID.randomUUID(), owner, route, NOW.plusSeconds(80)));
    assertEquals(
        "queued", fleet.reserve(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), NOW));
    assertEquals(
        "busy", fleet.reserve(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), NOW));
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
    assertFalse(pending.dispatch("train", NOW.plusSeconds(90), config));
    assertTrue(pending.retiring);
    assertEquals(Optional.of("train"), pending.name);
    assertFalse(pending.board(NOW.plusSeconds(91), config));
  }

  @Test
  @DisplayName("排队、接车、驾驶分别计时，重复回调和再次接车都不延长")
  void deadlines() {
    TrainingConfig config = TrainingConfig.defaults();
    TrainingFleet.Lesson lesson = new TrainingFleet.Lesson(ticket, owner, route, NOW, config);
    assertFalse(lesson.board(NOW, config));
    assertTrue(lesson.dispatch("train", NOW.plusSeconds(70), config));
    assertFalse(lesson.dispatch("other", NOW.plusSeconds(80), config));
    assertTrue(lesson.live(NOW.plusSeconds(159)));
    assertFalse(lesson.live(NOW.plusSeconds(160)));
    assertTrue(lesson.board(NOW.plusSeconds(120), config));
    assertFalse(lesson.board(NOW.plusSeconds(200), config));
    assertFalse(lesson.live(NOW.plusSeconds(1020)));
  }

  @Test
  @DisplayName("专车只从独立车库出发，不能解编、联挂或作为其他交路的联挂支线")
  void independentRouteOnly() {
    FetaruteTCAddon plugin = mock(FetaruteTCAddon.class);
    LicenseService licenses = mock(LicenseService.class);
    when(licenses.config()).thenReturn(config());
    TrainingFleet fleet = new TrainingFleet(plugin, licenses);
    RouteDefinitionCache cache = mock(RouteDefinitionCache.class);
    RouteId id = RouteId.of("OP:TEST:UP");
    RouteDefinition definition =
        new RouteDefinition(
            id, List.of(NodeId.of("OP:D:YARD:1"), NodeId.of("OP:S:END:1")), Optional.empty());
    when(cache.findById(route)).thenReturn(Optional.of(definition));
    Route entity = mock(Route.class);
    when(entity.operationType()).thenReturn(RouteOperationType.OPERATION);
    RouteDefinitionCache.RouteRecord record = mock(RouteDefinitionCache.RouteRecord.class);
    when(record.route()).thenReturn(entity);
    when(cache.findRecord(route)).thenReturn(Optional.of(record));
    RouteStop depot = mock(RouteStop.class);
    RouteStop end = mock(RouteStop.class);
    when(cache.listStops(id)).thenReturn(List.of(depot, end));
    when(cache.findStop(id, 0)).thenReturn(Optional.of(depot));
    assertFalse(fleet.available(cache, route));
    when(depot.notes()).thenReturn(Optional.of("CRET OP:D:YARD:1"));
    assertTrue(fleet.available(cache, route));
    for (String directive : List.of("DECP REAR:1:IDLE", "COPL FROM:DOWN")) {
      when(end.notes()).thenReturn(Optional.of(directive));
      assertFalse(fleet.available(cache, route), directive);
    }
    when(end.notes()).thenReturn(Optional.empty());
    CouplerService coupler = mock(CouplerService.class);
    CoupleService coupling = mock(CoupleService.class);
    when(plugin.getCouplerService()).thenReturn(Optional.of(coupler));
    when(coupler.coupling()).thenReturn(coupling);
    assertTrue(fleet.available(cache, route));
    when(coupling.participatesInCoupling(route)).thenReturn(true);
    assertFalse(fleet.available(cache, route));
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
    when(service.canTrainOnRoute(any())).thenReturn(true);
    when(tutorials.requested(any())).thenReturn(true);
    RouteDefinition definition = mock(RouteDefinition.class);
    when(definition.id()).thenReturn(RouteId.of("OP:TEST:UP"));
    when(plugin.findRouteDefinitionById(route)).thenReturn(Optional.of(definition));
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
    assertEquals(Optional.of("train"), fleet.waitingTrain(owner));
    assertEquals(Optional.of(ticket), fleet.permit(player, train, false));
    when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    assertTrue(fleet.permit(player, train, false).isEmpty());
    when(player.getUniqueId()).thenReturn(owner);
    fleet.boarded(ticket, train);
    assertTrue(fleet.permit(player, train, false).isEmpty());
    assertEquals(Optional.of(ticket), fleet.permit(player, train, true));
    when(tutorials.requested(owner)).thenReturn(false);
    assertTrue(fleet.permit(player, train, true).isEmpty());
    when(tutorials.requested(owner)).thenReturn(true);
    fleet.retire(ticket);
    assertTrue(fleet.permit(player, train, true).isEmpty());
    assertEquals("busy", fleet.reserve(UUID.randomUUID(), UUID.randomUUID(), route, Instant.now()));
  }
}
