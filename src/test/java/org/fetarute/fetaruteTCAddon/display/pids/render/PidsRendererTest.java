package org.fetarute.fetaruteTCAddon.display.pids.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Rectangle;
import java.awt.font.FontRenderContext;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Logger;
import javax.imageio.ImageIO;
import org.fetarute.fetaruteTCAddon.display.pids.PidsGlyphForm;
import org.fetarute.fetaruteTCAddon.display.pids.PidsPlatformSelection;
import org.fetarute.fetaruteTCAddon.display.pids.PidsSettings;
import org.fetarute.fetaruteTCAddon.display.pids.campaign.PidsCampaignArt;
import org.fetarute.fetaruteTCAddon.display.pids.campaign.anniversary.AnniversaryCampaign;
import org.fetarute.fetaruteTCAddon.display.pids.fixtures.PidsFixtures;
import org.fetarute.fetaruteTCAddon.display.pids.fixtures.SignalboxFixtures;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsElement;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayout;
import org.fetarute.fetaruteTCAddon.display.pids.layout.PidsLayoutRegistry;
import org.fetarute.fetaruteTCAddon.display.pids.map.PidsMapPalette;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsBulletinView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsCampaignView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsDivisionView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsFollowingView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsLineStatusView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsNotice;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsNoticeView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsStopListView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsTestCard;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsVacancyView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Arrival;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.ArrivalMode;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Badge;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Destination;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Label;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Names;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.PlatformCell;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Tone;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsVocabulary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 渲染器：同样的输入得到同样的像素；按布局坐标检查几处关键像素。
 *
 * <p>坐标取自内置布局 platform-1x3：到发表左缘 66、首行 4–56、到站列 256–376、色带 120–128。
 */
class PidsRendererTest {

  private static final int WS = 0x70DEEE;
  private static final PidsView.Labels LABELS =
      new PidsView.Labels(
          new Names("站台", "Platform"),
          new Names("分", "min"),
          new Names("暂无后续列车", "No further trains"),
          new Names("线路", "Line"),
          new Names("终点", "Destination"),
          new Names("站台", "Platform"),
          new Names("到站", "Arrival"));

  private final PidsRenderer renderer = new PidsRenderer(PidsFonts.builtIn(PidsGlyphForm.ZH_HANS));

  /** XML 文本框的最后一行应留住下伸部，同时不能把墨迹画进相邻行。 */
  @Test
  void xmlTextKeepsDescendersInsideTheBox() {
    var fonts = PidsFonts.builtIn(PidsGlyphForm.ZH_HANS);
    var context = new FontRenderContext(null, false, false);
    for (int size : List.of(10, 12, 20, 24)) {
      for (String value :
          List.of("Neo Fueya - Hor Huu", "The Port City", "gjpqy", "Passing", "大港城y", "站台")) {
        var font = fonts.fontFor(value, size);
        var ink = font.createGlyphVector(context, value).getPixelBounds(context, 0, 0);
        var label = PidsElement.compile(value, PidsElement.Align.LEFT, false);
        var layout =
            new PidsLayout(
                "test",
                "test",
                1,
                3,
                0,
                List.of(
                    new PidsElement(
                        0,
                        4,
                        384,
                        size,
                        -1,
                        PidsElement.Condition.ALWAYS,
                        "text",
                        Optional.of(label),
                        false,
                        PidsElement.Content.BASIC)));
        var view = platformView(PidsTheme.DARK, List.of());
        var frame = renderer.render(layout, view);
        int first = frame.getHeight(), last = -1;
        for (int y = 0; y < frame.getHeight(); y++) {
          if (countColor(frame, 0, y, 384, 1, PidsTheme.DARK.text()) > 0) {
            assertTrue(y >= 4 && y < 4 + size, value);
            first = Math.min(first, y);
            last = y;
          }
        }
        assertEquals(ink.height, last - first + 1, value + " " + size + "px");
      }
    }
  }

  /** 对比旧布局与 ZIP 在日夜两种外观下的每个像素，输出实际地图颜色供制作人核对。 */
  @Test
  void classicPixelPreview(@TempDir Path dir) throws Exception {
    var registry =
        new PidsLayoutRegistry(
            dir.resolve("layouts"),
            getClass().getClassLoader()::getResourceAsStream,
            Logger.getAnonymousLogger());
    registry.reload();
    var palette = PidsMapPalette.minecraft();
    var output = Files.createDirectories(Path.of("build/reports/pids"));
    var maintenance =
        new PidsView.Row(
            new Badge("A1", Optional.of("工程"), 0xFAEE4D, false),
            new Destination(new Names("工程车", "Maintenance"), Tone.AMBER, false),
            new PlatformCell("1", false),
            new Arrival(
                ArrivalMode.COUNTDOWN,
                7,
                Tone.NORMAL,
                Optional.of(Label.of(new Names("通过", "Passing"), Tone.NORMAL))));
    var express =
        new PidsView.Row(
            new Badge("A1", Optional.of("特急"), 0x365172, false),
            new Destination(new Names("海风 03", "Umikaze 03"), Tone.NORMAL, false),
            new PlatformCell("1", false),
            new Arrival(
                ArrivalMode.COUNTDOWN,
                12,
                Tone.NORMAL,
                Optional.of(Label.of(new Names("晚点", "Delayed"), Tone.AMBER))));
    var rows = List.of(countdown(), maintenance, express);
    for (String id : PidsLayoutRegistry.BUILT_IN) {
      var layout = registry.find(id).orElseThrow();
      assertEquals(1, layout.dotPitch());
      assertEquals(layout.height(), layout.canvasHeight());
      assertEquals(layout.width(), layout.canvasWidth());
      for (boolean dark : List.of(true, false)) {
        var legacy =
            classicFrame(
                PidsFixtures.builtInLayout(id), dark ? PidsTheme.DARK : PidsTheme.LIGHT, rows);
        var current = classicFrame(layout, registry.theme(layout, dark), rows);
        assertArrayEquals(pixels(legacy), pixels(current), id);
        writePreview(current, palette, output.resolve(id + (dark ? "-dark" : "-light") + ".png"));
      }
    }
  }

  private static void writePreview(BufferedImage current, PidsMapPalette palette, Path path)
      throws Exception {
    int[] rgb = pixels(current);
    for (int i = 0; i < rgb.length; i++) {
      rgb[i] = 0xff000000 | palette.rgb(palette.code(rgb[i] & 0xffffff));
    }
    current.setRGB(0, 0, current.getWidth(), current.getHeight(), rgb, 0, current.getWidth());
    ImageIO.write(current, "png", path.toFile());
  }

  /** 横屏六类副页与竖屏四类副页在两套色板下均应与无模板时逐像素相同。 */
  @Test
  void classicSlidePreview(@TempDir Path dir) throws Exception {
    var registry =
        new PidsLayoutRegistry(
            dir.resolve("layouts"),
            getClass().getClassLoader()::getResourceAsStream,
            Logger.getAnonymousLogger());
    registry.reload();
    var output = Files.createDirectories(Path.of("build/reports/pids/slides"));
    var vocabulary = new PidsVocabulary(SignalboxFixtures.language("zh_CN"));
    for (String id : List.of("platform-1x3", "platform-2x1")) {
      var layout = registry.find(id).orElseThrow();
      for (boolean dark : List.of(true, false)) {
        var theme = registry.theme(layout, dark);
        var before = slideFrames(PidsFixtures.builtInLayout(id), theme, vocabulary);
        var after = slideFrames(layout, theme, vocabulary);
        for (var frame : after.entrySet()) {
          assertArrayEquals(
              pixels(before.get(frame.getKey())), pixels(frame.getValue()), id + frame.getKey());
          writePreview(
              frame.getValue(),
              PidsMapPalette.minecraft(),
              output.resolve(id + "-" + frame.getKey() + (dark ? "-dark" : "-light") + ".png"));
        }
      }
    }
  }

  /** 直接安装外部 Retro 包，检查线路、终点、分行说明等原生组件与自定义图元共用同一张灯阵。 */
  @Test
  void retroLightsStayOnOneGrid(@TempDir Path dir) throws Exception {
    var registry =
        new PidsLayoutRegistry(
            dir, getClass().getClassLoader()::getResourceAsStream, Logger.getAnonymousLogger());
    var style = Files.createDirectories(dir.resolve("style"));
    try (var in = getClass().getResourceAsStream("/pids/style/retro.zip")) {
      Files.copy(java.util.Objects.requireNonNull(in), style.resolve("retro.zip"));
    }
    registry.reload();
    var v = new PidsVocabulary(SignalboxFixtures.language("zh_CN"));
    for (String id : List.of("retro--platform-1x3", "retro--platform-1x4")) {
      var layout = registry.find(id).orElseThrow();
      assertEquals(2, layout.dotPitch());
      assertEquals(64, layout.canvasHeight());
      assertEquals(64 * layout.tileCols(), layout.canvasWidth());
      for (boolean dark : List.of(true, false)) {
        var theme = registry.theme(layout, dark);
        var frames = slideFrames(layout, theme, v);
        frames.put("main", renderer.render(layout, platformView(theme, List.of(countdown()))));
        frames.put(
            "maintenance",
            renderer.renderMaintenance(
                layout,
                List.of(
                    new Names("工程车", "Maintenance"),
                    new Names("禁止乘坐", "Do not board"),
                    new Names("即将通过", "Stand back")),
                theme));
        for (var frame : frames.entrySet()) {
          var image = frame.getValue();
          assertEquals(layout.width(), image.getWidth());
          assertEquals(layout.height(), image.getHeight());
          int off = image.getRGB(1, 1);
          assertEquals(theme.background(), off & 0xffffff, frame.getKey());
          int lit = 0;
          for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
              if (image.getRGB(x, y) != off) {
                assertEquals(0, (x | y) & 1, frame.getKey());
                lit++;
              }
            }
          }
          assertTrue(lit > 100, frame.getKey());
        }
        var home = frames.get("main");
        // 箭头尖端与分隔线都是单格图元，不能因行列奇偶被吞掉。
        assertEquals(theme.green(), home.getRGB(12, 32) & 0xffffff);
        for (int x = 0; x < layout.width(); x += 2) {
          assertEquals(theme.outline(), home.getRGB(x, 64) & 0xffffff);
        }
        var division = frames.get("division");
        assertTrue(countColor(division, 6, 0, 44, 42, theme.green()) > 30);
        assertTrue(countColor(division, 58, 0, 190, 42, theme.text()) > 100);
        // 右半为车头，英文应显示真实终点，不能把句末站名截掉。
        var target =
            renderer.renderDivision(
                layout,
                new PidsDivisionView(
                    theme,
                    new Badge("WS", Optional.of("快速"), WS, false),
                    new Names("海湾", "Bay"),
                    countdown().arrival(),
                    List.of(
                        new PidsDivisionView.Segment(4, new Names("大港城", "The Port City"), false),
                        new PidsDivisionView.Segment(4, new Names("松林", "Pines"), true)),
                    Optional.of(PidsVacancyView.Front.RIGHT),
                    v.vacancyLabels().minutes(),
                    List.of()));
        assertArrayEquals(
            pixels(target.getSubimage(0, 106, layout.width(), 22)),
            pixels(division.getSubimage(0, 106, layout.width(), 22)));
        assertTrue(
            countColor(division, layout.width() / 2, 106, layout.width() / 2, 22, theme.text())
                > 45);
      }
    }
  }

  /** 自定义样式允许奇数直径与非正方形区域，空心取消标记的笔画不能随实心圆偏移。 */
  @Test
  void roundBadgeUsesPaintedBounds(@TempDir Path dir) {
    var registry =
        new PidsLayoutRegistry(
            dir.resolve("layouts"),
            getClass().getClassLoader()::getResourceAsStream,
            Logger.getAnonymousLogger());
    registry.reload();
    var page = registry.find("metro--platform-1x3").orElseThrow();
    var theme = registry.theme(page, false);
    for (int size : List.of(23, 24, 35, 40, 60)) {
      var solid =
          renderer.paint(
              size + 8,
              size,
              theme,
              page.boldFrom(),
              painter -> painter.lineBadge(0, 0, size + 8, size, "WS", WS, false));
      assertRoundBadge(solid, 4, 0, size, WS);
      var ring =
          renderer.paint(
              size,
              size,
              theme,
              page.boldFrom(),
              painter -> painter.lineBadge(0, 0, size, size, "1", WS, true));
      // 只看内接正方形内的数字，避开同色的外圈。
      int inset = (size + 4) / 5;
      assertBadgeCentered(ring.getSubimage(inset, inset, size - 2 * inset, size - 2 * inset), WS);
    }
  }

  /** 同一组 MT、DS 到发数据还原连续换线。校验的是地图像素，避免测试只检查布局框。 */
  @Test
  void sharedPlatformPreviews(@TempDir Path dir) throws Exception {
    var registry =
        new PidsLayoutRegistry(
            dir.resolve("layouts"),
            getClass().getClassLoader()::getResourceAsStream,
            Logger.getAnonymousLogger());
    registry.reload();
    var output = Files.createDirectories(Path.of("build/reports/pids/shared"));
    var palette = PidsMapPalette.minecraft();
    var v = new PidsVocabulary(SignalboxFixtures.language("zh_CN"));
    var mt = new Badge("MT", Optional.of("各停"), 0xD920D9, false, 0xD920D9, "Local");
    var ds = new Badge("DS", Optional.of("各停"), 0xE87915, false, 0xE87915, "Local");
    var port = new Destination(new Names("大港城", "The Port City"), Tone.NORMAL, false);
    var bay = new Destination(new Names("五缘湾", "Wuu Yuen Bay"), Tone.NORMAL, false);
    var platform = new PlatformCell("2", false);
    var planned =
        new Arrival(
            ArrivalMode.COUNTDOWN, 6, Tone.MUTED, Optional.of(Label.of(v.planned(), Tone.MUTED)));
    var late =
        new Arrival(
            ArrivalMode.COUNTDOWN, 9, Tone.NORMAL, Optional.of(Label.of(v.late(3), Tone.AMBER)));
    var first = new PidsView.Row(mt, port, platform, planned, Optional.of("09:55"));
    var second = new PidsView.Row(ds, bay, platform, planned, Optional.of("09:58"));
    var third = new PidsView.Row(mt, port, platform, late, Optional.of("10:01"));
    for (boolean dark : List.of(false, true)) {
      String suffix = dark ? "-dark.png" : "-light.png";
      for (String id :
          List.of("platform-1x3", "platform-1x3-a", "platform-1x3-a-right", "platform-1x4")) {
        var page = registry.find("commuter--" + id).orElseThrow();
        var theme = registry.theme(page, dark);
        int start =
            switch (id) {
              case "platform-1x3-a-right" -> 12;
              case "platform-1x4" -> 300;
              default -> 222;
            };
        var mixed = renderer.render(page, platformView(theme, List.of(first, second, third)));
        var same = renderer.render(page, platformView(theme, List.of(first, first, third)));
        var lastOnly = renderer.render(page, platformView(theme, List.of(first, first, second)));
        for (int y : List.of(7, 71)) {
          int color = y == 7 ? ds.color() : mt.color();
          assertCommuterBadgeAndTime(mixed, start, y, color, theme.text());
          assertEquals(theme.background(), rgb(same, start, y));
          assertEquals(y == 7 ? mt.color() : ds.color(), rgb(lastOnly, start, y));
        }
        assertArrayEquals(
            pixels(same.getSubimage(start, 93, 150, 35)),
            pixels(mixed.getSubimage(start, 93, 150, 35)));
        writePreview(mixed, palette, output.resolve(page.id() + suffix));
        writePreview(same, palette, output.resolve(page.id() + "-same" + suffix));
      }
      var real = withArrival(second, Arrival.liveCountdown(3));
      var next =
          withArrival(first, new Arrival(ArrivalMode.COUNTDOWN, 6, Tone.MUTED, Optional.empty()));
      var later =
          withArrival(third, new Arrival(ArrivalMode.COUNTDOWN, 9, Tone.MUTED, Optional.empty()));
      for (String id : List.of("metro--platform-1x3", "metro--platform-1x4")) {
        var page = registry.find(id).orElseThrow();
        var theme = registry.theme(page, dark);
        var regular = renderer.render(page, platformView(theme, List.of(real, next, later)));
        assertTrue(countColor(regular, 250, 0, page.width() - 250, 76, theme.info()) > 0);
        assertEquals(0, countColor(regular, 250, 76, page.width() - 250, 52, theme.info()));
        assertRoundBadge(regular, 8, 8, 60, ds.color());
        assertRoundBadge(regular, 26, 77, 24, mt.color());
        assertRoundBadge(regular, 26, 103, 24, mt.color());
        var stop = withArrival(first, Arrival.lineHighlight(v.boarding(), mt.lineColor()));
        var boarding =
            renderer.render(
                page,
                platformView(theme, List.of(stop, withArrival(second, next.arrival()), later)));
        assertEquals(mt.lineColor(), rgb(boarding, 0, 0));
        assertEquals(mt.lineColor(), rgb(boarding, page.width() - 1, 75));
        assertEquals(0, countColor(boarding, 0, 0, page.width(), 76, theme.info()));
        assertEquals(page.width() - 13, inkRight(boarding, 12, 52, PidsTheme.textOn(mt.color())));
        writePreview(regular, palette, output.resolve(page.id() + suffix));
        writePreview(boarding, palette, output.resolve(page.id() + "-boarding" + suffix));
      }
      var station = registry.find("metro--station-3x5").orElseThrow();
      var ws = withArrival(countdown(), Arrival.liveCountdown(2));
      var end =
          new PidsView.Row(
              mt,
              new Destination(v.terminating(), Tone.NORMAL, false),
              platform,
              Arrival.liveCountdown(5),
              Optional.empty(),
              Optional.empty(),
              true);
      var names = Optional.of(new Names("新宙矢 · 壑湖", "Neo Fueya - Hor Huu"));
      var board =
          renderer.render(
              station,
              new PidsView(
                  registry.theme(station, dark),
                  "09:52",
                  List.of(),
                  names,
                  List.of(),
                  List.of(),
                  List.of(ws, real, end, next, withArrival(second, next.arrival()), later),
                  v.labels()));
      var heights = new java.util.HashSet<Integer>();
      int y = 87;
      for (int color : List.of(WS, ds.color(), mt.color())) {
        heights.add(assertRoundBadge(board, 19, y, 40, color).height);
        y += 50;
      }
      assertEquals(1, heights.size(), "同一列 WS、DS、MT 的字母笔画等高");
      // 车站统屏每行的分隔线与底线都应触及两侧边缘，文字和线路标仍留在原来的列内。
      for (int row = 0; row < 6; row++) {
        assertEquals(
            board.getWidth(),
            countColor(
                board,
                0,
                131 + row * 50,
                board.getWidth(),
                1,
                registry.theme(station, dark).outline()));
      }
      writePreview(board, palette, output.resolve(station.id() + suffix));
      var commuter = registry.find("commuter--station-3x5").orElseThrow();
      var theme = registry.theme(commuter, dark);
      var trip =
          new PidsView.Row(
              mt, end.destination(), platform, late, Optional.empty(), Optional.empty(), true);
      var departures =
          renderer.render(
              commuter,
              new PidsView(
                  theme,
                  "09:52",
                  List.of(),
                  names,
                  List.of(),
                  List.of(),
                  List.of(first, second, end, trip, third),
                  v.labels()));
      var dash = departures.getSubimage(14, 182, 80, 50);
      assertTrue(colorBounds(dash, theme.text()).height < 6, "终到行只画横线");
      assertArrayEquals(pixels(dash), pixels(departures.getSubimage(14, 232, 80, 50)));
      writePreview(departures, palette, output.resolve(commuter.id() + suffix));
    }
  }

  /** 用实际样式检查空屏和只有一个空位时的叫车提示。已有班次与对侧站台应逐像素保持不变。 */
  @Test
  void compactCallHints(@TempDir Path dir) throws Exception {
    var registry =
        new PidsLayoutRegistry(
            dir, getClass().getClassLoader()::getResourceAsStream, Logger.getAnonymousLogger());
    registry.reload();
    var output = Files.createDirectories(Path.of("build/reports/pids/calls"));
    var palette = PidsMapPalette.minecraft();
    var v = new PidsVocabulary(SignalboxFixtures.language("zh_CN"));
    for (var page : registry.all()) {
      if (page.tileRows() != 1
          || !(page.id().startsWith("commuter--") || page.id().startsWith("metro--"))) {
        continue;
      }
      var theme = registry.theme(page, true);
      for (int count : List.of(0, page.island() ? 1 : 2)) {
        var trains = java.util.Collections.nCopies(count, countdown());
        var plain =
            new PidsView(
                theme,
                "07:41",
                List.of("1"),
                Optional.empty(),
                List.of(),
                List.of(WS),
                trains,
                v.labels());
        var hint =
            new PidsView(
                theme,
                plain.clock(),
                plain.platforms(),
                plain.station(),
                plain.lines(),
                plain.bandColors(),
                trains,
                v.labels(),
                plain.emptyMessages(),
                1,
                1,
                Optional.of(v.callHint()));
        BufferedImage before;
        BufferedImage after;
        if (page.island()) {
          var painter = new PidsCommuterPainter(renderer, page, v.labels());
          var other = new PidsCommuterPainter.Side(plain, List.of());
          before = painter.island(theme, List.of(other, other));
          after =
              painter.island(theme, List.of(new PidsCommuterPainter.Side(hint, List.of()), other));
          int half = page.width() / 2;
          assertArrayEquals(
              before.getRGB(half, 0, half, 128, null, 0, half),
              after.getRGB(half, 0, half, 128, null, 0, half));
        } else {
          before = renderer.render(page, plain);
          after = renderer.render(page, hint);
        }
        assertFalse(Arrays.equals(pixels(before), pixels(after)), page.id());
        int width = page.width();
        int height = page.island() ? 88 : page.compact() ? 64 : 102;
        if (count > 0) {
          assertArrayEquals(
              before.getRGB(0, 0, width, height, null, 0, width),
              after.getRGB(0, 0, width, height, null, 0, width));
        }
        writePreview(after, palette, output.resolve(page.id() + "-" + count + ".png"));
      }
    }
  }

  /** 后续班次的英文终点保留长站名空间，倒计时和状态格保持原宽。 */
  @Test
  void metroSecondaryNamesHaveRoomForLongerWords(@TempDir Path dir) throws Exception {
    var registry =
        new PidsLayoutRegistry(
            dir, getClass().getClassLoader()::getResourceAsStream, Logger.getAnonymousLogger());
    registry.reload();
    var output = Files.createDirectories(Path.of("build/reports/pids/metro"));
    for (String id : List.of("metro--platform-1x3", "metro--platform-1x4")) {
      var page = registry.find(id).orElseThrow();
      var theme = registry.theme(page, true);
      var row = countdown();
      var station = page.tileCols() == 3 ? "Central Harbour" : "International Airport Terminal";
      var next =
          new PidsView.Row(
              row.badge(),
              new Destination(new Names("机场总站", station), Tone.NORMAL, false),
              row.platform(),
              Arrival.liveCountdown(13));
      var image = renderer.render(page, platformView(theme, List.of(next, next)));
      var english =
          page.widgets().stream()
              .filter(PidsElement.class::isInstance)
              .map(PidsElement.class::cast)
              .filter(element -> element.index() == 1 && element.text().isPresent())
              .filter(
                  element ->
                      element.text().get().parts().stream()
                          .anyMatch(part -> part.value().equals("train.destination.secondary")))
              .findFirst()
              .orElseThrow();
      assertTrue(english.x() + english.width() <= page.width() - 120);
      var fonts = PidsFonts.builtIn(PidsGlyphForm.ZH_HANS);
      assertTrue(english.width() >= fonts.width(fonts.fontFor(station, 12), station));
      writePreview(image, PidsMapPalette.minecraft(), output.resolve(id + "-english.png"));
    }
  }

  /** 用实际 ZIP 和调色板检验地铁屏。表定时间不能替换倒计时，进站后分钟和单位必须同时消失。 */
  @Test
  void metroPreview(@TempDir Path dir) throws Exception {
    var registry =
        new PidsLayoutRegistry(
            dir.resolve("layouts"),
            getClass().getClassLoader()::getResourceAsStream,
            Logger.getAnonymousLogger());
    registry.reload();
    var output = Files.createDirectories(Path.of("build/reports/pids/metro"));
    var palette = PidsMapPalette.minecraft();
    var v = new PidsVocabulary(SignalboxFixtures.language("zh_CN"));
    var lead =
        new PidsView.Row(
            new Badge("WS", Optional.of("快速"), WS, false, WS, "Rapid"),
            new Destination(new Names("大港城", "The Port City"), Tone.NORMAL, false),
            new PlatformCell("3", false),
            Arrival.liveCountdown(2),
            Optional.of("07:59"),
            Optional.of(new Names("经由 海湾", "via Bay")));
    var next =
        new PidsView.Row(
            new Badge("WS", Optional.of("各停"), WS, false, WS, "Local"),
            countdown().destination(),
            lead.platform(),
            Arrival.liveCountdown(5));
    var last =
        new PidsView.Row(
            new Badge("A12", Optional.of("特快"), 0xD87F33, false, 0xD87F33, "Express"),
            new Destination(new Names("北松林", "North Pine"), Tone.NORMAL, false),
            new PlatformCell("4", false),
            Arrival.liveCountdown(8));
    var arriving = withArrival(lead, Arrival.lineHighlight(v.arriving(), WS));
    var pages = registry.all().stream().filter(p -> p.id().startsWith("metro--")).toList();
    assertEquals(7, pages.size());
    for (var page : pages) {
      for (boolean dark : List.of(false, true)) {
        var theme = registry.theme(page, dark);
        String suffix = dark ? "-dark.png" : "-light.png";
        var board =
            new PidsView(
                theme,
                "07:41",
                List.of("3"),
                Optional.of(new Names("壑湖站", "Hor Huu")),
                List.of(),
                List.of(WS),
                List.of(lead, next, last),
                v.labels());
        assertTrue(theme.roundLineBadges());
        assertFalse(page.hasPlatformColumn());
        assertFalse(page.binds("platforms"));
        assertFalse(page.binds("train.type.primary"));
        assertFalse(page.binds("train.type.secondary"));
        assertFalse(page.binds("train.via.primary"));
        assertFalse(page.binds("train.via.secondary"));
        assertFalse(page.binds("train.type.secondary-or-via"));
        assertTrue(page.widgets().stream().noneMatch(PidsLayout.Platform.class::isInstance));
        BufferedImage frame;
        if (page.island()) {
          assertEquals(2, PidsPlatformSelection.limit(page).orElseThrow());
          var opposite =
              new PidsView(
                  theme,
                  "07:41",
                  List.of("4"),
                  board.station(),
                  List.of(),
                  List.of(last.badge().color()),
                  List.of(last, next),
                  v.labels());
          var painter = new PidsCommuterPainter(renderer, page, v.labels());
          var left = new PidsCommuterPainter.Side(board, List.of());
          var right = new PidsCommuterPainter.Side(opposite, List.of());
          frame = painter.island(theme, List.of(left, right));
          assertEquals(WS, rgb(frame, 26, 46));
          int diameter = page.tileCols() == 3 ? 36 : 42;
          assertRoundBadge(frame, 8, 61 - diameter / 2, diameter, WS);
          assertRoundBadge(frame, 8 + (diameter - 28) / 2, 94, 28, WS);
          int half = page.width() / 2;
          assertEquals(
              (page.width() - 192) * 32,
              countColor(frame, 96, 0, page.width() - 192, 32, theme.background()));
          var entering =
              new PidsView(
                  theme,
                  board.clock(),
                  board.platforms(),
                  board.station(),
                  List.of(),
                  List.of(WS),
                  List.of(arriving, next),
                  v.labels());
          var active =
              painter.island(
                  theme, List.of(new PidsCommuterPainter.Side(entering, List.of()), right));
          assertEquals(WS, rgb(active, half - 54, 41));
          assertEquals(WS, rgb(active, 0, 33));
          assertEquals(WS, rgb(active, half - 2, 87));
          assertEquals(PidsTheme.textOn(WS), rgb(active, 26, 46));
          assertArrayEquals(
              frame.getRGB(0, 0, half, 33, null, 0, half),
              active.getRGB(0, 0, half, 33, null, 0, half));
          assertArrayEquals(
              frame.getRGB(0, 88, half, 40, null, 0, half),
              active.getRGB(0, 88, half, 40, null, 0, half));
          assertArrayEquals(
              frame.getRGB(half, 0, half, 128, null, 0, half),
              active.getRGB(half, 0, half, 128, null, 0, half));
          assertTrue(countColor(active, half - 54, 41, 48, 40, PidsTheme.textOn(WS)) > 0);
          writePreview(active, palette, output.resolve(page.id() + "-arriving" + suffix));
          assertTrue(countColor(frame, half - 54, 41, 48, 40, theme.info()) > 0);
          // 长站名和两位数分钟各自缩排，计划班次只显示灰色分钟。
          var airport =
              new PidsView.Row(
                  lead.badge(),
                  new Destination(
                      new Names("大港城国际机场", "The Port City International Airport"),
                      Tone.NORMAL,
                      false),
                  lead.platform(),
                  Arrival.liveCountdown(12));
          var planned =
              withArrival(
                  next, new Arrival(ArrivalMode.COUNTDOWN, 18, Tone.MUTED, Optional.empty()));
          var future =
              new PidsView(
                  theme,
                  board.clock(),
                  board.platforms(),
                  board.station(),
                  List.of(),
                  List.of(WS),
                  List.of(airport, planned),
                  v.labels());
          var longFrame =
              painter.island(
                  theme, List.of(new PidsCommuterPainter.Side(future, List.of()), right));
          assertTrue(countColor(longFrame, half - 54, 41, 26, 40, theme.info()) > 0);
          assertTrue(countColor(longFrame, half - 44, 92, 16, 32, theme.muted()) > 0);
          writePreview(longFrame, palette, output.resolve(page.id() + "-long" + suffix));
          // 左右换向时站台号随股道交换。警示只替换班次区。
          var reversed = painter.island(theme, List.of(right, left));
          var warning =
              painter.island(
                  theme,
                  List.of(
                      new PidsCommuterPainter.Side(
                          board,
                          List.of(
                              v.noticeTitle(PidsNotice.PASSING), v.noticeBody(PidsNotice.PASSING))),
                      right));
          assertArrayEquals(
              frame.getRGB(half, 0, half, 128, null, 0, half),
              warning.getRGB(half, 0, half, 128, null, 0, half));
          for (int edge : List.of(0, page.width() - 40)) {
            int[] number = frame.getRGB(edge, 0, 40, 32, null, 0, 40);
            assertTrue(countColor(frame, edge, 0, 40, 32, theme.background()) > 0);
            assertArrayEquals(
                number, reversed.getRGB(page.width() - 40 - edge, 0, 40, 32, null, 0, 40));
            assertArrayEquals(number, warning.getRGB(edge, 0, 40, 32, null, 0, 40));
          }
        } else if (page.tileRows() == 1) {
          assertEquals(1, PidsPlatformSelection.limit(page).orElseThrow());
          assertEquals(3, page.rowCapacity());
          assertFalse(page.binds("train.departure"));
          frame = renderer.render(page, board);
          assertEquals(theme.background(), rgb(frame, 8, 8));
          assertEquals(WS, rgb(frame, 38, 10));
          assertEquals(theme.panel(), rgb(frame, 10, 77));
          assertEquals(WS, rgb(frame, 38, 80));
          assertRoundBadge(frame, 8, 8, 60, WS);
          assertRoundBadge(frame, 26, 77, 24, WS);
          assertRoundBadge(frame, 26, 103, 24, last.badge().color());
          assertTrue(countColor(frame, page.width() - 120, 0, 120, 49, theme.info()) > 0);
          var active =
              renderer.render(
                  page,
                  new PidsView(
                      theme,
                      board.clock(),
                      board.platforms(),
                      board.station(),
                      List.of(),
                      List.of(WS),
                      List.of(arriving, next, last),
                      v.labels()));
          assertEquals(WS, rgb(active, page.width() - 120, 10));
          assertEquals(WS, rgb(active, 0, 0));
          assertEquals(WS, rgb(active, page.width() - 1, 75));
          assertEquals(PidsTheme.textOn(WS), rgb(active, 38, 10));
          assertTrue(countColor(active, 78, 5, 180, 36, PidsTheme.textOn(WS)) > 0);
          assertEquals(theme.panel(), rgb(active, 0, 77));
          assertTrue(countColor(active, page.width() - 120, 10, 112, 56, PidsTheme.textOn(WS)) > 0);
          // 中英文按实际像素右缘与后续班次的分钟单位对齐。
          int start = page.width() - 120;
          int unitRight = inkRight(active.getSubimage(start, 77, 120, 24), 0, 24, theme.info());
          assertTrue(unitRight > 100);
          for (int top : List.of(17, 49)) {
            int h = top == 17 ? 30 : 10;
            int labelRight =
                inkRight(active.getSubimage(start, top, 120, h), 0, h, PidsTheme.textOn(WS));
            assertTrue(Math.abs(labelRight - unitRight) <= 1, labelRight + " / " + unitRight);
          }
          // 计划转实时后，只有角标和色调变化，三行分钟单位仍共用右缘。
          var scheduled =
              withArrival(
                  next, new Arrival(ArrivalMode.COUNTDOWN, 13, Tone.MUTED, Optional.empty()));
          var later =
              withArrival(
                  next, new Arrival(ArrivalMode.COUNTDOWN, 15, Tone.MUTED, Optional.empty()));
          var tail =
              withArrival(
                  next, new Arrival(ArrivalMode.COUNTDOWN, 21, Tone.MUTED, Optional.empty()));
          var timetable =
              renderer.render(page, platformView(theme, List.of(scheduled, later, tail)));
          var mixed =
              renderer.render(
                  page,
                  platformView(
                      theme, List.of(withArrival(next, Arrival.liveCountdown(13)), later, tail)));
          assertEquals(0, countColor(timetable, start, 0, 112, 76, theme.info()));
          assertEquals(0, countColor(mixed, start, 77, 112, 51, theme.info()));
          // 只在实时分钟左侧画波纹，计划班次的同一区域应完全留空。
          assertTrue(countColor(mixed, start, 0, 32, 76, theme.info()) > 0);
          assertEquals(0, countColor(timetable, start, 0, 32, 76, theme.muted()));
          assertEquals(
              unitRight, inkRight(mixed.getSubimage(start, 0, 120, 76), 0, 76, theme.info()));
          assertEquals(
              unitRight, inkRight(mixed.getSubimage(start, 77, 120, 51), 0, 51, theme.muted()));
          assertRealtimeCorner(timetable, mixed, start, theme);
          writePreview(timetable, palette, output.resolve(page.id() + "-planned" + suffix));
          writePreview(mixed, palette, output.resolve(page.id() + "-mixed" + suffix));
          // 深色线路在日间也要使用浅字，停靠行使用自己的线路色。
          int navy = 0x183060;
          var darkLine = withArrival(lead, Arrival.lineHighlight(v.arriving(), navy));
          var boarding =
              withArrival(next, Arrival.lineHighlight(v.boarding(), next.badge().lineColor()));
          var contrast = renderer.render(page, platformView(theme, List.of(darkLine, boarding)));
          assertEquals(navy, rgb(contrast, page.width() - 120, 10));
          assertEquals(navy, rgb(contrast, 0, 0));
          assertTrue(countColor(contrast, 78, 5, 180, 36, PidsTheme.PAPER) > 0);
          assertTrue(countColor(contrast, page.width() - 120, 10, 112, 56, PidsTheme.PAPER) > 0);
          assertEquals(WS, rgb(contrast, page.width() - 120, 77));
          assertEquals(WS, rgb(contrast, 0, 77));
          assertEquals(WS, rgb(contrast, page.width() - 1, 101));
          writePreview(active, palette, output.resolve(page.id() + "-arriving" + suffix));
          if (page.tileCols() == 3) {
            var slides = slideFrames(page, theme, v);
            assertEquals(6, slides.size());
            for (String slide : List.of("vacancy", "division")) {
              assertRoundBadge(slides.get(slide), 8, 4, 34, WS);
            }
            for (var entry : slides.entrySet()) {
              writePreview(entry.getValue(), palette, output.resolve(entry.getKey() + suffix));
            }
          }
        } else if (page.lineStatus().isPresent()) {
          frame =
              renderer.renderLineStatus(
                  page,
                  statusView(
                      theme,
                      false,
                      0,
                      1,
                      new PidsLineStatusView.Row(
                          new PidsView.LineChip("WS", WS, new Names("浦蓝线", "Pulan Line")),
                          new Names("运行正常", "Good service"),
                          PidsLineStatusView.Style.GOOD,
                          Optional.empty()),
                      new PidsLineStatusView.Row(
                          new PidsView.LineChip(
                              "NL", last.badge().color(), new Names("北松林线", "North Pine Line")),
                          new Names("延误", "Delayed"),
                          PidsLineStatusView.Style.AMBER,
                          Optional.of(new Names("约 2 分钟", "About 2 min")))));
          assertRoundBadge(frame, 18, 87, 40, WS);
        } else if (page.stopList().isPresent()) {
          assertEquals(1, PidsPlatformSelection.limit(page).orElseThrow());
          boolean showVia = page.stopList().orElseThrow().showVia();
          assertFalse(showVia);
          frame =
              renderer.renderStopList(
                  page, stopListView(theme, lead.arrival(), Optional.empty(), 6, showVia));
          assertRoundBadge(frame, 6, 2, 32, WS);
          var active =
              renderer.renderStopList(
                  page, stopListView(theme, arriving.arrival(), Optional.empty(), 6, showVia));
          assertEquals(WS, rgb(active, 0, 0));
          assertEquals(WS, rgb(active, 127, 35));
          writePreview(active, palette, output.resolve(page.id() + "-arriving" + suffix));
        } else {
          assertEquals(6, page.rowCapacity());
          assertTrue(page.pagination().isEmpty(), "Metro 车站屏常驻最近六班");
          frame = renderer.render(page, board);
          var active =
              renderer.render(
                  page,
                  new PidsView(
                      theme,
                      board.clock(),
                      board.platforms(),
                      board.station(),
                      List.of(),
                      List.of(WS),
                      List.of(lead, withArrival(next, arriving.arrival()), last),
                      v.labels()));
          assertArrayEquals(
              frame.getRGB(0, 0, 640, 132, null, 0, 640),
              active.getRGB(0, 0, 640, 132, null, 0, 640));
          assertRoundBadge(frame, 19, 87, 40, WS);
          assertEquals(
              inkRight(frame.getSubimage(520, 48, 120, 34), 0, 34, theme.text()),
              inkRight(frame.getSubimage(520, 82, 120, 50), 0, 50, theme.info()));
          assertEquals(WS, rgb(active, 0, 132));
          assertEquals(WS, rgb(active, 639, 180));
          assertEquals(theme.outline(), rgb(active, 639, 181));
          assertEquals(theme.background(), rgb(active, 0, 182));
          writePreview(active, palette, output.resolve(page.id() + "-arriving" + suffix));
        }
        writePreview(frame, palette, output.resolve(page.id() + suffix));
      }
    }
  }

  /** 同一班车昼夜切换时主区逐像素相同，后续两班独立布局，六类副页保留线路色。 */
  @Test
  void commuterPreview(@TempDir Path dir) throws Exception {
    var registry =
        new PidsLayoutRegistry(
            dir.resolve("layouts"),
            getClass().getClassLoader()::getResourceAsStream,
            Logger.getAnonymousLogger());
    registry.reload();
    var layout = registry.find("commuter--platform-1x3").orElseThrow();
    assertEquals(3, layout.rowCapacity());
    assertEquals(1, PidsPlatformSelection.limit(layout).orElseThrow());
    assertTrue(PidsPlatformSelection.hasCarousel(layout));
    var output = Files.createDirectories(Path.of("build/reports/pids/commuter"));
    var v = new PidsVocabulary(SignalboxFixtures.language("zh_CN"));
    var first =
        new PidsView.Row(
            new Badge("WS", Optional.of("快速"), WS, false, WS, "Rapid"),
            new Destination(new Names("大港城", "The Port City"), Tone.NORMAL, false),
            countdown().platform(),
            new Arrival(
                ArrivalMode.HIGHLIGHT,
                0,
                Tone.NORMAL,
                Optional.of(Label.of(v.boarding(), Tone.NORMAL))),
            Optional.of("07:43"));
    var second =
        new PidsView.Row(
            new Badge("WS", Optional.of("各停"), WS, false, WS, "Local"),
            new Destination(new Names("海湾", "Bay"), Tone.NORMAL, false),
            first.platform(),
            countdown().arrival(),
            Optional.of("07:52"));
    var third =
        new PidsView.Row(
            new Badge("WS", Optional.of("特急"), WS, false, WS, "Ltd. Express"),
            new Destination(
                new Names("北松林", "North Pine"),
                Tone.NORMAL,
                false,
                Optional.empty(),
                Optional.of(new Names("海风 01", "Umikaze 01"))),
            first.platform(),
            new Arrival(
                ArrivalMode.COUNTDOWN,
                12,
                Tone.NORMAL,
                Optional.of(Label.of(v.late(3), Tone.AMBER))),
            Optional.of("08:06"));
    var longName =
        new PidsView.Row(
            new Badge("SUR", Optional.of("特急"), 0x365172, false, 0x365172, "Ltd. Express"),
            new Destination(
                new Names("大港城国际机场第二航站楼", "The Port City International Airport Terminal Two"),
                Tone.NORMAL,
                false,
                Optional.empty(),
                third.destination().brand()),
            first.platform(),
            third.arrival(),
            third.departure());
    var palette = PidsMapPalette.minecraft();
    var dark = registry.theme(layout, true);
    var light = registry.theme(layout, false);
    for (boolean night : List.of(true, false)) {
      var theme = registry.theme(layout, night);
      String suffix = night ? "-dark.png" : "-light.png";
      var via =
          new PidsView.Row(
              first.badge(),
              first.destination(),
              new PlatformCell("3", false),
              first.arrival(),
              first.departure(),
              Optional.of(new Names("经由 海湾", "via Bay")));
      var other =
          new PidsView.Row(
              new Badge("NL", Optional.of("各停"), 0xD87F33, false, 0xD87F33, "Local"),
              new Destination(third.destination().terminus(), Tone.NORMAL, false),
              new PlatformCell("4", false),
              second.arrival(),
              Optional.of("07:48"));
      var board =
          new PidsView(
              theme,
              "07:41",
              List.of("3"),
              Optional.of(new Names("壑湖站", "Hor Huu")),
              List.of(),
              List.of(WS),
              List.of(via, second, third),
              v.labels());
      // 备注切换只能改变车种译名那一格，站名、站台号、发车时刻和后续班次逐像素保持原样。
      var note =
          new PidsView.Remark(
              List.of(
                  new PidsView.RemarkPart("经由", theme.amber(), List.of("海湾"), Optional.empty())),
              Optional.of("经由 海湾"));
      var tagged =
          new PidsView.Row(
              via.badge(),
              new Destination(
                  first.destination().terminus(), Tone.NORMAL, false, Optional.of(note)),
              via.platform(),
              via.arrival(),
              via.departure(),
              via.via());
      var marked =
          new PidsView(
              theme,
              board.clock(),
              board.platforms(),
              board.station(),
              board.lines(),
              board.bandColors(),
              List.of(tagged, second, third),
              board.labels());
      assertEquals("Local", second.secondaryTypeOrVia());
      assertEquals("经由 海湾", tagged.secondaryTypeOrVia());
      for (String id :
          List.of("platform-1x3", "platform-1x3-a", "platform-1x3-a-right", "platform-1x4")) {
        var page = registry.find("commuter--" + id).orElseThrow();
        var normal = renderer.render(page, board);
        var changed = renderer.render(page, marked);
        if (id.equals("platform-1x4")) {
          assertArrayEquals(pixels(normal), pixels(changed), "宽屏首班经由已有独立栏");
          continue;
        }
        int end = id.endsWith("-right") ? 318 : 199;
        int start = id.equals("platform-1x3") ? 60 : end - 84;
        assertFalse(Arrays.equals(pixels(normal), pixels(changed)), id);
        for (int y = 0; y < normal.getHeight(); y++) {
          for (int x = 0; x < normal.getWidth(); x++) {
            if (normal.getRGB(x, y) != changed.getRGB(x, y)) {
              assertTrue(x >= start && x < end && y >= 20 && y < 30, id);
            }
          }
        }
      }
      var statusLayout = registry.find("commuter--status-3x5").orElseThrow();
      var statusWidget = statusLayout.lineStatus().orElseThrow();
      assertEquals(6, statusWidget.rowsPerPage(statusWidget.compact()));
      var normal =
          new PidsLineStatusView.Row(
              new PidsView.LineChip("WS", WS, new Names("浦蓝线", "Pulan Line")),
              new Names("运行正常", "Good service"),
              PidsLineStatusView.Style.GOOD,
              Optional.empty());
      var late =
          new PidsLineStatusView.Row(
              new PidsView.LineChip("NL", 0xD87F33, new Names("北松林线", "North Pine Line")),
              new Names("延误", "Delayed"),
              PidsLineStatusView.Style.AMBER,
              Optional.of(new Names("约 6 分钟", "About 6 min")));
      var closed =
          new PidsLineStatusView.Row(
              new PidsView.LineChip("AP", 0x365172, new Names("机场线", "Airport Line")),
              new Names("暂停运行", "Suspended"),
              PidsLineStatusView.Style.RED,
              Optional.of(new Names("线路检修", "Track maintenance")));
      var service =
          renderer.renderLineStatus(
              statusLayout,
              rotating(
                  statusView(theme, false, 0, 2, normal, late, closed),
                  List.of("SURC", "SURN"),
                  0));
      assertEquals(WS, rgb(service, 14, 93));
      assertBadgeCentered(service.getSubimage(14, 93, 48, 28), PidsTheme.textOn(WS));
      assertEquals(theme.background(), rgb(service, 278, 133));
      assertTrue(countColor(service, 278, 132, 145, 49, theme.amber()) > 0);
      assertTrue(countColor(service, 278, 182, 145, 49, theme.red()) > 0);
      // 无论轮播项有多少，都要保留中央留白和时钟间距。
      var plain = renderer.renderLineStatus(statusLayout, statusView(theme, false, 0, 2, normal));
      var crowded =
          renderer.renderLineStatus(
              statusLayout,
              rotating(
                  statusView(theme, false, 0, 11, normal),
                  List.of("SURC", "SURN", "OP".repeat(60), "SURW"),
                  2));
      for (var frame : List.of(service, crowded)) {
        assertArrayEquals(
            plain.getRGB(560, 0, 80, 46, null, 0, 80), frame.getRGB(560, 0, 80, 46, null, 0, 80));
        assertEquals(204 * 46, countColor(frame, 218, 0, 204, 46, theme.background()));
        assertEquals(8 * 46, countColor(frame, 552, 0, 8, 46, theme.background()));
      }
      writePreview(service, palette, output.resolve("status-3x5" + suffix));
      var opposite =
          new PidsView(
              theme,
              "07:41",
              List.of("4"),
              Optional.empty(),
              List.of(),
              List.of(WS),
              List.of(other, third),
              v.labels());
      var hall =
          new PidsView(
              theme,
              "07:41",
              List.of(),
              board.station(),
              List.of(),
              List.of(WS),
              List.of(
                  via,
                  other,
                  second,
                  new PidsView.Row(
                      new Badge("NL", Optional.of("快速"), 0xD87F33, false, 0xD87F33, "Rapid"),
                      new Destination(new Names("新笛矢", "Neo Fueya"), Tone.NORMAL, false),
                      other.platform(),
                      third.arrival(),
                      Optional.of("08:02")),
                  new PidsView.Row(
                      third.badge(),
                      new Destination(
                          via.destination().terminus(),
                          Tone.NORMAL,
                          false,
                          Optional.empty(),
                          third.destination().brand()),
                      via.platform(),
                      second.arrival(),
                      third.departure()),
                  new PidsView.Row(
                      new Badge("AP", Optional.of("各停"), 0x365172, false, 0x365172, "Local"),
                      new Destination(
                          new Names("国际机场", "International Airport"), Tone.NORMAL, false),
                      new PlatformCell("5", false),
                      second.arrival(),
                      Optional.of("08:12"))),
              v.labels());
      for (String id :
          List.of("platform-1x3-a", "platform-1x3-a-right", "platform-1x4", "station-3x5")) {
        var page = registry.find("commuter--" + id).orElseThrow();
        var frame = renderer.render(page, id.startsWith("station") ? hall : board);
        if (page.tileRows() == 1) {
          int x =
              switch (id) {
                case "platform-1x3-a" -> 65;
                case "platform-1x3-a-right" -> 184;
                default -> 10;
              };
          assertBadgeCentered(frame.getSubimage(x, 6, 43, 24), WS);
        }
        if (id.equals("platform-1x3-a-right")) {
          var left =
              renderer.render(registry.find("commuter--platform-1x3-a").orElseThrow(), board);
          assertArrayEquals(
              left.getRGB(210, 0, 174, 128, null, 0, 174),
              frame.getRGB(0, 0, 174, 128, null, 0, 174));
          assertArrayEquals(
              left.getRGB(65, 0, 134, 128, null, 0, 134),
              frame.getRGB(184, 0, 134, 128, null, 0, 134));
          assertArrayEquals(
              left.getRGB(2, 0, 49, 128, null, 0, 49), frame.getRGB(333, 0, 49, 128, null, 0, 49));
        } else if (page.tileRows() == 1) {
          assertEquals(WS, rgb(frame, 0, 0));
        } else {
          assertEquals(theme.background(), rgb(frame, 0, 0));
          assertEquals(204 * 46, countColor(frame, 218, 0, 204, 46, theme.background()));
          assertEquals(WS, rgb(frame, 100, 92));
        }
        writePreview(frame, palette, output.resolve(id + suffix));
      }
      for (String id : List.of("island-1x3", "island-1x4")) {
        var page = registry.find("commuter--" + id).orElseThrow();
        var painter = new PidsCommuterPainter(renderer, page, v.labels());
        var sides =
            List.of(
                new PidsCommuterPainter.Side(board, List.of()),
                new PidsCommuterPainter.Side(opposite, List.of()));
        var frame = painter.island(theme, sides);
        var translated =
            new PidsCommuterPainter(renderer, page, v.labels(), true).island(theme, sides);
        assertFalse(
            Arrays.equals(
                pixels(frame.getSubimage(91, 68, page.width() / 2 - 98, 18)),
                pixels(translated.getSubimage(91, 68, page.width() / 2 - 98, 18))));
        assertArrayEquals(
            pixels(frame.getSubimage(0, 0, page.width(), 68)),
            pixels(translated.getSubimage(0, 0, page.width(), 68)));
        if (page.width() == 384) {
          var primary = colorBounds(frame.getSubimage(7, 110, 57, 12), theme.muted());
          var secondary = colorBounds(translated.getSubimage(7, 110, 57, 12), theme.muted());
          assertTrue(primary.width > 0 && primary.width <= 20, "只显示各停");
          assertTrue(secondary.width > 20 && secondary.width <= 32, "只显示 Local");
          var viaFrame =
              painter.island(
                  theme, List.of(new PidsCommuterPainter.Side(marked, List.of()), sides.getLast()));
          assertFalse(
              Arrays.equals(
                  pixels(frame.getSubimage(91, 68, 94, 18)),
                  pixels(viaFrame.getSubimage(91, 68, 94, 18))));
          writePreview(viaFrame, palette, output.resolve(id + "-via" + suffix));
        }
        writePreview(translated, palette, output.resolve(id + "-translated" + suffix));
        assertEquals(2, PidsPlatformSelection.limit(page).orElseThrow());
        assertEquals(WS, rgb(frame, 50, 0));
        assertEquals(other.badge().color(), rgb(frame, page.width() - 51, 0));
        assertEquals(theme.background(), rgb(frame, page.width() - 50, 0));
        // 左右两侧的车种、终点译名和状态译名都要落在同一条副语言行内。
        int half = page.width() / 2;
        for (int side : List.of(0, half)) {
          int typeX = half > 200 ? 132 : 7;
          for (int column : List.of(typeX, 68, half - 65)) {
            var ink = colorBounds(frame.getSubimage(side + column, 109, 57, 19), theme.muted());
            assertTrue(ink.y >= 1 && ink.y + ink.height <= 11, ink.toString());
          }
        }
        writePreview(frame, palette, output.resolve(id + suffix));
      }
      var portrait = registry.find("commuter--platform-2x1").orElseThrow();
      var vertical = new PidsCommuterPainter(renderer, portrait, v.labels());
      assertEquals(4, portrait.stopList().orElseThrow().rowsPerPage(false));
      var list = stopListView(theme, via.arrival(), Optional.empty(), 4);
      var stops = vertical.portrait(list, via, List.of(), 2);
      var next = vertical.portrait(list, via, List.of(second, third), 2);
      assertArrayEquals(
          stops.getRGB(0, 0, 128, 102, null, 0, 128), next.getRGB(0, 0, 128, 102, null, 0, 128));
      assertBadgeCentered(stops.getSubimage(6, 6, 34, 19), WS);
      var translatedStops =
          new PidsCommuterPainter(renderer, portrait, v.labels(), true)
              .portrait(list, via, List.of(), 2);
      assertFalse(
          Arrays.equals(
              pixels(stops.getSubimage(45, 6, 77, 19)),
              pixels(translatedStops.getSubimage(45, 6, 77, 19))));
      assertArrayEquals(
          pixels(stops.getSubimage(0, 25, 128, 231)),
          pixels(translatedStops.getSubimage(0, 25, 128, 231)));
      writePreview(stops, palette, output.resolve("stops" + suffix));
      writePreview(next, palette, output.resolve("following" + suffix));
      var compact =
          new PidsCommuterPainter(
              renderer, registry.find("commuter--platform-1x3-a").orElseThrow(), v.labels());
      var date = LocalDate.of(2026, 12, 1);
      var art =
          (org.fetarute.fetaruteTCAddon.display.pids.campaign.PidsCampaignArt.Branded)
              new AnniversaryCampaign()
                  .art(v, new PidsSettings.CampaignSettings.Period(date, date.plusDays(30)));
      var promo = compact.message(board, art.title(), art.body(), Optional.of(art), false);
      writePreview(promo, palette, output.resolve("compact-promo" + suffix));
      writePreview(
          compact.message(
              board,
              v.labels().caption("incoming"),
              v.labels().caption("safe"),
              Optional.empty(),
              false),
          palette,
          output.resolve("compact-arrival" + suffix));
      writePreview(
          compact.message(
              board,
              v.noticeTitle(PidsNotice.ORDER),
              v.noticeBody(PidsNotice.ORDER),
              Optional.empty(),
              false),
          palette,
          output.resolve("compact-order" + suffix));
      writePreview(
          compact.message(
              board, v.platformChanged(), v.labels().platform(), Optional.empty(), true),
          palette,
          output.resolve("compact-change" + suffix));
      var warning =
          List.of(
              v.restrictedTrain("maintenance"),
              new Names("禁止乘坐", "Do not board"),
              new Names("即将通过", "Passing soon"));
      var work = compact.warning("3", warning);
      assertWarningPlatformCentered(work, 28);
      assertWarningPlatformCentered(compact.warning("12", warning), 21);
      assertWarningPlatformCentered(compact.warning("2A", warning), 18);
      assertEquals(PidsTheme.DARK.amber(), rgb(work, 0, 0));
      // 号码独立居中，其余各列仍保持原来的下缘。
      for (int[] slot :
          List.of(
              new int[] {42, 48}, new int[] {94, 1}, new int[] {106, 179}, new int[] {289, 86})) {
        assertInkBottom(work, slot[0], 5, slot[1], 46, 42);
      }
      for (int start : List.of(9, 192)) {
        assertInkBottom(work, start, 52, 177, 71, 106);
      }
      for (int[] slot :
          List.of(
              new int[] {9, 71},
              new int[] {84, 37},
              new int[] {131, 63},
              new int[] {198, 92},
              new int[] {294, 31},
              new int[] {327, 48})) {
        assertGroupCentered(promo, theme.background(), slot[0], 0, slot[1], 41);
      }
      for (int[] slot :
          List.of(
              new int[] {9, 57},
              new int[] {72, 55},
              new int[] {131, 63},
              new int[] {198, 92},
              new int[] {296, 79})) {
        assertGroupCentered(promo, theme.background(), slot[0], 92, slot[1], 36);
      }
      writePreview(work, palette, output.resolve("compact-work" + suffix));
      var front = Optional.of(PidsVacancyView.Front.RIGHT);
      var cars =
          java.util.stream.IntStream.of(0, 1, 2, 3, 5, 6, 8, -1)
              .mapToObj(
                  n ->
                      new PidsVacancyView.Car(
                          n < 0
                              ? PidsVacancyView.Level.NONE
                              : n < 2
                                  ? PidsVacancyView.Level.FEW
                                  : n < 5 ? PidsVacancyView.Level.SOME : PidsVacancyView.Level.MANY,
                          Math.max(0, n)))
              .toList();
      var seats =
          compact.seats(
              board,
              via,
              new PidsVacancyView(
                  theme,
                  via.badge(),
                  via.destination().names(),
                  via.arrival(),
                  cars,
                  front,
                  v.vacancyLabels(),
                  List.of(WS)));
      assertEquals(theme.outline(), rgb(seats, 9, 64));
      assertEquals(theme.red(), rgb(seats, 373, 64));
      assertEquals(theme.background(), rgb(seats, 374, 64));
      assertEquals(30, countColor(seats, 365, 67, 6, 5, theme.text()));
      assertCommuterCars(compact, board, via, v, palette, output, suffix);
      writePreview(seats, palette, output.resolve("compact-seats" + suffix));
      var parts =
          List.of(
              new PidsDivisionView.Segment(
                  4,
                  v.divisionSegment(
                      true, 4, Optional.of(via.destination().terminus()), Optional.empty()),
                  false),
              new PidsDivisionView.Segment(
                  4,
                  v.divisionSegment(
                      false, 4, Optional.of(other.destination().terminus()), Optional.empty()),
                  true));
      writePreview(
          compact.division(
              board,
              via,
              new PidsDivisionView(
                  theme,
                  via.badge(),
                  v.divisionTitle(Optional.of(second.destination().terminus())),
                  via.arrival(),
                  parts,
                  front,
                  v.labels().minutes(),
                  List.of(WS))),
          palette,
          output.resolve("compact-split" + suffix));
    }
    for (var sample :
        java.util.Map.of(
                "board",
                List.of(first, second, third),
                "overflow",
                List.of(longName, longName, countdown()),
                "empty",
                List.<PidsView.Row>of(),
                "single",
                List.of(countdown()))
            .entrySet()) {
      var night = renderer.render(layout, platformView(dark, sample.getValue()));
      var day = renderer.render(layout, platformView(light, sample.getValue()));
      if (!sample.getValue().isEmpty()) {
        assertEquals(sample.getValue().get(0).badge().color(), rgb(day, 0, 0));
        assertArrayEquals(
            day.getRGB(0, 0, 210, 128, null, 0, 210), night.getRGB(0, 0, 210, 128, null, 0, 210));
      }
      assertEquals(light.background(), rgb(day, 383, 0));
      assertEquals(dark.background(), rgb(night, 383, 0));
      writePreview(day, palette, output.resolve(sample.getKey() + "-light.png"));
      writePreview(night, palette, output.resolve(sample.getKey() + "-dark.png"));
    }
    for (boolean night : List.of(true, false)) {
      var slides = slideFrames(layout, registry.theme(layout, night), v);
      assertEquals(6, slides.size());
      for (var frame : slides.entrySet()) {
        assertEquals(WS, rgb(frame.getValue(), 0, 127), frame.getKey());
        writePreview(
            frame.getValue(),
            palette,
            output.resolve(frame.getKey() + (night ? "-dark.png" : "-light.png")));
      }
    }
  }

  /** 短编组按八节基准居中，长编组缩窄；翻转朝向只改变首节的位置，窗标不可盖住车号。 */
  private static void assertCommuterCars(
      PidsCommuterPainter painter,
      PidsView board,
      PidsView.Row lead,
      PidsVocabulary v,
      PidsMapPalette palette,
      Path output,
      String suffix)
      throws Exception {
    var theme = board.theme();
    for (int count : List.of(3, 8, 12, 16)) {
      int w =
          switch (count) {
            case 12 -> 27;
            case 16 -> 20;
            default -> 43;
          };
      int start = (384 - count * w - (count - 1) * 3) / 2;
      int end = start + count * w + (count - 1) * 3;
      var cars =
          java.util.Collections.nCopies(
              count, new PidsVacancyView.Car(PidsVacancyView.Level.MANY, 12));
      var segments =
          List.of(
              new PidsDivisionView.Segment(
                  count / 2,
                  v.joinSegment(PidsVocabulary.JoinPart.OWN_HERE, count / 2, Optional.empty()),
                  PidsDivisionView.Style.SOLID,
                  false),
              new PidsDivisionView.Segment(
                  count - count / 2,
                  v.joinSegment(
                      PidsVocabulary.JoinPart.JOINING, count - count / 2, Optional.empty()),
                  PidsDivisionView.Style.DASHED,
                  false));
      for (var dir : PidsVacancyView.Front.values()) {
        var front = Optional.of(dir);
        boolean right = dir == PidsVacancyView.Front.RIGHT;
        int head = right ? end - w : start;
        int windowWidth = count == 16 ? 3 : 6;
        int window = right ? end - 3 - windowWidth : start + 3;
        var seats =
            painter.seats(
                board,
                lead,
                new PidsVacancyView(
                    theme,
                    lead.badge(),
                    lead.destination().names(),
                    lead.arrival(),
                    cars,
                    front,
                    v.vacancyLabels(),
                    List.of(WS)));
        assertEquals(theme.background(), rgb(seats, start - 1, 64));
        assertEquals(theme.background(), rgb(seats, end, 64));
        assertEquals(w, countColor(seats, start, 64, w, 1, theme.green()));
        assertEquals(3, countColor(seats, start + w, 64, 3, 1, theme.background()));
        assertTrue(
            countColor(seats, right ? end - 7 : start + 2, 66, 5, 3, theme.text()) >= 8,
            "首节两位数余座旁的小窗可辨认");
        var join =
            painter.division(
                board,
                lead,
                new PidsDivisionView(
                    theme,
                    lead.badge(),
                    v.joinTitle(Optional.empty(), count, lead.destination().terminus()),
                    lead.arrival(),
                    segments,
                    front,
                    v.labels().minutes(),
                    List.of(WS)));
        int ink = PidsTheme.textOn(WS);
        int windowHeight = Math.min(5, windowWidth);
        assertEquals(
            windowWidth * windowHeight,
            countColor(join, window, 68, windowWidth, windowHeight, ink));
        assertTrue(countColor(join, head + w / 2 - 3, 68, 7, 12, ink) > 0, "首节仍有车号");
        int opposite = right ? head + 3 : head + w - 3 - windowWidth;
        assertEquals(0, countColor(join, opposite, 68, windowWidth, windowHeight, ink));
        if (count == 3 && !right) {
          writePreview(seats, palette, output.resolve("compact-seats-three" + suffix));
        }
        if (count == 8 && right) {
          writePreview(join, palette, output.resolve("compact-join" + suffix));
        }
      }
    }
  }

  private java.util.Map<String, BufferedImage> slideFrames(
      PidsLayout layout, PidsTheme theme, PidsVocabulary v) {
    var result = new java.util.LinkedHashMap<String, BufferedImage>();
    var band = List.of(WS);
    for (var notice : List.of(PidsNotice.ORDER, PidsNotice.PASSING)) {
      result.put(
          notice.warning() ? "passing" : "courtesy",
          renderer.renderNotice(
              layout,
              new PidsNoticeView(
                  theme, notice, v.noticeTitle(notice), v.noticeBody(notice), band)));
    }
    var title = new Names("站台变更", "Platform change");
    var label = v.bulletinLabel(true);
    var pages =
        renderer
            .typesetBulletin(
                layout,
                label,
                title,
                new Names(
                    "前往大港城的列车改在 4 站台发车。", "Trains to The Port City now leave from Platform 4."))
            .pages();
    result.put(
        "bulletin",
        renderer.renderBulletin(
            layout,
            new PidsBulletinView(theme, true, label, title, pages.get(0), 0, pages.size(), band)));
    var date = LocalDate.of(2026, 12, 1);
    var art =
        new AnniversaryCampaign()
            .art(v, new PidsSettings.CampaignSettings.Period(date, date.plusDays(30)));
    result.put(
        "campaign", renderer.renderCampaign(layout, new PidsCampaignView(theme, art, "", band)));
    if (layout.tileCols() > 1) {
      var badge = new Badge("WS", Optional.of("快速"), WS, false);
      var arrival =
          theme.timing() == PidsTheme.Timing.SIGNAL
              ? Arrival.liveCountdown(2)
              : countdown().arrival();
      var front = Optional.of(PidsVacancyView.Front.RIGHT);
      var end = new Names("大港城", "The Port City");
      var other = new Names("松林", "Pines");
      var cars =
          List.of(
              new PidsVacancyView.Car(PidsVacancyView.Level.FEW, 0),
              new PidsVacancyView.Car(PidsVacancyView.Level.SOME, 3),
              new PidsVacancyView.Car(PidsVacancyView.Level.MANY, 8),
              new PidsVacancyView.Car(PidsVacancyView.Level.NONE, 0));
      result.put(
          "vacancy",
          renderer.renderVacancy(
              layout,
              new PidsVacancyView(
                  theme, badge, end, arrival, cars, front, v.vacancyLabels(), band)));
      var segments =
          List.of(
              new PidsDivisionView.Segment(
                  4,
                  v.divisionSegment(true, 4, Optional.of(end), Optional.empty()),
                  PidsDivisionView.Style.SOLID,
                  false,
                  Optional.of(end)),
              new PidsDivisionView.Segment(
                  4,
                  v.divisionSegment(false, 4, Optional.of(other), Optional.empty()),
                  PidsDivisionView.Style.HOLLOW,
                  false,
                  Optional.of(other)));
      result.put(
          "division",
          renderer.renderDivision(
              layout,
              new PidsDivisionView(
                  theme,
                  badge,
                  v.divisionTitle(Optional.of(new Names("海湾", "Bay"))),
                  arrival,
                  segments,
                  front,
                  v.vacancyLabels().minutes(),
                  band)));
    }
    return result;
  }

  /** 逐类调用生产绘制器，控制台与只读站场图共享同一组轨道和列车。 */
  private BufferedImage classicFrame(PidsLayout layout, PidsTheme theme, List<PidsView.Row> rows) {
    if (layout.yard().isPresent()) {
      var picture = SignalboxFixtures.picture(SignalboxFixtures.geometry(layout));
      var yard = SignalboxFixtures.yardView(theme, picture);
      return layout.signalbox()
          ? renderer.renderSignalbox(
              layout, SignalboxFixtures.view(yard, Optional.of(SignalboxFixtures.state())))
          : renderer.renderYard(layout, yard);
    }
    if (layout.lineStatus().isPresent()) {
      return renderer.renderLineStatus(
          layout,
          statusView(
              theme,
              true,
              0,
              1,
              statusRow("WS", "浦蓝线", PidsLineStatusView.Style.GOOD, Optional.empty()),
              statusRow(
                  "A1",
                  "中央线",
                  PidsLineStatusView.Style.AMBER,
                  Optional.of(new Names("晚点", "Delayed")))));
    }
    if (layout.stopList().isPresent()) {
      return renderer.renderStopList(
          layout, stopListView(theme, countdown().arrival(), Optional.empty(), 6));
    }
    return renderer.render(layout, platformView(theme, rows));
  }

  @Test
  void rendersAtTheLayoutSizeDeterministically() throws Exception {
    PidsLayout layout = PidsFixtures.builtInLayout("platform-1x3");
    PidsView view = platformView(PidsTheme.DARK, List.of(countdown(), countdown()));

    BufferedImage first = renderer.render(layout, view);
    BufferedImage second = renderer.render(layout, view);

    assertEquals(384, first.getWidth());
    assertEquals(128, first.getHeight());
    assertArrayEquals(pixels(first), pixels(second));
  }

  @Test
  void onlyPaletteColorsAreUsed() throws Exception {
    PidsLayout layout = PidsFixtures.builtInLayout("platform-1x3");
    BufferedImage image =
        renderer.render(layout, platformView(PidsTheme.DARK, List.of(countdown())));

    Set<Integer> allowed =
        Set.copyOf(
            List.of(
                PidsTheme.DARK.background(),
                PidsTheme.DARK.panel(),
                PidsTheme.DARK.text(),
                PidsTheme.DARK.muted(),
                PidsTheme.DARK.inverseBackground(),
                PidsTheme.DARK.inverseText(),
                WS,
                PidsTheme.INK));
    for (int rgb : pixels(image)) {
      assertTrue(
          allowed.contains(rgb & 0xFFFFFF),
          () -> "出现调色板外的颜色（抗锯齿未关闭？）: " + Integer.toHexString(rgb));
    }
  }

  @Test
  void keyRegionsHaveTheirColors() throws Exception {
    PidsLayout layout = PidsFixtures.builtInLayout("platform-1x3");
    PidsView view =
        platformView(
            PidsTheme.DARK,
            List.of(
                withArrival(
                    countdown(),
                    new Arrival(
                        ArrivalMode.HIGHLIGHT,
                        0,
                        Tone.NORMAL,
                        Optional.of(Label.of(new Names("进站", "Arriving"), Tone.NORMAL))))));

    BufferedImage image = renderer.render(layout, view);

    assertEquals(PidsTheme.DARK.background(), rgb(image, 2, 2), "画布底色");
    assertEquals(WS, rgb(image, 200, 124), "线路色带");
    assertEquals(PidsTheme.DARK.panel(), rgb(image, 200, 6), "首行面板");
    assertEquals(PidsTheme.DARK.inverseBackground(), rgb(image, 374, 6), "进站时到站格反白");
    assertEquals(PidsTheme.DARK.inverseBackground(), rgb(image, 9, 6), "站台号方块");
  }

  /** 站台号在右的版式：方块贴右缘 376，到发列表从左缘 8 起。 */
  @Test
  void platformNumberCanSitOnTheRight() throws Exception {
    PidsView view = platformView(PidsTheme.DARK, List.of(countdown()));
    BufferedImage left = renderer.render(PidsFixtures.builtInLayout("platform-1x3"), view);
    BufferedImage right = renderer.render(PidsFixtures.builtInLayout("platform-1x3-right"), view);
    int inverse = PidsTheme.DARK.inverseBackground();

    assertEquals(inverse, rgb(left, 9, 6), "原版站台号在左");
    assertEquals(inverse, rgb(right, 353, 6), "站台号方块左上角");
    assertEquals(inverse, rgb(right, 375, 28), "站台号方块贴右缘");
    assertEquals(PidsTheme.DARK.panel(), rgb(right, 9, 6), "到发列表首行从左缘起");
  }

  /** 靠右的标签为空时不画字（停站屏、后续列车页传空标签走同一处）；浅色主题方块同样贴右缘。 */
  @Test
  void rightAlignedPlatformHandlesEmptyCaptionsAndTheLightTheme() throws Exception {
    PidsLayout layout = PidsFixtures.builtInLayout("platform-1x3-right");
    PidsView.Labels noCaption =
        new PidsView.Labels(
            new Names("", ""),
            LABELS.minutes(),
            LABELS.noMoreTrains(),
            LABELS.headerLine(),
            LABELS.headerDestination(),
            LABELS.headerPlatform(),
            LABELS.headerArrival());
    PidsView dark = platformView(PidsTheme.DARK, List.of(countdown()));
    PidsView bare =
        new PidsView(
            PidsTheme.DARK,
            "21:40",
            List.of("1"),
            Optional.empty(),
            List.of(),
            List.of(WS),
            List.of(countdown()),
            noCaption);

    // 方块 352–376、y 5–29，标签从 32 起写到 60 左右
    assertTrue(
        countColor(renderer.render(layout, dark), 324, 32, 52, 28, PidsTheme.DARK.text()) > 0,
        "有标签时写“站台”");
    assertEquals(
        0,
        countColor(renderer.render(layout, bare), 324, 32, 52, 28, PidsTheme.DARK.text()),
        "标签为空时不画字");
    BufferedImage light =
        renderer.render(layout, platformView(PidsTheme.LIGHT, List.of(countdown())));
    assertEquals(PidsTheme.LIGHT.inverseBackground(), rgb(light, 375, 28), "浅色主题方块贴右缘");
  }

  /** 多站台、靠右：每行最后一个方块贴右缘，最后一行不满时也贴右缘。 */
  @Test
  void rightAlignedPlatformRowsHugTheRightEdge() throws Exception {
    PidsLayout layout =
        PidsFixtures.builtInLayout(
            "platform-group-1x3",
            text ->
                text.replace(
                        "  - type: platform\n    x: 8\n",
                        "  - type: platform\n    x: 376\n    align: right\n")
                    .replace(
                        "  - type: departures\n    x: 66\n", "  - type: departures\n    x: 8\n"));
    PidsView view =
        new PidsView(
            PidsTheme.DARK,
            "21:40",
            List.of("1", "2", "3"),
            Optional.empty(),
            List.of(),
            List.of(WS),
            List.of(countdown()),
            LABELS);

    BufferedImage image = renderer.render(layout, view);
    int inverse = PidsTheme.DARK.inverseBackground();

    // 方块 24、间距 4：第一行 324–348、352–376，第二行只有一个，在 352–376。
    assertEquals(inverse, rgb(image, 325, 6), "第一行第一个");
    assertEquals(inverse, rgb(image, 353, 6), "第一行第二个");
    assertEquals(inverse, rgb(image, 353, 34), "第二行唯一一个贴右缘");
    assertEquals(PidsTheme.DARK.background(), rgb(image, 325, 34), "第二行左边空着");
  }

  /** 整格提示：英文在中文下方、与中文同一左缘；到站格右半边不写字。 */
  @Test
  void highlightStacksTheEnglishUnderTheChinese() throws Exception {
    PidsLayout layout = PidsFixtures.builtInLayout("platform-1x3");
    PidsView view =
        platformView(
            PidsTheme.DARK,
            List.of(
                withArrival(
                    countdown(),
                    new Arrival(
                        ArrivalMode.HIGHLIGHT,
                        0,
                        Tone.NORMAL,
                        Optional.of(Label.of(new Names("进站", "Arriving"), Tone.NORMAL))))));

    BufferedImage image = renderer.render(layout, view);

    // 到站列 256–376、内缩 6，首行 4–56。
    int primary = PidsTheme.DARK.inverseText();
    int secondary = PidsTheme.DARK.inverseMuted();
    int[] chinese = textRows(image, 256, 4, 120, 52, primary);
    int[] english = textRows(image, 256, 4, 120, 52, secondary);
    assertTrue(english[0] > chinese[1], "英文在中文下方");
    assertTrue(countColor(image, 262, 4, 6, 52, primary) > 0, "中文从内缩处起");
    assertTrue(countColor(image, 262, 4, 6, 52, secondary) > 0, "英文与中文左对齐");
    assertEquals(0, countColor(image, 320, 4, 56, 52, secondary), "英文不再靠右");
  }

  @Test
  void cancelledBadgeIsHollow() throws Exception {
    PidsLayout layout = PidsFixtures.builtInLayout("platform-1x3");
    PidsView.Row cancelled =
        new PidsView.Row(
            new Badge("WS", Optional.of("各停"), WS, true),
            new Destination(new Names("大港城", "The Port City"), Tone.MUTED, true),
            new PlatformCell("1", true),
            new Arrival(
                ArrivalMode.DASH,
                0,
                Tone.MUTED,
                Optional.of(Label.of(new Names("取消", "Cancelled"), Tone.RED))));

    BufferedImage image = renderer.render(layout, platformView(PidsTheme.DARK, List.of(cancelled)));

    // 首行色牌 42×28，在 62 宽的列内居中：左上角 (76, 16)。
    assertEquals(WS, rgb(image, 76, 16), "空心框边线");
    assertEquals(PidsTheme.DARK.panel(), rgb(image, 79, 19), "框内透出面板色");
  }

  @Test
  // 仿粗体只加在 20 号起的主文字上：时钟（20）变粗，12 号的状态词不变。
  void boldThickensLargeTextOnly() throws Exception {
    PidsLayout bold = PidsFixtures.builtInLayout("platform-1x3");
    PidsLayout regular =
        new PidsLayout(bold.id(), bold.name(), bold.tileRows(), bold.tileCols(), 0, bold.widgets());
    PidsView view = platformView(PidsTheme.DARK, List.of(countdown()));

    BufferedImage thick = renderer.render(bold, view);
    BufferedImage thin = renderer.render(regular, view);

    int text = PidsTheme.DARK.text();
    assertTrue(
        countColor(thick, 8, 92, 60, 20, text) > countColor(thin, 8, 92, 60, 20, text), "时钟加粗");
    assertEquals(
        countColor(thin, 300, 10, 70, 40, text),
        countColor(thick, 300, 10, 70, 40, text),
        "12 号状态词不加粗");
  }

  @Test
  // “严重晚点 6 分”在小行放不下：改用短写法，不能压到分钟数上。
  void longStatusFallsBackToItsCompactForm() throws Exception {
    PidsLayout layout = PidsFixtures.builtInLayout("platform-1x3");
    PidsView.Row severe =
        new PidsView.Row(
            new Badge("WS", Optional.of("各停"), WS, false),
            new Destination(new Names("南渡", "Nam Toa"), Tone.NORMAL, false),
            new PlatformCell("1", false),
            new Arrival(
                ArrivalMode.COUNTDOWN,
                12,
                Tone.NORMAL,
                Optional.of(
                    Label.of(new Names("严重晚点 6 分", "Late 6 min"), Tone.RED)
                        .withCompact(new Names("晚点 6 分", "Late 6 min")))));

    BufferedImage image =
        renderer.render(layout, platformView(PidsTheme.DARK, List.of(countdown(), severe)));

    // 第 2 行（58–86）：分钟数与单位在 262–300，状态必须在其右侧。
    int red = PidsTheme.DARK.red();
    assertEquals(0, countColor(image, 256, 58, 46, 28, red), "状态没有压到分钟数");
    assertTrue(countColor(image, 302, 58, 74, 28, red) > 0, "状态仍然显示");
  }

  @Test
  void emptySlotsShowTheNoMoreTrainsMessageOnce() throws Exception {
    PidsLayout layout = PidsFixtures.builtInLayout("platform-1x3");
    BufferedImage image =
        renderer.render(layout, platformView(PidsTheme.DARK, List.of(countdown())));

    // 第 2 行（58–86）的终点列有次要色文字，第 3 行（88–116）为空。
    assertTrue(countColor(image, 134, 58, 120, 28, PidsTheme.DARK.muted()) > 0);
    assertEquals(0, countColor(image, 134, 88, 120, 28, PidsTheme.DARK.muted()));
  }

  /** 空行依次写视图给的几句话：没车时首行写暂无后续列车、第二行写叫车提示，第三行空着。 */
  @Test
  void emptySlotsWriteEachMessageInTurn() throws Exception {
    PidsLayout layout = PidsFixtures.builtInLayout("platform-1x3");
    PidsView base = platformView(PidsTheme.DARK, List.of());
    PidsView view =
        new PidsView(
            base.theme(),
            base.clock(),
            base.platforms(),
            base.station(),
            base.lines(),
            base.bandColors(),
            base.rows(),
            base.labels(),
            List.of(
                new Names("暂无后续列车", "No further trains"),
                new Names("可右键本屏叫车", "Right-click to call a train")));

    BufferedImage image = renderer.render(layout, view);

    // 首行 4–56、第 2 行 58–86 的终点列都有次要色文字，第 3 行（88–116）为空。
    assertTrue(countColor(image, 134, 4, 120, 52, PidsTheme.DARK.muted()) > 0);
    assertTrue(countColor(image, 134, 58, 120, 28, PidsTheme.DARK.muted()) > 0);
    assertEquals(0, countColor(image, 134, 88, 120, 28, PidsTheme.DARK.muted()));
  }

  @Test
  void stationScreenRendersHeaderAndLightTheme() throws Exception {
    PidsLayout layout = PidsFixtures.builtInLayout("station-3x5");
    PidsView view =
        new PidsView(
            PidsTheme.LIGHT,
            "09:30",
            List.of(),
            Optional.of(new Names("新笛矢·壑湖", "Neo Fueya - Hor Huu")),
            List.of(
                new PidsView.LineChip("DS-01", 0xF6A000, new Names("探索线", "Discover Line")),
                new PidsView.LineChip("MT-08", 0xD920D9, new Names("大都会线", "Metropolitan Line"))),
            List.of(),
            List.of(countdown()),
            LABELS);

    BufferedImage image = renderer.render(layout, view);

    assertEquals(640, image.getWidth());
    assertEquals(384, image.getHeight());
    assertEquals(PidsTheme.LIGHT.background(), rgb(image, 2, 2));
    assertEquals(0xF6A000, rgb(image, 100, 70), "换乘色带左半");
    assertEquals(0xD920D9, rgb(image, 500, 70), "换乘色带右半");
    assertEquals(PidsTheme.LIGHT.panel(), rgb(image, 300, 120), "到发行面板");
    assertTrue(countColor(image, 579, 39, 49, 20, PidsTheme.LIGHT.text()) > 0, "右上角时钟");
    assertEquals(0, countColor(image, 629, 0, 11, 64, PidsTheme.LIGHT.text()), "时钟右对齐，不越过右缘");
  }

  @Test
  void testCardShowsTheTileGridNumbersAndHint() {
    PidsTestCard card =
        new PidsTestCard(
            new Names("站台屏待配置", "PIDS not configured"),
            List.of("布局：站台屏 1×3", "车站：新笛矢·壑湖 3 站台"),
            "手持配置棍右键屏幕进行配置",
            1,
            3);

    BufferedImage image = renderer.renderTestCard(card);

    assertEquals(384, image.getWidth());
    assertEquals(128, image.getHeight());
    assertEquals(PidsTheme.LIGHT.background(), rgb(image, 64, 126));
    assertEquals(PidsTheme.LIGHT.outline(), rgb(image, 128, 64), "块与块之间的格线");
    assertTrue(countColor(image, 360, 114, 20, 10, PidsTheme.LIGHT.muted()) > 0, "第 3 块编号");
    assertTrue(countColor(image, 8, 100, 200, 12, PidsTheme.LIGHT.amber()) > 0, "底部提示");
  }

  @Test
  void groupScreensDrawOneBoxPerPlatformAndAPlatformColumn() {
    PidsLayout layout = PidsFixtures.builtInLayout("platform-group-1x3");
    PidsView view =
        new PidsView(
            PidsTheme.DARK,
            "21:40",
            List.of("2", "3", "4"),
            Optional.empty(),
            List.of(),
            List.of(WS),
            List.of(countdown()),
            LABELS);

    BufferedImage image = renderer.render(layout, view);

    int box = PidsTheme.DARK.inverseBackground();
    assertEquals(box, rgb(image, 9, 6), "第一个站台方块");
    assertEquals(box, rgb(image, 37, 6), "第二个站台方块在右边");
    assertEquals(box, rgb(image, 9, 34), "第三个换到下一行");
    assertEquals(PidsTheme.DARK.background(), rgb(image, 37, 34), "只有三个站台");
    assertTrue(countColor(image, 66 + 62, 4, 26, 52, box) > 0, "首行到发在色牌后面写自己的站台号（反白方块）");
  }

  @Test
  void noticePagesDrawIconTitleBodyAndTheSameBand() {
    PidsLayout layout = PidsFixtures.builtInLayout("platform-1x3");

    BufferedImage order =
        renderer.renderNotice(
            layout,
            new PidsNoticeView(
                PidsTheme.DARK,
                PidsNotice.ORDER,
                new Names("先下后上", "Off first, then on"),
                new Names("请让乘客先下车", "Let passengers off first"),
                List.of(WS)));
    BufferedImage passing =
        renderer.renderNotice(
            layout,
            new PidsNoticeView(
                PidsTheme.DARK,
                PidsNotice.PASSING,
                new Names("列车通过", "Train passing"),
                new Names("请勿靠近站台边缘", "Stand clear of the platform edge"),
                List.of(WS)));

    assertEquals(384, order.getWidth());
    // 图标块 64×64，在第一块地图、色带以上的范围内居中：(32, 28)
    assertEquals(PidsTheme.DARK.info(), rgb(order, 33, 29), "宣传页用信息色");
    assertTrue(countColor(order, 32, 28, 64, 64, PidsTheme.PAPER) > 0, "深底上用浅色图标");
    assertTrue(countColor(order, 136, 20, 112, 80, PidsTheme.DARK.text()) > 0, "标题在中间");
    assertTrue(countColor(order, 264, 20, 112, 80, PidsTheme.DARK.muted()) > 0, "说明在最后一块");
    assertEquals(WS, rgb(order, 200, 124), "色带与主页同一位置");
    assertEquals(PidsTheme.DARK.amber(), rgb(passing, 33, 29), "安全提示用警示色");
    assertTrue(countColor(passing, 32, 28, 64, 64, PidsTheme.INK) > 0, "亮黄底上用深色图标");
  }

  /** 活动页：画面交给活动；站台屏的色带同主页，3×5 底边画色带、时钟在原位，没有颜色时不画色带。 */
  @Test
  void campaignPagesKeepTheBandAndClockOfEveryShapeOfScreen() {
    BufferedImage wide = campaign("platform-1x3", "", List.of(WS));
    assertEquals(WS, rgb(wide, 200, 124));
    assertTrue(countColor(wide, 0, 0, 384, 116, 0xFF00FF) > 0, "画面由活动画");

    BufferedImage portrait = campaign("platform-2x1", "", List.of(WS));
    assertEquals(256, portrait.getHeight());
    assertEquals(WS, rgb(portrait, 64, 254));

    BufferedImage hall = campaign("station-3x5", "19:30", List.of(WS));
    assertEquals(WS, rgb(hall, 320, 380), "统屏底边画本站色带");
    assertTrue(countColor(hall, 560, 36, 80, 26, PidsTheme.DARK.text()) > 0, "时钟在原位");
    BufferedImage status = campaign("status-3x5", "", List.of());
    assertEquals(PidsTheme.DARK.background(), rgb(status, 320, 380), "没有颜色不画色带");
    assertEquals(0, countColor(status, 560, 36, 80, 26, PidsTheme.DARK.text()), "不写时间");
  }

  /** 测试用活动画面：在色带以上的区域填满品红。 */
  private record Fill() implements PidsCampaignArt {
    @Override
    public void paint(PidsCanvas canvas, int width, int bottom) {
      canvas.shape(new Rectangle(0, 0, width, bottom), 0xFF00FF);
    }
  }

  private BufferedImage campaign(String layout, String clock, List<Integer> bandColors) {
    return renderer.renderCampaign(
        PidsFixtures.builtInLayout(layout),
        new PidsCampaignView(PidsTheme.DARK, new Fill(), clock, bandColors));
  }

  /** 每张宣传页都有自己的图标：图标块里有浅色笔画，且各张互不相同。 */
  @Test
  void everyCourtesyPageHasItsOwnIcon() {
    PidsLayout layout = PidsFixtures.builtInLayout("platform-1x3");
    List<List<Integer>> icons = new ArrayList<>();

    for (PidsNotice notice : PidsNotice.courtesy()) {
      BufferedImage image =
          renderer.renderNotice(
              layout,
              new PidsNoticeView(
                  PidsTheme.DARK,
                  notice,
                  new Names("确认终点", "Check destination"),
                  new Names("快速列车跨站停靠", "Rapid trains skip some stations"),
                  List.of(WS)));
      assertTrue(
          countColor(image, 40, 36, 48, 48, PidsTheme.PAPER) > 48 * 4, () -> notice + " 有图标");
      icons.add(Arrays.stream(image.getRGB(40, 36, 48, 48, null, 0, 48)).boxed().toList());
    }

    assertEquals(icons.size(), Set.copyOf(icons).size(), "各张宣传页的图标互不相同");
  }

  /** 2×1 后续列车页：首行写页标题，每班色牌与多久到达一行、终点中英文两行，班与班之间一条分隔线；取消的班次在右侧写“取消 / Cancelled”， 晚点写在终点中英文后面。 */
  @Test
  void followingPagesListTheLaterTrains() {
    PidsLayout layout = PidsFixtures.builtInLayout("platform-2x1");
    Badge mt = new Badge("MT", Optional.of("各停"), WS, false);
    PidsView.Row normal =
        new PidsView.Row(
            mt,
            new Destination(new Names("南渡", "Nam Toa"), Tone.NORMAL, false),
            new PlatformCell("2", false),
            new Arrival(ArrivalMode.COUNTDOWN, 12, Tone.NORMAL, Optional.empty()));
    PidsView.Row cancelled =
        new PidsView.Row(
            new Badge("MT", Optional.of("各停"), WS, true),
            new Destination(new Names("绿洲农场", "Oasis Farmland"), Tone.MUTED, true),
            new PlatformCell("2", true),
            new Arrival(
                ArrivalMode.DASH,
                0,
                Tone.MUTED,
                Optional.of(Label.of(new Names("取消", "Cancelled"), Tone.RED))));
    PidsView.Row late =
        new PidsView.Row(
            mt,
            new Destination(new Names("南渡", "Nam Toa"), Tone.NORMAL, false),
            new PlatformCell("2", false),
            new Arrival(
                ArrivalMode.COUNTDOWN,
                19,
                Tone.NORMAL,
                Optional.of(Label.of(new Names("晚点 3 分", "Late 3 min"), Tone.AMBER))));
    PidsFollowingView view =
        new PidsFollowingView(
            PidsTheme.DARK,
            "21:40",
            List.of("2"),
            List.of(normal, cancelled, late),
            new Names("后续列车", "Following trains"),
            new Names("分", "min"),
            List.of(WS));

    BufferedImage image = renderer.renderFollowing(layout, view);

    assertEquals(128, image.getWidth());
    assertEquals(256, image.getHeight());
    assertTrue(countColor(image, 32, 0, 92, 28, PidsTheme.DARK.text()) > 0, "首行写页标题");
    // 每班 50 高、间隔 4：第一班 32 起，第二班 86 起，第三班 140 起；分隔线在间隔中间
    assertEquals(PidsTheme.DARK.panel(), rgb(image, 20, 84), "第一、二班之间的分隔线");
    assertTrue(countColor(image, 80, 86, 44, 12, PidsTheme.DARK.red()) > 0, "取消：右侧写中文");
    assertTrue(countColor(image, 70, 99, 54, 10, PidsTheme.DARK.red()) > 0, "取消：中文下面写英文 Cancelled");
    assertTrue(countColor(image, 4, 167, 120, 12, PidsTheme.DARK.amber()) > 0, "晚点写在终点中文后面");
    assertTrue(
        countColor(image, 4, 180, 120, 10, PidsTheme.DARK.amber()) > 0, "英文终点后面写 Late 3 min");
  }

  /** 空位页：车厢按座位情况着色（充足绿、紧张红），车头一节在前进方向一端挖小窗；3 节这样的短编组不拉宽、整列居中；站台线与图例都在， 色带与主页同一位置。 */
  @Test
  void vacancyPageDrawsTheTrainThePlatformAndTheLegend() throws Exception {
    PidsLayout layout = PidsFixtures.builtInLayout("platform-1x3");
    PidsVacancyView vacancy =
        new PidsVacancyView(
            PidsTheme.DARK,
            new Badge("WS", Optional.of("各停"), WS, false),
            new Names("南渡", "Nam Toa"),
            new Arrival(
                ArrivalMode.COUNTDOWN,
                3,
                Tone.NORMAL,
                Optional.of(Label.of(new Names("准点", "On time"), Tone.NORMAL))),
            List.of(
                new PidsVacancyView.Car(PidsVacancyView.Level.MANY, 8),
                new PidsVacancyView.Car(PidsVacancyView.Level.SOME, 3),
                new PidsVacancyView.Car(PidsVacancyView.Level.FEW, 0)),
            Optional.of(PidsVacancyView.Front.RIGHT),
            new PidsVacancyView.Labels(
                new Names("分", "min"),
                new Names("请优先考虑较空的车厢", "Please use less crowded cars"),
                new Names("座位充足", "Many seats"),
                new Names("座位较少", "Some seats"),
                new Names("座位紧张", "Few seats")),
            List.of(WS));

    BufferedImage image = renderer.renderVacancy(layout, vacancy);

    assertEquals(384, image.getWidth());
    assertTrue(countColor(image, 300, 4, 76, 30, PidsTheme.DARK.text()) > 0, "右上写多久到达");
    // 车厢行 44–68；三节各 42 宽、间距 4，整列 134 宽居中于 8–376：125–259
    assertEquals(PidsTheme.DARK.background(), rgb(image, 100, 56), "短编组不拉宽：左侧空着");
    assertEquals(PidsTheme.DARK.red(), rgb(image, 140, 60), "车头在右：最后一节（紧张，红）在左");
    assertEquals(PidsTheme.DARK.green(), rgb(image, 225, 60), "车头一节（充足，绿）在右");
    assertEquals(PidsTheme.DARK.background(), rgb(image, 254, 49), "车头小窗");
    assertTrue(countColor(image, 8, 71, 368, 2, PidsTheme.DARK.muted()) > 300, "站台线");
    assertTrue(countColor(image, 8, 88, 368, 24, PidsTheme.DARK.text()) > 0, "提示与图例");
    assertEquals(WS, rgb(image, 200, 124), "色带与主页同一位置");
  }

  /** 空位页、分行页右上角的“停靠中 / Boarding”“进站 / Arriving”：中英文两行按墨迹右缘对齐（中文字形右边自带留白）。 */
  @Test
  void highlightedArrivalLinesAlignOnTheirInk() throws Exception {
    PidsLayout layout = PidsFixtures.builtInLayout("platform-1x3");
    for (Names status : List.of(new Names("停靠中", "Boarding"), new Names("进站", "Arriving"))) {
      Arrival arrival =
          new Arrival(
              ArrivalMode.HIGHLIGHT, 0, Tone.NORMAL, Optional.of(Label.of(status, Tone.NORMAL)));
      BufferedImage vacancy =
          renderer.renderVacancy(
              layout,
              new PidsVacancyView(
                  PidsTheme.DARK,
                  new Badge("WS", Optional.of("各停"), WS, false),
                  new Names("南渡", "Nam Toa"),
                  arrival,
                  List.of(new PidsVacancyView.Car(PidsVacancyView.Level.MANY, 8)),
                  Optional.empty(),
                  new PidsVacancyView.Labels(
                      new Names("分", "min"),
                      new Names("请优先考虑较空的车厢", "Please use less crowded cars"),
                      new Names("座位充足", "Many seats"),
                      new Names("座位较少", "Some seats"),
                      new Names("座位紧张", "Few seats")),
                  List.of(WS)));
      BufferedImage division =
          renderer.renderDivision(
              layout,
              new PidsDivisionView(
                  PidsTheme.DARK,
                  new Badge("WS", Optional.of("各停"), WS, false),
                  new Names("本次列车在本站分行", "Divides at this station"),
                  arrival,
                  List.of(
                      new PidsDivisionView.Segment(
                          4, new Names("前 4 节开往南渡", "Front 4 cars to Nam Toa"), false),
                      new PidsDivisionView.Segment(
                          4, new Names("后 4 节本站止", "Rear 4 cars terminate here"), true)),
                  Optional.empty(),
                  new Names("分", "min"),
                  List.of(WS)));

      for (BufferedImage image : List.of(vacancy, division)) {
        int primary = inkRight(image, 300, 40, PidsTheme.DARK.text());
        int secondary = inkRight(image, 300, 40, PidsTheme.DARK.muted());
        assertTrue(primary > 300, status.primary() + "：中文在右上");
        assertEquals(primary, secondary, status.primary() + " 与 " + status.secondary() + " 的右缘");
      }
    }
  }

  /** 同一班从计划切到实时，数字及单位不能移动。两道波纹在左上，圆点靠近首位数字。 */
  private static void assertRealtimeCorner(
      BufferedImage planned, BufferedImage live, int x, PidsTheme theme) {
    var before = planned.getSubimage(x, 0, 112, 76);
    var after = live.getSubimage(x, 0, 112, 76);
    var digits = colorBounds(before, theme.muted());
    var signal = colorBounds(after.getSubimage(0, 0, digits.x, 76), theme.info());
    assertTrue(signal.y < digits.y && signal.getMaxY() <= digits.getCenterY());
    assertTrue(signal.getMaxX() < digits.x);
    assertEquals(
        theme.info(), rgb(after, signal.x + signal.width - 1, signal.y + signal.height - 1));
    assertEquals(theme.background(), rgb(after, signal.x, signal.y));
    for (int col = digits.x; col < after.getWidth(); col++) {
      for (int row = 0; row < after.getHeight(); row++) {
        assertEquals(rgb(before, col, row) == theme.muted(), rgb(after, col, row) == theme.info());
      }
    }
  }

  /** 按实心圆实际着色的边界截取号牌，不能用 XML 的外接框替代。 */
  private static Rectangle assertRoundBadge(
      BufferedImage frame, int x, int y, int size, int color) {
    BufferedImage square = frame.getSubimage(x, y, size, size);
    var disc = colorBounds(square, color);
    assertEquals(new java.awt.Rectangle(0, 0, size, size), disc);
    // 圆内字色可能与圆外底色相同。逐行跳过线路色左右两端以外的背景，避免把四角也算作笔画。
    var letters = new Rectangle(0, 0, -1, -1);
    for (int j = 0; j < size; j++) {
      int left = 0;
      int right = size - 1;
      while (left < size && rgb(square, left, j) != color) {
        left++;
      }
      while (right > left && rgb(square, right, j) != color) {
        right--;
      }
      for (int i = left + 1; i < right; i++) {
        if (rgb(square, i, j) == PidsTheme.textOn(color)) {
          letters.add(i, j);
        }
      }
    }
    assertTrue(letters.width >= 0, "圆标内没有线路号");
    letters.width++;
    letters.height++;
    assertEquals(disc.getCenterX(), letters.getCenterX(), 0.5, letters.toString());
    assertEquals(disc.getCenterY(), letters.getCenterY(), 0.5, letters.toString());
    return letters;
  }

  /** 混线后续班次的 MT、DS 笔画宽高均为奇数，四边应成对等距。时刻数字高度为偶数，中心最多相差半格。 */
  private static void assertCommuterBadgeAndTime(
      BufferedImage frame, int x, int y, int color, int text) {
    var badge = colorBounds(frame.getSubimage(x, y, 30, 21), color);
    assertEquals(new Rectangle(0, 0, 27, 21), badge);
    var letters =
        colorBounds(frame.getSubimage(x, y, badge.width, badge.height), PidsTheme.textOn(color));
    var time = colorBounds(frame.getSubimage(x + 30, y, 52, 20), text);
    assertEquals(badge.getCenterX(), letters.getCenterX());
    assertEquals(badge.getCenterY(), letters.getCenterY());
    assertEquals(letters.getCenterY(), time.getCenterY(), 0.5);
  }

  /** 可见笔画与色块的中心差最多半个像素。 */
  private static void assertBadgeCentered(BufferedImage badge, int ink) {
    var letters = colorBounds(badge, ink);
    assertEquals(badge.getWidth() / 2.0, letters.getCenterX(), 0.5, letters.toString());
    assertEquals(badge.getHeight() / 2.0, letters.getCenterY(), 0.5, letters.toString());
  }

  /** 单个数字与工程车双语标题上下各差一像素，多字符号码缩字后仍对准标题中线。 */
  private static void assertWarningPlatformCentered(BufferedImage image, int expectedHeight) {
    var digits = colorBounds(image.getSubimage(9, 5, 31, 46), PidsTheme.DARK.text());
    var title = image.getSubimage(106, 5, 179, 46);
    var names =
        colorBounds(title, PidsTheme.DARK.amber())
            .union(colorBounds(title, PidsTheme.DARK.muted()));
    assertEquals(30, names.height);
    assertEquals(expectedHeight, digits.height);
    assertEquals(31 / 2.0, digits.getCenterX(), 0.5);
    assertEquals(names.getCenterY(), digits.getCenterY(), 0.5);
  }

  /** 警示页按最后一排非背景像素验收，字形基线不能代替实际下缘。 */
  private static void assertInkBottom(
      BufferedImage image, int x, int y, int w, int h, int expected) {
    for (int j = y + h - 1; j >= y; j--) {
      for (int i = x; i < x + w; i++) {
        if (rgb(image, i, j) != PidsTheme.DARK.background()) {
          assertEquals(expected, j, "列起点 " + x);
          return;
        }
      }
    }
    throw new AssertionError("空白列 " + x);
  }

  /** 统计主副语言全部笔画，检查整组在可用行内的上下留白，包含奇数高度的取整误差。 */
  private static void assertGroupCentered(BufferedImage image, int bg, int x, int y, int w, int h) {
    int first = h, last = -1;
    for (int j = 0; j < h; j++) {
      for (int i = 0; i < w; i++) {
        if (rgb(image, x + i, y + j) != bg) {
          first = Math.min(first, j);
          last = Math.max(last, j);
        }
      }
    }
    assertTrue(last >= first);
    assertEquals(first, h - 1 - last, 1, "列起点 " + x + "，区域顶部 " + y);
  }

  private static Rectangle colorBounds(BufferedImage image, int color) {
    Rectangle bounds = new Rectangle(0, 0, -1, -1);
    for (int y = 0; y < image.getHeight(); y++) {
      for (int x = 0; x < image.getWidth(); x++) {
        if (rgb(image, x, y) == color) {
          bounds.add(x, y);
        }
      }
    }
    assertTrue(bounds.width >= 0 && bounds.height >= 0, () -> "缺少颜色 " + Integer.toHexString(color));
    bounds.width++;
    bounds.height++;
    return bounds;
  }

  /** 区域 {@code [fromX, 宽) × [0, height)} 里某色最右的一列；没有时为 -1。 */
  private static int inkRight(BufferedImage image, int fromX, int height, int color) {
    for (int x = image.getWidth() - 1; x >= fromX; x--) {
      for (int y = 0; y < height; y++) {
        if (rgb(image, x, y) == color) {
          return x;
        }
      }
    }
    return -1;
  }

  /** 站台变更过的站台方块用琥珀色。 */
  @Test
  void aChangedPlatformBoxIsAmber() throws Exception {
    PidsLayout layout = PidsFixtures.builtInLayout("station-3x5");
    PidsView.Row row = countdown();
    PidsView.Row changed =
        new PidsView.Row(
            row.badge(), row.destination(), new PlatformCell("1", false, true), row.arrival());

    BufferedImage image =
        renderer.render(
            layout,
            new PidsView(
                PidsTheme.DARK,
                "21:40",
                List.of(),
                Optional.of(new Names("南渡", "Nam Toa")),
                List.of(),
                List.of(WS),
                List.of(changed),
                LABELS));

    // 首行站台方块：到发表左缘 4 + 站台列 380 + 内缩 8，首行顶 118、方块 28 竖向居中
    assertEquals(PidsTheme.DARK.amber(), rgb(image, 394, 127));
  }

  /** 轮到备注时英文那一格画成标签色块：浅色主题的琥珀是深棕底，标签字反白。 */
  @Test
  void remarksReplaceTheEnglishNameWithATagBlock() throws Exception {
    PidsLayout layout = PidsFixtures.builtInLayout("platform-1x3");
    PidsView.Row plain = countdown();
    PidsView.Row remark = withRemark(plain, PidsTheme.LIGHT.amber(), "经由", "新笛矢·壑湖");

    BufferedImage before = renderer.render(layout, platformView(PidsTheme.LIGHT, List.of(plain)));
    BufferedImage after = renderer.render(layout, platformView(PidsTheme.LIGHT, List.of(remark)));

    // 首行终点列：到发表左缘 66 + 色牌 62 = 128 起，宽 128；首行 4–56
    assertEquals(0, countColor(before, 128, 4, 128, 52, PidsTheme.LIGHT.amber()));
    assertTrue(countColor(after, 128, 4, 128, 52, PidsTheme.LIGHT.amber()) > 0);
    assertTrue(
        countColor(after, 128, 4, 128, 52, PidsTheme.PAPER)
            > countColor(before, 128, 4, 128, 52, PidsTheme.PAPER),
        "深色底上的标签字用白色");
    assertEquals(
        countColor(before, 128, 4, 128, 30, PidsTheme.LIGHT.text()),
        countColor(after, 128, 4, 128, 30, PidsTheme.LIGHT.text()),
        "中文终点名不动");
  }

  /** 小字行的备注色块与上面的中文名之间至少空 1 像素：内置布局中英间距为 2，自定义布局间距只有 1 时色块不再向上伸。 */
  @Test
  void remarkTagsNeverTouchTheNameAbove() throws Exception {
    PidsView.Row base = countdown();
    PidsView.Row oasis =
        new PidsView.Row(
            base.badge(),
            new Destination(new Names("绿洲农场", "Oasis Farmland"), Tone.NORMAL, false),
            base.platform(),
            base.arrival());
    PidsView view =
        platformView(
            PidsTheme.DARK, List.of(base, withRemark(oasis, PidsTheme.DARK.amber(), "经由", "主城湾")));
    PidsLayout tight =
        PidsFixtures.builtInLayout(
            "platform-1x3",
            text ->
                text.replace(
                    "destination: {size: 12, secondary: 10, gap: 2, inset: 6}",
                    "destination: {size: 12, secondary: 10, gap: 1, inset: 6}"));

    for (PidsLayout layout : List.of(PidsFixtures.builtInLayout("platform-1x3"), tight)) {
      BufferedImage image = renderer.render(layout, view);

      // 第二行终点列：到发表左缘 66 + 色牌 62 = 128 起，宽 128；首行之下 56–120
      assertTrue(countColor(image, 128, 56, 128, 64, PidsTheme.DARK.amber()) > 0, "第二行写着备注");
      assertEquals(
          0,
          stacked(image, 128, 56, 128, 64, PidsTheme.DARK.text(), PidsTheme.DARK.amber()),
          "中文名下面紧挨着就是色块");
    }
  }

  /** 车站统屏的英文写在中文名后面：备注也写在那里，用剩下的宽度。 */
  @Test
  void stationScreensPutTheRemarkAfterTheName() throws Exception {
    PidsLayout layout = PidsFixtures.builtInLayout("station-3x5");
    PidsView.Row plain = countdown();
    PidsView.Row remark = withRemark(plain, WS, "直通", "浦蓝线");

    BufferedImage before = renderer.render(layout, stationView(plain));
    BufferedImage after = renderer.render(layout, stationView(remark));

    // 首行终点列：到发表左缘 4 + 124 = 128 起，宽 256；首行 118–160
    assertEquals(0, countColor(before, 128, 118, 256, 42, WS));
    assertTrue(countColor(after, 128, 118, 256, 42, WS) > 0);
    assertTrue(
        countColor(after, 128, 118, 256, 42, PidsTheme.INK)
            > countColor(before, 128, 118, 256, 42, PidsTheme.INK),
        "浅色底上的标签字用深色");
  }

  private static PidsView stationView(PidsView.Row row) {
    return new PidsView(
        PidsTheme.DARK,
        "21:40",
        List.of(),
        Optional.of(new Names("南渡", "Nam Toa")),
        List.of(),
        List.of(WS),
        List.of(row),
        LABELS);
  }

  /** 2×1 停站屏：经由站琥珀大圆点、多页时写页码并画向下的箭头，翻到最后一页时没有箭头。 */
  @Test
  void stopListScreensDrawTheDotsThePageAndTheArrow() throws Exception {
    PidsLayout layout = PidsFixtures.builtInLayout("platform-2x1");
    PidsStopListView view = stopListView(countdown().arrival(), Optional.empty(), 9);

    BufferedImage first = renderer.renderStopList(layout, view);
    BufferedImage last = renderer.renderStopList(layout, view.withPage(1));

    assertEquals(128, first.getWidth());
    assertEquals(256, first.getHeight());
    // 停站表无终点下面一行时从 64 起，每站 24；圆点竖条在 4–12，竖线在 7–9
    assertTrue(countColor(first, 4, 88, 9, 24, PidsTheme.DARK.amber()) > 0, "第二站是经由站");
    assertTrue(countColor(first, 20, 99, 80, 1, PidsTheme.DARK.amber()) >= 20, "经由标签的下沿完整留一像素");
    assertEquals(0, countColor(first, 20, 100, 80, 1, PidsTheme.DARK.amber()), "下沿不进入副语言行");
    assertTrue(countColor(first, 100, 236, 24, 12, PidsTheme.DARK.text()) > 0, "两页时写页码");
    assertTrue(countColor(first, 4, 229, 9, 5, WS) > 0, "后面还有站：向下的箭头");
    assertEquals(0, countColor(last, 4, 229, 9, 5, WS), "最后一页没有箭头");
    assertEquals(WS, rgb(last, 7, 64), "第二页竖线从上沿接下来");
  }

  /** 2×1 最底下一行左侧写要提醒的状态，按色调着色。 */
  @Test
  void stopListScreensWriteTheStatusAtTheBottom() throws Exception {
    PidsLayout layout = PidsFixtures.builtInLayout("platform-2x1");
    Label pending = Label.of(new Names("站台待定", "Platform TBD"), Tone.AMBER);

    BufferedImage plain =
        renderer.renderStopList(layout, stopListView(countdown().arrival(), Optional.empty(), 3));
    BufferedImage flagged =
        renderer.renderStopList(
            layout, stopListView(countdown().arrival(), Optional.of(pending), 3));

    assertEquals(0, countColor(plain, 4, 236, 90, 12, PidsTheme.DARK.amber()));
    assertTrue(countColor(flagged, 4, 236, 90, 12, PidsTheme.DARK.amber()) > 0);
  }

  /** 分钟数伸到色牌上时改用小字号：色牌（32–72）里不出现分钟数的白字。 */
  @Test
  void longMinutesDoNotRunIntoTheBadge() throws Exception {
    PidsLayout layout = PidsFixtures.builtInLayout("platform-2x1");
    Arrival late = new Arrival(ArrivalMode.COUNTDOWN, 105, Tone.NORMAL, Optional.empty());

    BufferedImage image = renderer.renderStopList(layout, stopListView(late, Optional.empty(), 3));

    assertEquals(0, countColor(image, 32, 2, 40, 24, PidsTheme.DARK.text()));
    assertTrue(countColor(image, 73, 2, 51, 24, PidsTheme.DARK.text()) > 0, "分钟数照样写出");
  }

  /** 终点下面一行的标签按英文加宽：“Cancelled”整个落在红色块里，说明文字从色块右边起。 */
  @Test
  void noteTagsWidenForLongEnglish() throws Exception {
    PidsLayout layout = PidsFixtures.builtInLayout("platform-2x1");
    PidsLayout.StopList list = layout.stopList().orElseThrow();
    PidsStopListView base = stopListView(countdown().arrival(), Optional.empty(), 3);
    PidsStopListView view =
        new PidsStopListView(
            base.theme(),
            base.clock(),
            base.platforms(),
            base.train(),
            Optional.of(
                new PidsStopListView.Note(
                    new Names("取消", "Cancelled"),
                    PidsTheme.DARK.red(),
                    "南渡 21:41",
                    Optional.empty(),
                    "Nam Toa")),
            0,
            base.labels(),
            base.bandColors());

    BufferedImage image = renderer.renderStopList(layout, view);

    int box = list.noteHeight();
    int tagRight = list.x() + list.inset() + box;
    assertTrue(
        countColor(image, tagRight, list.noteTop(), 8, box, PidsTheme.DARK.red()) > 0, "色块比见方宽");
    assertEquals(
        PidsTheme.DARK.red(),
        rgb(image, list.x() + list.inset(), list.noteTop() + box - 1),
        "色块左下角仍是底色，英文没有伸出左缘");
  }

  /** 竖屏的安全提示页：图标块在上方居中，标题在下方，色带不动。 */
  @Test
  void portraitScreensStackTheNotice() throws Exception {
    PidsLayout layout = PidsFixtures.builtInLayout("platform-2x1");
    PidsNoticeView notice =
        new PidsNoticeView(
            PidsTheme.DARK,
            PidsNotice.PASSING,
            new Names("列车通过", "Train passing"),
            new Names("请勿靠近站台边缘", "Stay back from the platform edge"),
            List.of(WS));

    BufferedImage image = renderer.renderNotice(layout, notice);

    assertEquals(128, image.getWidth());
    assertEquals(256, image.getHeight());
    assertTrue(countColor(image, 32, 0, 64, 128, PidsTheme.DARK.amber()) > 64 * 30, "警示色图标块");
    assertTrue(countColor(image, 0, 120, 128, 120, PidsTheme.DARK.text()) > 0, "标题与说明在下方");
    assertEquals(WS, rgb(image, 64, 254), "色带");
  }

  /** 窄测试卡（2×1）：说明行放不下时折行写完，不截断。 */
  @Test
  void narrowTestCardsWrapTheirLines() throws Exception {
    PidsTestCard card =
        new PidsTestCard(
            new Names("站台屏待配置", "Screen not configured"),
            List.of("车站：新笛矢 · 壑湖（HHU）· 站台 3"),
            "用配置棍右键调整",
            2,
            1);

    BufferedImage image = renderer.renderTestCard(card);

    // 标题改用 12 号：首行说明在 38–50，折到下一行在 52–64
    assertTrue(countColor(image, 8, 38, 112, 12, PidsTheme.LIGHT.text()) > 0);
    assertTrue(countColor(image, 8, 52, 112, 12, PidsTheme.LIGHT.text()) > 0, "放不下的部分折到下一行");
  }

  private static PidsStopListView stopListView(
      Arrival arrival, Optional<Label> status, int stopCount) {
    return stopListView(PidsTheme.DARK, arrival, status, stopCount);
  }

  private static PidsStopListView stopListView(
      PidsTheme theme, Arrival arrival, Optional<Label> status, int stopCount) {
    return stopListView(theme, arrival, status, stopCount, true);
  }

  private static PidsStopListView stopListView(
      PidsTheme theme, Arrival arrival, Optional<Label> status, int stopCount, boolean showVia) {
    List<PidsStopListView.Stop> stops = new ArrayList<>();
    for (int i = 0; i < stopCount; i++) {
      PidsStopListView.Kind kind =
          i == 0
              ? PidsStopListView.Kind.NEXT
              : showVia && i == 1
                  ? PidsStopListView.Kind.VIA
                  : i == stopCount - 1
                      ? PidsStopListView.Kind.TERMINAL
                      : PidsStopListView.Kind.STOP;
      stops.add(
          new PidsStopListView.Stop(new Names("站" + i, "Stop " + i), kind, WS, WS, List.of()));
    }
    return new PidsStopListView(
        theme,
        "21:40",
        List.of("2"),
        Optional.of(
            new PidsStopListView.Train(
                "train:t1",
                new Badge("WS", Optional.of("各停"), WS, false),
                new Names("南渡", "Nam Toa"),
                arrival,
                status,
                Optional.empty(),
                stops)),
        Optional.empty(),
        0,
        new PidsStopListView.Labels(
            new Names("分", "min"),
            new Names("暂无后续列车", "No further trains"),
            new Names("经由", "via"),
            new Names("直通", "thru")),
        List.of(WS));
  }

  private static PidsView.Row withRemark(PidsView.Row row, int color, String tag, String text) {
    Destination plain = row.destination();
    return new PidsView.Row(
        row.badge(),
        new Destination(
            plain.names(),
            plain.tone(),
            plain.struck(),
            Optional.of(
                new PidsView.Remark(
                    List.of(
                        new PidsView.RemarkPart(tag, color, List.of(text), Optional.empty()))))),
        row.platform(),
        row.arrival());
  }

  private static PidsView platformView(PidsTheme theme, List<PidsView.Row> rows) {
    return new PidsView(
        theme, "21:40", List.of("1"), Optional.empty(), List.of(), List.of(WS), rows, LABELS);
  }

  private static PidsView.Row countdown() {
    return new PidsView.Row(
        new Badge("WS", Optional.of("各停"), WS, false),
        new Destination(new Names("南渡", "Nam Toa"), Tone.NORMAL, false),
        new PlatformCell("1", false),
        new Arrival(
            ArrivalMode.COUNTDOWN,
            2,
            Tone.NORMAL,
            Optional.of(Label.of(new Names("准点", "On time"), Tone.NORMAL))));
  }

  private static PidsView.Row withArrival(PidsView.Row row, Arrival arrival) {
    return new PidsView.Row(row.badge(), row.destination(), row.platform(), arrival);
  }

  /**
   * 线路运行状况屏（大行）：每条线路一行面板色铺底，色牌在行内竖向居中；运行正常写绿字、不画色块、不写说明， 延误画琥珀色块（深字），停运画红色块（白字）；只有一页时不写页码。行从 118
   * 起，每行 84、间隔 2。
   */
  @Test
  void lineStatusRowsColourTheirStatus() {
    PidsLayout layout = PidsFixtures.builtInLayout("status-3x5");
    PidsTheme theme = PidsTheme.DARK;
    PidsLineStatusView view =
        statusView(
            true,
            0,
            1,
            statusRow("WS", "浦蓝线", PidsLineStatusView.Style.GOOD, Optional.empty()),
            statusRow(
                "MT",
                "大都会线",
                PidsLineStatusView.Style.AMBER,
                Optional.of(new Names("晚点最多 8 分钟", "Up to 8 min late"))),
            statusRow(
                "DS",
                "探索线",
                PidsLineStatusView.Style.RED,
                Optional.of(new Names("主城湾—海兴 暂停运营", "No service Spawn Bay – Hai Hsing"))));

    BufferedImage image = renderer.renderLineStatus(layout, view);

    assertEquals(640, image.getWidth());
    assertEquals(384, image.getHeight());
    assertEquals(theme.panel(), rgb(image, 5, 119), "第一行面板");
    assertEquals(theme.background(), rgb(image, 5, 203), "行间距露出底色");
    assertEquals(WS, rgb(image, 13, 139), "色牌在行内竖向居中：(84 - 44) / 2 = 20");
    assertTrue(countColor(image, 300, 118, 140, 84, theme.green()) > 0, "运行正常写绿字");
    assertEquals(0, countColor(image, 292, 118, 156, 84, theme.amber()), "运行正常不画色块");
    assertEquals(0, countColor(image, 456, 118, 172, 84, theme.text()), "运行正常不写说明");
    assertEquals(theme.amber(), rgb(image, 293, 223), "延误画琥珀色块");
    assertTrue(countColor(image, 300, 222, 140, 48, PidsTheme.INK) > 0, "亮黄底上写深字");
    assertTrue(countColor(image, 456, 204, 172, 84, theme.text()) > 0, "延误写说明");
    assertEquals(theme.red(), rgb(image, 293, 309), "停运画红色块");
    assertTrue(countColor(image, 300, 308, 140, 48, PidsTheme.PAPER) > 0, "红底上写白字");
    assertEquals(0, countColor(image, 560, 70, 68, 14, theme.text()), "只有一页不写页码");
    assertTrue(countColor(image, 12, 24, 300, 36, theme.text()) > 0, "页标题");
    assertTrue(countColor(image, 580, 39, 48, 20, theme.text()) > 0, "右上角时钟");
  }

  /** 小行：多于一页时运营商名一行右侧写页码；中文线路名大字放不下时改用小一档字号，不压到状况列。 */
  @Test
  void compactLineStatusPagesAndShrinksLongLineNames() {
    PidsLayout layout = PidsFixtures.builtInLayout("status-3x5");
    PidsTheme theme = PidsTheme.DARK;
    PidsLineStatusView view =
        statusView(
            false,
            0,
            2,
            statusRow("FRn", "新远洛克威支线延长线", PidsLineStatusView.Style.MUTED, Optional.empty()),
            statusRow("WS", "浦蓝线", PidsLineStatusView.Style.GOOD, Optional.empty()));

    BufferedImage image = renderer.renderLineStatus(layout, view);

    assertTrue(countColor(image, 590, 70, 38, 14, theme.text()) > 0, "页码 1/2 靠右");
    int[] longName = textRows(image, 96, 118, 186, 50, theme.text());
    int[] shortName = textRows(image, 96, 170, 186, 50, theme.text());
    assertTrue(longName[1] - longName[0] < 20, () -> "长名改用 20 号: " + Arrays.toString(longName));
    assertTrue(shortName[1] - shortName[0] >= 20, () -> "短名用 24 号: " + Arrays.toString(shortName));
    assertEquals(0, countColor(image, 286, 118, 6, 50, theme.text()), "线路名不压到状况列");
    assertEquals(theme.panel(), rgb(image, 5, 118 + 52), "第二行在 52 之后");
  }

  /** 按运营商轮播：右侧按轮播顺序列出各家代码标签，轮到的那家反白；标签太宽时只画轮到的那家。 */
  @Test
  void aRotatingLineStatusTagsEachOperatorAndHighlightsTheOneShown() {
    PidsLayout layout = PidsFixtures.builtInLayout("status-3x5");
    PidsLineStatusView single =
        statusView(
            false, 0, 2, statusRow("WS", "浦蓝线", PidsLineStatusView.Style.GOOD, Optional.empty()));

    BufferedImage plain = renderer.renderLineStatus(layout, single);
    BufferedImage tagged =
        renderer.renderLineStatus(layout, rotating(single, List.of("SURN", "SURC", "SURW"), 1));
    List<String> many =
        java.util.stream.IntStream.rangeClosed(1, 8).mapToObj(i -> "SURCENTRAL" + i).toList();
    BufferedImage crowded = renderer.renderLineStatus(layout, rotating(single, many, 3));

    int x = 320;
    int top = 64;
    int width = 308;
    int height = 24;
    int muted = PidsTheme.DARK.muted();
    int text = PidsTheme.DARK.text();
    assertTrue(
        countColor(tagged, x, top, width, height, text)
            > countColor(plain, x, top, width, height, text) + 300,
        "轮到的那家反白（页码写进它的标签）");
    assertTrue(
        countColor(tagged, x, top, width, height, muted)
            > countColor(plain, x, top, width, height, muted),
        "另外两家描边灰字");
    assertTrue(countColor(crowded, x, top, width, height, text) > 300, "标签太宽：仍画轮到的那家");
    assertEquals(0, countColor(crowded, x, top, width, height, muted), "标签太宽：其余几家不画");

    BufferedImage oversized =
        renderer.renderLineStatus(layout, rotating(single, List.of("SURC", "S".repeat(120)), 1));
    for (int y = top; y < top + height; y++) {
      for (int px = 0; px < plain.getWidth(); px++) {
        assertEquals(rgb(plain, px, y), rgb(oversized, px, y), "一个标签也放不下：照不轮播写页码");
      }
    }
  }

  private static PidsLineStatusView rotating(
      PidsLineStatusView view, List<String> rotation, int index) {
    return new PidsLineStatusView(
        view.theme(),
        view.clock(),
        view.title(),
        view.operator(),
        view.labels(),
        view.rows(),
        view.roomy(),
        view.page(),
        view.pages(),
        rotation,
        index);
  }

  @Test
  void anEmptyLineStatusSaysSo() {
    PidsLayout layout = PidsFixtures.builtInLayout("status-3x5");

    BufferedImage image = renderer.renderLineStatus(layout, statusView(true, 0, 1));

    assertTrue(countColor(image, 12, 118, 300, 84, PidsTheme.DARK.muted()) > 0, "第一行写暂无线路信息");
    assertEquals(PidsTheme.DARK.background(), rgb(image, 5, 210), "其余不画行");
  }

  private static PidsLineStatusView statusView(
      boolean roomy, int page, int pages, PidsLineStatusView.Row... rows) {
    return statusView(PidsTheme.DARK, roomy, page, pages, rows);
  }

  private static PidsLineStatusView statusView(
      PidsTheme theme, boolean roomy, int page, int pages, PidsLineStatusView.Row... rows) {
    return new PidsLineStatusView(
        theme,
        "21:40",
        new Names("线路运行状况", "Service status"),
        new Names("南城铁路", "SURcentral"),
        new PidsLineStatusView.Labels(
            new Names("线路", "Line"),
            new Names("运行状况", "Status"),
            new Names("说明", "Details"),
            new Names("暂无线路信息", "No line information")),
        List.of(rows),
        roomy,
        page,
        pages);
  }

  private static PidsLineStatusView.Row statusRow(
      String code, String name, PidsLineStatusView.Style style, Optional<Names> detail) {
    return new PidsLineStatusView.Row(
        new PidsView.LineChip(
            code, code.equals("WS") ? WS : 0xD920D9, new Names(name, code + " Line")),
        new Names("状况", "Status"),
        style,
        detail);
  }

  /** 区域里 {@code color} 色像素所在的最上一行与最下一行（绝对坐标）；没有时为 {@code [MAX, MIN]}。 */
  private static int[] textRows(
      BufferedImage image, int x, int y, int width, int height, int color) {
    int top = Integer.MAX_VALUE;
    int bottom = Integer.MIN_VALUE;
    for (int dy = 0; dy < height; dy++) {
      for (int dx = 0; dx < width; dx++) {
        if (rgb(image, x + dx, y + dy) == color) {
          top = Math.min(top, y + dy);
          bottom = Math.max(bottom, y + dy);
        }
      }
    }
    return new int[] {top, bottom};
  }

  private static int rgb(BufferedImage image, int x, int y) {
    return image.getRGB(x, y) & 0xFFFFFF;
  }

  private static int[] pixels(BufferedImage image) {
    return image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
  }

  /** 区域里 {@code upper} 色像素正下方紧挨着 {@code lower} 色像素的处数。 */
  private static int stacked(
      BufferedImage image, int x, int y, int width, int height, int upper, int lower) {
    int count = 0;
    for (int dx = 0; dx < width; dx++) {
      for (int dy = 0; dy + 1 < height; dy++) {
        if (rgb(image, x + dx, y + dy) == upper && rgb(image, x + dx, y + dy + 1) == lower) {
          count++;
        }
      }
    }
    return count;
  }

  private static int countColor(
      BufferedImage image, int x, int y, int width, int height, int color) {
    int count = 0;
    for (int dx = 0; dx < width; dx++) {
      for (int dy = 0; dy < height; dy++) {
        if (rgb(image, x + dx, y + dy) == color) {
          count++;
        }
      }
    }
    return count;
  }
}
