package org.fetarute.fetaruteTCAddon.drive.session;

import com.bergerkiller.bukkit.common.utils.PacketUtil;
import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartGroupStore;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import com.bergerkiller.bukkit.tc.controller.MinecartMemberStore;
import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import com.bergerkiller.generated.net.minecraft.network.protocol.game.PacketPlayOutSetSlotHandle;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.api.drive.DriveApi;
import org.fetarute.fetaruteTCAddon.api.event.DriveSessionEndedEvent;
import org.fetarute.fetaruteTCAddon.api.event.DriveSessionStartEvent;
import org.fetarute.fetaruteTCAddon.api.event.DriverPickupEvent;
import org.fetarute.fetaruteTCAddon.api.event.DriverStopScoredEvent;
import org.fetarute.fetaruteTCAddon.api.event.DriverTaskClaimEvent;
import org.fetarute.fetaruteTCAddon.api.event.DriverTaskFinishedEvent;
import org.fetarute.fetaruteTCAddon.api.event.DriverTaskStartedEvent;
import org.fetarute.fetaruteTCAddon.api.timetable.TimetableApi;
import org.fetarute.fetaruteTCAddon.company.api.StationDirectory;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RoutePowerModes;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.DriverControlTags;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.LayoverRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainSpawnTagInitializer;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainConfig;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.config.TrainConfigResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.ControlAuthority;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.ControlDiagnostics;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DoorCars;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverInterrupt;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverStationStop;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.StopAlignment;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SimpleTicketAssigner;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableService;
import org.fetarute.fetaruteTCAddon.display.hud.TrainHudContext;
import org.fetarute.fetaruteTCAddon.drive.DriveConfig;
import org.fetarute.fetaruteTCAddon.drive.DriveLevelPreference;
import org.fetarute.fetaruteTCAddon.drive.DrivePermissions;
import org.fetarute.fetaruteTCAddon.drive.SimulationLevel;
import org.fetarute.fetaruteTCAddon.drive.cab.AirSystem;
import org.fetarute.fetaruteTCAddon.drive.cab.BrakeTest;
import org.fetarute.fetaruteTCAddon.drive.cab.CabFault;
import org.fetarute.fetaruteTCAddon.drive.cab.CabFaults;
import org.fetarute.fetaruteTCAddon.drive.cab.CabSystems;
import org.fetarute.fetaruteTCAddon.drive.cab.CabVehicle;
import org.fetarute.fetaruteTCAddon.drive.cab.Vigilance;
import org.fetarute.fetaruteTCAddon.drive.crew.CallReason;
import org.fetarute.fetaruteTCAddon.drive.crew.CallResult;
import org.fetarute.fetaruteTCAddon.drive.crew.CallerRole;
import org.fetarute.fetaruteTCAddon.drive.crew.CrewDuty;
import org.fetarute.fetaruteTCAddon.drive.crew.CrewSustain;
import org.fetarute.fetaruteTCAddon.drive.crew.SignallerCallDialog;
import org.fetarute.fetaruteTCAddon.drive.crew.SignallerCalls;
import org.fetarute.fetaruteTCAddon.drive.crew.SignallerLink;
import org.fetarute.fetaruteTCAddon.drive.crew.SignallerShift;
import org.fetarute.fetaruteTCAddon.drive.driver.CabChange;
import org.fetarute.fetaruteTCAddon.drive.driver.DriveRewards;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverCongestion;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverControlRegistry;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverDoorSide;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverGuidance;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverGuidanceConfig;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverLink;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverLink.Wait;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverNextTrip;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverPass;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverRecovery;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverRescueLadder;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverSchedule;
import org.fetarute.fetaruteTCAddon.drive.driver.DrivingMode;
import org.fetarute.fetaruteTCAddon.drive.driver.StationStopPoints;
import org.fetarute.fetaruteTCAddon.drive.driver.record.DriveTaskRecord;
import org.fetarute.fetaruteTCAddon.drive.driver.record.DriveTaskRecordCodec;
import org.fetarute.fetaruteTCAddon.drive.driver.score.ScoreRules;
import org.fetarute.fetaruteTCAddon.drive.driver.score.StopScore;
import org.fetarute.fetaruteTCAddon.drive.driver.score.TaskScore;
import org.fetarute.fetaruteTCAddon.drive.driver.task.DriverPickups;
import org.fetarute.fetaruteTCAddon.drive.driver.task.DriverTask;
import org.fetarute.fetaruteTCAddon.drive.driver.task.DriverTaskManager;
import org.fetarute.fetaruteTCAddon.drive.driver.task.PickupSpot;
import org.fetarute.fetaruteTCAddon.drive.driver.task.TaskBoard;
import org.fetarute.fetaruteTCAddon.drive.driver.task.TaskBoardEntries;
import org.fetarute.fetaruteTCAddon.drive.driver.task.TaskBoardHolder;
import org.fetarute.fetaruteTCAddon.drive.driver.task.TaskBoardSource;
import org.fetarute.fetaruteTCAddon.drive.driver.task.TaskKey;
import org.fetarute.fetaruteTCAddon.drive.driver.task.TaskViews;
import org.fetarute.fetaruteTCAddon.drive.dynamics.DriveParams;
import org.fetarute.fetaruteTCAddon.drive.dynamics.Notch;
import org.fetarute.fetaruteTCAddon.drive.dynamics.ReverserPosition;
import org.fetarute.fetaruteTCAddon.drive.hud.DriveBossBar;
import org.fetarute.fetaruteTCAddon.drive.hud.DriveHud;
import org.fetarute.fetaruteTCAddon.drive.hud.DriveSidebar;
import org.fetarute.fetaruteTCAddon.drive.hud.DriverReport;
import org.fetarute.fetaruteTCAddon.drive.hud.StopMarker;
import org.fetarute.fetaruteTCAddon.drive.inventory.CrewHotbar;
import org.fetarute.fetaruteTCAddon.drive.inventory.DrivePacketListener;
import org.fetarute.fetaruteTCAddon.drive.inventory.HotbarItems;
import org.fetarute.fetaruteTCAddon.drive.inventory.HotbarRewriter;
import org.fetarute.fetaruteTCAddon.drive.inventory.InputSignal;
import org.fetarute.fetaruteTCAddon.drive.menu.DriveDoors;
import org.fetarute.fetaruteTCAddon.drive.menu.DriveMenu;
import org.fetarute.fetaruteTCAddon.drive.menu.MenuAction;
import org.fetarute.fetaruteTCAddon.drive.menu.MenuLayout;
import org.fetarute.fetaruteTCAddon.drive.menu.TaskCard;
import org.fetarute.fetaruteTCAddon.drive.seat.CabSeatKey;
import org.fetarute.fetaruteTCAddon.drive.seat.CabSeats;
import org.fetarute.fetaruteTCAddon.drive.seat.CabSeatsMemo;
import org.fetarute.fetaruteTCAddon.drive.seat.SeatBinding;
import org.fetarute.fetaruteTCAddon.drive.seat.SeatLocator;
import org.fetarute.fetaruteTCAddon.drive.setup.PowerSupply;
import org.fetarute.fetaruteTCAddon.drive.setup.SetupAnimations;
import org.fetarute.fetaruteTCAddon.drive.setup.SetupSystem;
import org.fetarute.fetaruteTCAddon.drive.setup.TrainPower;
import org.fetarute.fetaruteTCAddon.drive.setup.TrainSetup;
import org.fetarute.fetaruteTCAddon.drive.setup.TrainSetupStore;
import org.fetarute.fetaruteTCAddon.drive.sound.DriveCue;
import org.fetarute.fetaruteTCAddon.drive.sound.DriveCueTracker;
import org.fetarute.fetaruteTCAddon.drive.sound.DriveSounds;
import org.fetarute.fetaruteTCAddon.drive.tutorial.DriveTutorials;
import org.fetarute.fetaruteTCAddon.interlink.ServerIdentity;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.fetarute.fetaruteTCAddon.utils.LoggerManager;

/**
 * 手动驾驶会话的生命周期：开始、逐 tick 维护、结束，以及网络线程与主线程之间的交接。
 *
 * <p>线程约定：{@link #rewriterFor}、{@link #onInput}、{@link #onSneak} 与 {@link #trace}
 * 由网络线程调用，只读并发表、把工作投递回主线程；其余方法都在主线程。
 *
 * <p>服务器端的玩家背包在整个过程中只读：快捷栏的驾驶物品只出现在数据包里，结束时重发真实背包即可恢复客户端画面。
 */
public final class DriveSessionManager implements DrivePacketListener.Host {

  /** 开始驾驶的结果。 */
  public enum StartOutcome {
    STARTED,
    DISABLED,
    BAD_GAME_MODE,
    ALREADY_DRIVING,
    NOT_SEATED,
    MANAGED_TRAIN,
    TRAIN_IN_USE,
    TRAIN_MOVING,
    CURSOR_NOT_EMPTY,
    INVENTORY_BUSY,
    UNAVAILABLE,
    FAILED,
    /** 调度列车：没有正式驾驶权限。 */
    DRIVER_REQUIRED,
    /** 已领的驾驶任务不属于这列车。 */
    TASK_MISMATCH,
    /** 训练专车只在待接期内交给申请人。 */
    TUTORIAL_UNAVAILABLE,
    /** 调度列车：只能在车站停站时接管。 */
    NOT_STOPPED_AT_STATION,
    /** 调度列车：只能坐在车头驾驶室接管。 */
    NOT_HEAD_CAB,
    /** 调度列车：拥堵保护中，暂停接班。 */
    PROTECTION_ACTIVE,
    /** 非调度列车：没有驾驶非调度列车的权限。 */
    NO_PERMISSION,
    /** 被外部插件拦下（{@code DriveSessionStartEvent} 取消）。 */
    CANCELLED,
    /** 已在驾驶：确认了折返换端后所坐的座位（驾驶座没有标记的列车）。 */
    CAB_SEAT_CONFIRMED,
    /** 调度列车：已有其他驾驶员领了这列车的任务、正等他接班。 */
    RESERVED_BY_OTHER,
    /** {@code /fta drive on cab}：发车端驾驶室没有空座位，或离列车太远，没能送进去。 */
    CAB_SEAT_UNAVAILABLE,
    /** 玩家正在当车掌，或领了还没结束的车掌任务。 */
    GUARD_ON_DUTY,
    /** 玩家正在值守信号楼。 */
    SIGNALLER_ON_DUTY,
    /** 玩家正在当站长。 */
    STATION_MASTER_ON_DUTY,
    /** 正在当列检员。 */
    INSPECTOR_ON_DUTY
  }

  /** 领取驾驶任务、驾驶调度列车。 */
  public static final String PERMISSION_DRIVER = DrivePermissions.DRIVER;

  /** 运营人员可在拥堵保护期间接管普通调度列车，仍须尊重他人预约。 */
  public static final String PERMISSION_DRIVER_ADMIN = DrivePermissions.DRIVER_ADMIN;

  /** 每隔多少 tick 推进一次已领取的任务。 */
  private static final int TASK_TICKS = 10;

  /** 终点站接车留出的余量（秒）：票据到 assign-tolerance 作废之前先放行。 */
  private static final long PICKUP_TOLERANCE_MARGIN_SECONDS = 30L;

  /** 每隔多少 tick 评估一次拥堵保护。 */
  private static final int PROTECTION_TICKS = 100;

  /** 一直被扣住这么久就交还自动运行（表定停站、按表扣车一般远短于它）。 */
  private static final long HELD_HANDBACK_SECONDS = 600L;

  /** 每隔多少 tick 检查一次是否到了终点站。 */
  private static final int TERMINAL_CHECK_TICKS = 20;

  /** 按交路进度刷新“下一站”的间隔（tick）。 */
  private static final int NEXT_STOP_REFRESH_TICKS = 20;

  /** 接续下一趟的计划发车时刻按服务器时区显示。 */
  private static final DateTimeFormatter NEXT_TRIP_CLOCK =
      DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

  /** 每多少 tick 重发一次背包，兜底没被数据包改写覆盖到的背包更新。重发的内容本身已被改写成驾驶物品，不会触发客户端的“收到物品”动画。 */
  private static final int HOTBAR_REFRESH_TICKS = 100;

  private static final double TICKS_PER_SECOND = 20.0;

  /** 1 格/秒折合的 km/h。 */
  private static final double KMH_PER_BPS = 3.6;

  private static final long MILLIS_PER_MINUTE = 60_000L;

  /** 启动流程进行中或有风压等实时数值时，打开着的菜单每隔多少 tick 刷新一次。 */
  private static final int MENU_PROGRESS_TICKS = 10;

  /** 驾驶台提示在动作栏停留的时间（tick），期间驾驶 HUD 不覆盖动作栏。 */
  private static final long NOTICE_HOLD_TICKS = 40L;

  /** 换端时在要去的车厢旁多远内右键即可上车（车厢中心半个车长之外再加这么多格）。 */
  private static final double BOARD_REACH_BLOCKS = 4.0;

  /** 按住 Space 时每隔多少 tick 再鸣一次（音符盒的音约一秒衰减完，接得上）。 */
  private static final long HORN_REPEAT_TICKS = 8L;

  private static final TrainConfigResolver TRAIN_CONFIG_RESOLVER = new TrainConfigResolver();

  /** “结束驾驶”第一次点击后，多少 tick 内再点才算确认。 */
  private static final long END_CONFIRM_TICKS = 60L;

  /** 尝试重新入座的间隔（tick）。 */
  private static final int RESEAT_RETRY_TICKS = 5;

  private final FetaruteTCAddon plugin;
  private final ConcurrentHashMap<UUID, DriveSession> active = new ConcurrentHashMap<>();
  private final List<DriveSession> stopping = new ArrayList<>();
  private final ConcurrentHashMap<UUID, Boolean> refreshPending = new ConcurrentHashMap<>();
  private final ConcurrentHashMap<UUID, Boolean> ackPending = new ConcurrentHashMap<>();
  private final ConcurrentHashMap<UUID, Long> lastUseMillis = new ConcurrentHashMap<>();
  private final ConcurrentHashMap<UUID, Boolean> freshUse = new ConcurrentHashMap<>();
  private final ConcurrentHashMap<UUID, Boolean> plainUse = new ConcurrentHashMap<>();

  /** 右键包间隔超过这么久（毫秒，按客户端时钟量）才算新按下（按住时客户端每 4 tick 发一次）。 */
  private static final long USE_HOLD_GAP_MILLIS =
      8L * org.fetarute.fetaruteTCAddon.drive.inventory.ClientClock.MILLIS_PER_TICK;

  /** 每名玩家的客户端时钟：按键之间隔多久按客户端的 tick 量。 */
  private final org.fetarute.fetaruteTCAddon.drive.inventory.ClientClock clientClock =
      new org.fetarute.fetaruteTCAddon.drive.inventory.ClientClock();

  private final DriveMenu menu;
  private final DriveSidebar sidebar;
  private final DriveBossBar bossBar = new DriveBossBar();
  private final DriveSounds sounds = new DriveSounds();
  private final Map<UUID, DriveCueTracker> cueTrackers = new HashMap<>();
  private final Map<UUID, Long> lastHornTick = new HashMap<>();

  /** 正按着 Space 鸣笛的驾驶员：开始与最近一次鸣响的 tick。 */
  private final Map<UUID, long[]> hornHeld = new HashMap<>();

  /** 按下 Space 还没松开的驾驶员：一次按下只鸣一次，按住超过最长时长停下后，别的键变化也不会重新鸣笛。 */
  private final Set<UUID> hornPressed = new HashSet<>();

  private final StationStopPoints stationStopPoints;

  /** 当班体力的周期（tick）。 */
  private static final int SUSTAIN_PERIOD_TICKS = 20;

  private final StopMarker stopMarker;
  private final DriveRewardPayer rewardPayer;
  private final Map<UUID, DriveDoors> doors = new HashMap<>();

  /**
   * 等着接续下一趟的驾驶员：列车开出下一趟时才记成新任务。
   *
   * @param after 刚跑完的那一趟（列车绑上别的车次才算开出下一趟）
   * @param scored 那一趟已在本次驾驶里结算：这期间取消、离座、换端超时都按正常结束说；停在终点站接管（一站没开）时为 {@code false}
   * @param odometer 结算（或接管）时会话的累计里程（格）：之后挪动过就不再算原地等下一趟
   * @param tick 结算（或接管）时的服务器 tick：只有之后收到的行车许可才算放行
   */
  private record Continuation(TaskKey after, boolean scored, double odometer, long tick) {}

  private final Map<UUID, Continuation> continuations = new HashMap<>();

  /** 没领任务直接接管调度列车的驾驶员：到终点站结算后没有接续车次也不交还，照旧可以开到回库。 */
  private final Set<UUID> takeovers = new HashSet<>();

  /** 解编站上选继续哪一段（留下的一段、解下的一段或结束）。 */
  private final SplitChoices splitChoices = new SplitChoices();

  /** 解编时车上的驾驶员：拆之前等这一站开门结算，拆开后请驾驶员选继续哪一段。 */
  private final org.fetarute.fetaruteTCAddon.coupler.DecoupleCrew decoupleCrew =
      new org.fetarute.fetaruteTCAddon.coupler.DecoupleCrew() {
        @Override
        public boolean crewed(String trainName) {
          return driverSessionOfTrain(trainName).filter(s -> s.driverLink() != null).isPresent();
        }

        @Override
        public boolean readyToSplit(String trainName) {
          // 与 crewed 同一口径：只等调度列车上的驾驶员（他们才会在这一站结算）
          return driverSessionOfTrain(trainName)
              .filter(s -> s.driverLink() != null)
              .map(session -> splitChoices.readyFor(session.playerId(), trainName))
              .orElse(true);
        }

        @Override
        public void split(Split split) {
          onDivided(split);
        }

        @Override
        public void notSplit(String trainName) {
          onDivisionFailed(trainName);
        }

        @Override
        public Optional<Instant> holding(String trainName) {
          return splitChoices.holding(trainName);
        }
      };

  /** 已提示过确认接班的座位：换了座位才再在聊天栏提示一次。 */
  private final Map<UUID, SeatBinding> seatPrompts = new HashMap<>();

  /** 对外查询的快照（任务、驾驶会话）：主线程每半秒刷新，供其他线程读取（例如 Typewriter 在异步线程读事实值）。 */
  private volatile Map<UUID, DriveApi.TaskView> taskViews = Map.of();

  private volatile Map<UUID, DriveApi.SessionView> sessionViews = Map.of();

  /** 始发站与车库接班：派车时先留着列车等驾驶员上车。 */
  private final DriverPickups pickups = new DriverPickups();

  private final DriverControlRegistry driverRegistry = new DriverControlRegistry();

  /** 车掌值乘；没有接上时为空。 */
  private volatile org.fetarute.fetaruteTCAddon.drive.guard.GuardSessionManager guards;

  private volatile CrewHotbar stationMasterHotbar;
  private volatile CrewHotbar inspectorHotbar;

  /** 列检员在哪列车上设着防护（按列车名）；没有列检模块时一律不是。 */
  private volatile java.util.function.Predicate<String> depotProtection = trainName -> false;

  /** 在岗登记：驾驶员、车掌与信号员同一时间只当一个，开始当班或领任务前统一问它。 */
  private final CrewDuty crewDuty = new CrewDuty();

  /** 驾驶员与车掌呼叫信号员的去处；信号员模块没有接上时无人接。 */
  private volatile SignallerLink signallerLink = SignallerLink.NONE;

  /** 车上没有车掌时驾驶员两短铃转为呼叫信号员，以及驾驶员与车掌重复呼叫的合并。 */
  private final SignallerCalls signallerCalls;

  /** 信号员班次结算。 */
  private final SignallerSettlement signallerSettlement;

  private final StationMasterSettlement stationMasterSettlement;
  private final InspectorSettlement inspectorSettlement;

  private final DriverTaskManager tasks;
  private final DriveTutorials tutorials;
  private final DriveLevelPreference levels;

  private volatile DriveConfig config;
  private volatile boolean trace;
  private volatile boolean packetsReady;
  private BukkitTask tickTask;
  private BukkitTask pruneTask;
  private long tickCounter;

  public DriveSessionManager(FetaruteTCAddon plugin, DriveConfig config) {
    this.plugin = plugin;
    this.config = config;
    this.rewardPayer = new DriveRewardPayer(message -> plugin.getLogger().warning(message));
    this.menu = new DriveMenu(plugin.getLocaleManager(), this::taskSummary);
    this.sidebar = new DriveSidebar(plugin.getLocaleManager());
    this.stationStopPoints =
        new StationStopPoints(
            node ->
                plugin.getSignNodeRegistry() == null
                    ? Optional.empty()
                    : plugin.getSignNodeRegistry().findByNodeId(node, null),
            plugin::getStopMarkIndex);
    this.stopMarker = new StopMarker(stationStopPoints::lookup);
    driverRegistry.setHandler(new DriverHandler());
    driverRegistry.setAwaitingDriver(pickups::awaiting);
    this.tasks = new DriverTaskManager(plugin, this::traceTask);
    tasks.setListener(new TaskEvents());
    this.tutorials = new DriveTutorials(plugin, plugin::getLocaleManager, sounds);
    this.levels = new DriveLevelPreference(plugin);
    this.signallerCalls = new SignallerCalls(message -> plugin.getLogger().warning(message));
    CrewSettlementHost settlementHost = new CrewSettlementHost();
    this.signallerSettlement = new SignallerSettlement(settlementHost, ZoneId.systemDefault());
    this.stationMasterSettlement =
        new StationMasterSettlement(settlementHost, ZoneId.systemDefault());
    this.inspectorSettlement = new InspectorSettlement(settlementHost, ZoneId.systemDefault());
    applyDriverConfig(config);
    this.guards =
        new org.fetarute.fetaruteTCAddon.drive.guard.GuardSessionManager(
            plugin,
            driverRegistry,
            sounds,
            plugin.getLocaleManager(),
            this::config,
            () -> plugin.getConfigManager().current().autoStationSettings(),
            driverSide(),
            clientClock,
            crewDuty);
    registerCrew(crewDuty, active::containsKey, tasks, () -> guards);
  }

  /**
   * 在岗登记里登记驾驶员与车掌。驾驶员：在驾驶，或领了还没结束的驾驶任务；车掌：在值乘，或领了还没结束的车掌任务。已领、尚未开始的任务也算在岗，免得领着一个角色的任务又去当另一个角色。
   *
   * @param driving 玩家是否在驾驶
   * @param guards 当前接上的车掌值乘；没有接上时给 {@code null}
   */
  static void registerCrew(
      CrewDuty crew,
      Predicate<UUID> driving,
      DriverTaskManager tasks,
      Supplier<org.fetarute.fetaruteTCAddon.drive.guard.GuardSessionManager> guards) {
    crew.register(
        CrewDuty.Role.DRIVER, id -> driving.test(id) || tasks.activeTaskOf(id).isPresent());
    crew.register(
        CrewDuty.Role.GUARD,
        id -> {
          org.fetarute.fetaruteTCAddon.drive.guard.GuardSessionManager current = guards.get();
          return current != null
              && (current.isOnDuty(id) || current.tasks().activeTaskOf(id).isPresent());
        });
  }

  /** 玩家在担任驾驶员以外的角色时，开始驾驶被拒的结果；没有时为 {@code null}。 */
  static StartOutcome crewRefusal(CrewDuty crew, UUID playerId) {
    return crew.busyOtherThan(playerId, CrewDuty.Role.DRIVER)
        .map(
            role ->
                switch (role) {
                  case SIGNALLER -> StartOutcome.SIGNALLER_ON_DUTY;
                  case STATION_MASTER -> StartOutcome.STATION_MASTER_ON_DUTY;
                  case INSPECTOR -> StartOutcome.INSPECTOR_ON_DUTY;
                  default -> StartOutcome.GUARD_ON_DUTY;
                })
        .orElse(null);
  }

  /** 玩家在担任驾驶员以外的角色时，领驾驶任务被拒的提示语言键；没有时为 {@code null}。 */
  static String claimRefusalKey(CrewDuty crew, UUID playerId) {
    return crew.busyOtherThan(playerId, CrewDuty.Role.DRIVER)
        .map(
            role ->
                switch (role) {
                  case SIGNALLER -> "drive.task.claim.signaller-busy";
                  case STATION_MASTER -> "drive.task.claim.station-master-busy";
                  case INSPECTOR -> "drive.task.claim.inspector-busy";
                  default -> "drive.task.claim.guard-busy";
                })
        .orElse(null);
  }

  /** 在岗登记：信号员模块在这里登记 {@link CrewDuty.Role#SIGNALLER}。 */
  public CrewDuty crewDuty() {
    return crewDuty;
  }

  /** 接上信号员模块：驾驶员与车掌呼叫信号员时转给它；传 {@code null} 时恢复为无人接。 */
  public void setSignallerLink(SignallerLink link) {
    this.signallerLink = link == null ? SignallerLink.NONE : link;
  }

  /** 站长班次结算（成绩、奖励、记录），交给站长模块在下岗时调用。 */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "故意交出结算器本体：站长模块下岗时调用它，结算器无可变的对外状态。")
  public org.fetarute.fetaruteTCAddon.drive.crew.StationMasterShift.Settlement
      stationMasterSettlement() {
    return stationMasterSettlement;
  }

  /** 列检员班次结算（成绩、奖励、记录），交给列检模块在下岗时调用。 */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "故意交出结算器本体：列检模块下岗时调用它，结算器无可变的对外状态。")
  public org.fetarute.fetaruteTCAddon.drive.crew.InspectorShift.Settlement inspectorSettlement() {
    return inspectorSettlement;
  }

  /** 信号员班次结算（成绩、奖励、记录），交给信号员模块在下岗时调用。 */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "故意交出结算器本体：信号员模块下岗时调用它，结算器无可变的对外状态。")
  public SignallerShift.Settlement signallerSettlement() {
    return signallerSettlement;
  }

  /** 信号员、站长班次结算用到的服务器操作。 */
  private final class CrewSettlementHost implements SettlementHost {
    @Override
    public org.fetarute.fetaruteTCAddon.drive.driver.DriveRewardConfig rewards() {
      return config.rewards();
    }

    @Override
    public DriveRewardPayer.Paid pay(UUID playerId, String playerName, DriveRewards.Reward reward) {
      return rewardPayer.pay(playerId, playerName, reward, config.rewards());
    }

    @Override
    public void saveRecord(DriveTaskRecord record) {
      DriveSessionManager.this.saveRecord(record);
    }

    @Override
    public void tell(UUID playerId, String key, Map<String, String> values) {
      Player player = Bukkit.getPlayer(playerId);
      if (player != null && player.isOnline()) {
        player.sendMessage(plugin.getLocaleManager().component(key, values));
      }
    }

    @Override
    public String serverId() {
      return ServerIdentity.id().orElse(null);
    }

    @Override
    public void warn(String message) {
      plugin.getLogger().warning(message);
    }
  }

  /** 驾驶任务。 */
  public DriverTaskManager tasks() {
    return tasks;
  }

  /** 新手教程与情境提示。 */
  public DriveTutorials tutorials() {
    return tutorials;
  }

  /** 玩家自选的仿真等级。 */
  public DriveLevelPreference levels() {
    return levels;
  }

  /** 在任务板上点了难度按钮：记下选择，就地换选中的按钮。从下一次开始驾驶起生效。 */
  public void chooseLevel(Player player, TaskBoardHolder holder, SimulationLevel level) {
    if (!player.hasPermission(DrivePermissions.LEVEL)) {
      return;
    }
    levels.choose(player, level);
    TaskBoard.showLevel(holder, plugin.getLocaleManager(), level);
    sounds.play(player, DriveCue.SIGNAL_ACKNOWLEDGED);
  }

  /** 开始新手教程：驾驶中立即开始，否则下一次开始驾驶时开始。返回给玩家的提示语言键，已直接给出第一步时为 {@code null}。 */
  public String startTutorial(Player player) {
    return tutorials.start(player, active.get(player.getUniqueId()), Bukkit.getCurrentTick());
  }

  /** 从第一步重新开始新手教程（放弃正在进行的这一次）。返回给玩家的提示语言键，已直接给出第一步时为 {@code null}。 */
  public String restartTutorial(Player player) {
    return tutorials.restart(player, active.get(player.getUniqueId()), Bukkit.getCurrentTick());
  }

  /** 跳过新手教程的当前一步。返回给玩家的提示语言键，已推进时为 {@code null}。 */
  public String skipTutorialStep(Player player) {
    return tutorials.skip(player, active.get(player.getUniqueId()), Bukkit.getCurrentTick());
  }

  private void applyDriverConfig(DriveConfig current) {
    sounds.configure(current.sounds());
    driverRegistry.setAtoConfirmTicks(current.driver().recovery().atoConfirmSeconds() * 20L);
    for (DriveSession session : active.values()) {
      if (session.driverLink() != null) {
        session.driverLink().setStopWindow(current.driver().stopWindow());
        session.driverLink().setAwayAfterTimeouts(current.rewards().awayAfterTimeouts());
      }
    }
  }

  private void traceTask(String message) {
    if (trace) {
      plugin.getLogger().info("[drive-probe] " + message);
    }
  }

  /** 只认登记在当前实体上的在岗会话。共享监督热路径不按车名遍历全服或重新查座位。 */
  public Optional<DriverLink> sectionDriver(TrainProperties properties, boolean joining) {
    if (!config.driver().enabled() || !config.driver().cbtcSharing()) {
      return Optional.empty();
    }
    return driverRegistry
        .sectionDriver(properties)
        .filter(
            link -> {
              DriveSession session = active.get(link.playerId());
              return session != null
                  && session.driverLink() == link
                  && session.sectionReady()
                  && (!joining || session.isStopped());
            });
  }

  /** 调度层经它判断列车是否由驾驶员控制。 */
  public ControlAuthority controlAuthority() {
    return driverRegistry;
  }

  /** 把调度层的停车、销毁要求与交还请求转给对应的驾驶会话。 */
  private final class DriverHandler implements DriverControlRegistry.Handler {
    @Override
    public void onInterrupt(DriverLink link, DriverInterrupt interrupt) {
      onDriverInterrupt(link, interrupt);
    }

    @Override
    public void onHandbackRequested(DriverLink link, String reason) {
      DriveSession session = sessionOf(link);
      if (session == null) {
        driverRegistry.unbind(link);
        return;
      }
      requestHandback(session, reason);
    }
  }

  /**
   * 注册数据包监听并启动逐 tick 维护任务。
   *
   * <p>数据包监听注册失败时手动驾驶保持不可用（{@link StartOutcome#UNAVAILABLE}），不影响插件其余功能：没有数据包改写就无法保证不动玩家背包。
   */
  public void start() {
    if (tickTask != null) {
      return;
    }
    try {
      new DrivePacketListener(this).register(plugin);
      packetsReady = true;
    } catch (RuntimeException | LinkageError ex) {
      packetsReady = false;
      plugin.getLogger().severe("手动驾驶的数据包监听注册失败，手动驾驶不可用: " + ex);
    }
    tickTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
    // 驾驶记录只保留一段时间：启动一分钟后清理一次，之后每小时一次，在异步线程读写数据库。
    pruneTask =
        Bukkit.getScheduler()
            .runTaskTimerAsynchronously(plugin, this::pruneRecords, 20L * 60L, 20L * 3600L);
    // 服务器重启前若在驾驶中崩溃，列车标签里还留着调整前的属性；此时没有任何会话，直接还原。
    Bukkit.getScheduler().runTask(plugin, this::restoreStaleProperties);
    Bukkit.getScheduler().runTaskLater(plugin, this::restoreStaleProperties, 100L);
  }

  private void restoreStaleProperties() {
    for (MinecartGroup group : MinecartGroupStore.getGroups()) {
      if (group == null || !group.isValid() || group.getProperties() == null) {
        continue;
      }
      var properties = group.getProperties();
      if (properties.getTrainName() != null && trainInUse(properties.getTrainName())) {
        // 启动后马上开始的会话已经按自己的方式调整了属性，不能当作崩服残留还原。
        continue;
      }
      TrainPropertyGuard.restore(properties);
      // 崩服前在驾驶的调度列车：标签还在、绑定已不在，清掉标签让它回到自动运行。
      DriverControlTags.clear(properties);
    }
  }

  /** 结束全部会话并注销监听。插件停用时调用；重载配置不会调用它。 */
  public void shutdown() {
    if (pruneTask != null) {
      pruneTask.cancel();
      pruneTask = null;
    }
    if (tickTask != null) {
      tickTask.cancel();
      tickTask = null;
    }
    for (DriveSession session : new ArrayList<>(active.values())) {
      endNow(session, DriveSession.EndReason.DISABLED);
    }
    for (DriveSession session : new ArrayList<>(stopping)) {
      endNow(session, DriveSession.EndReason.DISABLED);
    }
    stopping.clear();
    for (DriverPickups.Pickup pickup : pickups.all()) {
      pickups.remove(pickup.playerId());
      releasePickup(pickup);
    }
    sidebar.hideAll();
    for (UUID playerId : new ArrayList<>(active.keySet())) {
      bossBar.hide(playerId);
    }
    stopMarker.removeAll();
    if (guards != null) {
      guards.stopAll(org.fetarute.fetaruteTCAddon.drive.guard.GuardSession.EndReason.DISABLED);
    }
    DrivePacketListener.unregister(plugin);
  }

  public DriveConfig config() {
    return config;
  }

  public void reload(DriveConfig newConfig) {
    this.config = newConfig;
    applyDriverConfig(newConfig);
    if (!newConfig.driver().enabled()) {
      handbackAll("disabled");
    }
    if (guards != null) {
      guards.reload();
    }
  }

  public void setTrace(boolean enabled) {
    this.trace = enabled;
  }

  public boolean trace() {
    return trace;
  }

  public boolean isDriving(UUID playerId) {
    return active.containsKey(playerId);
  }

  /**
   * 这列车在这一站有没有乘务员上下车：等着接这一班的驾驶员、车掌，或值乘到这一站交班的人。信号员越站不能越过这些站。
   *
   * @param trainName 列车名
   * @param operatorCode 车站所属运营商
   * @param stationCode 站码
   */
  public boolean crewChangesAt(String trainName, String operatorCode, String stationCode) {
    List<org.fetarute.fetaruteTCAddon.drive.crew.CrewChanges.Duty> duties = new ArrayList<>();
    for (DriverTask task : tasks.activeTasks()) {
      duties.add(
          task.state() == DriverTask.State.CLAIMED
              ? org.fetarute.fetaruteTCAddon.drive.crew.CrewChanges.Duty.waiting(
                  task.key(), task.operatorCode(), task.stationCode())
              : org.fetarute.fetaruteTCAddon.drive.crew.CrewChanges.Duty.onBoard(
                  task.trainName(), task.operatorCode(), task.handoverStationCode()));
    }
    org.fetarute.fetaruteTCAddon.drive.guard.GuardSessionManager crew = guards;
    if (crew != null) {
      for (org.fetarute.fetaruteTCAddon.drive.guard.GuardTask task : crew.tasks().all()) {
        if (task.state().finished()) {
          continue;
        }
        duties.add(
            task.state() == org.fetarute.fetaruteTCAddon.drive.guard.GuardTask.State.CLAIMED
                ? org.fetarute.fetaruteTCAddon.drive.crew.CrewChanges.Duty.waiting(
                    task.key(), task.operatorCode(), task.stationCode())
                : org.fetarute.fetaruteTCAddon.drive.crew.CrewChanges.Duty.onBoard(
                    task.trainName(), task.operatorCode(), task.handoverStationCode()));
      }
    }
    if (duties.isEmpty()) {
      return false;
    }
    Optional<TaskKey> trip =
        DriverTaskManager.timetables()
            .flatMap(api -> api.getAssignment(trainName))
            .map(
                assignment ->
                    new TaskKey(
                        assignment.timetableId(), assignment.tripCode(), assignment.serviceDate()));
    return org.fetarute.fetaruteTCAddon.drive.crew.CrewChanges.at(
        duties, trip, trainName, operatorCode, stationCode);
  }

  /** TC 动作队列里的这一项是不是人工驾驶的驾驶动作：会话期间一直挂着，不代表车要动。 */
  public static boolean isDriveAction(com.bergerkiller.bukkit.tc.actions.Action action) {
    return action instanceof ManualDriveAction;
  }

  /** 玩家领了驾驶或车掌任务、还没开始：坐在车上等接班时，接班提示（坐第几节驾驶室）发在动作栏，乘客的动作栏要让位，不然提示被盖掉。 */
  public boolean awaitingCrewDuty(UUID playerId) {
    if (tasks
        .taskOf(playerId)
        .filter(task -> task.state() == DriverTask.State.CLAIMED)
        .isPresent()) {
      return true;
    }
    org.fetarute.fetaruteTCAddon.drive.guard.GuardSessionManager crew = guards;
    return crew != null
        && crew.tasks()
            .activeTaskOf(playerId)
            .filter(
                task ->
                    task.state()
                        == org.fetarute.fetaruteTCAddon.drive.guard.GuardTask.State.CLAIMED)
            .isPresent();
  }

  /**
   * 玩家正在驾驶、值乘车掌、当站长或值守信号楼：乘客的计分板要让位。
   *
   * <p>驾驶员与车掌只算正在当班的：领了任务还没开始时照常看乘客计分板（在岗登记里这两种也算在岗，所以不直接问登记）。信号员没有“已领未开始”，登记里的在岗就是在值守。
   */
  public boolean usesCrewSidebar(UUID playerId) {
    return active.containsKey(playerId)
        || crewHotbarOf(playerId).isPresent()
        || crewDuty.busy(playerId).filter(role -> role == CrewDuty.Role.SIGNALLER).isPresent();
  }

  /** 列车进站前就要知道的停车点（站长的站位也用它）。 */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "停车点带缓存，大家共用一份。")
  public StationStopPoints stationStopPoints() {
    return stationStopPoints;
  }

  /** 客户端时钟：判定按键时按它读时刻，网络抖动不影响。 */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "时钟在数据包监听里计数，大家读同一份。")
  public org.fetarute.fetaruteTCAddon.drive.inventory.ClientClock clientClock() {
    return clientClock;
  }

  /** 每秒一次：当班的玩家喂饱、慢慢回血。 */
  private void sustainCrew() {
    CrewSustain sustain =
        CrewSustain.from(plugin.getConfig().getConfigurationSection("crew.sustain"));
    if (!sustain.enabled()) {
      return;
    }
    for (Player player : Bukkit.getOnlinePlayers()) {
      if (isOnShift(player.getUniqueId())) {
        sustain.apply(player);
      }
    }
  }

  /** 玩家此刻正当班（驾驶、车掌、站长、信号员），不含领了任务还没开始的。 */
  public boolean isOnShift(UUID playerId) {
    return usesCrewSidebar(playerId);
  }

  /** 玩家的快捷栏被岗位按钮占着，而且不在驾驶：人可以在地上走动。 */
  public boolean isWalkingCrew(UUID playerId) {
    return !active.containsKey(playerId) && crewHotbarOf(playerId).isPresent();
  }

  /** 此刻选中的这一格没有岗位按钮：可以用手开门，但用不了手里的物品。 */
  public boolean allowsBlockUse(UUID playerId, int heldSlot) {
    return !active.containsKey(playerId)
        && crewHotbarOf(playerId).filter(crew -> crew.allowsBlockUse(heldSlot)).isPresent();
  }

  /** 玩家的快捷栏被驾驶物品或岗位按钮（车掌、站长、列检员）占着：一样要保护。 */
  public boolean isProtected(UUID playerId) {
    return active.containsKey(playerId) || crewHotbarOf(playerId).isPresent();
  }

  /** 接上车掌值乘。 */
  public void setGuards(org.fetarute.fetaruteTCAddon.drive.guard.GuardSessionManager guards) {
    this.guards = guards;
  }

  /** 接上站台紧急停车的扣车（按车名）；{@code null} 撤掉。 */
  public void setPlatformHold(java.util.function.Predicate<String> held) {
    driverRegistry.setPlatformHold(held);
  }

  /**
   * 站台紧急停车（站长按下）：人工驾驶的车把驾驶员的手柄拨到 EB，由驾驶员停稳后缓解，返回 false；自动运行（含 ATO）的车按紧急制动减速度刹停，返回 true，停住后由站长一侧扣着（见
   * {@link #setPlatformHold}）。
   *
   * @param group 要停的列车
   */
  public boolean platformEmergency(MinecartGroup group) {
    var drivers = driverSide();
    if (drivers.emergencyByGuard(group.getProperties().getTrainName())) {
      return false;
    }
    group.getActions().clear();
    group
        .getActions()
        .addAction(
            new org.fetarute.fetaruteTCAddon.drive.driver.EmergencyBrakeAction(
                drivers.emergencyDecelBps2(group)));
    return true;
  }

  /** 接上站长的快捷栏；{@code null} 撤掉。 */
  public void setStationMasterHotbar(CrewHotbar hotbar) {
    this.stationMasterHotbar = hotbar;
  }

  private boolean depotProtected(String trainName) {
    try {
      return depotProtection.test(trainName);
    } catch (RuntimeException ex) {
      return false;
    }
  }

  /** 接上列检员的防护查询（按列车名），驾驶员的侧边栏据此写明为什么不能发车；{@code null} 撤掉。 */
  public void setDepotProtection(java.util.function.Predicate<String> protection) {
    this.depotProtection = protection == null ? trainName -> false : protection;
  }

  /** 接上列检员的快捷栏；{@code null} 撤掉。 */
  public void setInspectorHotbar(CrewHotbar hotbar) {
    this.inspectorHotbar = hotbar;
  }

  /** 玩家此刻当班、占着快捷栏的岗位（车掌、站长、列检员）；都不在岗时为空。网络线程也会调用。 */
  private Optional<CrewHotbar> crewHotbarOf(UUID playerId) {
    return Stream.<CrewHotbar>of(guards, stationMasterHotbar, inspectorHotbar)
        .filter(crew -> crew != null && crew.isOnDuty(playerId))
        .findFirst();
  }

  /** 车掌值乘；没有接上时为空。 */
  public Optional<org.fetarute.fetaruteTCAddon.drive.guard.GuardSessionManager> guards() {
    return Optional.ofNullable(guards);
  }

  /** 这列车此刻有没有玩家在驾驶。 */
  public boolean trainDriven(String trainName) {
    return driverSessionOfTrain(trainName).isPresent();
  }

  /** 驾驶员那边给车掌用的接口：找这列车的驾驶员、给他提示。 */
  public org.fetarute.fetaruteTCAddon.drive.guard.GuardSessionManager.DriverSide driverSide() {
    return new org.fetarute.fetaruteTCAddon.drive.guard.GuardSessionManager.DriverSide() {
      @Override
      public Optional<UUID> driverOf(String trainName) {
        return driverSessionOfTrain(trainName).map(DriveSession::playerId);
      }

      @Override
      public boolean driverAto(UUID driverId) {
        DriveSession session = active.get(driverId);
        return session != null && session.isAto();
      }

      @Override
      public void notifyDriver(
          UUID driverId, String key, Map<String, String> values, DriveCue cue) {
        Player driver = Bukkit.getPlayer(driverId);
        if (driver == null || !driver.isOnline()) {
          return;
        }
        notice(driver, key, values);
        if (cue != null) {
          sounds.play(driver, cue);
        }
      }

      @Override
      public boolean hotbarReady() {
        return packetsReady;
      }

      @Override
      public SignallerCalls.Outcome callSignaller(
          UUID guardId, String trainName, CallReason reason) {
        return signallerCalls.call(
            guardId, CallerRole.GUARD, trainName, reason, monotonicMillis(), signallerLink);
      }

      @Override
      public void buzzSignaller(
          UUID guardId,
          String trainName,
          boolean stopped,
          SignallerCalls.Ask ask,
          SignallerCalls.Reply reply) {
        signallerCalls.buzz(
            guardId,
            CallerRole.GUARD,
            trainName,
            stopped,
            monotonicMillis(),
            signallerLink,
            ask,
            reply);
      }

      @Override
      public boolean signallerWaiting(String trainName) {
        return signallerLink.waiting(trainName);
      }

      @Override
      public boolean driverDoorsOpen(String trainName) {
        // 关门动画放完前也算开着：这时上岗，这一站不交给车掌（已开过门），站台还在等驾驶员回报关好
        return driverSessionOfTrain(trainName)
            .filter(
                session -> session.anyDoorOpen() || session.doorsClosing(Bukkit.getCurrentTick()))
            .isPresent();
      }

      @Override
      public void refreshSignal(MinecartGroup group) {
        plugin.getRuntimeDispatchService().ifPresent(dispatch -> dispatch.refreshSignal(group));
      }

      @Override
      public boolean emergencyByGuard(String trainName) {
        Optional<DriveSession> session = driverSessionOfTrain(trainName);
        if (session.isEmpty() || session.get().isAto()) {
          return false;
        }
        session.get().forceEmergency();
        traceSession(session.get(), "车掌拉下紧急停车");
        return true;
      }

      @Override
      public double emergencyDecelBps2(MinecartGroup group) {
        DriveConfig current = config;
        return resolveParams(group, current).decelBps2() * current.emergencyMultiplier();
      }

      @Override
      public Optional<org.fetarute.fetaruteTCAddon.drive.guard.GuardCabChange.Outlook>
          driverOutlook(MinecartGroup group) {
        return driverSessionOfTrain(group.getProperties().getTrainName())
            .map(
                session -> {
                  CabChange change = session.cabChange();
                  DriverLink link = session.driverLink();
                  return org.fetarute.fetaruteTCAddon.drive.guard.GuardCabChange.fromDriver(
                      change.stage(),
                      change.eitherEnd(),
                      change.target(),
                      link != null && link.turnbackPending(),
                      session.binding().memberIndex(),
                      group.size());
                });
      }

      @Override
      public boolean atLayover(String trainName) {
        return isLayover(trainName);
      }

      @Override
      public CabSeats.Departure layoverDeparture(MinecartGroup group) {
        return TerminalCabEnd.of(plugin, group);
      }

      @Override
      public boolean moveWithGuard(
          String trainName, CabSeats.End guardEnd, java.util.function.BooleanSupplier seatGuard) {
        return moveDriverWithGuard(trainName, guardEnd, seatGuard);
      }

      @Override
      public boolean drivenManually(String trainName) {
        return driverSessionOfTrain(trainName)
            .map(DriveSession::driverLink)
            .filter(DriverLink::controlsPhysically)
            .isPresent();
      }

      @Override
      public Optional<TaskKey> tripOf(String trainName) {
        // 折返派车和换端离岗可能同拍发生，直接读运行时绑定，避免读到公开 API 在本拍缓存的旧车次。
        return plugin
            .getTimetableService()
            .filter(service -> service.settings().enabled())
            .flatMap(service -> service.assignmentOf(trainName))
            .map(
                assignment ->
                    new TaskKey(
                        assignment.timetableId(), assignment.tripCode(), assignment.serviceDate()));
      }

      @Override
      public String routeCodeOf(TaskKey key) {
        return plugin
            .getTimetableService()
            .flatMap(
                service -> service.tripPlan(key.timetableId(), key.tripCode(), key.serviceDate()))
            .map(plan -> plan.routeCode())
            .orElse("");
      }

      @Override
      public void payGuard(
          UUID playerId, String playerName, DriveRewards.Reward reward, boolean forfeited) {
        DriveRewardPayer.Paid paid =
            forfeited || reward.empty()
                ? new DriveRewardPayer.Paid(0, Optional.empty())
                : rewardPayer.pay(playerId, playerName, reward, config.rewards());
        Player player = Bukkit.getPlayer(playerId);
        if (player != null && player.isOnline()) {
          tellReward(player, paid, forfeited, reward.crewBonus());
        }
      }

      @Override
      public void saveRecord(DriveTaskRecord record) {
        DriveSessionManager.this.saveRecord(record);
      }

      @Override
      public boolean ackRequired(UUID driverId) {
        DriveSession session = active.get(driverId);
        return session != null
            && session.driverLink() != null
            && !session.isAto()
            && session.level() == SimulationLevel.SIMULATION;
      }

      @Override
      public Optional<String> nextStationOf(MinecartGroup group) {
        return plugin
            .getDisplayService()
            .flatMap(display -> display.hudContext(group))
            .map(TrainHudContext::nextStation)
            .filter(station -> !station.isEmpty())
            .map(TrainHudContext.StationDisplay::label)
            .filter(label -> !label.isBlank());
      }

      @Override
      public Optional<String> skipOrderOf(MinecartGroup group) {
        return plugin
            .getDisplayService()
            .flatMap(display -> display.hudContext(group))
            .map(TrainHudContext::skipStation)
            .filter(station -> !station.isEmpty())
            .map(TrainHudContext.StationDisplay::label)
            .filter(label -> !label.isBlank());
      }

      @Override
      public Optional<org.fetarute.fetaruteTCAddon.drive.guard.GuardSessionManager.TripTrain>
          trainForTrip(TaskKey key) {
        return tasks
            .assignmentOf(key)
            .map(
                assignment ->
                    new org.fetarute.fetaruteTCAddon.drive.guard.GuardSessionManager.TripTrain(
                        assignment.trainName(), assignment.lastStopSequence().orElse(-1)));
      }

      @Override
      public boolean dwelling(String trainName) {
        return tasks.isDwelling(trainName);
      }

      @Override
      public Instant pickupDeadline(Instant now, Instant plannedDeparture) {
        return DriveSessionManager.this.pickupDeadline(now, plannedDeparture);
      }

      @Override
      public String teleportBesideCab(Player player, String trainName, CabSeats.End end) {
        return DriveSessionManager.this.teleportBesideCab(
            player,
            trainName,
            end == CabSeats.End.TAIL ? CabSeats.Departure.TAIL : CabSeats.Departure.HEAD);
      }

      @Override
      public void missedAck(UUID driverId) {
        DriveSession session = active.get(driverId);
        if (session != null && session.driverLink() != null) {
          session.driverLink().signalAcknowledge().recordMiss();
          traceSession(session, "未应答车掌的发车信号");
        }
      }
    };
  }

  /**
   * 车掌发起双人换端时，复用驾驶员发起的选座、移动与绑定流程。
   *
   * @return 车掌是否已入座
   */
  private boolean moveDriverWithGuard(
      String trainName, CabSeats.End guardEnd, java.util.function.BooleanSupplier seatGuard) {
    Optional<DriveSession> found = driverSessionOfTrain(trainName);
    if (found.isEmpty()) {
      return seatGuard.getAsBoolean();
    }
    DriveSession session = found.get();
    CabChange change = session.cabChange();
    Player driver = Bukkit.getPlayer(session.playerId());
    Optional<MinecartGroup> groupOpt = findSessionGroup(session);
    if (driver == null
        || groupOpt.isEmpty()
        || change.stage() == CabChange.Stage.IDLE
        || change.eitherEnd()
        || change.target()
            != org.fetarute.fetaruteTCAddon.drive.guard.GuardCabChange.opposite(guardEnd)) {
      return seatGuard.getAsBoolean();
    }
    if (!moveToCab(session, groupOpt.get(), driver, change.target())) {
      return false;
    }
    sendTaskChat(
        driver,
        "drive.task.cab-change.moved-with-guard",
        Map.of("car", String.valueOf(change.targetCar())));
    return true;
  }

  /** 驾驶这列车的会话（按会话的车名，调度改名后按列车属性上的当前车名也认）。 */
  private Optional<DriveSession> driverSessionOfTrain(String trainName) {
    if (trainName == null) {
      return Optional.empty();
    }
    for (DriveSession session : active.values()) {
      DriverLink link = session.driverLink();
      if (trainName.equals(session.trainName())
          || (link != null && trainName.equals(link.currentTrainName()))) {
        return Optional.of(session);
      }
    }
    return Optional.empty();
  }

  /**
   * 驾驶员按了铃：车上有车掌时一短收到、两短呼叫车掌；没有车掌时，调度列车的两短转为呼叫信号员，其余不作数（非调度列车只重发背包，即丢弃键本来的处理）。
   *
   * @param at 按下的时刻（客户端时钟的读数）
   */
  private void driverBuzzer(Player player, long at) {
    DriveSession session = active.get(player.getUniqueId());
    if (session == null) {
      return;
    }
    DriverLink link = session.driverLink();
    String train = link != null ? link.currentTrainName() : session.trainName();
    org.fetarute.fetaruteTCAddon.drive.guard.GuardSessionManager crew = guards;
    if (crew != null && crew.driverBuzzer(player, train, at)) {
      return;
    }
    if (link != null) {
      org.fetarute.fetaruteTCAddon.drive.guard.GuardConfig buzzer = config.guard();
      signallerCalls.press(
          player.getUniqueId(), at, buzzer.buzzerLongTicks(), buzzer.buzzerDoubleTicks());
    }
  }

  /** 车上没有车掌时按成两短的驾驶员：列车停着时弹出对话框选原因（叫不到时直接说明原因、不弹框）；行驶中直接按一般联系呼叫，免得对话框挡住手柄。结果在动作栏告诉驾驶员。 */
  private void tickSignallerCalls() {
    for (UUID driverId :
        signallerCalls.tick(clientClock::now, active::containsKey, monotonicMillis())) {
      DriveSession session = active.get(driverId);
      Player player = Bukkit.getPlayer(driverId);
      if (session == null || session.driverLink() == null || player == null) {
        continue;
      }
      signallerCalls.buzz(
          driverId,
          CallerRole.DRIVER,
          session.driverLink().currentTrainName(),
          session.isStopped(),
          monotonicMillis(),
          signallerLink,
          (zone, waiting) ->
              SignallerCallDialog.open(
                  plugin,
                  plugin.getLocaleManager(),
                  player,
                  zone,
                  waiting,
                  this::callSignallerFromCab),
          (result, ring) -> tellSignallerCall(player, result, ring));
    }
  }

  /** 对话框里选了原因：呼叫信号员。 */
  private void callSignallerFromCab(Player player, CallReason reason) {
    DriveSession session = active.get(player.getUniqueId());
    if (session == null || session.driverLink() == null) {
      return;
    }
    SignallerCalls.Outcome outcome =
        signallerCalls.call(
            player.getUniqueId(),
            CallerRole.DRIVER,
            session.driverLink().currentTrainName(),
            reason,
            monotonicMillis(),
            signallerLink);
    tellSignallerCall(player, outcome.result(), outcome.rings());
  }

  /** 驾驶台上呼叫信号员的结果在动作栏告诉驾驶员，有人接时响一声。 */
  private void tellSignallerCall(Player player, CallResult result, boolean ring) {
    notice(player, result.key("drive.driver.signaller"), result.values());
    if (ring) {
      sounds.play(player, DriveCue.SIGNAL_ACKNOWLEDGED);
    }
  }

  /**
   * {@code /fta drive call [原因]}：正在驾驶调度列车的驾驶员呼叫信号员（不论车上有没有车掌）。
   *
   * @param reason 原因；没写时为一般联系（车正在入口等候时信号员那边按“信号前等候”算）
   * @return 给驾驶员的提示：有没有人接，没人接时说明原因
   */
  public Component callSignaller(Player player, CallReason reason) {
    LocaleManager locale = plugin.getLocaleManager();
    DriveSession session = active.get(player.getUniqueId());
    if (session == null) {
      return locale.component("drive.command.stop.not-driving");
    }
    DriverLink link = session.driverLink();
    if (link == null) {
      return locale.component("drive.command.call.not-dispatch");
    }
    SignallerCalls.Outcome outcome =
        signallerCalls.call(
            player.getUniqueId(),
            CallerRole.DRIVER,
            link.currentTrainName(),
            reason,
            monotonicMillis(),
            signallerLink);
    return locale.component(outcome.result().key("drive.command.call"), outcome.result().values());
  }

  /** 呼叫冷却用的单调时钟（毫秒）：不受改系统时间影响。 */
  private static long monotonicMillis() {
    return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
  }

  public Optional<DriveSession> sessionOf(UUID playerId) {
    return Optional.ofNullable(active.get(playerId));
  }

  /** 全部会话：驾驶中的与制动停车中的。 */
  public List<DriveSession> sessions() {
    List<DriveSession> all = new ArrayList<>(active.values());
    all.addAll(stopping);
    return all;
  }

  // ---- 网络线程入口 ----

  @Override
  public HotbarRewriter<ItemStack> rewriterFor(UUID playerId) {
    DriveSession session = active.get(playerId);
    if (session != null) {
      return session.rewriter();
    }
    return crewHotbarOf(playerId).flatMap(crew -> crew.rewriterFor(playerId)).orElse(null);
  }

  @Override
  public void onRewriteFailed(Player player, RuntimeException cause) {
    DriveSession session = active.get(player.getUniqueId());
    if (session == null) {
      return;
    }
    if (!session.rewriteFailed()) {
      session.markRewriteFailed();
      plugin.getLogger().warning("改写 " + player.getName() + " 的背包数据包失败，改为逐格补发驾驶物品: " + cause);
    }
  }

  @Override
  public int menuTopSize(UUID playerId) {
    DriveSession session = active.get(playerId);
    if (session != null) {
      return session.menuTopSize();
    }
    return crewHotbarOf(playerId).map(crew -> crew.menuTopSize(playerId)).orElse(0);
  }

  /** 只有共享监听器正常注册后才允许启用依赖实体点击拦截的岗位。 */
  public boolean hotbarReady() {
    return packetsReady;
  }

  /** 网络线程仅查列检快捷栏的并发登记，不读取手持槽位、实体或作业单。 */
  @Override
  public boolean isInspecting(UUID playerId) {
    CrewHotbar current = inspectorHotbar;
    return current != null && current.isOnDuty(playerId);
  }

  /** 列检工具按收包时的槽位判定，其他岗位沿用各自的选槽方式。 */
  @Override
  public void onInspectorSlot(UUID player, int slot) {
    CrewHotbar current = inspectorHotbar;
    if (current != null) {
      current.onSelectedSlot(player, slot);
    }
  }

  @Override
  public void onUseEntity(Player player, int entityId) {
    UUID id = player.getUniqueId();
    if (!active.containsKey(id)) {
      crewHotbarOf(id).ifPresent(crew -> crew.onUseEntity(player, entityId));
    }
  }

  @Override
  public void onInput(Player player, InputSignal signal) {
    UUID id = player.getUniqueId();
    Optional<CrewHotbar> crew = active.containsKey(id) ? Optional.empty() : crewHotbarOf(id);
    if (crew.isPresent()) {
      crew.get().onInput(player, signal);
      return;
    }
    if (signal == InputSignal.RELEASE_USE) {
      // 驾驶台上没有要按住的按钮：松开右键不用处理。
      return;
    }
    if (signal == InputSignal.DROP) {
      // 丢弃键是驾驶员的铃：一短收到，两短呼叫车掌（车上有车掌时）或信号员（调度列车上没有车掌时）。按下的时刻在收到时按客户端时钟读。
      long at = clientClock.now(id);
      Bukkit.getScheduler().runTask(plugin, () -> driverBuzzer(player, at));
    }
    if (signal == InputSignal.SWAP_HANDS) {
      // F 键打开停车后菜单。这个信号不能和其它信号合并，否则同一 tick 里的丢弃键会把它吞掉。
      Bukkit.getScheduler().runTask(plugin, () -> openMenu(player));
    }
    if (signal == InputSignal.USE
        || signal == InputSignal.USE_ON_BLOCK
        || signal == InputSignal.USE_ENTITY) {
      // 右键是警惕装置、信号与 ATO 发车的确认键。它不会让客户端改动快捷栏，不必重发背包；按住右键时客户端会连续发包，合并到一次。
      // 只认新按下的右键：一直按住不算确认（否则按住不放就能让警惕装置与信号确认失效）。间隔按客户端时钟量，网络抖动与服务器卡顿都不影响。
      // 对着实体（站台屏、空车厢）右键时客户端只发与实体交互，同样算确认；不在座位上时点自己的列车入座由实体交互事件处理。
      long now = clientClock.now(id);
      Long previous = lastUseMillis.put(id, now);
      if (org.fetarute.fetaruteTCAddon.drive.inventory.UseClicks.fresh(
          previous, now, USE_HOLD_GAP_MILLIS)) {
        freshUse.put(id, Boolean.TRUE);
      }
      if (signal != InputSignal.USE_ENTITY) {
        plainUse.put(id, Boolean.TRUE);
      }
      if (ackPending.putIfAbsent(id, Boolean.TRUE) == null) {
        Bukkit.getScheduler()
            .runTask(
                plugin,
                () -> {
                  ackPending.remove(id);
                  boolean fresh = freshUse.remove(id) != null;
                  boolean plain = plainUse.remove(id) != null;
                  DriveSession session = active.get(id);
                  if (session != null
                      && fresh
                      && player.getVehicle() == null
                      && session.cabChange().allowsLeavingSeat()) {
                    if (plain) {
                      boardCabByClick(player, session);
                    }
                    return;
                  }
                  if (session != null && fresh) {
                    acknowledgeVigilance(session, "右键");
                    if (session.isAto() && session.driverLink().confirmDeparture()) {
                      traceSession(session, "ATO 确认发车");
                      notice(player, "drive.driver.ato.confirmed", Map.of());
                      sounds.play(player, DriveCue.SIGNAL_ACKNOWLEDGED);
                    } else if (session.driverLink() != null
                        && !session.isAto()
                        && session
                            .driverLink()
                            .signalAcknowledge()
                            .acknowledge(Bukkit.getCurrentTick())
                            .isPresent()) {
                      traceSession(session, "确认信号");
                      notice(player, "drive.driver.signal.acknowledged", Map.of());
                      sounds.play(player, DriveCue.SIGNAL_ACKNOWLEDGED);
                    }
                  }
                });
      }
      return;
    }
    if (refreshPending.putIfAbsent(id, Boolean.TRUE) != null) {
      return;
    }
    Bukkit.getScheduler()
        .runTask(
            plugin,
            () -> {
              refreshPending.remove(id);
              DriveSession session = active.get(id);
              if (session != null && player.isOnline()) {
                refreshInventory(player, session);
              }
            });
  }

  @Override
  public void onClientTickEnd(Player player) {
    clientClock.tickEnded(player.getUniqueId());
  }

  @Override
  public void onSneak(Player player) {
    UUID id = player.getUniqueId();
    Bukkit.getScheduler().runTask(plugin, () -> noteSneak(id));
  }

  @Override
  public void trace(Player player, String message) {
    if (trace) {
      plugin.getLogger().info("[drive-probe] " + player.getName() + ": " + message);
    }
  }

  private void traceSession(DriveSession session, String message) {
    if (trace) {
      plugin
          .getLogger()
          .info(
              "[drive-probe] " + session.playerName() + "@" + session.trainName() + ": " + message);
    }
  }

  // ---- 主线程入口 ----

  /** 让玩家开始驾驶他当前所坐的列车。 */
  public StartOutcome startSession(Player player) {
    // 仿真等级取玩家自选的（任务板上选择），没有选过时用 drive.yml 的；会话期间不再变。
    DriveConfig current = config.withLevel(levels.effective(player, config.level()));
    StartOutcome notReady = checkCanStart(player, current);
    if (notReady != null) {
      return notReady;
    }
    Optional<SeatBinding> located = SeatLocator.locate(player);
    if (located.isEmpty()) {
      return StartOutcome.NOT_SEATED;
    }
    SeatBinding binding = located.get();
    Optional<MinecartGroup> groupOpt = SeatLocator.findGroup(binding.trainName());
    if (groupOpt.isEmpty()) {
      return StartOutcome.NOT_SEATED;
    }
    MinecartGroup group = groupOpt.get();
    boolean dispatchTrain = ManagedTrains.isFtaManaged(group.getProperties());
    if (trainInUse(binding.trainName())) {
      return StartOutcome.TRAIN_IN_USE;
    }
    Optional<UUID> tutorial = Optional.empty();
    if (dispatchTrain) {
      TakeoverCheck check = checkTakeoverExceptCab(player, group, current);
      if (check.refusal() != null) {
        return check.refusal();
      }
      CabSeats.End end =
          SeatLocator.cabSeats(group, current.driver().cabSeatNames()).endOf(binding);
      if (!CabSeats.accepts(end, check.expected())) {
        return StartOutcome.NOT_HEAD_CAB;
      }
      tutorial = check.tutorial();
    } else if (!player.hasPermission(DrivePermissions.startPermission(false))) {
      return StartOutcome.NO_PERMISSION;
    }
    double rollingBps = measureSpeedBps(group);
    boolean rolling = rollingBps > current.startMaxSpeedBps();
    DriveParams params;
    DriveSession session;
    try {
      params = resolveParams(group, current);
      session =
          new DriveSession(
              player.getUniqueId(),
              player.getName(),
              binding,
              params,
              current,
              HotbarItems.build(plugin.getLocaleManager()),
              dispatchTrain ? handoverSetup(group, current) : loadSetup(group, current),
              dispatchTrain
                  ? handoverCab(group, current, params)
                  : loadCab(group, current, params));
      if (!dispatchTrain) {
        session.restoreSupercap(TrainSetupStore.loadSupercap(group.getProperties()));
      }
      session.setPowerSupplies(TrainPower.supplies(group.getProperties(), current.defaultPower()));
    } catch (RuntimeException ex) {
      plugin.getLogger().warning("开始驾驶失败: " + ex);
      return StartOutcome.FAILED;
    }
    // 全服关了自然减速，没人管的车被推一下就会一直溜。顺着驾驶员前进方向溜（列车总是朝车头方向走）就沿用当前车速直接接管，
    // 由驾驶员自己刹停；朝驾驶室后方溜时要先调头才能前进，而调头必须停稳，只能拒绝。
    if (rolling && !session.travelsTowardHead(group.size())) {
      return StartOutcome.TRAIN_MOVING;
    }
    tutorial.ifPresent(session::bindTutorialDrive);
    // 拒绝条件都已查过、还没动列车：此时问外部插件；之后万一失败补发结束事件，开始与结束总是成对。
    Optional<DriveApi.TaskView> startTask =
        tasks.claimFor(player.getUniqueId(), binding.trainName()).map(TaskViews::of);
    DriveSessionStartEvent startEvent =
        new DriveSessionStartEvent(
            player.getUniqueId(), binding.trainName(), dispatchTrain, startTask);
    callEvent(startEvent);
    if (startEvent.isCancelled()) {
      return StartOutcome.CANCELLED;
    }
    DriverLink driverLink = null;
    if (dispatchTrain) {
      driverLink =
          new DriverLink(
              player.getUniqueId(),
              group.getProperties().getTrainName(),
              group.getProperties(),
              session::odometerBlocks,
              Bukkit::getCurrentTick);
      driverLink.setStopWindow(config.driver().stopWindow());
      driverLink.setAwayAfterTimeouts(config.rewards().awayAfterTimeouts());
      driverLink.setMode(
          tasks
              .claimFor(player.getUniqueId(), group.getProperties().getTrainName())
              .map(DriverTask::mode)
              .orElse(DrivingMode.MANUAL));
      if (isLayover(binding.trainName())) {
        // 在终点站待命时以 ATO 接班：登记控制权时就扣着，免得第一拍之前派车放行、不等换端就开走。
        driverLink.setTurnbackPending(true);
        driverLink.setCabHold(true);
      }
      session.attachDriverLink(driverLink);
    }
    try {
      // 上车后的初始状态：换向手柄前进、档位惰行、车门视为全关；停着的车清掉残余速度，溜着的车沿用当前车速。
      if (rolling) {
        session.resetSpeed(rollingBps);
      } else {
        session.resetSpeed(0.0);
        group.stop();
      }
      session.setOriginalHeldSlot(player.getInventory().getHeldItemSlot());
      if (driverLink != null) {
        // 先登记控制权再动列车属性：同一 tick 里调度层的控车命令已经不会再写限速或发车。
        driverRegistry.bind(group.getProperties(), driverLink);
      }
      if (!session.isAto()) {
        // ATO 下列车仍由自动运行操纵：不改列车属性，也不挂控车动作。
        TrainPropertyGuard.apply(group.getProperties(), params.maxSpeedBps());
        session.setGuardedSpeedLimit(group.getProperties().getSpeedLimit());
        attachAction(group, session);
      }
      alignHead(group, session, player, Bukkit.getCurrentTick());
      refreshRollingSignal(session, group);
    } catch (RuntimeException ex) {
      plugin.getLogger().warning("开始驾驶失败: " + ex);
      // 控车动作可能已经挂上：结束会话让它自行退出，否则它会一直把列车按在原地、挡住队列里的其它动作。
      session.finish(DriveSession.EndReason.DISABLED);
      driverRegistry.unbind(driverLink);
      SeatLocator.findGroup(binding.trainName())
          .ifPresent(found -> TrainPropertyGuard.restore(found.getProperties()));
      callEvent(
          new DriveSessionEndedEvent(
              player.getUniqueId(),
              binding.trainName(),
              dispatchTrain,
              StartOutcome.FAILED.name(),
              startTask));
      return StartOutcome.FAILED;
    }
    active.put(player.getUniqueId(), session);
    seatPrompts.remove(player.getUniqueId());
    // 开始驾驶就是确认了这个座位（接车时已确认过座位）：之后换端只对新坐的座位要确认。
    CabSeatKey.of(group, binding).ifPresent(session::setConfirmedCabSeat);
    if (tutorial.isPresent()) {
      plugin.getLicenseService().trainingFleet().boarded(tutorial.get(), group.getProperties());
    } else if (driverLink != null) {
      onPickupBoarded(session, group.getProperties().getTrainName());
      tasks.onSessionStarted(
          player.getUniqueId(), group.getProperties().getTrainName(), Bukkit.getCurrentTick());
      adoptTakeover(player, session, group.getProperties().getTrainName());
      observeTaskDelay(session, group.getProperties().getTrainName());
      tasks
          .activeTaskOf(player.getUniqueId())
          .filter(task -> task.state() == DriverTask.State.DRIVING)
          .ifPresent(
              task -> {
                player.sendMessage(
                    plugin
                        .getLocaleManager()
                        .component(
                            task.handoverStopSequence() >= 0
                                ? "drive.task.started-interval"
                                : "drive.task.started",
                            Map.of(
                                "trip",
                                task.key().tripCode(),
                                "station",
                                task.handoverStationName(),
                                "mode",
                                plugin
                                    .getLocaleManager()
                                    .text(
                                        "drive.driver.mode."
                                            + task.mode().name().toLowerCase(Locale.ROOT)))));
                callEvent(
                    new DriverTaskStartedEvent(
                        task.playerId(), TaskViews.of(task), group.getProperties().getTrainName()));
              });
    }
    traceSession(
        session,
        (rolling ? String.format(Locale.ROOT, "接管溜行列车 %.1f 格/秒; ", rollingBps) : "")
            + "开始驾驶: 车种参数="
            + session.params()
            + " 驾驶室在车头端="
            + session.cabAtHead(group.size())
            + " 座位="
            + session.binding());
    player.getInventory().setHeldItemSlot(Notch.N.slot());
    refreshInventory(player, session);
    tutorials.onSessionStarted(player);
    return StartOutcome.STARTED;
  }

  /**
   * 与列车无关的开始条件：驾驶功能、游戏模式、背包与界面状态。已在驾驶时处理确认座位。
   *
   * @return 不能开始的原因；可以开始时为 {@code null}
   */
  private StartOutcome checkCanStart(Player player, DriveConfig current) {
    if (!current.enabled()) {
      return StartOutcome.DISABLED;
    }
    if (!packetsReady) {
      return StartOutcome.UNAVAILABLE;
    }
    if (!isGameModeAllowed(player.getGameMode())) {
      return StartOutcome.BAD_GAME_MODE;
    }
    StartOutcome otherRole = crewRefusal(crewDuty, player.getUniqueId());
    if (otherRole != null) {
      return otherRole;
    }
    DriveSession running = active.get(player.getUniqueId());
    if (running != null) {
      // 换端坐进了驾驶座没有标记的那一端：同一个命令用来确认座位。
      return confirmCabSeat(player, running)
          ? StartOutcome.CAB_SEAT_CONFIRMED
          : StartOutcome.ALREADY_DRIVING;
    }
    // 光标上有物品、或开着容器、合成格里有东西时，关闭界面会把它们塞回背包，违反“对背包只读”：拒绝开始。
    if (!player.getItemOnCursor().getType().isAir()) {
      return StartOutcome.CURSOR_NOT_EMPTY;
    }
    if (isInventoryBusy(player)) {
      return StartOutcome.INVENTORY_BUSY;
    }
    return null;
  }

  /** 送进驾驶室后最多等多少 tick 让 TrainCarts 把人放到座位上，再开始驾驶。 */
  private static final int CAB_SEATING_WAIT_TICKS = 10;

  /**
   * {@code /fta drive on cab}：没坐在下一趟要驾驶的那一端驾驶室时，先送进去再开始驾驶。
   *
   * <p>坐在调度列车上时按这列车；没坐在列车上时按自己领的任务（或正等自己接班）的列车。其余接管条件都满足才送，送不了或不必送时按普通的开始驾驶处理并报它的结果。
   *
   * @param reply 开始驾驶的结果（送进驾驶室时要等 TrainCarts 让人坐下，结果晚几个 tick 才有）
   */
  public void startSessionInCab(Player player, java.util.function.Consumer<StartOutcome> reply) {
    if (cabSeating.contains(player.getUniqueId())) {
      // 上一次送进驾驶室还在等 TrainCarts 让人坐下：结果马上就到，不再送第二次。
      return;
    }
    DriveConfig current = config.withLevel(levels.effective(player, config.level()));
    // checkCanStart 在已驾驶时会顺带确认座位：只调一次，直接报它的结果。
    StartOutcome notReady = checkCanStart(player, current);
    if (notReady != null) {
      reply.accept(notReady);
      return;
    }
    Optional<CabTarget> target = cabTarget(player, current);
    if (target.isEmpty()) {
      reply.accept(startSession(player));
      return;
    }
    seatThenStart(player, target.get().group(), target.get().end(), current, reply);
  }

  /** 送进列车某一端的驾驶室，等 TrainCarts 让人坐下后开始驾驶。 */
  private void seatThenStart(
      Player player,
      MinecartGroup group,
      CabSeats.End end,
      DriveConfig current,
      java.util.function.Consumer<StartOutcome> reply) {
    OptionalInt car = enterCab(player, group, end, current);
    if (car.isEmpty()) {
      reply.accept(StartOutcome.CAB_SEAT_UNAVAILABLE);
      return;
    }
    traceTask("送进驾驶室后开始驾驶 " + player.getName() + " -> 第 " + (car.getAsInt() + 1) + " 节");
    String trainName = group.getProperties().getTrainName();
    UUID playerId = player.getUniqueId();
    cabSeating.add(playerId);
    int[] waited = {0};
    Bukkit.getScheduler()
        .runTaskTimer(
            plugin,
            task -> {
              boolean seated =
                  SeatLocator.locate(player)
                      .filter(seat -> seat.trainName().equals(trainName))
                      .filter(seat -> seat.memberIndex() == car.getAsInt())
                      .isPresent();
              if (!player.isOnline()) {
                task.cancel();
                cabSeating.remove(playerId);
              } else if (seated || ++waited[0] >= CAB_SEATING_WAIT_TICKS) {
                task.cancel();
                cabSeating.remove(playerId);
                reply.accept(startSession(player));
              }
            },
            1L,
            1L);
  }

  /** 已送进驾驶室、正等 TrainCarts 让人坐下再开始驾驶的玩家。 */
  private final Set<UUID> cabSeating = new HashSet<>();

  /** {@code /fta drive on cab} 要送进的驾驶室。 */
  private record CabTarget(MinecartGroup group, CabSeats.End end) {}

  /**
   * {@code /fta drive on cab} 要送进哪列车的哪一端驾驶室。
   *
   * @return 不是调度列车、不能接管、或已坐在那一端时为空（交给普通的开始驾驶报原因）
   */
  private Optional<CabTarget> cabTarget(Player player, DriveConfig current) {
    Optional<SeatBinding> seat = SeatLocator.locate(player);
    Optional<MinecartGroup> groupOpt =
        seat.flatMap(binding -> SeatLocator.findGroup(binding.trainName()))
            .or(() -> taskTrainOf(player.getUniqueId()));
    if (groupOpt.isEmpty() || !ManagedTrains.isFtaManaged(groupOpt.get().getProperties())) {
      return Optional.empty();
    }
    MinecartGroup group = groupOpt.get();
    String name = group.getProperties().getTrainName();
    if (trainInUse(name)) {
      return Optional.empty();
    }
    TakeoverCheck check = checkTakeoverExceptCab(player, group, current);
    if (check.refusal() != null) {
      return Optional.empty();
    }
    CabSeats cabs = SeatLocator.cabSeats(group, current.driver().cabSeatNames());
    if (seat.isPresent()
        && seat.get().trainName().equals(name)
        && CabSeats.accepts(cabs.endOf(seat.get()), check.expected())) {
      return Optional.empty();
    }
    CabSeats.End end =
        switch (check.expected()) {
          case HEAD -> CabSeats.End.HEAD;
          case TAIL -> CabSeats.End.TAIL;
          case EITHER -> nearerEnd(group, player.getLocation().toVector());
        };
    return Optional.of(new CabTarget(group, end));
  }

  /** 玩家领了任务（或正等他接班）的列车。 */
  private Optional<MinecartGroup> taskTrainOf(UUID playerId) {
    Optional<String> name =
        pickups
            .ofPlayer(playerId)
            .map(DriverPickups.Pickup::trainName)
            .or(
                () ->
                    tasks
                        .activeTaskOf(playerId)
                        .map(DriverTask::trainName)
                        .filter(train -> train != null && !train.isBlank()));
    return name.or(
            () ->
                Optional.ofNullable(plugin.getLicenseService())
                    .flatMap(service -> service.trainingFleet().waitingTrain(playerId)))
        .flatMap(SeatLocator::findGroup);
  }

  /** {@code /fta drive on} 被拒（没坐在驾驶室）时能否提议直接送进驾驶室：能接管、且离那一端不太远。 */
  public boolean canEnterCab(Player player) {
    DriveConfig current = config.withLevel(levels.effective(player, config.level()));
    return cabTarget(player, current)
        .filter(target -> SeatLocator.cabMember(player, target.group(), target.end()) != null)
        .isPresent();
  }

  /**
   * 把玩家送进列车某一端的驾驶室（还没开始驾驶）。驾驶座有标记时坐标记的座位，没有标记时坐端车上离得最近的座位。
   *
   * @return 坐进去的车厢序号；离列车太远、不在同一世界、那一端没有空座位时为空
   */
  private OptionalInt enterCab(
      Player player, MinecartGroup group, CabSeats.End end, DriveConfig current) {
    CabSeats cabs = SeatLocator.cabSeats(group, current.driver().cabSeatNames());
    return SeatLocator.enterCab(player, group, cabs, end)
        .map(seat -> OptionalInt.of(seat.memberIndex()))
        .orElse(OptionalInt.empty());
  }

  /**
   * 正等别人接班的列车：核对已绑定的车名、待接车的驾驶员，以及还没绑定车名的车次预约。
   *
   * @return 那名驾驶员的名字
   */
  public Optional<String> reservedBy(UUID playerId, String trainName) {
    if (trainName == null) {
      return Optional.empty();
    }
    for (DriverTask task : tasks.activeTasks()) {
      if (!task.playerId().equals(playerId) && trainName.equalsIgnoreCase(task.trainName())) {
        return Optional.of(task.playerName());
      }
    }
    return pickups
        .ofTrain(trainName)
        .filter(pickup -> !pickup.playerId().equals(playerId))
        .map(
            pickup ->
                tasks
                    .activeTaskOf(pickup.playerId())
                    .map(DriverTask::playerName)
                    .filter(name -> !name.isEmpty())
                    .orElse(pickup.playerId().toString()))
        .or(
            () ->
                takeoverTrip(trainName)
                    .flatMap(tasks::claimantOf)
                    .filter(holder -> !holder.playerId().equals(playerId))
                    .map(TaskBoardEntries.Claimant::playerName));
  }

  /** 接管时将要登记的车次。终到或尚未绑定车次的待命车只核对即将开出的那一班。 */
  private Optional<TaskKey> takeoverTrip(String trainName) {
    return DriverTaskManager.timetables()
        .flatMap(api -> api.getAssignment(trainName))
        .filter(trip -> trip.nextStopSequence().isPresent())
        .map(trip -> new TaskKey(trip.timetableId(), trip.tripCode(), trip.serviceDate()))
        .or(
            () ->
                plugin
                    .getTimetableService()
                    .flatMap(service -> service.nextDepartureOf(trainName))
                    .map(DriveSessionManager::keyOf));
  }

  /** 玩家所坐列车正等别人接班时，那名驾驶员的名字（开始驾驶被拒时提示用）。 */
  public Optional<String> reservedByForSeat(Player player) {
    return SeatLocator.locate(player)
        .flatMap(seat -> reservedBy(player.getUniqueId(), seat.trainName()));
  }

  /** 玩家所坐列车当前的实际速度（km/h）；没有坐在列车上时为空。 */
  public Optional<Double> trainSpeedKmh(Player player) {
    return SeatLocator.locate(player)
        .flatMap(binding -> SeatLocator.findGroup(binding.trainName()))
        .map(group -> measureSpeedBps(group) * KMH_PER_BPS);
  }

  /** 编组里最快一节车厢的实际速度（格/秒）。 */
  private static double measureSpeedBps(MinecartGroup group) {
    double fastest = 0.0;
    for (MinecartMember<?> member : group) {
      fastest = Math.max(fastest, member.getRealSpeed());
    }
    return fastest * TICKS_PER_SECOND;
  }

  /**
   * 结束玩家的驾驶会话。
   *
   * @return 玩家原本是否有会话
   */
  public boolean stopSession(UUID playerId, DriveSession.EndReason reason) {
    DriveSession session = active.get(playerId);
    if (session == null) {
      return false;
    }
    leave(session, reason);
    return true;
  }

  /** 玩家下线、死亡、切换到不允许的游戏模式等：立即结束，无需（也无法）重发背包。 */
  public void onPlayerGone(UUID playerId, DriveSession.EndReason reason) {
    if (reason == DriveSession.EndReason.OFFLINE) {
      clientClock.forget(playerId);
    }
    DriveSession session = active.get(playerId);
    if (session != null) {
      leave(session, reason);
    }
    org.fetarute.fetaruteTCAddon.drive.guard.GuardSessionManager crew = guards;
    if (crew != null && crew.isOnDuty(playerId)) {
      crew.stop(
          playerId,
          switch (reason) {
            case DEATH -> org.fetarute.fetaruteTCAddon.drive.guard.GuardSession.EndReason.DEATH;
            case GAME_MODE -> org.fetarute
                .fetaruteTCAddon
                .drive
                .guard
                .GuardSession
                .EndReason
                .GAME_MODE;
            default -> org.fetarute.fetaruteTCAddon.drive.guard.GuardSession.EndReason.OFFLINE;
          });
    }
  }

  /** 玩家按了潜行：记下时刻，离座时据此判断是不是主动离座。 */
  public void noteSneak(UUID playerId) {
    DriveSession session = active.get(playerId);
    if (session != null) {
      session.noteSneak(Bukkit.getCurrentTick());
    }
  }

  /**
   * 离座是否不结束驾驶、按离座引导到发车端：终点站等接续下一趟（已结算，或在终点站接管）、或列车在终点站待命，且没有开着的一趟。
   *
   * @param drivingTask 驾驶员正开着一趟（还没结算）
   * @param continuation 驾驶员在等接续下一趟
   * @param layover 列车在终点站待命
   */
  static boolean walkAllowed(boolean drivingTask, boolean continuation, boolean layover) {
    return !drivingTask && (continuation || layover);
  }

  /** 停在本趟终点站、车门还没开（还没结算）：这时离座整趟按放弃处理，先提示开门结算。 */
  private boolean atTerminalBeforeSettlement(DriveSession session) {
    return tasks
        .activeTaskOf(session.playerId())
        .filter(task -> task.state() == DriverTask.State.DRIVING)
        .filter(task -> tasks.atTerminal(task, session.trainName()))
        .isPresent();
  }

  /** 离座是否会让一趟任务按放弃处理：只有驾驶调度列车时，会话结束才会结束任务。 */
  static boolean exitAbandonsTask(DriveSession session, boolean activeTask) {
    return session.driverLink() != null && activeTask;
  }

  /** 停稳时离座是否须再按一次确认：驾驶调度列车时离座即结束驾驶、列车交还自动运行，领没领任务都一样。 */
  static boolean exitNeedsConfirm(DriveSession session) {
    return session.driverLink() != null;
  }

  /**
   * 此刻离座不结束驾驶（与每拍的座位检查同一口径）：折返换端途中；停着时还有终点站等接续下一趟、分行后等选择继续驾驶的一段。
   *
   * @param moving 列车在行驶
   */
  private boolean leavingKeepsDriving(DriveSession session, boolean moving) {
    if (session.cabChange().allowsLeavingSeat()) {
      return true;
    }
    return !moving
        && ((session.driverLink() != null && session.cabChange().walksOnLeaving())
            || splitChoices.choosing(session.playerId()));
  }

  /** 再按一次的提示：终点站还没结算、有任务（离座按放弃处理）、没有任务（离座交还自动运行）各一条。 */
  private String confirmNoticeKey(DriveSession session) {
    if (atTerminalBeforeSettlement(session)) {
      return "drive.seat-exit.confirm-terminal";
    }
    return exitAbandonsTask(session, tasks.activeTaskOf(session.playerId()).isPresent())
        ? "drive.seat-exit.confirm"
        : "drive.seat-exit.confirm-handback";
  }

  /**
   * TrainCarts 入座前：车掌预留的座位别人（乘客、驾驶员）不能坐。
   *
   * @return 是否放行这次入座
   */
  public boolean allowSeatEnter(
      org.bukkit.entity.Entity entity,
      MinecartMember<?> member,
      com.bergerkiller.bukkit.tc.attachments.control.CartAttachmentSeat seat) {
    org.fetarute.fetaruteTCAddon.drive.guard.GuardSessionManager crew = guards;
    if (crew == null || !crew.anyOnDuty()) {
      return true;
    }
    return crew.allowSeatEnter(entity, member, () -> SeatLocator.seatIndexOf(member, seat));
  }

  /**
   * 原版下车事件上的同一道判定，不依赖 TrainCarts 是否把潜行下车交给它的离座事件：只管潜行键此刻按着的驾驶员， 插件自己把人挪座位（送回座位、换端入座）不受影响。
   *
   * @return 是否放行
   */
  public boolean allowDismount(Player player) {
    DriveSession session = active.get(player.getUniqueId());
    org.fetarute.fetaruteTCAddon.drive.guard.GuardSessionManager crew = guards;
    if (session == null && crew != null && crew.isOnDuty(player.getUniqueId())) {
      return crew.allowDismount(player);
    }
    if (session == null || !session.sneakHeld()) {
      return true;
    }
    return allowSeatExit(player);
  }

  /** 潜行键状态变化（输入事件）。 */
  public void noteSneakInput(UUID playerId, boolean sneaking) {
    org.fetarute.fetaruteTCAddon.drive.guard.GuardSessionManager crew = guards;
    if (crew != null) {
      crew.noteSneakInput(playerId, sneaking);
    }
    DriveSession session = active.get(playerId);
    if (session != null) {
      session.noteSneakInput(sneaking, Bukkit.getCurrentTick());
    }
  }

  /**
   * 驾驶员自己按 Shift 离座前的判定：行驶中拦下；驾驶调度列车时停稳也须在两秒内再按一次（离座即结束驾驶，有未结束的任务时按放弃处理）；离座不结束驾驶时（换端途中、
   * 终点站等接续下一趟、分行后等选择）与其余情况放行。
   *
   * @return 是否放行
   */
  public boolean allowSeatExit(Player player) {
    DriveSession session = active.get(player.getUniqueId());
    if (session == null) {
      org.fetarute.fetaruteTCAddon.drive.guard.GuardSessionManager crew = guards;
      return crew == null || crew.allowSeatExit(player);
    }
    long now = Bukkit.getCurrentTick();
    // 按列车实测速度判断：卡住不动、编组找不到时指令速度可能一直不为零，驾驶员会下不了车。
    boolean moving =
        findSessionGroup(session)
            .map(group -> measureSpeedBps(group) > config.stoppedSpeedBps())
            .orElse(false);
    SeatExitGuard.Decision decision =
        session
            .exitGuard()
            .decide(
                leavingKeepsDriving(session, moving),
                moving,
                exitNeedsConfirm(session),
                session.lastSneakTick(),
                session.sneakEdges(),
                now);
    switch (decision) {
      case ALLOW -> session.noteExitAllowed(now);
        // 行驶中的提示发到聊天栏：动作栏被占住会挡掉速度与限速显示。
      case MOVING -> player.sendMessage(
          plugin.getLocaleManager().component("drive.seat-exit.moving", Map.of()));
      case CONFIRM -> notice(player, confirmNoticeKey(session), Map.of());
      case QUIET -> {}
    }
    if (decision != SeatExitGuard.Decision.ALLOW) {
      session.noteExitBlocked(now);
    }
    if (decision != SeatExitGuard.Decision.QUIET) {
      traceSession(session, "按 Shift 离座: " + decision);
    }
    return decision == SeatExitGuard.Decision.ALLOW;
  }

  /**
   * 玩家在快捷栏上选了另一个槽位。
   *
   * @return 选择后应当显示的槽位；玩家没有会话时返回 -1
   */
  public int onHeldSlot(Player player, int newSlot) {
    DriveSession session = active.get(player.getUniqueId());
    if (session == null) {
      return -1;
    }
    if (session.isAto()) {
      // ATO 下手柄不起作用；拉到 EB 立即转人工驾驶并紧急制动。
      acknowledgeVigilance(session, "换档");
      if (newSlot == Notch.EB.slot()) {
        findSessionGroup(session).ifPresent(group -> switchToManual(session, group, true));
        return Notch.EB.slot();
      }
      notice(player, "drive.driver.ato.notch-ignored", Map.of());
      return Notch.N.slot();
    }
    // 换档就是一次操作：警惕装置重新计时。
    acknowledgeVigilance(session, "换档");
    return session
        .selector()
        .select(newSlot, session.isStopped(), Bukkit.getCurrentTick(), config.ebGraceTicks())
        .correctedSlot();
  }

  /** 驾驶员有操作：警惕装置重新计时；正在报警时记一条诊断日志，便于确认确认键在骑乘时生效。 */
  private void acknowledgeVigilance(DriveSession session, String source) {
    long now = Bukkit.getCurrentTick();
    if (session.cab().enabled() && session.cab().vigilance().warning(now)) {
      traceSession(session, "警惕确认: " + source);
    }
    session.acknowledgeVigilance(now);
  }

  /** 玩家换了世界或重生之后，下一 tick 重发快捷栏。 */
  public void refreshLater(Player player) {
    Bukkit.getScheduler()
        .runTask(
            plugin,
            () -> {
              DriveSession session = active.get(player.getUniqueId());
              if (session != null && player.isOnline()) {
                refreshInventory(player, session);
              }
            });
  }

  /** Boss 栏的行车引导与提示音：每次刷新 HUD 时算一次。 */
  private Optional<DriverGuidance.Target> updateGuidance(
      Player player, DriveSession session, DriveConfig current, long now) {
    DriverGuidanceConfig guidance = current.driver().guidance();
    Optional<DriverGuidance.Advice> advice = session.updateGuidance(guidance);
    if (advice.isPresent() && guidance.bossBar()) {
      bossBar.refresh(player, plugin.getLocaleManager(), session, advice.get(), guidance);
    } else {
      bossBar.hide(player.getUniqueId());
    }
    sounds.playAll(
        player,
        cueTrackers
            .computeIfAbsent(player.getUniqueId(), id -> new DriveCueTracker())
            .observe(session.cueSnapshot(advice.orElse(null)), now));
    return advice.flatMap(DriverGuidance.Advice::nextSignal);
  }

  /** 撤掉驾驶员的 Boss 栏，丢掉提示音与鸣笛的状态。 */
  private void forgetHud(UUID playerId) {
    bossBar.hide(playerId);
    cueTrackers.remove(playerId);
    lastHornTick.remove(playerId);
    hornHeld.remove(playerId);
    hornPressed.remove(playerId);
  }

  /** 驾驶会话中右键了实体：为保护背包，这次交互已被拦下。点的是自己驾驶的列车、且此刻没坐在座位上时，代为坐进这节车厢最近的空驾驶座—— 折返换端时走到另一端、被挤下座位后回座都靠它。 */
  public void onGuardedEntityClick(Player player, Entity clicked) {
    org.fetarute.fetaruteTCAddon.drive.guard.GuardSessionManager crew = guards;
    if (!active.containsKey(player.getUniqueId()) && crew != null) {
      crew.onEntityClick(player, clicked);
      return;
    }
    DriveSession session = active.get(player.getUniqueId());
    if (session == null
        || session.phase() != DriveSession.Phase.ACTIVE
        || player.getVehicle() != null
        || clicked == null) {
      return;
    }
    MinecartMember<?> member = MinecartMemberStore.getFromEntity(clicked);
    // 车厢刚被移走（存车、拆挂、销毁）的同一拍里也会点到：这时取编组 TrainCarts 会抛异常
    MinecartGroup group =
        member == null || member.isUnloaded() || clicked.isDead() || !clicked.isValid()
            ? null
            : member.getGroup();
    if (group == null || group.getProperties() == null) {
      return;
    }
    String name = group.getProperties().getTrainName();
    DriverLink link = session.driverLink();
    boolean ownTrain =
        session.trainName().equals(name) || (link != null && link.currentTrainName().equals(name));
    if (!ownTrain) {
      return;
    }
    Bukkit.getScheduler()
        .runTask(
            plugin,
            () -> {
              if (active.get(player.getUniqueId()) != session
                  || player.getVehicle() != null
                  || !member.getEntity().isValid()) {
                return;
              }
              // 只坐驾驶室的座位：换端途中只坐要去的那一端，平时坐哪一端的驾驶室都行；点到客室车厢不代为入座。
              int memberIndex = group.indexOf(member);
              CabSeats cabs = SeatLocator.cabSeats(group, config.driver().cabSeatNames());
              CabChange change = session.cabChange();
              // 发车方向未定时两端驾驶室都可以坐。
              boolean changing = change.allowsLeavingSeat() && !change.eitherEnd();
              boolean seated =
                  SeatLocator.enterNearestFreeSeat(
                      player,
                      member,
                      seatIndex -> {
                        CabSeats.End end = cabs.endOf(memberIndex, seatIndex);
                        return changing ? end == change.target() : end != CabSeats.End.NONE;
                      });
              if (!seated) {
                if (changing) {
                  notice(
                      player,
                      "drive.task.cab-change.go-to",
                      Map.of("car", String.valueOf(change.targetCar())));
                } else {
                  notice(player, "drive.hud.reseat-cab-only", Map.of());
                }
              }
              traceSession(
                  session,
                  "右键车厢代为入座: 第 " + (memberIndex + 1) + " 节 " + (seated ? "成功" : "没有空的驾驶座"));
            });
  }

  /** 车头、车尾哪一端离这个位置近；有一端的车厢没加载时取车头端。 */
  private static CabSeats.End nearerEnd(MinecartGroup group, Vector at) {
    MinecartMember<?> head = group.head();
    MinecartMember<?> tail = group.tail();
    if (head == null || tail == null || head.getEntity() == null || tail.getEntity() == null) {
      return CabSeats.End.HEAD;
    }
    double toHead = head.getEntity().getLocation().toVector().distanceSquared(at);
    double toTail = tail.getEntity().getLocation().toVector().distanceSquared(at);
    return toTail < toHead ? CabSeats.End.TAIL : CabSeats.End.HEAD;
  }

  /**
   * 折返换端途中的右键：车厢模型没有判定框，右键多半点到了车厢后面的方块或空气，收不到点实体的交互。玩家在要去的那节车厢旁（车厢中心 半个车长加 {@value
   * #BOARD_REACH_BLOCKS} 格以内）时，代为坐进那节车厢的驾驶座（标记过驾驶座时只坐标记座位）；离得远时提示去第几节。
   */
  private void boardCabByClick(Player player, DriveSession session) {
    Optional<MinecartGroup> groupOpt = findSessionGroup(session);
    CabChange change = session.cabChange();
    if (groupOpt.isEmpty() || change.stage() == CabChange.Stage.IDLE) {
      return;
    }
    MinecartGroup group = groupOpt.get();
    if (group.getWorld() == null || !group.getWorld().equals(player.getWorld())) {
      return;
    }
    // 发车方向未定时坐离得近的那一端。
    CabSeats.End wanted =
        change.eitherEnd() ? nearerEnd(group, player.getLocation().toVector()) : change.target();
    MinecartMember<?> target = wanted == CabSeats.End.TAIL ? group.tail() : group.head();
    if (target == null) {
      return;
    }
    double reach =
        StopAlignment.bodyLengthBlocks(group) / Math.max(1, group.size()) / 2.0
            + BOARD_REACH_BLOCKS;
    double distance =
        target.getEntity().getLocation().toVector().distance(player.getLocation().toVector());
    if (distance > reach) {
      notice(
          player,
          "drive.task.cab-change.go-to",
          Map.of("car", String.valueOf(wanted == CabSeats.End.TAIL ? group.size() : 1)));
      return;
    }
    int memberIndex = group.indexOf(target);
    CabSeats cabs = SeatLocator.cabSeats(group, config.driver().cabSeatNames());
    boolean seated =
        SeatLocator.enterNearestFreeSeat(
            player, target, seatIndex -> cabs.endOf(memberIndex, seatIndex) == wanted);
    traceSession(
        session,
        "换端右键上车: 第 "
            + (memberIndex + 1)
            + " 节 距离 "
            + String.format(Locale.ROOT, "%.1f", distance)
            + " 格 "
            + (seated ? "已入座" : "没有空的驾驶座"));
  }

  /**
   * Space 鸣笛：按下鸣一声，按住持续鸣响（最长见 {@code
   * sounds.horn-hold-seconds}），松开即停。只在座位上生效，换端途中在站台上跳跃不算；按下也算一次警惕确认。
   *
   * @param jump 此刻是否按着跳跃键（Paper 在按键状态变化时发来）
   */
  public void onHornInput(Player player, boolean jump) {
    UUID id = player.getUniqueId();
    if (!jump) {
      hornHeld.remove(id);
      hornPressed.remove(id);
      return;
    }
    if (hornPressed.contains(id)) {
      // 按住跳跃时别的键变了也会再发一次：仍是同一次按下（鸣响到最长时长已停的也不再重来）。
      return;
    }
    DriveSession session = active.get(id);
    if (session == null
        || session.phase() != DriveSession.Phase.ACTIVE
        || player.getVehicle() == null) {
      return;
    }
    // 这次按下算数了（冷却中没响也算）：松开之前不再当作新的一次按下。
    hornPressed.add(id);
    long now = Bukkit.getCurrentTick();
    Long last = lastHornTick.get(id);
    if (last != null && now - last < sounds.config().hornCooldownTicks()) {
      return;
    }
    if (blowHorn(player)) {
      lastHornTick.put(id, now);
      hornHeld.put(id, new long[] {now, now});
      acknowledgeVigilance(session, "鸣笛");
      traceSession(session, "鸣笛");
    }
  }

  /** 按住 Space 时持续鸣响；松开、离座、超过最长时长时停。 */
  private void tickHorns(long now) {
    if (hornHeld.isEmpty()) {
      return;
    }
    long hold = sounds.config().hornHoldTicks();
    Iterator<Map.Entry<UUID, long[]>> it = hornHeld.entrySet().iterator();
    while (it.hasNext()) {
      Map.Entry<UUID, long[]> entry = it.next();
      Player player = Bukkit.getPlayer(entry.getKey());
      long[] times = entry.getValue();
      if (player == null
          || !player.isOnline()
          || player.getVehicle() == null
          || !active.containsKey(entry.getKey())
          || now - times[0] >= hold) {
        it.remove();
        continue;
      }
      if (now - times[1] >= HORN_REPEAT_TICKS) {
        blowHorn(player);
        times[1] = now;
      }
    }
  }

  /** 在驾驶员所在位置鸣一声：主音加和音。 */
  private boolean blowHorn(Player player) {
    boolean played = sounds.broadcast(player.getLocation(), DriveCue.HORN);
    if (played) {
      sounds.broadcast(player.getLocation(), DriveCue.HORN_CHORD);
    }
    return played;
  }

  // ---- 停车后菜单 ----

  /** 按 F 键：停稳且不在牵引档时打开停车后菜单。 */
  private void openMenu(Player player) {
    DriveSession session = active.get(player.getUniqueId());
    if (session == null || !player.isOnline() || session.menuTopSize() > 0) {
      return;
    }
    if (!session.isStopped()) {
      denyMenu(player, "drive.menu.deny.moving");
      return;
    }
    if (session.selector().current().isTraction()) {
      denyMenu(player, "drive.menu.deny.traction");
      return;
    }
    if (!menu.open(player, session)) {
      denyMenu(player, "drive.menu.deny.unavailable");
      return;
    }
    traceSession(session, "打开停车后菜单");
  }

  private void denyMenu(Player player, String key) {
    notice(player, key, Map.of());
  }

  /** 在动作栏给驾驶员一条提示，并让驾驶 HUD 暂停覆盖动作栏一小段时间，否则提示在下一次 HUD 刷新时就被盖掉，玩家看不到。 */
  private void notice(Player player, String key, Map<String, String> values) {
    DriveSession session = active.get(player.getUniqueId());
    if (session != null
        && "drive.driver.signal.acknowledged".equals(key)
        && DriveHud.overridesNotice(session.driverLink())) {
      return;
    }
    player.sendActionBar(plugin.getLocaleManager().component(key, values));
    if (session != null) {
      session.holdActionBar(Bukkit.getCurrentTick() + NOTICE_HOLD_TICKS);
    }
  }

  /** 玩家点了菜单上半部分的一个槽位。由事件监听在取消点击之后调用。 */
  public void onMenuClick(Player player, int slot) {
    DriveSession session = active.get(player.getUniqueId());
    if (session == null) {
      return;
    }
    Optional<MenuAction> actionOpt = MenuLayout.actionAt(slot);
    if (actionOpt.isEmpty()) {
      return;
    }
    if (!session.isStopped()) {
      denyMenu(player, "drive.menu.deny.moving");
      closeMenuIfOpen(player);
      return;
    }
    MenuAction action = actionOpt.get();
    switch (action) {
      case REVERSER_FORWARD -> setReverser(player, session, ReverserPosition.FORWARD);
      case REVERSER_NEUTRAL -> setReverser(player, session, ReverserPosition.NEUTRAL);
      case REVERSER_REVERSE -> setReverser(player, session, ReverserPosition.REVERSE);
      case DOOR_LEFT -> toggleDoor(player, session, true);
      case DOOR_RIGHT -> toggleDoor(player, session, false);
      case BREAKER -> {
        if (!resetTrippedBreaker(player, session)) {
          toggleSystem(player, session, SetupSystem.BREAKER);
        }
      }
      case KEY, POWER, AUX -> action
          .system()
          .ifPresent(system -> toggleSystem(player, session, system));
      case START -> pressStart(player, session);
      case COMPRESSOR -> toggleCompressor(player, session);
      case PARKING_BRAKE -> toggleParkingBrake(player, session);
      case BRAKE_TEST -> startBrakeTest(player, session);
      case DRIVING_MODE -> toggleDrivingMode(player, session);
      case END_DRIVING -> {
        if (pressEnd(player, session)) {
          return;
        }
      }
      case TASK_CARD -> {}
      case DOOR_BYPASS -> toggleDoorBypass(player, session);
      case POWER_MODE_1, POWER_MODE_2, POWER_MODE_3 -> selectPowerMode(
          player, session, action.powerModeIndex());
    }
    Inventory top = player.getOpenInventory().getTopInventory();
    if (DriveMenu.isMenu(top)) {
      menu.render(top, session);
    }
  }

  /** 驾驶台上切换人工驾驶与 ATO（只在调度列车）。 */
  private void toggleDrivingMode(Player player, DriveSession session) {
    if (!session.isDispatchDriving()) {
      return;
    }
    String key = setDrivingMode(player, session.isAto() ? DrivingMode.MANUAL : DrivingMode.ATO);
    player.sendMessage(plugin.getLocaleManager().component(key));
  }

  /**
   * 驾驶台的“结束驾驶”：第一次点击只进入待确认，{@value #END_CONFIRM_TICKS} tick 内再点才结束。调度列车按放弃任务处理， 交还自动运行；没有领任务的直接交还。
   *
   * @return 是否已经结束驾驶（菜单已关闭）
   */
  private boolean pressEnd(Player player, DriveSession session) {
    long now = Bukkit.getCurrentTick();
    if (!session.endArmed(now)) {
      session.armEnd(now + END_CONFIRM_TICKS);
      return false;
    }
    session.armEnd(Long.MIN_VALUE);
    closeMenuIfOpen(player);
    traceSession(session, "驾驶台结束驾驶");
    if (session.isDispatchDriving()) {
      if (!abandonTask(player.getUniqueId(), "menu")) {
        requestHandback(session, "menu");
      }
    } else {
      stopSession(player.getUniqueId(), DriveSession.EndReason.COMMAND);
    }
    return true;
  }

  /** 任务卡用的驾驶任务摘要。 */
  private Optional<TaskCard.TaskSummary> taskSummary(UUID playerId) {
    return tasks
        .activeTaskOf(playerId)
        .map(
            task ->
                new TaskCard.TaskSummary(
                    task.routeCode(),
                    task.key().tripCode(),
                    task.handoverStopSequence() >= 0 ? task.handoverStationName() : ""));
  }

  private void setReverser(Player player, DriveSession session, ReverserPosition position) {
    if (session.reverser() == position) {
      return;
    }
    if (session.isDispatchDriving()) {
      // 调度列车的方向由交路决定，调头只能由自动运行完成。
      denyMenu(player, "drive.menu.deny.reverser-locked");
      return;
    }
    if (session.anyDoorOpen()) {
      denyMenu(player, "drive.menu.deny.doors-open");
      return;
    }
    session.setReverser(position);
    traceSession(session, "换向手柄: " + position);
  }

  /** 驾驶员此刻在停的站；不在停站、不是调度列车时为 {@code null}。 */
  private static DriverStationStop currentStop(DriveSession session) {
    DriverLink link = session.driverLink();
    return link == null ? null : link.stationStop().orElse(null);
  }

  private void toggleDoor(Player player, DriveSession session, boolean left) {
    Optional<MinecartGroup> group = findSessionGroup(session);
    if (group.isEmpty()) {
      denyMenu(player, "drive.menu.deny.unavailable");
      return;
    }
    if (driverRegistry.guardOperatesDoorsAt(group.get().getProperties(), currentStop(session))) {
      denyMenu(player, "drive.menu.deny.guard-doors");
      return;
    }
    boolean opening = left ? !session.isLeftDoorOpen() : !session.isRightDoorOpen();
    if (opening && !doorsReleased(session)) {
      denyMenu(player, "drive.menu.deny.doors-not-released");
      return;
    }
    var settings = plugin.getConfigManager().current().autoStationSettings();
    DriveDoors.Result result =
        doors
            .computeIfAbsent(session.playerId(), id -> new DriveDoors())
            .toggle(group.get(), session, left, settings, stationDoorCars(session));
    traceSession(
        session,
        (left ? "左" : "右")
            + "车门: "
            + result
            + " ("
            + doors.get(session.playerId()).lastSummary()
            + ")");
    if (result == DriveDoors.Result.UNAVAILABLE) {
      denyMenu(player, "drive.menu.deny.no-door-animation");
      tutorials.onDoorUnavailable(player);
    }
  }

  // ---- 多模车换模 ----

  /** 有人手动驾驶这列车：多模车的升降弓归驾驶会话。 */
  public boolean drivesTrain(String trainName) {
    return driverSessionOfTrain(trainName).isPresent();
  }

  /**
   * 交路备注 POWER：这一点起应当用的受电方式，记进驾驶会话（{@code null} 清掉上一段的要求）。
   *
   * @return simulation 级、换模涉及内燃时为 true：由驾驶员停车后在驾驶台换；其余为 false，由调度直接换
   */
  public boolean powerSectionReached(String trainName, PowerSupply mode) {
    Optional<DriveSession> found = driverSessionOfTrain(trainName);
    if (found.isEmpty()) {
      return false;
    }
    DriveSession session = found.get();
    boolean wasPending = session.pendingPower().isPresent();
    session.setSectionPower(mode);
    PowerSupply current = session.setup().supply();
    if (mode == null
        || mode == current
        || session.setupMode() != SimulationLevel.SetupMode.MANUAL
        || !RoutePowerModes.needsStop(current, mode)) {
      return false;
    }
    if (!wasPending) {
      traceSession(session, "换模点：本区段要求 " + mode.key());
      Player player = Bukkit.getPlayer(session.playerId());
      if (player != null) {
        notice(player, "drive.power.pending", Map.of("mode", powerName(mode)));
      }
    }
    return true;
  }

  /** 调度换了模（standard 级跟着换）：驾驶会话的受电方式随之换，受电接通着时降下原来的弓、升起新的。 */
  public void powerSwitchedByDispatch(String trainName, PowerSupply from, PowerSupply to) {
    driverSessionOfTrain(trainName)
        .ifPresent(
            session -> {
              session.setSectionPower(to);
              applyPowerSwitch(session, from, to, false, "调度换模");
              Player player = Bukkit.getPlayer(session.playerId());
              if (player != null) {
                notice(player, "drive.power.switched", Map.of("mode", powerName(to)));
              }
            });
  }

  /**
   * 驾驶台第三排的受电方式按钮：换成第 {@code index} 种（菜单只在停稳时打开，内燃也能换）。simulation 级受电按新方式重新接通，期间不能牵引； standard
   * 级直接换。在交路上换成别的方式时，standard 级经过下一个节点会被调度换回这一段要求的方式。
   */
  private void selectPowerMode(Player player, DriveSession session, int index) {
    List<PowerSupply> supplies = session.powerSupplies();
    if (index < 0 || index >= supplies.size()) {
      return;
    }
    PowerSupply target = supplies.get(index);
    PowerSupply from = session.setup().supply();
    if (target == from) {
      return;
    }
    if (session.setup().busy()) {
      denyMenu(player, "drive.menu.deny.setup-busy");
      return;
    }
    boolean timed = session.setupMode() == SimulationLevel.SetupMode.MANUAL;
    applyPowerSwitch(session, from, target, timed, "驾驶台换模");
    notice(
        player,
        timed ? "drive.power.switching" : "drive.power.switched",
        Map.of("mode", powerName(target)));
  }

  /** 会话换受电方式：标签、升降弓（受电接通着时）、车上系统的电力特征与超级电容一起换。 */
  private void applyPowerSwitch(
      DriveSession session, PowerSupply from, PowerSupply to, boolean timed, String reason) {
    TrainSetup setup = session.setup();
    boolean powered = setup.state(SetupSystem.POWER) == TrainSetup.State.ON;
    if (!setup.switchSupply(to, timed, Bukkit.getCurrentTick())) {
      traceSession(session, reason + " 未换（已是 " + to.key() + " 或正在接通）");
      return;
    }
    session.powerSupplyChanged();
    Optional<MinecartGroup> group = findSessionGroup(session);
    if (group.isPresent()) {
      TrainPower.setActive(group.get().getProperties(), to);
      if (powered) {
        SetupAnimations.playPower(group.get(), from, false);
        SetupAnimations.playPower(group.get(), to, true);
      }
      session.cab().vehicleChanged(cabVehicle(group.get(), config, session.params()));
      saveTrainState(session, group.get());
    }
    traceSession(
        session, reason + " " + from.key() + "→" + to.key() + (timed && powered ? "（重新受电）" : ""));
  }

  private String powerName(PowerSupply supply) {
    return plugin.getLocaleManager().text("drive.power.name." + supply.key());
  }

  // ---- 启动流程 ----

  /** 按列车标签建立启动流程状态：受电方式取 {@code FTA_TRAIN_POWER}，已接通的系统取列车上保存的记录（超过冷车时限的不算）。 */
  private TrainSetup loadSetup(MinecartGroup group, DriveConfig current) {
    var properties = group.getProperties();
    PowerSupply supply = TrainPower.of(properties, current.defaultPower());
    TrainSetup setup = new TrainSetup(supply, current.setupTimings());
    setup.restore(
        TrainSetupStore.load(
            properties,
            System.currentTimeMillis(),
            current.coldAfterMinutes() * MILLIS_PER_MINUTE));
    return setup;
  }

  /** simulation 级：拨动一个系统开关。 */
  private void toggleSystem(Player player, DriveSession session, SetupSystem system) {
    if (session.setupMode() != SimulationLevel.SetupMode.MANUAL) {
      denyMenu(player, "drive.menu.deny.use-start-button");
      return;
    }
    TrainSetup setup = session.setup();
    TrainSetup.State powerBefore = setup.state(SetupSystem.POWER);
    TrainSetup.ToggleResult result = setup.toggle(system, Bukkit.getCurrentTick());
    switch (result) {
      case NEEDS_PREREQUISITE -> denyMenu(player, "drive.menu.deny.setup-prerequisite");
      case INTERLOCKED -> denyMenu(player, "drive.menu.deny.setup-interlocked");
      case BUSY -> denyMenu(player, "drive.menu.deny.setup-busy");
      default -> {}
    }
    traceSession(session, "启动流程 " + system + ": " + result);
    onSetupChanged(session, powerBefore);
  }

  /** standard 级：启动按钮。未启动时一键启动，已启动时一键关机。 */
  private void pressStart(Player player, DriveSession session) {
    if (session.setupMode() != SimulationLevel.SetupMode.ONE_CLICK) {
      return;
    }
    TrainSetup setup = session.setup();
    if (setup.busy()) {
      denyMenu(player, "drive.menu.deny.setup-busy");
      return;
    }
    TrainSetup.State powerBefore = setup.state(SetupSystem.POWER);
    if (setup.ready()) {
      setup.shutdown();
      traceSession(session, "一键关机");
    } else {
      setup.startAll(Bukkit.getCurrentTick());
      traceSession(session, "一键启动");
    }
    onSetupChanged(session, powerBefore);
  }

  /** 启动流程状态变了：受电开始接通就升弓、断开就降弓，并把列车已接通的系统写回标签。 */
  private void onSetupChanged(DriveSession session, TrainSetup.State powerBefore) {
    Optional<MinecartGroup> group = findSessionGroup(session);
    if (group.isEmpty()) {
      return;
    }
    TrainSetup setup = session.setup();
    TrainSetup.State powerAfter = setup.state(SetupSystem.POWER);
    boolean raised = powerBefore == TrainSetup.State.OFF && powerAfter != TrainSetup.State.OFF;
    boolean lowered = powerBefore != TrainSetup.State.OFF && powerAfter == TrainSetup.State.OFF;
    if (raised || lowered) {
      boolean played = SetupAnimations.playPower(group.get(), setup.supply(), raised);
      traceSession(session, (raised ? "升弓" : "降弓") + " 动画=" + played);
    }
    saveTrainState(session, group.get());
  }

  /** 把列车已接通的系统与（simulation 级的）气压写回标签。 */
  private static void saveTrainState(DriveSession session, MinecartGroup group) {
    if (session.isDispatchDriving()) {
      // 调度列车的启动状态由热车交接给出，不写进列车标签。
      return;
    }
    long now = System.currentTimeMillis();
    var properties = group.getProperties();
    TrainSetupStore.save(properties, session.setup().persistentOn(), now);
    CabSystems cab = session.cab();
    if (cab.enabled()) {
      TrainSetupStore.saveAir(
          properties,
          new TrainSetupStore.AirSnapshot(
              cab.air().mainReservoirKpa(), cab.air().compressorSwitch()),
          now);
    }
  }

  /** simulation 级的车上系统：主风缸压力取列车上保存的值（扣除漏泄），停放制动总是施加着，制动试验要重做。机车牵引的压缩机要手动打开。 standard 级没有这些约束。 */
  private CabSystems loadCab(MinecartGroup group, DriveConfig current, DriveParams params) {
    if (current.level() != SimulationLevel.SIMULATION) {
      return CabSystems.disabled();
    }
    TrainSetupStore.AirSnapshot air =
        TrainSetupStore.loadAir(
            group.getProperties(), System.currentTimeMillis(), current.cab().leakKpaPerMinute());
    return CabSystems.simulation(
        current.cab(),
        cabVehicle(group, current, params),
        air.mainReservoirKpa(),
        air.compressorSwitch(),
        Bukkit.getCurrentTick());
  }

  /** 车上系统要知道的车辆特征：动力配置方式、是否电力牵引、编组节数与车种的拐点速度。 */
  private CabVehicle cabVehicle(MinecartGroup group, DriveConfig current, DriveParams params) {
    var properties = group.getProperties();
    PowerSupply supply = TrainPower.of(properties, current.defaultPower());
    TrainConfig base =
        TRAIN_CONFIG_RESOLVER.resolve(properties, plugin.getConfigManager().current());
    return CabVehicle.of(params, supply, base.type(), group.size(), current.cab());
  }

  /** simulation 级：机车的压缩机开关；动车组的压缩机自动运转。 */
  private void toggleCompressor(Player player, DriveSession session) {
    CabSystems cab = session.cab();
    if (!cab.enabled()) {
      return;
    }
    if (!cab.air().manualCompressor()) {
      denyMenu(player, "drive.menu.deny.compressor-auto");
      return;
    }
    traceSession(session, "压缩机开关: " + (cab.air().toggleCompressor() ? "开" : "关"));
  }

  /** simulation 级：缓解或施加停放制动。 */
  private void toggleParkingBrake(Player player, DriveSession session) {
    CabSystems cab = session.cab();
    if (!cab.enabled()) {
      return;
    }
    AirSystem.ParkingResult result = cab.air().toggleParking();
    if (result == AirSystem.ParkingResult.NOT_ENOUGH_AIR) {
      denyMenu(player, "drive.menu.deny.parking-air");
    }
    traceSession(session, "停放制动: " + result);
  }

  /** simulation 级：开始制动试验。须先启动列车（压缩机由辅助电源供电）。 */
  private void startBrakeTest(Player player, DriveSession session) {
    CabSystems cab = session.cab();
    if (!cab.enabled()) {
      return;
    }
    if (!session.setup().ready()) {
      denyMenu(player, "drive.menu.deny.start-first");
      return;
    }
    boolean pipe = cab.brakeTest().usesBrakePipe();
    // 制动缸（机车为制动管）压力不会超过主风缸，主风缸不够时试验永远到不了试验压力。
    double need = pipe ? cab.config().brakePipe().nominalKpa() : cab.config().brakeTestApplyKpa();
    if (!cab.brakeTest().passed() && cab.air().mainReservoirKpa() < need) {
      notice(
          player,
          "drive.menu.deny.brake-test-air",
          Map.of(
              "need", String.valueOf(Math.round(need)),
              "mr", String.valueOf(Math.round(cab.air().mainReservoirKpa()))));
      return;
    }
    if (cab.brakeTest().start()) {
      denyMenu(
          player,
          pipe
              ? "drive.menu.notice.brake-test-started-loco"
              : "drive.menu.notice.brake-test-started");
      traceSession(session, "开始制动试验" + (pipe ? "（制动管）" : ""));
    }
  }

  /**
   * simulation 级车上系统的事件：制动试验进度（通过、不通过时提示）、失风自动施加停放制动（提示）、车上故障与制动管失压（提示并记日志），
   * 警惕装置报警时每秒响一次，超时施加紧急制动时把手柄拨到 EB。
   */
  private void handleCabEvents(Player player, DriveSession session) {
    CabSystems cab = session.cab();
    cab.takeBrakeTestChange()
        .ifPresent(
            stage -> {
              traceSession(session, "制动试验: " + stage);
              if (stage == BrakeTest.Stage.PASSED) {
                notice(player, "drive.menu.notice.brake-test-passed", Map.of());
              } else if (stage == BrakeTest.Stage.FAILED) {
                notice(player, "drive.menu.notice.brake-test-failed", Map.of());
              }
            });
    for (CabFaults.Event fault : cab.faults().takeEvents()) {
      announceFault(player, session, fault);
    }
    if (cab.takeBrakePipeLoss()) {
      traceSession(
          session,
          "制动管失压，自动紧急制动: 制动管="
              + cab.brakePipe().map(pipe -> Math.round(pipe.pressureKpa())).orElse(0L)
              + " kPa 主风缸="
              + Math.round(cab.air().mainReservoirKpa())
              + " kPa");
      player.getInventory().setHeldItemSlot(Notch.EB.slot());
      sounds.play(player, DriveCue.BRAKE_PIPE_LOSS);
      player.sendMessage(plugin.getLocaleManager().component("drive.cab.brake-pipe-loss"));
    }
    if (cab.air().takeParkingAutoApplied()) {
      traceSession(session, "主风缸 " + Math.round(cab.air().mainReservoirKpa()) + " kPa，停放制动自动施加");
      notice(player, "drive.menu.notice.parking-auto-applied", Map.of());
    }
    Vigilance.Event event = session.takeVigilanceEvent();
    if (event == Vigilance.Event.WARNING_STARTED) {
      traceSession(session, "警惕装置开始报警");
    }
    switch (event) {
      case WARNING_STARTED, WARNING_SECOND -> sounds.play(player, DriveCue.VIGILANCE_WARNING);
      case TRIPPED -> {
        player.getInventory().setHeldItemSlot(Notch.EB.slot());
        sounds.play(player, DriveCue.VIGILANCE_TRIPPED);
        player.sendMessage(plugin.getLocaleManager().component("drive.cab.vigilance-tripped"));
        traceSession(session, "警惕装置超时，施加紧急制动");
      }
      default -> {}
    }
  }

  /** 超级电容的电量事件：低于预警线、耗尽（切断牵引）时提示并响一声，停站充满时提示。两级都有。 */
  private void handleSupercapEvents(Player player, DriveSession session) {
    session
        .takeSupercapEvent()
        .ifPresent(
            event -> {
              int percent =
                  session.supercap().map(sc -> (int) Math.round(sc.fraction() * 100.0)).orElse(0);
              traceSession(session, "超级电容 " + event + " 电量=" + percent + "%");
              switch (event) {
                case LOW -> sounds.play(player, DriveCue.FAULT);
                case DEPLETED -> sounds.play(player, DriveCue.BREAKER_TRIP);
                case CHARGED -> sounds.play(player, DriveCue.SIGNAL_ACKNOWLEDGED);
              }
              notice(
                  player,
                  "drive.supercap." + event.name().toLowerCase(Locale.ROOT),
                  Map.of("percent", String.valueOf(percent)));
            });
  }

  /** 车上故障出现、清除或恢复：提示驾驶员并写诊断日志。出现时响一声，主断跳闸另有跳闸声。 */
  private void announceFault(Player player, DriveSession session, CabFaults.Event event) {
    CabFault fault = event.fault();
    traceSession(
        session,
        "车上故障 "
            + fault.key()
            + ": "
            + event.kind()
            + " 主风缸="
            + Math.round(session.cab().air().mainReservoirKpa())
            + " kPa 速度="
            + String.format(Locale.ROOT, "%.1f", session.speedBps() * KMH_PER_BPS)
            + " km/h");
    switch (event.kind()) {
      case INJECTED, RANDOM -> {
        sounds.play(player, DriveCue.FAULT);
        if (fault == CabFault.BREAKER_TRIP) {
          sounds.play(player, DriveCue.BREAKER_TRIP);
        }
        player.sendMessage(plugin.getLocaleManager().component("drive.cab.fault." + fault.key()));
      }
      case RECOVERED -> notice(
          player, "drive.menu.notice.fault-recovered." + fault.key(), Map.of());
      case CLEARED -> notice(player, "drive.menu.notice.fault-cleared", Map.of());
    }
  }

  /**
   * simulation 级：主断跳闸时点击主断开关走复位流程（先断开，再闭合）。
   *
   * @return 是否已按复位流程处理；主断没有跳闸时为 {@code false}，按平常的启动流程开关处理
   */
  private boolean resetTrippedBreaker(Player player, DriveSession session) {
    CabSystems cab = session.cab();
    if (!cab.enabled()) {
      return false;
    }
    CabFaults.BreakerClick click =
        cab.faults().clickBreaker(Bukkit.getCurrentTick(), config.setupTimings().breakerTicks());
    switch (click) {
      case NOT_TRIPPED -> {
        return false;
      }
      case OPENED -> notice(player, "drive.menu.notice.breaker-opened", Map.of());
      case CLOSING -> notice(player, "drive.menu.notice.breaker-closing", Map.of());
      case BUSY -> denyMenu(player, "drive.menu.deny.setup-busy");
    }
    traceSession(session, "主断复位: " + click);
    return true;
  }

  /** simulation 级：切换门旁路。 */
  private void toggleDoorBypass(Player player, DriveSession session) {
    CabSystems cab = session.cab();
    if (!cab.enabled() && !DriveMenu.doorDrill(cab)) {
      return;
    }
    boolean bypassed = cab.faults().toggleDoorBypass();
    notice(
        player,
        bypassed ? "drive.menu.notice.door-bypass-on" : "drive.menu.notice.door-bypass-off",
        Map.of());
    traceSession(session, "门旁路: " + (bypassed ? "旁路" : "复位"));
  }

  /** 驾驶员离开驾驶室：钥匙随人离开，正在进行的接通作废；列车已接通的系统与气压保留在标签里。 */
  private void releaseCab(DriveSession session) {
    TrainSetup.State powerBefore = session.setup().state(SetupSystem.POWER);
    session.setup().cabDeactivated();
    onSetupChanged(session, powerBefore);
  }

  /** 玩家关闭了菜单：不再改写菜单窗口里的快捷栏，并重发背包把客户端画面恢复到驾驶物品。 */
  public void onMenuClosed(Player player) {
    DriveSession session = active.get(player.getUniqueId());
    if (session == null) {
      return;
    }
    session.setMenuTopSize(0);
    refreshLater(player);
  }

  /** 关闭玩家打开着的驾驶台菜单。菜单是虚拟界面，关闭不会改动任何真实物品。 */
  private void closeMenuIfOpen(Player player) {
    if (DriveMenu.isMenu(player.getOpenInventory().getTopInventory())) {
      player.closeInventory();
    }
  }

  /** 会话结束时关上还开着的车门。 */
  private void closeDoors(DriveSession session) {
    DriveDoors held = doors.remove(session.playerId());
    if (held != null) {
      held.closeAll(session);
    }
  }

  // ---- 内部 ----

  /** 玩家开着容器，或自己的合成格里有物品。 */
  private static boolean isInventoryBusy(Player player) {
    Inventory top = player.getOpenInventory().getTopInventory();
    if (top.getType() != InventoryType.CRAFTING) {
      return true;
    }
    for (int slot = 0; slot < top.getSize(); slot++) {
      ItemStack item = top.getItem(slot);
      if (item != null && !item.getType().isAir()) {
        return true;
      }
    }
    return false;
  }

  /**
   * 停稳时让车头指向驾驶员想去的方向。
   *
   * <p>TrainCarts 的前进力只会沿车头方向推，所以后端驾驶室开车、或换向手柄拨到后退，都靠把整列调头来实现，而不是传负的力。 调头后车厢序号翻转，座位绑定随即刷新。
   */
  private void alignHead(MinecartGroup group, DriveSession session, Player player, long now) {
    if (session.isDispatchDriving()) {
      return;
    }
    int members = group.size();
    if (session.travelsTowardHead(members) || !session.mayReverse(now) || group.isMoving()) {
      return;
    }
    group.reverse();
    session.noteReversedByUs(members, now);
    SeatLocator.locate(player)
        .filter(found -> found.trainName().equals(session.trainName()))
        .ifPresent(session::rebind);
    traceSession(
        session, "调头: 驾驶室在车头端=" + session.cabAtHead(members) + " 换向=" + session.reverser());
  }

  /** 把玩家的选中槽位还原到驾驶之前的位置。这是玩家的选择状态，不是物品。 */
  private static void restoreHeldSlot(Player player, DriveSession session) {
    int slot = session.originalHeldSlot();
    if (slot >= 0 && slot < Notch.SLOT_COUNT) {
      player.getInventory().setHeldItemSlot(slot);
    }
  }

  private boolean trainInUse(String trainName) {
    for (DriveSession session : active.values()) {
      if (session.trainName().equals(trainName)) {
        return true;
      }
    }
    for (DriveSession session : stopping) {
      if (session.trainName().equals(trainName)) {
        return true;
      }
    }
    return false;
  }

  /** 该游戏模式下能否驾驶：生存与冒险始终可以，创造看配置，旁观不行。 */
  public boolean isGameModeAllowed(GameMode mode) {
    return mode == GameMode.SURVIVAL
        || mode == GameMode.ADVENTURE
        || (mode == GameMode.CREATIVE && config.allowCreativeMode());
  }

  private DriveParams resolveParams(MinecartGroup group, DriveConfig current) {
    return DriveParamsResolver.resolve(
        group.getProperties(), group.size(), plugin.getConfigManager().current(), current);
  }

  /**
   * 清空编组的动作队列并挂上控车动作。
   *
   * <p>队首若是别的动作（牌子排的等待、发车），我们的动作永远轮不到执行；驾驶员接管后由他决定怎么走，所以先清队列。 清队列同时保证重复挂载不会让队列无限增长。
   */
  private void attachAction(MinecartGroup group, DriveSession session) {
    group.getActions().clear();
    group.getActions().addAction(new ManualDriveAction(session));
    session.touch(Bukkit.getCurrentTick());
  }

  /** 驾驶员离开：转入制动停车；列车已经停稳或无法控车时直接结束。 */
  private void leave(DriveSession session, DriveSession.EndReason reason) {
    traceSession(session, "驾驶结束: " + reason);
    closeDoors(session);
    releaseCab(session);
    stopMarker.remove(session.playerId());
    forgetHud(session.playerId());
    if (active.remove(session.playerId(), session)) {
      Player player = Bukkit.getPlayer(session.playerId());
      if (player != null && player.isOnline()) {
        closeMenuIfOpen(player);
        player.updateInventory();
        restoreHeldSlot(player, session);
        player.sendActionBar(Component.empty());
        sidebar.hide(player);
        notifyEnd(player, session, reason);
      } else {
        sidebar.forget(session.playerId());
      }
      tutorials.onSessionEnded(session.playerId(), player, reason);
    }
    // ATO 下列车由自动运行操纵，没有控车动作替驾驶员制动停车：直接交还。
    if (session.isStopped() || session.isAto() || !session.beginStopping(reason)) {
      endNow(session, reason);
      return;
    }
    stopping.add(session);
  }

  /** 告诉玩家驾驶为什么结束；玩家主动结束、下线、死亡等不需要提示。终点站已结算、等着接续时离座或交还都按正常结束说。 */
  private void notifyEnd(Player player, DriveSession session, DriveSession.EndReason reason) {
    if (scoredWindow(session.playerId())
        && EnumSet.of(
                DriveSession.EndReason.LEFT_SEAT,
                DriveSession.EndReason.SEAT_LOST,
                DriveSession.EndReason.HANDBACK,
                DriveSession.EndReason.WATCHDOG)
            .contains(reason)) {
      player.sendMessage(plugin.getLocaleManager().component("drive.end.settled"));
      return;
    }
    switch (reason) {
      case LEFT_SEAT,
          SEAT_LOST,
          TRAIN_GONE,
          GAME_MODE,
          ADMIN,
          HANDBACK,
          DISPATCH_ABORT,
          TASK_COMPLETE,
          SERVICE_END,
          SPLIT_TIMEOUT,
          COUPLING,
          WATCHDOG -> player.sendMessage(
          plugin
              .getLocaleManager()
              .component("drive.end." + reason.name().toLowerCase(Locale.ROOT).replace('_', '-')));
      default -> {}
    }
  }

  /** 立即结束会话并还原列车属性。 */
  private void endNow(DriveSession session, DriveSession.EndReason reason) {
    session.finish(reason);
    DriverLink link = session.driverLink();
    if (session.tutorialDrive().isPresent()) {
      UUID ticket = session.tutorialDrive().get();
      // 先扣住本次驾驶的实体，再解除手动控制。不能等下一轮车队巡检，也不能按车名找替代车。
      if (link != null && link.properties() != null) {
        TrainingReturn.hold(link.properties(), ticket, plugin.getRuntimeDispatchService());
      }
      if (plugin.getLicenseService() != null) {
        plugin
            .getLicenseService()
            .trainingFleet()
            .ended(ticket, Optional.ofNullable(link).flatMap(DriverLink::lastStop));
      }
    }
    continuations.remove(session.playerId());
    takeovers.remove(session.playerId());
    splitChoices.forget(session.playerId());
    tasks.releaseReservation(session.playerId());
    closeDoors(session);
    releaseCab(session);
    stopMarker.remove(session.playerId());
    forgetHud(session.playerId());
    if (active.remove(session.playerId(), session)) {
      Player player = Bukkit.getPlayer(session.playerId());
      if (player != null && player.isOnline()) {
        closeMenuIfOpen(player);
        player.updateInventory();
        restoreHeldSlot(player, session);
        sidebar.hide(player);
      } else {
        sidebar.forget(session.playerId());
      }
      tutorials.onSessionEnded(session.playerId(), player, reason);
    }
    stopping.remove(session);
    Optional<DriveApi.TaskScore> score = Optional.empty();
    if (link != null) {
      // 运营列车下一 tick 恢复自动运行，训练专车保持扣车直到回收。
      driverRegistry.unbind(link);
      traceSession(
          session, (session.tutorialDrive().isPresent() ? "训练车待回收: " : "交还自动运行: ") + reason);
      if (session.tutorialDrive().isEmpty()) {
        tasks.onSessionEnded(session.playerId(), taskStateFor(reason), reason.name());
        score = recordTask(session, link::finalizeScore);
        // 停在站内结束时，最后一站在评分时才记下。
        announceStops(session, link, session.trainName(), tasks.taskOf(session.playerId()));
      } else {
        announceStops(session, link, session.trainName(), Optional.empty());
      }
    }
    // 先定下结束的是哪一趟：结束事件的监听器可能当场给玩家派下一班。
    Optional<DriveApi.TaskView> endedView =
        session.tutorialDrive().isPresent()
            ? Optional.empty()
            : tasks
                .taskOf(session.playerId())
                .filter(task -> session.trainName().equalsIgnoreCase(task.trainName()))
                .map(TaskViews::of);
    if (link != null && session.tutorialDrive().isEmpty()) {
      Optional<DriveApi.TaskScore> finalScore = score;
      tasks
          .taskOf(session.playerId())
          .filter(task -> task.startedAt() != null && task.state().finished())
          .filter(DriverTask::announceFinish)
          .ifPresent(
              task ->
                  callEvent(
                      new DriverTaskFinishedEvent(
                          task.playerId(), TaskViews.of(task), finalScore)));
    }
    callEvent(
        new DriveSessionEndedEvent(
            session.playerId(), session.trainName(), link != null, reason.name(), endedView));
    Optional<MinecartGroup> groupOpt = findSessionGroup(session);
    groupOpt.ifPresent(
        group -> {
          session.stopCharging();
          // 调度列车接管时按热车满电，电量只为非调度列车记在列车上。
          if (!session.isDispatchDriving()) {
            session
                .supercap()
                .ifPresent(
                    sc -> TrainSetupStore.saveSupercap(group.getProperties(), sc.fraction()));
          }
        });
    groupOpt.ifPresent(
        group ->
            TrainPropertyGuard.restore(group.getProperties(), session.observedSpeedLimitBpt()));
    // 插件停用时不能再排任务：重启后列车标签会被清掉，自动运行从头接手。
    if (link != null
        && session.tutorialDrive().isEmpty()
        && groupOpt.isPresent()
        && plugin.isEnabled()) {
      MinecartGroup group = groupOpt.get();
      Bukkit.getScheduler()
          .runTask(
              plugin,
              () -> {
                if (group.isValid()) {
                  plugin.getRuntimeDispatchService().ifPresent(d -> d.refreshSignal(group));
                }
              });
    }
  }

  // ---- 驾驶调度列车 ----

  /**
   * 接管检查的结论。
   *
   * @param refusal 不能接管的原因；可以接管时为 {@code null}
   * @param expected 下一趟由哪一端驾驶（可以接管时才有意义）
   * @param tutorial 仅因教程获得本次接管权，不能按正式司机直接接管处理
   */
  private record TakeoverCheck(
      StartOutcome refusal, CabSeats.Departure expected, Optional<UUID> tutorial) {
    static TakeoverCheck refused(StartOutcome refusal) {
      return new TakeoverCheck(refusal, CabSeats.Departure.HEAD, Optional.empty());
    }
  }

  /** 入座和实际接管前共用的资格检查。正式司机可现场接车，已有任务时仍须接原车。 分行换车属于继续值乘，训练专车另由训练授权校验。 */
  Optional<StartOutcome> takeoverRefusal(
      Player player, String name, boolean training, boolean switching) {
    UUID playerId = player.getUniqueId();
    boolean ownClaim = switching || tasks.claimFor(playerId, name).isPresent();
    if (training || (!switching && !player.hasPermission(PERMISSION_DRIVER_ADMIN))) {
      if (tasks.congestionProtection().open(Instant.now())) {
        return Optional.of(StartOutcome.PROTECTION_ACTIVE);
      }
      if (!training && !player.hasPermission(PERMISSION_DRIVER)) {
        return Optional.of(StartOutcome.DRIVER_REQUIRED);
      }
      if (!training && !ownClaim && tasks.activeTaskOf(playerId).isPresent()) {
        return Optional.of(StartOutcome.TASK_MISMATCH);
      }
    }
    if (!ownClaim && reservedBy(playerId, name).isPresent()) {
      return Optional.of(StartOutcome.RESERVED_BY_OTHER);
    }
    return Optional.empty();
  }

  /** 除所坐的座位以外的接管条件，以及下一趟由哪一端驾驶。 */
  private TakeoverCheck checkTakeoverExceptCab(
      Player player, MinecartGroup group, DriveConfig current) {
    if (!current.driver().enabled()) {
      return TakeoverCheck.refused(StartOutcome.MANAGED_TRAIN);
    }
    String name = group.getProperties().getTrainName();
    if (plugin
        .getRuntimeDispatchService()
        .filter(runtime -> runtime.isSectionProtected(name))
        .isPresent()) {
      return TakeoverCheck.refused(StartOutcome.TRAIN_IN_USE);
    }
    // 分行后改驾解下的一段、联挂后交还驾驶：原来就在值乘这列车，不另要任务，也不要求停站计时已经开始
    boolean switching = splitChoices.switchTo(player.getUniqueId(), name).isPresent();
    boolean training = TrainSpawnTagInitializer.hasTutorialTag(group.getProperties());
    Optional<StartOutcome> refusal = takeoverRefusal(player, name, training, switching);
    if (refusal.isPresent()) {
      return TakeoverCheck.refused(refusal.get());
    }
    if (measureSpeedBps(group) > current.startMaxSpeedBps()) {
      return TakeoverCheck.refused(StartOutcome.NOT_STOPPED_AT_STATION);
    }
    boolean dwelling = tasks.isDwelling(name);
    if (training) {
      Optional<UUID> permit =
          Optional.ofNullable(plugin.getLicenseService())
              .flatMap(
                  service -> service.trainingFleet().permit(player, group.getProperties(), false));
      if (permit.isEmpty()
          || !dwelling
          || isLayover(name)
          || tasks.activeTaskOf(player.getUniqueId()).isPresent()) {
        return TakeoverCheck.refused(StartOutcome.TUTORIAL_UNAVAILABLE);
      }
      return new TakeoverCheck(null, CabSeats.Departure.HEAD, permit);
    }
    // 始发站、车库接车：列车停着等这名驾驶员，不在停站中也可以接班。
    Optional<DriverPickups.Pickup> pickup =
        pickups
            .ofTrain(name)
            .filter(
                waiting ->
                    waiting.playerId().equals(player.getUniqueId())
                        && waiting.stage() == DriverPickups.Stage.WAITING);
    // 终点站待命、等派下一趟的车：停着等派车，与驾驶员结算后留在车上等接续是同一个状态，也可以接管。
    boolean layover = !dwelling && isLayover(name);
    if (!dwelling && !layover && pickup.isEmpty() && !switching) {
      return TakeoverCheck.refused(StartOutcome.NOT_STOPPED_AT_STATION);
    }
    // 一般坐车头端；终点站接车、终点站停站（这一趟已跑完）与待命车按预计的发车端（尽头式站台是车尾端，方向未定时两端都可以，
    // 放行后坐在后面那一端的按折返换端处理，不能从后端开车）。
    boolean terminal = layover || (dwelling && tripFinished(name));
    CabSeats.Departure expected =
        pickup
            .map(DriverPickups.Pickup::departure)
            .orElseGet(() -> terminal ? TerminalCabEnd.of(plugin, group) : CabSeats.Departure.HEAD);
    return new TakeoverCheck(null, expected, Optional.empty());
  }

  /** 列车绑着的车次已经跑完（停在这一趟的终点站）。 */
  private static boolean tripFinished(String trainName) {
    return DriverTaskManager.timetables()
        .flatMap(api -> api.getAssignment(trainName))
        .map(assignment -> assignment.nextStopSequence().isEmpty())
        .orElse(false);
  }

  /** 列车是否在终点站待命（等派下一趟）。 */
  private boolean isLayover(String trainName) {
    return plugin
        .getLayoverRegistry()
        .map(registry -> registry.get(trainName).isPresent())
        .orElse(false);
  }

  /** 接管调度列车时的启动状态：热车交接时受电、主断、辅助电源都已接通，只差钥匙。 */
  private TrainSetup handoverSetup(MinecartGroup group, DriveConfig current) {
    if (!current.driver().hotHandover()) {
      return loadSetup(group, current);
    }
    PowerSupply supply = TrainPower.of(group.getProperties(), current.defaultPower());
    TrainSetup setup = new TrainSetup(supply, current.setupTimings());
    setup.restore(EnumSet.of(SetupSystem.POWER, SetupSystem.BREAKER, SetupSystem.AUX));
    return setup;
  }

  /** 接管调度列车时的车上系统：热车交接时满风、停放已缓解、制动试验视为已做。 */
  private CabSystems handoverCab(MinecartGroup group, DriveConfig current, DriveParams params) {
    if (current.level() != SimulationLevel.SIMULATION) {
      return CabSystems.disabled();
    }
    if (!current.driver().hotHandover()) {
      return loadCab(group, current, params);
    }
    return CabSystems.hotHandover(
        current.cab(), cabVehicle(group, current, params), Bukkit.getCurrentTick());
  }

  /** ATO 停站将尽：开始接受提前确认发车，停站一结束就放行，驾驶员的反应时间不算进停站。 */
  private void openAtoDepartureArm(DriveSession session, MinecartGroup group, DriveConfig current) {
    DriverLink link = session.driverLink();
    int advance = current.driver().recovery().atoConfirmAdvanceSeconds();
    if (link == null || advance <= 0) {
      return;
    }
    plugin
        .getDwellRegistry()
        .flatMap(registry -> registry.remainingSeconds(group.getProperties().getTrainName()))
        .filter(remaining -> remaining <= advance)
        .ifPresent(remaining -> link.openDepartureArm());
  }

  /** 这条控制链路所属的会话（驾驶中或制动停车中）。 */
  private DriveSession sessionOf(DriverLink link) {
    for (DriveSession session : active.values()) {
      if (session.driverLink() == link) {
        return session;
      }
    }
    for (DriveSession session : stopping) {
      if (session.driverLink() == link) {
        return session;
      }
    }
    return null;
  }

  private void onDriverInterrupt(DriverLink link, DriverInterrupt interrupt) {
    DriveSession session = sessionOf(link);
    if (session == null) {
      driverRegistry.unbind(link);
      return;
    }
    boolean stopRequest =
        interrupt == DriverInterrupt.SERVICE_STOP
            || interrupt == DriverInterrupt.EMERGENCY
            || interrupt == DriverInterrupt.EMERGENCY_INSTANT
            || interrupt == DriverInterrupt.SECTION_STOP;
    if (stopRequest && session.isAto()) {
      // ATO 下只有扣着等换端时才按驾驶员控制处理，此时列车本就停着：不改手柄、不记强制停车，解除后由自动运行接着控车。
      return;
    }
    // 停站时调度每秒都会再要一次停车：已在停车要求中就不再记日志。
    if (interrupt != DriverInterrupt.SERVICE_STOP || !link.serviceStopRequested()) {
      traceSession(session, "调度要求: " + interrupt);
    }
    switch (interrupt) {
      case SERVICE_STOP -> link.requestServiceStop();
      case EMERGENCY -> {
        link.latchEmergency();
        session.forceEmergency();
      }
      case EMERGENCY_INSTANT, SECTION_STOP -> session.stopImmediately(interrupt);
      case RELEASE_FOR_DESTROY -> handback(session, DriveSession.EndReason.DISPATCH_ABORT);
      case END_OF_SERVICE -> endOfService(session);
      case HANDBACK_REQUIRED -> requestHandback(session, "dispatch");
    }
  }

  /** 列车开到收车地点正常收车：还在开的任务算完成，驾驶正常结束。 */
  private void endOfService(DriveSession session) {
    if (tasks
        .activeTaskOf(session.playerId())
        .filter(task -> task.state() == DriverTask.State.DRIVING)
        .filter(task -> session.trainName().equalsIgnoreCase(task.trainName()))
        .isPresent()) {
      tasks.complete(session.playerId());
    }
    handback(session, DriveSession.EndReason.SERVICE_END);
  }

  /** 请求交还自动运行：已停稳立即交还，否则先常用制动停车。 */
  private void requestHandback(DriveSession session, String reason) {
    DriverLink link = session.driverLink();
    if (link == null) {
      return;
    }
    link.requestHandback(reason);
    traceSession(session, "请求交还自动运行: " + reason);
    if (session.isStopped() || session.phase() != DriveSession.Phase.ACTIVE) {
      handback(session, DriveSession.EndReason.HANDBACK);
    }
  }

  /** 交还自动运行并告诉驾驶员。 */
  private void handback(DriveSession session, DriveSession.EndReason reason) {
    if (active.get(session.playerId()) == session) {
      Player player = Bukkit.getPlayer(session.playerId());
      if (player != null && player.isOnline()) {
        notifyEnd(player, session, reason);
      }
    }
    endNow(session, reason);
  }

  /** 把所有驾驶员控制的列车交还自动运行（总开关关闭、管理员命令）。 */
  public int handbackAll(String reason) {
    return handbackAll(reason, true);
  }

  /** 全网拥堵触发的自动交还必须跳过共享区，管理员命令和停用插件仍能主动结束会话。 */
  private int handbackAll(String reason, boolean includeShared) {
    int count = 0;
    for (DriveSession session : sessions()) {
      if (session.isDispatchDriving() && (includeShared || !session.driverLink().inSection())) {
        requestHandback(session, reason);
        count++;
      }
    }
    return count;
  }

  /**
   * 把某名玩家驾驶的列车交还自动运行。
   *
   * @return 玩家是否在驾驶调度列车
   */
  public boolean handback(UUID playerId, String reason) {
    DriveSession session = active.get(playerId);
    if (session == null || !session.isDispatchDriving()) {
      return false;
    }
    requestHandback(session, reason);
    return true;
  }

  private void tick() {
    if (Bukkit.getCurrentTick() % SUSTAIN_PERIOD_TICKS == 0) {
      try {
        sustainCrew();
      } catch (RuntimeException ex) {
        plugin.getLogger().warning("当班体力处理失败: " + ex);
      }
    }
    tickCounter++;
    long now = Bukkit.getCurrentTick();
    DriveConfig current = config;
    try {
      tickTasks(now);
    } catch (RuntimeException ex) {
      plugin.getLogger().warning("驾驶任务维护失败: " + ex);
    }
    try {
      tickSplitChoices();
    } catch (RuntimeException ex) {
      plugin.getLogger().warning("分行选择维护失败: " + ex);
    }
    tickHorns(now);
    try {
      tickSignallerCalls();
    } catch (RuntimeException ex) {
      plugin.getLogger().warning("呼叫信号员处理失败: " + ex);
    }
    try {
      stopMarker.tick(now);
    } catch (RuntimeException ex) {
      plugin.getLogger().warning("停车标沿轨道采样失败: " + ex);
    }
    if (active.isEmpty() && stopping.isEmpty()) {
      return;
    }
    for (DriveSession session : new ArrayList<>(active.values())) {
      try {
        tickActive(session, now, current);
      } catch (RuntimeException ex) {
        plugin.getLogger().warning("驾驶会话维护失败，已结束 " + session.playerName() + ": " + ex);
        endNow(session, DriveSession.EndReason.DISABLED);
      }
    }
    for (DriveSession session : new ArrayList<>(stopping)) {
      try {
        tickStopping(session, now, current);
      } catch (RuntimeException ex) {
        plugin.getLogger().warning("制动停车会话维护失败，已结束 " + session.trainName() + ": " + ex);
        endNow(session, DriveSession.EndReason.DISABLED);
      }
    }
  }

  private void tickActive(DriveSession session, long now, DriveConfig current) {
    Player player = Bukkit.getPlayer(session.playerId());
    if (player == null || !player.isOnline()) {
      leave(session, DriveSession.EndReason.OFFLINE);
      return;
    }
    if (!isGameModeAllowed(player.getGameMode())) {
      leave(session, DriveSession.EndReason.GAME_MODE);
      return;
    }
    Optional<MinecartGroup> groupOpt = findSessionGroup(session);
    if (groupOpt.isEmpty()) {
      long missingTicks = session.markGroupMissing(now);
      if (missingTicks == 0) {
        traceSession(session, "找不到编组（可能正在跨世界传送或区块卸载）");
      }
      if (missingTicks > current.reseatTimeoutTicks()) {
        endNow(session, DriveSession.EndReason.TRAIN_GONE);
      }
      return;
    }
    session.markGroupFound();
    MinecartGroup group = groupOpt.get();
    if (session.driverLink() != null) {
      followRename(session, group);
    }
    if (session.isAto()) {
      // ATO 下由自动运行操纵：显示实际车速，按实测车速累计里程。
      double measured = measureSpeedBps(group);
      session.resetSpeed(measured);
      session.addOdometer(measured / 20.0);
      openAtoDepartureArm(session, group, current);
    } else {
      ensureAction(group, session, now);
    }
    if (session.driverLink() != null && tickDriverLink(player, session, group)) {
      return;
    }

    // 以玩家当前所坐的座位为准：编组被调头后车厢序号变了，按旧序号找座位会误判成离座。
    Optional<SeatBinding> seat =
        SeatLocator.locate(player).filter(found -> found.trainName().equals(session.trainName()));
    if (seat.isPresent()) {
      session.rebind(seat.get());
      session.markSeated();
      alignHead(group, session, player, now);
      // 开着门换到另一端驾驶室：驾驶员面朝的方向反了，左右车门的记录跟着对调（坐下那一拍就对调，站台按新的左右判门）。
      DriveDoors held = doors.get(session.playerId());
      if (held != null) {
        held.followCab(group, session);
      }
    }
    if (session.driverLink() != null
        && !session.tutorialParked()
        && tickCabChange(session, group, player, seat.orElse(null), current)) {
      return;
    }
    if (seat.isEmpty() && session.driverLink() != null) {
      // 换端可能刚把离座的驾驶员直接送进驾驶室（换端超时）：按此刻的座位判断，免得把刚坐下的人当成走远了结束驾驶。
      seat =
          SeatLocator.locate(player).filter(found -> found.trainName().equals(session.trainName()));
      seat.ifPresent(
          found -> {
            session.rebind(found);
            session.markSeated();
          });
    }
    if (seat.isEmpty()
        && (session.cabChange().allowsLeavingSeat() || splitChoices.choosing(session.playerId()))) {
      // 折返换端途中：走向另一端驾驶室，不结束驾驶，也不送回原来的座位；列车由自动制动保持停车。
      // 分行后等选择：驾驶室可能随解下的一段分开了，选定之前不送回原来的座位。
      if (session.markSeatLost(now) == 0) {
        traceSession(session, "换端途中离座");
      }
    } else if (seat.isEmpty()) {
      long lostTicks = session.markSeatLost(now);
      boolean sneaked = session.sneakedRecently(now);
      boolean canReseat = SeatLocator.canReseat(player, group, session.binding());
      if (lostTicks == 0) {
        traceSession(
            session,
            "离开座位: 玩家世界="
                + player.getWorld().getName()
                + " 列车世界="
                + group.getWorld().getName()
                + " 近期潜行="
                + sneaked
                + " 可重新入座="
                + canReseat);
      }
      // 刚被直接送进另一端驾驶室、TrainCarts 还没让人坐下：按新座位送回，不当成主动离座或走远了。
      if ((sneaked || !canReseat) && !session.cabMovedRecently(now)) {
        leave(session, DriveSession.EndReason.LEFT_SEAT);
        return;
      }
      boolean attempt = lostTicks % RESEAT_RETRY_TICKS == 0;
      boolean reseated = attempt && SeatLocator.reseat(player, group, session.binding());
      if (attempt) {
        traceSession(session, "重新入座 " + (reseated ? "成功" : "失败") + "（已离座 " + lostTicks + " tick）");
      }
      if (reseated) {
        session.markSeated();
        refreshInventory(player, session);
      } else if (lostTicks > current.reseatTimeoutTicks()) {
        leave(session, DriveSession.EndReason.SEAT_LOST);
        return;
      }
    }
    TrainSetup.State powerBefore = session.setup().state(SetupSystem.POWER);
    boolean setupChanged = session.setup().tick(now);
    if (setupChanged) {
      onSetupChanged(session, powerBefore);
    }
    handleCabEvents(player, session);
    handleSupercapEvents(player, session);
    DriveDoors manualDoors = doors.get(session.playerId());
    if (manualDoors != null) {
      manualDoors.holdClosingWhilePending(session, now);
    }
    boolean liveValues =
        session.setup().busy()
            || session.cab().enabled()
            || session.isDispatchDriving()
            || session.endArmed(now);
    if (session.menuTopSize() > 0 && !session.isStopped()) {
      denyMenu(player, "drive.menu.deny.moving");
      closeMenuIfOpen(player);
    } else if (session.menuTopSize() > 0
        && (setupChanged || (liveValues && tickCounter % MENU_PROGRESS_TICKS == 0))) {
      Inventory top = player.getOpenInventory().getTopInventory();
      if (DriveMenu.isMenu(top)) {
        menu.render(top, session);
      }
    }
    if (tickCounter % HOTBAR_REFRESH_TICKS == 0) {
      refreshInventory(player, session);
    }
    DriverLink crew = session.driverLink();
    if (crew != null) {
      // 车掌上岗、离岗随时会变：显示与提示前按此刻的登记更新。驾驶员在这一站开过门之后车掌才上岗时，这一站的车门仍归驾驶员。
      crew.setGuardAboard(
          driverRegistry.guardOperatesDoorsAt(
              group.getProperties(), crew.stationStop().orElse(null)));
    }
    if (tickCounter % DriveTutorials.TICK_INTERVAL == 0) {
      tutorials.tick(player, session, now);
    }
    if (tickCounter % current.hudIntervalTicks() == 0) {
      var nextSignal = updateGuidance(player, session, current, now);
      boolean sidebarShown = false;
      if (current.sidebar()) {
        sidebarShown =
            sidebar.update(
                player,
                session,
                crew != null && signallerLink.waiting(crew.currentTrainName()),
                crew != null && depotProtected(crew.currentTrainName()),
                nextSignal);
      } else {
        sidebar.hide(player);
      }
      if (now >= session.actionBarHeldUntil() || DriveHud.overridesNotice(crew)) {
        player.sendActionBar(DriveHud.render(plugin.getLocaleManager(), session, sidebarShown));
      }
      if (current.driver().stopMarker() && session.driverLink() != null) {
        stopMarker.update(
            player,
            session,
            new StopMarker.Train(
                StopAlignment.travel(group),
                StopAlignment.head(group),
                SeatLocator.seatEyePosition(player)
                    .orElseGet(() -> player.getLocation().toVector()),
                StopAlignment.bodyLengthBlocks(group),
                group.size(),
                StopAlignment.frontOffsetBlocks(group)),
            now);
      } else {
        stopMarker.remove(player.getUniqueId());
      }
    }
  }

  /**
   * 调度列车的控制链路：已请求交还（调度要求、指令长时间不来、管理员命令）且停稳时交还自动运行。
   *
   * @return 会话是否已经结束
   */
  private boolean tickDriverLink(Player player, DriveSession session, MinecartGroup group) {
    DriverLink link = session.driverLink();
    double blocks = link.trackDistance(session.isAto());
    if (!session.isStopped() && link.requestSignalRefresh(config.driver().directiveStaleTicks())) {
      plugin.requestSignalReevaluation(group.getProperties().getTrainName());
    }
    link.takeAwayNotice().ifPresent(away -> tellAway(session, away));
    if (link.handbackRequested() && (session.isStopped() || session.isAto())) {
      traceSession(session, "停稳，交还原因: " + link.handbackReason());
      handback(session, DriveSession.EndReason.HANDBACK);
      return true;
    }
    String trainName = group.getProperties().getTrainName();
    boolean layover = isLayover(trainName);
    if (session.tutorialDrive().isPresent() && !link.handbackRequested()) {
      Optional<UUID> permit =
          Optional.ofNullable(plugin.getLicenseService())
              .flatMap(
                  service -> service.trainingFleet().permit(player, group.getProperties(), true));
      if (!session.tutorialDrive().equals(permit)) {
        requestHandback(session, "tutorial");
        return session.phase() == DriveSession.Phase.ENDED;
      }
      if (session.parkTutorialAtTerminal(layover || link.atTerminalStop())) {
        if (tutorials.awaitingTerminalBriefing(session.playerId())) {
          // 保持会话，让外层的教程采样继续。说明读完或点「继续」后下一拍交还。
          return false;
        }
        handback(session, DriveSession.EndReason.HANDBACK);
        return true;
      }
    }
    if (superviseTask(session, link, group, trainName, layover, blocks)) {
      return true;
    }
    // 停在终点站等开出下一趟（待命，或结算后还在原地）：派车放行那一拍按发车方向调头（自动运行由发车动作自己调头）。
    // 不能只看待命登记：车晚点时登记待命与派车复用在同一拍，会话根本看不到待命，车就不调头放行了。
    Continuation waiting = continuations.get(session.playerId());
    link.setAtLayover(layover);
    link.setTurnbackPending(
        layover
            || awaitingTurnback(
                waiting != null,
                session.isStopped(),
                waiting == null ? 0.0 : Math.abs(session.odometerBlocks() - waiting.odometer()),
                // 只认结算之后新收到的许可：结算前手上的许可是进站前留下的。
                waiting != null
                    && releasedSince(
                        releasedToDriver(session, link), link.directiveTick(), waiting.tick())));
    // 终点站结算后、开出下一趟之前：评分停在刚结算的那一趟，下一趟的起始晚点等开出记成任务后再记。
    boolean settled = continuations.containsKey(session.playerId());
    if (tickCounter % NEXT_STOP_REFRESH_TICKS == 0 && !settled) {
      session.setLiveScore(link.liveResult(observeTaskDelay(session, trainName)));
    }
    plugin
        .getRuntimeDispatchService()
        .flatMap(dispatch -> dispatch.getDiagnostics(trainName))
        .ifPresent(diagnostics -> updateApproach(link, group, diagnostics));
    Optional<DriverStationStop> stop = link.stationStop();
    announceStops(session, link, trainName, tasks.activeTaskOf(session.playerId()));
    link.takeSkippedStation()
        .ifPresent(
            station -> {
              traceSession(session, "越站 " + station);
              notice(player, "drive.hud.station.skipped", Map.of("station", station));
              handBackIfSkippedTooOften(session, link, player);
            });
    // 停站刚结束时（上一拍还在停站）立刻刷新，否则发车后会把刚停过的站显示成下一站。
    if (tickCounter % NEXT_STOP_REFRESH_TICKS == 0
        || (stop.isEmpty() && session.lastStationPhase() != null)) {
      refreshNextStop(link, group);
      if (session.tutorialDrive().isEmpty()) {
        announceNextTrip(session, link);
      }
    }
    if (stop.isPresent()) {
      DriverStationStop current = stop.get();
      if (current.takeHandedOverDoors()) {
        adoptStationDoors(session, group, current);
      }
      DriverDoorSide side = DriverDoorSide.required(current, DriveDoors.cabFacing(group, session));
      boolean left = session.isLeftDoorOpen();
      boolean right = session.isRightDoorOpen();
      boolean closing = session.doorsClosing(Bukkit.getCurrentTick());
      // 关门动画放完前仍按车门开着报给站台：动画结束才进入等待发车。车上有车掌时车门由车掌回报。
      if (!driverRegistry.guardOperatesDoorsAt(group.getProperties(), current)) {
        current.reportDoors(
            side.satisfied(left, right), left || right || closing, side.wrong(left, right));
      }
      link.setDoorsClosing(closing);
      link.setRequiredDoorSide(side);
      link.setTargetLabel(current.stationName());
      if (current.phase() != DriverStationStop.Phase.APPROACH
          && current.stopped()
          && current.markResultReported()) {
        reportStop(session, current);
      }
      if (current.phase() != session.lastStationPhase()) {
        traceSession(
            session,
            "停站 "
                + current.stationName()
                + ": "
                + current.phase()
                + String.format(Locale.ROOT, " 偏移 %.2f 格", current.offsetBlocks()));
        session.setLastStationPhase(current.phase());
      }
    } else {
      link.setRequiredDoorSide(DriverDoorSide.NONE);
      link.setDoorsClosing(false);
      // 前方有停车点时按它的站名；还没进入调度的进站范围时按交路进度的下一站。
      link.setTargetLabel(
          link.stationTarget()
              .map(target -> stationLabel(target.node()))
              .orElse(link.nextStopLabel()));
      session.setLastStationPhase(null);
    }
    return false;
  }

  /**
   * 驾驶任务的看护：到终点站开门后结算任务，有接续车次时留着会话等驾驶员选择继续或结束，否则交还；卡住太久依次告警、转 ATO、交还；超过任务时限交还。
   *
   * @return 会话是否已经结束
   */
  private boolean superviseTask(
      DriveSession session,
      DriverLink link,
      MinecartGroup group,
      String trainName,
      boolean layover,
      double blocks) {
    DriveConfig current = config;
    DriverRecovery recovery = current.driver().recovery();
    long now = Bukkit.getCurrentTick();
    Optional<DriverTask> task =
        tasks.activeTaskOf(session.playerId()).filter(t -> t.state() == DriverTask.State.DRIVING);
    // 开门后再结算：车门已开（不开门的站台停稳即算），终点站这一站的停站成绩才完整；结算后可以取消，也可以继续开下一趟。
    if (task.isPresent()
        && tickCounter % TERMINAL_CHECK_TICKS == 0
        && session.isStopped()
        && link.stationStop().map(stop -> stop.phase().doorsOpened()).orElse(true)
        && tasks.atTerminal(task.get(), trainName)) {
      traceSession(session, "到达终点站，任务完成");
      tasks.complete(session.playerId());
      settleTrip(session, link, task.get(), trainName);
      Reservation next = offerContinuation(session, link, task.get(), trainName);
      if (next.trip().isPresent()) {
        return false;
      }
      boolean interval = task.get().handoverStopSequence() >= 0;
      boolean keepDriving =
          takeovers.contains(session.playerId()) && !interval && next.taken().isEmpty();
      if (!interval) {
        tellNoContinuation(session, task.get(), trainName, keepDriving, next.taken());
      }
      if (keepDriving) {
        // 直接接管的司机可以开到回库，但下一趟已被别人领走时必须交还。
        continuations.put(
            session.playerId(),
            new Continuation(
                task.get().key(), true, session.odometerBlocks(), Bukkit.getCurrentTick()));
        return false;
      }
      handback(session, DriveSession.EndReason.TASK_COMPLETE);
      return true;
    }
    if (tickCounter % TERMINAL_CHECK_TICKS == 0
        && session.isStopped()
        // 站台还没交来停站时等它（停站计时开始或停稳三秒）：免得在开门之前就结算、拆开
        && link.stationStop()
            .map(stop -> stop.phase().doorsOpened())
            .orElseGet(() -> divisionSettled(trainName))
        && !splitChoices.readyFor(session.playerId(), trainName)
        && !splitChoices.choosing(session.playerId())
        && dividesHere(trainName)) {
      if (session.tutorialDrive().isPresent()) {
        handback(session, DriveSession.EndReason.HANDBACK);
        return true;
      }
      settleForDivision(session, link, task, trainName);
    }
    Continuation waiting = continuations.get(session.playerId());
    if (waiting != null && tickCounter % TASK_TICKS == 0) {
      if (!session.isStopped()) {
        continueWithNextTrip(session, trainName);
      } else if (tickCounter % NEXT_STOP_REFRESH_TICKS == 0) {
        refreshReservation(session, trainName, waiting);
      }
    }
    // 终点待命和分行选择各有时限。换端只暂停卡住计时，不抵扣晚点。
    Wait wait = Wait.ROUTINE;
    if (!layover
        && !splitChoices.choosing(session.playerId())
        && session.tutorialDrive().isEmpty()) {
      wait =
          link.tickStuck(
              session.cabChange().holding()
                  ? Wait.ROUTINE
                  : dispatchWait(session, link, trainName));
    }
    boolean stopped = session.isStopped();
    if (link.trackingFollowing()) {
      link.trackFollowing(blocks, session.params().accelBps2(), now, wait, stopped);
    }
    if (wait.excused() || link.score().trackingWait()) {
      link.trackDelayWait(wait, stopped, Instant.now());
    }
    if (task.isPresent()
        && task.get()
            .timeLimitExceeded(now, recovery.maxTaskMinutes(), stopped && wait == Wait.SECTION)
        && !link.inSection()) {
      traceSession(session, "超过任务时限");
      tasks.fail(session.playerId(), "max-task-minutes");
      requestHandback(session, "max-task-minutes");
      return session.phase() == DriveSession.Phase.ENDED;
    }
    // 学员读教程、做启动检查和练习停车都可能长时间静止。专车随驾驶会话结束回收，不走运营车防晚点的接管阶梯。
    if (session.tutorialDrive().isPresent()) {
      return false;
    }
    if (!link.inSection()
        && link.heldSeconds() >= HELD_HANDBACK_SECONDS
        && !link.handbackRequested()) {
      // 被扣住太久：驾驶员车不参与健康层的恢复，交还自动运行，让恢复手段（重算信号、释放残留占用等）接手。
      traceSession(session, "被扣住 " + link.heldSeconds() + " 秒，交还自动运行");
      requestHandback(session, "held");
      return session.phase() == DriveSession.Phase.ENDED;
    }
    DriverRescueLadder.Stage stage = link.rescueStage(recovery);
    if (stage.ordinal() <= link.ladderStage().ordinal()) {
      return false;
    }
    link.setLadderStage(stage);
    Player player = Bukkit.getPlayer(session.playerId());
    traceSession(session, "卡住 " + link.stuckSeconds() + " 秒: " + stage);
    switch (stage) {
      case WARN -> {
        if (player != null) {
          player.sendMessage(
              plugin
                  .getLocaleManager()
                  .component(
                      "drive.driver.rescue.warn",
                      Map.of("seconds", String.valueOf(link.stuckSeconds()))));
        }
        return false;
      }
      case ATO -> {
        if (!session.isAto() && session.isStopped()) {
          switchToAto(session, group, "rescue");
          if (player != null) {
            player.sendMessage(plugin.getLocaleManager().component("drive.driver.rescue.ato"));
          }
        }
        return false;
      }
      default -> {
        tasks.fail(session.playerId(), "stuck");
        if (player != null) {
          tasks.watchForRescue(
              player,
              group,
              link.lastStop().orElse(null),
              now + (recovery.rescueSeconds() - recovery.handbackSeconds()) * 20L);
        }
        handback(session, DriveSession.EndReason.WATCHDOG);
        return true;
      }
    }
  }

  /** 同一趟越站累计到上限：停车后交还自动运行，本趟任务判未完成。 */
  private void handBackIfSkippedTooOften(DriveSession session, DriverLink link, Player player) {
    int skipped = link.tripSkippedStops();
    if (!skipHandbackDue(skipped, config.driver().skipStationHandback())
        || link.handbackRequested()) {
      return;
    }
    traceSession(session, "本趟越站 " + skipped + " 次，交还自动运行");
    tasks.fail(session.playerId(), "skipped-stations");
    if (player != null) {
      player.sendMessage(
          plugin
              .getLocaleManager()
              .component("drive.driver.skip-handback", Map.of("count", String.valueOf(skipped))));
    }
    requestHandback(session, "skipped-stations");
  }

  /** 越站次数是否到了交还的上限；上限为 0 表示不处置。 */
  static boolean skipHandbackDue(int skipped, int limit) {
    return limit > 0 && skipped >= limit;
  }

  /** 共享期间不能强制切换控制方式。排除这类车，避免它们触发其他驾驶员的全网交还。 */
  private boolean blockingExcused(DriveSession session, DriverLink link) {
    return link.inSection()
        || link.turnbackPending()
        || dispatchWait(session, link, link.currentTrainName()) != Wait.NONE;
  }

  /** 区分有明确证据的扣车和例行停站。缺指令时继续保守暂停救援，但不凭缺测抵扣晚点。 */
  private Wait dispatchWait(DriveSession session, DriverLink link, String trainName) {
    Optional<DriverStationStop> stop = link.stationStop();
    if (stop.isPresent()) {
      switch (stop.get().phase()) {
        case DWELL -> {
          return Wait.ROUTINE;
        }
        case WAIT_DEPARTURE -> {
          return link.departurePending() ? Wait.ROUTINE : Wait.DISPATCH;
        }
        case OPEN_DOORS, CLOSE_DOORS, DEPART -> {
          return Wait.NONE;
        }
        default -> {}
      }
    }
    if (!session.isStopped()) {
      return Wait.NONE;
    }
    var dispatch = plugin.getRuntimeDispatchService();
    if (link.departurePending()
        || plugin
            .getDwellRegistry()
            .map(r -> r.remainingSeconds(trainName).isPresent())
            .orElse(false)) {
      return Wait.ROUTINE;
    }
    if (dispatch.map(d -> d.hasDepartureGate(trainName)).orElse(false)) {
      return Wait.DISPATCH;
    }
    if (session.isAto()) {
      return dispatch
          .flatMap(d -> d.getDiagnostics(trainName))
          .map(
              diagnostics ->
                  diagnostics.currentSignal() == SignalAspect.STOP ? Wait.DISPATCH : Wait.NONE)
          .orElse(Wait.ROUTINE);
    }
    if (link.directive() == null) {
      return Wait.ROUTINE;
    }
    return link.directive().isStop() ? Wait.DISPATCH : Wait.NONE;
  }

  /** 转为 ATO：解除控车动作、还原列车属性，下一 tick 由自动运行接着控车。只在停稳时调用。 */
  private void switchToAto(DriveSession session, MinecartGroup group, String reason) {
    DriverLink link = session.driverLink();
    if (link == null || session.isAto() || link.inSection()) {
      return;
    }
    closeDoors(session);
    link.enterAto();
    if (link.turnbackPending()) {
      // 终点站待命中转 ATO：马上扣着，免得派车放行时自动运行不等换端就开走。
      link.setCabHold(true);
    }
    session.releaseAction();
    TrainPropertyGuard.restore(group.getProperties(), session.observedSpeedLimitBpt());
    traceSession(session, "转为 ATO: " + reason);
    refreshSignalLater(group);
  }

  /** 转为人工驾驶：从当前车速接管；{@code emergency} 时立即紧急制动。 */
  private void switchToManual(DriveSession session, MinecartGroup group, boolean emergency) {
    DriverLink link = session.driverLink();
    if (link == null || !session.isAto()) {
      return;
    }
    session.resetSpeed(measureSpeedBps(group));
    link.enterManual();
    // ATO 期间警惕装置没有计时：从现在起重新计时，避免转人工的第一拍就报警。
    session.acknowledgeVigilance(Bukkit.getCurrentTick());
    TrainPropertyGuard.apply(group.getProperties(), session.params().maxSpeedBps());
    session.setGuardedSpeedLimit(group.getProperties().getSpeedLimit());
    attachAction(group, session);
    if (emergency) {
      session.forceEmergency();
    }
    // 停稳换模式也需要刷新起步许可。行驶中须等 enterManual 清掉旧样本后再准备。
    if (session.isStopped()) {
      refreshSignalLater(group);
    } else {
      refreshRollingSignal(session, group);
    }
    traceSession(session, "转为人工驾驶" + (emergency ? "（紧急制动）" : ""));
  }

  /**
   * 驾驶员切换人工驾驶与 ATO（只在停稳时）。
   *
   * @return 给驾驶员的提示语言键
   */
  public String setDrivingMode(Player player, DrivingMode mode) {
    DriveSession session = active.get(player.getUniqueId());
    if (session == null || !session.isDispatchDriving()) {
      return "drive.command.mode.not-dispatch";
    }
    if (!session.isStopped()) {
      return "drive.command.mode.need-stop";
    }
    if (session.driverLink().inSection()) {
      return "drive.command.mode.cbtc";
    }
    if (session.cabChange().stage() != CabChange.Stage.IDLE) {
      // 转 ATO 会让自动运行立即发车，驾驶员却还在去另一端的路上。
      return "drive.command.mode.cab-change";
    }
    if (session.tutorialDrive().isPresent()
        || tasks
            .activeTaskOf(player.getUniqueId())
            .filter(
                task ->
                    DriverTask.SOURCE_EXAM.equals(task.source())
                        || DriverTask.SOURCE_TRAINING.equals(task.source()))
            .isPresent()) {
      // 驾驶证路考与路考练习要全程人工驾驶。
      return "drive.command.mode.exam";
    }
    Optional<MinecartGroup> group = findSessionGroup(session);
    if (group.isEmpty()) {
      return "drive.command.unavailable";
    }
    if (mode == DrivingMode.ATO) {
      switchToAto(session, group.get(), "driver");
    } else {
      switchToManual(session, group.get(), false);
    }
    tasks.activeTaskOf(player.getUniqueId()).ifPresent(task -> task.setMode(mode));
    return mode == DrivingMode.ATO ? "drive.command.mode.ato" : "drive.command.mode.manual";
  }

  /** 手动控车动作可能在本 tick 执行，行驶中接管要在首次防护前按新控制权核验许可和前瞻。 */
  private void refreshRollingSignal(DriveSession session, MinecartGroup group) {
    if (session.prepareRollingTakeover()) {
      plugin.getRuntimeDispatchService().ifPresent(dispatch -> dispatch.refreshSignal(group));
    }
  }

  private void refreshSignalLater(MinecartGroup group) {
    if (!plugin.isEnabled()) {
      return;
    }
    Bukkit.getScheduler()
        .runTask(
            plugin,
            () -> {
              if (group.isValid()) {
                plugin.getRuntimeDispatchService().ifPresent(d -> d.refreshSignal(group));
              }
            });
  }

  /** 终点站开门后结算这一趟：评分、显示成绩、写记录、报出还没报的停站与任务结束事件；正在停的终点站记进这一趟，链路上的成绩随即清零给下一趟。 */
  private void settleTrip(
      DriveSession session, DriverLink link, DriverTask task, String trainName) {
    int announced = link.announcedStops();
    TaskScore settled = link.settleTrip();
    Optional<DriveApi.TaskScore> score = recordTask(session, () -> settled);
    announceStops(session, settled, announced, trainName, Optional.of(task));
    if (task.announceFinish()) {
      callEvent(new DriverTaskFinishedEvent(task.playerId(), TaskViews.of(task), score));
    }
    session.setLiveScore(ScoreRules.evaluate(settled, true));
  }

  /**
   * 终点站结算后，这列车按交路还有接续的下一趟时提示驾驶员可以继续：那一班先替他留着，换端、等发车都照常；不继续可以点结束驾驶。
   *
   * @return 提示了继续（会话留着）；区间任务、没有下一趟、下一趟已被别人领走时为 {@code false}
   */
  private Reservation offerContinuation(
      DriveSession session, DriverLink link, DriverTask task, String trainName) {
    Player player = Bukkit.getPlayer(session.playerId());
    if (task.handoverStopSequence() >= 0 || player == null || !player.isOnline()) {
      return Reservation.NOT_OFFERED;
    }
    Reservation reservation = reserveNext(session, player, trainName);
    if (reservation.trip().isEmpty()) {
      return reservation;
    }
    TimetableService.DueTrip next = reservation.trip().get();
    TaskKey key = keyOf(next);
    continuations.put(
        session.playerId(),
        new Continuation(task.key(), true, session.odometerBlocks(), Bukkit.getCurrentTick()));
    String destination =
        link.nextTrip()
            .filter(trip -> trip.tripId().equals(next.trip().id()))
            .map(DriverNextTrip::destination)
            .orElseGet(() -> destinationOf(next));
    traceSession(session, "本趟已结算，可接续 " + key.tripCode());
    debugLog(
        "DRIVE_TERMINAL player="
            + session.playerName()
            + " train="
            + trainName
            + " trip="
            + task.key().tripCode()
            + " next="
            + key.tripCode());
    sendTaskChat(
        player,
        destination.isEmpty() ? "drive.task.continue-offer-code" : "drive.task.continue-offer",
        Map.of(
            "trip",
            key.tripCode(),
            "destination",
            destination,
            "time",
            NEXT_TRIP_CLOCK.format(next.departure())));
    return reservation;
  }

  /** 终点站结算后列车开出了下一趟：把这一趟记成新的驾驶中任务，单独计分。 */
  private void continueWithNextTrip(DriveSession session, String trainName) {
    Continuation waiting = continuations.get(session.playerId());
    Optional<TimetableApi.TrainAssignment> assignment =
        DriverTaskManager.timetables().flatMap(api -> api.getAssignment(trainName));
    if (waiting == null || assignment.isEmpty() || sameTrip(waiting.after(), assignment.get())) {
      return;
    }
    continuations.remove(session.playerId());
    TimetableApi.TrainAssignment current = assignment.get();
    TaskKey key = new TaskKey(current.timetableId(), current.tripCode(), current.serviceDate());
    // 从起点站记起：车次绑定晚于起步时，停靠进度可能已推进，但这一趟的发车仍是驾驶员开出的。adopt 同时放掉留着的班次。
    DriverTaskManager.ClaimOutcome outcome =
        adoptTrip(session, trainName, key, 0, DriverTask.SOURCE_CONTINUATION);
    refreshViews();
    traceSession(session, "接续驾驶 " + key.tripCode() + ": " + outcome);
    if (outcome != DriverTaskManager.ClaimOutcome.CLAIMED) {
      return;
    }
    Player player = Bukkit.getPlayer(session.playerId());
    if (player != null) {
      sendTaskChat(player, "drive.task.continued", Map.of("trip", key.tripCode()));
    }
    tasks
        .activeTaskOf(session.playerId())
        .ifPresent(
            task ->
                callEvent(
                    new DriverTaskStartedEvent(task.playerId(), TaskViews.of(task), trainName)));
  }

  // ---- 分行 ----

  /** 联挂进站前让出控制、挂上后等交还的驾驶员。 */
  private final Map<UUID, Rejoin> rejoins = new HashMap<>();

  /** 让出控制后最多等多久挂上（进站、推挂、停稳都在内）；过了不再交还。 */
  private static final java.time.Duration REJOIN_WAIT = java.time.Duration.ofMinutes(3);

  /**
   * 联挂进站前让出控制的驾驶员。
   *
   * @param approach 那一次联挂
   * @param rank 交还的先后：原在主干上的先（0），原在回程支线车上的后（1）
   * @param takeover 原来是直接接管
   * @param ato 原来以 ATO 驾驶
   * @param deadline 等到这时还没挂上就不再交还
   */
  private record Rejoin(
      org.fetarute.fetaruteTCAddon.coupler.CoupleCrew.Approach approach,
      int rank,
      boolean takeover,
      boolean ato,
      Instant deadline) {}

  private final org.fetarute.fetaruteTCAddon.coupler.CoupleCrew coupleCrew =
      new org.fetarute.fetaruteTCAddon.coupler.CoupleCrew() {
        @Override
        public void yieldBeforeApproach(Approach approach) {
          yieldForCoupling(approach);
        }

        @Override
        public void coupled(Approach approach) {
          onCoupled(approach);
        }

        @Override
        public void notCoupled(Approach approach) {
          onNotCoupled(approach);
        }
      };

  /** 联挂时两车上的驾驶员（接到联挂服务上）。 */
  public org.fetarute.fetaruteTCAddon.coupler.CoupleCrew coupleCrew() {
    return coupleCrew;
  }

  /** 进站前：后到的车上、回程支线车上的驾驶员把这一趟在这里结算、结束驾驶，记下挂上后交还给谁。 */
  private void yieldForCoupling(org.fetarute.fetaruteTCAddon.coupler.CoupleCrew.Approach approach) {
    for (String train : List.of(approach.moverName(), approach.feederName())) {
      Optional<DriveSession> found =
          driverSessionOfTrain(train).filter(candidate -> candidate.driverLink() != null);
      if (found.isEmpty()) {
        continue;
      }
      DriveSession session = found.get();
      if (session.tutorialDrive().isPresent()) {
        handback(session, DriveSession.EndReason.COUPLING);
        continue;
      }
      UUID playerId = session.playerId();
      DriverLink link = session.driverLink();
      tasks
          .activeTaskOf(playerId)
          .filter(task -> task.state() == DriverTask.State.DRIVING)
          .filter(DriveSessionManager::settlesMidTrip)
          .ifPresent(
              task -> {
                traceSession(session, "联挂进站由调度控车，本趟在这里结算");
                tasks.completeHere(playerId, "couple");
                settleTrip(session, link, task, train);
              });
      rejoins.put(
          playerId,
          new Rejoin(
              approach,
              train.equalsIgnoreCase(approach.trunkName()) ? 0 : 1,
              takeovers.contains(playerId),
              session.isAto(),
              Instant.now().plus(REJOIN_WAIT)));
      handback(session, DriveSession.EndReason.COUPLING);
    }
  }

  /** 挂上了：主干原有的驾驶员落在列车中间时换到车头；合并的列车没人驾驶时把让出控制的驾驶员送回发车端驾驶室。 */
  private void onCoupled(org.fetarute.fetaruteTCAddon.coupler.CoupleCrew.Approach approach) {
    List<Map.Entry<UUID, Rejoin>> waiting =
        rejoins.entrySet().stream()
            .filter(entry -> entry.getValue().approach().equals(approach))
            .sorted(Comparator.comparingInt(entry -> entry.getValue().rank()))
            .toList();
    waiting.forEach(entry -> rejoins.remove(entry.getKey()));
    Optional<MinecartGroup> merged = SeatLocator.findGroup(approach.trunkName());
    Optional<DriveSession> driver = driverSessionOfTrain(approach.trunkName());
    if (driver.isPresent() && merged.isPresent()) {
      keepDriverAtHead(driver.get(), merged.get());
    }
    boolean free = driver.isEmpty() && merged.isPresent();
    for (Map.Entry<UUID, Rejoin> entry : waiting) {
      Player player = Bukkit.getPlayer(entry.getKey());
      if (player == null || !player.isOnline()) {
        continue;
      }
      if (free && !isDriving(entry.getKey())) {
        free = false;
        rejoinAfterCoupling(player, merged.get(), entry.getValue());
      } else {
        sendTaskChat(
            player,
            "drive.couple.taken",
            Map.of("driver", driver.map(DriveSession::playerName).orElse("-")));
      }
    }
  }

  /** 主干原有的驾驶员：挂上后不在车头那一端时换到车头驾驶室。 */
  private void keepDriverAtHead(DriveSession session, MinecartGroup merged) {
    Player player = Bukkit.getPlayer(session.playerId());
    CabSeats cabs = SeatLocator.cabSeats(merged, config.driver().cabSeatNames());
    boolean atHead =
        player != null
            && SeatLocator.locate(player)
                .filter(seat -> seat.trainName().equals(session.trainName()))
                .map(seat -> cabs.endOf(seat) == CabSeats.End.HEAD)
                .orElse(false);
    if (player == null || atHead) {
      return;
    }
    if (moveToCab(session, merged, player, CabSeats.End.HEAD)) {
      sendTaskChat(player, "drive.couple.moved-cab", Map.of());
    } else {
      sendTaskChat(player, "drive.split.seat-failed", Map.of());
    }
  }

  /** 把让出控制的驾驶员送回合并列车发车端的驾驶室，开始后从这一站接着记车次。 */
  private void rejoinAfterCoupling(Player player, MinecartGroup merged, Rejoin rejoin) {
    UUID playerId = player.getUniqueId();
    DriveConfig current = config.withLevel(levels.effective(player, config.level()));
    String trainName = merged.getProperties().getTrainName();
    splitChoices.beginSwitch(
        playerId,
        new SplitChoices.Switch(
            trainName,
            "",
            Optional.empty(),
            rejoin.takeover(),
            Instant.now().plus(SplitChoices.SWITCH_WINDOW),
            true,
            rejoin.ato()));
    TakeoverCheck check = checkTakeoverExceptCab(player, merged, current);
    if (check.refusal() != null) {
      splitChoices.takeSwitch(playerId);
      sendTaskChat(player, "drive.couple.not-rejoined", Map.of());
      return;
    }
    CabSeats.End end =
        switch (check.expected()) {
          case HEAD -> CabSeats.End.HEAD;
          case TAIL -> CabSeats.End.TAIL;
          case EITHER -> nearerEnd(merged, player.getLocation().toVector());
        };
    // 送不进驾驶室时放行留到期限：期间可以自己走过去入座后开始驾驶
    seatThenStart(
        player,
        merged,
        end,
        current,
        outcome -> {
          if (outcome != StartOutcome.STARTED) {
            sendTaskChat(
                player,
                "drive.couple.rejoin-failed",
                Map.of("seconds", String.valueOf(SplitChoices.SWITCH_WINDOW.toSeconds())));
          }
        });
  }

  /** 没挂上：让出控制的驾驶员不再送回。 */
  private void onNotCoupled(org.fetarute.fetaruteTCAddon.coupler.CoupleCrew.Approach approach) {
    for (Iterator<Map.Entry<UUID, Rejoin>> it = rejoins.entrySet().iterator(); it.hasNext(); ) {
      Map.Entry<UUID, Rejoin> entry = it.next();
      if (entry.getValue().approach().equals(approach)) {
        it.remove();
        Player player = Bukkit.getPlayer(entry.getKey());
        if (player != null) {
          sendTaskChat(player, "drive.couple.not-coupled", Map.of());
        }
      }
    }
  }

  /** 解编时车上的驾驶员（接到解编服务上）。 */
  public org.fetarute.fetaruteTCAddon.coupler.DecoupleCrew decoupleCrew() {
    return decoupleCrew;
  }

  /** 列车要在此刻停着的这一站分行。 */
  private boolean dividesHere(String trainName) {
    return plugin
        .getCouplerService()
        .map(coupler -> coupler.decoupling().dividesHere(trainName))
        .orElse(false);
  }

  /** 分行的这一站列车已停妥到站台接手（见 {@code DecoupleService#settledHere}）。 */
  private boolean divisionSettled(String trainName) {
    return plugin
        .getCouplerService()
        .map(coupler -> coupler.decoupling().settledHere(trainName))
        .orElse(false);
  }

  /** 列车要在这一站分行：开过门后先把这一趟在这一站结算（像到了终点），解编等它才拆。 */
  private void settleForDivision(
      DriveSession session, DriverLink link, Optional<DriverTask> task, String trainName) {
    Optional<TaskKey> resume = Optional.empty();
    if (task.isPresent() && settlesMidTrip(task.get())) {
      traceSession(session, "到达分行站，本趟在这一站结算");
      tasks.completeHere(session.playerId(), "divide");
      settleTrip(session, link, task.get(), trainName);
      resume = Optional.of(task.get().key());
    }
    splitChoices.markReady(session.playerId(), new SplitChoices.Ready(trainName, resume));
  }

  /**
   * 中途（分行站、联挂进站前）能不能把这一趟当作开完结算：区间任务（含路考、练习）按交班站或停站数判定，中途结算会提前判完成，不在中途结算——
   * 继续驾驶留下的一段时照旧往下开，结束或改驾时按中断了结。
   */
  private static boolean settlesMidTrip(DriverTask task) {
    return task.handoverStopSequence() < 0
        && !DriverTask.SOURCE_EXAM.equals(task.source())
        && !DriverTask.SOURCE_TRAINING.equals(task.source());
  }

  /** 拆开了：请驾驶员在时限内选继续哪一段。 */
  private void onDivided(org.fetarute.fetaruteTCAddon.coupler.DecoupleCrew.Split split) {
    Optional<DriveSession> found = driverSessionOfTrain(split.keptName());
    if (found.isEmpty()) {
      return;
    }
    DriveSession session = found.get();
    splitChoices.open(session.playerId(), split, Instant.now());
    traceSession(session, "列车已分行，等选择继续哪一段");
    debugLog(
        "DRIVE_SPLIT_OFFER player="
            + session.playerName()
            + " kept="
            + split.keptName()
            + " detached="
            + split.detachedName());
    Player player = Bukkit.getPlayer(session.playerId());
    if (player != null) {
      sendTaskChat(
          player,
          "drive.split.offer",
          Map.of(
              "kept",
              split.keptLabel(),
              "detached",
              split.detachedLabel(),
              "seconds",
              String.valueOf(SplitChoices.WINDOW.toSeconds())));
    }
  }

  /** 已经结算、却没能拆开（编组对不上等）：从这一站接着驾驶本趟。 */
  private void onDivisionFailed(String trainName) {
    Optional<DriveSession> found = driverSessionOfTrain(trainName);
    if (found.isEmpty() || !splitChoices.readyFor(found.get().playerId(), trainName)) {
      return;
    }
    DriveSession session = found.get();
    Optional<SplitChoices.Ready> ready = splitChoices.takeReady(session.playerId());
    Player player = Bukkit.getPlayer(session.playerId());
    traceSession(session, "本站未能分行，继续驾驶本趟");
    if (player == null) {
      return;
    }
    sendTaskChat(player, "drive.split.not-split", Map.of());
    ready
        .flatMap(SplitChoices.Ready::resume)
        .ifPresent(key -> resumeTrip(player, session, trainName, key));
  }

  /** 选择期限到了结束驾驶（防挂机）；还没选就开车视为继续留下的一段。 */
  private void tickSplitChoices() {
    Instant now = Instant.now();
    splitChoices.pruneSwitches(now);
    for (Iterator<Map.Entry<UUID, Rejoin>> it = rejoins.entrySet().iterator(); it.hasNext(); ) {
      Map.Entry<UUID, Rejoin> entry = it.next();
      if (!now.isBefore(entry.getValue().deadline())) {
        // 让出控制后一直没挂上（没开动就放弃、等着再试）：不再交还
        it.remove();
        Player player = Bukkit.getPlayer(entry.getKey());
        if (player != null) {
          sendTaskChat(player, "drive.couple.not-coupled", Map.of());
        }
      }
    }
    for (UUID playerId : splitChoices.choosers()) {
      DriveSession session = active.get(playerId);
      Optional<SplitChoices.Choice> choice = splitChoices.choiceOf(playerId);
      Player player = Bukkit.getPlayer(playerId);
      if (session == null || choice.isEmpty() || player == null) {
        splitChoices.closeChoice(playerId);
      } else if (!now.isBefore(choice.get().deadline())) {
        splitChoices.closeChoice(playerId);
        traceSession(session, "分行后未在时限内选择，结束驾驶");
        handback(session, DriveSession.EndReason.SPLIT_TIMEOUT);
      } else if (!session.isStopped()) {
        keepAfterSplit(player, session, choice.get(), true);
      }
    }
  }

  /**
   * 分行后选继续哪一段（{@code /fta drive split keep|switch|end}）。
   *
   * @param raw keep、switch 或 end
   * @param reply 改驾解下的一段时，在那一段开始驾驶的结果
   */
  public void chooseSplit(
      Player player, String raw, java.util.function.Consumer<StartOutcome> reply) {
    UUID playerId = player.getUniqueId();
    Optional<SplitChoices.Option> option = SplitChoices.Option.parse(raw);
    DriveSession session = active.get(playerId);
    Optional<SplitChoices.Choice> choice = splitChoices.choiceOf(playerId);
    if (option.isEmpty()) {
      sendTaskChat(player, "drive.split.usage", Map.of());
      return;
    }
    if (session == null || choice.isEmpty()) {
      sendTaskChat(player, "drive.split.not-choosing", Map.of());
      return;
    }
    switch (option.get()) {
      case KEEP -> keepAfterSplit(player, session, choice.get(), false);
      case SWITCH -> switchAfterSplit(player, session, choice.get(), reply);
      case END -> {
        splitChoices.closeChoice(playerId);
        traceSession(session, "分行后结束驾驶");
        handback(session, DriveSession.EndReason.HANDBACK);
      }
    }
  }

  /** 继续驾驶留下的一段：驾驶室随解下的一段分开时送进留下那一段车头的驾驶室；中途结算的车次从这一站接着记。 */
  private void keepAfterSplit(
      Player player, DriveSession session, SplitChoices.Choice choice, boolean implicit) {
    splitChoices.closeChoice(player.getUniqueId());
    traceSession(session, implicit ? "分行后未选择即开车，按继续留下的一段处理" : "分行后继续驾驶留下的一段");
    boolean seated =
        SeatLocator.locate(player)
            .filter(seat -> seat.trainName().equals(session.trainName()))
            .isPresent();
    if (!seated) {
      Optional<MinecartGroup> kept = findSessionGroup(session);
      if (kept.isEmpty() || !moveToCab(session, kept.get(), player, CabSeats.End.HEAD)) {
        sendTaskChat(player, "drive.split.seat-failed", Map.of());
      }
    }
    sendTaskChat(player, "drive.split.kept", Map.of("segment", choice.split().keptLabel()));
    choice.resume().ifPresent(key -> resumeTrip(player, session, session.trainName(), key));
  }

  /** 改驾解下的一段：留下的一段交还调度，送进解下那一段发车端的驾驶室后开始驾驶。 */
  private void switchAfterSplit(
      Player player,
      DriveSession session,
      SplitChoices.Choice choice,
      java.util.function.Consumer<StartOutcome> reply) {
    UUID playerId = player.getUniqueId();
    org.fetarute.fetaruteTCAddon.coupler.DecoupleCrew.Split split = choice.split();
    Optional<MinecartGroup> detached = SeatLocator.findGroup(split.detachedName());
    if (detached.isEmpty()) {
      sendTaskChat(player, "drive.split.switch-gone", Map.of());
      return;
    }
    DriveConfig current = config.withLevel(levels.effective(player, config.level()));
    Optional<TaskKey> after =
        choice
            .resume()
            .or(() -> Optional.ofNullable(continuations.get(playerId)).map(Continuation::after));
    boolean takeover = takeovers.contains(playerId);
    splitChoices.beginSwitch(
        playerId,
        new SplitChoices.Switch(
            split.detachedName(),
            split.detachedLabel(),
            after,
            takeover,
            Instant.now().plus(SplitChoices.SWITCH_WINDOW),
            false,
            session.isAto()));
    MinecartGroup group = detached.get();
    // 先确认接得了解下的一段，再交还留下的一段：接不了时选择照旧开着，还可以继续驾驶留下的一段
    TakeoverCheck check = checkTakeoverExceptCab(player, group, current);
    if (check.refusal() != null) {
      splitChoices.takeSwitch(playerId);
      reply.accept(check.refusal());
      return;
    }
    splitChoices.closeChoice(playerId);
    traceSession(session, "分行后改驾解下的一段 " + split.detachedName());
    handback(session, DriveSession.EndReason.SPLIT_SWITCH);
    CabSeats.End end =
        switch (check.expected()) {
          case HEAD -> CabSeats.End.HEAD;
          case TAIL -> CabSeats.End.TAIL;
          case EITHER -> nearerEnd(group, player.getLocation().toVector());
        };
    // 送不进驾驶室时放行留到期限：期间可以自己走过去入座后开始驾驶
    seatThenStart(player, group, end, current, reply);
  }

  /** 改驾解下的一段、或连挂后交还驾驶后开始驾驶：不另记接管。改驾的那一段开出别的车次时再记成任务；连挂后从这一站接着记。 */
  private void adoptDetached(Player player, DriveSession session, SplitChoices.Switch switched) {
    splitChoices.takeSwitch(player.getUniqueId());
    if (switched.takeover()) {
      takeovers.add(player.getUniqueId());
    }
    if (switched.ato()) {
      findSessionGroup(session).ifPresent(group -> switchToAto(session, group, "沿用原来的驾驶方式"));
    }
    if (switched.resumeTrip()) {
      traceSession(session, "连挂后交还驾驶 " + session.trainName());
      String trainName = session.trainName();
      afterStartMessage(
          () -> {
            if (active.get(player.getUniqueId()) != session) {
              return;
            }
            sendTaskChat(player, "drive.couple.rejoined", Map.of());
            DriverTaskManager.timetables()
                .flatMap(api -> api.getAssignment(trainName))
                .filter(assignment -> assignment.nextStopSequence().isPresent())
                .map(
                    assignment ->
                        new TaskKey(
                            assignment.timetableId(),
                            assignment.tripCode(),
                            assignment.serviceDate()))
                .ifPresent(key -> resumeTrip(player, session, trainName, key));
          });
      return;
    }
    switched
        .after()
        .ifPresent(
            after ->
                continuations.put(
                    player.getUniqueId(),
                    new Continuation(
                        after, false, session.odometerBlocks(), Bukkit.getCurrentTick())));
    traceSession(session, "改驾分行解下的一段 " + session.trainName());
    afterStartMessage(
        () -> sendTaskChat(player, "drive.split.switched", Map.of("segment", switched.label())));
  }

  /** 在分行站结算过的车次从这一站接着记成新任务（选继续留下的一段、或没能拆开时），单独计分。 */
  private void resumeTrip(Player player, DriveSession session, String trainName, TaskKey key) {
    int sequence =
        DriverTaskManager.timetables()
            .flatMap(api -> api.getAssignment(trainName))
            .filter(assignment -> sameTrip(key, assignment))
            .flatMap(TimetableApi.TrainAssignment::lastStopSequence)
            .orElse(0);
    DriverTaskManager.ClaimOutcome outcome =
        adoptTrip(session, trainName, key, sequence, DriverTask.SOURCE_CONTINUATION);
    refreshViews();
    traceSession(session, "分行站接着驾驶 " + key.tripCode() + ": " + outcome);
    if (outcome != DriverTaskManager.ClaimOutcome.CLAIMED) {
      return;
    }
    sendTaskChat(player, "drive.task.continued", Map.of("trip", key.tripCode()));
    tasks
        .activeTaskOf(session.playerId())
        .ifPresent(
            task ->
                callEvent(
                    new DriverTaskStartedEvent(task.playerId(), TaskViews.of(task), trainName)));
  }

  /**
   * 没领任务直接接管调度列车：按列车此刻跑的车次记成驾驶中的任务，到终点站同样结算。停在终点站（这一趟已跑完）接管时等开出下一趟再记。
   *
   * <p>记不成任务、或这一趟已跑完时当场说明：下一趟是哪一班、什么时候开，或为什么没有下一趟。
   */
  void adoptTakeover(Player player, DriveSession session, String trainName) {
    if (tasks.activeTaskOf(player.getUniqueId()).isPresent()) {
      return;
    }
    Optional<SplitChoices.Switch> switched = splitChoices.switchTo(player.getUniqueId(), trainName);
    if (switched.isPresent()) {
      adoptDetached(player, session, switched.get());
      return;
    }
    takeovers.add(player.getUniqueId());
    Optional<TimetableApi.TrainAssignment> assignment =
        DriverTaskManager.timetables().flatMap(api -> api.getAssignment(trainName));
    if (assignment.isEmpty()) {
      debugLog("DRIVE_TAKEOVER player=" + player.getName() + " train=" + trainName + " trip=-");
      afterStartMessage(() -> sendTaskChat(player, "drive.task.takeover.untracked", Map.of()));
      return;
    }
    TimetableApi.TrainAssignment current = assignment.get();
    TaskKey key = new TaskKey(current.timetableId(), current.tripCode(), current.serviceDate());
    if (current.nextStopSequence().isEmpty()) {
      // 这一趟已到终点：等列车开出下一趟时再记成任务。本次驾驶没结算过任何一趟，离开时不说“已结算”。
      continuations.put(
          session.playerId(),
          new Continuation(key, false, session.odometerBlocks(), Bukkit.getCurrentTick()));
      Reservation next = reserveNext(session, player, trainName);
      tellTripFinishedAtTakeover(player, session, trainName, key, next);
      return;
    }
    DriverTaskManager.ClaimOutcome outcome =
        adoptTrip(
            session,
            trainName,
            key,
            current.lastStopSequence().orElse(0),
            DriverTask.SOURCE_TAKEOVER);
    refreshViews();
    traceSession(session, "接管车次 " + key.tripCode() + " 记为任务: " + outcome);
    debugLog(
        "DRIVE_TAKEOVER player="
            + player.getName()
            + " train="
            + trainName
            + " trip="
            + key.tripCode()
            + " outcome="
            + outcome);
    if (outcome != DriverTaskManager.ClaimOutcome.CLAIMED) {
      afterStartMessage(
          () ->
              sendWithReason(
                  player,
                  "drive.task.takeover.not-recorded",
                  Map.of("trip", key.tripCode()),
                  "drive.task.not-recorded."
                      + outcome.name().toLowerCase(Locale.ROOT).replace('_', '-'),
                  Map.of()));
    }
  }

  /** 接管时的说明排在“已开始驾驶”之后：那一句由命令在开始驾驶返回后才发，所以晚一拍再说。 */
  private void afterStartMessage(Runnable message) {
    if (plugin.isEnabled()) {
      Bukkit.getScheduler().runTask(plugin, message);
    } else {
      message.run();
    }
  }

  /** 接管时这一趟已经跑完：告诉驾驶员下一趟（开出后才记成任务、开始计分），或为什么没有下一趟。 */
  private void tellTripFinishedAtTakeover(
      Player player,
      DriveSession session,
      String trainName,
      TaskKey finished,
      Reservation reservation) {
    Optional<TimetableService.DueTrip> next = reservation.trip();
    if (next.isEmpty()) {
      NoContinuation why = whyNoContinuation(trainName, reservation.taken());
      debugLog(
          "DRIVE_TAKEOVER player="
              + player.getName()
              + " train="
              + trainName
              + " trip="
              + finished.tripCode()
              + " finished=true next=- reason="
              + why.code());
      afterStartMessage(
          () ->
              sendWithReason(
                  player,
                  "drive.task.takeover.finished-no-next",
                  Map.of(),
                  why.key(),
                  why.values()));
      return;
    }
    TimetableService.DueTrip due = next.get();
    debugLog(
        "DRIVE_TAKEOVER player="
            + player.getName()
            + " train="
            + trainName
            + " trip="
            + finished.tripCode()
            + " finished=true next="
            + due.trip().tripCode());
    String destination = destinationOf(due);
    Map<String, String> values =
        Map.of(
            "trip",
            due.trip().tripCode(),
            "destination",
            destination,
            "time",
            NEXT_TRIP_CLOCK.format(due.departure()));
    afterStartMessage(
        () ->
            sendTaskChat(
                player,
                destination.isEmpty()
                    ? "drive.task.takeover.finished-next-code"
                    : "drive.task.takeover.finished-next",
                values));
    // 已经说过下一趟：待命期间查到同一趟时不再另说一遍。
    session.driverLink().markNextTripAnnounced(due.trip().id());
  }

  /** 一班车次的终点站名；查不到时为空串。 */
  private String destinationOf(TimetableService.DueTrip due) {
    Optional<TimetableService> service = plugin.getTimetableService();
    if (service.isEmpty()) {
      return "";
    }
    return TaskBoardSource.tripOf(
            plugin,
            service.get(),
            new TaskKey(due.timetable().id(), due.trip().tripCode(), due.serviceDate()),
            0)
        .map(TaskBoardEntries.Trip::destination)
        .orElse("");
  }

  /** 终点站结算后没有接续车次：说明原因；接管的车可以接着开，领任务的车随后交还。 */
  private void tellNoContinuation(
      DriveSession session,
      DriverTask task,
      String trainName,
      boolean keepDriving,
      Optional<TimetableService.DueTrip> taken) {
    Player player = Bukkit.getPlayer(session.playerId());
    if (player == null || !player.isOnline()) {
      return;
    }
    NoContinuation why = whyNoContinuation(trainName, taken);
    traceSession(session, "本趟已结算，没有接续车次: " + why.code());
    debugLog(
        "DRIVE_TERMINAL player="
            + session.playerName()
            + " train="
            + trainName
            + " trip="
            + task.key().tripCode()
            + " next=- reason="
            + why.code()
            + " keepDriving="
            + keepDriving);
    sendWithReason(
        player,
        keepDriving ? "drive.task.settled-no-next-trip" : "drive.task.no-next-trip-line",
        Map.of(),
        why.key(),
        why.values());
  }

  /**
   * 没有接续车次的原因。
   *
   * @param code 写日志用的原因代号
   * @param key 原因的语言键（一段话，嵌进别的提示里）
   * @param values 原因里的占位符
   */
  private record NoContinuation(String code, String key, Map<String, String> values) {}

  /**
   * 这列车为什么没有可接续的下一趟：被别人领走，或时刻表上没有（见 {@link TimetableService#whyNoNextDeparture}）。
   *
   * @param taken 留下一班时查到、但已被别人领走的那一班
   */
  private NoContinuation whyNoContinuation(
      String trainName, Optional<TimetableService.DueTrip> taken) {
    if (taken.isPresent()) {
      return new NoContinuation(
          "TAKEN", "drive.task.no-next-trip.taken", Map.of("trip", taken.get().trip().tripCode()));
    }
    Optional<TimetableService> service = plugin.getTimetableService();
    TimetableService.NoNextTrip why =
        service
            .map(timetables -> timetables.whyNoNextDeparture(trainName))
            .orElse(
                new TimetableService.NoNextTrip(
                    TimetableService.NoNextTripReason.NOT_TIMETABLED, ""));
    return new NoContinuation(
        why.reason().name(),
        "drive.task.no-next-trip." + why.reason().name().toLowerCase(Locale.ROOT).replace('_', '-'),
        Map.of("trip", why.tripCode()));
  }

  /** 带一段原因的提示：原因是另一条语言键渲染出的一段话，嵌在提示的 {@code <reason>} 处。 */
  private void sendWithReason(
      Player player,
      String key,
      Map<String, String> values,
      String reasonKey,
      Map<String, String> reasonValues) {
    LocaleManager locale = plugin.getLocaleManager();
    net.kyori.adventure.text.minimessage.tag.resolver.TagResolver.Builder resolver =
        net.kyori.adventure.text.minimessage.tag.resolver.TagResolver.builder()
            .resolver(
                net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.component(
                    "reason", locale.component(reasonKey, reasonValues)));
    values.forEach(
        (name, value) ->
            resolver.resolver(
                net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed(
                    name, value)));
    player.sendMessage(locale.component(key, resolver.build()));
  }

  /** 驾驶侧的关键判断写进调试日志：不开驾驶诊断也写，便于事后对照驾驶员看到了什么。 */
  private void debugLog(String message) {
    LoggerManager logger = plugin.getLoggerManager();
    if (logger != null) {
      logger.debug(message);
    }
  }

  /** 驾驶员在等接续下一趟，且上一趟已在本次驾驶里结算。 */
  private boolean scoredWindow(UUID playerId) {
    Continuation waiting = continuations.get(playerId);
    return waiting != null && waiting.scored();
  }

  /**
   * 替驾驶员留下这列车按交路接续的下一班：先放掉他原来留着的，再留此刻查到的那一班。
   *
   * @return 留下的那一班；没有下一班或已被别人领走时为空
   */
  private Optional<TimetableService.DueTrip> reserveNextTrip(
      DriveSession session, Player player, String trainName) {
    return reserveNext(session, player, trainName).trip();
  }

  /**
   * 替驾驶员留下一班的结果。
   *
   * @param trip 留下的那一班
   * @param taken 查到了下一班、但已被别人领走或留下时的那一班
   */
  private record Reservation(
      Optional<TimetableService.DueTrip> trip, Optional<TimetableService.DueTrip> taken) {
    static final Reservation NOT_OFFERED = new Reservation(Optional.empty(), Optional.empty());
  }

  /** 同 {@link #reserveNextTrip}，并带回留不下时被别人领走的那一班。 */
  private Reservation reserveNext(DriveSession session, Player player, String trainName) {
    Optional<TimetableService.DueTrip> due =
        plugin.getTimetableService().flatMap(service -> service.nextDepartureOf(trainName));
    Optional<TaskKey> held = tasks.reservationOf(player.getUniqueId());
    if (held.isPresent() && due.isPresent() && held.get().equals(keyOf(due.get()))) {
      return new Reservation(due, Optional.empty());
    }
    tasks.releaseReservation(player.getUniqueId());
    if (due.isPresent()
        && !tasks.reserve(player.getUniqueId(), player.getName(), keyOf(due.get()))) {
      traceSession(session, "接续车次 " + due.get().trip().tripCode() + " 已被别人领走");
      refreshViews();
      return new Reservation(Optional.empty(), due);
    }
    refreshViews();
    return new Reservation(due, Optional.empty());
  }

  /** 等接续期间（列车还绑着刚跑完的那一趟）重新核对留着的班次：接续车次被取消或换车担当时，放掉旧的、改留现在的那一班。 */
  private void refreshReservation(DriveSession session, String trainName, Continuation waiting) {
    Player player = Bukkit.getPlayer(session.playerId());
    Optional<TimetableApi.TrainAssignment> assignment =
        DriverTaskManager.timetables().flatMap(api -> api.getAssignment(trainName));
    if (player == null || assignment.isEmpty() || !sameTrip(waiting.after(), assignment.get())) {
      return;
    }
    reserveNextTrip(session, player, trainName);
  }

  private static boolean sameTrip(TaskKey key, TimetableApi.TrainAssignment assignment) {
    return key.matches(assignment.timetableId(), assignment.tripCode(), assignment.serviceDate());
  }

  private static TaskKey keyOf(TimetableService.DueTrip trip) {
    return new TaskKey(trip.timetable().id(), trip.trip().tripCode(), trip.serviceDate());
  }

  /** 把列车跑的车次从停靠序号 {@code takeoverSequence} 起记成这名驾驶员驾驶中的任务。 */
  private DriverTaskManager.ClaimOutcome adoptTrip(
      DriveSession session, String trainName, TaskKey key, int takeoverSequence, String source) {
    Player player = Bukkit.getPlayer(session.playerId());
    Optional<DriverTaskManager.TaskSpec> spec =
        plugin
            .getTimetableService()
            .flatMap(
                service ->
                    TaskBoardSource.tripSpec(
                        plugin, service, key, takeoverSequence, trainName, source));
    if (player == null || spec.isEmpty()) {
      return DriverTaskManager.ClaimOutcome.UNAVAILABLE;
    }
    return tasks.adopt(
        player,
        spec.get(),
        session.isAto() ? DrivingMode.ATO : DrivingMode.MANUAL,
        Instant.now(),
        Bukkit.getCurrentTick());
  }

  /** 会话结束原因对应的任务终态。 */
  static DriverTask.State taskStateFor(DriveSession.EndReason reason) {
    return switch (reason) {
      case TASK_COMPLETE, SERVICE_END -> DriverTask.State.COMPLETED;
      case WATCHDOG, CAB_CHANGE_TIMEOUT -> DriverTask.State.FAILED;
      case COMMAND, LEFT_SEAT, SEAT_LOST, OFFLINE, GAME_MODE, DEATH -> DriverTask.State.ABANDONED;
      default -> DriverTask.State.INTERRUPTED;
    };
  }

  /** 推进驾驶任务：已领取的车次到站时接管，交还后的救援，拥堵保护。 */
  private void tickTasks(long now) {
    DriveConfig current = config;
    if (tickCounter % TASK_TICKS == 0) {
      refreshViews();
      tickPickups();
      tasks.tickClaims(this::tryStartTask, this::sendTaskHint, Instant.now());
      tasks.tickRescues(now, this::sendTaskChat);
    }
    if (tickCounter % PROTECTION_TICKS == 0 && !driverRegistry.isEmpty()) {
      // 在计算直接阻挡和全网拥堵前统一排除无权起步的驾驶员列车。
      Set<String> drivers = new HashSet<>();
      for (DriverLink link : driverRegistry.links()) {
        DriveSession session = sessionOf(link);
        if (session == null || !blockingExcused(session, link)) {
          drivers.add(link.currentTrainName());
        }
      }
      boolean tripped =
          tasks.tickCongestionProtection(drivers, current.driver().recovery(), Instant.now());
      superviseCongestion(current.driver().recovery());
      if (tripped) {
        int count = handbackAll("congestion-protection", false);
        for (Player online : Bukkit.getOnlinePlayers()) {
          if (online.hasPermission("fetarute.drive.admin")) {
            online.sendMessage(
                plugin
                    .getLocaleManager()
                    .component(
                        "drive.driver.protection.tripped",
                        Map.of(
                            "count",
                            String.valueOf(count),
                            "reason",
                            tasks.congestionProtection().lastReason())));
          }
        }
      }
    }
  }

  /**
   * 管理员救援的结果。
   *
   * @param found 找到了这列车
   * @param moved 送下车的玩家数
   * @param relocated 是否找到了可送达的站台（找不到时只让玩家下车，不传送）
   * @param destroyed 是否销毁了列车
   */
  public record RescueResult(boolean found, int moved, boolean relocated, boolean destroyed) {}

  /**
   * 列车被取消（例如信号楼取消车次）：结束车上的驾驶，驾驶任务记为中断、原因写 {@code taskReason}，告诉驾驶员 {@code noticeKey}；
   * 不另发“调度系统已收回列车”。之后删车时车上已没有驾驶员，不会再走交还。
   *
   * @param trainName 列车名
   * @param taskReason 任务记录里写的原因
   * @param noticeKey 告诉驾驶员的语言键
   * @param values 语言键的占位符
   * @return 结束了几个驾驶
   */
  public int endForCancel(
      String trainName, String taskReason, String noticeKey, Map<String, String> values) {
    if (trainName == null || trainName.isBlank()) {
      return 0;
    }
    int ended = 0;
    for (DriveSession session : new ArrayList<>(active.values())) {
      DriverLink link = session.driverLink();
      boolean onThisTrain =
          session.trainName().equalsIgnoreCase(trainName)
              || (link != null && link.currentTrainName().equalsIgnoreCase(trainName));
      if (!onThisTrain) {
        continue;
      }
      tasks.onSessionEnded(session.playerId(), DriverTask.State.INTERRUPTED, taskReason);
      Player player = Bukkit.getPlayer(session.playerId());
      if (player != null) {
        player.sendMessage(plugin.getLocaleManager().component(noticeKey, values));
      }
      traceSession(session, "列车被取消，结束驾驶");
      endNow(session, DriveSession.EndReason.DISPATCH_ABORT);
      ended++;
    }
    return ended;
  }

  private final TrainingReturn trainingReturn = new TrainingReturn();

  /** 注册到当前驾驶模块生命周期的训练车离座监听器。 */
  public TrainingReturn trainingReturn() {
    return trainingReturn;
  }

  /** 回收训练车只结束同票号的会话。送客前先扣车，传送被拦下或回调改变编组时不得销毁。 训练车没有接班站，也不能把驾驶员上一份运营任务当作返回位置。 */
  public boolean reclaimTutorial(
      TrainProperties train,
      UUID ticket,
      Optional<Location> depot,
      Optional<DriverStationStop> lastStop) {
    Optional<MinecartGroup> held =
        TrainingReturn.hold(train, ticket, plugin.getRuntimeDispatchService());
    if (held.isEmpty()) {
      return false;
    }
    MinecartGroup group = held.get();
    for (DriveSession session : sessions()) {
      if (session.tutorialDrive().filter(ticket::equals).isEmpty()) {
        continue;
      }
      DriverLink link = session.driverLink();
      if (link != null) {
        lastStop = link.lastStop();
      }
      endNow(session, DriveSession.EndReason.HANDBACK);
    }
    if (!TrainingReturn.matches(group, train, ticket)) {
      return false;
    }
    List<Player> riders = trainingRiders(group);
    if (!riders.isEmpty()) {
      Optional<Location> platform = lastStop.flatMap(stop -> tasks.rescueLocation(null, stop));
      Optional<Location> target = TrainingReturn.target(depot, platform, group.getWorld());
      for (Player rider : riders) {
        if (!TrainingReturn.matches(group, train, ticket) || !trainingReturn.move(rider, target)) {
          return false;
        }
      }
    }
    if (!TrainingReturn.matches(group, train, ticket) || !trainingRiders(group).isEmpty()) {
      return false;
    }
    traceTask("回收训练专车 " + train.getTrainName());
    group.destroy();
    return true;
  }

  private static List<Player> trainingRiders(MinecartGroup group) {
    List<Player> riders = new ArrayList<>();
    for (MinecartMember<?> member : group) {
      riders.addAll(member.getEntity().getPlayerPassengers());
    }
    return riders;
  }

  /** 管理员救援一列车：结束车上的驾驶（驾驶任务判未完成），让车上的玩家下车并送到最近停过的车站站台；{@code destroy} 时随后销毁列车， 交路换车机制会补车。 */
  public RescueResult rescueTrain(String trainName, boolean destroy) {
    Optional<MinecartGroup> groupOpt = SeatLocator.findGroup(trainName);
    if (groupOpt.isEmpty()) {
      return new RescueResult(false, 0, false, false);
    }
    MinecartGroup group = groupOpt.get();
    String name = group.getProperties().getTrainName();
    UUID driverId = null;
    DriverStationStop lastStop = null;
    for (DriveSession session : new ArrayList<>(active.values())) {
      DriverLink link = session.driverLink();
      boolean onThisTrain =
          session.trainName().equalsIgnoreCase(name)
              || (link != null && link.currentTrainName().equalsIgnoreCase(name));
      if (!onThisTrain) {
        continue;
      }
      driverId = session.playerId();
      if (link != null) {
        lastStop = link.lastStop().orElse(null);
        tasks
            .activeTaskOf(driverId)
            .filter(task -> task.state() == DriverTask.State.DRIVING)
            .ifPresent(task -> tasks.fail(session.playerId(), "rescue"));
      }
      traceSession(session, "管理员救援，结束驾驶");
      endNow(session, DriveSession.EndReason.ADMIN);
    }
    Optional<Location> target = tasks.rescueLocation(driverId, lastStop);
    int moved = 0;
    for (Player rider : Bukkit.getOnlinePlayers()) {
      boolean aboard =
          SeatLocator.locate(rider).filter(seat -> seat.trainName().equals(name)).isPresent();
      if (!aboard) {
        continue;
      }
      if (target.isPresent() ? sendToPlatform(rider, target.get()) : rider.leaveVehicle()) {
        moved++;
      }
    }
    plugin
        .getLogger()
        .warning("管理员救援列车 " + name + "：送下车 " + moved + " 名玩家" + (destroy ? "，并销毁列车" : ""));
    if (destroy) {
      group.destroy();
    }
    return new RescueResult(true, moved, target.isPresent(), destroy);
  }

  /** 驾驶员列车挡住后车：超过告警线提醒驾驶员（聊天栏一次，动作栏持续显示被挡秒数），超过强制线且列车停着、不在表定停站时转 ATO。 在行进中到达强制线的，等停下再转。 */
  private void superviseCongestion(DriverRecovery recovery) {
    for (DriveSession session : new ArrayList<>(active.values())) {
      DriverLink link = session.driverLink();
      if (link == null) {
        continue;
      }
      DriverCongestion.Stage stage =
          link.updateBlocking(tasks.blockedBehindSeconds(link.currentTrainName()), recovery);
      Player player = Bukkit.getPlayer(session.playerId());
      switch (stage) {
        case WARN -> {
          traceSession(session, "后车被挡 " + link.warnedBlockingSeconds() + " 秒，提醒驾驶员");
          if (player != null) {
            player.sendMessage(
                plugin
                    .getLocaleManager()
                    .component(
                        "drive.driver.congestion.warn",
                        Map.of("seconds", String.valueOf(link.warnedBlockingSeconds()))));
            sounds.play(player, DriveCue.ATP_BRAKE);
          }
        }
        case ATO -> {
          Optional<MinecartGroup> group = findSessionGroup(session);
          if (session.isAto()
              || blockingExcused(session, link)
              || !session.isStopped()
              || group.isEmpty()) {
            link.deferCongestionStage();
            continue;
          }
          if (session.tutorialDrive().isPresent()) {
            handback(session, DriveSession.EndReason.HANDBACK);
            continue;
          }
          switchToAto(session, group.get(), "congestion");
          tasks.activeTaskOf(session.playerId()).ifPresent(task -> task.setMode(DrivingMode.ATO));
          if (player != null) {
            player.sendMessage(plugin.getLocaleManager().component("drive.driver.congestion.ato"));
          }
        }
        default -> {}
      }
    }
  }

  /**
   * 已领取的车次停在接班站：提示玩家坐进车头驾驶室，坐好后由玩家确认（{@code /fta drive on}）才接班。
   *
   * <p>坐下不立即接班：往驾驶室走的途中坐过的座位，或前半列车里的客室座位，都会被当成驾驶室，接班后快捷栏就换成了手柄。
   *
   * @return 已在驾驶这列车时为 {@code null}，否则是给玩家的提示语言键
   */
  private String tryStartTask(Player player, DriverTask task) {
    DriveSession existing = active.get(player.getUniqueId());
    if (existing != null) {
      return existing.trainName().equalsIgnoreCase(task.trainName()) ? null : "drive.task.busy";
    }
    SeatBinding seat = SeatLocator.locate(player).orElse(null);
    Optional<MinecartGroup> group =
        seat == null ? Optional.empty() : SeatLocator.findGroup(seat.trainName());
    CabSeats.Departure expected =
        pickups
            .ofPlayer(player.getUniqueId())
            .filter(
                pickup ->
                    pickup.stage() == DriverPickups.Stage.WAITING
                        && pickup.key().equals(task.key()))
            .map(DriverPickups.Pickup::departure)
            .orElse(CabSeats.Departure.HEAD);
    DriverTaskManager.SeatCheck check =
        DriverTaskManager.checkSeat(
            group.isPresent() ? seat : null,
            task.trainName(),
            group
                .map(found -> SeatLocator.cabSeats(found, config.driver().cabSeatNames()))
                .map(seats -> seats.endOf(seat))
                .orElse(CabSeats.End.NONE),
            expected);
    if (check != DriverTaskManager.SeatCheck.CONFIRM) {
      seatPrompts.remove(player.getUniqueId());
      if (check != DriverTaskManager.SeatCheck.WRONG_SEAT) {
        return "drive.task.arrived";
      }
      return switch (expected) {
        case TAIL -> "drive.task.go-to-rear-cab";
        case EITHER -> "drive.task.go-to-end-cab";
        case HEAD -> "drive.task.go-to-cab";
      };
    }
    if (!seat.equals(seatPrompts.put(player.getUniqueId(), seat))) {
      player.sendMessage(
          plugin
              .getLocaleManager()
              .component(
                  "drive.task.confirm-seat-chat",
                  Map.of(
                      "train",
                      seat.trainName(),
                      "car",
                      String.valueOf(seat.memberIndex() + 1),
                      "cars",
                      String.valueOf(group.get().size()))));
    }
    return "drive.task.confirm-seat";
  }

  // ---- 始发站与车库接班 ----

  /** 有没有可能要等驾驶员或车掌接车：没有驾驶任务、也没有等着上岗的车掌任务时派车侧不必逐张票去查车次。 */
  public boolean hasDriverPickupInterest() {
    return tasks.hasActiveTasks()
        || !pickups.isEmpty()
        || (guards != null && guards.hasPickupInterest());
  }

  /**
   * 派车侧问：终点站待命车 {@code trainName} 能不能派去跑 {@code trip}。
   *
   * <p>这一班有人领、要在始发站接班时，先留着这列车，通知驾驶员上车坐进驾驶室并确认座位；驾驶员接班后放行，发车由驾驶员完成。 等到时限照常派车。
   *
   * @param trip 票据要开的车次；不是表定车次时为 {@code null}
   */
  public boolean allowLayoverDispatch(TimetableService.DueTrip trip, String trainName) {
    // 驾驶员与车掌各自判定、各自开始扣车，两人都放行才派车。
    boolean driver = driverAllowsLayoverDispatch(trip, trainName);
    boolean guard =
        guards == null
            || guards.allowLayoverDispatch(
                trip == null
                    ? null
                    : new TaskKey(
                        trip.timetable().id(), trip.trip().tripCode(), trip.serviceDate()),
                trainName,
                trip == null ? null : trip.departure());
    return driver && guard;
  }

  private boolean driverAllowsLayoverDispatch(TimetableService.DueTrip trip, String trainName) {
    Instant now = Instant.now();
    Optional<DriverTask> task =
        trip == null
            ? Optional.empty()
            : tasks.taskForTrip(trip.timetable().id(), trip.trip().tripCode(), trip.serviceDate());
    UUID claimant = task.map(DriverTask::playerId).orElse(null);
    DriverPickups.Verdict verdict =
        pickups.layover(
            task.map(DriverTask::key).orElse(null),
            claimant,
            trainName,
            claimant != null && drivingTrain(claimant, trainName),
            now);
    if (verdict != DriverPickups.Verdict.START) {
      return verdict == DriverPickups.Verdict.DISPATCH;
    }
    DriverTask claimed = task.orElseThrow();
    DriveConfig current = config;
    // 驾驶员不在线就不等：留着车只会让这一班白白晚点。
    if (claimed.state() != DriverTask.State.CLAIMED
        || claimed.takeoverStopSequence() != 0
        || !pickupOpen(current)
        || !online(claimed.playerId())) {
      return true;
    }
    startPickup(
        claimed,
        DriverPickups.Kind.TERMINAL,
        trainName,
        claimed.stationName(),
        pickupDeadline(now, trip.departure()));
    return false;
  }

  /**
   * 派车侧问：车库刚出车的 {@code trainName}（担当 {@code trip}，或为它出库）要不要先扣在车库股道上等驾驶员。
   *
   * <p>只对领取后选了“从车库接车”的任务生效；扣住后由驾驶员上车或等到时限放行。
   *
   * @param trip 这列车要开的车次；不是表定车次时为 {@code null}
   */
  public boolean holdDepotSpawn(TimetableService.DueTrip trip, String trainName) {
    DriveConfig current = config;
    if (trip == null || trainName == null || !pickupOpen(current)) {
      return false;
    }
    Optional<DriverTask> task =
        tasks
            .taskForTrip(trip.timetable().id(), trip.trip().tripCode(), trip.serviceDate())
            .filter(t -> t.state() == DriverTask.State.CLAIMED && t.depotPickup())
            .filter(t -> online(t.playerId()));
    if (task.isEmpty()) {
      return false;
    }
    switch (pickups.depot(task.get().playerId(), task.get().key(), trainName)) {
      case SKIP -> {
        return false;
      }
      case KEEP -> {
        return true;
      }
      case START -> {
        // 同一班又出了一次车（上次出车在提交前回滚了）：放开旧车的门控，改等这一列。
        pickups
            .ofPlayer(task.get().playerId())
            .filter(previous -> previous.key().equals(task.get().key()))
            .ifPresent(
                stale -> {
                  pickups.remove(stale.playerId());
                  releasePickup(stale);
                });
      }
    }
    startPickup(
        task.get(),
        DriverPickups.Kind.DEPOT,
        trainName,
        depotOriginOf(task.get()).orElse("-"),
        Instant.now().plusSeconds(current.driver().pickupWaitSeconds()));
    return true;
  }

  private boolean pickupOpen(DriveConfig current) {
    return current.enabled() && current.driver().enabled() && packetsReady;
  }

  /** 接车时限：等 {@code pickup-wait-seconds}，且不晚于票据作废之前（见 {@link DriverPickups#deadline}）。 */
  private Instant pickupDeadline(Instant from, Instant plannedDeparture) {
    return DriverPickups.deadline(
        from,
        config.driver().pickupWaitSeconds(),
        plannedDeparture,
        plugin
            .getTimetableService()
            .map(service -> service.settings().assignTolerance())
            .orElse(null),
        PICKUP_TOLERANCE_MARGIN_SECONDS);
  }

  private static boolean online(UUID playerId) {
    Player player = Bukkit.getPlayer(playerId);
    return player != null && player.isOnline();
  }

  /** 这名驾驶员此刻是否正在驾驶这列车。 */
  private boolean drivingTrain(UUID playerId, String trainName) {
    DriveSession session = active.get(playerId);
    return session != null
        && session.driverLink() != null
        && trainName != null
        && session.trainName().equalsIgnoreCase(trainName);
  }

  private void startPickup(
      DriverTask task,
      DriverPickups.Kind kind,
      String trainName,
      String location,
      Instant deadline) {
    Optional<MinecartGroup> group = SeatLocator.findGroup(trainName);
    // 终点站待命车：尽头式站台能提前知道下一趟由哪一端驾驶，直接告诉驾驶员坐哪一节。
    CabSeats.Departure departure =
        kind == DriverPickups.Kind.TERMINAL
            ? group.map(found -> TerminalCabEnd.of(plugin, found)).orElse(CabSeats.Departure.EITHER)
            : DriverPickups.defaultDeparture(kind);
    DriverPickups.Pickup pickup =
        pickups.start(task.playerId(), task.key(), kind, trainName, location, deadline, departure);
    task.setTrainName(trainName);
    announcePickup(task, pickup, DriverPickupEvent.Stage.WAITING);
    traceTask(
        "等驾驶员接车 "
            + task.playerName()
            + " "
            + task.key().tripCode()
            + " "
            + kind
            + " 列车 "
            + trainName
            + " @"
            + location
            + " 发车端 "
            + departure);
    Player player = Bukkit.getPlayer(task.playerId());
    if (player == null || !player.isOnline()) {
      return;
    }
    sendPickupNotice(player, task, pickup, group);
    if (config.driver().pickupTeleport()) {
      player.sendMessage(plugin.getLocaleManager().component("drive.task.pickup.goto-button"));
    }
  }

  /** 接车通知：车库出车坐车头；终点站待命车已知发车端时写明坐第几节，方向未定时两端都可以并告知换端约需多久。 */
  private void sendPickupNotice(
      Player player, DriverTask task, DriverPickups.Pickup pickup, Optional<MinecartGroup> group) {
    CabSeats.Departure departure = pickup.departure();
    int cars = group.map(MinecartGroup::size).orElse(1);
    player.sendMessage(
        plugin
            .getLocaleManager()
            .component(
                pickup.kind() == DriverPickups.Kind.DEPOT
                    ? "drive.task.pickup.depot"
                    : departure == CabSeats.Departure.EITHER
                        ? "drive.task.pickup.terminal"
                        : "drive.task.pickup.terminal-cab",
                Map.of(
                    "trip",
                    task.key().tripCode(),
                    "train",
                    pickup.trainName(),
                    "location",
                    pickup.location(),
                    "seconds",
                    String.valueOf(pickup.secondsLeft(Instant.now())),
                    "car",
                    String.valueOf(departure == CabSeats.Departure.TAIL ? cars : 1),
                    "cars",
                    String.valueOf(cars),
                    "reserve",
                    String.valueOf(
                        config
                            .driver()
                            .cabChange()
                            .reserveSeconds(
                                group.map(StopAlignment::bodyLengthBlocks).orElse(0.0))))));
  }

  /** 推进接车：提示驾驶员上车、到时限放行、任务结束时清掉；坐进终点站待命车也可以提前开始接车。 */
  private void tickPickups() {
    DriveConfig current = config;
    if (!pickupOpen(current)) {
      for (DriverPickups.Pickup pickup : pickups.all()) {
        pickups.remove(pickup.playerId());
        releasePickup(pickup);
      }
      return;
    }
    Instant now = Instant.now();
    startEarlyPickups(now, current);
    if (pickups.isEmpty()) {
      return;
    }
    for (DriverPickups.Pickup expired : pickups.expire(now)) {
      onPickupExpired(expired);
    }
    for (DriverPickups.Pickup pickup : pickups.all()) {
      Optional<DriverTask> task =
          tasks.activeTaskOf(pickup.playerId()).filter(active -> active.key().equals(pickup.key()));
      if (task.isEmpty()) {
        // 任务已结束（放弃、作废、收回）：放开还扣着的车。
        pickups.remove(pickup.playerId());
        releasePickup(pickup);
        continue;
      }
      if (pickup.stage() == DriverPickups.Stage.BOARDED) {
        // 驾驶员在车上；派车改名后（或已离开驾驶）这条记录就用完了。
        if (!drivingTrain(pickup.playerId(), pickup.trainName())) {
          pickups.remove(pickup.playerId());
        }
        continue;
      }
      if (pickup.stage() != DriverPickups.Stage.WAITING) {
        continue;
      }
      Player player = Bukkit.getPlayer(pickup.playerId());
      if (player == null || !player.isOnline()) {
        continue;
      }
      if (pickup.kind() == DriverPickups.Kind.TERMINAL && pickup.departureCheckDue(now)) {
        // 待命初期列车可能还在居中对位（往回挪时被调头）：发车端每隔几秒重新判定，变了就重发一次通知。
        // 一时查不到（线路图重建中）不覆盖已有的判定，免得通知来回刷。
        Optional<MinecartGroup> group = SeatLocator.findGroup(pickup.trainName());
        CabSeats.Departure latest =
            group.map(found -> TerminalCabEnd.of(plugin, found)).orElse(CabSeats.Departure.EITHER);
        if (latest != CabSeats.Departure.EITHER && pickup.updateDeparture(latest)) {
          traceTask("接车发车端改为 " + pickup.departure() + " 列车 " + pickup.trainName());
          sendPickupNotice(player, task.get(), pickup, group);
        }
      }
      String hint = tryStartTask(player, task.get());
      if (hint == null) {
        continue;
      }
      sendTaskHint(
          player,
          "drive.task.arrived".equals(hint) ? "drive.task.pickup.waiting" : hint,
          Map.of(
              "trip",
              pickup.key().tripCode(),
              "train",
              pickup.trainName(),
              "location",
              pickup.location(),
              "station",
              task.get().stationName(),
              "seconds",
              String.valueOf(pickup.secondsLeft(now))));
    }
  }

  /** 坐进终点站待命车、它的下一班正是自己领的那一班：不必等派车，提前开始接车。 */
  private void startEarlyPickups(Instant now, DriveConfig current) {
    Optional<TimetableService> timetables = plugin.getTimetableService();
    Optional<LayoverRegistry> layovers = plugin.getLayoverRegistry();
    if (timetables.isEmpty() || layovers.isEmpty()) {
      return;
    }
    // 每列待命车的下一趟（交路绑定），一次维护里每列车只查一次。
    Map<String, Optional<TimetableService.DueTrip>> nextByTrain = new HashMap<>();
    Function<String, Optional<TimetableService.DueTrip>> nextOf =
        name -> nextByTrain.computeIfAbsent(name, timetables.get()::nextDepartureOf);
    releaseReassignedPickups(nextOf);
    long advance = current.driver().pickupAdvanceSeconds();
    for (DriverTask task : tasks.activeTasks()) {
      if (task.state() != DriverTask.State.CLAIMED
          || task.takeoverStopSequence() != 0
          || pickups.ofPlayer(task.playerId()).isPresent()) {
        continue;
      }
      Player player = Bukkit.getPlayer(task.playerId());
      if (player == null || !player.isOnline()) {
        continue;
      }
      // 驾驶员自己坐进了担当这一班的待命车：不论离发车多久，都提前开始接车。
      String train =
          SeatLocator.locate(player)
              .map(SeatBinding::trainName)
              .filter(name -> layovers.get().get(name).isPresent())
              .filter(name -> pickups.ofTrain(name).isEmpty())
              .filter(name -> nextIs(nextOf.apply(name), task))
              .orElse(null);
      boolean announced = false;
      if (train == null
          && advance > 0
          && !task.plannedDeparture().isAfter(now.plusSeconds(advance))) {
        // 发车前的提前量内：按交路认出担当这一班的待命车，通知驾驶员并留车。
        for (LayoverRegistry.LayoverCandidate candidate : layovers.get().snapshot()) {
          String name = candidate.trainName();
          if (pickups.ofTrain(name).isEmpty() && nextIs(nextOf.apply(name), task)) {
            train = name;
            announced = true;
            break;
          }
        }
      }
      if (train == null) {
        continue;
      }
      Instant from = task.plannedDeparture().isAfter(now) ? task.plannedDeparture() : now;
      traceTask(
          (announced ? "提前分配接车 " : "驾驶员已坐进待命车，提前接车 ")
              + task.playerName()
              + " "
              + task.key().tripCode()
              + " 列车 "
              + train);
      startPickup(
          task,
          DriverPickups.Kind.TERMINAL,
          train,
          task.stationName(),
          pickupDeadline(from, task.plannedDeparture()));
    }
  }

  /** 这列车的下一趟（交路绑定）是不是这一班。 */
  private static boolean nextIs(Optional<TimetableService.DueTrip> next, DriverTask task) {
    return next.filter(
            due ->
                task.key().matches(due.timetable().id(), due.trip().tripCode(), due.serviceDate()))
        .isPresent();
  }

  /**
   * 交路改派（换车、退役）后，提前留着的待命车已经不跑这一班了：放掉它，下一次维护再按交路找新的担当列车。
   * 只处理还在等驾驶员的终点站接车；下一趟暂时查不到时不动（等着派车的车次可能已过发车时刻）。
   */
  private void releaseReassignedPickups(
      Function<String, Optional<TimetableService.DueTrip>> nextOf) {
    for (DriverPickups.Pickup pickup : pickups.all()) {
      if (pickup.kind() != DriverPickups.Kind.TERMINAL
          || pickup.stage() != DriverPickups.Stage.WAITING) {
        continue;
      }
      Optional<TimetableService.DueTrip> next = nextOf.apply(pickup.trainName());
      boolean reassigned =
          next.isPresent()
              && !pickup
                  .key()
                  .matches(
                      next.get().timetable().id(),
                      next.get().trip().tripCode(),
                      next.get().serviceDate());
      if (!reassigned) {
        continue;
      }
      pickups.remove(pickup.playerId());
      traceTask(
          "交路改派，放掉留给驾驶员的待命车 "
              + pickup.trainName()
              + " 车次 "
              + pickup.key().tripCode()
              + " 改为 "
              + next.get().trip().tripCode());
      Player player = Bukkit.getPlayer(pickup.playerId());
      if (player != null && player.isOnline()) {
        player.sendMessage(
            plugin
                .getLocaleManager()
                .component(
                    "drive.task.pickup.reassigned",
                    Map.of("trip", pickup.key().tripCode(), "train", pickup.trainName())));
      }
    }
  }

  /** 接车等到时限：终点站待命车照常派车、任务作废；车库出车放开门控，车次仍可在接班站接班。 */
  private void onPickupExpired(DriverPickups.Pickup pickup) {
    Optional<DriverTask> task =
        tasks.activeTaskOf(pickup.playerId()).filter(active -> active.key().equals(pickup.key()));
    task.ifPresent(active -> announcePickup(active, pickup, DriverPickupEvent.Stage.EXPIRED));
    traceTask(
        "接车等到时限 " + pickup.key().tripCode() + " " + pickup.kind() + " 列车 " + pickup.trainName());
    Player player = Bukkit.getPlayer(pickup.playerId());
    if (pickup.kind() == DriverPickups.Kind.DEPOT) {
      releasePickup(pickup);
      // 出库走行接的是终点站发出的首班：改为在终点站接车。
      if (task.filter(active -> active.takeoverStopSequence() == 0).isPresent()) {
        pickups.remove(pickup.playerId());
      }
      if (player != null && player.isOnline()) {
        player.sendMessage(
            plugin
                .getLocaleManager()
                .component(
                    "drive.task.pickup.depot-expired",
                    Map.of("station", task.map(DriverTask::stationName).orElse("-"))));
      }
      return;
    }
    tasks.expireClaim(pickup.playerId(), "pickup-timeout");
    if (player != null && player.isOnline()) {
      player.sendMessage(
          plugin
              .getLocaleManager()
              .component(
                  "drive.task.pickup.terminal-expired", Map.of("trip", pickup.key().tripCode())));
    }
  }

  /**
   * 放开车库出车扣着的车：撤掉发车门控，强制刷新一次信号让自动运行把车开走。
   *
   * <p>等驾驶员期间这列车按驾驶员控制处理、调度没给它下发过发车，信号不变就不会再要求发车，所以要强制刷新。 调用前须先把接车记录移除或标为过时，否则它仍算在等驾驶员。
   */
  private void releasePickup(DriverPickups.Pickup pickup) {
    if (pickup.kind() != DriverPickups.Kind.DEPOT
        || pickup.stage() == DriverPickups.Stage.BOARDED) {
      return;
    }
    plugin
        .getRuntimeDispatchService()
        .ifPresent(
            dispatch -> {
              dispatch.releaseDepartureGate(
                  pickup.trainName(), SimpleTicketAssigner.DRIVER_PICKUP_GATE);
              SeatLocator.findGroup(pickup.trainName()).ifPresent(dispatch::refreshSignal);
            });
  }

  /** 驾驶员上了留给他的车：车库出车立即放开门控，由调度按信号给出行车许可。 */
  private void onPickupBoarded(DriveSession session, String trainName) {
    pickups
        .board(session.playerId(), trainName)
        .ifPresent(
            pickup -> {
              traceSession(session, "接车上车 " + pickup.kind() + " " + pickup.location());
              tasks
                  .activeTaskOf(session.playerId())
                  .ifPresent(task -> announcePickup(task, pickup, DriverPickupEvent.Stage.BOARDED));
              if (pickup.kind() != DriverPickups.Kind.DEPOT) {
                return;
              }
              plugin
                  .getRuntimeDispatchService()
                  .ifPresent(
                      dispatch ->
                          dispatch.releaseDepartureGate(
                              trainName, SimpleTicketAssigner.DRIVER_PICKUP_GATE));
              boolean viaTerminal =
                  tasks
                      .activeTaskOf(session.playerId())
                      .filter(task -> task.takeoverStopSequence() == 0)
                      .isPresent();
              if (!viaTerminal) {
                pickups.remove(session.playerId());
              }
            });
  }

  /** 这一车次的列车从哪个车库出车；不从车库出车时为空。 */
  private Optional<String> depotOriginOf(DriverTask task) {
    return plugin
        .getTimetableService()
        .flatMap(service -> service.depotOriginOf(task.key().timetableId(), task.key().tripCode()));
  }

  /**
   * 领取后改为从车库接车，或取消。只对从车库出车的车次有效。
   *
   * @return 是否有可切换的任务
   */
  public boolean togglePickup(Player player) {
    Optional<DriverTask> task = tasks.activeTaskOf(player.getUniqueId());
    if (task.isEmpty()) {
      return false;
    }
    if (task.get().state() != DriverTask.State.CLAIMED) {
      player.sendMessage(plugin.getLocaleManager().component("drive.task.pickup.started"));
      return true;
    }
    Optional<String> depot = depotOriginOf(task.get());
    if (depot.isEmpty()) {
      player.sendMessage(plugin.getLocaleManager().component("drive.task.pickup.not-depot"));
      return true;
    }
    boolean on = !task.get().depotPickup();
    task.get().setDepotPickup(on);
    player.sendMessage(
        plugin
            .getLocaleManager()
            .component(
                on ? "drive.task.pickup.depot-on" : "drive.task.pickup.depot-off",
                Map.of("depot", depot.get(), "station", task.get().stationName())));
    return true;
  }

  /**
   * 前往接车：传送到要接的那列车的车头驾驶室旁边（不塞进座位）。只能去留给自己、还在等的那列车。
   *
   * @return 给玩家的提示语言键
   */
  public String gotoPickup(Player player) {
    if (!config.driver().pickupTeleport()) {
      return "drive.task.goto.disabled";
    }
    if (active.containsKey(player.getUniqueId())) {
      return "drive.task.goto.driving";
    }
    Optional<DriverPickups.Pickup> pickup =
        pickups
            .ofPlayer(player.getUniqueId())
            .filter(waiting -> waiting.stage() == DriverPickups.Stage.WAITING);
    if (pickup.isPresent()) {
      // 送到要坐的那一端：尽头式终点站是车尾端，其余是车头端。
      return teleportBesideCab(player, pickup.get().trainName(), pickup.get().departure());
    }
    // 驾驶证路考与练习在中途站接班：列车已停在接班站时送到车头驾驶室旁，否则送到接班站台等车。
    // 只给这两种：普通车次的任务能用站码领远处车站，开放了就成了全图快速传送。
    Optional<DriverTask> claimed =
        tasks
            .taskOf(player.getUniqueId())
            .filter(task -> task.state() == DriverTask.State.CLAIMED)
            .filter(
                task ->
                    DriverTask.SOURCE_EXAM.equals(task.source())
                        || DriverTask.SOURCE_TRAINING.equals(task.source()));
    if (claimed.isEmpty()) {
      return "drive.task.goto.none";
    }
    DriverTask task = claimed.get();
    if (tasks.dwellingAtBoard(task)) {
      String key = teleportBesideCab(player, task.trainName(), CabSeats.Departure.HEAD);
      if (key.equals("drive.task.goto.teleported")) {
        return key;
      }
    }
    // 已加载的区块也可能同步完成。先返回等待提示，回调时只认原任务与当前在线会话。
    UUID playerId = player.getUniqueId();
    Entity initialVehicle = player.getVehicle();
    Bukkit.getScheduler()
        .runTask(
            plugin,
            () ->
                tasks.boardPlatformLocation(
                    task,
                    spot -> {
                      Player online = Bukkit.getPlayer(playerId);
                      if (online != player
                          || !player.isOnline()
                          || player.getVehicle() != initialVehicle
                          || active.containsKey(playerId)
                          || tasks.taskOf(playerId).orElse(null) != task
                          || task.state() != DriverTask.State.CLAIMED) {
                        return;
                      }
                      boolean moved = spot.isPresent() && sendToPlatform(online, spot.get());
                      if (moved) {
                        traceTask("前往接班站 " + online.getName() + " -> " + task.stationName());
                      }
                      online.sendMessage(
                          plugin
                              .getLocaleManager()
                              .component(
                                  moved
                                      ? "drive.task.goto.station"
                                      : "drive.task.goto.station-missing"));
                    }));
    return "drive.task.goto.station-pending";
  }

  /** 岗位传送统一复核落脚处，并让 TrainCarts 下一拍的离座修正使用同一位置。传送取消时不主动拆座。 */
  public boolean sendToPlatform(Player player, Location target) {
    return PickupSpot.safe(target) && trainingReturn.move(player, Optional.of(target));
  }

  /** 送到列车车头（或车尾）驾驶室旁一处站得住的地方，不直接塞进座位。 */
  private String teleportBesideCab(Player player, String trainName, CabSeats.Departure departure) {
    Optional<MinecartGroup> group = SeatLocator.findGroup(trainName);
    MinecartMember<?> cab =
        group
            .map(found -> departure == CabSeats.Departure.TAIL ? found.tail() : found.head())
            .orElse(null);
    if (cab == null || cab.getEntity() == null) {
      return "drive.task.goto.train-missing";
    }
    org.bukkit.Location at = cab.getEntity().getLocation();
    org.bukkit.World world = at.getWorld();
    if (world == null) {
      return "drive.task.goto.train-missing";
    }
    Optional<Vector> spot =
        PickupSpot.find(
            at.toVector(), StopAlignment.travel(group.get()), PickupSpot.standable(world));
    if (spot.isEmpty()) {
      return "drive.task.goto.no-spot";
    }
    org.bukkit.Location target =
        new org.bukkit.Location(world, spot.get().getX(), spot.get().getY(), spot.get().getZ());
    Vector facing = at.toVector().subtract(spot.get());
    if (facing.lengthSquared() > 1.0e-6) {
      target.setDirection(facing);
    }
    if (!sendToPlatform(player, target)) {
      return "drive.task.goto.no-spot";
    }
    traceTask("前往接车 " + player.getName() + " -> " + trainName);
    return "drive.task.goto.teleported";
  }

  /** 调度给列车改了名（终点站复用接下一班）：会话与任务跟着新车名走。 */
  private void followRename(DriveSession session, MinecartGroup group) {
    String current = group.getProperties().getTrainName();
    if (current == null || current.isBlank() || current.equals(session.trainName())) {
      return;
    }
    traceSession(session, "列车改名 " + session.trainName() + " -> " + current);
    session.followRename(current);
    tasks.activeTaskOf(session.playerId()).ifPresent(task -> task.setTrainName(current));
  }

  // ---- 折返换端 ----

  /**
   * 折返换端：发车方向与驾驶员所坐的一端相反时，提示驾驶员自己走到另一端的驾驶室，计时，到时交还自动运行（判定见 {@link CabChange}）。
   *
   * <p>换端计时期间列车由驾驶员链路控制（调度层的发车路径都只向驾驶员发指令，不替它起步），会话把手柄按自动制动处理、封锁牵引，所以列车停着不动。
   *
   * @param seat 驾驶员此刻在这列车上的座位；离座时为 {@code null}
   * @return 会话是否已经结束
   */
  private boolean tickCabChange(
      DriveSession session,
      MinecartGroup group,
      Player player,
      SeatBinding seat,
      DriveConfig current) {
    DriverLink link = session.driverLink();
    boolean ato = session.isAto();
    if (ato && link.turnbackPending()) {
      // ATO 下从终点站待命起扣着列车：派车放行时只调头、不发车，等驾驶员坐进发车端再交回自动运行。
      link.setCabHold(true);
    }
    boolean ended = advanceCabChange(session, group, player, seat, current);
    // 扣车只从转入待命开始；已在扣的，待命已放行且换端完成（或不必换）时解除，请调度层马上按自动运行发车。
    if (!ended
        && ato
        && link.cabHold()
        && !keepCabHold(link.turnbackPending(), session.cabChange().stage())) {
      link.setCabHold(false);
      traceSession(session, "换端扣车解除，交回 ATO 发车");
      refreshSignalLater(group);
    }
    return ended;
  }

  /** ATO 换端扣车这一拍之后是否还要扣着：还在待命（派车没放行），或换端还没完成。 */
  static boolean keepCabHold(boolean turnbackPending, CabChange.Stage stage) {
    return turnbackPending || stage != CabChange.Stage.IDLE;
  }

  /** 结算后原地等开出下一趟时允许的挪动（格）：超过就算已经开走。 */
  private static final double TERMINAL_STILL_BLOCKS = 2.0;

  /**
   * 列车停在终点站、结算后（或停在终点站接管）原地等开出下一趟，派车还没放行：放行那一拍要按发车方向调头，ATO 从此扣车等换端。
   *
   * @param waitingForNextTrip 驾驶员在等接续下一趟
   * @param movedBlocks 结算（或接管）后列车挪动的距离（格）
   * @param released 已收到放行的行车许可
   */
  static boolean awaitingTurnback(
      boolean waitingForNextTrip, boolean stopped, double movedBlocks, boolean released) {
    return waitingForNextTrip && stopped && movedBlocks < TERMINAL_STILL_BLOCKS && !released;
  }

  /**
   * 结算（或接管）之后才收到的放行许可才算放行。
   *
   * @param released 手上的许可是放行（不是停车）
   * @param directiveTick 收到那条许可的 tick
   * @param sinceTick 结算（或接管）的 tick
   */
  static boolean releasedSince(boolean released, long directiveTick, long sinceTick) {
    return released && directiveTick >= sinceTick;
  }

  /** 已收到放行的行车许可（不是停车）。ATO 只在扣车期间按驾驶员控制收许可，其余时候手上的许可是转 ATO 前留下的，不算。 */
  private static boolean releasedToDriver(DriveSession session, DriverLink link) {
    return (!session.isAto() || link.cabHold())
        && link.directive() != null
        && !link.directive().isStop();
  }

  /**
   * 推进一拍折返换端判定并处理它的事件。ATO 下只在扣车期间判定（终点站结算后原地等下一趟到放行、换端进行中），其余时候 ATO 自己发车，不必换端。
   *
   * @return 会话是否已经结束
   */
  private boolean advanceCabChange(
      DriveSession session,
      MinecartGroup group,
      Player player,
      SeatBinding seat,
      DriveConfig current) {
    DriverLink link = session.driverLink();
    CabChange change = session.cabChange();
    boolean applicable =
        (!session.isAto() || link.cabHold()) && group.size() >= 2 && session.isStopped();
    boolean released = releasedToDriver(session, link);
    // 终点站开门后就能去换端，不必等关门转入待命；车门可以开着，到另一端再关。
    // 还在开着一趟任务时先等终点站结算（开门后），结算后才提示换端，免得刚告知换端就因没有下一趟而结束驾驶。
    boolean drivingTask =
        tasks
            .activeTaskOf(session.playerId())
            .filter(task -> task.state() == DriverTask.State.DRIVING)
            .isPresent();
    boolean preRelease =
        CabChange.preRelease(
            link.turnbackPending(), released, link.atTerminalStop() && !drivingTask);
    boolean walkAllowed =
        walkAllowed(
            drivingTask, continuations.containsKey(session.playerId()), link.turnbackPending());
    NodeId stationNode = link.terminalStopNow().map(DriverStationStop::node).orElse(null);
    CabSeats.Departure predicted =
        applicable
            ? change.prediction(
                preRelease,
                link.atLayover(),
                () ->
                    TerminalCabEnd.of(
                        plugin, group, stationNode != null ? stationNode : currentNodeOf(group)))
            : CabSeats.Departure.EITHER;
    // 座位在哪一端只在可能要换端时才读（要逐个看座位附件的名字）：尽头式待命、换端途中、停着拿到行车许可时。
    boolean seatMatters =
        applicable
            && (preRelease
                ? predicted == CabSeats.Departure.TAIL || walkAllowed
                : change.stage() != CabChange.Stage.IDLE || released);
    CabSeats.End end = CabSeats.End.NONE;
    long nowTick = Bukkit.getCurrentTick();
    if (seatMatters) {
      CabSeats seats = cabSeatsOf(session, group, current, nowTick);
      end = seats.endOf(seat);
      end = gateUnconfirmedSeat(session, group, player, seat, seats, end, preRelease);
    } else {
      session.setPendingCabSeat(null);
    }
    long reserve = 0L;
    Instant planned = null;
    if (seatMatters) {
      reserve = current.driver().cabChange().reserveSeconds(StopAlignment.bodyLengthBlocks(group));
      // 计划发车只在换端开始那一拍用到：换端进行中不再每拍查表。
      if (change.stage() != CabChange.Stage.ACTIVE) {
        planned = cachedPlannedDeparture(session, link, preRelease, nowTick);
      }
    }
    CabChange.Event event =
        change.tick(
            new CabChange.Input(
                applicable,
                preRelease,
                predicted,
                end,
                released,
                Instant.now(),
                reserve,
                planned,
                // ATO 下换端后由自动运行发车，不再要求制动试验。
                session.cab().enabled() && !session.isAto(),
                current.driver().cabChange().brakeTestWholeSeconds(),
                group.size(),
                walkAllowed));
    if (event == CabChange.Event.NONE) {
      return false;
    }
    traceSession(
        session,
        "换端 "
            + event
            + ": 第 "
            + change.targetCar()
            + " 节 预留 "
            + change.reserveSeconds()
            + " 秒 距计划发车 "
            + change.remainingAtStart()
            + " 重做制动试验="
            + change.brakeTestRequired());
    Map<String, String> values =
        Map.of(
            "car", String.valueOf(change.targetCar()),
            "seconds", String.valueOf(change.reserveSeconds()),
            "need", String.valueOf(change.reserveSeconds()),
            "left", String.valueOf(Math.max(0L, change.remainingAtStart().orElse(0L))));
    switch (event) {
      case ANNOUNCED, STARTED -> {
        sendTaskChat(
            player,
            event == CabChange.Event.STARTED
                ? "drive.task.cab-change.start"
                : "drive.task.cab-change.announce",
            values);
        // 准备时间不足：走过去也会晚点，直接送进发车端驾驶室。
        if (change.shortOfTime() && moveToCab(session, group, player, change.target())) {
          sendTaskChat(player, "drive.task.cab-change.short-moved", values);
        } else {
          if (change.shortOfTime()) {
            sendTaskChat(player, "drive.task.cab-change.short", values);
          }
          sendTaskChat(player, "drive.task.cab-change.switch-offer", values);
        }
      }
      case WALK -> {
        if (change.eitherEnd()) {
          sendTaskChat(player, "drive.task.cab-change.walk-either", values);
          if (change.shortOfTime()) {
            sendTaskChat(player, "drive.task.cab-change.short", values);
          }
        } else if (change.shortOfTime() && moveToCab(session, group, player, change.target())) {
          // 准备时间已经不够：直接送进发车端驾驶室，与提前告知、放行时一样。
          sendTaskChat(player, "drive.task.cab-change.short-moved", values);
        } else {
          sendTaskChat(player, "drive.task.cab-change.walk", values);
          if (change.shortOfTime()) {
            sendTaskChat(player, "drive.task.cab-change.short", values);
          }
          sendTaskChat(player, "drive.task.cab-change.switch-offer", values);
        }
      }
      case COMPLETED -> finishCabChange(session, group, player, change, seat, preRelease);
      case TIMED_OUT -> {
        // 时限到了还没坐进车头端：先试着直接送过去，送不了才交还。
        if (moveToCab(session, group, player, CabSeats.End.HEAD)) {
          sendTaskChat(player, "drive.task.cab-change.timeout-moved", values);
          finishCabChange(session, group, player, change, null, preRelease);
          return false;
        }
        // 终点站已结算、还没开出下一趟：换端超时只是不继续，按正常结束。
        sendTaskChat(
            player,
            scoredWindow(session.playerId())
                ? "drive.task.cab-change-timeout-settled"
                : "drive.task.cab-change-failed",
            values);
        handback(session, DriveSession.EndReason.CAB_CHANGE_TIMEOUT);
        return true;
      }
      case CANCELLED -> {
        if (seat == null) {
          // 离座去另一端途中不再需要换端（例如接续的下一趟取消、改由别的车担当）：先说明原因再结束。
          sendTaskChat(player, "drive.task.cab-change.cancelled-off-seat", values);
          leave(session, DriveSession.EndReason.LEFT_SEAT);
          return true;
        }
      }
      default -> {}
    }
    return false;
  }

  /**
   * 把驾驶员直接送进要换到的那一端驾驶室（准备时间不足、换端时限到了、或驾驶员点了“直接换到另一端”）。驾驶座有标记时坐标记的座位，没有标记时坐那一节车的座位并视为已确认。
   *
   * @return 是否已坐进去；发车方向未定、驾驶员离列车太远或不在同一世界、那一端没有空座位时为 {@code false}
   */
  private boolean moveToCab(
      DriveSession session, MinecartGroup group, Player player, CabSeats.End end) {
    var crew = guards;
    CabSeats cabs = SeatLocator.cabSeats(group, config.driver().cabSeatNames());
    Optional<SeatBinding> seat =
        crew == null
            ? SeatLocator.changeCab(player, group, cabs, end)
            : crew.moveWithDriver(group, cabs, player, end);
    traceSession(session, "直接送进" + end + "端驾驶室: " + (seat.isPresent() ? "已入座" : "没有空的驾驶座或离列车太远"));
    if (seat.isEmpty()) {
      return false;
    }
    // 按选中的座位记下：TrainCarts 晚一拍才让人坐下时，送回座位也送回这个座位；系统送进去的座位就是驾驶室，驾驶座没有标记的列车不用再确认。
    SeatBinding binding =
        new SeatBinding(session.trainName(), seat.get().memberIndex(), seat.get().seatIndex());
    session.rebind(binding);
    session.noteCabMove(Bukkit.getCurrentTick());
    CabSeatKey.of(group, binding).ifPresent(session::setConfirmedCabSeat);
    return true;
  }

  /**
   * 驾驶员点了“直接换到另一端”：换端进行中且发车端已定时直接送过去。
   *
   * @return 回复的语言键
   */
  public String switchCab(Player player) {
    DriveSession session = active.get(player.getUniqueId());
    if (session == null || session.driverLink() == null) {
      return "drive.task.cab-change.switch-not-driving";
    }
    CabChange change = session.cabChange();
    if (change.stage() == CabChange.Stage.IDLE) {
      return "drive.task.cab-change.switch-not-needed";
    }
    if (change.eitherEnd()) {
      return "drive.task.cab-change.switch-direction-unknown";
    }
    Optional<MinecartGroup> group = findSessionGroup(session);
    if (group.isEmpty()
        || group.get().isMoving()
        || !moveToCab(session, group.get(), player, change.target())) {
      return "drive.task.cab-change.switch-failed";
    }
    return "drive.task.cab-change.switched";
  }

  /**
   * 驾驶座没有标记的列车：坐进要换到的那一端后，先请驾驶员确认座位（{@code /fta drive on}）；确认前按“还没坐好”处理。
   *
   * @return 交给换端判定的座位端；等确认时为 {@link CabSeats.End#NONE}
   */
  private CabSeats.End gateUnconfirmedSeat(
      DriveSession session,
      MinecartGroup group,
      Player player,
      SeatBinding seat,
      CabSeats seats,
      CabSeats.End end,
      boolean preRelease) {
    Optional<CabSeatKey> key = CabSeatKey.of(group, seat);
    boolean confirmed = key.isPresent() && key.equals(session.confirmedCabSeat());
    boolean changing = session.cabChange().stage() != CabChange.Stage.IDLE;
    if (!CabChange.awaitsSeatConfirm(
        seats.marked(), changing, preRelease, end, confirmed, session.cabChange().target())) {
      session.setPendingCabSeat(null);
      return end;
    }
    if (key.isEmpty()) {
      // 认不出具体座位（编组刚变动）：先不算坐好，下一拍再看。
      session.setPendingCabSeat(null);
      return CabSeats.End.NONE;
    }
    if (!key.equals(session.pendingCabSeat())) {
      session.setPendingCabSeat(key.get());
      traceSession(session, "换端坐进第 " + (seat.memberIndex() + 1) + " 节：驾驶座无标记，等确认座位");
      sendTaskChat(
          player,
          "drive.task.cab-change.confirm-seat",
          Map.of(
              "car", String.valueOf(seat.memberIndex() + 1), "cars", String.valueOf(group.size())));
    }
    return CabSeats.End.NONE;
  }

  /**
   * 驾驶员确认换端后所坐的座位（驾驶座没有标记的列车）。
   *
   * @return 正在等确认、且仍坐在那个座位上时为 {@code true}
   */
  private boolean confirmCabSeat(Player player, DriveSession session) {
    Optional<CabSeatKey> pending = session.pendingCabSeat();
    if (pending.isEmpty()) {
      return false;
    }
    Optional<CabSeatKey> now =
        SeatLocator.locate(player)
            .filter(found -> found.trainName().equals(session.trainName()))
            .flatMap(
                found -> findSessionGroup(session).flatMap(group -> CabSeatKey.of(group, found)));
    if (!now.equals(pending)) {
      return false;
    }
    session.setConfirmedCabSeat(pending.get());
    session.setPendingCabSeat(null);
    traceSession(session, "确认换端座位");
    return true;
  }

  /** 换端完成：手柄从惰行开始，simulation 级按时间是否充裕要求重做制动试验或视为已做，放行后请调度层马上给出行车许可。 */
  private void finishCabChange(
      DriveSession session,
      MinecartGroup group,
      Player player,
      CabChange change,
      SeatBinding seat,
      boolean preRelease) {
    // 途中滚动快捷栏选过的档位不作数：坐下时手柄在惰行。
    session.selector().force(Notch.N);
    player.getInventory().setHeldItemSlot(Notch.N.slot());
    CabSystems cab = session.cab();
    boolean brakeTest = cab.enabled() && change.brakeTestRequired();
    if (brakeTest) {
      cab.brakeTest().reset();
    } else if (cab.enabled()) {
      cab.brakeTest().markPassed();
    }
    sendTaskChat(
        player,
        "drive.task.cab-changed",
        Map.of("car", String.valueOf(seat == null ? change.targetCar() : seat.memberIndex() + 1)));
    if (brakeTest) {
      Instant planned =
          plannedDepartureOf(
              session.playerId(), session.driverLink(), session.trainName(), preRelease);
      long left =
          planned == null ? 0L : Math.max(0L, Duration.between(Instant.now(), planned).toSeconds());
      sendTaskChat(
          player, "drive.task.cab-change.brake-test", Map.of("seconds", String.valueOf(left)));
    }
    refreshInventory(player, session);
    if (!preRelease) {
      refreshSignalLater(group);
    }
  }

  /** 停站中途接管时站台开着的车门交给驾驶员：按站台侧记成开着，之后由驾驶员关门（播关门动画）再发车。 */
  private void adoptStationDoors(
      DriveSession session, MinecartGroup group, DriverStationStop stop) {
    DriverDoorSide side = DriverDoorSide.required(stop, DriveDoors.cabFacing(group, session));
    // 站台侧判不出（驾驶员朝向未知、开门方向与股道平行）时两侧都记成开着：站台已不再关门，宁可让驾驶员多关一侧，也不能当成关着放行。
    boolean unknown = side != DriverDoorSide.LEFT && side != DriverDoorSide.RIGHT;
    boolean left = side == DriverDoorSide.LEFT || unknown;
    boolean right = side == DriverDoorSide.RIGHT || unknown;
    var settings = plugin.getConfigManager().current().autoStationSettings();
    DriveDoors held = doors.computeIfAbsent(session.playerId(), id -> new DriveDoors());
    if (left) {
      held.adoptOpen(group, session, true, settings, stop.doorCars());
    }
    if (right) {
      held.adoptOpen(group, session, false, settings, stop.doorCars());
    }
    traceSession(session, "停站中途接管：站台开着的车门交给驾驶员 " + side);
    Player player = Bukkit.getPlayer(session.playerId());
    if (player != null) {
      sendTaskChat(player, "drive.task.doors-handed-over", Map.of());
    }
  }

  /** 调度进度里列车此刻所在的节点（ATO 没有驾驶员停站对象，终点站用它找出口）；查不到时为 {@code null}。 */
  private NodeId currentNodeOf(MinecartGroup group) {
    return plugin
        .getRuntimeDispatchService()
        .flatMap(dispatch -> dispatch.getDiagnostics(group.getProperties().getTrainName()))
        .map(ControlDiagnostics::currentNode)
        .orElse(null);
  }

  /** 计划发车时刻，见 {@link #cabDeparture}。 */
  /** 换端判定多久重读一次驾驶室座位与计划发车（tick）：尽头式待命可能持续几分钟，每 tick 都读是白费。 */
  private static final long CAB_CHANGE_REFRESH_TICKS = 20L;

  /** 驾驶室座位：同一编组、同样节数时每秒最多重读一次（挂上或摘下车厢时马上重读）。 */
  private static CabSeats cabSeatsOf(
      DriveSession session, MinecartGroup group, DriveConfig current, long nowTick) {
    CabSeatsMemo memo =
        CabSeatsMemo.refresh(
            session.cabSeatsMemo(), group, current.driver().cabSeatNames(), nowTick);
    session.setCabSeatsMemo(memo);
    return memo.seats();
  }

  /** 计划发车：每秒最多查一次（待命与否、列车改名或驾驶任务换了都马上重查）。 */
  private Instant cachedPlannedDeparture(
      DriveSession session, DriverLink link, boolean layover, long nowTick) {
    DriveSession.PlannedDepartureMemo memo = session.plannedDepartureMemo();
    String trainName = session.trainName();
    Object taskKey = tasks.activeTaskOf(session.playerId()).map(DriverTask::key).orElse(null);
    if (memo != null
        && memo.layover() == layover
        && Objects.equals(memo.trainName(), trainName)
        && Objects.equals(memo.taskKey(), taskKey)
        && nowTick - memo.tick() < CAB_CHANGE_REFRESH_TICKS) {
      return memo.planned();
    }
    Instant planned = plannedDepartureOf(session.playerId(), link, trainName, layover);
    session.setPlannedDepartureMemo(
        new DriveSession.PlannedDepartureMemo(nowTick, layover, trainName, taskKey, planned));
    return planned;
  }

  private Instant plannedDepartureOf(
      UUID playerId, DriverLink link, String trainName, boolean layover) {
    return cabDeparture(
        layover,
        () ->
            plugin
                .getTimetableService()
                .flatMap(timetables -> timetables.nextDepartureOf(trainName))
                .map(TimetableService.DueTrip::departure),
        tasks.activeTaskOf(playerId),
        link.schedule());
  }

  /**
   * 计划发车时刻：所领车次从起点站发车时取车次的计划发车，否则取表定的本站发车；都不明时为 {@code null}。
   *
   * <p>终点站待命（下一趟还没派下来）时，表定的本站时刻还是刚跑完那一趟的终到、所领车次也可能是刚开完的那一趟，都不能用：
   * 取这列车按交路的下一趟，查不到时取驾驶员已领、还没开始的车次，再查不到就不明。
   *
   * @param layover 列车在终点站待命、下一趟还没派下来
   * @param nextTrip 列车按交路的下一趟发车时刻；只在待命时查
   * @param task 驾驶员未结束的任务
   * @param schedule 表定的本站时刻
   */
  static Instant cabDeparture(
      boolean layover,
      Supplier<Optional<Instant>> nextTrip,
      Optional<DriverTask> task,
      Optional<DriverSchedule> schedule) {
    Optional<DriverTask> boarding = task.filter(t -> t.takeoverStopSequence() == 0);
    if (layover) {
      return nextTrip
          .get()
          .or(
              () ->
                  boarding
                      .filter(t -> t.state() == DriverTask.State.CLAIMED)
                      .map(DriverTask::plannedDeparture))
          .orElse(null);
    }
    return boarding
        .map(DriverTask::plannedDeparture)
        .or(() -> schedule.filter(DriverSchedule::departure).map(DriverSchedule::planned))
        .orElse(null);
  }

  // ---- 对外事件 ----

  /** 驾驶任务的对外事件：领取前可被外部插件拦下，没开过车就结束的当场报。 */
  private final class TaskEvents implements DriverTaskManager.Listener {
    @Override
    public boolean beforeClaim(DriverTask task) {
      DriverTaskClaimEvent event = new DriverTaskClaimEvent(task.playerId(), TaskViews.of(task));
      callEvent(event);
      return !event.isCancelled();
    }

    @Override
    public void onUnstartedFinished(DriverTask task) {
      callEvent(new DriverTaskFinishedEvent(task.playerId(), TaskViews.of(task), Optional.empty()));
    }
  }

  /** 发出驾驶事件；监听器的异常由 Bukkit 记录，不影响驾驶。 */
  private void callEvent(Event event) {
    // 监听方可能转到其他线程读任务与会话（例如 Typewriter 的事实）：先让快照跟上事件。
    refreshViews();
    try {
      Bukkit.getPluginManager().callEvent(event);
    } catch (RuntimeException ex) {
      plugin.getLogger().warning("驾驶事件处理失败: " + event.getEventName() + " " + ex);
    }
  }

  private void announcePickup(
      DriverTask task, DriverPickups.Pickup pickup, DriverPickupEvent.Stage stage) {
    callEvent(
        new DriverPickupEvent(
            task.playerId(),
            TaskViews.of(task),
            pickup.trainName(),
            DriverPickupEvent.Kind.valueOf(pickup.kind().name()),
            stage,
            pickup.location()));
  }

  /**
   * 新记下成绩的停站逐站对外报。
   *
   * @param owner 这些停站所属的任务（驾驶中为未结束的任务，结束时为刚结束的那一趟）
   */
  private void announceStops(
      DriveSession session, DriverLink link, String trainName, Optional<DriverTask> owner) {
    if (link.score().stopCount() <= link.announcedStops()) {
      return;
    }
    announceStops(session, link.score(), link.announcedStops(), trainName, owner);
    link.setAnnouncedStops(link.score().stopCount());
  }

  /** 把成绩明细里从第 {@code from} 站起还没报过的停站逐站报出。 */
  private void announceStops(
      DriveSession session,
      TaskScore score,
      int from,
      String trainName,
      Optional<DriverTask> owner) {
    Optional<DriveApi.TaskView> task =
        owner.filter(active -> trainName.equalsIgnoreCase(active.trainName())).map(TaskViews::of);
    List<StopScore> stops = score.stops();
    for (int i = from; i < stops.size(); i++) {
      callEvent(
          new DriverStopScoredEvent(
              session.playerId(), task, trainName, TaskViews.stop(stops.get(i))));
    }
  }

  // ---- 插件派任务（DriveApi）----

  /**
   * 插件派出一个驾驶任务（主线程）。成功时按需给玩家发领取提示。
   *
   * @param notify 是否给玩家发领取提示
   */
  public DriverTaskManager.ClaimOutcome assignTask(
      Player player, DriverTaskManager.TaskSpec spec, DrivingMode mode, boolean notify) {
    if (continuations.containsKey(player.getUniqueId())
        || sessionOf(player.getUniqueId()).flatMap(DriveSession::tutorialDrive).isPresent()
        || crewDuty.busyOtherThan(player.getUniqueId(), CrewDuty.Role.DRIVER).isPresent()) {
      return DriverTaskManager.ClaimOutcome.ALREADY_HAS_TASK;
    }
    DriverTaskManager.ClaimOutcome outcome =
        tasks.assign(player, spec, mode, pickupOpen(config), Instant.now());
    if (outcome == DriverTaskManager.ClaimOutcome.CLAIMED) {
      refreshViews();
    }
    if (outcome != DriverTaskManager.ClaimOutcome.CLAIMED || !notify) {
      return outcome;
    }
    player.sendMessage(
        plugin
            .getLocaleManager()
            .component(
                spec.handoverStopSequence() >= 0
                    ? "drive.task.claim.assigned-interval"
                    : "drive.task.claim.assigned",
                Map.of(
                    "route",
                    spec.routeCode(),
                    "trip",
                    spec.key().tripCode(),
                    "station",
                    spec.stationName(),
                    "handover",
                    spec.handoverStationName(),
                    // 改名前的占位符：服务器上改过的旧文案照常显示。
                    "alight",
                    spec.handoverStationName())));
    if (!spec.depotPickup()) {
      tasks
          .activeTaskOf(player.getUniqueId())
          .flatMap(this::depotOriginOf)
          .ifPresent(
              depot ->
                  player.sendMessage(
                      plugin
                          .getLocaleManager()
                          .component("drive.task.pickup.depot-option", Map.of("depot", depot))));
    }
    return outcome;
  }

  /**
   * 放弃玩家的任务（插件调用）：还没开始驾驶的直接作废；驾驶中的先停车再交还。
   *
   * @return 玩家是否有未结束的任务
   */
  public boolean abandonTask(UUID playerId, String reason) {
    Optional<DriverTask> task = tasks.activeTaskOf(playerId);
    if (task.isEmpty()) {
      return false;
    }
    String why = reason == null || reason.isBlank() ? "api" : reason;
    if (task.get().state() == DriverTask.State.DRIVING) {
      DriveSession session = active.get(playerId);
      tasks.abandon(playerId, why);
      if (session != null) {
        requestHandback(session, "abandon");
      }
      return true;
    }
    return tasks.abandon(playerId, why);
  }

  /** 玩家当前驾驶会话的快照。 */
  public Optional<DriveApi.SessionView> sessionView(UUID playerId) {
    DriveSession session = active.get(playerId);
    if (session == null) {
      return Optional.empty();
    }
    DriverLink link = session.driverLink();
    Optional<String> next =
        link == null
            ? Optional.empty()
            : Optional.of(link.targetLabel().isBlank() ? link.nextStopLabel() : link.targetLabel())
                .filter(label -> !label.isBlank());
    return Optional.of(
        new DriveApi.SessionView(
            playerId,
            session.trainName(),
            link != null,
            session.isAto() ? DriveApi.Mode.ATO : DriveApi.Mode.MANUAL,
            session.speedBps() * 3.6,
            next,
            tasks
                .activeTaskOf(playerId)
                .filter(task -> session.trainName().equalsIgnoreCase(task.trainName()))
                .map(DriverTask::taskId)));
  }

  /**
   * 玩家最近的任务快照：主线程上取实时值，其他线程取最多半秒前的快照。
   *
   * @return 没有任务时为空
   */
  public Optional<DriveApi.TaskView> taskView(UUID playerId) {
    if (Bukkit.isPrimaryThread()) {
      return tasks.taskOf(playerId).map(TaskViews::of);
    }
    return Optional.ofNullable(taskViews.get(playerId));
  }

  /** 玩家驾驶会话的快照：主线程上取实时值，其他线程取最多半秒前的快照。 */
  public Optional<DriveApi.SessionView> sessionViewSnapshot(UUID playerId) {
    if (Bukkit.isPrimaryThread()) {
      return sessionView(playerId);
    }
    return Optional.ofNullable(sessionViews.get(playerId));
  }

  private void refreshViews() {
    Map<UUID, DriveApi.TaskView> nextTasks = new HashMap<>();
    for (DriverTask task : tasks.allTasks()) {
      nextTasks.put(task.playerId(), TaskViews.of(task));
    }
    Map<UUID, DriveApi.SessionView> nextSessions = new HashMap<>();
    for (UUID playerId : active.keySet()) {
      sessionView(playerId).ifPresent(view -> nextSessions.put(playerId, view));
    }
    taskViews = Map.copyOf(nextTasks);
    sessionViews = Map.copyOf(nextSessions);
  }

  /** 驾驶调度列车（任务模式）此刻是否可用。 */
  public boolean driverTasksOpen() {
    return pickupOpen(config);
  }

  private void sendTaskHint(Player player, String key, Map<String, String> values) {
    player.sendActionBar(plugin.getLocaleManager().component(key, values));
  }

  private void sendTaskChat(Player player, String key, Map<String, String> values) {
    player.sendMessage(plugin.getLocaleManager().component(key, values));
  }

  /**
   * 领取任务板上的一个车次。
   *
   * @return 给玩家的提示语言键
   */
  public String claimTask(
      Player player, TaskBoardHolder holder, TaskBoardEntries.Row row, DrivingMode mode) {
    if (!player.hasPermission(PERMISSION_DRIVER)) {
      return "drive.task.claim.no-permission";
    }
    if (!DrivePermissions.allowsMode(mode, player::hasPermission)) {
      return "drive.task.claim.no-mode-permission";
    }
    if (continuations.containsKey(player.getUniqueId())
        || sessionOf(player.getUniqueId()).flatMap(DriveSession::tutorialDrive).isPresent()) {
      // 正在等接续本车的下一趟：先结束驾驶再领别的车次，免得开出后这一趟记不成任务。
      return "drive.task.claim.continuing";
    }
    String otherRole = claimRefusalKey(crewDuty, player.getUniqueId());
    if (otherRole != null) {
      return otherRole;
    }
    DriveConfig current = config;
    DriverTaskManager.ClaimOutcome outcome =
        tasks.claim(
            player,
            row,
            holder.operatorCode(),
            holder.stationCode(),
            holder.stationName(),
            mode,
            current.enabled() && current.driver().enabled() && packetsReady,
            Instant.now());
    if (outcome == DriverTaskManager.ClaimOutcome.CLAIMED) {
      // 车次的列车从车库出车：告诉驾驶员可以改为从车库接车。
      tasks
          .activeTaskOf(player.getUniqueId())
          .flatMap(this::depotOriginOf)
          .ifPresent(
              depot ->
                  Bukkit.getScheduler()
                      .runTask(
                          plugin,
                          () ->
                              player.sendMessage(
                                  plugin
                                      .getLocaleManager()
                                      .component(
                                          "drive.task.pickup.depot-option",
                                          Map.of("depot", depot)))));
    }
    return "drive.task.claim." + outcome.name().toLowerCase(Locale.ROOT).replace('_', '-');
  }

  /**
   * 放弃任务：驾驶中先停车交还。
   *
   * @return 是否有任务可放弃
   */
  public boolean abandonTask(Player player) {
    return abandonTask(player.getUniqueId(), "command");
  }

  /**
   * 列车跑这一班的当前晚点（秒）：列车此刻绑定的不是这一班时为空（终点站接车时派车之前还绑着上一班）。
   *
   * @param key 车次；为空时按列车当前绑定的车次
   */
  private Optional<TimetableService.ActualStop> delayOf(String trainName, TaskKey key) {
    return plugin
        .getTimetableService()
        .flatMap(
            service ->
                plugin
                    .getStationPresence()
                    .flatMap(
                        tracker ->
                            DriverTaskManager.delayOfTrip(service, tracker, trainName, key)));
  }

  /** 沿用接班和侧栏刷新取到的实际到发偏差。车库接车或改派尚未绑定时，以第一条有效记录为基准。 */
  private OptionalLong observeTaskDelay(DriveSession session, String trainName) {
    var key = tasks.activeTaskOf(session.playerId()).map(DriverTask::key).orElse(null);
    return observeDelay(session.driverLink().score(), trainName, key);
  }

  /** 用同一条到发的原始偏差和版本刷新成绩，避免同一 tick 内的车次查询缓存吞掉刚到站的抵扣。 */
  private OptionalLong observeDelay(TaskScore score, String trainName, TaskKey key) {
    var sample = delayOf(trainName, key);
    OptionalLong delay =
        sample.map(TimetableService.ActualStop::delaySeconds).orElse(OptionalLong.empty());
    score.observeDelay(delay, sample.map(TimetableService.ActualStop::stamp), Instant.now());
    return delay;
  }

  /** 任务随驾驶结束：评分、告诉驾驶员、写记录（异步）。没有可登记的时刻表车次时不记。 */
  Optional<DriveApi.TaskScore> recordTask(DriveSession session, Supplier<TaskScore> scoreSource) {
    Optional<DriverTask> taskOpt =
        tasks.taskOf(session.playerId()).filter(task -> recordable(task, session.trainName()));
    if (taskOpt.isEmpty()) {
      return Optional.empty();
    }
    DriverTask task = taskOpt.get();
    TaskScore score = scoreSource.get();
    // 只有结算读数而没有接班基准时，原始晚点差仍为空。
    score.setDelayAtEnd(
        score.hasDelayAtStart()
            ? observeDelay(score, session.trainName(), task.key())
            : delayOf(session.trainName(), task.key())
                .map(TimetableService.ActualStop::delaySeconds)
                .orElse(OptionalLong.empty()));
    // 中途结束、被收回的按已开的部分评级；卡住被收回、超过任务时限的最高 D。
    ScoreRules.Result result = ScoreRules.evaluate(score, task.state() != DriverTask.State.FAILED);
    String grade = result.grade().name();
    task.setResult(result.points(), grade);
    DriveRewards.Reward reward =
        earnsReward(task.state(), task.source(), task.rewards())
            ? DriveRewards.of(config.rewards(), score, result.grade())
            : DriveRewards.Reward.NONE;
    DriveRewardPayer.Paid paid =
        rewardPayer.pay(task.playerId(), task.playerName(), reward, config.rewards());
    Player player = Bukkit.getPlayer(session.playerId());
    if (player != null && player.isOnline()) {
      showResult(player, task, result);
      player.sendMessage(
          plugin
              .getLocaleManager()
              .component(
                  "drive.task.result",
                  Map.of(
                      "trip",
                      task.key().tripCode(),
                      "state",
                      plugin
                          .getLocaleManager()
                          .text("drive.task.state." + task.state().name().toLowerCase(Locale.ROOT)),
                      "points",
                      String.valueOf(result.points()),
                      "grade",
                      grade)));
      for (DriverReport.Line line : DriverReport.sheet(score)) {
        player.sendMessage(DriverReport.render(plugin.getLocaleManager(), line));
      }
      tellReward(
          player,
          paid,
          config.rewards().enabled()
              && task.rewards()
              && rewardableSource(task.source())
              && task.state() == DriverTask.State.FAILED,
          reward.crewBonus());
    }
    DriveTaskRecord record =
        new DriveTaskRecord(
            UUID.randomUUID(),
            ServerIdentity.id().orElse(null),
            task.playerId(),
            task.playerName(),
            task.key().timetableId(),
            task.key().tripCode(),
            task.key().serviceDate(),
            task.routeCode(),
            task.trainName(),
            task.mode().name(),
            task.state().name(),
            result.points(),
            grade,
            task.startedAt(),
            Instant.now(),
            DriveTaskRecordCodec.encode(score));
    if (!DriverTask.SOURCE_TRAINING.equals(task.source())) {
      // 路考练习不进驾驶记录与排行。
      saveRecord(record);
    }
    return Optional.of(TaskViews.score(score, result.points(), grade));
  }

  /** 任务该在这次评分、写记录、发奖励：开始过、已结束、是这列车，且还没评过。终点站结算时已经评过的，驾驶随后结束时不再评、不再发，一趟只发一次。 */
  static boolean recordable(DriverTask task, String trainName) {
    return task.startedAt() != null
        && task.state().finished()
        && trainName != null
        && trainName.equalsIgnoreCase(task.trainName())
        && task.points() < 0;
  }

  /** 这趟任务给不给奖励：开到终点、中途结束、被收回的按已开的部分给；卡住被收回、超过任务时限、越站交还的不给；路考与练习不给；插件派任务时关了奖励的不给。 */
  static boolean earnsReward(DriverTask.State state, String source, boolean taskRewards) {
    return taskRewards
        && rewardableSource(source)
        && (state == DriverTask.State.COMPLETED
            || state == DriverTask.State.ABANDONED
            || state == DriverTask.State.INTERRUPTED);
  }

  /** 发奖励的任务来源：路考与练习以外都发，其他插件经 {@code DriveApi} 派的任务也发。 */
  static boolean rewardableSource(String source) {
    return !DriverTask.SOURCE_EXAM.equals(source) && !DriverTask.SOURCE_TRAINING.equals(source);
  }

  /** 奖励提示用哪条文案：发了经验与钱币、只发了其一、判为未完成不发；什么也没发时为空。 */
  static Optional<String> rewardMessageKey(DriveRewardPayer.Paid paid, boolean forfeited) {
    if (forfeited) {
      return Optional.of("drive.task.reward.forfeited");
    }
    if (paid.empty()) {
      return Optional.empty();
    }
    if (paid.experience() > 0) {
      return Optional.of(
          paid.money().isPresent() ? "drive.task.reward.both" : "drive.task.reward.experience");
    }
    return Optional.of("drive.task.reward.money");
  }

  /** ATO 下连续超时未确认发车被判定离开、或确认发车恢复时提示一次（奖励关闭、或这趟任务本就不发奖励时不提示）。 */
  private void tellAway(DriveSession session, boolean away) {
    Player player = Bukkit.getPlayer(session.playerId());
    if (player == null || !player.isOnline() || !config.rewards().enabled()) {
      return;
    }
    boolean taskRewards =
        tasks
            .activeTaskOf(session.playerId())
            .map(task -> task.rewards() && rewardableSource(task.source()))
            .orElse(true);
    if (!taskRewards) {
      return;
    }
    player.sendMessage(
        plugin
            .getLocaleManager()
            .component(
                away ? "drive.task.reward.away" : "drive.task.reward.back",
                Map.of("count", String.valueOf(config.rewards().awayAfterTimeouts()))));
  }

  /** 成绩单后面一行说明本趟发了多少经验与钱币；判为未完成时说明不发；其余什么也没发时不说。 */
  /**
   * @param crewBonus 发的奖励里含同车加成：另起一行说明
   */
  private void tellReward(
      Player player, DriveRewardPayer.Paid paid, boolean forfeited, boolean crewBonus) {
    Optional<String> key = rewardMessageKey(paid, forfeited);
    if (key.isEmpty()) {
      return;
    }
    LocaleManager locale = plugin.getLocaleManager();
    player.sendMessage(
        locale.component(
            key.get(),
            Map.of(
                "experience",
                String.valueOf(paid.experience()),
                "money",
                paid.money().orElse(""),
                "currency",
                config.rewards().currencyName())));
    if (crewBonus && !forfeited && !paid.empty()) {
      player.sendMessage(
          locale.component(
              "drive.task.reward.crew-bonus",
              Map.of("percent", DriveRewards.formatAmount(config.rewards().crewBonus() * 100.0))));
    }
  }

  /** 任务结束时的大字评级：标题是评级，副标题是车次、终态与得分；完成时配音效。 */
  private void showResult(Player player, DriverTask task, ScoreRules.Result result) {
    LocaleManager locale = plugin.getLocaleManager();
    Component subtitle =
        locale.component(
            "drive.task.result-subtitle",
            Map.of(
                "trip",
                task.key().tripCode(),
                "state",
                locale.text("drive.task.state." + task.state().name().toLowerCase(Locale.ROOT)),
                "points",
                String.valueOf(result.points())));
    player.showTitle(
        Title.title(
            locale.component("drive.grade." + result.grade().name().toLowerCase(Locale.ROOT)),
            subtitle,
            Title.Times.times(
                Duration.ofMillis(250), Duration.ofSeconds(3), Duration.ofMillis(750))));
    if (task.state() == DriverTask.State.COMPLETED) {
      sounds.play(player, DriveCue.TASK_COMPLETE);
    }
  }

  /** 停妥那一刻：动作栏停留显示对标结果，并配对应的音效。 */
  private void reportStop(DriveSession session, DriverStationStop stop) {
    Player player = Bukkit.getPlayer(session.playerId());
    StopScore score = StopScore.of(stop);
    if (player == null || score == null) {
      return;
    }
    DriverReport.stopResult(score)
        .ifPresent(
            line -> {
              player.sendActionBar(DriverReport.render(plugin.getLocaleManager(), line));
              session.holdActionBar(Bukkit.getCurrentTick() + NOTICE_HOLD_TICKS);
              sounds.play(player, DriverReport.stopCue(score.outcome()));
            });
  }

  /** 删掉超过保留期的驾驶记录。在异步线程运行；存储没就绪时跳过，下一次再清。 */
  private void pruneRecords() {
    int days = config.driver().recordRetentionDays();
    if (days <= 0) {
      return;
    }
    org.fetarute.fetaruteTCAddon.storage.StorageManager storage = plugin.getStorageManager();
    if (storage == null || !storage.isReady() || storage.provider().isEmpty()) {
      return;
    }
    try {
      int removed =
          storage
              .provider()
              .get()
              .driveTaskRecords()
              .deleteFinishedBefore(Instant.now().minus(Duration.ofDays(days)));
      if (removed > 0) {
        plugin.getLogger().info("已删除 " + removed + " 条超过 " + days + " 天的驾驶记录");
      }
    } catch (RuntimeException ex) {
      plugin.getLogger().warning("清理过期驾驶记录失败: " + ex);
    }
  }

  private java.util.function.Consumer<DriveTaskRecord> recorded = record -> {};

  /** 四类岗位共用的入库成功通知。在主线程注册及回调，通知失败不得触发原记录重写。 */
  public void setRecordListener(java.util.function.Consumer<DriveTaskRecord> listener) {
    recorded = Objects.requireNonNull(listener, "listener");
  }

  /** 重载时存储连接池会被换掉：写入失败隔这么久用新的连接池再试一次。 */
  private static final long RECORD_RETRY_TICKS = 100L;

  private final java.util.Set<UUID> writingShifts =
      java.util.concurrent.ConcurrentHashMap.newKeySet();

  /** 包括等待重试的站长和信号员班次，避免改码之后再写回旧运营商。 */
  public boolean savingShifts() {
    return !writingShifts.isEmpty();
  }

  private void saveRecord(DriveTaskRecord record) {
    if (!plugin.isEnabled()) {
      // 停用时驾驶模块先于存储关闭，同步写入仍打到打开着的连接池。
      writeRecord(record, false);
      return;
    }
    if (DriveTaskRecord.MODE_SIGNALLER.equals(record.mode())
        || DriveTaskRecord.MODE_STATION_MASTER.equals(record.mode())) {
      writingShifts.add(record.id());
    }
    Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> writeRecord(record, true));
  }

  /** 写入时才取当前的存储（重载可能刚换了连接池）；失败且允许重试时隔一会儿再试一次。 */
  private void writeRecord(DriveTaskRecord record, boolean retry) {
    try {
      org.fetarute.fetaruteTCAddon.storage.StorageManager storage = plugin.getStorageManager();
      if (storage == null || !storage.isReady() || storage.provider().isEmpty()) {
        throw new IllegalStateException("存储未就绪");
      }
      storage.provider().get().driveTaskRecords().save(record);
    } catch (RuntimeException ex) {
      if (retry && plugin.isEnabled()) {
        Bukkit.getScheduler()
            .runTaskLaterAsynchronously(
                plugin, () -> writeRecord(record, false), RECORD_RETRY_TICKS);
        return;
      }
      writingShifts.remove(record.id());
      plugin.getLogger().warning("保存驾驶任务记录失败: " + record.tripCode() + " " + ex);
      return;
    }
    writingShifts.remove(record.id());
    // 停服时不再安排任务。已入库但尚未收到回调的记录在下次护照查询时补算。
    if (plugin.isEnabled()) {
      Bukkit.getScheduler().runTask(plugin, () -> recorded.accept(record));
    }
  }

  /**
   * 管理员收回某名玩家的任务：驾驶中先停车交还。
   *
   * @return 玩家是否有未结束的任务
   */
  public boolean revokeTask(UUID playerId) {
    Optional<DriverTask> task = tasks.activeTaskOf(playerId);
    if (task.isEmpty()) {
      return false;
    }
    DriveSession session = active.get(playerId);
    if (task.get().state() == DriverTask.State.DRIVING && session != null) {
      requestHandback(session, "revoked");
      return true;
    }
    tasks.interruptClaim(playerId, "revoked");
    return true;
  }

  /** 会话所驾驶的编组：驾驶调度列车时按控制链路记住的列车属性找（调度可能给列车改名），否则按车名找。 */
  private static Optional<MinecartGroup> findSessionGroup(DriveSession session) {
    DriverLink link = session.driverLink();
    if (link != null && link.properties() != null && link.properties().hasHolder()) {
      MinecartGroup holder = link.properties().getHolder();
      if (holder != null && holder.isValid()) {
        return Optional.of(holder);
      }
    }
    // 自由驾驶与制动停车的会话没有调度句柄：先认上次找到的编组，换了名或失效才遍历全服编组。
    MinecartGroup last = session.lastGroup();
    if (last != null
        && last.isValid()
        && last.getProperties() != null
        && session.trainName().equals(last.getProperties().getTrainName())) {
      return Optional.of(last);
    }
    Optional<MinecartGroup> found = SeatLocator.findGroup(session.trainName());
    session.setLastGroup(found.orElse(null));
    return found;
  }

  /** 用调度采样更新前方停车点的估计：车站股道上有对应节数的停车位置标时按车头最前端对准标志，否则按列车中心对准车站牌子。 */
  private void updateApproach(
      DriverLink link, MinecartGroup group, ControlDiagnostics diagnostics) {
    if (!link.isNewApproachSample(diagnostics.sampledAt())) {
      // 调度层的采样没更新：停车点查询（停车位置标要沿轨道找方向）的结果反正会被丢掉。
      return;
    }
    NodeId node = diagnostics.stopNode();
    if (node != null && "station".equals(diagnostics.stopKind()) && group.getWorld() != null) {
      Optional<StationStopPoints.StopPoint> point =
          stationStopPoints.lookup(
              node,
              group.getWorld(),
              StopAlignment.travel(group),
              group.size(),
              Bukkit.getCurrentTick());
      if (point.isPresent() && point.get().reference() == StopAlignment.Reference.HEAD) {
        // 调度量的是第一节车厢中心到车站节点的距离；停车位置标对的是车头最前端，少走半个车体长度。
        link.updateApproach(
            node,
            diagnostics.stopKind(),
            diagnostics.distanceToStopNode(),
            diagnostics.sampledAt(),
            point.get().aheadBlocks() - StopAlignment.frontOffsetBlocks(group),
            StopAlignment.Reference.HEAD);
        return;
      }
    }
    link.updateApproach(
        node,
        diagnostics.stopKind(),
        diagnostics.distanceToStopNode(),
        diagnostics.sampledAt(),
        // 与站台交来停站后的列车中心同一口径（车身沿轨道长度的一半），交接时剩余距离不跳
        StopAlignment.bodyLengthBlocks(group) / 2.0);
  }

  /** 按交路进度刷新下一个停靠站与表定时刻（与乘客 HUD 同一口径）；展示层未启用或不明时清空。 */
  private void refreshNextStop(DriverLink link, MinecartGroup group) {
    Optional<TrainHudContext> context =
        plugin.getDisplayService().flatMap(display -> display.hudContext(group));
    link.setNextStopLabel(
        context
            .map(TrainHudContext::nextStation)
            .filter(station -> !station.isEmpty())
            .map(TrainHudContext.StationDisplay::label)
            .orElse(""));
    // 信号楼令越过的站：下一站已是它之后的停车站，调度命令一行写明越过哪一站
    link.setSkipOrder(
        context
            .map(TrainHudContext::skipStation)
            .filter(station -> station != null && !station.isEmpty())
            .map(TrainHudContext.StationDisplay::label)
            .orElse(""));
    Optional<TimetableService> timetables = plugin.getTimetableService();
    link.setSchedule(
        context
            .flatMap(
                ctx ->
                    DriverSchedule.of(
                        ctx.trainName(),
                        ctx.stop(),
                        ctx.routeIndex(),
                        ctx.nextStopIndex(),
                        ctx.nextStopDelaySeconds(),
                        (train, index) ->
                            timetables.flatMap(service -> service.plannedArrivalOf(train, index)),
                        (train, index) ->
                            timetables.flatMap(service -> service.plannedDepartureOf(train, index)),
                        Instant.now()))
            .orElse(null));
    link.setNextPass(context.flatMap(ctx -> nextPassOf(ctx, timetables)).orElse(null));
    link.setTerminalAhead(
        context.map(ctx -> ctx.terminalNextStop() || ctx.atLastStation()).orElse(false));
    // 认定终点站停站：停在本交路的运营终点站。认定后整个停站期间不再随显示层的判定变化（关门、过发车门控时“在站”可能闪一下）。
    if (context.map(TrainHudContext::atLastStation).orElse(false)) {
      link.stationStop().ifPresent(link::markTerminalStop);
    }
    refreshNextTrip(link, group.getProperties().getTrainName(), timetables);
  }

  /** 前方是终点站、停在终点站或在终点站待命时，查这列车本趟终到后接续担当的下一趟（交路绑定），提前告诉驾驶员开往哪里；其余时候清空。 同一趟只查一次停靠表。 */
  private void refreshNextTrip(
      DriverLink link, String trainName, Optional<TimetableService> timetables) {
    boolean nearTerminal =
        link.terminalAhead() || link.turnbackPending() || link.terminalStopNow().isPresent();
    Optional<TimetableService.DueTrip> due =
        nearTerminal
            ? timetables.flatMap(service -> service.nextDepartureOf(trainName))
            : Optional.empty();
    if (due.isEmpty()) {
      link.setNextTrip(null);
      return;
    }
    TimetableService.DueTrip next = due.get();
    Optional<DriverNextTrip> known =
        link.nextTrip()
            .filter(trip -> trip.tripId().equals(next.trip().id()))
            .filter(trip -> trip.departure().equals(next.departure()));
    if (known.isPresent()) {
      return;
    }
    String destination = destinationOf(next);
    link.setNextTrip(
        new DriverNextTrip(
            next.trip().id(), next.trip().tripCode(), destination, next.departure()));
  }

  /** 接续的下一趟第一次查到时告诉驾驶员一次：车次、终点站与计划发车时刻。在终点站待命时（本趟已跑完）换成待命的说法。 */
  private void announceNextTrip(DriveSession session, DriverLink link) {
    Optional<DriverNextTrip> trip = link.takeNextTripAnnouncement();
    Player player = Bukkit.getPlayer(session.playerId());
    if (trip.isEmpty() || player == null) {
      return;
    }
    DriverNextTrip next = trip.get();
    traceSession(
        session,
        "接续下一趟: " + next.tripCode() + " 开往 " + next.destination() + " 计划 " + next.departure());
    // 本趟已跑完（待命或停在终点站）时不说“本趟终到后”。
    String key =
        link.turnbackPending() || link.terminalStopNow().isPresent()
            ? "drive.task.next-trip-layover"
            : "drive.task.next-trip";
    sendTaskChat(
        player,
        next.destination().isEmpty() ? key + "-no-destination" : key,
        Map.of(
            "trip",
            next.tripCode(),
            "destination",
            next.destination(),
            "time",
            NEXT_TRIP_CLOCK.format(next.departure())));
  }

  /** 到下一个停车站之前的通过站：按这列车当前绑定的车次查停靠表。 */
  private Optional<DriverPass> nextPassOf(
      TrainHudContext ctx, Optional<TimetableService> timetables) {
    return timetables.flatMap(
        service ->
            service
                .assignmentOf(ctx.trainName())
                .flatMap(
                    assignment ->
                        service.tripPlan(
                            assignment.timetableId(),
                            assignment.tripCode(),
                            assignment.serviceDate()))
                .flatMap(
                    plan ->
                        DriverPass.next(
                            plan.stops(),
                            ctx.routeIndex(),
                            ctx.nextStopIndex(),
                            ctx.nextStopDelaySeconds(),
                            node -> stationLabel(new NodeId(node)))));
  }

  /** 节点所属车站的站名；查不到时用节点编号。 */
  private String stationLabel(NodeId node) {
    return plugin
        .getStationDirectory()
        .flatMap(directory -> directory.snapshot().stationOfNode(node.value()))
        .map(StationDirectory.StationEntry::name)
        .orElse(node.value());
  }

  /** 停站时开门的车厢（停车位置标写了 {@code door:} 时只是其中几节）；不在停站时全车。 */
  private static DoorCars stationDoorCars(DriveSession session) {
    DriverLink link = session.driverLink();
    if (link == null) {
      return DoorCars.ALL;
    }
    return link.stationStop().map(DriverStationStop::doorCars).orElse(DoorCars.ALL);
  }

  /** 调度列车上，车门只在停站的开门、停站阶段才能打开（站台放行车门）。 */
  private static boolean doorsReleased(DriveSession session) {
    DriverLink link = session.driverLink();
    if (link == null) {
      return true;
    }
    return link.stationStop()
        .map(
            stop ->
                stop.phase() == DriverStationStop.Phase.OPEN_DOORS
                    || stop.phase() == DriverStationStop.Phase.DWELL)
        .orElse(false);
  }

  private void tickStopping(DriveSession session, long now, DriveConfig current) {
    if (session.phase() == DriveSession.Phase.ENDED) {
      endNow(session, session.endReason());
      return;
    }
    Optional<MinecartGroup> groupOpt = findSessionGroup(session);
    if (groupOpt.isEmpty()) {
      endNow(session, DriveSession.EndReason.TRAIN_GONE);
      return;
    }
    ensureAction(groupOpt.get(), session, now);
  }

  /** TrainCarts 的牌子可能清空动作队列：发现动作停止推进就重新挂上。 */
  private void ensureAction(MinecartGroup group, DriveSession session, long now) {
    if (now - session.lastAdvanceTick() > 2) {
      try {
        attachAction(group, session);
      } catch (RuntimeException ex) {
        plugin.getLogger().warning("重新挂载驾驶动作失败: " + ex);
      }
    }
  }

  /**
   * 重发背包，让客户端的快捷栏回到驾驶物品。
   *
   * <p>重发的背包数据包在出站时已被改写成驾驶物品，客户端看到的始终是“驾驶物品换驾驶物品”，不会播放收到物品的动画。 只有改写失败过，才逐格补发驾驶物品兜底。
   */
  private void refreshInventory(Player player, DriveSession session) {
    player.updateInventory();
    if (!session.rewriteFailed()) {
      return;
    }
    List<ItemStack> hotbar = session.hotbar();
    for (int i = 0; i < hotbar.size(); i++) {
      PacketUtil.sendPacket(
          player,
          PacketPlayOutSetSlotHandle.createNew(
              HotbarRewriter.PLAYER_WINDOW,
              HotbarRewriter.HOTBAR_FIRST_SLOT + i,
              hotbar.get(i).clone()));
    }
  }
}
