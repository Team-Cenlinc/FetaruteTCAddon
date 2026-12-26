package org.fetarute.fetaruteTCAddon.drive.guard;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import com.bergerkiller.bukkit.tc.controller.MinecartMemberStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.fetarute.fetaruteTCAddon.api.drive.GuardApi;
import org.fetarute.fetaruteTCAddon.api.event.GuardDepartureSignalEvent;
import org.fetarute.fetaruteTCAddon.api.event.GuardDutyEndedEvent;
import org.fetarute.fetaruteTCAddon.api.event.GuardDutyStartEvent;
import org.fetarute.fetaruteTCAddon.api.event.GuardEmergencyStopEvent;
import org.fetarute.fetaruteTCAddon.api.event.GuardIncidentReportEvent;
import org.fetarute.fetaruteTCAddon.api.event.GuardStopWorkedEvent;
import org.fetarute.fetaruteTCAddon.api.event.GuardTaskClaimEvent;
import org.fetarute.fetaruteTCAddon.api.event.GuardTaskFinishedEvent;
import org.fetarute.fetaruteTCAddon.api.event.GuardTripScoredEvent;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteTerminals;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverStationStop;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverStationStop.Phase;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.StopAlignment;
import org.fetarute.fetaruteTCAddon.drive.DriveConfig;
import org.fetarute.fetaruteTCAddon.drive.crew.CallReason;
import org.fetarute.fetaruteTCAddon.drive.crew.CallResult;
import org.fetarute.fetaruteTCAddon.drive.crew.CrewDuty;
import org.fetarute.fetaruteTCAddon.drive.crew.SignallerCallDialog;
import org.fetarute.fetaruteTCAddon.drive.crew.SignallerCalls;
import org.fetarute.fetaruteTCAddon.drive.driver.DriveRewards;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverControlRegistry;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverDoorSide;
import org.fetarute.fetaruteTCAddon.drive.driver.EmergencyBrakeAction;
import org.fetarute.fetaruteTCAddon.drive.driver.record.DriveTaskRecord;
import org.fetarute.fetaruteTCAddon.drive.driver.score.ScoreRules;
import org.fetarute.fetaruteTCAddon.drive.driver.task.DriverTask;
import org.fetarute.fetaruteTCAddon.drive.driver.task.DriverTaskManager;
import org.fetarute.fetaruteTCAddon.drive.driver.task.PickupSpot;
import org.fetarute.fetaruteTCAddon.drive.driver.task.TaskBoardEntries;
import org.fetarute.fetaruteTCAddon.drive.driver.task.TaskBoardHolder;
import org.fetarute.fetaruteTCAddon.drive.driver.task.TaskKey;
import org.fetarute.fetaruteTCAddon.drive.hud.DriveSidebar;
import org.fetarute.fetaruteTCAddon.drive.hud.DriveSidebarRows;
import org.fetarute.fetaruteTCAddon.drive.inventory.ClientClock;
import org.fetarute.fetaruteTCAddon.drive.inventory.CrewHotbar;
import org.fetarute.fetaruteTCAddon.drive.inventory.HotbarRewriter;
import org.fetarute.fetaruteTCAddon.drive.inventory.InputSignal;
import org.fetarute.fetaruteTCAddon.drive.inventory.UseClicks;
import org.fetarute.fetaruteTCAddon.drive.menu.DriveDoors;
import org.fetarute.fetaruteTCAddon.drive.seat.CabSeatKey;
import org.fetarute.fetaruteTCAddon.drive.seat.CabSeats;
import org.fetarute.fetaruteTCAddon.drive.seat.CabSeatsMemo;
import org.fetarute.fetaruteTCAddon.drive.seat.SeatBinding;
import org.fetarute.fetaruteTCAddon.drive.seat.SeatLocator;
import org.fetarute.fetaruteTCAddon.drive.session.ManagedTrains;
import org.fetarute.fetaruteTCAddon.drive.session.SeatExitGuard;
import org.fetarute.fetaruteTCAddon.drive.session.SplitChoices;
import org.fetarute.fetaruteTCAddon.drive.sound.DriveCue;
import org.fetarute.fetaruteTCAddon.drive.sound.DriveSounds;
import org.fetarute.fetaruteTCAddon.interlink.ServerIdentity;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;

/**
 * 车掌值乘：上岗、离岗，每 tick 推进站停作业（开关门、监视、出发确认、发车铃），快捷栏按钮、菜单与侧边栏提示。
 *
 * <p>车掌坐车尾驾驶室，站台把停站交给他（{@link GuardLink}）；他开关门、回报车门，站台在等发车那一步问他是否还扣着。驾驶员那边的提示与铃声经 {@link
 * DriverSide} 转达。主线程入口都在服务器主线程调用；{@link #rewriterFor}、{@link #menuTopSize} 与 {@link #onInput}
 * 运行在网络线程。
 */
public final class GuardSessionManager implements CrewHotbar {

  /** 驾驶员那边：找这列车的驾驶员、给他提示。由驾驶会话管理器实现。 */
  public interface DriverSide {
    /** 这列车上的驾驶员（人工或 ATO，按当前车名）；没有时为空。 */
    Optional<UUID> driverOf(String trainName);

    /** 这名驾驶员是否在 ATO。 */
    boolean driverAto(UUID driverId);

    /** 给驾驶员一条动作栏提示（停留一会儿，不被驾驶 HUD 覆盖），可带提示音。 */
    void notifyDriver(UUID driverId, String key, Map<String, String> values, DriveCue cue);

    /** 快捷栏数据包改写已就绪（BKCommonLib 监听注册成功）。 */
    boolean hotbarReady();

    /**
     * 车掌呼叫信号员：与驾驶员共用去处与重复呼叫的合并（{@link SignallerCalls}）。
     *
     * @param guardId 车掌
     * @param trainName 车掌值乘的列车（当前车名）
     * @param reason 原因
     * @return 有没有人接，没人接时的原因
     */
    SignallerCalls.Outcome callSignaller(UUID guardId, String trainName, CallReason reason);

    /**
     * 车掌按了两短铃（或菜单的呼叫按钮）而车上没有驾驶员：弹框选原因还是直接呼叫，与驾驶员同一套（见 {@link SignallerCalls#buzz}）。
     *
     * @param guardId 车掌
     * @param trainName 车掌值乘的列车（当前车名）
     * @param stopped 列车停着
     */
    void buzzSignaller(
        UUID guardId,
        String trainName,
        boolean stopped,
        SignallerCalls.Ask ask,
        SignallerCalls.Reply reply);

    /** 列车此刻正停在人工控制的控制区入口，等信号员排列进路（侧边栏据此提示怎么呼叫信号员）。 */
    boolean signallerWaiting(String trainName);

    /** 这列车的驾驶员亲手开着车门（人工驾驶）。 */
    boolean driverDoorsOpen(String trainName);

    /** 让调度立即重算这列车的信号（解除紧急停车后起步）。 */
    void refreshSignal(MinecartGroup group);

    /**
     * 车掌拉下紧急停车：人工驾驶的驾驶员的手柄拨到 EB（等同驾驶员自己拉 EB，不记防护介入），停稳后由驾驶员缓解。
     *
     * @return 这列车由人工驾驶的驾驶员控车、已拨到 EB
     */
    boolean emergencyByGuard(String trainName);

    /** 这列车的紧急制动减速度（格/秒²），与驾驶员拨到 EB 时同一口径：车种减速度乘紧急制动倍数。 */
    double emergencyDecelBps2(MinecartGroup group);

    /** 这列车有驾驶员（人工或 ATO）时车掌换端看的发车端（见 {@link GuardCabChange#fromDriver}）；没有驾驶员时为空。 */
    Optional<GuardCabChange.Outlook> driverOutlook(MinecartGroup group);

    /** 列车停在终点站待命（登记了待命、派车还没放行）。 */
    boolean atLayover(String trainName);

    /** 终点站待命的列车下一趟由哪一端发车（要查线路图）；分不出时为 {@link CabSeats.Departure#EITHER}。 */
    CabSeats.Departure layoverDeparture(MinecartGroup group);

    /**
     * 车掌被直接送进要换到的那一端（换端超时、点了传送入座）：驾驶员也在换端、要去另一头时一起送进发车端。驾驶员坐在车掌要去的那一端时先请下来，车掌入座后再送驾驶员。
     *
     * @param guardEnd 车掌要换到的那一端
     * @param seatGuard 送车掌入座
     * @return 车掌是否已入座
     */
    boolean moveWithGuard(String trainName, CabSeats.End guardEnd, BooleanSupplier seatGuard);

    /** 列车此刻跑的车次（按时刻表的列车分配）；不按时刻表运行时为空。 */
    Optional<TaskKey> tripOf(String trainName);

    /** 列车此刻有驾驶员在人工驾驶（ATO 不算）：车掌这时做的站与走的里程有同车加成。 */
    boolean drivenManually(String trainName);

    /** 车次的交路代码；查不到时为空串。 */
    String routeCodeOf(TaskKey key);

    /**
     * 发车掌一趟的奖励，并在成绩单后说明发了多少（玩家不在线时只发钱币、不说明）。
     *
     * @param forfeited 判为未完成：不发，只说明不发
     */
    void payGuard(UUID playerId, String playerName, DriveRewards.Reward reward, boolean forfeited);

    /** 写一条驾驶记录（后台写库）。 */
    void saveRecord(DriveTaskRecord record);

    /** 这名驾驶员收到发车信号后要不要回一短：simulation 级人工驾驶。 */
    boolean ackRequired(UUID driverId);

    /** 驾驶员没在时限内回一短：记一次漏确认。 */
    void missedAck(UUID driverId);

    /** 列车按交路进度的下一个停靠站（与乘客 HUD 同一口径）；展示层未启用或查不到时为空。 */
    Optional<String> nextStationOf(MinecartGroup group);

    /** 信号楼令这列车越过的站（与乘客 HUD 同一口径）；没有越站令、展示层未启用或查不到时为空。 */
    default Optional<String> skipOrderOf(MinecartGroup group) {
      return Optional.empty();
    }

    /** 担当这一班的列车与它最近停过的停靠序号；还没对上列车时为空。 */
    Optional<TripTrain> trainForTrip(TaskKey key);

    /** 列车正在停站（站台停站计时中或挂着发车门控）。 */
    boolean dwelling(String trainName);

    /** 始发站扣车等人的时限：与驾驶员接车相同（等 pickup-wait-seconds，且不晚于票据作废之前）。 */
    Instant pickupDeadline(Instant now, Instant plannedDeparture);

    /**
     * 传送到列车某一端驾驶室旁边（不塞进座位）。
     *
     * @return 给玩家的提示语言键
     */
    String teleportBesideCab(Player player, String trainName, CabSeats.End end);
  }

  /**
   * 担当一班车的列车。
   *
   * @param trainName 车名
   * @param lastStopSequence 最近停过的停靠序号；还没停过为 -1
   */
  public record TripTrain(String trainName, int lastStopSequence) {}

  /** 上岗的结果。 */
  public enum StartOutcome {
    STARTED,
    DISABLED,
    UNAVAILABLE,
    ALREADY_ON_DUTY,
    /** 玩家在驾驶，或领了还没结束的驾驶任务。 */
    DRIVING,
    /** 玩家正在值守信号楼。 */
    SIGNALLER_ON_DUTY,
    /** 玩家正在当站长。 */
    STATION_MASTER_ON_DUTY,
    INSPECTOR_ON_DUTY,
    BAD_GAME_MODE,
    NOT_SEATED,
    NOT_MANAGED,
    NOT_TAIL_CAB,
    GUARD_PRESENT,
    CURSOR_NOT_EMPTY,
    /** 驾驶员亲手开着车门：等他关好再上岗，否则车门由谁回报会乱。 */
    DRIVER_DOORS_OPEN,
    /** 被 {@link GuardDutyStartEvent} 取消。 */
    CANCELLED
  }

  /** 异常情况报告的原因。 */
  public enum IncidentReason {
    /** 夹人夹物。 */
    CAUGHT,
    /** 上下车拥挤。 */
    CROWDED,
    /** 乘客求助。 */
    PASSENGER,
    /** 设备异常。 */
    EQUIPMENT
  }

  /** 侧边栏的“提示”一行显示多久（tick）。 */
  private static final long NOTICE_HOLD_TICKS = 60L;

  /** 侧边栏“提示”一行的标签。 */
  private static final String NOTICE_LABEL = "drive.guard.sidebar.label.notice";

  /** 侧边栏“演练”一行的标签。 */
  private static final String DRILL_LABEL = "drive.guard.sidebar.label.drill";

  /** 侧边栏“信号员”一行的标签。 */
  private static final String SIGNALLER_LABEL = "drive.guard.sidebar.label.signaller";

  /** 呼叫信号员的结果提示（{@code <前缀>.<结果>}）。 */
  static final String SIGNALLER_CALL_KEYS = "drive.guard.signaller";

  /** 侧边栏与常驻提示的刷新间隔。 */
  private static final int DISPLAY_INTERVAL_TICKS = 10;

  /** 右键按住时客户端连续发包：相隔超过这么久（毫秒，按客户端时钟量）才算新按下（发车铃以外的按钮按一下只算一次）。 */
  private static final long FRESH_PRESS_GAP_MILLIS =
      BuzzerPress.RELEASE_GAP_TICKS * ClientClock.MILLIS_PER_TICK;

  /** 结束值乘的第一次点击之后，多久内再点一次才结束。 */
  private static final long END_CONFIRM_TICKS = 60L;

  private final Plugin plugin;
  private final DriverControlRegistry registry;
  private final DriveSounds sounds;
  private final LocaleManager locale;
  private final Supplier<DriveConfig> config;
  private final Supplier<ConfigManager.AutoStationSettings> chime;
  private final DriverSide drivers;
  private final DriveSidebar sidebar;
  private final Map<UUID, GuardSession> sessions = new ConcurrentHashMap<>();
  private final Map<UUID, Long> lastUseMillis = new ConcurrentHashMap<>();
  private final Map<UUID, BuzzerPress> driverPresses = new ConcurrentHashMap<>();
  private final PendingAcks pendingAcks = new PendingAcks();
  private final GuardTasks tasks = new GuardTasks();
  private final GuardTips tips;
  private final GuardSeatReach reach;
  private final ClientClock clock;

  /** 在岗登记：开始值乘或领任务前问玩家是否在担任别的角色。 */
  private final CrewDuty crew;

  /** 给公开 API 的快照：任务、值乘、按车名找车掌（车名小写）。主线程刷新，任意线程读。 */
  private volatile Map<UUID, GuardApi.TaskView> taskViews = Map.of();

  private volatile Map<UUID, GuardApi.DutyView> dutyViews = Map.of();
  private volatile Map<String, UUID> guardByTrain = Map.of();
  private BukkitTask task;
  private long tickCounter;
  private GuardExaminer examiner = GuardExaminer.NONE;

  public GuardSessionManager(
      Plugin plugin,
      DriverControlRegistry registry,
      DriveSounds sounds,
      LocaleManager locale,
      Supplier<DriveConfig> config,
      Supplier<ConfigManager.AutoStationSettings> chime,
      DriverSide drivers,
      ClientClock clock,
      CrewDuty crew) {
    this.plugin = Objects.requireNonNull(plugin, "plugin");
    this.registry = Objects.requireNonNull(registry, "registry");
    this.sounds = Objects.requireNonNull(sounds, "sounds");
    this.locale = Objects.requireNonNull(locale, "locale");
    this.config = Objects.requireNonNull(config, "config");
    this.chime = Objects.requireNonNull(chime, "chime");
    this.drivers = Objects.requireNonNull(drivers, "drivers");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.crew = Objects.requireNonNull(crew, "crew");
    this.sidebar = new DriveSidebar(locale);
    this.tips = new GuardTips(plugin, locale, sounds);
    this.reach = new GuardSeatReach(plugin);
    tasks.setBeforeClaim(task -> callEvent(new GuardTaskClaimEvent(GuardViews.of(task))));
  }

  /** 清掉这名玩家出过的车掌提示，下次值乘时从头再提示一遍（与驾驶提示一起由 /fta drive tutorial reset 重置）。 */
  public void resetTips(Player player) {
    tips.reset(player);
  }

  /** 接上车掌考法的考官（驾驶证服务）。 */
  public void setExaminer(GuardExaminer examiner) {
    this.examiner = examiner == null ? GuardExaminer.NONE : examiner;
  }

  /** 车掌任务（任务板领取与插件派出）。 */
  public GuardTasks tasks() {
    return tasks;
  }

  // ---- 查询 ----

  /** 车掌功能此刻能用：配置开着、快捷栏数据包改写已就绪。 */
  public boolean available() {
    return config.get().guard().enabled() && drivers.hotbarReady();
  }

  /** 玩家是否在当车掌。 */
  public boolean isOnDuty(UUID playerId) {
    return playerId != null && sessions.containsKey(playerId);
  }

  public Optional<GuardSession> sessionOf(UUID playerId) {
    return Optional.ofNullable(playerId == null ? null : sessions.get(playerId));
  }

  /** 有车掌在值乘。 */
  public boolean anyOnDuty() {
    return !sessions.isEmpty();
  }

  /** 全部值乘中的车掌。 */
  public List<GuardSession> sessions() {
    return new ArrayList<>(sessions.values());
  }

  /** 解编时车上的车掌：拆之前等这一站开过门，拆开后请车掌选继续值乘哪一段。 */
  public org.fetarute.fetaruteTCAddon.coupler.DecoupleCrew decoupleCrew() {
    return decoupleCrew;
  }

  /** 这列车上的车掌（按当前车名）。 */
  public Optional<GuardSession> guardOfTrain(String trainName) {
    return registry
        .guardOfName(trainName)
        .map(link -> sessions.get(link.playerId()))
        .filter(Objects::nonNull);
  }

  // ---- 网络线程入口 ----

  /** 车掌的快捷栏改写规则；不是车掌时为空。 */
  @Override
  public Optional<HotbarRewriter<ItemStack>> rewriterFor(UUID playerId) {
    return Optional.ofNullable(sessions.get(playerId)).map(GuardSession::rewriter);
  }

  /** 车掌打开着的菜单上半部分的槽位数；没有打开时为 0。 */
  @Override
  public int menuTopSize(UUID playerId) {
    GuardSession session = sessions.get(playerId);
    return session == null ? 0 : session.menuTopSize();
  }

  /** 车掌的按键（数据包层截获）。 */
  @Override
  public void onInput(Player player, InputSignal signal) {
    UUID id = player.getUniqueId();
    switch (signal) {
      case SWAP_HANDS -> Bukkit.getScheduler().runTask(plugin, () -> openMenu(player));
      case USE, USE_ON_BLOCK, USE_ENTITY -> {
        // 按下的时刻在收到数据包时按客户端时钟读：网络抖动、丢包重传、主线程卡住都不会把按住当成松开。
        // 选中的是哪一格留到主线程上看：切换快捷栏的数据包那时已经处理过。
        long now = clock.now(id);
        Long previous = lastUseMillis.put(id, now);
        if (UseClicks.sameClick(previous, now)) {
          // 同一次右键客户端会连发几个包（对着实体或方块一个，再加一个使用）：只算一次
          return;
        }
        boolean fresh = UseClicks.fresh(previous, now, FRESH_PRESS_GAP_MILLIS);
        boolean entity = signal == InputSignal.USE_ENTITY;
        boolean clientHeld = heldByClient(signal);
        Bukkit.getScheduler().runTask(plugin, () -> onUse(player, fresh, entity, clientHeld, now));
      }
      case RELEASE_USE -> {
        // 松开之后的下一个右键一定是新按下的：不与松开之前的包算作同一次右键
        lastUseMillis.remove(id);
        long now = clock.now(id);
        Bukkit.getScheduler().runTask(plugin, () -> onUseReleased(player, now));
      }
      default -> Bukkit.getScheduler().runTask(plugin, player::updateInventory);
    }
  }

  // ---- 上岗与离岗 ----

  /** 让坐在车尾驾驶室的玩家上岗当车掌。 */
  public StartOutcome start(Player player) {
    return start(player, null);
  }

  /**
   * 上岗。
   *
   * @param layoverDeparture 始发站扣着的终点站待命车下一趟的发车端：车掌坐它的另一头（分不出时两头都行）；为空时坐车尾驾驶室
   */
  private StartOutcome start(Player player, CabSeats.Departure layoverDeparture) {
    DriveConfig current = config.get();
    UUID id = player.getUniqueId();
    if (!current.guard().enabled()) {
      return StartOutcome.DISABLED;
    }
    if (!drivers.hotbarReady()) {
      return StartOutcome.UNAVAILABLE;
    }
    if (sessions.containsKey(id)) {
      return StartOutcome.ALREADY_ON_DUTY;
    }
    Optional<CrewDuty.Role> other = crew.busyOtherThan(id, CrewDuty.Role.GUARD);
    if (other.isPresent()) {
      return switch (other.get()) {
        case SIGNALLER -> StartOutcome.SIGNALLER_ON_DUTY;
        case STATION_MASTER -> StartOutcome.STATION_MASTER_ON_DUTY;
        case INSPECTOR -> StartOutcome.INSPECTOR_ON_DUTY;
        default -> StartOutcome.DRIVING;
      };
    }
    if (!gameModeAllowed(player.getGameMode(), current)) {
      return StartOutcome.BAD_GAME_MODE;
    }
    // 光标上有物品时关闭界面会把它塞回背包：车掌的快捷栏与驾驶员一样对背包只读，拒绝上岗。
    if (!player.getItemOnCursor().getType().isAir()) {
      return StartOutcome.CURSOR_NOT_EMPTY;
    }
    Optional<SeatBinding> seat = SeatLocator.locate(player);
    Optional<MinecartGroup> group = seat.flatMap(s -> SeatLocator.findGroup(s.trainName()));
    if (seat.isEmpty() || group.isEmpty()) {
      return StartOutcome.NOT_SEATED;
    }
    MinecartGroup train = group.get();
    if (!ManagedTrains.isFtaManaged(train.getProperties())) {
      return StartOutcome.NOT_MANAGED;
    }
    CabSeats cabs = SeatLocator.cabSeats(train, current.driver().cabSeatNames());
    CabSeats.End end = cabs.endOf(seat.get());
    if (!(layoverDeparture == null
        ? guardCab(end, train.size())
        : layoverCab(end, layoverDeparture, train.size()))) {
      return StartOutcome.NOT_TAIL_CAB;
    }
    if (registry.guardOf(train.getProperties()).isPresent()) {
      return StartOutcome.GUARD_PRESENT;
    }
    if (drivers.driverDoorsOpen(train.getProperties().getTrainName())) {
      return StartOutcome.DRIVER_DOORS_OPEN;
    }
    Optional<CabSeatKey> key = CabSeatKey.of(train, seat.get());
    if (key.isEmpty()) {
      return StartOutcome.NOT_SEATED;
    }
    if (!callEvent(
        new GuardDutyStartEvent(
            id,
            seat.get().trainName(),
            matchingClaim(id, seat.get().trainName()).map(GuardViews::of)))) {
      return StartOutcome.CANCELLED;
    }
    GuardLink link =
        new GuardLink(
            id,
            seat.get().trainName(),
            train.getProperties(),
            current.guard(),
            Bukkit::getCurrentTick);
    registry.bindGuard(train.getProperties(), link);
    GuardSession session =
        new GuardSession(
            id,
            player.getName(),
            link,
            key.get(),
            seat.get(),
            new BuzzerPress(current.guard().buzzerLongTicks(), current.guard().buzzerDoubleTicks()),
            Bukkit.getCurrentTick());
    TaskKey trip = drivers.tripOf(seat.get().trainName()).orElse(null);
    session.setTrip(
        new GuardTrip(trip, trip == null ? "" : drivers.routeCodeOf(trip), Instant.now()));
    sessions.put(id, session);
    tips.onDuty(player);
    attachTask(player, session, seat.get().trainName());
    refreshHotbar(player, session, true);
    ensureTask();
    drivers
        .driverOf(link.currentTrainName())
        .ifPresent(
            driver ->
                drivers.notifyDriver(
                    driver,
                    "drive.guard.driver.on-duty",
                    Map.of("guard", player.getName()),
                    DriveCue.BUZZER));
    return StartOutcome.STARTED;
  }

  /** 始发站终点站待命车上车掌坐哪一端：下一趟发车端的另一头；分不出发车端或单节车时两头的驾驶室都行。 */
  static boolean layoverCab(CabSeats.End end, CabSeats.Departure departure, int memberCount) {
    if (memberCount <= 1 || departure == CabSeats.Departure.EITHER) {
      return end != CabSeats.End.NONE;
    }
    return end == GuardCabChange.guardEnd(departure);
  }

  /** 玩家已领、还没上岗、列车就是这一列（始发站扣着的、或对上这一班的）或它正跑着这一班的车掌任务。 */
  private Optional<GuardTask> matchingClaim(UUID playerId, String trainName) {
    return tasks
        .activeTaskOf(playerId)
        .filter(task -> task.state() == GuardTask.State.CLAIMED)
        .filter(
            task ->
                trainName.equalsIgnoreCase(Objects.requireNonNullElse(task.heldTrain(), ""))
                    || trainName.equalsIgnoreCase(Objects.requireNonNullElse(task.trainName(), ""))
                    || drivers.tripOf(trainName).filter(task.key()::equals).isPresent());
  }

  /** 上岗时接上自己领的这一班车掌（见 {@link #matchingClaim}）。 */
  private void attachTask(Player player, GuardSession session, String trainName) {
    Optional<GuardTask> claimed = matchingClaim(session.playerId(), trainName);
    if (claimed.isEmpty()) {
      return;
    }
    GuardTask task = claimed.get();
    task.start(trainName);
    session.setTask(task);
    player.sendMessage(
        locale.component(
            "drive.guard.task.on-duty",
            Map.of("trip", task.key().tripCode(), "station", task.stationName())));
  }

  /** 车掌所坐的这一端能不能当车掌座：车尾端的驾驶室；单节车两头在同一节车里，坐另一头的驾驶室即可。 */
  static boolean guardCab(CabSeats.End end, int memberCount) {
    return end == CabSeats.End.TAIL || (memberCount <= 1 && end == CabSeats.End.HEAD);
  }

  static boolean gameModeAllowed(GameMode mode, DriveConfig current) {
    return mode == GameMode.SURVIVAL
        || mode == GameMode.ADVENTURE
        || (mode == GameMode.CREATIVE && current.allowCreativeMode());
  }

  /** 结束值乘：车掌开着的门随之关上，车门交还驾驶员或站台。 */
  public void stop(UUID playerId, GuardSession.EndReason reason) {
    stop(
        playerId,
        reason,
        reason.name(),
        "drive.guard.end." + reason.name().toLowerCase(java.util.Locale.ROOT).replace('_', '-'));
  }

  /**
   * 结束值乘，任务记录的原因与告诉车掌的话另给（例如信号楼取消车次）。
   *
   * @param taskReason 任务记录里写的原因
   * @param endMessageKey 告诉车掌的语言键（占位符 {@code <stops>}、{@code <timeouts>}）
   */
  public void stop(
      UUID playerId, GuardSession.EndReason reason, String taskReason, String endMessageKey) {
    GuardSession session = sessions.remove(playerId);
    if (session == null) {
      return;
    }
    splitChoices.forget(playerId);
    lastUseMillis.remove(playerId);
    tips.forget(playerId);
    GuardTask dutyTask = session.task();
    // 先把列车交还：扣着的紧急停车与换端扣车解除、车掌登记撤下、开着的门关上，结算出错也不会把列车扣住。
    Optional<MinecartGroup> train = findGroup(session);
    boolean held = session.link().holdsTrain();
    session.link().releaseEmergency();
    session.link().setCabHold(false);
    session.link().setTurnbackPending(false);
    session.cabChange().cancel();
    registry.unbindGuard(session.link());
    train.ifPresent(group -> session.doors().closeAll(session));
    if (held) {
      train.ifPresent(drivers::refreshSignal);
    }
    Player player = Bukkit.getPlayer(playerId);
    try {
      settleDuty(player, session, reason);
    } catch (RuntimeException ex) {
      plugin.getLogger().warning("车掌值乘结算出错 " + session.playerName() + ": " + ex);
    }
    // 任务这一趟没做过作业（没结算）时按结束原因了结。
    // 分行、联挂中途结束时，设了交班站或考试、练习派的任务不算开完（与驾驶员中途结算同一口径）。
    finishTask(
        player,
        session,
        dutyTask == null
            ? GuardTrip.stateFor(reason)
            : GuardTrip.taskStateFor(reason, dutyTask.handoverStopSequence(), dutyTask.source()),
        taskReason);
    if (player != null) {
      reach.update(player, false);
      sidebar.hide(player);
      if (session.menuTopSize() > 0) {
        player.closeInventory();
      }
      player.updateInventory();
      player.sendMessage(
          locale.component(
              endMessageKey,
              Map.of(
                  "stops",
                  String.valueOf(session.link().completedStops()),
                  "timeouts",
                  String.valueOf(session.link().timeoutStops()))));
    } else {
      sidebar.forget(playerId);
    }
    drivers
        .driverOf(session.link().currentTrainName())
        .ifPresent(
            driver ->
                drivers.notifyDriver(
                    driver,
                    "drive.guard.driver.off-duty",
                    Map.of("guard", session.playerName()),
                    null));
    // 车掌离岗：驾驶员不必再回这一声。
    drivers.driverOf(session.link().currentTrainName()).ifPresent(pendingAcks::forget);
    callEvent(
        new GuardDutyEndedEvent(
            playerId,
            session.link().currentTrainName(),
            reason.name(),
            Optional.ofNullable(dutyTask).map(GuardViews::of)));
    // 还有领了没上岗的任务时照常推进（等车、作废）。
    if (sessions.isEmpty() && !tasks.hasActive() && task != null) {
      task.cancel();
      task = null;
    }
  }

  // ---- 分行 ----

  /** 选了改驾后等坐进解下那一段驾驶室的最长 tick 数。 */
  private static final int SPLIT_SEATING_WAIT_TICKS = 10;

  /** 解编站上选继续值乘哪一段。 */
  private final SplitChoices splitChoices = new SplitChoices();

  private final org.fetarute.fetaruteTCAddon.coupler.DecoupleCrew decoupleCrew =
      new org.fetarute.fetaruteTCAddon.coupler.DecoupleCrew() {
        @Override
        public boolean crewed(String trainName) {
          return guardOfTrain(trainName).isPresent();
        }

        @Override
        public boolean readyToSplit(String trainName) {
          // 车掌不在中途结算（留下的一段还是这一趟）：等这一站开过门再拆
          return guardOfTrain(trainName)
              .map(
                  session ->
                      session
                          .link()
                          .stationStop()
                          .map(stop -> stop.phase().doorsOpened())
                          .orElse(true))
              .orElse(true);
        }

        @Override
        public void split(Split split) {
          onDivided(split);
        }

        @Override
        public Optional<Instant> holding(String trainName) {
          return splitChoices.holding(trainName);
        }
      };

  private final org.fetarute.fetaruteTCAddon.coupler.CoupleCrew coupleCrew =
      new org.fetarute.fetaruteTCAddon.coupler.CoupleCrew() {
        @Override
        public void yieldBeforeApproach(Approach approach) {
          // 回程支线车挂上后身份作废：车上的车掌在进站前结束值乘
          guardOfTrain(approach.feederName())
              .ifPresent(session -> stop(session.playerId(), GuardSession.EndReason.COUPLING));
        }

        @Override
        public void coupled(Approach approach) {
          guardOfTrain(approach.trunkName()).ifPresent(GuardSessionManager.this::keepGuardAtTail);
        }

        @Override
        public void notCoupled(Approach approach) {}
      };

  /** 联挂时两车上的车掌（接到联挂服务上）。 */
  public org.fetarute.fetaruteTCAddon.coupler.CoupleCrew coupleCrew() {
    return coupleCrew;
  }

  /** 主干上的车掌：挂上后不在车尾那一端时换到车尾驾驶室。 */
  private void keepGuardAtTail(GuardSession session) {
    Player player = Bukkit.getPlayer(session.playerId());
    Optional<MinecartGroup> merged = findGroup(session);
    if (player == null
        || merged.isEmpty()
        || !updateBinding(session, merged.get())
        || GuardCabChange.endOfCar(session.binding().memberIndex(), merged.get().size())
            == CabSeats.End.TAIL) {
      return;
    }
    player.sendMessage(
        locale.component(
            moveGuardTo(player, session, merged.get(), CabSeats.End.TAIL)
                ? "drive.guard.couple.moved"
                : "drive.guard.couple.seat-failed"));
  }

  /** 拆开了：请车掌在时限内选继续值乘哪一段。 */
  private void onDivided(org.fetarute.fetaruteTCAddon.coupler.DecoupleCrew.Split split) {
    Optional<GuardSession> found = guardOfTrain(split.keptName());
    if (found.isEmpty()) {
      return;
    }
    GuardSession session = found.get();
    splitChoices.open(session.playerId(), split, Instant.now());
    Player player = Bukkit.getPlayer(session.playerId());
    if (player != null) {
      player.sendMessage(
          locale.component(
              "drive.guard.split.offer",
              Map.of(
                  "kept",
                  split.keptLabel(),
                  "detached",
                  split.detachedLabel(),
                  "seconds",
                  String.valueOf(SplitChoices.WINDOW.toSeconds()))));
    }
  }

  /** 选择期限到了结束值乘（防挂机）；还没选列车就开走视为继续值乘留下的一段。 */
  private void tickSplitChoice(Player player, GuardSession session) {
    Optional<SplitChoices.Choice> choice = splitChoices.choiceOf(session.playerId());
    if (choice.isEmpty()) {
      return;
    }
    if (!Instant.now().isBefore(choice.get().deadline())) {
      splitChoices.closeChoice(session.playerId());
      stop(session.playerId(), GuardSession.EndReason.SPLIT_TIMEOUT);
      return;
    }
    if (findGroup(session).filter(MinecartGroup::isMoving).isPresent()) {
      keepAfterSplit(player, session);
    }
  }

  /**
   * 分行后选继续值乘哪一段（{@code /fta guard split keep|switch|end}）。
   *
   * @param raw keep、switch 或 end
   */
  public void chooseSplit(Player player, String raw) {
    UUID playerId = player.getUniqueId();
    Optional<SplitChoices.Option> option = SplitChoices.Option.parse(raw);
    GuardSession session = sessions.get(playerId);
    Optional<SplitChoices.Choice> choice = splitChoices.choiceOf(playerId);
    if (option.isEmpty()) {
      player.sendMessage(locale.component("drive.guard.split.usage"));
      return;
    }
    if (session == null || choice.isEmpty()) {
      player.sendMessage(locale.component("drive.guard.split.not-choosing"));
      return;
    }
    switch (option.get()) {
      case KEEP -> keepAfterSplit(player, session);
      case SWITCH -> switchAfterSplit(player, choice.get());
      case END -> {
        splitChoices.closeChoice(playerId);
        stop(playerId, GuardSession.EndReason.SPLIT_END);
      }
    }
  }

  /** 继续值乘留下的一段：座位随解下的一段分开时送进留下那一段车尾的驾驶室。 */
  private void keepAfterSplit(Player player, GuardSession session) {
    Optional<SplitChoices.Choice> choice = splitChoices.closeChoice(session.playerId());
    Optional<MinecartGroup> kept = findGroup(session);
    if (kept.isPresent()
        && !updateBinding(session, kept.get())
        && !moveGuardTo(player, session, kept.get(), CabSeats.End.TAIL)) {
      // 留下的一段车尾没有空的驾驶座：这一段值乘不下去
      player.sendMessage(locale.component("drive.guard.split.seat-failed"));
      stop(session.playerId(), GuardSession.EndReason.SPLIT_END);
      return;
    }
    choice.ifPresent(
        found ->
            player.sendMessage(
                locale.component(
                    "drive.guard.split.kept", Map.of("segment", found.split().keptLabel()))));
  }

  /** 改为值乘解下的一段：这一段的值乘按做过的站结算后结束，送进解下那一段车掌那一头的驾驶室重新上岗。 */
  private void switchAfterSplit(Player player, SplitChoices.Choice choice) {
    UUID playerId = player.getUniqueId();
    org.fetarute.fetaruteTCAddon.coupler.DecoupleCrew.Split split = choice.split();
    Optional<MinecartGroup> detached = SeatLocator.findGroup(split.detachedName());
    if (detached.isEmpty()) {
      player.sendMessage(locale.component("drive.guard.split.switch-gone"));
      return;
    }
    splitChoices.closeChoice(playerId);
    splitChoices.beginSwitch(
        playerId,
        new SplitChoices.Switch(
            split.detachedName(),
            split.detachedLabel(),
            Optional.empty(),
            false,
            Instant.now().plus(SplitChoices.SWITCH_WINDOW),
            false,
            false));
    stop(playerId, GuardSession.EndReason.SPLIT_SWITCH);
    MinecartGroup group = detached.get();
    CabSeats.Departure departure = drivers.layoverDeparture(group);
    CabSeats.End end = guardEndFor(departure);
    CabSeats cabs = SeatLocator.cabSeats(group, config.get().driver().cabSeatNames());
    if (SeatLocator.enterCab(
            player, group, cabs, end == CabSeats.End.NONE ? CabSeats.End.TAIL : end)
        .isEmpty()) {
      splitChoices.takeSwitch(playerId);
      player.sendMessage(locale.component("drive.guard.split.switch-failed"));
      return;
    }
    String trainName = group.getProperties().getTrainName();
    int[] waited = {0};
    Bukkit.getScheduler()
        .runTaskTimer(
            plugin,
            timer -> {
              boolean seated =
                  SeatLocator.locate(player)
                      .filter(seat -> seat.trainName().equals(trainName))
                      .isPresent();
              if (!player.isOnline()) {
                timer.cancel();
                splitChoices.takeSwitch(playerId);
              } else if (seated || ++waited[0] >= SPLIT_SEATING_WAIT_TICKS) {
                timer.cancel();
                splitChoices.takeSwitch(playerId);
                StartOutcome outcome = start(player, departure);
                player.sendMessage(
                    outcome == StartOutcome.STARTED
                        ? locale.component(
                            "drive.guard.split.switched", Map.of("segment", split.detachedLabel()))
                        : locale.component(
                            "drive.guard.command.start."
                                + outcome
                                    .name()
                                    .toLowerCase(java.util.Locale.ROOT)
                                    .replace('_', '-')));
              }
            },
            1L,
            1L);
  }

  /** 全部车掌离岗（插件停用、车掌功能被关掉）。 */
  public void stopAll(GuardSession.EndReason reason) {
    for (UUID id : new ArrayList<>(sessions.keySet())) {
      stop(id, reason);
    }
    sidebar.hideAll();
  }

  /** 重载配置：之后的停站按新的时限；车掌功能被关掉时全部离岗。 */
  public void reload() {
    DriveConfig current = config.get();
    if (!current.guard().enabled()) {
      stopAll(GuardSession.EndReason.DISABLED);
      for (GuardTask task : tasks.claimed()) {
        endClaim(task, GuardTask.State.INTERRUPTED, "disabled");
      }
      return;
    }
    for (GuardSession session : sessions.values()) {
      session.link().setConfig(current.guard());
    }
  }

  private void ensureTask() {
    if (task == null) {
      task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
    }
  }

  // ---- 每 tick ----

  void tick() {
    long now = Bukkit.getCurrentTick();
    tickCounter++;
    splitChoices.pruneSwitches(Instant.now());
    for (GuardSession session : new ArrayList<>(sessions.values())) {
      try {
        tick(session, now);
      } catch (RuntimeException ex) {
        plugin.getLogger().warning("车掌值乘处理出错 " + session.playerName() + ": " + ex);
      }
    }
    tickDriverPresses();
    tickAcks(now);
    if (tickCounter % CLAIM_POLL_TICKS == 0) {
      try {
        tickClaims();
      } catch (RuntimeException ex) {
        plugin.getLogger().warning("车掌任务处理出错: " + ex);
      }
    }
    if (tickCounter % DISPLAY_INTERVAL_TICKS == 0) {
      refreshViews();
    }
    // 没有人在值乘、也没有领了等着上岗的任务：停掉每 tick 的推进，下次上岗或领取时再开。
    if (sessions.isEmpty() && !tasks.hasActive() && task != null) {
      task.cancel();
      task = null;
    }
  }

  private void tick(GuardSession session, long now) {
    Player player = Bukkit.getPlayer(session.playerId());
    if (player == null || !player.isOnline()) {
      stop(session.playerId(), GuardSession.EndReason.OFFLINE);
      return;
    }
    if (splitChoices.choosing(session.playerId())) {
      // 分行后等选择：座位可能随解下的一段分开了，选定之前不按离开列车处理，这一站的作业也先停着；
      // 这段时间按的发车铃不作数，免得选完后被认成一长发出发车信号
      session.buzzer().reset();
      reach.update(player, false);
      tickSplitChoice(player, session);
      return;
    }
    Optional<MinecartGroup> groupOpt = findGroup(session);
    if (groupOpt.isEmpty() || !updateBinding(session, groupOpt.get())) {
      stop(session.playerId(), GuardSession.EndReason.TRAIN_GONE);
      return;
    }
    MinecartGroup group = groupOpt.get();
    // 换端途中也要跟着撤：走到另一头要点座位才能坐下
    reach.update(player, seated(player, session, group));
    if (tickCabChange(player, session, group, now)) {
      return;
    }
    boolean seated = seated(player, session, group);
    if (!seated && player.getVehicle() == null && group.isMoving() && leftBehind(player, group)) {
      // 车开走了车掌还在站台上（传送回座没成）：值乘结束，车门交还驾驶员或站台。
      stop(session.playerId(), GuardSession.EndReason.LEFT_BEHIND);
      return;
    }
    // 车门左右按列车行进方向算：开着门时列车调头（行进方向反了），左右车门的记录跟着对调；车掌自己换端不影响。
    session.doors().followCab(group, session);
    stationWork(player, session, group, seated, now);
    if (!sessions.containsKey(session.playerId())) {
      return;
    }
    offerReturnSeat(player, session, seated);
    if (handoverReached(session)) {
      stop(session.playerId(), GuardSession.EndReason.HANDOVER);
      return;
    }
    trackTrip(player, session, group, now);
    tickDrill(player, session, now);
    if (!sessions.containsKey(session.playerId())) {
      return;
    }
    if (session.link().emergencyExpired()) {
      releaseEmergency(player, session, group, "drive.guard.emergency.expired");
    }
    if (now % WATCH_SAMPLE_TICKS == 0) {
      sampleDepartureWatch(player, session, group, seated, now);
    }
    if (!sessions.containsKey(session.playerId())) {
      return;
    }
    tickBuzzer(player, session, seated, now);
    if (!sessions.containsKey(session.playerId())) {
      return;
    }
    refreshHotbar(player, session, false);
    // 车掌的提示都在侧边栏：动作栏留给车厢的乘客信息与报站，免得互相覆盖。
    boolean dirty = session.takeSidebarDirty();
    if (dirty || tickCounter % DISPLAY_INTERVAL_TICKS == 0) {
      GuardDisplay.Snapshot snapshot = snapshot(session, group, seated, now);
      sidebar.update(
          player,
          "drive.guard.sidebar.title",
          snapshot.train(),
          sidebarRows(session, snapshot, now));
      // 第一次遇到某一步时说明一次（与驾驶员的驾驶提示同一套做法）。
      tips.tick(player, snapshot, now);
    }
  }

  /** 推进这一站的作业：回报车门、计时、到时限代开代关、发车信号转告驾驶员、列车开出后结算。 */
  private void stationWork(
      Player player, GuardSession session, MinecartGroup group, boolean seated, long now) {
    GuardLink link = session.link();
    Optional<DriverStationStop> stopOpt = link.stationStop();
    if (stopOpt.isPresent()) {
      DriverStationStop stop = stopOpt.get();
      if (stop != session.trackedStop()) {
        trackStop(player, session, stop);
        session.setLastPhase(null);
        session.setSignalAnnounced(false);
        session.setReturnOffered(false);
        session.setForcedSignalHandled(false);
      }
      if (stop.takeHandedOverDoors()) {
        adoptStationDoors(session, group, stop);
      }
      DriverDoorSide side = DriverDoorSide.required(stop, DriveDoors.doorFacing(group, session));
      boolean left = session.isLeftDoorOpen();
      boolean right = session.isRightDoorOpen();
      boolean closing = session.doorsClosing(now);
      // 关门动画放完前仍按车门开着报给站台：动画结束才进入等待发车。
      stop.reportDoors(
          side.satisfied(left, right), left || right || closing, side.wrong(left, right));
      session.doors().holdClosingWhilePending(session, now);
      GuardStopWork work = link.work().orElseThrow();
      if (side.wrong(left, right)) {
        work.markWrongDoor();
      }
      sampleClosingWatch(player, session, group, work, closing, seated, now);
      switch (work.tick(stop.phase())) {
        case FORCE_OPEN -> {
          openRequired(group, session, stop, side);
          alert(player, session, "drive.guard.timeout.open", Map.of());
        }
        case FORCE_CLOSE -> {
          closeAll(group, session, stop);
          alert(player, session, "drive.guard.timeout.close", Map.of());
        }
        case NONE -> {}
      }
      if (work.forcedSignal() && !session.forcedSignalHandled()) {
        session.setForcedSignalHandled(true);
        if (!seated) {
          SeatLocator.reseat(player, group, session.binding());
        }
        alert(player, session, "drive.guard.timeout.signal", Map.of());
      }
      if (work.released() && !session.signalAnnounced()) {
        session.setSignalAnnounced(true);
        announceDepartureSignal(player, session, work.forcedSignal());
      }
      if (stop.phase() != session.lastPhase()) {
        if (stop.phase() == Phase.OPEN_DOORS) {
          sounds.play(player, DriveCue.DOORS_RELEASED);
        }
        session.setLastPhase(stop.phase());
      }
      // 车掌开关门的自动运行列车：站台放行后不再跟着这一站，列车开出时由这里结束这一站。
      if (stop.phase() == Phase.DEPART
          && group.isMoving()
          && !registry.isDriverControlled(group.getProperties())) {
        stop.end();
      }
    }
    Optional<DriverStationStop> last = link.lastStop();
    if (last.isPresent() && !last.get().active() && session.lastSettledStop() != last.get()) {
      session.setLastSettledStop(last.get());
      // 上一站的出站监视还没完（两站挨得很近）：先收尾、交给考官，再开始这一站的。
      finishDepartureWatch(player, session);
      link.work()
          .filter(GuardStopWork::released)
          .filter(work -> group.isMoving())
          .ifPresent(work -> startDepartureWatch(session, group, last.get(), work, now));
      link.settle();
      recordSettled(player, session);
      if (link.tooManyTimeouts()) {
        stop(session.playerId(), GuardSession.EndReason.TIMEOUTS);
      }
    }
  }

  private void announceDepartureSignal(Player player, GuardSession session, boolean forced) {
    sounds.play(player, DriveCue.DEPART);
    callEvent(
        new GuardDepartureSignalEvent(
            session.playerId(),
            session.link().currentTrainName(),
            session.link().stationStop().map(DriverStationStop::stationName).orElse(""),
            forced));
    Optional<UUID> driver = drivers.driverOf(session.link().currentTrainName());
    if (driver.isEmpty()) {
      return;
    }
    // simulation 级人工驾驶：驾驶员要在时限内回一短表示收到，到时没回记一次漏确认。
    boolean ack = drivers.ackRequired(driver.get());
    if (ack) {
      pendingAcks.expect(
          driver.get(), PendingAcks.deadline(Bukkit.getCurrentTick(), config.get().guard()));
    }
    String key = forced ? "drive.guard.driver.signal-forced" : "drive.guard.driver.signal";
    drivers.notifyDriver(
        driver.get(),
        ack ? key + "-ack" : key,
        Map.of(
            "guard",
            session.playerName(),
            "seconds",
            String.valueOf(config.get().guard().ackSeconds())),
        DriveCue.BUZZER);
  }

  /** 到时还没回一短的驾驶员：记一次漏确认并提示。 */
  private void tickAcks(long now) {
    if (pendingAcks.isEmpty()) {
      return;
    }
    for (UUID driver : pendingAcks.expired(now)) {
      // 等的期间转成了 ATO（或不再驾驶）：不再要求回应，不记漏确认。
      if (drivers.ackRequired(driver)) {
        drivers.missedAck(driver);
        drivers.notifyDriver(driver, "drive.guard.driver.ack-missed", Map.of(), null);
      }
    }
  }

  /**
   * 站台开着的车门交给车掌（停站中途上岗）：站台侧记成开着，之后按这一侧关门。站台侧判不出时两侧都记成开着（与驾驶员接管同一做法）：
   * 站台已不再关门，宁可多关一侧，也不能把开着的一侧当成关着放行。
   */
  private void adoptStationDoors(
      GuardSession session, MinecartGroup group, DriverStationStop stop) {
    DriverDoorSide side = DriverDoorSide.required(stop, DriveDoors.doorFacing(group, session));
    ConfigManager.AutoStationSettings settings = chime.get();
    boolean unknown = side != DriverDoorSide.LEFT && side != DriverDoorSide.RIGHT;
    if (side == DriverDoorSide.LEFT || unknown) {
      session.doors().adoptOpen(group, session, true, settings, stop.doorCars());
    }
    if (side == DriverDoorSide.RIGHT || unknown) {
      session.doors().adoptOpen(group, session, false, settings, stop.doorCars());
    }
  }

  /** 到时限代开站台侧的门。 */
  private void openRequired(
      MinecartGroup group, GuardSession session, DriverStationStop stop, DriverDoorSide side) {
    ConfigManager.AutoStationSettings settings = chime.get();
    boolean left = side == DriverDoorSide.LEFT || side == DriverDoorSide.BOTH;
    boolean right = side == DriverDoorSide.RIGHT || side == DriverDoorSide.BOTH;
    if (side == DriverDoorSide.ANY) {
      left = true;
    }
    if (left && !session.isLeftDoorOpen()) {
      session.doors().toggle(group, session, true, settings, stop.doorCars());
    }
    if (right && !session.isRightDoorOpen()) {
      session.doors().toggle(group, session, false, settings, stop.doorCars());
    }
  }

  /** 关上开着的车门。 */
  private void closeAll(MinecartGroup group, GuardSession session, DriverStationStop stop) {
    ConfigManager.AutoStationSettings settings = chime.get();
    if (session.isLeftDoorOpen()) {
      session.doors().toggle(group, session, true, settings, stop.doorCars());
    }
    if (session.isRightDoorOpen()) {
      session.doors().toggle(group, session, false, settings, stop.doorCars());
    }
  }

  // ---- 按钮 ----

  /**
   * 右键按在哪个按钮上。
   *
   * @param held 选中的那一格
   * @param entity 准星对着实体（站台屏、空车厢等）：客户端发的是与实体交互，不发使用物品
   * @param seated 车掌坐在车上
   * @return 不在座位上对着实体右键时为空：那是点自己的列车回座（由实体交互事件处理），不按按钮、不响铃
   */
  static Optional<GuardHotbar.Button> buttonForUse(
      Optional<GuardHotbar.Button> held, boolean entity, boolean seated) {
    return entity && !seated ? Optional.empty() : held;
  }

  /**
   * 这一下右键之后客户端会不会一直报着按住发车铃、松开时另发包。
   *
   * <p>发车铃是“可使用”的物品：一次右键的第一个包就是“使用”（准星没对着方块或实体）时，客户端随即处于使用状态，直到松开。对着方块时服务器取消这一下，Paper
   * 会让客户端停止使用，客户端改为每 4 tick 重发；对着实体时多数实体吃掉这一下，不发“使用”。这两种只能按重发间隔判松开。
   *
   * @param first 这一次右键的第一个包
   */
  static boolean heldByClient(InputSignal first) {
    return first == InputSignal.USE;
  }

  /**
   * @param entity 准星对着实体
   * @param clientHeld 拿着发车铃时客户端会一直报着按住、松开时另发包（{@link #heldByClient}）
   * @param at 收到这一次右键时客户端时钟的读数
   */
  private void onUse(Player player, boolean fresh, boolean entity, boolean clientHeld, long at) {
    GuardSession session = sessions.get(player.getUniqueId());
    if (session == null) {
      return;
    }
    Optional<GuardHotbar.Button> button =
        buttonForUse(
            GuardHotbar.Button.fromSlot(player.getInventory().getHeldItemSlot()),
            entity,
            player.getVehicle() != null);
    if (button.isEmpty()) {
      return;
    }
    if (button.get() == GuardHotbar.Button.BUZZER) {
      // 按下时当场响一声；按住期间由每 tick 的推进按固定间隔补响（见 tickBuzzer），不跟着收包响
      if (session.buzzer().press(at, clientHeld)) {
        ringBuzzer(player, session.link().currentTrainName());
        session.setBuzzedAt(Bukkit.getCurrentTick());
      }
      return;
    }
    if (!fresh) {
      return;
    }
    Optional<MinecartGroup> group = findGroup(session);
    if (group.isEmpty()) {
      return;
    }
    switch (button.get()) {
      case DOOR_LEFT -> openSide(player, session, group.get(), true);
      case DOOR_RIGHT -> openSide(player, session, group.get(), false);
      case DOOR_CLOSE -> closeDoors(player, session, group.get());
      case REPORT -> GuardReportDialog.open(plugin, locale, player, this);
      case CONFIRM -> confirm(player, session);
      case EMERGENCY -> emergency(player, session, group.get());
      case BUZZER -> {}
    }
  }

  /** 松开右键（客户端按住发车铃之后松开）。 */
  private void onUseReleased(Player player, long at) {
    GuardSession session = sessions.get(player.getUniqueId());
    if (session != null) {
      session.buzzer().release(at);
    }
  }

  /**
   * 发车铃每 tick 的推进：认出松开时的按法，按住期间按固定间隔补响。
   *
   * <p>铃声不跟着收包响：重发的包有快有慢，跟着响时断时续；客户端报着按住时整段按住期间根本不发包。手离开了发车铃这一格就算松开——换到别的格子客户端不再使用发车铃，也不会发松开。
   */
  private void tickBuzzer(Player player, GuardSession session, boolean seated, long now) {
    BuzzerPress buzzer = session.buzzer();
    long nowMillis = clock.now(session.playerId());
    if (buzzer.ringing(nowMillis)
        && GuardHotbar.Button.fromSlot(player.getInventory().getHeldItemSlot())
            .filter(GuardHotbar.Button.BUZZER::equals)
            .isEmpty()) {
      buzzer.release(nowMillis);
    }
    buzzer.tick(nowMillis).ifPresent(kind -> onGuardBuzzer(player, session, kind, seated));
    if (buzzer.ringing(nowMillis) && now - session.buzzedAt() >= BuzzerPress.USE_REPEAT_TICKS) {
      ringBuzzer(player, session.link().currentTrainName());
      session.setBuzzedAt(now);
    }
  }

  private void openSide(Player player, GuardSession session, MinecartGroup group, boolean left) {
    if (handoverReached(session)) {
      // 到了交班站：车门交还站台开，不由车掌开了再在交班时关上。
      stop(session.playerId(), GuardSession.EndReason.HANDOVER);
      return;
    }
    Optional<DriverStationStop> stop = session.link().stationStop();
    if (stop.isEmpty() || group.isMoving() || !doorsReleasable(stop.get().phase())) {
      notice(session, "drive.guard.deny.doors-not-released", Map.of());
      return;
    }
    if (session.link().work().map(GuardStopWork::released).orElse(false)) {
      notice(session, "drive.guard.deny.signal-given", Map.of());
      return;
    }
    if (left ? session.isLeftDoorOpen() : session.isRightDoorOpen()) {
      notice(session, "drive.guard.deny.already-open", Map.of());
      return;
    }
    DriveDoors.Result result =
        session.doors().toggle(group, session, left, chime.get(), stop.get().doorCars());
    if (result == DriveDoors.Result.UNAVAILABLE) {
      notice(session, "drive.guard.deny.no-door-animation", Map.of());
      return;
    }
    if (session.drill() != null) {
      session.drill().noteReopened();
    }
  }

  /** 车掌能开门的阶段：停妥以后、放行以前（关门后再开门也行，例如夹人夹物）。 */
  static boolean doorsReleasable(Phase phase) {
    return switch (phase) {
      case OPEN_DOORS, DWELL, CLOSE_DOORS, WAIT_DEPARTURE -> true;
      default -> false;
    };
  }

  private void closeDoors(Player player, GuardSession session, MinecartGroup group) {
    Optional<DriverStationStop> stop = session.link().stationStop();
    if (stop.isEmpty() || !session.anyDoorOpen()) {
      notice(session, "drive.guard.deny.no-door-open", Map.of());
      return;
    }
    DriverStationStop current = stop.get();
    // 提前关门的窗口之前关不了站台侧的门；开错了一侧时随时能关，好纠正
    if (current.phase() == DriverStationStop.Phase.DWELL
        && !current.closeAllowed()
        && !current.wrongDoorOpened()) {
      notice(
          session,
          "drive.guard.deny.close-too-early",
          Map.of("seconds", String.valueOf((current.closeAllowedInTicks() + 19L) / 20L)));
      return;
    }
    closeAll(group, session, current);
    maybeStartDrill(player, session, stop.get());
  }

  // ---- 考试演练 ----

  /** 车掌按下关门后问考官：这一站要演练就报告夹人夹物，开始计时。 */
  private void maybeStartDrill(Player player, GuardSession session, DriverStationStop stop) {
    if (session.drill() != null) {
      return;
    }
    int seconds = examiner.drillDue(session.playerId(), session.link().currentTrainName());
    if (seconds <= 0) {
      return;
    }
    session.setDrill(new GuardDrill(stop.stationName(), Bukkit.getCurrentTick(), seconds));
    // 演练占用的时间不算车掌慢：本站余下各步的时限都加上演练时限，免得站台代做记成超时。
    session.link().work().ifPresent(work -> work.credit(seconds * 20L));
    player.sendMessage(
        locale.component(
            "drive.guard.drill.alert",
            Map.of("station", stop.stationName(), "seconds", String.valueOf(seconds))));
    sounds.play(player, DriveCue.FAULT);
    session.markSidebarDirty();
  }

  /** 演练计时：再开门与报告都做了算处置完成，过了时限算没处置；进行中侧边栏一直显示还差哪一项。 */
  private void tickDrill(Player player, GuardSession session, long now) {
    GuardDrill drill = session.drill();
    if (drill == null) {
      return;
    }
    if (drill.handled() || drill.expired(now)) {
      session.setDrill(null);
      if (drill.handled()) {
        alert(
            player,
            session,
            "drive.guard.drill.handled",
            Map.of("seconds", String.format(java.util.Locale.ROOT, "%.1f", drill.seconds(now))));
        sounds.play(player, DriveCue.SIGNAL_ACKNOWLEDGED);
      }
      examiner.onDrillDone(player, drill.station(), drill.handled(), drill.seconds(now));
    }
  }

  /** 侧边栏各行：最上面是还没过时的提示，其次是进行中的演练、在控制区入口等信号员时怎么呼叫，然后是值乘状态。 */
  private List<DriveSidebarRows.Row> sidebarRows(
      GuardSession session, GuardDisplay.Snapshot snapshot, long now) {
    List<DriveSidebarRows.Row> rows = new ArrayList<>();
    session.notice(now).ifPresent(rows::add);
    String train = session.link().currentTrainName();
    if (drivers.signallerWaiting(train)) {
      // 车上有驾驶员时两短铃呼叫的是驾驶员，呼叫信号员只能用命令
      rows.add(
          new DriveSidebarRows.Row(
              SIGNALLER_LABEL,
              drivers.driverOf(train).isPresent()
                  ? "drive.guard.sidebar.value.signaller-command"
                  : "drive.guard.sidebar.value.signaller-buzzer",
              Map.of()));
    }
    GuardDrill drill = session.drill();
    if (drill != null) {
      rows.add(
          new DriveSidebarRows.Row(
              DRILL_LABEL,
              "drive.guard.drill.todo",
              Map.of(
                  "seconds",
                  String.valueOf(drill.secondsLeft(now)),
                  "reopen",
                  drill.reopened() ? GuardDrill.DONE : GuardDrill.PENDING,
                  "report",
                  drill.reported() ? GuardDrill.DONE : GuardDrill.PENDING)));
    }
    rows.addAll(GuardDisplay.rows(snapshot));
    return rows;
  }

  private void confirm(Player player, GuardSession session) {
    Optional<DriverStationStop> stop = session.link().stationStop();
    Optional<GuardStopWork> work = session.link().work();
    if (stop.isEmpty() || work.isEmpty()) {
      notice(session, "drive.guard.confirm.not-at-station", Map.of());
      return;
    }
    GuardStopWork.Confirm result = work.get().confirm(stop.get().phase());
    switch (result) {
      case CONFIRMED -> {
        notice(session, "drive.guard.confirm.confirmed", Map.of());
        sounds.play(player, DriveCue.SIGNAL_ACKNOWLEDGED);
      }
      case ALREADY -> notice(session, "drive.guard.confirm.already", Map.of());
      case DOORS_OPEN -> notice(session, "drive.guard.confirm.doors-open", Map.of());
      case EXIT_CLOSED -> notice(session, "drive.guard.confirm.exit-closed", Map.of());
      case RELEASED -> notice(session, "drive.guard.confirm.released", Map.of());
    }
  }

  /** 车掌的铃：一长发车、一短收到、两短呼叫驾驶员（车上没有驾驶员时呼叫信号员）。 */
  private void onGuardBuzzer(
      Player player, GuardSession session, BuzzerPress.Kind kind, boolean seated) {
    String train = session.link().currentTrainName();
    switch (kind) {
      case LONG -> {
        if (session.link().emergencyHold()) {
          Optional<MinecartGroup> group = findGroup(session);
          if (group.isPresent() && !group.get().isMoving()) {
            releaseEmergency(player, session, group.get(), "drive.guard.emergency.released");
          } else {
            notice(session, "drive.guard.emergency.still-moving", Map.of());
          }
          return;
        }
        Optional<DriverStationStop> stop = session.link().stationStop();
        Optional<GuardStopWork> work = session.link().work();
        if (stop.isEmpty() || work.isEmpty()) {
          notice(session, "drive.guard.signal.not-at-station", Map.of());
          return;
        }
        GuardStopWork.Signal result = work.get().signal(stop.get().phase(), seated);
        switch (result) {
          case GIVEN -> notice(session, "drive.guard.signal.given", Map.of());
          case ALREADY -> notice(session, "drive.guard.signal.already", Map.of());
          case DOORS_OPEN -> notice(session, "drive.guard.signal.doors-open", Map.of());
          case NOT_CONFIRMED -> notice(session, "drive.guard.signal.not-confirmed", Map.of());
          case NOT_SEATED -> notice(session, "drive.guard.signal.not-seated", Map.of());
        }
      }
      case SHORT -> drivers
          .driverOf(train)
          .ifPresent(
              driver ->
                  drivers.notifyDriver(
                      driver,
                      "drive.guard.driver.ack",
                      Map.of("guard", session.playerName()),
                      null));
      case CALL -> drivers
          .driverOf(train)
          .ifPresentOrElse(
              driver ->
                  drivers.notifyDriver(
                      driver,
                      "drive.guard.driver.call",
                      Map.of("guard", session.playerName()),
                      DriveCue.BUZZER),
              () -> buzzSignaller(player, session));
    }
  }

  /** 车上没有驾驶员时的两短（或菜单的呼叫按钮）：列车停着时弹出对话框选原因，叫不到时直接说明原因、不弹框；行驶中直接按一般联系呼叫。结果在侧边栏提示。 */
  private void buzzSignaller(Player player, GuardSession session) {
    drivers.buzzSignaller(
        session.playerId(),
        session.link().currentTrainName(),
        findGroup(session).map(group -> !group.isMoving()).orElse(false),
        (zone, waiting) -> {
          player.closeInventory();
          SignallerCallDialog.open(
              plugin, locale, player, zone, waiting, this::callSignallerFromCab);
        },
        (result, ring) -> tellSignallerCall(player, session, result, ring));
  }

  /** 对话框里选了原因：呼叫信号员。 */
  private void callSignallerFromCab(Player player, CallReason reason) {
    GuardSession session = sessions.get(player.getUniqueId());
    if (session == null) {
      return;
    }
    SignallerCalls.Outcome outcome =
        drivers.callSignaller(session.playerId(), session.link().currentTrainName(), reason);
    tellSignallerCall(player, session, outcome.result(), outcome.rings());
  }

  /** 车掌在车上呼叫信号员的结果在侧边栏提示，有人接时响一声。 */
  private void tellSignallerCall(
      Player player, GuardSession session, CallResult result, boolean ring) {
    notice(session, result.key(SIGNALLER_CALL_KEYS), result.values());
    if (ring) {
      sounds.play(player, DriveCue.SIGNAL_ACKNOWLEDGED);
    }
  }

  /**
   * {@code /fta guard call [原因]}：值乘中的车掌呼叫信号员（不论车上有没有驾驶员）。结果在侧边栏提示并发到聊天框。
   *
   * @param reason 原因；没写时为一般联系（车正在入口等候时信号员那边按“信号前等候”算）
   */
  public void callSignaller(Player player, CallReason reason) {
    GuardSession session = sessions.get(player.getUniqueId());
    if (session == null) {
      player.sendMessage(locale.component("drive.guard.command.not-on-duty"));
      return;
    }
    SignallerCalls.Outcome outcome =
        drivers.callSignaller(session.playerId(), session.link().currentTrainName(), reason);
    alert(player, session, outcome.result().key(SIGNALLER_CALL_KEYS), outcome.result().values());
  }

  /** 铃响一下：这列车上的车掌与驾驶员都听得到（驾驶室里的蜂鸣器）。 */
  private void ringBuzzer(Player presser, String trainName) {
    sounds.play(presser, DriveCue.BUZZER);
    drivers
        .driverOf(trainName)
        .map(Bukkit::getPlayer)
        .filter(driver -> driver != presser)
        .ifPresent(driver -> sounds.play(driver, DriveCue.BUZZER));
    guardOfTrain(trainName)
        .map(guard -> Bukkit.getPlayer(guard.playerId()))
        .filter(guard -> guard != presser)
        .ifPresent(guard -> sounds.play(guard, DriveCue.BUZZER));
  }

  /**
   * 驾驶员按了铃（丢弃键）：一短收到、两短呼叫车掌。
   *
   * @param at 按下的时刻（客户端时钟的读数）
   * @return 这列车上有车掌（铃响了）
   */
  public boolean driverBuzzer(Player driver, String trainName, long at) {
    Optional<GuardSession> guard = guardOfTrain(trainName);
    if (guard.isEmpty()) {
      return false;
    }
    DriveConfig current = config.get();
    driverPresses
        .computeIfAbsent(
            driver.getUniqueId(),
            id ->
                BuzzerPress.forKey(
                    current.guard().buzzerLongTicks(), current.guard().buzzerDoubleTicks()))
        .press(at);
    ringBuzzer(driver, trainName);
    return true;
  }

  private void tickDriverPresses() {
    for (Map.Entry<UUID, BuzzerPress> entry : new ArrayList<>(driverPresses.entrySet())) {
      Optional<BuzzerPress.Kind> kind = entry.getValue().tick(clock.now(entry.getKey()));
      if (kind.isEmpty()) {
        continue;
      }
      Player driver = Bukkit.getPlayer(entry.getKey());
      Optional<GuardSession> guard =
          sessions.values().stream()
              .filter(
                  session ->
                      drivers
                          .driverOf(session.link().currentTrainName())
                          .filter(entry.getKey()::equals)
                          .isPresent())
              .findFirst();
      if (driver == null || guard.isEmpty()) {
        driverPresses.remove(entry.getKey());
        continue;
      }
      if (kind.get() == BuzzerPress.Kind.SHORT) {
        pendingAcks.acknowledge(entry.getKey());
      }
      Player guardPlayer = Bukkit.getPlayer(guard.get().playerId());
      if (guardPlayer == null) {
        continue;
      }
      // 驾驶员呼叫要车掌回应，也发到聊天框；回一短只在侧边栏提示。
      if (kind.get() == BuzzerPress.Kind.CALL) {
        alert(
            guardPlayer,
            guard.get(),
            "drive.guard.from-driver.call",
            Map.of("driver", driver.getName()));
      } else {
        notice(guard.get(), "drive.guard.from-driver.ack", Map.of("driver", driver.getName()));
      }
    }
  }

  /**
   * 异常情况报告：当前这一步的时限延长一次。由报告对话框调用。
   *
   * @param reason 原因
   */
  public void report(Player player, IncidentReason reason) {
    GuardSession session = sessions.get(player.getUniqueId());
    if (session == null) {
      return;
    }
    Optional<GuardStopWork> work =
        session.link().stationStop().flatMap(stop -> session.link().work());
    if (work.isEmpty()) {
      notice(session, "drive.guard.report.not-at-station", Map.of());
      return;
    }
    if (reason == IncidentReason.CAUGHT && session.drill() != null) {
      // 演练要的是报告这个动作：本站报告次数用完也算报告了。
      session.drill().noteReported();
    }
    if (!work.get().report()) {
      notice(session, "drive.guard.report.used-up", Map.of());
      return;
    }
    callEvent(
        new GuardIncidentReportEvent(
            session.playerId(),
            session.link().currentTrainName(),
            session.link().stationStop().map(DriverStationStop::stationName).orElse(""),
            GuardViews.incident(reason)));
    String reasonKey =
        "drive.guard.report.reason." + reason.name().toLowerCase(java.util.Locale.ROOT);
    String reasonText = locale.text(reasonKey);
    notice(
        session,
        "drive.guard.report.filed",
        Map.of(
            "reason",
            reasonText,
            "seconds",
            String.valueOf(config.get().guard().incidentExtensionSeconds())));
    drivers
        .driverOf(session.link().currentTrainName())
        .ifPresent(
            driver ->
                drivers.notifyDriver(
                    driver,
                    "drive.guard.driver.report",
                    Map.of("guard", session.playerName(), "reason", reasonText),
                    DriveCue.BUZZER));
  }

  // ---- 紧急停车与监视 ----

  /** 监视每隔这么多 tick 采样一次。 */
  private static final long WATCH_SAMPLE_TICKS = 5L;

  /**
   * 紧急停车（车掌阀）：人工驾驶的车按调度要求紧急制动处理，由驾驶员停稳后缓解；自动运行（含
   * ATO）的车按紧急制动减速度刹停并扣着（返回时列车多半还在动），车掌停稳后按住发车铃一长声或到时限才解除。
   */
  private void emergency(Player player, GuardSession session, MinecartGroup group) {
    if (session.link().emergencyHold()) {
      notice(session, "drive.guard.emergency.already", Map.of());
      return;
    }
    if (!group.isMoving()) {
      notice(session, "drive.guard.emergency.stopped", Map.of());
      return;
    }
    String train = session.link().currentTrainName();
    Optional<UUID> driver = drivers.driverOf(train);
    if (!drivers.emergencyByGuard(train)) {
      session
          .link()
          .latchEmergency(Bukkit.getCurrentTick() + config.get().guard().emergencyHoldTicks());
      // 自动运行（含 ATO）的车：按紧急制动减速度刹停，不是当拍停住；停稳后由紧急停车扣着。
      group.getActions().clear();
      group.getActions().addAction(new EmergencyBrakeAction(drivers.emergencyDecelBps2(group)));
    }
    sounds.play(player, DriveCue.EMERGENCY);
    alert(player, session, "drive.guard.emergency.pulled", Map.of());
    callEvent(new GuardEmergencyStopEvent(session.playerId(), train));
    driver.ifPresent(
        id ->
            drivers.notifyDriver(
                id,
                "drive.guard.driver.emergency",
                Map.of("guard", session.playerName()),
                DriveCue.EMERGENCY));
  }

  private void releaseEmergency(
      Player player, GuardSession session, MinecartGroup group, String key) {
    session.link().releaseEmergency();
    drivers.refreshSignal(group);
    alert(player, session, key, Map.of());
    drivers
        .driverOf(session.link().currentTrainName())
        .ifPresent(
            id ->
                drivers.notifyDriver(
                    id,
                    "drive.guard.driver.emergency-released",
                    Map.of("guard", session.playerName()),
                    null));
  }

  /** 关门监视：关门动画放着时每 {@link #WATCH_SAMPLE_TICKS} 采样一次，动画放完时告诉车掌合格与否。 */
  private void sampleClosingWatch(
      Player player,
      GuardSession session,
      MinecartGroup group,
      GuardStopWork work,
      boolean closing,
      boolean seated,
      long now) {
    if (closing) {
      session.setClosingWatchActive(true);
      if (now % WATCH_SAMPLE_TICKS == 0) {
        work.sampleClosing(closingWatching(player, session, group, seated));
      }
      return;
    }
    if (session.closingWatchActive()) {
      session.setClosingWatchActive(false);
      work.closingWatchPassed()
          .ifPresent(passed -> watchResult(player, session, passed, "closing"));
    }
  }

  private boolean closingWatching(
      Player player, GuardSession session, MinecartGroup group, boolean seated) {
    // 自己那节本站不开门（停车位置标只开部分车厢）时，看的是下车时被送到的那节开门车厢。
    int index = watchCar(session, group, session.link().stationStop());
    if (index < 0 || index >= group.size()) {
      return false;
    }
    org.bukkit.Location car = group.get(index).getEntity().getLocation();
    org.bukkit.Location eye = player.getEyeLocation();
    double distance =
        car.getWorld() != null && car.getWorld().equals(eye.getWorld())
            ? car.distance(eye)
            : Double.POSITIVE_INFINITY;
    GuardConfig guard = config.get().guard();
    return GuardWatch.closingWatch(
        seated || player.getVehicle() != null,
        distance,
        guard.watchRadiusBlocks(),
        eye.getDirection(),
        DriveDoors.cabFacing(group, session),
        guard.watchAngleDegrees());
  }

  /** 列车从站台开出：开始出站监视，直到车尾离开站台（走过车长加余量）或到时限。 */
  private void startDepartureWatch(
      GuardSession session,
      MinecartGroup group,
      DriverStationStop stop,
      GuardStopWork work,
      long now) {
    org.bukkit.Location head = group.head().getEntity().getLocation();
    org.bukkit.Location tail = group.tail().getEntity().getLocation();
    // 车长按车身沿轨道量（相邻车厢中心的距离之和）：车停在弯道站台上时，车头到车尾的直线比车身短
    double length =
        head.getWorld() == tail.getWorld() ? StopAlignment.bodyLengthBlocks(group) + 2.0 : 0.0;
    GuardConfig guard = config.get().guard();
    org.bukkit.util.Vector platformSide =
        stop.platformFace().map(face -> face.getDirection()).orElse(null);
    session.setDepartureWatch(
        new GuardSession.DepartureWatch(
            work,
            head.toVector(),
            length + guard.departureWatchExtraBlocks(),
            now + guard.departureWatchMaxSeconds() * 20L,
            platformSide,
            0.0));
  }

  private void sampleDepartureWatch(
      Player player, GuardSession session, MinecartGroup group, boolean seated, long now) {
    GuardSession.DepartureWatch watch = session.departureWatch();
    if (watch == null) {
      return;
    }
    // 走过的路程逐次采样累加（见 DepartureWatch#movedTo），不看起步点到车头的直线距离
    watch = watch.movedTo(group.head().getEntity().getLocation().toVector());
    session.setDepartureWatch(watch);
    double travelled = watch.travelled();
    if (travelled >= watch.blocks() || now >= watch.untilTick()) {
      finishDepartureWatch(player, session);
      return;
    }
    watch
        .work()
        .sampleDeparture(
            GuardWatch.departureWatch(
                seated,
                player.getEyeLocation().getDirection(),
                watch.platformSide(),
                DriveDoors.cabFacing(group, session)));
  }

  /** 出站监视收尾：考试中的这一站交给考官，告诉车掌合格与否。没在监视时什么也不做。 */
  private void finishDepartureWatch(Player player, GuardSession session) {
    GuardSession.DepartureWatch watch = session.departureWatch();
    if (watch == null) {
      return;
    }
    session.setDepartureWatch(null);
    flushExamStop(player, session);
    watch
        .work()
        .departureWatchPassed()
        .ifPresent(passed -> watchResult(player, session, passed, "departure"));
  }

  /** 监视合格只在侧边栏提示；不合格要扣分，也发到聊天框。 */
  private void watchResult(Player player, GuardSession session, boolean passed, String watch) {
    if (passed) {
      notice(session, "drive.guard.watch." + watch + "-ok", Map.of());
    } else {
      alert(player, session, "drive.guard.watch." + watch + "-missed", Map.of());
    }
  }

  // ---- 菜单 ----

  private void openMenu(Player player) {
    GuardSession session = sessions.get(player.getUniqueId());
    if (session == null || !player.isOnline() || session.menuTopSize() > 0) {
      return;
    }
    Inventory inventory = GuardMenu.create(player.getUniqueId(), locale, menuView(session));
    session.setMenuTopSize(GuardMenu.SIZE);
    if (player.openInventory(inventory) == null) {
      session.setMenuTopSize(0);
    }
  }

  private GuardMenu.View menuView(GuardSession session) {
    boolean endConfirm = Bukkit.getCurrentTick() < session.endConfirmUntilTick();
    boolean reportUsed =
        session
            .link()
            .stationStop()
            .flatMap(stop -> session.link().work())
            .map(work -> !work.canReport())
            .orElse(false);
    boolean driverAboard = drivers.driverOf(session.link().currentTrainName()).isPresent();
    return new GuardMenu.View(endConfirm, reportUsed, driverAboard);
  }

  /** 车掌点了菜单上半部分的一个槽位。由事件监听在取消点击之后调用。 */
  public void onMenuClick(Player player, Inventory top, int slot) {
    GuardSession session = sessions.get(player.getUniqueId());
    if (session == null) {
      return;
    }
    Optional<GuardMenu.Action> action = GuardMenu.actionAt(slot);
    if (action.isEmpty()) {
      return;
    }
    switch (action.get()) {
      case SEAT -> teleportToSeat(player, session);
      case CALL -> callDriver(player, session);
      case REPORT -> {
        player.closeInventory();
        GuardReportDialog.open(plugin, locale, player, this);
      }
      case END -> {
        long now = Bukkit.getCurrentTick();
        if (now < session.endConfirmUntilTick()) {
          player.closeInventory();
          stop(player.getUniqueId(), GuardSession.EndReason.COMMAND);
          return;
        }
        session.setEndConfirmUntilTick(now + END_CONFIRM_TICKS);
      }
    }
    if (sessions.containsKey(player.getUniqueId()) && GuardMenu.isMenu(top)) {
      GuardMenu.render(top, locale, menuView(session));
    }
  }

  /** 车掌菜单关上了。 */
  public void onMenuClosed(Player player) {
    sessionOf(player.getUniqueId()).ifPresent(session -> session.setMenuTopSize(0));
  }

  /** 菜单的呼叫按钮：与两短铃相同，有驾驶员时呼叫驾驶员，没有时呼叫信号员。 */
  private void callDriver(Player player, GuardSession session) {
    ringBuzzer(player, session.link().currentTrainName());
    onGuardBuzzer(player, session, BuzzerPress.Kind.CALL, true);
  }

  /** {@code /fta guard seat}：传送入座（换端途中送进要换到的那一端）。 */
  public void seat(Player player) {
    GuardSession session = sessions.get(player.getUniqueId());
    if (session == null) {
      player.sendMessage(locale.component("drive.guard.command.not-on-duty"));
      return;
    }
    teleportToSeat(player, session);
  }

  /** 传送回自己的车掌座位：列车停着、座位空着时；换端途中送进要换到的那一端。 */
  private void teleportToSeat(Player player, GuardSession session) {
    Optional<MinecartGroup> group = findGroup(session);
    if (group.isEmpty() || group.get().isMoving()) {
      notice(session, "drive.guard.seat.moving", Map.of());
      return;
    }
    GuardCabChange change = session.cabChange();
    if (change.changing()) {
      // 换端途中：直接送进要换到的那一端，驾驶员也在换端时一起送。
      player.closeInventory();
      String car = String.valueOf(GuardCabChange.targetCar(change.target(), group.get().size()));
      if (moveGuard(player, session, group.get(), change.target())) {
        notice(session, "drive.guard.cab-change.moved", Map.of("car", car));
        notifyDriverOf(session, "drive.guard.driver.cab-changed", car);
      } else {
        notice(session, "drive.guard.cab-change.unavailable", Map.of("car", car));
      }
      return;
    }
    if (seated(player, session, group.get())) {
      notice(session, "drive.guard.seat.already", Map.of());
      return;
    }
    player.closeInventory();
    if (player.getVehicle() != null) {
      player.leaveVehicle();
    }
    if (!SeatLocator.reseat(player, group.get(), session.binding())) {
      notice(session, "drive.guard.seat.unavailable", Map.of());
    }
  }

  // ---- 成绩、奖励与记录 ----

  /** 站台可能在两拍之间结束上一站并交来下一站。先按旧的停站和车次记完队列，再接手新站，避免把折返前的作业记给返程。 */
  void trackStop(Player player, GuardSession session, DriverStationStop stop) {
    recordSettled(player, session);
    Optional<TaskKey> key = drivers.tripOf(session.link().currentTrainName());
    session.setTrackedStop(stop);
    session.setTrackedTrip(key.orElse(null));
    key.ifPresent(current -> switchTrip(player, session, current));
  }

  /**
   * 离岗可能早于停站收尾或下一次车次轮询。已结束的停站先入账；换端时站台还没收尾的旧站也归原车次。 只有确认已接续另一班，才把上一趟按完成结算。连续超时是上一站本身的判罚，不能因换车次免除。
   *
   * @param player 离线时为空，仍写成绩并按规则发钱币
   */
  void settleDuty(Player player, GuardSession session, GuardSession.EndReason reason) {
    GuardLink link = session.link();
    Optional<TaskKey> current = drivers.tripOf(link.currentTrainName());
    Optional<DriverStationStop> active = link.stationStop();
    boolean previousStop =
        active.filter(stop -> stop == session.trackedStop()).isPresent()
            && session.trackedTrip() != null
            && current.filter(key -> !key.equals(session.trackedTrip())).isPresent();
    if (active.isEmpty() || previousStop) {
      link.settle();
    }
    recordSettled(player, session);
    flushExamStop(player, session);
    examiner.onDutyEnded(session.playerId(), reason);
    GuardTrip trip = session.trip();
    boolean continued =
        reason != GuardSession.EndReason.TIMEOUTS
            && trip.key().isPresent()
            && current.filter(trip::endedBy).isPresent();
    settleTrip(
        player,
        session,
        trip,
        continued
            ? DriverTask.State.COMPLETED
            : trip.settlementState(reason, Optional.ofNullable(session.task())));
  }

  /** 一拍车头挪动超过这么远（格）不算里程：调头时车头换到另一端、传送。 */
  private static final double MAX_HEAD_STEP_BLOCKS = 4.0;

  /** 多久看一次列车换没换车次（tick）。 */
  private static final long TRIP_POLL_TICKS = 20L;

  /** 记里程；没在停站时看列车换没换车次，换了就把做过作业的这一趟结算掉（终点站折返开下一趟）。 */
  private void trackTrip(Player player, GuardSession session, MinecartGroup group, long now) {
    MinecartMember<?> head = group.head();
    if (head != null && head.getEntity() != null) {
      org.bukkit.Location at = head.getEntity().getLocation();
      session
          .trip()
          .addBlocks(
              session.moveHead(
                  at.getWorld() == null ? null : at.getWorld().getUID(),
                  at.toVector(),
                  MAX_HEAD_STEP_BLOCKS),
              drivers.drivenManually(group.getProperties().getTrainName()));
    }
    if (now % TRIP_POLL_TICKS != 0 || session.link().stationStop().isPresent()) {
      return;
    }
    TaskKey current = drivers.tripOf(group.getProperties().getTrainName()).orElse(null);
    if (session.trip().endedBy(current)) {
      switchTrip(player, session, current);
    }
  }

  /** 结算过的站记进这一趟：站开始时列车跑的车次与这一趟不同，先把这一趟结算掉。 */
  private void recordSettled(Player player, GuardSession session) {
    for (GuardLink.Settled settled : session.link().drainSettled()) {
      if (!settled.worked()) {
        // 越站、开门前就结束的停站：没有作业可记，不计成绩、奖励与考试站数。
        continue;
      }
      TaskKey key =
          settled.stop() == session.trackedStop()
              ? session.trackedTrip()
              : session.trip().key().orElse(null);
      switchTrip(player, session, key);
      String station = settled.stop().stationName();
      session
          .trip()
          .addStop(
              station, settled.work(), drivers.drivenManually(session.link().currentTrainName()));
      callEvent(
          new GuardStopWorkedEvent(
              session.playerId(),
              session.link().currentTrainName(),
              Optional.ofNullable(session.task()).map(GuardViews::of),
              GuardViews.work(GuardScore.Stop.of(station, settled.work()))));
      if (examiner.examining(session.playerId())) {
        session.trip().markExamined();
        if (examiner.practicing(session.playerId())) {
          session.trip().markPracticed();
        }
        GuardSession.DepartureWatch watch = session.departureWatch();
        // 还有一站在等交给考官：先交，免得被这一站顶掉。
        flushExamStop(player, session);
        session.setPendingExamStop(new GuardSession.WorkedStop(station, settled.work()));
        if (watch == null || watch.work() != settled.work()) {
          flushExamStop(player, session);
        }
      }
    }
  }

  /** 考试中做完的一站交给考官（出站监视采完、或值乘结束时）。 */
  private void flushExamStop(Player player, GuardSession session) {
    GuardSession.WorkedStop pending = session.takePendingExamStop();
    if (pending != null && player != null && player.isOnline()) {
      examiner.onStopWorked(player, GuardScore.Stop.of(pending.station(), pending.work()));
    }
  }

  /** 列车换了车次：做过作业的这一趟按开完结算，换成新的一趟。 */
  private void switchTrip(Player player, GuardSession session, TaskKey key) {
    GuardTrip trip = session.trip();
    if (Objects.equals(trip.key().orElse(null), key)) {
      return;
    }
    // 先换掉旧趟，再发结算事件；监听器同步结束值乘时不能重复发上一趟的奖励。
    session.setTrip(new GuardTrip(key, key == null ? "" : drivers.routeCodeOf(key), Instant.now()));
    settleTrip(player, session, trip, DriverTask.State.COMPLETED);
    GuardTask duty = session.task();
    if (duty != null && duty.key().equals(key)) {
      // 列车已在跑任务这一班：始发站的扣车记录用完了，不再拦它去跑别的车次。
      duty.clearHold();
    }
  }

  /**
   * 结算一趟：评级、成绩单、发奖励、写记录（mode GUARD）。没做过作业的不结算；不按时刻表运行的只给成绩，不记录、不发奖励。
   *
   * @param player 车掌；不在线时为 {@code null}（照常发钱币、写记录）
   */
  private void settleTrip(
      Player player, GuardSession session, GuardTrip trip, DriverTask.State state) {
    if (!trip.hasStops()) {
      return;
    }
    GuardScore score = trip.score();
    ScoreRules.Result result = score.evaluate(state != DriverTask.State.FAILED);
    DriveConfig current = config.get();
    String trainName = session.link().currentTrainName();
    Optional<TaskKey> key = trip.key();
    String tripCode = key.map(TaskKey::tripCode).orElse(trainName);
    Player online = player != null && player.isOnline() ? player : null;
    if (online != null) {
      showResult(online, tripCode, state, result, score, key.isPresent());
    }
    if (key.isEmpty()) {
      return;
    }
    if (trip.examined() && online != null) {
      online.sendMessage(
          locale.component(
              trip.practiced() ? "drive.guard.result-practice" : "drive.guard.result-exam"));
    }
    GuardTask task = session.task();
    boolean taskTrip = task != null && !task.state().finished() && key.get().equals(task.key());
    DriveRewards.Reward reward =
        GuardTrip.rewarded(state) && !trip.examined() && (!taskTrip || task.rewards())
            ? DriveRewards.guard(
                current.rewards(),
                current.guard().rewardStopRatio(),
                current.guard().rewardKmRatio(),
                score.stopCount(),
                trip.blocks(),
                trip.crewStops(),
                trip.crewBlocks(),
                result.grade())
            : DriveRewards.Reward.NONE;
    drivers.payGuard(
        session.playerId(),
        session.playerName(),
        reward,
        current.rewards().enabled() && state == DriverTask.State.FAILED);
    if (!trip.practiced()) {
      saveRecord(session, trip, key.get(), tripCode, trainName, state, result, score);
    }
    if (taskTrip) {
      task.setResult(result.points(), result.grade().name());
    }
    // 练习的这一趟不写记录，也不发一趟成绩的事件（与车掌记录同一口径）。
    if (!trip.practiced()) {
      callEvent(
          new GuardTripScoredEvent(
              session.playerId(),
              trainName,
              taskTrip ? Optional.of(GuardViews.of(task)) : Optional.empty(),
              key.get().timetableId(),
              tripCode,
              key.get().serviceDate(),
              trip.routeCode(),
              state.name(),
              GuardViews.score(score, result, trip.blocks())));
    }
    if (taskTrip) {
      finishTask(online, session, state, state.name());
    }
  }

  /** 写一趟车掌记录（练习的不写）。 */
  private void saveRecord(
      GuardSession session,
      GuardTrip trip,
      TaskKey key,
      String tripCode,
      String trainName,
      DriverTask.State state,
      ScoreRules.Result result,
      GuardScore score) {
    drivers.saveRecord(
        new DriveTaskRecord(
            UUID.randomUUID(),
            ServerIdentity.id().orElse(null),
            session.playerId(),
            session.playerName(),
            key.timetableId(),
            tripCode,
            key.serviceDate(),
            trip.routeCode(),
            trainName,
            DriveTaskRecord.MODE_GUARD,
            state.name(),
            result.points(),
            result.grade().name(),
            trip.startedAt(),
            Instant.now(),
            GuardRecordCodec.encode(score, trip.blocks())));
  }

  /** 一趟的大字评级与成绩单。 */
  private void showResult(
      Player player,
      String tripCode,
      DriverTask.State state,
      ScoreRules.Result result,
      GuardScore score,
      boolean tracked) {
    String stateText =
        locale.text("drive.task.state." + state.name().toLowerCase(java.util.Locale.ROOT));
    Map<String, String> values =
        Map.of(
            "trip",
            tripCode,
            "state",
            stateText,
            "points",
            String.valueOf(result.points()),
            "grade",
            result.grade().name());
    player.showTitle(
        net.kyori.adventure.title.Title.title(
            locale.component(
                "drive.grade." + result.grade().name().toLowerCase(java.util.Locale.ROOT)),
            locale.component("drive.guard.result-subtitle", values),
            net.kyori.adventure.title.Title.Times.times(
                java.time.Duration.ofMillis(250),
                java.time.Duration.ofSeconds(3),
                java.time.Duration.ofMillis(750))));
    if (state == DriverTask.State.COMPLETED) {
      sounds.play(player, DriveCue.TASK_COMPLETE);
    }
    player.sendMessage(locale.component("drive.guard.result", values));
    for (GuardDisplay.Line line : GuardDisplay.sheet(score)) {
      player.sendMessage(locale.component(line.key(), line.values()));
    }
    if (!tracked) {
      player.sendMessage(locale.component("drive.guard.result-untracked"));
    }
  }

  // ---- 终点站换端 ----

  /**
   * 推进一拍终点站换端（判定见 {@link GuardCabChange}），并管换端扣车：车上没有人工驾驶的驾驶员时，从终点站待命起扣着列车，派车放行时只调头、不发车，
   * 车掌坐进车尾端（或不必换）后交回自动运行发车。人工驾驶的车由驾驶员自己起步，车掌没换好就开车时直接送进去。
   *
   * @return 值乘是否已经结束
   */
  private boolean tickCabChange(
      Player player, GuardSession session, MinecartGroup group, long now) {
    GuardLink link = session.link();
    String trainName = group.getProperties().getTrainName();
    int size = group.size();
    boolean multi = size >= 2;
    Optional<UUID> driver = drivers.driverOf(trainName);
    boolean manual = driver.filter(id -> !drivers.driverAto(id)).isPresent();
    GuardCabChange.Outlook outlook =
        multi ? outlook(session, group, trainName) : GuardCabChange.Outlook.RUNNING;
    GuardCabChange change = session.cabChange();
    CabSeats.End reservedEnd = GuardCabChange.endOfCar(session.binding().memberIndex(), size);
    CabSeats.End wanted = GuardCabChange.guardEnd(outlook.departure());
    CabSeats.End seatedEnd = CabSeats.End.NONE;
    long reserveTicks = 0L;
    // 座位在哪一端要逐个看座位附件的名字：只在可能要换端时才读。
    if (multi && (change.changing() || (wanted != CabSeats.End.NONE && wanted != reservedEnd))) {
      seatedEnd = seatedEnd(player, session, group, now);
      reserveTicks =
          config.get().driver().cabChange().reserveSeconds(StopAlignment.bodyLengthBlocks(group))
              * 20L;
    }
    GuardCabChange.Event event =
        change.tick(
            new GuardCabChange.Input(
                multi, !group.isMoving(), outlook, reservedEnd, seatedEnd, now, reserveTicks));
    if (handleCabChange(player, session, group, event, now)) {
      return true;
    }
    boolean holdable = multi && !manual;
    link.setTurnbackPending(holdable && driver.isEmpty() && outlook.predicted());
    boolean startedStopped = event == GuardCabChange.Event.STARTED && !group.isMoving();
    boolean hold =
        keepCabHold(
            holdable, outlook.predicted(), link.cabHold(), change.changing(), startedStopped);
    if (link.setCabHold(hold)) {
      if (hold && !outlook.predicted()) {
        // 没经过待命的调头（正线原地折返）：调头后排上的发车动作撤掉，扣着等车掌坐进车尾端。
        group.getActions().clear();
        group.stop();
      } else if (!hold) {
        // 换好了（或不必换）：请调度层马上按自动运行发车。
        drivers.refreshSignal(group);
      }
    }
    return false;
  }

  /**
   * 换端扣车这一拍之后是否还扣着：从终点站待命（派车还没放行）起扣，或没经过待命的调头（正线原地折返）开始换端时列车还停着就扣，已在扣的到换端完成为止。
   *
   * @param holdable 车上没有人工驾驶的驾驶员、编组不止一节
   * @param predicted 派车还没放行
   * @param holding 此刻扣着
   * @param changing 车掌正在换端
   * @param startedStopped 这一拍开始计时换端、列车还停着
   */
  static boolean keepCabHold(
      boolean holdable,
      boolean predicted,
      boolean holding,
      boolean changing,
      boolean startedStopped) {
    return holdable && (predicted || (changing && (holding || startedStopped)));
  }

  /** 车掌换端看的发车端：有驾驶员时跟驾驶员；只有车掌时终点站待命按线路图预计（待命期间只查一次），其余时候车头端发车。 */
  private GuardCabChange.Outlook outlook(
      GuardSession session, MinecartGroup group, String trainName) {
    Optional<GuardCabChange.Outlook> fromDriver = drivers.driverOutlook(group);
    if (fromDriver.isPresent()) {
      session.setLayoverDeparture(null);
      return fromDriver.get();
    }
    if (!drivers.atLayover(trainName)) {
      session.setLayoverDeparture(null);
      return GuardCabChange.Outlook.RUNNING;
    }
    CabSeats.Departure departure = session.layoverDeparture();
    if (departure == null) {
      departure = drivers.layoverDeparture(group);
      session.setLayoverDeparture(departure);
    }
    return new GuardCabChange.Outlook(departure, true);
  }

  /**
   * 处理一拍换端的结果。
   *
   * @return 值乘是否已经结束
   */
  private boolean handleCabChange(
      Player player,
      GuardSession session,
      MinecartGroup group,
      GuardCabChange.Event event,
      long now) {
    GuardCabChange change = session.cabChange();
    String car = String.valueOf(GuardCabChange.targetCar(change.target(), group.size()));
    switch (event) {
      case ANNOUNCED -> {
        player.sendMessage(locale.component("drive.guard.cab-change.announce", Map.of("car", car)));
        player.sendMessage(locale.component("drive.guard.cab-change.offer", Map.of("car", car)));
      }
      case STARTED -> {
        player.sendMessage(
            locale.component(
                "drive.guard.cab-change.start",
                Map.of("car", car, "seconds", GuardDisplay.seconds(change.remainingTicks(now)))));
        player.sendMessage(locale.component("drive.guard.cab-change.offer", Map.of("car", car)));
        notifyDriverOf(session, "drive.guard.driver.cab-change", car);
      }
      case COMPLETED -> {
        adoptSeat(player, session, group);
        notice(session, "drive.guard.cab-change.done", Map.of("car", car));
        notifyDriverOf(session, "drive.guard.driver.cab-changed", car);
      }
      case TIMED_OUT -> {
        if (!moveGuard(player, session, group, change.target())) {
          stop(session.playerId(), GuardSession.EndReason.CAB_CHANGE);
          return true;
        }
        player.sendMessage(
            locale.component("drive.guard.cab-change.timeout-moved", Map.of("car", car)));
        notifyDriverOf(session, "drive.guard.driver.cab-changed", car);
      }
      case CANCELLED -> notice(session, "drive.guard.cab-change.cancelled", Map.of());
      case NONE -> {}
    }
    return false;
  }

  private void notifyDriverOf(GuardSession session, String key, String car) {
    drivers
        .driverOf(session.link().currentTrainName())
        .ifPresent(
            driver ->
                drivers.notifyDriver(
                    driver, key, Map.of("guard", session.playerName(), "car", car), null));
  }

  /** 坐进了要换到的那一端：预留改到此刻所坐的座位。 */
  private static void adoptSeat(Player player, GuardSession session, MinecartGroup group) {
    String trainName = group.getProperties().getTrainName();
    SeatLocator.locate(player)
        .filter(found -> found.trainName().equals(trainName))
        .ifPresent(
            found -> CabSeatKey.of(group, found).ifPresent(key -> session.moveSeat(key, found)));
  }

  /** 车掌此刻所坐的座位在这列车的哪一端；不在这列车的驾驶室里时为 {@link CabSeats.End#NONE}。 */
  private CabSeats.End seatedEnd(
      Player player, GuardSession session, MinecartGroup group, long now) {
    String trainName = group.getProperties().getTrainName();
    return SeatLocator.locate(player)
        .filter(found -> found.trainName().equals(trainName))
        .map(found -> cabSeats(session, group, now).endOf(found))
        .orElse(CabSeats.End.NONE);
  }

  /** 驾驶室座位：同一编组、同样节数时每秒最多重读一次（挂上或摘下车厢时马上重读）。 */
  private CabSeats cabSeats(GuardSession session, MinecartGroup group, long now) {
    CabSeatsMemo memo =
        CabSeatsMemo.refresh(
            session.cabSeatsMemo(), group, config.get().driver().cabSeatNames(), now);
    session.setCabSeatsMemo(memo);
    return memo.seats();
  }

  /** 直接把车掌送进要换到的那一端（换端超时、点了传送入座）；驾驶员也在换端时一起送（见 {@link DriverSide#moveWithGuard}）。 */
  private boolean moveGuard(
      Player player, GuardSession session, MinecartGroup group, CabSeats.End end) {
    session.setMoving(true);
    try {
      return drivers.moveWithGuard(
          group.getProperties().getTrainName(),
          end,
          () -> moveGuardTo(player, session, group, end));
    } finally {
      session.setMoving(false);
    }
  }

  /**
   * 让车掌坐进某一端驾驶室的空座位，预留改到这个座位，换端完成。
   *
   * @return 是否已坐进去；离列车太远、不在同一世界、那一端没有空的驾驶座时为 {@code false}
   */
  private boolean moveGuardTo(
      Player player, GuardSession session, MinecartGroup group, CabSeats.End end) {
    CabSeats cabs = SeatLocator.cabSeats(group, config.get().driver().cabSeatNames());
    Optional<SeatBinding> seat = SeatLocator.enterCab(player, group, cabs, end);
    Optional<CabSeatKey> key = seat.flatMap(binding -> CabSeatKey.of(group, binding));
    if (key.isEmpty()) {
      return false;
    }
    session.moveSeat(key.get(), seat.get());
    session.cabChange().finish();
    return true;
  }

  /**
   * 驾驶员被直接送进发车端驾驶室（准备时间不足、换端超时、点了直接换端）：车上的车掌预留的座位不在另一头时一起送过去。车掌坐在驾驶员要去的那一端时先请下来，
   * 驾驶员入座后再送车掌，两人不会抢同一个座位。
   *
   * @param driverEnd 驾驶员要去的那一端
   * @param seatDriver 送驾驶员入座
   * @return 驾驶员是否已入座
   */
  public boolean moveWithDriver(
      MinecartGroup group, CabSeats.End driverEnd, BooleanSupplier seatDriver) {
    CabSeats.End guardEnd = GuardCabChange.opposite(driverEnd);
    GuardSession session =
        group.size() < 2 || guardEnd == CabSeats.End.NONE
            ? null
            : guardOfTrain(group.getProperties().getTrainName()).orElse(null);
    Player player = session == null ? null : Bukkit.getPlayer(session.playerId());
    if (player == null
        || !updateBinding(session, group)
        || GuardCabChange.endOfCar(session.binding().memberIndex(), group.size()) == guardEnd) {
      return seatDriver.getAsBoolean();
    }
    session.setMoving(true);
    try {
      if (seatedEnd(player, session, group, Bukkit.getCurrentTick()) == driverEnd) {
        player.leaveVehicle();
      }
      boolean driverSeated = seatDriver.getAsBoolean();
      if (moveGuardTo(player, session, group, guardEnd)) {
        player.sendMessage(
            locale.component(
                "drive.guard.cab-change.moved-with-driver",
                Map.of("car", String.valueOf(GuardCabChange.targetCar(guardEnd, group.size())))));
      } else if (player.getVehicle() == null) {
        SeatLocator.reseat(player, group, session.binding());
      }
      return driverSeated;
    } finally {
      session.setMoving(false);
    }
  }

  /**
   * 预留座位：车掌值乘期间，别人（乘客、驾驶员）不能坐进车掌预留的座位；车掌换端时预留先让出来。
   *
   * @return 是否放行这次入座
   */
  public boolean allowSeatEnter(
      Entity entity, MinecartMember<?> member, java.util.function.IntSupplier seatIndex) {
    if (sessions.isEmpty() || member == null || member.getEntity() == null) {
      return true;
    }
    UUID car = member.getEntity().getUniqueId();
    UUID entering = entity == null ? null : entity.getUniqueId();
    int index = -1;
    for (GuardSession session : sessions.values()) {
      if (!session.seat().member().equals(car)) {
        continue;
      }
      // 只在有预留座位的车厢才去数座位序号（要逐个看座位附件）。
      if (index < 0) {
        index = seatIndex.getAsInt();
        if (index < 0) {
          return true;
        }
      }
      UUID yieldTo =
          session.seatReleased()
              ? drivers.driverOf(session.link().currentTrainName()).orElse(null)
              : null;
      if (!blocksSeat(
          session.seat(), session.playerId(), yieldTo, new CabSeatKey(car, index), entering)) {
        continue;
      }
      if (entity instanceof Player player) {
        player.sendActionBar(
            locale.component("drive.guard.seat.reserved", Map.of("guard", session.playerName())));
      }
      return false;
    }
    return true;
  }

  /**
   * 车掌预留的座位拦不拦这次入座：正是这个座位、进来的不是车掌本人，也不是换端时预留让给的驾驶员。
   *
   * @param reserved 车掌预留的座位
   * @param guardId 车掌
   * @param yieldTo 换端时预留让给的驾驶员；没在换端、或车上没有驾驶员时为 {@code null}
   * @param seat 要坐的座位
   * @param entering 要坐进来的实体；不明时为 {@code null}
   */
  static boolean blocksSeat(
      CabSeatKey reserved, UUID guardId, UUID yieldTo, CabSeatKey seat, UUID entering) {
    return reserved.equals(seat)
        && !guardId.equals(entering)
        && !(yieldTo != null && yieldTo.equals(entering));
  }

  // ---- 离座与入座 ----

  /** 潜行键状态变化（输入事件）。 */
  public void noteSneakInput(UUID playerId, boolean sneaking) {
    sessionOf(playerId).ifPresent(session -> session.setSneakHeld(sneaking));
  }

  /** 原版下车事件上的同一道判定：只管潜行键此刻按着的车掌，插件自己挪座位不受影响。 */
  public boolean allowDismount(Player player) {
    GuardSession session = sessions.get(player.getUniqueId());
    return session == null || !session.sneakHeld() || allowSeatExit(player);
  }

  /** 车掌按 Shift 离座：停稳且车门开着时放行（下到站台监视），行驶中、车门关着时拦下。 */
  public boolean allowSeatExit(Player player) {
    GuardSession session = sessions.get(player.getUniqueId());
    if (session == null) {
      return true;
    }
    Optional<MinecartGroup> group = findGroup(session);
    if (group.isEmpty()) {
      return true;
    }
    if (group.get().isMoving()) {
      if (noticeBlockedExit(session)) {
        player.sendMessage(locale.component("drive.guard.seat-exit.moving"));
      }
      return false;
    }
    // 换端途中：车门关着也可以下车走到另一端。
    if (!session.anyDoorOpen() && !session.cabChange().changing()) {
      if (noticeBlockedExit(session)) {
        notice(session, "drive.guard.seat-exit.doors-closed", Map.of());
      }
      return false;
    }
    if (!session.cabChange().changing()) {
      placeOnPlatformLater(player, session, group.get());
    }
    return true;
  }

  /** 按 Shift 被拦时要不要提示（与驾驶员同一套节流）：按住不放时每拍都有离座请求（两个事件各问一次），同一次按键只提示一次，连按也隔一段时间才再提示。 */
  private static boolean noticeBlockedExit(GuardSession session) {
    return session
            .exitGuard()
            .decide(false, true, false, Long.MIN_VALUE, false, Bukkit.getCurrentTick())
        == SeatExitGuard.Decision.MOVING;
  }

  /** 车掌下车监视看的那节车厢：本站自己那节开门（或全列开门、不在停站）时就是自己那节；停车位置标只开部分车厢、自己那节不开时， 是离自己最近的一节开门车厢。 */
  private static int watchCar(
      GuardSession session, MinecartGroup group, Optional<DriverStationStop> stop) {
    int own = session.binding().memberIndex();
    if (stop.isEmpty() || stop.get().doorCars().all()) {
      return own;
    }
    int nearest = -1;
    int nearestGap = Integer.MAX_VALUE;
    int index = 0;
    for (MinecartMember<?> member : group) {
      int i = index++;
      if (member.getEntity() == null
          || !stop.get().doorCars().includes(member.getEntity().getUniqueId())) {
        continue;
      }
      if (i == own) {
        return own;
      }
      int gap = Math.abs(i - own);
      if (gap < nearestGap) {
        nearestGap = gap;
        nearest = i;
      }
    }
    return nearest < 0 ? own : nearest;
  }

  /**
   * 下车监视时车掌那节车厢不开门（停车位置标只开部分车厢，车尾可能在站台外）：下一拍把车掌送到最近一节开门车厢旁的站台上，
   * 免得落到没有站台的地方。站台在哪一侧已知时只找那一侧（找不到就不送，免得落到邻线轨道上）， 不知道时两侧都试。同一拍只安排一次（TrainCarts 的离座事件与原版下车事件都会问到这里）。
   */
  private void placeOnPlatformLater(Player player, GuardSession session, MinecartGroup group) {
    long nowTick = Bukkit.getCurrentTick();
    if (session.platformPlacementTick() == nowTick) {
      return;
    }
    Optional<DriverStationStop> stop = session.link().stationStop();
    int own = session.binding().memberIndex();
    int index = watchCar(session, group, stop);
    if (stop.isEmpty() || index == own || index < 0 || index >= group.size()) {
      return;
    }
    org.bukkit.Location car = group.get(index).getEntity().getLocation();
    org.bukkit.World world = car.getWorld();
    if (world == null) {
      return;
    }
    Optional<org.bukkit.util.Vector> spot =
        stop.get().platformFace().isPresent()
            ? PickupSpot.findOnSide(
                car.toVector(),
                stop.get().platformFace().get().getDirection(),
                PickupSpot.standable(world))
            : PickupSpot.find(
                car.toVector(), StopAlignment.travel(group), PickupSpot.standable(world));
    if (spot.isEmpty()) {
      return;
    }
    session.setPlatformPlacementTick(nowTick);
    org.bukkit.util.Vector at = spot.get();
    int carNumber = index + 1;
    Bukkit.getScheduler()
        .runTask(
            plugin,
            () -> {
              if (!player.isOnline()
                  || player.getVehicle() != null
                  || !sessions.containsKey(player.getUniqueId())) {
                return;
              }
              org.bukkit.Location target =
                  new org.bukkit.Location(
                      world,
                      at.getX(),
                      at.getY(),
                      at.getZ(),
                      player.getLocation().getYaw(),
                      player.getLocation().getPitch());
              player.teleport(target);
              notice(
                  session,
                  "drive.guard.seat-exit.placed",
                  Map.of("car", String.valueOf(carNumber)));
            });
  }

  /** 车门已关好、车掌还没回座：每站在聊天栏发一次带“传送回座位”按钮的提示。 */
  private void offerReturnSeat(Player player, GuardSession session, boolean seated) {
    // 终点换端途中要去的是另一端，侧边栏“换端”一行另有提示。
    if (seated || session.returnOffered() || session.cabChange().changing()) {
      return;
    }
    boolean waiting =
        session
                .link()
                .stationStop()
                .filter(stop -> stop.phase() == Phase.WAIT_DEPARTURE)
                .isPresent()
            && session.link().work().map(work -> !work.released()).orElse(false);
    if (!waiting) {
      return;
    }
    session.setReturnOffered(true);
    player.sendMessage(locale.component("drive.guard.return-seat-offer"));
  }

  /**
   * 车掌在站台上右键自己的列车：回到预留的车掌座位。
   *
   * @return 已处理（是车掌、点的是自己的列车）
   */
  public boolean onEntityClick(Player player, Entity clicked) {
    GuardSession session = sessions.get(player.getUniqueId());
    if (session == null || player.getVehicle() != null || clicked == null) {
      return session != null;
    }
    MinecartMember<?> member = MinecartMemberStore.getFromEntity(clicked);
    // 车厢刚被移走（存车、拆挂、销毁）的同一拍里也会点到：这时取编组 TrainCarts 会抛异常
    MinecartGroup group =
        member == null || member.isUnloaded() || clicked.isDead() || !clicked.isValid()
            ? null
            : member.getGroup();
    Optional<MinecartGroup> own = findGroup(session);
    if (group == null || own.isEmpty() || own.get() != group) {
      return true;
    }
    Bukkit.getScheduler()
        .runTask(
            plugin,
            () -> {
              if (sessions.get(player.getUniqueId()) != session || player.getVehicle() != null) {
                return;
              }
              GuardCabChange change = session.cabChange();
              if (change.changing()) {
                // 换端途中：点的是要换到的那一端的车厢才坐进去，否则提示去第几节。
                MinecartMember<?> target =
                    change.target() == CabSeats.End.TAIL ? group.tail() : group.head();
                String car =
                    String.valueOf(GuardCabChange.targetCar(change.target(), group.size()));
                if (target == member && moveGuardTo(player, session, group, change.target())) {
                  notice(session, "drive.guard.cab-change.done", Map.of("car", car));
                  notifyDriverOf(session, "drive.guard.driver.cab-changed", car);
                } else {
                  notice(session, "drive.guard.cab-change.go-to", Map.of("car", car));
                }
                return;
              }
              if (!SeatLocator.reseat(player, group, session.binding())) {
                notice(session, "drive.guard.seat.unavailable", Map.of());
              }
            });
    return true;
  }

  // ---- 内部 ----

  private Optional<MinecartGroup> findGroup(GuardSession session) {
    GuardLink link = session.link();
    MinecartGroup cached = session.lastGroup();
    // 每 tick 都要找：编组还有效、还是同一份列车属性时直接用，不必扫一遍全服编组。
    if (cached != null && cached.isValid() && cached.getProperties() == link.properties()) {
      return Optional.of(cached);
    }
    Optional<MinecartGroup> found = Optional.empty();
    if (link.properties() != null && link.properties().getTrainName() != null) {
      found = SeatLocator.findGroup(link.properties().getTrainName());
    }
    if (found.isEmpty()) {
      found = SeatLocator.findGroup(link.trainName());
    }
    session.setLastGroup(found.orElse(null));
    return found;
  }

  /** 车掌离列车超过这么远（方块）且列车在开，算漏乘。 */
  private static final double LEFT_BEHIND_BLOCKS = 48.0;

  /** 车掌不在列车所在的世界，或离每节车厢都超过 {@link #LEFT_BEHIND_BLOCKS}。 */
  private static boolean leftBehind(Player player, MinecartGroup group) {
    org.bukkit.Location at = player.getLocation();
    double limit = LEFT_BEHIND_BLOCKS * LEFT_BEHIND_BLOCKS;
    for (int index = 0; index < group.size(); index++) {
      MinecartMember<?> member = group.get(index);
      if (member == null) {
        continue;
      }
      org.bukkit.Location car = member.getEntity().getLocation();
      if (car.getWorld() != null
          && car.getWorld().equals(at.getWorld())
          && car.distanceSquared(at) <= limit) {
        return false;
      }
    }
    return true;
  }

  /** 按车厢实体找回座位此刻在第几节车厢；车厢不在编组里了返回 false。 */
  private static boolean updateBinding(GuardSession session, MinecartGroup group) {
    String trainName = group.getProperties().getTrainName();
    for (int index = 0; index < group.size(); index++) {
      MinecartMember<?> member = group.get(index);
      if (member != null && member.getEntity().getUniqueId().equals(session.seat().member())) {
        SeatBinding binding = session.binding();
        if (binding.memberIndex() != index || !binding.trainName().equals(trainName)) {
          session.setBinding(new SeatBinding(trainName, index, session.seat().seatIndex()));
        }
        return true;
      }
    }
    return false;
  }

  private static boolean seated(Player player, GuardSession session, MinecartGroup group) {
    return SeatLocator.locate(player)
        .flatMap(binding -> CabSeatKey.of(group, binding))
        .filter(session.seat()::equals)
        .isPresent();
  }

  private GuardDisplay.Snapshot snapshot(
      GuardSession session, MinecartGroup group, boolean seated, long now) {
    Optional<UUID> driver = drivers.driverOf(session.link().currentTrainName());
    boolean ato = driver.map(drivers::driverAto).orElse(false);
    Optional<String> driverName =
        driver.filter(id -> !drivers.driverAto(id)).map(Bukkit::getPlayer).map(Player::getName);
    Optional<GuardDisplay.StopState> stop =
        session
            .link()
            .stationStop()
            .flatMap(
                current ->
                    session
                        .link()
                        .work()
                        .map(
                            work ->
                                new GuardDisplay.StopState(
                                    current.stationName(),
                                    current.phase(),
                                    DriverDoorSide.required(
                                        current, DriveDoors.doorFacing(group, session)),
                                    session.isLeftDoorOpen(),
                                    session.isRightDoorOpen(),
                                    session.doorsClosing(now),
                                    current.phase() == Phase.DWELL
                                        ? current.dwellRemainingTicks()
                                        : work.remainingTicks(current.phase()),
                                    work.exitOpen(),
                                    work.confirmed(),
                                    work.released(),
                                    current.awaitingStationMaster())));
    GuardCabChange change = session.cabChange();
    Optional<GuardDisplay.CabChangeState> cabChange =
        change.changing()
            ? Optional.of(
                new GuardDisplay.CabChangeState(
                    GuardCabChange.targetCar(change.target(), group.size()),
                    change.remainingTicks(now)))
            : Optional.empty();
    return new GuardDisplay.Snapshot(
        group.getProperties().getTrainName(),
        driverName,
        ato,
        stop,
        seated,
        session.link().timeoutStops(),
        cabChange,
        stop.isEmpty() ? drivers.nextStationOf(group) : Optional.empty(),
        drivers.skipOrderOf(group));
  }

  private void refreshHotbar(Player player, GuardSession session, boolean force) {
    long now = Bukkit.getCurrentTick();
    Optional<GuardStopWork> work =
        session.link().stationStop().flatMap(stop -> session.link().work());
    GuardHotbar.ConfirmLamp lamp =
        work.map(
                w ->
                    w.confirmed()
                        ? GuardHotbar.ConfirmLamp.DONE
                        : w.exitOpen() ? GuardHotbar.ConfirmLamp.GO : GuardHotbar.ConfirmLamp.STOP)
            .orElse(GuardHotbar.ConfirmLamp.STOP);
    GuardHotbar.View view =
        new GuardHotbar.View(
            session.isLeftDoorOpen(),
            session.isRightDoorOpen(),
            session.doorsClosing(now),
            work.map(w -> !w.canReport()).orElse(false),
            lamp,
            session.buzzer().ringing(clock.now(session.playerId())),
            session.link().emergencyHold());
    if (!force && view.equals(session.view())) {
      return;
    }
    session.setHotbar(
        view, new HotbarRewriter<>(GuardHotbar.build(locale, view), session::menuTopSize));
    player.updateInventory();
  }

  // ---- 车掌任务 ----

  /** 多久推进一次已领取的车掌任务（tick）。 */
  private static final long CLAIM_POLL_TICKS = 20L;

  /**
   * 车掌任务板领取一班车掌。
   *
   * @return 给玩家的提示语言键
   */
  public String claimFromBoard(Player player, TaskBoardHolder holder, TaskBoardEntries.Row row) {
    DriverTaskManager.TaskSpec spec =
        new DriverTaskManager.TaskSpec(
            row.key(),
            row.routeCode(),
            holder.operatorCode(),
            holder.stationCode(),
            holder.stationName(),
            row.nodeId(),
            row.stopSequence(),
            row.plannedDeparture(),
            row.trainName(),
            -1,
            "",
            "",
            false,
            GuardTask.SOURCE_BOARD,
            Map.of(),
            true);
    GuardTasks.ClaimOutcome outcome = claim(player, spec, row.cancelled() || row.terminating());
    return "drive.guard.task.claim."
        + outcome.name().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
  }

  /**
   * 领取或派出一班车掌（任务板与插件共用）：车掌功能可用、不在值乘、不在担任别的角色（驾驶、已领驾驶任务、值守信号楼）；一个车次一名车掌、一名玩家一个未结束的任务。
   *
   * @param unavailable 车次已取消或在接班站终到
   */
  public GuardTasks.ClaimOutcome claim(
      Player player, DriverTaskManager.TaskSpec spec, boolean unavailable) {
    UUID id = player.getUniqueId();
    if (!available()) {
      return GuardTasks.ClaimOutcome.DISABLED;
    }
    if (sessions.containsKey(id)) {
      return GuardTasks.ClaimOutcome.ON_DUTY;
    }
    Optional<CrewDuty.Role> other = crew.busyOtherThan(id, CrewDuty.Role.GUARD);
    if (other.isPresent()) {
      return switch (other.get()) {
        case SIGNALLER -> GuardTasks.ClaimOutcome.SIGNALLER_ON_DUTY;
        case STATION_MASTER -> GuardTasks.ClaimOutcome.STATION_MASTER_ON_DUTY;
        case INSPECTOR -> GuardTasks.ClaimOutcome.INSPECTOR_ON_DUTY;
        default -> GuardTasks.ClaimOutcome.DRIVING;
      };
    }
    GuardTasks.ClaimOutcome outcome =
        tasks.register(id, player.getName(), spec, unavailable, Instant.now());
    if (outcome == GuardTasks.ClaimOutcome.CLAIMED) {
      ensureTask();
    }
    return outcome;
  }

  /**
   * 插件派一个车掌任务（不看任务板的时间窗、不要求玩家在车站附近），成功时按需告诉玩家去哪里接班。
   *
   * @param notify 是否给玩家发领取提示
   */
  public GuardTasks.ClaimOutcome assign(
      Player player, DriverTaskManager.TaskSpec spec, boolean notify) {
    GuardTasks.ClaimOutcome outcome = claim(player, spec, false);
    if (outcome == GuardTasks.ClaimOutcome.CLAIMED && notify) {
      Map<String, String> values = new java.util.HashMap<>();
      values.put("route", spec.routeCode() == null ? "" : spec.routeCode());
      values.put("trip", spec.key().tripCode());
      values.put("station", spec.stationName() == null ? "" : spec.stationName());
      values.put("handover", spec.handoverStationName() == null ? "" : spec.handoverStationName());
      player.sendMessage(
          locale.component(
              spec.handoverStopSequence() >= 0
                  ? "drive.guard.task.claim.assigned-interval"
                  : "drive.guard.task.claim.assigned",
              values));
    }
    return outcome;
  }

  /** 推进已领取的任务：对上列车、到接班站时提示上车并在坐进车掌那一端后上岗、过时作废。 */
  private void tickClaims() {
    List<GuardTask> claimed = tasks.claimed();
    if (claimed.isEmpty()) {
      return;
    }
    Instant now = Instant.now();
    for (GuardTask task : claimed) {
      Optional<TripTrain> train = drivers.trainForTrip(task.key());
      if (train.isPresent() && task.heldTrain() == null) {
        task.setTrainName(train.get().trainName());
      }
      int last = train.map(TripTrain::lastStopSequence).orElse(-1);
      boolean dwelling = train.isPresent() && drivers.dwelling(train.get().trainName());
      switch (GuardTasks.step(task, train.isPresent(), last, dwelling, now)) {
        case EXPIRE_DEPARTED -> endClaim(task, GuardTask.State.EXPIRED, "departed");
        case EXPIRE_TIMEOUT -> endClaim(task, GuardTask.State.EXPIRED, "timeout");
        case BOARD -> board(task, train.get().trainName(), null);
        case WAIT -> {
          if (task.heldTrain() != null) {
            board(task, task.heldTrain(), task.heldDeparture());
          }
        }
      }
    }
  }

  /** 列车停在接班站（或始发站扣着等车掌）：坐进车掌那一端的驾驶室即上岗，否则提示坐第几节。 */
  private void board(GuardTask task, String trainName, CabSeats.Departure layoverDeparture) {
    Player player = Bukkit.getPlayer(task.playerId());
    if (player == null || !player.isOnline()) {
      return;
    }
    Map<String, String> values = new java.util.HashMap<>();
    values.put("trip", task.key().tripCode());
    values.put("train", trainName);
    values.put("station", task.stationName());
    GuardSession session = sessions.get(task.playerId());
    if (session != null) {
      if (session.link().currentTrainName().equalsIgnoreCase(trainName)) {
        attachTask(player, session, trainName);
      } else {
        player.sendActionBar(locale.component("drive.guard.task.busy", values));
      }
      return;
    }
    if (crew.busyOtherThan(task.playerId(), CrewDuty.Role.GUARD).isPresent()) {
      player.sendActionBar(locale.component("drive.guard.task.busy", values));
      return;
    }
    CabSeats.End end = guardEndFor(layoverDeparture);
    int cars = SeatLocator.findGroup(trainName).map(MinecartGroup::size).orElse(1);
    values.put("car", String.valueOf(GuardCabChange.targetCar(end, cars)));
    values.put("cars", String.valueOf(cars));
    Optional<SeatBinding> seat = SeatLocator.locate(player);
    if (seat.isPresent() && seat.get().trainName().equalsIgnoreCase(trainName)) {
      StartOutcome outcome = start(player, layoverDeparture);
      if (outcome == StartOutcome.STARTED) {
        return;
      }
      if (outcome == StartOutcome.CANCELLED) {
        // 别的插件不让这名玩家上岗：不再每秒重试，这一班车掌作废。
        endClaim(task, GuardTask.State.INTERRUPTED, "cancelled");
        return;
      }
      player.sendActionBar(
          locale.component(
              outcome == StartOutcome.NOT_TAIL_CAB
                  ? cabKey("drive.guard.task.wrong-cab", end)
                  : "drive.guard.command.start."
                      + outcome.name().toLowerCase(java.util.Locale.ROOT).replace('_', '-'),
              values));
      return;
    }
    player.sendActionBar(locale.component(cabKey("drive.guard.task.arrived", end), values));
  }

  /** 车掌要坐哪一端：始发站按下一趟发车端的另一头（分不出时两头都行），其余是车尾端。 */
  static CabSeats.End guardEndFor(CabSeats.Departure layoverDeparture) {
    return layoverDeparture == null ? CabSeats.End.TAIL : GuardCabChange.guardEnd(layoverDeparture);
  }

  /** 两头都行时用 {@code -either} 的说法（写两端的车厢号）。 */
  private static String cabKey(String key, CabSeats.End end) {
    return end == CabSeats.End.NONE ? key + "-either" : key;
  }

  /** 结束还没上岗的任务并告诉车掌。 */
  private void endClaim(GuardTask task, GuardTask.State state, String reason) {
    if (!task.finish(state, reason)) {
      return;
    }
    announceFinished(task);
    Player player = Bukkit.getPlayer(task.playerId());
    if (player != null && player.isOnline()) {
      player.sendMessage(
          locale.component(
              "drive.guard.task.ended." + reason,
              Map.of("trip", task.key().tripCode(), "station", task.stationName())));
    }
  }

  /** 值乘中的任务随它那一趟结算或值乘结束了结。 */
  private void finishTask(
      Player player, GuardSession session, DriverTask.State state, String reason) {
    GuardTask task = session.task();
    if (task == null) {
      return;
    }
    session.setTask(null);
    if (!task.finish(taskState(state), reason)) {
      return;
    }
    announceFinished(task);
    if (player != null && player.isOnline() && task.state() == GuardTask.State.COMPLETED) {
      player.sendMessage(
          locale.component("drive.guard.task.complete", Map.of("trip", task.key().tripCode())));
    }
  }

  /** 一趟的终态对应的任务终态。 */
  static GuardTask.State taskState(DriverTask.State state) {
    return switch (state) {
      case COMPLETED -> GuardTask.State.COMPLETED;
      case ABANDONED -> GuardTask.State.ABANDONED;
      case FAILED -> GuardTask.State.FAILED;
      case EXPIRED -> GuardTask.State.EXPIRED;
      default -> GuardTask.State.INTERRUPTED;
    };
  }

  /** 任务值乘到交班站：列车在交班站停妥（这一趟、车门还没开）即交班，车门交还站台。 */
  private boolean handoverReached(GuardSession session) {
    GuardTask task = session.task();
    if (task == null || task.handoverStationCode().isBlank()) {
      return false;
    }
    Optional<DriverStationStop> stop = session.link().stationStop();
    if (stop.isEmpty()
        || stop.get().phase() == Phase.APPROACH
        || !task.key().equals(session.trackedTrip())) {
      return false;
    }
    return RouteTerminals.stationIdentityOfNode(stop.get().node().value())
        .map(ref -> ref.stationCode().equalsIgnoreCase(task.handoverStationCode()))
        .orElse(false);
  }

  /** 有没有已领取、等着上岗的车掌任务：没有时派车侧不必逐张票去问。 */
  public boolean hasPickupInterest() {
    return tasks.pickupInterest(Instant.now());
  }

  /**
   * 派车侧问：终点站待命车 {@code trainName} 能不能派去跑这一班。这一班有车掌领了、要在始发站上岗时先扣着等他，坐好上岗后放行；等到时限照常派车，这一班车掌作废。
   *
   * @param key 要开的车次；不是表定车次时为 {@code null}
   * @param plannedDeparture 始发站计划发车
   */
  public boolean allowLayoverDispatch(TaskKey key, String trainName, Instant plannedDeparture) {
    if (trainName == null) {
      return true;
    }
    Instant now = Instant.now();
    if (tasks.heldForOther(trainName, key, now)) {
      return false;
    }
    Optional<GuardTask> found = tasks.taskForTrip(key);
    if (found.isEmpty()) {
      return true;
    }
    GuardTask task = found.get();
    Player player = Bukkit.getPlayer(task.playerId());
    // 车掌正在别的车上值乘或在担任别的角色：上不了这列车，扣着只会让这一班白白晚点。
    boolean online =
        player != null
            && player.isOnline()
            && available()
            && (task.state() != GuardTask.State.CLAIMED
                || (!sessions.containsKey(task.playerId())
                    && crew.busyOtherThan(task.playerId(), CrewDuty.Role.GUARD).isEmpty()));
    switch (GuardTasks.layover(task, trainName, online, now)) {
      case HOLD -> {
        return false;
      }
      case GIVE_UP -> {
        endClaim(task, GuardTask.State.EXPIRED, "pickup-timeout");
        return true;
      }
      case START -> {
        CabSeats.Departure departure =
            SeatLocator.findGroup(trainName)
                .map(drivers::layoverDeparture)
                .orElse(CabSeats.Departure.EITHER);
        task.hold(trainName, drivers.pickupDeadline(now, plannedDeparture), departure);
        ensureTask();
        announceHold(player, task);
        return false;
      }
      default -> {
        return true;
      }
    }
  }

  /** 始发站扣车等车掌的通知：坐第几节、还剩几秒，开着接车传送时附“前往”按钮。 */
  private void announceHold(Player player, GuardTask task) {
    CabSeats.End end = guardEndFor(task.heldDeparture());
    int cars = SeatLocator.findGroup(task.heldTrain()).map(MinecartGroup::size).orElse(1);
    long seconds =
        Math.max(0L, java.time.Duration.between(Instant.now(), task.holdDeadline()).toSeconds());
    player.sendMessage(
        locale.component(
            cabKey("drive.guard.task.hold", end),
            Map.of(
                "trip",
                task.key().tripCode(),
                "train",
                task.heldTrain(),
                "station",
                task.stationName(),
                "car",
                String.valueOf(GuardCabChange.targetCar(end, cars)),
                "cars",
                String.valueOf(cars),
                "seconds",
                String.valueOf(seconds))));
    player.sendMessage(locale.component("drive.guard.task.goto-button"));
  }

  /**
   * 放弃车掌任务：还没上岗的直接作废，值乘中的结束值乘。
   *
   * @return 给玩家的提示语言键
   */
  public String abandonTask(Player player) {
    return abandonTask(player.getUniqueId(), "command")
        ? "drive.guard.task.abandoned"
        : "drive.guard.task.none";
  }

  /**
   * 放弃车掌任务（命令与插件共用）。
   *
   * @param reason 写进还没上岗的任务的结束原因
   * @return 玩家是否有未结束的任务
   */
  public boolean abandonTask(UUID playerId, String reason) {
    Optional<GuardTask> task = tasks.activeTaskOf(playerId);
    if (task.isEmpty()) {
      return false;
    }
    if (task.get().state() == GuardTask.State.CLAIMED) {
      task.get().finish(GuardTask.State.ABANDONED, reason == null ? "" : reason);
      announceFinished(task.get());
    } else {
      stop(playerId, GuardSession.EndReason.COMMAND);
    }
    return true;
  }

  /**
   * 前往接班：列车停在接班站（或始发站扣着等车掌）、玩家就在附近时直接坐进车掌那一端的驾驶室；离得远时，始发站扣车且开着接车传送才送到驾驶室旁。
   *
   * @return 给玩家的提示语言键
   */
  public String gotoTask(Player player) {
    Optional<GuardTask> claimed =
        tasks
            .activeTaskOf(player.getUniqueId())
            .filter(task -> task.state() == GuardTask.State.CLAIMED);
    if (claimed.isEmpty()) {
      return "drive.guard.task.goto.none";
    }
    GuardTask task = claimed.get();
    String trainName = task.heldTrain();
    CabSeats.Departure departure = task.heldDeparture();
    if (trainName == null) {
      Optional<TripTrain> train = drivers.trainForTrip(task.key());
      if (train.isEmpty()
          || train.get().lastStopSequence() != task.takeoverStopSequence()
          || !drivers.dwelling(train.get().trainName())) {
        return "drive.guard.task.goto.not-arrived";
      }
      trainName = train.get().trainName();
    }
    Optional<MinecartGroup> group = SeatLocator.findGroup(trainName);
    if (group.isEmpty()) {
      return "drive.guard.task.goto.not-arrived";
    }
    CabSeats.End end = guardEndFor(departure);
    if (end == CabSeats.End.NONE) {
      end = CabSeats.End.TAIL;
    }
    if (SeatLocator.cabMember(player, group.get(), end) != null) {
      player.closeInventory();
      CabSeats cabs = SeatLocator.cabSeats(group.get(), config.get().driver().cabSeatNames());
      return SeatLocator.enterCab(player, group.get(), cabs, end).isPresent()
          ? "drive.guard.task.goto.seated"
          : "drive.guard.task.goto.no-seat";
    }
    if (task.heldTrain() != null && config.get().driver().pickupTeleport()) {
      String key = drivers.teleportBesideCab(player, trainName, end);
      return key.equals("drive.task.goto.teleported") ? "drive.guard.task.goto.teleported" : key;
    }
    return "drive.guard.task.goto.far";
  }

  /** 车掌任务状况。 */
  public void sendTaskStatus(Player player) {
    Optional<GuardTask> found = tasks.taskOf(player.getUniqueId());
    if (found.isEmpty()) {
      player.sendMessage(locale.component("drive.guard.task.none"));
      return;
    }
    GuardTask task = found.get();
    Map<String, String> values = new java.util.HashMap<>();
    values.put("trip", task.key().tripCode());
    values.put("route", task.routeCode());
    values.put("station", task.stationName());
    values.put(
        "time",
        org.fetarute.fetaruteTCAddon.drive.driver.task.TaskBoard.format(task.plannedDeparture()));
    values.put("train", task.trainName() == null ? "-" : task.trainName());
    values.put(
        "state",
        locale.text(
            "drive.guard.task.state." + task.state().name().toLowerCase(java.util.Locale.ROOT)));
    player.sendMessage(locale.component("drive.guard.task.status", values));
    if (!task.handoverStationCode().isBlank()) {
      player.sendMessage(
          locale.component(
              "drive.guard.task.status-handover", Map.of("station", task.handoverStationName())));
    }
  }

  // ---- 公开 API ----

  /** 任务结束只对外报一次。 */
  private void announceFinished(GuardTask task) {
    if (task.announceFinish()) {
      callEvent(new GuardTaskFinishedEvent(GuardViews.of(task)));
    }
  }

  /**
   * 发出车掌事件：先刷新快照（监听方可能转到其他线程读），监听器出错只记日志。
   *
   * @return 可取消的事件没有被取消
   */
  private boolean callEvent(Event event) {
    refreshViews();
    try {
      Bukkit.getPluginManager().callEvent(event);
    } catch (RuntimeException ex) {
      plugin.getLogger().warning("车掌事件处理失败: " + event.getEventName() + " " + ex);
    }
    return !(event instanceof Cancellable cancellable) || !cancellable.isCancelled();
  }

  /** 刷新给公开 API 的快照（主线程）。 */
  void refreshViews() {
    Map<UUID, GuardApi.TaskView> nextTasks = new java.util.HashMap<>();
    for (GuardTask found : tasks.all()) {
      nextTasks.put(found.playerId(), GuardViews.of(found));
    }
    Map<UUID, GuardApi.DutyView> nextDuties = new java.util.HashMap<>();
    Map<String, UUID> nextTrains = new java.util.HashMap<>();
    for (GuardSession session : sessions.values()) {
      GuardApi.DutyView duty = dutyViewOf(session);
      nextDuties.put(session.playerId(), duty);
      nextTrains.put(duty.trainName().toLowerCase(java.util.Locale.ROOT), session.playerId());
    }
    taskViews = Map.copyOf(nextTasks);
    dutyViews = Map.copyOf(nextDuties);
    guardByTrain = Map.copyOf(nextTrains);
  }

  private static GuardApi.DutyView dutyViewOf(GuardSession session) {
    return new GuardApi.DutyView(
        session.playerId(),
        session.link().currentTrainName(),
        Optional.ofNullable(session.task()).map(GuardTask::taskId),
        session.link().stationStop().map(DriverStationStop::stationName),
        session.link().completedStops(),
        session.link().timeoutStops(),
        session.link().emergencyHold());
  }

  /** 玩家的车掌任务：主线程上读当场的，其他线程读快照。 */
  public Optional<GuardApi.TaskView> taskView(UUID playerId) {
    if (playerId == null) {
      return Optional.empty();
    }
    if (Bukkit.isPrimaryThread()) {
      return tasks.taskOf(playerId).map(GuardViews::of);
    }
    return Optional.ofNullable(taskViews.get(playerId));
  }

  /** 玩家的值乘：主线程上读当场的，其他线程读快照。 */
  public Optional<GuardApi.DutyView> dutyView(UUID playerId) {
    if (playerId == null) {
      return Optional.empty();
    }
    if (Bukkit.isPrimaryThread()) {
      return Optional.ofNullable(sessions.get(playerId)).map(GuardSessionManager::dutyViewOf);
    }
    return Optional.ofNullable(dutyViews.get(playerId));
  }

  /** 这列车上的车掌：主线程上按当前车名当场找，其他线程读快照。 */
  public Optional<UUID> guardOfTrainName(String trainName) {
    if (trainName == null) {
      return Optional.empty();
    }
    if (Bukkit.isPrimaryThread()) {
      for (GuardSession session : sessions.values()) {
        if (session.link().currentTrainName().equalsIgnoreCase(trainName)) {
          return Optional.of(session.playerId());
        }
      }
      return Optional.empty();
    }
    return Optional.ofNullable(guardByTrain.get(trainName.toLowerCase(java.util.Locale.ROOT)));
  }

  /** 侧边栏最上面一行“提示”：按钮的反馈、超时与演练结果，下一拍就显示。 */
  private void notice(GuardSession session, String key, Map<String, String> values) {
    session.showNotice(
        new DriveSidebarRows.Row(NOTICE_LABEL, key, values),
        Bukkit.getCurrentTick() + NOTICE_HOLD_TICKS);
  }

  /** 超时代做、监视不合格、紧急停车、演练结果、驾驶员呼叫这类要紧的事：侧边栏提示之外也发到聊天框，过后还查得到。 */
  private void alert(Player player, GuardSession session, String key, Map<String, String> values) {
    notice(session, key, values);
    player.sendMessage(
        locale.component(
            "drive.guard.alert",
            net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.component(
                "text", locale.component(key, values))));
  }
}
