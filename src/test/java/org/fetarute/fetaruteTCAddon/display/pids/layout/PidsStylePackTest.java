package org.fetarute.fetaruteTCAddon.display.pids.layout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.fetarute.fetaruteTCAddon.display.pids.PidsGlyphForm;
import org.fetarute.fetaruteTCAddon.display.pids.PidsSettings;
import org.fetarute.fetaruteTCAddon.display.pids.campaign.anniversary.AnniversaryCampaign;
import org.fetarute.fetaruteTCAddon.display.pids.fixtures.PidsFixtures;
import org.fetarute.fetaruteTCAddon.display.pids.fixtures.SignalboxFixtures;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsFonts;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsRenderer;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsTheme;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsBulletinView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsCampaignView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsDivisionView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsNotice;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsNoticeView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsVacancyView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Names;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsVocabulary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 直接解析构建产物，避免内置 YAML 回退把错误掩盖。 */
class PidsStylePackTest {
  private static final String PAGE =
      """
      <screen name="样例" rows="1" cols="3">
        <clock class="time" x="4" y="5"/>
      </screen>
      """;

  @Test
  void classicMatchesEveryLegacyLayoutAndBothPalettes() throws IOException {
    try (var in = getClass().getResourceAsStream("/pids/style/classic.zip")) {
      var pack = PidsStylePack.read(in);
      assertEquals("classic", pack.id());
      assertEquals(PidsTheme.DARK, pack.dark());
      assertEquals(PidsTheme.LIGHT, pack.light());
      assertEquals(PidsLayoutRegistry.BUILT_IN.size(), pack.pages().size());
      for (String id : PidsLayoutRegistry.BUILT_IN) {
        assertEquals(PidsFixtures.builtInLayout(id), pack.pages().get(id), id);
      }
    }
  }

  @Test
  void changesOnlyTheSelectedPageAndKeepsLastGoodPack(@TempDir Path dir) throws IOException {
    var registry =
        new PidsLayoutRegistry(
            dir.resolve("layouts"),
            getClass().getClassLoader()::getResourceAsStream,
            Logger.getAnonymousLogger());
    var zip = Files.createDirectories(dir.resolve("style")).resolve("demo.zip");
    Files.write(zip, archive("pages/platform.xml", PAGE));
    registry.reload();
    var demo = registry.find("demo--platform").orElseThrow();
    assertEquals(new PidsLayout.Clock(4, 5, 24, PidsLayout.Align.LEFT), demo.widgets().get(0));
    assertEquals(0x123456, registry.theme(demo, true).background());
    assertEquals(PidsTheme.LIGHT, registry.theme(demo, false));
    assertEquals(PidsTheme.DARK, registry.theme(registry.find("platform-1x3").orElseThrow(), true));
    Files.write(zip, archive("pages/platform.xml", PAGE.replace("y=\"5\"", "y=\"500\"")));
    registry.reload();
    assertEquals(demo, registry.find(demo.id()).orElseThrow());
    Files.delete(zip);
    registry.reload();
    assertTrue(registry.find(demo.id()).isEmpty());
  }

  @Test
  void invalidArchivesAreRejected() throws IOException {
    for (byte[] zip :
        new byte[][] {
          archive("../platform.xml", PAGE),
          archive("pages/a.xml", "<!DOCTYPE screen>" + PAGE),
          archive("pages/a.xml", " ".repeat(1024 * 1024))
        }) {
      assertThrows(IOException.class, () -> PidsStylePack.read(new ByteArrayInputStream(zip)));
    }
  }

  /** 非法字段、嵌套循环、越界与零间隔都应在加载阶段被拒绝。 */
  @Test
  void invalidBindingsCannotReachTheRenderer() throws IOException {
    for (String body :
        java.util.List.of(
            "<text width='80'>{train.destination.primary}</text>",
            "<text width='80'>{station.bad}</text>",
            "<text width='80'>{clock</text>",
            "<text width='80' color='{train.line.color}'>A</text>",
            "<text width='80' size='11'>A</text>",
            "<text width='80' overflow='scroll'>A</text>",
            "<text width='80' min-size='20'>A</text>",
            "<text width='80' min-size='11'>A</text>",
            "<repeat items='{departures}' offset='31' limit='2' height='20'><text width='20'>X</text></repeat>",
            "<repeat items='{departures}' offset='1' limit='1' height='20' page-seconds='5'><text width='20'>X</text></repeat>",
            "<repeat items='{departures}' limit='2' height='20' page-seconds='0'><rect width='1' height='1'/></repeat>",
            "<repeat items='{departures}' limit='2' height='20'><repeat items='{departures}' limit='1' height='20'><text width='10'>X</text></repeat></repeat>",
            "<column y='120'><text width='20'>{clock}</text></column>")) {
      byte[] zip = archive("pages/bad.xml", "<screen rows='1' cols='3'>" + body + "</screen>");
      assertThrows(
          IOException.class, () -> PidsStylePack.read(new ByteArrayInputStream(zip)), body);
    }
  }

  /** 直接检查 ZIP 内容，以免缺页后默认组件让等价测试意外通过。 */
  @Test
  void classicIncludesAllSlides() throws IOException {
    try (var zip =
        new java.util.zip.ZipInputStream(
            getClass().getResourceAsStream("/pids/style/classic.zip"))) {
      var paths = new java.util.HashSet<String>();
      for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
        paths.add(entry.getName());
      }
      for (var kind : PidsSlide.Kind.values()) {
        assertTrue(
            paths.contains("slides/" + kind.name().toLowerCase(java.util.Locale.ROOT) + ".xml"),
            kind.name());
      }
    }
  }

  /** 覆盖指定尺寸，保留其他尺寸的通用模板和未覆盖的原生副页。 */
  @Test
  void customSlideUsesBoundLanguageAndSizeOverride() throws IOException {
    var pack =
        PidsStylePack.read(
            new ByteArrayInputStream(
                archive(
                    Map.of(
                        "pages/main.xml",
                        PAGE,
                        "pages/wide.xml",
                        PAGE.replace("cols=\"3\"", "cols=\"4\""),
                        "slides/courtesy.xml",
                        "<slide><notice/></slide>",
                        "slides/1x3/courtesy.xml",
                        "<slide><rect width='384' height='18' color='info'/><column><text width='180'>{title.primary}</text><text width='180'>{body.secondary}</text></column></slide>",
                        "slides/passing.xml",
                        "<slide><notice icon-side='right' title-size='20'/></slide>"))));
    var layout = pack.pages().get("demo--main");
    assertEquals(
        1, pack.pages().get("demo--wide").slides().get(PidsSlide.Kind.COURTESY).layers().size());
    assertEquals(
        PidsSlide.defaults().get(PidsSlide.Kind.DIVISION),
        layout.slides().get(PidsSlide.Kind.DIVISION));
    var renderer = new PidsRenderer(PidsFonts.builtIn(PidsGlyphForm.ZH_HANS));
    var theme = PidsTheme.DARK;
    var title = new Names("先下后上", "Wait");
    var body = new Names("候车", "Stay back");
    var image =
        renderer.renderNotice(
            layout, new PidsNoticeView(theme, PidsNotice.ORDER, title, body, List.of()));
    assertEquals(theme.info(), image.getRGB(300, 0) & 0xffffff);
    assertTrue(
        java.util.Arrays.stream(image.getRGB(0, 12, 180, 12, null, 0, 180))
            .anyMatch(rgb -> (rgb & 0xffffff) == theme.text()));
    var warning =
        renderer.renderNotice(
            layout, new PidsNoticeView(theme, PidsNotice.PASSING, title, body, List.of()));
    assertEquals(theme.amber(), warning.getRGB(289, 36) & 0xffffff);
  }

  /** 验证 XML 改变车厢位置、间隔，空位等级仍按视图，车头在右时顺序相反。 */
  @Test
  void carGeometryPreservesSeatLevelsAndOrientation() throws IOException {
    var pack =
        PidsStylePack.read(
            new ByteArrayInputStream(
                archive(
                    Map.of(
                        "pages/main.xml",
                        PAGE,
                        "slides/vacancy.xml",
                        "<slide><text width='128'>{cars.count} {destination.secondary}</text><car-list y='52' height='20' inset='4' gap='6'><car><text size='10'>#{car.number} {car.vacant}</text></car></car-list></slide>"))));
    var layout = pack.pages().get("demo--main");
    var theme = PidsTheme.DARK;
    var view =
        new PidsVacancyView(
            theme,
            new PidsView.Badge("WS", Optional.empty(), 0x123456, false),
            new Names("大港城", "Port"),
            new PidsView.Arrival(
                PidsView.ArrivalMode.COUNTDOWN, 3, PidsView.Tone.NORMAL, Optional.empty()),
            List.of(
                new PidsVacancyView.Car(PidsVacancyView.Level.FEW, 0),
                new PidsVacancyView.Car(PidsVacancyView.Level.MANY, 9)),
            Optional.of(PidsVacancyView.Front.RIGHT),
            new PidsVocabulary(SignalboxFixtures.language("zh_CN")).vacancyLabels(),
            List.of());
    var image =
        new PidsRenderer(PidsFonts.builtIn(PidsGlyphForm.ZH_HANS)).renderVacancy(layout, view);
    var cars = (PidsSlide.Cars) layout.slides().get(PidsSlide.Kind.VACANCY).layers().get(1);
    assertEquals("#2 9", cars.label().resolve(2, "9"));
    assertEquals(theme.green(), image.getRGB(160, 54) & 0xffffff);
    assertEquals(theme.red(), image.getRGB(210, 54) & 0xffffff);
    assertEquals(theme.background(), image.getRGB(160, 49) & 0xffffff);
    assertEquals(theme.muted(), image.getRGB(160, 75) & 0xffffff);
  }

  /** 同一列车统一缩字。车头在左右两端时，窄车厢的小窗与两位数之间都应看得到车身底色。 */
  @Test
  void vacancyFitsWholeTrainAndKeepsFrontWindowClear() throws IOException {
    var pack =
        PidsStylePack.read(
            new ByteArrayInputStream(
                archive(
                    Map.of(
                        "pages/main.xml",
                        PAGE,
                        "slides/vacancy.xml",
                        "<slide><car-list y='44' height='28' center-ink='true'><car><text size='20' fit='uniform'>{car.vacant}</text></car></car-list></slide>"))));
    var layout = pack.pages().get("demo--main");
    var renderer = new PidsRenderer(PidsFonts.builtIn(PidsGlyphForm.ZH_HANS));
    var theme = PidsTheme.DARK;
    var labels = new PidsVocabulary(SignalboxFixtures.language("zh_CN")).vacancyLabels();
    for (var front : PidsVacancyView.Front.values()) {
      for (int count : List.of(12, 16)) {
        var cars = new java.util.ArrayList<PidsVacancyView.Car>();
        for (int i = 0; i < count; i++) {
          cars.add(new PidsVacancyView.Car(PidsVacancyView.Level.MANY, i % 2 == 0 ? 12 : 9));
        }
        var view =
            new PidsVacancyView(
                theme,
                new PidsView.Badge("WS", Optional.empty(), 0x123456, false),
                new Names("海湾", "Bay"),
                new PidsView.Arrival(
                    PidsView.ArrivalMode.COUNTDOWN, 3, PidsView.Tone.NORMAL, Optional.empty()),
                cars,
                Optional.of(front),
                labels,
                List.of());
        var image = renderer.renderVacancy(layout, view);
        if (count == 12) {
          int window = front == PidsVacancyView.Front.LEFT ? 11 : 367;
          for (int x = window; x < window + 6; x++) {
            assertEquals(theme.background(), image.getRGB(x, 47) & 0xffffff);
            assertEquals(theme.green(), image.getRGB(x, 50) & 0xffffff);
          }
        } else {
          // 每节宽 19 像素，第二、三节的 9 和 12 应同高且居中。
          int previousHeight = 0;
          for (int x : List.of(33, 56)) {
            int top = 72, bottom = 43;
            for (int y = 44; y < 72; y++) {
              for (int i = x + 1; i < x + 18; i++) {
                if ((image.getRGB(i, y) & 0xffffff) != theme.green()) {
                  top = Math.min(top, y);
                  bottom = Math.max(bottom, y);
                }
              }
            }
            assertTrue(
                bottom >= top && bottom - top < 12 && Math.abs(top + bottom - 115) <= 1,
                top + "–" + bottom);
            int height = bottom - top + 1;
            if (previousHeight > 0) {
              assertEquals(previousHeight, height);
            }
            previousHeight = height;
          }
        }
      }
    }
  }

  /** 车厢底色和描边共用样式。车头小窗、空心段和两行目的地不受线路颜色的影响。 */
  @Test
  void divisionUsesConfiguredColorsAndCentersBothLabels() throws IOException {
    var theme = PidsTheme.DARK;
    var badge = new PidsView.Badge("WS", Optional.empty(), 0x70deee, false, 0xff99dd);
    var view =
        new PidsDivisionView(
            theme,
            badge,
            new Names("分行", "Division"),
            new PidsView.Arrival(
                PidsView.ArrivalMode.COUNTDOWN, 3, PidsView.Tone.NORMAL, Optional.empty()),
            List.of(
                new PidsDivisionView.Segment(4, new Names("海湾", "Bay"), false),
                new PidsDivisionView.Segment(4, new Names("大港城", "Port"), true)),
            Optional.of(PidsVacancyView.Front.LEFT),
            new Names("分", "min"),
            List.of());
    var renderer = new PidsRenderer(PidsFonts.builtIn(PidsGlyphForm.ZH_HANS));
    for (var sample :
        Map.of(
                "",
                badge.color(),
                "color='{train.line.color}'",
                badge.lineColor(),
                "class='cars'",
                theme.green(),
                "class='cars' color='#f8c370'",
                0xf8c370)
            .entrySet()) {
      var pack =
          PidsStylePack.read(
              new ByteArrayInputStream(
                  archive(
                      Map.of(
                          "pages/main.xml",
                          PAGE,
                          "slides/division.xml",
                          "<slide><car-list " + sample.getKey() + "/></slide>"))));
      var layout = pack.pages().get("demo--main");
      var image = renderer.renderDivision(layout, view);
      assertEquals(sample.getValue(), image.getRGB(11, 45) & 0xffffff);
      assertEquals(sample.getValue(), image.getRGB(333, 44) & 0xffffff);
      assertEquals(theme.background(), image.getRGB(14, 48) & 0xffffff);
      assertEquals(theme.background(), image.getRGB(340, 50) & 0xffffff);
      if (sample.getKey().startsWith("class")) {
        var cars = (PidsSlide.Cars) layout.slides().get(PidsSlide.Kind.DIVISION).layers().get(0);
        assertTrue(cars.centerInk());
        assertEquals(cars.color(), cars.withGeometry(65, 9, 18, 3).color());
        // 首段占 [10, 190)，中英文着色范围的中心最多相差半个像素。
        for (int color : List.of(theme.text(), theme.muted())) {
          int min = 190, max = -1;
          for (int y = 90; y < 128; y++) {
            for (int x = 10; x < 190; x++) {
              if ((image.getRGB(x, y) & 0xffffff) == color) {
                min = Math.min(min, x);
                max = Math.max(max, x);
              }
            }
          }
          assertTrue(max >= min && Math.abs(min + max - 199) <= 1, min + "–" + max);
        }
      }
    }
  }

  /** 车厢与站台线整行共用屏幕偶数坐标。反向分行仍保留空心段两侧的竖边和车头小窗。 */
  @Test
  void carDotsKeepBordersAndNarrowNumbers() throws IOException {
    var pack =
        PidsStylePack.read(
            new ByteArrayInputStream(
                archive(
                    Map.of(
                        "pages/main.xml", PAGE,
                        "slides/vacancy.xml",
                            "<slide><car-list y='44' height='28' dot-pitch='2' fill='outline' center-ink='true'><car><text size='20' fit='uniform'>{car.vacant}</text></car></car-list></slide>",
                        "slides/division.xml",
                            "<slide><car-list y='44' height='28' dot-pitch='2px' color='green'/></slide>"))));
    var layout = pack.pages().get("demo--main");
    var renderer = new PidsRenderer(PidsFonts.builtIn(PidsGlyphForm.ZH_HANS));
    var theme = PidsTheme.DARK;
    var badge = new PidsView.Badge("WS", Optional.empty(), 0x70deee, false);
    var title = new Names("海湾", "Bay");
    var arrival =
        new PidsView.Arrival(
            PidsView.ArrivalMode.COUNTDOWN, 3, PidsView.Tone.NORMAL, Optional.empty());
    var labels = new PidsVocabulary(SignalboxFixtures.language("zh_CN")).vacancyLabels();
    var front = Optional.of(PidsVacancyView.Front.RIGHT);
    var vacancy =
        renderer.renderVacancy(
            layout,
            new PidsVacancyView(
                theme,
                badge,
                title,
                arrival,
                java.util.Collections.nCopies(
                    16, new PidsVacancyView.Car(PidsVacancyView.Level.MANY, 12)),
                front,
                labels,
                List.of()));
    var division =
        renderer.renderDivision(
            layout,
            new PidsDivisionView(
                theme,
                badge,
                title,
                arrival,
                List.of(
                    new PidsDivisionView.Segment(4, title, false),
                    new PidsDivisionView.Segment(4, title, true)),
                front,
                labels.minutes(),
                List.of()));
    for (var frame : List.of(vacancy, division)) {
      for (int y = 44; y < 77; y++) {
        for (int x = 0; x < frame.getWidth(); x++) {
          if (((x | y) & 1) != 0) {
            assertEquals(theme.background(), frame.getRGB(x, y) & 0xffffff);
          }
        }
      }
      assertEquals(theme.muted(), frame.getRGB(8, 76) & 0xffffff);
    }
    // 九列灯中保留左边框、数字 1 和 2、右边框，数字之间留一列暗灯。
    for (int x : List.of(18, 22, 28, 30, 32, 34)) {
      assertEquals(theme.green(), vacancy.getRGB(x, 52) & 0xffffff);
    }
    assertEquals(theme.background(), vacancy.getRGB(26, 52) & 0xffffff);
    for (int x : List.of(10, 50, 340)) {
      assertEquals(theme.green(), division.getRGB(x, 54) & 0xffffff);
    }
    assertEquals(theme.background(), division.getRGB(30, 54) & 0xffffff);
    assertEquals(theme.background(), division.getRGB(368, 46) & 0xffffff);
  }

  /** 灯距只写一次。没有声明的副页、CSS 车厢和右下角的单格图元都使用逻辑坐标。 */
  @Test
  void packPitchControlsAllLayers() throws IOException {
    String meta = "<style id='demo' format='1' dot-pitch='2'/>";
    String page =
        "<screen rows='1' cols='3'><rect x='191' y='63' width='1' height='1' color='green'/></screen>";
    var pack =
        PidsStylePack.read(
            new ByteArrayInputStream(
                archive(
                    Map.of(
                        "pack.xml",
                        meta,
                        "pages/main.xml",
                        page,
                        "slides/division.xml",
                        "<slide><car-list class='cars' y='21' height='14'/></slide>"))));
    var layout = pack.pages().get("demo--main");
    assertEquals(192, layout.canvasWidth());
    assertEquals(64, layout.canvasHeight());
    assertTrue(layout.slides().values().stream().allMatch(PidsSlide::matrix));
    var car = (PidsSlide.Cars) layout.slides().get(PidsSlide.Kind.DIVISION).layers().get(0);
    assertEquals(21, car.y());
    assertEquals(1, car.dotPitch());
    assertEquals("green", car.color());
    var renderer = new PidsRenderer(PidsFonts.builtIn(PidsGlyphForm.ZH_HANS));
    var labels = new PidsVocabulary(SignalboxFixtures.language("zh_CN")).labels();
    var view =
        new PidsView(
            pack.dark(), "", List.of(), Optional.empty(), List.of(), List.of(), List.of(), labels);
    var image = renderer.render(layout, view);
    assertEquals(pack.dark().green(), image.getRGB(382, 126) & 0xffffff);
    assertEquals(pack.dark().background(), image.getRGB(383, 127) & 0xffffff);
    assertEquals(pack.dark().background(), image.getRGB(191, 63) & 0xffffff);
    for (var bad :
        List.of(
            Map.of("pack.xml", meta, "pages/main.xml", page.replace("191", "192")),
            Map.of("pack.xml", meta.replace("2", "3"), "pages/main.xml", page),
            Map.of(
                "pack.xml",
                meta,
                "pages/main.xml",
                page,
                "slides/campaign.xml",
                "<slide><line y='64' width='192'/></slide>"),
            Map.of(
                "pack.xml",
                meta,
                "pages/main.xml",
                page,
                "slides/division.xml",
                "<slide><car-list dot-pitch='1'/></slide>"))) {
      var bytes = archive(bad);
      assertThrows(IOException.class, () -> PidsStylePack.read(new ByteArrayInputStream(bytes)));
    }
  }

  /** 仅单页指定 matrix 的老包仍按地图像素解释配置，主页不变。 */
  @Test
  void legacyMatrixSlideUsesPixelCoordinates() throws IOException {
    var pack =
        PidsStylePack.read(
            new ByteArrayInputStream(
                archive(
                    Map.of(
                        "pages/main.xml",
                        PAGE,
                        "slides/campaign.xml",
                        "<slide variant='matrix'><text x='200' y='100' width='180' size='20'>{brand}</text></slide>"))));
    var layout = pack.pages().get("demo--main");
    assertEquals(384, layout.canvasWidth());
    var text = (PidsElement) layout.slides().get(PidsSlide.Kind.CAMPAIGN).layers().get(0);
    assertEquals(100, text.x());
    assertEquals(50, text.y());
    assertEquals(10, text.height());
  }

  /** 点阵副页从屏幕原点统一灯距，不能将局部车厢再配置为连续像素。 */
  @Test
  void matrixRequiresMatchingCarPitch() throws IOException {
    byte[] zip =
        archive(
            Map.of(
                "pages/main.xml",
                PAGE,
                "slides/division.xml",
                "<slide variant='matrix'><car-list dot-pitch='1'/></slide>"));
    assertThrows(IOException.class, () -> PidsStylePack.read(new ByteArrayInputStream(zip)));
  }

  /** 禁止用统一色覆盖余座分级，颜色拼错或使用无上下文的绑定应在加载时报告。 */
  @Test
  void carListRejectsInvalidStyle() throws IOException {
    for (String attr :
        List.of(
            "color='blue'",
            "color='#f00'",
            "color='{train.status.color}'",
            "center-ink='yes'",
            "dot-pitch='0'",
            "dot-pitch='3'",
            "fill='outline'",
            "color='green'")) {
      String slide = attr.equals("color='green'") ? "vacancy" : "division";
      byte[] zip =
          archive(
              Map.of(
                  "pages/main.xml",
                  PAGE,
                  "slides/" + slide + ".xml",
                  "<slide><car-list " + attr + "/></slide>"));
      assertThrows(
          IOException.class, () -> PidsStylePack.read(new ByteArrayInputStream(zip)), attr);
    }
  }

  /** 自定义活动页直接取活动文案，公告页复用排版器的分页正文。 */
  @Test
  void customCampaignAndBulletinUseLocalizedContent() throws IOException {
    var pack =
        PidsStylePack.read(
            new ByteArrayInputStream(
                archive(
                    Map.of(
                        "pages/main.xml", PAGE,
                        "slides/campaign.xml",
                            "<slide><text width='384'>{brand} {title.primary} {title.secondary} {period}</text><text y='18' width='384'>{body.secondary}</text></slide>",
                        "slides/bulletin.xml",
                            "<slide><text width='384'>{label.primary} {title.secondary} {page.number}/{page.count}</text><bulletin-body/></slide>"))));
    var layout = pack.pages().get("demo--main");
    var v = new PidsVocabulary(SignalboxFixtures.language("zh_CN"));
    var renderer = new PidsRenderer(PidsFonts.builtIn(PidsGlyphForm.ZH_HANS));
    var date = LocalDate.of(2026, 12, 1);
    var art =
        new AnniversaryCampaign()
            .art(v, new PidsSettings.CampaignSettings.Period(date, date.plusDays(30)));
    var theme = PidsTheme.DARK;
    var campaign = renderer.renderCampaign(layout, new PidsCampaignView(theme, art, "", List.of()));
    assertTrue(
        java.util.Arrays.stream(campaign.getRGB(0, 18, 384, 12, null, 0, 384))
            .anyMatch(pixel -> (pixel & 0xffffff) == theme.text()));
    var title = new Names("站台变更", "Platform change");
    var label = v.bulletinLabel(true);
    var pages =
        renderer
            .typesetBulletin(layout, label, title, new Names("请前往四站台", "Use Platform 4"))
            .pages();
    var bulletin =
        renderer.renderBulletin(
            layout,
            new PidsBulletinView(
                theme, true, label, title, pages.get(0), 0, pages.size(), List.of()));
    assertTrue(
        java.util.Arrays.stream(bulletin.getRGB(0, 46, 384, 24, null, 0, 384))
            .anyMatch(pixel -> (pixel & 0xffffff) == theme.text()));
  }

  @Test
  void invalidSlidesNeverReachTheCarousel() throws IOException {
    for (var entry :
        Map.of(
                "passing",
                "<notice/><rect width='384' height='128'/>",
                "division",
                "<car-list y='90'/>",
                "vacancy",
                "<car-list gap='99'/>",
                "courtesy",
                "<text width='30'>{cars.count}</text>",
                "bulletin",
                "<bulletin-header/>",
                "campaign",
                "<repeat items='{departures}' limit='2' height='10'><line/></repeat>",
                "unknown",
                "<notice/>")
            .entrySet()) {
      byte[] zip =
          archive(
              Map.of(
                  "pages/main.xml",
                  PAGE,
                  "slides/" + entry.getKey() + ".xml",
                  "<slide>" + entry.getValue() + "</slide>"));
      assertThrows(
          IOException.class,
          () -> PidsStylePack.read(new ByteArrayInputStream(zip)),
          entry.getKey());
    }
  }

  private static byte[] archive(String path, String page) throws IOException {
    return archive(Map.of(path, page));
  }

  private static byte[] archive(Map<String, String> files) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var out = new ZipOutputStream(bytes)) {
      var all = new java.util.LinkedHashMap<>(files);
      all.putIfAbsent("pack.xml", "<style id='demo' format='1'/>");
      all.put(
          "style.css",
          ".dark {background:#123456;} .time {size:24px; x:10px;} clock {size:12px;} .cars {color:green; center-ink:true;}");
      for (var file : all.entrySet()) {
        out.putNextEntry(new ZipEntry(file.getKey()));
        out.write(file.getValue().getBytes(StandardCharsets.UTF_8));
        out.closeEntry();
      }
    }
    return bytes.toByteArray();
  }
}
