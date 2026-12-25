package org.fetarute.fetaruteTCAddon.storage.jdbc.repository;

import java.sql.SQLException;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import javax.sql.DataSource;
import org.fetarute.fetaruteTCAddon.company.repository.OperatorHistoryRepository;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.storage.dialect.SqlDialect;

/** 通过同一事务连接迁移护照与岗位记录，不重新结算、不改成绩或解锁时间。 */
public final class JdbcOperatorHistoryRepository extends JdbcRepositorySupport
    implements OperatorHistoryRepository {
  private final String readPassports;
  private final String readCrew;
  private final String updatePassports;
  private final String updateCrew;

  public JdbcOperatorHistoryRepository(
      DataSource source, SqlDialect dialect, String prefix, Consumer<String> debug) {
    super(source, dialect, prefix, debug);
    String passports = table("travel_passports");
    String shifts = table("drive_task_records");
    readPassports = "SELECT player_identity_id,progress FROM " + passports;
    readCrew =
        "SELECT id,detail_json FROM " + shifts + " WHERE mode IN ('STATION_MASTER','SIGNALLER')";
    updatePassports =
        "UPDATE " + passports + " SET progress=? WHERE player_identity_id=? AND progress=?";
    updateCrew = "UPDATE " + shifts + " SET detail_json=? WHERE id=? AND detail_json=?";
  }

  @Override
  public Set<Change> preview(UnaryOperator<String> passport, UnaryOperator<String> crew) {
    Set<Change> result = new HashSet<>();
    try (var connection = openConnection()) {
      for (var kind : Kind.values()) {
        boolean stamps = kind == Kind.PASSPORT;
        String id = stamps ? "player_identity_id" : "id";
        String sql = stamps ? readPassports : readCrew;
        try (var statement = connection.prepareStatement(sql);
            var rs = statement.executeQuery()) {
          while (rs.next()) {
            String before = rs.getString(2);
            if (before == null || before.isBlank()) {
              continue;
            }
            String after = (stamps ? passport : crew).apply(before);
            if (!before.equals(after)) {
              result.add(new Change(kind, requireUuid(rs, id), before, after));
            }
          }
        }
      }
      return Set.copyOf(result);
    } catch (SQLException ex) {
      throw new StorageException("读取历史运营商引用失败", ex);
    }
  }

  @Override
  public void apply(Set<Change> changes) {
    if (changes.isEmpty()) {
      return;
    }
    try {
      inTransaction(
          connection -> {
            try (var passports = connection.prepareStatement(updatePassports);
                var crew = connection.prepareStatement(updateCrew)) {
              for (var change : changes) {
                var statement = change.kind() == Kind.PASSPORT ? passports : crew;
                statement.setString(1, change.after());
                setUuid(statement, 2, change.id());
                statement.setString(3, change.before());
                if (statement.executeUpdate() != 1) {
                  throw new StorageException("历史记录已变动，请重新预览");
                }
              }
            }
            return null;
          });
    } catch (SQLException ex) {
      throw new StorageException("更新历史运营商引用失败", ex);
    }
  }
}
