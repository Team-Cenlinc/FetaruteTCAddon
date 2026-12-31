package org.fetarute.fetaruteTCAddon.command;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.bergerkiller.bukkit.tc.SignActionHeader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.plugin.PluginManager;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.api.FetaruteApi;
import org.fetarute.fetaruteTCAddon.api.operator.OperatorApi;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignTextParser;
import org.fetarute.fetaruteTCAddon.display.pids.PidsService;
import org.fetarute.fetaruteTCAddon.display.pids.PidsSettings;
import org.fetarute.fetaruteTCAddon.display.pids.PidsStationKey;
import org.fetarute.fetaruteTCAddon.display.pids.bulletin.PidsBulletin;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayoutRegistry;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsFacing;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsScreen;
import org.fetarute.fetaruteTCAddon.display.template.HudTemplateService;
import org.fetarute.fetaruteTCAddon.storage.StorageManager;
import org.fetarute.fetaruteTCAddon.storage.TransitTestStorage;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.fetarute.fetaruteTCAddon.utils.LoggerManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.stubbing.Answer;

/** 用真实 SQLite 走命令预览与确认，模拟同一批第二块牌被领地保护拒绝。 */
class OperatorRecodeCommandTest {
  private final FetaruteTCAddon plugin = mock(FetaruteTCAddon.class);
  private final Server server = mock(Server.class);
  private final Player player = mock(Player.class);
  private final World world = mock(World.class);
  private final PluginManager events = mock(PluginManager.class);
  private final PidsService pids = mock(PidsService.class);
  private final StorageManager storage = mock(StorageManager.class);
  private final SignNodeRegistry registry = new SignNodeRegistry();

  @BeforeEach
  void setUp() {
    when(plugin.getServer()).thenReturn(server);
    when(plugin.getStorageManager()).thenReturn(storage);
    when(storage.isReady()).thenReturn(true);
    when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
    when(plugin.getHudTemplateService()).thenReturn(mock(HudTemplateService.class));
    when(plugin.getSignNodeRegistry()).thenReturn(registry);
    when(plugin.getPidsService()).thenReturn(Optional.of(pids));
    when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    when(player.hasPermission("fetarute.admin")).thenReturn(true);
    when(player.isOnline()).thenReturn(true);
    when(player.getServer()).thenReturn(server);
    var locale = mock(LocaleManager.class);
    when(plugin.getLocaleManager()).thenReturn(locale);
    when(locale.component(anyString())).thenReturn(Component.empty());
    when(locale.component(anyString(), anyMap())).thenReturn(Component.empty());
    when(server.getPluginManager()).thenReturn(events);
    var scheduler = mock(BukkitScheduler.class);
    when(server.getScheduler()).thenReturn(scheduler);
    Answer<BukkitTask> immediate =
        call -> {
          call.getArgument(1, Runnable.class).run();
          return mock(BukkitTask.class);
        };
    when(scheduler.runTask(any(), any(Runnable.class))).thenAnswer(immediate);
    when(scheduler.runTaskAsynchronously(any(), any(Runnable.class))).thenAnswer(immediate);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    when(server.getWorld(world.getUID())).thenReturn(world);
    when(world.isChunkLoaded(0, 0)).thenReturn(true);
  }

  @Test
  void serviceCodesRequireMatchingPreviewAndCurrentStorage(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var op = db.operator(db.company("A"), "OP", null);
      var line = db.line(op, "L", "line", null);
      var p = db.provider();
      when(storage.provider()).thenReturn(Optional.of(p));
      var command = new ServiceRecodeCommand(plugin);
      when(player.hasPermission("fetarute.admin")).thenReturn(false);
      command.run(player, p, "A", "OP", "L", Optional.empty(), "N", false);
      when(player.hasPermission("fetarute.admin")).thenReturn(true);
      command.run(player, p, "A", "OP", "L", Optional.empty(), "N", true);
      assertEquals("L", p.lines().findById(line.id()).orElseThrow().code());
      command.run(player, p, "A", "OP", "L", Optional.empty(), "N", false);
      verify(player)
          .sendMessage(
              Component.empty()
                  .clickEvent(
                      ClickEvent.suggestCommand(
                          CommandUx.quotedCommand(
                                  "/fta line recode",
                                  op.companyId().toString(),
                                  op.id().toString(),
                                  line.id().toString())
                              + " N --confirm")));
      command.run(player, p, "A", "OP", "L", Optional.empty(), "X", true);
      assertEquals("L", p.lines().findById(line.id()).orElseThrow().code());
      command.run(player, p, "A", "OP", "L", Optional.empty(), "N", false);
      when(storage.provider()).thenReturn(Optional.empty());
      command.run(player, p, "A", "OP", "L", Optional.empty(), "N", true);
      when(storage.provider()).thenReturn(Optional.of(p));
      assertEquals("L", p.lines().findById(line.id()).orElseThrow().code());
      command.run(player, p, "A", "OP", "L", Optional.empty(), "N", false);
      command.run(player, p, "A", "OP", "L", Optional.empty(), "N", true);
      assertEquals("N", p.lines().findById(line.id()).orElseThrow().code());
      verify(plugin).reloadRouteDefinitions(p);
    }
  }

  @Test
  void confirmIsBoundToThePreview(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var op = db.operator(db.company("A"), "OLD", null);
      var p = db.provider();
      when(storage.provider()).thenReturn(Optional.of(p));
      var command = new OperatorRecodeCommand(plugin);
      command.run(player, p, "A", "OLD", "NEW", true);
      command.run(player, p, "A", "OLD", "NEW", false);
      verify(player)
          .sendMessage(
              Component.empty()
                  .clickEvent(
                      ClickEvent.suggestCommand(
                          "/fta operator recode "
                              + op.companyId()
                              + " "
                              + op.id()
                              + " NEW --confirm")));
      command.run(player, p, "A", "OLD", "WRONG", true);
      assertEquals("OLD", p.operators().findById(op.id()).orElseThrow().code());
      command.run(player, p, "A", "OLD", "NEW", false);
      command.run(player, p, op.companyId().toString(), op.id().toString(), "NEW", true);
      assertEquals("NEW", p.operators().findById(op.id()).orElseThrow().code());
      verify(plugin).reloadRouteDefinitions(p);
      verify(pids).afterOperatorRename(anyCollection(), anyCollection());
    }
  }

  /** 管理员也不能按重码批量写牌，预览失败后不能直接确认。 */
  @Test
  void ambiguousCodeDoesNotReachWorldEdits(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.openLegacy(dir)) {
      var op = db.legacyOperator(db.company("A"), "OLD");
      db.legacyOperator(db.company("B"), "old");
      var p = db.provider();
      when(storage.provider()).thenReturn(Optional.of(p));
      var lines = sign(db, 1);
      var command = new OperatorRecodeCommand(plugin);
      command.run(player, p, "A", "OLD", "NEW", false);
      verify(plugin.getLocaleManager()).component("command.operator.recode.ambiguous");
      command.run(player, p, "A", "OLD", "NEW", true);
      verify(plugin.getLocaleManager()).component("command.operator.recode.expired");
      verify(world, never()).getBlockAt(anyInt(), anyInt(), anyInt());
      assertEquals("OLD:S:X:1", PlainTextComponentSerializer.plainText().serialize(lines.get(2)));
      assertEquals("OLD", p.operators().findById(op.id()).orElseThrow().code());
    }
  }

  /** 在同一个 PIDS 实例上验证已安装地图的绑定、公告和名称目录，无需重新启动服务。 */
  @Test
  void updatesLivePidsOnlyAfterCommit(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var op = db.operator(db.company("A"), "OLD", null);
      var p = db.provider();
      when(storage.provider()).thenReturn(Optional.of(p));
      when(plugin.namespace()).thenReturn("fetarutetcaddon");
      var api = mock(FetaruteApi.class, RETURNS_DEEP_STUBS);
      when(api.operators().listAllOperators())
          .thenAnswer(
              call -> {
                var current = p.operators().findById(op.id()).orElseThrow();
                return List.of(
                    new OperatorApi.OperatorInfo(
                        current.id(),
                        current.code(),
                        current.companyId(),
                        current.name(),
                        current.secondaryName(),
                        current.colorTheme(),
                        current.priority(),
                        current.description()));
              });
      when(api.lines().listAllLines()).thenReturn(List.of());
      when(api.routes().listRoutes()).thenReturn(List.of());
      when(api.stations().listAllStations()).thenReturn(List.of());
      when(api.graph().listAllSnapshots()).thenReturn(List.of());
      var live =
          new PidsService(
              plugin,
              PidsSettings.defaults(),
              mock(PidsLayoutRegistry.class),
              plugin.getLocaleManager(),
              mock(LoggerManager.class),
              Optional.of(p),
              api);
      when(plugin.getPidsService()).thenReturn(Optional.of(live));
      var screen =
          new PidsScreen(
              UUID.randomUUID(),
              world.getUID(),
              new PidsScreen.Position(1, 2, 3),
              PidsFacing.NORTH,
              1,
              3,
              "platform-1x3",
              Optional.of(new PidsStationKey("OLD", "A")),
              Set.of("2"),
              Set.of(),
              PidsScreen.Appearance.AUTO,
              PidsScreen.Mode.LIVE,
              Instant.EPOCH,
              Instant.EPOCH);
      var notice =
          new PidsBulletin(
              UUID.randomUUID(),
              op.companyId(),
              "OLD",
              Set.of(),
              Set.of(),
              PidsBulletin.Level.NORMAL,
              new PidsBulletin.Text("通知", ""),
              new PidsBulletin.Text("", ""),
              Optional.empty(),
              Optional.empty(),
              Optional.empty(),
              Instant.EPOCH,
              Instant.EPOCH);
      assertTrue(live.save(screen));
      assertTrue(live.saveBulletin(notice));
      live.directory().refresh();
      var command = new OperatorRecodeCommand(plugin);
      command.run(player, p, "A", "OLD", "NEW", false);
      assertEquals(Optional.of(screen), live.find(screen.id()));
      assertEquals(Optional.of(notice), live.bulletins().find(notice.id()));
      assertEquals(Optional.of(op.companyId()), live.directory().companyOfOperator("OLD"));
      command.run(player, p, "A", "OLD", "NEW", true);
      assertEquals(
          Optional.of(new PidsStationKey("NEW", "A")),
          live.find(screen.id()).orElseThrow().station());
      assertEquals(Optional.of(notice.withOperatorCode("NEW")), live.bulletins().find(notice.id()));
      assertEquals(Optional.of(op.companyId()), live.directory().companyOfOperator("NEW"));
      assertTrue(live.directory().companyOfOperator("OLD").isEmpty());
    }
  }

  @Test
  void cancelledSecondSignRestoresTheFirstAndTheDatabase(@TempDir Path dir) throws Exception {
    var header = mock(SignActionHeader.class);
    when(header.isTrain()).thenReturn(true);
    try (var db = TransitTestStorage.open(dir);
        var headers = mockStatic(SignActionHeader.class)) {
      headers.when(() -> SignActionHeader.parse("[train]")).thenReturn(header);
      var op = db.operator(db.company("A"), "OLD", null);
      var p = db.provider();
      when(storage.provider()).thenReturn(Optional.of(p));
      when(plugin.getDataFolder()).thenReturn(dir.toFile());
      var config = dir.resolve("config.yml");
      String original = "inspector:\n  return-tracks: ['OLD:D:HHU:1'] # 仅一道\n";
      Files.writeString(config, original);
      var roster = p.inspectorDepots().load("", List.of("OLD:D:HHU"));
      var first = sign(db, 1);
      var second = sign(db, 2);
      AtomicInteger attempts = new AtomicInteger();
      doAnswer(
              call -> {
                var event = call.getArgument(0, SignChangeEvent.class);
                if (attempts.incrementAndGet() == 2) {
                  event.setCancelled(true);
                }
                return null;
              })
          .when(events)
          .callEvent(any(SignChangeEvent.class));
      var command = new OperatorRecodeCommand(plugin);
      command.run(player, p, "A", "OLD", "NEW", false);
      assertEquals(0, attempts.get());
      command.run(player, p, "A", "OLD", "NEW", true);
      assertEquals(2, attempts.get());
      assertEquals(roster, p.inspectorDepots().load("", List.of()));
      assertEquals(original, Files.readString(config));
      verify(plugin, never()).getConfig();
      verifyNoInteractions(pids);
      assertEquals("OLD:S:X:1", PlainTextComponentSerializer.plainText().serialize(first.get(2)));
      assertEquals("OLD:S:X:2", PlainTextComponentSerializer.plainText().serialize(second.get(2)));
      assertEquals("OLD", p.operators().findById(op.id()).orElseThrow().code());
      assertEquals(
          2,
          p.railNodes().listAll().stream()
              .filter(n -> n.nodeId().value().startsWith("OLD:"))
              .count());
    }
  }

  /** 同一事务改各服登记。只更换匹配前缀，保留股道前导零、其他配置和原文注释。 */
  @Test
  void inspectorRenameRejectsOverlappingScopesWithinOneServer(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var op = db.operator(db.company("A"), "OLD", null);
      var repo = db.provider().inspectorDepots();
      repo.load("east", List.of("OLD:D:HHU", "NEW:D:HHU:2"));
      repo.load("west", List.of("OLD:D:LWN:1", "NEW:D:LWN"));
      repo.load("north", List.of("OLD:D:OFL:1", "NEW:D:OFL:2"));
      var config = dir.resolve("config.yml");
      Files.writeString(config, "inspector:\n  return-tracks: []\n");
      var plan =
          new org.fetarute.fetaruteTCAddon.company.api.OperatorRenameService(
                  db.provider(), Optional.of(dir))
              .preview(op.id(), "NEW");
      assertEquals(Set.of("NEW:D:HHU", "NEW:D:LWN:1"), plan.conflicts());
      assertFalse(plan.canApply(true));
      assertTrue(plan.inspector().tracks().isEmpty());
    }
  }

  @Test
  void inspectorRenameRechecksAndRefreshesOnlyAfterCommit(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var op = db.operator(db.company("A"), "OLD", null);
      var p = db.provider();
      var repo = p.inspectorDepots();
      var before = repo.load("", List.of("OLD:D:HHU", "OLD:D:OLD:02", "OLDER:D:HHU"));
      repo.load("west", List.of("OLD:D:HHU:2"));
      var other = repo.load("other", List.of("OTHER:D:HHU"));
      var config = dir.resolve("config.yml");
      String original =
          """
          # 🚆 OLD:D:HHU:1
          unrelated: OLD:D:HHU:1
          inspector:
            return-tracks:
              - "old:D:HHU:01" # 不改格式
              - 'OLDER:D:HHU:1'
              - OLD:D:HHU:2
          """;
      Files.writeString(config, original);
      var live = new YamlConfiguration();
      live.load(config.toFile());
      var inspector = mock(org.fetarute.fetaruteTCAddon.inspector.InspectorService.class);
      when(plugin.getInspectorService()).thenReturn(Optional.of(inspector));
      when(plugin.getConfig()).thenReturn(live);
      when(plugin.getDataFolder()).thenReturn(dir.toFile());
      when(storage.provider()).thenReturn(Optional.of(p));
      var command = new OperatorRecodeCommand(plugin);
      command.run(player, p, "A", "OLD", "New", false);
      assertEquals(original, Files.readString(config));
      assertEquals(before, repo.load("", List.of()));
      when(inspector.onDutyAt("OLD")).thenReturn(true);
      command.run(player, p, "A", "OLD", "New", true);
      verify(plugin.getLocaleManager()).component("command.operator.recode.inspector-busy");
      when(inspector.onDutyAt("OLD")).thenReturn(false);
      command.run(player, p, "A", "OLD", "New", false);
      Files.writeString(config, original + "# 编辑\n");
      command.run(player, p, "A", "OLD", "New", true);
      assertEquals(before, repo.load("", List.of()));
      assertEquals(original + "# 编辑\n", Files.readString(config));
      command.run(player, p, "A", "OLD", "New", false);
      repo.replace("", before.revision(), before.add("EXTRA:D:HHU"));
      command.run(player, p, "A", "OLD", "New", true);
      assertEquals("OLD", p.operators().findById(op.id()).orElseThrow().code());
      verify(inspector, never()).afterOperatorRename(any());
      command.run(player, p, "A", "OLD", "New", false);
      command.run(player, p, "A", "OLD", "New", true);
      assertEquals("New", p.operators().findById(op.id()).orElseThrow().code());
      assertEquals(
          Set.of("NEW:D:HHU", "NEW:D:OLD:02", "OLDER:D:HHU", "EXTRA:D:HHU"),
          repo.load("", List.of()).selectors());
      assertEquals(Set.of("NEW:D:HHU:2"), repo.load("west", List.of()).selectors());
      assertEquals(other, repo.load("other", List.of()));
      assertEquals(
          original.replace("old:D:", "New:D:").replace("- OLD:D:", "- New:D:") + "# 编辑\n",
          Files.readString(config));
      assertEquals(original + "# 编辑\n", Files.readString(dir.resolve("config.yml.bak")));
      assertEquals(
          List.of("New:D:HHU:01", "OLDER:D:HHU:1", "New:D:HHU:2"),
          live.getStringList("inspector.return-tracks"));
      verify(inspector).afterOperatorRename(any());
    }
  }

  private List<Component> sign(TransitTestStorage db, int x) {
    var block = mock(Block.class);
    var sign = mock(Sign.class);
    when(world.getBlockAt(x, 5, 0)).thenReturn(block);
    when(block.getLocation()).thenReturn(new Location(world, x, 5, 0));
    when(block.getState()).thenReturn(sign);
    when(sign.getBlock()).thenReturn(block);
    when(sign.update(false, false)).thenReturn(true);
    var side = mock(SignSide.class);
    when(sign.getSide(Side.FRONT)).thenReturn(side);
    String id = "OLD:S:X:" + x;
    var lines =
        new ArrayList<Component>(
            List.of(
                Component.text("[train]"),
                Component.text("autostation"),
                Component.text(id),
                Component.text("BOTH")));
    when(side.lines()).thenReturn(lines);
    when(side.line(anyInt())).thenAnswer(call -> lines.get(call.getArgument(0, Integer.class)));
    doAnswer(
            call -> {
              lines.set(call.getArgument(0, Integer.class), call.getArgument(1, Component.class));
              return null;
            })
        .when(side)
        .line(anyInt(), any(Component.class));
    var d = SignTextParser.parseWaypointLike(id, NodeType.STATION).orElseThrow();
    db.provider()
        .railNodes()
        .upsert(
            new RailNodeRecord(
                world.getUID(),
                d.nodeId(),
                d.nodeType(),
                x,
                5,
                0,
                d.trainCartsDestination(),
                d.waypointMetadata(),
                Optional.of("BOTH")));
    return lines;
  }

  @Test
  void catalogRecheckedAndOnlyLineFiltersChanged(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var op = db.operator(db.company("A"), "OLD", null);
      var p = db.provider();
      when(storage.provider()).thenReturn(Optional.of(p));
      when(plugin.getDataFolder()).thenReturn(dir.toFile());
      var command = new OperatorRecodeCommand(plugin);
      var file = dir.resolve("achievements.yml");
      // 用随包目录覆盖当前版本的成就类型，避免测试样本在新增岗位后仍使用旧版本号。
      var catalog = new YamlConfiguration();
      catalog.load(Path.of("src/main/resources/achievements.yml").toFile());
      catalog.set("achievements.lines.name", "OLD");
      catalog.set("achievements.lines.description", "OLD:L");
      catalog.set("achievements.lines.condition.type", "UNIQUE_LINES");
      catalog.set("achievements.lines.condition.target", 1);
      catalog.set("achievements.lines.condition.lines", List.of("OLD:L", "OTHER:L"));
      String source = catalog.saveToString();
      Files.writeString(file, source);
      command.run(player, p, "A", "OLD", "NEW", false);
      assertEquals(source, Files.readString(file));
      Files.writeString(file, source + "# changed\n");
      command.run(player, p, "A", "OLD", "NEW", true);
      assertEquals("OLD", p.operators().findById(op.id()).orElseThrow().code());
      command.run(player, p, "A", "OLD", "NEW", false);
      command.run(player, p, "A", "OLD", "NEW", true);
      assertEquals("NEW", p.operators().findById(op.id()).orElseThrow().code());
      var config = new YamlConfiguration();
      config.load(file.toFile());
      assertEquals(
          "INSPECTOR_TRAINS", config.getString("achievements.inspector-first.condition.type"));
      assertEquals(
          List.of("NEW:L", "OTHER:L"), config.getStringList("achievements.lines.condition.lines"));
      assertEquals("OLD:L", config.getString("achievements.lines.description"));
      assertEquals(source + "# changed\n", Files.readString(dir.resolve("achievements.yml.bak")));
    }
  }
}
