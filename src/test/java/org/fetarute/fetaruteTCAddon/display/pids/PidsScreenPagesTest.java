package org.fetarute.fetaruteTCAddon.display.pids;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentIteratorType;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.fetarute.fetaruteTCAddon.display.pids.PidsScreenPages.Outcome;
import org.fetarute.fetaruteTCAddon.display.pids.PidsScreenPages.Turn;
import org.fetarute.fetaruteTCAddon.display.pids.fixtures.SignalboxFixtures;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayout;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayoutRegistry;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsFacing;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsScreen;
import org.fetarute.fetaruteTCAddon.display.pids.view.ApiPidsDirectory;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsDirectory;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 组合翻页：哪些布局能组合、实际显示哪些、菜单增删与按时钟取页。 */
class PidsScreenPagesTest {

  private static final PidsStationKey HHU = new PidsStationKey("SURC", "HHU");

  @TempDir Path dir;
  private PidsLayoutRegistry layouts;

  @BeforeEach
  void setUp() throws IOException {
    // 一份自定义的 3×5 到发布局，用来测换主布局时保留其余翻页
    try (InputStream builtIn =
        getClass().getClassLoader().getResourceAsStream("pids/layouts/station-3x5.yml")) {
      Files.copy(builtIn, dir.resolve("board-b.yml"));
    }
    // 一份 3×5 的站台屏（带站台号组件，有自己的轮播），用来测不能加入组合翻页
    try (InputStream builtIn =
        getClass().getClassLoader().getResourceAsStream("pids/layouts/platform-1x3.yml")) {
      String yaml =
          new String(builtIn.readAllBytes(), StandardCharsets.UTF_8)
              .replace("  rows: 1\n  cols: 3\n", "  rows: 3\n  cols: 5\n");
      Files.writeString(dir.resolve("platform-wide.yml"), yaml);
    }
    layouts =
        new PidsLayoutRegistry(
            dir, getClass().getClassLoader()::getResourceAsStream, Logger.getLogger("test"));
    layouts.reload();
  }

  /** 检查实际聊天组件上的命令，浏览样式和翻页都不能触发 set。 */
  @Test
  void menuGroupsInstalledStylesAndLimitsEachRow() throws IOException {
    Path folder = Files.createDirectories(dir.resolve("style"));
    try (var retro = getClass().getClassLoader().getResourceAsStream("pids/style/retro.zip")) {
      Files.copy(retro, folder.resolve("retro.zip"));
    }
    layouts.reload();
    var menu = menu();
    var screen = screen(1, 3, "commuter--platform-1x3-a-right");
    String browse = "/fta pids menu " + screen.id() + " ";
    String set = "/fta pids set " + screen.id() + " layout ";
    var rows = menu.layoutRows(layouts, screen, false, "/fta pids", Optional.empty(), 1);
    assertEquals(2, rows.size());
    assertEquals(
        List.of(browse + "classic", browse + "commuter", browse + "metro", browse + "retro"),
        clicks(rows.get(0)));
    assertEquals(4, clicks(rows.get(1)).size());
    assertTrue(clicks(rows.get(1)).contains(set + screen.layoutId()));
    String variants = PlainTextComponentSerializer.plainText().serialize(rows.get(1));
    assertTrue(variants.contains("[站台号右]"));
    assertFalse(variants.contains("Commuter"));
    var metro = menu.layoutRows(layouts, screen, false, "/fta pids", Optional.of("metro"), 1);
    assertEquals(2, clicks(metro.get(1)).size());
    assertTrue(clicks(metro.get(1)).stream().allMatch(c -> c.startsWith(set + "metro--")));
    assertEquals(
        rows, menu.layoutRows(layouts, screen, false, "/fta pids", Optional.of("gone"), 3));
    for (int i = 1; i <= 5; i++) {
      try (var source =
          getClass().getClassLoader().getResourceAsStream("pids/layouts/platform-1x3.yml")) {
        Files.copy(source, dir.resolve("demo-" + i + ".yml"));
      }
    }
    layouts.reload();
    var first = menu.layoutRows(layouts, screen, false, "/fta pids", Optional.empty(), 1);
    assertTrue(clicks(first.get(0)).contains(browse + "_yaml"));
    var custom = menu.layoutRows(layouts, screen, false, "/fta pids", Optional.of("_yaml"), 1);
    assertTrue(clicks(custom.get(1)).contains(browse + "_yaml 2"));
    var last = menu.layoutRows(layouts, screen, false, "/fta pids", Optional.of("_yaml"), 99);
    assertEquals(2, clicks(last.get(1)).size());
    assertTrue(clicks(last.get(1)).contains(browse + "_yaml 1"));
  }

  /** 切换样式时组合翻页候选与布局保持在同一组，且不会混入信号楼工作台。 */
  @Test
  void menuPreservesRotationAndConsoleScope() {
    var menu = menu();
    var board = screen(3, 5, "station-3x5", "metro--status-3x5");
    var rows = menu.layoutRows(layouts, board, false, "/fta pids", Optional.of("metro"), 1);
    assertEquals(3, rows.size());
    assertTrue(
        clicks(rows.get(2)).contains("/fta pids set " + board.id() + " page metro--status-3x5"));
    assertTrue(
        PlainTextComponentSerializer.plainText().serialize(rows.get(2)).contains("[1·线路状况]"));
    var box = screen(3, 5, "signalbox-3x5");
    var console = menu.layoutRows(layouts, box, true, "/fta signal console", Optional.empty(), 1);
    assertEquals(1, console.size());
    assertEquals(
        List.of("/fta signal console set " + box.id() + " layout signalbox-3x5"),
        clicks(console.getFirst()));
  }

  /** 组合翻页中的轮播按钮用短代码区分运营商，实际发往屏幕对应的 rotate 命令。 */
  @Test
  void hubRotationButtonsUseOperatorCodes() {
    var service = mock(PidsService.class);
    var directory = mock(ApiPidsDirectory.class);
    when(service.directory()).thenReturn(directory);
    var board = screen(3, 5, "station-3x5", "status-3x5").withStationGroup(true, Instant.EPOCH);
    when(service.hasLineStatus(board)).thenReturn(true);
    when(service.rotationChoices(board)).thenReturn(List.of("SURC", "31"));
    when(directory.operatorName("31"))
        .thenReturn(Optional.of(new PidsView.Names("北陆快速交通发展", "31")));
    String set = "/fta pids set " + board.id() + " ";
    var row = menu().rotationRow(service, board, set).orElseThrow();
    assertEquals(List.of(set + "rotate SURC", set + "rotate 31"), clicks(row));
    assertTrue(PlainTextComponentSerializer.plainText().serialize(row).contains("[SURC] [31]"));
  }

  /** 两场同号按钮发往不同成员站。公司名放入悬停提示，菜单窄时保留场区和股道。 */
  @Test
  void menuSeparatesPlatformsByArea() {
    var service = mock(PidsService.class);
    var directory = mock(ApiPidsDirectory.class);
    when(service.directory()).thenReturn(directory);
    var other = new PidsStationKey("SURN", "DPB");
    String fullName = "北城城际铁路客运股份有限公司";
    var group =
        new PidsDirectory.StationGroup(
            new PidsView.Names("深湾", "Deep Bay"),
            List.of(HHU, other),
            java.util.Map.of("SURN", new PidsDirectory.CompanyLabel(fullName, "NC Rail")),
            java.util.Map.of(HHU, new PidsView.PlatformBadge("中", 0x007e83)));
    var screen =
        screen(3, 5, "station-3x5")
            .withStationGroup(true, Instant.EPOCH)
            .withBinding(
                Optional.of(HHU), Set.of("SURC:HHU:3", "SURN:DPB:1"), Set.of(), Instant.EPOCH);
    when(service.stationGroupOf(screen)).thenReturn(Optional.of(group));
    when(service.groupPlatforms(screen, group))
        .thenReturn(
            List.of(
                new PidsPlatformNode(HHU, "3"),
                new PidsPlatformNode(other, "1"),
                new PidsPlatformNode(other, "3")));
    String set = "/fta pids set " + screen.id() + " ";
    var rows = menu().platformRows(service, screen, set);
    assertEquals(List.of(set + "platform all"), clicks(rows.getFirst()));
    assertEquals(List.of(set + "platform SURC:HHU:3"), clicks(rows.get(1)));
    assertEquals(
        List.of(set + "platform SURN:DPB:1", set + "platform SURN:DPB:3"), clicks(rows.get(2)));
    assertEquals(
        "[中] SURC [3]", PlainTextComponentSerializer.plainText().serialize(rows.get(1)).trim());
    assertEquals(
        "SURN [1] [3]", PlainTextComponentSerializer.plainText().serialize(rows.get(2)).trim());
    assertTrue(rows.get(2).hoverEvent().value().toString().contains(fullName));
  }

  /** 读取实际语言包的短标签，省去聊天前缀与装饰。 */
  private static PidsStickMenu menu() {
    var locale = mock(LocaleManager.class);
    var language = SignalboxFixtures.language("zh_CN");
    when(locale.text(anyString())).thenAnswer(i -> language.apply(i.getArgument(0, String.class)));
    when(locale.component(anyString()))
        .thenAnswer(i -> Component.text(language.apply(i.getArgument(0, String.class))));
    return new PidsStickMenu(locale);
  }

  /** 按聊天框显示顺序收集按钮命令。 */
  private static List<String> clicks(Component row) {
    var commands = new ArrayList<String>();
    for (var child : row.iterable(ComponentIteratorType.DEPTH_FIRST)) {
      var event = child.clickEvent();
      if (event != null) {
        assertEquals(ClickEvent.Action.RUN_COMMAND, event.action());
        commands.add(assertInstanceOf(ClickEvent.Payload.Text.class, event.payload()).value());
      }
    }
    return commands;
  }

  @Test
  void onlyLayoutsWithoutAPlatformWidgetCombine() {
    assertTrue(PidsScreenPages.combinable(layout("station-3x5")));
    assertTrue(PidsScreenPages.combinable(layout("status-3x5")));
    assertFalse(PidsScreenPages.combinable(layout("platform-1x3")), "站台屏有自己的轮播");
    assertFalse(PidsScreenPages.combinable(layout("platform-group-1x4")));
    assertFalse(PidsScreenPages.combinable(layout("platform-2x1")), "停站屏也有自己的轮播");
    assertFalse(PidsScreenPages.combinable(layout("yard-3x5")), "站场图要一直看着，不组合翻页");
  }

  @Test
  void resolvedPagesSkipMissingMismatchedAndRepeatedLayouts() {
    assertEquals(
        List.of("station-3x5", "status-3x5"),
        ids(
            PidsScreenPages.resolve(
                screen(3, 5, "station-3x5", "gone", "platform-1x3", "status-3x5"), layouts)));
    assertEquals(
        List.of("station-3x5", "status-3x5"),
        ids(
            PidsScreenPages.resolve(
                screen(3, 5, "gone-3x5", "station-3x5", "status-3x5"), layouts)),
        "主布局退回内置车站统屏后，翻页里同一个布局不再重复");
    assertEquals(
        List.of("platform-1x3"),
        ids(PidsScreenPages.resolve(screen(1, 3, "platform-1x3", "platform-group-1x3"), layouts)),
        "主布局不能组合时只显示主布局");
    assertTrue(PidsScreenPages.resolve(screen(2, 2, "gone"), layouts).isEmpty(), "没有同尺寸布局");
  }

  @Test
  void togglingAddsAtTheEndAndRemovesAgain() {
    PidsScreenPages.Edit added =
        PidsScreenPages.togglePage(screen(3, 5, "station-3x5"), "status-3x5", layouts);
    assertEquals(Outcome.OK, added.outcome());
    assertEquals(List.of("station-3x5", "status-3x5"), added.layoutIds());

    PidsScreenPages.Edit removed =
        PidsScreenPages.togglePage(screen(3, 5, added.layoutIds()), "status-3x5", layouts);
    assertEquals(List.of("station-3x5"), removed.layoutIds());

    assertEquals(
        List.of("station-3x5"),
        PidsScreenPages.togglePage(screen(3, 5, "station-3x5", "gone"), "gone", layouts)
            .layoutIds(),
        "已删掉的布局也能从翻页里去掉");
  }

  @Test
  void togglingRefusesThePrimaryOtherSizesAndCarouselLayouts() {
    PidsScreen board = screen(3, 5, "station-3x5");
    assertEquals(
        Outcome.PRIMARY, PidsScreenPages.togglePage(board, "station-3x5", layouts).outcome());
    assertEquals(
        Outcome.PRIMARY,
        PidsScreenPages.togglePage(screen(3, 5, "gone-3x5"), "station-3x5", layouts).outcome(),
        "按实际显示的主布局认");
    assertEquals(
        Outcome.UNKNOWN_LAYOUT,
        PidsScreenPages.togglePage(board, "platform-1x3", layouts).outcome());
    assertEquals(
        Outcome.UNKNOWN_LAYOUT, PidsScreenPages.togglePage(board, "nope", layouts).outcome());
    PidsScreenPages.Edit refused =
        PidsScreenPages.togglePage(screen(1, 3, "platform-1x3"), "platform-group-1x3", layouts);
    assertEquals(Outcome.PRIMARY_NOT_COMBINABLE, refused.outcome(), "主布局有自己的轮播");
    assertEquals(List.of("platform-1x3"), refused.layoutIds(), "不成功时不变");
    assertEquals(
        Outcome.NOT_COMBINABLE,
        PidsScreenPages.togglePage(board, "platform-wide", layouts).outcome(),
        "点的布局有自己的轮播");
  }

  @Test
  void screensWithoutAStationGetNoDeparturePages() {
    PidsScreen status = operatorOnly("status-3x5");

    PidsScreenPages.Edit refused = PidsScreenPages.togglePage(status, "station-3x5", layouts);
    assertEquals(Outcome.NEED_STATION, refused.outcome());
    assertEquals(List.of("status-3x5"), refused.layoutIds(), "不成功时不变");
    assertEquals(
        List.of("commuter--status-3x5", "metro--status-3x5"),
        ids(PidsScreenPages.candidates(status, layouts)),
        "只绑运营商时允许组合另一套状态屏，不能加车站出发表");
    assertEquals(
        List.of("status-3x5"),
        ids(PidsScreenPages.resolve(operatorOnly("status-3x5", "station-3x5"), layouts)),
        "已存着的到发翻页显示时跳过");
    assertEquals(
        List.of("status-3x5", "station-3x5"),
        PidsScreenPages.togglePage(screen(3, 5, "status-3x5"), "station-3x5", layouts).layoutIds(),
        "绑了车站就能加");
  }

  @Test
  void choosingAPrimaryKeepsTheOtherPages() {
    PidsScreen combined = screen(3, 5, "station-3x5", "status-3x5");

    assertEquals(
        List.of("station-3x5", "status-3x5"),
        PidsScreenPages.withPrimary(combined, layout("station-3x5"), layouts),
        "再点一次主布局不丢翻页");
    assertEquals(
        List.of("board-b", "status-3x5"),
        PidsScreenPages.withPrimary(combined, layout("board-b"), layouts));
    assertEquals(
        List.of("status-3x5"),
        PidsScreenPages.withPrimary(combined, layout("status-3x5"), layouts),
        "翻页里的布局改成主布局后不再重复");
    assertEquals(
        List.of("platform-1x3"),
        PidsScreenPages.withPrimary(
            screen(1, 3, "platform-group-1x3"), layout("platform-1x3"), layouts));
  }

  @Test
  void candidatesAreTheOtherCombinableLayoutsOfTheSameSize() {
    assertEquals(
        List.of(
            "status-3x5",
            "commuter--station-3x5",
            "commuter--status-3x5",
            "metro--station-3x5",
            "metro--status-3x5",
            "board-b"),
        ids(PidsScreenPages.candidates(screen(3, 5, "station-3x5"), layouts)));
    assertTrue(PidsScreenPages.candidates(screen(1, 3, "platform-1x3"), layouts).isEmpty());
  }

  @Test
  void eachLayoutShowsOncePerRoundFollowingTheClock() {
    List<Integer> seconds = List.of(30, 15);
    long base = Instant.parse("2026-10-05T12:00:00Z").getEpochSecond();
    long shifted = base + PidsCarousel.offset(HHU, 45);
    long start = base - Math.floorMod(shifted, 45);
    long round = Math.floorDiv(shifted, 45);

    assertEquals(new Turn(0, round), turn(seconds, start));
    assertEquals(new Turn(0, round), turn(seconds, start + 29));
    assertEquals(new Turn(1, round), turn(seconds, start + 30));
    assertEquals(new Turn(1, round), turn(seconds, start + 44));
    assertEquals(new Turn(0, round + 1), turn(seconds, start + 45), "一轮 30 + 15 秒");
    assertEquals(
        new Turn(0, Math.floorDiv(start + 20 + PidsCarousel.offset(HHU, 15), 15)),
        PidsScreenPages.turn(List.of(15), HHU.toString(), at(start + 20)),
        "只有一个布局时每 15 秒一轮");
  }

  private static Turn turn(List<Integer> seconds, long epochSecond) {
    return PidsScreenPages.turn(seconds, HHU.toString(), at(epochSecond));
  }

  private static Instant at(long epochSecond) {
    return Instant.ofEpochSecond(epochSecond);
  }

  private PidsLayout layout(String id) {
    return layouts.find(id).orElseThrow();
  }

  private static List<String> ids(List<PidsLayout> pages) {
    return pages.stream().map(PidsLayout::id).toList();
  }

  /** 只绑运营商、不绑车站的 3×5 屏幕。 */
  private static PidsScreen operatorOnly(String... layoutIds) {
    Instant now = Instant.EPOCH;
    return new PidsScreen(
        UUID.randomUUID(),
        UUID.randomUUID(),
        new PidsScreen.Position(0, 64, 0),
        PidsFacing.SOUTH,
        3,
        5,
        List.of(layoutIds),
        Optional.empty(),
        Optional.of(HHU.operatorCode()),
        Set.of(),
        Set.of(),
        PidsScreen.Appearance.AUTO,
        PidsScreen.Mode.LIVE,
        now,
        now);
  }

  private static PidsScreen screen(int rows, int cols, String... layoutIds) {
    return screen(rows, cols, List.of(layoutIds));
  }

  private static PidsScreen screen(int rows, int cols, List<String> layoutIds) {
    Instant now = Instant.EPOCH;
    return new PidsScreen(
        UUID.randomUUID(),
        UUID.randomUUID(),
        new PidsScreen.Position(0, 64, 0),
        PidsFacing.SOUTH,
        rows,
        cols,
        layoutIds,
        Optional.of(HHU),
        Optional.empty(),
        Set.of(),
        Set.of(),
        PidsScreen.Appearance.AUTO,
        PidsScreen.Mode.LIVE,
        now,
        now);
  }
}
