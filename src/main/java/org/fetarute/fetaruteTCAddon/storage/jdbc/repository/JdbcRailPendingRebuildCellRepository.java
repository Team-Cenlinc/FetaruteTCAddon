package org.fetarute.fetaruteTCAddon.storage.jdbc.repository;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.PendingRebuildCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailPendingRebuildCellRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.storage.dialect.SqlDialect;

/**
 * JDBC 实现的待重建方块仓库。
 *
 * <p>{@code node_id} 为空串表示 TCC 改轨（主键列不能为 NULL）。
 */
public final class JdbcRailPendingRebuildCellRepository extends JdbcRepositorySupport
    implements RailPendingRebuildCellRepository {

  private static final String TABLE = "rail_pending_rebuild_cells";

  public JdbcRailPendingRebuildCellRepository(
      DataSource dataSource,
      SqlDialect dialect,
      String tablePrefix,
      java.util.function.Consumer<String> debugLogger) {
    super(dataSource, dialect, tablePrefix, debugLogger);
  }

  @Override
  public List<PendingRebuildCell> listByWorld(UUID worldId) {
    Objects.requireNonNull(worldId, "worldId");
    try (var connection = openConnection()) {
      return readCells(connection, worldId);
    } catch (SQLException ex) {
      throw new StorageException("读取 " + TABLE + " 失败", ex);
    }
  }

  private List<PendingRebuildCell> readCells(ConnectionResource connection, UUID worldId)
      throws SQLException {
    String sql = "SELECT x, y, z, node_id, first_seen FROM " + table(TABLE) + " WHERE world_id = ?";
    List<PendingRebuildCell> results = new ArrayList<>();
    try (var statement = connection.prepareStatement(sql)) {
      setUuid(statement, 1, worldId);
      try (var rs = statement.executeQuery()) {
        while (rs.next()) {
          String node = rs.getString("node_id");
          results.add(
              new PendingRebuildCell(
                  new RailFootprintCell(rs.getInt("x"), rs.getInt("y"), rs.getInt("z")),
                  node == null || node.isEmpty() ? Optional.empty() : Optional.of(NodeId.of(node)),
                  Optional.ofNullable(readNullableInstant(rs, "first_seen"))));
        }
      }
      return results;
    }
  }

  @Override
  public void replaceWorld(UUID worldId, Collection<PendingRebuildCell> cells) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(cells, "cells");
    try {
      inTransaction(
          connection -> {
            try (var delete =
                connection.prepareStatement(
                    "DELETE FROM " + table(TABLE) + " WHERE world_id = ?")) {
              setUuid(delete, 1, worldId);
              delete.executeUpdate();
            }
            insertCells(connection, worldId, cells);
            return null;
          });
    } catch (SQLException ex) {
      throw new StorageException("写入 " + TABLE + " 失败", ex);
    }
  }

  @Override
  public void remove(UUID worldId, Collection<PendingRebuildCell> cells) {
    if (cells.isEmpty()) {
      return;
    }
    String sql =
        "DELETE FROM " + table(TABLE) + " WHERE world_id=? AND x=? AND y=? AND z=? AND node_id=?";
    try {
      inTransaction(
          connection -> {
            try (var delete = connection.prepareStatement(sql)) {
              for (var cell : cells) {
                bindKey(delete, worldId, cell);
                delete.addBatch();
              }
              executeCheckedBatch(delete, cells.size());
            }
            return null;
          });
    } catch (SQLException ex) {
      throw new StorageException("解除局部待重建封锁失败", ex);
    }
  }

  @Override
  public void restoreMissing(UUID worldId, Collection<PendingRebuildCell> cells) {
    if (cells.isEmpty()) {
      return;
    }
    try {
      inTransaction(
          connection -> {
            var missing = new java.util.HashSet<>(cells);
            missing.removeAll(readCells(connection, worldId));
            insertCells(connection, worldId, missing);
            return null;
          });
    } catch (SQLException ex) {
      throw new StorageException("恢复局部待重建封锁失败", ex);
    }
  }

  private void bindKey(PreparedStatement statement, UUID worldId, PendingRebuildCell cell)
      throws SQLException {
    setUuid(statement, 1, worldId);
    statement.setInt(2, cell.cell().x());
    statement.setInt(3, cell.cell().y());
    statement.setInt(4, cell.cell().z());
    statement.setString(5, cell.cause().map(NodeId::value).orElse(""));
  }

  private void insertCells(
      ConnectionResource connection, UUID worldId, Collection<PendingRebuildCell> cells)
      throws SQLException {
    if (cells.isEmpty()) {
      return;
    }
    try (var insert =
        connection.prepareStatement(
            "INSERT INTO "
                + table(TABLE)
                + " (world_id, x, y, z, node_id, first_seen) VALUES (?, ?, ?, ?, ?, ?)")) {
      for (var cell : cells) {
        bindKey(insert, worldId, cell);
        setInstant(insert, 6, cell.firstSeen().orElse(null));
        insert.addBatch();
      }
      insert.executeBatch();
    }
  }

  @Override
  public void deleteWorld(UUID worldId) {
    Objects.requireNonNull(worldId, "worldId");
    String sql = "DELETE FROM " + table(TABLE) + " WHERE world_id = ?";
    try (var connection = openConnection();
        var statement = connection.prepareStatement(sql)) {
      setUuid(statement, 1, worldId);
      statement.executeUpdate();
      connection.commitIfNecessary();
    } catch (SQLException ex) {
      throw new StorageException("清空 " + TABLE + " 失败", ex);
    }
  }
}
