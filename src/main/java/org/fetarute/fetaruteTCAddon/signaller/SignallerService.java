package org.fetarute.fetaruteTCAddon.signaller;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.fetarute.fetaruteTCAddon.company.model.ControlZoneMember;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPathFinder;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointKind;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RouteProgressRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SignallerGate;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SignallerPlatformDesk;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SignallerTrainDesk;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ClaimRole;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyClaim;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ResourceKind;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.TrainNameNormalizer;
import org.fetarute.fetaruteTCAddon.display.pids.yard.YardArea;
import org.fetarute.fetaruteTCAddon.drive.crew.CallReason;
import org.fetarute.fetaruteTCAddon.drive.crew.CallResult;
import org.fetarute.fetaruteTCAddon.drive.crew.CallerRole;
import org.fetarute.fetaruteTCAddon.drive.crew.CrewDuty;
import org.fetarute.fetaruteTCAddon.drive.crew.SignallerLink;
import org.fetarute.fetaruteTCAddon.drive.crew.SignallerScore;
import org.fetarute.fetaruteTCAddon.drive.crew.SignallerShift;
import org.fetarute.fetaruteTCAddon.signaller.console.ConsoleTarget;
import org.fetarute.fetaruteTCAddon.signaller.console.SignalboxConsole;
import org.fetarute.fetaruteTCAddon.signaller.console.SignalboxState;

/**
 * 车站信号员：控制区（信号楼）的值守、进路许可闸、扣车、改停股道与驾驶员呼叫。
 *
 * <ul>
 *   <li><b>闸</b>（{@link SignallerGate}）：控制区为人工模式时，要进入控制区的车先要有许可；没有许可的停在入口外等，不进控制区资源的排队。
 *       已在区内（持有控制区资源）的车一律放行。等满 {@code auto-route-seconds} 由系统代排；设了自动通过的进路来车即放。
 *   <li><b>许可</b>：排列中 → 车拿到控制区资源后锁闭（不能取消）→ 车不再占用控制区后作废。只在内存，重启与重载一律回到自动。
 *   <li><b>值守</b>：有权限的玩家右键控制台、确认后上岗，控制区转为人工；离控制台超过范围、过了宽限期，或下线、死亡、换游戏模式即下岗，
 *       控制区回到自动（“退回自动”而不是“全部停住”：内核本身是安全的）。
 *   <li><b>控制台</b>（{@link SignalboxConsole}）：站台屏按控制区取一帧数据，点击交回来。
 *   <li><b>呼叫</b>（{@link SignallerLink}）：驾驶员或车掌呼叫所在控制区的信号员，信号员在控制台上选一条固定回复。
 * </ul>
 *
 * <p>只在服务器主线程调用。
 */
public final class SignallerService implements SignallerGate, SignalboxConsole, SignallerLink {

  /** 当信号员的权限节点。 */
  public static final String PERMISSION = "fetarute.signal.signaller";

  /** 取消车次的权限（{@link #PERMISSION} 的子节点，默认随之授予）。 */
  public static final String CANCEL_PERMISSION = "fetarute.signal.cancel";

  /** 被闸拦下后多久不再来问闸，就当它已经不在入口等了。要比内核重评一列停着的车的间隔长得多：在这之内重新来问，沿用原来的开始时刻，代排计时不清零。 */
  static final Duration WAITING_STALE = Duration.ofSeconds(60);

  /** 排列中的许可留多久：车改道不来了、车库出车一直没出时作废；要盖过车库出车的重试间隔。 */
  static final Duration PENDING_PERMIT_TTL = Duration.ofMinutes(5);

  /** 巡检代排只给最近这么久内还来问过闸的车：更久没来问的多半被内核自己拦着。 */
  static final Duration AUTO_ROUTE_FRESH = Duration.ofSeconds(6);

  /** 点了控制台之后多久内确认上岗有效。 */
  static final Duration REQUEST_TTL = Duration.ofSeconds(60);

  /** 同一玩家两次上岗提示（或“已有人值守”）的最短间隔。 */
  static final Duration PROMPT_INTERVAL = Duration.ofSeconds(3);

  /** 同一列车两次呼叫的最短间隔。 */
  static final Duration CALL_COOLDOWN = Duration.ofSeconds(5);

  /** 等满代排时限、却好一阵没来问闸的车，巡检至多隔这么久唤醒一次。 */
  static final Duration WAKE_INTERVAL = Duration.ofSeconds(10);

  /** 按过一次“取消车次”后，至少隔这么久再按一下才算确认。 */
  static final Duration TOGGLE_REPEAT = Duration.ofMillis(500);

  /**
   * 紧跟上一次点击这么久内的点击算按住右键的连发，一律不算：客户端按住时每 4 tick（0.2 秒）重发一次交互，留出卡顿的余量。
   * 连发不断时一直顺延，所以按住一个键只算一下；翻页后的连发落到新页同一位置的按钮上也不算。
   */
  static final Duration HELD_REPEAT = Duration.ofMillis(350);

  /** 按过一次“取消车次”后，多久之内再按一下才算确认。 */
  static final Duration CANCEL_CONFIRM = Duration.ofSeconds(5);

  /** 回了“进路正在排列”之后，多久之内要亲手把进路排出去：没排出去补记一次答错（对真人食言，会误导驾驶员）。 */
  static final Duration PROMISE = Duration.ofSeconds(20);

  /** 车上有人时，插播停运后等多久再删车（给乘客自己下车的时间）。 */
  static final Duration CANCEL_COUNTDOWN = Duration.ofSeconds(5);

  /** 选中的车跟这座楼没关系了（出了区、不在列车表里）这么久后清掉选择。 */
  static final Duration SELECTION_GRACE = Duration.ofSeconds(5);

  /** 连续这么多列车由系统代排、其间信号员没有任何操作，控制区转为自动（值守不变，可再转回人工）。 */
  static final int IDLE_AUTO_ROUTES = 3;

  private final SignallerWorld world;
  private final Supplier<SignallerConfig> config;
  private final Supplier<Instant> clock;
  private final LongSupplier ticks;
  private final SignallerMessenger messenger;
  private final Consumer<String> debug;

  /** 值守中的模拟事件。 */
  private final SignallerEvents events = new SignallerEvents(this);

  /** 中心工位分出去的临时小区。 */
  private final TransientZones transients = new TransientZones();

  /**
   * 模拟事件的随机数。用 {@code java.base} 里的 {@link java.util.SplittableRandom}：{@code
   * RandomGenerator.getDefault()} 的算法在 {@code jdk.random} 模块里、要经服务查找，服务器的插件类加载器下找不到。
   */
  private java.util.random.RandomGenerator random = new java.util.SplittableRandom();

  private final RailGraphPathFinder finder = new RailGraphPathFinder();

  private final Map<String, SignalBox> boxes = new LinkedHashMap<>();

  /** 本拍算过的各信号楼实际管的那一片（见 {@link #owned}），按信号楼身份存。 */
  private final Map<SignalBox, ZoneMap> owned = new IdentityHashMap<>();

  private long ownedTick = Long.MIN_VALUE;
  private final Map<UUID, DutyRequest> requests = new HashMap<>();
  private final Map<UUID, Instant> prompted = new HashMap<>();

  private volatile SignallerShift.Settlement settlement = SignallerShift.Settlement.NONE;
  private volatile DutyEvents dutyEvents = DutyEvents.NONE;
  private volatile SignallerExaminer examiner = SignallerExaminer.NONE;

  /** 各信号楼的概况，每秒巡检与每次操作之后发布一次，任意线程可读（公开 API 用）。 */
  private volatile List<BoxStatus> published = List.of();

  /** 自上次发布以来有楼的状态变了。 */
  private boolean dirty = true;

  private volatile Function<UUID, Optional<CrewDuty.Role>> crewBusy = player -> Optional.empty();

  private int manualBoxes;
  private long holdingsTick = Long.MIN_VALUE;
  private Map<String, Map<String, Presence>> holdings = Map.of();
  private final Map<String, CachedState> states = new HashMap<>();

  SignallerService(
      SignallerWorld world,
      Supplier<SignallerConfig> config,
      Supplier<Instant> clock,
      LongSupplier ticks,
      SignallerMessenger messenger,
      Consumer<String> debug) {
    this.world = Objects.requireNonNull(world, "world");
    this.config = Objects.requireNonNull(config, "config");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.ticks = Objects.requireNonNull(ticks, "ticks");
    this.messenger = Objects.requireNonNull(messenger, "messenger");
    this.debug = debug == null ? message -> {} : debug;
  }

  /** 接上班次结算（驾驶模块）；{@code null} 表示不结算。 */
  public void setSettlement(SignallerShift.Settlement next) {
    this.settlement = next == null ? SignallerShift.Settlement.NONE : next;
  }

  /** 接上上岗与下岗的通知；{@code null} 表示不通知。 */
  public void setDutyEvents(DutyEvents next) {
    this.dutyEvents = next == null ? DutyEvents.NONE : next;
  }

  /** 接上信号员考法的考官（操作许可证）；{@code null} 表示没有考官。 */
  public void setExaminer(SignallerExaminer next) {
    this.examiner = next == null ? SignallerExaminer.NONE : next;
  }

  /** 这名信号员正在考试或练习；问不出来时按“是”处理（宁可不让取消车次）。 */
  boolean examining(UUID player) {
    try {
      return examiner.examining(player);
    } catch (RuntimeException ex) {
      debug.accept("SIGNALLER_EXAMINER_FAILED player=" + player + " error=" + ex);
      return true;
    }
  }

  /** 这名信号员正在考试（练习不算）；问不出来时按“是”处理。 */
  boolean examOnly(UUID player) {
    try {
      return examiner.examining(player) && !examiner.practicing(player);
    } catch (RuntimeException ex) {
      debug.accept("SIGNALLER_EXAMINER_FAILED player=" + player + " error=" + ex);
      return true;
    }
  }

  /** 把值守中的一件事告诉考官；没人值守时不告诉。 */
  void examine(SignalBox box, SignallerExaminer.Event event) {
    SignalBox.Duty duty = box.duty;
    if (duty == null) {
      return;
    }
    try {
      examiner.onEvent(duty.player, event);
    } catch (RuntimeException ex) {
      debug.accept(
          "SIGNALLER_EXAMINER_FAILED box=" + box.label() + " event=" + event + " error=" + ex);
    }
  }

  /** 控制台和管理员命令共用的列车操作入口。只在主线程使用，调用方负责权限与操作范围。 */
  public SignallerTrainDesk trainDesk() {
    return world.trains();
  }

  /** 信号员功能是否开着（{@code signaller.enabled}）。任意线程可调。 */
  public boolean enabled() {
    return config.get().enabled();
  }

  /** 上岗与下岗的通知（模块据此发出公开 API 事件）。在主线程调用，发出前已发布最新的概况；实现不得抛异常。 */
  public interface DutyEvents {

    /** 不通知。 */
    DutyEvents NONE =
        new DutyEvents() {
          @Override
          public void started(
              UUID player,
              String operator,
              String zone,
              String zoneName,
              String parentZone,
              boolean manual) {}

          @Override
          public void ended(SignallerShift shift, String zoneName) {}
        };

    /**
     * 上岗。
     *
     * @param parentZone 在中心工位上岗时所属大区的代码（{@code zone} 为临时代码）；普通控制区为空串
     * @param manual 控制区已转为人工（调度图未就绪时暂为自动）
     */
    void started(
        UUID player,
        String operator,
        String zone,
        String zoneName,
        String parentZone,
        boolean manual);

    /** 下岗（已结算）。 */
    void ended(SignallerShift shift, String zoneName);
  }

  /** 接上在岗登记的查询：玩家此刻是否在担任信号员以外的角色。 */
  public void setCrewBusy(Function<UUID, Optional<CrewDuty.Role>> next) {
    this.crewBusy = next == null ? player -> Optional.empty() : next;
  }

  // ─── 闸 ────────────────────────────────────────────────────────────────────

  @Override
  public Optional<Hold> admit(
      String trainName, Collection<OccupancyResource> requested, Instant now) {
    if (manualBoxes <= 0 || requested == null || requested.isEmpty()) {
      return Optional.empty();
    }
    String key = key(trainName);
    if (key.isEmpty()) {
      return Optional.empty();
    }
    Instant at = now == null ? clock.get() : now;
    for (SignalBox box : boxes.values()) {
      if (!box.manual()) {
        continue;
      }
      ZoneMap map = owned(box);
      if (map == null || !map.touches(requested) || box.permits.containsKey(key)) {
        continue;
      }
      if (presence(box, key).isPresent()) {
        // 已在区内：任何时候都不拦，免得停在道岔中间堵死咽喉
        continue;
      }
      SignalBox.Waiting waiting = box.waiting.get(key);
      if (waiting == null || stale(waiting, at)) {
        Optional<SignalBox.Route> route = routeOf(box, map, trainName, requested);
        if (route.isPresent()
            && box.autoPasses.contains(route.get())
            && !approachLocked(box, route, at)) {
          // 正在这列车自己的信号周期里：放行即可，不再另行唤醒
          record(box, trainName, SignalBox.Source.AUTO_PASS, at, Optional.empty(), route);
          debug.accept("SIGNALLER_AUTO_PASS box=" + box.label() + " train=" + trainName);
          continue;
        }
        waiting = new SignalBox.Waiting(trainName, at, route);
        box.waiting.put(key, waiting);
        invalidate(box);
        if (box.duty != null) {
          try {
            messenger.cue(
                box.duty.player,
                SignallerMessenger.Cue.WAITING,
                Map.of("zone", zoneName(box), "train", world.info(trainName).label()));
          } catch (RuntimeException ex) {
            // 提示失败不能让闸放行
            debug.accept("SIGNALLER_CUE_FAILED box=" + box.label() + " error=" + ex);
          }
        }
        debug.accept("SIGNALLER_WAITING box=" + box.label() + " train=" + trainName);
      }
      waiting.lastSeen = at;
      if (waiting.route.isPresent()
          && box.autoPasses.contains(waiting.route.get())
          && !approachLocked(box, waiting.route, at)) {
        // 已在等的车走的进路后来设了自动通过（或刚解除接近锁闭）：放行
        record(
            box,
            trainName,
            SignalBox.Source.AUTO_PASS,
            at,
            Optional.of(waiting.since),
            waiting.route);
        continue;
      }
      Duration autoRoute = config.get().autoRoute();
      if (!autoRoute.isZero()
          && !at.isBefore(waiting.since.plus(autoRoute))
          && !approachLocked(box, waiting.route, at)) {
        record(
            box,
            trainName,
            releasedFromLock(box, waiting) ? SignalBox.Source.RELEASED : SignalBox.Source.TIMEOUT,
            at,
            Optional.of(waiting.since),
            waiting.route);
        debug.accept("SIGNALLER_AUTO_ROUTED box=" + box.label() + " train=" + trainName);
        continue;
      }
      return Optional.of(new Hold(box.label(), waiting.since));
    }
    return Optional.empty();
  }

  @Override
  public boolean active() {
    return manualBoxes > 0;
  }

  @Override
  public boolean waiting(String trainName) {
    if (manualBoxes <= 0) {
      return false;
    }
    String key = key(trainName);
    Instant now = clock.get();
    for (SignalBox box : boxes.values()) {
      SignalBox.Waiting waiting = box.manual() ? box.waiting.get(key) : null;
      if (waiting != null && !stale(waiting, now) && !box.permits.containsKey(key)) {
        return true;
      }
    }
    return false;
  }

  @Override
  public boolean renamed(String from, String to) {
    String oldKey = key(from);
    String newKey = key(to);
    if (oldKey.isEmpty() || newKey.isEmpty() || oldKey.equals(newKey)) {
      return false;
    }
    boolean moved = false;
    // 调度传来的可能是规范化后的小写键：显示名尽量取进度表里的原名
    String display = to;
    for (RouteProgressRegistry.RouteProgressEntry entry : world.progress().values()) {
      if (newKey.equals(key(entry.trainName()))) {
        display = entry.trainName();
        break;
      }
    }
    for (SignalBox box : boxes.values()) {
      SignalBox.Permit permit = box.permits.remove(oldKey);
      if (permit != null) {
        permit.trainName = display;
        box.permits.put(newKey, permit);
        moved = true;
      }
      SignalBox.Waiting waiting = box.waiting.remove(oldKey);
      if (waiting != null) {
        waiting.trainName = display;
        box.waiting.put(newKey, waiting);
        moved = true;
      }
      SignalBox.Hold hold = box.holds.remove(oldKey);
      if (hold != null) {
        box.holds.put(newKey, new SignalBox.Hold(display, hold.since()));
        moved = true;
      }
      SignalBox.PendingCancel pending = box.cancelling.remove(oldKey);
      if (pending != null) {
        box.cancelling.put(newKey, new SignalBox.PendingCancel(display, pending.due()));
        moved = true;
      }
      if (box.cancelArm != null && oldKey.equals(box.cancelArm.train())) {
        box.cancelArm = new SignalBox.CancelArm(box.cancelArm.player(), newKey, box.cancelArm.at());
      }
      SignalBox.Promise promise = box.promises.remove(oldKey);
      if (promise != null) {
        box.promises.put(
            newKey, new SignalBox.Promise(promise.call().renamed(display), promise.due()));
        moved = true;
      }
      if (box.platformChoices.remove(oldKey)) {
        box.platformChoices.add(newKey);
      }
      if (oldKey.equals(box.selected)) {
        box.selected = newKey;
      }
      List<SignalBox.Call> calls = new ArrayList<>(box.calls);
      box.calls.clear();
      for (SignalBox.Call call : calls) {
        box.calls.add(oldKey.equals(key(call.trainName())) ? call.renamed(display) : call);
      }
      if (box.approaching.remove(oldKey)) {
        box.approaching.add(newKey);
      }
      for (SignalBox.Pair pair : box.pairs) {
        if (oldKey.equals(pair.first)) {
          pair.first = newKey;
        }
        if (oldKey.equals(pair.second)) {
          pair.second = newKey;
        }
      }
      invalidate(box);
    }
    return moved;
  }

  @Override
  public void forget(String trainName) {
    String key = key(trainName);
    if (key.isEmpty()) {
      return;
    }
    for (SignalBox box : boxes.values()) {
      boolean changed = box.permits.remove(key) != null;
      changed |= box.waiting.remove(key) != null;
      changed |= box.holds.remove(key) != null;
      changed |= box.cancelling.remove(key) != null;
      if (box.cancelArm != null && key.equals(box.cancelArm.train())) {
        box.cancelArm = null;
      }
      box.promises.remove(key);
      box.platformChoices.remove(key);
      box.approaching.remove(key);
      box.pairs.removeIf(pair -> pair.first.equals(key) || pair.second.equals(key));
      boolean drill =
          box.calls.stream().anyMatch(call -> call.drill() && key.equals(key(call.trainName())));
      SignalBox.Call head = box.calls.peekFirst();
      if (box.calls.removeIf(call -> key.equals(key(call.trainName())))) {
        box.restartSimHead(head, clock.get());
        if (drill) {
          examine(box, SignallerExaminer.Event.DRILL_CANCELLED);
        }
        // 回复面板对着的呼叫可能就是这一个：退回按钮，免得回复落到下一名驾驶员头上
        box.replying = false;
        changed = true;
      }
      if (key.equals(box.selected)) {
        box.selected = null;
        changed = true;
      }
      if (changed) {
        invalidate(box);
      }
    }
  }

  /**
   * 信号员扣车扣到几点（给出站门控）：扣着时为扣车开始加上限，放行后为空。
   *
   * @param trainName 列车名
   */
  public Optional<Instant> holdTarget(String trainName) {
    String key = key(trainName);
    if (key.isEmpty()) {
      return Optional.empty();
    }
    Duration max = Duration.ofSeconds(config.get().maxHoldSeconds());
    for (SignalBox box : boxes.values()) {
      SignalBox.Hold hold = box.duty == null ? null : box.holds.get(key);
      if (hold != null) {
        return Optional.of(hold.since().plus(max));
      }
    }
    return Optional.empty();
  }

  /**
   * 资源属不属于这片控制区（被拦时调度撤掉这列车在区内资源上的旧排队项）。控制区资源还没推出来时一律不算。
   *
   * @param box 控制区（{@code 运营商:控制区代码}，即 {@link Hold#box()}）
   * @param resource 占用资源
   */
  public boolean zoneContains(String box, OccupancyResource resource) {
    SignalBox found = box == null ? null : boxes.get(box.trim().toUpperCase(Locale.ROOT));
    ZoneMap map = found == null || found.map == null ? null : owned(found);
    return map != null && map.contains(resource);
  }

  /** 这个玩家此刻是否在值守某个控制区（在岗登记用）。 */
  public boolean onDuty(UUID player) {
    return dutyOf(player).isPresent();
  }

  // ─── 值守 ──────────────────────────────────────────────────────────────────

  /** 上岗的结果。 */
  public enum DutyStart {
    STARTED,
    DISABLED,
    NO_PERMISSION,
    NO_REQUEST,
    ZONE_NOT_FOUND,
    ALREADY_ON_DUTY,
    ZONE_TAKEN,
    BUSY_DRIVER,
    BUSY_GUARD,
    BUSY_INSPECTOR,
    /** 在工位上请求分一片，复核时大区已切不出来。 */
    NO_SPLIT
  }

  /**
   * 确认上岗：用这个玩家最近一次点的控制台（{@value #REQUEST_TTL_SECONDS} 秒内有效）。结果已告诉玩家。
   *
   * @param player 玩家
   * @param playerName 玩家名
   * @param permitted 是否有 {@link #PERMISSION}
   */
  public DutyStart startDuty(UUID player, String playerName, boolean permitted) {
    Instant now = clock.get();
    if (!config.get().enabled()) {
      return tell(player, DutyStart.DISABLED, Map.of());
    }
    if (!permitted) {
      return tell(player, DutyStart.NO_PERMISSION, Map.of());
    }
    Optional<SignalBox> current = dutyOf(player);
    if (current.isPresent()) {
      return tell(player, DutyStart.ALREADY_ON_DUTY, Map.of("zone", zoneName(current.get())));
    }
    DutyRequest request = requests.get(player);
    if (request == null || now.isAfter(request.at().plus(REQUEST_TTL))) {
      requests.remove(player);
      return tell(player, DutyStart.NO_REQUEST, Map.of());
    }
    SignalBox box = boxes.get(request.box());
    if (box == null || zoneOf(box.operator, box.zone).isEmpty()) {
      requests.remove(player);
      return tell(player, DutyStart.ZONE_NOT_FOUND, Map.of());
    }
    boolean split =
        request.split()
            && config.get().workstations().enabled()
            && box.duty != null
            && !box.duty.player.equals(player);
    if (box.duty != null && !split) {
      return tell(
          player,
          DutyStart.ZONE_TAKEN,
          Map.of("zone", zoneName(box), "signaller", box.duty.playerName));
    }
    Optional<CrewDuty.Role> busy = Optional.empty();
    try {
      busy = crewBusy.apply(player);
    } catch (RuntimeException ex) {
      debug.accept("SIGNALLER_CREW_CHECK_FAILED player=" + player + " error=" + ex);
    }
    if (busy.filter(role -> role == CrewDuty.Role.DRIVER).isPresent()) {
      return tell(player, DutyStart.BUSY_DRIVER, Map.of());
    }
    if (busy.filter(role -> role == CrewDuty.Role.GUARD).isPresent()) {
      return tell(player, DutyStart.BUSY_GUARD, Map.of());
    }
    if (busy.filter(role -> role == CrewDuty.Role.INSPECTOR).isPresent()) {
      return tell(player, DutyStart.BUSY_INSPECTOR, Map.of());
    }
    Optional<Split> assigned = Optional.empty();
    String assignedFrom = "";
    SignalBox handFrom = null;
    if (split) {
      // 两人先后点了同一块空工位：先确认的坐下，后确认的不再另切一片
      Optional<SignalBox> seated =
          request.screen() == null ? Optional.empty() : workstationHolder(request.screen());
      if (seated.isPresent()) {
        requests.remove(player);
        return tell(
            player,
            DutyStart.ZONE_TAKEN,
            Map.of("zone", zoneName(seated.get()), "signaller", seated.get().duty.playerName));
      }
      // 在工位上分一片：按此刻的情况重算（大区持有人、成员、别的工位都可能变了）
      assigned = examining(box.duty.player) || examining(player) ? Optional.empty() : split(box);
      Optional<SignallerWorld.Zone> parent = zoneOf(box.operator, box.zone);
      if (assigned.isEmpty() || parent.isEmpty()) {
        requests.remove(player);
        return tell(player, DutyStart.NO_SPLIT, Map.of("zone", zoneName(box)));
      }
      assignedFrom = zoneName(box);
      handFrom = box;
      // 切出来的恰好是管理员划好的小区：就在那个小区上岗，免得两片一模一样的区各有人把门
      Optional<SignallerWorld.Zone> same = sameZone(parent.get(), assigned.get().members());
      if (same.isPresent() && box(same.get()).duty == null) {
        box = box(same.get());
      } else {
        TransientZones.Entry entry =
            transients.add(
                parent.get(), assigned.get().members(), seq -> workstationName(parent.get(), seq));
        box = box(entry.zone());
      }
    }
    requests.remove(player);
    box.duty = new SignalBox.Duty(player, playerName, now, request.console());
    box.duty.screen = request.screen();
    box.resetToAuto();
    ownershipChanged();
    if (handFrom != null) {
      handOver(handFrom, box);
    }
    ZoneMap map = map(box);
    if (map != null) {
      setMode(box, SignalboxState.Mode.MANUAL);
    }
    invalidate(box);
    debug.accept("SIGNALLER_ON_DUTY box=" + box.label() + " player=" + playerName);
    messenger.send(
        player,
        map != null ? "signaller.duty.started" : "signaller.duty.started-auto",
        Map.of(
            "zone",
            zoneName(box),
            "range",
            String.valueOf(config.get().consoleRangeBlocks()),
            "grace",
            String.valueOf(config.get().graceSeconds())));
    publish();
    try {
      dutyEvents.started(
          player, box.operator, box.zone, zoneName(box), parentZone(box), map != null);
    } catch (RuntimeException ex) {
      debug.accept("SIGNALLER_DUTY_EVENT_FAILED box=" + box.label() + " error=" + ex);
    }
    if (assigned.isPresent()) {
      List<String> boundaries = assigned.get().boundaries();
      messenger.send(
          player,
          boundaries.isEmpty()
              ? "signaller.workstation.assigned-detached"
              : "signaller.workstation.assigned",
          Map.of(
              "zone",
              zoneName(box),
              "stations",
              stationNames(box.operator, assigned.get().members()),
              "parent",
              assignedFrom,
              "boundary",
              String.join(messenger.text("signaller.workstation.separator"), boundaries)));
    }
    boolean stations =
        zoneOf(box.operator, box.zone).stream()
            .flatMap(zone -> zone.members().stream())
            .anyMatch(member -> member.kind() == ControlZoneMember.Kind.STATION);
    try {
      examiner.onDutyStarted(player, zoneName(box), map != null, stations);
    } catch (RuntimeException ex) {
      debug.accept("SIGNALLER_EXAMINER_FAILED box=" + box.label() + " error=" + ex);
    }
    return DutyStart.STARTED;
  }

  /** 每种上岗结果对应的提示键。 */
  private DutyStart tell(UUID player, DutyStart result, Map<String, String> values) {
    messenger.send(
        player,
        "signaller.duty.start." + result.name().toLowerCase(Locale.ROOT).replace('_', '-'),
        values);
    return result;
  }

  /**
   * 下岗：结算这一班，控制区回到自动。
   *
   * @param player 玩家
   * @param reason 原因
   * @return 这个玩家原本在值守时为 true
   */
  public boolean endDuty(UUID player, SignallerShift.EndReason reason) {
    Optional<SignalBox> box = dutyOf(player);
    box.ifPresent(found -> endDuty(found, reason));
    return box.isPresent();
  }

  /** 插件关闭或重载：所有值守结束。 */
  public void shutdown() {
    for (SignalBox box : List.copyOf(boxes.values())) {
      if (box.duty != null) {
        endDuty(box, SignallerShift.EndReason.SHUTDOWN);
      }
    }
    requests.clear();
  }

  private void endDuty(SignalBox box, SignallerShift.EndReason reason) {
    SignalBox.Duty duty = box.duty;
    if (duty == null) {
      return;
    }
    Instant now = clock.get();
    List<String> wake = new ArrayList<>();
    for (SignalBox.Waiting waiting : box.waiting.values()) {
      wake.add(waiting.trainName);
    }
    for (SignalBox.Hold hold : box.holds.values()) {
      wake.add(hold.trainName());
    }
    SignallerPlatformDesk desk = world.platforms();
    for (String train : box.platformChoices) {
      try {
        desk.forget(train);
      } catch (RuntimeException ex) {
        debug.accept("SIGNALLER_PLATFORM_FORGET_FAILED train=" + train + " error=" + ex);
      }
    }
    // 考官在下岗通知里了结考试：先问清这一班是不是考试、练习
    boolean examined = false;
    boolean practiced = false;
    try {
      examined = examiner.examining(duty.player);
      practiced = examined && examiner.practicing(duty.player);
    } catch (RuntimeException ex) {
      debug.accept("SIGNALLER_EXAMINER_FAILED box=" + box.label() + " error=" + ex);
    }
    // 已确认、还在倒计时的取消：下岗后扣车就没了，车会带着已被告知停运的乘客开走，所以就地办完（在结算这一班之前，没删成的不计）
    settleCancels(box, now, true);
    SignallerShift shift =
        new SignallerShift(
            duty.player,
            duty.playerName,
            box.operator,
            box.zone,
            duty.start,
            now,
            SignallerShift.Counts.builder()
                .trainsHandled(duty.trainsHandled)
                .routesSet(duty.routesSet)
                .autoRouted(duty.autoRouted)
                .autoPassed(duty.autoPassed)
                .preRouted(duty.preRouted)
                .holds(duty.holds)
                .callsAnswered(duty.callsAnswered)
                .callsMissed(duty.callsMissed)
                .callsWrong(duty.callsWrong)
                .keptTime(duty.keptTime)
                .lostTime(duty.lostTime)
                .conflictsGood(duty.conflictsGood)
                .conflictsBad(duty.conflictsBad)
                .tripsCancelled(duty.tripsCancelled)
                .skipsOrdered(duty.skipsOrdered)
                .simRight(duty.simRight)
                .simWrong(duty.simWrong)
                .simMissed(duty.simMissed)
                .build(),
            reason,
            examined,
            practiced,
            parentZone(box));
    List<SignalBox.Call> unanswered = new ArrayList<>(box.calls);
    box.duty = null;
    ownershipChanged();
    box.holds.clear();
    box.calls.clear();
    box.notice = null;
    setMode(box, SignalboxState.Mode.AUTO);
    box.resetToAuto();
    invalidate(box);
    debug.accept(
        "SIGNALLER_OFF_DUTY box="
            + box.label()
            + " player="
            + duty.playerName
            + " reason="
            + reason
            + " trains="
            + shift.trainsHandled());
    // 先结算：发消息出错不能让这一班漏结
    try {
      settlement.settle(shift);
    } catch (RuntimeException ex) {
      debug.accept("SIGNALLER_SETTLE_FAILED box=" + box.label() + " error=" + ex);
    }
    String zoneName = zoneName(box);
    try {
      messenger.send(
          duty.player,
          "signaller.duty.ended." + reason.name().toLowerCase(Locale.ROOT).replace('_', '-'),
          Map.of("zone", zoneName));
      // 还没回复的呼叫：告诉呼叫的乘务员信号楼没回复（下岗不算漏接）
      for (SignalBox.Call call : unanswered) {
        if (!call.drill()) {
          messenger.send(call.caller(), "signaller.call.unanswered", Map.of("zone", zoneName));
        }
      }
    } catch (RuntimeException ex) {
      debug.accept("SIGNALLER_OFF_DUTY_NOTIFY_FAILED box=" + box.label() + " error=" + ex);
    }
    publish();
    try {
      dutyEvents.ended(shift, zoneName);
    } catch (RuntimeException ex) {
      debug.accept("SIGNALLER_DUTY_EVENT_FAILED box=" + box.label() + " error=" + ex);
    }
    try {
      examiner.onDutyEnded(duty.player, reason);
    } catch (RuntimeException ex) {
      debug.accept("SIGNALLER_EXAMINER_FAILED box=" + box.label() + " error=" + ex);
    }
    if (TransientZones.isTransient(box.zone)) {
      // 临时小区的人下岗：这一片还给大区
      Optional<SignallerWorld.Zone> zone = transients.find(box.operator, box.zone);
      String parentName =
          transients
              .entry(box.operator, box.zone)
              .map(
                  entry ->
                      world
                          .zone(box.operator, entry.parent())
                          .map(SignallerWorld.Zone::name)
                          .orElse(entry.parent()))
              .orElse("");
      transients.remove(box.operator, box.zone);
      boxes.remove(boxKey(box.operator, box.zone));
      states.remove(boxKey(box.operator, box.zone));
      ownershipChanged();
      if (reason != SignallerShift.EndReason.REVOKED) {
        zone.ifPresent(
            found ->
                messenger.send(
                    duty.player,
                    "signaller.workstation.returned",
                    Map.of(
                        "stations",
                        stationNames(box.operator, found.members()),
                        "parent",
                        parentName)));
      }
    } else {
      // 大区的人先下岗：剩下的部分转自动，临时小区照常；告诉还在岗的工位
      for (TransientZones.Entry entry : transients.under(box.operator, box.zone)) {
        SignalBox sub = boxes.get(boxKey(entry.zone().operator(), entry.zone().code()));
        if (sub != null && sub.duty != null) {
          messenger.send(
              sub.duty.player, "signaller.workstation.parent-left", Map.of("zone", zoneName));
        }
      }
    }
    wake.forEach(this::reevaluate);
  }

  /** 玩家下线。 */
  public void playerQuit(UUID player) {
    requests.remove(player);
    prompted.remove(player);
    endDuty(player, SignallerShift.EndReason.QUIT);
  }

  /** 玩家死亡或换了游戏模式。 */
  public void playerIncapacitated(UUID player) {
    endDuty(player, SignallerShift.EndReason.INCAPACITATED);
  }

  /** 控制区被删除或改了代码：值守的人下岗，状态清掉。 */
  public void zoneRemoved(String operator, String zone) {
    SignalBox box = boxes.get(boxKey(operator, zone));
    if (box == null) {
      return;
    }
    if (box.duty != null) {
      endDuty(box, SignallerShift.EndReason.REVOKED);
    }
    boxes.remove(boxKey(operator, zone));
  }

  /**
   * 一座信号楼的概况（{@code /fta signal status}）。
   *
   * @param operator 运营商代码
   * @param zone 控制区代码
   * @param name 控制区名
   * @param mode 模式
   * @param signaller 值守者
   * @param waiting 在入口等许可的车数
   * @param permits 已给的许可数
   * @param holds 扣着的车数
   * @param signallerId 值守者
   * @param onDutySince 上岗时刻
   * @param waitingTrains 在入口等许可的车（列车名，按开始等的先后）
   * @param heldTrains 扣着的车（列车名）
   * @param parentZone 中心工位分出去的临时小区所属的大区；普通控制区为空
   */
  public record BoxStatus(
      String operator,
      String zone,
      String name,
      SignalboxState.Mode mode,
      Optional<String> signaller,
      int waiting,
      int permits,
      int holds,
      Optional<UUID> signallerId,
      Optional<Instant> onDutySince,
      List<String> waitingTrains,
      List<String> heldTrains,
      Optional<String> parentZone) {

    public BoxStatus {
      waitingTrains = List.copyOf(waitingTrains);
      heldTrains = List.copyOf(heldTrains);
      parentZone = parentZone == null ? Optional.empty() : parentZone;
    }

    /** 普通控制区。 */
    public BoxStatus(
        String operator,
        String zone,
        String name,
        SignalboxState.Mode mode,
        Optional<String> signaller,
        int waiting,
        int permits,
        int holds,
        Optional<UUID> signallerId,
        Optional<Instant> onDutySince,
        List<String> waitingTrains,
        List<String> heldTrains) {
      this(
          operator,
          zone,
          name,
          mode,
          signaller,
          waiting,
          permits,
          holds,
          signallerId,
          onDutySince,
          waitingTrains,
          heldTrains,
          Optional.empty());
    }
  }

  /** 各信号楼的概况：有控制台在显示、被点过或有人值守过的楼。模式按实际生效的算：调度图未就绪时闸对这片放行，算自动。 */
  public List<BoxStatus> status() {
    Instant now = clock.get();
    List<BoxStatus> out = new ArrayList<>();
    for (SignalBox box : boxes.values()) {
      List<String> waiting =
          box.waiting.values().stream()
              .filter(w -> !stale(w, now))
              .sorted(Comparator.comparing((SignalBox.Waiting w) -> w.since))
              .map(w -> w.trainName)
              .toList();
      out.add(
          new BoxStatus(
              box.operator,
              box.zone,
              zoneName(box),
              box.manual() && box.map != null
                  ? SignalboxState.Mode.MANUAL
                  : SignalboxState.Mode.AUTO,
              Optional.ofNullable(box.duty).map(duty -> duty.playerName),
              waiting.size(),
              box.permits.size(),
              box.holds.size(),
              Optional.ofNullable(box.duty).map(duty -> duty.player),
              Optional.ofNullable(box.duty).map(duty -> duty.start),
              waiting,
              box.holds.values().stream().map(SignalBox.Hold::trainName).toList(),
              Optional.of(parentZone(box)).filter(code -> !code.isEmpty())));
    }
    return out;
  }

  /** 最近发布的各信号楼概况（见 {@link #status}），任意线程可读，最多约一秒前。 */
  public List<BoxStatus> published() {
    return List.copyOf(published);
  }

  /** 有楼的状态变过就重新发布概况。 */
  private void publish() {
    if (!dirty) {
      return;
    }
    dirty = false;
    published = List.copyOf(status());
  }

  // ─── 每秒巡检 ──────────────────────────────────────────────────────────────

  /** 每秒一次：值守范围、许可锁闭与作废、代排、扣车上限、呼叫超时、临时提示。 */
  public void tick() {
    Instant now = clock.get();
    SignallerConfig settings = config.get();
    requests.values().removeIf(request -> now.isAfter(request.at().plus(REQUEST_TTL)));
    prompted.values().removeIf(at -> now.isAfter(at.plus(PROMPT_INTERVAL)));
    checkTransients();
    for (SignalBox box : List.copyOf(boxes.values())) {
      if (zoneOf(box.operator, box.zone).isEmpty()) {
        // 控制区没了（删控制区、删运营商或公司、改运营商代码）：值守的人下岗，楼撤掉
        zoneRemoved(box.operator, box.zone);
        continue;
      }
      settleCancels(box, now, false);
      if (box.duty != null && !checkDuty(box, settings, now)) {
        continue;
      }
      boolean changed = false;
      if (box.notice != null && !now.isBefore(box.notice.until())) {
        box.notice = null;
        changed = true;
      }
      changed |= tickPermits(box, now);
      changed |= tickWaiting(box, settings, now);
      changed |= tickHolds(box, settings, now);
      changed |= tickCalls(box, settings, now);
      changed |= tickPromises(box, now);
      changed |= tickSimulated(box, settings, now);
      changed |= tickSelection(box, now);
      changed |= tickIdle(box);
      box.approachLocks.values().removeIf(until -> now.isAfter(until.plus(LOCK_MEMORY)));
      try {
        tickApproach(box);
      } catch (RuntimeException ex) {
        debug.accept("SIGNALLER_APPROACH_FAILED box=" + box.label() + " error=" + ex);
      }
      if (changed) {
        invalidate(box);
      }
    }
    publish();
  }

  /** 取消车次记一笔日志：哪座楼、谁、哪列车。 */
  void logCancel(SignalBox box, String trainName) {
    debug.accept(
        "SIGNALLER_TRIP_CANCEL box="
            + box.label()
            + " player="
            + (box.duty == null ? "-" : box.duty.playerName)
            + " train="
            + trainName);
  }

  /**
   * 倒计时到了的取消：删车。车上还有人、车却已不在站台上（车被别处放走了）时作罢，不把人删在区间里。
   *
   * @param all 不等倒计时，全部当场办完（下岗时）
   */
  private void settleCancels(SignalBox box, Instant now, boolean all) {
    for (Map.Entry<String, SignalBox.PendingCancel> entry :
        List.copyOf(box.cancelling.entrySet())) {
      SignalBox.PendingCancel pending = entry.getValue();
      if (!all && now.isBefore(pending.due())) {
        continue;
      }
      box.cancelling.remove(entry.getKey());
      box.holds.remove(entry.getKey());
      SignallerTrainDesk desk = world.trains();
      SignallerTrainDesk.Scene scene = desk.scene(pending.trainName());
      if (scene.playersAboard() && !scene.atPlatform()) {
        // 确认时已记了一次取消：没删成就不算
        if (box.duty != null) {
          box.duty.tripsCancelled = Math.max(0, box.duty.tripsCancelled - 1);
        }
        notice(box, SignalboxState.NoticeKind.CANCEL_OCCUPIED, Optional.of(pending.trainName()));
        debug.accept("SIGNALLER_CANCEL_CALLED_OFF train=" + pending.trainName());
      } else {
        desk.cancel(pending.trainName());
      }
      invalidate(box);
    }
  }

  /** 有车开始接近（还没进区）时响一声、动作栏写出车次；一列车接近一次只提示一次。只在人工模式下提示，上岗时已在接近的车不提示。 */
  private void tickApproach(SignalBox box) {
    SignalBox.Duty duty = box.duty;
    ZoneMap map = box.manual() ? owned(box) : null;
    if (duty == null || map == null) {
      box.approaching.clear();
      if (duty != null) {
        // 转回人工时，那时已在接近的车不再一齐响
        duty.approachSeeded = false;
      }
      return;
    }
    Set<String> current = new HashSet<>();
    for (RouteProgressRegistry.RouteProgressEntry entry : world.progress().values()) {
      String key = key(entry.trainName());
      if (key.isEmpty()
          || entry.lastPassedGraphNode().filter(map::inside).isPresent()
          || presence(box, key).isPresent()
          || !approaching(map, entry)) {
        continue;
      }
      current.add(key);
      if (duty.approachSeeded && !box.approaching.contains(key)) {
        messenger.cue(
            duty.player,
            SignallerMessenger.Cue.APPROACHING,
            Map.of("zone", zoneName(box), "train", world.info(entry.trainName()).label()));
      }
    }
    box.approaching.retainAll(current);
    box.approaching.addAll(current);
    duty.approachSeeded = true;
  }

  /** 选中的车跟这座楼没关系了（出了区、不在列车表里）超过 {@link #SELECTION_GRACE} 就清掉选择：同名的车下一趟回来不会被自动选中。 */
  private boolean tickSelection(SignalBox box, Instant now) {
    if (box.selected == null) {
      box.selectedMissingSince = null;
      return false;
    }
    if (concerns(box, box.selected)) {
      box.selectedMissingSince = null;
      return false;
    }
    if (box.selectedMissingSince == null) {
      box.selectedMissingSince = now;
      return false;
    }
    if (now.isBefore(box.selectedMissingSince.plus(SELECTION_GRACE))) {
      return false;
    }
    box.selected = null;
    box.selectedMissingSince = null;
    return true;
  }

  /** 连续 {@value #IDLE_AUTO_ROUTES} 列车由系统代排、其间没有操作：信号员多半没在看，控制区转为自动（值守不变），不让每列车都等满代排时限。 */
  private boolean tickIdle(SignalBox box) {
    SignalBox.Duty duty = box.duty;
    if (duty == null || !box.manual() || duty.autoRoutedIdle < IDLE_AUTO_ROUTES) {
      return false;
    }
    int count = duty.autoRoutedIdle;
    duty.autoRoutedIdle = 0;
    toAuto(box);
    notice(box, SignalboxState.NoticeKind.IDLE_AUTO, Optional.empty());
    messenger.alert(
        duty.player,
        "signaller.duty.idle-auto",
        Map.of("zone", zoneName(box), "count", String.valueOf(count)));
    debug.accept("SIGNALLER_IDLE_AUTO box=" + box.label() + " player=" + duty.playerName);
    examine(box, SignallerExaminer.Event.IDLE_AUTO);
    return true;
  }

  /** 转为自动：在等的车放回内核去判，许可与等待清掉；自动通过留着（自动模式下闸不读它，转回人工照用），扣车与改停股道不变（只经出站门控）。 */
  void toAuto(SignalBox box) {
    List<String> wake = new ArrayList<>();
    for (SignalBox.Waiting waiting : box.waiting.values()) {
      wake.add(waiting.trainName);
    }
    setMode(box, SignalboxState.Mode.AUTO);
    box.permits.clear();
    box.waiting.clear();
    box.pairs.clear();
    invalidate(box);
    wake.forEach(this::reevaluate);
  }

  /** 值守还成立吗；不成立时下岗并返回 false。 */
  private boolean checkDuty(SignalBox box, SignallerConfig settings, Instant now) {
    SignalBox.Duty duty = box.duty;
    if (!settings.enabled()) {
      endDuty(box, SignallerShift.EndReason.SHUTDOWN);
      return false;
    }
    Optional<SignallerWorld.PlayerSpot> spot = world.player(duty.player);
    if (spot.isEmpty()) {
      endDuty(box, SignallerShift.EndReason.QUIT);
      return false;
    }
    if (!spot.get().fit()) {
      endDuty(box, SignallerShift.EndReason.INCAPACITATED);
      return false;
    }
    double range = settings.consoleRangeBlocks();
    boolean near =
        spot.get().world().equals(duty.console.world())
            && duty.console.distanceSquared(spot.get()) <= range * range;
    if (near) {
      if (duty.awaySince != null) {
        duty.awaySince = null;
        messenger.alert(duty.player, "signaller.duty.back", Map.of("zone", zoneName(box)));
      }
      return true;
    }
    if (duty.awaySince == null) {
      duty.awaySince = now;
      messenger.alert(
          duty.player,
          "signaller.duty.away",
          Map.of("zone", zoneName(box), "grace", String.valueOf(settings.graceSeconds())));
      return true;
    }
    if (!now.isBefore(duty.awaySince.plusSeconds(settings.graceSeconds()))) {
      endDuty(box, SignallerShift.EndReason.LEFT_CONSOLE);
      return false;
    }
    return true;
  }

  /** 许可：车拿到控制区资源即锁闭，按锁闭计经手与来源（同一列车往返两次算两次）；锁闭后车不再占用控制区即作废；给出后迟迟没有进区的（车改道、车库出车一直没出）到时作废。 */
  private boolean tickPermits(SignalBox box, Instant now) {
    if (box.permits.isEmpty()) {
      return false;
    }
    boolean changed = false;
    Iterator<Map.Entry<String, SignalBox.Permit>> it = box.permits.entrySet().iterator();
    while (it.hasNext()) {
      Map.Entry<String, SignalBox.Permit> entry = it.next();
      SignalBox.Permit permit = entry.getValue();
      boolean holding = presence(box, entry.getKey()).filter(Presence::moving).isPresent();
      if (permit.state == SignalBox.PermitState.PENDING) {
        if (holding) {
          permit.state = SignalBox.PermitState.LOCKED;
          countEntry(box, permit);
          changed = true;
        } else if (now.isAfter(permit.granted.plus(PENDING_PERMIT_TTL))) {
          it.remove();
          changed = true;
        }
      } else if (!holding) {
        settleExit(box, entry.getKey(), permit, now);
        it.remove();
        changed = true;
      }
    }
    return changed;
  }

  /** 交汇的两车多久没结算就作废（一车没有时刻表、改道没进区、一直停在区内）。 */
  static final Duration PAIR_TTL = Duration.ofMinutes(20);

  /**
   * 拿着许可驶入的车出区了：比一比进区与出区时的晚点（减去在区内被扣车的秒数），计正点放行（亲手排的）或在区内丢了时间，并结算它所在的交汇排序。查不到晚点（没有时刻表）、
   * 或其间没有新的到发记录（读数没更新）的车不计。
   */
  private void settleExit(SignalBox box, String key, SignalBox.Permit permit, Instant now) {
    SignalBox.Duty duty = box.duty;
    SignallerWorld.TrainInfo info = world.info(permit.trainName);
    OptionalLong exit = info.delaySeconds();
    // 其间没有新的到发记录（只经过道岔区、区内不停站）：读数没更新，比不出什么
    boolean fresh =
        permit.entryStamp.isPresent()
            && info.delayStamp().isPresent()
            && !permit.entryStamp.equals(info.delayStamp());
    if (duty == null
        || permit.entryDelay.isEmpty()
        || exit.isEmpty()
        || !fresh
        || permit.skipOrdered) {
      box.pairs.removeIf(pair -> pair.first.equals(key) || pair.second.equals(key));
      return;
    }
    long growth = exit.getAsLong() - permit.entryDelay.getAsLong() - permit.heldSeconds;
    if (SignallerScore.timeLost(growth)) {
      duty.lostTime++;
    } else if (permit.source == SignalBox.Source.SIGNALLER && SignallerScore.timeKept(growth)) {
      duty.keptTime++;
    }
    Iterator<SignalBox.Pair> pairs = box.pairs.iterator();
    while (pairs.hasNext()) {
      SignalBox.Pair pair = pairs.next();
      if (pair.first.equals(key)) {
        pair.firstGrowth = growth;
      } else if (pair.second.equals(key)) {
        pair.secondGrowth = growth;
      }
      if (pair.firstGrowth != null && pair.secondGrowth != null) {
        long total = pair.firstGrowth + pair.secondGrowth;
        if (total <= SignallerScore.PAIR_GOOD_SECONDS) {
          duty.conflictsGood++;
        } else if (total > SignallerScore.PAIR_BAD_SECONDS) {
          duty.conflictsBad++;
        }
        debug.accept(
            "SIGNALLER_PAIR box="
                + box.label()
                + " first="
                + pair.first
                + " second="
                + pair.second
                + " growth="
                + total);
        pairs.remove();
      } else if (now.isAfter(pair.since.plus(PAIR_TTL))) {
        pairs.remove();
      }
    }
  }

  /** 信号员给一列车排了进路，而另一个入口还有车在等、两车区内要走的路有交汇（共用道岔或股道）：记下这一对，两车都出区后按合计多出的晚点计交汇排序。同一入口排队的不算。 */
  void pairWithRival(
      SignalBox box, ZoneMap map, String trainName, Optional<SignalBox.Route> route, Instant now) {
    if (box.duty == null || map == null || route.isEmpty()) {
      return;
    }
    String key = key(trainName);
    Set<NodeId> mine = zoneNodes(map, trainName);
    if (mine.isEmpty()) {
      return;
    }
    EdgeId myEntry = EdgeId.undirected(route.get().entry().a(), route.get().entry().b());
    for (SignalBox.Waiting other : box.waiting.values()) {
      String otherKey = key(other.trainName);
      if (otherKey.equals(key)
          || stale(other, now)
          || box.permits.containsKey(otherKey)
          || other.route.isEmpty()) {
        continue;
      }
      EdgeId theirEntry =
          EdgeId.undirected(other.route.get().entry().a(), other.route.get().entry().b());
      boolean known =
          box.pairs.stream()
              .anyMatch(
                  pair ->
                      (pair.first.equals(key) && pair.second.equals(otherKey))
                          || (pair.first.equals(otherKey) && pair.second.equals(key)));
      if (theirEntry.equals(myEntry)
          || known
          || java.util.Collections.disjoint(mine, zoneNodes(map, other.trainName))) {
        continue;
      }
      box.pairs.add(new SignalBox.Pair(key, otherKey, now));
      debug.accept(
          "SIGNALLER_PAIR_OPEN box=" + box.label() + " first=" + key + " second=" + otherKey);
      return;
    }
  }

  /** 列车前方在区内要经过的节点。 */
  private Set<NodeId> zoneNodes(ZoneMap map, String trainName) {
    Set<NodeId> nodes = new HashSet<>();
    ahead(map, trainName)
        .ifPresent(
            ahead -> {
              for (EdgeId edge : ahead.zoneEdges()) {
                nodes.add(edge.a());
                nodes.add(edge.b());
              }
            });
    return nodes;
  }

  /** 一列车拿着许可驶入：计经手，并按许可来源计代排、自动通过与预排命中。 */
  private void countEntry(SignalBox box, SignalBox.Permit permit) {
    SignalBox.Duty duty = box.duty;
    if (duty == null) {
      return;
    }
    if (permit.source == SignalBox.Source.RELEASED) {
      // 接近锁闭解除后由系统放行：不算经手（不计奖励也不计代排）
      return;
    }
    duty.trainsHandled++;
    SignallerWorld.TrainInfo info = world.info(permit.trainName);
    permit.entryDelay = info.delaySeconds();
    permit.entryStamp = info.delayStamp();
    switch (permit.source) {
      case TIMEOUT -> {
        duty.autoRouted++;
        examine(box, SignallerExaminer.Event.ENTERED_AUTO_ROUTED);
      }
      case AUTO_PASS -> {
        duty.autoPassed++;
        examine(box, SignallerExaminer.Event.ENTERED_AUTO_PASSED);
      }
      case SIGNALLER -> {
        if (permit.waitingSince.isEmpty()) {
          duty.preRouted++;
        }
        examine(box, SignallerExaminer.Event.ENTERED_MANUAL);
      }
      case RELEASED -> {}
    }
  }

  /** 扣车结束（放行、到上限、车已不在站里）：把扣了的秒数记到这列车的许可上，比晚点时减掉。 */
  void creditHold(SignalBox box, String key, SignalBox.Hold hold, Instant now) {
    SignalBox.Permit permit = box.permits.get(key);
    if (permit != null) {
      permit.heldSeconds += Math.max(0L, Duration.between(hold.since(), now).getSeconds());
    }
  }

  /** 在入口等的车：不再来问闸的清掉；等满了代排（闸本身也会代排，这里兜住没人再问闸的情形）。 */
  private boolean tickWaiting(SignalBox box, SignallerConfig settings, Instant now) {
    if (box.waiting.isEmpty()) {
      return false;
    }
    boolean changed = false;
    Iterator<Map.Entry<String, SignalBox.Waiting>> it = box.waiting.entrySet().iterator();
    List<SignalBox.Waiting> due = new ArrayList<>();
    List<SignalBox.Waiting> passes = new ArrayList<>();
    while (it.hasNext()) {
      Map.Entry<String, SignalBox.Waiting> entry = it.next();
      SignalBox.Waiting waiting = entry.getValue();
      if (stale(waiting, now) || box.permits.containsKey(entry.getKey()) || !box.manual()) {
        it.remove();
        changed = true;
        continue;
      }
      if (waiting.route.isPresent()
          && box.autoPasses.contains(waiting.route.get())
          && !approachLocked(box, waiting.route, now)) {
        passes.add(waiting);
        continue;
      }
      if (settings.autoRouteSeconds() > 0
          && !now.isBefore(waiting.since.plus(settings.autoRoute()))) {
        due.add(waiting);
      } else if (settings.autoRouteSeconds() > 0
          && !waiting.halfAlerted
          && !now.isBefore(waiting.since.plus(settings.autoRoute().dividedBy(2)))) {
        // 等到代排时限一半还没人管：提醒一次（信号员可能没在看列车表）
        waiting.halfAlerted = true;
        if (box.duty != null) {
          messenger.alert(
              box.duty.player,
              "signaller.alert.waiting",
              Map.of(
                  "zone",
                  zoneName(box),
                  "train",
                  world.info(waiting.trainName).label(),
                  "seconds",
                  String.valueOf(Duration.between(waiting.since, now).getSeconds())));
        }
      }
    }
    for (SignalBox.Waiting waiting : passes) {
      grant(
          box,
          waiting.trainName,
          SignalBox.Source.AUTO_PASS,
          now,
          Optional.of(waiting.since),
          waiting.route);
      changed = true;
    }
    for (SignalBox.Waiting waiting : due) {
      if (approachLocked(box, waiting.route, now)) {
        // 接近锁闭中：解锁后再代排（锁有上限，等待也就有上限）
        continue;
      }
      if (now.isAfter(waiting.lastSeen.plus(AUTO_ROUTE_FRESH))) {
        // 好一阵没来问闸：多半是内核自己在拦（前方有车），不代排、不记到信号员头上，只唤醒它来问一次，闸当场判；
        // 它若还是不来，隔一阵再唤醒，不每秒都重评
        if (waiting.wokenAt == null || !now.isBefore(waiting.wokenAt.plus(WAKE_INTERVAL))) {
          waiting.wokenAt = now;
          reevaluate(waiting.trainName);
        }
        continue;
      }
      grant(
          box,
          waiting.trainName,
          releasedFromLock(box, waiting) ? SignalBox.Source.RELEASED : SignalBox.Source.TIMEOUT,
          now,
          Optional.of(waiting.since),
          waiting.route);
      changed = true;
    }
    return changed;
  }

  /** 扣车：到上限自动放行；车已经不在停站了（被别的原因放走）也清掉。 */
  private boolean tickHolds(SignalBox box, SignallerConfig settings, Instant now) {
    if (box.holds.isEmpty()) {
      return false;
    }
    boolean changed = false;
    Iterator<Map.Entry<String, SignalBox.Hold>> it = box.holds.entrySet().iterator();
    while (it.hasNext()) {
      Map.Entry<String, SignalBox.Hold> held = it.next();
      SignalBox.Hold hold = held.getValue();
      boolean expired = !now.isBefore(hold.since().plusSeconds(settings.maxHoldSeconds()));
      if (expired || !world.dwelling(hold.trainName())) {
        creditHold(box, held.getKey(), hold, now);
        it.remove();
        changed = true;
        SignalboxState.NoticeKind kind =
            expired ? SignalboxState.NoticeKind.HOLD_EXPIRED : SignalboxState.NoticeKind.HOLD_ENDED;
        notice(box, kind, Optional.of(hold.trainName()));
        if (box.duty != null) {
          messenger.alert(
              box.duty.player,
              expired ? "signaller.alert.hold-expired" : "signaller.alert.hold-ended",
              Map.of("zone", zoneName(box), "train", world.info(hold.trainName()).label()));
        }
        if (expired) {
          reevaluate(hold.trainName());
        }
      }
    }
    return changed;
  }

  /** 呼叫：超时没回复算漏接，告诉呼叫的乘务员。 */
  private boolean tickCalls(SignalBox box, SignallerConfig settings, Instant now) {
    boolean changed = false;
    while (!box.calls.isEmpty()
        && !now.isBefore(
            box.calls.peekFirst().since().plusSeconds(settings.callTimeoutSeconds()))) {
      SignalBox.Call call = box.calls.pollFirst();
      box.restartSimHead(call, now);
      if (box.duty != null) {
        if (call.sim()) {
          box.duty.simMissed++;
        } else {
          box.duty.callsMissed++;
        }
        examine(
            box,
            call.sim()
                ? SignallerExaminer.Event.SIM_MISSED
                : call.drill()
                    ? SignallerExaminer.Event.DRILL_MISSED
                    : SignallerExaminer.Event.CALL_MISSED);
      }
      if (!call.drill()) {
        messenger.send(call.caller(), "signaller.call.unanswered", Map.of("zone", zoneName(box)));
      }
      // 回复面板对着的就是这一个：退回按钮，回复不能落到排在后面的乘务员头上
      box.replying = false;
      changed = true;
    }
    return changed;
  }

  /** 值守中的模拟事件：车已跟本楼无关（出区、不在列车表里）的模拟呼叫撤掉、不计漏接；到了时刻再出一题。 */
  private boolean tickSimulated(SignalBox box, SignallerConfig settings, Instant now) {
    boolean changed =
        box.calls.removeIf(call -> call.sim() && !concerns(box, key(call.trainName())));
    if (changed) {
      box.replying = false;
    }
    try {
      changed |= events.tick(box, settings.events(), now);
    } catch (RuntimeException ex) {
      debug.accept("SIGNALLER_EVENT_FAILED box=" + box.label() + " error=" + ex);
    }
    return changed;
  }

  /**
   * 以一列车的名义来一次模拟呼叫（值守中的模拟事件）：提醒信号员，回复与超时都不发给任何乘务员，对错另记。
   *
   * @param values 来电提醒另带的占位符
   */
  void simulateCall(
      SignalBox box, String trainName, CallReason reason, Map<String, String> values, Instant now) {
    SignalBox.Call call =
        new SignalBox.Call(trainName, null, "", CallerRole.DRIVER, now, reason, true, true, values);
    box.calls.addLast(call);
    alertCall(box, call);
    invalidate(box);
    debug.accept("SIGNALLER_SIM_CALL box=" + box.label() + " train=" + trainName + " " + reason);
  }

  /** 给模拟事件：随机数（测试可换成固定的）。 */
  java.util.random.RandomGenerator random() {
    return random;
  }

  /** 给测试：换上固定的随机数。 */
  void setRandom(java.util.random.RandomGenerator next) {
    this.random = next == null ? new java.util.SplittableRandom() : next;
  }

  /** 回了“进路正在排列”的呼叫：期限内亲手排了进路（或设了自动通过）算兑现；到期还没排，补记一次答错并告诉信号员。区转了自动时不再追究。 */
  private boolean tickPromises(SignalBox box, Instant now) {
    boolean changed = false;
    for (Iterator<Map.Entry<String, SignalBox.Promise>> it = box.promises.entrySet().iterator();
        it.hasNext(); ) {
      Map.Entry<String, SignalBox.Promise> entry = it.next();
      SignalBox.Permit permit = box.permits.get(entry.getKey());
      boolean kept =
          permit != null
              && (permit.source == SignalBox.Source.SIGNALLER
                  || permit.source == SignalBox.Source.AUTO_PASS);
      if (kept || !box.manual()) {
        it.remove();
        continue;
      }
      if (now.isBefore(entry.getValue().due())) {
        continue;
      }
      it.remove();
      SignalBox.Call call = entry.getValue().call();
      if (box.duty != null) {
        if (call.sim()) {
          // 回复时已记了答对：食言改记答错，一道题只算一次
          box.duty.simRight = Math.max(0, box.duty.simRight - 1);
          box.duty.simWrong++;
        } else {
          box.duty.callsWrong++;
        }
        examine(
            box,
            call.sim()
                ? SignallerExaminer.Event.SIM_WRONG
                : call.drill()
                    ? SignallerExaminer.Event.DRILL_WRONG
                    : SignallerExaminer.Event.CALL_WRONG);
        messenger.send(
            box.duty.player,
            "signaller.call.unfulfilled",
            Map.of(
                "train",
                world.info(call.trainName()).label(),
                "seconds",
                String.valueOf(PROMISE.toSeconds())));
      }
      changed = true;
    }
    return changed;
  }

  // ─── 呼叫 ──────────────────────────────────────────────────────────────────

  /**
   * 乘务员呼叫：转给这列车在区内、正接近或在入口等候的那片有人值守的控制区。没写原因、车又正在这片的入口等候时按“信号前等候”算。
   * 驾驶员与车掌各排各的，回复各回各的；同一名乘务员已在等回复时不再排一条，写明了别的原因就换上（排队位置不变）。
   */
  @Override
  public CallResult call(UUID caller, CallerRole role, String trainName, CallReason reason) {
    Objects.requireNonNull(caller, "caller");
    Objects.requireNonNull(role, "role");
    CallTarget target = callTarget(trainName);
    if (target.box() == null) {
      return target.result();
    }
    CallReason given = reason == null ? CallReason.GENERAL : reason;
    return new CallResult(
        queueCall(target.box(), caller, role, trainName, given, clock.get()),
        target.result().zones());
  }

  /** 呼叫会落到哪里，不排队：落得到时，这名乘务员已在那片等回复为 {@code PENDING}，否则为 {@code CALLED}。 */
  @Override
  public CallResult probe(UUID caller, String trainName) {
    Objects.requireNonNull(caller, "caller");
    CallTarget target = callTarget(trainName);
    if (target.box() == null) {
      return target.result();
    }
    String key = key(trainName);
    boolean queued =
        target.box().calls.stream()
            .anyMatch(
                call ->
                    !call.drill()
                        && caller.equals(call.caller())
                        && key.equals(key(call.trainName())));
    return queued
        ? new CallResult(CallResult.Status.PENDING, target.result().zones())
        : target.result();
  }

  /**
   * 呼叫的去处。
   *
   * @param box 接呼叫的信号楼；落不到任何一座时为空
   * @param result 落得到时为 {@code CALLED} 与那片控制区，否则为落不到的原因
   */
  private record CallTarget(SignalBox box, CallResult result) {}

  /** 这列车的呼叫落到哪座信号楼：功能关着、没人值守、列车不在任何一片有人值守的控制区内也没接近时说明原因；不在区内时列出它往后会经过的有人值守的控制区（接近了再叫）。 */
  private CallTarget callTarget(String trainName) {
    if (!config.get().enabled()) {
      return new CallTarget(null, CallResult.of(CallResult.Status.UNAVAILABLE));
    }
    List<SignalBox> staffed = new ArrayList<>();
    for (SignalBox box : boxes.values()) {
      if (box.duty != null) {
        staffed.add(box);
      }
    }
    if (staffed.isEmpty()) {
      return new CallTarget(null, CallResult.of(CallResult.Status.NO_SIGNALLER));
    }
    String key = key(trainName);
    if (!key.isEmpty()) {
      // 先找车所在的那片，再找它正接近的：车停在小区（或中心工位）的站里、下一个途经点在大区时，呼叫归小区
      SignalBox approached = null;
      for (SignalBox box : staffed) {
        Relation relation = relation(box, key);
        if (relation == Relation.HERE) {
          approached = box;
          break;
        }
        if (relation == Relation.APPROACHING && approached == null) {
          approached = box;
        }
      }
      if (approached != null) {
        return new CallTarget(
            approached, new CallResult(CallResult.Status.CALLED, List.of(zoneName(approached))));
      }
    }
    return new CallTarget(
        null, new CallResult(CallResult.Status.OUT_OF_ZONE, zonesAhead(key, staffed)));
  }

  /** 叫不到时最多列出前方几片有人值守的控制区。 */
  static final int ZONES_AHEAD = 3;

  /**
   * 列车沿交路往后会经过的有人值守的控制区名，按先后，最多 {@value #ZONES_AHEAD} 片：从当前位置起把剩下的途经点按最短路展开成图节点，看先走进哪一片。
   * 认不出列车的交路时为空。
   *
   * @param staffed 有人值守的信号楼
   */
  private List<String> zonesAhead(String key, List<SignalBox> staffed) {
    if (key.isEmpty()) {
      return List.of();
    }
    RouteProgressRegistry.RouteProgressEntry entry =
        world.progress().values().stream()
            .filter(candidate -> key.equals(key(candidate.trainName())))
            .findFirst()
            .orElse(null);
    Optional<RouteDefinition> route =
        entry == null || entry.routeUuid() == null
            ? Optional.empty()
            : world.route(entry.routeUuid());
    if (route.isEmpty() || route.get().waypoints().isEmpty()) {
      return List.of();
    }
    record Ahead(int leg, int step, String zone) {}
    Map<RailGraph, List<List<NodeId>>> legsByGraph = new IdentityHashMap<>();
    List<Ahead> found = new ArrayList<>();
    for (SignalBox box : staffed) {
      ZoneMap map = owned(box);
      if (map == null) {
        continue;
      }
      List<List<NodeId>> legs =
          legsByGraph.computeIfAbsent(
              map.graph(), graph -> legsAhead(graph, entry, route.get().waypoints()));
      search:
      for (int leg = 0; leg < legs.size(); leg++) {
        List<NodeId> nodes = legs.get(leg);
        for (int step = 0; step < nodes.size(); step++) {
          if (map.inside(nodes.get(step))) {
            found.add(new Ahead(leg, step, zoneName(box)));
            break search;
          }
        }
      }
    }
    return found.stream()
        .sorted(Comparator.comparingInt(Ahead::leg).thenComparingInt(Ahead::step))
        .map(Ahead::zone)
        .distinct()
        .limit(ZONES_AHEAD)
        .toList();
  }

  /** 从列车当前位置起，剩下的每一段途经点之间按最短路走过的图节点（不含起点）；图上找不到的一段只记下那个途经点。 */
  private List<List<NodeId>> legsAhead(
      RailGraph graph, RouteProgressRegistry.RouteProgressEntry entry, List<NodeId> waypoints) {
    int current = Math.max(0, Math.min(entry.currentIndex(), waypoints.size() - 1));
    NodeId from = entry.lastPassedGraphNode().orElseGet(() -> waypoints.get(current));
    List<List<NodeId>> legs = new ArrayList<>();
    for (int i = current + 1; i < waypoints.size(); i++) {
      NodeId to = waypoints.get(i);
      List<NodeId> nodes = List.of(to);
      if (graph.findNode(from).isPresent() && graph.findNode(to).isPresent()) {
        nodes =
            finder
                .shortestPath(graph, from, to, RailGraphPathFinder.Options.shortestDistance())
                .map(path -> path.nodes().subList(1, path.nodes().size()))
                .filter(path -> !path.isEmpty())
                .orElse(nodes);
      }
      legs.add(nodes);
      from = to;
    }
    return legs;
  }

  /** 在这座楼排一条呼叫；这名乘务员已在等回复时不重复排。 */
  private CallResult.Status queueCall(
      SignalBox box,
      UUID caller,
      CallerRole role,
      String trainName,
      CallReason given,
      Instant now) {
    String key = key(trainName);
    List<SignalBox.Call> queued = new ArrayList<>(box.calls);
    for (int i = 0; i < queued.size(); i++) {
      SignalBox.Call call = queued.get(i);
      // 模拟呼叫不是哪名乘务员的：真呼叫另排一条
      if (call.drill() || !caller.equals(call.caller()) || !key.equals(key(call.trainName()))) {
        continue;
      }
      if (given != CallReason.GENERAL && call.reason() != given) {
        SignalBox.Call updated = call.withReason(given);
        queued.set(i, updated);
        box.calls.clear();
        box.calls.addAll(queued);
        invalidate(box);
        alertCall(box, updated);
        return CallResult.Status.CALLED;
      }
      if (now.isAfter(call.since().plus(CALL_COOLDOWN))) {
        alertCall(box, call);
      }
      return CallResult.Status.PENDING;
    }
    SignalBox.Waiting waiting = box.waiting.get(key);
    CallReason effective =
        given == CallReason.GENERAL && waiting != null && !stale(waiting, now) && box.manual()
            ? CallReason.SIGNAL
            : given;
    String name = world.player(caller).map(SignallerWorld.PlayerSpot::name).orElse("");
    SignalBox.Call call = new SignalBox.Call(trainName, caller, name, role, now, effective, false);
    enqueueRealCall(box, call);
    alertCall(box, call);
    examine(box, SignallerExaminer.Event.CALL_INCOMING);
    invalidate(box);
    debug.accept("SIGNALLER_CALL box=" + box.label() + " train=" + trainName + " role=" + role);
    return CallResult.Status.CALLED;
  }

  /** 真呼叫排在所有模拟事件前面；排到了正在回复的模拟呼叫前面时退回按钮，免得旧画面上的回复落到真人头上。 */
  private void enqueueRealCall(SignalBox box, SignalBox.Call call) {
    List<SignalBox.Call> queued = new ArrayList<>(box.calls);
    int at = 0;
    while (at < queued.size() && !queued.get(at).sim()) {
      at++;
    }
    queued.add(at, call);
    if (at == 0 && !box.calls.isEmpty()) {
      box.replying = false;
    }
    box.calls.clear();
    box.calls.addAll(queued);
  }

  private void alertCall(SignalBox box, SignalBox.Call call) {
    Map<String, String> values = new HashMap<>(call.values());
    values.put("train", world.info(call.trainName()).label());
    values.put("zone", zoneName(box));
    values.put("caller", callerLabel(call));
    messenger.alert(box.duty.player, "signaller.call.incoming-" + call.reason().key(), values);
  }

  /** 呼叫者的写法：岗位加名字（模拟呼叫只有岗位）。 */
  private String callerLabel(SignalBox.Call call) {
    String role = messenger.text("signaller.call.caller." + call.role().key());
    return call.callerName().isBlank() ? role : role + " " + call.callerName();
  }

  /**
   * 模拟一次驾驶员呼叫（操作许可证的练习与考试用）：以这座楼列车表里一列车的名义，不发给真的驾驶员。在入口等候的车按“信号前等候”，其余随机为车门故障或线路异常。
   *
   * @param signaller 值守的信号员
   * @param random 给定上界 n，返回 [0, n) 里的随机数
   * @return 用了哪列车；没在值守、已有待回复的呼叫、列车表里没有合适的车时为空
   */
  public Optional<String> drillCall(UUID signaller, java.util.function.IntUnaryOperator random) {
    Optional<SignalBox> found = dutyOf(signaller);
    if (found.isEmpty() || !found.get().calls.isEmpty()) {
      return Optional.empty();
    }
    SignalBox box = found.get();
    ZoneMap map = owned(box);
    Instant now = clock.get();
    List<SignalboxState.TrainRow> rows = new SignalboxStates(this, box, map, now).build().rows();
    Optional<SignalboxState.TrainRow> waiting =
        rows.stream().filter(row -> row.status() == SignalboxState.RowStatus.WAITING).findFirst();
    List<SignalboxState.TrainRow> inside =
        rows.stream()
            .filter(
                row ->
                    row.status() == SignalboxState.RowStatus.IN_ZONE
                        || row.status() == SignalboxState.RowStatus.DWELLING
                        || row.status() == SignalboxState.RowStatus.HELD)
            .toList();
    String train;
    CallReason reason;
    if (waiting.isPresent()) {
      train = waiting.get().trainName();
      reason = CallReason.SIGNAL;
    } else if (!inside.isEmpty()) {
      train = inside.get(random.applyAsInt(inside.size())).trainName();
      reason = random.applyAsInt(2) == 0 ? CallReason.DOORS : CallReason.OBSTRUCTION;
    } else {
      return Optional.empty();
    }
    SignalBox.Call call = new SignalBox.Call(train, null, "", CallerRole.DRIVER, now, reason, true);
    box.calls.addLast(call);
    alertCall(box, call);
    invalidate(box);
    debug.accept("SIGNALLER_DRILL_CALL box=" + box.label() + " train=" + train + " " + reason);
    return Optional.of(train);
  }

  /** 这列车跟这座信号楼有关：在区内、正接近、在入口等，或有许可、被扣着。 */
  private boolean concerns(SignalBox box, String key) {
    return relation(box, key) != Relation.NONE;
  }

  /** 列车与一座信号楼的关系。 */
  private enum Relation {
    /** 无关。 */
    NONE,
    /** 正接近。 */
    APPROACHING,
    /** 在区内、在入口等，或有许可、被扣着。 */
    HERE
  }

  private Relation relation(SignalBox box, String key) {
    SignalBox.Waiting waiting = box.waiting.get(key);
    if ((waiting != null && !stale(waiting, clock.get()))
        || box.permits.containsKey(key)
        || box.holds.containsKey(key)) {
      return Relation.HERE;
    }
    ZoneMap map = owned(box);
    if (map == null) {
      return Relation.NONE;
    }
    if (presence(box, key).isPresent()) {
      return Relation.HERE;
    }
    for (RouteProgressRegistry.RouteProgressEntry entry : world.progress().values()) {
      if (key.equals(key(entry.trainName()))) {
        if (entry.lastPassedGraphNode().filter(map::inside).isPresent()) {
          return Relation.HERE;
        }
        return approaching(map, entry) ? Relation.APPROACHING : Relation.NONE;
      }
    }
    return Relation.NONE;
  }

  /**
   * 列车正接近这片控制区：下一个途经点就在区内，或者往前走的途经点里，在下一个区外的停车站之前就进区（停在区外最后一站、或从那一站开出来，中间只隔着区间点）。
   * 区间点不算停车站：区外车站与控制区之间隔着几个区间点时，车一出那一站就算接近，不必等它开过入口前最后一个区间点（那时它往往已经在入口被闸拦下了）。
   */
  boolean approaching(ZoneMap map, RouteProgressRegistry.RouteProgressEntry entry) {
    long tick = ticks.getAsLong();
    if (tick != approachingTick) {
      approachingCache.clear();
      approachingTick = tick;
    }
    return approachingCache
        .computeIfAbsent(map, ignored -> new HashMap<>())
        .computeIfAbsent(key(entry.trainName()), ignored -> approachingNow(map, entry));
  }

  /** 本拍各片控制区算过的“正接近”（按控制区那一片的身份、列车键存）：列车表、呼叫与提示音每拍都要问。 */
  private final Map<ZoneMap, Map<String, Boolean>> approachingCache = new IdentityHashMap<>();

  private long approachingTick = Long.MIN_VALUE;

  /** 不经缓存判一次（见 {@link #approaching}）。 */
  private boolean approachingNow(ZoneMap map, RouteProgressRegistry.RouteProgressEntry entry) {
    if (entry.nextTarget().filter(map::inside).isPresent()) {
      return true;
    }
    Optional<RouteDefinition> route =
        entry.routeUuid() == null ? Optional.empty() : world.route(entry.routeUuid());
    if (route.isEmpty()) {
      return false;
    }
    List<NodeId> waypoints = route.get().waypoints();
    RailGraph graph = map.graph();
    int current = entry.currentIndex();
    int last = Math.min(waypoints.size() - 1, current + RouteAhead.MAX_WAYPOINTS);
    for (int i = Math.max(0, current + 1); i <= last; i++) {
      NodeId node = waypoints.get(i);
      if (map.inside(node)) {
        return true;
      }
      // 区外的车站、车库都要先在那里停；图上没有的途经点认不出是什么，也当作要先在那里停
      boolean station =
          graph
              .findNode(node)
              .map(
                  found ->
                      found
                          .waypointMetadata()
                          .map(
                              meta ->
                                  meta.kind() == WaypointKind.STATION
                                      || meta.kind() == WaypointKind.DEPOT))
              .orElse(Optional.of(true))
              .orElse(false);
      if (station) {
        last = i;
        break;
      }
    }
    // 途经点都不在区内（例如控制区只有道岔）：沿图展开到下一个区外停车点，看路上经不经过控制区
    if (last <= current) {
      return false;
    }
    RouteDefinition head =
        new RouteDefinition(
            route.get().id(), List.copyOf(waypoints.subList(0, last + 1)), Optional.empty());
    return RouteAhead.of(map, entry, head, Optional.empty(), finder).reaches()
        && entry.lastPassedGraphNode().filter(map::inside).isEmpty();
  }

  // ─── 控制台 ────────────────────────────────────────────────────────────────

  @Override
  public Optional<SignalboxState> state(String operator, String zone) {
    Optional<SignallerWorld.Zone> found = zoneOf(operator, zone);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    SignalBox box = box(found.get());
    long tick = ticks.getAsLong();
    CachedState cached = states.get(boxKey(box.operator, box.zone));
    if (cached != null && cached.tick() == tick) {
      return Optional.of(cached.state());
    }
    SignalboxState state = new SignalboxStates(this, box, owned(box), clock.get()).build();
    states.put(boxKey(box.operator, box.zone), new CachedState(tick, state));
    return Optional.of(state);
  }

  @Override
  public void press(
      Player player, Location console, String operator, String zone, ConsoleTarget target) {
    press(player, console, null, false, operator, zone, target);
  }

  @Override
  public void press(
      Player player,
      Location console,
      UUID screen,
      boolean workstation,
      String operator,
      String zone,
      ConsoleTarget target) {
    if (player == null || target == null) {
      return;
    }
    SignalBox.ConsoleSpot spot =
        console == null || console.getWorld() == null
            ? null
            : new SignalBox.ConsoleSpot(
                console.getWorld().getUID(), console.getX(), console.getY(), console.getZ());
    press(
        player.getUniqueId(),
        player.getName(),
        player.hasPermission(PERMISSION),
        player.hasPermission(CANCEL_PERMISSION),
        spot,
        screen,
        workstation,
        operator,
        zone,
        target);
  }

  /** 控制台点击；能当信号员就能取消车次。 */
  void press(
      UUID player,
      String playerName,
      boolean permitted,
      SignalBox.ConsoleSpot console,
      String operator,
      String zone,
      ConsoleTarget target) {
    press(player, playerName, permitted, permitted, console, operator, zone, target);
  }

  /**
   * 控制台点击（不依赖 Bukkit 对象，测试直接调）。
   *
   * @param permitted 是否有 {@link #PERMISSION}
   * @param mayCancel 是否有 {@link #CANCEL_PERMISSION}
   */
  void press(
      UUID player,
      String playerName,
      boolean permitted,
      boolean mayCancel,
      SignalBox.ConsoleSpot console,
      String operator,
      String zone,
      ConsoleTarget target) {
    press(player, playerName, permitted, mayCancel, console, null, false, operator, zone, target);
  }

  /**
   * 控制台点击，带屏幕身份（中心工位用）。
   *
   * @param screen 被点的屏幕；不知道时为空
   * @param workstation 这块屏是中心工位：上面有人时点的是在岗那位的区，空着时大区有人值守就请求分一片
   */
  void press(
      UUID player,
      String playerName,
      boolean permitted,
      boolean mayCancel,
      SignalBox.ConsoleSpot console,
      UUID screen,
      boolean workstation,
      String operator,
      String zone,
      ConsoleTarget target) {
    boolean desk = workstation && screen != null;
    Optional<SignallerWorld.Zone> found =
        zoneOf(operator, desk ? zoneFor(screen, operator, zone) : zone);
    if (found.isEmpty()) {
      return;
    }
    SignalBox box = box(found.get());
    if (box.duty == null || !box.duty.player.equals(player)) {
      if (desk) {
        Optional<SignalBox> holder = workstationHolder(screen);
        if (holder.isPresent()) {
          tellTaken(player, holder.get(), operator, zone, console, screen);
          return;
        }
        if (box.duty != null
            && !TransientZones.isTransient(box.zone)
            && config.get().workstations().enabled()) {
          requestSplit(box, player, permitted, console, screen);
          return;
        }
      }
      // 没在值守：点哪里都是请求上岗（空白处与左键也一样）
      requestDuty(box, player, permitted, console, screen);
      return;
    }
    if (console != null) {
      box.duty.console = console;
    }
    box.duty.autoRoutedIdle = 0;
    // 按此刻的画面复核：选中的车已掉出列表、按钮已灰显、呼叫已超时出队时，旧画面上的点击不生效
    refreshHoldings();
    ZoneMap map = owned(box);
    Instant now = clock.get();
    SignalboxState shown = new SignalboxStates(this, box, map, now).build();
    new SignalboxActions(this, box, map, now, shown, mayCancel).apply(target);
    invalidate(box);
    publish();
  }

  /** 没在值守的玩家点了控制台：已有人值守就告知；否则请他确认上岗。提示每人每 {@link #PROMPT_INTERVAL} 最多一条（一次点击会触发几下，旁观者也会乱点）。 */
  private void requestDuty(
      SignalBox box, UUID player, boolean permitted, SignalBox.ConsoleSpot console, UUID screen) {
    Instant now = clock.get();
    boolean quiet = prompted.containsKey(player);
    if (box.duty != null) {
      if (!quiet) {
        messenger.send(
            player,
            "signaller.duty.occupied",
            Map.of("zone", zoneName(box), "signaller", box.duty.playerName));
      }
    } else if (!config.get().enabled()) {
      if (!quiet) {
        messenger.send(player, "signaller.duty.start.disabled", Map.of());
      }
    } else if (!permitted) {
      // 没有权限的玩家点控制台只是在看：不提示
      return;
    } else if (dutyOf(player).isPresent() || console == null) {
      return;
    } else {
      requests.put(
          player, new DutyRequest(boxKey(box.operator, box.zone), console, now, screen, false));
      if (!quiet) {
        messenger.send(player, "signaller.duty.prompt", Map.of("zone", zoneName(box)));
      }
    }
    prompted.putIfAbsent(player, now);
  }

  // ─── 中心工位 ──────────────────────────────────────────────────────────────

  /** 控制区：先查中心工位分出去的临时小区，再查目录。 */
  Optional<SignallerWorld.Zone> zoneOf(String operator, String code) {
    Optional<SignallerWorld.Zone> found = transients.find(operator, code);
    return found.isPresent() ? found : world.zone(operator, code);
  }

  @Override
  public String zoneFor(UUID screen, String operator, String zone) {
    return workstationHolder(screen)
        .filter(box -> box.operator.equalsIgnoreCase(operator))
        .map(box -> box.zone)
        .orElse(zone);
  }

  @Override
  public Optional<SignalboxConsole.ConsoleZone> transientZone(String operator, String code) {
    // 标题栏放不下“大区名 · 工位 n”再加车站：控制台上标题只写“工位 n”，副标题写所辖车站，与大区控制台框上的写法对得上
    return transients
        .entry(operator, code)
        .map(
            entry ->
                new SignalboxConsole.ConsoleZone(
                    messenger
                        .text("signaller.workstation.title")
                        .replace("<seq>", String.valueOf(entry.seq())),
                    shortStationNames(entry.zone().operator(), entry.zone().members()),
                    entry.zone().members()));
  }

  /** 这块工位有人：指出同一片控制区、同一世界里离这里最近的空工位；都有人时直说。 */
  private void tellTaken(
      UUID player,
      SignalBox holder,
      String operator,
      String zone,
      SignalBox.ConsoleSpot console,
      UUID screen) {
    SignallerWorld.Seat nearest = null;
    double best = Double.MAX_VALUE;
    for (SignallerWorld.Seat seat : world.workstations(operator, zone)) {
      if (seat.screen().equals(screen)
          || workstationHolder(seat.screen()).isPresent()
          || (console != null && !seat.world().equals(console.world()))) {
        continue;
      }
      double distance =
          console == null
              ? 0.0
              : Math.pow(seat.x() + 0.5 - console.x(), 2)
                  + Math.pow(seat.y() + 0.5 - console.y(), 2)
                  + Math.pow(seat.z() + 0.5 - console.z(), 2);
      if (distance < best) {
        best = distance;
        nearest = seat;
      }
    }
    if (nearest == null) {
      promptOnce(
          player, "signaller.workstation.taken-full", Map.of("signaller", holder.duty.playerName));
      return;
    }
    promptOnce(
        player,
        "signaller.workstation.taken",
        Map.of(
            "signaller",
            holder.duty.playerName,
            "x",
            String.valueOf(nearest.x()),
            "y",
            String.valueOf(nearest.y()),
            "z",
            String.valueOf(nearest.z()),
            "distance",
            String.valueOf(Math.round(Math.sqrt(best)))));
  }

  /** 在这块工位上值守的楼；工位空着时为空。 */
  private Optional<SignalBox> workstationHolder(UUID screen) {
    if (screen == null) {
      return Optional.empty();
    }
    for (SignalBox box : boxes.values()) {
      if (box.duty != null && screen.equals(box.duty.screen)) {
        return Optional.of(box);
      }
    }
    return Optional.empty();
  }

  /** 提示每人每 {@link #PROMPT_INTERVAL} 最多一条（一次点击会触发几下）。 */
  private void promptOnce(UUID player, String key, Map<String, String> values) {
    if (!prompted.containsKey(player)) {
      messenger.send(player, key, values);
    }
    prompted.putIfAbsent(player, clock.get());
  }

  /** 大区有人值守，有人点了一块空工位：当场算一片候选，提示对方确认上岗（确认时再按当时的情况重算）。 */
  private void requestSplit(
      SignalBox parent,
      UUID player,
      boolean permitted,
      SignalBox.ConsoleSpot console,
      UUID screen) {
    if (!permitted || dutyOf(player).isPresent() || console == null) {
      return;
    }
    if (!config.get().enabled()) {
      promptOnce(player, "signaller.duty.start.disabled", Map.of());
      return;
    }
    if (examining(parent.duty.player) || examining(player)) {
      // 考试与带练只能管整个区：有人在考的大区不切，考试的人也不分
      promptOnce(player, "signaller.workstation.exam", Map.of("zone", zoneName(parent)));
      return;
    }
    DutyRequest pending = requests.get(player);
    if (prompted.containsKey(player)
        && pending != null
        && pending.split()
        && pending.box().equals(boxKey(parent.operator, parent.zone))
        && Objects.equals(pending.screen(), screen)) {
      // 刚提示过同一片：按住右键的连发与反复点击不再重算（确认上岗时会按当时的情况重算）
      return;
    }
    Optional<Split> split = split(parent);
    if (split.isEmpty()) {
      promptOnce(player, "signaller.workstation.none-left", Map.of("zone", zoneName(parent)));
      return;
    }
    requests.put(
        player,
        new DutyRequest(boxKey(parent.operator, parent.zone), console, clock.get(), screen, true));
    promptOnce(
        player,
        "signaller.workstation.offer",
        Map.of(
            "zone",
            zoneName(parent),
            "signaller",
            parent.duty.playerName,
            "stations",
            stationNames(parent.operator, split.get().members()),
            "share",
            String.valueOf(Math.round(split.get().share() * 100))));
  }

  /**
   * 一片候选临时小区。
   *
   * @param members 分出去的成员（按大区里的先后）
   * @param share 约占大区工作量的比例（0–1）
   * @param boundaries 与大区（还没人管的部分）之间的分界区间，已按语言文件写好
   */
  record Split(List<YardArea.Member> members, double share, List<String> boundaries) {
    Split {
      members = List.copyOf(members);
      boundaries = List.copyOf(boundaries);
    }
  }

  /**
   * 按中心工位的切法给后来的人算一片（见 {@link ZoneSplitter}）：只从大区剩下、还没人管的部分里切，已分出去的不重切。
   *
   * @param parent 有人值守的大区
   * @return 切不出来（剩下的不足两个单元、图没好、大区不在了）时为空
   */
  Optional<Split> split(SignalBox parent) {
    Optional<SignallerWorld.Zone> zone = world.zone(parent.operator, parent.zone);
    ZoneMap full = map(parent);
    if (zone.isEmpty() || full == null || parent.duty == null) {
      return Optional.empty();
    }
    List<YardArea.Member> members = zone.get().members();
    List<List<YardArea.Member>> fixed = new ArrayList<>();
    for (SignallerWorld.Zone other : world.zones(parent.operator)) {
      if (!other.code().equalsIgnoreCase(parent.zone)
          && other.members().size() < members.size()
          && members.containsAll(other.members())) {
        fixed.add(other.members());
      }
    }
    Optional<ZoneUnits> units = ZoneUnits.of(full.graph(), parent.operator, members, fixed);
    if (units.isEmpty()) {
      return Optional.empty();
    }
    // 已有人管的：嵌在大区里、正有人值守的小区（工位分出去的与管理员划好的）
    Set<YardArea.Member> manned = new HashSet<>();
    int people = 1;
    for (SignalBox other : boxes.values()) {
      if (other == parent || other.duty == null || !other.operator.equals(parent.operator)) {
        continue;
      }
      ZoneMap inner = map(other);
      if (nested(parent, full, other, inner)) {
        zoneOf(other.operator, other.zone).ifPresent(found -> manned.addAll(found.members()));
        people++;
      }
    }
    List<ZoneUnits.Unit> list = units.get().units();
    SignallerConfig.Workstations settings = config.get().workstations();
    double[] workload =
        ZoneWorkload.of(
            list,
            parent.operator,
            world.timetables(),
            clock.get(),
            settings.loadWindow(),
            settings.switchWeight());
    List<ZoneSplitter.Unit> loads = new ArrayList<>();
    Set<Integer> remaining = new LinkedHashSet<>();
    double total = 0.0;
    for (int i = 0; i < list.size(); i++) {
      ZoneUnits.Unit unit = list.get(i);
      double load = workload[i];
      total += load;
      loads.add(new ZoneSplitter.Unit(String.valueOf(i), load, unit.x(), unit.z()));
      if (unit.members().stream().noneMatch(manned::contains)) {
        remaining.add(i);
      }
    }
    SignalBox.ConsoleSpot anchor = parent.duty.console;
    Optional<Set<Integer>> chosen =
        ZoneSplitter.split(
            loads,
            units.get().links(),
            remaining,
            people + 1,
            anchor == null ? 0.0 : anchor.x(),
            anchor == null ? 0.0 : anchor.z());
    if (chosen.isEmpty()) {
      return Optional.empty();
    }
    Set<YardArea.Member> picked = new HashSet<>();
    double load = 0.0;
    for (int unit : chosen.get()) {
      picked.addAll(list.get(unit).members());
      load += loads.get(unit).load();
    }
    List<YardArea.Member> ordered = members.stream().filter(picked::contains).toList();
    // 分界：一头切给新来的人、另一头留在大区的区间（大区那头的站写在前）
    List<String> boundaries = new ArrayList<>();
    for (ZoneUnits.Gap gap : units.get().gaps()) {
      boolean a = chosen.get().contains(gap.a());
      boolean b = chosen.get().contains(gap.b());
      if (a == b || !remaining.contains(a ? gap.b() : gap.a())) {
        continue;
      }
      YardArea.Member outside = a ? gap.memberB() : gap.memberA();
      YardArea.Member inside = a ? gap.memberA() : gap.memberB();
      String boundary =
          messenger
              .text("signaller.workstation.boundary")
              .replace("<from>", names(parent.operator, List.of(outside)).get(0))
              .replace("<to>", names(parent.operator, List.of(inside)).get(0));
      if (!boundaries.contains(boundary)) {
        boundaries.add(boundary);
      }
    }
    return Optional.of(new Split(ordered, total <= 0.0 ? 0.0 : load / total, boundaries));
  }

  /** 控制台副标题与工位框上最多列几个车站，再多写“等 N 站”。 */
  static final int LISTED_STATIONS = 3;

  /** 成员的写法：车站写站名（查不到写站码），车库写代码；按语言文件里的分隔符连起来。 */
  private String stationNames(String operator, List<YardArea.Member> members) {
    return String.join(messenger.text("signaller.workstation.separator"), names(operator, members));
  }

  /** 同 {@link #stationNames}，但只列前 {@value #LISTED_STATIONS} 个，再多写“等 N 站”（控制台上放得下）。 */
  private String shortStationNames(String operator, List<YardArea.Member> members) {
    List<String> names = names(operator, members);
    if (names.size() <= LISTED_STATIONS) {
      return String.join(messenger.text("signaller.workstation.separator"), names);
    }
    return messenger
        .text("signaller.workstation.more")
        .replace(
            "<stations>",
            String.join(
                messenger.text("signaller.workstation.separator"),
                names.subList(0, LISTED_STATIONS)))
        .replace("<count>", String.valueOf(names.size()))
        .replace("<more>", String.valueOf(names.size() - LISTED_STATIONS));
  }

  private List<String> names(String operator, List<YardArea.Member> members) {
    List<String> out = new ArrayList<>();
    for (YardArea.Member member : members) {
      out.add(
          member.kind() == ControlZoneMember.Kind.STATION
              ? world.stationName(operator, member.code()).orElse(member.code())
              : member.code());
    }
    return out;
  }

  /**
   * 在工位上切出一片之后：车已在那一片里的，大区关于它的记录交给新楼。扣车照扣、改由新楼放行；大区的等候、许可与“进路正在排列”的承诺作废、不评。
   * 免得两座楼都管它：大区的扣车新楼看不到也放不了，大区的许可在车“出区”时又把正点与丢时间评到大区头上。正在取消倒计时的车留给下令的大区。
   */
  private void handOver(SignalBox from, SignalBox to) {
    Set<String> keys = new HashSet<>();
    keys.addAll(from.waiting.keySet());
    keys.addAll(from.permits.keySet());
    keys.addAll(from.holds.keySet());
    keys.addAll(from.promises.keySet());
    for (String key : keys) {
      if (from.cancelling.containsKey(key) || relation(to, key) != Relation.HERE) {
        continue;
      }
      SignalBox.Hold hold = from.holds.remove(key);
      if (hold != null) {
        to.holds.putIfAbsent(key, hold);
      }
      from.waiting.remove(key);
      from.permits.remove(key);
      from.promises.remove(key);
      from.pairs.removeIf(pair -> pair.first.equals(key) || pair.second.equals(key));
    }
    invalidate(from);
    invalidate(to);
  }

  /** 嵌在大区里、成员与这一片完全相同的另一个控制区（管理员划好的小区）。 */
  private Optional<SignallerWorld.Zone> sameZone(
      SignallerWorld.Zone parent, List<YardArea.Member> members) {
    Set<YardArea.Member> wanted = Set.copyOf(members);
    return world.zones(parent.operator()).stream()
        .filter(zone -> !zone.code().equalsIgnoreCase(parent.code()))
        .filter(zone -> Set.copyOf(zone.members()).equals(wanted))
        .findFirst();
  }

  /** 中心工位分出去的临时小区所属大区的代码；普通控制区为空串。 */
  private String parentZone(SignalBox box) {
    return transients.entry(box.operator, box.zone).map(TransientZones.Entry::parent).orElse("");
  }

  /** 临时小区的名字：“大区名 · 工位 序号”（语言文件里的写法）。 */
  private String workstationName(SignallerWorld.Zone parent, int seq) {
    return messenger
        .text("signaller.workstation.name")
        .replace("<zone>", parent.name())
        .replace("<seq>", String.valueOf(seq));
  }

  /** 大区被删、或管理员改了大区成员使临时小区不再全在里面：在岗的人按“控制区已变更”下岗，再撤销这片。先下岗后撤销，班次与下岗通知里还查得到所属大区与临时名。 */
  private void checkTransients() {
    for (TransientZones.Entry entry : transients.all()) {
      Optional<SignallerWorld.Zone> parent = world.zone(entry.zone().operator(), entry.parent());
      if (parent.isPresent() && parent.get().members().containsAll(entry.zone().members())) {
        continue;
      }
      SignalBox sub = boxes.get(boxKey(entry.zone().operator(), entry.zone().code()));
      if (sub != null && sub.duty != null) {
        endDuty(sub.duty.player, SignallerShift.EndReason.REVOKED);
      }
      transients.remove(entry.zone().operator(), entry.zone().code());
    }
  }

  // ─── 给控制台动作与画面用的内部方法 ─────────────────────────────────────────

  SignallerWorld world() {
    return world;
  }

  SignallerConfig settings() {
    return config.get();
  }

  SignallerMessenger messenger() {
    return messenger;
  }

  RailGraphPathFinder finder() {
    return finder;
  }

  /** 发许可：记账、清掉等待、立刻重评这列车。 */
  void grant(
      SignalBox box,
      String trainName,
      SignalBox.Source source,
      Instant now,
      Optional<Instant> waitingSince,
      Optional<SignalBox.Route> route) {
    if (record(box, trainName, source, now, waitingSince, route)) {
      reevaluate(trainName);
    }
  }

  /** 记下许可（不唤醒）；已有许可时什么也不做并返回 false。 */
  private boolean record(
      SignalBox box,
      String trainName,
      SignalBox.Source source,
      Instant now,
      Optional<Instant> waitingSince,
      Optional<SignalBox.Route> route) {
    String key = key(trainName);
    if (key.isEmpty() || box.permits.containsKey(key)) {
      return false;
    }
    SignalBox.Permit permit = new SignalBox.Permit(trainName, source, now, waitingSince, route);
    // 驶入前已令越站的车：这一趟在本区照样不评正点放行与丢时间
    permit.skipOrdered = world.trains().skipping(trainName).isPresent();
    box.permits.put(key, permit);
    box.waiting.remove(key);
    // 代排与自动通过按车实际驶入（锁闭）时计，见 countEntry；这里只计信号员亲手排的
    if (box.duty != null && source == SignalBox.Source.SIGNALLER) {
      box.duty.routesSet++;
      examine(box, SignallerExaminer.Event.ROUTE_SET);
    }
    if (box.duty != null && source == SignalBox.Source.TIMEOUT) {
      // 代排算信号员漏管：提示加提醒；连续几列都没人管，巡检会把控制区转为自动
      box.duty.autoRoutedIdle++;
      notice(box, SignalboxState.NoticeKind.AUTO_ROUTED, Optional.of(trainName));
      messenger.alert(
          box.duty.player,
          "signaller.alert.auto-routed",
          Map.of("zone", zoneName(box), "train", world.info(trainName).label()));
    }
    invalidate(box);
    return true;
  }

  /** 接近锁闭解除后还记多久（认出锁闭期间到期的代排）。 */
  static final Duration LOCK_MEMORY = Duration.ofMinutes(5);

  /** 这列车的代排时限在它入口的接近锁闭期间就到了：锁一解除由系统放行，不算代排。 */
  boolean releasedFromLock(SignalBox box, SignalBox.Waiting waiting) {
    if (waiting.route.isEmpty()) {
      return false;
    }
    EdgeId entry = waiting.route.get().entry();
    Instant until = box.approachLocks.get(EdgeId.undirected(entry.a(), entry.b()));
    return until != null && !waiting.since.plus(config.get().autoRoute()).isAfter(until);
  }

  /** 这条进路的入口在接近锁闭中；认不出进路时不锁。 */
  boolean approachLocked(SignalBox box, Optional<SignalBox.Route> route, Instant now) {
    if (route.isEmpty() || box.approachLocks.isEmpty()) {
      return false;
    }
    EdgeId entry = route.get().entry();
    Instant until = box.approachLocks.get(EdgeId.undirected(entry.a(), entry.b()));
    return until != null && now.isBefore(until);
  }

  /** 切换模式；记着有几座楼是人工模式，闸据此走快路径。 */
  void setMode(SignalBox box, SignalboxState.Mode mode) {
    boolean wasManual = box.mode == SignalboxState.Mode.MANUAL;
    box.mode = mode;
    boolean isManual = mode == SignalboxState.Mode.MANUAL;
    if (wasManual != isManual) {
      manualBoxes += isManual ? 1 : -1;
      manualBoxes = Math.max(0, manualBoxes);
    }
  }

  void notice(SignalBox box, SignalboxState.NoticeKind kind, Optional<String> train) {
    box.notice =
        new SignalBox.Notice(kind, train, clock.get().plusSeconds(config.get().noticeSeconds()));
    invalidate(box);
  }

  void reevaluate(String trainName) {
    try {
      world.reevaluate(trainName);
    } catch (RuntimeException ex) {
      debug.accept("SIGNALLER_REEVALUATE_FAILED train=" + trainName + " error=" + ex);
    }
  }

  /** 这列车此刻在控制区里占着什么：有区内的占用（任何实际占用角色）时有值。 */
  Optional<Presence> presence(SignalBox box, String key) {
    long tick = ticks.getAsLong();
    if (tick != holdingsTick) {
      holdings = indexHoldings();
      holdingsTick = tick;
    }
    Map<String, Presence> trains = holdings.get(boxKey(box.operator, box.zone));
    return trains == null ? Optional.empty() : Optional.ofNullable(trains.get(key));
  }

  /** 丢掉本拍的占用索引（控制台动作前重取，免得用旧的判断能不能取消）。 */
  void refreshHoldings() {
    holdingsTick = Long.MIN_VALUE;
  }

  /**
   * 各信号楼里各列车的占用：一拍只扫一遍全部占用。
   *
   * <p>“在区内”只认行车占用（进路锁闭、车身所在）与区内区间上的停车保持。不认保护占用（刚出区的车尾防护还压着区内资源），也不认道岔冲突上的停车保持：
   * 停在出入口外端的车，停车保持会带上区内那一头道岔的冲突资源，算进来它就能不经许可直接进区。
   */
  private Map<String, Map<String, Presence>> indexHoldings() {
    // 按各楼实际管的那一片认：车在有人值守的小区里时不算在大区里
    Map<SignalBox, ZoneMap> mapped = new LinkedHashMap<>();
    for (SignalBox box : boxes.values()) {
      if (box.map != null) {
        ZoneMap zone = owned(box);
        if (zone != null) {
          mapped.put(box, zone);
        }
      }
    }
    if (mapped.isEmpty()) {
      return Map.of();
    }
    Map<String, Map<String, Presence>> out = new HashMap<>();
    for (OccupancyClaim claim : world.claims()) {
      ClaimRole role = claim.role();
      boolean moving = role == ClaimRole.MOVEMENT_REQUIRED || role == ClaimRole.PHYSICAL_FOOTPRINT;
      boolean heldOnTrack =
          role == ClaimRole.HOLD_ONLY && claim.resource().kind() == ResourceKind.EDGE;
      if (!moving && !heldOnTrack) {
        continue;
      }
      for (Map.Entry<SignalBox, ZoneMap> entry : mapped.entrySet()) {
        SignalBox box = entry.getKey();
        if (!entry.getValue().contains(claim.resource())) {
          continue;
        }
        out.computeIfAbsent(boxKey(box.operator, box.zone), ignored -> new HashMap<>())
            .merge(key(claim.trainName()), new Presence(moving), Presence::merge);
      }
    }
    return out;
  }

  /**
   * 这座信号楼此刻实际管的那一片：控制区去掉嵌在里面、正有人值守的小区（小区里由小区的信号员管，大区让出；小区没人值守时大区照管全部）。
   * 嵌在里面指同一运营商、同一张图上、资源整个落在这片里的另一个控制区（控制区只能嵌套，见 {@code ControlZoneService}）。
   * 闸、“在区内”、扣车与改停股道的范围、控制台的列车表都按这一片算；站场图照画整个控制区。每拍算一次，有人上岗、下岗时重算。
   *
   * @return 推不出控制区资源时为空
   */
  ZoneMap owned(SignalBox box) {
    long tick = ticks.getAsLong();
    if (tick != ownedTick) {
      owned.clear();
      ownedTick = tick;
    }
    ZoneMap cached = owned.get(box);
    if (cached != null) {
      return cached;
    }
    ZoneMap full = map(box);
    if (full == null) {
      return null;
    }
    Set<OccupancyResource> delegated = new HashSet<>();
    for (SignalBox other : boxes.values()) {
      if (other == box || other.duty == null || !other.operator.equals(box.operator)) {
        continue;
      }
      ZoneMap inner = map(other);
      if (nested(box, full, other, inner)) {
        delegated.addAll(inner.resources());
      }
    }
    ZoneMap result = delegated.isEmpty() ? full : full.without(delegated);
    owned.put(box, result);
    return result;
  }

  /**
   * {@code inner} 那座楼的区嵌在 {@code outer} 那座楼的区里（站场被截断时按成员判，见 {@link ZoneMap#nests(ZoneMap, Set,
   * Set)}）。
   */
  private boolean nested(SignalBox outer, ZoneMap outerMap, SignalBox inner, ZoneMap innerMap) {
    if (outerMap == null || innerMap == null) {
      return false;
    }
    return outerMap.nests(innerMap, membersOf(outer), membersOf(inner));
  }

  private Set<YardArea.Member> membersOf(SignalBox box) {
    return zoneOf(box.operator, box.zone).map(zone -> Set.copyOf(zone.members())).orElse(Set.of());
  }

  /** 这座信号楼让出去的小区（嵌在里面、正有人值守），只列最外层的（小区里再套的更小的区不另列），给控制台围出来。 */
  List<SignalboxState.Delegated> delegatedFrom(SignalBox box) {
    ZoneMap full = map(box);
    if (full == null) {
      return List.of();
    }
    List<SignalBox> manned = new ArrayList<>();
    for (SignalBox other : boxes.values()) {
      if (other != box
          && other.duty != null
          && other.operator.equals(box.operator)
          && nested(box, full, other, map(other))) {
        manned.add(other);
      }
    }
    List<SignalboxState.Delegated> out = new ArrayList<>();
    for (SignalBox other : manned) {
      ZoneMap inner = map(other);
      boolean outermost =
          manned.stream().noneMatch(o -> o != other && nested(o, map(o), other, inner));
      if (!outermost) {
        continue;
      }
      Optional<TransientZones.Entry> seat = transients.entry(other.operator, other.zone);
      out.add(
          seat.isPresent()
              ? new SignalboxState.Delegated(
                  shortStationNames(other.operator, seat.get().zone().members()),
                  other.duty.playerName,
                  inner.area().nodes(),
                  java.util.OptionalInt.of(seat.get().seq()))
              : new SignalboxState.Delegated(
                  zoneName(other), other.duty.playerName, inner.area().nodes()));
    }
    return out;
  }

  /** 有人上岗、下岗：各信号楼实际管的范围跟着变，本拍的范围与占用索引都重算。 */
  private void ownershipChanged() {
    ownedTick = Long.MIN_VALUE;
    holdingsTick = Long.MIN_VALUE;
    boxes.values().forEach(this::invalidate);
  }

  /**
   * 控制区资源：图快照换了或成员改了就重推；推不出来时为空（闸对这片放行）。第一次推时在各世界的图里找成员。
   *
   * @param box 信号楼
   */
  /** 站场推到节点上限被截断：闸与站场图只覆盖推进来的部分，记一笔便于排查（控制区宜拆小）。 */
  private void noteTruncated(SignalBox box) {
    if (box.map != null && box.map.area().truncated()) {
      debug.accept(
          "SIGNALLER_ZONE_TRUNCATED box="
              + box.label()
              + " nodes="
              + box.map.area().nodes().size());
    }
  }

  ZoneMap map(SignalBox box) {
    Optional<SignallerWorld.Zone> zone = zoneOf(box.operator, box.zone);
    if (zone.isEmpty()) {
      box.map = null;
      return null;
    }
    List<YardArea.Member> members = zone.get().members();
    if (box.worldId != null) {
      RailGraph graph = world.graph(box.worldId).orElse(null);
      if (graph == null) {
        box.map = null;
        return null;
      }
      if (box.map != null && box.map.graph() == graph && members.equals(box.mapMembers)) {
        return box.map;
      }
      box.map =
          YardArea.of(graph, box.operator, members).map(a -> ZoneMap.of(graph, a)).orElse(null);
      box.mapMembers = members;
      holdingsTick = Long.MIN_VALUE;
      noteTruncated(box);
      return box.map;
    }
    for (Map.Entry<UUID, RailGraph> entry : world.graphs().entrySet()) {
      Optional<YardArea> area = YardArea.of(entry.getValue(), box.operator, members);
      if (area.isPresent()) {
        box.worldId = entry.getKey();
        box.map = ZoneMap.of(entry.getValue(), area.get());
        box.mapMembers = members;
        holdingsTick = Long.MIN_VALUE;
        noteTruncated(box);
        return box.map;
      }
    }
    return null;
  }

  /**
   * 这次申请走的是哪条进路：入口按申请的资源认，股道按交路展开认。
   *
   * @param requested 按路径顺序的申请资源
   */
  private Optional<SignalBox.Route> routeOf(
      SignalBox box, ZoneMap map, String trainName, Collection<OccupancyResource> requested) {
    Optional<RouteAhead> ahead = ahead(map, trainName);
    // 车库出车、区内折返的车从区内起步：没有入口，以申请里第一条区内区间代替
    Optional<EdgeId> entry =
        map.entryOf(requested)
            .or(() -> ahead.flatMap(RouteAhead::entry))
            .or(() -> map.startOf(requested));
    return entry.map(
        edge -> new SignalBox.Route(edge, target(trainName, ahead.flatMap(RouteAhead::target))));
  }

  /** 列车前方这条进路（入口与股道）；认不出入口时为空。 */
  Optional<SignalBox.Route> routeAhead(ZoneMap map, String trainName) {
    if (map == null) {
      return Optional.empty();
    }
    Optional<RouteAhead> ahead = ahead(map, trainName);
    return ahead
        .flatMap(RouteAhead::entry)
        .map(
            entry ->
                new SignalBox.Route(entry, target(trainName, ahead.flatMap(RouteAhead::target))));
  }

  /**
   * 进路认的股道：{@code DYNAMIC:} 停站要去的是暂定股道，每列车都可能不同，规整为候选里的第一条，同一站的动态停站算同一条进路（自动通过因此命中得上）。
   *
   * @param trainName 列车名
   * @param target 区内第一条要到的股道
   */
  private Optional<NodeId> target(String trainName, Optional<NodeId> target) {
    if (target.isEmpty()) {
      return target;
    }
    try {
      Optional<SignallerPlatformDesk.Options> options = world.platforms().options(trainName);
      if (options.isPresent() && options.get().offers(target.get())) {
        return Optional.of(options.get().candidates().get(0));
      }
    } catch (RuntimeException ex) {
      debug.accept("SIGNALLER_PLATFORM_OPTIONS_FAILED train=" + trainName + " error=" + ex);
    }
    return target;
  }

  /** 列车前方在控制区里要走的路；没有进度或交路时为空。 */
  Optional<RouteAhead> ahead(ZoneMap map, String trainName) {
    String key = key(trainName);
    for (RouteProgressRegistry.RouteProgressEntry entry : world.progress().values()) {
      if (!key.equals(key(entry.trainName()))) {
        continue;
      }
      Optional<RouteDefinition> route =
          entry.routeUuid() == null ? Optional.empty() : world.route(entry.routeUuid());
      if (route.isEmpty()) {
        return Optional.empty();
      }
      Optional<RouteAhead.DynamicStop> dynamic = Optional.empty();
      try {
        dynamic =
            world
                .platforms()
                .options(entry.trainName())
                .flatMap(
                    options ->
                        options
                            .current()
                            .map(node -> new RouteAhead.DynamicStop(options.stopIndex(), node)));
      } catch (RuntimeException ex) {
        debug.accept("SIGNALLER_PLATFORM_OPTIONS_FAILED train=" + trainName + " error=" + ex);
      }
      return Optional.of(RouteAhead.of(map, entry, route.get(), dynamic, finder));
    }
    return Optional.empty();
  }

  Optional<SignalBox> dutyOf(UUID player) {
    if (player == null) {
      return Optional.empty();
    }
    for (SignalBox box : boxes.values()) {
      if (box.duty != null && box.duty.player.equals(player)) {
        return Optional.of(box);
      }
    }
    return Optional.empty();
  }

  String zoneName(SignalBox box) {
    return zoneOf(box.operator, box.zone).map(SignallerWorld.Zone::name).orElse(box.zone);
  }

  void invalidate(SignalBox box) {
    states.remove(boxKey(box.operator, box.zone));
    dirty = true;
  }

  boolean stale(SignalBox.Waiting waiting, Instant now) {
    return now.isAfter(waiting.lastSeen.plus(WAITING_STALE));
  }

  private SignalBox box(SignallerWorld.Zone zone) {
    return boxes.computeIfAbsent(
        boxKey(zone.operator(), zone.code()),
        ignored ->
            new SignalBox(
                zone.operator().toUpperCase(Locale.ROOT), zone.code().toUpperCase(Locale.ROOT)));
  }

  static String key(String trainName) {
    if (trainName == null || trainName.isBlank()) {
      return "";
    }
    return TrainNameNormalizer.normalizeKey(trainName);
  }

  static String boxKey(String operator, String zone) {
    return (operator == null ? "" : operator.trim().toUpperCase(Locale.ROOT))
        + ":"
        + (zone == null ? "" : zone.trim().toUpperCase(Locale.ROOT));
  }

  /**
   * 一列车在控制区里的占用。
   *
   * @param moving 有行车占用（进路锁闭或车身所在）；只有保护占用时为 false
   */
  record Presence(boolean moving) {
    static Presence merge(Presence a, Presence b) {
      return new Presence(a.moving() || b.moving());
    }
  }

  /**
   * 请求上岗：点了哪座楼的哪块控制台。
   *
   * @param box 信号楼键
   * @param console 控制台位置
   * @param at 点的时刻
   * @param screen 点的屏幕（中心工位用）；不知道时为空
   * @param split 在工位上请求分一片（大区有人值守时）
   */
  private record DutyRequest(
      String box, SignalBox.ConsoleSpot console, Instant at, UUID screen, boolean split) {}

  private record CachedState(long tick, SignalboxState state) {}

  static final long REQUEST_TTL_SECONDS = 60;

  /** 当前时刻（给控制台动作）。 */
  Instant now() {
    return clock.get();
  }

  /** 给测试：拿到信号楼。 */
  Optional<SignalBox> boxFor(String operator, String zone) {
    return Optional.ofNullable(boxes.get(boxKey(operator, zone)));
  }

  /** 给控制台动作：设一次选择（列车键）。 */
  void select(SignalBox box, String key) {
    box.selected = key;
  }

  /** 给控制台动作：记下改停股道的列车。 */
  void choosePlatform(SignalBox box, String trainName, NodeId platform) {
    try {
      switch (world.platforms().choose(trainName, platform)) {
        case CHOSEN -> {
          box.platformChoices.add(key(trainName));
          examine(box, SignallerExaminer.Event.PLATFORM_CHANGED);
        }
        case ROUTE_LOCKED -> notice(
            box, SignalboxState.NoticeKind.PLATFORM_LOCKED, Optional.of(trainName));
        case UNAVAILABLE -> notice(
            box, SignalboxState.NoticeKind.PLATFORM_UNAVAILABLE, Optional.of(trainName));
      }
    } catch (RuntimeException ex) {
      debug.accept("SIGNALLER_PLATFORM_CHOOSE_FAILED train=" + trainName + " error=" + ex);
    }
  }
}
