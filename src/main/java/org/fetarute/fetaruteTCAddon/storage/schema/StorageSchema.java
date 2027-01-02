package org.fetarute.fetaruteTCAddon.storage.schema;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.fetarute.fetaruteTCAddon.storage.dialect.MySqlDialect;
import org.fetarute.fetaruteTCAddon.storage.dialect.SqlDialect;
import org.fetarute.fetaruteTCAddon.storage.dialect.SqliteDialect;

/** 针对 Railway Company 模型的 DDL 生成器，默认生成 SQLite 语句，可按方言调整。 */
public final class StorageSchema {

  private static final String DEFAULT_PREFIX = "fta_";
  private final String tablePrefix;

  public StorageSchema() {
    this(DEFAULT_PREFIX);
  }

  public StorageSchema(String tablePrefix) {
    this.tablePrefix = tablePrefix == null ? "" : tablePrefix;
    // 表前缀直接组成 SQL 标识符，不能通过 PreparedStatement 绑定。
    if (!this.tablePrefix.matches("[\\p{L}\\p{N}_$]*")) {
      throw new IllegalArgumentException("表前缀只能包含字母、数字、下划线和美元符号");
    }
  }

  public String tablePrefix() {
    return tablePrefix;
  }

  /** 生成 SQLite 所需的所有建表语句。 */
  public List<String> sqliteStatements() {
    return statements(new SqliteDialect());
  }

  /** 根据指定方言生成建表语句，供启动时迁移。 */
  public List<String> statements(SqlDialect dialect) {
    Objects.requireNonNull(dialect, "dialect");
    List<String> ddl = new ArrayList<>();
    ddl.add(playerIdentities(dialect));
    ddl.add(uniqueIndex(dialect, "player_identities_uuid", "player_identities", "player_uuid"));
    ddl.add(companies(dialect));
    ddl.add(uniqueIndex(dialect, "companies_code", "companies", "code"));
    ddl.add(companyMembers(dialect));
    ddl.add(index(dialect, "company_members_player", "company_members", "player_identity_id"));
    ddl.add(companyMemberInvites(dialect));
    ddl.add(
        index(
            dialect,
            "company_member_invites_player",
            "company_member_invites",
            "player_identity_id"));
    ddl.add(operators(dialect));
    ddl.add(lines(dialect));
    ddl.add(uniqueIndex(dialect, "lines_code", "lines", "operator_id, code"));
    ddl.add(stations(dialect));
    ddl.add(uniqueIndex(dialect, "stations_code", "stations", "operator_id, code"));
    ddl.add(stationGroups(dialect));
    ddl.add(stationGroupMembers(dialect));
    ddl.add(controlZones(dialect));
    ddl.add(controlZoneMembers(dialect));
    ddl.add(routes(dialect));
    ddl.add(uniqueIndex(dialect, "routes_code", "routes", "line_id, code"));
    ddl.add(routeStops(dialect));
    ddl.add(
        formatDdl(
            """
        CREATE TABLE IF NOT EXISTS %s (
          preview_id %s PRIMARY KEY,
          identity_id %s NOT NULL,
          route_id %s NOT NULL,
          stop_seq %s NOT NULL,
          before_secs %s,
          after_secs %s NOT NULL,
          revision %s NOT NULL,
          committed_at %s NOT NULL
        );
        """,
            table("editor_dwell_receipts"),
            dialect.uuidType(),
            dialect.uuidType(),
            dialect.uuidType(),
            dialect.intType(),
            dialect.intType(),
            dialect.intType(),
            dialect.stringType(),
            dialect.timestampType()));
    ddl.add(
        formatDdl(
            """
        CREATE TABLE IF NOT EXISTS %s (
          preview_id %s PRIMARY KEY,
          identity_id %s NOT NULL,
          route_id %s NOT NULL,
          before_stop %s NOT NULL,
          after_stop %s NOT NULL,
          revision %s NOT NULL,
          committed_at %s NOT NULL
        );
        """,
            table("editor_stop_receipts"),
            dialect.uuidType(),
            dialect.uuidType(),
            dialect.uuidType(),
            dialect.textType(),
            dialect.textType(),
            dialect.stringType(),
            dialect.timestampType()));
    ddl.add(index(dialect, "route_stops_route", "route_stops", "route_id"));
    ddl.add(timetables(dialect));
    ddl.add(uniqueIndex(dialect, "timetables_code", "timetables", "line_id, code"));
    ddl.add(index(dialect, "timetables_status", "timetables", "status"));
    ddl.add(timetableTrips(dialect));
    ddl.add(
        uniqueIndex(dialect, "timetable_trips_code", "timetable_trips", "timetable_id, trip_code"));
    ddl.add(index(dialect, "timetable_trips_route", "timetable_trips", "route_id"));
    ddl.add(timetableDuties(dialect));
    ddl.add(
        uniqueIndex(
            dialect, "timetable_duties_code", "timetable_duties", "timetable_id, duty_code"));
    ddl.add(timetableBaselines(dialect));
    ddl.add(timetablePlatformPlans(dialect));
    ddl.add(
        index(
            dialect,
            "timetable_baselines_neighbor",
            "timetable_baselines",
            "neighbor_timetable_id"));
    ddl.add(hudTemplates(dialect));
    ddl.add(uniqueIndex(dialect, "hud_templates_key", "hud_templates", "company_id, type, name"));
    ddl.add(hudLineBindings(dialect));
    ddl.add(consistPlans(dialect));
    ddl.add(timetablePlans(dialect));
    ddl.add(timetablePlanBindings(dialect));
    ddl.add(pidsScreens(dialect));
    ddl.add(pidsBulletins(dialect));
    ddl.add(pendingCalls(dialect));
    ddl.add(railNodes(dialect, "rail_nodes"));
    ddl.add(index(dialect, "rail_nodes_world", "rail_nodes", "world_id"));
    // 拆牌、建牌同步按坐标查删节点（主线程同步执行），不能扫整个世界。
    ddl.add(index(dialect, "rail_nodes_position", "rail_nodes", "world_id, x, y, z"));
    ddl.add(railNodes(dialect, "rail_snapshot_nodes"));
    ddl.add(index(dialect, "rail_snapshot_nodes_world", "rail_snapshot_nodes", "world_id"));
    ddl.add(railPendingRebuildCells(dialect));
    ddl.add(railEdges(dialect));
    ddl.add(index(dialect, "rail_edges_world", "rail_edges", "world_id"));
    ddl.add(railInterlockingSnapshots(dialect));
    ddl.add(railEdgeOverrides(dialect));
    ddl.add(index(dialect, "rail_edge_overrides_world", "rail_edge_overrides", "world_id"));
    ddl.add(railComponentCautions(dialect));
    ddl.add(index(dialect, "rail_component_cautions_world", "rail_component_cautions", "world_id"));
    ddl.add(railGraphSnapshots(dialect));
    ddl.add(railPortalLinks(dialect));
    ddl.add(
        formatDdl(
            """
       CREATE TABLE IF NOT EXISTS %s (
         player_identity_id %s PRIMARY KEY,
         progress %s NOT NULL,
         FOREIGN KEY (player_identity_id) REFERENCES %s(id) ON DELETE CASCADE
       );
       """,
            table("travel_passports"),
            dialect.uuidType(),
            dialect.jsonType(),
            table("player_identities")));
    ddl.add(driveTaskRecords(dialect));
    ddl.add(
        formatDdl(
            "CREATE TABLE IF NOT EXISTS %s (server_id %s PRIMARY KEY, revision BIGINT NOT NULL);",
            table("inspector_depot_versions"), dialect.stringType()));
    ddl.add(
        formatDdl(
            "CREATE TABLE IF NOT EXISTS %s (server_id %s NOT NULL, selector %s NOT NULL, PRIMARY KEY (server_id, selector));",
            table("inspector_depots"), dialect.stringType(), dialect.stringType()));
    // 原记录过期时一起移除去重标记，累计值与已解锁成就仍留在护照中。
    ddl.add(
        formatDdl(
            """
        CREATE TABLE IF NOT EXISTS %s (
          record_id %s PRIMARY KEY,
          FOREIGN KEY (record_id) REFERENCES %s(id) ON DELETE CASCADE
        );
        """,
            table("passport_duty_credits"), dialect.uuidType(), table("drive_task_records")));
    ddl.add(
        index(
            dialect,
            "drive_task_records_player",
            "drive_task_records",
            "player_uuid, finished_at"));
    ddl.add(index(dialect, "drive_task_records_finished", "drive_task_records", "finished_at"));
    ddl.add(driveLicenses(dialect));
    ddl.add(driveLicenseTraining(dialect));
    return Collections.unmodifiableList(ddl);
  }

  private String playerIdentities(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    id %s PRIMARY KEY,
                    player_uuid %s NOT NULL,
                    name %s NOT NULL,
                    auth_type %s NOT NULL,
                    external_ref %s,
                    metadata %s,
                    created_at %s NOT NULL,
                    updated_at %s NOT NULL
                );
                """,
        table("player_identities"),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.jsonType(),
        dialect.timestampType(),
        dialect.timestampType());
  }

  private String companies(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    id %s PRIMARY KEY,
                    code %s NOT NULL,
                    name %s NOT NULL,
                    secondary_name %s,
                    owner_identity_id %s NOT NULL,
                    status %s NOT NULL,
                    balance_minor %s NOT NULL,
                    metadata %s,
                    created_at %s NOT NULL,
                    updated_at %s NOT NULL,
                    FOREIGN KEY (owner_identity_id) REFERENCES %s(id) ON DELETE RESTRICT
                );
                """,
        table("companies"),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.bigIntType(),
        dialect.jsonType(),
        dialect.timestampType(),
        dialect.timestampType(),
        table("player_identities"));
  }

  private String companyMembers(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    company_id %s NOT NULL,
                    player_identity_id %s NOT NULL,
                    roles %s NOT NULL,
                    joined_at %s NOT NULL,
                    permissions %s,
                    PRIMARY KEY (company_id, player_identity_id),
                    FOREIGN KEY (company_id) REFERENCES %s(id) ON DELETE CASCADE,
                    FOREIGN KEY (player_identity_id) REFERENCES %s(id) ON DELETE CASCADE
                );
                """,
        table("company_members"),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.jsonType(),
        dialect.timestampType(),
        dialect.jsonType(),
        table("companies"),
        table("player_identities"));
  }

  private String companyMemberInvites(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    company_id %s NOT NULL,
                    player_identity_id %s NOT NULL,
                    roles %s NOT NULL,
                    invited_by_identity_id %s NOT NULL,
                    invited_at %s NOT NULL,
                    PRIMARY KEY (company_id, player_identity_id),
                    FOREIGN KEY (company_id) REFERENCES %s(id) ON DELETE CASCADE,
                    FOREIGN KEY (player_identity_id) REFERENCES %s(id) ON DELETE CASCADE,
                    FOREIGN KEY (invited_by_identity_id) REFERENCES %s(id) ON DELETE CASCADE
                );
                """,
        table("company_member_invites"),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.jsonType(),
        dialect.uuidType(),
        dialect.timestampType(),
        table("companies"),
        table("player_identities"),
        table("player_identities"));
  }

  private String operators(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    id %s PRIMARY KEY,
                    code %s NOT NULL,
                    code_key %s NOT NULL UNIQUE,
                    company_id %s NOT NULL,
                    name %s NOT NULL,
                    secondary_name %s,
                    color_theme %s,
                    priority %s NOT NULL,
                    description %s,
                    metadata %s,
                    created_at %s NOT NULL,
                    updated_at %s NOT NULL,
                    FOREIGN KEY (company_id) REFERENCES %s(id) ON DELETE CASCADE
                );
                """,
        table("operators"),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.codeKeyType(),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.intType(),
        dialect.stringType(),
        dialect.jsonType(),
        dialect.timestampType(),
        dialect.timestampType(),
        table("companies"));
  }

  private String lines(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    id %s PRIMARY KEY,
                    code %s NOT NULL,
                    operator_id %s NOT NULL,
                    name %s NOT NULL,
                    secondary_name %s,
                    service_type %s NOT NULL,
                    color %s,
                    status %s NOT NULL,
                    spawn_freq_baseline_sec %s,
                    metadata %s,
                    created_at %s NOT NULL,
                    updated_at %s NOT NULL,
                    FOREIGN KEY (operator_id) REFERENCES %s(id) ON DELETE CASCADE
                );
                """,
        table("lines"),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.intType(),
        dialect.jsonType(),
        dialect.timestampType(),
        dialect.timestampType(),
        table("operators"));
  }

  private String stations(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    id %s PRIMARY KEY,
                    code %s NOT NULL,
                    operator_id %s NOT NULL,
                    primary_line_id %s,
                    name %s NOT NULL,
                    secondary_name %s,
                    world %s,
                    x %s,
                    y %s,
                    z %s,
                    yaw %s,
                    pitch %s,
                    graph_node_id %s,
                    amenities %s,
                    metadata %s,
                    created_at %s NOT NULL,
                    updated_at %s NOT NULL,
                    FOREIGN KEY (operator_id) REFERENCES %s(id) ON DELETE CASCADE,
                    FOREIGN KEY (primary_line_id) REFERENCES %s(id) ON DELETE SET NULL
                );
                """,
        table("stations"),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.doubleType(),
        dialect.doubleType(),
        dialect.doubleType(),
        dialect.doubleType(),
        dialect.doubleType(),
        dialect.stringType(),
        dialect.jsonType(),
        dialect.jsonType(),
        dialect.timestampType(),
        dialect.timestampType(),
        table("operators"),
        table("lines"));
  }

  /**
   * 车站组（乘客视角的换乘站）。
   *
   * <p>唯一约束写在表内而不是单独的 {@code CREATE INDEX IF NOT EXISTS}：后者 MySQL 不支持，表内 {@code UNIQUE} 两种后端都能建。
   */
  private String stationGroups(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    id %s PRIMARY KEY,
                    company_id %s NOT NULL,
                    code %s NOT NULL,
                    name %s NOT NULL,
                    secondary_name %s,
                    metadata %s,
                    created_at %s NOT NULL,
                    updated_at %s NOT NULL,
                    UNIQUE (company_id, code),
                    FOREIGN KEY (company_id) REFERENCES %s(id) ON DELETE CASCADE
                );
                """,
        table("station_groups"),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.jsonType(),
        dialect.timestampType(),
        dialect.timestampType(),
        table("companies"));
  }

  /** 车站组成员；{@code station_id} 全局唯一，即一个车站最多属于一个组。 */
  private String stationGroupMembers(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    group_id %s NOT NULL,
                    station_id %s NOT NULL UNIQUE,
                    transfer_type %s NOT NULL DEFAULT 'IN_STATION',
                    walk_secs %s,
                    sort_order %s NOT NULL DEFAULT 0,
                    badge %s,
                    PRIMARY KEY (group_id, station_id),
                    FOREIGN KEY (group_id) REFERENCES %s(id) ON DELETE CASCADE,
                    FOREIGN KEY (station_id) REFERENCES %s(id) ON DELETE CASCADE
                );
                """,
        table("station_group_members"),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.intType(),
        dialect.intType(),
        dialect.stringType(),
        table("station_groups"),
        table("stations"));
  }

  /** 控制区（站场图屏绑定的一片站场，将来的信号楼辖区）；代码在同一运营商内唯一，唯一约束写在表内。 */
  private String controlZones(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    id %s PRIMARY KEY,
                    operator_id %s NOT NULL,
                    code %s NOT NULL,
                    name %s NOT NULL,
                    secondary_name %s,
                    metadata %s,
                    created_at %s NOT NULL,
                    updated_at %s NOT NULL,
                    UNIQUE (operator_id, code),
                    FOREIGN KEY (operator_id) REFERENCES %s(id) ON DELETE CASCADE
                );
                """,
        table("control_zones"),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.jsonType(),
        dialect.timestampType(),
        dialect.timestampType(),
        table("operators"));
  }

  /** 控制区成员：车站或车库，按代码记；车库在库里没有实体，所以不连外键。 */
  private String controlZoneMembers(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    zone_id %s NOT NULL,
                    member_kind %s NOT NULL,
                    member_code %s NOT NULL,
                    sort_order %s NOT NULL DEFAULT 0,
                    PRIMARY KEY (zone_id, member_kind, member_code),
                    FOREIGN KEY (zone_id) REFERENCES %s(id) ON DELETE CASCADE
                );
                """,
        table("control_zone_members"),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.intType(),
        table("control_zones"));
  }

  private String routes(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    id %s PRIMARY KEY,
                    code %s NOT NULL,
                    line_id %s NOT NULL,
                    name %s NOT NULL,
                    secondary_name %s,
                    pattern_type %s NOT NULL,
                    operation_type %s NOT NULL,
                    distance_m %s,
                    runtime_secs %s,
                    metadata %s,
                    created_at %s NOT NULL,
                    updated_at %s NOT NULL,
                    FOREIGN KEY (line_id) REFERENCES %s(id) ON DELETE CASCADE
                );
                """,
        table("routes"),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.intType(),
        dialect.intType(),
        dialect.jsonType(),
        dialect.timestampType(),
        dialect.timestampType(),
        table("lines"));
  }

  private String routeStops(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    route_id %s NOT NULL,
                    sequence %s NOT NULL,
                    station_id %s,
                    waypoint_node_id %s,
                    dwell_secs %s,
                    pass_type %s NOT NULL,
                    notes %s,
                    PRIMARY KEY (route_id, sequence),
                    FOREIGN KEY (route_id) REFERENCES %s(id) ON DELETE CASCADE,
                    FOREIGN KEY (station_id) REFERENCES %s(id) ON DELETE SET NULL
                );
                """,
        table("route_stops"),
        dialect.uuidType(),
        dialect.intType(),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.intType(),
        dialect.stringType(),
        dialect.stringType(),
        table("routes"),
        table("stations"));
  }

  /**
   * 时刻表表头，含各 route 的站间时分档案。
   *
   * <p>档案（{@code route_plans}）做成 JSON 而不是独立表，是因为它对时刻表是整体替换的：一条线路下几条
   * route、每条二十来个停靠点，读写永远是整份，拆成子表只会多一次 join 和一套"半份档案"的失败模式。 发车表与车辆交路则相反——它们按趟增删、需要按编号唯一，所以各自单列成表。
   */
  private String timetables(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    id %s PRIMARY KEY,
                    company_id %s NOT NULL,
                    operator_id %s NOT NULL,
                    line_id %s NOT NULL,
                    code %s NOT NULL,
                    name %s NOT NULL,
                    status %s NOT NULL,
                    zone_id %s NOT NULL,
                    service_start_second %s NOT NULL,
                    service_end_second %s NOT NULL,
                    route_plans %s NOT NULL,
                    notes %s,
                    created_at %s NOT NULL,
                    updated_at %s NOT NULL,
                    FOREIGN KEY (line_id) REFERENCES %s(id) ON DELETE CASCADE
                );
                """,
        table("timetables"),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.intType(),
        dialect.intType(),
        dialect.textType(),
        dialect.stringType(),
        dialect.timestampType(),
        dialect.timestampType(),
        table("lines"));
  }

  /** 发车表：一趟车一行，只存起点发车时刻与承担它的车辆交路。 */
  private String timetableTrips(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    id %s PRIMARY KEY,
                    timetable_id %s NOT NULL,
                    route_id %s NOT NULL,
                    duty_id %s,
                    sequence %s NOT NULL,
                    trip_code %s NOT NULL,
                    departure_second_of_day %s NOT NULL,
                    FOREIGN KEY (timetable_id) REFERENCES %s(id) ON DELETE CASCADE
                );
                """,
        table("timetable_trips"),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.intType(),
        dialect.stringType(),
        dialect.intType(),
        table("timetables"));
  }

  /**
   * 邻表基线：build 时读到的邻表身份（id + updatedAt）与冲突计数。publish 时用它判断邻表集合有没有变、要不要重检。
   *
   * <p>是新表而不是给 {@code fta_timetables} 加列：本项目没有 schema 迁移，新表会被 {@code CREATE TABLE IF NOT EXISTS}
   * 自动建出来。
   */
  private String timetableBaselines(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    timetable_id %s NOT NULL,
                    neighbor_timetable_id %s NOT NULL,
                    neighbor_code %s NOT NULL,
                    neighbor_updated_at %s NOT NULL,
                    shared_resources %s NOT NULL,
                    conflicts_at_target %s NOT NULL,
                    stale_against_graph %s NOT NULL,
                    PRIMARY KEY (timetable_id, neighbor_timetable_id),
                    FOREIGN KEY (timetable_id) REFERENCES %s(id) ON DELETE CASCADE
                );
                """,
        table("timetable_baselines"),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.timestampType(),
        dialect.intType(),
        dialect.intType(),
        dialect.intType(),
        table("timetables"));
  }

  /**
   * 计划股道：一趟车在某个动态站台停靠的计划股道（build 时按站台组容量排出），运行时作为选台偏好。
   *
   * <p>新表（{@code CREATE TABLE IF NOT EXISTS}），旧库自动建出；旧表没有计划，运行时照旧选台，重新 build 才有。
   */
  private String timetablePlatformPlans(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    timetable_id %s NOT NULL,
                    trip_id %s NOT NULL,
                    stop_sequence %s NOT NULL,
                    node_id %s NOT NULL,
                    PRIMARY KEY (timetable_id, trip_id, stop_sequence),
                    FOREIGN KEY (timetable_id) REFERENCES %s(id) ON DELETE CASCADE
                );
                """,
        table("timetable_platform_plans"),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.intType(),
        dialect.stringType(),
        table("timetables"));
  }

  /**
   * 车辆交路：一辆车从出库到回库之间承担的一串班次。
   *
   * <p>{@code end_depot_node_id} 是"每辆车最终都会回库"这条不变量的物理落点，因此是 NOT NULL—— 没有回库端点的 duty
   * 是一条没有出口的链，不允许落库。{@code create_route_id}/{@code return_route_id} 是两端的走行线路， 为空表示首班/末班 route
   * 本身从车库始发/以销毁收尾；{@code return_second} 是回库票的发出时刻。
   */
  private String timetableDuties(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    id %s PRIMARY KEY,
                    timetable_id %s NOT NULL,
                    sequence %s NOT NULL,
                    duty_code %s NOT NULL,
                    start_depot_node_id %s NOT NULL,
                    end_depot_node_id %s NOT NULL,
                    create_route_id %s,
                    return_route_id %s,
                    trip_ids %s NOT NULL,
                    planned_start_second %s NOT NULL,
                    return_second %s NOT NULL,
                    planned_end_second %s NOT NULL,
                    close_reason %s NOT NULL,
                    consist_key %s,
                    split_from_trip_id %s,
                    joins_trip_id %s,
                    FOREIGN KEY (timetable_id) REFERENCES %s(id) ON DELETE CASCADE
                );
                """,
        table("timetable_duties"),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.intType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.textType(),
        dialect.intType(),
        dialect.intType(),
        dialect.intType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.uuidType(),
        dialect.uuidType(),
        table("timetables"));
  }

  private String hudTemplates(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    id %s PRIMARY KEY,
                    company_id %s NOT NULL,
                    type %s NOT NULL,
                    name %s NOT NULL,
                    content %s NOT NULL,
                    created_at %s NOT NULL,
                    updated_at %s NOT NULL,
                    FOREIGN KEY (company_id) REFERENCES %s(id) ON DELETE CASCADE
                );
                """,
        table("hud_templates"),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.textType(),
        dialect.timestampType(),
        dialect.timestampType(),
        table("companies"));
  }

  /**
   * 编组方案：挂在运营商下，按名字引用。{@code name_key} 是小写的方案名，唯一约束写在表内（MySQL 不支持 {@code CREATE INDEX IF NOT
   * EXISTS}）。
   */
  private String consistPlans(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    id %s PRIMARY KEY,
                    operator_id %s NOT NULL,
                    name %s NOT NULL,
                    name_key %s NOT NULL,
                    body %s NOT NULL,
                    created_at %s NOT NULL,
                    updated_at %s NOT NULL,
                    UNIQUE (operator_id, name_key),
                    FOREIGN KEY (operator_id) REFERENCES %s(id) ON DELETE CASCADE
                );
                """,
        table("consist_plans"),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.textType(),
        dialect.timestampType(),
        dialect.timestampType(),
        table("operators"));
  }

  /** 运行计划书：挂在运营商下，按 code 引用；正文是书的原文。唯一约束写在表内（MySQL 不支持 {@code CREATE INDEX IF NOT EXISTS}）。 */
  private String timetablePlans(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    id %s PRIMARY KEY,
                    operator_id %s NOT NULL,
                    code %s NOT NULL,
                    name %s NOT NULL,
                    body %s NOT NULL,
                    created_at %s NOT NULL,
                    updated_at %s NOT NULL,
                    UNIQUE (operator_id, code),
                    FOREIGN KEY (operator_id) REFERENCES %s(id) ON DELETE CASCADE
                );
                """,
        table("timetable_plans"),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.textType(),
        dialect.timestampType(),
        dialect.timestampType(),
        table("operators"));
  }

  /** 时刻表编号与运行计划书的绑定：每个运营商下的编号至多绑定一本。时刻表按线路存、联编时几条线同一编号，所以按编号而不是按表主键绑定， 编号也可以先绑定后编表。 */
  private String timetablePlanBindings(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    operator_id %s NOT NULL,
                    timetable_code %s NOT NULL,
                    plan_id %s NOT NULL,
                    PRIMARY KEY (operator_id, timetable_code),
                    FOREIGN KEY (operator_id) REFERENCES %s(id) ON DELETE CASCADE,
                    FOREIGN KEY (plan_id) REFERENCES %s(id) ON DELETE CASCADE
                );
                """,
        table("timetable_plan_bindings"),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.uuidType(),
        table("operators"),
        table("timetable_plans"));
  }

  private String hudLineBindings(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    line_id %s NOT NULL,
                    template_type %s NOT NULL,
                    template_id %s NOT NULL,
                    updated_at %s NOT NULL,
                    PRIMARY KEY (line_id, template_type),
                    FOREIGN KEY (line_id) REFERENCES %s(id) ON DELETE CASCADE,
                    FOREIGN KEY (template_id) REFERENCES %s(id) ON DELETE CASCADE
                );
                """,
        table("hud_line_bindings"),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.uuidType(),
        dialect.timestampType(),
        table("lines"),
        table("hud_templates"));
  }

  /**
   * 站台屏。车站按运营商代码 + 站码记录（与公开 API 一致），不设外键：车站删掉后屏幕仍在墙上，显示为空表。
   *
   * <p>同一世界同一方块同一朝向只能有一块屏幕，唯一约束写在表内（MySQL 不支持 {@code CREATE INDEX IF NOT EXISTS}）。
   *
   * <p>{@code layout_id} 是主布局；组合翻页时连主布局在内的布局清单存在 {@code page_layouts}（JSON 字符串数组，可空）。
   * 不认识这一列的旧版本照常按主布局显示；它改了主布局后清单第一项对不上，新版本就不再沿用旧的翻页。
   */
  private String pidsScreens(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    id %s PRIMARY KEY,
                    world_id %s NOT NULL,
                    x %s NOT NULL,
                    y %s NOT NULL,
                    z %s NOT NULL,
                    facing %s NOT NULL,
                    tile_rows %s NOT NULL,
                    tile_cols %s NOT NULL,
                    layout_id %s NOT NULL,
                    page_layouts %s,
                    operator_code %s,
                    station_code %s,
                    platforms %s,
                    line_codes %s,
                    rotation_operators %s,
                    zone_code %s,
                    workstation %s,
                    station_group %s,
                    appearance %s NOT NULL,
                    mode %s NOT NULL,
                    created_at %s NOT NULL,
                    updated_at %s NOT NULL,
                    UNIQUE (world_id, x, y, z, facing)
                );
                """,
        table("pids_screens"),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.intType(),
        dialect.intType(),
        dialect.intType(),
        dialect.stringType(),
        dialect.intType(),
        dialect.intType(),
        dialect.stringType(),
        dialect.jsonType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.jsonType(),
        dialect.jsonType(),
        dialect.jsonType(),
        dialect.stringType(),
        dialect.intType(),
        dialect.intType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.timestampType(),
        dialect.timestampType());
  }

  /**
   * 站台屏公告。运营商按代码记录（与站台屏绑定的车站一致），公司记编号用于权限；车站与线路清单各存为 JSON 字符串数组。
   *
   * <p>开始、结束时刻可空（立即、长期）；正文用长文本类型。
   */
  private String pidsBulletins(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    id %s PRIMARY KEY,
                    company_id %s NOT NULL,
                    operator_code %s NOT NULL,
                    station_codes %s,
                    line_codes %s,
                    level %s NOT NULL,
                    title %s NOT NULL,
                    title_secondary %s,
                    body %s,
                    body_secondary %s,
                    starts_at %s,
                    ends_at %s,
                    created_by %s,
                    created_at %s NOT NULL,
                    updated_at %s NOT NULL
                );
                """,
        table("pids_bulletins"),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.jsonType(),
        dialect.jsonType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.textType(),
        dialect.textType(),
        dialect.timestampType(),
        dialect.timestampType(),
        dialect.uuidType(),
        dialect.timestampType(),
        dialect.timestampType());
  }

  /** 还没派出的叫车：重启后按它重新排车出票。车站按运营商代码与站码记录（与站台屏一致），屏幕站台存为 JSON 字符串数组；派出、取消、超时即删除，行数很少。 */
  private String pendingCalls(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    id %s PRIMARY KEY,
                    player_uuid %s NOT NULL,
                    operator_code %s NOT NULL,
                    station_code %s NOT NULL,
                    screen_platforms %s,
                    direction_key %s NOT NULL,
                    line_id %s NOT NULL,
                    created_at %s NOT NULL,
                    eta_seconds %s
                );
                """,
        table("pending_calls"),
        dialect.uuidType(),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.jsonType(),
        dialect.textType(),
        dialect.uuidType(),
        dialect.timestampType(),
        dialect.intType());
  }

  /**
   * 节点表：{@code rail_nodes} 是节点牌子的当前状态，{@code rail_snapshot_nodes} 是最近一次建图时的节点，两者同构。
   *
   * <p>建图时的节点是新表：本项目没有 schema 迁移，旧库会被 {@code CREATE TABLE IF NOT EXISTS} 自动建出；表里没有记录时载入调度图回退到旧做法（见
   * {@code RailGraphService#loadFromStorage}）。
   */
  private String railNodes(SqlDialect dialect, String name) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    world_id %s NOT NULL,
                    node_id %s NOT NULL,
                    node_type %s NOT NULL,
                    x %s NOT NULL,
                    y %s NOT NULL,
                    z %s NOT NULL,
                    tc_destination %s,
                    waypoint_operator %s,
                    waypoint_origin %s,
                    waypoint_destination %s,
                    waypoint_track %s,
                    waypoint_sequence %s,
                    waypoint_kind %s,
                    door_direction %s,
                    PRIMARY KEY (world_id, node_id)
                );
                """,
        table(name),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.intType(),
        dialect.intType(),
        dialect.intType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.intType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.stringType());
  }

  /** 待重建方块；{@code node_id} 为空串表示 TCC 改轨（主键列不能为 NULL）。 */
  private String railPendingRebuildCells(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    world_id %s NOT NULL,
                    x %s NOT NULL,
                    y %s NOT NULL,
                    z %s NOT NULL,
                    node_id %s NOT NULL,
                    first_seen %s,
                    PRIMARY KEY (world_id, x, y, z, node_id)
                );
                """,
        table("rail_pending_rebuild_cells"),
        dialect.uuidType(),
        dialect.intType(),
        dialect.intType(),
        dialect.intType(),
        dialect.stringType(),
        dialect.timestampType());
  }

  private String railEdges(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    world_id %s NOT NULL,
                    node_a %s NOT NULL,
                    node_b %s NOT NULL,
                    length_blocks %s NOT NULL,
                    base_speed_limit %s NOT NULL,
                    bidirectional %s NOT NULL,
                    footprint_json %s NOT NULL DEFAULT '',
                    geometry_json %s,
                    PRIMARY KEY (world_id, node_a, node_b)
                );
                """,
        table("rail_edges"),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.intType(),
        dialect.doubleType(),
        dialect.intType(),
        dialect.stringType(),
        dialect.jsonType());
  }

  private String railEdgeOverrides(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    world_id %s NOT NULL,
                    node_a %s NOT NULL,
                    node_b %s NOT NULL,
                    speed_limit_bps %s,
                    temp_speed_limit_bps %s,
                    temp_speed_limit_until %s,
                    blocked_manual %s NOT NULL,
                    blocked_until %s,
                    updated_at %s NOT NULL,
                    PRIMARY KEY (world_id, node_a, node_b)
                );
                """,
        table("rail_edge_overrides"),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.doubleType(),
        dialect.doubleType(),
        dialect.timestampType(),
        dialect.intType(),
        dialect.timestampType(),
        dialect.timestampType());
  }

  private String railInterlockingSnapshots(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    world_id %s PRIMARY KEY,
                    snapshot_json %s NOT NULL
                );
                """,
        table("rail_interlocking_snapshots"), dialect.uuidType(), dialect.textType());
  }

  private String railComponentCautions(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    world_id %s NOT NULL,
                    component_key %s NOT NULL,
                    caution_speed_bps %s NOT NULL,
                    updated_at %s NOT NULL,
                    PRIMARY KEY (world_id, component_key)
                );
                """,
        table("rail_component_cautions"),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.doubleType(),
        dialect.timestampType());
  }

  private String railGraphSnapshots(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    world_id %s PRIMARY KEY,
                    built_at %s NOT NULL,
                    node_count %s NOT NULL,
                    edge_count %s NOT NULL,
                    node_signature %s NOT NULL
                );
                """,
        table("rail_graph_snapshots"),
        dialect.uuidType(),
        dialect.timestampType(),
        dialect.intType(),
        dialect.intType(),
        dialect.stringType());
  }

  private String railPortalLinks(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    from_world %s NOT NULL,
                    from_node %s NOT NULL,
                    to_world %s NOT NULL,
                    to_node %s NOT NULL,
                    source %s NOT NULL,
                    transit_blocks %s NOT NULL,
                    updated_at %s NOT NULL,
                    PRIMARY KEY (from_world, from_node)
                );
                """,
        table("rail_portal_links"),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.doubleType(),
        dialect.timestampType());
  }

  private String driveTaskRecords(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    id %s PRIMARY KEY,
                    server_id %s,
                    player_uuid %s NOT NULL,
                    player_name %s NOT NULL,
                    timetable_id %s NOT NULL,
                    trip_code %s NOT NULL,
                    service_date %s NOT NULL,
                    route_code %s NOT NULL,
                    train_name %s NOT NULL,
                    mode %s NOT NULL,
                    state %s NOT NULL,
                    points %s NOT NULL,
                    grade %s NOT NULL,
                    started_at %s NOT NULL,
                    finished_at %s NOT NULL,
                    detail_json %s NOT NULL
                );
                """,
        table("drive_task_records"),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.intType(),
        dialect.stringType(),
        dialect.timestampType(),
        dialect.timestampType(),
        dialect.textType());
  }

  private String driveLicenses(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    player_uuid %s NOT NULL,
                    player_name %s NOT NULL,
                    class_id %s NOT NULL,
                    granted_at %s NOT NULL,
                    granted_by %s NOT NULL,
                    PRIMARY KEY (player_uuid, class_id)
                );
                """,
        table("drive_licenses"),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.timestampType(),
        dialect.stringType());
  }

  private String driveLicenseTraining(SqlDialect dialect) {
    return formatDdl(
        """
                CREATE TABLE IF NOT EXISTS %s (
                    player_uuid %s NOT NULL,
                    player_name %s NOT NULL,
                    class_id %s NOT NULL,
                    runs %s NOT NULL,
                    last_at %s NOT NULL,
                    PRIMARY KEY (player_uuid, class_id)
                );
                """,
        table("drive_license_training"),
        dialect.uuidType(),
        dialect.stringType(),
        dialect.stringType(),
        dialect.intType(),
        dialect.timestampType());
  }

  private String formatDdl(String template, Object... args) {
    return template.replace("\n", "%n").formatted(args);
  }

  private String uniqueIndex(SqlDialect dialect, String name, String table, String columns) {
    return indexInternal(dialect, name, table, columns, true);
  }

  private String index(SqlDialect dialect, String name, String table, String columns) {
    return indexInternal(dialect, name, table, columns, false);
  }

  private String indexInternal(
      SqlDialect dialect, String name, String table, String columns, boolean unique) {
    Objects.requireNonNull(name, "name");
    String qualifier = unique ? "UNIQUE " : "";
    return "CREATE "
        + qualifier
        + (dialect instanceof MySqlDialect ? "INDEX " : "INDEX IF NOT EXISTS ")
        + indexName(name)
        + " ON "
        + table(table)
        + " ("
        + columns
        + ");";
  }

  private String table(String raw) {
    return tablePrefix + raw;
  }

  private String indexName(String raw) {
    return tablePrefix + raw;
  }
}
