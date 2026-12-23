package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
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
import org.fetarute.fetaruteTCAddon.dispatcher.graph.TrackSourceStamp;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.control.EdgeOverrideRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.SpeedLimitRamp;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
import org.fetarute.fetaruteTCAddon.interlink.ServerIdentity;

/** 调试棒和命令共用的观察会话。全服最多一个，只有手工预览后才创建定时任务。 后台只计算图和数值，异步任务不持有玩家或列车。实车附加限速需要显式确认，普通试用只读。 */
public final class SectionDiagnostics {
  private record Selection(Optional<String> server, UUID world, NodeId from, NodeId to) {}

  private final FetaruteTCAddon plugin;
  private final Map<UUID, Selection> selections = new HashMap<>();
  private volatile Session current;
  private Optional<SectionTraffic> traffic = Optional.empty();

  /** 正式调度启动水合前恢复封锁。未开试验且没有恢复记录时不注册任务。 */
  public void restore(
      org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchService runtime) {
    if (plugin.getOccupancyManager() instanceof SimpleOccupancyManager manager) {
      traffic = Optional.of(new SectionTraffic(plugin, manager, runtime));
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
    var session = current;
    current = null;
    if (session != null) {
      session.close();
    }
  }

  /** 停服时撤销共享资格并等待封锁记录同步，普通 clear 无需等待后台任务。 */
  public void shutdown() {
    stop();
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
    if (current != null) {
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
    if (!(player instanceof Player)
        && (!(action.equals("info") || action.equals("clear")) || !authorizedPilot(player))) {
      return;
    }
    try {
      if (current != null
          && !current.ownedBy(player)
          && !(action.equals("clear") && player.hasPermission("fetarute.admin"))) {
        tell(player, "busy", Map.of());
        return;
      }
      if (action.equals("clear")) {
        stop();
        tell(player, "cleared", Map.of());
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
        tell(player, "select", Map.of());
        return;
      }
      var budget = new TrainObservations.Budget(System.nanoTime(), System::nanoTime);
      current.validate(player, budget);
      if (!current.ready) {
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
        current.skipBudget();
      }
      tell(player, "unavailable", Map.of());
    } catch (RuntimeException | LinkageError e) {
      failed(player, e);
    }
  }

  /** 必须额外确认整批共享。已有恢复记录时也必须重新通过完整踏勘与同一组实体核验。 */
  public void share(CommandSender sender) {
    var session = current;
    if (!authorizedPilot(sender)
        || !sharingEnabled()
        || session == null
        || !session.ownedBy(sender)
        || traffic.isEmpty()
        || !session.pilot
        || session.controlling
        || session.sharing) {
      tell(sender, "share-refused", Map.of());
      return;
    }
    try {
      if (!session.armMoving(sender)) {
        tell(sender, "share-refused", Map.of());
        return;
      }
      session.controlling = false;
      var batch = session.ranges.orElseThrow().current().orElseThrow();
      var budget = new TrainObservations.Budget(System.nanoTime(), System::nanoTime);
      var ends = session.survey.measuredEnds();
      var proposal =
          SectionRoster.create(
              session.choice.server().orElse(""),
              session.choice.world(),
              session.plan,
              session.plan.edges().stream().map(ends::get).toList(),
              batch);
      if (!traffic.orElseThrow().occupied()
          && batch.grants().getFirst().train().tail() > proposal.ends().get(proposal.exit() - 1)) {
        throw new IllegalArgumentException("section-exit");
      }
      for (var grant : batch.grants()) {
        if (session.observations.handle(grant.train()).hasDriver()) {
          throw new IllegalArgumentException("section-driver");
        }
      }
      traffic.orElseThrow().arm(proposal, batch.version(), budget);
      session.sharing = true;
      tell(sender, "share-started", Map.of());
    } catch (IllegalArgumentException | IllegalStateException ex) {
      tell(sender, "share-refused", Map.of());
    }
  }

  private static boolean sharingEnabled() {
    return Boolean.getBoolean("fetarute.cbtc.sharingTrial")
        && Boolean.getBoolean("fetarute.cbtc.brakeTrial")
        && Boolean.getBoolean("fetarute.cbtc.movingTrial");
  }

  /** 仅在创建者持有的分段会话上升级为封闭试验。重新确认不得沿用旧授权；命令本身不写速度。 */
  public void moving(CommandSender sender) {
    var session = current;
    if (!authorizedPilot(sender)
        || !Boolean.getBoolean("fetarute.cbtc.brakeTrial")
        || !Boolean.getBoolean("fetarute.cbtc.movingTrial")) {
      tell(sender, "moving-disabled", Map.of());
      return;
    }
    try {
      if (session == null
          || session.sharing
          || traffic.filter(SectionTraffic::occupied).isPresent()
          || !session.ownedBy(sender)
          || !session.armMoving(sender)) {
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
    if (!Boolean.getBoolean("fetarute.cbtc.brakeTrial")
        || !player.hasPermission("fetarute.admin")) {
      tell(player, "trial-disabled", Map.of());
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
    stop();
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

  private final class Session implements Runnable {
    private final Optional<UUID> owner;
    private final boolean pilot;
    private final World world;
    private final Selection choice;
    private final RailGraphService graphs = plugin.getRailGraphService();
    private final RouteDefinitionCache routes = plugin.getRouteDefinitionCache().orElseThrow();
    private final long version = graphs.snapshotVersion();
    private final TrackSourceStamp source;
    private final EdgeOverrideRailGraph graph;
    private final SectionBlocks blocks;
    private long sampledMembers;
    private final Runnable changed = () -> dirty = true;
    private volatile boolean dirty;
    private final GraphWorker worker;
    private CompletableFuture<SectionPlan> future;
    private SectionPlan plan;
    private SectionSurvey survey;
    private boolean ready;
    private TrainObservations observations;
    private ShadowReplay replay;
    private Optional<TickSupervision> supervision = Optional.empty();
    private Optional<BrakeTrial> trial = Optional.empty();
    private Optional<MovingAuthority> ranges = Optional.empty();
    private boolean controlling;
    private boolean sharing;
    private String mode = "preview";
    private BukkitTask timer;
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
      source = graphs.captureTrackSource(choice.world);
      graph =
          new EdgeOverrideRailGraph(
              graphs
                  .getSnapshot(world)
                  .orElseThrow(() -> new IllegalArgumentException("no-graph"))
                  .graph(),
              graphs.edgeOverrides(choice.world),
              Instant.now());
      blocks = new SectionBlocks(graph);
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
      timer = plugin.getServer().getScheduler().runTaskTimer(plugin, this, 1L, 1L);
    }

    void validate(CommandSender player, TrainObservations.Budget budget) {
      if (survey != null) {
        survey.watch().validate(budget);
      }
      graphs.validateTrackSource(choice.world, source);
      if (dirty
          || !choice.server.equals(ServerIdentity.id())
          || graphs.snapshotVersion() != version
          || (player instanceof Player online
              ? world != online.getWorld()
              : world != plugin.getServer().getWorld(choice.world))
          || (pilot && !authorizedPilot(player))
          || graphs.getStaleState(world).isPresent()
          || !player.hasPermission("fetarute.graph.query")) {
        throw new IllegalStateException("stale");
      }
      blocks.validate(graphs.edgeOverrides(choice.world), Instant.now(), budget);
    }

    boolean armMoving(CommandSender sender) {
      if (!pilot || controlling || ranges.isEmpty() || !supervision.orElseThrow().eligible(ticks)) {
        return false;
      }
      var budget = new TrainObservations.Budget(System.nanoTime(), System::nanoTime);
      validate(sender, budget);
      if (!plan.supportsMoving(graph.delegate(), choice.world, budget::check)
          || !currentFrame(budget)
          || !plugin.getConfigManager().current().runtimeSettings().movementAuthorityEnabled()
          || !plugin.getConfigManager().current().runtimeSettings().speedCurveEnabled()) {
        return false;
      }
      var batch = ranges.get().current().orElseThrow();
      budget.check();
      controlling =
          current == this
              && batch.sequence() == ticks
              && System.nanoTime() - batch.sampledAt() < BrakeTrial.MAX_GAP_NANOS;
      return controlling;
    }

    private void disarm(String why) {
      if (sharing) {
        sharing = false;
        traffic.orElseThrow().freeze();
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
      if (!player.hasPermission("fetarute.admin")) {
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
          || !Boolean.getBoolean("fetarute.cbtc.movingTrial")
          || !Boolean.getBoolean("fetarute.cbtc.brakeTrial")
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
                return current == this
                    && active.getAsBoolean()
                    && !dirty
                    && choice.server.equals(ServerIdentity.id())
                    && graphs.snapshotVersion() == version
                    && sampledMembers == survey.watch().membershipVersion()
                    && guard.current(plugin.getOccupancyManager(), System.nanoTime());
              });
    }

    /** 预算不足的任务保留会话、待查轨形和车体记录，下一轮重新建立连续性。 */
    void skipBudget() {
      disarm("budget");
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
        blocks.validate(graphs.edgeOverrides(choice.world), Instant.now(), budget);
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

    @Override
    public void run() {
      if (current != this) {
        return;
      }
      boolean testing = trial.isPresent() && trial.get().active();
      long begin = System.nanoTime();
      long eventCost = survey == null ? 0 : survey.watch().drainEventNanos();
      CommandSender player =
          owner.isPresent()
              ? plugin.getServer().getPlayer(owner.get())
              : plugin.getServer().getConsoleSender();
      if (player == null) {
        stop();
        return;
      }
      try {
        if (++ticks > 12000) {
          stop();
          tell(player, "cleared", Map.of());
          return;
        }
        var budget = new TrainObservations.Budget(begin - eventCost, System::nanoTime);
        validate(player, budget);
        if (!ready) {
          if (!future.isDone()) {
            return;
          }
          if (plan == null) {
            plan = future.join();
            survey = new SectionSurvey(world, graph.delegate(), plan);
            plugin.getServer().getPluginManager().registerEvents(survey.watch(), plugin);
          }
          if (survey.tick()) {
            if (pilot) {
              observe(player, "pilot");
            }
            ready = true;
            info(player, budget);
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
          blocks.validate(graphs.edgeOverrides(choice.world), Instant.now(), budget);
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
                if (!sharingEnabled()
                    || !settings.runtimeSettings().movementAuthorityEnabled()
                    || !settings.runtimeSettings().speedCurveEnabled()
                    || dirty
                    || current != this
                    || sampledMembers != survey.watch().membershipVersion()
                    || !guard.current(plugin.getOccupancyManager(), System.nanoTime())) {
                  throw new IllegalArgumentException("section-changed");
                }
                long members = sampledMembers;
                sharing =
                    traffic
                        .orElseThrow()
                        .advance(
                            frame,
                            ranges.orElseThrow().current().orElseThrow(),
                            observations,
                            guard,
                            settings.trainConfigSettings().atoBrakeFraction(),
                            () ->
                                current == this
                                    && sharing
                                    && !dirty
                                    && survey.watch().unchanged(members)
                                    && graphs.snapshotVersion() == version
                                    && choice.server.equals(ServerIdentity.id()),
                            budget);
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
          disarm("rejected");
          supervision.ifPresent(TickSupervision::interrupt);
          replay.invalidate();
          rejected++;
          reason = Objects.toString(ex.getMessage(), "unknown");
          trial.ifPresent(test -> test.stop("rejected"));
          if (reason.startsWith("handover")) {
            handovers++;
          }
        }
      } catch (TrainObservations.BudgetExceeded exceeded) {
        skipBudget();
      } catch (RuntimeException | LinkageError error) {
        failed(player, error);
      } finally {
        if (testing && current == this && !trial.orElseThrow().active()) {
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
      if (fixed) {
        var ends = survey.measuredEnds();
        if (supervise) {
          if (!(plugin.getOccupancyManager() instanceof SimpleOccupancyManager manager)) {
            throw new IllegalArgumentException("unsupported-ledger");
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
              authority);
      mode = action;
      replay = new ShadowReplay(sync ? Runnable::run : worker, compare, supervise);
      tell(
          player,
          "started",
          Map.of("mode", fixed ? mode.toUpperCase(Locale.ROOT) : sync ? "SYNC" : "ASYNC"));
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
      if (timer != null) {
        release(timer::cancel);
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
