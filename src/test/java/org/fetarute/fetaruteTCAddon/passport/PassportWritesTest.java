package org.fetarute.fetaruteTCAddon.passport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.fetarute.fetaruteTCAddon.company.api.PlayerIdentityService;
import org.fetarute.fetaruteTCAddon.company.model.IdentityAuthType;
import org.fetarute.fetaruteTCAddon.company.model.PlayerIdentity;
import org.fetarute.fetaruteTCAddon.company.model.RoutePatternType;
import org.fetarute.fetaruteTCAddon.company.repository.PlayerIdentityRepository;
import org.fetarute.fetaruteTCAddon.storage.TransitTestStorage;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.AdditionalAnswers;

/** 让真实 SQLite 仓库经历并发建档、回滚与提交结果不明，验证按玩家保序的补记。 */
class PassportWritesTest {
  private final UUID player = UUID.randomUUID();
  private final UUID company = UUID.randomUUID();
  private final UUID ride = UUID.randomUUID();
  private final List<AchievementBook.Rule> earned = new ArrayList<>();
  private final PassportWrites writes = new PassportWrites();
  private final AchievementBook book =
      new AchievementBook(
          List.of(
              new AchievementBook.Rule(
                  "first",
                  "首次乘车",
                  "",
                  false,
                  AchievementBook.Metric.RIDES,
                  1,
                  Optional.empty(),
                  Optional.empty(),
                  Optional.empty(),
                  Set.of())),
          Map.of());

  private Passport.Leg leg(int index) {
    return new Passport.Leg(
        "OP:" + (index - 1),
        "OP:" + index,
        "OP",
        "OP:L",
        RoutePatternType.LOCAL,
        company,
        Optional.of("sh_a8"),
        "local",
        ride,
        index,
        60,
        OptionalLong.of(200));
  }

  @Test
  void openingAndRidingPreserveExistingManagedIdentity(@TempDir Path dir) throws Exception {
    try (var storage = TransitTestStorage.open(dir)) {
      var provider = storage.provider();
      var identities = provider.playerIdentities();
      var managed =
          new PlayerIdentity(
              UUID.randomUUID(),
              player,
              "Managed",
              IdentityAuthType.MANAGED,
              Optional.of("external"),
              Map.of("role", "member"),
              Instant.ofEpochMilli(1000),
              Instant.ofEpochMilli(2000));
      identities.save(managed);
      writes.settle(provider, book, player, "Different", Optional.empty(), earned::addAll);
      assertEquals(managed, identities.findByPlayerUuid(player).orElseThrow());
      writes.settle(provider, book, player, "Different", Optional.of(leg(1)), earned::addAll);
      assertEquals(managed, identities.findByPlayerUuid(player).orElseThrow());
      assertEquals(
          1, provider.passports().settle(managed.id(), Optional.empty(), book).passport().rides());
    }
  }

  @Test
  void concurrentFirstUseReturnsSamePersistedIdentity(@TempDir Path dir) throws Exception {
    try (var storage = TransitTestStorage.open(dir);
        var pool = Executors.newFixedThreadPool(2)) {
      var real = storage.provider().playerIdentities();
      var barrier = new CyclicBarrier(2);
      var concurrent = mock(PlayerIdentityRepository.class, AdditionalAnswers.delegatesTo(real));
      // 强制两个调用方完成空读后才允许插入。单连接 SQLite 也会有这个竞争窗口。
      doAnswer(
              ignored -> {
                var found = real.findByPlayerUuid(player);
                barrier.await(10, TimeUnit.SECONDS);
                return found;
              })
          .when(concurrent)
          .findByPlayerUuid(player);
      Callable<UUID> create =
          () ->
              new PlayerIdentityService(concurrent)
                  .ensureIdentity(player, Optional.of("Player"), IdentityAuthType.ONLINE)
                  .id();
      var first = pool.submit(create);
      var second = pool.submit(create);
      UUID id = first.get(15, TimeUnit.SECONDS);
      assertEquals(id, second.get(15, TimeUnit.SECONDS));
      assertEquals(id, real.findByPlayerUuid(player).orElseThrow().id());
      assertEquals(
          1, real.listAll().stream().filter(row -> row.playerUuid().equals(player)).count());
      assertEquals(
          Passport.empty(),
          storage.provider().passports().settle(id, Optional.empty(), book).passport());
    }
  }

  @Test
  void rolledBackFirstLegReplaysBeforeNextArrival(@TempDir Path dir) throws Exception {
    try (var storage = TransitTestStorage.open(dir);
        var db = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("transit.sqlite"));
        var sql = db.createStatement()) {
      var provider = storage.provider();
      sql.execute(
          "CREATE TRIGGER block_update BEFORE UPDATE ON fta_travel_passports BEGIN SELECT RAISE(ABORT,'outage'); END");
      assertThrows(
          StorageException.class,
          () ->
              writes.settle(provider, book, player, "Player", Optional.of(leg(1)), earned::addAll));
      sql.execute("DROP TRIGGER block_update");
      var p = writes.settle(provider, book, player, "Player", Optional.of(leg(2)), earned::addAll);
      assertEquals(1, earned.size());
      assertEquals(1, p.rides());
      assertEquals(1, p.models().size());
      assertEquals(1, p.variants().values().iterator().next().rides());
      assertEquals(2, p.stops());
      assertEquals(2, p.longest());
      assertEquals(3, p.stations().size());
      assertEquals(400, p.meters());
      assertEquals(120, p.seconds());
      assertEquals(
          p, writes.settle(provider, book, player, "Player", Optional.of(leg(1)), earned::addAll));
      assertEquals(
          p, writes.settle(provider, book, player, "Player", Optional.empty(), earned::addAll));
    }
  }

  @Test
  void laterWriteFailureKeepsEarlierReplayUnlockExactlyOnce(@TempDir Path dir) throws Exception {
    try (var storage = TransitTestStorage.open(dir);
        var db = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("transit.sqlite"));
        var sql = db.createStatement()) {
      var provider = storage.provider();
      sql.execute(
          "CREATE TRIGGER outage BEFORE UPDATE ON fta_travel_passports BEGIN SELECT RAISE(ABORT,'offline'); END");
      assertThrows(
          StorageException.class,
          () ->
              writes.settle(provider, book, player, "Player", Optional.of(leg(1)), earned::addAll));
      assertTrue(earned.isEmpty());
      sql.execute("DROP TRIGGER outage");
      sql.execute(
          "CREATE TRIGGER partial BEFORE UPDATE ON fta_travel_passports WHEN json_extract(NEW.progress, '$.stops') > 1 BEGIN SELECT RAISE(ABORT,'second'); END");
      assertThrows(
          StorageException.class,
          () ->
              writes.settle(provider, book, player, "Player", Optional.of(leg(2)), earned::addAll));
      assertEquals(book.rules(), earned);
      earned.clear();
      sql.execute("DROP TRIGGER partial");
      var restored =
          writes.settle(provider, book, player, "Player", Optional.empty(), earned::addAll);
      assertEquals(2, restored.stops());
      assertTrue(earned.isEmpty());
    }
  }

  @Test
  void retryAfterUnknownCommitDoesNotDuplicateFirstLeg(@TempDir Path dir) throws Exception {
    try (var storage = TransitTestStorage.open(dir)) {
      var real = storage.provider();
      var provider = mock(StorageProvider.class, AdditionalAnswers.delegatesTo(real));
      var lost = new AtomicBoolean(true);
      PassportRepository unreliable =
          (id, leg, rules) -> {
            var result = real.passports().settle(id, leg, rules);
            if (lost.getAndSet(false)) {
              throw new StorageException("提交成功但没有收到确认");
            }
            return result;
          };
      doReturn(unreliable).when(provider).passports();
      var p = writes.settle(provider, book, player, "Player", Optional.of(leg(1)), earned::addAll);
      assertEquals(1, p.stops());
      assertEquals(1, p.rides());
      assertEquals(200, p.meters());
      assertTrue(p.unlocked().contains("first"));
      assertEquals(
          p, writes.settle(real, book, player, "Player", Optional.of(leg(1)), earned::addAll));
    }
  }

  @Test
  void shutdownReplaysPendingLegsInOrderBeforeStorageCloses(@TempDir Path dir) throws Exception {
    try (var storage = TransitTestStorage.open(dir)) {
      var real = storage.provider();
      var provider = mock(StorageProvider.class, AdditionalAnswers.delegatesTo(real));
      var unavailable = new AtomicBoolean(true);
      PassportRepository repository =
          (id, leg, rules) -> {
            if (unavailable.get()) {
              throw new StorageException("暂时无法连接");
            }
            return real.passports().settle(id, leg, rules);
          };
      doReturn(repository).when(provider).passports();
      for (int index : List.of(1, 2)) {
        assertThrows(
            StorageException.class,
            () ->
                writes.settle(
                    provider, book, player, "Player", Optional.of(leg(index)), earned::addAll));
      }
      unavailable.set(false);
      var warnings = new java.util.ArrayList<String>();
      writes.flush(warnings::add);
      assertTrue(warnings.isEmpty());
      var identity = real.playerIdentities().findByPlayerUuid(player).orElseThrow();
      var p = real.passports().settle(identity.id(), Optional.empty(), book).passport();
      assertEquals(1, p.rides());
      assertEquals(2, p.stops());
      assertEquals(2, p.longest());
      assertThrows(UnsupportedOperationException.class, () -> p.cursors().clear());
    }
  }

  @Test
  void firstPersistedLegStartsAtOneAndServersKeepSeparateCursors() {
    var second = leg(2);
    var first = Passport.empty().update(Optional.of(second), book);
    assertEquals(1, first.rides());
    assertEquals(1, first.longest());
    assertEquals(1, first.models().size());
    var other =
        new Passport.Leg(
            "OP:A",
            "OP:B",
            "OP",
            "OP:L",
            RoutePatternType.LOCAL,
            company,
            Optional.empty(),
            "other",
            UUID.randomUUID(),
            1,
            20,
            OptionalLong.of(10));
    var both = first.update(Optional.of(other), book);
    assertEquals(both, both.update(Optional.of(second), book));
    assertEquals(2, both.rides());
    assertEquals(2, both.stops());
  }
}
