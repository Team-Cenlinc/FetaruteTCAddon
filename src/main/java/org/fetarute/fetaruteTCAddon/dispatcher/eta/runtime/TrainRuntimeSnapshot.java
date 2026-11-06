package org.fetarute.fetaruteTCAddon.dispatcher.eta.runtime;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteLineChanges;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainConfig;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainConfigResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainType;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;

/**
 * 运行时 ETA 采样快照：每列车一份，仅存轻量字段。
 *
 * <p>采样阶段只写快照，不做 ETA 计算，避免控车 tick 变重。
 *
 * <h2>速度与位置字段（用于精确 ETA）</h2>
 *
 * <ul>
 *   <li>{@code currentSpeedBps}：当前速度（blocks per second）
 *   <li>{@code distanceToNextBlocks}：到下一节点的剩余距离（blocks）
 *   <li>{@code edgeLengthBlocks}：当前边总长度（blocks），用于计算进度
 * </ul>
 *
 * <p>这些字段为 Optional，若采样时无法获取则返回 empty，ETA 计算会使用默认估算。
 *
 * <p>{@code lineTag} 是采样时列车的线路标签（{@code FTA_OPERATOR_CODE}/{@code FTA_LINE_CODE}，出车与直通运转 CHANGE
 * 写入）。标签只能在主线程读，采样时顺手记下，公开 API 在任意线程读快照即可； 两个标签不全时为空，读取方按交路本身的线路处理（见 {@link
 * RouteLineChanges#current}）。
 *
 * <p>{@code load} 是采样时各节车的座位与在座乘客（{@link TrainLoad}），同样只能在主线程读、随快照带出；读不到车辆模型时为空。
 *
 * <p>{@code motion} 是采样时车上的车种与加减速标签（{@link Motion}）。走行估算按它取本车的加减速，与控车同一个车种；没有标签时按默认车种。
 *
 * <p>{@code consist} 是采样时车上的车型键（出车写的 {@code FTA_SPAWN_PATTERN}，归一后）；没有这个标签时为空。
 *
 * <p>{@code position} 是采样时车头实际所在的世界坐标与朝向（{@link Position}）。GTFS-Realtime 的 VehiclePositions
 * 直接用它换算经纬度：按上一节点与下一节点之间插值会在弯道和道岔区偏离轨道，采样车头则本来就准。同样只能在主线程读、随快照带出。
 */
public record TrainRuntimeSnapshot(
    long updatedTick,
    Instant updatedAt,
    UUID worldId,
    UUID routeUuid,
    RouteId routeId,
    int routeIndex,
    Optional<NodeId> currentNodeId,
    Optional<NodeId> lastPassedNodeId,
    Optional<Integer> dwellRemainingSec,
    Optional<SignalAspect> signalAspect,
    Optional<String> ticketId,
    OptionalDouble currentSpeedBps,
    OptionalInt distanceToNextBlocks,
    OptionalInt edgeLengthBlocks,
    OptionalDouble traveledSinceLastPassedBlocks,
    HoldTimeline holdTimeline,
    Optional<RouteLineChanges.LineRef> lineTag,
    Optional<TrainLoad> load,
    Motion motion,
    Optional<String> consist,
    Optional<Position> position,
    OptionalDouble trainLengthBlocks) {

  /**
   * 车头在世界里的位置与行进方向。
   *
   * <p>方向取车头沿轨道的运动向量，不取实体朝向：TrainCarts 写进实体的 yaw 是模型朝向（与轨道方向差 90°，车厢反挂、换端时还会再差
   * 180°），不是列车往哪开。停车时运动向量保留最后一次的方向；从没动过时两个分量都是 0。
   *
   * @param x 世界 x（方块）
   * @param y 世界 y（方块）
   * @param z 世界 z（方块）
   * @param headingX 运动方向的 x 分量（+x 向东）
   * @param headingZ 运动方向的 z 分量（+z 向南）
   */
  public record Position(double x, double y, double z, double headingX, double headingZ) {}

  /**
   * 车上的车种与加减速标签，与 {@link TrainConfigResolver#resolve} 读的是同一组。
   *
   * @param type {@code FTA_TRAIN_TYPE}
   * @param accelBps2 {@code FTA_TRAIN_ACCEL_BPS2}
   * @param decelBps2 {@code FTA_TRAIN_DECEL_BPS2}
   */
  public record Motion(
      Optional<TrainType> type,
      OptionalDouble accelBps2,
      OptionalDouble decelBps2,
      OptionalDouble maxSpeedBps) {

    /** 没有任何标签：按默认车种。 */
    public static final Motion NONE =
        new Motion(
            Optional.empty(),
            OptionalDouble.empty(),
            OptionalDouble.empty(),
            OptionalDouble.empty());

    /** 不限最高速度。 */
    public Motion(Optional<TrainType> type, OptionalDouble accelBps2, OptionalDouble decelBps2) {
      this(type, accelBps2, decelBps2, OptionalDouble.empty());
    }

    public Motion {
      type = type == null ? Optional.empty() : type;
      accelBps2 = positiveOrEmpty(accelBps2);
      decelBps2 = positiveOrEmpty(decelBps2);
      maxSpeedBps = positiveOrEmpty(maxSpeedBps);
    }

    /**
     * 按车种配置补齐：标签优先，缺失时取车种预设，车种缺失时取默认车种（与控车同一规则）。
     *
     * @param settings 车种配置
     * @return 本车的加减速
     */
    public TrainConfig resolve(ConfigManager.TrainConfigSettings settings) {
      TrainType resolved = type.orElse(settings.defaultTrainType());
      ConfigManager.TrainTypeSettings preset = settings.forType(resolved);
      return new TrainConfig(
          resolved,
          accelBps2.orElse(preset.accelBps2()),
          decelBps2.orElse(preset.decelBps2()),
          maxSpeedBps);
    }

    private static OptionalDouble positiveOrEmpty(OptionalDouble value) {
      return value != null
              && value.isPresent()
              && Double.isFinite(value.getAsDouble())
              && value.getAsDouble() > 0.0
          ? value
          : OptionalDouble.empty();
    }
  }

  public TrainRuntimeSnapshot {
    Objects.requireNonNull(updatedAt, "updatedAt");
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(routeUuid, "routeUuid");
    Objects.requireNonNull(routeId, "routeId");
    currentNodeId = currentNodeId == null ? Optional.empty() : currentNodeId;
    lastPassedNodeId = lastPassedNodeId == null ? Optional.empty() : lastPassedNodeId;
    dwellRemainingSec = dwellRemainingSec == null ? Optional.empty() : dwellRemainingSec;
    signalAspect = signalAspect == null ? Optional.empty() : signalAspect;
    ticketId = ticketId == null ? Optional.empty() : ticketId;
    currentSpeedBps = currentSpeedBps == null ? OptionalDouble.empty() : currentSpeedBps;
    distanceToNextBlocks =
        distanceToNextBlocks == null ? OptionalInt.empty() : distanceToNextBlocks;
    edgeLengthBlocks = edgeLengthBlocks == null ? OptionalInt.empty() : edgeLengthBlocks;
    traveledSinceLastPassedBlocks =
        traveledSinceLastPassedBlocks == null
            ? OptionalDouble.empty()
            : traveledSinceLastPassedBlocks;
    holdTimeline = holdTimeline == null ? HoldTimeline.EMPTY : holdTimeline;
    lineTag = lineTag == null ? Optional.empty() : lineTag;
    load = load == null ? Optional.empty() : load;
    motion = motion == null ? Motion.NONE : motion;
    consist = consist == null ? Optional.empty() : consist;
    position = position == null ? Optional.empty() : position;
    trainLengthBlocks = trainLengthBlocks == null ? OptionalDouble.empty() : trainLengthBlocks;
  }

  /** 兼容调用：不带车长（进站判断的门槛就不加半个车长）。 */
  public TrainRuntimeSnapshot(
      long updatedTick,
      Instant updatedAt,
      UUID worldId,
      UUID routeUuid,
      RouteId routeId,
      int routeIndex,
      Optional<NodeId> currentNodeId,
      Optional<NodeId> lastPassedNodeId,
      Optional<Integer> dwellRemainingSec,
      Optional<SignalAspect> signalAspect,
      Optional<String> ticketId,
      OptionalDouble currentSpeedBps,
      OptionalInt distanceToNextBlocks,
      OptionalInt edgeLengthBlocks,
      OptionalDouble traveledSinceLastPassedBlocks,
      HoldTimeline holdTimeline,
      Optional<RouteLineChanges.LineRef> lineTag,
      Optional<TrainLoad> load,
      Motion motion,
      Optional<String> consist,
      Optional<Position> position) {
    this(
        updatedTick,
        updatedAt,
        worldId,
        routeUuid,
        routeId,
        routeIndex,
        currentNodeId,
        lastPassedNodeId,
        dwellRemainingSec,
        signalAspect,
        ticketId,
        currentSpeedBps,
        distanceToNextBlocks,
        edgeLengthBlocks,
        traveledSinceLastPassedBlocks,
        holdTimeline,
        lineTag,
        load,
        motion,
        consist,
        position,
        OptionalDouble.empty());
  }

  /** 兼容调用：不带车头坐标（GTFS 静态包、站台屏等不读位置）。 */
  public TrainRuntimeSnapshot(
      long updatedTick,
      Instant updatedAt,
      UUID worldId,
      UUID routeUuid,
      RouteId routeId,
      int routeIndex,
      Optional<NodeId> currentNodeId,
      Optional<NodeId> lastPassedNodeId,
      Optional<Integer> dwellRemainingSec,
      Optional<SignalAspect> signalAspect,
      Optional<String> ticketId,
      OptionalDouble currentSpeedBps,
      OptionalInt distanceToNextBlocks,
      OptionalInt edgeLengthBlocks,
      OptionalDouble traveledSinceLastPassedBlocks,
      HoldTimeline holdTimeline,
      Optional<RouteLineChanges.LineRef> lineTag,
      Optional<TrainLoad> load,
      Motion motion,
      Optional<String> consist) {
    this(
        updatedTick,
        updatedAt,
        worldId,
        routeUuid,
        routeId,
        routeIndex,
        currentNodeId,
        lastPassedNodeId,
        dwellRemainingSec,
        signalAspect,
        ticketId,
        currentSpeedBps,
        distanceToNextBlocks,
        edgeLengthBlocks,
        traveledSinceLastPassedBlocks,
        holdTimeline,
        lineTag,
        load,
        motion,
        consist,
        Optional.empty());
  }

  /** 兼容调用：不带车型。 */
  public TrainRuntimeSnapshot(
      long updatedTick,
      Instant updatedAt,
      UUID worldId,
      UUID routeUuid,
      RouteId routeId,
      int routeIndex,
      Optional<NodeId> currentNodeId,
      Optional<NodeId> lastPassedNodeId,
      Optional<Integer> dwellRemainingSec,
      Optional<SignalAspect> signalAspect,
      Optional<String> ticketId,
      OptionalDouble currentSpeedBps,
      OptionalInt distanceToNextBlocks,
      OptionalInt edgeLengthBlocks,
      OptionalDouble traveledSinceLastPassedBlocks,
      HoldTimeline holdTimeline,
      Optional<RouteLineChanges.LineRef> lineTag,
      Optional<TrainLoad> load,
      Motion motion) {
    this(
        updatedTick,
        updatedAt,
        worldId,
        routeUuid,
        routeId,
        routeIndex,
        currentNodeId,
        lastPassedNodeId,
        dwellRemainingSec,
        signalAspect,
        ticketId,
        currentSpeedBps,
        distanceToNextBlocks,
        edgeLengthBlocks,
        traveledSinceLastPassedBlocks,
        holdTimeline,
        lineTag,
        load,
        motion,
        Optional.empty());
  }

  /** 兼容调用：不带车种标签。 */
  public TrainRuntimeSnapshot(
      long updatedTick,
      Instant updatedAt,
      UUID worldId,
      UUID routeUuid,
      RouteId routeId,
      int routeIndex,
      Optional<NodeId> currentNodeId,
      Optional<NodeId> lastPassedNodeId,
      Optional<Integer> dwellRemainingSec,
      Optional<SignalAspect> signalAspect,
      Optional<String> ticketId,
      OptionalDouble currentSpeedBps,
      OptionalInt distanceToNextBlocks,
      OptionalInt edgeLengthBlocks,
      OptionalDouble traveledSinceLastPassedBlocks,
      HoldTimeline holdTimeline,
      Optional<RouteLineChanges.LineRef> lineTag,
      Optional<TrainLoad> load) {
    this(
        updatedTick,
        updatedAt,
        worldId,
        routeUuid,
        routeId,
        routeIndex,
        currentNodeId,
        lastPassedNodeId,
        dwellRemainingSec,
        signalAspect,
        ticketId,
        currentSpeedBps,
        distanceToNextBlocks,
        edgeLengthBlocks,
        traveledSinceLastPassedBlocks,
        holdTimeline,
        lineTag,
        load,
        Motion.NONE);
  }

  /** 兼容调用：不带载客。 */
  public TrainRuntimeSnapshot(
      long updatedTick,
      Instant updatedAt,
      UUID worldId,
      UUID routeUuid,
      RouteId routeId,
      int routeIndex,
      Optional<NodeId> currentNodeId,
      Optional<NodeId> lastPassedNodeId,
      Optional<Integer> dwellRemainingSec,
      Optional<SignalAspect> signalAspect,
      Optional<String> ticketId,
      OptionalDouble currentSpeedBps,
      OptionalInt distanceToNextBlocks,
      OptionalInt edgeLengthBlocks,
      OptionalDouble traveledSinceLastPassedBlocks,
      HoldTimeline holdTimeline,
      Optional<RouteLineChanges.LineRef> lineTag) {
    this(
        updatedTick,
        updatedAt,
        worldId,
        routeUuid,
        routeId,
        routeIndex,
        currentNodeId,
        lastPassedNodeId,
        dwellRemainingSec,
        signalAspect,
        ticketId,
        currentSpeedBps,
        distanceToNextBlocks,
        edgeLengthBlocks,
        traveledSinceLastPassedBlocks,
        holdTimeline,
        lineTag,
        Optional.empty());
  }

  /** 兼容调用：不带线路标签。 */
  public TrainRuntimeSnapshot(
      long updatedTick,
      Instant updatedAt,
      UUID worldId,
      UUID routeUuid,
      RouteId routeId,
      int routeIndex,
      Optional<NodeId> currentNodeId,
      Optional<NodeId> lastPassedNodeId,
      Optional<Integer> dwellRemainingSec,
      Optional<SignalAspect> signalAspect,
      Optional<String> ticketId,
      OptionalDouble currentSpeedBps,
      OptionalInt distanceToNextBlocks,
      OptionalInt edgeLengthBlocks,
      OptionalDouble traveledSinceLastPassedBlocks,
      HoldTimeline holdTimeline) {
    this(
        updatedTick,
        updatedAt,
        worldId,
        routeUuid,
        routeId,
        routeIndex,
        currentNodeId,
        lastPassedNodeId,
        dwellRemainingSec,
        signalAspect,
        ticketId,
        currentSpeedBps,
        distanceToNextBlocks,
        edgeLengthBlocks,
        traveledSinceLastPassedBlocks,
        holdTimeline,
        Optional.empty(),
        Optional.empty());
  }

  /** 兼容调用：不带扣停时间线。 */
  public TrainRuntimeSnapshot(
      long updatedTick,
      Instant updatedAt,
      UUID worldId,
      UUID routeUuid,
      RouteId routeId,
      int routeIndex,
      Optional<NodeId> currentNodeId,
      Optional<NodeId> lastPassedNodeId,
      Optional<Integer> dwellRemainingSec,
      Optional<SignalAspect> signalAspect,
      Optional<String> ticketId,
      OptionalDouble currentSpeedBps,
      OptionalInt distanceToNextBlocks,
      OptionalInt edgeLengthBlocks,
      OptionalDouble traveledSinceLastPassedBlocks) {
    this(
        updatedTick,
        updatedAt,
        worldId,
        routeUuid,
        routeId,
        routeIndex,
        currentNodeId,
        lastPassedNodeId,
        dwellRemainingSec,
        signalAspect,
        ticketId,
        currentSpeedBps,
        distanceToNextBlocks,
        edgeLengthBlocks,
        traveledSinceLastPassedBlocks,
        HoldTimeline.EMPTY);
  }

  /** 兼容旧调用：不带“自上一节点起已行驶距离”。 */
  public TrainRuntimeSnapshot(
      long updatedTick,
      Instant updatedAt,
      UUID worldId,
      UUID routeUuid,
      RouteId routeId,
      int routeIndex,
      Optional<NodeId> currentNodeId,
      Optional<NodeId> lastPassedNodeId,
      Optional<Integer> dwellRemainingSec,
      Optional<SignalAspect> signalAspect,
      Optional<String> ticketId,
      OptionalDouble currentSpeedBps,
      OptionalInt distanceToNextBlocks,
      OptionalInt edgeLengthBlocks) {
    this(
        updatedTick,
        updatedAt,
        worldId,
        routeUuid,
        routeId,
        routeIndex,
        currentNodeId,
        lastPassedNodeId,
        dwellRemainingSec,
        signalAspect,
        ticketId,
        currentSpeedBps,
        distanceToNextBlocks,
        edgeLengthBlocks,
        OptionalDouble.empty());
  }

  /** 兼容旧构造：不含速度/距离字段。 */
  public TrainRuntimeSnapshot(
      long updatedTick,
      Instant updatedAt,
      UUID worldId,
      UUID routeUuid,
      RouteId routeId,
      int routeIndex,
      Optional<NodeId> currentNodeId,
      Optional<NodeId> lastPassedNodeId,
      Optional<Integer> dwellRemainingSec,
      Optional<SignalAspect> signalAspect,
      Optional<String> ticketId) {
    this(
        updatedTick,
        updatedAt,
        worldId,
        routeUuid,
        routeId,
        routeIndex,
        currentNodeId,
        lastPassedNodeId,
        dwellRemainingSec,
        signalAspect,
        ticketId,
        OptionalDouble.empty(),
        OptionalInt.empty(),
        OptionalInt.empty(),
        OptionalDouble.empty());
  }

  /**
   * 计算当前边的进度百分比（0.0 ~ 1.0）。
   *
   * @return 进度百分比，若无法计算则返回 0.5（中间值）
   */
  public double edgeProgressRatio() {
    if (edgeLengthBlocks.isEmpty() || edgeLengthBlocks.getAsInt() <= 0) {
      return 0.5;
    }
    if (distanceToNextBlocks.isEmpty()) {
      return 0.5;
    }
    int total = edgeLengthBlocks.getAsInt();
    int remaining = distanceToNextBlocks.getAsInt();
    double traveled = total - remaining;
    return Math.max(0.0, Math.min(1.0, traveled / total));
  }

  /**
   * 扣停相关的时间事实，由采样器逐次推进。
   *
   * <p>运行时停车状态在原因、明细或阻挡者变化时会整体替换、{@code enteredAt} 随之重置（停站期间明细每秒都在变），
   * 不能拿来量“已经扣了多久”。这里记的是跨状态替换连续成立的两个时刻：
   *
   * @param holdSince 本次连续非例行停车（信号、占用、授权、尾保等）的开始时刻；未被扣停时为空
   * @param dwellEndedAt 本站停站计时结束的时刻；仍在停站计时、或已离开该站时为空
   */
  public record HoldTimeline(Optional<Instant> holdSince, Optional<Instant> dwellEndedAt) {

    public static final HoldTimeline EMPTY = new HoldTimeline(Optional.empty(), Optional.empty());

    public HoldTimeline {
      holdSince = holdSince == null ? Optional.empty() : holdSince;
      dwellEndedAt = dwellEndedAt == null ? Optional.empty() : dwellEndedAt;
    }
  }
}
