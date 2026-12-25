package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import com.bergerkiller.bukkit.tc.properties.TrainPropertiesStore;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;
import org.fetarute.fetaruteTCAddon.call.CallService;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SimpleTicketAssigner;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableDutyStore;

/**
 * 将交路恢复标记存进 TrainCarts 车辆标签，随实体和离线编组一起保存。
 *
 * <p>属性库可能保留没有实体的模板或旧属性，只有有效 group 或 OfflineGroup 才能占据交路。
 * 整服启动时给上轮表定车写入待移除标记；其他场景仍从存档恢复归属。筛选不创建属性、不加载区块。
 */
public final class TrainCartsTimetableDutyStore implements TimetableDutyStore, Listener {
  public static final String TAG_DUTY = "FTA_TIMETABLE_DUTY";

  private static final String RUN_ID = "FTA_RUN_ID";
  private static final Set<String> MANUAL_KEYS =
      Set.of(
          SimpleTicketAssigner.TAG_CALLED_TRAIN, SimpleTicketAssigner.TAG_CALL_TURNBACK,
          CallService.TAG_CALL_PLATFORM, CallService.TAG_CALL_ROUTE,
          CallService.TAG_CALL_EXTRA, CallService.TAG_EXTRA_TYPE);
  private static final Set<String> IDENTITY_KEYS;

  static {
    var keys = new HashSet<>(MANUAL_KEYS);
    Collections.addAll(
        keys,
        TAG_DUTY,
        RUN_ID,
        TrainSpawnTagInitializer.TAG_TRAIN_UID,
        RouteProgressRegistry.TAG_TRAIN_NAME,
        RouteProgressRegistry.TAG_ROUTE_ID,
        TrainSpawnTagInitializer.TAG_MATERIALIZED_ROLLBACK_PENDING);
    IDENTITY_KEYS = Set.copyOf(keys);
  }

  private final Consumer<String> audit;

  public TrainCartsTimetableDutyStore(Consumer<String> audit) {
    this.audit = audit;
  }

  private boolean startupHandled;

  /**
   * 整服开机时现实时间已经推进，旧的按表车不能在原地接着跑。
   *
   * <p>只有真正的 STARTUP 才能选车。运行中还会因重载、卸载或联挂多次重建占用，不能在那里再次选车。 此时授权门仍关闭，实际销毁和离线确认共用已有的 STOP_FIRST
   * 移除流程。不能在停服回调里操作实体。
   */
  @EventHandler
  public void onServerLoad(ServerLoadEvent event) {
    if (event.getType() != ServerLoadEvent.LoadType.STARTUP || startupHandled) {
      return;
    }
    startupHandled = true;
    int count = 0;
    for (TrainProperties properties : TrainPropertiesStore.getAll()) {
      if (isPreviousTimetableTrain(properties) && exists(properties)) {
        TrainTagHelper.writeTag(
            properties,
            TrainSpawnTagInitializer.TAG_MATERIALIZED_ROLLBACK_PENDING,
            TrainSpawnTagInitializer.RETIRED_TIMETABLE_TRAIN);
        count++;
      }
    }
    audit.accept("TIMETABLE_COLD_START 待移除的上轮表定车=" + count);
  }

  /** 当前是否仍发布同一张表不影响旧车身份。仅凭线路、列车名或单节车厢的标签不能授权移除。 */
  static boolean isPreviousTimetableTrain(TrainProperties properties) {
    if (properties == null
        || !properties.hasTags()
        || properties.hasOwners()
        || properties.hasOwnerPermissions()) {
      return false;
    }
    var tags = TrainTagHelper.uniformTags(properties, IDENTITY_KEYS).orElseGet(Map::of);
    String run = tags.get(RUN_ID);
    String name = tags.get(RouteProgressRegistry.TAG_TRAIN_NAME);
    String pending = tags.get(TrainSpawnTagInitializer.TAG_MATERIALIZED_ROLLBACK_PENDING);
    return Collections.disjoint(MANUAL_KEYS, tags.keySet())
        && (pending == null || TrainSpawnTagInitializer.RETIRED_TIMETABLE_TRAIN.equals(pending))
        && run != null
        && run.equals(tags.get(TrainSpawnTagInitializer.TAG_TRAIN_UID))
        && canonicalId(run)
        && canonicalId(tags.get(RouteProgressRegistry.TAG_ROUTE_ID))
        && name != null
        && name.equals(properties.getTrainName())
        && TimetableDutyStore.isRecordedDuty(tags.get(TAG_DUTY));
  }

  /** UUID.fromString 也接受缩写，销毁所需的身份必须与写入格式一致。 */
  private static boolean canonicalId(String value) {
    if (value == null || value.length() != 36) {
      return false;
    }
    try {
      return UUID.fromString(value).toString().equals(value);
    } catch (IllegalArgumentException malformed) {
      return false;
    }
  }

  @Override
  public Map<String, String> read() {
    Map<String, String> tokens = new HashMap<>();
    forEachExisting((name, token) -> token.ifPresent(value -> tokens.put(name, value)));
    return Map.copyOf(tokens);
  }

  /** 一次枚举同时核对车名和交路。无标签的离线车也有可能恢复，实体化回滚中的车不算持有人。 */
  @Override
  public void forEachExisting(BiConsumer<String, Optional<String>> visitor) {
    for (TrainProperties properties : TrainPropertiesStore.getAll()) {
      if (exists(properties)
          && !TrainTagHelper.readTagValue(
                  properties, TrainSpawnTagInitializer.TAG_MATERIALIZED_ROLLBACK_PENDING)
              .isPresent()) {
        visitor.accept(
            properties.getTrainName(), TrainTagHelper.readTagValue(properties, TAG_DUTY));
      }
    }
  }

  /** 账本每变一次就写一次：按车名直接取属性（名字大小写不一致时退回宽松查找），不扫全部属性，查不到不新建。 */
  @Override
  public void write(String trainName, Optional<String> token) {
    if (trainName == null || trainName.isBlank()) {
      return;
    }
    TrainProperties properties = TrainPropertiesStore.get(trainName);
    if (properties == null) {
      properties = TrainPropertiesStore.getRelaxed(trainName);
    }
    if (properties == null) {
      return;
    }
    TrainProperties target = properties;
    token.ifPresentOrElse(
        value -> TrainTagHelper.writeTag(target, TAG_DUTY, value),
        () -> TrainTagHelper.removeTagKey(target, TAG_DUTY));
  }

  private static boolean exists(TrainProperties properties) {
    return properties != null
        && ((properties.getHolder() != null && properties.getHolder().isValid())
            || properties.getTrainCarts().getOfflineGroups().contains(properties.getTrainName()));
  }
}
