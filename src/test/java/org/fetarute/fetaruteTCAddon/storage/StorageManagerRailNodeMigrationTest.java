package org.fetarute.fetaruteTCAddon.storage;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.DriverManager;
import java.util.logging.Logger;
import org.fetarute.fetaruteTCAddon.utils.LoggerManager;
import org.junit.jupiter.api.Test;

/** 旧 TCC 数据库升级：当前节点与建图节点必须同时补齐新字段，保留数据并允许重复执行。 */
class StorageManagerRailNodeMigrationTest {
  @Test
  void upgradesBothNodeTablesWithoutLosingExistingRowsOrDoorDirections() throws Exception {
    StorageManager manager =
        new StorageManager(null, new LoggerManager(Logger.getAnonymousLogger()));
    assertEquals("fta_", manager.schema().tablePrefix());
    var migrate =
        StorageManager.class.getDeclaredMethod(
            "ensureRailNodeDoorDirectionColumn", java.sql.Connection.class);
    assertTrue(migrate.trySetAccessible());
    try (var connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
      try (var statement = connection.createStatement()) {
        statement.executeUpdate("CREATE TABLE fta_rail_nodes (node_id TEXT PRIMARY KEY)");
        statement.executeUpdate("CREATE TABLE fta_rail_snapshot_nodes (node_id TEXT PRIMARY KEY)");
        statement.executeUpdate("INSERT INTO fta_rail_nodes (node_id) VALUES ('kept')");
        statement.executeUpdate("INSERT INTO fta_rail_snapshot_nodes (node_id) VALUES ('kept')");
      }
      migrate.invoke(manager, connection);
      try (var statement = connection.createStatement()) {
        try (var rows =
            statement.executeQuery(
                "SELECT node_id, door_direction FROM fta_rail_nodes UNION ALL SELECT node_id, door_direction FROM fta_rail_snapshot_nodes")) {
          for (int i = 0; i < 2; i++) {
            assertTrue(rows.next());
            assertEquals("kept", rows.getString("node_id"));
            assertNull(rows.getString("door_direction"));
          }
          assertFalse(rows.next());
        }
        statement.executeUpdate("UPDATE fta_rail_nodes SET door_direction = 'left'");
        statement.executeUpdate("UPDATE fta_rail_snapshot_nodes SET door_direction = 'left'");
      }
      migrate.invoke(manager, connection);
      try (var statement = connection.createStatement();
          var rows =
              statement.executeQuery(
                  "SELECT door_direction FROM fta_rail_nodes UNION ALL SELECT door_direction FROM fta_rail_snapshot_nodes")) {
        for (int i = 0; i < 2; i++) {
          assertTrue(rows.next());
          assertEquals("left", rows.getString(1));
        }
        assertFalse(rows.next());
      }
    }
  }
}
