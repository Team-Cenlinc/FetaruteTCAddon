package org.fetarute.fetaruteTCAddon.storage.jdbc.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.fetarute.fetaruteTCAddon.company.model.IdentityAuthType;
import org.fetarute.fetaruteTCAddon.company.model.PlayerIdentity;
import org.fetarute.fetaruteTCAddon.company.repository.PlayerIdentityRepository;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.storage.dialect.SqlDialect;

/** JDBC 实现的玩家身份仓库。 */
public final class JdbcPlayerIdentityRepository extends JdbcRepositorySupport
    implements PlayerIdentityRepository {

  public JdbcPlayerIdentityRepository(
      DataSource dataSource,
      SqlDialect dialect,
      String tablePrefix,
      java.util.function.Consumer<String> debugLogger) {
    super(dataSource, dialect, tablePrefix, debugLogger);
  }

  @Override
  public Optional<PlayerIdentity> findById(UUID id) {
    String sql =
        "SELECT id, player_uuid, name, auth_type, external_ref, metadata, created_at, updated_at FROM "
            + table("player_identities")
            + " WHERE id = ?";
    try (var connection = openConnection();
        var statement = connection.prepareStatement(sql)) {
      setUuid(statement, 1, id);
      try (var rs = statement.executeQuery()) {
        if (rs.next()) {
          return Optional.of(mapRow(rs));
        }
        return Optional.empty();
      }
    } catch (SQLException ex) {
      throw new StorageException("查询玩家身份失败", ex);
    }
  }

  @Override
  public Optional<PlayerIdentity> findByPlayerUuid(UUID playerUuid) {
    try (var connection = openConnection()) {
      return findByPlayerUuid(connection, playerUuid);
    } catch (SQLException ex) {
      throw new StorageException("按玩家 UUID 查询身份失败", ex);
    }
  }

  private Optional<PlayerIdentity> findByPlayerUuid(ConnectionResource connection, UUID playerUuid)
      throws SQLException {
    String sql =
        "SELECT id, player_uuid, name, auth_type, external_ref, metadata, created_at, updated_at FROM "
            + table("player_identities")
            + " WHERE player_uuid = ?";
    try (var statement = connection.prepareStatement(sql)) {
      setUuid(statement, 1, playerUuid);
      try (var rs = statement.executeQuery()) {
        if (rs.next()) {
          return Optional.of(mapRow(rs));
        }
        return Optional.empty();
      }
    }
  }

  @Override
  public List<PlayerIdentity> listAll() {
    String sql =
        "SELECT id, player_uuid, name, auth_type, external_ref, metadata, created_at, updated_at FROM "
            + table("player_identities");
    List<PlayerIdentity> results = new ArrayList<>();
    try (var connection = openConnection();
        var statement = connection.prepareStatement(sql);
        var rs = statement.executeQuery()) {
      while (rs.next()) {
        results.add(mapRow(rs));
      }
      return results;
    } catch (SQLException ex) {
      throw new StorageException("列出玩家身份失败", ex);
    }
  }

  private String insertSql() {
    return "INSERT INTO "
        + table("player_identities")
        + " (id, player_uuid, name, auth_type, external_ref, metadata, created_at, updated_at)"
        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
  }

  @Override
  public PlayerIdentity createIfAbsent(PlayerIdentity candidate) {
    var key = List.of("player_uuid");
    String sql = dialect.applyUpsert(insertSql(), key, key);
    // 冲突时只写回相同的 UUID。用同一事务连接读回真实主键，避免 SQLite 单连接池二次借用。
    try {
      return inTransaction(
          connection -> {
            try (var statement = connection.prepareStatement(sql)) {
              writeIdentity(statement, candidate);
              statement.executeUpdate();
            }
            return findByPlayerUuid(connection, candidate.playerUuid())
                .orElseThrow(() -> new SQLException("建档后找不到玩家身份"));
          });
    } catch (SQLException ex) {
      throw new StorageException("创建玩家身份失败", ex);
    }
  }

  @Override
  public PlayerIdentity save(PlayerIdentity identity) {
    // 按主键 upsert，冲突时覆盖玩家 uuid/name/auth_type 等字段
    String sql =
        dialect.applyUpsert(
            insertSql(),
            List.of("id"),
            List.of("player_uuid", "name", "auth_type", "external_ref", "metadata", "updated_at"));
    try (var connection = openConnection();
        var statement = connection.prepareStatement(sql)) {
      writeIdentity(statement, identity);
      statement.executeUpdate();
      connection.commitIfNecessary();
      return identity;
    } catch (SQLException ex) {
      throw new StorageException("保存玩家身份失败", ex);
    }
  }

  @Override
  public void delete(UUID id) {
    String sql = "DELETE FROM " + table("player_identities") + " WHERE id = ?";
    try (var connection = openConnection();
        var statement = connection.prepareStatement(sql)) {
      setUuid(statement, 1, id);
      statement.executeUpdate();
      connection.commitIfNecessary();
    } catch (SQLException ex) {
      throw new StorageException("删除玩家身份失败", ex);
    }
  }

  private void writeIdentity(java.sql.PreparedStatement statement, PlayerIdentity identity)
      throws SQLException {
    setUuid(statement, 1, identity.id());
    setUuid(statement, 2, identity.playerUuid());
    statement.setString(3, identity.name());
    statement.setString(4, identity.authType().name());
    statement.setString(5, identity.externalRef().orElse(null));
    statement.setString(6, toJson(identity.metadata()));
    setInstant(statement, 7, identity.createdAt());
    setInstant(statement, 8, identity.updatedAt());
  }

  private PlayerIdentity mapRow(ResultSet rs) throws SQLException {
    UUID id = requireUuid(rs, "id");
    UUID playerUuid = requireUuid(rs, "player_uuid");
    String name = rs.getString("name");
    IdentityAuthType authType = IdentityAuthType.valueOf(rs.getString("auth_type"));
    String externalRef = rs.getString("external_ref");
    Map<String, Object> metadata = fromJson(rs.getString("metadata"));
    Instant createdAt = readInstant(rs, "created_at");
    Instant updatedAt = readInstant(rs, "updated_at");
    return new PlayerIdentity(
        id,
        playerUuid,
        name,
        authType,
        Optional.ofNullable(externalRef),
        metadata,
        createdAt,
        updatedAt);
  }
}
