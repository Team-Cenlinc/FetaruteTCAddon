package org.fetarute.fetaruteTCAddon.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.company.model.Station;
import org.fetarute.fetaruteTCAddon.company.model.StationSidingPool;
import org.fetarute.fetaruteTCAddon.company.repository.StationRepository;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.junit.jupiter.api.Test;

class FtaRouteCommandParseStopsTest {

  /** 未绑定交路的编辑书也可以用。每次读取得到新编号，不覆盖书中的内容。 */
  @Test
  void extraReadsEditableAndArchivedPagesWithoutDefiningRoute() {
    var command = new FtaRouteCommand(mockPlugin());
    var player = mock(Player.class);
    var inventory = mock(org.bukkit.inventory.PlayerInventory.class);
    var item = mock(org.bukkit.inventory.ItemStack.class);
    var meta = mock(org.bukkit.inventory.meta.BookMeta.class);
    var data = mock(org.bukkit.persistence.PersistentDataContainer.class);
    when(player.getInventory()).thenReturn(inventory);
    when(inventory.getItemInMainHand()).thenReturn(item);
    when(item.getItemMeta()).thenReturn(meta);
    when(meta.getPersistentDataContainer()).thenReturn(data);
    when(data.has(
            org.mockito.ArgumentMatchers.any(org.bukkit.NamespacedKey.class),
            eq(org.bukkit.persistence.PersistentDataType.BYTE)))
        .thenReturn(true);
    when(meta.pages())
        .thenReturn(
            List.of(
                Component.text("CRET SURC:D:DEP:1\nSTOP SURC:S:A:1"),
                Component.text("PASS SURC:S:B:1\nDSTY SURC:D:END:1")));
    var provider = mockProvider();
    UUID operator = UUID.randomUUID();
    when(item.getType()).thenReturn(org.bukkit.Material.WRITABLE_BOOK);
    var first = command.readExtraBook(mockLocale(), player, provider, operator).orElseThrow();
    assertEquals(4, first.size());
    assertEquals(RouteStopPassType.PASS, first.get(2).passType());
    when(item.getType()).thenReturn(org.bukkit.Material.WRITTEN_BOOK);
    var next = command.readExtraBook(mockLocale(), player, provider, operator).orElseThrow();
    org.junit.jupiter.api.Assertions.assertNotEquals(first.get(0).routeId(), next.get(0).routeId());
    when(meta.pages()).thenReturn(List.of(Component.text("CRET SURC:D:DEP:1\nSTOP SURC:S:A:1")));
    assertTrue(command.readExtraBook(mockLocale(), player, provider, operator).isEmpty());
    verify(provider, org.mockito.Mockito.never()).routeStops();
  }

  /** 书本保留离散表达原文，命令与运行时共享同一资格语义。 */
  @Test
  void bookPreservesSparseDynamicSource() {
    String source = "DYNAMIC:SURN:S:STATION:[5,1,3-3]";
    var result =
        new FtaRouteCommand(mockPlugin())
            .parseStopsFromBook(
                mockLocale(),
                mockProvider(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                mock(Player.class),
                List.of(
                    new FtaRouteCommand.BookLine(1, "CRET SURN:D:DEPOT:1"),
                    new FtaRouteCommand.BookLine(2, "STOP " + source)));
    RouteStop stop = result.orElseThrow().get(1);
    assertTrue(stop.notes().orElseThrow().contains(source));
    var spec =
        org.fetarute
            .fetaruteTCAddon
            .dispatcher
            .route
            .DynamicStopMatcher
            .parseDynamicSpec(stop)
            .orElseThrow();
    assertTrue(spec.tracks().contains(3));
    assertTrue(!spec.tracks().contains(2));
  }

  @Test
  void parseStopsFromBookCreatesCretAndDstyStops() {
    FtaRouteCommand command = new FtaRouteCommand(mockPlugin());
    LocaleManager locale = mockLocale();
    StorageProvider provider = mockProvider();
    Player player = mock(Player.class);
    List<FtaRouteCommand.BookLine> lines =
        List.of(
            new FtaRouteCommand.BookLine(1, "CRET SURN:D:DEPOT:1"),
            new FtaRouteCommand.BookLine(2, "SURN:S:STATION:1"),
            new FtaRouteCommand.BookLine(3, "DSTY SURN:D:DEPOT:2"));

    Optional<List<RouteStop>> result =
        command.parseStopsFromBook(
            locale, provider, UUID.randomUUID(), UUID.randomUUID(), player, lines);

    assertTrue(result.isPresent());
    List<RouteStop> stops = result.get();
    assertEquals(3, stops.size());
    assertEquals("SURN:D:DEPOT:1", stops.get(0).waypointNodeId().orElse(""));
    assertEquals(RouteStopPassType.PASS, stops.get(0).passType());
    assertTrue(stops.get(0).notes().orElse("").startsWith("CRET "));
    assertEquals("SURN:D:DEPOT:2", stops.get(2).waypointNodeId().orElse(""));
    assertEquals(RouteStopPassType.PASS, stops.get(2).passType());
    assertTrue(stops.get(2).notes().orElse("").startsWith("DSTY "));
  }

  /** 多模车换模备注 POWER 与 CHANGE 一样是动作行：挂在前一个停靠点上，存为 POWER:ptg6。 */
  @Test
  void parseStopsFromBookAttachesPowerToThePreviousStop() {
    FtaRouteCommand command = new FtaRouteCommand(mockPlugin());
    LocaleManager locale = mockLocale();
    StorageProvider provider = mockProvider();
    Player player = mock(Player.class);
    List<FtaRouteCommand.BookLine> lines =
        List.of(
            new FtaRouteCommand.BookLine(1, "SURN:S:STATION:1"),
            new FtaRouteCommand.BookLine(2, "POWER ptg6"),
            new FtaRouteCommand.BookLine(3, "SURN:S:STATION:2"));

    Optional<List<RouteStop>> result =
        command.parseStopsFromBook(
            locale, provider, UUID.randomUUID(), UUID.randomUUID(), player, lines);

    assertTrue(result.isPresent());
    assertEquals(2, result.get().size());
    assertEquals("POWER:ptg6", result.get().get(0).notes().orElse(""));
    assertTrue(result.get().get(1).notes().isEmpty());
  }

  @Test
  void parseStopsFromBookRejectsDstyNotLast() {
    FtaRouteCommand command = new FtaRouteCommand(mockPlugin());
    LocaleManager locale = mockLocale();
    StorageProvider provider = mockProvider();
    Player player = mock(Player.class);
    List<FtaRouteCommand.BookLine> lines =
        List.of(
            new FtaRouteCommand.BookLine(1, "DSTY SURN:D:DEPOT:1"),
            new FtaRouteCommand.BookLine(2, "SURN:S:STATION:1"));

    Optional<List<RouteStop>> result =
        command.parseStopsFromBook(
            locale, provider, UUID.randomUUID(), UUID.randomUUID(), player, lines);

    assertTrue(result.isEmpty());
  }

  @Test
  void parseStopsFromBookAcceptsColonSyntax() {
    FtaRouteCommand command = new FtaRouteCommand(mockPlugin());
    LocaleManager locale = mockLocale();
    StorageProvider provider = mockProvider();
    Player player = mock(Player.class);
    List<FtaRouteCommand.BookLine> lines =
        List.of(
            new FtaRouteCommand.BookLine(1, "CRET:SURN:D:DEPOT:1"),
            new FtaRouteCommand.BookLine(2, "DSTY:SURN:D:DEPOT:2"));

    Optional<List<RouteStop>> result =
        command.parseStopsFromBook(
            locale, provider, UUID.randomUUID(), UUID.randomUUID(), player, lines);

    assertTrue(result.isPresent());
    List<RouteStop> stops = result.get();
    assertEquals(2, stops.size());
    assertEquals("SURN:D:DEPOT:1", stops.get(0).waypointNodeId().orElse(""));
    assertEquals("SURN:D:DEPOT:2", stops.get(1).waypointNodeId().orElse(""));
    assertTrue(stops.get(0).notes().orElse("").startsWith("CRET "));
    assertTrue(stops.get(1).notes().orElse("").startsWith("DSTY "));
  }

  @Test
  void parseStopsFromBookAcceptsInlineDynamicAction() {
    FtaRouteCommand command = new FtaRouteCommand(mockPlugin());
    LocaleManager locale = mockLocale();
    UUID operatorId = UUID.randomUUID();
    StorageProvider provider = mockProviderWithStation(operatorId, "PTK");
    Player player = mock(Player.class);
    UUID routeId = UUID.randomUUID();
    List<FtaRouteCommand.BookLine> lines =
        List.of(new FtaRouteCommand.BookLine(1, "STOP PTK DYNAMIC:SURN:PTK:[1:3]"));

    Optional<List<RouteStop>> result =
        command.parseStopsFromBook(locale, provider, operatorId, routeId, player, lines);

    assertTrue(result.isPresent());
    List<RouteStop> stops = result.get();
    assertEquals(1, stops.size());
    assertEquals(RouteStopPassType.STOP, stops.get(0).passType());
    assertTrue(stops.get(0).stationId().isPresent());
    assertTrue(stops.get(0).notes().isPresent());
    assertEquals("DYNAMIC:SURN:PTK:[1:3]", stops.get(0).notes().orElse(""));
  }

  @Test
  void parseStopsFromBookAcceptsDynamicStopShorthand() {
    FtaRouteCommand command = new FtaRouteCommand(mockPlugin());
    LocaleManager locale = mockLocale();
    StorageProvider provider = mockProvider();
    Player player = mock(Player.class);
    UUID routeId = UUID.randomUUID();
    List<FtaRouteCommand.BookLine> lines =
        List.of(new FtaRouteCommand.BookLine(1, "STOP DYNAMIC:SURN:PTK:[1:3]"));

    Optional<List<RouteStop>> result =
        command.parseStopsFromBook(locale, provider, UUID.randomUUID(), routeId, player, lines);

    assertTrue(result.isPresent());
    List<RouteStop> stops = result.get();
    assertEquals(1, stops.size());
    assertEquals(RouteStopPassType.STOP, stops.get(0).passType());
    // DYNAMIC 运行时动态选择站台，不写入固定 waypointNodeId
    assertTrue(stops.get(0).waypointNodeId().isEmpty());
    assertEquals("DYNAMIC:SURN:PTK:[1:3]", stops.get(0).notes().orElse(""));
  }

  @Test
  void parseStopsFromBookAcceptsCretWithDynamic() {
    FtaRouteCommand command = new FtaRouteCommand(mockPlugin());
    LocaleManager locale = mockLocale();
    StorageProvider provider = mockProvider();
    Player player = mock(Player.class);
    UUID routeId = UUID.randomUUID();
    // CRET 后跟 NodeId，再跟 DYNAMIC 动作
    List<FtaRouteCommand.BookLine> lines =
        List.of(
            new FtaRouteCommand.BookLine(1, "CRET SURN:D:DEPOT:1 DYNAMIC:SURN:PTK:[1:3]"),
            new FtaRouteCommand.BookLine(2, "SURN:S:STATION:1"));

    Optional<List<RouteStop>> result =
        command.parseStopsFromBook(locale, provider, UUID.randomUUID(), routeId, player, lines);

    assertTrue(result.isPresent());
    List<RouteStop> stops = result.get();
    assertEquals(2, stops.size());
    // 第一个 stop 是 CRET
    assertEquals("SURN:D:DEPOT:1", stops.get(0).waypointNodeId().orElse(""));
    assertEquals(RouteStopPassType.PASS, stops.get(0).passType());
    // notes 应包含 CRET 和 DYNAMIC
    String notes0 = stops.get(0).notes().orElse("");
    assertTrue(notes0.contains("CRET SURN:D:DEPOT:1"), "notes should contain CRET directive");
    assertTrue(notes0.contains("DYNAMIC:SURN:PTK:[1:3]"), "notes should contain DYNAMIC action");
  }

  @Test
  void parseStopsFromBookAcceptsDstyWithDynamic() {
    FtaRouteCommand command = new FtaRouteCommand(mockPlugin());
    LocaleManager locale = mockLocale();
    StorageProvider provider = mockProvider();
    Player player = mock(Player.class);
    UUID routeId = UUID.randomUUID();
    // DSTY 后跟 NodeId，再跟 DYNAMIC 动作
    List<FtaRouteCommand.BookLine> lines =
        List.of(
            new FtaRouteCommand.BookLine(1, "SURN:S:STATION:1"),
            new FtaRouteCommand.BookLine(2, "DSTY SURN:D:DEPOT:2 DYNAMIC:SURN:PTK:[2:4]"));

    Optional<List<RouteStop>> result =
        command.parseStopsFromBook(locale, provider, UUID.randomUUID(), routeId, player, lines);

    assertTrue(result.isPresent());
    List<RouteStop> stops = result.get();
    assertEquals(2, stops.size());
    // 第二个 stop 是 DSTY
    assertEquals("SURN:D:DEPOT:2", stops.get(1).waypointNodeId().orElse(""));
    assertEquals(RouteStopPassType.PASS, stops.get(1).passType());
    // notes 应包含 DSTY 和 DYNAMIC
    String notes1 = stops.get(1).notes().orElse("");
    assertTrue(notes1.contains("DSTY SURN:D:DEPOT:2"), "notes should contain DSTY directive");
    assertTrue(notes1.contains("DYNAMIC:SURN:PTK:[2:4]"), "notes should contain DYNAMIC action");
  }

  @Test
  void parseStopsFromBookAcceptsCretWithMultipleActions() {
    FtaRouteCommand command = new FtaRouteCommand(mockPlugin());
    LocaleManager locale = mockLocale();
    StorageProvider provider = mockProvider();
    Player player = mock(Player.class);
    UUID routeId = UUID.randomUUID();
    // CRET 后跟多个 action
    List<FtaRouteCommand.BookLine> lines =
        List.of(
            new FtaRouteCommand.BookLine(
                1, "CRET SURN:D:DEPOT:1 DYNAMIC:SURN:PTK:[1:3] CHANGE:SURN:LINE2"),
            new FtaRouteCommand.BookLine(2, "SURN:S:STATION:1"));

    Optional<List<RouteStop>> result =
        command.parseStopsFromBook(locale, provider, UUID.randomUUID(), routeId, player, lines);

    assertTrue(result.isPresent());
    List<RouteStop> stops = result.get();
    assertEquals(2, stops.size());
    String notes0 = stops.get(0).notes().orElse("");
    assertTrue(notes0.contains("CRET SURN:D:DEPOT:1"));
    assertTrue(notes0.contains("DYNAMIC:SURN:PTK:[1:3]"));
    assertTrue(notes0.contains("CHANGE:SURN:LINE2"));
  }

  @Test
  void parseStopsFromBookAcceptsCretDynamicShorthand() {
    FtaRouteCommand command = new FtaRouteCommand(mockPlugin());
    LocaleManager locale = mockLocale();
    StorageProvider provider = mockProvider();
    Player player = mock(Player.class);
    UUID routeId = UUID.randomUUID();
    // CRET DYNAMIC:OP:D:DEPOT:[1:3] (无显式 NodeId，由 DYNAMIC 运行时选择)
    List<FtaRouteCommand.BookLine> lines =
        List.of(
            new FtaRouteCommand.BookLine(1, "CRET DYNAMIC:SURN:D:DEPOT:[1:3]"),
            new FtaRouteCommand.BookLine(2, "SURN:S:STATION:1"));

    Optional<List<RouteStop>> result =
        command.parseStopsFromBook(locale, provider, UUID.randomUUID(), routeId, player, lines);

    assertTrue(result.isPresent());
    List<RouteStop> stops = result.get();
    assertEquals(2, stops.size());
    // CRET DYNAMIC 简写形式：waypointNodeId 为空（运行时选择）
    assertTrue(
        stops.get(0).waypointNodeId().isEmpty(),
        "waypointNodeId should be empty for DYNAMIC shorthand");
    assertEquals(RouteStopPassType.PASS, stops.get(0).passType());
    // notes 应为单行 "CRET DYNAMIC:..."
    String notes0 = stops.get(0).notes().orElse("");
    assertTrue(notes0.startsWith("CRET DYNAMIC:"), "notes should be 'CRET DYNAMIC:...' format");
    assertTrue(notes0.contains("SURN:D:DEPOT:[1:3]"), "notes should contain the DYNAMIC spec");
  }

  @Test
  void parseStopsFromBookAcceptsDstyDynamicShorthand() {
    FtaRouteCommand command = new FtaRouteCommand(mockPlugin());
    LocaleManager locale = mockLocale();
    StorageProvider provider = mockProvider();
    Player player = mock(Player.class);
    UUID routeId = UUID.randomUUID();
    // DSTY DYNAMIC:OP:D:DEPOT:[1:3]
    List<FtaRouteCommand.BookLine> lines =
        List.of(
            new FtaRouteCommand.BookLine(1, "SURN:S:STATION:1"),
            new FtaRouteCommand.BookLine(2, "DSTY DYNAMIC:SURN:D:DEPOT:[2:4]"));

    Optional<List<RouteStop>> result =
        command.parseStopsFromBook(locale, provider, UUID.randomUUID(), routeId, player, lines);

    assertTrue(result.isPresent());
    List<RouteStop> stops = result.get();
    assertEquals(2, stops.size());
    // DSTY DYNAMIC 简写形式
    assertTrue(
        stops.get(1).waypointNodeId().isEmpty(),
        "waypointNodeId should be empty for DYNAMIC shorthand");
    assertEquals(RouteStopPassType.PASS, stops.get(1).passType());
    String notes1 = stops.get(1).notes().orElse("");
    assertTrue(notes1.startsWith("DSTY DYNAMIC:"), "notes should be 'DSTY DYNAMIC:...' format");
  }

  @Test
  void parseStopsFromBookAcceptsStopDynamic() {
    // STOP DYNAMIC:OP:S:STATION:[1:3] - 独立 DYNAMIC 作为 target
    FtaRouteCommand command = new FtaRouteCommand(mockPlugin());
    LocaleManager locale = mockLocale();
    StorageProvider provider = mockProvider();
    Player player = mock(Player.class);
    UUID routeId = UUID.randomUUID();
    List<FtaRouteCommand.BookLine> lines =
        List.of(new FtaRouteCommand.BookLine(1, "STOP DYNAMIC:SURN:S:PPK:[1:3]"));

    Optional<List<RouteStop>> result =
        command.parseStopsFromBook(locale, provider, UUID.randomUUID(), routeId, player, lines);

    assertTrue(result.isPresent());
    List<RouteStop> stops = result.get();
    assertEquals(1, stops.size());
    assertEquals(RouteStopPassType.STOP, stops.get(0).passType());
    assertTrue(
        stops.get(0).waypointNodeId().isEmpty(), "waypointNodeId should be empty for DYNAMIC");
    String notes = stops.get(0).notes().orElse("");
    assertTrue(notes.startsWith("DYNAMIC:"), "notes should start with 'DYNAMIC:'");
  }

  @Test
  void parseStopsFromBookAcceptsTermDynamic() {
    // TERM DYNAMIC:OP:S:STATION:[1:2] - TERMINATE with DYNAMIC
    FtaRouteCommand command = new FtaRouteCommand(mockPlugin());
    LocaleManager locale = mockLocale();
    StorageProvider provider = mockProvider();
    Player player = mock(Player.class);
    UUID routeId = UUID.randomUUID();
    List<FtaRouteCommand.BookLine> lines =
        List.of(
            new FtaRouteCommand.BookLine(1, "SURN:S:START:1"),
            new FtaRouteCommand.BookLine(2, "TERM DYNAMIC:SURN:S:END:[1:2]"));

    Optional<List<RouteStop>> result =
        command.parseStopsFromBook(locale, provider, UUID.randomUUID(), routeId, player, lines);

    assertTrue(result.isPresent());
    List<RouteStop> stops = result.get();
    assertEquals(2, stops.size());
    assertEquals(RouteStopPassType.TERMINATE, stops.get(1).passType());
    assertTrue(stops.get(1).waypointNodeId().isEmpty());
    String notes = stops.get(1).notes().orElse("");
    assertTrue(notes.startsWith("DYNAMIC:"));
  }

  @Test
  void parseStopsFromBookAcceptsPassDynamic() {
    // PASS DYNAMIC:OP:S:STATION:[1:3] - PASS with DYNAMIC (通过不停车)
    FtaRouteCommand command = new FtaRouteCommand(mockPlugin());
    LocaleManager locale = mockLocale();
    StorageProvider provider = mockProvider();
    Player player = mock(Player.class);
    UUID routeId = UUID.randomUUID();
    List<FtaRouteCommand.BookLine> lines =
        List.of(
            new FtaRouteCommand.BookLine(1, "SURN:S:START:1"),
            new FtaRouteCommand.BookLine(2, "PASS DYNAMIC:SURN:S:MID:[1:2]"),
            new FtaRouteCommand.BookLine(3, "SURN:S:END:1"));

    Optional<List<RouteStop>> result =
        command.parseStopsFromBook(locale, provider, UUID.randomUUID(), routeId, player, lines);

    assertTrue(result.isPresent());
    List<RouteStop> stops = result.get();
    assertEquals(3, stops.size());
    assertEquals(RouteStopPassType.PASS, stops.get(1).passType());
    assertTrue(stops.get(1).waypointNodeId().isEmpty());
    String notes = stops.get(1).notes().orElse("");
    assertTrue(notes.startsWith("DYNAMIC:"));
  }

  @Test
  void parseStopsFromBookAcceptsDynamicWithoutRange() {
    // DYNAMIC:OP:S:STATION (无 range，默认轨道 1)
    FtaRouteCommand command = new FtaRouteCommand(mockPlugin());
    LocaleManager locale = mockLocale();
    StorageProvider provider = mockProvider();
    Player player = mock(Player.class);
    UUID routeId = UUID.randomUUID();
    List<FtaRouteCommand.BookLine> lines =
        List.of(new FtaRouteCommand.BookLine(1, "STOP DYNAMIC:SURN:S:PPK"));

    Optional<List<RouteStop>> result =
        command.parseStopsFromBook(locale, provider, UUID.randomUUID(), routeId, player, lines);

    assertTrue(result.isPresent());
    List<RouteStop> stops = result.get();
    assertEquals(1, stops.size());
    assertTrue(stops.get(0).waypointNodeId().isEmpty());
    String notes = stops.get(0).notes().orElse("");
    assertTrue(notes.contains("DYNAMIC:SURN:S:PPK"));
  }

  @Test
  void parseStopsFromBookAcceptsDynamicDepot() {
    // DYNAMIC:OP:D:DEPOT:[1:3] - Depot 类型
    FtaRouteCommand command = new FtaRouteCommand(mockPlugin());
    LocaleManager locale = mockLocale();
    StorageProvider provider = mockProvider();
    Player player = mock(Player.class);
    UUID routeId = UUID.randomUUID();
    List<FtaRouteCommand.BookLine> lines =
        List.of(new FtaRouteCommand.BookLine(1, "CRET DYNAMIC:SURN:D:DEPOT:[1:3]"));

    Optional<List<RouteStop>> result =
        command.parseStopsFromBook(locale, provider, UUID.randomUUID(), routeId, player, lines);

    assertTrue(result.isPresent());
    List<RouteStop> stops = result.get();
    assertEquals(1, stops.size());
    assertTrue(stops.get(0).waypointNodeId().isEmpty());
    String notes = stops.get(0).notes().orElse("");
    assertTrue(notes.contains("DYNAMIC:SURN:D:DEPOT:[1:3]"));
  }

  // ---- 起步线路：第一站之前的 CHANGE 并入首站备注 ----

  private static Optional<List<RouteStop>> parseBook(
      FtaRouteCommand command, LocaleManager locale, String... texts) {
    List<FtaRouteCommand.BookLine> lines = new java.util.ArrayList<>();
    for (int i = 0; i < texts.length; i++) {
      lines.add(new FtaRouteCommand.BookLine(i + 1, texts[i]));
    }
    return command.parseStopsFromBook(
        locale, mockProvider(), UUID.randomUUID(), UUID.randomUUID(), mock(Player.class), lines);
  }

  @Test
  void parseStopsFromBookMergesALeadingChangeIntoTheFirstStop() {
    FtaRouteCommand command = new FtaRouteCommand(mockPlugin());

    List<RouteStop> stops =
        parseBook(
                command,
                mockLocale(),
                "# 起步即按 WS 运营",
                "CHANGE:SURC:WS",
                "",
                "STOP SURC:S:NTA:1",
                "STOP SURC:S:HHU:1 dwell=30",
                "CHANGE:SURC:MT",
                "TERM SURC:S:PPK:1")
            .orElseThrow();

    assertEquals(3, stops.size());
    assertEquals("SURC:S:NTA:1", stops.get(0).waypointNodeId().orElse(""));
    assertEquals("CHANGE:SURC:WS", stops.get(0).notes().orElse(""), "起步 CHANGE 存在首站备注里");
    assertEquals("CHANGE:SURC:MT", stops.get(1).notes().orElse(""), "中途站的 CHANGE 照旧附着在上一站");
    assertTrue(stops.get(2).notes().isEmpty());
  }

  @Test
  void parseStopsFromBookAppendsTheLeadingChangeAfterTheFirstStopActions() {
    FtaRouteCommand command = new FtaRouteCommand(mockPlugin());

    List<RouteStop> dynamicFirst =
        parseBook(
                command,
                mockLocale(),
                "CHANGE:SURC:WS",
                "STOP DYNAMIC:SURC:S:NTA:[1:3]",
                "TERM SURC:S:PPK:1")
            .orElseThrow();
    assertEquals(
        "DYNAMIC:SURC:S:NTA:[1:3]\nCHANGE:SURC:WS", dynamicFirst.get(0).notes().orElse(""));

    List<RouteStop> cretFirst =
        parseBook(
                command,
                mockLocale(),
                "CHANGE:SURN:LINE2",
                "CRET SURN:D:DEPOT:1",
                "SURN:S:STATION:1")
            .orElseThrow();
    assertEquals("CRET SURN:D:DEPOT:1\nCHANGE:SURN:LINE2", cretFirst.get(0).notes().orElse(""));

    List<RouteStop> cretDynamicFirst =
        parseBook(
                command,
                mockLocale(),
                "change:SURN:LINE2",
                "CRET DYNAMIC:SURN:D:DEPOT:[1:3]",
                "SURN:S:STATION:1")
            .orElseThrow();
    assertEquals(
        "CRET DYNAMIC:SURN:D:DEPOT:[1:3]\nCHANGE:SURN:LINE2",
        cretDynamicFirst.get(0).notes().orElse(""));
  }

  @Test
  void leadingChangeStoresTheSameAsTheLegacyLineUnderTheFirstStop() {
    FtaRouteCommand command = new FtaRouteCommand(mockPlugin());
    LocaleManager locale = mockLocale();

    List<RouteStop> leading =
        parseBook(
                command, locale, "CHANGE:SURC:WS", "STOP DYNAMIC:SURC:S:NTA:[1:3]", "SURC:S:PPK:1")
            .orElseThrow();
    // 旧写法：CHANGE 写在第一站下一行，继续接受，存储结果与新写法相同
    List<RouteStop> legacy =
        parseBook(
                command, locale, "STOP DYNAMIC:SURC:S:NTA:[1:3]", "CHANGE:SURC:WS", "SURC:S:PPK:1")
            .orElseThrow();

    assertEquals(legacy.size(), leading.size());
    for (int i = 0; i < leading.size(); i++) {
      assertEquals(legacy.get(i).notes(), leading.get(i).notes(), "seq=" + i);
      assertEquals(legacy.get(i).waypointNodeId(), leading.get(i).waypointNodeId(), "seq=" + i);
      assertEquals(legacy.get(i).passType(), leading.get(i).passType(), "seq=" + i);
    }
  }

  @Test
  void parseStopsFromBookStillRejectsOtherActionsBeforeTheFirstStop() {
    FtaRouteCommand command = new FtaRouteCommand(mockPlugin());
    for (String action : List.of("DYNAMIC:SURC:S:NTA:[1:3]", "ACTION:foo", "dynamic:SURC:S:NTA")) {
      LocaleManager locale = mockLocale();

      Optional<List<RouteStop>> result = parseBook(command, locale, action, "STOP SURC:S:NTA:1");

      assertTrue(result.isEmpty(), action);
      verify(locale).component(eq("command.route.define.action-first"), anyMap());
    }
    // 只有起步 CHANGE、后面没有任何站：没有可附着的站，仍按“不能是动作”报错
    LocaleManager locale = mockLocale();
    assertTrue(parseBook(command, locale, "CHANGE:SURC:WS").isEmpty());
    verify(locale).component(eq("command.route.define.action-first"), anyMap());
  }

  @Test
  void parseStopsFromBookRejectsAmbiguousStartLines() {
    FtaRouteCommand command = new FtaRouteCommand(mockPlugin());

    // 第一站之前出现多条 CHANGE
    LocaleManager twoLeading = mockLocale();
    assertTrue(
        parseBook(command, twoLeading, "CHANGE:SURC:WS", "CHANGE:SURC:DS", "STOP SURC:S:NTA:1")
            .isEmpty());
    verify(twoLeading).component(eq("command.route.define.change-ambiguous"), anyMap());

    // 第一站之前的 CHANGE 与首站下一行的旧写法 CHANGE 并存
    LocaleManager both = mockLocale();
    assertTrue(
        parseBook(command, both, "CHANGE:SURC:WS", "STOP SURC:S:NTA:1", "CHANGE:SURC:DS")
            .isEmpty());
    verify(both).component(eq("command.route.define.change-ambiguous"), anyMap());

    // 后一站的 CHANGE 不是首站的：不算歧义
    assertTrue(
        parseBook(
                command,
                mockLocale(),
                "CHANGE:SURC:WS",
                "STOP SURC:S:NTA:1",
                "STOP SURC:S:HHU:1",
                "CHANGE:SURC:MT")
            .isPresent());
  }

  private static FetaruteTCAddon mockPlugin() {
    FetaruteTCAddon plugin = mock(FetaruteTCAddon.class);
    when(plugin.getName()).thenReturn("FetaruteTCAddon");
    when(plugin.namespace()).thenReturn("fetarutetcaddon");
    return plugin;
  }

  private static LocaleManager mockLocale() {
    LocaleManager locale = mock(LocaleManager.class);
    when(locale.component(anyString(), anyMap())).thenReturn(Component.text("dummy"));
    return locale;
  }

  private static StorageProvider mockProvider() {
    StorageProvider provider = mock(StorageProvider.class);
    StationRepository stationRepository = mock(StationRepository.class);
    when(provider.stations()).thenReturn(stationRepository);
    return provider;
  }

  private static StorageProvider mockProviderWithStation(UUID operatorId, String code) {
    StorageProvider provider = mock(StorageProvider.class);
    StationRepository stationRepository = mock(StationRepository.class);
    when(provider.stations()).thenReturn(stationRepository);

    Station station =
        new Station(
            UUID.randomUUID(),
            code,
            operatorId,
            Optional.empty(),
            code,
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            List.<StationSidingPool>of(),
            Map.of(),
            Instant.EPOCH,
            Instant.EPOCH);
    when(stationRepository.findByOperatorAndCode(operatorId, code))
        .thenReturn(Optional.of(station));
    return provider;
  }
}
