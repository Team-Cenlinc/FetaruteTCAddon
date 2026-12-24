package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteProgress;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.TrainNameNormalizer;

/**
 * 运行时 RouteProgress 缓存：按列车名追踪 routeId 与当前索引。
 *
 * <p>RouteProgress 常驻内存以获得更高更新频率；同时把 index 写回 TrainProperties tag，便于重启恢复。
 */
public final class RouteProgressRegistry {

  public static final String TAG_ROUTE_ID = "FTA_ROUTE_ID";
  public static final String TAG_OPERATOR_CODE = "FTA_OPERATOR_CODE";
  public static final String TAG_LINE_CODE = "FTA_LINE_CODE";
  public static final String TAG_ROUTE_CODE = "FTA_ROUTE_CODE";
  public static final String TAG_ROUTE_INDEX = "FTA_ROUTE_INDEX";
  public static final String TAG_ROUTE_UPDATED_AT = "FTA_ROUTE_UPDATED_AT";
  public static final String TAG_TRAIN_NAME = "FTA_TRAIN_NAME";
  private static final String TAG_ALIGNING = "FTA_STATION_ALIGNING";

  /** 只在 AutoStation 已接收下一站的停站任务、尚未提交到站时留下扣停依据。 标记不表示已到站，不得据此推进下标、重新开门或绕过联锁。首站原地停站不覆盖上一段记录。 */
  public static void markStationAlignment(
      TrainProperties properties, UUID route, int plannedIndex) {
    if (plannedIndex > 0
        && TrainTagHelper.readIntTag(properties, TAG_ROUTE_INDEX).orElse(-1) == plannedIndex - 1) {
      TrainTagHelper.writeTag(
          properties, TAG_ALIGNING, alignmentScope(properties, route, plannedIndex - 1));
    }
  }

  /** 验证后返回对位版本，供占用重建和停妥回调比对同一车次的同一次进站。 */
  static Optional<String> alignmentMarker(TrainProperties properties, RouteProgressEntry entry) {
    var marker = TrainTagHelper.readTagValue(properties, TAG_ALIGNING);
    if (marker.isEmpty() || entry.routeUuid() == null) {
      return Optional.empty();
    }
    return marker.filter(
        value -> value.equals(alignmentScope(properties, entry.routeUuid(), entry.currentIndex())));
  }

  private static String alignmentScope(TrainProperties properties, UUID route, int index) {
    return route
        + "|"
        + index
        + "|"
        + TrainTagHelper.readTagValue(properties, TAG_ROUTE_UPDATED_AT).orElse("")
        + "|"
        + TrainTagHelper.readTagValue(properties, TrainSpawnTagInitializer.TAG_TRAIN_UID).orElse("")
        + "|"
        + TrainTagHelper.readTagValue(properties, "FTA_RUN_ID").orElse("");
  }

  /** 实际站台到站已提交，清理本次对位标记。 */
  static void finishStationAlignment(TrainProperties properties) {
    TrainTagHelper.removeTagKey(properties, TAG_ALIGNING);
  }

  private final ConcurrentMap<String, RouteProgressEntry> entries = new ConcurrentHashMap<>();
  private final AtomicLong version = new AtomicLong();

  /**
   * 当前交路索引的<b>实际到达节点</b>（按列车 key）。
   *
   * <p>{@code lastPassedGraphNode} 会随列车驶过每个图节点被覆盖，车头出站之后就不再记得"是从哪条股道出来的"；而身后保护需要这个事实把后向路径钉在实际股道上（见
   * {@link #arrivalNodeAt}）。只由带现场证据的到达写入，推进到别的索引或换交路时作废。
   */
  private final ConcurrentMap<String, ArrivalAnchor> arrivalAnchors = new ConcurrentHashMap<>();

  /** 停车信号下正沿制动曲线刹向前方停车点、显示为减速的列车（见 {@link #displaySignal}）。 */
  private final Set<String> brakingCaution = ConcurrentHashMap.newKeySet();

  /** 返回进度快照版本。每次 route index、lastPassedGraphNode 或 signal 提交都会递增。 */
  public long version() {
    return version.get();
  }

  public Optional<RouteProgressEntry> get(String trainName) {
    String key = keyOf(trainName);
    if (key == null) {
      return Optional.empty();
    }
    return Optional.ofNullable(entries.get(key));
  }

  /**
   * 列车的物理位置：最后经过的图节点。
   *
   * <p>与 {@link RouteProgressEntry#currentIndex()} 指向的交路路径点不是同一个量——同一对路径点之间的两列车路径点相同，
   * 只有这里能分出谁在前。没有进度或尚未记录经过节点时返回空，调用方必须把它当作"位置未知"，不能拿路径点顶替。
   *
   * @param trainName 列车名
   * @return 最后经过的图节点
   */
  public Optional<NodeId> lastPassedGraphNode(String trainName) {
    return get(trainName).flatMap(RouteProgressEntry::lastPassedGraphNode);
  }

  /**
   * 列车在 {@code currentIndex} 这个交路路径点上实际到达的图节点。
   *
   * <p>DYNAMIC 站台就是选台结果、普通站就是声明站台——总之是列车真正走过的那一条。只有到达证据与当前进度属于同一交路、同一索引时才返回；
   * 否则（没有到达证据的初始化/移交、已推进到别的索引、换了交路）返回空，调用方必须按"未知"处理，不能拿路径点顶替。
   *
   * @param trainName 列车名
   * @param currentIndex 调用方所用的交路索引
   * @return 该索引上的实际到达节点
   */
  public Optional<NodeId> arrivalNodeAt(String trainName, int currentIndex) {
    String key = keyOf(trainName);
    if (key == null) {
      return Optional.empty();
    }
    ArrivalAnchor anchor = arrivalAnchors.get(key);
    RouteProgressEntry entry = entries.get(key);
    if (anchor == null
        || entry == null
        || anchor.currentIndex() != currentIndex
        || entry.currentIndex() != currentIndex
        || !anchor.routeId().equals(entry.routeId())) {
      return Optional.empty();
    }
    return Optional.of(anchor.node());
  }

  /** 线路解析器向前找不到时还会全表匹配。只对同一交路的到达事件拦截历史索引，不能把迟到的牌子 当成交路重置。合法回环已经由解析器匹配到后一次出现，人工改线和折返交接仍走显式初始化。 */
  boolean rejectsEarlierArrival(
      String trainName,
      RouteDefinition route,
      Optional<UUID> routeUuid,
      OptionalInt tagged,
      int index,
      Consumer<String> log) {
    var previous = get(trainName);
    int committed = tagged.orElse(-1);
    if (previous.isPresent()) {
      var entry = previous.get();
      if (!entry.routeId().equals(route.id())
          || entry.routeUuid() != null
              && routeUuid.isPresent()
              && !routeUuid.get().equals(entry.routeUuid())) {
        return false;
      }
      // 有效标签可能领先于内存（例如刚接管的编组），不能让旧事件把任意一侧向后写。
      committed =
          committed >= route.waypoints().size()
              ? entry.currentIndex()
              : Math.max(committed, entry.currentIndex());
    }
    if (index >= committed || committed >= route.waypoints().size()) {
      return false;
    }
    log.accept(
        "SMART_ROUTE_ARRIVAL_STALE train="
            + trainName
            + " route="
            + route.id().value()
            + " committedIndex="
            + committed
            + " eventIndex="
            + index);
    return true;
  }

  /**
   * 根据 tags 初始化列车进度。
   *
   * <p>当 tag 缺失时回退为 0。交路中途生成、还没离开生成点的车（见 {@link #entrySpawnNode}），最后经过的图节点记为生成点：
   * 生成点不在交路节点表里时，运行时据此从生成点、而不是从身后的交路节点起算授权。
   */
  public RouteProgressEntry initFromTags(
      String trainName, TrainProperties properties, RouteDefinition route) {
    Objects.requireNonNull(route, "route");
    String normalizedName = requireTrainName(trainName);
    int index = TrainTagHelper.readIntTag(properties, TAG_ROUTE_INDEX).orElse(0);
    Instant now = Instant.now();
    RouteProgressEntry entry =
        upsert(
            normalizedName,
            parseRouteId(properties).orElse(null),
            route,
            index,
            now,
            Optional.empty());
    Optional<NodeId> spawnedAt = entrySpawnNode(properties, route, entry.currentIndex());
    if (spawnedAt.isPresent() && updateLastPassedGraphNode(normalizedName, spawnedAt.get(), now)) {
      entry = get(normalizedName).orElse(entry);
    }
    TrainTagHelper.writeTag(properties, TAG_TRAIN_NAME, normalizedName);
    return entry;
  }

  /**
   * 交路中途生成、还没离开生成点的车的生成点：进度在首节点之后、生成位置标记仍是 pending、生成点（{@code FTA_DEPOT_ID}）不是这个下标处的交路节点。
   * 是交路节点时为空（照常按交路节点认位置）。
   */
  static Optional<NodeId> entrySpawnNode(
      TrainProperties properties, RouteDefinition route, int currentIndex) {
    if (properties == null
        || route == null
        || currentIndex <= 0
        || currentIndex >= route.waypoints().size() - 1) {
      return Optional.empty();
    }
    boolean pending =
        TrainTagHelper.readTagValue(properties, TrainSpawnTagInitializer.TAG_SPAWN_ORIGIN_PENDING)
            .map(value -> Boolean.parseBoolean(value.trim()))
            .orElse(false);
    if (!pending) {
      return Optional.empty();
    }
    return TrainTagHelper.readTagValue(properties, "FTA_DEPOT_ID")
        .map(String::trim)
        .filter(value -> !value.isEmpty())
        .map(NodeId::of)
        .filter(node -> !node.equals(route.waypoints().get(currentIndex)));
  }

  /**
   * 推进进度并写回 tag。
   *
   * <p>currentIndex 为“已抵达节点索引”。该入口供没有现场到达事件的初始化与交路移交使用；有实际节点证据时应调用 {@link #recordArrival}，避免把
   * DYNAMIC 声明占位节点当成实际位置。
   */
  public RouteProgressEntry advance(
      String trainName,
      UUID routeUuid,
      RouteDefinition route,
      int currentIndex,
      TrainProperties properties,
      Instant now) {
    return writeProgress(
        trainName, routeUuid, route, currentIndex, properties, now, Optional.empty());
  }

  /**
   * 提交已验证的到达索引和实际图节点，再写回恢复用 tag。
   *
   * <p>实际节点可以是 DYNAMIC 选出的股道，不必等于 Route 声明中的占位节点。二者在同一份进度快照内提交，避免后续授权和健康检查读取到
   * “索引已推进、位置仍指向占位股道”的组合。该操作只记录到达事实，不授予下一跳通行权，也不释放占用。
   *
   * @param trainName 规范列车名
   * @param routeUuid 当前交路 UUID；仅 code 定义的交路可为 {@code null}
   * @param route 已解析的交路定义
   * @param currentIndex 已匹配到达节点的交路索引
   * @param arrivedNode 现场事件确认的实际节点
   * @param properties 用于持久化进度 tag 的列车属性
   * @param now 到达时间
   */
  public RouteProgressEntry recordArrival(
      String trainName,
      UUID routeUuid,
      RouteDefinition route,
      int currentIndex,
      NodeId arrivedNode,
      TrainProperties properties,
      Instant now) {
    return writeProgress(
        trainName,
        routeUuid,
        route,
        currentIndex,
        properties,
        now,
        Optional.of(Objects.requireNonNull(arrivedNode, "arrivedNode")));
  }

  private RouteProgressEntry writeProgress(
      String trainName,
      UUID routeUuid,
      RouteDefinition route,
      int currentIndex,
      TrainProperties properties,
      Instant now,
      Optional<NodeId> arrivedNode) {
    String normalizedName = requireTrainName(trainName);
    RouteProgressEntry entry =
        upsert(normalizedName, routeUuid, route, currentIndex, now, arrivedNode);
    TrainTagHelper.writeTag(properties, TAG_TRAIN_NAME, normalizedName);
    TrainTagHelper.writeTag(properties, TAG_ROUTE_INDEX, String.valueOf(currentIndex));
    TrainTagHelper.writeTag(properties, TAG_ROUTE_UPDATED_AT, String.valueOf(now.toEpochMilli()));
    return entry;
  }

  /**
   * 迁移列车名：保持进度与信号状态，但更新 key 与记录中的 trainName。
   *
   * @return 是否发生了迁移
   */
  public boolean rename(String oldName, String newName) {
    String oldKey = keyOf(oldName);
    String newKey = keyOf(newName);
    if (oldKey == null || newKey == null) {
      return false;
    }
    String normalizedNewName = newName.trim();
    if (oldKey.equals(newKey)) {
      RouteProgressEntry updated =
          entries.computeIfPresent(
              oldKey,
              (key, entry) ->
                  new RouteProgressEntry(
                      normalizedNewName,
                      entry.routeUuid(),
                      entry.routeId(),
                      entry.currentIndex(),
                      entry.nextTarget(),
                      entry.lastPassedGraphNode(),
                      entry.lastSignal(),
                      entry.lastUpdatedAt()));
      if (updated != null) {
        version.incrementAndGet();
        return true;
      }
      return false;
    }
    RouteProgressEntry existing = entries.remove(oldKey);
    if (existing == null) {
      return false;
    }
    brakingCaution.remove(oldKey);
    ArrivalAnchor anchor = arrivalAnchors.remove(oldKey);
    if (anchor != null) {
      arrivalAnchors.put(newKey, anchor);
    } else {
      arrivalAnchors.remove(newKey);
    }
    RouteProgressEntry migrated =
        new RouteProgressEntry(
            normalizedNewName,
            existing.routeUuid(),
            existing.routeId(),
            existing.currentIndex(),
            existing.nextTarget(),
            existing.lastPassedGraphNode(),
            existing.lastSignal(),
            existing.lastUpdatedAt());
    entries.put(newKey, migrated);
    version.incrementAndGet();
    return true;
  }

  /**
   * 更新当前信号许可状态，用于运行时控车与 UI 反馈。
   *
   * <p>若 entry 缺失则返回 false，由调用方决定是否补建或告警。
   *
   * @return 是否成功更新
   */
  public boolean updateSignal(String trainName, SignalAspect aspect, Instant now) {
    String key = keyOf(trainName);
    if (key == null || aspect == null) {
      return false;
    }
    brakingCaution.remove(key);
    RouteProgressEntry updated =
        entries.computeIfPresent(
            key,
            (unused, entry) ->
                new RouteProgressEntry(
                    entry.trainName(),
                    entry.routeUuid(),
                    entry.routeId(),
                    entry.currentIndex(),
                    entry.nextTarget(),
                    entry.lastPassedGraphNode(),
                    aspect,
                    now));
    if (updated != null) {
      version.incrementAndGet();
      return true;
    }
    return false;
  }

  /**
   * 更新列车经过的最后一个图节点（用于 arriving 判定优化）。
   *
   * <p>当列车经过中间 waypoint（不在 route 定义中）时调用，不会改变 currentIndex。
   *
   * @return 是否成功更新
   */
  public boolean updateLastPassedGraphNode(String trainName, NodeId nodeId, Instant now) {
    String key = keyOf(trainName);
    if (key == null || nodeId == null) {
      return false;
    }
    RouteProgressEntry updated =
        entries.computeIfPresent(
            key,
            (unused, entry) ->
                new RouteProgressEntry(
                    entry.trainName(),
                    entry.routeUuid(),
                    entry.routeId(),
                    entry.currentIndex(),
                    entry.nextTarget(),
                    Optional.of(nodeId),
                    entry.lastSignal(),
                    now));
    if (updated != null) {
      version.incrementAndGet();
      return true;
    }
    return false;
  }

  /**
   * 记下列车此刻是否在停车信号下沿制动曲线刹向前方停车点（判据见 {@code BrakingSignalDisplay}）。
   *
   * <p>每次发布信号都会清掉，由控车按本拍判据重新记下；信号换了而控车没跟上时宁可显示停车。
   */
  public void markBrakingCaution(String trainName, boolean braking) {
    String key = keyOf(trainName);
    if (key == null) {
      return;
    }
    if (braking) {
      brakingCaution.add(key);
    } else {
      brakingCaution.remove(key);
    }
  }

  /**
   * 给人看的信号：停车信号下正沿制动曲线刹向前方停车点时显示为 {@link SignalAspect#CAUTION}，其余同 {@link
   * RouteProgressEntry#lastSignal()}。控车只认 {@code lastSignal}。
   */
  public Optional<SignalAspect> displaySignal(String trainName) {
    String key = keyOf(trainName);
    if (key == null) {
      return Optional.empty();
    }
    RouteProgressEntry entry = entries.get(key);
    if (entry == null) {
      return Optional.empty();
    }
    return Optional.of(
        entry.lastSignal() == SignalAspect.STOP && brakingCaution.contains(key)
            ? SignalAspect.CAUTION
            : entry.lastSignal());
  }

  public void remove(String trainName) {
    String key = keyOf(trainName);
    if (key == null) {
      return;
    }
    arrivalAnchors.remove(key);
    brakingCaution.remove(key);
    if (entries.remove(key) != null) {
      version.incrementAndGet();
    }
  }

  public Map<String, RouteProgressEntry> snapshot() {
    Map<String, RouteProgressEntry> copy = new LinkedHashMap<>();
    for (RouteProgressEntry entry : entries.values()) {
      if (entry != null) {
        copy.put(entry.trainName(), entry);
      }
    }
    return Map.copyOf(copy);
  }

  private RouteProgressEntry upsert(
      String trainName,
      UUID routeUuid,
      RouteDefinition route,
      int currentIndex,
      Instant now,
      Optional<NodeId> arrivedNode) {
    String normalizedName = requireTrainName(trainName);
    if (route.waypoints().isEmpty()) {
      throw new IllegalArgumentException("route waypoints 不能为空");
    }
    String key = keyOf(normalizedName);
    int boundedIndex = Math.max(0, Math.min(currentIndex, route.waypoints().size() - 1));
    Optional<NodeId> next =
        boundedIndex + 1 < route.waypoints().size()
            ? Optional.of(route.waypoints().get(boundedIndex + 1))
            : Optional.empty();
    // 当 currentIndex 变化时，重置 lastPassedGraphNode（从新的 route waypoint 开始）
    NodeId currentWaypoint =
        boundedIndex < route.waypoints().size() ? route.waypoints().get(boundedIndex) : null;
    RouteId routeId = route.id();
    RouteProgressEntry existing = entries.get(key);
    SignalAspect lastSignal = existing != null ? existing.lastSignal() : SignalAspect.STOP;
    // 现场到达证据优先；没有事件证据的恢复/移交仍沿用原来的索引推导规则。
    Optional<NodeId> lastPassed = arrivedNode;
    if (lastPassed.isEmpty()) {
      lastPassed =
          existing != null && existing.currentIndex() == boundedIndex
              ? existing.lastPassedGraphNode()
              : Optional.ofNullable(currentWaypoint);
    }
    RouteProgressEntry entry =
        new RouteProgressEntry(
            normalizedName, routeUuid, routeId, boundedIndex, next, lastPassed, lastSignal, now);
    entries.put(key, entry);
    // 到达锚点与 lastPassed 同一口径：有现场证据就记下；没有证据时只有"同交路、同索引"才沿用旧锚点。
    if (arrivedNode.isPresent()) {
      arrivalAnchors.put(key, new ArrivalAnchor(routeId, boundedIndex, arrivedNode.get()));
    } else {
      ArrivalAnchor previousAnchor = arrivalAnchors.get(key);
      if (previousAnchor != null
          && (previousAnchor.currentIndex() != boundedIndex
              || !previousAnchor.routeId().equals(routeId))) {
        arrivalAnchors.remove(key, previousAnchor);
      }
    }
    version.incrementAndGet();
    return entry;
  }

  /** 一次带现场证据的到达：交路、索引与实际节点。 */
  private record ArrivalAnchor(RouteId routeId, int currentIndex, NodeId node) {}

  private static String requireTrainName(String trainName) {
    if (trainName == null || trainName.isBlank()) {
      throw new IllegalArgumentException("trainName 不能为空");
    }
    return trainName.trim();
  }

  private static String keyOf(String trainName) {
    String normalized = TrainNameNormalizer.normalizeKey(trainName);
    if (normalized.isEmpty()) {
      return null;
    }
    return normalized;
  }

  private Optional<UUID> parseRouteId(TrainProperties properties) {
    return TrainTagHelper.readTagValue(properties, TAG_ROUTE_ID)
        .flatMap(RouteProgressRegistry::parseUuid);
  }

  private static Optional<UUID> parseUuid(String raw) {
    if (raw == null || raw.isBlank()) {
      return Optional.empty();
    }
    try {
      return Optional.of(UUID.fromString(raw.trim()));
    } catch (IllegalArgumentException ex) {
      return Optional.empty();
    }
  }

  /**
   * 运行时快照，供调度/控车读取。
   *
   * <p>实现 {@link TrainRuntimeState} 以兼容占用请求构建。
   */
  public record RouteProgressEntry(
      String trainName,
      UUID routeUuid,
      RouteId routeId,
      int currentIndex,
      Optional<NodeId> nextTarget,
      Optional<NodeId> lastPassedGraphNode,
      SignalAspect lastSignal,
      Instant lastUpdatedAt)
      implements TrainRuntimeState {

    public RouteProgressEntry {
      Objects.requireNonNull(trainName, "trainName");
      Objects.requireNonNull(routeId, "routeId");
      Objects.requireNonNull(nextTarget, "nextTarget");
      Objects.requireNonNull(lastPassedGraphNode, "lastPassedGraphNode");
      Objects.requireNonNull(lastSignal, "lastSignal");
      Objects.requireNonNull(lastUpdatedAt, "lastUpdatedAt");
    }

    @Override
    public RouteProgress routeProgress() {
      return new RouteProgressSnapshot(routeId, currentIndex, nextTarget);
    }

    @Override
    public Optional<NodeId> occupiedNode() {
      return Optional.empty();
    }

    @Override
    public Optional<java.time.Instant> estimatedArrivalTime() {
      return Optional.empty();
    }
  }

  private record RouteProgressSnapshot(
      RouteId routeId, int currentIndex, Optional<NodeId> nextTarget) implements RouteProgress {}
}
