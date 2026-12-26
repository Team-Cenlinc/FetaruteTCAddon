package org.fetarute.fetaruteTCAddon.inspector;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;
import java.util.random.RandomGenerator;
import org.fetarute.fetaruteTCAddon.company.api.InspectorRename;
import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.drive.crew.CallReason;
import org.fetarute.fetaruteTCAddon.drive.crew.CallResult;
import org.fetarute.fetaruteTCAddon.drive.crew.CallerRole;
import org.fetarute.fetaruteTCAddon.drive.crew.CrewDuty;
import org.fetarute.fetaruteTCAddon.drive.crew.InspectorScore;
import org.fetarute.fetaruteTCAddon.drive.crew.InspectorShift;
import org.fetarute.fetaruteTCAddon.drive.crew.SignallerLink;
import org.fetarute.fetaruteTCAddon.drive.crew.SiteExaminer;
import org.fetarute.fetaruteTCAddon.drive.driver.score.ScoreRules;
import org.fetarute.fetaruteTCAddon.drive.inventory.ClientClock;
import org.fetarute.fetaruteTCAddon.drive.inventory.UseClicks;
import org.fetarute.fetaruteTCAddon.interlink.ServerIdentity;

/**
 * 列检员：守车库，在列车出库前沿车检查。一次只办一列，由系统排给空闲的人；没人值守时一切照旧。
 *
 * <p>流程：提前出库 → 走到车头设防护 → 检查点亮起，逐个按住敲、听声音、自己判断、就地处置 → 回车头撤防护并结算。列检员只能把“放行”变成“暂不放行”：
 * 过了计划时刻防护还没撤，由系统代撤。一切只在内存里，重启与重载即下岗，车按原样出库。只在主线程调用。
 */
public final class InspectorService {

  /** 上岗权限。 */
  public static final String PERMISSION = "fetarute.inspector";

  /**
   * 按住动作的右键包隔多久没来算松手：按住时客户端每 4 tick 重发，隔 6 tick 没来算松开（与车掌的发车铃同一门槛）。时刻一律按 {@link ClientClock}
   * 的读数，网络抖动、丢包重传让包挤在一起到，也不会把按住拆成松手。
   */
  static final long RELEASE_GAP_MILLIS = UseClicks.RELEASE_GAP_TICKS * ClientClock.MILLIS_PER_TICK;

  /** 手上没车时多久问一次下一班：查时刻表不便宜，每秒问太勤。 */
  static final Duration REQUEST_RETRY = Duration.ofSeconds(5);

  /** 车头离记下的位置超过这么多格，算这列车已开走。 */
  static final double TRAIN_LEFT_BLOCKS = 8.0;

  /** 风管漏风的提示隔多久一次。 */
  static final Duration LEAK_PERIOD = Duration.ofSeconds(2);

  /** 下岗要在这么久内按两次，免得误按。 */
  static final Duration OFF_CONFIRM = Duration.ofSeconds(3);

  /** 两次呼叫信号员的最短间隔。 */
  static final Duration CALL_COOLDOWN = Duration.ofSeconds(10);

  /** 聊天提示、顶部倒计时和服务端判定共用的答题时限。 */
  static final int QUIZ_SECONDS = 15;

  /** 上岗的结果。 */
  public enum DutyStart {
    STARTED,
    DISABLED,
    NO_PERMISSION,
    CHEST_UNSAFE,
    ALREADY_ON_DUTY,
    BUSY_DRIVER,
    BUSY_GUARD,
    BUSY_SIGNALLER,
    BUSY_STATION_MASTER,
    NOT_AT_DEPOT;

    String key() {
      return name().toLowerCase(Locale.ROOT).replace('_', '-');
    }
  }

  /** 手里拿的工具。 */
  enum Tool {
    HAMMER,
    TREAT
  }

  /** 上岗与下岗的通知：快捷栏、侧边栏、标记由模块外壳收拾。 */
  interface DutyListener {
    DutyListener NONE =
        new DutyListener() {
          @Override
          public void started(UUID player) {}

          @Override
          public void ended(UUID player) {}
        };

    /** 在交出快捷栏之前确认 TC 收放车已被禁止；失败时不建立班次。 */
    default boolean secure(UUID player) {
      return true;
    }

    void started(UUID player);

    void ended(UUID player);
  }

  /**
   * 给 {@code /fta inspector status} 的一行。
   *
   * @param player 玩家名
   * @param depot 车库代码
   * @param trains 亲手检完的车
   * @param train 当前这一列的车次；没有时为空串
   */
  public record DutyStatus(String player, String depot, int trains, String train) {}

  /**
   * 给 {@code /fta inspector depots} 的一行。
   *
   * @param depot 车库代码
   * @param tracks 可作业的股道号
   * @param inspectors 在岗人数
   */
  public record DepotStatus(String depot, List<Integer> tracks, int inspectors) {
    public DepotStatus {
      tracks = tracks == null ? List.of() : List.copyOf(tracks);
    }
  }

  private enum Stage {
    /** 票已出，车还没出来。 */
    REQUESTED,
    /** 车已到，等列检员设防护。 */
    ASSIGNED,
    /** 防护设着。 */
    PROTECTED
  }

  static final int RETURN_SECONDS = 120;

  private static final class Job {
    final Optional<UUID> ticket;
    final Optional<Object> returnIdentity;
    Instant nextConflictCheck = Instant.MIN;
    final String tripCode;
    final String track;
    final Instant deadline;
    Stage stage = Stage.REQUESTED;
    String trainName;
    InspectorWorld.Train train;
    InspectorWorld.Spot assignedHead;
    WorkOrder order;
    boolean guided;

    Job(
        Optional<UUID> ticket,
        Optional<Object> returnIdentity,
        String tripCode,
        String track,
        Instant deadline) {
      this.ticket = ticket;
      this.tripCode = tripCode;
      this.track = track;
      this.deadline = deadline;
      this.returnIdentity = returnIdentity;
    }
  }

  private static final class Hold {
    final Tool tool;
    final int index;

    /** 按下与最近一个右键包的时刻：客户端时钟的读数（毫秒）。 */
    final long startedAt;

    long lastSeen;
    int beats;
    boolean done;

    Hold(Tool tool, int index, long now) {
      this.tool = tool;
      this.index = index;
      this.startedAt = now;
      this.lastSeen = now;
    }
  }

  /**
   * 撤防护后的复盘：检查点按结果亮一阵，用检车锤点一下可以再听这个点真实的声音。
   *
   * @param spots 检查点位置
   * @param verdicts 每个点的结果
   * @param sounds 每个点真实的敲击声
   * @param until 亮到几点
   */
  private record Review(
      List<InspectorWorld.Spot> spots,
      List<WorkOrder.Verdict> verdicts,
      List<KnockSound> sounds,
      Instant until) {}

  /** 听音题编号随题更换，旧聊天按钮不能提交下一题。 */
  private record Quiz(UUID id, KnockSound sound, Instant deadline) {}

  private static final class Duty {
    final UUID player;
    final String name;
    final String depot;
    List<InspectorWorld.Track> tracks;

    /** 派车前建立忽略大小写的索引，避免逐车扫描全部股道。 */
    final Set<String> nodes = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);

    final Instant since;
    Instant awaySince;

    /** 只暂存被回库让单的待生成出库工单。原票仍由调度按表执行，不撤票也不重发。 */
    Optional<Job> pendingDeparture = Optional.empty();

    Instant restUntil;
    Instant nextQuizAt;
    Quiz quiz;
    int incomplete;
    int faults;
    int detected;
    int paidLocal;
    int paidRepair;
    int quizRight;
    Instant nextLeakAt;
    Job job;
    Hold hold;
    Optional<ReturnPreview> preview = Optional.empty();
    Instant lastKnock = Instant.MIN;
    Review review;

    /** 复盘时最近一个右键包的时刻（客户端时钟）；没有时为 -1。 */
    long replayLastSeen = -1L;

    int replayIndex = -1;
    long rosterRevision;
    int trains;
    int knocked;
    int faultsHandled;
    int missedPoints;
    int missedFaults;
    int falseCalls;
    int protectionTimeouts;
    int missedTrains;

    Duty(UUID player, String name, String depot, List<InspectorWorld.Track> tracks, Instant since) {
      this.player = player;
      this.name = name;
      this.depot = depot;
      setTracks(tracks);
      this.since = since;
      this.nextQuizAt = since.plusSeconds(60);
    }

    void setTracks(List<InspectorWorld.Track> next) {
      tracks = List.copyOf(next);
      nodes.clear();
      tracks.forEach(track -> nodes.add(track.node()));
    }

    InspectorShift.Counts counts() {
      return new InspectorShift.Counts(
          trains,
          knocked,
          faultsHandled,
          missedPoints,
          missedFaults,
          falseCalls,
          protectionTimeouts,
          missedTrains,
          incomplete,
          faults,
          detected,
          paidLocal,
          paidRepair,
          quizRight);
    }
  }

  private final InspectorWorld world;
  private final Supplier<InspectorConfig> config;
  private final Supplier<Instant> clock;
  private final InspectorMessenger messenger;
  private final RandomGenerator random;
  private SiteExaminer examiner = SiteExaminer.NONE;
  private Consumer<String> returnReleased = name -> {};
  private final Map<String, Instant> nextRequest = new HashMap<>();

  private InspectorDepotRepository.Snapshot roster =
      new InspectorDepotRepository.Snapshot(0, Set.of());

  /** 仅暴露不可变名单。命令可据此移除已拆牌、已不在图上的旧记录。 */
  public InspectorDepotRepository.Snapshot roster() {
    return roster;
  }

  /** 只接纳更高版本。保留在办工单的原车库范围，待工单结束再切换，避免作业中途触发离岗。 */
  public void applyRoster(InspectorDepotRepository.Snapshot next) {
    if (next.revision() > roster.revision()) {
      roster = next;
    }
  }

  /** 管理命令从现有车库节点提取整库和单股道候选，不访问数据库。 */
  public List<String> depotCandidates() {
    return world.depotTracks().stream()
        .flatMap(track -> java.util.stream.Stream.of(depotOf(track.node()), track.node()))
        .map(key -> key.toUpperCase(java.util.Locale.ROOT))
        .distinct()
        .sorted()
        .toList();
  }

  /** 列检是否开启且至少登记了一处作业地点。 */
  public boolean available() {
    InspectorConfig settings = config.get();
    return settings.enabled() && !roster.selectors().isEmpty();
  }

  /** 与站长共用考官接口，由许可证服务管理临时授权和考试到期。 */
  public void setExaminer(SiteExaminer next) {
    examiner = next == null ? SiteExaminer.NONE : next;
  }

  private final Map<UUID, Duty> duties = new LinkedHashMap<>();
  private final Map<UUID, Instant> offPressed = new HashMap<>();
  private final Map<UUID, Instant> lastCall = new HashMap<>();
  private Function<UUID, Optional<CrewDuty.Role>> crewBusy = player -> Optional.empty();
  private InspectorShift.Settlement settlement = InspectorShift.Settlement.NONE;
  private SignallerLink signallerLink = SignallerLink.NONE;
  private DutyListener dutyListener = DutyListener.NONE;
  private ToLongFunction<UUID> clientClock;
  private Predicate<UUID> pendingInput = player -> false;

  InspectorService(
      InspectorWorld world,
      Supplier<InspectorConfig> config,
      Supplier<Instant> clock,
      InspectorMessenger messenger,
      RandomGenerator random) {
    this.world = Objects.requireNonNull(world, "world");
    this.config = Objects.requireNonNull(config, "config");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.messenger = Objects.requireNonNull(messenger, "messenger");
    this.random = Objects.requireNonNull(random, "random");
    this.clientClock = player -> this.clock.get().toEpochMilli();
  }

  /** 按客户端时钟量按住时长。采样前确认主线程已处理读数之前到达的工具包。 */
  void setClientClock(ToLongFunction<UUID> next, Predicate<UUID> pending) {
    this.clientClock = Objects.requireNonNull(next);
    this.pendingInput = Objects.requireNonNull(pending);
  }

  /** 接上在岗登记：别的岗位在岗时不能上岗。 */
  public void setCrewBusy(Function<UUID, Optional<CrewDuty.Role>> busy) {
    this.crewBusy = busy == null ? player -> Optional.empty() : busy;
  }

  /** 回库工单结束后唤醒该车的下一轮信号重评估。回收和释放占用仍由调度执行。 */
  public void setReturnReleased(Consumer<String> listener) {
    returnReleased = java.util.Objects.requireNonNull(listener);
  }

  /** 接上下岗结算；{@code null} 表示不结算。 */
  public void setSettlement(InspectorShift.Settlement next) {
    this.settlement = next == null ? InspectorShift.Settlement.NONE : next;
  }

  /** 接上信号员；{@code null} 表示没有信号员模块。 */
  public void setSignallerLink(SignallerLink link) {
    this.signallerLink = link == null ? SignallerLink.NONE : link;
  }

  void setDutyListener(DutyListener listener) {
    this.dutyListener = listener == null ? DutyListener.NONE : listener;
  }

  // ---- 对外查询 ----

  /** 玩家是否在当列检员。 */
  public boolean onDuty(UUID player) {
    return player != null && duties.containsKey(player);
  }

  /** 预览和实际写牌前均检查，值守期间禁止更换所属车库的运营商段。 */
  public boolean onDutyAt(String operator) {
    String key = Operator.codeKey(operator);
    return duties.values().stream()
        .anyMatch(
            duty -> key.equals(Operator.codeKey(duty.depot.substring(0, duty.depot.indexOf(':')))));
  }

  /** 仅在整笔改码提交成功后更新本服名单。异步返回的旧快照仍由版本号拦截。 */
  public void afterOperatorRename(InspectorRename change) {
    String server = ServerIdentity.id().orElse("");
    Optional.ofNullable(change.rosters().get(server)).ifPresent(this::applyRoster);
    change.tracks().ifPresent(tracks -> world.replaceReturnTracks(tracks.values()));
  }

  /** 无人当班时跳过高频采样与显示刷新。 */
  public boolean hasDuties() {
    return !duties.isEmpty();
  }

  /** 在岗的玩家。 */
  public Set<UUID> onDutyPlayers() {
    return Set.copyOf(duties.keySet());
  }

  /**
   * 这列车此刻是否仍受防护。车库出车侧据此扣车；到达防护时限即放行，独立于下次巡检何时结算。
   *
   * @param trainName 列车名（大小写不敏感）
   * @return 未到时限且已设防护时返回 true
   */
  public boolean protecting(String trainName) {
    if (trainName == null) {
      return false;
    }
    Instant now = clock.get();
    InspectorConfig settings = config.get();
    for (Duty duty : duties.values()) {
      if (duty.job != null
          && duty.job.stage == Stage.PROTECTED
          && duty.job.returnIdentity.isEmpty()
          && trainName.equalsIgnoreCase(duty.job.trainName)
          && now.isBefore(protectionDeadline(duty.job, settings))) {
        return true;
      }
    }
    return false;
  }

  /** 各列检员的概况。 */
  public List<DutyStatus> status() {
    List<DutyStatus> out = new ArrayList<>();
    for (Duty duty : duties.values()) {
      out.add(
          new DutyStatus(
              duty.name, duty.depot, duty.trains, duty.job == null ? "" : duty.job.tripCode));
    }
    return out;
  }

  /** 当前配置下可作业的车库。 */
  public List<DepotStatus> depots() {
    Map<String, List<Integer>> tracks = new LinkedHashMap<>();
    for (InspectorWorld.Track track : world.depotTracks()) {
      if (roster.accepts(track.node())) {
        tracks.computeIfAbsent(depotOf(track.node()), key -> new ArrayList<>()).add(track.number());
      }
    }
    List<DepotStatus> out = new ArrayList<>();
    tracks.forEach(
        (depot, numbers) -> {
          numbers.sort(Comparator.naturalOrder());
          long inspectors = duties.values().stream().filter(d -> d.depot.equals(depot)).count();
          out.add(new DepotStatus(depot, numbers, (int) inspectors));
        });
    return out;
  }

  private List<InspectorWorld.Track> tracksAt(String depot, List<InspectorWorld.Track> available) {
    return available.stream()
        .filter(
            track -> depotOf(track.node()).equalsIgnoreCase(depot) && roster.accepts(track.node()))
        .toList();
  }

  /** 节点写法去掉股道号，就是车库代码。 */
  static String depotOf(String node) {
    int colon = node.lastIndexOf(':');
    return colon <= 0 ? node : node.substring(0, colon);
  }

  // ---- 上岗与下岗 ----

  /** 在玩家附近的可作业车库上岗；结果直接告诉玩家。 */
  public DutyStart startDuty(UUID player, String name, boolean permitted) {
    return startAt(player, name, permitted, Optional.empty());
  }

  /** 指定车库时仅允许在该车库范围内上岗。 */
  DutyStart startAt(UUID player, String name, boolean permitted, Optional<String> target) {
    DutyStart result = tryStart(player, name, permitted, target);
    if (result != DutyStart.STARTED) {
      messenger.send(player, "inspector.duty.start." + result.key(), Map.of());
    }
    return result;
  }

  private DutyStart tryStart(UUID player, String name, boolean permitted, Optional<String> target) {
    InspectorConfig settings = config.get();
    if (!settings.enabled()) {
      return DutyStart.DISABLED;
    }
    if (!permitted) {
      return DutyStart.NO_PERMISSION;
    }
    if (duties.containsKey(player)) {
      return DutyStart.ALREADY_ON_DUTY;
    }
    Optional<CrewDuty.Role> busy = crewBusy.apply(player);
    if (busy.isPresent()) {
      return switch (busy.get()) {
        case DRIVER -> DutyStart.BUSY_DRIVER;
        case GUARD -> DutyStart.BUSY_GUARD;
        case SIGNALLER -> DutyStart.BUSY_SIGNALLER;
        default -> DutyStart.BUSY_STATION_MASTER;
      };
    }
    Optional<InspectorWorld.PlayerSpot> spot = world.player(player);
    if (spot.isEmpty()) {
      return DutyStart.NOT_AT_DEPOT;
    }
    List<InspectorWorld.Track> availableTracks = world.depotTracks();
    Optional<InspectorWorld.Track> nearest =
        availableTracks.stream()
            .filter(
                track -> target.isEmpty() || target.get().equalsIgnoreCase(depotOf(track.node())))
            .filter(track -> roster.accepts(track.node()))
            .filter(
                track -> track.spot().distance(spot.get().feet()) <= settings.depotRangeBlocks())
            .min(Comparator.comparingDouble(track -> track.spot().distance(spot.get().feet())));
    if (nearest.isEmpty()) {
      return DutyStart.NOT_AT_DEPOT;
    }
    String depot = depotOf(nearest.get().node());
    List<InspectorWorld.Track> tracks = tracksAt(depot, availableTracks);
    Duty duty = new Duty(player, name, depot, tracks, clock.get());
    duty.rosterRevision = roster.revision();
    if (!dutyListener.secure(player)) {
      return DutyStart.CHEST_UNSAFE;
    }
    duties.put(player, duty);
    messenger.alert(player, "inspector.duty.started", Map.of("depot", depot));
    examiner.onDutyStarted(player, depot, duty.since);
    dutyListener.started(player);
    if (examiner.practicing(player)) {
      messenger.send(player, "inspector.lesson.start", Map.of());
    } else if (!examiner.examining(player)) {
      messenger.tip(player, InspectorMessenger.Tip.ON_DUTY);
    }
    return DutyStart.STARTED;
  }

  /** 下岗；不在岗时返回 false。手上的这一列不结算，车按原样出库。 */
  public boolean endDuty(UUID player, InspectorShift.EndReason reason) {
    Duty duty = duties.remove(player);
    if (duty == null) {
      return false;
    }
    dropJob(duty);
    offPressed.remove(player);
    lastCall.remove(player);
    dutyListener.ended(player);
    messenger.send(
        player,
        reason == InspectorShift.EndReason.EXAM && examiner.practicing(player)
            ? "inspector.duty.ended.practice"
            : "inspector.duty.ended." + reason.name().toLowerCase(Locale.ROOT).replace('_', '-'),
        Map.of());
    settlement.settle(
        new InspectorShift(
            duty.player,
            duty.name,
            duty.depot,
            duty.since,
            clock.get(),
            duty.counts(),
            reason,
            examiner.examining(player),
            examiner.practicing(player)));
    examiner.onDutyEnded(player);
    return true;
  }

  /** 下岗键：按一次等确认，{@link #OFF_CONFIRM} 内再按一次才下岗。 */
  public void pressOff(UUID player) {
    if (!duties.containsKey(player)) {
      return;
    }
    Instant now = clock.get();
    Instant until = offPressed.get(player);
    if (until != null && now.isBefore(until)) {
      endDuty(player, InspectorShift.EndReason.OFF_DUTY);
      return;
    }
    offPressed.put(player, now.plus(OFF_CONFIRM));
  }

  /** 菜单上的下岗键此刻是否在等确认。 */
  boolean offConfirming(UUID player) {
    Instant until = offPressed.get(player);
    return until != null && clock.get().isBefore(until);
  }

  public void playerQuit(UUID player) {
    endDuty(player, InspectorShift.EndReason.QUIT);
  }

  public void playerIncapacitated(UUID player) {
    endDuty(player, InspectorShift.EndReason.INCAPACITATED);
  }

  /** 所有列检员下岗。 */
  public void shutdown() {
    for (UUID player : List.copyOf(duties.keySet())) {
      endDuty(player, InspectorShift.EndReason.SHUTDOWN);
    }
  }

  /** 提前结束休息，下一拍就排下一列。 */
  public void next(UUID player) {
    Duty duty = duties.get(player);
    if (duty == null) {
      messenger.send(player, "inspector.command.not-on-duty", Map.of());
      return;
    }
    if (duty.job != null) {
      messenger.cue(player, "inspector.cue.has-train", Map.of());
      return;
    }
    // 只有刚结算、确实在休息的人可以提前请求一次，连续按键不能绕开同库节流。
    if (duty.restUntil != null && clock.get().isBefore(duty.restUntil)) {
      nextRequest.remove(duty.depot);
      duty.review = null;
    }
    duty.restUntil = null;
    messenger.cue(player, "inspector.cue.next", Map.of());
  }

  // ---- 巡检（每秒） ----

  /** 每秒一次：离岗判定、推进手上的这一列、给空闲的人排下一列。 */
  public void tick() {
    if (duties.isEmpty()) {
      return;
    }
    Instant now = clock.get();
    InspectorConfig settings = config.get();
    if (!settings.enabled()) {
      shutdown();
      return;
    }
    for (Duty duty : List.copyOf(duties.values())) {
      if (duty.job == null && duty.rosterRevision != roster.revision()) {
        List<InspectorWorld.Track> tracks = tracksAt(duty.depot, world.depotTracks());
        if (tracks.isEmpty()) {
          messenger.send(duty.player, "inspector.duty.removed", Map.of("depot", duty.depot));
          endDuty(duty.player, InspectorShift.EndReason.OFF_DUTY);
          continue;
        }
        duty.setTracks(tracks);
        duty.rosterRevision = roster.revision();
      }
      if (!checkPresence(duty, settings, now)) {
        continue;
      }
      if (duty.review != null && !now.isBefore(duty.review.until())) {
        duty.review = null;
      }
      if (duty.job != null) {
        advanceJob(duty, settings, now);
        // 本轮已处理过列车，即使它消失或免检也等下一轮再派。
        continue;
      }
      if (duty.quiz != null && !now.isBefore(duty.quiz.deadline())) {
        finishQuiz(duty, SiteExaminer.Event.SIM_MISSED, now);
      }
      if (duty.job == null && duty.awaySince == null && duty.quiz == null) {
        requestNext(duty, settings, now);
        if (duty.job == null
            && duty.review == null
            && !examiner.examining(duty.player)
            && !now.isBefore(duty.nextQuizAt)) {
          drill(duty.player);
        }
      }
    }
  }

  /** 人还在车库吗；离开过久就下岗并返回 false。 */
  private boolean checkPresence(Duty duty, InspectorConfig settings, Instant now) {
    Optional<InspectorWorld.PlayerSpot> spot = world.player(duty.player);
    if (spot.isEmpty()) {
      endDuty(duty.player, InspectorShift.EndReason.QUIT);
      return false;
    }
    if (!spot.get().alive()) {
      endDuty(duty.player, InspectorShift.EndReason.INCAPACITATED);
      return false;
    }
    boolean here =
        duty.tracks.stream()
            .anyMatch(
                track -> track.spot().distance(spot.get().feet()) <= settings.depotRangeBlocks());
    if (here) {
      if (duty.awaySince != null) {
        duty.awaySince = null;
        messenger.cue(duty.player, "inspector.duty.back", Map.of());
      }
      return true;
    }
    if (duty.awaySince == null) {
      duty.awaySince = now;
      messenger.alert(
          duty.player,
          "inspector.duty.away",
          Map.of("grace", String.valueOf(settings.graceSeconds())));
    } else if (Duration.between(duty.awaySince, now).toSeconds() >= settings.graceSeconds()) {
      endDuty(duty.player, InspectorShift.EndReason.LEFT_DEPOT);
      return false;
    }
    return true;
  }

  /** 值守期间换轨事件的快速过滤。仅登记并开放试点的目标需要进一步核验。 */
  public boolean watchesReturn(String track) {
    return track != null && !track.isEmpty() && world.returnTrack(track) && roster.accepts(track);
  }

  /** 优先给空闲同事。只有别道的待生成票能让单，生成与巡检之间的时间差由实体查询兜底。 */
  private Optional<Duty> receiver(String track, InspectorConfig settings, Instant now) {
    Optional<Duty> waiting = Optional.empty();
    for (Duty duty : duties.values()) {
      Job job = duty.job != null ? duty.job : duty.pendingDeparture.orElse(null);
      if (!duty.nodes.contains(track)
          || (job != null
              && (job.stage != Stage.REQUESTED
                  || job.track.equalsIgnoreCase(track)
                  || job.ticket.isEmpty()
                  || world.heldTrain(job.ticket.get()).isPresent()))
          || duty.quiz != null
          || duty.awaySince != null
          || (duty.restUntil != null && now.isBefore(duty.restUntil))
          || world
              .player(duty.player)
              .filter(InspectorWorld.PlayerSpot::alive)
              .filter(
                  player ->
                      duty.tracks.stream()
                          .anyMatch(
                              t ->
                                  t.node().equalsIgnoreCase(track)
                                      && t.spot().distance(player.feet())
                                          <= settings.depotRangeBlocks()))
              .isEmpty()) {
        continue;
      }
      if (job == null) {
        return Optional.of(duty);
      }
      waiting = Optional.of(duty);
    }
    return waiting;
  }

  /** 仅为减速预判保留一份短期预测，不持有实体，也不参与真正接单。 */
  private record ReturnPreview(String name, String track, Instant refreshAt, Instant until) {}

  /** 预判能否接车。每个候选人最多缓存一列，五秒内复用排班预测，正式停车仍须重新核验。 */
  public boolean canReceiveReturn(String name, String track, Object identity) {
    if (identity == null || !available() || !watchesReturn(track)) {
      return false;
    }
    InspectorConfig settings = config.get();
    Instant now = clock.get();
    var selected = receiver(track, settings, now);
    if (selected.isEmpty()) {
      return false;
    }
    Duty duty = selected.get();
    var preview =
        duty.preview
            .filter(
                p ->
                    p.name().equals(name) && p.track().equals(track) && now.isBefore(p.refreshAt()))
            .orElseGet(
                () -> {
                  Instant until = returnDeadline(name, track, identity, now, settings).orElse(now);
                  var next = new ReturnPreview(name, track, now.plus(REQUEST_RETRY), until);
                  duty.preview = Optional.of(next);
                  return next;
                });
    return settings.pointsFor(secondsUntil(preview.until(), now)) > 0
        && world.returnClear(name, track, identity, now);
  }

  /** 回库窗口由出入库计划共同决定，预测缺失或不足以作业时不接车。 */
  private Optional<Instant> returnDeadline(
      String name, String track, Object identity, Instant now, InspectorConfig settings) {
    Instant limit = now.plusSeconds(RETURN_SECONDS);
    return world
        .returnUntil(name, track, identity, now, limit)
        .filter(until -> !until.isAfter(limit) && settings.pointsFor(secondsUntil(until, now)) > 0);
  }

  /** 回库只接实体首次到达的车。接车前先按岗位与股道筛选，再做一次预测，最长两分钟。 后续信号周期只续办原车，防护不延长回收时间。后车临近时撤单，不计漏检。 */
  public boolean holdReturn(
      String name, String track, Object identity, java.util.function.BooleanSupplier mayStart) {
    if (identity == null || duties.isEmpty() || !world.returnTrack(track)) {
      return false;
    }
    Instant now = clock.get();
    for (Duty duty : duties.values()) {
      Job job = duty.job;
      if (job == null || job.returnIdentity.isEmpty() || !job.track.equalsIgnoreCase(track)) {
        continue;
      }
      if (job.returnIdentity.get() != identity || !name.equalsIgnoreCase(job.trainName)) {
        return false;
      }
      if (!now.isBefore(job.deadline)) {
        advanceJob(duty, config.get(), now);
        return false;
      }
      return keepReturn(duty, job, now);
    }
    if (!available() || !roster.accepts(track)) {
      return false;
    }
    InspectorConfig settings = config.get();
    Optional<Duty> receiver = receiver(track, settings, now);
    if (receiver.isEmpty() || !mayStart.getAsBoolean()) {
      return false;
    }
    Duty duty = receiver.get();
    duty.preview = Optional.empty();
    var deadline = returnDeadline(name, track, identity, now, settings);
    if (deadline.isEmpty()) {
      return false;
    }
    Instant until = deadline.get();
    Optional<InspectorWorld.Train> train = world.train(name, Optional.of(identity));
    if (train.isEmpty()) {
      return false;
    }
    Job job = new Job(Optional.empty(), Optional.of(identity), train.get().label(), track, until);
    job.nextConflictCheck = now.plusSeconds(1);
    if (duty.job != null) {
      duty.pendingDeparture = Optional.of(duty.job);
    }
    duty.job = job;
    try {
      assign(duty, job, name, settings, now, train);
      return duty.job == job;
    } catch (RuntimeException failure) {
      dropJob(duty);
      throw failure;
    }
  }

  /** 巡检与调度共用同一个检查窗口。调度信号可能合并多拍，巡检仍须及时撤单，且每秒最多查一次在途车。 */
  private boolean keepReturn(Duty duty, Job job, Instant now) {
    if (duty.awaySince == null) {
      if (now.isBefore(job.nextConflictCheck)) {
        return true;
      }
      try {
        if (world.returnClear(job.trainName, job.track, job.returnIdentity.orElseThrow(), now)) {
          job.nextConflictCheck = now.plusSeconds(1);
          return true;
        }
      } catch (RuntimeException failure) {
        dropJob(duty);
        throw failure;
      }
    }
    dropJob(duty);
    messenger.alert(duty.player, "inspector.job.return-cancelled", Map.of("train", job.tripCode));
    return false;
  }

  private void advanceJob(Duty duty, InspectorConfig settings, Instant now) {
    Job job = duty.job;
    if (job.returnIdentity.isPresent()
        && now.isBefore(job.deadline)
        && !keepReturn(duty, job, now)) {
      return;
    }
    switch (job.stage) {
      case REQUESTED -> {
        Optional<String> train = job.ticket.flatMap(world::heldTrain);
        if (train.isPresent()) {
          assign(
              duty, job, train.get(), settings, now, world.train(train.get(), job.returnIdentity));
        } else if (!now.isBefore(job.deadline)) {
          // 票出了，车一直没出来（闭塞、车队上限）：这一列不用办了
          dropJob(duty);
        }
      }
      case ASSIGNED -> {
        if (refreshJobTrain(duty, job) && !now.isBefore(job.deadline)) {
          duty.missedTrains++;
          examiner.onEvent(duty.player, SiteExaminer.Event.INCOMPLETE);
          dropJob(duty);
          messenger.alert(
              duty.player,
              job.returnIdentity.isPresent()
                  ? "inspector.job.return-missed"
                  : "inspector.job.missed",
              Map.of("train", job.tripCode));
        }
      }
      case PROTECTED -> {
        if (!expireProtection(duty, job, settings, now)) {
          refreshJobTrain(duty, job);
        }
      }
    }
  }

  /** 读取当前车头，按初次接车的位置判断列车是否仍在股道上。列车消失或移出时作废工单，释放防护且不计分。 */
  private boolean refreshJobTrain(Duty duty, Job job) {
    Optional<InspectorWorld.Train> current = world.train(job.trainName, job.returnIdentity);
    if (current.isPresent()
        && job.assignedHead.distance(current.get().head()) <= TRAIN_LEFT_BLOCKS) {
      job.train = current.get();
      return true;
    }
    dropJob(duty);
    if (job.stage == Stage.PROTECTED) {
      messenger.alert(duty.player, "inspector.job.gone", Map.of("train", job.tripCode));
    }
    return false;
  }

  private static Instant protectionDeadline(Job job, InspectorConfig settings) {
    return job.returnIdentity.isPresent()
        ? job.deadline
        : job.deadline.plusSeconds(settings.protectionOverrunSeconds());
  }

  /** 到时限时结束工单；车还在股道上才按系统代撤计分。巡检、采样与按键共用。 */
  private boolean expireProtection(Duty duty, Job job, InspectorConfig settings, Instant now) {
    if (now.isBefore(protectionDeadline(job, settings))) {
      return false;
    }
    if (refreshJobTrain(duty, job)) {
      duty.protectionTimeouts++;
      settle(duty, job, true, settings, now);
      messenger.alert(duty.player, "inspector.job.timed-out", Map.of("train", job.tripCode));
    }
    return true;
  }

  private void assign(
      Duty duty,
      Job job,
      String trainName,
      InspectorConfig settings,
      Instant now,
      Optional<InspectorWorld.Train> train) {
    if (settings.pointsFor(secondsUntil(job.deadline, now)) <= 0) {
      dropJob(duty);
      messenger.send(duty.player, "inspector.job.exempt", Map.of("train", job.tripCode));
      return;
    }
    if (train.isEmpty()
        || InspectionPoint.layout(train.get(), settings).size() < settings.minPoints()) {
      dropJob(duty);
      return;
    }
    job.trainName = trainName;
    job.train = train.get();
    job.assignedHead = job.train.head();
    job.stage = Stage.ASSIGNED;
    duty.review = null;
    job.guided = duty.trains == 0 && examiner.practicing(duty.player);
    if (job.guided) {
      messenger.send(duty.player, "inspector.lesson.protect", Map.of());
    } else {
      messenger.tip(duty.player, InspectorMessenger.Tip.PROTECT);
    }
    messenger.alert(
        duty.player,
        job.returnIdentity.isPresent() ? "inspector.job.return-assigned" : "inspector.job.assigned",
        Map.of("train", job.tripCode, "track", trackNumber(job.track)));
  }

  /** 先撤下工单，再通知调度。尚未正式接车和提前出库的工单均不触发回库唤醒。 */
  private void dropJob(Duty duty) {
    Job released = duty.job;
    duty.job = null;
    duty.hold = null;
    if (released != null
        && released.returnIdentity.isPresent()
        && released.stage != Stage.REQUESTED) {
      returnReleased.accept(released.trainName);
    }
  }

  private void requestNext(Duty duty, InspectorConfig settings, Instant now) {
    if (duty.restUntil != null && now.isBefore(duty.restUntil)) {
      return;
    }
    if (duty.pendingDeparture.isPresent()) {
      Job pending = duty.pendingDeparture.get();
      duty.pendingDeparture = Optional.empty();
      if (now.isBefore(pending.deadline) && duty.nodes.contains(pending.track)) {
        duty.job = pending;
        advanceJob(duty, settings, now);
        return;
      }
    }
    Instant retry = nextRequest.get(duty.depot);
    if (retry != null && now.isBefore(retry)) {
      return;
    }
    nextRequest.put(duty.depot, now.plus(REQUEST_RETRY));
    InspectorWorld.Early early =
        world.requestEarly(
            duty.nodes::contains, now, Duration.ofSeconds(settings.earlySpawnSeconds()));
    if (early.outcome() == InspectorWorld.EarlyOutcome.ISSUED && early.ticket() != null) {
      duty.job =
          new Job(
              Optional.of(early.ticket()),
              Optional.empty(),
              early.tripCode(),
              early.track(),
              early.departure());
    }
  }

  // ---- 采样（按住的动作） ----

  /** 每 2 tick 一次：按住的动作走进度、发声；松手结算；近处的漏风提示。 */
  public void sample() {
    if (duties.isEmpty()) {
      return;
    }
    Instant now = clock.get();
    InspectorConfig settings = config.get();
    for (Duty duty : duties.values()) {
      Job job = duty.job;
      if (job != null
          && job.stage == Stage.PROTECTED
          && expireProtection(duty, job, settings, now)) {
        continue;
      }
      if (duty.hold != null) {
        // 先取时钟再查待处理数。若顺序颠倒，网络线程可能在两次读取间交付整批续按。
        long at = clientClock.applyAsLong(duty.player);
        if (!pendingInput.test(duty.player)) {
          advanceHold(duty, settings, at, now, at - duty.hold.lastSeen > RELEASE_GAP_MILLIS);
        }
      }
      leakCue(duty, settings, now);
    }
  }

  /** 显式松手或切换工具时结算旧动作。只认已收到的续按时长，不能借切槽延长处置或越过回收期限。 */
  void releaseTool(UUID player) {
    Duty duty = duties.get(player);
    if (duty == null || duty.hold == null || duty.job == null) {
      return;
    }
    Instant now = clock.get();
    InspectorConfig settings = config.get();
    if (!expireProtection(duty, duty.job, settings, now)) {
      advanceHold(duty, settings, duty.hold.lastSeen, now, true);
    }
  }

  private void advanceHold(
      Duty duty, InspectorConfig settings, long now, Instant serverNow, boolean released) {
    Hold hold = duty.hold;
    Job job = duty.job;
    if (job == null || job.order == null) {
      duty.hold = null;
      return;
    }
    WorkOrder.Entry entry = job.order.entries().get(hold.index);
    // 点到实体时通常没有独立松手包。等待重发的时间不能算进实际按住的时长。
    long heldMillis = hold.lastSeen - hold.startedAt;
    if (hold.tool == Tool.HAMMER) {
      if (!hold.done) {
        int beat = (int) Math.min(settings.knockSeconds() - 1L, (now - hold.startedAt) / 1000L);
        if (!released && hold.beats <= beat) {
          soundBeat(duty, entry, beat, serverNow);
        }
        if (heldMillis >= settings.knockSeconds() * 1000L) {
          hold.done = true;
          if (!entry.knocked()) {
            job.order.knock(hold.index);
            if (job.guided) {
              messenger.send(
                  duty.player, "inspector.lesson." + entry.sound().key(), durations(settings));
            }
            messenger.cue(
                duty.player,
                "inspector.cue.knocked",
                Map.of(
                    "knocked",
                    String.valueOf(job.order.knockedCount()),
                    "total",
                    String.valueOf(job.order.size())));
          }
        }
      }
    } else if (!hold.done && heldMillis >= settings.repairSeconds() * 1000L) {
      hold.done = true;
      job.order.treat(hold.index, WorkOrder.Treatment.REPAIR);
      messenger.cue(duty.player, "inspector.cue.repaired", Map.of());
    } else if (!hold.done && released && heldMillis >= settings.localSeconds() * 1000L) {
      hold.done = true;
      job.order.treat(hold.index, WorkOrder.Treatment.LOCAL);
      messenger.cue(duty.player, "inspector.cue.treated", Map.of());
    }
    if (released) {
      if (!hold.done) {
        messenger.cue(
            duty.player,
            hold.tool == Tool.HAMMER ? "inspector.cue.short-knock" : "inspector.cue.short-treat",
            durations(settings));
      }
      duty.hold = null;
    }
  }

  private void leakCue(Duty duty, InspectorConfig settings, Instant now) {
    Job job = duty.job;
    if (job == null || job.order == null || settings.leakRangeBlocks() <= 0.0) {
      return;
    }
    if (duty.nextLeakAt != null && now.isBefore(duty.nextLeakAt)) {
      return;
    }
    duty.nextLeakAt = now.plus(LEAK_PERIOD);
    Optional<InspectorWorld.PlayerSpot> spot = world.player(duty.player);
    if (spot.isEmpty()) {
      return;
    }
    for (WorkOrder.Entry entry : job.order.entries()) {
      if (entry.fault().filter(fault -> fault == Fault.AIR_LEAK).isPresent()
          && entry.treatment() == WorkOrder.Treatment.NONE
          && entry.point().spot().distance(spot.get().feet()) <= settings.leakRangeBlocks()) {
        messenger.leak(duty.player, entry.point().spot());
      }
    }
  }

  // ---- 按键 ----

  /** 防护键：休息时与 next 共用提前结束逻辑；有车时只在车头附近设、撤防护。 */
  public void pressProtection(UUID player) {
    Duty duty = duties.get(player);
    if (duty == null) {
      return;
    }
    Job job = duty.job;
    if (job == null && duty.restUntil != null && clock.get().isBefore(duty.restUntil)) {
      next(player);
      return;
    }
    if (job == null || job.stage == Stage.REQUESTED) {
      messenger.cue(player, "inspector.cue.no-train", Map.of());
      return;
    }
    InspectorConfig settings = config.get();
    Instant now = clock.get();
    if ((job.stage == Stage.PROTECTED && expireProtection(duty, job, settings, now))
        || !refreshJobTrain(duty, job)) {
      return;
    }
    Optional<InspectorWorld.PlayerSpot> spot = world.player(player);
    double distance =
        spot.map(found -> job.train.head().distance(found.feet())).orElse(Double.POSITIVE_INFINITY);
    if (distance > settings.protectionRangeBlocks()) {
      messenger.cue(
          player,
          "inspector.cue.go-head",
          Map.of("blocks", String.valueOf(Math.round(Math.min(distance, 9999.0)))));
      return;
    }
    if (job.stage == Stage.ASSIGNED) {
      setProtection(duty, job, settings, now);
    } else {
      settle(duty, job, false, settings, now);
    }
  }

  private void setProtection(Duty duty, Job job, InspectorConfig settings, Instant now) {
    List<InspectionPoint> pool = InspectionPoint.layout(job.train, settings);
    if (pool.size() < settings.minPoints()) {
      dropJob(duty);
      return;
    }
    int points = settings.pointsFor(secondsUntil(job.deadline, now));
    if (points <= 0) {
      // 走到车头时已来不及检查：这一列放行，算没赶上
      duty.missedTrains++;
      examiner.onEvent(duty.player, SiteExaminer.Event.INCOMPLETE);
      dropJob(duty);
      messenger.alert(
          duty.player,
          job.returnIdentity.isPresent() ? "inspector.job.return-missed" : "inspector.job.too-late",
          Map.of("train", job.tripCode));
      return;
    }
    job.order =
        job.guided
            ? WorkOrder.lesson(pool, points, settings.minPoints())
            : WorkOrder.draw(pool, points, settings.faultRate(), settings.generalRatio(), random);
    job.stage = Stage.PROTECTED;
    if (job.guided) {
      messenger.send(duty.player, "inspector.lesson.knock", durations(settings));
    } else {
      messenger.tip(duty.player, InspectorMessenger.Tip.KNOCK);
    }
    messenger.cue(
        duty.player, "inspector.cue.protected", Map.of("total", String.valueOf(job.order.size())));
  }

  /** 教学与实际按键共用配置，改时长无需同时修改语言文件。 */
  private static Map<String, String> durations(InspectorConfig settings) {
    return Map.of(
        "knock",
        String.valueOf(settings.knockSeconds()),
        "local",
        String.valueOf(settings.localSeconds()),
        "repair",
        String.valueOf(settings.repairSeconds()));
  }

  /** 撤防护后结算这一列，开始休息，列车交回调度。 */
  private void settle(Duty duty, Job job, boolean timedOut, InspectorConfig settings, Instant now) {
    WorkOrder.Tally tally = job.order.tally(timedOut);
    if (!timedOut) {
      if (tally.missedPoints() == 0) {
        duty.trains++;
        duty.paidLocal += tally.local();
        duty.paidRepair += tally.repair();
      } else {
        duty.incomplete++;
        messenger.send(duty.player, "inspector.job.incomplete", Map.of());
      }
    }
    for (WorkOrder.Entry entry : job.order.entries()) {
      if (entry.fault().isPresent() && (!timedOut || entry.knocked())) {
        duty.faults++;
        if (entry.treatment() != WorkOrder.Treatment.NONE) {
          duty.detected++;
        }
      }
    }
    duty.knocked += tally.knocked();
    duty.faultsHandled += tally.handled();
    duty.missedPoints += tally.missedPoints();
    duty.missedFaults += tally.missedFaults();
    duty.falseCalls += tally.falseCalls();
    duty.restUntil = now.plusSeconds(settings.restSeconds());
    if (settings.reviewSeconds() > 0) {
      List<WorkOrder.Entry> entries = job.order.entries();
      duty.review =
          new Review(
              job.order.spots(),
              job.order.verdicts(timedOut),
              entries.stream().map(WorkOrder.Entry::sound).toList(),
              now.plusSeconds(settings.reviewSeconds()));
      duty.replayLastSeen = -1L;
      duty.replayIndex = -1;
      messenger.tip(duty.player, InspectorMessenger.Tip.REVIEW);
    }
    dropJob(duty);
    if (tally.missedFaults() + tally.falseCalls() > 0) {
      examiner.onEvent(duty.player, SiteExaminer.Event.MISTAKE);
    }
    examiner.onEvent(
        duty.player,
        timedOut || tally.missedPoints() > 0
            ? SiteExaminer.Event.INCOMPLETE
            : SiteExaminer.Event.COMPLETED);
    messenger.send(
        duty.player,
        "inspector.job.settled",
        Map.of(
            "train",
            job.tripCode,
            "handled",
            String.valueOf(tally.handled()),
            "missed-points",
            String.valueOf(tally.missedPoints()),
            "missed-faults",
            String.valueOf(tally.missedFaults()),
            "false-calls",
            String.valueOf(tally.falseCalls())));
  }

  /**
   * 右键工具：每收到一个右键包调一次。同一个点、同一个工具连着来算按住，换点或隔久了算新按下。
   *
   * @param player 玩家
   * @param tool 工具
   * @param point 点到的发包点击范围对应单上的序号；点到车厢或空气时为空，改按视线找
   * @param at 收到这个右键包时客户端时钟的读数（毫秒）
   */
  void use(UUID player, Tool tool, OptionalInt point, long at) {
    Duty duty = duties.get(player);
    if (duty == null) {
      return;
    }
    Job job = duty.job;
    if ((job == null || job.order == null) && reviewing(duty)) {
      replay(duty, tool, point, at);
      return;
    }
    if (job == null || job.order == null) {
      messenger.cue(player, "inspector.cue.need-protection", Map.of());
      return;
    }
    InspectorConfig settings = config.get();
    if (expireProtection(duty, job, settings, clock.get())) {
      return;
    }
    long now = at;
    if (duty.hold != null && now - duty.hold.lastSeen > RELEASE_GAP_MILLIS) {
      advanceHold(duty, settings, now, clock.get(), true);
    }
    Hold hold = duty.hold;
    boolean live = hold != null && hold.tool == tool;
    OptionalInt target = point;
    if (target.isEmpty()) {
      if (live) {
        // 同一次右键既报了点到实体又报了用物品；按住时准星略偏也不算换点
        target = OptionalInt.of(hold.index);
      } else {
        target = sightTarget(duty, job.order.spots(), settings);
      }
    }
    if (target.isEmpty()) {
      messenger.cue(player, "inspector.cue.aim", Map.of());
      return;
    }
    int index = target.getAsInt();
    if (index < 0 || index >= job.order.size()) {
      return;
    }
    WorkOrder.Entry entry = job.order.entries().get(index);
    // 点击箱只在客户端存在，原版不会替它校验距离。按住后准星可偏移，但人必须仍在点位附近。
    if ((point.isPresent() || live) && !withinReach(player, entry.point().spot(), settings)) {
      duty.hold = null;
      messenger.cue(player, "inspector.cue.too-far", Map.of());
      return;
    }
    if (live && hold.index == index) {
      hold.lastSeen = Math.max(hold.lastSeen, now);
      return;
    }
    if (tool == Tool.TREAT && !entry.knocked()) {
      messenger.cue(player, "inspector.cue.knock-first", Map.of());
      return;
    }
    if (tool == Tool.TREAT && entry.treatment() != WorkOrder.Treatment.NONE) {
      messenger.cue(player, "inspector.cue.already-treated", Map.of());
      return;
    }
    duty.hold = new Hold(tool, index, now);
    if (tool == Tool.HAMMER) {
      soundBeat(duty, entry, 0, clock.get());
    }
  }

  /** 和车掌发车铃一样，按服务端间隔发声。只响当前一拍，不补播积压的旧拍和粒子。 */
  private void soundBeat(Duty duty, WorkOrder.Entry entry, int beat, Instant now) {
    if (now.isBefore(duty.lastKnock.plusMillis(beat == 0 ? 200L : 1000L))) {
      return;
    }
    duty.hold.beats = beat + 1;
    duty.lastKnock = now;
    messenger.knock(duty.player, entry.point().spot(), entry.sound());
  }

  private boolean reviewing(Duty duty) {
    return duty.review != null && clock.get().isBefore(duty.review.until());
  }

  /** 复盘时用检车锤点一下：再听一次这个点真实的声音。按住不连响，松手再点才响。 */
  private void replay(Duty duty, Tool tool, OptionalInt point, long now) {
    if (tool != Tool.HAMMER) {
      messenger.cue(duty.player, "inspector.cue.reviewing", Map.of());
      return;
    }
    Review review = duty.review;
    boolean live =
        duty.replayLastSeen >= 0L
            && duty.replayIndex >= 0
            && now - duty.replayLastSeen <= RELEASE_GAP_MILLIS;
    OptionalInt target = point;
    if (target.isEmpty()) {
      target =
          live ? OptionalInt.of(duty.replayIndex) : sightTarget(duty, review.spots(), config.get());
    }
    if (target.isEmpty()) {
      messenger.cue(duty.player, "inspector.cue.aim", Map.of());
      return;
    }
    int index = target.getAsInt();
    if (index < 0 || index >= review.spots().size()) {
      return;
    }
    duty.replayLastSeen = now;
    if (live && index == duty.replayIndex) {
      return;
    }
    duty.replayIndex = index;
    messenger.knock(duty.player, review.spots().get(index), review.sounds().get(index));
  }

  /** 直接命中和续按只校验当前点的点击范围，跨世界、离线或死亡时不能继续作业。 */
  private boolean withinReach(UUID player, InspectorWorld.Spot point, InspectorConfig settings) {
    return world
        .player(player)
        .filter(InspectorWorld.PlayerSpot::alive)
        .filter(spot -> InspectionPoint.withinReach(spot.eye(), point, settings))
        .isPresent();
  }

  private OptionalInt sightTarget(
      Duty duty, List<InspectorWorld.Spot> spots, InspectorConfig settings) {
    return world
        .player(duty.player)
        .filter(InspectorWorld.PlayerSpot::alive)
        .map(player -> WorkOrder.inSight(spots, player, settings))
        .orElseGet(OptionalInt::empty);
  }

  /** 空闲时出一道限时听音题。考试从考官发起，普通值守首次等一分钟，往后每五分钟一次。 */
  public boolean drill(UUID player) {
    Duty duty = duties.get(player);
    if (duty == null
        || duty.awaySince != null
        || duty.job != null
        || duty.quiz != null
        || reviewing(duty)) {
      return false;
    }
    Optional<InspectorWorld.PlayerSpot> spot = world.player(player);
    if (spot.isEmpty()) {
      return false;
    }
    KnockSound[] sounds = KnockSound.values();
    KnockSound sound = sounds[random.nextInt(sounds.length)];
    UUID id = UUID.randomUUID();
    duty.quiz = new Quiz(id, sound, clock.get().plusSeconds(QUIZ_SECONDS));
    messenger.quiz(player, id, sound, spot.get().feet());
    return true;
  }

  /** 只接受当前题的首次回答；到期后点击按超时处理。 */
  public void answer(UUID player, String question, String answer) {
    Duty duty = duties.get(player);
    if (duty == null || duty.quiz == null || !duty.quiz.id().toString().equals(question)) {
      return;
    }
    Instant now = clock.get();
    SiteExaminer.Event result =
        duty.quiz.sound().key().equals(answer)
            ? SiteExaminer.Event.SIM_RIGHT
            : SiteExaminer.Event.SIM_WRONG;
    finishQuiz(
        duty, now.isBefore(duty.quiz.deadline()) ? result : SiteExaminer.Event.SIM_MISSED, now);
  }

  private void finishQuiz(Duty duty, SiteExaminer.Event result, Instant now) {
    KnockSound correct = duty.quiz.sound();
    duty.quiz = null;
    if (result == SiteExaminer.Event.SIM_RIGHT && !examiner.examining(duty.player)) {
      duty.quizRight++;
    }
    duty.nextQuizAt = now.plusSeconds(300);
    String feedback =
        switch (result) {
          case SIM_RIGHT -> "inspector.quiz.right";
          case SIM_MISSED -> "inspector.quiz.timeout";
          default -> "inspector.quiz.wrong";
        };
    messenger.quizResult(duty.player, feedback, correct);
    examiner.onEvent(duty.player, result);
  }

  // ---- 呼叫信号员 ----

  /** 能就哪列车呼叫：手上这一列。 */
  public Optional<String> callTarget(UUID player) {
    Duty duty = duties.get(player);
    return duty == null || duty.job == null
        ? Optional.empty()
        : Optional.ofNullable(duty.job.trainName);
  }

  /** 列检员所在的车库（呼叫对话框标题用）。 */
  public Optional<String> depotName(UUID player) {
    return Optional.ofNullable(duties.get(player)).map(duty -> duty.depot);
  }

  /**
   * 就当前工单呼叫信号员。选原因期间列车可能已出库，提交时重新核对，以免把呼叫送给上一列车。
   *
   * @param player 呼叫者
   * @param trainName 打开呼叫对话框时的列车名
   * @param reason 呼叫原因
   */
  public void call(UUID player, String trainName, CallReason reason) {
    Duty duty = duties.get(player);
    if (duty == null) {
      messenger.send(player, "inspector.command.not-on-duty", Map.of());
      return;
    }
    Job job = duty.job;
    if (job == null || job.trainName == null || !job.trainName.equalsIgnoreCase(trainName)) {
      messenger.send(player, "inspector.call.no-train", Map.of());
      return;
    }
    Instant now = clock.get();
    Instant last = lastCall.get(player);
    if (last != null && now.isBefore(last.plus(CALL_COOLDOWN))) {
      messenger.send(player, "inspector.call.cooldown", Map.of());
      return;
    }
    lastCall.put(player, now);
    CallResult result = signallerLink.call(player, CallerRole.INSPECTOR, job.trainName, reason);
    Map<String, String> values = new HashMap<>(result.values());
    values.put("train", job.tripCode);
    messenger.send(player, result.key("inspector.call"), values);
  }

  // ---- 显示 ----

  /** 快捷栏此刻的样子；不在岗时为空。 */
  Optional<InspectorDisplay.View> view(UUID player) {
    Duty duty = duties.get(player);
    if (duty == null) {
      return Optional.empty();
    }
    return Optional.of(
        new InspectorDisplay.View(duty.job != null && duty.job.stage == Stage.PROTECTED));
  }

  /** 侧边栏与 Boss 栏的内容；不在岗时为空。 */
  Optional<InspectorDisplay.Snapshot> snapshot(UUID player) {
    Duty duty = duties.get(player);
    if (duty == null) {
      return Optional.empty();
    }
    Instant now = clock.get();
    InspectorConfig settings = config.get();
    Optional<InspectorDisplay.TrainRow> current = Optional.empty();
    if (duty.job != null) {
      Job job = duty.job;
      current =
          Optional.of(
              new InspectorDisplay.TrainRow(
                  job.tripCode,
                  trackNumber(job.track),
                  stateOf(job),
                  job.returnIdentity.isPresent(),
                  secondsUntil(job.deadline, now),
                  job.order == null ? 0 : job.order.knockedCount(),
                  job.order == null ? 0 : job.order.size()));
    }
    long rest = duty.restUntil == null ? 0 : remainingSeconds(duty.restUntil, now);
    ScoreRules.Result score = InspectorScore.evaluate(duty.counts());
    return Optional.of(
        new InspectorDisplay.Snapshot(
            duty.depot,
            examiner.progress(player),
            duty.quiz == null ? 0 : remainingSeconds(duty.quiz.deadline(), now),
            current,
            holdingOf(duty, settings),
            rest,
            settings.restSeconds(),
            duty.trains,
            score.points(),
            score.grade().name(),
            duty.review == null ? 0 : remainingSeconds(duty.review.until(), now)));
  }

  /** 界面倒计时不足一秒也显示一秒，过期即归零。出库派单的时间预算仍按整秒向下取整。 */
  private static long remainingSeconds(Instant deadline, Instant now) {
    return Math.max(0L, Math.ceilDiv(Duration.between(now, deadline).toMillis(), 1000L));
  }

  private static InspectorDisplay.State stateOf(Job job) {
    return switch (job.stage) {
      case REQUESTED -> InspectorDisplay.State.WAITING_TRAIN;
      case ASSIGNED -> InspectorDisplay.State.GO_PROTECT;
      case PROTECTED -> {
        if (job.guided) {
          for (WorkOrder.Entry entry : job.order.entries()) {
            if (entry.knocked()
                && entry.treatment() == WorkOrder.Treatment.NONE
                && entry.fault().isPresent()) {
              yield entry.sound() == KnockSound.LOOSE
                  ? InspectorDisplay.State.LEARN_LOCAL
                  : InspectorDisplay.State.LEARN_REPAIR;
            }
          }
        }
        yield job.order.knockedCount() >= job.order.size()
            ? InspectorDisplay.State.GO_WITHDRAW
            : InspectorDisplay.State.INSPECTING;
      }
    };
  }

  /** 只显示已收到的续按时长，避免松手判定的宽限期提前亮出“可以松手”。 */
  private static Optional<InspectorDisplay.Holding> holdingOf(Duty duty, InspectorConfig settings) {
    Hold hold = duty.hold;
    if (hold == null || hold.done) {
      return Optional.empty();
    }
    long millis = hold.lastSeen - hold.startedAt;
    if (hold.tool == Tool.HAMMER) {
      return progress("hold-knock", millis, settings.knockSeconds());
    }
    if (duty.job.guided) {
      KnockSound sound = duty.job.order.entries().get(hold.index).sound();
      if (sound == KnockSound.DAMAGED) {
        return progress("hold-repair", millis, settings.repairSeconds());
      }
      if (sound == KnockSound.LOOSE && millis >= settings.localSeconds() * 1000L) {
        return progress("release-local", millis, settings.repairSeconds());
      }
    }
    if (millis < settings.localSeconds() * 1000L) {
      return progress("hold-local", millis, settings.localSeconds());
    }
    return progress("choose-repair", millis, settings.repairSeconds());
  }

  /** 只在现有 HUD 刷新时计算倒计时，不另开定时任务。 */
  private static Optional<InspectorDisplay.Holding> progress(String key, long millis, int seconds) {
    long total = seconds * 1000L;
    return Optional.of(
        new InspectorDisplay.Holding(
            key, Math.max(0L, total - millis + 999L) / 1000L, fraction(millis, total)));
  }

  private static float fraction(long value, long total) {
    return total <= 0L ? 1.0f : Math.max(0.0f, Math.min(1.0f, value / (float) total));
  }

  /** 复盘时要画的检查点；不在复盘时为空。手上已排到下一列的车时不再复盘。 */
  Optional<List<InspectorDisplay.PointMark>> reviewMarks(UUID player) {
    Duty duty = duties.get(player);
    if (duty == null || !reviewing(duty) || (duty.job != null && duty.job.train != null)) {
      return Optional.empty();
    }
    Review review = duty.review;
    List<InspectorDisplay.PointMark> points = new ArrayList<>(review.spots().size());
    for (int i = 0; i < review.spots().size(); i++) {
      points.add(
          new InspectorDisplay.PointMark(
              i, review.spots().get(i), reviewState(review.verdicts().get(i))));
    }
    return Optional.of(points);
  }

  private static InspectorDisplay.PointState reviewState(WorkOrder.Verdict verdict) {
    return switch (verdict) {
      case RIGHT -> InspectorDisplay.PointState.RIGHT;
      case MISSED_FAULT -> InspectorDisplay.PointState.MISSED;
      case FALSE_CALL -> InspectorDisplay.PointState.FALSE_CALL;
      case SKIPPED -> InspectorDisplay.PointState.SKIPPED;
    };
  }

  /** 要画的标记；手上没车时为空。 */
  Optional<InspectorDisplay.Marks> marks(UUID player) {
    Duty duty = duties.get(player);
    if (duty == null || duty.job == null || duty.job.train == null) {
      return Optional.empty();
    }
    Job job = duty.job;
    List<InspectorDisplay.PointMark> points = new ArrayList<>();
    if (job.order != null) {
      List<WorkOrder.Entry> entries = job.order.entries();
      for (int i = 0; i < entries.size(); i++) {
        points.add(
            new InspectorDisplay.PointMark(
                i, entries.get(i).point().spot(), pointState(duty, entries.get(i), i)));
      }
    }
    InspectorWorld.Train train = job.train;
    return Optional.of(
        new InspectorDisplay.Marks(
            job.trainName,
            train.head(),
            train.forwardX(),
            train.forwardZ(),
            job.stage == Stage.ASSIGNED,
            points));
  }

  private InspectorDisplay.PointState pointState(Duty duty, WorkOrder.Entry entry, int index) {
    Hold hold = duty.hold;
    if (hold != null && hold.index == index && hold.tool == Tool.TREAT && !hold.done) {
      return InspectorDisplay.PointState.REPAIRING;
    }
    if (entry.treatment() != WorkOrder.Treatment.NONE) {
      return InspectorDisplay.PointState.TREATED;
    }
    return entry.knocked()
        ? InspectorDisplay.PointState.KNOCKED
        : InspectorDisplay.PointState.PENDING;
  }

  private static long secondsUntil(Instant when, Instant now) {
    return Duration.between(now, when).toSeconds();
  }

  /** 节点写法的末段（股道号）。 */
  private static String trackNumber(String node) {
    int colon = node == null ? -1 : node.lastIndexOf(':');
    return colon < 0 ? String.valueOf(node) : node.substring(colon + 1);
  }
}
