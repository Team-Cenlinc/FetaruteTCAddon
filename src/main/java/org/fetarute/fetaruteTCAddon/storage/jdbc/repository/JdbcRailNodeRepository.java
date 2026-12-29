package org.fetarute.fetaruteTCAddon.storage.jdbc.repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailNodeRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointKind;
import org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointMetadata;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.storage.dialect.SqlDialect;

/**
 * JDBC 实现的 RailNode 仓库。
 *
 * <p>同一套读写也用于建图时的节点（{@code rail_snapshot_nodes}，见 {@link #SNAPSHOT_NODES_TABLE}）：两张表列相同。
 */
public final class JdbcRailNodeRepository extends JdbcRepositorySupport
    implements RailNodeRepository {

  /** 节点牌子的当前状态。 */
  public static final String NODES_TABLE = "rail_nodes";

  /** 最近一次建图时的节点：载入调度图时用它，与当前状态比对得出建图后改过的牌子。 */
  public static final String SNAPSHOT_NODES_TABLE = "rail_snapshot_nodes";

  private final String baseTable;
  private final Map<UUID, AtomicLong> revisions = new ConcurrentHashMap<>();

  @Override
  public long revision(UUID worldId) {
    return revisions.computeIfAbsent(worldId, ignored -> new AtomicLong()).get();
  }

  private void changed(UUID worldId) {
    revisions.computeIfAbsent(worldId, ignored -> new AtomicLong()).incrementAndGet();
  }

  public JdbcRailNodeRepository(
      DataSource dataSource,
      SqlDialect dialect,
      String tablePrefix,
      java.util.function.Consumer<String> debugLogger) {
    this(dataSource, dialect, tablePrefix, NODES_TABLE, debugLogger);
  }

  /**
   * @param baseTable 不带前缀的表名：{@link #NODES_TABLE} 或 {@link #SNAPSHOT_NODES_TABLE}
   */
  public JdbcRailNodeRepository(
      DataSource dataSource,
      SqlDialect dialect,
      String tablePrefix,
      String baseTable,
      java.util.function.Consumer<String> debugLogger) {
    super(dataSource, dialect, tablePrefix, debugLogger);
    this.baseTable = Objects.requireNonNull(baseTable, "baseTable");
  }

  @Override
  public List<RailNodeRecord> listByWorld(UUID worldId) {
    return list(Optional.of(worldId));
  }

  @Override
  public List<RailNodeRecord> listAll() {
    return list(Optional.empty());
  }

  private List<RailNodeRecord> list(Optional<UUID> worldId) {
    String sql =
        "SELECT world_id, node_id, node_type, x, y, z, tc_destination, waypoint_operator, waypoint_origin, waypoint_destination, waypoint_track, waypoint_sequence, waypoint_kind, door_direction FROM "
            + table(baseTable)
            + (worldId.isPresent() ? " WHERE world_id = ?" : "")
            + " ORDER BY node_id ASC";
    List<RailNodeRecord> results = new ArrayList<>();
    try (var connection = openConnection();
        var statement = connection.prepareStatement(sql)) {
      if (worldId.isPresent()) {
        setUuid(statement, 1, worldId.get());
      }
      try (var rs = statement.executeQuery()) {
        while (rs.next()) {
          results.add(mapRow(rs));
        }
      }
      return results;
    } catch (SQLException ex) {
      throw new StorageException("读取 " + baseTable + " 失败", ex);
    }
  }

  @Override
  public void renameNodes(Map<RailNodeRecord, RailNodeRecord> changes) {
    if (changes.isEmpty()) {
      return;
    }
    String sql =
        "UPDATE "
            + table(baseTable)
            + " SET node_id=?, tc_destination=?, waypoint_operator=? WHERE world_id=? AND node_id=?";
    try {
      inTransaction(
          connection -> {
            try (var statement = connection.prepareStatement(sql)) {
              for (var entry : changes.entrySet()) {
                var old = entry.getKey();
                var next = entry.getValue();
                statement.setString(1, next.nodeId().value());
                statement.setString(2, next.trainCartsDestination().orElse(null));
                statement.setString(3, next.waypointMetadata().orElseThrow().operator());
                setUuid(statement, 4, old.worldId());
                statement.setString(5, old.nodeId().value());
                statement.addBatch();
              }
              executeCheckedBatch(statement, changes.size());
              changes.keySet().stream()
                  .map(RailNodeRecord::worldId)
                  .distinct()
                  .forEach(this::changed);
            }
            return true;
          });
    } catch (SQLException ex) {
      throw new StorageException("批量更新节点代码失败", ex);
    }
  }

  @Override
  public void upsert(RailNodeRecord node) {
    Objects.requireNonNull(node, "node");
    String insert =
        "INSERT INTO "
            + table(baseTable)
            + " (world_id, node_id, node_type, x, y, z, tc_destination, waypoint_operator, waypoint_origin, waypoint_destination, waypoint_track, waypoint_sequence, waypoint_kind, door_direction)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    String sql =
        dialect.applyUpsert(
            insert,
            List.of("world_id", "node_id"),
            List.of(
                "node_type",
                "x",
                "y",
                "z",
                "tc_destination",
                "waypoint_operator",
                "waypoint_origin",
                "waypoint_destination",
                "waypoint_track",
                "waypoint_sequence",
                "waypoint_kind",
                "door_direction"));

    try (var connection = openConnection();
        var statement = connection.prepareStatement(sql)) {
      writeRow(statement, node);
      statement.executeUpdate();
      connection.commitIfNecessary();
      changed(node.worldId());
    } catch (SQLException ex) {
      throw new StorageException("写入 " + baseTable + " 失败", ex);
    }
  }

  @Override
  public List<RailNodeRecord> listByPosition(UUID worldId, int x, int y, int z) {
    Objects.requireNonNull(worldId, "worldId");
    String sql =
        "SELECT world_id, node_id, node_type, x, y, z, tc_destination, waypoint_operator, waypoint_origin, waypoint_destination, waypoint_track, waypoint_sequence, waypoint_kind, door_direction FROM "
            + table(baseTable)
            + " WHERE world_id = ? AND x = ? AND y = ? AND z = ?";
    List<RailNodeRecord> results = new ArrayList<>();
    try (var connection = openConnection();
        var statement = connection.prepareStatement(sql)) {
      setUuid(statement, 1, worldId);
      statement.setInt(2, x);
      statement.setInt(3, y);
      statement.setInt(4, z);
      try (var rs = statement.executeQuery()) {
        while (rs.next()) {
          results.add(mapRow(rs));
        }
      }
      return results;
    } catch (SQLException ex) {
      throw new StorageException("读取 " + baseTable + " 失败", ex);
    }
  }

  @Override
  public int delete(UUID worldId, NodeId nodeId) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(nodeId, "nodeId");
    String sql = "DELETE FROM " + table(baseTable) + " WHERE world_id = ? AND node_id = ?";
    try (var connection = openConnection();
        var statement = connection.prepareStatement(sql)) {
      setUuid(statement, 1, worldId);
      statement.setString(2, nodeId.value());
      int removed = statement.executeUpdate();
      connection.commitIfNecessary();
      changed(worldId);
      return removed;
    } catch (SQLException ex) {
      throw new StorageException("删除 " + baseTable + " 失败", ex);
    }
  }

  @Override
  public void deleteByPosition(UUID worldId, int x, int y, int z) {
    Objects.requireNonNull(worldId, "worldId");
    String sql =
        "DELETE FROM " + table(baseTable) + " WHERE world_id = ? AND x = ? AND y = ? AND z = ?";
    try (var connection = openConnection();
        var statement = connection.prepareStatement(sql)) {
      setUuid(statement, 1, worldId);
      statement.setInt(2, x);
      statement.setInt(3, y);
      statement.setInt(4, z);
      statement.executeUpdate();
      connection.commitIfNecessary();
      changed(worldId);
    } catch (SQLException ex) {
      throw new StorageException("删除 " + baseTable + " 失败", ex);
    }
  }

  @Override
  public void replaceWorld(UUID worldId, Collection<RailNodeRecord> nodes) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(nodes, "nodes");
    deleteWorld(worldId);
    if (nodes.isEmpty()) {
      return;
    }

    String insert =
        "INSERT INTO "
            + table(baseTable)
            + " (world_id, node_id, node_type, x, y, z, tc_destination, waypoint_operator, waypoint_origin, waypoint_destination, waypoint_track, waypoint_sequence, waypoint_kind, door_direction)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    try (var connection = openConnection();
        var statement = connection.prepareStatement(insert)) {
      for (RailNodeRecord node : nodes) {
        writeRow(statement, node);
        statement.addBatch();
      }
      statement.executeBatch();
      connection.commitIfNecessary();
      changed(worldId);
    } catch (SQLException ex) {
      throw new StorageException("写入 " + baseTable + " 失败", ex);
    }
  }

  @Override
  public void deleteWorld(UUID worldId) {
    Objects.requireNonNull(worldId, "worldId");
    String sql = "DELETE FROM " + table(baseTable) + " WHERE world_id = ?";
    try (var connection = openConnection();
        var statement = connection.prepareStatement(sql)) {
      setUuid(statement, 1, worldId);
      statement.executeUpdate();
      connection.commitIfNecessary();
      changed(worldId);
    } catch (SQLException ex) {
      throw new StorageException("清空 " + baseTable + " 失败", ex);
    }
  }

  private void writeRow(PreparedStatement statement, RailNodeRecord node) throws SQLException {
    setUuid(statement, 1, node.worldId());
    statement.setString(2, node.nodeId().value());
    statement.setString(3, node.nodeType().name());
    statement.setInt(4, node.x());
    statement.setInt(5, node.y());
    statement.setInt(6, node.z());
    statement.setString(7, node.trainCartsDestination().orElse(null));

    Optional<WaypointMetadata> metadataOpt = node.waypointMetadata();
    if (metadataOpt.isPresent()) {
      WaypointMetadata metadata = metadataOpt.get();
      statement.setString(8, metadata.operator());
      statement.setString(9, metadata.originStation());
      statement.setString(10, metadata.destinationStation().orElse(null));
      statement.setInt(11, metadata.trackNumber());
      statement.setString(12, metadata.sequence().orElse(null));
      statement.setString(13, metadata.kind().name());
    } else {
      statement.setObject(8, null);
      statement.setObject(9, null);
      statement.setObject(10, null);
      statement.setObject(11, null);
      statement.setObject(12, null);
      statement.setObject(13, null);
    }
    statement.setString(14, node.doorDirection().orElse(null));
  }

  private RailNodeRecord mapRow(ResultSet rs) throws SQLException {
    UUID worldId = requireUuid(rs, "world_id");
    String nodeIdRaw = rs.getString("node_id");
    String nodeTypeRaw = rs.getString("node_type");
    Integer x = readNullableInteger(rs, "x");
    Integer y = readNullableInteger(rs, "y");
    Integer z = readNullableInteger(rs, "z");
    if (nodeIdRaw == null || nodeTypeRaw == null || x == null || y == null || z == null) {
      throw new StorageException(baseTable + " 行缺少必要字段");
    }
    NodeType nodeType;
    try {
      nodeType = NodeType.valueOf(nodeTypeRaw.toUpperCase(java.util.Locale.ROOT));
    } catch (IllegalArgumentException ex) {
      throw new StorageException(baseTable + ".node_type 无法解析: " + nodeTypeRaw, ex);
    }

    Optional<String> tcDestination = Optional.ofNullable(rs.getString("tc_destination"));

    Optional<WaypointMetadata> waypointMetadata =
        readWaypointMetadata(
            rs.getString("waypoint_operator"),
            rs.getString("waypoint_origin"),
            rs.getString("waypoint_destination"),
            readNullableInteger(rs, "waypoint_track"),
            rs.getString("waypoint_sequence"),
            rs.getString("waypoint_kind"));

    // 旧行或没有开门方向时为 NULL，读成空；空白由记录的构造器归成空。
    Optional<String> doorDirection = Optional.ofNullable(rs.getString("door_direction"));

    return new RailNodeRecord(
        worldId,
        NodeId.of(nodeIdRaw),
        nodeType,
        x,
        y,
        z,
        tcDestination,
        waypointMetadata,
        doorDirection);
  }

  private Optional<WaypointMetadata> readWaypointMetadata(
      String operator,
      String origin,
      String destination,
      Integer track,
      String sequence,
      String kindRaw) {
    if (kindRaw == null || kindRaw.isBlank()) {
      return Optional.empty();
    }
    WaypointKind kind;
    try {
      kind = WaypointKind.valueOf(kindRaw.toUpperCase(java.util.Locale.ROOT));
    } catch (IllegalArgumentException ex) {
      debug(baseTable + ".waypoint_kind 无法解析: " + kindRaw);
      return Optional.empty();
    }
    if (operator == null || origin == null || track == null) {
      debug(baseTable + " waypoint 字段不完整: kind=" + kindRaw);
      return Optional.empty();
    }
    try {
      return Optional.of(
          new WaypointMetadata(
              operator,
              origin,
              Optional.ofNullable(destination),
              track,
              Optional.ofNullable(sequence),
              kind));
    } catch (RuntimeException ex) {
      debug(baseTable + " waypoint 元数据无效: kind=" + kindRaw + " msg=" + ex.getMessage());
      return Optional.empty();
    }
  }
}
