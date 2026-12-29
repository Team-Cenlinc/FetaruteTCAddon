package org.fetarute.fetaruteTCAddon.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentIteratorType;
import net.kyori.adventure.text.KeybindComponent;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.configuration.file.YamlConfiguration;
import org.fetarute.fetaruteTCAddon.company.model.LineServiceType;
import org.fetarute.fetaruteTCAddon.company.model.RoutePatternType;
import org.fetarute.fetaruteTCAddon.drive.crew.CallerRole;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public final class LocaleManagerTest {

  private static final Set<String> BOOLEAN_KEYS = Set.of("true", "false");

  @Test
  void enumTextShouldResolveLocalizedValues(@TempDir Path tempDir) throws Exception {
    Path langDir = tempDir.resolve("lang");
    Files.createDirectories(langDir);

    // 写入一个最小语言文件，避免依赖真实插件 dataFolder。
    // LocaleManager 会把内置模板缺失键合并进来，因此这里只需要提供 prefix 即可。
    Files.writeString(langDir.resolve("zh_CN.yml"), "prefix: \"\"\n", StandardCharsets.UTF_8);

    LoggerManager logger = new LoggerManager(Logger.getLogger("LocaleManagerTest"));
    logger.setDebugEnabled(false);

    LocaleManager.LocaleAccess access =
        new LocaleManager.LocaleAccess(tempDir.toFile(), logger, (path, replace) -> {});
    LocaleManager locale = new LocaleManager(access, "zh_CN", logger);
    locale.reload();

    assertEquals("地铁", locale.enumText("enum.line-service-type", LineServiceType.METRO));
    assertEquals("快速", locale.enumText("enum.route-pattern-type", RoutePatternType.RAPID));

    // 未知前缀应回退到枚举 name()
    assertEquals("RAPID", locale.enumText("enum.unknown", RoutePatternType.RAPID));

    // 纯文本键读取（用于 list/status 等占位符）
    assertEquals("生效", locale.text("command.graph.edge.list.status.active"));
  }

  /** 所有手册分页后正文必须完整，列检每个步骤应能单页读完。 */
  @ParameterizedTest
  @ValueSource(strings = {"zh_CN", "en_US"})
  void handbookLayout(String localeTag) throws Exception {
    var handbook = bundled("lang/" + localeTag + ".yml").getConfigurationSection("drive.handbook");
    assertNotNull(handbook);
    var plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText();
    var mini = net.kyori.adventure.text.minimessage.MiniMessage.miniMessage();
    int steps = 0;
    for (String key : handbook.getKeys(true)) {
      if (!key.contains(".page-")) {
        continue;
      }
      var source = mini.deserialize(Objects.requireNonNull(handbook.getString(key), key));
      var pages = BookLayout.readingPages(source);
      assertEquals(
          plain.serialize(source),
          String.join("", pages.stream().map(plain::serialize).toList()),
          key);
      if (key.startsWith("inspector.")) {
        assertEquals(1, pages.size(), key);
        steps++;
      }
    }
    assertEquals(5, steps);
  }

  /** 旧文案清单里的每个键都还在内置语言文件里，且旧值与现在的文案不同（否则换了也白换）。 */
  @ParameterizedTest
  @ValueSource(strings = {"zh_CN", "en_US"})
  void supersededListMatchesTheBundledLocale(String localeTag) throws Exception {
    YamlConfiguration bundled = bundled("lang/" + localeTag + ".yml");
    YamlConfiguration superseded = bundled("lang-superseded/" + localeTag + ".yml");

    for (String key : superseded.getKeys(true)) {
      if (superseded.isConfigurationSection(key)) {
        continue;
      }
      assertTrue(bundled.isString(key), () -> key + " 不在内置语言文件里");
      assertFalse(superseded.getStringList(key).isEmpty(), key);
      assertFalse(superseded.getStringList(key).contains(bundled.getString(key)), key);
    }
  }

  /** 出入库随运营交路出票这一设置只有一个叫法，与出车计划里显示的“按运营交路调度”一致。 */
  @Test
  void dispatchByOperationUsesOneTerm() throws Exception {
    YamlConfiguration bundled = bundled("lang/zh_CN.yml");
    String term = bundled.getString("command.spawn.dispatch-by-operation");

    assertEquals("按运营交路调度", term);
    for (String key :
        List.of(
            "command.route.info.dispatch-by-operation",
            "command.route.validate.dispatch-by-operation-type",
            "command.route.set.batch-skipped-operation")) {
      assertTrue(bundled.getString(key, "").contains(term), key);
    }
    bundled
        .getValues(true)
        .forEach(
            (key, value) ->
                assertFalse(value instanceof String text && text.contains("随运营交路"), key));
  }

  /** 自动闭塞诊断的双语文案必须位于命令根目录，避免误嵌入乘务命令并覆盖原有文案。 */
  @ParameterizedTest
  @ValueSource(strings = {"zh_CN", "en_US"})
  void automaticBlockDiagnosticsAreAvailableInBothLocales(String localeTag) throws Exception {
    YamlConfiguration yaml = bundled("lang/" + localeTag + ".yml");
    for (String suffix :
        List.of(
            "status",
            "running",
            "idle",
            "disabled",
            "unavailable",
            "counters",
            "failure",
            "geometry")) {
      assertTrue(yaml.isString("command.health.auto-block." + suffix), localeTag + ": " + suffix);
    }
    for (String suffix :
        List.of(
            "empty",
            "header",
            "entry",
            "hint",
            "next",
            "unknown-time",
            "geometry-summary",
            "geometry-hint",
            "reason.track",
            "reason.sign",
            "reason.geometry-waiting",
            "reason.geometry-missing",
            "reason.geometry-changed",
            "reason.geometry-unreadable")) {
      assertTrue(yaml.isString("command.graph.rebuild." + suffix), localeTag + ": " + suffix);
    }
    assertTrue(yaml.isString("command.graph.help.entry-rebuild"));
    assertTrue(yaml.isString("command.graph.debugstick.auto-block.status.geometry_unverified"));
    assertTrue(yaml.isString("drive.guard.command.player-only"));
  }

  /** 临时封锁到期会缩短预览有效期，两种语言都要显示实际剩余秒数和确认命令。 */
  @ParameterizedTest
  @ValueSource(strings = {"zh_CN", "en_US"})
  void localGraphConfirmationShowsRemainingSecondsAndCommand(String localeTag) throws Exception {
    String prompt = builtIn(localeTag).getString("command.graph.local.confirm");
    assertNotNull(prompt, localeTag);
    assertTrue(prompt.contains("<seconds>"), localeTag);
    assertTrue(prompt.contains("<command>"), localeTag);
  }

  /** 缺道岔牌子的提示两种语言都有，并指明补设命令。 */
  @ParameterizedTest
  @ValueSource(strings = {"zh_CN", "en_US"})
  void missingSwitcherWarningIsAvailableInBothLocales(String localeTag) throws Exception {
    YamlConfiguration yaml = bundled("lang/" + localeTag + ".yml");
    for (String suffix : List.of("header", "entry", "more")) {
      assertTrue(
          yaml.isString("command.graph.build.missing-switcher." + suffix),
          localeTag + ": " + suffix);
    }
    String header =
        java.util.Objects.toString(
            yaml.getString("command.graph.build.missing-switcher.header"), "");
    assertTrue(header.contains("/fta node set switcher"), localeTag);
  }

  private static YamlConfiguration bundled(String path) throws Exception {
    try (InputStream stream = LocaleManagerTest.class.getClassLoader().getResourceAsStream(path)) {
      YamlConfiguration yaml = new YamlConfiguration();
      yaml.loadFromString(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
      return yaml;
    }
  }

  /** 服务器语言文件里仍是改写前旧内置文案的键换成新文案，改过的保留，并写回文件。 */
  @Test
  void supersededBuiltInTextIsReplacedButCustomTextIsKept(@TempDir Path tempDir) throws Exception {
    Path langDir = tempDir.resolve("lang");
    Files.createDirectories(langDir);
    Files.writeString(
        langDir.resolve("zh_CN.yml"),
        String.join(
            "\n",
            "prefix: \"\"",
            "pids:",
            "  board:",
            "    notice:",
            "      order:",
            "        body: \"请让乘客先下车\"",
            "      queue:",
            "        body: \"本站自定义的排队提示\"",
            ""),
        StandardCharsets.UTF_8);
    LoggerManager logger = new LoggerManager(Logger.getLogger("LocaleManagerTest"));
    LocaleManager locale =
        new LocaleManager(
            new LocaleManager.LocaleAccess(tempDir.toFile(), logger, (path, replace) -> {}),
            "zh_CN",
            logger);

    locale.reload();

    assertEquals("请在车门两侧等候", locale.text("pids.board.notice.order.body"), "没改过的旧文案换成新的");
    assertEquals("本站自定义的排队提示", locale.text("pids.board.notice.queue.body"), "改过的保留");
    assertTrue(
        Files.readString(langDir.resolve("zh_CN.yml"), StandardCharsets.UTF_8).contains("请在车门两侧等候"),
        "写回服务器的语言文件");
  }

  /** 点击命令参数里的占位符换成实际值：MiniMessage 本身不在引号参数里解析占位符。 */
  @Test
  void clickCommandArgumentsGetPlaceholderValues(@TempDir Path tempDir) throws Exception {
    assertEquals(
        "<click:run_command:'/fta license exam dispatch'>x</click> <class>",
        LocaleManager.expandClickArguments(
            "<click:run_command:'/fta license exam <class>'>x</click> <class>",
            java.util.Map.of("class", "dispatch")));
    assertEquals(
        "<click:suggest_command:\"/say it's\">y</click>",
        LocaleManager.expandClickArguments(
            "<click:suggest_command:\"/say <text>\">y</click>", java.util.Map.of("text", "it's")),
        "双引号参数里的单引号不用转义");
    assertEquals(
        "<click:run_command:'/say it\\'s'>z</click>",
        LocaleManager.expandClickArguments(
            "<click:run_command:'/say <text>'>z</click>", java.util.Map.of("text", "it's")));

    Path langDir = tempDir.resolve("lang");
    Files.createDirectories(langDir);
    Files.writeString(langDir.resolve("zh_CN.yml"), "prefix: \"\"\n", StandardCharsets.UTF_8);
    LoggerManager logger = new LoggerManager(Logger.getLogger("LocaleManagerTest"));
    logger.setDebugEnabled(false);
    LocaleManager locale =
        new LocaleManager(
            new LocaleManager.LocaleAccess(tempDir.toFile(), logger, (path, replace) -> {}),
            "zh_CN",
            logger);
    locale.reload();
    net.kyori.adventure.text.Component line =
        locale.component(
            "drive.license.exam.retry-now", java.util.Map.of("class", "dispatch", "minutes", "10"));
    assertEquals(List.of(ClickEvent.runCommand("/fta license exam dispatch")), clicks(line));
  }

  /** 改名的键先搬、再补全、再按旧文案清单换新：改过的旧键文案留在新键上，仍是旧内置文案的换成新文案。 */
  @Test
  void renamedKeysAreMovedBeforeFillingAndUpgrading(@TempDir Path tempDir) throws Exception {
    Path langDir = tempDir.resolve("lang");
    Files.createDirectories(langDir);
    Files.writeString(
        langDir.resolve("zh_CN.yml"),
        String.join(
            "\n",
            "prefix: \"\"",
            "drive:",
            "  command:",
            "    breaker:",
            "      status: \"自定义状态 <status>\"",
            "    help:",
            "      entry-breaker: \"  <gray>•</gray> <white>/fta drive breaker [status|reset]</white>"
                + " <gray>- 查看或解除拥堵熔断</gray>\"",
            ""),
        StandardCharsets.UTF_8);
    LoggerManager logger = new LoggerManager(Logger.getLogger("LocaleManagerTest"));
    LocaleManager locale =
        new LocaleManager(
            new LocaleManager.LocaleAccess(tempDir.toFile(), logger, (path, replace) -> {}),
            "zh_CN",
            logger);
    locale.reload();

    YamlConfiguration saved =
        YamlConfiguration.loadConfiguration(langDir.resolve("zh_CN.yml").toFile());
    assertEquals("自定义状态 <status>", saved.getString("drive.command.congestion.status"), "改过的文案随键搬走");
    assertEquals(
        bundled("lang/zh_CN.yml").getString("drive.command.help.entry-congestion"),
        saved.getString("drive.command.help.entry-congestion"),
        "搬过去仍是旧内置文案的换成新文案");
    assertFalse(saved.contains("drive.command.breaker"));
    assertFalse(saved.contains("drive.command.help.entry-breaker"));
  }

  /** 没有内置模板的自定义语言也搬改名的键，不然这些行会变成缺少语言键。 */
  @Test
  void renamedKeysAreMovedInCustomLocales(@TempDir Path tempDir) throws Exception {
    Path langDir = tempDir.resolve("lang");
    Files.createDirectories(langDir);
    Files.writeString(
        langDir.resolve("xx_XX.yml"),
        "prefix: \"\"\ndrive:\n  task:\n    claim:\n      breaker-open: \"线路拥堵（自定义语言）\"\n",
        StandardCharsets.UTF_8);
    LoggerManager logger = new LoggerManager(Logger.getLogger("LocaleManagerTest"));
    LocaleManager locale =
        new LocaleManager(
            new LocaleManager.LocaleAccess(tempDir.toFile(), logger, (path, replace) -> {}),
            "xx_XX",
            logger);
    locale.reload();

    assertEquals("线路拥堵（自定义语言）", locale.text("drive.task.claim.protection-active"));
    YamlConfiguration saved =
        YamlConfiguration.loadConfiguration(langDir.resolve("xx_XX.yml").toFile());
    assertFalse(saved.contains("drive.task.claim.breaker-open"));
  }

  /** YAML 1.1 把不带引号的 on、off、yes、no 当布尔值，键会变成 true 或 false，按原名永远查不到。 */
  @ParameterizedTest
  @ValueSource(strings = {"zh_CN", "en_US"})
  void builtInKeysAreNeverParsedAsBooleans(String locale) throws Exception {
    YamlConfiguration lang = builtIn(locale);

    assertEquals(
        List.of(),
        lang.getKeys(true).stream()
            .filter(key -> List.of(key.split("\\.")).stream().anyMatch(BOOLEAN_KEYS::contains))
            .toList());
    assertTrue(lang.contains("stationmaster.menu.off"));
    assertTrue(lang.contains("stationmaster.menu.hint.off"));
  }

  @Test
  void stationMasterSidebarValuesStayNarrow() throws Exception {
    for (String locale : List.of("zh_CN", "en_US")) {
      var values = builtIn(locale).getConfigurationSection("stationmaster.sidebar.value");
      assertNotNull(values);
      for (String key : values.getKeys(false)) {
        String plain = String.valueOf(values.getString(key)).replaceAll("<[^>]*>", "");
        assertTrue(plain.length() <= 12, locale + " " + key + " 太宽：" + plain);
      }
    }
  }

  @Test
  void bothLocalesHaveTheSameStationMasterKeys() throws Exception {
    YamlConfiguration zh = builtIn("zh_CN");
    YamlConfiguration en = builtIn("en_US");

    assertEquals(stationMasterKeys(zh), stationMasterKeys(en));
  }

  /** 上岗等普通操作可直接执行；会终止当班进度的按钮只填入命令，等玩家回车确认。 */
  @ParameterizedTest
  @ValueSource(strings = {"zh_CN", "en_US"})
  void inspectorInteractions(String tag, @TempDir Path tempDir) throws Exception {
    Path lang = Files.createDirectories(tempDir.resolve("lang")).resolve(tag + ".yml");
    var local = new YamlConfiguration();
    local.set(
        "inspector.quiz.wrong",
        bundled("lang-superseded/" + tag + ".yml")
            .getStringList("inspector.quiz.wrong")
            .getFirst());
    local.set("inspector.quiz.right", "Custom");
    local.save(lang.toFile());
    var logger = new LoggerManager(Logger.getLogger("LocaleManagerTest"));
    var locale =
        new LocaleManager(
            new LocaleManager.LocaleAccess(tempDir.toFile(), logger, (path, replace) -> {}),
            tag,
            logger);
    locale.reload();
    var saved = YamlConfiguration.loadConfiguration(lang.toFile());
    assertEquals("Custom", saved.getString("inspector.quiz.right"));
    assertEquals(
        builtIn(tag).getString("inspector.quiz.wrong"), saved.getString("inspector.quiz.wrong"));
    for (String key :
        List.of(
            "drive.license.practice.inspector.brief.header",
            "drive.license.exam.brief.inspector.header")) {
      assertEquals(
          List.of(
              ClickEvent.runCommand("/fta inspector depots"),
              ClickEvent.runCommand("/fta inspector on")),
          clicks(locale.component(key)));
    }
    assertEquals(
        List.of(ClickEvent.suggestCommand("/fta inspector off")),
        clicks(locale.component("inspector.duty.start.already-on-duty")));
    assertEquals(
        List.of(ClickEvent.runCommand("/fta license practice yard")),
        clicks(
            locale.component(
                "drive.license.practice.inspector.review.unfinished", Map.of("class", "yard"))));
    assertTrue(clicks(locale.component("inspector.quiz.normal")).isEmpty());
    assertKeybind(locale.component("inspector.bar.quiz"), "key.chat");
    assertKeybind(locale.component("inspector.duty.started"), "key.swapOffhand");
    var first =
        BookLayout.readingPages(locale.component("drive.handbook.inspector.page-1")).getFirst();
    assertEquals(
        List.of(
            ClickEvent.runCommand("/fta inspector tasks"),
            ClickEvent.runCommand("/fta inspector on")),
        clicks(first));
  }

  private static void assertKeybind(Component message, String key) {
    for (Component part : message.iterable(ComponentIteratorType.DEPTH_FIRST)) {
      if (part instanceof KeybindComponent binding && key.equals(binding.keybind())) {
        return;
      }
    }
    org.junit.jupiter.api.Assertions.fail("缺少客户端按键提示 " + key);
  }

  private static List<ClickEvent> clicks(Component message) {
    List<ClickEvent> events = new ArrayList<>();
    for (Component part : message.iterable(ComponentIteratorType.DEPTH_FIRST)) {
      if (part.clickEvent() != null) {
        assertNotNull(part.hoverEvent());
        if (!events.contains(part.clickEvent())) {
          events.add(part.clickEvent());
        }
      }
    }
    return events;
  }

  @Test
  void inspectorSidebarValuesStayNarrow() throws Exception {
    for (String locale : List.of("zh_CN", "en_US")) {
      var values = builtIn(locale).getConfigurationSection("inspector.sidebar.value");
      assertNotNull(values);
      for (String key : values.getKeys(false)) {
        String plain = String.valueOf(values.getString(key)).replaceAll("<[^>]*>", "");
        assertTrue(plain.length() <= 12, locale + " " + key + " 太宽：" + plain);
      }
    }
  }

  @Test
  void bothLocalesHaveTheSameInspectorKeys() throws Exception {
    YamlConfiguration zh = builtIn("zh_CN");
    YamlConfiguration en = builtIn("en_US");

    assertEquals(inspectorKeys(zh), inspectorKeys(en));
  }

  @ParameterizedTest
  @ValueSource(strings = {"zh_CN", "en_US"})
  void boardNamesEveryCallerRole(String locale) throws Exception {
    YamlConfiguration lang = builtIn(locale);

    for (CallerRole role : CallerRole.values()) {
      String key = role.name().toLowerCase(Locale.ROOT).replace('_', '-');
      assertTrue(lang.contains("pids.board.signalbox.caller." + key), key);
    }
  }

  private static Set<String> inspectorKeys(YamlConfiguration lang) {
    Set<String> keys = new java.util.TreeSet<>(lang.getKeys(true));
    keys.removeIf(key -> !key.startsWith("inspector."));
    return keys;
  }

  private static Set<String> stationMasterKeys(YamlConfiguration lang) {
    Set<String> keys = new java.util.TreeSet<>(lang.getKeys(true));
    keys.removeIf(key -> !key.startsWith("stationmaster."));
    return keys;
  }

  private static YamlConfiguration builtIn(String locale) throws Exception {
    try (InputStream in =
        LocaleManagerTest.class.getClassLoader().getResourceAsStream("lang/" + locale + ".yml")) {
      return YamlConfiguration.loadConfiguration(
          new InputStreamReader(Objects.requireNonNull(in), StandardCharsets.UTF_8));
    }
  }
}
