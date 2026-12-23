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
      all.put("pack.xml", "<style id='demo' format='1'/>");
      all.put(
          "style.css", ".dark {background:#123456;} .time {size:24px; x:10px;} clock {size:12px;}");
      for (var file : all.entrySet()) {
        out.putNextEntry(new ZipEntry(file.getKey()));
        out.write(file.getValue().getBytes(StandardCharsets.UTF_8));
        out.closeEntry();
      }
    }
    return bytes.toByteArray();
  }
}
