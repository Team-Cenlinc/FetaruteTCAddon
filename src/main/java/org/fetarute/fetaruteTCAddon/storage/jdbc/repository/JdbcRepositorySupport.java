package org.fetarute.fetaruteTCAddon.storage.jdbc.repository;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.nio.ByteBuffer;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.storage.dialect.MySqlDialect;
import org.fetarute.fetaruteTCAddon.storage.dialect.SqlDialect;
import org.fetarute.fetaruteTCAddon.storage.dialect.SqliteDialect;
import org.fetarute.fetaruteTCAddon.storage.jdbc.JdbcConnectionContext;

/** JDBC 仓库通用的工具方法，封装 UUID/时间/JSON 转换与表名前缀处理。 */
abstract class JdbcRepositorySupport {

  private static final Type MAP_TYPE = new TypeToken<Map<String, Object>>() {}.getType();

  protected final DataSource dataSource;
  protected final SqlDialect dialect;
  protected final String tablePrefix;
  // MySQL 以 BINARY(16) 存储 UUID，SQLite 用字符串
  protected final boolean binaryUuid;
  // SQLite 使用 epoch millis 存储时间戳，避免 driver/类型推断差异
  protected final boolean epochMillisTimestamp;
  protected final Gson gson = new Gson();
  private final Consumer<String> debugLogger;

  protected JdbcRepositorySupport(
      DataSource dataSource, SqlDialect dialect, String tablePrefix, Consumer<String> debugLogger) {
    this.dataSource = dataSource;
    this.dialect = dialect;
    this.tablePrefix = tablePrefix == null ? "" : tablePrefix;
    this.binaryUuid = dialect instanceof MySqlDialect;
    this.epochMillisTimestamp = dialect instanceof SqliteDialect;
    this.debugLogger = debugLogger == null ? msg -> {} : debugLogger;
  }

  /** 逐条核对改码写入结果，防止并发删除或未命中的主键被当成改码成功。 */
  protected static void executeCheckedBatch(PreparedStatement statement, int expected)
      throws SQLException {
    int[] counts = statement.executeBatch();
    if (counts.length != expected || java.util.Arrays.stream(counts).anyMatch(n -> n != 1)) {
      throw new StorageException("批量改码行数不符，请重新预览");
    }
  }

  protected final ConnectionResource openConnection() throws SQLException {
    Connection txConnection = JdbcConnectionContext.current();
    if (txConnection != null) {
      return new ConnectionResource(txConnection, false);
    }
    return new ConnectionResource(dataSource.getConnection(), true);
  }

  /**
   * 在一个事务里做完 {@code work}。
   *
   * <p>调用方已经开了事务（{@link JdbcConnectionContext}）时直接复用，由调用方提交；否则自己借一条连接、关掉自动提交， 做完提交、出错回滚，归还前恢复自动提交。
   *
   * <p>一次写多行的操作都应该走这里：自动提交下每条语句各是一个事务，SQLite 每次都要落盘——时刻表几千行车次逐行提交要 3 秒多，放进一个事务约 40
   * 毫秒；中途失败也不会留下半份数据。
   *
   * @param work 在事务连接上执行的写入
   * @return {@code work} 的返回值
   */
  protected final <T> T inTransaction(SqlWork<T> work) throws SQLException {
    Objects.requireNonNull(work, "work");
    try (ConnectionResource connection = openConnection()) {
      if (!connection.owned) {
        return work.apply(connection);
      }
      Connection raw = connection.connection;
      boolean autoCommit = raw.getAutoCommit();
      raw.setAutoCommit(false);
      try {
        T result = work.apply(connection);
        raw.commit();
        return result;
      } catch (SQLException | RuntimeException ex) {
        raw.rollback();
        throw ex;
      } finally {
        raw.setAutoCommit(autoCommit);
      }
    }
  }

  /** 事务里的一段写入。 */
  @FunctionalInterface
  protected interface SqlWork<T> {
    T apply(ConnectionResource connection) throws SQLException;
  }

  protected void setUuid(PreparedStatement statement, int index, UUID uuid) throws SQLException {
    if (uuid == null) {
      statement.setObject(index, null);
      return;
    }
    if (binaryUuid) {
      statement.setBytes(index, uuidToBytes(uuid));
    } else {
      statement.setString(index, uuid.toString());
    }
  }

  protected UUID readUuid(ResultSet rs, String column) throws SQLException {
    if (binaryUuid) {
      byte[] bytes = rs.getBytes(column);
      if (bytes == null) {
        return null;
      }
      return bytesToUuid(bytes);
    }
    String value = rs.getString(column);
    return value == null ? null : UUID.fromString(value);
  }

  protected UUID requireUuid(ResultSet rs, String column) throws SQLException {
    UUID uuid = readUuid(rs, column);
    if (uuid == null) {
      throw new StorageException("UUID 列缺失: " + column);
    }
    return uuid;
  }

  /**
   * 读取可空整数列（兼容 SQLite 的动态类型与旧数据）。
   *
   * <p>SQLite 在历史数据/手工修改场景下可能出现 TEXT/空字符串等值；这里做一次“宽松读取”，尽量将数字字符串转换为 int，空字符串视为 null。
   *
   * @param rs ResultSet
   * @param column 列名
   * @return Integer 或 null
   * @throws SQLException 驱动层读取失败或值无法解析为整数
   */
  protected Integer readNullableInteger(ResultSet rs, String column) throws SQLException {
    Object raw = rs.getObject(column);
    if (raw == null) {
      return null;
    }
    if (raw instanceof Number number) {
      return number.intValue();
    }
    if (raw instanceof String value) {
      String trimmed = value.trim();
      if (trimmed.isEmpty()) {
        return null;
      }
      try {
        return Integer.parseInt(trimmed);
      } catch (NumberFormatException ex) {
        throw new SQLException("Bad value for type Integer: " + trimmed, ex);
      }
    }
    throw new SQLException("Bad value for type Integer: " + raw);
  }

  /**
   * 读取可空 double 列（兼容 SQLite 的动态类型与旧数据）。
   *
   * <p>SQLite 在历史数据/手工修改场景下可能出现 TEXT/空字符串等值；这里做一次“宽松读取”，尽量将数字字符串转换为 double，空字符串视为 null。
   *
   * @param rs ResultSet
   * @param column 列名
   * @return Double 或 null
   * @throws SQLException 驱动层读取失败或值无法解析为 double
   */
  protected Double readNullableDouble(ResultSet rs, String column) throws SQLException {
    Object raw = rs.getObject(column);
    if (raw == null) {
      return null;
    }
    if (raw instanceof Number number) {
      return number.doubleValue();
    }
    if (raw instanceof String value) {
      String trimmed = value.trim();
      if (trimmed.isEmpty()) {
        return null;
      }
      try {
        return Double.parseDouble(trimmed);
      } catch (NumberFormatException ex) {
        throw new SQLException("Bad value for type Double: " + trimmed, ex);
      }
    }
    throw new SQLException("Bad value for type Double: " + raw);
  }

  protected void setInstant(PreparedStatement statement, int index, Instant instant)
      throws SQLException {
    if (instant == null) {
      statement.setObject(index, null);
      return;
    }
    if (epochMillisTimestamp) {
      statement.setLong(index, instant.toEpochMilli());
    } else {
      statement.setTimestamp(index, Timestamp.from(instant));
    }
  }

  protected Instant readInstant(ResultSet rs, String column) throws SQLException {
    if (epochMillisTimestamp) {
      long value = rs.getLong(column);
      if (rs.wasNull()) {
        throw new StorageException("时间戳列缺失: " + column);
      }
      return Instant.ofEpochMilli(value);
    }
    Timestamp timestamp = rs.getTimestamp(column);
    if (timestamp == null) {
      throw new StorageException("时间戳列缺失: " + column);
    }
    return timestamp.toInstant();
  }

  /**
   * 读取可空时间戳列。
   *
   * <p>SQLite 使用 epoch millis 存储，因此需要兼容 Number/String 等值；MySQL 则直接读取 Timestamp。
   *
   * @return Instant 或 null
   */
  protected Instant readNullableInstant(ResultSet rs, String column) throws SQLException {
    if (epochMillisTimestamp) {
      Object raw = rs.getObject(column);
      if (raw == null) {
        return null;
      }
      if (raw instanceof Number number) {
        return Instant.ofEpochMilli(number.longValue());
      }
      if (raw instanceof String value) {
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
          return null;
        }
        try {
          return Instant.ofEpochMilli(Long.parseLong(trimmed));
        } catch (NumberFormatException ex) {
          throw new SQLException("Bad value for type Instant: " + trimmed, ex);
        }
      }
      throw new SQLException("Bad value for type Instant: " + raw);
    }
    Timestamp timestamp = rs.getTimestamp(column);
    return timestamp == null ? null : timestamp.toInstant();
  }

  protected String toJson(Map<String, Object> map) {
    if (map == null || map.isEmpty()) {
      return "{}";
    }
    return gson.toJson(map);
  }

  protected Map<String, Object> fromJson(String json) {
    if (json == null || json.isBlank()) {
      return Map.of();
    }
    Map<String, Object> parsed = gson.fromJson(json, MAP_TYPE);
    return parsed == null ? Map.of() : Map.copyOf(parsed);
  }

  protected String table(String raw) {
    return tablePrefix + raw;
  }

  protected void debug(String message) {
    debugLogger.accept(message);
  }

  protected void commitIfNecessary(Connection connection) throws SQLException {
    Objects.requireNonNull(connection, "connection");
    if (JdbcConnectionContext.isCurrent(connection)) {
      return;
    }
    // Hikari 默认自动提交，MySQL/未来支持可切换成显式事务时也能复用
    if (!connection.getAutoCommit()) {
      connection.commit();
    }
  }

  protected static final class ConnectionResource implements AutoCloseable {

    private final Connection connection;
    private final boolean owned;

    private ConnectionResource(Connection connection, boolean owned) {
      this.connection = Objects.requireNonNull(connection, "connection");
      this.owned = owned;
    }

    public PreparedStatement prepareStatement(String sql) throws SQLException {
      return connection.prepareStatement(sql);
    }

    public Statement createStatement() throws SQLException {
      return connection.createStatement();
    }

    public void commitIfNecessary() throws SQLException {
      if (JdbcConnectionContext.isCurrent(connection)) {
        return;
      }
      if (!connection.getAutoCommit()) {
        connection.commit();
      }
    }

    @Override
    public void close() throws SQLException {
      if (owned) {
        connection.close();
      }
    }
  }

  private byte[] uuidToBytes(UUID uuid) {
    ByteBuffer buffer = ByteBuffer.allocate(16);
    buffer.putLong(uuid.getMostSignificantBits());
    buffer.putLong(uuid.getLeastSignificantBits());
    return buffer.array();
  }

  private UUID bytesToUuid(byte[] bytes) {
    if (bytes.length != 16) {
      throw new StorageException("无效的 UUID 字节长度: " + bytes.length);
    }
    ByteBuffer buffer = ByteBuffer.wrap(bytes);
    return new UUID(buffer.getLong(), buffer.getLong());
  }
}
