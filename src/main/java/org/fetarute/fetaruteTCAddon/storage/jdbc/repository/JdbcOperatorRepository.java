package org.fetarute.fetaruteTCAddon.storage.jdbc.repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.company.repository.OperatorRepository;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.storage.dialect.SqlDialect;

/** JDBC 实现的运营商仓库。 */
public final class JdbcOperatorRepository extends JdbcRepositorySupport
    implements OperatorRepository {

  public JdbcOperatorRepository(
      DataSource dataSource,
      SqlDialect dialect,
      String tablePrefix,
      java.util.function.Consumer<String> debugLogger) {
    super(dataSource, dialect, tablePrefix, debugLogger);
  }

  @Override
  public Optional<Operator> findById(UUID id) {
    String sql =
        "SELECT id, code, company_id, name, secondary_name, color_theme, priority, description, metadata, created_at, updated_at FROM "
            + table("operators")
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
      throw new StorageException("查询运营商失败", ex);
    }
  }

  @Override
  public Optional<Operator> findByCompanyAndCode(UUID companyId, String code) {
    String sql =
        "SELECT id, code, company_id, name, secondary_name, color_theme, priority, description, metadata, created_at, updated_at FROM "
            + table("operators")
            + " WHERE company_id = ?";
    try (var connection = openConnection();
        var statement = connection.prepareStatement(sql)) {
      setUuid(statement, 1, companyId);
      String key = Operator.codeKey(code);
      try (var rs = statement.executeQuery()) {
        Optional<Operator> match = Optional.empty();
        while (rs.next()) {
          if (key.equals(Operator.codeKey(rs.getString("code")))) {
            if (match.isPresent()) {
              return Optional.empty();
            }
            match = Optional.of(mapRow(rs));
          }
        }
        return match;
      }
    } catch (SQLException ex) {
      throw new StorageException("按 company+code 查询运营商失败", ex);
    }
  }

  @Override
  public List<Operator> listByCompany(UUID companyId) {
    String sql =
        "SELECT id, code, company_id, name, secondary_name, color_theme, priority, description, metadata, created_at, updated_at FROM "
            + table("operators")
            + " WHERE company_id = ?"
            + " ORDER BY priority DESC, code ASC";
    List<Operator> results = new ArrayList<>();
    try (var connection = openConnection();
        var statement = connection.prepareStatement(sql)) {
      setUuid(statement, 1, companyId);
      try (var rs = statement.executeQuery()) {
        while (rs.next()) {
          results.add(mapRow(rs));
        }
      }
      return results;
    } catch (SQLException ex) {
      throw new StorageException("列出公司运营商失败", ex);
    }
  }

  /**
   * 只按 UUID 更新，避免 MySQL 的 ON DUPLICATE KEY UPDATE 在撞码时覆盖另一家公司的运营商。
   *
   * <p>先检查旧库中尚未补键的代码，再由数据库唯一键裁决并发写入。创建和更新共用相同的校验。
   */
  @Override
  public Operator save(Operator operator) {
    Objects.requireNonNull(operator, "operator");
    String table = table("operators");
    String update =
        "UPDATE "
            + table
            + " SET name=?, secondary_name=?, color_theme=?, priority=?, description=?, metadata=?, updated_at=?, company_id=?, code=?, code_key=? WHERE id=?";
    String insert =
        "INSERT INTO "
            + table
            + " (name, secondary_name, color_theme, priority, description, metadata, updated_at, company_id, code, code_key, id, created_at)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    try {
      return inTransaction(
          connection -> {
            Optional<String> key = resolveCodeKey(connection, operator);
            try (var statement = connection.prepareStatement(update)) {
              bindOperator(statement, operator, key);
              if (statement.executeUpdate() > 0) {
                return operator;
              }
            }
            try (var statement = connection.prepareStatement(insert)) {
              bindOperator(statement, operator, key);
              setInstant(statement, 12, operator.createdAt());
              statement.executeUpdate();
            }
            return operator;
          });
    } catch (SQLException ex) {
      if (ex.getErrorCode() == 1062
          || (ex.getErrorCode() == 19
              && String.valueOf(ex.getMessage()).contains("UNIQUE constraint failed"))) {
        throw new DuplicateCodeException(operator.code());
      }
      throw new StorageException("保存运营商失败", ex);
    }
  }

  /** 旧库冲突组可以维护自己的资料，但不能由其他记录占用同码，也不能抢先成为唯一归属。 */
  private Optional<String> resolveCodeKey(ConnectionResource connection, Operator operator)
      throws SQLException {
    String key = Operator.codeKey(operator.code());
    // 旧库中既可能有空键，也可能留有旧版大小写规则生成的键。按当前规则复核，唯一索引仍负责并发裁决。
    String sql = "SELECT id, code, code_key FROM " + table("operators");
    boolean occupied = false;
    boolean unchanged = false;
    Optional<String> savedKey = Optional.empty();
    try (var statement = connection.prepareStatement(sql);
        var rows = statement.executeQuery()) {
      while (rows.next()) {
        String existing = rows.getString("code");
        if (operator.id().equals(requireUuid(rows, "id"))) {
          unchanged = operator.code().equals(existing);
          savedKey = Optional.ofNullable(rows.getString("code_key"));
        } else if (key.equals(Operator.codeKey(existing))) {
          occupied = true;
        }
      }
    }
    if (unchanged) {
      return savedKey;
    }
    if (occupied) {
      throw new DuplicateCodeException(operator.code());
    }
    if (!Operator.validCode(operator.code())) {
      throw new IllegalArgumentException("无效的运营商代码");
    }
    return Optional.of(key);
  }

  @Override
  public void delete(UUID id) {
    // 本运营商车站的车站组成员与本运营商的控制区显式删除，不依赖 PRAGMA foreign_keys 的级联（同 JdbcTimetableRepository#delete）。
    String members =
        "DELETE FROM "
            + table("station_group_members")
            + " WHERE station_id IN (SELECT id FROM "
            + table("stations")
            + " WHERE operator_id = ?)";
    String zoneMembers =
        "DELETE FROM "
            + table("control_zone_members")
            + " WHERE zone_id IN (SELECT id FROM "
            + table("control_zones")
            + " WHERE operator_id = ?)";
    String zones = "DELETE FROM " + table("control_zones") + " WHERE operator_id = ?";
    String operator = "DELETE FROM " + table("operators") + " WHERE id = ?";
    try {
      inTransaction(
          connection -> {
            for (String sql : List.of(members, zoneMembers, zones, operator)) {
              try (var statement = connection.prepareStatement(sql)) {
                setUuid(statement, 1, id);
                statement.executeUpdate();
              }
            }
            return null;
          });
    } catch (SQLException ex) {
      throw new StorageException("删除运营商失败", ex);
    }
  }

  private void bindOperator(PreparedStatement statement, Operator operator, Optional<String> key)
      throws SQLException {
    statement.setString(1, operator.name());
    statement.setString(2, operator.secondaryName().orElse(null));
    statement.setString(3, operator.colorTheme().orElse(null));
    statement.setInt(4, operator.priority());
    statement.setString(5, operator.description().orElse(null));
    statement.setString(6, toJson(operator.metadata()));
    setInstant(statement, 7, operator.updatedAt());
    setUuid(statement, 8, operator.companyId());
    statement.setString(9, operator.code());
    statement.setString(10, key.orElse(null));
    setUuid(statement, 11, operator.id());
  }

  private Operator mapRow(ResultSet rs) throws SQLException {
    UUID id = requireUuid(rs, "id");
    String code = rs.getString("code");
    UUID companyId = requireUuid(rs, "company_id");
    String name = rs.getString("name");
    String secondaryName = rs.getString("secondary_name");
    String colorTheme = rs.getString("color_theme");
    int priority = rs.getInt("priority");
    String description = rs.getString("description");
    Map<String, Object> metadata = fromJson(rs.getString("metadata"));
    Instant createdAt = readInstant(rs, "created_at");
    Instant updatedAt = readInstant(rs, "updated_at");
    return new Operator(
        id,
        code,
        Objects.requireNonNull(companyId, "companyId"),
        name,
        Optional.ofNullable(secondaryName),
        Optional.ofNullable(colorTheme),
        priority,
        Optional.ofNullable(description),
        metadata,
        createdAt,
        updatedAt);
  }
}
