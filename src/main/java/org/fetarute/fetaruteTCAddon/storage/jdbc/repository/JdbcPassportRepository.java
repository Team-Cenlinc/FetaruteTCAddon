package org.fetarute.fetaruteTCAddon.storage.jdbc.repository;

import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.fetarute.fetaruteTCAddon.passport.AchievementBook;
import org.fetarute.fetaruteTCAddon.passport.CareerProgress;
import org.fetarute.fetaruteTCAddon.passport.Passport;
import org.fetarute.fetaruteTCAddon.passport.PassportRepository;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.storage.dialect.SqlDialect;

/** 每名玩家一份累计快照。先写入或锁定主键再读取，避免跨服并发结算互相覆盖。 */
public final class JdbcPassportRepository extends JdbcRepositorySupport
    implements PassportRepository {
  private final String passports;
  private final String lock;

  public JdbcPassportRepository(
      DataSource source, SqlDialect dialect, String prefix, Consumer<String> debug) {
    super(source, dialect, prefix, debug);
    passports = table("travel_passports");
    var key = List.of("player_identity_id");
    lock =
        dialect.applyUpsert(
            "INSERT INTO " + passports + " (player_identity_id, progress) VALUES (?, ?)", key, key);
  }

  @Override
  public Result settle(UUID identity, Optional<Passport.Leg> leg, AchievementBook book) {
    try {
      return inTransaction(
          connection -> {
            try (var insert = connection.prepareStatement(lock)) {
              setUuid(insert, 1, identity);
              insert.setString(2, gson.toJson(Passport.empty()));
              insert.executeUpdate();
            }
            Passport before;
            try (var read =
                connection.prepareStatement(
                    "SELECT progress FROM " + passports + " WHERE player_identity_id = ?")) {
              setUuid(read, 1, identity);
              try (var rows = read.executeQuery()) {
                if (!rows.next()) {
                  throw new SQLException("未找到旅行护照");
                }
                before = gson.fromJson(rows.getString(1), Passport.class);
              }
            }
            CareerProgress career =
                leg.isEmpty()
                    ? creditDuties(connection, identity, before.career())
                    : before.career();
            Passport after = before.update(leg, book, career);
            if (!after.equals(before)) {
              try (var save =
                  connection.prepareStatement(
                      "UPDATE " + passports + " SET progress = ? WHERE player_identity_id = ?")) {
                save.setString(1, gson.toJson(after));
                setUuid(save, 2, identity);
                save.executeUpdate();
              }
            }
            return new Result(
                after,
                book.rules().stream()
                    .filter(
                        rule ->
                            after.unlocked().contains(rule.id())
                                && !before.unlocked().contains(rule.id()))
                    .toList());
          });
    } catch (SQLException ex) {
      throw new StorageException("旅行护照结算失败", ex);
    }
  }

  /**
   * 已锁定护照后，按内部身份找出该玩家仍在保留期内、未结算的岗位记录。 每次岗位写入后与打开护照时补算，普通到站不扫描历史。标记和快照同事务提交，
   * 因而异步乱序、重复通知、服务重启均不会重复计数。
   */
  private CareerProgress creditDuties(
      ConnectionResource connection, UUID identity, CareerProgress progress) throws SQLException {
    String credits = table("passport_duty_credits");
    String sql =
        "SELECT d.id,d.mode,d.state,d.grade,d.detail_json FROM "
            + table("player_identities")
            + " p JOIN "
            + table("drive_task_records")
            + " d ON d.player_uuid=p.player_uuid LEFT JOIN "
            + credits
            + " c ON c.record_id=d.id WHERE p.id=? AND c.record_id IS NULL";
    try (var query = connection.prepareStatement(sql);
        var mark =
            connection.prepareStatement("INSERT INTO " + credits + " (record_id) VALUES (?)")) {
      setUuid(query, 1, identity);
      int pending = 0;
      try (var rows = query.executeQuery()) {
        while (rows.next()) {
          UUID record = requireUuid(rows, "id");
          try {
            progress =
                progress.include(
                    rows.getString("mode"),
                    rows.getString("state"),
                    rows.getString("grade"),
                    rows.getString("detail_json"));
          } catch (com.google.gson.JsonParseException
              | IllegalStateException
              | IllegalArgumentException
              | UnsupportedOperationException ex) {
            debug("跳过无法解析的岗位成绩 " + record + " " + ex);
            continue;
          }
          setUuid(mark, 1, record);
          mark.addBatch();
          pending++;
        }
      }
      if (pending > 0) {
        mark.executeBatch();
      }
      return progress;
    }
  }
}
