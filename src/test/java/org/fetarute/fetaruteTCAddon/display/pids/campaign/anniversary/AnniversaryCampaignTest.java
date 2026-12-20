package org.fetarute.fetaruteTCAddon.display.pids.campaign.anniversary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.fetarute.fetaruteTCAddon.display.pids.PidsGlyphForm;
import org.fetarute.fetaruteTCAddon.display.pids.PidsSettings;
import org.fetarute.fetaruteTCAddon.display.pids.campaign.PidsCampaignArt;
import org.fetarute.fetaruteTCAddon.display.pids.campaign.PidsCampaigns;
import org.fetarute.fetaruteTCAddon.display.pids.fixtures.PidsFixtures;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsFonts;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsRenderer;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsTheme;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsCampaignView;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Names;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsVocabulary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** 十周年宣传页：登记与配置、文案、各种屏的版式。活动结束后随整个包一起删。 */
class AnniversaryCampaignTest {

  private static final int WS = 0x70DEEE;

  private static final PidsSettings.CampaignSettings.Period JANUARY =
      new PidsSettings.CampaignSettings.Period(LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 31));

  private static final AnniversaryArt ART =
      new AnniversaryArt(
          "Fetarute",
          new Names("十周年", "10th Anniversary"),
          new Names("感谢一路同行", "Thank you for travelling with us"),
          "2027 年 1 月");

  private final PidsRenderer renderer = new PidsRenderer(PidsFonts.builtIn(PidsGlyphForm.ZH_HANS));

  /** 已登记，内置 pids.yml 配的是 2027 年 1 月整月。 */
  @Test
  void isRegisteredForJanuary2027() throws Exception {
    assertTrue(
        PidsCampaigns.registered().stream()
            .anyMatch(campaign -> campaign.id().equals(AnniversaryCampaign.ID)));
    YamlConfiguration yaml = load("pids.yml");
    List<String> warnings = new ArrayList<>();
    Logger logger = Logger.getAnonymousLogger();
    logger.setUseParentHandlers(false);
    logger.addHandler(
        new java.util.logging.Handler() {
          @Override
          public void publish(java.util.logging.LogRecord record) {
            warnings.add(record.getMessage());
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        });
    PidsSettings settings = PidsSettings.parse(yaml, logger);
    assertEquals(JANUARY, settings.campaigns().periods().get(AnniversaryCampaign.ID));
    assertTrue(warnings.isEmpty(), warnings::toString);
  }

  /** 英文版把标题与致谢拆成上下两行，以适应站台屏单块地图的宽度。 */
  private static List<Arguments> localizedArt() {
    return List.of(
        Arguments.of("zh_CN", ART, "2028 年 2 月"),
        Arguments.of(
            "en_US",
            new AnniversaryArt(
                "Fetarute",
                new Names("10th", "Anniversary"),
                new Names("Thank you", "for travelling with us"),
                "1/2027"),
            "2/2028"));
  }

  /** 两种内置语言均须提供全部文案，月份跟随活动第一天，不能写死在模板里。 */
  @ParameterizedTest(name = "{0}")
  @MethodSource("localizedArt")
  void textsComeFromTheLanguageFile(String locale, AnniversaryArt expected, String nextPeriod)
      throws Exception {
    YamlConfiguration lang = load("lang/" + locale + ".yml");
    List<String> missing = new ArrayList<>();
    PidsVocabulary vocabulary =
        new PidsVocabulary(
            key -> {
              String value = lang.getString(key);
              if (value == null) {
                missing.add(key);
                return key;
              }
              return value;
            });

    PidsCampaignArt art = new AnniversaryCampaign().art(vocabulary, JANUARY);

    assertTrue(missing.isEmpty(), missing::toString);
    assertEquals(expected, art);
    assertEquals(
        nextPeriod,
        ((AnniversaryArt)
                new AnniversaryCampaign()
                    .art(
                        vocabulary,
                        new PidsSettings.CampaignSettings.Period(
                            LocalDate.of(2028, 2, 1), LocalDate.of(2028, 2, 29))))
            .period());
  }

  /** 站台屏标志在第一块、活动月份在最后一块；竖屏与 3×5 都放得下。 */
  @Test
  void fitsEveryShapeOfScreen() {
    for (PidsTheme theme : List.of(PidsTheme.DARK, PidsTheme.LIGHT)) {
      BufferedImage wide = render("platform-1x3", theme);
      int plate = theme == PidsTheme.DARK ? 0xE6E6E6 : 0x333333;
      int accent = theme == PidsTheme.DARK ? 0x00A99D : 0x00776E;
      assertTrue(countColor(wide, 28, 24, 72, 72, plate) > 2000, "标志在第一块");
      assertTrue(countColor(wide, 28, 24, 72, 72, accent) > 0, "标志里的短横");
      assertEquals(0, countColor(wide, 0, 0, 28, 120, plate), "标志不出框");
      assertTrue(countColor(wide, 136, 26, 112, 68, theme.text()) > 0, "标题");
      assertTrue(countColor(wide, 264, 26, 112, 68, accent) > 0, "活动月份");
    }

    BufferedImage portrait = render("platform-2x1", PidsTheme.DARK);
    assertTrue(countColor(portrait, 28, 0, 72, 120, 0xE6E6E6) > 1000, "竖屏标志在上");

    BufferedImage hall = render("station-3x5", PidsTheme.DARK);
    assertTrue(countColor(hall, 0, 0, 640, 376, 0xE6E6E6) > 8000, "3×5 用原尺寸标志");
    assertTrue(countColor(hall, 0, 0, 640, 376, 0x00A99D) > 0, "名称与活动月份");
  }

  private BufferedImage render(String layout, PidsTheme theme) {
    return renderer.renderCampaign(
        PidsFixtures.builtInLayout(layout), new PidsCampaignView(theme, ART, "", List.of(WS)));
  }

  private static YamlConfiguration load(String name) throws Exception {
    YamlConfiguration yaml = new YamlConfiguration();
    try (InputStreamReader reader =
        new InputStreamReader(
            Objects.requireNonNull(
                AnniversaryCampaignTest.class.getClassLoader().getResourceAsStream(name)),
            StandardCharsets.UTF_8)) {
      yaml.load(reader);
    }
    return yaml;
  }

  private static int countColor(
      BufferedImage image, int x, int y, int width, int height, int color) {
    int count = 0;
    for (int dx = 0; dx < width; dx++) {
      for (int dy = 0; dy < height; dy++) {
        if ((image.getRGB(x + dx, y + dy) & 0xFFFFFF) == color) {
          count++;
        }
      }
    }
    return count;
  }
}
