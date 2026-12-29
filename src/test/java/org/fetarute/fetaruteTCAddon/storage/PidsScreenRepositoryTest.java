package org.fetarute.fetaruteTCAddon.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.display.pids.PidsStationKey;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsFacing;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsScreen;
import org.fetarute.fetaruteTCAddon.display.pids.screen.repository.PidsScreenRepository;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.storage.dialect.MySqlDialect;
import org.fetarute.fetaruteTCAddon.storage.schema.StorageSchema;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 站台屏表与仓库：整条往返、更新、位置唯一、删除。 */
class PidsScreenRepositoryTest {

  private static final UUID WORLD = UUID.fromString("00000000-0000-0000-0000-00000000000a");

  @TempDir Path dir;
  private TransitTestStorage storage;
  private PidsScreenRepository screens;

  @BeforeEach
  void setUp() throws Exception {
    storage = TransitTestStorage.open(dir);
    screens = storage.provider().pidsScreens();
  }

  @AfterEach
  void tearDown() {
    storage.close();
  }

  /** SQLite 按毫秒存时间戳。 */
  private static Instant now() {
    return Instant.now().truncatedTo(ChronoUnit.MILLIS);
  }

  private static PidsScreen screen(int x) {
    Instant now = now();
    return new PidsScreen(
        UUID.randomUUID(),
        WORLD,
        new PidsScreen.Position(x, 70, -12),
        PidsFacing.SOUTH,
        1,
        3,
        "platform-1x3",
        Optional.empty(),
        Set.of(),
        Set.of(),
        PidsScreen.Appearance.AUTO,
        PidsScreen.Mode.TEST_CARD,
        now,
        now);
  }

  @Test
  void roundTripsEveryField() {
    PidsScreen pending = screens.save(screen(5));
    PidsScreen bound =
        pending
            .withBinding(
                Optional.of(new PidsStationKey("SURC", "HHU")),
                Set.of("4", "1"),
                Set.of("MT"),
                now())
            .withAppearance(PidsScreen.Appearance.DARK, now())
            .withMode(PidsScreen.Mode.LIVE, now());

    screens.save(bound);

    assertEquals(Optional.of(bound), screens.findById(pending.id()));
    assertEquals(List.of(bound), screens.listAll());
    assertEquals(List.of("1", "4"), List.copyOf(bound.platforms()), "站台按字典序");
  }

  @Test
  void roundTripsCombinedPages() {
    PidsScreen single = screens.save(screen(5));
    assertTrue(screens.findById(single.id()).orElseThrow().pageLayoutIds().isEmpty());

    PidsScreen combined =
        single.withLayouts(List.of("station-3x5", "status-3x5", "custom-b"), now());
    screens.save(combined);

    PidsScreen loaded = screens.findById(single.id()).orElseThrow();
    assertEquals(combined, loaded);
    assertEquals(List.of("status-3x5", "custom-b"), loaded.pageLayoutIds(), "翻页按顺序");

    screens.save(loaded.withLayout("station-3x5", now()));
    assertTrue(screens.findById(single.id()).orElseThrow().pageLayoutIds().isEmpty());
  }

  @Test
  void unboundScreensKeepAnEmptyStation() {
    PidsScreen pending = screens.save(screen(5));

    PidsScreen loaded = screens.findById(pending.id()).orElseThrow();
    assertTrue(loaded.station().isEmpty());
    assertTrue(loaded.platforms().isEmpty());
  }

  @Test
  void operatorOnlyScreensRoundTrip() {
    PidsScreen pending = screens.save(screen(5));
    PidsScreen bound =
        screens.save(pending.withOperator("surc", Set.of("MT"), pending.updatedAt()));

    PidsScreen loaded = screens.findById(pending.id()).orElseThrow();
    assertEquals(bound, loaded);
    assertTrue(loaded.station().isEmpty());
    assertEquals(Optional.of("SURC"), loaded.operatorCode());
    assertEquals(Set.of("MT"), loaded.lines());
  }

  @Test
  void rotationRoundTripsInOrder() {
    PidsScreen pending = screens.save(screen(5));
    assertTrue(screens.findById(pending.id()).orElseThrow().rotation().isEmpty());

    PidsScreen rotating =
        screens.save(
            pending
                .withOperator("SURC", Set.of(), pending.updatedAt())
                .withRotation(List.of("SURC", "SURW", "SURN"), now()));

    PidsScreen loaded = screens.findById(pending.id()).orElseThrow();
    assertEquals(rotating, loaded);
    assertEquals(List.of("SURC", "SURW", "SURN"), loaded.rotation(), "按加入的先后");

    screens.save(loaded.withRotation(List.of(), now()));
    assertTrue(screens.findById(pending.id()).orElseThrow().rotation().isEmpty());
  }

  @Test
  void zoneRoundTrips() {
    PidsScreen pending = screens.save(screen(5));
    assertTrue(screens.findById(pending.id()).orElseThrow().zone().isEmpty());

    PidsScreen zoned =
        screens.save(
            pending
                .withOperator("SURC", Set.of(), pending.updatedAt())
                .withZone(Optional.of("north"), now()));

    PidsScreen loaded = screens.findById(pending.id()).orElseThrow();
    assertEquals(zoned, loaded);
    assertEquals(Optional.of("NORTH"), loaded.zone());

    screens.save(loaded.withZone(Optional.empty(), now()));
    assertTrue(screens.findById(pending.id()).orElseThrow().zone().isEmpty());
  }

  @Test
  void twoScreensCannotShareAnAnchor() {
    screens.save(screen(5));

    assertThrows(StorageException.class, () -> screens.save(screen(5)));
    assertEquals(1, screens.listAll().size());
  }

  @Test
  void deleteRemovesTheRow() {
    PidsScreen kept = screens.save(screen(1));
    PidsScreen removed = screens.save(screen(9));

    screens.delete(removed.id());
    screens.delete(null);

    assertEquals(List.of(kept), screens.listAll());
  }

  @Test
  void schemaDeclaresTheAnchorUniqueInlineForBothBackends() {
    StorageSchema schema = new StorageSchema("fta_");
    for (List<String> ddl :
        List.of(schema.sqliteStatements(), schema.statements(new MySqlDialect()))) {
      String table =
          ddl.stream()
              .filter(sql -> sql.contains("CREATE TABLE IF NOT EXISTS fta_pids_screens ("))
              .findFirst()
              .orElseThrow();
      assertTrue(table.contains("station_group "), table);
      assertTrue(table.contains("UNIQUE (world_id, x, y, z, facing)"), table);
    }
  }

  @Test
  void groupBindingSurvivesReloadAndClearsWhenRebound() {
    var station = Optional.of(new PidsStationKey("SURC", "HHU"));
    var screen =
        screen(5)
            .withBinding(station, Set.of("SURC:HHU:3", "SURN:DPB:1"), Set.of(), now())
            .withStationGroup(true, now());
    screens.save(screen);
    var loaded = screens.findById(screen.id()).orElseThrow();
    assertTrue(loaded.stationGroup());
    assertEquals(screen.platforms(), loaded.platforms());
    assertEquals(Set.of("3"), loaded.localPlatforms());
    assertEquals(Set.of("SURC:HHU:3", "N:DPB:1"), loaded.renameOperator("SURN", "N").platforms());
    screens.save(loaded.withAppearance(PidsScreen.Appearance.DARK, now()));
    assertTrue(screens.findById(screen.id()).orElseThrow().stationGroup());
    assertTrue(loaded.renameOperator("SURC", "A").stationGroup());
    assertFalse(loaded.withOperator("SURC", Set.of(), now()).stationGroup());
    screens.save(
        loaded.withBinding(Optional.of(new PidsStationKey("A", "HHU")), Set.of(), Set.of(), now()));
    assertFalse(screens.findById(screen.id()).orElseThrow().stationGroup());
  }

  /** 控制台的工位标记存得下来；换了别的设置也不丢。 */
  @Test
  void theWorkstationMarkRoundTrips() {
    PidsScreen pending = screens.save(screen(5));
    assertFalse(screens.findById(pending.id()).orElseThrow().workstation());

    screens.save(pending.withWorkstation(true, now()));
    PidsScreen loaded = screens.findById(pending.id()).orElseThrow();
    assertTrue(loaded.workstation());

    screens.save(loaded.withMode(PidsScreen.Mode.TEST_CARD, now()));
    assertTrue(screens.findById(pending.id()).orElseThrow().workstation(), "换别的设置不丢");
  }
}
