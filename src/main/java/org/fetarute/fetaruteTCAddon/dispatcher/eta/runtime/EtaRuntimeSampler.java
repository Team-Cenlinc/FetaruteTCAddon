package org.fetarute.fetaruteTCAddon.dispatcher.eta.runtime;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.DoubleSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import org.bukkit.block.Block;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistKey;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.TrainCartsAutoBlockTrackProbe;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteLineChanges;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RouteProgressRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeStopState;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainCartsRuntimeHandle;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainTagHelper;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainConfigResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainType;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.StopAlignment;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.NodeSignRailLookup;

/**
 * ETA 运行时采样器：从 TrainCarts 实体与运行时缓存提取轻量快照。
 *
 * <p>该类不做 ETA 计算，只负责写入 {@link TrainSnapshotStore}。
 *
 * <h2>速度与距离采样</h2>
 *
 * <ul>
 *   <li>速度：从 MinecartGroup head 的 velocity 计算（blocks per second）
 *   <li>距离：需要图信息才能计算（当前边长度 - 已行驶距离），若无图信息则为 empty
 * </ul>
 */
public final class EtaRuntimeSampler {

  /** 每 tick 20 次，velocity magnitude 转 blocks/second 的系数。 */
  private static final double VELOCITY_TO_BPS = 20.0;

  /** 行驶距离积分时单次采样间隔的上限（毫秒）。 */
  static final long MAX_INTEGRATION_GAP_MILLIS = 2000L;

  private final RouteProgressRegistry progressRegistry;
  private final TrainSnapshotStore snapshotStore;
  private final Function<String, Optional<RuntimeStopState>> stopStates;
  private final java.util.function.Consumer<String> debugLogger;

  public EtaRuntimeSampler(
      RouteProgressRegistry progressRegistry, TrainSnapshotStore snapshotStore) {
    this(progressRegistry, snapshotStore, null, null);
  }

  /**
   * @param stopStates 列车当前 STOP 生命周期（用于推进扣停时间线；为 null 时不记录扣停）
   * @param debugLogger 调试日志（可为 null）
   */
  public EtaRuntimeSampler(
      RouteProgressRegistry progressRegistry,
      TrainSnapshotStore snapshotStore,
      Function<String, Optional<RuntimeStopState>> stopStates,
      java.util.function.Consumer<String> debugLogger) {
    this.progressRegistry = progressRegistry;
    this.snapshotStore = snapshotStore;
    this.stopStates = stopStates == null ? name -> Optional.empty() : stopStates;
    this.debugLogger = debugLogger == null ? message -> {} : debugLogger;
  }

  /**
   * 采样列车状态（不含图信息）。
   *
   * <p>此方法向后兼容，距离字段将为 empty。
   */
  public void sample(
      MinecartGroup group,
      long tick,
      Instant now,
      Optional<NodeId> currentNodeId,
      Optional<NodeId> lastPassedNodeId,
      Optional<Integer> dwellRemainingSec,
      Optional<SignalAspect> signalAspect) {
    sample(
        group, tick, now, currentNodeId, lastPassedNodeId, dwellRemainingSec, signalAspect, null);
  }

  /**
   * 采样列车状态（含图信息以计算边距离）。
   *
   * @param graph 调度图（用于查询边长度），可为 null
   */
  public void sample(
      MinecartGroup group,
      long tick,
      Instant now,
      Optional<NodeId> currentNodeId,
      Optional<NodeId> lastPassedNodeId,
      Optional<Integer> dwellRemainingSec,
      Optional<SignalAspect> signalAspect,
      RailGraph graph) {
    if (group == null || group.getProperties() == null) {
      return;
    }
    String trainName = group.getProperties().getTrainName();
    if (trainName == null || trainName.isBlank()) {
      return;
    }

    var entryOpt = progressRegistry.get(trainName);
    if (entryOpt.isEmpty()) {
      return;
    }
    RouteProgressRegistry.RouteProgressEntry entry = entryOpt.get();
    Optional<SignalAspect> resolvedSignal =
        signalAspect != null && signalAspect.isPresent()
            ? signalAspect
            : Optional.ofNullable(entry.lastSignal());

    // 采样速度
    OptionalDouble speedBps = sampleSpeed(group);

    // 采样边距离（需要 graph + lastPassedNodeId + currentNodeId/下一节点）
    OptionalInt distanceToNext = OptionalInt.empty();
    OptionalInt edgeLength = OptionalInt.empty();

    if (graph != null && lastPassedNodeId.isPresent()) {
      NodeId from = lastPassedNodeId.get();
      // 尝试确定下一节点
      Optional<NodeId> nextNode = determineNextNode(entry, currentNodeId);
      if (nextNode.isPresent()) {
        EdgeId edgeId = EdgeId.undirected(from, nextNode.get());
        Optional<RailEdge> edgeOpt = findEdge(graph, edgeId);
        if (edgeOpt.isPresent()) {
          RailEdge edge = edgeOpt.get();
          edgeLength = OptionalInt.of(edge.lengthBlocks());
          // 距离估算：暂时使用边长度的一半（后续可通过轨道位置精确计算）
          // TODO: 使用 RailPath position 计算精确距离
          distanceToNext = OptionalInt.of(edge.lengthBlocks() / 2);
        }
      }
    }

    Instant sampledAt = now != null ? now : Instant.now();
    TrainRuntimeSnapshot previous = snapshotStore.getSnapshot(trainName).orElse(null);
    OptionalDouble traveled =
        accumulateTraveled(
            previous,
            lastPassedNodeId,
            speedBps,
            sampledAt,
            () -> -headShortOfPassedNode(group, lastPassedNodeId));
    TrainRuntimeSnapshot.HoldTimeline timeline =
        advanceTimeline(
            previous,
            entry.routeId(),
            entry.currentIndex(),
            dwellRemainingSec,
            safeStopState(trainName),
            sampledAt);

    snapshotStore.update(
        trainName,
        new TrainRuntimeSnapshot(
            tick,
            sampledAt,
            group.getWorld() != null ? group.getWorld().getUID() : new java.util.UUID(0L, 0L),
            entry.routeUuid() != null ? entry.routeUuid() : new java.util.UUID(0L, 0L),
            entry.routeId(),
            entry.currentIndex(),
            currentNodeId,
            lastPassedNodeId,
            dwellRemainingSec,
            resolvedSignal,
            TrainTagHelper.readTagValue(group.getProperties(), "FTA_TICKET_ID"),
            speedBps,
            distanceToNext,
            edgeLength,
            traveled,
            timeline,
            sampleLineTag(group),
            sampleLoad(group),
            sampleMotion(group),
            TrainTagHelper.readTagValue(group.getProperties(), ConsistKey.TRAIN_TAG)
                .flatMap(ConsistKey::of),
            samplePosition(group),
            headLead(
                previous,
                lastPassedNodeId,
                dwellRemainingSec,
                () -> new TrainCartsRuntimeHandle(group).headToCenterBlocks())));
  }

  /**
   * 车头领先里程起点多少格：从停站点出发时车中心对准站牌，车头已在牌子前方半个车长；经过节点后里程按车头算，为 0。
   *
   * @param previous 上次快照
   * @param lastPassedNodeId 最后经过的节点
   * @param dwellRemainingSec 停站剩余时间；不在停站时为空
   * @param halfBody 半个车长
   */
  static OptionalDouble headLead(
      TrainRuntimeSnapshot previous,
      Optional<NodeId> lastPassedNodeId,
      Optional<Integer> dwellRemainingSec,
      Supplier<OptionalDouble> halfBody) {
    boolean samePassedNode =
        previous != null
            && lastPassedNodeId != null
            && lastPassedNodeId.isPresent()
            && lastPassedNodeId.equals(previous.lastPassedNodeId());
    OptionalDouble carried = samePassedNode ? previous.headLeadBlocks() : OptionalDouble.empty();
    return dwellRemainingSec != null && dwellRemainingSec.isPresent() && carried.isEmpty()
        ? halfBody.get()
        : carried;
  }

  /**
   * 车头离刚记下的节点还有多远：TCC 牌子在进入节点段时就触发，车头可能还差半条连接，其余情况为 0。
   *
   * @param group 列车
   * @param passed 刚记下的节点
   */
  private static double headShortOfPassedNode(MinecartGroup group, Optional<NodeId> passed) {
    try {
      if (passed == null || passed.isEmpty() || group.isEmpty()) {
        return 0.0;
      }
      Block rail = group.head().getRailTracker().getState().railBlock();
      return TrainCartsAutoBlockTrackProbe.isTcc(RailPiece.create(rail))
              && NodeSignRailLookup.findVirtualSign(rail, passed.get()).isPresent()
          ? StopAlignment.headToNodeOnRail(group, rail).orElse(0.0)
          : 0.0;
    } catch (RuntimeException | LinkageError ex) {
      return 0.0;
    }
  }

  /**
   * 车头此刻的世界坐标与沿轨道的行进方向；读不到实体（卸载中）时为空。
   *
   * <p>GTFS-Realtime 的车辆位置用它，比在上一节点与下一节点之间插值准：弯道、道岔区不会偏离轨道，停站时也就在站台上。开销只是读一次实体坐标。
   */
  private static Optional<TrainRuntimeSnapshot.Position> samplePosition(MinecartGroup group) {
    MinecartMember<?> head = group.head();
    if (head == null || head.getEntity() == null) {
      return Optional.empty();
    }
    org.bukkit.entity.Entity entity = head.getEntity().getEntity();
    if (entity == null) {
      return Optional.empty();
    }
    org.bukkit.util.Vector motion = head.getRailTracker().getMotionVector();
    return Optional.of(
        new TrainRuntimeSnapshot.Position(
            entity.getX(),
            entity.getY(),
            entity.getZ(),
            motion == null ? 0.0 : motion.getX(),
            motion == null ? 0.0 : motion.getZ()));
  }

  /** 车上的车种、加减速与最高速度标签；只读标签，按配置补齐留给估算时做（配置可能已重载）。 */
  private static TrainRuntimeSnapshot.Motion sampleMotion(MinecartGroup group) {
    TrainProperties properties = group.getProperties();
    if (properties == null) {
      return TrainRuntimeSnapshot.Motion.NONE;
    }
    return new TrainRuntimeSnapshot.Motion(
        TrainTagHelper.readTagValue(properties, TrainConfigResolver.TAG_TRAIN_TYPE)
            .flatMap(TrainType::parse),
        toOptional(
            TrainTagHelper.readDoubleTag(properties, TrainConfigResolver.TAG_TRAIN_ACCEL_BPS2)),
        toOptional(
            TrainTagHelper.readDoubleTag(properties, TrainConfigResolver.TAG_TRAIN_DECEL_BPS2)),
        toOptional(
            TrainTagHelper.readDoubleTag(properties, TrainConfigResolver.TAG_TRAIN_MAX_BPS)));
  }

  private static OptionalDouble toOptional(Optional<Double> value) {
    return value.map(OptionalDouble::of).orElse(OptionalDouble.empty());
  }

  /**
   * 各节车的座位数（车辆模型里的座位个数）与在座玩家数，车头在前。
   *
   * <p>只供展示：读不到车辆模型或乘客时整车为空，不能让它漏出采样的逐列车边界。
   */
  private Optional<TrainLoad> sampleLoad(MinecartGroup group) {
    try {
      List<TrainLoad.Car> cars = new ArrayList<>(group.size());
      for (MinecartMember<?> member : group) {
        cars.add(
            new TrainLoad.Car(
                member.getProperties().getModel().getSeatCount(),
                member.getEntity().getPlayerPassengers().size()));
      }
      return cars.isEmpty() ? Optional.empty() : Optional.of(new TrainLoad(cars));
    } catch (RuntimeException | LinkageError ex) {
      debugLogger.accept("ETA_SAMPLER_LOAD_FAILED error=" + ex);
      return Optional.empty();
    }
  }

  /** 列车的线路标签（直通运转换线后即新线路）；两个标签不全时为空。 */
  private static Optional<RouteLineChanges.LineRef> sampleLineTag(MinecartGroup group) {
    return RouteLineChanges.LineRef.of(
        TrainTagHelper.readTagValue(group.getProperties(), RouteProgressRegistry.TAG_OPERATOR_CODE)
            .orElse(null),
        TrainTagHelper.readTagValue(group.getProperties(), RouteProgressRegistry.TAG_LINE_CODE)
            .orElse(null));
  }

  /**
   * 推进扣停时间线。
   *
   * <ul>
   *   <li>{@code holdSince}：只要仍处于非例行停车，就沿用上一次的开始时刻——运行时停车状态换原因、换阻挡者时 会整体替换，但对乘客而言是同一次被扣。
   *   <li>{@code dwellEndedAt}：同一站上停站计时从“有”变“无”的那一刻；重新开始计时或离开该站即清空。
   * </ul>
   */
  static TrainRuntimeSnapshot.HoldTimeline advanceTimeline(
      TrainRuntimeSnapshot previous,
      RouteId routeId,
      int routeIndex,
      Optional<Integer> dwellRemainingSec,
      Optional<RuntimeStopState> stopState,
      Instant now) {
    TrainRuntimeSnapshot.HoldTimeline last =
        previous == null ? TrainRuntimeSnapshot.HoldTimeline.EMPTY : previous.holdTimeline();
    boolean held = stopState != null && stopState.filter(s -> !s.routineStop()).isPresent();
    Optional<Instant> holdSince =
        held ? Optional.of(last.holdSince().orElse(now)) : Optional.empty();

    boolean dwelling =
        dwellRemainingSec != null && dwellRemainingSec.filter(s -> s > 0).isPresent();
    boolean sameStop =
        previous != null
            && previous.routeIndex() == routeIndex
            && previous.routeId().equals(routeId);
    Optional<Instant> dwellEndedAt = Optional.empty();
    if (!dwelling && sameStop) {
      if (last.dwellEndedAt().isPresent()) {
        dwellEndedAt = last.dwellEndedAt();
      } else if (previous.dwellRemainingSec().filter(s -> s > 0).isPresent()) {
        dwellEndedAt = Optional.of(now);
      }
    }
    return new TrainRuntimeSnapshot.HoldTimeline(holdSince, dwellEndedAt);
  }

  private Optional<RuntimeStopState> safeStopState(String trainName) {
    try {
      Optional<RuntimeStopState> state = stopStates.apply(trainName);
      return state == null ? Optional.empty() : state;
    } catch (RuntimeException ex) {
      // 采样跑在逐列车 fail-closed 边界里：展示用的读取失败绝不能漏出去触发控车侧的停车保护。
      debugLogger.accept("ETA_SAMPLER_STOP_STATE_FAILED train=" + trainName + " error=" + ex);
      return Optional.empty();
    }
  }

  /**
   * 自上一个经过节点起已行驶的距离（blocks），按相邻两次采样的平均速度积分。
   *
   * <p>ETA 只知道“上一个经过的节点”，不知道列车在这条边上走了多远；不补这一段，列车在一条边上行驶时 ETA 基本不动，过节点时再突跳。
   * 节点变化即清零，误差只在一条边内累积。采样间隔按最多 {@link #MAX_INTEGRATION_GAP_MILLIS} 计，
   * 避免采样中断（区块卸载、服务器卡顿）后一次积出一大段不存在的距离。
   */
  static OptionalDouble accumulateTraveled(
      TrainRuntimeSnapshot previous,
      Optional<NodeId> lastPassedNodeId,
      OptionalDouble speedBps,
      Instant now) {
    return accumulateTraveled(previous, lastPassedNodeId, speedBps, now, () -> 0.0);
  }

  /**
   * @param start 换到新节点时的起始里程；车头还没到节点时为负
   */
  static OptionalDouble accumulateTraveled(
      TrainRuntimeSnapshot previous,
      Optional<NodeId> lastPassedNodeId,
      OptionalDouble speedBps,
      Instant now,
      DoubleSupplier start) {
    if (lastPassedNodeId == null || lastPassedNodeId.isEmpty()) {
      return OptionalDouble.empty();
    }
    if (previous == null
        || previous.lastPassedNodeId().isEmpty()
        || !previous.lastPassedNodeId().get().equals(lastPassedNodeId.get())
        || previous.traveledSinceLastPassedBlocks().isEmpty()) {
      return OptionalDouble.of(start.getAsDouble());
    }
    double base = previous.traveledSinceLastPassedBlocks().getAsDouble();
    long gapMillis =
        Math.min(
            MAX_INTEGRATION_GAP_MILLIS,
            Math.max(0L, now.toEpochMilli() - previous.updatedAt().toEpochMilli()));
    double v0 = previous.currentSpeedBps().orElse(0.0);
    double v1 = speedBps == null ? v0 : speedBps.orElse(v0);
    double delta = Math.max(0.0, (v0 + v1) / 2.0) * gapMillis / 1000.0;
    return OptionalDouble.of(base + delta);
  }

  /** 从 MinecartGroup 采样速度（blocks per second）。 */
  private OptionalDouble sampleSpeed(MinecartGroup group) {
    if (group == null || group.isEmpty()) {
      return OptionalDouble.empty();
    }
    MinecartMember<?> head = group.head();
    if (head == null || head.getEntity() == null) {
      return OptionalDouble.empty();
    }
    org.bukkit.util.Vector velocity = head.getEntity().getVelocity();
    if (velocity == null) {
      return OptionalDouble.empty();
    }
    // velocity 是每 tick 的移动量，乘以 20 得到 blocks/second
    double speedBps = velocity.length() * VELOCITY_TO_BPS;
    return OptionalDouble.of(speedBps);
  }

  /** 确定下一节点：优先使用 currentNodeId，否则从 route 推断。 */
  private Optional<NodeId> determineNextNode(
      RouteProgressRegistry.RouteProgressEntry entry, Optional<NodeId> currentNodeId) {
    // 如果 currentNodeId 是"当前停靠/目标节点"，直接使用
    if (currentNodeId.isPresent()) {
      return currentNodeId;
    }
    // 否则，从 route definition 中按 index 查找（需要 RouteDefinition）
    // 这里简化处理，返回 empty
    return Optional.empty();
  }

  /** 从图中查找边（通过遍历 edgesFrom）。 */
  private Optional<RailEdge> findEdge(RailGraph graph, EdgeId edgeId) {
    if (graph == null || edgeId == null) {
      return Optional.empty();
    }
    // 从 edgeId.a() 出发查找
    Set<RailEdge> edges = graph.edgesFrom(edgeId.a());
    if (edges != null) {
      for (RailEdge edge : edges) {
        if (edge.id().equals(edgeId)) {
          return Optional.of(edge);
        }
      }
    }
    // 从 edgeId.b() 出发查找（无向图）
    edges = graph.edgesFrom(edgeId.b());
    if (edges != null) {
      for (RailEdge edge : edges) {
        if (edge.id().equals(edgeId)) {
          return Optional.of(edge);
        }
      }
    }
    return Optional.empty();
  }
}
