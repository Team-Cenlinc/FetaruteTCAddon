package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.stream.Collectors;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.scheduler.BukkitTask;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.GraphWorker;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.control.EdgeOverrideRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.SpeedLimitRamp;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SectionIndication;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyClaim;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
import org.fetarute.fetaruteTCAddon.interlink.ServerIdentity;

/** 自动选段可同时监督互不相交的区间，手工试验独占调试入口。预览只读，共享准入均须通过实车核验。 */
public final class SectionDiagnostics {
  private record Selection(Optional<String> server, UUID world, NodeId from, NodeId to) {}

  private final FetaruteTCAddon plugin;
  private final Map<SectionAutoPilot.Candidate, Long> cooling = new HashMap<>();
  private Optional<BukkitTask> discovery = Optional.empty();

  /** 读取当前配置，重载后不沿用上一轮的控制条件。 */
  private boolean supportsCbtc() {
    return plugin.getConfigManager().current().runtimeSettings().supportsCbtc();
  }

  private long scans;
  private long surveys;

  /** 正式共享区的跟驰列车，按逻辑车名归一化。旁路推演和限速试验不会写入。 */
  public Set<String> followingTrains() {
    return traffic.isEmpty() ? Set.of() : traffic.get().followers();
  }

  /** 信号楼按车读取车序与跟驰距离，禁止以推演帧替代正式许可。 */
  public Optional<SectionIndication> indication(String train) {
    return traffic.flatMap(active -> active.indication(train));
  }

  /** 仅供进路提示和呼叫判定使用，不改变实际占用和信号。 */
  public boolean sharedClaim(String train, OccupancyClaim claim) {
    return traffic.filter(active -> active.sharedClaim(train, claim)).isPresent();
  }

  /** 共享区间有实占或待恢复封锁时，禁止改写相应的节点身份。 */
  public boolean usesNodes(java.util.function.Predicate<String> affected) {
    return protectedNodes().stream().anyMatch(affected);
  }

  /** 与重编码共用不可变名单。冻结、重启恢复时即使没有普通占用仍禁止施工。 */
  public java.util.List<String> protectedNodes() {
    return traffic.map(SectionTraffic::protectedNodes).orElseGet(java.util.List::of);
  }

  /** 只接收已封锁并保留原图的完整改轨通知，不清除既有封锁。 */
  public void trackEdited(RailGraphService.TrackEdit edit) {
    for (var session : sessions) {
      session.scope.completed(edit);
    }
  }

  /** 扫描只排队一次。已有监督时把扫描放在本拍全部实车复核之后，避免吞掉续权预算。 */
  private void requestDiscovery() {
    if (discovery.isEmpty() || current != null || traffic.isEmpty() || !supportsCbtc()) {
      return;
    }
    if (sessions.isEmpty()) {
      discover(new TrainObservations.Budget(System.nanoTime(), System::nanoTime));
    } else {
      pendingDiscovery = true;
    }
  }

  private void discover(TrainObservations.Budget budget) {
    if (!sessions.isEmpty()
        && (sessions.stream().anyMatch(session -> !session.sharing) || budget.expired())) {
      return;
    }
    var sender = plugin.getServer().getConsoleSender();
    if (!authorizedPilot(sender)) {
      return;
    }
    long now = System.nanoTime();
    cooling.values().removeIf(until -> now >= until);
    try {
      scans++;
      SectionAutoPilot.discover(plugin, cooling.keySet(), budget)
          .ifPresent(
              candidate -> {
                cooling.put(candidate, now + 30_000_000_000L);
                World world = plugin.getServer().getWorld(candidate.world());
                if (world == null) {
                  return;
                }
                var choice =
                    new Selection(
                        ServerIdentity.id(), candidate.world(), candidate.from(), candidate.to());
                var session = new Session(sender, world, choice, true);
                session.automatic = true;
                try {
                  session.start();
                } catch (RuntimeException | LinkageError error) {
                  remove(session);
                  throw error;
                }
                surveys++;
                plugin.getLoggerManager().info("CBTC_AUTO_SURVEY " + candidate);
              });
    } catch (RuntimeException | LinkageError unavailable) {
      plugin.getLoggerManager().debug("CBTC_AUTO_SKIP " + unavailable);
    }
  }

  private final Map<UUID, Selection> selections = new HashMap<>();
  // 仅手工试验有命令所有者。不可变快照让同一轮中的交接、改轨或失效只影响本区。
  private volatile Session current;
  private volatile List<Session> sessions = List.of();
  private Optional<BukkitTask> supervisor = Optional.empty();
  private boolean pendingDiscovery;

  private void register(Session session) {
    var next = new java.util.ArrayList<>(sessions);
    next.add(session);
    sessions = List.copyOf(next);
    if (supervisor.isEmpty()) {
      supervisor =
          Optional.of(plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L));
    }
  }

  private void remove(Session session) {
    if (session == current) {
      current = null;
    }
    if (session.closed) {
      return;
    }
    session.closed = true;
    sessions = sessions.stream().filter(item -> item != session).toList();
    if (sessions.isEmpty()) {
      var previous = supervisor;
      supervisor = Optional.empty();
      pendingDiscovery = false;
      previous.ifPresent(task -> session.release(task::cancel));
    }
    session.close();
  }

  /** 每拍只有一个截止时间。全部区间的轨道事件先扣除，逐段采集和下发，后段不能重新取得 2 ms。 */
  private void tick() {
    long begin = System.nanoTime();
    var snapshot = sessions;
    for (var session : snapshot) {
      session.eventCost = session.survey == null ? 0 : session.survey.watch().drainEventNanos();
      begin -= session.eventCost;
    }
    var budget = new TrainObservations.Budget(begin, System::nanoTime);
    for (var session : snapshot) {
      if (!session.closed) {
        session.sample(budget);
      }
    }
    if (pendingDiscovery && discovery.isPresent() && current == null) {
      pendingDiscovery = false;
      discover(budget);
    }
  }

  private Optional<SectionTraffic> traffic = Optional.empty();

  /** 正式调度启动水合前先恢复封锁。默认启动低频扫描，已有封锁禁止自动接管。 */
  public void restore(
      org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchService runtime) {
    if (plugin.getOccupancyManager() instanceof SimpleOccupancyManager manager) {
      traffic = Optional.of(new SectionTraffic(plugin, manager, runtime));
      startDiscovery();
    }
  }

  /** 同时至多一个扫描任务。恢复扫描不改动现有会话、实占或重启封锁。 */
  private void startDiscovery() {
    if (discovery.isEmpty()) {
      discovery =
          Optional.of(
              plugin
                  .getServer()
                  .getScheduler()
                  .runTaskTimer(plugin, this::requestDiscovery, 40L, 20L));
      plugin.getLoggerManager().info("CBTC_AUTO_READY 自动选段已启用，已有封锁须人工核验");
    }
  }

  public SectionDiagnostics(FetaruteTCAddon plugin) {
    this.plugin = Objects.requireNonNull(plugin, "plugin");
  }

  /** 调试棒沿用原有两点查询；只在内存记住最后一对，不额外写玩家 PDC。 */
  public void select(Player player, NodeId from, NodeId to) {
    selections.put(
        player.getUniqueId(),
        new Selection(ServerIdentity.id(), player.getWorld().getUID(), from, to));
  }

  public void leave(UUID player) {
    selections.remove(player);
    if (current != null && current.owner.filter(player::equals).isPresent()) {
      stop();
    }
  }

  /** 重载或停服时丢弃全部诊断。停服可能不在主线程，不访问世界或编组。 */
  public void stop() {
    for (var session : sessions) {
      remove(session);
    }
    if (current != null) {
      remove(current);
    }
  }

  /** 停服时撤销共享资格并等待封锁记录同步，普通 clear 无需等待后台任务。 */
  public void shutdown() {
    stop();
    discovery.ifPresent(BukkitTask::cancel);
    discovery = Optional.empty();
    cooling.clear();
    traffic.ifPresent(SectionTraffic::finish);
  }

  private void tell(CommandSender player, String key, Map<String, String> args) {
    player.sendMessage(
        plugin.getLocaleManager().component("command.graph.block-section." + key, args));
  }

  /** P4 只读试用。控制台必须显式指定已加载的世界；玩家只能选择所在世界，不能抢占已有会话。 */
  public void pilot(CommandSender sender, String worldName, NodeId from, NodeId to) {
    if (!authorizedPilot(sender)) {
      return;
    }
    if (!sessions.isEmpty() || current != null) {
      tell(sender, "busy", Map.of());
      return;
    }
    World world = plugin.getServer().getWorld(worldName);
    if (world == null || sender instanceof Player player && player.getWorld() != world) {
      sender.sendMessage(plugin.getLocaleManager().component("command.graph.no-world"));
      return;
    }
    begin(sender, world, new Selection(ServerIdentity.id(), world.getUID(), from, to), true);
  }

  private boolean authorizedPilot(CommandSender sender) {
    return (sender instanceof Player || sender == plugin.getServer().getConsoleSender())
        && sender.hasPermission("fetarute.admin")
        && sender.hasPermission("fetarute.graph.query");
  }

  private void begin(CommandSender sender, World world, Selection choice, boolean pilot) {
    try {
      current = new Session(sender, world, choice, pilot);
      current.start();
      tell(sender, "working", Map.of());
    } catch (RuntimeException | LinkageError error) {
      failed(sender, error);
    }
  }

  /** 参数由 Cloud 的固定子命令提供。仅创建者可更改其会话，管理员可提前清除。 */
  public void execute(CommandSender player, String action) {
    if (action.equals("auto")) {
      if (authorizedPilot(player)) {
        if (traffic.isEmpty() || !supportsCbtc()) {
          tell(player, "control-unavailable", Map.of());
          return;
        }
        startDiscovery();
        tell(player, "auto-ready", Map.of());
      }
      return;
    }
    if (!(player instanceof Player)
        && (!(action.equals("info") || action.equals("clear")) || !authorizedPilot(player))) {
      return;
    }
    try {
      if (current == null
          && !sessions.isEmpty()
          && !action.equals("info")
          && !(action.equals("clear") && authorizedPilot(player))) {
        tell(player, "busy", Map.of());
        return;
      }
      if (current != null
          && !current.ownedBy(player)
          && !(action.equals("clear") && player.hasPermission("fetarute.admin"))) {
        tell(player, "busy", Map.of());
        return;
      }
      if (action.equals("clear")) {
        boolean pause = discovery.isPresent() && authorizedPilot(player);
        if (pause) {
          discovery.orElseThrow().cancel();
          discovery = Optional.empty();
          cooling.clear();
          plugin.getLoggerManager().info("CBTC_AUTO_PAUSED 自动选段已暂停");
        }
        stop();
        tell(player, pause ? "auto-paused" : "cleared", Map.of());
        return;
      }
      if (action.equals("preview")) {
        if (!(player instanceof Player selecting)) {
          return;
        }
        var choice = selections.get(selecting.getUniqueId());
        if (choice == null
            || !choice.server.equals(ServerIdentity.id())
            || !choice.world.equals(selecting.getWorld().getUID())) {
          tell(player, "select", Map.of());
          return;
        }
        if (current != null && current.plan == null) {
          tell(player, "working", Map.of());
          return;
        }
        stop();
        begin(player, selecting.getWorld(), choice, false);
        return;
      }
      if (current == null) {
        if (action.equals("info") && traffic.isPresent() && authorizedPilot(player)) {
          String status = discovery.isEmpty() ? "PAUSED" : supportsCbtc() ? "READY" : "DISABLED";
          player.sendMessage(
              "CBTC_AUTO_"
                  + status
                  + " mode="
                  + traffic.orElseThrow().mode()
                  + " scans="
                  + scans
                  + " surveys="
                  + surveys
                  + (sessions.isEmpty()
                      ? ""
                      : " sessions="
                          + sessions.size()
                          + " sharing="
                          + sessions.stream()
                              .filter(s -> s.sharing && s.zone.orElseThrow().live())
                              .count()));
          return;
        }
        tell(player, "select", Map.of());
        return;
      }
      var budget = new TrainObservations.Budget(System.nanoTime(), System::nanoTime);
      current.validate(player, budget);
      if (current.readyAt == 0) {
        tell(player, "working", Map.of());
        return;
      }
      if (action.equals("info") || current.replay != null) {
        if (!action.equals("info") && !action.equals(current.mode)) {
          tell(player, "active", Map.of("mode", current.mode));
        }
        current.info(player, budget);
      } else {
        current.observe(player, action);
      }
    } catch (TrainObservations.BudgetExceeded exceeded) {
      if (current != null && !action.equals("info")) {
        current.skipBudget(exceeded);
      }
      tell(player, "unavailable", Map.of());
    } catch (RuntimeException | LinkageError e) {
      failed(player, e);
    }
  }

  /** 手动确认和自动接管共用同一入口。已有恢复记录时也必须重新通过完整踏勘与同一组实体核验。 */
  public void share(CommandSender sender) {
    var session = current;
    boolean started = false;
    try {
      started =
          tryShare(
              session, sender, new TrainObservations.Budget(System.nanoTime(), System::nanoTime));
    } catch (TrainObservations.BudgetExceeded exceeded) {
      if (session != null) {
        session.skipBudget(exceeded);
      }
    }
    tell(sender, started ? "share-started" : "share-unavailable", Map.of());
  }

  /** 自动接管只记录正式共享和交接，避免逐次重试在同一拍内渲染命令回执。 */
  private boolean tryShare(Session session, CommandSender sender, TrainObservations.Budget budget) {
    if (!authorizedPilot(sender)
        || session == null
        || !session.ownedBy(sender)
        || traffic.isEmpty()
        || !session.pilot
        || session.controlling
        || session.sharing) {
      return false;
    }
    try {
      if (!session.armMoving(sender, budget)) {
        return false;
      }
      session.controlling = false;
      var ranges = session.ranges.orElseThrow();
      var batch = ranges.current().orElseThrow();
      var proposal =
          SectionRoster.create(
              session.choice.server().orElse(""),
              session.choice.world(),
              session.plan,
              ranges.measuredEnds(),
              batch);
      if ((session.automatic || !traffic.orElseThrow().occupied())
          && batch.grants().getFirst().train().tail() > proposal.ends().get(proposal.exit() - 1)) {
        throw new IllegalArgumentException("section-exit");
      }
      var active = traffic.orElseThrow();
      var cabs = active.admit(batch, session.observations, budget);
      session.zone =
          Optional.of(
              active.arm(
                  proposal, session.plan.path(), batch.version(), budget, cabs, session.automatic));
      session.sharing = true;
      budget.check();
      return true;
    } catch (TrainObservations.BudgetExceeded exceeded) {
      throw exceeded;
    } catch (IllegalArgumentException | IllegalStateException ex) {
      return false;
    }
  }

  /** 仅在创建者持有的分段会话上升级为封闭试验。重新确认不得沿用旧授权；命令本身不写速度。 */
  public void moving(CommandSender sender) {
    var session = current;
    if (!authorizedPilot(sender) || !supportsCbtc()) {
      tell(sender, "control-unavailable", Map.of());
      return;
    }
    try {
      if (session == null
          || session.sharing
          || traffic.filter(SectionTraffic::occupied).isPresent()
          || !session.ownedBy(sender)
          || !session.armMoving(
              sender, new TrainObservations.Budget(System.nanoTime(), System::nanoTime))) {
        tell(sender, "moving-refused", Map.of());
        return;
      }
      plugin.getLoggerManager().info("CBTC 移动授权限速开始 " + sender.getName() + " " + session.choice);
      tell(sender, "moving-started", Map.of());
    } catch (TrainObservations.BudgetExceeded exceeded) {
      tell(sender, "moving-refused", Map.of());
    } catch (RuntimeException | LinkageError error) {
      failed(sender, error);
    }
  }

  /** 管理员在已准备好的监督会话中点名。本命令不会等待列车出现，也不会沿用旧试验。 */
  public void brake(Player player, String name) {
    if (!authorizedPilot(player) || !supportsCbtc()) {
      tell(player, "control-unavailable", Map.of());
      return;
    }
    try {
      if (current == null
          || traffic.filter(SectionTraffic::occupied).isPresent()
          || current.pilot
          || !current.ownedBy(player)
          || !current.arm(player, name)) {
        tell(player, "trial-refused", Map.of());
      }
    } catch (TrainObservations.BudgetExceeded exceeded) {
      tell(player, "trial-refused", Map.of());
    } catch (RuntimeException | LinkageError error) {
      failed(player, error);
    }
  }

  private void failed(CommandSender player, Throwable error) {
    if (current != null) {
      remove(current);
    }
    Throwable cause =
        error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
    if (!(cause instanceof IllegalArgumentException || cause instanceof IllegalStateException)) {
      plugin.getLoggerManager().warn("CBTC 旁路停止 " + cause);
    }
    tell(
        player,
        "rejected",
        Map.of(
            "reason",
            cause instanceof IllegalArgumentException || cause instanceof IllegalStateException
                ? Objects.toString(cause.getMessage(), "unknown")
                : cause.getClass().getSimpleName()));
  }

  private final class Session {
    private final Optional<UUID> owner;
    private final boolean pilot;
    private final World world;
    private final Selection choice;
    private final RailGraphService graphs = plugin.getRailGraphService();
    private final RouteDefinitionCache routes = plugin.getRouteDefinitionCache().orElseThrow();
    private final SectionScope scope;
    private final EdgeOverrideRailGraph graph;
    private final SectionBlocks blocks;
    private long sampledMembers;
    private final Runnable changed = () -> dirty = true;
    private volatile boolean dirty;
    private final GraphWorker worker;
    private CompletableFuture<SectionPlan> future;
    private SectionPlan plan;
    private SectionSurvey survey;
    private int readyAt;
    private TrainObservations observations;
    private ShadowReplay replay;
    private Optional<TickSupervision> supervision = Optional.empty();
    // 只在开始逐帧监督时绑定。重建前后的样本不能拼成同一批连续授权。
    private java.util.OptionalLong recoveryEpoch = java.util.OptionalLong.empty();
    private Optional<BrakeTrial> trial = Optional.empty();
    private Optional<MovingAuthority> ranges = Optional.empty();
    private boolean controlling;
    private boolean sharing;
    private boolean automatic;
    private int retryShare;
    private boolean activeLogged;
    private String mode = "preview";
    private volatile boolean closed;
    private long eventCost;
    private Optional<SectionTraffic.Zone> zone = Optional.empty();
    private int ticks;
    private long rejected;
    private long handovers;
    private long overBudget;
    private int retryAt;
    private long maxCapture;
    private long sampling;
    private long samples;
    private final long[] recent = new long[256];
    private String reason = "-";

    Session(CommandSender sender, World world, Selection choice, boolean pilot) {
      owner =
          sender instanceof Player player ? Optional.of(player.getUniqueId()) : Optional.empty();
      this.pilot = pilot;
      this.world = world;
      this.choice = choice;
      graph =
          new EdgeOverrideRailGraph(
              graphs
                  .getSnapshot(world)
                  .orElseThrow(() -> new IllegalArgumentException("no-graph"))
                  .graph(),
              graphs.edgeOverrides(choice.world),
              Instant.now());
      scope = new SectionScope(graphs, choice.world, graph.delegate());
      blocks = new SectionBlocks(graph, scope::relevant);
      worker = GraphWorker.start("FTA-cbtc-preview", plugin.getLoggerManager()::warn);
    }

    boolean ownedBy(CommandSender sender) {
      return sender instanceof Player player
          ? owner.filter(player.getUniqueId()::equals).isPresent()
          : owner.isEmpty() && sender == plugin.getServer().getConsoleSender();
    }

    void start() {
      routes.addChangeListener(changed);
      var definitions = routes.entries();
      var selected = choice;
      var view = graph;
      boolean requireIndependent = pilot;
      future =
          CompletableFuture.supplyAsync(
              () -> {
                scope.prepare(selected.from);
                var candidate = SectionPlan.inspect(view, selected.from, selected.to, definitions);
                if (requireIndependent
                    && !candidate.independent(
                        view.delegate(),
                        () -> {
                          if (Thread.currentThread().isInterrupted()) {
                            throw new java.util.concurrent.CancellationException();
                          }
                        })) {
                  throw new IllegalArgumentException("not-independent");
                }
                return candidate;
              },
              worker);
      register(this);
    }

    private boolean sameRecoveryEpoch() {
      return recoveryEpoch.isEmpty()
          || plugin
              .getRuntimeDispatchService()
              .orElseThrow()
              .isStartupRecoveryEpochReady(recoveryEpoch.getAsLong());
    }

    private void validateBlocks(TrainObservations.Budget budget) {
      blocks.validate(graphs.edgeOverrides(choice.world), Instant.now(), budget);
      if (!scope.current()) {
        throw new IllegalStateException("stale");
      }
    }

    private boolean validSource(CommandSender player) {
      return !dirty
          && choice.server.equals(ServerIdentity.id())
          && world
              == (player instanceof Player online
                  ? online.getWorld()
                  : plugin.getServer().getWorld(choice.world))
          && (pilot ? authorizedPilot(player) : player.hasPermission("fetarute.graph.query"));
    }

    void validate(CommandSender player, TrainObservations.Budget budget) {
      if (!sameRecoveryEpoch()) {
        throw new IllegalStateException("startup-recovery");
      }
      if (survey != null) {
        survey.watch().validate(budget);
      }
      if (!validSource(player)) {
        throw new IllegalStateException("stale");
      }
      validateBlocks(budget);
    }

    boolean armMoving(CommandSender sender, TrainObservations.Budget budget) {
      if (!pilot || controlling || ranges.isEmpty() || !supervision.orElseThrow().eligible(ticks)) {
        return false;
      }
      validate(sender, budget);
      if (!plan.supportsMoving(graph.delegate(), choice.world, budget::check)
          || !currentFrame(budget)
          || !supportsCbtc()) {
        return false;
      }
      var batch = ranges.get().current().orElseThrow();
      budget.check();
      controlling =
          !closed
              && batch.sequence() == ticks
              && System.nanoTime() - batch.sampledAt() < BrakeTrial.MAX_GAP_NANOS;
      return controlling;
    }

    private void disarm(String why) {
      if (sharing) {
        sharing = false;
        zone.orElseThrow().freeze();
        plugin.getLoggerManager().warn("CBTC 共享区间已封锁 " + choice + " " + why);
      }
      if (controlling) {
        controlling = false;
        plugin.getLoggerManager().info("CBTC 移动授权限速退回固定控制 " + choice + " " + why);
      }
    }

    /** 只试验一条无联锁、无单线方向锁和无外部冲突组的本地路径。 */
    boolean arm(Player player, String name) {
      if (supervision.isEmpty() || trial.filter(BrakeTrial::active).isPresent()) {
        return false;
      }
      var budget = new TrainObservations.Budget(System.nanoTime(), System::nanoTime);
      validate(player, budget);
      var guard = supervision.get();
      var selected = guard.candidate(name, ticks);
      if (selected.isEmpty() || !currentFrame(budget)) {
        return false;
      }
      if (!plan.supportsMoving(graph.delegate(), choice.world, budget::check)) {
        return false;
      }
      var train = selected.get().train();
      var target = observations.target(train, budget).orElseThrow();
      budget.check();
      trial =
          Optional.of(
              new BrakeTrial(
                  target,
                  train,
                  ticks,
                  replay.latest(System.nanoTime()).orElseThrow().sampledAt()));
      plugin
          .getLoggerManager()
          .info("CBTC 限速试验 " + owner.orElseThrow() + " " + choice + " " + name);
      reportTrial(player, trial.get());
      return true;
    }

    private void reportTrial(CommandSender player, BrakeTrial test) {
      tell(
          player,
          "trial",
          Map.of(
              "train",
              test.name(),
              "state",
              test.state(),
              "writes",
              Integer.toString(test.writes())));
    }

    /** 仅消费本次同步采样的令牌和实体。限速写入前最后复核权限、账本及编组事件，没有跨 tick 待执行命令。 */
    private void applyTrial(
        CommandSender player,
        TickSupervision guard,
        ShadowFrame frame,
        TrainObservations.Budget budget) {
      if (trial.isEmpty() || !trial.get().active()) {
        return;
      }
      var test = trial.get();
      if (!authorizedPilot(player) || !supportsCbtc()) {
        test.stop("ineligible");
        return;
      }
      var token =
          Optional.ofNullable(frame.fixedReplay().orElseThrow().evidence().get(test.headId()))
              .flatMap(FixedReplay.Evidence::token);
      test.advance(
          guard,
          ticks,
          frame.sampledAt(),
          token,
          (bound, cap) -> tighten(guard, bound, test.headId(), cap, budget, test::active));
    }

    /** 本轮采样已经重验进路、任务、车体及令牌。执行前再次复核，许可不能从上一帧带到下一帧。 */
    private void applyMoving(TickSupervision guard, TrainObservations.Budget budget) {
      if (!controlling) {
        return;
      }
      var rights = ranges.orElseThrow();
      var batch = rights.current().orElseThrow();
      if (!guard.eligible(ticks)
          || !supportsCbtc()
          || !(plugin.getOccupancyManager() instanceof SimpleOccupancyManager manager)
          || !rights.apply(
              batch,
              manager,
              ticks,
              budget,
              (grant, cap) -> {
                var train = grant.train();
                var bound = observations.target(train, budget);
                if (bound.isEmpty()) {
                  return SpeedLimitRamp.Tightening.UNAVAILABLE;
                }
                return tighten(
                    guard,
                    bound.get(),
                    train.headId(),
                    cap,
                    budget,
                    () ->
                        controlling
                            && batch.sequence() == ticks
                            && rights.current().orElse(null) == batch);
              })) {
        disarm("control");
      }
    }

    private SpeedLimitRamp.Tightening tighten(
        TickSupervision guard,
        BrakeTrial.Target bound,
        UUID head,
        double cap,
        TrainObservations.Budget budget,
        java.util.function.BooleanSupplier active) {
      budget.check();
      if (!observations.contains(bound, head)) {
        return SpeedLimitRamp.Tightening.UNAVAILABLE;
      }
      return plugin
          .getRuntimeDispatchService()
          .orElseThrow()
          .tightenSupervisedLimit(
              bound.handle(),
              bound.token(),
              cap,
              () -> {
                budget.check();
                return !closed
                    && sameRecoveryEpoch()
                    && active.getAsBoolean()
                    && !dirty
                    && choice.server.equals(ServerIdentity.id())
                    && scope.current()
                    && blocks.current(Instant.now())
                    && sampledMembers == survey.watch().membershipVersion()
                    && guard.current(plugin.getOccupancyManager(), System.nanoTime());
              });
    }

    /** 只处理周期监督的单次预算耗尽。命令超时、试车、撤权和真实现场失效仍走原有停车路径。 */
    private boolean brakeOnMiss(CommandSender player) {
      if (!sharing
          || closed
          || !supportsCbtc()
          || !validSource(player)
          || !sameRecoveryEpoch()
          || !scope.current()
          || !survey.watch().verified()
          || !blocks.verified(graphs.edgeOverrides(choice.world), Instant.now())) {
        return false;
      }
      if (!zone.orElseThrow().miss(ticks, observations, supervision.orElseThrow())) {
        return false;
      }
      replay.invalidate();
      overBudget++;
      rejected++;
      reason = "budget";
      return true;
    }

    /** 预算不足的任务保留会话、待查轨形和车体记录，下一轮重新建立连续性。 */
    void skipBudget(TrainObservations.BudgetExceeded exceeded) {
      if (sharing || controlling) {
        var trace = exceeded.getStackTrace();
        disarm(trace.length > 1 ? "budget " + trace[1] : "budget");
      }
      if (replay != null) {
        replay.invalidate();
        observations.invalidate();
        supervision.ifPresent(TickSupervision::interrupt);
        overBudget++;
        // 超时已经撤销试验，只读监督退让一个普通采样周期，避免大选区逐 tick 打满预算。
        if (supervision.isPresent()) {
          retryAt = ticks + TrainObservations.SAMPLE_TICKS;
        }
        rejected++;
        reason = "budget";
        trial.ifPresent(test -> test.stop(reason));
      }
    }

    private boolean currentFrame(TrainObservations.Budget budget) {
      // info 只丢弃过期展示，不让无关列车的账本变化打断逐 tick 连续性。
      if (supervision.isPresent()
          && !supervision.get().current(plugin.getOccupancyManager(), System.nanoTime())) {
        return false;
      }
      boolean valid = false;
      try {
        if (sampledMembers != survey.watch().membershipVersion() || !observations.current(budget)) {
          return false;
        }
        validateBlocks(budget);
        valid = true;
        return true;
      } catch (TrainObservations.BudgetExceeded exceeded) {
        throw exceeded;
      } catch (IllegalArgumentException invalid) {
        return false;
      } finally {
        if (!valid && supervision.isEmpty()) {
          observations.invalidate();
        }
      }
    }

    void sample(TrainObservations.Budget budget) {
      boolean testing = trial.isPresent() && trial.get().active();
      long begin = System.nanoTime();

      CommandSender player =
          owner.isPresent()
              ? plugin.getServer().getPlayer(owner.get())
              : plugin.getServer().getConsoleSender();
      if (player == null) {
        remove(this);
        return;
      }
      try {
        ticks++;
        if (automatic
            && !sharing
            // 双向踏勘每拍最多 48 步，长站间可能需要超过 200 拍。只在只读踏勘结束后计接管窗口。
            && ((readyAt > 0 && ticks - readyAt > 200) || zone.isPresent() || !supportsCbtc())) {
          remove(this);
          return;
        }
        if (ticks > 12000 && !sharing) {
          remove(this);
          tell(player, "cleared", Map.of());
          return;
        }
        budget.check();
        validate(player, budget);
        if (readyAt == 0) {
          if (!future.isDone()) {
            return;
          }
          if (plan == null) {
            plan = future.join();
            survey = new SectionSurvey(world, graph.delegate(), plan);
            plugin.getServer().getPluginManager().registerEvents(survey.watch(), plugin);
          }
          if (survey.tick(budget)) {
            if (pilot) {
              observe(player, "pilot");
            }
            readyAt = ticks;
            if (!automatic) {
              info(player, budget);
            }
          }
          return;
        }
        if (replay == null || ticks < retryAt) {
          return;
        }
        if (supervision.isEmpty() && ticks % TrainObservations.SAMPLE_TICKS != 0) {
          replay.poll(System.nanoTime(), () -> currentFrame(budget));
          return;
        }
        survey.recheck(budget);
        try {
          long stamp =
              supervision.isPresent() ? supervision.get().begin(plugin.getOccupancyManager()) : -1;
          sampledMembers = survey.watch().membershipVersion();
          var frame =
              observations.capture(
                  ticks,
                  plugin.getConfigManager().current(),
                  begin,
                  budget,
                  supervision.isPresent());
          validateBlocks(budget);
          if (supervision.isPresent()) {
            budget.check();
            if (sampledMembers != survey.watch().membershipVersion()) {
              throw new IllegalArgumentException("membership");
            }
            var guard = supervision.get();
            if (replay.supervise(frame, guard, stamp, budget)) {
              applyTrial(player, guard, frame, budget);
              if (sharing) {
                var settings = plugin.getConfigManager().current();
                if (!settings.runtimeSettings().supportsCbtc()
                    || dirty
                    || closed
                    || sampledMembers != survey.watch().membershipVersion()
                    || !guard.current(plugin.getOccupancyManager(), System.nanoTime())) {
                  throw new IllegalArgumentException("section-changed");
                }
                long members = sampledMembers;
                sharing =
                    zone.orElseThrow()
                        .advance(
                            frame,
                            ranges.orElseThrow().current().orElseThrow(),
                            observations,
                            guard,
                            settings.trainConfigSettings().atoBrakeFraction(),
                            () ->
                                !closed
                                    && sharing
                                    && sameRecoveryEpoch()
                                    && !dirty
                                    && survey.watch().unchanged(members)
                                    && scope.current()
                                    && blocks.current(Instant.now())
                                    && choice.server.equals(ServerIdentity.id()),
                            budget);
                // 出口交接和车载下发也受同一截止时间约束，包括本轮最后一个区间。
                budget.check();
                if (automatic && !activeLogged && zone.orElseThrow().live()) {
                  activeLogged = true;
                  plugin.getLoggerManager().info("CBTC_AUTO_SHARING " + choice);
                }
                if (automatic && !sharing) {
                  plugin.getLoggerManager().info("CBTC_AUTO_HANDOVER " + choice);
                  remove(this);
                  return;
                }
              } else if (automatic) {
                if (zone.isEmpty()
                    && ticks >= retryShare
                    && guard.eligible(ticks)
                    && ranges
                        .orElseThrow()
                        .current()
                        .filter(batch -> batch.grants().size() >= 2)
                        .isPresent()) {
                  budget.check();
                  retryShare = ticks + 20;
                  tryShare(this, player, budget);
                }
              } else {
                applyMoving(guard, budget);
              }
            } else {
              disarm("sample");
              trial.ifPresent(test -> test.stop("sample"));
            }
          } else {
            replay.offer(frame);
            replay.poll(
                System.nanoTime(),
                () -> {
                  budget.check();
                  return sampledMembers == survey.watch().membershipVersion();
                });
          }
          reason = "-";
        } catch (TrainObservations.BudgetExceeded exceeded) {
          throw exceeded;
        } catch (IllegalArgumentException ex) {
          // 后续只读采样成功会清除最近状态，封锁日志必须保留首个拒绝原因。
          reason = Objects.toString(ex.getMessage(), "unknown");
          disarm("rejected " + reason);
          supervision.ifPresent(TickSupervision::interrupt);
          replay.invalidate();
          rejected++;
          trial.ifPresent(test -> test.stop("rejected"));
          if (reason.startsWith("handover")) {
            handovers++;
          }
        }
      } catch (TrainObservations.BudgetExceeded exceeded) {
        try {
          if (brakeOnMiss(player)) {
            return;
          }
        } catch (RuntimeException | LinkageError invalid) {
          plugin.getLoggerManager().debug("CBTC 制动复核失败 " + invalid);
        }
        skipBudget(exceeded);
      } catch (RuntimeException | LinkageError error) {
        remove(this);
        failed(player, error);
      } finally {
        if (testing && !closed && !trial.orElseThrow().active()) {
          release(() -> reportTrial(player, trial.orElseThrow()));
        }
        if (replay != null) {
          long cost = System.nanoTime() - begin + eventCost;
          maxCapture = Math.max(maxCapture, cost);
          sampling += cost;
          recent[(int) (samples++ % recent.length)] = cost;
        }
      }
    }

    void observe(CommandSender player, String action) {
      boolean supervise = pilot || action.equals("supervise");
      boolean sync = supervise || action.equals("sync");
      boolean compare = pilot || action.equals("compare");
      boolean fixed = supervise || compare || action.equals("replay");
      if (!plan.canObserve()) {
        tell(player, "direction", Map.of());
        return;
      }
      var runtime = plugin.getRuntimeDispatchService().orElseThrow();
      Optional<FixedReplay> authority = Optional.empty();
      var ends = survey.measuredEnds();
      if (fixed) {
        if (supervise) {
          if (!(plugin.getOccupancyManager() instanceof SimpleOccupancyManager manager)) {
            throw new IllegalArgumentException("unsupported-ledger");
          }
          recoveryEpoch = runtime.captureReadyStartupRecoveryEpoch();
          if (recoveryEpoch.isEmpty()) {
            throw new IllegalStateException("startup-recovery");
          }
          var guard = new TickSupervision(manager, plan, ends);
          supervision = Optional.of(guard);
          if (pilot) {
            ranges =
                Optional.of(
                    guard.trackRanges(
                        plugin
                            .getConfigManager()
                            .current()
                            .trainConfigSettings()
                            .atoBrakeFraction()));
          }
        }
        Optional<WaitComparison.Source> source = Optional.empty();
        if (compare) {
          var settings = plugin.getConfigManager().current().runtimeSettings();
          int margin =
              Math.max(settings.followingMinClearBlocks(), settings.followingStopMarginBlocks());
          source =
              Optional.of(
                  new WaitComparison.Source(
                      plan,
                      ends,
                      margin,
                      runtime::isMovementInhibited,
                      runtime::getActiveStopState,
                      plugin.getOccupancyManager()::claimsOn));
        }
        authority =
            Optional.of(new FixedReplay(ends, runtime::peekActiveMovementAuthority, source));
      }
      survey.watch().observe(survey.result());
      observations =
          new TrainObservations(
              world,
              survey.result(),
              plan,
              plugin.getRouteProgressRegistry().orElseThrow()::get,
              runtime::peekForwardMovementPlan,
              authority,
              ends);
      mode = action;
      replay = new ShadowReplay(sync ? Runnable::run : worker, compare, supervise);
      if (!automatic) {
        tell(
            player,
            "started",
            Map.of("mode", fixed ? mode.toUpperCase(Locale.ROOT) : sync ? "SYNC" : "ASYNC"));
      }
    }

    /** 仅在查询时复制并排序，采样期间每 tick 只写入一个耗时。 */
    private long percentile99() {
      if (samples == 0) {
        return 0;
      }
      var window = Arrays.copyOf(recent, (int) Math.min(samples, recent.length));
      Arrays.sort(window);
      return window[(int) Math.ceil(window.length * 0.99) - 1];
    }

    void info(CommandSender player, TrainObservations.Budget budget) {
      var latest =
          replay == null ? Optional.<ShadowFrame.Result>empty() : replay.latest(System.nanoTime());
      if (latest.isPresent() && !currentFrame(budget)) {
        if (supervision.isEmpty()) {
          replay.invalidate();
        }
        latest = Optional.empty();
      }
      var index = survey.result();
      tell(
          player,
          "summary",
          Map.of(
              "from",
              choice.from.value(),
              "to",
              choice.to.value(),
              "type",
              index.tcc() ? "TCC" : "Classic",
              "length",
              decimal(index.length()),
              "pieces",
              Integer.toString(index.size()),
              "nodes",
              plan.nodes().stream()
                  .skip(1)
                  .limit(Math.min(10, plan.nodes().size() - 2))
                  .map(n -> n.id().value())
                  .collect(Collectors.joining(", ")),
              "count",
              Integer.toString(plan.nodes().size() - 2),
              "routes",
              plan.routes().values().stream().sorted().limit(12).collect(Collectors.joining(", ")),
              "reverse",
              plan.reverse().stream().sorted().limit(8).collect(Collectors.joining(", "))));
      if (replay == null) {
        return;
      }
      tell(
          player,
          "stats",
          Map.of(
              "frames",
              "" + replay.accepted(),
              "lost",
              "" + replay.discarded(),
              "rejected",
              "" + rejected,
              "reason",
              reason.equals("-") ? replay.failure().orElse(reason) : reason,
              "diff",
              "" + replay.differences(),
              "avg",
              decimal(sampling / 1000.0 / Math.max(1L, samples)),
              "p99",
              decimal(percentile99() / 1000.0),
              "peak",
              decimal(maxCapture / 1000.0),
              "compute",
              decimal(replay.maxComputeNanos() / 1000.0),
              "age",
              decimal(replay.maxAge() / 1e6)));
      tell(
          player,
          "metrics",
          Map.of(
              "empty",
              "" + replay.empty(),
              "trains",
              "" + replay.trains(),
              "pairs",
              "" + replay.pairs(),
              "handover",
              "" + handovers,
              "budget",
              "" + overBudget,
              "events",
              "" + survey.watch().events(),
              "event_peak",
              decimal(survey.watch().peakNanos() / 1000.0)));
      replay
          .comparison()
          .ifPresent(
              totals ->
                  tell(
                      player,
                      "comparison",
                      Map.of(
                          "wait",
                          decimal(totals.all.seconds()),
                          "window",
                          decimal(totals.all.potential()),
                          "front",
                          decimal(totals.longFront.seconds()),
                          "front_window",
                          decimal(totals.longFront.potential()),
                          "rear",
                          decimal(totals.longRear.seconds()),
                          "rear_window",
                          decimal(totals.longRear.potential()),
                          "unknown",
                          decimal(totals.unknownSeconds()))));
      var ends = index.endStats();
      tell(
          player,
          "endpoints",
          Map.of(
              "calls",
              "" + ends.calls(),
              "carts",
              "" + ends.carts(),
              "rejected",
              "" + ends.rejected(),
              "peak",
              decimal(ends.peakNanos() / 1000.0)));
      if (supervision.isPresent()) {
        trial.ifPresent(test -> reportTrial(player, test));
        var stats = supervision.get().stats();
        if (pilot) {
          var moving = ranges.orElseThrow();
          var totals = moving.stats();
          tell(
              player,
              "ranges",
              Map.of(
                  "mode",
                  traffic
                      .filter(SectionTraffic::occupied)
                      .map(SectionTraffic::mode)
                      .orElse(controlling ? "ACTIVE" : "READ_ONLY"),
                  "frames",
                  "" + totals.frames(),
                  "shared",
                  "" + totals.shared(),
                  "cleared",
                  "" + totals.cleared(),
                  "writes",
                  "" + totals.writes()));
          if (latest.isPresent() && moving.current().isPresent()) {
            moving.current().get().grants().stream()
                .limit(10)
                .forEach(
                    g ->
                        tell(
                            player,
                            "range",
                            Map.of(
                                "train",
                                g.train().name(),
                                "tail",
                                decimal(g.tail()),
                                "end",
                                decimal(g.end()),
                                "through",
                                decimal(g.through()),
                                "edge",
                                g.edge().toString(),
                                "offset",
                                decimal(g.offset()),
                                "cap",
                                g.capBps().isPresent() ? decimal(g.capBps().getAsDouble()) : "-")));
          }
          var coverage = supervision.get().coverage();
          tell(
              player,
              "coverage",
              Map.of(
                  "longest", Long.toString(coverage.longest()),
                  "long_frames", Long.toString(coverage.longConsists()),
                  "same_edge", Long.toString(coverage.sharedEdges()),
                  "cleared", Long.toString(coverage.tailCrossings()),
                  "gap",
                      coverage.minimumGap().isPresent()
                          ? decimal(coverage.minimumGap().getAsDouble())
                          : "-"));
        }
        tell(
            player,
            "supervision",
            Map.of(
                "continuous", Long.toString(stats.consecutive()),
                "interruptions", Long.toString(stats.interruptions()),
                "conflicts", Long.toString(stats.conflicts()),
                "overruns", Long.toString(stats.overruns()),
                "braking", Long.toString(stats.braking())));
        if (stats.afterFixedStop() > 0 || stats.afterShadowStop() > 0) {
          tell(
              player,
              "stop-motion",
              Map.of(
                  "fixed",
                  Long.toString(stats.afterFixedStop()),
                  "shadow",
                  Long.toString(stats.afterShadowStop())));
        }
      } else {
        replay.firstDifference().ifPresent(d -> show(player, d.prediction(), "Δ#" + d.sequence()));
      }
      latest
          .filter(result -> result.fresh(System.nanoTime()))
          .ifPresentOrElse(
              r ->
                  r.predictions().stream()
                      .limit(10)
                      .forEach(p -> show(player, p, "#" + r.sequence())),
              () -> tell(player, "unavailable", Map.of()));
    }

    void show(CommandSender player, ShadowFrame.Prediction p, String tag) {
      var t = p.train();
      if (p.fixedEnd().isPresent()) {
        tell(
            player,
            "authority",
            Map.of("tag", tag, "train", t.name(), "end", decimal(p.fixedEnd().getAsDouble())));
      }
      tell(
          player,
          "train",
          Map.of(
              "tag",
              tag + " " + t.routeCode() + "[" + t.routeIndex() + "]",
              "train",
              t.name(),
              "head",
              decimal(t.head()),
              "tail",
              decimal(t.tail()),
              "leader",
              p.leader().orElse("END"),
              "limit",
              decimal(p.limit()),
              "remaining",
              "" + p.remaining(),
              "fixed",
              t.fixed().name(),
              "aspect",
              p.aspect().name(),
              "speed",
              p.speedCap().isPresent() ? decimal(p.speedCap().getAsDouble()) : "-"));
    }

    void close() {
      release(() -> disarm("closed"));
      ranges.ifPresent(MovingAuthority::invalidate);
      trial.ifPresent(
          test -> {
            test.stop("closed");
            release(
                () ->
                    plugin
                        .getLoggerManager()
                        .info(
                            "CBTC 限速试验结束 "
                                + test.name()
                                + " "
                                + test.state()
                                + " 写入 "
                                + test.writes()));
          });
      if (pilot && replay != null && supervision.isPresent()) {
        release(
            () ->
                plugin
                    .getLoggerManager()
                    .info(
                        "CBTC 分段试用结束 "
                            + ranges.map(MovingAuthority::stats)
                            + " "
                            + choice
                            + " accepted="
                            + replay.accepted()
                            + " rejected="
                            + rejected
                            + " budget="
                            + overBudget
                            + " p99us="
                            + decimal(percentile99() / 1000.0)
                            + " "
                            + supervision.get().coverage()
                            + " "
                            + supervision.get().stats()
                            + " waitSeconds="
                            + decimal(replay.comparison().orElseThrow().all.seconds())
                            + " windowSeconds="
                            + decimal(replay.comparison().orElseThrow().all.potential())));
      }
      if (survey != null) {
        release(() -> HandlerList.unregisterAll(survey.watch()));
      }
      release(() -> routes.removeChangeListener(changed));
      release(worker::close);
    }

    /** 单项注销失败也必须继续清理，避免旁路阻断调度器重载或停服。 */
    private void release(Runnable cleanup) {
      try {
        cleanup.run();
      } catch (RuntimeException | LinkageError error) {
        plugin.getLoggerManager().warn("CBTC 旁路清理失败 " + error);
      }
    }
  }

  private static String decimal(double value) {
    return String.format(Locale.ROOT, "%.2f", value);
  }
}
