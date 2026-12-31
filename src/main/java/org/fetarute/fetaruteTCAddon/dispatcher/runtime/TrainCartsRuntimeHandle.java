package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import com.bergerkiller.bukkit.tc.actions.Action;
import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import com.bergerkiller.bukkit.tc.controller.components.ActionTracker;
import com.bergerkiller.bukkit.tc.controller.components.RailJunction;
import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import com.bergerkiller.bukkit.tc.controller.components.RailState;
import com.bergerkiller.bukkit.tc.controller.components.RailTracker;
import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import com.bergerkiller.bukkit.tc.utils.LauncherConfig;
import com.bergerkiller.bukkit.tc.utils.TrackWalkingPoint;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailPathFootprintRasterizer;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailPathOccupancySliceResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.ControlAuthority;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverInterrupt;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.StopAlignment;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.TrainCartsPathNodes;
import org.fetarute.fetaruteTCAddon.utils.LoggerManager;

/**
 * TrainCarts 运行时列车句柄实现。
 *
 * <p>仅封装“是否移动/发车/停车”等控车动作，避免运行时逻辑直接依赖 TrainCarts API。
 */
public final class TrainCartsRuntimeHandle implements RuntimeTrainHandle {

  /** 调度下发的发车动作的标签：停站对位据此认出不是自己的对位动作。 */
  public static final String ACTION_TAG_LAUNCH = "fta_launch";

  private static final NamespacedKey STATION_DEPARTURE =
      Objects.requireNonNull(NamespacedKey.fromString("fetarutetcaddon:station_departure_v1"));

  /** 与实体位置一起持久化，不触发区块加载或同步存盘。半写的编组在下次读取时会被拒绝。 */
  @Override
  public void saveStationDepartureProof(String proof) {
    for (var cart : departureCarts()) {
      cart.getPersistentDataContainer().set(STATION_DEPARTURE, PersistentDataType.STRING, proof);
    }
  }

  @Override
  public Optional<String> stationDepartureProof() {
    String proof = null;
    for (var cart : departureCarts()) {
      var value =
          cart.getPersistentDataContainer().get(STATION_DEPARTURE, PersistentDataType.STRING);
      if (value == null || (proof != null && !proof.equals(value))) {
        return Optional.empty();
      }
      proof = value;
    }
    return Optional.ofNullable(proof);
  }

  /** 只接受已加载、同世界且车厢数和属性库一致的完整编组。 */
  @SuppressFBWarnings(
      value = "BC_UNCONFIRMED_CAST_OF_RETURN_VALUE",
      justification = "MinecartMember 的泛型返回其对应的 CommonMinecart")
  private List<org.bukkit.entity.Entity> departureCarts() {
    if (!group.isValid() || group.size() != properties().size()) {
      return List.of();
    }
    var carts = new ArrayList<org.bukkit.entity.Entity>(group.size());
    var world = group.getWorld();
    for (MinecartMember<?> member : group) {
      var entity =
          member == null || member.getEntity() == null ? null : member.getEntity().getEntity();
      if (entity == null || !entity.isValid() || entity.getWorld() != world) {
        return List.of();
      }
      carts.add(entity);
    }
    return carts;
  }

  private static final double TICKS_PER_SECOND = 20.0;
  private static final int PATH_NODE_SEARCH_DISTANCE = 64;

  /** 接口离车这么远（格的平方）才算长段轨道：普通轨道的接口就在脚下，它的方向和车头一致。 */
  private static final double FAR_JUNCTION_BLOCKS_SQUARED = 16.0;

  /** 本段轨道路径的端点离接口这么近（格的平方）才算同一个出口：离得远说明接口在另一条分支上。 */
  private static final double SECTION_END_AT_JUNCTION_BLOCKS_SQUARED = 4.0;

  /** 车离轨道方块这么远（格）才算在长段轨道上。 */
  private static final int FAR_FROM_RAIL_BLOCK_BLOCKS = 2;

  private static final int MAX_LIVE_BODY_WALK_STEPS = 256;
  private static final double MAX_LIVE_BODY_WALK_DISTANCE_BLOCKS = 512.0;
  private static final double LIVE_BODY_WALK_EPSILON = 1.0e-6;

  private final MinecartGroup group;

  /** 列车的物理控制权：驾驶员控制的列车不发车、不清动作队列，停车与销毁改为通知驾驶侧。 */
  private final ControlAuthority authority;

  public TrainCartsRuntimeHandle(MinecartGroup group) {
    this(group, ControlAuthority.pluginLookup());
  }

  /**
   * @param authority 列车的物理控制权
   */
  public TrainCartsRuntimeHandle(MinecartGroup group, ControlAuthority authority) {
    this.group = Objects.requireNonNull(group, "group");
    this.authority = Objects.requireNonNull(authority, "authority");
  }

  private boolean driverControlled() {
    return authority.isDriverControlled(group.getProperties());
  }

  /** 车上有驾驶员（含 ATO）。 */
  public boolean hasDriver() {
    return driverControlled() || authority.hasDriver(group.getProperties().getTrainName());
  }

  /**
   * @return TrainCarts MinecartGroup 是否仍有效。
   */
  @Override
  public boolean isValid() {
    return group.isValid();
  }

  /**
   * @return 列车是否处于移动状态。
   */
  @Override
  public boolean isMoving() {
    return group.isMoving();
  }

  /**
   * 获取 head cart 的实际速度（blocks/tick）。
   *
   * <p>使用实体的物理速度（velocity）而非 TrainCarts 的 getRealSpeed()， 因为后者在 launch 期间会返回目标速度而非实际速度。
   */
  @Override
  public double currentSpeedBlocksPerTick() {
    MinecartMember<?> head = group.head();
    if (head == null) {
      return 0.0;
    }
    org.bukkit.entity.Entity entity =
        head.getEntity() != null ? head.getEntity().getEntity() : null;
    if (entity == null) {
      return 0.0;
    }
    org.bukkit.util.Vector velocity = entity.getVelocity();
    if (velocity == null) {
      return 0.0;
    }
    return velocity.length();
  }

  @Override
  public UUID worldId() {
    if (group.getWorld() == null) {
      return new UUID(0L, 0L);
    }
    return group.getWorld().getUID();
  }

  /**
   * @return TrainProperties，用于读写 tags/destination 等。
   */
  @Override
  public TrainProperties properties() {
    return group.getProperties();
  }

  /**
   * 根据每节车的实时位置与车体长度估算列车总长。
   *
   * <p>相邻 member 中心点距离之和提供实时编组跨度，两端的车体余量按每节车真实的 {@code cartLength} 补足（模型车可以长到十格）， 算法见 {@link
   * PhysicalRailFootprintPolicy#conservativeTrainLengthBlocks}。任一实体位置缺失、跨世界、坐标异常或读不到车体模型时返回缺失，
   * 让列尾防护保持占用，而不是用可能偏小的值放行。
   */
  @Override
  @SuppressFBWarnings(
      value = "BC_UNCONFIRMED_CAST_OF_RETURN_VALUE",
      justification = "TrainCarts 的 MinecartMember#getEntity 泛型契约保证返回该成员对应的 CommonMinecart")
  public OptionalDouble estimatedTrainLengthBlocks() {
    if (!group.isValid()) {
      return OptionalDouble.empty();
    }
    UUID expectedWorldId = null;
    double previousX = 0.0;
    double previousY = 0.0;
    double previousZ = 0.0;
    double observedPathSpan = 0.0;
    List<Double> cartLengths = new ArrayList<>();
    for (MinecartMember<?> member : group) {
      if (member == null
          || member.getEntity() == null
          || member.getProperties() == null
          || member.getProperties().getModel() == null) {
        return OptionalDouble.empty();
      }
      org.bukkit.entity.Entity entity = member.getEntity().getEntity();
      if (entity == null || !entity.isValid()) {
        return OptionalDouble.empty();
      }
      UUID memberWorldId = entity.getWorld().getUID();
      if (expectedWorldId == null) {
        expectedWorldId = memberWorldId;
      } else if (!expectedWorldId.equals(memberWorldId)) {
        return OptionalDouble.empty();
      }
      org.bukkit.Location location = entity.getLocation();
      double x = location.getX();
      double y = location.getY();
      double z = location.getZ();
      if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
        return OptionalDouble.empty();
      }
      if (!cartLengths.isEmpty()) {
        // Minecraft 轨道以方块轴线和坡道为主，L1 距离会对曲线/坡道保持偏大，适合安全释放阈值。
        double gapLength =
            Math.abs(x - previousX) + Math.abs(y - previousY) + Math.abs(z - previousZ);
        if (!Double.isFinite(gapLength)) {
          return OptionalDouble.empty();
        }
        observedPathSpan += gapLength;
        if (!Double.isFinite(observedPathSpan)) {
          return OptionalDouble.empty();
        }
      }
      previousX = x;
      previousY = y;
      previousZ = z;
      cartLengths.add((double) member.getProperties().getModel().getCartLength());
    }
    return PhysicalRailFootprintPolicy.conservativeTrainLengthBlocks(observedPathSpan, cartLengths);
  }

  @Override
  @SuppressFBWarnings(
      value = "BC_UNCONFIRMED_CAST_OF_RETURN_VALUE",
      justification = "TrainCarts 的 MinecartMember#getEntity 泛型契约保证返回该成员对应的 CommonMinecart")
  public OptionalDouble headToCenterBlocks() {
    if (!group.isValid()) {
      return OptionalDouble.empty();
    }
    for (MinecartMember<?> member : group) {
      org.bukkit.entity.Entity entity =
          member == null || member.getEntity() == null ? null : member.getEntity().getEntity();
      if (entity == null || !entity.isValid()) {
        return OptionalDouble.empty();
      }
    }
    // 与 AutoStation 按车站牌子居中同一口径（相邻车厢中心距离之和的一半）
    double half = StopAlignment.bodyLengthBlocks(group) / 2.0;
    return Double.isFinite(half) ? OptionalDouble.of(half) : OptionalDouble.empty();
  }

  @Override
  public OptionalDouble stopCurveRemainingBlocks() {
    if (!group.isValid()) {
      return OptionalDouble.empty();
    }
    if (group.getActions().getCurrentAction() instanceof StopCurveAction stop) {
      return OptionalDouble.of(stop.remainingBlocks());
    }
    for (MinecartMember<?> member : group) {
      if (member != null
          && member.getActions().getCurrentAction() instanceof StopCurveAction stop) {
        return OptionalDouble.of(stop.remainingBlocks());
      }
    }
    return OptionalDouble.empty();
  }

  /**
   * 读取整列从车头到列尾的实时轨道路径足迹。
   *
   * <p>使用 group rail tracker 的 TrackedRail 链，而不是只采样各车厢中心方块；这样会包含车厢之间的曲线、坡道和中间轨道。整列位于同一条长 TCCoasters
   * 路径时，投影每节车公开的前后轮绝对位置，并按真实 cartLength 补足轮轴到车体端部的余量，只离散完整车体覆盖的局部切片；跨多个路径时保守保留 tracker
   * 全部路径，并从每节车中心沿正反方向继续行走半车长与方块边界余量。若 TrainCarts 已提供完整、连续且同世界的 {@code TrackedRail} block 链，但切片或
   * body-walk 无法解析，则退回该链声明的全部实际占用方块，并上已光栅化的整条路径（TCC 的方块链只有节点方块）；这是更保守的真实现场证据，而非由 route 或实体坐标猜测。任一
   * disconnected 段、跨世界、成员覆盖缺失、物理模型矛盾或 tracker 本身缺失时仍返回 empty。
   */
  @Override
  public Optional<Set<RailFootprintCell>> liveRailFootprintCells() {
    return observeLiveRailFootprint().cells();
  }

  @Override
  @SuppressFBWarnings(
      value = "BC_UNCONFIRMED_CAST_OF_RETURN_VALUE",
      justification = "TrainCarts 的 MinecartMember#getEntity 泛型契约保证返回该成员对应的 CommonMinecart")
  public LiveRailFootprintObservation observeLiveRailFootprint() {
    if (!group.isValid()) {
      return unavailable(LiveRailFootprintObservation.FailureReason.INVALID_GROUP, "group-invalid");
    }
    if (group.getRailTracker() == null) {
      return unavailable(
          LiveRailFootprintObservation.FailureReason.GROUP_RAIL_TRACKER_MISSING,
          "group-rail-tracker-null");
    }
    java.util.List<RailTracker.TrackedRail> liveRailInformation =
        group.getRailTracker().getRailInformation();
    if (liveRailInformation == null || liveRailInformation.isEmpty()) {
      return unavailable(
          LiveRailFootprintObservation.FailureReason.GROUP_RAIL_INFORMATION_EMPTY,
          liveRailInformation == null ? "rail-information-null" : "rail-information-empty");
    }
    java.util.List<RailTracker.TrackedRail> railInformation =
        java.util.List.copyOf(liveRailInformation);
    UUID expectedWorldId = worldId();
    java.util.List<LiveRailPathSample> pathSamples =
        new java.util.ArrayList<>(railInformation.size());
    java.util.List<RailBlockPos> trackedRailBlocks =
        new java.util.ArrayList<>(railInformation.size());
    Set<MinecartMember<?>> observedMembers =
        java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    RailState sharedRailState = null;
    RailPath sharedPath = null;
    RailBlockPos sharedRailBlock = null;
    boolean allOnSamePath = true;
    boolean useTrackedRailBlockFallback = false;
    int trackedRailIndex = 0;
    for (RailTracker.TrackedRail trackedRail : railInformation) {
      if (trackedRail == null) {
        return unavailable(
            LiveRailFootprintObservation.FailureReason.TRACKED_RAIL_INVALID,
            "trackedRail=" + trackedRailIndex + ":null");
      }
      if (trackedRail.disconnected
          || trackedRail.state == null
          || trackedRail.state.railPiece() == null
          || trackedRail.state.railPiece().isNone()) {
        return unavailable(
            LiveRailFootprintObservation.FailureReason.TRACKED_RAIL_INVALID,
            "trackedRail="
                + trackedRailIndex
                + ":disconnected="
                + trackedRail.disconnected
                + ":state="
                + (trackedRail.state == null ? "null" : "present"));
      }
      Block railBlock = trackedRail.state.railBlock();
      if (railBlock == null) {
        return unavailable(
            LiveRailFootprintObservation.FailureReason.RAIL_BLOCK_MISSING,
            "trackedRail=" + trackedRailIndex);
      }
      UUID memberWorldId = railBlock.getWorld().getUID();
      if (!expectedWorldId.equals(memberWorldId)) {
        return unavailable(
            LiveRailFootprintObservation.FailureReason.WORLD_MISMATCH,
            "trackedRail=" + trackedRailIndex + ":world=" + memberWorldId);
      }
      RailBlockPos railBlockPos =
          new RailBlockPos(railBlock.getX(), railBlock.getY(), railBlock.getZ());
      trackedRailBlocks.add(railBlockPos);
      if (trackedRail.member != null) {
        observedMembers.add(trackedRail.member);
      }
      RailPath path = trackedRail.getPath();
      if (path == null || path.isEmpty()) {
        useTrackedRailBlockFallback = true;
        allOnSamePath = false;
        trackedRailIndex++;
        continue;
      }
      pathSamples.add(new LiveRailPathSample(path, railBlockPos));
      if (sharedRailState == null) {
        sharedRailState = trackedRail.state;
        sharedPath = path;
        sharedRailBlock = railBlockPos;
      } else if (!trackedRail.state.isSameRails(sharedRailState)
          || path != sharedPath
          || !railBlockPos.equals(sharedRailBlock)) {
        allOnSamePath = false;
      }
      trackedRailIndex++;
    }
    java.util.List<MinecartMember<?>> members = new java.util.ArrayList<>();
    int memberCount = 0;
    for (MinecartMember<?> member : group) {
      if (member == null || !observedMembers.contains(member)) {
        return unavailable(
            LiveRailFootprintObservation.FailureReason.MEMBER_NOT_OBSERVED,
            "member=" + memberCount + ":" + (member == null ? "null" : "not-in-group-tracker"));
      }
      members.add(member);
      memberCount++;
    }
    if (memberCount <= 0) {
      return unavailable(
          LiveRailFootprintObservation.FailureReason.GROUP_EMPTY, "group-member-count=0");
    }
    java.util.List<LiveCartGeometry> cartGeometries = new java.util.ArrayList<>(members.size());
    for (int memberIndex = 0; memberIndex < members.size(); memberIndex++) {
      MinecartMember<?> member = members.get(memberIndex);
      com.bergerkiller.bukkit.common.entity.type.CommonMinecart<?> commonMinecart =
          member.getEntity();
      org.bukkit.entity.Minecart entity =
          commonMinecart != null ? commonMinecart.getEntity() : null;
      if (commonMinecart == null || entity == null) {
        return unavailable(
            LiveRailFootprintObservation.FailureReason.CART_ENTITY_MISSING,
            "member=" + memberIndex);
      }
      if (!expectedWorldId.equals(entity.getWorld().getUID())) {
        return unavailable(
            LiveRailFootprintObservation.FailureReason.CART_WORLD_MISMATCH,
            "member=" + memberIndex + ":world=" + entity.getWorld().getUID());
      }
      if (member.getWheels() == null) {
        return unavailable(
            LiveRailFootprintObservation.FailureReason.WHEEL_TRACKER_MISSING,
            "member=" + memberIndex);
      }
      if (member.getProperties() == null) {
        return unavailable(
            LiveRailFootprintObservation.FailureReason.CART_PROPERTIES_MISSING,
            "member=" + memberIndex);
      }
      com.bergerkiller.bukkit.tc.attachments.config.AttachmentModel model =
          member.getProperties().getModel();
      if (model == null) {
        return unavailable(
            LiveRailFootprintObservation.FailureReason.CART_MODEL_MISSING, "member=" + memberIndex);
      }
      org.bukkit.util.Vector frontWheel = member.getWheels().front().getAbsolutePosition();
      org.bukkit.util.Vector backWheel = member.getWheels().back().getAbsolutePosition();
      OptionalDouble endPadding =
          PhysicalRailFootprintPolicy.requiredEndPaddingBlocks(
              model.getCartLength(),
              member.getWheels().front().getDistance(),
              member.getWheels().back().getDistance());
      OptionalDouble centerWalkDistance =
          PhysicalRailFootprintPolicy.requiredCenterWalkDistanceBlocks(model.getCartLength());
      if (frontWheel == null || backWheel == null) {
        return unavailable(
            LiveRailFootprintObservation.FailureReason.WHEEL_POSITION_MISSING,
            "member=" + memberIndex);
      }
      if (endPadding.isEmpty() || centerWalkDistance.isEmpty()) {
        return unavailable(
            LiveRailFootprintObservation.FailureReason.CART_GEOMETRY_INVALID,
            "member="
                + memberIndex
                + ":cartLength="
                + model.getCartLength()
                + ":frontWheel="
                + member.getWheels().front().getDistance()
                + ":backWheel="
                + member.getWheels().back().getDistance());
      }
      if (centerWalkDistance.orElseThrow() > MAX_LIVE_BODY_WALK_DISTANCE_BLOCKS) {
        return unavailable(
            LiveRailFootprintObservation.FailureReason.BODY_WALK_DISTANCE_EXCEEDED,
            "member=" + memberIndex + ":distance=" + centerWalkDistance.orElseThrow());
      }
      cartGeometries.add(
          new LiveCartGeometry(
              member,
              frontWheel,
              backWheel,
              endPadding.orElseThrow(),
              centerWalkDistance.orElseThrow()));
    }
    if (useTrackedRailBlockFallback) {
      return trackedRailBlockFootprint(trackedRailBlocks);
    }
    if (allOnSamePath) {
      if (sharedPath == null || sharedRailBlock == null) {
        return unavailable(
            LiveRailFootprintObservation.FailureReason.SHARED_PATH_CONTEXT_MISSING,
            "shared-path-or-block-null");
      }
      java.util.List<org.bukkit.util.Vector> relativeWheelPositions =
          new java.util.ArrayList<>(members.size() * 2);
      double endPaddingBlocks = 0.0;
      for (LiveCartGeometry geometry : cartGeometries) {
        relativeWheelPositions.add(relativeToRailBlock(geometry.frontWheel(), sharedRailBlock));
        relativeWheelPositions.add(relativeToRailBlock(geometry.backWheel(), sharedRailBlock));
        endPaddingBlocks = Math.max(endPaddingBlocks, geometry.endPaddingBlocks());
      }
      Optional<Set<RailFootprintCell>> resolved =
          RailPathOccupancySliceResolver.resolve(
              sharedPath, sharedRailBlock, relativeWheelPositions, endPaddingBlocks);
      RailPath slicedPath = sharedPath;
      RailBlockPos slicedRailBlock = sharedRailBlock;
      return resolved
          .map(LiveRailFootprintObservation::available)
          .orElseGet(
              () ->
                  withTrackedRailBlocks(
                      RailPathFootprintRasterizer.rasterize(slicedPath, slicedRailBlock),
                      trackedRailBlocks));
    }

    Set<RailFootprintCell> cells = new java.util.TreeSet<>();
    boolean incompletePath = false;
    for (LiveRailPathSample sample : pathSamples) {
      Set<RailFootprintCell> pathCells =
          RailPathFootprintRasterizer.rasterize(sample.path(), sample.railBlock());
      incompletePath |= pathCells.isEmpty();
      cells.addAll(pathCells);
    }
    // 任一段光栅化失败也保留其余各段已取得的路径证据。
    if (incompletePath) {
      return withTrackedRailBlocks(cells, trackedRailBlocks);
    }
    for (LiveCartGeometry geometry : cartGeometries) {
      if (!rasterizeMemberBodyFromCenter(
          cells, geometry.member(), geometry.centerWalkDistanceBlocks(), expectedWorldId)) {
        return withTrackedRailBlocks(cells, trackedRailBlocks);
      }
    }
    return cells.isEmpty()
        ? unavailable(
            LiveRailFootprintObservation.FailureReason.FOOTPRINT_EMPTY, "rasterized-cell-count=0")
        : LiveRailFootprintObservation.available(cells);
  }

  /**
   * 将 TrainCarts 已完整验证的 {@code TrackedRail} 方块链转换为保守物理足迹。
   *
   * <p>调用方必须已确认 group 有效、每条轨道连续且同世界，并且每个 member 均出现于该链。{@code
   * RailTrackerGroup#getRailInformation()} 的上游契约给出的正是整列车 当前占用的全部轨道方块；因此本方法只是在精细路径 ABI
   * 缺失时保留完整方块粒度，不能被实体位置、Route 或不完整 tracker 调用来制造清空证明。
   *
   * @param trackedRailBlocks 已验证的整列轨道方块链
   * @return 非空时的保守方块足迹；缺失链仍返回 fail-closed 结果
   */
  static LiveRailFootprintObservation trackedRailBlockFootprint(
      java.util.Collection<RailBlockPos> trackedRailBlocks) {
    if (trackedRailBlocks == null || trackedRailBlocks.isEmpty()) {
      return unavailable(
          LiveRailFootprintObservation.FailureReason.FOOTPRINT_EMPTY, "tracked-rail-blocks-empty");
    }
    Set<RailFootprintCell> cells = new java.util.TreeSet<>();
    int index = 0;
    for (RailBlockPos railBlock : trackedRailBlocks) {
      if (railBlock == null) {
        return unavailable(
            LiveRailFootprintObservation.FailureReason.TRACKED_RAIL_INVALID,
            "tracked-rail-block=" + index + ":null");
      }
      cells.add(new RailFootprintCell(railBlock.x(), railBlock.y(), railBlock.z()));
      index++;
    }
    return cells.isEmpty()
        ? unavailable(
            LiveRailFootprintObservation.FailureReason.FOOTPRINT_EMPTY, "tracked-rail-blocks-empty")
        : LiveRailFootprintObservation.available(cells);
  }

  /**
   * 切片或沿车身行走没走通时的退路：已光栅化的整条路径并上方块链。
   *
   * <p>普通轨道的路径落在自己的方块里，结果与方块链相同。TCC 上一条路径从前一条连接的中点延伸到后一条连接的中点，方块链却只有节点的轨道方块，
   * 单用它盖不住停在连接中段的车身；并上整条路径只会多占，不会漏占。方块链本身不可用时照旧返回失败。
   */
  static LiveRailFootprintObservation withTrackedRailBlocks(
      Set<RailFootprintCell> pathCells, java.util.Collection<RailBlockPos> trackedRailBlocks) {
    LiveRailFootprintObservation tracked = trackedRailBlockFootprint(trackedRailBlocks);
    if (!tracked.available() || pathCells == null || pathCells.isEmpty()) {
      return tracked;
    }
    Set<RailFootprintCell> cells = new java.util.TreeSet<>(pathCells);
    cells.addAll(tracked.cells().orElseThrow());
    return LiveRailFootprintObservation.available(cells);
  }

  private static LiveRailFootprintObservation unavailable(
      LiveRailFootprintObservation.FailureReason reason, String detail) {
    return LiveRailFootprintObservation.unavailable(reason, detail);
  }

  private record LiveRailPathSample(RailPath path, RailBlockPos railBlock) {}

  private record LiveCartGeometry(
      MinecartMember<?> member,
      org.bukkit.util.Vector frontWheel,
      org.bukkit.util.Vector backWheel,
      double endPaddingBlocks,
      double centerWalkDistanceBlocks) {}

  private static org.bukkit.util.Vector relativeToRailBlock(
      org.bukkit.util.Vector absolutePosition, RailBlockPos railBlock) {
    return new org.bukkit.util.Vector(
        absolutePosition.getX() - railBlock.x(),
        absolutePosition.getY() - railBlock.y(),
        absolutePosition.getZ() - railBlock.z());
  }

  private static boolean rasterizeMemberBodyFromCenter(
      Set<RailFootprintCell> cells,
      MinecartMember<?> member,
      double distanceBlocks,
      UUID expectedWorldId) {
    if (member.getRailTracker() == null || member.getRailTracker().getRail() == null) {
      return false;
    }
    RailTracker.TrackedRail centerRail = member.getRailTracker().getRail();
    if (centerRail.disconnected
        || centerRail.state == null
        || centerRail.getPath() == null
        || centerRail.getPath().isEmpty()) {
      return false;
    }
    RailState forwardState = centerRail.state.clone();
    forwardState.initEnterDirection();
    RailState reverseState = centerRail.state.cloneAndInvertMotion();
    reverseState.initEnterDirection();
    TrackWalkingPoint forwardWalker = new TrackWalkingPoint(forwardState);
    TrackWalkingPoint reverseWalker = new TrackWalkingPoint(reverseState);
    if (!centerRail.getPath().equals(forwardWalker.currentRailPath)
        || !centerRail.getPath().equals(reverseWalker.currentRailPath)) {
      return false;
    }
    return rasterizeBodyWalk(cells, forwardWalker, distanceBlocks, expectedWorldId)
        && rasterizeBodyWalk(cells, reverseWalker, distanceBlocks, expectedWorldId);
  }

  private static boolean rasterizeBodyWalk(
      Set<RailFootprintCell> cells,
      TrackWalkingPoint walker,
      double distanceBlocks,
      UUID expectedWorldId) {
    walker.setLoopFilter(true);
    for (int step = 0; step < MAX_LIVE_BODY_WALK_STEPS; step++) {
      if (!rasterizeWalkerPath(cells, walker, expectedWorldId)) {
        return false;
      }
      double remaining = distanceBlocks - walker.movedTotal;
      if (remaining <= LIVE_BODY_WALK_EPSILON) {
        return true;
      }
      boolean movedToNextPath = walker.moveStep(remaining);
      if (!rasterizeWalkerPath(cells, walker, expectedWorldId)) {
        return false;
      }
      if (walker.movedTotal + LIVE_BODY_WALK_EPSILON >= distanceBlocks) {
        return walker.failReason == TrackWalkingPoint.FailReason.NONE
            || walker.failReason == TrackWalkingPoint.FailReason.LIMIT_REACHED;
      }
      if (!movedToNextPath) {
        return false;
      }
    }
    return false;
  }

  private static boolean rasterizeWalkerPath(
      Set<RailFootprintCell> cells, TrackWalkingPoint walker, UUID expectedWorldId) {
    if (walker.currentRailPath == null
        || walker.currentRailPath.isEmpty()
        || walker.state == null
        || walker.state.railBlock() == null
        || !expectedWorldId.equals(walker.state.railBlock().getWorld().getUID())) {
      return false;
    }
    Block railBlock = walker.state.railBlock();
    Set<RailFootprintCell> pathCells =
        RailPathFootprintRasterizer.rasterize(
            walker.currentRailPath,
            new RailBlockPos(railBlock.getX(), railBlock.getY(), railBlock.getZ()));
    if (pathCells.isEmpty()) {
      return false;
    }
    cells.addAll(pathCells);
    return true;
  }

  /** 以 TrainCarts 编组对象身份区分同名 split/link 过渡实例。 */
  @Override
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "该接口刻意返回 MinecartGroup 对象身份，用于区分同名但不同物理编组；调用方不会修改该对象")
  public Object physicalRuntimeIdentity() {
    return group;
  }

  /** 执行紧急停车（不触发目的地逻辑）。 */
  @Override
  public void stop() {
    if (driverControlled()) {
      authority.interrupt(group.getProperties(), DriverInterrupt.SERVICE_STOP);
      return;
    }
    group.stop(false);
    MinecartMember<?> head = group.head();
    if (head != null && isLaunching(head)) {
      head.getActions().clear();
    }
  }

  @Override
  public void stopHard() {
    stopHard(DriverInterrupt.EMERGENCY_INSTANT);
  }

  @Override
  public void stopForSection() {
    stopHard(DriverInterrupt.SECTION_STOP);
  }

  /**
   * 两种硬停车都立即将每节车的速度归零。TC 的 cancelLocationChange 还会把实体移回上一拍，
   * 共享区必须保留本次实测位置，否则会人为制造逆行和车体投影失配。人驾保留驾驶动作，自动车清除动作队列。
   */
  private void stopHard(DriverInterrupt reason) {
    boolean manual = driverControlled();
    if (manual) {
      authority.interrupt(group.getProperties(), reason);
    }
    group.stop(reason != DriverInterrupt.SECTION_STOP);
    if (manual) {
      return;
    }
    group.getActions().clear();
    for (MinecartMember<?> member : group) {
      if (member != null) {
        member.getActions().clear();
      }
    }
  }

  /**
   * 发车至目标速度。
   *
   * <p>若列车仍在移动则跳过。
   */
  @Override
  public void launch(double targetBlocksPerTick, double accelBlocksPerTickSquared) {
    requestLaunchWithFallback(Optional.empty(), targetBlocksPerTick, accelBlocksPerTickSquared);
  }

  @Override
  public void launchWithFallback(
      Optional<BlockFace> fallbackDirection,
      double targetBlocksPerTick,
      double accelBlocksPerTickSquared) {
    requestLaunchWithFallback(fallbackDirection, targetBlocksPerTick, accelBlocksPerTickSquared);
  }

  @Override
  public boolean requestLaunchWithFallback(
      Optional<BlockFace> fallbackDirection,
      double targetBlocksPerTick,
      double accelBlocksPerTickSquared) {
    if (driverControlled()) {
      // 起步由驾驶员完成。
      return true;
    }
    if (group.isMoving()) {
      return true;
    }
    MinecartMember<?> head = group.head();
    if (head == null) {
      return false;
    }
    if (isLaunching(head)) {
      return true;
    }
    group.getActions().launchReset();
    TrainProperties properties = group.getProperties();
    LoggerManager logger = resolveLoggerManager();
    LaunchDirectionResult directionResult =
        resolveLaunchDirectionByTrainCarts(head, properties, logger);
    if (!directionResult.routed() && trainCartsRouting(head, properties)) {
      head.getActions()
          .addGroupAction(
              new WaitForRoutingAction(
                  () -> group.getTrainCarts().getPathProvider().isProcessing(),
                  () ->
                      launchAfterRouting(
                          fallbackDirection, targetBlocksPerTick, accelBlocksPerTickSquared)))
          .addTag(ACTION_TAG_LAUNCH);
      if (logger != null) {
        logger.debug(
            "发车等待 TrainCarts 寻路: train="
                + (properties != null ? properties.getTrainName() : "unknown")
                + " detail="
                + directionResult.detail());
      }
      return true;
    }
    return launchToward(
        head,
        properties,
        directionResult,
        fallbackDirection,
        targetBlocksPerTick,
        accelBlocksPerTickSquared,
        logger);
  }

  /** TrainCarts 寻路完成后重新定方向再发车。 */
  private void launchAfterRouting(
      Optional<BlockFace> fallbackDirection,
      double targetBlocksPerTick,
      double accelBlocksPerTickSquared) {
    MinecartMember<?> head = group.head();
    if (head == null) {
      return;
    }
    TrainProperties properties = group.getProperties();
    LoggerManager logger = resolveLoggerManager();
    launchToward(
        head,
        properties,
        resolveLaunchDirectionByTrainCarts(head, properties, logger),
        fallbackDirection,
        targetBlocksPerTick,
        accelBlocksPerTickSquared,
        logger);
  }

  /**
   * TC 给不出方向时：请它看一眼车下的轨道和目的地（TC 自己的站台动作也这样做），再看它是不是在寻路。
   *
   * @return TC 正在寻路，这时查不到路由不代表真的没有路
   */
  private boolean trainCartsRouting(MinecartMember<?> head, TrainProperties properties) {
    if (properties == null) {
      return false;
    }
    String destination = properties.getDestination();
    if (destination == null || destination.isBlank()) {
      return false;
    }
    try {
      com.bergerkiller.bukkit.tc.TrainCarts trainCarts = group.getTrainCarts();
      if (trainCarts == null || trainCarts.getPathProvider() == null) {
        return false;
      }
      com.bergerkiller.bukkit.tc.pathfinding.PathProvider provider = trainCarts.getPathProvider();
      RailState headState = null;
      for (RailStateCandidate candidate : collectRailStateCandidates(head)) {
        RailState state = candidate.state();
        if (headState == null) {
          headState = state;
        }
        Block rail = state.railBlock();
        if (rail != null) {
          TrainCartsPathNodes.discoverOnce(provider, rail);
        }
      }
      if (headState != null) {
        World world = headState.railWorld();
        findDestinationNode(headState, destination)
            .flatMap(
                info -> TrainCartsPathNodes.railOf(world.getBlockAt(info.x(), info.y(), info.z())))
            .ifPresent(rail -> TrainCartsPathNodes.discoverOnce(provider, rail));
      }
      return provider.isProcessing();
    } catch (RuntimeException | LinkageError ex) {
      return false;
    }
  }

  private boolean launchToward(
      MinecartMember<?> head,
      TrainProperties properties,
      LaunchDirectionResult directionResult,
      Optional<BlockFace> fallbackDirection,
      double targetBlocksPerTick,
      double accelBlocksPerTickSquared,
      LoggerManager logger) {
    Optional<BlockFace> directionOpt = directionResult.face();
    String detail = directionResult.detail();
    if (directionOpt.isEmpty() && fallbackDirection != null && fallbackDirection.isPresent()) {
      directionOpt = fallbackDirection;
      detail = detail + " fallback_graph";
    }
    if (directionOpt.isPresent() && !directionResult.routed()) {
      warnGuessedDirection(logger, properties, detail);
    }
    if (logger != null) {
      String trainName = properties != null ? properties.getTrainName() : "unknown";
      String destination = properties != null ? properties.getDestination() : null;
      String destText = destination == null || destination.isBlank() ? "-" : destination;
      logger.debug(
          "发车判定: train="
              + trainName
              + " dest="
              + destText
              + " dir="
              + (directionOpt.isPresent()
                  ? directionOpt.get().name()
                  : directionResult.directionText())
              + " targetBpt="
              + targetBlocksPerTick
              + " detail="
              + detail);
    }
    // 使用“带方向”的发车，确保在折返/道岔附近发车时与 TrainCarts 寻路方向一致；方向未知时沿当前方向。
    return addLaunchAction(
        head, directionOpt.orElse(null), targetBlocksPerTick, accelBlocksPerTickSquared);
  }

  @Override
  public boolean faceDepartureDirection(Optional<BlockFace> fallbackDirection) {
    if (group.isMoving()) {
      return false;
    }
    MinecartMember<?> head = group.head();
    if (head == null) {
      return false;
    }
    LoggerManager logger = resolveLoggerManager();
    LaunchDirectionResult directionResult =
        resolveLaunchDirectionByTrainCarts(head, group.getProperties(), logger);
    // TC 还在寻路时不凭猜测调头：驾驶员可以自己换端，猜错了反而要多换一次。
    if (!directionResult.routed() && trainCartsRouting(head, group.getProperties())) {
      return false;
    }
    Optional<BlockFace> direction = directionResult.face();
    if (direction.isEmpty() && fallbackDirection != null) {
      direction = fallbackDirection;
    }
    BlockFace facing = head.getDirection();
    if (direction.isEmpty() || facing == null) {
      return false;
    }
    if (!directionResult.routed()) {
      warnGuessedDirection(logger, group.getProperties(), directionResult.detail());
    }
    int dot =
        direction.get().getModX() * facing.getModX() + direction.get().getModZ() * facing.getModZ();
    if (dot >= 0) {
      return false;
    }
    group.reverse();
    if (logger != null) {
      logger.debug(
          "驾驶员列车按发车方向调头: train="
              + group.getProperties().getTrainName()
              + " facing="
              + facing.name()
              + " dir="
              + direction.get().name()
              + " detail="
              + directionResult.detail());
    }
    return true;
  }

  /**
   * 强制重发列车（用于回退检测后纠正方向）。
   *
   * <p>与 {@link #launchWithFallback} 不同，此方法会立即停车并发车，不检查 isMoving。
   */
  @Override
  public void forceRelaunch(
      org.bukkit.block.BlockFace direction,
      double targetBlocksPerTick,
      double accelBlocksPerTickSquared) {
    if (direction == null || driverControlled()) {
      return;
    }
    MinecartMember<?> head = group.head();
    if (head == null) {
      return;
    }
    // 立即停车：使用 stop(true) 强制清除所有动作并归零速度
    group.stop(true);
    group.getActions().clear();
    head.getActions().clear();

    // 立即发车
    LoggerManager logger = resolveLoggerManager();
    if (logger != null) {
      TrainProperties properties = group.getProperties();
      String trainName = properties != null ? properties.getTrainName() : "unknown";
      String destination = properties != null ? properties.getDestination() : null;
      String destText = destination == null || destination.isBlank() ? "-" : destination;
      logger.debug(
          "强制重发: train="
              + trainName
              + " dest="
              + destText
              + " dir="
              + direction.name()
              + " targetBpt="
              + targetBlocksPerTick);
    }
    addLaunchAction(head, direction, targetBlocksPerTick, accelBlocksPerTickSquared);
  }

  /**
   * 编组或任一车厢的动作队列里，当前动作不是本插件的 launch 即算外来动作。
   *
   * <p>停站等待（AutoStation、waypoint 居中）挂在编组队列，launch 挂在车头队列，两边都要看。
   */
  @Override
  public boolean hasForeignAction() {
    if (isForeignActionQueue(group.getActions())) {
      return true;
    }
    for (MinecartMember<?> member : group) {
      if (member != null && isForeignActionQueue(member.getActions())) {
        return true;
      }
    }
    return false;
  }

  /**
   * 本插件的发车/调速动作是否正在执行。
   *
   * <p>动作经 {@code addGroupAction} 挂在<b>编组</b>队列（归属车头），只看车头自己的队列永远看不到它：已在加速的车会被当成没在加速，
   * 每次补牵引都再排一个动作到队尾。两边都看；清除用车头队列的 {@code clear()}，它会连同编组队列里归属车头的动作一起移除。
   */
  private boolean isLaunching(MinecartMember<?> head) {
    return group.getActions().isCurrentActionTag(ACTION_TAG_LAUNCH)
        || head.getActions().isCurrentActionTag(ACTION_TAG_LAUNCH);
  }

  private static boolean isForeignActionQueue(ActionTracker actions) {
    return actions != null && actions.hasAction() && !actions.isCurrentActionTag(ACTION_TAG_LAUNCH);
  }

  @Override
  public void accelerateTo(double targetBlocksPerTick, double accelBlocksPerTickSquared) {
    if (driverControlled()) {
      return;
    }
    MinecartMember<?> head = group.head();
    if (head == null) {
      return;
    }
    double currentSpeed = currentSpeedBlocksPerTick();
    // 提速与 TrainLaunchManager 的补牵引同一门槛：牵引目标就是限速，低于它就补（编表运行曲线在任何回升处都会重新加速）。
    // 降速只为把 TrainCarts 速度向量重置到目标，留目标 1%（至少 0.005 格/tick）的余量，免得为截速残留的微小差值反复重发。
    boolean slowingDown =
        currentSpeed > targetBlocksPerTick + Math.max(0.005, Math.abs(targetBlocksPerTick) * 0.01);
    if (!slowingDown
        && currentSpeed >= targetBlocksPerTick - TrainLaunchManager.TRACTION_EPSILON_BPT) {
      return;
    }
    if (isLaunching(head)) {
      if (!slowingDown) {
        return;
      }
      head.getActions().clear();
    }
    // 加速按 S 形曲线提速；减速时第一 tick 就落到目标，把 TrainCarts 速度向量重置为目标值（截速不缩短向量）。
    addLaunchAction(head, null, targetBlocksPerTick, accelBlocksPerTickSquared);
  }

  /**
   * 挂上本插件的发车/调速动作。
   *
   * <p>加速度有效时用 {@link CurveLaunchAction}，与编表运行曲线同一条 S 形加速曲线；加速度无效（车种配置缺失）时退回 TrainCarts 默认的
   * launch。两者都打上 {@link #ACTION_TAG_LAUNCH}，供重复下发与外来动作判断识别。
   *
   * @param direction 起动方向；为 {@code null} 时沿当前方向
   * @return TrainCarts 是否接受了动作
   */
  private static boolean addLaunchAction(
      MinecartMember<?> head,
      BlockFace direction,
      double targetBlocksPerTick,
      double accelBlocksPerTickSquared) {
    Action action;
    if (accelBlocksPerTickSquared > 0.0 && Double.isFinite(accelBlocksPerTickSquared)) {
      double accelBps2 = accelBlocksPerTickSquared * TICKS_PER_SECOND * TICKS_PER_SECOND;
      action =
          head.getActions()
              .addGroupAction(new CurveLaunchAction(accelBps2, targetBlocksPerTick, direction));
    } else if (direction != null) {
      action =
          head.getActions()
              .addActionLaunch(direction, LauncherConfig.createDefault(), targetBlocksPerTick);
    } else {
      action =
          head.getActions().addActionLaunch(LauncherConfig.createDefault(), targetBlocksPerTick);
    }
    if (action == null) {
      return false;
    }
    action.addTag(ACTION_TAG_LAUNCH);
    return true;
  }

  @Override
  public void retire() {
    if (group.isValid() && hasDriver()) {
      // 驾驶员把车开到了收车地点：先按正常结束交还，之后的销毁就不再当作调度收回。
      authority.interrupt(group.getProperties(), DriverInterrupt.END_OF_SERVICE);
    }
    destroy();
  }

  @Override
  public void destroy() {
    if (!group.isValid()) {
      return;
    }
    if (hasDriver()) {
      // 先结束驾驶（解除绑定、归还属性），再照常销毁；ATO 下车上的驾驶员同样要先结束。
      authority.interrupt(group.getProperties(), DriverInterrupt.RELEASE_FOR_DESTROY);
    }
    // 避免在 TrainCarts doPhysics / SignTracker 刷新过程中直接 destroy() 导致 members array 出现 dead entity。
    // DSTY 往往在推进点（SignActionEvent）内触发，延迟 1 tick 执行更安全。
    Plugin plugin = null;
    try {
      plugin = JavaPlugin.getProvidingPlugin(TrainCartsRuntimeHandle.class);
    } catch (Throwable ignored) {
      plugin = null;
    }
    if (plugin == null || !plugin.isEnabled()) {
      group.destroy();
      return;
    }
    Bukkit.getScheduler()
        .runTaskLater(
            plugin,
            () -> {
              if (group.isValid()) {
                group.destroy();
              }
            },
            1L);
  }

  @Override
  public void setRouteIndex(int index) {
    if (group.getProperties() != null) {
      TrainTagHelper.writeTag(group.getProperties(), "FTA_ROUTE_INDEX", String.valueOf(index));
    }
  }

  @Override
  public void setRouteId(String routeId) {
    if (group.getProperties() != null) {
      TrainTagHelper.writeTag(group.getProperties(), "FTA_ROUTE_CODE", routeId);
    }
  }

  @Override
  public void setDestination(String destination) {
    if (group.getProperties() != null) {
      group.getProperties().setDestination(destination);
    }
  }

  @Override
  public Optional<BlockFace> forwardDirection() {
    MinecartMember<?> head = group.head();
    if (head == null) {
      return Optional.empty();
    }
    // 用轨道方向字段作为“发车/折返”判定依据；模型朝向（orientationForward）可能与轨道前进方向相反，
    // 会导致错误 reverse（例如站台/车库端头直接掉轨）。
    // 先取车头所在轨道的行进切线（getDirectionTo 就是由它取整到四个正方向的），按十六个水平方位取最近的：
    // 斜向轨道与 TCC 任意角度的轨道上，只认四个正方向会差出 45°，DYNAMIC 选台比来车方向时会比偏。
    Optional<BlockFace> alongRail;
    try {
      alongRail =
          head.getRailTracker() == null
              ? Optional.empty()
              : nearestHorizontalFace(head.getRailTracker().getMotionVector());
    } catch (RuntimeException ex) {
      alongRail = Optional.empty();
    }
    if (alongRail.isPresent()) {
      return alongRail;
    }
    BlockFace face = head.getDirectionTo();
    if (isCardinalFace(face)) {
      return Optional.of(face);
    }
    face = head.getDirection();
    if (isCardinalFace(face)) {
      return Optional.of(face);
    }
    face = head.getDirectionFrom();
    return isCardinalFace(face) ? Optional.of(face) : Optional.empty();
  }

  @Override
  public Optional<RailState> railState() {
    MinecartMember<?> head = group.head();
    if (head == null) {
      return Optional.empty();
    }
    if (head.getRailTracker() == null) {
      return Optional.empty();
    }
    return Optional.ofNullable(head.getRailTracker().getState());
  }

  /** 十六个水平方位。 */
  private static final BlockFace[] HORIZONTAL_FACES = {
    BlockFace.NORTH,
    BlockFace.NORTH_NORTH_EAST,
    BlockFace.NORTH_EAST,
    BlockFace.EAST_NORTH_EAST,
    BlockFace.EAST,
    BlockFace.EAST_SOUTH_EAST,
    BlockFace.SOUTH_EAST,
    BlockFace.SOUTH_SOUTH_EAST,
    BlockFace.SOUTH,
    BlockFace.SOUTH_SOUTH_WEST,
    BlockFace.SOUTH_WEST,
    BlockFace.WEST_SOUTH_WEST,
    BlockFace.WEST,
    BlockFace.WEST_NORTH_WEST,
    BlockFace.NORTH_WEST,
    BlockFace.NORTH_NORTH_WEST
  };

  /**
   * 与行进方向最接近的水平方位（十六个里取）。纯计算。
   *
   * @return 方向为空、或几乎竖直（水平分量不到总长的十分之一）时为空
   */
  static Optional<BlockFace> nearestHorizontalFace(org.bukkit.util.Vector motion) {
    if (motion == null) {
      return Optional.empty();
    }
    double x = motion.getX();
    double z = motion.getZ();
    double horizontal = Math.sqrt(x * x + z * z);
    double total = Math.sqrt(horizontal * horizontal + motion.getY() * motion.getY());
    if (!(horizontal > 1.0e-6) || !(horizontal >= 0.1 * total)) {
      return Optional.empty();
    }
    BlockFace best = null;
    double bestDot = Double.NEGATIVE_INFINITY;
    for (BlockFace face : HORIZONTAL_FACES) {
      double fx = face.getModX();
      double fz = face.getModZ();
      double dot = (fx * x + fz * z) / Math.sqrt(fx * fx + fz * fz);
      if (dot > bestDot) {
        bestDot = dot;
        best = face;
      }
    }
    return Optional.ofNullable(best);
  }

  private static boolean isCardinalFace(BlockFace face) {
    return face == BlockFace.NORTH
        || face == BlockFace.SOUTH
        || face == BlockFace.EAST
        || face == BlockFace.WEST;
  }

  private static boolean isHorizontalFace(BlockFace face) {
    if (face == null) {
      return false;
    }
    if (face == BlockFace.SELF || face == BlockFace.UP || face == BlockFace.DOWN) {
      return false;
    }
    return face.getModY() == 0;
  }

  @Override
  public void reverse() {
    if (!group.isValid() || group.isMoving()) {
      return;
    }
    if (hasDriver()) {
      authority.interrupt(group.getProperties(), DriverInterrupt.HANDBACK_REQUIRED);
    }
    group.reverse();
  }

  /**
   * 根据 TrainCarts 当前 destination 的寻路结果推导发车方向。
   *
   * <p>用于解决 waypoint STOP/TERM 停车后折返发车方向错误的问题：调度层只下发 destination，真正寻路由 TrainCarts 完成，因此发车方向也应以
   * TrainCarts 的寻路结果为准。
   */
  private LaunchDirectionResult resolveLaunchDirectionByTrainCarts(
      MinecartMember<?> head, TrainProperties properties, LoggerManager logger) {
    if (head == null) {
      return LaunchDirectionResult.failure("head_null");
    }
    if (properties == null) {
      return LaunchDirectionResult.failure("properties_null");
    }
    String destination = properties.getDestination();
    if (destination == null || destination.isBlank()) {
      return LaunchDirectionResult.failure("destination_empty");
    }
    try {
      java.util.List<RailStateCandidate> candidates = collectRailStateCandidates(head);
      if (candidates.isEmpty()) {
        return LaunchDirectionResult.failure("rail_state_missing");
      }
      RailState railState = null;
      String candidateDebug = "-";
      com.bergerkiller.bukkit.tc.TrainCarts trainCarts = group.getTrainCarts();
      if (trainCarts == null || trainCarts.getPathProvider() == null) {
        RailState fallbackState = candidates.get(0).state();
        return resolveLaunchDirectionFallback(
            fallbackState, destination, "path_provider_missing", logger);
      }
      com.bergerkiller.bukkit.tc.pathfinding.PathWorld pathWorld =
          trainCarts.getPathProvider().getWorld(candidates.get(0).state().railWorld());
      if (pathWorld == null) {
        RailState fallbackState = candidates.get(0).state();
        return resolveLaunchDirectionFallback(
            fallbackState, destination, "path_world_missing", logger);
      }
      com.bergerkiller.bukkit.tc.pathfinding.PathNode currentNode = null;
      com.bergerkiller.bukkit.tc.pathfinding.PathNode targetNode =
          pathWorld.getNodeByName(destination.trim());
      for (RailStateCandidate candidate : candidates) {
        RailState state = candidate.state();
        if (state == null) {
          continue;
        }
        Block railBlock = state.railBlock();
        Block positionBlock = state.positionBlock();
        com.bergerkiller.bukkit.tc.pathfinding.PathNode node =
            railBlock != null ? pathWorld.getNodeAtRail(railBlock) : null;
        if (node == null && positionBlock != null) {
          node = pathWorld.getNodeAtRail(positionBlock);
        }
        if (node == null && targetNode != null) {
          // 不在 PathNode 上：寻路结果第一段的出口属于那个节点的轨道，不能拿到这里套用；改为沿轨道两头各找最近的节点，
          // 往“走到节点 + 节点到目的地”最短的一头开
          Optional<LaunchDirectionResult> searched =
              resolveBySearch(pathWorld, candidate, railBlock, positionBlock, targetNode);
          if (searched.isPresent()) {
            return searched.get();
          }
        }
        if (node != null) {
          railState = state;
          currentNode = node;
          candidateDebug = candidate.describe(railBlock, positionBlock);
          break;
        }
        if (candidateDebug.equals("-")) {
          candidateDebug = candidate.describe(railBlock, positionBlock);
        } else if (candidateDebug.length() < 200) {
          candidateDebug = candidateDebug + "; " + candidate.describe(railBlock, positionBlock);
        }
      }
      if (currentNode == null || railState == null) {
        RailState fallbackState = candidates.get(0).state();
        return resolveLaunchDirectionFallback(
            fallbackState, destination, "current_node_missing " + candidateDebug, logger);
      }
      com.bergerkiller.bukkit.tc.pathfinding.PathNode destinationNode = targetNode;
      if (destinationNode == null) {
        return resolveLaunchDirectionFallback(
            railState, destination, "destination_node_missing", logger);
      }
      if (currentNode == destinationNode) {
        // 已在目的地这段轨道上（TCC 的一段从前一连接的中点起），没有路由可查：朝节点走
        Optional<BlockFace> towardNode = faceTowardNodeOnRail(railState);
        if (towardNode.isPresent()) {
          return LaunchDirectionResult.success(
              towardNode.get(), "on_destination_rail source=" + candidateDebug);
        }
      }
      com.bergerkiller.bukkit.tc.pathfinding.PathConnection[] route =
          currentNode.findRoute(destinationNode);
      if (route == null || route.length == 0) {
        return resolveLaunchDirectionFallback(railState, destination, "route_empty", logger);
      }
      String junctionName = route[0].junctionName;
      if (junctionName == null || junctionName.isBlank()) {
        return resolveLaunchDirectionFallback(railState, destination, "junction_empty", logger);
      }
      if (railState.railPiece() == null || railState.railPiece().isNone()) {
        return resolveLaunchDirectionFallback(railState, destination, "rail_piece_missing", logger);
      }
      StringBuilder available = new StringBuilder();
      for (RailJunction junction : railState.railPiece().getJunctions()) {
        if (junction == null || junction.name() == null) {
          continue;
        }
        if (available.length() < 120) {
          if (available.length() > 0) {
            available.append(',');
          }
          available.append(junction.name());
        }
        if (!junction.name().equalsIgnoreCase(junctionName)) {
          continue;
        }
        Optional<BlockFace> alongRail = faceAlongRail(railState, junction);
        if (alongRail.isPresent()) {
          return LaunchDirectionResult.success(
              alongRail.get(), "junction=" + junctionName + " along_rail source=" + candidateDebug);
        }
        BlockFace face =
            junction.position() != null ? junction.position().getMotionFaceWithSubCardinal() : null;
        if (isHorizontalFace(face)) {
          return LaunchDirectionResult.success(
              face, "junction=" + junctionName + " source=" + candidateDebug);
        }
        return resolveLaunchDirectionFallback(
            railState,
            destination,
            "junction_face_invalid=" + junctionName + " source=" + candidateDebug,
            logger);
      }
      return resolveLaunchDirectionFallback(
          railState,
          destination,
          "junction_not_found="
              + junctionName
              + " available="
              + available
              + " source="
              + candidateDebug,
          logger);
    } catch (Throwable ex) {
      if (logger != null) {
        logger.debug(
            "发车方向解析异常: "
                + ex.getClass().getSimpleName()
                + (ex.getMessage() != null ? (":" + ex.getMessage()) : ""));
      }
      return LaunchDirectionResult.failure("exception");
    }
  }

  /**
   * 长段轨道上寻路出口对应的车头方向。接口的方向不能直接用：TCC 的接口在连接中点，方向是中点的切线，弯道上可能和车头方向相反，起动校正会把车调头。 这里看出口是本段轨道路径的哪一头（TC
   * 分配接口名时也这样对应），再取车头朝那头的行进方向。只算本段的内存路径，不查轨道方块。
   *
   * @return 不是长段轨道、或出口不在当前路径上时为空，这时接口自己的方向可用
   */
  private static Optional<BlockFace> faceAlongRail(RailState state, RailJunction exit) {
    Block rail = state.railBlock();
    if (rail == null
        || exit.position() == null
        || !junctionFarFromTrain(exit.position().distanceSquaredAtRail(rail, state.position()))) {
      return Optional.empty();
    }
    RailState ahead = state.clone();
    ahead.initEnterDirection();
    RailState behind = state.cloneAndInvertMotion();
    behind.initEnterDirection();
    BlockFace aheadFace = ahead.position().getMotionFaceWithSubCardinal();
    BlockFace behindFace = behind.position().getMotionFaceWithSubCardinal();
    ahead.loadRailLogic().getPath().move(ahead, Double.MAX_VALUE);
    behind.loadRailLogic().getPath().move(behind, Double.MAX_VALUE);
    return sectionEndTowardJunction(
            exit.position().distanceSquaredAtRail(rail, ahead.position()),
            exit.position().distanceSquaredAtRail(rail, behind.position()),
            aheadFace,
            behindFace)
        .filter(TrainCartsRuntimeHandle::isHorizontalFace);
  }

  /**
   * 纯计算，距离都是格的平方。
   *
   * @param aheadEndToJunction 沿行进方向走到路径端点后到接口
   * @param behindEndToJunction 反向走到路径端点后到接口
   * @return 该走的那头；两头都不是这个接口时为空
   */
  static Optional<BlockFace> sectionEndTowardJunction(
      double aheadEndToJunction,
      double behindEndToJunction,
      BlockFace aheadFace,
      BlockFace behindFace) {
    if (Math.min(aheadEndToJunction, behindEndToJunction)
        > SECTION_END_AT_JUNCTION_BLOCKS_SQUARED) {
      return Optional.empty();
    }
    return Optional.ofNullable(aheadEndToJunction <= behindEndToJunction ? aheadFace : behindFace);
  }

  /** 接口离车够远：普通轨道的接口都在脚下，方向和车头一致，不用另算。纯计算。 */
  static boolean junctionFarFromTrain(double squaredBlocks) {
    return squaredBlocks > FAR_JUNCTION_BLOCKS_SQUARED;
  }

  /**
   * 车已在目的地这段轨道上时朝节点的方向：只在本段内走。
   *
   * @return 两头都走不到节点时为空
   */
  private static Optional<BlockFace> faceTowardNodeOnRail(RailState state) {
    Block rail = state.railBlock();
    if (rail == null) {
      return Optional.empty();
    }
    RailState ahead = state.clone();
    ahead.initEnterDirection();
    RailState behind = state.cloneAndInvertMotion();
    behind.initEnterDirection();
    return pickWalkedDirection(
            walkedToNodeOnRail(ahead, rail),
            walkedToNodeOnRail(behind, rail),
            ahead.position().getMotionFaceWithSubCardinal(),
            behind.position().getMotionFaceWithSubCardinal())
        .filter(TrainCartsRuntimeHandle::isHorizontalFace);
  }

  private static OptionalDouble walkedToNodeOnRail(RailState start, Block rail) {
    TrackWalkingPoint walker = new TrackWalkingPoint(start);
    walker.setLoopFilter(true);
    return StopAlignment.walkToNodeOnRail(walker, rail)
        ? OptionalDouble.of(walker.movedTotal)
        : OptionalDouble.empty();
  }

  /**
   * 前后两头走到节点的路程定方向：只有一头走得到就朝那头，两头都到取近的，一样近就不调头。纯计算。
   *
   * @return 两头都走不到时为空
   */
  static Optional<BlockFace> pickWalkedDirection(
      OptionalDouble ahead, OptionalDouble behind, BlockFace aheadFace, BlockFace behindFace) {
    if (ahead.isPresent() && (behind.isEmpty() || ahead.getAsDouble() <= behind.getAsDouble())) {
      return Optional.ofNullable(aheadFace);
    }
    return behind.isPresent() ? Optional.ofNullable(behindFace) : Optional.empty();
  }

  private java.util.List<RailStateCandidate> collectRailStateCandidates(MinecartMember<?> head) {
    java.util.List<RailStateCandidate> candidates = new java.util.ArrayList<>();
    addRailStateCandidate(candidates, "head", head);
    MinecartMember<?> middle = group != null ? group.middle() : null;
    addRailStateCandidate(candidates, "middle", middle);
    MinecartMember<?> tail = group != null ? group.tail() : null;
    addRailStateCandidate(candidates, "tail", tail);
    return candidates;
  }

  private void addRailStateCandidate(
      java.util.List<RailStateCandidate> candidates, String label, MinecartMember<?> member) {
    if (member == null) {
      return;
    }
    if (!candidates.isEmpty() && candidates.stream().anyMatch(c -> c.member() == member)) {
      return;
    }
    if (member.getRailTracker() == null) {
      return;
    }
    RailState state = member.getRailTracker().getState();
    if (state == null || state.railWorld() == null) {
      return;
    }
    candidates.add(new RailStateCandidate(label, member, state));
  }

  /**
   * 车头不在 PathNode 上时的起步方向：沿轨道朝每个可走的方向找最近的节点，看节点去目的地的寻路是不是从走进来的那个接口原路出去。 不折返的一头里取“走到节点 +
   * 寻路距离”最短的；只有折返的（节点在身后、车身底下的站点就是这样）就往反方向开。
   *
   * @return 哪个方向都找不到能到目的地的节点时为空
   */
  private Optional<LaunchDirectionResult> resolveBySearch(
      com.bergerkiller.bukkit.tc.pathfinding.PathWorld pathWorld,
      RailStateCandidate candidate,
      Block railBlock,
      Block positionBlock,
      com.bergerkiller.bukkit.tc.pathfinding.PathNode destination) {
    Block start = railBlock != null ? railBlock : positionBlock;
    if (start == null || candidate == null) {
      return Optional.empty();
    }
    List<SearchedRoute> found = new ArrayList<>();
    for (BlockFace direction : resolveSearchDirections(candidate)) {
      TrackWalkingPoint walker = searchWalker(candidate, start, positionBlock, direction);
      walker.setLoopFilter(true);
      if (!walker.moveFull()) {
        continue;
      }
      Optional<com.bergerkiller.bukkit.tc.pathfinding.PathNode> reached =
          firstNodeWithin(
              PATH_NODE_SEARCH_DISTANCE,
              walker::moveFull,
              () -> walker.movedTotal,
              () -> {
                Block block = walker.state != null ? walker.state.railBlock() : null;
                return block == null ? null : pathWorld.getNodeAtRail(block);
              });
      if (reached.isEmpty()) {
        continue;
      }
      com.bergerkiller.bukkit.tc.pathfinding.PathNode node = reached.get();
      com.bergerkiller.bukkit.tc.pathfinding.PathConnection[] route =
          node == destination
              ? new com.bergerkiller.bukkit.tc.pathfinding.PathConnection[0]
              : node.findRoute(destination);
      Optional<Boolean> reverses =
          route != null && route.length > 0
              ? reversesAt(walker.state, route[0].junctionName)
              : Optional.of(false);
      if (reverses.isPresent()) {
        found.add(
            new SearchedRoute(
                direction,
                walker.movedTotal,
                routeDistance(node == destination, route),
                reverses.get()));
      }
    }
    String source = " source=" + candidate.describe(railBlock, positionBlock);
    return pickSearchedDirection(found)
        .map(
            direction ->
                LaunchDirectionResult.success(
                    direction, "track_search " + describe(found) + source));
  }

  /** 搜索的起点。长段轨道上不能从轨道方块出发：那里的切线和车的方向可能相反，走到的节点会记在反方向的名下。这时从车的实际位置出发，朝这个方向那一头走。 */
  private static TrackWalkingPoint searchWalker(
      RailStateCandidate candidate, Block start, Block positionBlock, BlockFace direction) {
    RailState state = candidate.state();
    if (state == null
        || positionBlock == null
        || !farFromRailBlock(
            start.getX(), start.getZ(), positionBlock.getX(), positionBlock.getZ())) {
      return new TrackWalkingPoint(start, direction);
    }
    org.bukkit.util.Vector motion = state.motionVector();
    double along = motion.getX() * direction.getModX() + motion.getZ() * direction.getModZ();
    RailState toward = along >= 0.0 ? state.clone() : state.cloneAndInvertMotion();
    toward.initEnterDirection();
    return new TrackWalkingPoint(toward);
  }

  /** 车离轨道方块够远：普通轨道一格一段，只有长段轨道才会这样。纯计算。 */
  static boolean farFromRailBlock(int railX, int railZ, int positionX, int positionZ) {
    return Math.abs(positionX - railX) > FAR_FROM_RAIL_BLOCK_BLOCKS
        || Math.abs(positionZ - railZ) > FAR_FROM_RAIL_BLOCK_BLOCKS;
  }

  /**
   * 沿轨道走到第一个节点。路程上限判在节点之后：TCC 一段可上百格，走完这一段才超限也算走到了。纯逻辑。
   *
   * @param limit 路程上限（格）
   * @param step 走到下一段轨道；轨道到头时为 false
   * @param walked 已走的路程（格）
   * @param nodeHere 现在这段轨道上的节点；没有时为 {@code null}
   * @return 走不到节点时为空
   */
  static <N> Optional<N> firstNodeWithin(
      double limit, BooleanSupplier step, DoubleSupplier walked, Supplier<N> nodeHere) {
    while (step.getAsBoolean()) {
      N node = nodeHere.get();
      if (node != null) {
        return Optional.of(node);
      }
      if (walked.getAsDouble() > limit) {
        return Optional.empty();
      }
    }
    return Optional.empty();
  }

  /** 节点到目的地的寻路距离；寻不到路时为空。 */
  private static OptionalDouble routeDistance(
      boolean atDestination, com.bergerkiller.bukkit.tc.pathfinding.PathConnection[] route) {
    if (atDestination) {
      return OptionalDouble.of(0.0);
    }
    if (route == null || route.length == 0) {
      return OptionalDouble.empty();
    }
    double total = 0.0;
    for (com.bergerkiller.bukkit.tc.pathfinding.PathConnection connection : route) {
      total += connection.distance;
    }
    return OptionalDouble.of(total);
  }

  /** 寻路是不是从走进这个节点时经过的接口原路出去（要折返）。读不出接口或行进方向时为空：这一头不参与选方向（读不出就当不折返，身后的节点会让车往后开）。 */
  private static Optional<Boolean> reversesAt(RailState arrived, String exitJunction) {
    if (arrived == null || exitJunction == null || arrived.railPiece() == null) {
      return Optional.empty();
    }
    org.bukkit.util.Vector motion = arrived.motionVector();
    if (motion == null) {
      return Optional.empty();
    }
    List<JunctionFace> faces = new ArrayList<>();
    List<JunctionGap> gaps = new ArrayList<>();
    Block rail = arrived.railBlock();
    for (RailJunction junction : arrived.railPiece().getJunctions()) {
      if (junction == null || junction.name() == null || junction.position() == null) {
        continue;
      }
      if (rail != null) {
        gaps.add(
            new JunctionGap(
                junction.name(),
                junction.position().distanceSquaredAtRail(rail, arrived.position())));
      }
      BlockFace face = junction.position().getMotionFaceWithSubCardinal();
      if (isHorizontalFace(face)) {
        faces.add(new JunctionFace(junction.name(), face.getModX(), face.getModZ()));
      }
    }
    if (faces.stream().noneMatch(face -> face.name().equalsIgnoreCase(exitJunction))) {
      // 寻路的出口不在这段轨道读得出的接口里：判不了
      return Optional.empty();
    }
    Optional<String> byPosition = enteredByPosition(gaps);
    return (byPosition.isPresent()
            ? byPosition
            : enteredThrough(faces, motion.getX(), motion.getZ()))
        .map(exitJunction::equalsIgnoreCase);
  }

  /**
   * 长段轨道上走进节点经过的接口：看刚走进来时离哪个接口近。接口的方向靠不住：TCC 的接口方向是连接中点的切线，U 形轨道上两头可能朝同一边。纯计算。
   *
   * @return 只有一个接口近在身边、其余都够远时才有结果；普通轨道的接口都在脚下，判不了
   */
  static Optional<String> enteredByPosition(List<JunctionGap> gaps) {
    String nearest = null;
    double lowest = Double.POSITIVE_INFINITY;
    double second = Double.POSITIVE_INFINITY;
    for (JunctionGap gap : gaps) {
      if (gap.squaredBlocks() < lowest) {
        second = lowest;
        lowest = gap.squaredBlocks();
        nearest = gap.name();
      } else if (gap.squaredBlocks() < second) {
        second = gap.squaredBlocks();
      }
    }
    return nearest != null
            && lowest <= SECTION_END_AT_JUNCTION_BLOCKS_SQUARED
            && second > FAR_JUNCTION_BLOCKS_SQUARED
        ? Optional.of(nearest)
        : Optional.empty();
  }

  /**
   * 走进节点时经过的接口：朝外方向与行进方向最相反的那个（直轨上是身后那头，道岔上是进岔的那头）。纯计算。
   *
   * @return 没有接口或行进方向为零时为空
   */
  static Optional<String> enteredThrough(
      List<JunctionFace> junctions, double motionX, double motionZ) {
    double motionLength = Math.hypot(motionX, motionZ);
    if (junctions == null || motionLength < 1.0e-6) {
      return Optional.empty();
    }
    String entered = null;
    double lowest = Double.POSITIVE_INFINITY;
    for (JunctionFace junction : junctions) {
      double length = Math.hypot(junction.x(), junction.z());
      if (length < 1.0e-6) {
        continue;
      }
      double dot = (junction.x() * motionX + junction.z() * motionZ) / (length * motionLength);
      if (dot < lowest) {
        lowest = dot;
        entered = junction.name();
      }
    }
    return Optional.ofNullable(entered);
  }

  /**
   * 节点轨道的一个接口与它朝外的水平方向。
   *
   * @param name 接口名
   * @param x 朝外方向 X 分量
   * @param z 朝外方向 Z 分量
   */
  record JunctionFace(String name, double x, double z) {}

  /**
   * 节点轨道的一个接口离车的距离。
   *
   * @param name 接口名
   * @param squaredBlocks 距离（格的平方）
   */
  record JunctionGap(String name, double squaredBlocks) {}

  /**
   * 沿轨道朝各方向找到的最近节点定起步方向。纯计算。
   *
   * <ul>
   *   <li>不折返的一头里取到目的地总距离最短的那个方向；
   *   <li>没有不折返的：取折返的里寻路最短的那一头的反方向（目的地在身后）；
   *   <li>寻不到路的一头不算。
   * </ul>
   *
   * @return 哪头都寻不到路时为空
   */
  static Optional<BlockFace> pickSearchedDirection(List<SearchedRoute> found) {
    SearchedRoute onward = null;
    SearchedRoute back = null;
    for (SearchedRoute route : found) {
      if (route.routed().isEmpty()) {
        continue;
      }
      if (route.reverses()) {
        if (back == null || route.routed().getAsDouble() < back.routed().getAsDouble()) {
          back = route;
        }
      } else if (onward == null || route.total() < onward.total()) {
        onward = route;
      }
    }
    if (onward != null) {
      return Optional.of(onward.direction());
    }
    return back == null ? Optional.empty() : Optional.of(back.direction().getOppositeFace());
  }

  private static String describe(List<SearchedRoute> found) {
    StringBuilder out = new StringBuilder();
    for (SearchedRoute route : found) {
      if (out.length() > 0) {
        out.append(' ');
      }
      out.append(route.direction().name())
          .append(" dist=")
          .append(Math.round(route.walked()))
          .append(" route=")
          .append(route.routed().isPresent() ? Math.round(route.routed().getAsDouble()) : "-");
      if (route.reverses()) {
        out.append("(back)");
      }
    }
    return out.toString();
  }

  /**
   * 朝一个方向沿轨道找到的最近节点。
   *
   * @param direction 从车头出发的方向
   * @param walked 走到节点的距离
   * @param routed 节点到目的地的寻路距离；寻不到路时为空
   * @param reverses 寻路从走进节点的那个接口原路出去（目的地在这一头的反方向）
   */
  record SearchedRoute(
      BlockFace direction, double walked, OptionalDouble routed, boolean reverses) {

    double total() {
      return walked + routed.orElse(Double.POSITIVE_INFINITY);
    }
  }

  private Set<BlockFace> resolveSearchDirections(RailStateCandidate candidate) {
    Set<BlockFace> directions = new LinkedHashSet<>();
    if (candidate == null) {
      return directions;
    }
    RailState state = candidate.state();
    if (state != null) {
      try {
        BlockFace enter = state.enterFace();
        if (isHorizontalFace(enter)) {
          directions.add(enter.getOppositeFace());
          directions.add(enter);
        }
      } catch (Throwable ignored) {
        // ignore
      }
    }
    MinecartMember<?> member = candidate.member();
    if (member != null) {
      BlockFace to = member.getDirectionTo();
      if (isHorizontalFace(to)) {
        directions.add(to);
        directions.add(to.getOppositeFace());
      }
      BlockFace from = member.getDirectionFrom();
      if (isHorizontalFace(from)) {
        directions.add(from);
        directions.add(from.getOppositeFace());
      }
      BlockFace dir = member.getDirection();
      if (isHorizontalFace(dir)) {
        directions.add(dir);
        directions.add(dir.getOppositeFace());
      }
    }
    return directions;
  }

  private LaunchDirectionResult resolveLaunchDirectionFallback(
      RailState railState, String destination, String reason, LoggerManager logger) {
    Optional<BlockFace> fallback = resolveDirectionByRegistry(railState, destination, logger);
    if (fallback.isPresent()) {
      return LaunchDirectionResult.guess(fallback.get(), "fallback_registry reason=" + reason);
    }
    return LaunchDirectionResult.failure(reason);
  }

  /** 方向不是 TC 寻路给的，而是两点连线（注册表或调度图）猜的。 */
  private static void warnGuessedDirection(
      LoggerManager logger, TrainProperties properties, String detail) {
    if (logger != null) {
      logger.warn(
          "TrainCarts 寻路给不出发车方向，按两点连线猜测，轨道绕弯时可能开反: train="
              + (properties != null ? properties.getTrainName() : "unknown")
              + " dest="
              + (properties != null ? properties.getDestination() : "-")
              + " detail="
              + detail);
    }
  }

  private Optional<BlockFace> resolveDirectionByRegistry(
      RailState railState, String destination, LoggerManager logger) {
    Optional<SignNodeRegistry.SignNodeInfo> infoOpt = findDestinationNode(railState, destination);
    if (infoOpt.isEmpty()) {
      return Optional.empty();
    }
    SignNodeRegistry.SignNodeInfo info = infoOpt.get();
    Block railBlock = railState.railBlock();
    if (railBlock == null) {
      return Optional.empty();
    }
    int dx = info.x() - railBlock.getX();
    int dz = info.z() - railBlock.getZ();
    if (dx == 0 && dz == 0) {
      return Optional.empty();
    }
    BlockFace face =
        Math.abs(dx) >= Math.abs(dz)
            ? (dx > 0 ? BlockFace.EAST : BlockFace.WEST)
            : (dz > 0 ? BlockFace.SOUTH : BlockFace.NORTH);
    if (logger != null) {
      logger.debug(
          "发车方向回退: dest="
              + destination
              + " rail="
              + formatBlock(railBlock)
              + " sign="
              + info.locationText()
              + " face="
              + face.name());
    }
    return Optional.of(face);
  }

  /** 注册表里的目的地节点；不在这个世界时为空。 */
  private Optional<SignNodeRegistry.SignNodeInfo> findDestinationNode(
      RailState railState, String destination) {
    if (railState == null || destination == null || destination.isBlank()) {
      return Optional.empty();
    }
    Plugin plugin;
    try {
      plugin = JavaPlugin.getProvidingPlugin(TrainCartsRuntimeHandle.class);
    } catch (Throwable ignored) {
      return Optional.empty();
    }
    if (!(plugin instanceof FetaruteTCAddon addon)) {
      return Optional.empty();
    }
    SignNodeRegistry registry = addon.getSignNodeRegistry();
    if (registry == null) {
      return Optional.empty();
    }
    NodeId nodeId = NodeId.of(destination.trim());
    return registry
        .findByNodeId(nodeId, null)
        .filter(
            info ->
                railState.railWorld() == null
                    || railState.railWorld().getUID().equals(info.worldId()));
  }

  private static String formatBlock(Block block) {
    if (block == null) {
      return "-";
    }
    return block.getWorld().getName()
        + "("
        + block.getX()
        + ","
        + block.getY()
        + ","
        + block.getZ()
        + ")";
  }

  /**
   * @param routed 方向来自 TC 的寻路结果，不是猜的
   */
  private record LaunchDirectionResult(Optional<BlockFace> face, String detail, boolean routed) {
    static LaunchDirectionResult success(BlockFace face, String detail) {
      return new LaunchDirectionResult(
          Optional.ofNullable(face), detail != null ? detail : "-", true);
    }

    static LaunchDirectionResult guess(BlockFace face, String detail) {
      return new LaunchDirectionResult(
          Optional.ofNullable(face), detail != null ? detail : "-", false);
    }

    static LaunchDirectionResult failure(String detail) {
      return new LaunchDirectionResult(Optional.empty(), detail != null ? detail : "-", false);
    }

    String directionText() {
      return face.map(BlockFace::name).orElse("-");
    }
  }

  private record RailStateCandidate(String label, MinecartMember<?> member, RailState state) {
    String describe(Block railBlock, Block positionBlock) {
      return label + "(rb=" + formatBlock(railBlock) + " pb=" + formatBlock(positionBlock) + ")";
    }
  }

  private LoggerManager resolveLoggerManager() {
    try {
      Plugin plugin = JavaPlugin.getProvidingPlugin(TrainCartsRuntimeHandle.class);
      if (plugin instanceof FetaruteTCAddon addon) {
        return addon.getLoggerManager();
      }
    } catch (Throwable ignored) {
      return null;
    }
    return null;
  }
}
