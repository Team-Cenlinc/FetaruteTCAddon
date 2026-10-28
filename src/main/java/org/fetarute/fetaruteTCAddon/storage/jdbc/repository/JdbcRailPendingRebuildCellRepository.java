package org.fetarute.fetaruteTCAddon.storage.jdbc.repository;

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
    String sql = "SELECT x, y, z, node_id, first_seen FROM " + table(TABLE) + " WHERE world_id = ?";
    List<PendingRebuildCell> results = new ArrayList<>();
    try (var connection = openConnection();
        var statement = connection.prepareStatement(sql)) {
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
    } catch (SQLException ex) {
      throw new StorageException("读取 " + TABLE + " 失败", ex);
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
            if (cells.isEmpty()) {
              return null;
            }
            try (var insert =
                connection.prepareStatement(
                    "INSERT INTO "
                        + table(TABLE)
                        + " (world_id, x, y, z, node_id, first_seen) VALUES (?, ?, ?, ?, ?, ?)")) {
              for (PendingRebuildCell cell : cells) {
                setUuid(insert, 1, worldId);
                insert.setInt(2, cell.cell().x());
                insert.setInt(3, cell.cell().y());
                insert.setInt(4, cell.cell().z());
                insert.setString(5, cell.cause().map(NodeId::value).orElse(""));
                setInstant(insert, 6, cell.firstSeen().orElse(null));
                insert.addBatch();
              }
              insert.executeBatch();
            }
            return null;
          });
    } catch (SQLException ex) {
      throw new StorageException("写入 " + TABLE + " 失败", ex);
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
