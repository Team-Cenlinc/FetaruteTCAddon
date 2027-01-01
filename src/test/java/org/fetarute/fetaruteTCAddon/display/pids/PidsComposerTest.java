package org.fetarute.fetaruteTCAddon.display.pids;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.logging.Logger;
import javax.imageio.ImageIO;
import org.bukkit.Location;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.fetarute.fetaruteTCAddon.api.line.LineApi;
import org.fetarute.fetaruteTCAddon.api.route.RouteApi;
import org.fetarute.fetaruteTCAddon.display.pids.bulletin.PidsBulletin;
import org.fetarute.fetaruteTCAddon.display.pids.bulletin.PidsBulletinBoard;
import org.fetarute.fetaruteTCAddon.display.pids.bulletin.PidsBulletinFixtures;
import org.fetarute.fetaruteTCAddon.display.pids.campaign.PidsCampaign;
import org.fetarute.fetaruteTCAddon.display.pids.campaign.PidsCampaignArt;
import org.fetarute.fetaruteTCAddon.display.pids.fixtures.PidsFixtures;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsElement;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayoutRegistry;
import org.fetarute.fetaruteTCAddon.display.pids.map.PidsContent;
import org.fetarute.fetaruteTCAddon.display.pids.map.PidsMapPalette;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsCanvas;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsFonts;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsRenderer;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsTheme;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsFacing;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsScreen;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsScreenRegistry;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsBulletinView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsCampaignView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsDirectory;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsDivisionView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsFollowingView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsLineStatus;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsLineStatusView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsNotice;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsNoticeView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsStopListView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsTestCard;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Names;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsViewBuilder;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsVocabulary;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsYardView;
import org.fetarute.fetaruteTCAddon.display.pids.yard.PidsYardZones;
import org.fetarute.fetaruteTCAddon.display.pids.yard.YardArea;
import org.fetarute.fetaruteTCAddon.display.pids.yard.YardPicture;
import org.fetarute.fetaruteTCAddon.display.pids.yard.YardScope;
import org.fetarute.fetaruteTCAddon.signaller.console.ConsoleTarget;
import org.fetarute.fetaruteTCAddon.signaller.console.SignalboxConsole;
import org.fetarute.fetaruteTCAddon.signaller.console.SignalboxState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 屏幕内容：未登记、尺寸不符、测试卡与到发页的判定，线路过滤与按世界时间取外观。 */
class PidsComposerTest {

  private static final Instant NOW = Instant.parse("2026-10-01T13:40:00Z");
  private static final UUID WORLD = UUID.randomUUID();
  private static final PidsStationKey HHU = new PidsStationKey("SURC", "HHU");

  @TempDir Path dir;
  private PidsLayoutRegistry layouts;
  private final PidsScreenRegistry registry = new PidsScreenRegistry();
  private boolean loaded = true;
  private OptionalLong worldTime = OptionalLong.of(6000);
  private Instant now = NOW;
  private List<PidsRow> rows = rows();
  private int snapshotCalls;
  private List<PidsDirectory.RouteStop> routeStops = List.of();
  private Optional<PidsDirectory.StationGroup> group = Optional.empty();
  private final java.util.Map<PidsStationKey, List<PidsRow>> memberRows = new java.util.HashMap<>();

  /** 运营商在大都会线、浦蓝线之外另有几条线路。 */
  private int extraLines;

  /** 停靠本站的线路（默认没有）。 */
  private List<PidsView.LineChip> serving = List.of();

  /** 目录认得运营商名（按运营商轮播的用例用；默认不认得，测试卡等写运营商代码）。 */
  private boolean operatorsNamed;

  private Function<PidsDirectory.OperatorLine, PidsLineStatus> statuses =
      line -> PidsLineStatus.of(PidsLineStatus.Condition.GOOD);

  /** 默认关掉宣传页轮播，免得固定时刻正好落在宣传页上；轮播另有用例。 */
  private PidsSettings settings = withSlides(12, 0);

  private PidsComposer composer;
  private final PidsBulletinBoard bulletins = new PidsBulletinBoard();

  @BeforeEach
  void setUp() throws Exception {
    YamlConfiguration lang = new YamlConfiguration();
    lang.load(
        new InputStreamReader(
            getClass().getClassLoader().getResourceAsStream("lang/zh_CN.yml"),
            StandardCharsets.UTF_8));
    layouts =
        new PidsLayoutRegistry(
            dir, getClass().getClassLoader()::getResourceAsStream, Logger.getLogger("test"));
    layouts.reload();
    PidsDirectory directory = new Directory();
    composer =
        new PidsComposer(
            registry,
            () -> loaded,
            layouts,
            station -> {
              snapshotCalls++;
              return new PidsSnapshot(station, NOW, memberRows.getOrDefault(station, rows));
            },
            new PidsViewBuilder(directory, new PidsVocabulary(key -> lang.getString(key, key))),
            directory,
            new PidsRenderer(PidsFonts.builtIn(PidsGlyphForm.ZH_HANS)),
            key -> lang.getString(key, key),
            world -> worldTime,
            () -> settings,
            () -> now,
            ZoneOffset.UTC,
            (line, at) -> statuses.apply(line),
            bulletins);
    composer.setCampaigns(List.of(campaign("alpha")));
  }

  @Test
  void unknownScreensShowUnregisteredOnlyOnceTheRegistryIsLoaded() {
    Optional<PidsContent> content = composer.content(Optional.of(UUID.randomUUID()), 384, 128);
    assertEquals("屏幕未登记", card(content).title().primary());

    loaded = false;
    assertTrue(composer.content(Optional.of(UUID.randomUUID()), 384, 128).isEmpty(), "屏幕表未读入时不判定");
  }

  @Test
  void missingFramesShowTheSizeMismatch() {
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of());

    PidsTestCard card = card(composer.content(Optional.of(screen.id()), 256, 128));

    assertEquals("屏幕尺寸不符", card.title().primary());
    assertEquals(List.of("展示框实际为 1×2，登记为 1×3"), card.lines());
    assertEquals(2, card.tileCols());
  }

  @Test
  void testCardListsLayoutStationAndScreenId() {
    PidsScreen screen = register(PidsScreen.Mode.TEST_CARD, Set.of());

    PidsTestCard card = card(composer.content(Optional.of(screen.id()), 384, 128));

    assertEquals("站台屏待配置", card.title().primary());
    assertEquals(
        List.of(
            "布局：站台屏 1×3（1×3）",
            "车站：新笛矢 · 壑湖（HHU）· 站台 3",
            "屏幕编号：" + PidsComposer.shortId(screen.id())),
        card.lines());
  }

  /** 同名线路只按运营商限定时才分开，切回单站或成员移除后不再取其他站的快照。 */
  @Test
  void groupBoardsMergeBeforeLimitingAndKeepStationIdentity() throws Exception {
    var other = new PidsStationKey("SURN", "HHU");
    var title = new Names("壑湖", "Hor Huu");
    group =
        Optional.of(
            new PidsDirectory.StationGroup(
                title,
                List.of(other, HHU, other),
                Map.of(
                    "SURN",
                    new PidsDirectory.CompanyLabel("生存北方铁路", "NC"),
                    "SURC",
                    new PidsDirectory.CompanyLabel("生存中部铁路", "SC"))));
    memberRows.put(other, List.of(row("SURN", "MT", 15), row("SURN", "KL", 60)));
    var board = registerPaged(PidsScreen.Mode.LIVE, "metro--station-3x5");
    assertEquals(3, stationBoard(board).rows().size());
    assertEquals(1, snapshotCalls);
    var combined = board.withStationGroup(true, NOW);
    var view = stationBoard(combined);
    assertEquals(Optional.of(title), view.station());
    assertEquals(
        List.of("SURN", "SURN", "SURC", "SURC", "SURC"),
        view.rows().stream().map(r -> r.badge().operator().orElseThrow()).toList());
    assertEquals(
        List.of("MT", "KL", "WS", "MT", "WS"),
        view.rows().stream().map(r -> r.badge().code()).toList());
    assertEquals(3, snapshotCalls);
    assertEquals(
        1,
        stationBoard(combined.withBinding(board.station(), Set.of("3"), Set.of("SURN:MT"), NOW))
            .rows()
            .size());
    assertEquals(
        2,
        stationBoard(combined.withBinding(board.station(), Set.of(), Set.of("MT"), NOW))
            .rows()
            .size());
    assertTrue(
        stationBoard(combined.withBinding(board.station(), Set.of("1"), Set.of(), NOW))
            .rows()
            .isEmpty());
    var output = Files.createDirectories(Path.of("build/reports/pids/group"));
    memberRows.put(
        other,
        List.of(
            hallRow("SURN", "MT", "TPC", "3", 60),
            hallRow("SURN", "KL", "NPT", "2", 240),
            hallRow("SURC", "WS", "AIR", "1", 540)));
    rows =
        List.of(
            hallRow("SURC", "WS", "AIR", "3", 120),
            hallRow("SURC", "DS", "SHB", "5", 360),
            hallRow("SURC", "MT", "TPC", "12", 720),
            hallRow("SURC", "WS", "AIR", "4", 960));
    for (String id : List.of("station-3x5", "commuter--station-3x5", "metro--station-3x5")) {
      var changed = combined.withLayout(id, NOW);
      var merged = stationBoard(changed);
      assertEquals(6, merged.rows().size());
      assertEquals("MT", merged.rows().getFirst().badge().code());
      assertTrue(merged.callHint().isEmpty());
      assertEquals(
          List.of("生存北方铁路", "生存中部铁路", "生存北方铁路", "生存中部铁路", "生存北方铁路", "生存中部铁路"),
          merged.rows().stream().map(r -> r.platform().owner().orElseThrow().company()).toList());
      assertEquals(
          List.of("3", "3", "2", "5", "1", "12"),
          merged.rows().stream().map(r -> r.platform().number()).toList());
      assertEquals("SURN", merged.rows().get(4).platform().owner().orElseThrow().area());
      assertEquals("SURC", merged.rows().get(4).badge().operator().orElseThrow());
      var image = composer.content(Optional.of(changed.id()), 640, 384).orElseThrow().image().get();
      ImageIO.write(image, "png", output.resolve(id + ".png").toFile());
      registry.put(changed.withAppearance(PidsScreen.Appearance.DARK, NOW));
      var dark = composer.content(Optional.of(changed.id()), 640, 384).orElseThrow().image().get();
      ImageIO.write(dark, "png", output.resolve(id + "-dark.png").toFile());
      assertFalse(stationBoard(changed.withStationGroup(false, NOW)).grouped());
    }
    group = Optional.empty();
    assertEquals(stationBoard(board), stationBoard(combined));
  }

  /** 自动失去合屏范围不能把仅选外场的屏扩大为本站全部。只有管理员主动关闭才重置筛选。 */
  @Test
  void groupLossKeepsTheSelectedAreaUntilExplicitlyDisabled() {
    var north = new PidsStationKey("SURN", "DPB");
    group =
        Optional.of(
            new PidsDirectory.StationGroup(
                new Names("深湾", "Deep Bay"), List.of(HHU, north), Map.of()));
    var screen =
        registerPaged(PidsScreen.Mode.LIVE, "station-3x5")
            .withStationGroup(true, NOW)
            .withBinding(Optional.of(HHU), Set.of("SURN:DPB:1"), Set.of(), NOW);
    rows = List.of(hallRow("SURC", "WS", "AIR", "3", 120), hallRow("SURC", "DS", "SHB", "1", 180));
    memberRows.put(north, List.of(hallRow("SURN", "KL", "NPT", "1", 60)));
    var original = group;
    assertEquals("KL", stationBoard(screen).rows().getFirst().badge().code());
    group = Optional.empty();
    assertTrue(stationBoard(screen).rows().isEmpty());
    var mixed =
        screen.withBinding(screen.station(), Set.of("SURC:HHU:3", "SURN:DPB:1"), Set.of(), NOW);
    assertEquals(
        List.of("WS"), stationBoard(mixed).rows().stream().map(row -> row.badge().code()).toList());
    assertEquals(2, stationBoard(screen.withStationGroup(false, NOW)).rows().size());
    group = original;
    assertEquals("KL", stationBoard(screen).rows().getFirst().badge().code());
  }

  /** 分场按实际停靠站过滤，线路运营商与站台公司可以不同。超长名称要在固定站台列内留出股道号。 */
  @Test
  void groupSelectsOnlyRequestedTracksAndFitsLongNames() throws Exception {
    var other = new PidsStationKey("SURN", "DPB");
    var members = List.of(HHU, other);
    var companies =
        Map.of(
            "SURC", new PidsDirectory.CompanyLabel("南城都市圈轨道交通运营管理有限公司", "SC Rail"),
            "SURN", new PidsDirectory.CompanyLabel("北城城际铁路客运股份有限公司", "NC Rail"));
    group =
        Optional.of(
            new PidsDirectory.StationGroup(
                new Names("深湾国际铁路客运枢纽", "Deep Bay International Railway Interchange"),
                members,
                companies));
    var board = registerPaged(PidsScreen.Mode.LIVE, "station-3x5").withStationGroup(true, NOW);
    var filters =
        Set.of(
            PidsPlatformSelection.resolve("surc:03", members).orElseThrow(),
            PidsPlatformSelection.resolve("SURN:1", members).orElseThrow());
    rows = List.of(hallRow("SURC", "DS", "SHB", "1", 30), hallRow("SURC", "WS", "AIR", "3", 120));
    memberRows.put(
        other,
        List.of(hallRow("SURN", "MT", "TPC", "3", 60), hallRow("SURC", "KL", "NPT", "1", 240)));
    var output = Files.createDirectories(Path.of("build/reports/pids/group"));
    for (String id : List.of("station-3x5", "commuter--station-3x5", "metro--station-3x5")) {
      var changed =
          board
              .withLayout(id, NOW)
              .withBinding(board.station(), filters, Set.of(), NOW)
              .withAppearance(PidsScreen.Appearance.DARK, NOW);
      var selected = stationBoard(changed);
      assertEquals(
          List.of("SURC:3", "SURN:1"),
          selected.rows().stream()
              .map(
                  item ->
                      item.platform().owner().orElseThrow().area() + ":" + item.platform().number())
              .toList());
      assertEquals(
          List.of("WS", "KL"), selected.rows().stream().map(item -> item.badge().code()).toList());
      var image = composer.content(Optional.of(changed.id()), 640, 384).orElseThrow().image().get();
      ImageIO.write(image, "png", output.resolve(id + "-filtered.png").toFile());
      // 长公司名应与直接用登记代码渲染逐像素相同。
      var original = group;
      group =
          Optional.of(
              new PidsDirectory.StationGroup(
                  original.orElseThrow().name(),
                  members,
                  Map.of(
                      "SURC", new PidsDirectory.CompanyLabel("SC Rail", "SC Rail"),
                      "SURN", new PidsDirectory.CompanyLabel("NC Rail", "NC Rail"))));
      var compact =
          composer.content(Optional.of(changed.id()), 640, 384).orElseThrow().image().get();
      org.junit.jupiter.api.Assertions.assertArrayEquals(
          image.getRGB(0, 0, 640, 384, null, 0, 640),
          compact.getRGB(0, 0, 640, 384, null, 0, 640),
          id);
      group =
          Optional.of(
              new PidsDirectory.StationGroup(
                  original.orElseThrow().name(),
                  members,
                  Map.of(
                      "SURC", new PidsDirectory.CompanyLabel("生存中部铁路", "SURC"),
                      "SURN", new PidsDirectory.CompanyLabel("生存北方铁路", "SURN")),
                  Map.of(
                      HHU,
                      new PidsView.PlatformBadge("中", 0x007e83),
                      other,
                      new PidsView.PlatformBadge("北", 0x9d4859))));
      assertEquals(
          List.of("中", "北"),
          stationBoard(changed).rows().stream()
              .map(item -> item.platform().owner().orElseThrow().badge().orElseThrow().label())
              .toList());
      var marked =
          composer.content(Optional.of(changed.id()), 640, 384).orElseThrow().image().get();
      ImageIO.write(marked, "png", output.resolve(id + "-badge.png").toFile());
      for (int color : List.of(0x007e83, 0x9d4859)) {
        assertTrue(
            java.util.Arrays.stream(marked.getRGB(380, 82, 250, 150, null, 0, 250))
                    .filter(pixel -> (pixel & 0xffffff) == color)
                    .count()
                > 250,
            id);
      }
      // 同一班 WS 在单站和合屏的线路栏应逐像素一致，合屏不额外标运营商，也不缩小线路标。
      registry.put(changed.withStationGroup(false, NOW));
      var single =
          composer.content(Optional.of(changed.id()), 640, 384).orElseThrow().image().get();
      org.junit.jupiter.api.Assertions.assertArrayEquals(
          firstLineBadge(id, single), firstLineBadge(id, marked), id);
      group = original;
    }
    var one = board.withBinding(board.station(), Set.of("SURN:DPB:1"), Set.of(), NOW);
    assertEquals(1, stationBoard(one).rows().size());
    assertEquals(
        Set.of("3"),
        board
            .withBinding(board.station(), filters, Set.of(), NOW)
            .withStationGroup(false, NOW)
            .platforms());
    assertEquals(
        2,
        stationBoard(board.withBinding(board.station(), Set.of("3"), Set.of(), NOW)).rows().size());
    assertTrue(
        stationBoard(board.withBinding(board.station(), Set.of("SURN:OLD:1"), Set.of(), NOW))
            .rows()
            .isEmpty());
  }

  /** 截取第一班的完整线路栏，包含色牌下方及右侧的留白。 */
  private static int[] firstLineBadge(String layout, BufferedImage image) {
    return switch (layout) {
      case "station-3x5" -> image.getRGB(4, 118, 124, 42, null, 0, 124);
      case "commuter--station-3x5" -> image.getRGB(97, 82, 54, 50, null, 0, 54);
      case "metro--station-3x5" -> image.getRGB(12, 82, 54, 50, null, 0, 54);
      default -> throw new IllegalArgumentException(layout);
    };
  }

  /** 直通换线后，旧运营商同码线路不应抢走新运营商的班次。 */
  @Test
  void throughServiceUsesTheOperatorAtThisStop() {
    var other = new PidsStationKey("SURN", "SUB");
    group =
        Optional.of(
            new PidsDirectory.StationGroup(
                new Names("壑湖", ""),
                List.of(HHU, other),
                Map.of(
                    "SURN",
                    new PidsDirectory.CompanyLabel("北城铁路", "NC"),
                    "SURC",
                    new PidsDirectory.CompanyLabel("南城铁路", "SC"))));
    memberRows.put(other, List.of());
    rows = List.of(row("SURC", "MT", 60));
    var change = new RouteApi.LineRef("SURN", "MT");
    var plain = new PidsDirectory.RouteStop(Optional.empty(), true, Optional.empty());
    routeStops =
        List.of(
            plain, new PidsDirectory.RouteStop(Optional.empty(), true, Optional.of(change)), plain);
    var screen = registerPaged(PidsScreen.Mode.LIVE, "station-3x5").withStationGroup(true, NOW);
    var view = stationBoard(screen.withBinding(screen.station(), Set.of(), Set.of("SURN:MT"), NOW));
    assertEquals(Optional.of("SURN"), view.rows().getFirst().badge().operator());
    assertEquals(
        new PidsView.PlatformOwner("南城铁路", "SURC", "SC"),
        view.rows().getFirst().platform().owner().orElseThrow());
    assertTrue(
        stationBoard(screen.withBinding(screen.station(), Set.of(), Set.of("SURC:MT"), NOW))
            .rows()
            .isEmpty());
  }

  private PidsView stationBoard(PidsScreen board) {
    registry.put(board);
    var content = composer.content(Optional.of(board.id()), 640, 384).orElseThrow();
    return assertInstanceOf(PidsComposer.LiveKey.class, content.key()).view();
  }

  @Test
  void liveScreensFilterLinesAndKeepTheSameKeyWhileNothingChanges() {
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of("MT"));

    PidsContent first = composer.content(Optional.of(screen.id()), 384, 128).orElseThrow();
    PidsContent second = composer.content(Optional.of(screen.id()), 384, 128).orElseThrow();

    PidsView view = assertInstanceOf(PidsComposer.LiveKey.class, first.key()).view();
    assertEquals(List.of("MT"), view.rows().stream().map(row -> row.badge().code()).toList());
    assertEquals(first.key(), second.key(), "数据没变时不重绘");
    BufferedImage image = first.image().get();
    assertEquals(384, image.getWidth());
  }

  @Test
  void platformBoxListsTheScreensPlatformsByNumber() {
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of());
    assertEquals(List.of("3"), platformBox(screen));

    // 同一块屏幕改绑成多个站台（多站台屏）
    PidsScreen many = screen.withBinding(screen.station(), Set.of("10", "4", "1"), Set.of(), NOW);
    registry.put(many);
    assertEquals(List.of("1", "4", "10"), platformBox(many), "按站台号数值排序");
  }

  private List<String> platformBox(PidsScreen screen) {
    PidsContent content = composer.content(Optional.of(screen.id()), 384, 128).orElseThrow();
    return assertInstanceOf(PidsComposer.LiveKey.class, content.key()).view().platforms();
  }

  @Test
  void autoAppearanceFollowsTheWorldClock() {
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of());

    assertEquals(PidsTheme.LIGHT, theme(screen), "白天");
    worldTime = OptionalLong.of(18000);
    assertEquals(PidsTheme.DARK, theme(screen), "夜里");
    worldTime = OptionalLong.empty();
    assertEquals(PidsTheme.DARK, theme(screen), "世界未加载时取深色");
  }

  /** 车站到发屏不随站点时钟切到远期班次。模拟八页车次，跨过原来的十二秒翻页边界。 */
  @Test
  void builtInStationBoardsKeepNearestDepartures() {
    rows = java.util.stream.IntStream.rangeClosed(1, 48).mapToObj(i -> row("WS", 60 * i)).toList();
    for (var id : List.of("station-3x5", "commuter--station-3x5", "metro--station-3x5")) {
      var screen = registerPaged(PidsScreen.Mode.LIVE, id);
      var layout = layouts.find(id).orElseThrow();
      assertTrue(layout.pagination().isEmpty(), id);
      for (int second : List.of(0, 12, 24, 36, 48)) {
        now = NOW.plusSeconds(second);
        var content = composer.content(Optional.of(screen.id()), 640, 384).orElseThrow();
        var view = assertInstanceOf(PidsComposer.LiveKey.class, content.key()).view();
        assertEquals(1, view.pageCount(), id);
        assertEquals(layout.rowCapacity(), view.rows().size(), id);
        for (int i = 0; i < view.rows().size(); i++) {
          assertEquals(i + 1, view.rows().get(i).arrival().minutes(), id);
        }
      }
    }
  }

  /** Metro 正晚点不挤占分钟栏，进站状态仍由实际站牌投影提供。 */
  @Test
  void metroCountdownKeepsArrivals() {
    var screen = register(PidsScreen.Mode.LIVE, Set.of(), "metro--platform-1x3", 1, 3);
    rows = List.of(row("WS", 60));
    var frame = composer.content(Optional.of(screen.id()), 384, 128).orElseThrow();
    var arrival =
        assertInstanceOf(PidsComposer.LiveKey.class, frame.key())
            .view()
            .rows()
            .getFirst()
            .arrival();
    assertTrue(arrival.status().isEmpty());
    assertEquals(1, arrival.minutes());
    assertFalse(arrival.live(), "只有预计时间，没有已关联列车");
    for (var status :
        List.of(PidsRow.Status.PLANNED, PidsRow.Status.PENDING, PidsRow.Status.EN_ROUTE)) {
      rows = List.of(atPlatform("3", status));
      var content = composer.content(Optional.of(screen.id()), 384, 128).orElseThrow();
      var cell =
          assertInstanceOf(PidsComposer.LiveKey.class, content.key())
              .view()
              .rows()
              .getFirst()
              .arrival();
      assertTrue(cell.status().isEmpty());
      assertEquals(status == PidsRow.Status.EN_ROUTE, cell.live());
      assertEquals(cell.live() ? PidsView.Tone.NORMAL : PidsView.Tone.MUTED, cell.minutesTone());
    }
    settings = withSlides(12, 4);
    now = roundStart().plusSeconds(13);
    rows = List.of(arriving("3"));
    var active = composer.content(Optional.of(screen.id()), 384, 128).orElseThrow();
    var view = assertInstanceOf(PidsComposer.LiveKey.class, active.key()).view();
    assertEquals(PidsView.ArrivalMode.HIGHLIGHT, view.rows().getFirst().arrival().mode());
    assertEquals(0x70deee, active.image().get().getRGB(0, 0) & 0xffffff);
    assertEquals("进站", view.rows().getFirst().arrival().status().orElseThrow().text().primary());

    rows = List.of(atPlatform("3", PidsRow.Status.BOARDING), arriving("3"));
    var stopped = composer.content(Optional.of(screen.id()), 384, 128).orElseThrow();
    var boarding =
        assertInstanceOf(PidsComposer.LiveKey.class, stopped.key())
            .view()
            .rows()
            .getFirst()
            .arrival();
    assertEquals("停靠中", boarding.status().orElseThrow().text().primary());
    assertEquals(0x70deee, boarding.highlightColor().orElseThrow());
    assertEquals(0x70deee, stopped.image().get().getRGB(0, 0) & 0xffffff);
    rows = List.of(arriving("3"));
    var next = composer.content(Optional.of(screen.id()), 384, 128).orElseThrow();
    assertEquals(active.key(), next.key(), "前车离站后下一班恢复进站提示");
  }

  /** 不画站台号仍然只服务所选站台，轮播期间禁乘列车必须抢占。 */
  @Test
  void commuterKeepsLineColorAndPlatformPriority() {
    var screen = register(PidsScreen.Mode.LIVE, Set.of(), "commuter--platform-1x3", 1, 3);
    var work = PidsSpecialService.Maintenance.INSTANCE;
    rows = List.of(row("WS", 60));
    for (long tick : List.of(6000L, 18000L)) {
      worldTime = OptionalLong.of(tick);
      var frame = composer.content(Optional.of(screen.id()), 384, 128).orElseThrow();
      assertInstanceOf(PidsComposer.LiveKey.class, frame.key());
      assertEquals(0x70deee, frame.image().get().getRGB(0, 0) & 0xffffff);
    }
    settings = withSlides(12, 4);
    now = roundStart().plusSeconds(13);
    rows = rows();
    assertInstanceOf(
        PidsComposer.NoticeKey.class,
        composer.content(Optional.of(screen.id()), 384, 128).orElseThrow().key());
    rows = List.of(special(work, PidsRow.Status.ARRIVING, true, false));
    assertInstanceOf(
        PidsComposer.MaintenanceKey.class,
        composer.content(Optional.of(screen.id()), 384, 128).orElseThrow().key());
  }

  /** 通过车离开快照后仍只锁定原股道，两侧先后通过时各自到期。 */
  @Test
  void commuterIslandPinsEachPlatformIndependently() {
    var screen = register(PidsScreen.Mode.LIVE, Set.of(), "commuter--island-1x3", 1, 3);
    registry.put(screen.withBinding(screen.station(), Set.of("3", "4"), Set.of(), NOW));
    int pin = settings.render().noticePinSeconds();
    int warning = PidsTheme.DARK.background();
    int line = 0x70deee;
    rows = List.of(passing("3"), arriving("4"));
    assertIslandColors(screen, warning, line);
    now = NOW.plusSeconds(1);
    rows = List.of(arriving("3"), arriving("4"));
    assertIslandColors(screen, warning, line);
    now = NOW.plusSeconds(2);
    rows = List.of(arriving("3"), passing("4"));
    assertIslandColors(screen, warning, warning);
    rows = List.of(arriving("3"), arriving("4"));
    now = NOW.plusSeconds(pin);
    assertIslandColors(screen, line, warning);
    now = NOW.plusSeconds(pin + 2);
    assertIslandColors(screen, line, line);
  }

  private void assertIslandColors(PidsScreen screen, int left, int right) {
    var image = composer.content(Optional.of(screen.id()), 384, 128).orElseThrow().image().get();
    assertEquals(left, image.getRGB(50, 0) & 0xffffff);
    assertEquals(right, image.getRGB(192, 0) & 0xffffff);
  }

  /** 礼仪副页的右上角必须保留取消和待定提示，不能用屏幕绑定的站台号替代。 */
  @Test
  void commuterNumberedHeaderKeepsCancelledAndPendingStatus() {
    var screen = register(PidsScreen.Mode.LIVE, Set.of(), "commuter--platform-1x3-a", 1, 3);
    settings = withSlides(12, 4);
    now = roundStart().plusSeconds(13);
    for (long time : List.of(6000L, 18000L)) {
      worldTime = OptionalLong.of(time);
      for (boolean pending : List.of(false, true)) {
        rows =
            List.of(
                new PidsRow(
                    pending ? PidsRow.Status.EN_ROUTE : PidsRow.Status.CANCELLED,
                    "WS",
                    "SURC:WS:R1",
                    "TPC",
                    Optional.of("SURC:TPC"),
                    pending ? "-" : "3",
                    now.plusSeconds(120),
                    OptionalLong.empty(),
                    2,
                    false,
                    false,
                    false,
                    Optional.empty(),
                    pending,
                    pending ? List.of("3", "4") : List.of()));
        var frame = composer.content(Optional.of(screen.id()), 384, 128).orElseThrow();
        var theme = assertInstanceOf(PidsComposer.NoticeKey.class, frame.key()).view().theme();
        var header = frame.image().get().getRGB(297, 7, 78, 12, null, 0, 78);
        int color = pending ? theme.amber() : theme.red();
        assertTrue(
            java.util.Arrays.stream(header).anyMatch(rgb -> (rgb & 0xffffff) == color),
            pending ? "应显示站台待定" : "应显示取消");
      }
    }
  }

  /** 正式合成入口应按尺寸选择通勤组件。单侧工程车不能把另一侧站台的正常班次盖住。 */
  @Test
  void commuterRendersBoundScreensAndKeepsIslandWarningsLocal() {
    var screen = register(PidsScreen.Mode.LIVE, Set.of(), "commuter--island-1x3", 1, 3);
    registry.put(screen.withBinding(screen.station(), Set.of("3", "4"), Set.of(), NOW));
    rows =
        List.of(
            special(PidsSpecialService.Maintenance.INSTANCE, PidsRow.Status.ARRIVING, true, false),
            arriving("4"));
    var image = composer.content(Optional.of(screen.id()), 384, 128).orElseThrow().image().get();
    assertEquals(0x70deee, image.getRGB(192, 0) & 0xffffff);
    assertEquals(PidsTheme.DARK.background(), image.getRGB(50, 0) & 0xffffff);
    rows = List.of(arriving("3"));
    var portrait = register(PidsScreen.Mode.LIVE, Set.of(), "commuter--platform-2x1", 2, 1);
    var stops = composer.content(Optional.of(portrait.id()), 128, 256).orElseThrow().image().get();
    assertEquals(0x70deee, stops.getRGB(0, 0) & 0xffffff);
    var numbered = register(PidsScreen.Mode.LIVE, Set.of(), "commuter--platform-1x3-a", 1, 3);
    var arrival = composer.content(Optional.of(numbered.id()), 384, 128).orElseThrow();
    assertEquals(0x70deee, arrival.image().get().getRGB(84, 8) & 0xffffff);
    rows = List.of(passing("3"));
    var warning = composer.content(Optional.of(numbered.id()), 384, 128).orElseThrow();
    assertEquals(PidsTheme.DARK.amber(), warning.image().get().getRGB(0, 0) & 0xffffff);
  }

  @Test
  void platformScreensRotateCourtesyPagesWithTheSameBand() {
    settings = withSlides(12, 4);
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of());
    now = roundStart().plusSeconds(13);

    PidsContent content = composer.content(Optional.of(screen.id()), 384, 128).orElseThrow();

    PidsNoticeView notice = assertInstanceOf(PidsComposer.NoticeKey.class, content.key()).view();
    assertEquals(PidsNotice.ORDER, notice.notice());
    assertEquals("先下后上", notice.title().primary());
    now = roundStart();
    PidsView main =
        assertInstanceOf(
                PidsComposer.LiveKey.class,
                composer.content(Optional.of(screen.id()), 384, 128).orElseThrow().key())
            .view();
    assertEquals(main.bandColors(), notice.bandColors(), "翻页时色带不变");
  }

  private static final Instant CAMPAIGN = Instant.parse("2027-01-10T04:00:00Z");

  /** 测试用活动的时段：2027 年 1 月。 */
  private static final PidsSettings.CampaignSettings.Period JANUARY =
      new PidsSettings.CampaignSettings.Period(LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 31));

  /** 测试用活动：画面只写活动标识。 */
  private static PidsCampaign campaign(String id) {
    return new PidsCampaign() {
      @Override
      public String id() {
        return id;
      }

      @Override
      public PidsCampaignArt art(
          PidsVocabulary vocabulary, PidsSettings.CampaignSettings.Period period) {
        return new TestArt(id, period.start());
      }
    };
  }

  /** 测试用活动的画面。 */
  private record TestArt(String id, LocalDate start) implements PidsCampaignArt {
    @Override
    public void paint(PidsCanvas canvas, int width, int bottom) {
      canvas.text(id, 12, 8, 8, canvas.theme().text());
    }
  }

  /** 从 {@code from} 起逐秒看 {@code seconds} 秒，活动页出现在第几秒。 */
  private List<Integer> campaignSeconds(PidsScreen screen, Instant from, int seconds) {
    List<Integer> out = new ArrayList<>();
    for (int i = 0; i < seconds; i++) {
      now = from.plusSeconds(i);
      if (contentKey(screen) instanceof PidsComposer.CampaignKey) {
        out.add(i);
      }
    }
    return out;
  }

  private Object contentKey(PidsScreen screen) {
    return composer
        .content(Optional.of(screen.id()), screen.tileCols() * 128, screen.tileRows() * 128)
        .orElseThrow()
        .key();
  }

  /** 组合翻页从 {@code from} 起逐秒显示的页（到发为真、状况为假），活动页的秒数不计。 */
  private List<Boolean> boardPages(PidsScreen screen, Instant from, int seconds) {
    List<Boolean> board = new ArrayList<>();
    for (int i = 0; i < seconds; i++) {
      now = from.plusSeconds(i);
      Object key = contentKey(screen);
      if (!(key instanceof PidsComposer.CampaignKey)) {
        board.add(key instanceof PidsComposer.LiveKey);
      }
    }
    return board;
  }

  /** 活动期间活动页每轮排一次：一轮 5 段（这个站台不放“确认终点”）×（20 + 5）秒里正好一段；活动前后都不放。 */
  @Test
  void campaignPagesJoinEachCourtesyRoundOnlyDuringTheCampaign() {
    settings = withSlides(20, 5);
    rows = List.of();
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of("WS"));

    assertEquals(5, campaignSeconds(screen, CAMPAIGN, 125).size());
    assertEquals(List.of(), campaignSeconds(screen, Instant.parse("2026-12-31T23:50:00Z"), 600));
    assertEquals(5, campaignSeconds(screen, Instant.parse("2027-01-31T23:57:55Z"), 125).size());
    assertEquals(List.of(), campaignSeconds(screen, Instant.parse("2027-02-01T00:00:05Z"), 150));

    settings = withSlides(20, 5, List.of());
    assertEquals(List.of(), campaignSeconds(screen, CAMPAIGN, 150), "关了宣传页就不放");
    settings = PidsFixtures.withCampaignPeriods(withSlides(20, 5), Map.of("other", JANUARY));
    assertEquals(List.of(), campaignSeconds(screen, CAMPAIGN, 150), "配置里的活动没有登记就不放");
  }

  /** 车站统屏活动期间每 150 秒放一次、每次 10 秒，这时同站的站台屏都在主页；时钟照写，色带是这块屏显示的线路。 */
  @Test
  void stationScreensInsertCampaignPagesWhilePlatformScreensShowDepartures() {
    settings = withSlides(20, 5);
    serving =
        List.of(
            new PidsView.LineChip("WS", 0x3060C0, new Names("西岸线", "West Shore Line")),
            new PidsView.LineChip("MT", 0xD92000, new Names("大都会线", "Metropolitan Line")));
    PidsScreen hall = registerPaged(PidsScreen.Mode.LIVE, "station-3x5", "status-3x5");
    PidsScreen platform = register(PidsScreen.Mode.LIVE, Set.of());

    List<Integer> shown = campaignSeconds(hall, CAMPAIGN, 300);

    assertEquals(20, shown.size(), () -> "300 秒里两次、各 10 秒: " + shown);
    assertPlatformOnMainPage(platform, shown);
    now = CAMPAIGN.plusSeconds(shown.get(0));
    PidsContent content = composer.content(Optional.of(hall.id()), 640, 384).orElseThrow();
    PidsCampaignView view = assertInstanceOf(PidsComposer.CampaignKey.class, content.key()).view();
    assertTrue(view.clock().startsWith("04:0"), view.clock());
    assertEquals(List.of(0x3060C0, 0xD92000), view.bandColors());
    assertEquals(new TestArt("alpha", JANUARY.start()), view.art());
    assertEquals(640, content.image().get().getWidth());

    registry.put(hall.withBinding(Optional.of(HHU), Set.of(), Set.of("WS"), NOW));
    PidsCampaignView filtered =
        assertInstanceOf(
                PidsComposer.CampaignKey.class,
                composer.content(Optional.of(hall.id()), 640, 384).orElseThrow().key())
            .view();
    assertEquals(List.of(0x3060C0), filtered.bandColors(), "设了线路过滤只画这些线路");
  }

  private void assertPlatformOnMainPage(PidsScreen platform, List<Integer> seconds) {
    for (int second : seconds) {
      now = CAMPAIGN.plusSeconds(second);
      assertInstanceOf(
          PidsComposer.LiveKey.class,
          composer.content(Optional.of(platform.id()), 384, 128).orElseThrow().key(),
          () -> "第 " + second + " 秒站台屏在主页");
    }
  }

  /** 同站有一般公告时（公告从主页借时间）避开站台屏可能放公告的段，隔一轮插播一次；有重要公告时不插播。 */
  @Test
  void stationScreensSkipRoundsWherePlatformScreensMayShowBulletins() {
    settings = withSlides(20, 5);
    PidsScreen hall = registerPaged(PidsScreen.Mode.LIVE, "station-3x5", "status-3x5");
    PidsScreen platform = register(PidsScreen.Mode.LIVE, Set.of());
    bulletins.put(hhuBulletin(Set.of(), PidsBulletin.Level.NORMAL));

    List<Integer> shown = campaignSeconds(hall, CAMPAIGN, 1200);

    assertEquals(40, shown.size(), () -> "1200 秒八轮里放四轮: " + shown);
    for (int run = 1; run < 4; run++) {
      assertEquals(300, shown.get(run * 10) - shown.get((run - 1) * 10), "隔一轮放一次");
    }
    assertPlatformOnMainPage(platform, shown);

    bulletins.put(hhuBulletin(Set.of(), PidsBulletin.Level.IMPORTANT));
    assertEquals(List.of(), campaignSeconds(hall, CAMPAIGN, 600));
  }

  /** 组合翻页插播时停住、放完接着翻：除去插播的秒数，到发与状况仍按 30 秒、15 秒轮换。 */
  @Test
  void combinedScreensResumeTheirPageAfterCampaignPages() {
    settings = withSlides(20, 5);
    PidsScreen hall = registerPaged(PidsScreen.Mode.LIVE, "station-3x5", "status-3x5");

    List<Boolean> board = boardPages(hall, CAMPAIGN, 480);

    assertEquals(480 - 40, board.size());
    assertRepeatsEvery45(board);
    assertEquals(30, board.subList(0, 45).stream().filter(Boolean::booleanValue).count());
  }

  /** 活动开始与结束时组合翻页不跳页；同站公告上下也不跳。 */
  @Test
  void combinedScreensKeepTheirRhythmAcrossCampaignBoundaries() {
    settings = withSlides(20, 5);
    PidsScreen hall = registerPaged(PidsScreen.Mode.LIVE, "station-3x5", "status-3x5");

    assertRepeatsEvery45(boardPages(hall, Instant.parse("2026-12-31T23:55:00Z"), 900));
    assertRepeatsEvery45(boardPages(hall, Instant.parse("2027-01-31T23:55:00Z"), 900));

    List<Object> reference = new ArrayList<>();
    for (int i = 0; i < 600; i++) {
      now = CAMPAIGN.plusSeconds(i);
      reference.add(contentKey(hall));
    }
    bulletins.put(hhuBulletin(Set.of(), PidsBulletin.Level.IMPORTANT));
    for (int i = 0; i < 590; i++) {
      now = CAMPAIGN.plusSeconds(i);
      Object key = contentKey(hall);
      assertFalse(key instanceof PidsComposer.CampaignKey, "有重要公告时不插播");
      int same = i;
      while (reference.get(same) instanceof PidsComposer.CampaignKey) {
        same++;
      }
      assertEquals(
          reference.get(same) instanceof PidsComposer.LiveKey,
          key instanceof PidsComposer.LiveKey,
          "第 " + i + " 秒：不插播的几秒停在插播后接着放的那一页，之后照原来的节奏");
    }
  }

  private static void assertRepeatsEvery45(List<Boolean> board) {
    for (int i = 45; i < board.size(); i++) {
      assertEquals(board.get(i - 45), board.get(i), "第 " + i + " 个非活动页秒：每 45 秒一轮");
    }
  }

  /** 只绑运营商的状况屏没有车站，也放活动页，但不画色带。 */
  @Test
  void operatorOnlyStatusScreensShowCampaignPagesWithoutABand() {
    settings = withSlides(20, 5);
    PidsScreen screen =
        register(PidsScreen.Mode.LIVE, Set.of(), "status-3x5", 3, 5)
            .withOperator(HHU.operatorCode(), Set.of(), NOW);
    registry.put(screen);

    List<Integer> shown = campaignSeconds(screen, CAMPAIGN, 150);

    assertEquals(10, shown.size());
    now = CAMPAIGN.plusSeconds(shown.get(0));
    PidsContent content = composer.content(Optional.of(screen.id()), 640, 384).orElseThrow();
    assertEquals(
        List.of(),
        assertInstanceOf(PidsComposer.CampaignKey.class, content.key()).view().bandColors());
  }

  /** 2×1 停站屏也每轮放一次：一轮五张宣传页之后是活动页。 */
  @Test
  void stopListScreensTurnToCampaignPages() {
    settings = withSlides(20, 5, List.of(PidsNotice.ORDER));
    rows = List.of();
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of(), "platform-2x1", 2, 1);

    // 停站表 8 秒 → 宣传页 5 秒 → 停站表 8 秒 → 活动页 5 秒
    assertEquals(List.of(21, 22, 23, 24, 25), campaignSeconds(screen, CAMPAIGN, 26));
    assertEquals(
        256,
        composer
            .content(Optional.of(screen.id()), 128, 256)
            .orElseThrow()
            .image()
            .get()
            .getHeight());
  }

  /** 两项活动同时进行：站台屏每轮各放一次，大屏一轮放一项、依次轮流。 */
  @Test
  void concurrentCampaignsTakeTurns() {
    composer.setCampaigns(List.of(campaign("alpha"), campaign("beta")));
    settings =
        PidsFixtures.withCampaignPeriods(
            withSlides(20, 5), Map.of("alpha", JANUARY, "beta", JANUARY));
    rows = List.of();
    PidsScreen platform = register(PidsScreen.Mode.LIVE, Set.of());
    PidsScreen hall = registerPaged(PidsScreen.Mode.LIVE, "station-3x5", "status-3x5");

    assertEquals(List.of("alpha", "beta"), campaignIds(platform, 175), "一轮 7 段，两项各一段");
    List<String> hallIds = campaignIds(hall, 300);
    assertEquals(2, hallIds.size(), hallIds::toString);
    assertNotEquals(hallIds.get(0), hallIds.get(1), "大屏依次轮流");
  }

  /** 从活动期间某刻起 {@code seconds} 秒里依次出现的活动（连着的秒算一次）。 */
  private List<String> campaignIds(PidsScreen screen, int seconds) {
    List<String> ids = new ArrayList<>();
    Object last = null;
    for (int i = 0; i < seconds; i++) {
      now = CAMPAIGN.plusSeconds(i);
      Object key = contentKey(screen);
      if (key instanceof PidsComposer.CampaignKey found && !found.equals(last)) {
        ids.add(((TestArt) found.view().art()).id());
      }
      last = key;
    }
    return ids;
  }

  /** 2×1 停站屏也锁定安全提示页：通过车临近本站台时盖过停站表。 */
  @Test
  void stopListScreensStillPinTheSafetyPage() {
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of(), "platform-2x1", 2, 1);
    rows = List.of(passing("3"), row("MT", 120));

    PidsContent content = composer.content(Optional.of(screen.id()), 128, 256).orElseThrow();

    assertEquals(
        PidsNotice.PASSING,
        assertInstanceOf(PidsComposer.NoticeKey.class, content.key()).view().notice());
    assertEquals(256, content.image().get().getHeight());
  }

  /** 3 站台满屏，4 站台无车，叫车服务只应收到 4 站台的查询。 */
  @Test
  void islandCallAvailabilityIsCheckedOnlyOnTheSideWithSpace() {
    var screen = register(PidsScreen.Mode.LIVE, Set.of(), "metro--island-1x3", 1, 3);
    registry.put(screen.withBinding(screen.station(), Set.of("3", "4"), Set.of(), NOW));
    var asked = new java.util.ArrayList<Set<String>>();
    composer.setCalls(
        side -> new PidsViewBuilder.Calls(() -> asked.add(side.platforms()), Set.of()));
    composer.content(Optional.of(screen.id()), 384, 128).orElseThrow().image().get();
    assertEquals(List.of(Set.of("4")), asked);
  }

  /** 各种屏幕什么时候判定能不能叫车（要排车源）：站台屏排满了班次不问、有空行才问；停站屏最下一行写提示，每次都问；车站统屏不写提示，从不问。 */
  @Test
  void eachKindOfScreenAsksForTheCallHintOnlyWhenItCanShowIt() {
    int[] asked = {0};
    composer.setCalls(
        screen ->
            new PidsViewBuilder.Calls(
                () -> {
                  asked[0]++;
                  return true;
                },
                Set.of()));
    PidsScreen platform = register(PidsScreen.Mode.LIVE, Set.of());
    PidsScreen stopList = register(PidsScreen.Mode.LIVE, Set.of(), "platform-2x1", 2, 1);
    PidsScreen station = registerPaged(PidsScreen.Mode.LIVE, "station-3x5");

    composer.content(Optional.of(platform.id()), 384, 128);
    assertEquals(0, asked[0], "站台屏三行都有车");

    rows = List.of(row("WS", 60));
    composer.content(Optional.of(platform.id()), 384, 128);
    assertEquals(1, asked[0], "站台屏有空行");

    composer.content(Optional.of(station.id()), 640, 384);
    assertEquals(1, asked[0], "车站统屏");

    composer.content(Optional.of(stopList.id()), 128, 256);
    assertEquals(2, asked[0], "停站屏");
  }

  /** 本站台第一班在本站终到：乘客不能上，照常翻到宣传页。 */
  @Test
  void aTerminatingTrainDoesNotHoldTheMainPage() {
    settings = withSlides(12, 4);
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of());
    now = roundStart().plusSeconds(13);
    PidsRow terminating = arriving("3");
    rows =
        List.of(
            new PidsRow(
                terminating.status(),
                terminating.lineName(),
                terminating.routeId(),
                terminating.destination(),
                terminating.destinationId(),
                terminating.platform(),
                terminating.expectedAt(),
                terminating.delaySeconds(),
                terminating.stopSequence(),
                false,
                true,
                false,
                terminating.trainName()),
            row("MT", 120));

    assertInstanceOf(
        PidsComposer.NoticeKey.class,
        composer.content(Optional.of(screen.id()), 384, 128).orElseThrow().key());
  }

  /** 本站台的下一班在进站：轮到副页时也不翻到宣传页，留在主页。 */
  @Test
  void anArrivingTrainHereKeepsTheMainPage() {
    settings = withSlides(12, 4);
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of());
    now = roundStart().plusSeconds(13);
    rows = List.of(arriving("5"), row("MT", 120));
    assertInstanceOf(
        PidsComposer.NoticeKey.class,
        composer.content(Optional.of(screen.id()), 384, 128).orElseThrow().key(),
        "别的站台的进站车不算");

    rows = List.of(arriving("3"), row("MT", 120));

    assertInstanceOf(
        PidsComposer.LiveKey.class,
        composer.content(Optional.of(screen.id()), 384, 128).orElseThrow().key());
  }

  /** 本站台的下一班要分行：车厢页时段（进站时也翻）放分行页，有座位数据时也先放它；文案取自语言文件，英文按单复数。 */
  @Test
  void aDividingTrainTakesTheCarPageEvenWhileArriving() {
    settings = withSlides(12, 4);
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of());
    now = roundStart().plusSeconds(13);
    PidsRow base = arriving("3");
    rows =
        List.of(
            new PidsRow(
                base.status(),
                base.lineName(),
                base.routeId(),
                base.destination(),
                base.destinationId(),
                base.platform(),
                base.expectedAt(),
                base.delaySeconds(),
                base.stopSequence(),
                false,
                false,
                false,
                base.trainName(),
                false,
                List.of(),
                List.of(new PidsRow.Car(4, 1), new PidsRow.Car(4, 1)),
                Optional.empty(),
                false,
                Optional.of(
                    new PidsRow.Division(
                        5,
                        "SURC:HHU",
                        List.of(
                            new PidsRow.Division.Part(1, false, Optional.of("SURC:TPC")),
                            new PidsRow.Division.Part(1, true, Optional.empty()))))),
            row("MT", 120));

    PidsContent content = composer.content(Optional.of(screen.id()), 384, 128).orElseThrow();

    PidsDivisionView division =
        assertInstanceOf(PidsComposer.DivisionKey.class, content.key()).view();
    assertEquals(
        new Names("本次列车在新笛矢·壑湖分行", "This train divides at Neo Fueya - Hor Huu"), division.title());
    assertEquals(
        new Names("前 1 节开往大港城", "Front 1 car to The Port City"),
        division.segments().get(0).destination());
    assertEquals(
        new Names("后 1 节至新笛矢·壑湖止", "Rear 1 car ends at Neo Fueya - Hor Huu"),
        division.segments().get(1).destination());
    assertEquals(128, content.image().get().getHeight(), "画得出来");
  }

  @Test
  void passingTrainsOnThisPlatformPinTheSafetyPage() {
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of());
    rows = List.of(passing("5"));
    assertInstanceOf(
        PidsComposer.LiveKey.class,
        composer.content(Optional.of(screen.id()), 384, 128).orElseThrow().key(),
        "别的站台的通过车不锁");

    rows = List.of(passing("3"));
    PidsContent content = composer.content(Optional.of(screen.id()), 384, 128).orElseThrow();

    assertEquals(
        PidsNotice.PASSING,
        assertInstanceOf(PidsComposer.NoticeKey.class, content.key()).view().notice());
  }

  /** 2×1 停站屏：取本站台下一班可以上车的车（通过车不算）。 */
  @Test
  void stopListScreensShowTheNextRideableTrain() {
    settings = withSlides(12, 4);
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of(), "platform-2x1", 2, 1);
    PidsRow passing = passing("3");
    // 通过车还远（运行中、未进站）：不锁安全提示页，停站表跳过它取下一班
    rows =
        List.of(
            new PidsRow(
                PidsRow.Status.EN_ROUTE,
                passing.lineName(),
                passing.routeId(),
                passing.destination(),
                passing.destinationId(),
                passing.platform(),
                passing.expectedAt(),
                passing.delaySeconds(),
                passing.stopSequence(),
                true,
                false,
                false,
                passing.trainName()),
            row("MT", 120));

    PidsContent content = composer.content(Optional.of(screen.id()), 128, 256).orElseThrow();

    PidsStopListView view = assertInstanceOf(PidsComposer.StopListKey.class, content.key()).view();
    assertEquals("MT", view.train().orElseThrow().badge().code());
    assertEquals(List.of("3"), view.platforms());
    BufferedImage image = content.image().get();
    assertEquals(128, image.getWidth());
    assertEquals(256, image.getHeight());
  }

  /** “确认终点”只在本站台有不同停站方式时轮到：只停一条线路时那一段改放下一张。 */
  @Test
  void theCheckPageOnlyRotatesOnMixedPlatforms() {
    settings = withSlides(12, 4);
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of());
    // 第四段副页：五张宣传页时轮到“确认终点”，去掉它后轮到“注意间隙”
    now = roundStart().plusSeconds(16 * 3 + 13);

    rows = List.of(row("MT", 120), row("WS", 300));
    assertEquals(PidsNotice.CHECK, noticeOn(screen, 384, 128));

    PidsScreen single = register(PidsScreen.Mode.LIVE, Set.of());
    rows = List.of(row("MT", 120), row("MT", 300));
    assertNotEquals(PidsNotice.CHECK, noticeOn(single, 384, 128));
  }

  /** 2×1：同一交路的下一班开走、后一班接上时，色牌、终点、停站都一样，仍从停站表第 1 页起。 */
  @Test
  void theNextTrainOfTheSameRouteStartsFromTheFirstPage() {
    settings = withSlides(12, 4);
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of(), "platform-2x1", 2, 1);
    rows = List.of(named("a", 120), named("b", 600));
    now = NOW;
    composer.content(Optional.of(screen.id()), 128, 256);
    now = NOW.plusSeconds(8);
    assertInstanceOf(
        PidsComposer.FollowingKey.class,
        composer.content(Optional.of(screen.id()), 128, 256).orElseThrow().key());

    rows = List.of(named("b", 480));
    now = NOW.plusSeconds(9);

    PidsStopListView view =
        assertInstanceOf(
                PidsComposer.StopListKey.class,
                composer.content(Optional.of(screen.id()), 128, 256).orElseThrow().key())
            .view();
    assertEquals(0, view.page());
  }

  private static PidsRow named(String train, int seconds) {
    PidsRow row = row("MT", seconds);
    return new PidsRow(
        row.status(),
        row.lineName(),
        row.routeId(),
        row.destination(),
        row.destinationId(),
        row.platform(),
        row.expectedAt(),
        row.delaySeconds(),
        row.stopSequence(),
        false,
        false,
        false,
        Optional.of(train));
  }

  /** 2×1 停站屏：停站表之后是后续列车页，再是一张宣传页；下一班进站时只翻停站表。 */
  @Test
  void stopListScreensTurnToTheFollowingTrainsAndACourtesyPage() {
    settings = withSlides(12, 4);
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of(), "platform-2x1", 2, 1);
    rows = List.of(row("MT", 120), row("WS", 300), row("MT", 600));
    now = NOW;
    assertInstanceOf(
        PidsComposer.StopListKey.class,
        composer.content(Optional.of(screen.id()), 128, 256).orElseThrow().key());

    now = NOW.plusSeconds(8);
    PidsContent following = composer.content(Optional.of(screen.id()), 128, 256).orElseThrow();
    PidsFollowingView view =
        assertInstanceOf(PidsComposer.FollowingKey.class, following.key()).view();
    assertEquals(List.of("WS", "MT"), view.trains().stream().map(t -> t.badge().code()).toList());
    assertEquals(256, following.image().get().getHeight());

    now = NOW.plusSeconds(16);
    assertFalse(noticeOn(screen, 128, 256).warning(), "之后是一张宣传页");

    PidsScreen held = register(PidsScreen.Mode.LIVE, Set.of(), "platform-2x1", 2, 1);
    rows = List.of(arriving("3"), row("MT", 300));
    now = NOW;
    composer.content(Optional.of(held.id()), 128, 256);
    now = NOW.plusSeconds(8);
    assertInstanceOf(
        PidsComposer.StopListKey.class,
        composer.content(Optional.of(held.id()), 128, 256).orElseThrow().key(),
        "下一班进站时留在停站表");
  }

  /** HHU 的一般公告：隔段与宣传页交替，公告那一段主页让出 8 秒；标签与色带同主页。 */
  @Test
  void platformScreensRotateBulletinsWithCourtesyPages() {
    settings = withSlides(12, 4);
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of());
    PidsBulletin bulletin = hhuBulletin(Set.of(), PidsBulletin.Level.NORMAL);
    bulletins.put(bulletin);
    now = roundStart();
    composer.content(Optional.of(screen.id()), 384, 128);

    now = roundStart().plusSeconds(9);
    PidsContent content = composer.content(Optional.of(screen.id()), 384, 128).orElseThrow();

    PidsBulletinView view = assertInstanceOf(PidsComposer.BulletinKey.class, content.key()).view();
    assertEquals("公告", view.label().primary());
    assertEquals("2 号出入口临时关闭", view.title().primary());
    assertEquals(1, view.pages());
    assertEquals(384, content.image().get().getWidth());
    now = roundStart().plusSeconds(28);
    assertEquals(PidsNotice.ORDER, noticeOn(screen, 384, 128), "下一段是宣传页");
  }

  /** 限定了线路的公告只上显示这些线路的屏幕。 */
  @Test
  void bulletinsForOtherLinesStayOff() {
    settings = withSlides(12, 4);
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of("WS"));
    bulletins.put(hhuBulletin(Set.of("MT"), PidsBulletin.Level.IMPORTANT));
    now = roundStart().plusSeconds(13);

    assertFalse(noticeOn(screen, 384, 128).warning(), "副页照常放宣传页，主页也不让出时间");
    now = roundStart().plusSeconds(11);
    assertInstanceOf(
        PidsComposer.LiveKey.class,
        composer.content(Optional.of(screen.id()), 384, 128).orElseThrow().key());
  }

  /** 只放车站所属公司的公告：别家公司（运营商代码相同）发的公告不上本站的屏。 */
  @Test
  void bulletinsOfOtherCompaniesStayOff() {
    settings = withSlides(12, 4);
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of());
    PidsBulletin ours = hhuBulletin(Set.of(), PidsBulletin.Level.IMPORTANT);
    bulletins.put(
        new PidsBulletin(
            ours.id(),
            UUID.randomUUID(),
            ours.operatorCode(),
            ours.stations(),
            ours.lines(),
            ours.level(),
            ours.title(),
            ours.body(),
            ours.startsAt(),
            ours.endsAt(),
            ours.createdBy(),
            ours.createdAt(),
            ours.updatedAt()));
    now = roundStart().plusSeconds(13);

    assertFalse(noticeOn(screen, 384, 128).warning(), "放的是宣传页");
  }

  /** 2×1 停站屏：后续列车页之后是公告，分两页（中文、英文）各 8 秒。 */
  @Test
  void stopListScreensTurnToBulletinPages() {
    settings = withSlides(12, 4);
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of(), "platform-2x1", 2, 1);
    rows = List.of(row("MT", 120), row("WS", 300));
    bulletins.put(hhuBulletin(Set.of(), PidsBulletin.Level.IMPORTANT));
    now = NOW;
    composer.content(Optional.of(screen.id()), 128, 256);
    now = NOW.plusSeconds(8);
    composer.content(Optional.of(screen.id()), 128, 256);

    now = NOW.plusSeconds(16);
    PidsBulletinView first =
        assertInstanceOf(
                PidsComposer.BulletinKey.class,
                composer.content(Optional.of(screen.id()), 128, 256).orElseThrow().key())
            .view();
    now = NOW.plusSeconds(24);
    PidsBulletinView second =
        assertInstanceOf(
                PidsComposer.BulletinKey.class,
                composer.content(Optional.of(screen.id()), 128, 256).orElseThrow().key())
            .view();

    assertEquals("重要公告", first.label().primary());
    assertEquals("1/2", first.pageLabel());
    assertEquals("2/2", second.pageLabel());
  }

  private static PidsBulletin hhuBulletin(Set<String> lines, PidsBulletin.Level level) {
    PidsBulletin sample = PidsBulletinFixtures.exitClosed();
    return PidsBulletinFixtures.bulletin(
        Set.of("HHU"),
        lines,
        level,
        sample.title(),
        sample.body(),
        Optional.empty(),
        Optional.empty());
  }

  private PidsNotice noticeOn(PidsScreen screen, int width, int height) {
    return assertInstanceOf(
            PidsComposer.NoticeKey.class,
            composer.content(Optional.of(screen.id()), width, height).orElseThrow().key())
        .view()
        .notice();
  }

  /** 主页与副页停留时间（秒）；其余取默认值。 */
  private static PidsSettings withSlides(int mainSeconds, int noticeSeconds) {
    return withSlides(mainSeconds, noticeSeconds, PidsNotice.courtesy());
  }

  private static PidsSettings withSlides(
      int mainSeconds, int noticeSeconds, List<PidsNotice> notices) {
    PidsSettings defaults = PidsSettings.defaults();
    PidsSettings.RenderSettings render = defaults.render();
    return new PidsSettings(
        defaults.configVersion(),
        defaults.enabled(),
        new PidsSettings.RenderSettings(
            render.checkIntervalTicks(),
            render.snapshotTtlSeconds(),
            render.horizonMinutes(),
            mainSeconds,
            noticeSeconds,
            render.noticePinSeconds(),
            render.englishSeconds(),
            render.remarkSeconds(),
            render.stopPageSeconds(),
            notices),
        defaults.pages(),
        new PidsSettings.CampaignSettings(10, Map.of("alpha", JANUARY)),
        defaults.specialServices(),
        defaults.limits(),
        defaults.font(),
        defaults.layout(),
        defaults.appearance(),
        defaults.broadcast());
  }

  /** 这一刻 HHU 的屏幕刚翻回主页（主页 12 秒、副页 4 秒，一轮十段 160 秒）。 */
  private static Instant roundStart() {
    long base = NOW.getEpochSecond();
    return Instant.ofEpochSecond(base - Math.floorMod(base + PidsCarousel.offset(HHU, 160), 160));
  }

  /** 工程车与有爱称的特急使用同一交路夹具，避免依赖线路名称猜测。 */
  private static PidsRow special(
      PidsSpecialService service, PidsRow.Status status, boolean passing, boolean pending) {
    return new PidsRow(
        status,
        "WS",
        "SURC:WS:R1",
        "TPC",
        Optional.of("SURC:TPC"),
        "3",
        NOW.plusSeconds(20),
        OptionalLong.of(0),
        2,
        passing,
        false,
        false,
        Optional.of("train"),
        pending,
        List.of("3"),
        List.of(new PidsRow.Car(8, 0)),
        Optional.empty(),
        false,
        Optional.empty(),
        Optional.empty(),
        false,
        Optional.of(service));
  }

  @Test
  void maintenanceTakesOnlyItsConfirmedPlatformAndReleasesIt() {
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of());
    var work = PidsSpecialService.Maintenance.INSTANCE;
    for (boolean passing : List.of(true, false)) {
      rows = List.of(special(work, PidsRow.Status.ARRIVING, passing, false));
      PidsContent content = composer.content(Optional.of(screen.id()), 384, 128).orElseThrow();
      var labels = assertInstanceOf(PidsComposer.MaintenanceKey.class, content.key()).labels();
      assertEquals("禁止乘坐", labels.get(1).primary());
      assertEquals(passing ? "即将通过" : "即将进站", labels.get(2).primary());
      assertEquals(384, content.image().get().getWidth());
    }
    rows = List.of(special(work, PidsRow.Status.BOARDING, false, false));
    PidsScreen narrow = register(PidsScreen.Mode.LIVE, Set.of(), "platform-2x1", 2, 1);
    var stopped = composer.content(Optional.of(narrow.id()), 128, 256).orElseThrow();
    assertEquals(
        "停车作业",
        assertInstanceOf(PidsComposer.MaintenanceKey.class, stopped.key())
            .labels()
            .get(2)
            .primary());
    assertEquals(256, stopped.image().get().getHeight());
    rows = rows();
    assertInstanceOf(
        PidsComposer.LiveKey.class,
        composer.content(Optional.of(screen.id()), 384, 128).orElseThrow().key());
  }

  /** 实际加载外部 ZIP，取数、分页、绘制、变更快照和工程车抢占均走生产路径。 */
  @Test
  void xmlDuoBindsBothLanguagesAndCyclesThroughFilteredRows() throws Exception {
    try (var input = getClass().getResourceAsStream("/pids/examples/duo.zip")) {
      Files.copy(input, dir.resolve("style/duo.zip"));
    }
    layouts.reload();
    var output = Files.createDirectories(Path.of("build/reports/pids"));
    var limited = new PidsSpecialService.LimitedExpress("海风 01", Optional.of("Umikaze 01"));
    var first = special(limited, PidsRow.Status.EN_ROUTE, false, false);
    var work =
        special(PidsSpecialService.Maintenance.INSTANCE, PidsRow.Status.EN_ROUTE, true, false);
    worldTime = OptionalLong.of(18000);
    for (String id : List.of("duo--board", "duo--vertical")) {
      var layout = layouts.find(id).orElseThrow();
      assertEquals(2, layout.rowCapacity());
      var screen =
          register(PidsScreen.Mode.LIVE, Set.of("WS"), id, layout.tileRows(), layout.tileCols());
      rows = List.of(first, row("MT", 40), work, row("WS", 600));
      var pages = new java.util.HashSet<Integer>();
      for (int i = 0; i < 2; i++) {
        var frame =
            composer
                .content(Optional.of(screen.id()), layout.width(), layout.height())
                .orElseThrow();
        var view = assertInstanceOf(PidsComposer.LiveKey.class, frame.key()).view();
        assertEquals(2, view.pageCount());
        pages.add(view.pageNumber());
        var image = frame.image().get();
        if (view.pageNumber() == 1) {
          assertEquals(2, view.rows().size());
          var train = view.rows().get(0);
          assertEquals(new Names("大港城", "The Port City"), train.destination().terminus());
          assertEquals(new Names("海风 01", "Umikaze 01"), train.destination().brand().orElseThrow());
          assertTrue(train.destination().names().secondary().startsWith("Umikaze 01"));
          assertEquals("Ltd. Express", train.badge().secondaryType());
          assertEquals("Maintenance", view.rows().get(1).destination().terminus().secondary());
          var values =
              layout.widgets().stream()
                  .filter(PidsElement.class::isInstance)
                  .map(PidsElement.class::cast)
                  .filter(e -> e.index() == 0)
                  .flatMap(e -> e.text().stream())
                  .map(text -> text.resolve(view, Optional.of(train)))
                  .toList();
          assertTrue(values.stream().anyMatch(label -> label.contains("Umikaze 01")));
          assertTrue(values.contains("The Port City"));
          assertEquals(0x70deee, image.getRGB(7, id.endsWith("board") ? 24 : 34) & 0xffffff);
        } else {
          assertEquals(1, view.rows().size());
          assertEquals(
              view.theme().background(),
              image.getRGB(7, id.endsWith("board") ? 74 : 136) & 0xffffff);
        }
        var palette = PidsMapPalette.minecraft();
        for (int y = 0; y < image.getHeight(); y++) {
          for (int x = 0; x < image.getWidth(); x++) {
            image.setRGB(
                x, y, 0xff000000 | palette.rgb(palette.code(image.getRGB(x, y) & 0xffffff)));
          }
        }
        ImageIO.write(image, "png", output.resolve(id + "-" + view.pageNumber() + ".png").toFile());
        now = now.plusSeconds(8);
      }
      assertEquals(Set.of(1, 2), pages);
      rows = List.of(row("WS", 60));
      var reduced =
          composer.content(Optional.of(screen.id()), layout.width(), layout.height()).orElseThrow();
      var reducedView = assertInstanceOf(PidsComposer.LiveKey.class, reduced.key()).view();
      assertEquals(1, reducedView.pageNumber());
      assertEquals(1, reducedView.pageCount());
      assertTrue(reducedView.rows().get(0).destination().brand().isEmpty());
      rows = List.of();
      var empty =
          composer.content(Optional.of(screen.id()), layout.width(), layout.height()).orElseThrow();
      assertEquals(1, assertInstanceOf(PidsComposer.LiveKey.class, empty.key()).view().pageCount());
      assertEquals(layout.width(), empty.image().get().getWidth());
      rows =
          List.of(
              special(
                  PidsSpecialService.Maintenance.INSTANCE, PidsRow.Status.ARRIVING, true, false));
      assertInstanceOf(
          PidsComposer.MaintenanceKey.class,
          composer
              .content(Optional.of(screen.id()), layout.width(), layout.height())
              .orElseThrow()
              .key());
    }
  }

  @Test
  void existingStyleKeepsSpecialRowsAndCancellation() {
    var screen = register(PidsScreen.Mode.LIVE, Set.of());
    var express = new PidsSpecialService.LimitedExpress("海风 01");
    rows =
        List.of(
            special(PidsSpecialService.Maintenance.INSTANCE, PidsRow.Status.ARRIVING, false, true),
            special(express, PidsRow.Status.EN_ROUTE, false, false),
            special(express, PidsRow.Status.CANCELLED, false, false));
    var content = composer.content(Optional.of(screen.id()), 384, 128).orElseThrow();
    var shown = assertInstanceOf(PidsComposer.LiveKey.class, content.key()).view().rows();
    assertEquals("工程", shown.get(0).badge().type().orElseThrow());
    assertEquals("Maintenance", shown.get(0).destination().names().secondary());
    assertEquals(PidsTheme.DARK.amber(), shown.get(0).badge().color());
    assertEquals(PidsTheme.INK, PidsTheme.textOn(shown.get(0).badge().color()));
    assertEquals(
        List.of(0x70DEEE),
        assertInstanceOf(PidsComposer.LiveKey.class, content.key()).view().bandColors());
    assertEquals("特急", shown.get(1).badge().type().orElseThrow());
    assertTrue(shown.get(1).destination().names().secondary().startsWith("海风 01"));
    assertTrue(shown.get(2).badge().hollow());
    assertTrue(shown.get(2).destination().struck());
    assertEquals(128, content.image().get().getHeight());
  }

  private static PidsRow arriving(String platform) {
    return atPlatform(platform, PidsRow.Status.ARRIVING);
  }

  private static PidsRow atPlatform(String platform, PidsRow.Status status) {
    return new PidsRow(
        status,
        "WS",
        "SURC:WS:R1",
        "TPC",
        Optional.of("SURC:TPC"),
        platform,
        NOW.plusSeconds(20),
        OptionalLong.of(0),
        2,
        false,
        false,
        false,
        Optional.of("train"));
  }

  private static PidsRow passing(String platform) {
    return new PidsRow(
        PidsRow.Status.ARRIVING,
        "WS",
        "SURC:WS:R1",
        "TPC",
        Optional.of("SURC:TPC"),
        platform,
        NOW.plusSeconds(20),
        OptionalLong.of(0),
        2,
        true,
        false,
        false,
        Optional.empty());
  }

  private PidsTheme theme(PidsScreen screen) {
    PidsContent content = composer.content(Optional.of(screen.id()), 384, 128).orElseThrow();
    return assertInstanceOf(PidsComposer.LiveKey.class, content.key()).view().theme();
  }

  @Test
  void lineStatusScreensListTheOperatorsLinesWithoutTheDepartureSnapshot() {
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of("WS"), "status-3x5", 3, 5);

    PidsContent first = composer.content(Optional.of(screen.id()), 640, 384).orElseThrow();
    PidsContent second = composer.content(Optional.of(screen.id()), 640, 384).orElseThrow();

    PidsLineStatusView view =
        assertInstanceOf(PidsComposer.LineStatusKey.class, first.key()).view();
    assertEquals(
        List.of("WS"), view.rows().stream().map(row -> row.line().code()).toList(), "按屏幕的线路过滤");
    assertTrue(view.roomy());
    assertEquals(first.key(), second.key(), "数据没变时不重绘");
    assertEquals(0, snapshotCalls, "状况屏不取到发快照");

    statuses = line -> PidsLineStatus.of(PidsLineStatus.Condition.MINOR_DELAYS);
    PidsContent delayed = composer.content(Optional.of(screen.id()), 640, 384).orElseThrow();
    assertNotEquals(first.key(), delayed.key(), "状况变了就重绘");
    assertEquals(640, delayed.image().get().getWidth());
  }

  @Test
  void lineStatusScreensCanBindOnlyAnOperator() {
    PidsScreen stationBound = register(PidsScreen.Mode.LIVE, Set.of(), "status-3x5", 3, 5);
    PidsScreen operatorOnly = stationBound.withOperator(HHU.operatorCode(), Set.of("WS"), NOW);
    registry.put(operatorOnly);

    PidsContent content = composer.content(Optional.of(operatorOnly.id()), 640, 384).orElseThrow();

    PidsLineStatusView view =
        assertInstanceOf(PidsComposer.LineStatusKey.class, content.key()).view();
    assertEquals(List.of("WS"), view.rows().stream().map(row -> row.line().code()).toList());
  }

  @Test
  void otherScreensWithOnlyAnOperatorShowTheTestCard() {
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of());
    PidsScreen operatorOnly = screen.withOperator(HHU.operatorCode(), Set.of(), NOW);
    registry.put(operatorOnly);

    card(composer.content(Optional.of(operatorOnly.id()), 384, 128));
  }

  @Test
  void combinedScreensAlternateDeparturesAndLineStatusByTheClock() {
    PidsScreen screen = registerPaged(PidsScreen.Mode.LIVE, "station-3x5", "status-3x5");
    // 到发 30 秒 + 线路运行状况 15 秒，一轮 45 秒，按站名错开
    long start = roundStart(45);

    now = Instant.ofEpochSecond(start + 29);
    PidsContent board = composer.content(Optional.of(screen.id()), 640, 384).orElseThrow();
    assertInstanceOf(PidsComposer.LiveKey.class, board.key());

    now = Instant.ofEpochSecond(start + 30);
    PidsContent status = composer.content(Optional.of(screen.id()), 640, 384).orElseThrow();
    PidsLineStatusView view =
        assertInstanceOf(PidsComposer.LineStatusKey.class, status.key()).view();
    assertEquals(List.of("MT", "WS"), view.rows().stream().map(row -> row.line().code()).toList());
    assertEquals(640, status.image().get().getWidth());

    now = Instant.ofEpochSecond(start + 45);
    assertInstanceOf(
        PidsComposer.LiveKey.class,
        composer.content(Optional.of(screen.id()), 640, 384).orElseThrow().key());
  }

  @Test
  void manyLinesShowOneStatusPagePerRoundSoDeparturesKeepTheirShare() {
    extraLines = 5;
    PidsScreen screen = registerPaged(PidsScreen.Mode.LIVE, "station-3x5", "status-3x5");
    long start = roundStart(45);

    List<Integer> pages = new ArrayList<>();
    for (int round = 0; round < 2; round++) {
      long at = start + 45L * round;
      now = Instant.ofEpochSecond(at + 29);
      assertInstanceOf(
          PidsComposer.LiveKey.class,
          composer.content(Optional.of(screen.id()), 640, 384).orElseThrow().key(),
          "每轮的到发时长不随线路数变");
      now = Instant.ofEpochSecond(at + 30);
      PidsLineStatusView view =
          assertInstanceOf(
                  PidsComposer.LineStatusKey.class,
                  composer.content(Optional.of(screen.id()), 640, 384).orElseThrow().key())
              .view();
      assertEquals(2, view.pages(), "7 条线路分两页");
      pages.add(view.page());
    }
    assertEquals(Set.of(0, 1), Set.copyOf(pages), "两页按轮轮换");
  }

  @Test
  void aStandaloneLineStatusScreenTurnsPagesByTheClock() {
    extraLines = 5;
    PidsScreen screen = register(PidsScreen.Mode.LIVE, Set.of(), "status-3x5", 3, 5);
    long start = roundStart(15);

    now = Instant.ofEpochSecond(start);
    int first = lineStatusPage(screen);
    now = Instant.ofEpochSecond(start + 14);
    assertEquals(first, lineStatusPage(screen), "每页停 15 秒");
    now = Instant.ofEpochSecond(start + 15);
    assertEquals(1 - first, lineStatusPage(screen), "7 条线路两页，到点翻页");
    now = Instant.ofEpochSecond(start + 30);
    assertEquals(first, lineStatusPage(screen));
  }

  /** 按运营商轮播：每家一页时 15 秒换一家，页头标出轮到第几家；每家只列自己的线路。 */
  @Test
  void aRotatingStatusScreenTakesTurnsBetweenOperatorsOfOneCompany() {
    operatorsNamed = true;
    PidsScreen screen =
        register(PidsScreen.Mode.LIVE, Set.of(), "status-3x5", 3, 5)
            .withRotation(List.of("SURC", "SURN"), NOW);
    registry.put(screen);
    long start = roundStart(15);

    now = Instant.ofEpochSecond(start);
    PidsLineStatusView first = statusView(screen);
    now = Instant.ofEpochSecond(start + 15);
    PidsLineStatusView second = statusView(screen);
    now = Instant.ofEpochSecond(start + 30);
    PidsLineStatusView third = statusView(screen);

    List<PidsLineStatusView> views = List.of(first, second);
    PidsLineStatusView surc =
        views.stream().filter(view -> view.rotationIndex() == 0).findFirst().orElseThrow();
    PidsLineStatusView surn =
        views.stream().filter(view -> view.rotationIndex() == 1).findFirst().orElseThrow();
    assertEquals("南城铁路", surc.operator().primary());
    assertEquals(List.of("MT", "WS"), surc.rows().stream().map(row -> row.line().code()).toList());
    assertEquals("北城铁路", surn.operator().primary());
    assertEquals(List.of("NL"), surn.rows().stream().map(row -> row.line().code()).toList());
    assertEquals(List.of("SURC", "SURN"), surc.rotation(), "页头按轮播顺序列出两家的代码");
    assertEquals(first.rotationIndex(), third.rotationIndex(), "两家各一页：一圈 30 秒");
    assertEquals(
        640,
        composer
            .content(Optional.of(screen.id()), 640, 384)
            .orElseThrow()
            .image()
            .get()
            .getWidth());
  }

  /** 只写线路代码的过滤是给屏幕所属运营商选的：别家照常显示全部线路，不会因为对不上被跳过。 */
  @Test
  void aBareLineFilterOnlyNarrowsTheScreensOwnOperator() {
    operatorsNamed = true;
    PidsScreen screen =
        register(PidsScreen.Mode.LIVE, Set.of("MT"), "status-3x5", 3, 5)
            .withRotation(List.of("SURC", "SURN"), NOW);
    registry.put(screen);
    long start = roundStart(15);

    now = Instant.ofEpochSecond(start);
    PidsLineStatusView first = statusView(screen);
    now = Instant.ofEpochSecond(start + 15);
    PidsLineStatusView second = statusView(screen);

    List<PidsLineStatusView> views = List.of(first, second);
    assertEquals(
        List.of(List.of("MT"), List.of("NL")),
        views.stream()
            .sorted(java.util.Comparator.comparingInt(PidsLineStatusView::rotationIndex))
            .map(view -> view.rows().stream().map(row -> row.line().code()).toList())
            .toList());
  }

  @Test
  void combinedHubRotatesAcrossCompaniesAndStopsWhenMemberLeaves() {
    operatorsNamed = true;
    group =
        Optional.of(
            new PidsDirectory.StationGroup(
                new Names("深湾", "Deep Bay"),
                List.of(HHU, new PidsStationKey("31", "DPB")),
                Map.of()));
    var screen =
        registerPaged(PidsScreen.Mode.LIVE, "station-3x5", "status-3x5")
            .withStationGroup(true, NOW)
            .withBinding(Optional.of(HHU), Set.of(), Set.of("31:KL", "SURC:WS"), NOW)
            .withRotation(List.of("SURC", "31"), NOW);
    registry.put(screen);
    long start = roundStart(45);
    var codes = new ArrayList<String>();
    for (int round = 0; round < 2; round++) {
      now = Instant.ofEpochSecond(start + 45L * round + 30);
      var view = statusView(screen);
      assertEquals(List.of("SURC", "31"), view.rotation());
      assertEquals(1, view.rows().size());
      codes.add(view.rows().getFirst().line().code());
    }
    assertEquals(Set.of("KL", "WS"), Set.copyOf(codes));
    group = Optional.empty();
    now = Instant.ofEpochSecond(start + 120);
    assertFalse(statusView(screen).rotating());
    assertEquals("WS", statusView(screen).rows().getFirst().line().code());
  }

  @Test
  void rotationIgnoresOperatorsOfAnotherCompany() {
    operatorsNamed = true;
    PidsScreen screen =
        register(PidsScreen.Mode.LIVE, Set.of(), "status-3x5", 3, 5)
            .withRotation(List.of("SURC", "FOO"), NOW);
    registry.put(screen);

    PidsLineStatusView view = statusView(screen);

    assertFalse(view.rotating(), "别的公司的运营商不轮");
    assertEquals("南城铁路", view.operator().primary());
  }

  private PidsLineStatusView statusView(PidsScreen screen) {
    return assertInstanceOf(
            PidsComposer.LineStatusKey.class,
            composer.content(Optional.of(screen.id()), 640, 384).orElseThrow().key())
        .view();
  }

  private int lineStatusPage(PidsScreen screen) {
    PidsLineStatusView view =
        assertInstanceOf(
                PidsComposer.LineStatusKey.class,
                composer.content(Optional.of(screen.id()), 640, 384).orElseThrow().key())
            .view();
    assertEquals(2, view.pages());
    return view.page();
  }

  /** 这一刻 HHU 的组合屏所在一轮的起点。 */
  private static long roundStart(long cycle) {
    long base = NOW.getEpochSecond();
    return base - Math.floorMod(base + PidsCarousel.offset(HHU, cycle), cycle);
  }

  @Test
  void combinedTestCardsListEveryLayoutInOrder() {
    PidsScreen screen = registerPaged(PidsScreen.Mode.TEST_CARD, "status-3x5", "station-3x5");

    PidsTestCard card = card(composer.content(Optional.of(screen.id()), 640, 384));

    assertEquals("布局：线路运行状况 3×5 + 车站统屏 3×5（3×5）", card.lines().get(0));
  }

  @Test
  void operatorOnlyCombinedScreensShowOnlyTheLineStatus() {
    PidsScreen screen =
        registerPaged(PidsScreen.Mode.LIVE, "station-3x5", "status-3x5")
            .withOperator(HHU.operatorCode(), Set.of(), NOW);
    registry.put(screen);
    long start = roundStart(15);

    for (long at = start; at < start + 45; at += 5) {
      now = Instant.ofEpochSecond(at);
      assertInstanceOf(
          PidsComposer.LineStatusKey.class,
          composer.content(Optional.of(screen.id()), 640, 384).orElseThrow().key(),
          "没绑车站时到发页不出现");
    }
    assertEquals(0, snapshotCalls, "不取到发快照");
  }

  /** 站场图屏：画面只随站场图变，不取到发快照；没接入调度时写“调度图未就绪”。 */
  @Test
  void yardScreensDrawTheYardAndKeepTheirContentWhileNothingChanges() {
    PidsScreen screen = registerPaged(PidsScreen.Mode.LIVE, "yard-3x5");
    PidsContent idle = composer.content(Optional.of(screen.id()), 640, 384).orElseThrow();
    assertEquals(
        Optional.of(new Names("调度图未就绪", "Rail graph not ready")),
        assertInstanceOf(PidsComposer.YardKey.class, idle.key()).view().message());

    YardPicture picture = YardPicture.unavailable(YardPicture.Problem.NOT_IN_GRAPH);
    List<YardScope> asked = new ArrayList<>();
    composer.setYards(
        (scope, world, widget) -> {
          asked.add(scope);
          return picture;
        });
    PidsContent first = composer.content(Optional.of(screen.id()), 640, 384).orElseThrow();
    PidsContent second = composer.content(Optional.of(screen.id()), 640, 384).orElseThrow();

    assertEquals(first.key(), second.key(), "站场图没变，画面不重发");
    assertEquals(List.of(YardScope.station(HHU), YardScope.station(HHU)), asked);
    assertEquals(640, first.image().get().getWidth());
    assertEquals(0, snapshotCalls, "不取到发快照");
  }

  @Test
  void yardScreensWithoutAStationShowTheTestCard() {
    PidsScreen screen =
        new PidsScreen(
            UUID.randomUUID(),
            WORLD,
            new PidsScreen.Position(0, 64, 0),
            PidsFacing.SOUTH,
            3,
            5,
            List.of("yard-3x5"),
            Optional.empty(),
            Optional.of("SURC"),
            Set.of(),
            Set.of(),
            PidsScreen.Appearance.AUTO,
            PidsScreen.Mode.LIVE,
            NOW,
            NOW);
    registry.put(screen);

    assertInstanceOf(
        PidsTestCard.class,
        composer.content(Optional.of(screen.id()), 640, 384).orElseThrow().key());
  }

  /** 绑了控制区的站场图屏：按控制区成员取站场图，标题写控制区名；控制区找不到时写说明，不取站场图。 */
  @Test
  void yardScreensBoundToAZoneDrawTheZone() {
    PidsScreen screen =
        registerPaged(PidsScreen.Mode.LIVE, "yard-3x5")
            .withOperator(HHU.operatorCode(), Set.of(), NOW)
            .withZone(Optional.of("north"), NOW);
    registry.put(screen);
    List<YardScope> asked = new ArrayList<>();
    composer.setYards(
        (scope, world, widget) -> {
          asked.add(scope);
          return YardPicture.unavailable(YardPicture.Problem.NOT_IN_GRAPH);
        });

    PidsYardView missing =
        assertInstanceOf(
                PidsComposer.YardKey.class,
                composer.content(Optional.of(screen.id()), 640, 384).orElseThrow().key())
            .view();
    assertEquals(new Names("NORTH", ""), missing.title());
    assertEquals(Optional.of(new Names("未找到绑定的控制区", "Control zone not found")), missing.message());
    assertTrue(asked.isEmpty(), "控制区找不到时不取站场图");

    YardScope scope =
        new YardScope(
            "SURC", List.of(YardArea.Member.station("HHU"), YardArea.Member.depot("HHD")));
    composer.setControlZones(
        (operator, code) ->
            operator.equals("SURC") && code.equals("NORTH")
                ? Optional.of(new PidsYardZones.Zone("北区", Optional.of("North"), scope))
                : Optional.empty());
    PidsYardView found =
        assertInstanceOf(
                PidsComposer.YardKey.class,
                composer.content(Optional.of(screen.id()), 640, 384).orElseThrow().key())
            .view();
    assertEquals(new Names("北区", "North"), found.title());
    assertEquals(List.of(scope), asked);
  }

  /** 信号员控制台：按屏幕所属运营商与控制区取控制台数据；内容标识含控制台数据的全部字段，值相同不重画、选中车一变就重画；去向站码换成站名。 */
  @Test
  void signalboxScreensKeyOnTheConsoleState() {
    PidsScreen screen =
        registerPaged(PidsScreen.Mode.LIVE, "signalbox-3x5").withZone(Optional.of("north"), NOW);
    registry.put(screen);
    List<String> asked = new ArrayList<>();
    SignalboxState[] current = {console(Optional.of("train-a"))};
    composer.setSignalboxConsole(
        new SignalboxConsole() {
          @Override
          public Optional<SignalboxState> state(String operator, String zone) {
            asked.add(operator + "/" + zone);
            return Optional.of(current[0]);
          }

          @Override
          public void press(
              Player player,
              Location console,
              String operator,
              String zone,
              ConsoleTarget target) {}
        });

    PidsContent first = composer.content(Optional.of(screen.id()), 640, 384).orElseThrow();
    PidsContent second = composer.content(Optional.of(screen.id()), 640, 384).orElseThrow();
    PidsComposer.SignalboxKey key = assertInstanceOf(PidsComposer.SignalboxKey.class, first.key());
    assertEquals(first.key(), second.key(), "控制台数据没变，画面不重发");
    assertEquals(List.of("SURC/NORTH", "SURC/NORTH"), asked);
    assertEquals(Optional.of(current[0]), key.view().state());
    assertEquals("新笛矢 · 壑湖", key.view().destinations().get("HHU"), "去向站码按运营商换成站名");
    assertTrue(key.view().placeholder().isEmpty());
    assertEquals(640, first.image().get().getWidth());

    current[0] = console(Optional.of("train-b"));
    assertNotEquals(
        first.key(),
        composer.content(Optional.of(screen.id()), 640, 384).orElseThrow().key(),
        "选中车变了要重画");
    current[0] = console(Optional.of("train-b"));
    assertEquals(
        composer.content(Optional.of(screen.id()), 640, 384).orElseThrow().key(),
        composer.content(Optional.of(screen.id()), 640, 384).orElseThrow().key(),
        "新取的数据值相同就不重画");
    assertEquals(0, snapshotCalls, "不取到发快照");
  }

  /** 中心工位上有人值守：控制台按信号员模块给的区取数据（在岗那位的临时小区）；不是工位的屏照旧按绑定的区。 */
  @Test
  void aStaffedWorkstationDrawsItsHoldersZone() {
    PidsScreen desk =
        registerPaged(PidsScreen.Mode.LIVE, "signalbox-3x5")
            .withZone(Optional.of("north"), NOW)
            .withWorkstation(true, NOW);
    registry.put(desk);
    List<String> asked = new ArrayList<>();
    composer.setSignalboxConsole(
        new SignalboxConsole() {
          @Override
          public Optional<SignalboxState> state(String operator, String zone) {
            asked.add(zone);
            return Optional.of(console(Optional.empty()));
          }

          @Override
          public void press(
              Player player,
              Location console,
              String operator,
              String zone,
              ConsoleTarget target) {}

          @Override
          public String zoneFor(java.util.UUID screen, String operator, String zone) {
            return screen.equals(desk.id()) ? "NORTH~2" : zone;
          }
        });

    composer.content(Optional.of(desk.id()), 640, 384).orElseThrow();

    assertEquals(List.of("NORTH~2"), asked);
  }

  @Test
  void theStationATrainWouldSkipIsNamedToo() {
    PidsScreen screen =
        registerPaged(PidsScreen.Mode.LIVE, "signalbox-3x5").withZone(Optional.of("north"), NOW);
    registry.put(screen);
    SignalboxState base = console(Optional.of("train-a"));
    SignalboxState page =
        new SignalboxState(
            base.mode(),
            base.signaller(),
            base.selected(),
            List.of(),
            base.buttons(),
            base.call(),
            false,
            base.notice(),
            base.preview(),
            base.pending(),
            base.signals(),
            base.platforms(),
            base.delegated(),
            Optional.of(new SignalboxState.TrainOps(false, Optional.of("HHU"), false)));
    composer.setSignalboxConsole(
        new SignalboxConsole() {
          @Override
          public Optional<SignalboxState> state(String operator, String zone) {
            return Optional.of(page);
          }

          @Override
          public void press(
              Player player,
              Location console,
              String operator,
              String zone,
              ConsoleTarget target) {}
        });

    PidsComposer.SignalboxKey key =
        assertInstanceOf(
            PidsComposer.SignalboxKey.class,
            composer.content(Optional.of(screen.id()), 640, 384).orElseThrow().key());

    assertEquals("新笛矢 · 壑湖", key.view().destinations().get("HHU"));
  }

  /** 控制台没绑控制区、信号员模块未接入或取数出错：只画站场图，列车表的位置写说明，不抛异常。 */
  @Test
  void signalboxScreensWithoutConsoleDataShowWhy() {
    PidsScreen unbound = registerPaged(PidsScreen.Mode.LIVE, "signalbox-3x5");
    PidsComposer.SignalboxKey noZone =
        assertInstanceOf(
            PidsComposer.SignalboxKey.class,
            composer.content(Optional.of(unbound.id()), 640, 384).orElseThrow().key());
    assertTrue(noZone.view().state().isEmpty());
    assertEquals(
        "未绑定控制区，请以 /fta signal console set <控制台> zone <控制区> 绑定",
        noZone.view().placeholder().orElseThrow().primary());

    PidsScreen bound = unbound.withZone(Optional.of("north"), NOW);
    registry.put(bound);
    PidsComposer.SignalboxKey notReady =
        assertInstanceOf(
            PidsComposer.SignalboxKey.class,
            composer.content(Optional.of(bound.id()), 640, 384).orElseThrow().key());
    assertEquals(
        new Names("控制台未就绪", "Signal box console not ready"),
        notReady.view().placeholder().orElseThrow());

    composer.setSignalboxConsole(
        new SignalboxConsole() {
          @Override
          public Optional<SignalboxState> state(String operator, String zone) {
            throw new IllegalStateException("boom");
          }

          @Override
          public void press(
              Player player,
              Location console,
              String operator,
              String zone,
              ConsoleTarget target) {}
        });
    PidsContent failing = composer.content(Optional.of(bound.id()), 640, 384).orElseThrow();
    assertTrue(
        assertInstanceOf(PidsComposer.SignalboxKey.class, failing.key()).view().state().isEmpty());
    assertEquals(640, failing.image().get().getWidth());
  }

  private static SignalboxState console(Optional<String> selected) {
    return new SignalboxState(
        SignalboxState.Mode.MANUAL,
        Optional.of("Sinapole"),
        selected,
        List.of(
            new SignalboxState.TrainRow(
                "train-a",
                "1234",
                Optional.empty(),
                Optional.of("HHU"),
                SignalboxState.RowStatus.WAITING,
                12,
                OptionalLong.of(70),
                0.5,
                false,
                false)),
        java.util.Map.of(SignalboxState.Button.SET_ROUTE, true),
        Optional.empty(),
        false,
        Optional.empty(),
        Set.of(),
        Set.of(),
        List.of(),
        List.of());
  }

  private PidsScreen registerPaged(PidsScreen.Mode mode, String... layouts) {
    PidsScreen screen =
        new PidsScreen(
            UUID.randomUUID(),
            WORLD,
            new PidsScreen.Position(0, 64, 0),
            PidsFacing.SOUTH,
            3,
            5,
            List.of(layouts),
            Optional.of(HHU),
            Optional.empty(),
            Set.of(),
            Set.of(),
            PidsScreen.Appearance.AUTO,
            mode,
            NOW,
            NOW);
    registry.put(screen);
    return screen;
  }

  private PidsScreen register(PidsScreen.Mode mode, Set<String> lines) {
    return register(mode, lines, "platform-1x3", 1, 3);
  }

  private PidsScreen register(
      PidsScreen.Mode mode, Set<String> lines, String layout, int tileRows, int tileCols) {
    PidsScreen screen =
        new PidsScreen(
            UUID.randomUUID(),
            WORLD,
            new PidsScreen.Position(0, 64, 0),
            PidsFacing.SOUTH,
            tileRows,
            tileCols,
            layout,
            Optional.of(HHU),
            Set.of("3"),
            lines,
            PidsScreen.Appearance.AUTO,
            mode,
            NOW,
            NOW);
    registry.put(screen);
    return screen;
  }

  private static PidsTestCard card(Optional<PidsContent> content) {
    return assertInstanceOf(PidsTestCard.class, content.orElseThrow().key());
  }

  private static List<PidsRow> rows() {
    return List.of(row("WS", 60), row("MT", 120), row("WS", 300));
  }

  private static PidsRow row(String line, int seconds) {
    return row("SURC", line, seconds);
  }

  private static PidsRow row(String operator, String line, int seconds) {
    return hallRow(operator, line, "TPC", "3", seconds);
  }

  private static PidsRow hallRow(
      String operator, String line, String destination, String track, int seconds) {
    return new PidsRow(
        PidsRow.Status.EN_ROUTE,
        line,
        operator + ":" + line + ":R1",
        destination,
        Optional.of("SURC:" + destination),
        track,
        NOW.plusSeconds(seconds),
        OptionalLong.of(0),
        2,
        false,
        false,
        false,
        Optional.empty());
  }

  private final class Directory implements PidsDirectory {
    @Override
    public List<RouteStop> stops(String routeId) {
      return routeStops;
    }

    @Override
    public Optional<StationGroup> stationGroup(PidsStationKey station) {
      return group.filter(value -> value.members().contains(station));
    }

    @Override
    public Optional<Names> stationName(String stationId) {
      return switch (stationId) {
        case "SURC:HHU" -> Optional.of(new Names("新笛矢 · 壑湖", "Neo Fueya - Hor Huu"));
        case "SURC:TPC" -> Optional.of(new Names("大港城", "The Port City"));
        case "SURC:AIR" -> Optional.of(new Names("机场总站", "Airport Terminal"));
        case "SURC:NPT" -> Optional.of(new Names("北码头", "North Pier"));
        case "SURC:SHB" -> Optional.of(new Names("南湾", "South Bay"));
        default -> Optional.empty();
      };
    }

    @Override
    public Optional<LineStyle> line(String operatorCode, String lineCode) {
      return Optional.of(
          new LineStyle(
              lineCode,
              switch (lineCode) {
                case "MT" -> 0xD920D9;
                case "KL" -> 0xF9801D;
                case "DS" -> 0x00A04C;
                default -> 0x70DEEE;
              }));
    }

    @Override
    public Optional<RouteApi.OperationType> serviceType(String routeId) {
      return Optional.of(RouteApi.OperationType.LOCAL);
    }

    @Override
    public List<PidsView.LineChip> linesServing(PidsStationKey station) {
      return serving;
    }

    @Override
    public List<String> operatorsOfCompany(UUID company) {
      return company.equals(PidsBulletinFixtures.COMPANY) ? List.of("SURC", "SURN") : List.of("31");
    }

    @Override
    public Optional<UUID> companyOfOperator(String operatorCode) {
      if ("31".equals(operatorCode)) {
        return Optional.of(WORLD);
      }
      return "SURC".equals(operatorCode) || "SURN".equals(operatorCode)
          ? Optional.of(PidsBulletinFixtures.COMPANY)
          : Optional.empty();
    }

    @Override
    public Optional<Names> operatorName(String operatorCode) {
      if (!operatorsNamed) {
        return Optional.empty();
      }
      return switch (operatorCode) {
        case "SURC" -> Optional.of(new Names("南城铁路", "SURcentral"));
        case "SURN" -> Optional.of(new Names("北城铁路", "SURnorth"));
        case "31" -> Optional.of(new Names("北陆快速交通发展", "31"));
        default -> Optional.empty();
      };
    }

    @Override
    public List<PidsView.LineChip> linesServingPlatform(PidsStationKey station, String platform) {
      return List.of();
    }

    @Override
    public List<OperatorLine> operatorLines(String operatorCode) {
      if ("31".equals(operatorCode)) {
        return List.of(
            new OperatorLine(
                UUID.randomUUID(),
                "31",
                new PidsView.LineChip("KL", 0xff0000, new Names("轻铁", "LightRail")),
                LineApi.LineStatus.ACTIVE,
                Optional.empty()));
      }
      if ("SURN".equals(operatorCode)) {
        return List.of(
            new OperatorLine(
                UUID.randomUUID(),
                "SURN",
                new PidsView.LineChip("NL", 0x3060C0, new Names("北环线", "North Loop")),
                LineApi.LineStatus.ACTIVE,
                Optional.empty()));
      }
      List<OperatorLine> lines = new ArrayList<>();
      lines.add(
          new OperatorLine(
              UUID.randomUUID(),
              "SURC",
              new PidsView.LineChip("MT", 0xD920D9, new Names("大都会线", "Metropolitan Line")),
              LineApi.LineStatus.ACTIVE,
              Optional.empty()));
      lines.add(
          new OperatorLine(
              UUID.randomUUID(),
              "SURC",
              new PidsView.LineChip("WS", 0x70DEEE, new Names("浦蓝线", "Waterside Line")),
              LineApi.LineStatus.ACTIVE,
              Optional.empty()));
      for (int i = 1; i <= extraLines; i++) {
        lines.add(
            new OperatorLine(
                UUID.randomUUID(),
                "SURC",
                new PidsView.LineChip("X" + i, 0x808080, new Names("线路 " + i, "Line " + i)),
                LineApi.LineStatus.ACTIVE,
                Optional.empty()));
      }
      return lines;
    }
  }
}
