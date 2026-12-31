package org.fetarute.fetaruteTCAddon.storage.jdbc.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.company.repository.RouteStopRepository;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.storage.dialect.SqlDialect;

/**
 * JDBC 实现的 RouteStop 仓库。
 *
 * <p>RouteStop 使用 (routeId, sequence) 作为主键，保证同一路线内顺序唯一；写入时通常采用“整表替换”策略： 先 {@code
 * deleteAll(routeId)} 再按 sequence 递增写入。
 */
public final class JdbcRouteStopRepository extends JdbcRepositorySupport
    implements RouteStopRepository {

  public JdbcRouteStopRepository(
      DataSource dataSource,
      SqlDialect dialect,
      String tablePrefix,
      java.util.function.Consumer<String> debugLogger) {
    super(dataSource, dialect, tablePrefix, debugLogger);
  }

  @Override
  public List<RouteStop> listByRoute(UUID routeId) {
    return list(Optional.of(routeId), false);
  }

  @Override
  public List<RouteStop> listAll() {
    return list(Optional.empty(), false);
  }

  @Override
  public List<RouteStop> listForEdit(UUID routeId) {
    if (org.fetarute.fetaruteTCAddon.storage.jdbc.JdbcConnectionContext.current() == null) {
      throw new IllegalStateException("停靠表锁需要事务");
    }
    return list(Optional.of(routeId), true);
  }

  private List<RouteStop> list(Optional<UUID> routeId, boolean lock) {
    String sql =
        "SELECT route_id, sequence, station_id, waypoint_node_id, dwell_secs, pass_type, notes FROM "
            + table("route_stops")
            + (routeId.isPresent() ? " WHERE route_id = ?" : "")
            + " ORDER BY sequence ASC"
            + (lock && !epochMillisTimestamp ? " FOR UPDATE" : "");
    List<RouteStop> results = new ArrayList<>();
    try (var connection = openConnection();
        var statement = connection.prepareStatement(sql)) {
      if (routeId.isPresent()) {
        setUuid(statement, 1, routeId.get());
      }
      try (var rs = statement.executeQuery()) {
        while (rs.next()) {
          results.add(mapRow(rs));
        }
      }
      return results;
    } catch (SQLException ex) {
      throw new StorageException("列出 RouteStop 失败", ex);
    }
  }

  @Override
  public void applyDwell(DwellReceipt receipt) {
    String update =
        "UPDATE "
            + table("route_stops")
            + " SET dwell_secs=? WHERE route_id=? AND sequence=? AND pass_type='STOP' AND dwell_secs"
            + (receipt.before().isPresent() ? "=?" : " IS NULL");
    String insert =
        "INSERT INTO "
            + table("editor_dwell_receipts")
            + " (preview_id,identity_id,route_id,stop_seq,before_secs,after_secs,revision,committed_at)"
            + " VALUES (?,?,?,?,?,?,?,?)";
    try {
      inTransaction(
          connection -> {
            try (var write = connection.prepareStatement(update);
                var audit = connection.prepareStatement(insert)) {
              write.setInt(1, receipt.seconds());
              setUuid(write, 2, receipt.route());
              write.setInt(3, receipt.sequence());
              if (receipt.before().isPresent()) {
                write.setInt(4, receipt.before().get());
              }
              if (write.executeUpdate() != 1) {
                throw new StorageException("停靠表已变更");
              }
              setUuid(audit, 1, receipt.preview());
              setUuid(audit, 2, receipt.identity());
              setUuid(audit, 3, receipt.route());
              audit.setInt(4, receipt.sequence());
              audit.setObject(5, receipt.before().orElse(null));
              audit.setInt(6, receipt.seconds());
              audit.setString(7, receipt.revision());
              setInstant(audit, 8, receipt.committedAt());
              if (audit.executeUpdate() != 1) {
                throw new StorageException("写入停站回执失败");
              }
              return true;
            }
          });
    } catch (SQLException ex) {
      throw new StorageException("停站时间提交失败", ex);
    }
  }

  @Override
  public Optional<DwellReceipt> receipt(UUID preview, UUID identity) {
    String sql =
        "SELECT route_id,stop_seq,before_secs,after_secs,revision,committed_at FROM "
            + table("editor_dwell_receipts")
            + " WHERE preview_id=? AND identity_id=?";
    try (var connection = openConnection();
        var statement = connection.prepareStatement(sql)) {
      setUuid(statement, 1, preview);
      setUuid(statement, 2, identity);
      try (var rs = statement.executeQuery()) {
        if (!rs.next()) {
          return Optional.empty();
        }
        int before = rs.getInt("before_secs");
        Optional<Integer> old = rs.wasNull() ? Optional.empty() : Optional.of(before);
        return Optional.of(
            new DwellReceipt(
                preview,
                identity,
                requireUuid(rs, "route_id"),
                rs.getInt("stop_seq"),
                old,
                rs.getInt("after_secs"),
                rs.getString("revision"),
                readInstant(rs, "committed_at")));
      }
    } catch (SQLException ex) {
      throw new StorageException("读取停站回执失败", ex);
    }
  }

  @Override
  public void updateReferences(Collection<RouteStop> stops) {
    if (stops.isEmpty()) {
      return;
    }
    String sql =
        "UPDATE "
            + table("route_stops")
            + " SET waypoint_node_id=?, notes=? WHERE route_id=? AND sequence=?";
    try {
      inTransaction(
          connection -> {
            try (var statement = connection.prepareStatement(sql)) {
              for (var stop : stops) {
                statement.setString(1, stop.waypointNodeId().orElse(null));
                statement.setString(2, stop.notes().orElse(null));
                setUuid(statement, 3, stop.routeId());
                statement.setInt(4, stop.sequence());
                statement.addBatch();
              }
              executeCheckedBatch(statement, stops.size());
            }
            return true;
          });
    } catch (SQLException ex) {
      throw new StorageException("批量更新停靠表引用失败", ex);
    }
  }

  private String stopInsert() {
    return "INSERT INTO "
        + table("route_stops")
        + " (route_id, sequence, station_id, waypoint_node_id, dwell_secs, pass_type, notes)"
        + " VALUES (?, ?, ?, ?, ?, ?, ?)";
  }

  @Override
  public void replaceStops(StopReceipt receipt, List<RouteStop> stops) {
    if (org.fetarute.fetaruteTCAddon.storage.jdbc.JdbcConnectionContext.current() == null
        || stops.isEmpty()
        || stops.stream().anyMatch(s -> !receipt.route().equals(s.routeId()))) {
      throw new IllegalStateException("须在交路事务中写入同一份非空停靠表");
    }
    String sql =
        "INSERT INTO "
            + table("editor_stop_receipts")
            + " (preview_id,identity_id,route_id,before_stop,after_stop,revision,committed_at) VALUES (?,?,?,?,?,?,?)";
    try (var connection = openConnection();
        var insert = connection.prepareStatement(stopInsert());
        var audit = connection.prepareStatement(sql)) {
      deleteAll(receipt.route());
      for (var stop : stops) {
        writeStop(insert, stop);
        insert.addBatch();
      }
      executeCheckedBatch(insert, stops.size());
      setUuid(audit, 1, receipt.preview());
      setUuid(audit, 2, receipt.identity());
      setUuid(audit, 3, receipt.route());
      audit.setString(4, receipt.before());
      audit.setString(5, receipt.after());
      audit.setString(6, receipt.revision());
      setInstant(audit, 7, receipt.committedAt());
      if (audit.executeUpdate() != 1) {
        throw new StorageException("写入停靠表回执失败");
      }
    } catch (SQLException ex) {
      throw new StorageException("提交停靠表失败", ex);
    }
  }

  @Override
  public Optional<StopReceipt> stopReceipt(UUID preview, UUID identity) {
    String sql =
        "SELECT route_id,before_stop,after_stop,revision,committed_at FROM "
            + table("editor_stop_receipts")
            + " WHERE preview_id=? AND identity_id=?";
    try (var connection = openConnection();
        var query = connection.prepareStatement(sql)) {
      setUuid(query, 1, preview);
      setUuid(query, 2, identity);
      try (var rs = query.executeQuery()) {
        if (!rs.next()) {
          return Optional.empty();
        }
        return Optional.of(
            new StopReceipt(
                preview,
                identity,
                requireUuid(rs, "route_id"),
                rs.getString("before_stop"),
                rs.getString("after_stop"),
                rs.getString("revision"),
                readInstant(rs, "committed_at")));
      }
    } catch (SQLException ex) {
      throw new StorageException("查询停靠表回执失败", ex);
    }
  }

  @Override
  public RouteStop save(RouteStop stop) {
    String insert = stopInsert();
    String sql =
        dialect.applyUpsert(
            insert,
            List.of("route_id", "sequence"),
            List.of("station_id", "waypoint_node_id", "dwell_secs", "pass_type", "notes"));
    try (var connection = openConnection();
        var statement = connection.prepareStatement(sql)) {
      writeStop(statement, stop);
      statement.executeUpdate();
      connection.commitIfNecessary();
      return stop;
    } catch (SQLException ex) {
      throw new StorageException("保存 RouteStop 失败", ex);
    }
  }

  @Override
  public void delete(UUID routeId, int sequence) {
    String sql = "DELETE FROM " + table("route_stops") + " WHERE route_id = ? AND sequence = ?";
    try (var connection = openConnection();
        var statement = connection.prepareStatement(sql)) {
      setUuid(statement, 1, routeId);
      statement.setInt(2, sequence);
      statement.executeUpdate();
      connection.commitIfNecessary();
    } catch (SQLException ex) {
      throw new StorageException("删除 RouteStop 失败", ex);
    }
  }

  @Override
  public void deleteAll(UUID routeId) {
    String sql = "DELETE FROM " + table("route_stops") + " WHERE route_id = ?";
    try (var connection = openConnection();
        var statement = connection.prepareStatement(sql)) {
      setUuid(statement, 1, routeId);
      statement.executeUpdate();
      connection.commitIfNecessary();
    } catch (SQLException ex) {
      throw new StorageException("清空 RouteStop 失败", ex);
    }
  }

  private void writeStop(java.sql.PreparedStatement statement, RouteStop stop) throws SQLException {
    setUuid(statement, 1, stop.routeId());
    statement.setInt(2, stop.sequence());
    setUuid(statement, 3, stop.stationId().orElse(null));
    statement.setString(4, stop.waypointNodeId().orElse(null));
    if (stop.dwellSeconds().isPresent()) {
      statement.setInt(5, stop.dwellSeconds().get());
    } else {
      statement.setObject(5, null);
    }
    statement.setString(6, stop.passType().name());
    statement.setString(7, stop.notes().orElse(null));
  }

  private RouteStop mapRow(ResultSet rs) throws SQLException {
    UUID routeId = requireUuid(rs, "route_id");
    int sequence = rs.getInt("sequence");
    UUID stationId = readUuid(rs, "station_id");
    String waypointNodeId = rs.getString("waypoint_node_id");
    Integer dwell = readNullableInteger(rs, "dwell_secs");
    String passType = rs.getString("pass_type");
    String notes = rs.getString("notes");
    return new RouteStop(
        routeId,
        sequence,
        Optional.ofNullable(stationId),
        Optional.ofNullable(waypointNodeId),
        Optional.ofNullable(dwell),
        RouteStopPassType.valueOf(passType),
        Optional.ofNullable(notes));
  }
}
