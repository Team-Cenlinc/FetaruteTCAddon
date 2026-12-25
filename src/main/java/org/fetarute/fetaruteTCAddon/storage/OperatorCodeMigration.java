package org.fetarute.fetaruteTCAddon.storage;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.storage.dialect.SqlDialect;
import org.fetarute.fetaruteTCAddon.storage.schema.StorageSchema;

/** 将旧库的公司内唯一代码升级为全服唯一，保留原始大小写、主键与所有引用。 */
final class OperatorCodeMigration {
  private OperatorCodeMigration() {}

  /** 旧库允许冲突组的唯一键暂时为空，仓库仍将这些代码视为已占用。管理员消除冲突后，下次启动自动补键。 新库直接声明非空唯一键。分开检查列和索引，允许从中途失败的 DDL 继续升级。 */
  static void apply(
      Connection connection, StorageSchema schema, SqlDialect dialect, Consumer<String> warn)
      throws SQLException {
    String prefix = schema.tablePrefix();
    String table = prefix + "operators";
    try (var sql = connection.createStatement()) {
      boolean hasKey = false;
      try (var rows = sql.executeQuery("SELECT * FROM " + table + " WHERE 1=0")) {
        var columns = rows.getMetaData();
        for (int i = 1; i <= columns.getColumnCount(); i++) {
          if ("code_key".equalsIgnoreCase(columns.getColumnName(i))) {
            hasKey = true;
            break;
          }
        }
      }
      if (!hasKey) {
        sql.executeUpdate("ALTER TABLE " + table + " ADD COLUMN code_key " + dialect.codeKeyType());
      }
      if (!hasUniqueKey(connection, table)) {
        sql.executeUpdate(
            "CREATE UNIQUE INDEX " + prefix + "operators_global_code ON " + table + " (code_key)");
      }
    }

    Map<String, List<Existing>> groups = new LinkedHashMap<>();
    try (var sql = connection.createStatement();
        var rows =
            sql.executeQuery(
                "SELECT o.id, o.code, o.code_key, c.code AS company FROM "
                    + table
                    + " o LEFT JOIN "
                    + prefix
                    + "companies c ON o.company_id = c.id")) {
      while (rows.next()) {
        String code = rows.getString("code");
        groups
            .computeIfAbsent(Operator.codeKey(code), ignored -> new ArrayList<>())
            .add(
                new Existing(
                    rows.getObject("id"),
                    rows.getString("company") + "/" + code,
                    rows.getString("code_key")));
      }
    }
    try (var update =
        connection.prepareStatement("UPDATE " + table + " SET code_key = ? WHERE id = ?")) {
      for (var group : groups.entrySet()) {
        var entries = group.getValue();
        if (entries.size() > 1) {
          warn.accept(
              "运营商代码全服冲突，禁止重复注册，请核对牌子和交路后消除冲突并重启: "
                  + entries.stream().map(Existing::label).toList());
          continue;
        }
        var entry = entries.getFirst();
        if (!group.getKey().equals(entry.key())) {
          update.setString(1, group.getKey());
          update.setObject(2, entry.id());
          update.executeUpdate();
        }
      }
    }
  }

  private static boolean hasUniqueKey(Connection connection, String table) throws SQLException {
    try (var indexes =
        connection.getMetaData().getIndexInfo(connection.getCatalog(), null, table, true, false)) {
      while (indexes.next()) {
        if ("code_key".equalsIgnoreCase(indexes.getString("COLUMN_NAME"))) {
          return true;
        }
      }
      return false;
    }
  }

  /** 原样传回 JDBC 主键，以兼容 SQLite 文本 UUID 和 MySQL 二进制 UUID。 */
  private record Existing(Object id, String label, String key) {}
}
