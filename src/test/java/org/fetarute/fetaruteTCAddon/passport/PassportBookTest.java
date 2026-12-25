package org.fetarute.fetaruteTCAddon.passport;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.fetarute.fetaruteTCAddon.company.api.StationDirectory;
import org.fetarute.fetaruteTCAddon.company.model.Line;
import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.company.model.RoutePatternType;
import org.fetarute.fetaruteTCAddon.company.model.Station;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistPlanService;
import org.fetarute.fetaruteTCAddon.display.hud.HudTextWidth;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.fetarute.fetaruteTCAddon.utils.LoggerManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PassportBookTest {
  @TempDir Path directory;

  private LocaleManager locale(String language) throws Exception {
    JavaPlugin plugin = mock(JavaPlugin.class);
    when(plugin.getDataFolder()).thenReturn(directory.toFile());
    Path source = Path.of("src/main/resources/lang/" + language + ".yml");
    Files.copy(
        source, Files.createDirectories(directory.resolve("lang")).resolve(source.getFileName()));
    return new LocaleManager(
        plugin, language, new LoggerManager(Logger.getLogger("PassportBookTest")));
  }

  private static String plain(Component page) {
    return PlainTextComponentSerializer.plainText().serialize(page);
  }

  private static boolean contains(Component part, ClickEvent click) {
    return click.equals(part.clickEvent())
        || part.children().stream().anyMatch(child -> contains(child, click));
  }

  @ParameterizedTest
  @ValueSource(strings = {"zh_CN", "en_US"})
  void nativePagesFitAndHiddenTargetsStayPrivate(String language) throws Exception {
    var rules =
        AchievementBook.parse(
            YamlConfiguration.loadConfiguration(new File("src/main/resources/achievements.yml")));
    var book =
        new PassportBook(
            locale(language),
            rules,
            Passport.empty(),
            Optional.empty(),
            StationDirectory.detachedSnapshot());
    var pages = List.copyOf(book.render("FtaPassportTest").pages());
    assertEquals(16, pages.size());
    assertTrue(plain(pages.get(0)).contains("FtaPassportTest"));
    assertFalse(book.render("NextPassenger").pages().toString().contains("FtaPassportTest"));
    assertFalse(pages.toString().contains("一路向前"));
    assertFalse(pages.toString().contains("单次连续乘坐 30 站"));
    for (int target : List.of(2, 3, 4, 12, 13, 14, 15, 16)) {
      assertTrue(contains(pages.get(0), ClickEvent.changePage(target)));
    }
    for (int i = 0; i < pages.size(); i++) {
      Component page = pages.get(i);
      if (i > 0) {
        assertTrue(contains(page, ClickEvent.changePage(1)));
      }
      String[] lines = plain(page).split("\n", -1);
      assertTrue(lines.length <= 14, plain(page));
      for (String line : lines) {
        assertTrue(HudTextWidth.width(line) <= 114, line);
      }
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"zh_CN", "en_US"})
  void stampsResolveNamesFromTheCurrentDirectoryWithoutChangingKeys(String language)
      throws Exception {
    var locale = locale(language);
    var directory = mock(StationDirectory.Snapshot.class);
    Station station = mock(Station.class);
    Line line = mock(Line.class);
    var operator = mock(Operator.class);
    when(station.name()).thenReturn("新笛矢·壑湖");
    when(station.secondaryName()).thenReturn(Optional.of("Neo Fueya"));
    when(line.name()).thenReturn("大都会线");
    when(line.secondaryName()).thenReturn(Optional.of("Metropolitan"));
    when(directory.uniqueStation(Optional.empty(), "OP", "HHU"))
        .thenReturn(Optional.of(new StationDirectory.StationEntry(station, operator)));
    when(directory.uniqueLine(Optional.empty(), "OP", "MT"))
        .thenReturn(Optional.of(new StationDirectory.LineAtStation(line, operator)));
    var data =
        new Passport(
            1,
            1,
            0,
            0,
            60,
            1,
            Set.of("OP:HHU"),
            Set.of("OP:MT"),
            Set.of("OP"),
            Map.of(RoutePatternType.RAPID, 1L),
            Map.of(),
            Map.of(),
            Set.of(),
            CareerProgress.EMPTY,
            Map.of());
    var rules = new AchievementBook(List.of(), Map.of());
    var pages =
        List.copyOf(
            new PassportBook(locale, rules, data, Optional.empty(), directory)
                .render("Test")
                .pages());
    String stationName = language.equals("zh_CN") ? "新笛矢·壑湖" : "Neo Fueya";
    String lineName = language.equals("zh_CN") ? "大都会线" : "Metropolitan";
    assertTrue(plain(pages.get(4)).contains(stationName));
    assertTrue(plain(pages.get(5)).contains(lineName));
    assertTrue(plain(pages.get(6)).contains(language.equals("en_US") ? "Rapid" : "快速"));
    assertFalse(pages.toString().contains("OP:HHU"));
    assertFalse(pages.toString().contains("OP:MT"));
    Player player = mock(Player.class);
    new PassportView("stations", 1).show(player, locale, rules, data, Optional.empty(), directory);
    new PassportView("lines", 1).show(player, locale, rules, data, Optional.empty(), directory);
    verify(player).sendMessage(Component.text("  " + stationName));
    verify(player).sendMessage(Component.text("  " + lineName));
    when(line.secondaryName()).thenReturn(Optional.empty());
    assertEquals("大都会线", PassportView.stamp("lines", "OP:MT", directory, locale));
    assertEquals("OP:OLD", PassportView.stamp("stations", "OP:OLD", directory, locale));
  }

  @Test
  void collectionsContinueWithoutExposingPatterns() throws Exception {
    var plans = mock(ConsistPlanService.class);
    UUID company = UUID.randomUUID();
    when(plans.passengerName(company, "1SH_A8")).thenReturn(Optional.of("SH A8"));
    when(plans.passengerCars(company, "1SH_A8")).thenReturn(Optional.of(8));
    var car = new Passport.Vehicle(3, company, "1SH_A8");
    var unknown = new Passport.Vehicle(1, company, "not_public");
    var stations = IntStream.range(0, 50).mapToObj(i -> "OP:S:" + i).collect(Collectors.toSet());
    var data =
        new Passport(
            4,
            50,
            12000,
            1,
            900,
            4,
            stations,
            Set.of("OP:L"),
            Set.of("OP"),
            Map.of(RoutePatternType.RAPID, 1L),
            Map.of("first", car),
            Map.of("one", car, "two", unknown),
            Set.of(),
            new CareerProgress(1, 1, 1, 0, 2, 1, 3, 1, 10, 30),
            Map.of());
    var pages =
        List.copyOf(
            new PassportBook(
                    locale("zh_CN"),
                    new AchievementBook(List.of(), Map.of()),
                    data,
                    Optional.of(plans),
                    StationDirectory.detachedSnapshot())
                .render("Test")
                .pages());
    assertTrue(plain(pages.get(0)).contains("5/5"));
    assertTrue(plain(pages.get(1)).contains("缺 1 段里程"));
    assertTrue(contains(pages.get(10), ClickEvent.runCommand("/fta passport stations 8")));
    assertTrue(contains(pages.get(0), ClickEvent.changePage(12)));
    String last = plain(pages.get(pages.size() - 1));
    assertTrue(last.contains("SH A8"));
    assertTrue(last.contains("8 节 · 3 次"));
    assertTrue(last.contains("未命名车型"));
    assertFalse(pages.toString().contains("1SH_A8"));
    assertFalse(pages.toString().contains("not_public"));
  }

  @Test
  void staleResponseCannotCompleteIdenticalPageAfterReloadOrRejoin() {
    var queries = new PassportView.Queries();
    UUID player = UUID.randomUUID();
    var beforeReload = queries.begin(player, "book", 1).orElseThrow();
    queries.clear();
    var beforeQuit = queries.begin(player, "book", 1).orElseThrow();
    assertFalse(queries.complete(player, beforeReload));
    assertTrue(queries.begin(player, "lines", 1).isEmpty());
    queries.cancel(player);
    var afterRejoin = queries.begin(player, "book", 1).orElseThrow();
    assertFalse(queries.complete(player, beforeQuit));
    assertTrue(queries.complete(player, afterRejoin));
    assertFalse(queries.complete(player, afterRejoin));
  }

  @Test
  void onlyMarkedBooksCountAndNoItemIsOverwritten() {
    JavaPlugin plugin = mock(JavaPlugin.class);
    when(plugin.namespace()).thenReturn("fetarutetcaddon");
    var item = new PassportItem(plugin);
    Player player = mock(Player.class);
    PlayerInventory inventory = mock(PlayerInventory.class);
    when(player.getInventory()).thenReturn(inventory);
    ItemStack stack = mock(ItemStack.class, RETURNS_DEEP_STUBS);
    when(stack.getType()).thenReturn(Material.WRITTEN_BOOK);
    when(inventory.getContents()).thenReturn(new ItemStack[] {null, stack});
    when(inventory.firstEmpty()).thenReturn(-1);
    var locale = mock(LocaleManager.class);
    assertFalse(item.matches(stack));
    item.issue(player, locale);
    verify(locale).component("passport.book.full");
    NamespacedKey key = new NamespacedKey(plugin, "travel_passport");
    when(stack.getPersistentDataContainer().has(key, PersistentDataType.BYTE)).thenReturn(true);
    when(inventory.getItemInOffHand()).thenReturn(stack);
    assertTrue(item.heldBy(player));
    item.issue(player, locale);
    verify(locale).component("passport.book.already");
    verify(inventory, never()).setItem(anyInt(), any());
  }
}
