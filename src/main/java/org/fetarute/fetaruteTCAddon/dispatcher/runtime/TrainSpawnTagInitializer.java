package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import com.bergerkiller.bukkit.tc.properties.TrainPropertiesStore;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 初始化由 spawn pattern 生成列车的 FTA 身份与生命周期标签。
 *
 * <p>TrainCarts pattern 会复制模板列车的 tags，因此新车不能用 {@code addTags} 追加本次状态。这里对插件拥有的 key
 * 执行规范化覆盖，并删除本次未提供的可选值与上一列车遗留的瞬态控车状态。
 */
public final class TrainSpawnTagInitializer {

  /** 新车的实际 Depot 起点仍可用于 route index 0 恢复；驶离或折返 handoff 后写为 false。 */
  public static final String TAG_SPAWN_ORIGIN_PENDING = "FTA_SPAWN_ORIGIN_PENDING";

  /** 已实体化编组必须被物理销毁、不得在重载后恢复运营。 */
  public static final String TAG_MATERIALIZED_ROLLBACK_PENDING =
      "FTA_MATERIALIZED_ROLLBACK_PENDING";

  /** 物理移除标记的另一种来源。与未完成发车的 true 区分，避免把按表清车报告成编组异常。 */
  static final String RETIRED_TIMETABLE_TRAIN = "timetable-retired";

  /** 列车全局 ID：跨服后车名可能重复，跨边界的引用都用它。取值与本次运行 ID 相同。 */
  public static final String TAG_TRAIN_UID = "FTA_TRAIN_UID";

  /** 训练专车的票号与交路，模板复制、解编时不得带给另一列车。 */
  public static final String TAG_TUTORIAL = "FTA_TUTORIAL";

  private static final List<String> LIFECYCLE_TAG_KEYS =
      List.of(
          "FTA_RUN_ID",
          TAG_TRAIN_UID,
          RouteProgressRegistry.TAG_ROUTE_ID,
          RouteProgressRegistry.TAG_ROUTE_CODE,
          RouteProgressRegistry.TAG_LINE_CODE,
          RouteProgressRegistry.TAG_OPERATOR_CODE,
          "FTA_PATTERN",
          "FTA_DEPOT_ID",
          TAG_SPAWN_ORIGIN_PENDING,
          TAG_MATERIALIZED_ROLLBACK_PENDING,
          "FTA_SPAWN_PATTERN",
          "FTA_DEST_CODE",
          "FTA_DEST_NAME",
          "FTA_RUN_AT",
          RouteProgressRegistry.TAG_ROUTE_INDEX,
          RouteProgressRegistry.TAG_ROUTE_UPDATED_AT,
          "FTA_OP_TRIPS",
          "FTA_OP_MAX",
          "FTA_SPAWN_GROUP",
          TrainCartsTimetableDutyStore.TAG_DUTY,
          "FTA_TICKET_ID");

  private static final List<String> TRANSIENT_CONTROL_TAG_KEYS =
      List.of(
          PassageCheckpoint.TAG,
          DynamicTerminalCheckpoint.TAG,
          "FTA_LAST_LAUNCH_AT",
          "FTA_PENDING_LAUNCH_COMMAND",
          "FTA_LAUNCH_OWED",
          "FTA_LAST_SPEED_CMD_BPS",
          "FTA_LAST_SPEED_CMD_AT",
          "FTA_DOOR_FIRST_STOP_DONE",
          "FTA_HAS_PASSENGERS",
          "FTA_MANUAL_HOLD",
          "FTA_MAINTENANCE_HOLD",
          TAG_TUTORIAL,
          "FTA_CALL",
          "FTA_OPERATOR",
          "FTA_LINE",
          "FTA_ROUTE",
          DriverControlTags.TAG_DRIVER,
          "FTA_DRIVE_SLOWDOWN_ORIG",
          "FTA_DRIVE_SPEEDLIMIT_ORIG");

  private TrainSpawnTagInitializer() {}

  /** 只标记本次出票生成的编组，写入后回读失败则由出车事务回滚。 */
  public static void markTutorial(TrainProperties train, UUID ticket, UUID route) {
    TrainTagHelper.writeTag(train, TAG_TUTORIAL, ticket + "/" + route);
    if (tutorialTicket(train).filter(ticket::equals).isEmpty()) {
      throw new IllegalStateException("训练车身份写入失败 " + ticket);
    }
  }

  /** 调度隔离只要求存在训练标记。即使运行身份不完整也不能拿来接运营班次。 */
  public static boolean hasTutorialTag(TrainProperties train) {
    return TrainTagHelper.readTagValue(train, TAG_TUTORIAL).isPresent();
  }

  /** 时刻表按列车名查询，不能为不存在的车新建属性。 */
  public static boolean isTutorialTrain(String name) {
    return name != null
        && TrainPropertiesStore.exists(name)
        && hasTutorialTag(TrainPropertiesStore.get(name));
  }

  /** 不凭车名清车：训练标记、生成票号、原交路必须三者一致。 */
  public static Optional<UUID> tutorialTicket(TrainProperties train) {
    return TrainTagHelper.readTagValue(train, TAG_TUTORIAL)
        .flatMap(
            tag ->
                TrainTagHelper.readUuidTag(train, TAG_TRAIN_UID)
                    .filter(
                        id ->
                            TrainTagHelper.readUuidTag(train, RouteProgressRegistry.TAG_ROUTE_ID)
                                .filter(route -> tag.equals(id + "/" + route))
                                .isPresent()));
  }

  /** 发车控制类瞬时标签：每次出车清掉，换了身份的列车（如拆下的半列车）也要清掉。 */
  public static List<String> transientControlTagKeys() {
    return TRANSIENT_CONTROL_TAG_KEYS;
  }

  /**
   * 标记一个已经实体化、但票据尚未完成提交的发车事务。
   *
   * <p>该标记故意复用 rollback pending 语义：若服务器在 footprint promotion
   * 或票据提交前关闭，内存事务会丢失，下一次启动必须销毁该物理编组而不是把它恢复为运营列车。
   *
   * @param properties 已实体化编组的 TrainCarts 属性
   */
  public static void markMaterializedSpawnTransactionPending(TrainProperties properties) {
    TrainTagHelper.writeTag(
        Objects.requireNonNull(properties, "properties"),
        TAG_MATERIALIZED_ROLLBACK_PENDING,
        "true");
  }

  /**
   * 清除已完成 promotion 与票据提交的实体化事务标记。
   *
   * <p>调用方必须保证票据提交已经成功；提前清除会让关闭或崩溃恢复无法识别未完成的物理编组。
   *
   * @param properties 已完成发车事务的 TrainCarts 属性
   */
  public static void clearMaterializedSpawnTransactionPending(TrainProperties properties) {
    TrainTagHelper.removeTagKey(
        Objects.requireNonNull(properties, "properties"), TAG_MATERIALIZED_ROLLBACK_PENDING);
  }

  /**
   * 同时覆盖 TrainCarts 名称与插件 owner tag。
   *
   * @param properties 新生成列车属性
   * @param trainName 本次调度分配的正式列车名
   */
  public static void initializeOwner(TrainProperties properties, String trainName) {
    Objects.requireNonNull(properties, "properties");
    if (trainName == null || trainName.isBlank()) {
      throw new IllegalArgumentException("trainName 不能为空");
    }
    String owner = trainName.trim();
    TrainTagHelper.writeTag(properties, RouteProgressRegistry.TAG_TRAIN_NAME, owner);
    properties.setTrainName(owner);
  }

  /**
   * 用本次 spawn 生命周期替换模板继承状态。
   *
   * <p>只接受插件声明拥有的生命周期 key；缺失或清洗后为空的 key 会被删除。每次 spawn 还会清除旧 route progress、ticket、门/乘客状态、人工/维护
   * Hold、 launch/speed 冷却与 legacy 路由身份，避免模板上一列车的运行事实污染新任务。车型级能力标签（例如人工 priority 与牌子 bypass）不在清理范围内。
   *
   * @param properties 新生成列车属性
   * @param lifecycleTags 本次生命周期标签原始值
   */
  public static void replaceLifecycleTags(
      TrainProperties properties, Map<String, String> lifecycleTags) {
    Objects.requireNonNull(properties, "properties");
    Map<String, String> values = lifecycleTags == null ? Map.of() : lifecycleTags;
    for (String key : LIFECYCLE_TAG_KEYS) {
      String value = sanitizeTagValue(values.get(key));
      if (value.isEmpty()) {
        TrainTagHelper.removeTagKey(properties, key);
      } else {
        TrainTagHelper.writeTag(properties, key, value);
      }
    }
    for (String key : TRANSIENT_CONTROL_TAG_KEYS) {
      TrainTagHelper.removeTagKey(properties, key);
    }
  }

  private static String sanitizeTagValue(String raw) {
    if (raw == null || raw.isBlank()) {
      return "";
    }
    String normalized = raw.trim().replace('=', '-').replace('|', '-');
    return normalized.replaceAll("\\s+", "_");
  }
}
