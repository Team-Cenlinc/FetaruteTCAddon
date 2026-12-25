package org.fetarute.fetaruteTCAddon.storage;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.fetarute.fetaruteTCAddon.company.api.CompanyQueryService;
import org.fetarute.fetaruteTCAddon.company.api.OperatorRenameService;
import org.fetarute.fetaruteTCAddon.company.model.Company;
import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.company.repository.OperatorRepository.DuplicateCodeException;
import org.fetarute.fetaruteTCAddon.storage.dialect.MySqlDialect;
import org.fetarute.fetaruteTCAddon.storage.dialect.SqliteDialect;
import org.fetarute.fetaruteTCAddon.storage.schema.StorageSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 覆盖全服注册、数据库唯一键、公司边界与旧库带冲突升级。 */
class OperatorCodeTest {
  @Test
  void codeIsGlobalButNamesAndLookupsRemainScoped(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir);
        var connection =
            DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("transit.sqlite"))) {
      var a = db.company("A");
      var b = db.company("B");
      var owner = db.operator(a, "SurC", null);
      var repo = db.provider().operators();
      assertThrows(DuplicateCodeException.class, () -> db.operator(b, "SurC", null));
      assertThrows(DuplicateCodeException.class, () -> db.operator(b, " SURC ", null));
      assertThrows(DuplicateCodeException.class, () -> db.operator(a, "surc", null));
      assertEquals(owner, repo.findByCompanyAndCode(a.id(), "surc").orElseThrow());
      assertTrue(repo.findByCompanyAndCode(b.id(), "SurC").isEmpty());
      assertTrue(
          new CompanyQueryService(db.provider())
              .findOperator(b.id(), owner.id().toString())
              .isEmpty());
      assertTrue(repo.listByCompany(b.id()).isEmpty());
      var other = db.operator(b, "OBB", null);
      assertThrows(DuplicateCodeException.class, () -> db.operator(a, "obb", null));
      var renamed =
          new Operator(
              other.id(),
              other.code(),
              b.id(),
              owner.name(),
              other.secondaryName(),
              other.colorTheme(),
              42,
              other.description(),
              other.metadata(),
              other.createdAt(),
              other.updatedAt());
      repo.save(renamed);
      assertEquals(renamed, repo.findById(other.id()).orElseThrow());
      assertEquals(owner, repo.findById(owner.id()).orElseThrow());
      OperatorCodeMigration.apply(
          connection, new StorageSchema(), new SqliteDialect(), message -> fail(message));
      try (var sql = connection.createStatement()) {
        assertThrows(
            SQLException.class,
            () -> sql.executeUpdate("UPDATE fta_operators SET code_key='surc' WHERE code='OBB'"));
      }
      repo.delete(owner.id());
      assertEquals(b.id(), db.operator(b, "surc", null).companyId());
    }
  }

  @Test
  void onlyNewCodesUseAsciiAndAvoidDirectiveNames(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir)) {
      var company = db.company("A");
      for (String code :
          List.of("ÖBB", "ı", "ß", "AUTO", "portal", "Switcher", "dYnAmIc", "a".repeat(65))) {
        assertFalse(Operator.validCode(code));
        assertThrows(IllegalArgumentException.class, () -> db.operator(company, code, null));
      }
      assertTrue(Operator.validCode("A_1-" + "x".repeat(60)));
      assertTrue(Operator.validCode("DYNAMIC1"));
    }
  }

  /** 旧代码在站牌大写后相同，必须在扫描任何引用之前阻止改码。 */
  @Test
  void legacyPidsCollisionsBlockBothOperators(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.openLegacy(dir);
        var connection =
            DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("transit.sqlite"))) {
      var a = db.company("A");
      var b = db.company("B");
      var collisions =
          List.of(
              db.legacyOperator(a, "ı"),
              db.legacyOperator(b, "I"),
              db.legacyOperator(a, "ß"),
              db.legacyOperator(b, "SS"));
      var solo = db.legacyOperator(a, "ÖBB");
      var warnings = new ArrayList<String>();
      OperatorCodeMigration.apply(
          connection, new StorageSchema(), new SqliteDialect(), warnings::add);
      assertEquals(2, warnings.size());
      var service = new OperatorRenameService(db.provider());
      for (var op : collisions) {
        assertThrows(
            OperatorRenameService.AmbiguousSourceException.class,
            () -> service.preview(op.id(), "NEW"));
      }
      service.commit(service.preview(solo.id(), "OBB"), false, () -> {});
      assertEquals(
          solo.id(),
          db.provider().operators().findByCompanyAndCode(a.id(), "OBB").orElseThrow().id());
    }
  }

  @Test
  void legacyConflictsRemainReservedUntilResolved(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.openLegacy(dir);
        var connection =
            DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("transit.sqlite"))) {
      var a = db.company("A");
      var b = db.company("B");
      var c = db.company("C");
      var first = db.legacyOperator(a, "SURC");
      var second = db.legacyOperator(b, "surc");
      var solo = db.legacyOperator(b, "SURN");
      var repo = db.provider().operators();
      var warnings = new ArrayList<String>();
      for (int i = 0; i < 2; i++) {
        OperatorCodeMigration.apply(
            connection, new StorageSchema(), new SqliteDialect(), warnings::add);
        assertEquals(first, repo.findByCompanyAndCode(a.id(), "surc").orElseThrow());
        assertEquals(second, repo.findByCompanyAndCode(b.id(), "SURC").orElseThrow());
        assertEquals(solo, repo.findByCompanyAndCode(b.id(), "surn").orElseThrow());
        assertThrows(DuplicateCodeException.class, () -> db.operator(c, "SurC", null));
      }
      assertEquals(2, warnings.size());
      assertTrue(warnings.getFirst().contains("A/SURC") && warnings.getFirst().contains("B/surc"));
      repo.save(first);
      db.operator(c, "NEW", null);
      repo.delete(second.id());
      assertThrows(DuplicateCodeException.class, () -> db.operator(c, "SurC", null));
      OperatorCodeMigration.apply(
          connection, new StorageSchema(), new SqliteDialect(), message -> fail(message));
      try (var sql = connection.createStatement();
          var rows =
              sql.executeQuery("SELECT count(*) FROM fta_operators WHERE code_key IS NULL")) {
        assertTrue(rows.next());
        assertEquals(0, rows.getInt(1));
      }
    }
  }

  /** 同一存储上的两个命令同时抢注，只有一方成功，另一方得到可直接显示的冲突提示。 */
  @Test
  void concurrentRegistrationsHaveOneOwner(@TempDir Path dir) throws Exception {
    try (var db = TransitTestStorage.open(dir);
        var pool = Executors.newFixedThreadPool(2)) {
      var a = db.company("A");
      var b = db.company("B");
      var start = new CyclicBarrier(2);
      var first = pool.submit(() -> register(db, a, "SurC", start));
      var second = pool.submit(() -> register(db, b, "SURC", start));
      assertNotEquals(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
      var repo = db.provider().operators();
      assertEquals(1, repo.listByCompany(a.id()).size() + repo.listByCompany(b.id()).size());
    }
  }

  private boolean register(TransitTestStorage db, Company company, String code, CyclicBarrier start)
      throws Exception {
    start.await(5, TimeUnit.SECONDS);
    try {
      db.operator(company, code, null);
      return true;
    } catch (DuplicateCodeException taken) {
      return false;
    }
  }

  @Test
  void schemaRejectsNonIdentifierPrefix() {
    assertThrows(IllegalArgumentException.class, () -> new StorageSchema("fta_ ;"));
  }

  @Test
  void globalKeyIsDeclaredForBothBackends() {
    var schema = new StorageSchema("custom_");
    for (var dialect : List.of(new SqliteDialect(), new MySqlDialect())) {
      var table =
          schema.statements(dialect).stream()
              .filter(sql -> sql.contains("CREATE TABLE IF NOT EXISTS custom_operators ("))
              .findFirst()
              .orElseThrow();
      assertTrue(table.contains("code_key " + dialect.codeKeyType() + " NOT NULL UNIQUE"));
    }
  }
}
