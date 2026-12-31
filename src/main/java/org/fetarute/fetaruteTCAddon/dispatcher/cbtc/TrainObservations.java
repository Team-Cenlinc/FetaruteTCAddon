package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import com.bergerkiller.bukkit.common.entity.CommonEntity;
import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import com.bergerkiller.bukkit.tc.controller.components.RailTracker;
import com.bergerkiller.bukkit.tc.properties.CartProperties;
import com.bergerkiller.bukkit.tc.properties.CartPropertiesStore;
import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import com.bergerkiller.bukkit.tc.rails.RailLookup;
import com.bergerkiller.bukkit.tc.rails.WorldRailLookup;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RouteProgressRegistry.RouteProgressEntry;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainCartsRuntimeHandle;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.autoblock.AutoBlockCrossing;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.MovementPlanSnapshot;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.TrainNameNormalizer;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableService.DutyKey;

/** 只读现场采样。用编组已追踪的轨道查表，只有命中选区时才投影各车中心。 任何部分跨界、来源不明或位置矛盾的编组均使整轮不可用，避免把漏掉的前车当作空闲。 */
final class TrainObservations {
  static final int SAMPLE_TICKS = 4;
  private final Map<MinecartGroup, ObservedConsist> observed = new IdentityHashMap<>();
  // 会话只在主线程采样。复用查重表的容量，帧间只传递不可变车序，不保留上拍的查重结论。
  private final Identities ids = new Identities();
  private final Set<MinecartGroup> present = Collections.newSetFromMap(new IdentityHashMap<>(2));
  private final Map<UUID, ShadowFrame.Train> current = new HashMap<>();
  // 同一帧已定位的首车，批量收紧时不再为每个目标遍历整组选区。
  private final Map<UUID, MinecartGroup> sampledGroups = new HashMap<>();
  private final Map<MinecartGroup, ShadowFrame.Train> handedOver = new IdentityHashMap<>();
  // 尾车轮轴离开轨道表后，车尾模型仍可能压住选区终点。仅端部空间查询保留本批已交接车辆的 UUID。
  private final Set<UUID> exitCars = new HashSet<>();
  private double exit;
  private final SectionIndex index;

  /** 前车已取得出口整边并且尾部连续两轮出清。剔除该车，保留其余车辆的采样基线。 */
  void handover(ShadowFrame.Train train, double exit) {
    var group = sampledGroups.remove(train.headId());
    if (group == null || observed.remove(group) == null) {
      throw new IllegalStateException("handover group");
    }
    handedOver.put(group, train);
    exitCars.addAll(train.cars());
    this.exit = exit;
    previous = previous.stream().filter(t -> !t.headId().equals(train.headId())).toList();
  }

  /** 按刚刚封存的首车实体绑定，不允许从同名车替补。 */
  TrainCartsRuntimeHandle handle(ShadowFrame.Train train) {
    var group = sampledGroups.get(train.headId());
    var consist = observed.get(group);
    if (consist == null || !consist.cars().equals(train.cars())) {
      throw new IllegalStateException("section-identity");
    }
    return consist.handle();
  }

  /** 只忽略仍在固定出口向外运行的原编组，折返、拆编或重新进入时中断共享。 */
  private boolean downstream(MinecartGroup group) {
    if (handedOver.isEmpty()) {
      return false;
    }
    var train = handedOver.get(group);
    if (train == null) {
      return false;
    }
    if (group.size() != train.cars().size()
        || !train.headId().equals(existingCart(group.head()).getUUID())) {
      throw new IllegalArgumentException("handover consist");
    }
    var tail = group.tail();
    var cart = existingCart(tail);
    var tracked = tail.getRailTracker().getRail();
    if (!train.cars().getLast().equals(cart.getUUID())) {
      throw new IllegalArgumentException("handover tail");
    }
    var position = position(tracked, checkedRail(tracked, "tail"));
    if (!(position.direction() > 1e-6)
        || !(position.metres() - ObservedConsist.padding(cart) > exit)) {
      throw new IllegalArgumentException("handover reentry");
    }
    return true;
  }

  private final SectionPlan plan;
  // 站间形状在踏勘时固定，逐帧只读出口边，不再遍历通过点。
  private final Optional<EdgeId> stationApproach;
  private final Function<String, Optional<RouteProgressEntry>> progress;
  private final World world;
  private final Plans plans;
  private final Optional<FixedReplay> fixed;
  private final Map<EdgeId, Double> ends;

  private List<ShadowFrame.Train> previous = List.of();
  private long sampledAt;

  @FunctionalInterface
  interface Plans {
    Optional<MovementPlanSnapshot> peek(String name, Instant earliest, Instant now);
  }

  /** 超预算只撤下当轮结果，与轨形失效等必须终止会话的错误分开。 */
  static final class BudgetExceeded extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    BudgetExceeded() {
      super("budget");
    }
  }

  /** 预算从整轮主线程任务开始计算，长编组和长区间内部也必须能中止。 */
  record Budget(long begin, LongSupplier clock) {
    static final long LIMIT_NANOS = 2_000_000L;

    boolean expired() {
      return clock.getAsLong() - begin >= LIMIT_NANOS;
    }

    void check() {
      if (expired()) {
        throw new BudgetExceeded();
      }
    }
  }

  TrainObservations(
      World world,
      SectionIndex index,
      SectionPlan plan,
      Function<String, Optional<RouteProgressEntry>> progress,
      Plans plans) {
    this(world, index, plan, progress, plans, Optional.empty(), Map.of());
  }

  TrainObservations(
      World world,
      SectionIndex index,
      SectionPlan plan,
      Function<String, Optional<RouteProgressEntry>> progress,
      Plans plans,
      Optional<FixedReplay> fixed,
      Map<EdgeId, Double> ends) {
    this.ends = Map.copyOf(ends);
    this.fixed = fixed;
    this.world = world;
    this.index = index;
    this.plan = plan;
    this.stationApproach =
        plan.stationSpan()
            ? Optional.of(plan.edges().get(plan.edges().size() - 3))
            : Optional.empty();
    this.progress = progress;
    this.plans = plans;
  }

  /** 身份按整轮核对。不同全局 ID 也不能共用运行 ID、发车票或同一运营日的车底任务。 */
  static final class Identities {
    private final Set<String> trains = new HashSet<>();
    private final Set<String> tickets = new HashSet<>();
    private final Set<DutyKey> duties = new HashSet<>();
    private final Set<UUID> cars = new HashSet<>();

    /** 即使上次超时或中途拒帧，也要从空表开始核对全部身份。 */
    void clear() {
      trains.clear();
      tickets.clear();
      duties.clear();
      cars.clear();
    }

    /** 只在装入名单时建立跨区身份索引，复用观测帧的运营日和运行 ID 规则。 */
    void add(SectionRoster.Member member) {
      var service =
          new ShadowFrame.Service(
              nonBlank(member.ticket()),
              nonBlank(member.duty()),
              nonBlank(member.uid()),
              nonBlank(member.run()));
      add(
          ObservedConsist.Binding.bind(
              Optional.empty(), member.name(), member.route(), service, Instant.EPOCH));
      cars.addAll(member.cars());
    }

    private static Optional<String> nonBlank(String value) {
      return value.isBlank() ? Optional.empty() : Optional.of(value);
    }

    boolean overlaps(Identities other) {
      return !java.util.Collections.disjoint(trains, other.trains)
          || !java.util.Collections.disjoint(tickets, other.tickets)
          || !java.util.Collections.disjoint(duties, other.duties)
          || !java.util.Collections.disjoint(cars, other.cars);
    }

    void add(ObservedConsist.Binding binding) {
      var service = binding.service();
      String primary = service.identity().orElseThrow();
      if (!trains.add(primary)
          || (service.run().isPresent()
              && !primary.equals(service.run().get())
              && !trains.add(service.run().get()))) {
        throw new IllegalArgumentException("duplicate uid");
      }
      if (service.ticket().isPresent() && !tickets.add(service.ticket().get())) {
        throw new IllegalArgumentException("duplicate ticket");
      }
      if (binding.duty().isPresent() && !duties.add(binding.duty().get())) {
        throw new IllegalArgumentException("duplicate duty");
      }
    }
  }

  /** 默认四 tick 一轮，预算用尽时拒绝半份快照，不推迟到下轮拼接不同时间的列车位置。 */
  ShadowFrame capture(
      long sequence,
      ConfigManager.ConfigView config,
      long begin,
      Budget budget,
      boolean supervise) {
    sampledGroups.clear();
    fixed.ifPresent(FixedReplay::reset);
    var last = previous;
    previous = List.of();
    budget.check();
    var settings = config.runtimeSettings();
    Instant now = Instant.now();
    long maxPlanAgeMillis = Math.clamp(settings.dispatchTickIntervalTicks() * 100L, 400, 5000);
    Instant earliest = now.minusMillis(maxPlanAgeMillis);
    var lookup = RailLookup.forWorldIfInitialized(world);
    if (lookup == null || !lookup.isValidForWorld(world)) {
      throw new IllegalArgumentException("lookup");
    }
    present.clear();
    collectCandidates(
        lookup,
        index,
        budget,
        present,
        group -> {
          if (!downstream(group) && !observed.containsKey(group)) {
            observed.put(group, new ObservedConsist(group, world, budget));
          }
        });
    if (!handedOver.isEmpty()) {
      handedOver.keySet().removeIf(group -> !present.contains(group));
    }
    var iterator = observed.entrySet().iterator();
    boolean waiting = false;
    while (iterator.hasNext()) {
      budget.check();
      var item = iterator.next();
      boolean leaving = !present.contains(item.getKey());
      if (!item.getValue().check(item.getKey(), world, index, leaving, budget)) {
        waiting = true;
      } else if (leaving) {
        iterator.remove();
      }
    }
    if (waiting) {
      throw new IllegalArgumentException("handover clearance");
    }
    current.clear();
    ids.clear();
    boolean geometryChanged = false;
    Optional<String> missing = Optional.empty();
    for (var item : observed.entrySet()) {
      budget.check();
      var group = item.getKey();
      var consist = item.getValue();
      var headCart = existingCart(group.get(0));
      var properties = headCart.getTrainProperties();
      if (properties.getHolder() != group) {
        throw new IllegalArgumentException("tracker");
      }
      String name = properties.getTrainName();
      var entry =
          progress.apply(name).orElseThrow(() -> new IllegalArgumentException("untracked " + name));
      if (fixed.isPresent() && !name.equals(entry.trainName())) {
        throw new IllegalArgumentException("identity " + name);
      }
      var binding = consist.bind(properties, entry, config, now);
      ids.add(binding);
      budget.check();
      var movement = plans.peek(name, binding.earliest(earliest), now);
      if (movement.isEmpty()) {
        missing = Optional.of(name);
        continue;
      }
      var train =
          read(group, consist, binding, entry, movement.get(), headCart, properties, budget);
      if (fixed.isPresent()) {
        fixed.get().capture(train, movement.get(), now);
        sampledGroups.put(train.headId(), group);
        budget.check();
      }
      geometryChanged |= consist.consumeGeometryChange();
      consist.sampled(entry, movement.get(), now, maxPlanAgeMillis);
      for (var car : train.cars()) {
        if (!ids.cars.add(car)) {
          throw new IllegalArgumentException("duplicate car");
        }
      }
      if (current.put(train.headId(), train) != null) {
        throw new IllegalArgumentException("duplicate");
      }
    }
    if (missing.isPresent()) {
      throw new IllegalArgumentException("plan " + missing.get());
    }
    budget.check();
    if (!current.isEmpty()) {
      ids.cars.addAll(exitCars);
      index.checkEnds(world, ids.cars, budget);
      budget.check();
    }
    long elapsed = begin - sampledAt;
    var ordered = new ArrayList<ShadowFrame.Train>(current.size());
    boolean valid = !geometryChanged && appendContinuous(last, current, elapsed, ordered);
    if (!valid) {
      ordered.clear();
      ordered.addAll(current.values());
      ordered.sort(Comparator.comparingDouble(ShadowFrame.Train::head));
    }
    budget.check();
    previous = List.copyOf(ordered);
    sampledAt = begin;
    if (!valid) {
      throw new IllegalArgumentException("baseline");
    }
    double margin = settings.movementAuthorityStopMarginBlocks();
    if (supervise) {
      // 直接在采样帧合并跟车余量，避免逐 tick 再复制一份输入或重复读取配置。
      margin =
          Math.max(
              margin,
              Math.max(settings.followingMinClearBlocks(), settings.followingStopMarginBlocks()));
    }
    java.util.OptionalDouble stationBoundary = java.util.OptionalDouble.empty();
    if (supervise && stationApproach.isPresent() && previous.size() >= 2) {
      double longest = 0;
      for (var train : previous) {
        longest = Math.max(longest, train.head() - train.tail());
      }
      stationBoundary =
          java.util.OptionalDouble.of(
              ends.get(stationApproach.orElseThrow()) - StationSpan.clearance(longest));
    }
    return new ShadowFrame(
        sequence,
        begin,
        index.length(),
        margin,
        settings.movementAuthorityCautionMarginBlocks(),
        previous,
        fixed.map(FixedReplay::snapshot),
        stationBoundary);
  }

  /** 仅在管理员点名试验时使用本轮已经核验的编组，不按车名从全局注册表重找列车。 */
  Optional<BrakeTrial.Target> target(ShadowFrame.Train train, Budget budget) {
    budget.check();
    var group = sampledGroups.get(train.headId());
    var consist = observed.get(group);
    if (consist == null || !consist.cars().equals(train.cars())) {
      return Optional.empty();
    }
    return fixed
        .flatMap(replay -> replay.token(train.headId()))
        .map(token -> new BrakeTrial.Target(consist.handle(), token));
  }

  /** 按原编组对象查本轮已核验成员，避免每 tick 再扫选区或跳到同车名的新实体。 */
  boolean contains(BrakeTrial.Target target, UUID headId) {
    Object identity = target.handle().physicalRuntimeIdentity();
    if (!(identity instanceof MinecartGroup group)) {
      return false;
    }
    var consist = observed.get(group);
    return consist != null && consist.cars().getFirst().equals(headId);
  }

  /** 只有跨 tick 领取结果或查看当前建议时才重查选区内存索引，不扫描全服、重新投影或再次查询端部实体。 */
  boolean current(Budget budget) {
    if (observed.isEmpty()) {
      return false;
    }
    budget.check();
    var lookup = RailLookup.forWorldIfInitialized(world);
    if (lookup == null || !lookup.isValidForWorld(world) || !currentGroups(lookup, budget)) {
      return false;
    }
    Instant now = Instant.now();
    for (var item : observed.entrySet()) {
      budget.check();
      if (!item.getValue().current(item.getKey(), world, plans, progress, now, budget)) {
        return false;
      }
    }
    if (fixed.isPresent() && !fixed.get().current(now, budget)) {
      return false;
    }
    budget.check();
    return true;
  }

  private boolean currentGroups(WorldRailLookup lookup, Budget budget) {
    if (handedOver.isEmpty()) {
      return sameGroups(lookup, index, observed.keySet(), budget);
    }
    var actual = candidates(lookup, index, budget);
    actual.removeIf(this::downstream);
    return actual.size() == observed.size() && actual.containsAll(observed.keySet());
  }

  /** TC 的编组按对象身份比较，连同进出选区和同名替换一起核对。 */
  static boolean sameGroups(
      WorldRailLookup lookup, SectionIndex index, Set<MinecartGroup> expected, Budget budget) {
    var actual = candidates(lookup, index, budget);
    return actual.size() == expected.size() && actual.containsAll(expected);
  }

  /** 只检查原区间里已绑定的编组，不能在降级动作中重新查车或寻找路径。 */
  boolean matches(TrainCartsRuntimeHandle handle, ShadowFrame.Train train) {
    if (!(handle.physicalRuntimeIdentity() instanceof MinecartGroup group)) {
      return false;
    }
    var consist = observed.get(group);
    return consist != null
        && consist.handle() == handle
        && consist.matches(group, world, train)
        && progress
            .apply(train.name())
            .filter(
                entry ->
                    train.name().equals(entry.trainName())
                        && train.route().equals(entry.routeUuid())
                        && train.routeIndex() == entry.currentIndex()
                        && train.fixed() == entry.lastSignal())
            .isPresent();
  }

  boolean holdsToken(ShadowFrame.Train train, FixedReplay.Frame frame) {
    return fixed.isPresent() && fixed.get().holdsToken(train, frame);
  }

  /** 只恢复完整批次中的车序和位置用于下一拍比对，采集中间结果不可作为控制凭据。 */
  void retainBaseline(MovingAuthority.Batch batch) {
    invalidate();
    var ordered = new ArrayList<ShadowFrame.Train>(batch.grants().size());
    for (var grant : batch.grants().reversed()) {
      ordered.add(grant.train());
    }
    previous = List.copyOf(ordered);
    sampledAt = batch.sampledAt();
  }

  /** 丢帧后必须重新建立连续基线，保留尚未出清的实体。 */
  void invalidate() {
    sampledGroups.clear();
    fixed.ifPresent(FixedReplay::reset);
    previous = List.of();
  }

  /** 只读已初始化的 TC 轨道成员表。先确认已有编组，避免 getGroup 为游离车辆创建真实编组。 */
  static Set<MinecartGroup> candidates(WorldRailLookup lookup, SectionIndex index, Budget budget) {
    Set<MinecartGroup> groups = Collections.newSetFromMap(new IdentityHashMap<>(2));
    collectCandidates(lookup, index, budget, groups, group -> {});
    return groups;
  }

  private static void collectCandidates(
      WorldRailLookup lookup,
      SectionIndex index,
      Budget budget,
      Set<MinecartGroup> groups,
      Consumer<MinecartGroup> found) {
    // TC 轨道成员查询和 getBlockIndex 共用同一张按轨道原点建的表。每帧只遍历较短一侧，
    // 仍需同步核对所有交集成员，不能只查已知两车或沿用上一拍的空闲结论。
    var cached = lookup.getBlockIndex();
    if (!cached.isEmpty() && cached.size() < index.size()) {
      int count = 0;
      for (var origin : cached) {
        if ((count++ & 15) == 0) {
          budget.check();
        }
        if (index.contains(origin)) {
          checkMembers(lookup, origin, budget, groups, found);
        }
      }
    } else {
      for (int i = 0; i < index.size(); i++) {
        if ((i & 15) == 0) {
          budget.check();
        }
        checkMembers(lookup, index.at(i).origin(), budget, groups, found);
      }
    }
    budget.check();
  }

  private static void checkMembers(
      WorldRailLookup lookup,
      com.bergerkiller.bukkit.common.bases.IntVector3 origin,
      Budget budget,
      Set<MinecartGroup> groups,
      Consumer<MinecartGroup> found) {
    var members = lookup.findMembersOnRail(origin);
    for (int j = 0; j < members.size(); j++) {
      budget.check();
      var member = members.get(j);
      if (member == null || member.isUnloaded() || !member.hasInitializedGroup()) {
        throw new IllegalArgumentException("tracker");
      }
      var group = member.getGroup();
      if (groups.add(group)) {
        found.accept(group);
      }
    }
  }

  /** 按上一轮从后到前的顺序核验。即便两车各自位移合理且这一帧没有重叠，也不允许互换前后。 */
  static boolean appendContinuous(
      List<ShadowFrame.Train> last,
      Map<UUID, ShadowFrame.Train> current,
      long elapsed,
      List<ShadowFrame.Train> ordered) {
    if (last.size() != current.size()) {
      return false;
    }
    double rearHead = Double.NEGATIVE_INFINITY;
    for (var prior : last) {
      var train = current.get(prior.headId());
      if (train == null || !continuous(prior, train, elapsed) || train.tail() < rearHead) {
        return false;
      }
      ordered.add(train);
      rearHead = train.head();
    }
    return true;
  }

  static boolean continuous(ShadowFrame.Train a, ShadowFrame.Train b, long elapsed) {
    if (elapsed <= 0 || elapsed >= ShadowFrame.MAX_AGE_NANOS) {
      return false;
    }
    double seconds = elapsed / 1e9;
    double maxStep =
        Math.min(
            SAMPLE_TICKS * AutoBlockCrossing.MAX_STEP_BLOCKS,
            Math.max(a.speed(), b.speed()) * seconds
                + 0.5 * Math.max(a.accel(), b.accel()) * seconds * seconds
                + 0.75);
    return a.name().equals(b.name())
        && a.route().equals(b.route())
        && a.service().equals(b.service())
        && Double.compare(a.accel(), b.accel()) == 0
        && Double.compare(a.decel(), b.decel()) == 0
        && a.cars().equals(b.cars())
        && b.routeIndex() >= a.routeIndex()
        && validStep(b.head() - a.head(), maxStep)
        && validStep(b.tail() - a.tail(), maxStep);
  }

  private static boolean validStep(double step, double maxStep) {
    return step >= -0.01 && step <= maxStep;
  }

  /**
   * 按首车所在轨段和前端里程核对计划首边，再逐边核对到出口的方向与节点。短计划不能补猜。
   *
   * <p>TC 的牌子可能先于首车中心过点触发。仅在进度已提交该节点、中心仍在紧邻的入边、且同一首车的前端包络已覆盖实测节点时接受换边。仍用真实车体里程做连续性和授权检查，不把车头移到节点上。
   */
  boolean matches(
      MovementPlanSnapshot movement,
      RouteProgressEntry entry,
      SectionIndex.Piece head,
      double front,
      ObservedConsist consist,
      Budget budget) {
    var edges = movement.directedEdges();
    var nodes = movement.expandedPathNodes();
    if (entry.routeUuid() == null
        || !TrainNameNormalizer.sameLogicalTrain(entry.trainName(), movement.trainKey())
        || movement.routeId().filter(entry.routeId()::equals).isEmpty()
        || movement.routeIndex() != entry.currentIndex()
        || edges.isEmpty()
        || nodes.size() != edges.size() + 1) {
      return false;
    }
    var first = edges.getFirst().edgeId();
    var start = plan.path().offsets.get(first);
    // 站间试验的整段方向已经在交路声明上核验，固定窗口可在下一站截断，绝不补发后续边。
    if (start == null
        || (edges.size() < plan.edges().size() - start
            && !(stationApproach.isPresent() && plan.routes().containsKey(entry.routeUuid())))) {
      return false;
    }
    if (!head.edges().contains(first)) {
      if (start == 0 || entry.lastPassedGraphNode().filter(nodes.getFirst()::equals).isEmpty()) {
        return false;
      }
      var incoming = plan.edges().get(start - 1);
      var boundary = ends.get(incoming);
      if (!head.edges().contains(incoming)
          || boundary == null
          || !Double.isFinite(front)
          || !(front >= boundary)) {
        return false;
      }
    }
    // 只省去同一选区内不可变有向边列表的重复比较。上面的实时车头压线检查不得跳过。
    if (consist.verifiedPath(movement)) {
      budget.check();
      return true;
    }
    for (int i = start; i < Math.min(plan.edges().size(), start + edges.size()); i++) {
      if ((i - start) % 16 == 0) {
        budget.check();
      }
      var edge = edges.get(i - start);
      if (!plan.edges().get(i).equals(edge.edgeId())
          || !plan.nodes().get(i).id().equals(edge.fromNode())
          || !plan.nodes().get(i + 1).id().equals(edge.toNode())
          || !nodes.get(i - start).equals(edge.fromNode())
          || !nodes.get(i - start + 1).equals(edge.toNode())) {
        return false;
      }
    }
    return true;
  }

  /** 校验本次实测轨迹，投影与车头进路核对使用同一轨块。跨拍必须重新从 TC 读取。 */
  private SectionIndex.Piece checkedRail(RailTracker.TrackedRail tracked, String name) {
    if (tracked == null || tracked.disconnected || tracked.state == null) {
      throw new IllegalArgumentException("handover " + name);
    }
    var piece = tracked.state.railPiece();
    if (piece == null || piece.isNone()) {
      throw new IllegalArgumentException("handover " + name);
    }
    Block block = tracked.state.railBlock();
    if (block == null || block.getWorld() != world) {
      throw new IllegalArgumentException("handover " + name);
    }
    var segment =
        index
            .piece(piece.blockPosition())
            .orElseThrow(() -> new IllegalArgumentException("handover " + name));
    var pos = segment.rail();
    if (pos.x() != block.getX() || pos.y() != block.getY() || pos.z() != block.getZ()) {
      throw new IllegalArgumentException("handover " + name);
    }
    return segment;
  }

  /** TC 的编组和车辆 getProperties 在缺失时会创建属性。按实体 UUID 只查现存记录，拒绝尚未绑定的车辆。 */
  static CartProperties existingCart(MinecartMember<?> member) {
    CommonEntity<?> entity = member.getEntity();
    if (entity == null) {
      throw new IllegalArgumentException("tracker");
    }
    var cart = CartPropertiesStore.getByUUID(entity.getUniqueId());
    if (cart == null || cart.getTrainProperties() == null) {
      throw new IllegalArgumentException("untracked");
    }
    return cart;
  }

  /** 正式采样与已交接列车的尾端复核共用实测路径及方向判定。 */
  private SectionIndex.Position position(RailTracker.TrackedRail tracked, SectionIndex.Piece rail) {
    var state = tracked.state;
    return rail.locate(
            tracked.cachedPath != null
                ? tracked.cachedPath
                : state.clone().loadRailLogic().getPath(),
            state.positionLocation().toVector(),
            state.motionVector())
        .orElseThrow(() -> new IllegalArgumentException("projection " + rail.rail()));
  }

  private ShadowFrame.Train read(
      MinecartGroup group,
      ObservedConsist consist,
      ObservedConsist.Binding binding,
      RouteProgressEntry entry,
      MovementPlanSnapshot movement,
      CartProperties headCart,
      TrainProperties properties,
      Budget budget) {
    String name = binding.name();
    var rails = group.getRailTracker().getRailInformation();
    if (rails.isEmpty()) {
      throw new IllegalArgumentException("tracker " + name);
    }
    for (var rail : rails) {
      budget.check();
      checkedRail(rail, name);
    }
    int carIndex = 0;
    double head = Double.NEGATIVE_INFINITY;
    double tail = Double.POSITIVE_INFINITY;
    double previousCenter = Double.POSITIVE_INFINITY;
    for (MinecartMember<?> member : group) {
      budget.check();
      var tracked = member.getRailTracker().getRail();
      var rail = checkedRail(tracked, name);
      var cart = carIndex == 0 ? headCart : existingCart(member);
      if (cart.getTrainProperties() != properties) {
        throw new IllegalArgumentException("tracker " + name);
      }
      if (!consist.cars().get(carIndex).equals(cart.getUUID())) {
        throw new IllegalArgumentException("tracker");
      }
      var position = position(tracked, rail);
      if (!(position.metres() < previousCenter) || !(position.direction() > 1e-6)) {
        throw new IllegalArgumentException("direction " + name);
      }
      previousCenter = position.metres();
      double padding = consist.recordPadding(carIndex, cart);
      double front = position.metres() + padding;
      if (carIndex == 0 && !matches(movement, entry, rail, front, consist, budget)) {
        throw new IllegalArgumentException("route " + name);
      }
      carIndex++;
      head = Math.max(head, front);
      tail = Math.min(tail, position.metres() - padding);
    }
    if (tail < 0 || head > index.length()) {
      throw new IllegalArgumentException("handover " + name);
    }
    var motion = consist.motion();
    return new ShadowFrame.Train(
        name,
        consist.cars(),
        binding.service(),
        entry.routeId().value(),
        entry.routeUuid(),
        entry.currentIndex(),
        head,
        tail,
        consist.handle().currentSpeedBlocksPerTick() * 20,
        motion.accelBps2(),
        motion.decelBps2(),
        entry.lastSignal());
  }
}
