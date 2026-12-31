package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import com.bergerkiller.bukkit.tc.properties.CartProperties;
import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.bukkit.World;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RouteProgressRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RouteProgressRegistry.RouteProgressEntry;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainCartsRuntimeHandle;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainCartsTimetableDutyStore;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainSpawnTagInitializer;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainConfig;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainConfigResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.MovementPlanSnapshot;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableService.DutyKey;

/** 仅由观察会话在本服主线程持有。轮轴离开查找表、拒帧和换票都不能删除车体证据。 失去本地实体（含跨服移交、卸载、解编）时结束本次观察，不能凭超时确认出清。 */
final class ObservedConsist {
  private static final TrainConfigResolver CONFIGS = new TrainConfigResolver();
  private static final String TICKET = "FTA_TICKET_ID";
  private static final String RUN = "FTA_RUN_ID";
  private static final Set<String> KEYS =
      Set.of(
          TICKET,
          RUN,
          TrainCartsTimetableDutyStore.TAG_DUTY,
          TrainSpawnTagInitializer.TAG_TRAIN_UID,
          RouteProgressRegistry.TAG_ROUTE_ID,
          TrainSpawnTagInitializer.TAG_MATERIALIZED_ROLLBACK_PENDING,
          TrainConfigResolver.TAG_TRAIN_TYPE,
          TrainConfigResolver.TAG_TRAIN_CONFIG_SOURCE,
          TrainConfigResolver.TAG_TRAIN_ACCEL_BPS2,
          TrainConfigResolver.TAG_TRAIN_DECEL_BPS2,
          TrainConfigResolver.TAG_EXTRA_ACCEL,
          TrainConfigResolver.TAG_EXTRA_DECEL,
          TrainConfigResolver.TAG_TRAIN_MAX_BPS);
  private static final String UPDATED = RouteProgressRegistry.TAG_ROUTE_UPDATED_AT + "=";

  private final TrainCartsRuntimeHandle handle;
  private final List<UUID> cars;
  private final double[] paddings;
  private boolean geometryChanged;
  private Binding binding;
  private Set<String> tags = Set.of();
  private Map<String, String> evidence = Map.of();
  private ConfigManager.ConfigView settings;
  private TrainConfig motion;
  private MovementPlanSnapshot sampledPlan;
  private RouteProgressEntry sampledProgress;
  private Instant sampledAt;
  private long maxPlanAgeMillis;

  /** 只保留本轮只读引用，完成异步计算和查看时核对同一份进度与计划。 */
  void sampled(
      RouteProgressEntry entry, MovementPlanSnapshot movement, Instant now, long maxAgeMillis) {
    sampledProgress = entry;
    sampledPlan = movement;
    sampledAt = now;
    maxPlanAgeMillis = maxAgeMillis;
  }

  /** 只复用上次已经逐边核对的不可变拓扑。每拍仍须重读进度、实际轨道、车体和令牌。 */
  boolean verifiedPath(MovementPlanSnapshot movement) {
    return sampledPlan != null && sampledPlan.expandedPathPlan() == movement.expandedPathPlan();
  }

  boolean current(
      MinecartGroup group,
      World world,
      TrainObservations.Plans plans,
      Function<String, Optional<RouteProgressEntry>> progress,
      Instant now,
      TrainObservations.Budget budget) {
    if (binding == null
        || sampledPlan == null
        || sampledProgress == null
        || group.isUnloaded()
        || group.size() != cars.size()
        || group.getWorld() != world) {
      return false;
    }
    var head = TrainObservations.existingCart(group.get(0));
    var properties = head.getTrainProperties();
    for (int i = 0; i < cars.size(); i++) {
      budget.check();
      var member = group.get(i);
      if (!cars.get(i).equals(id(member, group, world))) {
        return false;
      }
      var cart = i == 0 ? head : TrainObservations.existingCart(member);
      if (cart.getTrainProperties() != properties
          || Double.compare(paddings[i], padding(cart)) != 0) {
        sampledPlan = null;
        geometryChanged = true;
        return false;
      }
    }
    String name = binding.name();
    if (properties.getHolder() != group
        || !name.equals(properties.getTrainName())
        || now.isBefore(sampledAt)) {
      binding = null;
      return false;
    }
    try {
      if (!evidence.equals(snapshot(properties.getTags()))) {
        binding = null;
        return false;
      }
    } catch (IllegalArgumentException invalid) {
      binding = null;
      return false;
    }
    return progress.apply(name).filter(sampledProgress::equals).isPresent()
        && plans
            .peek(name, binding.earliest(now.minusMillis(maxPlanAgeMillis)), now)
            .filter(plan -> plan == sampledPlan)
            .isPresent();
  }

  /** 记录本次实际参与头尾投影的每节车端部余量。只在主线程保留定长数组，不向后台传递模型。 */
  double recordPadding(int index, CartProperties cart) {
    double value = padding(cart);
    if (paddings[index] > 0 && Double.compare(paddings[index], value) != 0) {
      geometryChanged = true;
    }
    paddings[index] = value;
    return value;
  }

  /** 任何一节车发生尺寸变化都需要两帧新基线，即使头尾总跨度恰巧没有变。 */
  boolean consumeGeometryChange() {
    boolean result = geometryChanged;
    geometryChanged = false;
    return result;
  }

  static double padding(CartProperties cart) {
    var model = cart.getModel();
    if (model == null) {
      throw new IllegalArgumentException("handover length");
    }
    return SectionIndex.padding(model.getCartLength());
  }

  /** 进度时间戳由调度层频繁刷新，进度本身另用登记表复核。跳过它能避免为每次刷新重建全部标签。 */
  private boolean unchanged(Collection<String> current) {
    int count = 0;
    for (String tag : current) {
      if (!tag.startsWith(UPDATED)) {
        if (!tags.contains(tag)) {
          return false;
        }
        count++;
      }
    }
    return count == tags.size();
  }

  private void remember(Collection<String> current) {
    var copy = new java.util.HashSet<>(current);
    copy.removeIf(tag -> tag.startsWith(UPDATED));
    tags = copy;
  }

  /** TC 合并全编组的标签后只读一次。原始集合未变时直接复用，时间戳等无关变化不重算动力学。 */
  private Map<String, String> snapshot(Collection<String> current) {
    if (current == null) {
      throw new IllegalArgumentException("identity");
    }
    if (unchanged(current)) {
      return evidence;
    }
    Map<String, String> values = new HashMap<>();
    for (String tag : current) {
      int split = tag.indexOf('=');
      String key = (split < 0 ? tag : tag.substring(0, split)).trim().toUpperCase(Locale.ROOT);
      if (!KEYS.contains(key)) {
        continue;
      }
      String value = split < 0 ? "" : tag.substring(split + 1).trim();
      if (value.isEmpty()
          || values.put(key, value) != null
          || key.equals(TrainSpawnTagInitializer.TAG_MATERIALIZED_ROLLBACK_PENDING)) {
        throw new IllegalArgumentException("identity " + key);
      }
    }
    if (evidence.equals(values)) {
      remember(current);
      return evidence;
    }
    return Map.copyOf(values);
  }

  /** 新身份必须等到下一份本地计划。即使同名同交路，旧班次发布在先的计划也不能复用。 */
  record Binding(
      String name, UUID route, ShadowFrame.Service service, Optional<DutyKey> duty, Instant since) {
    static Binding bind(
        Optional<Binding> old, String name, UUID route, ShadowFrame.Service service, Instant now) {
      if (old.isPresent()) {
        var last = old.get();
        if (last.name.equals(name) && last.route.equals(route) && last.service.equals(service)) {
          return last;
        }
      }
      var duty =
          service
              .duty()
              .map(
                  raw ->
                      DutyKey.fromRecoveryToken(raw)
                          .orElseThrow(() -> new IllegalArgumentException("identity duty")));
      return new Binding(name, route, service, duty, now.plusNanos(1));
    }

    Instant earliest(Instant cutoff) {
      return since.isAfter(cutoff) ? since : cutoff;
    }
  }

  ObservedConsist(MinecartGroup group, World world, TrainObservations.Budget budget) {
    var ids = new ArrayList<UUID>(group.size());
    for (int i = 0; i < group.size(); i++) {
      budget.check();
      ids.add(id(group.get(i), group, world));
    }
    if (ids.isEmpty()) {
      throw new IllegalStateException("handover empty");
    }
    handle = new TrainCartsRuntimeHandle(group);
    cars = List.copyOf(ids);
    paddings = new double[cars.size()];
  }

  /** 编组按实体引用登记，采样、试制动和续权共用同一实时句柄。速度与驾驶权仍按次读取。 */
  TrainCartsRuntimeHandle handle() {
    return handle;
  }

  private static UUID id(MinecartMember<?> member, MinecartGroup group, World world) {
    if (member == null
        || member.isUnloaded()
        || !member.hasInitializedGroup()
        || member.getGroup() != group
        || member.getEntity() == null
        || member.getEntity().getWorld() != world) {
      throw new IllegalStateException("handover entity");
    }
    return member.getEntity().getUniqueId();
  }

  /** 降级只对原实体制动。同名换车、拆编和卸载不能通过上一帧的句柄。 */
  boolean matches(MinecartGroup group, World world, ShadowFrame.Train train) {
    if (binding == null
        || geometryChanged
        || group.isUnloaded()
        || group.getWorld() != world
        || group.size() != cars.size()
        || !binding.service().equals(train.service())
        || !binding.route().equals(train.route())
        || !cars.equals(train.cars())
        || !unchanged(handle.properties().getTags())) {
      return false;
    }
    for (int i = 0; i < cars.size(); i++) {
      var member = group.get(i);
      if (!cars.get(i).equals(id(member, group, world))
          || Double.compare(paddings[i], padding(TrainObservations.existingCart(member))) != 0) {
        return false;
      }
    }
    return true;
  }

  List<UUID> cars() {
    return cars;
  }

  TrainConfig motion() {
    return motion;
  }

  /** 仅标签或配置变化时重新解析。保留完整任务标记，包括时刻表、运营日和车次。 */
  Binding bind(
      TrainProperties properties,
      RouteProgressEntry entry,
      ConfigManager.ConfigView config,
      Instant now) {
    var old = binding;
    binding = null;
    sampledProgress = null;
    var current = properties.getTags();
    var values = snapshot(current);
    String name = properties.getTrainName();
    if (old != null
        && settings == config
        && evidence == values
        && old.route().equals(entry.routeUuid())
        && old.name().equals(name)) {
      binding = old;
      return old;
    }
    sampledPlan = null;
    var service =
        new ShadowFrame.Service(
            Optional.ofNullable(values.get(TICKET)),
            Optional.ofNullable(values.get(TrainCartsTimetableDutyStore.TAG_DUTY)),
            Optional.ofNullable(values.get(TrainSpawnTagInitializer.TAG_TRAIN_UID)),
            Optional.ofNullable(values.get(RUN)));
    if (service.identity().isEmpty()
        || entry.routeUuid() == null
        || !entry
            .routeUuid()
            .toString()
            .equalsIgnoreCase(values.get(RouteProgressRegistry.TAG_ROUTE_ID))) {
      throw new IllegalArgumentException("identity");
    }
    motion = CONFIGS.resolveSnapshot(values, config);
    remember(current);
    evidence = values;
    settings = config;
    binding = Binding.bind(Optional.ofNullable(old), name, entry.routeUuid(), service, now);
    return binding;
  }

  /** 重新核对编组成员。只在轮轴消失时检查车体与选区的空间下界，正常跟驰不做空间遍历。 */
  boolean check(
      MinecartGroup group,
      World world,
      SectionIndex index,
      boolean leaving,
      TrainObservations.Budget budget) {
    if (group.isUnloaded() || group.size() != cars.size() || group.getWorld() != world) {
      throw new IllegalStateException("handover consist");
    }
    if (leaving) {
      binding = null;
    }
    boolean clear = true;
    for (int i = 0; i < cars.size(); i++) {
      budget.check();
      var member = group.get(i);
      if (!cars.get(i).equals(id(member, group, world))) {
        throw new IllegalStateException("handover consist");
      }
      if (!leaving || !clear) {
        continue;
      }
      var rail = member.getRailTracker().getRail();
      if (rail == null
          || rail.disconnected
          || rail.state == null
          || rail.state.railPiece() == null
          || rail.state.railPiece().isNone()) {
        return false;
      }
      var block = rail.state.railBlock();
      if (block == null
          || block.getWorld() != world
          || !world.isChunkLoaded(block.getX() >> 4, block.getZ() >> 4)) {
        return false;
      }
      var center = rail.state.positionLocation();
      var cart = TrainObservations.existingCart(member);
      double padding = padding(cart);
      clear = center.getWorld() == world && index.clearOfBody(center, padding, budget);
    }
    return clear;
  }
}
