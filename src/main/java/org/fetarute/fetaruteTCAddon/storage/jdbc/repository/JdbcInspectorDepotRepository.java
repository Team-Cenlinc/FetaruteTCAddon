package org.fetarute.fetaruteTCAddon.storage.jdbc.repository;

import java.sql.SQLException;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.fetarute.fetaruteTCAddon.inspector.InspectorDepotRepository;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.storage.dialect.SqlDialect;

/** 列检车库名单。版本行同时记录空名单已初始化，修改失败时整笔回滚。 */
public final class JdbcInspectorDepotRepository extends JdbcRepositorySupport
    implements InspectorDepotRepository {
  private final String versions;
  private final String depots;

  public JdbcInspectorDepotRepository(
      DataSource source, SqlDialect dialect, String prefix, Consumer<String> debug) {
    super(source, dialect, prefix, debug);
    versions = table("inspector_depot_versions");
    depots = table("inspector_depots");
  }

  @Override
  public Map<String, Snapshot> registered() {
    String sql =
        "SELECT d.server_id, v.revision, d.selector FROM "
            + depots
            + " d JOIN "
            + versions
            + " v ON v.server_id=d.server_id";
    Map<String, Set<String>> selectors = new HashMap<>();
    Map<String, Long> revisions = new HashMap<>();
    try (var connection = openConnection();
        var query = connection.prepareStatement(sql);
        var rows = query.executeQuery()) {
      while (rows.next()) {
        String server = rows.getString(1);
        revisions.put(server, rows.getLong(2));
        selectors.computeIfAbsent(server, ignored -> new HashSet<>()).add(rows.getString(3));
      }
    } catch (SQLException ex) {
      throw new StorageException("读取列检车库登记失败", ex);
    }
    Map<String, Snapshot> result = new HashMap<>();
    selectors.forEach(
        (server, keys) -> result.put(server, new Snapshot(revisions.get(server), keys)));
    return Map.copyOf(result);
  }

  @Override
  public Snapshot load(String server, Collection<String> legacy) {
    try {
      return inTransaction(
          connection -> {
            Snapshot existing = read(connection, server);
            if (existing.revision() != 0) {
              return existing;
            }
            Snapshot initial = new Snapshot(1, new HashSet<>(legacy));
            try (var insert =
                connection.prepareStatement(
                    "INSERT INTO " + versions + " (server_id, revision) VALUES (?, 1)")) {
              insert.setString(1, server);
              insert.executeUpdate();
            }
            insertAll(connection, server, initial);
            return initial;
          });
    } catch (SQLException ex) {
      throw new StorageException("加载列检车库失败", ex);
    }
  }

  @Override
  public Result replace(String server, long expectedRevision, Set<String> selectors) {
    Snapshot next = new Snapshot(expectedRevision + 1, selectors);
    try {
      return inTransaction(
          connection -> {
            try (var update =
                connection.prepareStatement(
                    "UPDATE "
                        + versions
                        + " SET revision=revision+1 WHERE server_id=? AND revision=?")) {
              update.setString(1, server);
              update.setLong(2, expectedRevision);
              if (update.executeUpdate() != 1) {
                return new Result(false, read(connection, server));
              }
            }
            try (var delete =
                connection.prepareStatement("DELETE FROM " + depots + " WHERE server_id=?")) {
              delete.setString(1, server);
              delete.executeUpdate();
            }
            insertAll(connection, server, next);
            return new Result(true, next);
          });
    } catch (SQLException ex) {
      throw new StorageException("保存列检车库失败", ex);
    }
  }

  private Snapshot read(ConnectionResource connection, String server) throws SQLException {
    String sql =
        "SELECT v.revision, d.selector FROM "
            + versions
            + " v LEFT JOIN "
            + depots
            + " d ON v.server_id=d.server_id WHERE v.server_id=?";
    try (var query = connection.prepareStatement(sql)) {
      query.setString(1, server);
      try (var rows = query.executeQuery()) {
        long version = 0;
        Set<String> keys = new HashSet<>();
        while (rows.next()) {
          version = rows.getLong(1);
          String selector = rows.getString(2);
          if (selector != null) {
            keys.add(selector);
          }
        }
        return new Snapshot(version, keys);
      }
    }
  }

  private void insertAll(ConnectionResource connection, String server, Snapshot snapshot)
      throws SQLException {
    if (snapshot.selectors().isEmpty()) {
      return;
    }
    try (var insert =
        connection.prepareStatement(
            "INSERT INTO " + depots + " (server_id,selector) VALUES (?,?)")) {
      for (String key : snapshot.selectors()) {
        insert.setString(1, server);
        insert.setString(2, key);
        insert.addBatch();
      }
      insert.executeBatch();
    }
  }
}
