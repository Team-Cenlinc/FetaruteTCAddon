package org.fetarute.fetaruteTCAddon.storage;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.api.OperatorRenameService;
import org.fetarute.fetaruteTCAddon.company.api.ServiceRecode;
import org.fetarute.fetaruteTCAddon.display.pids.PidsStationKey;
import org.fetarute.fetaruteTCAddon.display.pids.bulletin.PidsBulletin;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsFacing;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsScreen;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 通过 SQLite 核对改码后的屏幕、公告与原记录逐字段一致，覆盖轮播、筛选与跨公司权限。 */
class OperatorPidsRenameTest {
  private static final Instant NOW = Instant.parse("2026-01-01T08:00:00Z");
  private final UUID world = UUID.randomUUID();

  private PidsScreen screen(int x, String operator) {
    return new PidsScreen(
        UUID.randomUUID(),
        world,
        new PidsScreen.Position(x, 70, 0),
        PidsFacing.NORTH,
        1,
        3,
        List.of("platform-1x3", "second"),
        Optional.empty(),
        Optional.of(operator),
        Set.of(),
        Set.of(),
        List.of(),
        Optional.empty(),
        PidsScreen.Appearance.DARK,
        PidsScreen.Mode.LIVE,
        NOW,
        NOW,
        true);
  }

  private static PidsBulletin bulletin(UUID company) {
    return new PidsBulletin(
        UUID.randomUUID(),
        company,
        "old",
        Set.of("A"),
        Set.of("OLD"),
        PidsBulletin.Level.IMPORTANT,
        new PidsBulletin.Text("OLD 线公告", "OLD"),
        new PidsBulletin.Text("正文 OLD:L", ""),
        Optional.of(NOW),
        Optional.of(NOW.plusSeconds(60)),
        Optional.of(UUID.randomUUID()),
        NOW,
        NOW);
  }

  @Test
  void migratesAllBindingsWithoutReinstallingOrLosingZone(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var company = db.company("A");
      var op = db.operator(company, "Old", null);
      db.operator(company, "SIB", null);
      var p = db.provider();
      var station =
          screen(0, "OLD")
              .withBinding(
                  Optional.of(new PidsStationKey("OLD", "A")),
                  Set.of("1", "3"),
                  Set.of("OLD", "OLD:L"),
                  NOW)
              .withZone(Optional.of("WEST"), NOW);
      var zone = screen(10, "OLD").withZone(Optional.of("EAST"), NOW);
      var rotating =
          screen(20, "SIB")
              .withOperator("SIB", Set.of("old:L", "OLD", "OLD2:L", "SIB:M"), NOW)
              .withRotation(List.of("SIB", "OLD"), NOW);
      var untouched = screen(30, "OLD2");
      for (var s : List.of(station, zone, rotating, untouched)) {
        p.pidsScreens().save(s);
      }
      var bulletin = bulletin(company.id());
      p.pidsBulletins().save(bulletin);
      var service = new OperatorRenameService(p);
      var plan = service.preview(op.id(), "New");
      assertTrue(plan.canApply(false));
      assertEquals(3, plan.screens().size());
      assertEquals(1, plan.bulletins().size());
      assertEquals(station, p.pidsScreens().findById(station.id()).orElseThrow());
      assertThrows(
          StorageException.class,
          () ->
              service.commit(
                  plan,
                  false,
                  () -> {
                    throw new IllegalStateException("写牌失败");
                  }));
      assertEquals(plan, service.preview(op.id(), "New"));
      assertEquals(List.of(bulletin), p.pidsBulletins().listAll());
      service.commit(plan, false, () -> {});
      var updated = p.pidsScreens().findById(station.id()).orElseThrow();
      assertEquals(new PidsStationKey("NEW", "A"), updated.station().orElseThrow());
      assertEquals(station.zone(), updated.zone());
      assertEquals(station.platforms(), updated.platforms());
      assertEquals(station.layoutIds(), updated.layoutIds());
      assertEquals(station.frames(), updated.frames());
      assertEquals(station.mode(), updated.mode());
      assertEquals(station.appearance(), updated.appearance());
      assertTrue(updated.workstation());
      assertEquals(Set.of("OLD", "NEW:L"), updated.lines());
      var yard = p.pidsScreens().findById(zone.id()).orElseThrow();
      assertEquals(Optional.of("NEW"), yard.operator());
      assertEquals(zone.zone(), yard.zone());
      var rotation = p.pidsScreens().findById(rotating.id()).orElseThrow();
      assertEquals(List.of("SIB", "NEW"), rotation.rotation());
      assertEquals(Set.of("NEW:L", "OLD", "SIB:M"), rotation.lines());
      assertEquals(Optional.of("SIB"), rotation.operator());
      assertEquals(untouched, p.pidsScreens().findById(untouched.id()).orElseThrow());
      var notice = p.pidsBulletins().listAll().getFirst();
      assertEquals("NEW", notice.operatorCode());
      assertEquals(bulletin, notice.withOperatorCode("OLD"));
      assertTrue(notice.appliesTo(updated.station().orElseThrow(), updated.lines()));
    }
  }

  @Test
  void otherCompanyBulletinsStayPut(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var a = db.company("A");
      var b = db.company("B");
      var op = db.operator(a, "OLD", null);
      var p = db.provider();
      var mine = bulletin(a.id());
      var theirs = bulletin(b.id());
      p.pidsBulletins().save(mine);
      p.pidsBulletins().save(theirs);
      var service = new OperatorRenameService(p);
      service.commit(service.preview(op.id(), "NEW"), false, () -> {});
      assertEquals(
          Set.of(mine.withOperatorCode("NEW"), theirs), Set.copyOf(p.pidsBulletins().listAll()));
    }
  }

  @Test
  void otherCompanyFilterRequiresAdminAndEditsInvalidatePreview(@TempDir Path dir)
      throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var op = db.operator(db.company("A"), "OLD", null);
      db.operator(db.company("B"), "EXT", null);
      var screen = screen(0, "EXT").withOperator("EXT", Set.of("OLD:L", "OLD2:L"), NOW);
      var p = db.provider();
      p.pidsScreens().save(screen);
      var service = new OperatorRenameService(p);
      var plan = service.preview(op.id(), "NEW");
      assertFalse(plan.canApply(false));
      assertTrue(plan.canApply(true));
      var edited = screen.withMode(PidsScreen.Mode.TEST_CARD, NOW.plusSeconds(1));
      p.pidsScreens().save(edited);
      assertThrows(StorageException.class, () -> service.commit(plan, true, () -> fail("预览已变更")));
      service.commit(service.preview(op.id(), "NEW"), true, () -> {});
      var updated = p.pidsScreens().findById(screen.id()).orElseThrow();
      assertEquals(Set.of("NEW:L", "OLD2:L"), updated.lines());
      assertEquals(edited.mode(), updated.mode());
    }
  }

  @Test
  void conflictingTargetInRotationCannotBeOverridden(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var op = db.operator(db.company("A"), "OLD", null);
      var screen = screen(0, "OLD").withRotation(List.of("OLD", "NEW"), NOW);
      db.provider().pidsScreens().save(screen);
      var plan = new OperatorRenameService(db.provider()).preview(op.id(), "NEW");
      assertFalse(plan.canApply(true));
      assertTrue(plan.conflicts().contains("PIDS:" + screen.id()));
    }
  }

  /** 裸线路码只跟随本屏运营商，限定线路跨屏迁移。任一步回滚时，屏、公告与线路一起恢复。 */
  @Test
  void lineFiltersFollowTheirOwnOperatorAndRollBackTogether(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var op = db.operator(db.company("A"), "OLD", null);
      db.operator(db.company("B"), "SIB", null);
      var line = db.line(op, "OLD", "OLD", null);
      var p = db.provider();
      var own =
          screen(1, "OLD")
              .withOperator("OLD", Set.of("OLD", "SIB:OLD"), NOW)
              .withZone(Optional.of("WEST"), NOW);
      var other =
          screen(2, "SIB")
              .withOperator("SIB", Set.of("OLD", "OLD:OLD"), NOW)
              .withRotation(List.of("SIB", "OLD"), NOW);
      var b = bulletin(op.companyId());
      p.pidsScreens().save(own);
      p.pidsScreens().save(other);
      p.pidsBulletins().save(b);
      var service = new ServiceRecode(p, Optional.empty());
      var plan = service.preview(line.id(), Optional.empty(), "New");
      assertTrue(plan.external());
      assertEquals(2, plan.screens().size());
      assertFalse(plan.allowed(false));
      try (var tx = p.transactionManager().begin()) {
        service.commit(plan, true);
        assertEquals("New", p.lines().findById(line.id()).orElseThrow().code());
        tx.rollback();
      }
      assertEquals("OLD", p.lines().findById(line.id()).orElseThrow().code());
      assertEquals(Set.of(own, other), Set.copyOf(p.pidsScreens().listAll()));
      assertEquals(List.of(b), p.pidsBulletins().listAll());
      service.commit(plan, true);
      var changed = p.pidsScreens().findById(own.id()).orElseThrow();
      assertEquals(Set.of("NEW", "SIB:OLD"), changed.lines());
      assertEquals(own.zone(), changed.zone());
      var rotated = p.pidsScreens().findById(other.id()).orElseThrow();
      assertEquals(Set.of("OLD", "OLD:NEW"), rotated.lines());
      assertEquals(other.rotation(), rotated.rotation());
      var updated = p.pidsBulletins().listAll().getFirst();
      assertEquals(Set.of("NEW"), updated.lines());
      assertEquals(b.title(), updated.title());
      assertEquals(b.body(), updated.body());
    }
  }
}
