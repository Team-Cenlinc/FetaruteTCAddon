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
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResourceResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
import org.fetarute.fetaruteTCAddon.interlink.ServerIdentity;

/** 调试棒和命令共用的观察会话。全服最多一个，只有手工预览后才创建定时任务。 后台只计算图和数值，异步任务不持有玩家或列车。除管理员显式点名的封闭限速试验外，所有模式只读。 */
public final class SectionDiagnostics {
  private record Selection(Optional<String> server, UUID world, NodeId from, NodeId to) {}

  private final FetaruteTCAddon plugin;
  private final Map<UUID, Selection> selections = new HashMap<>();
  private volatile Session current;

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
    if (current != null && current.owner.equals(player)) {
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

  private void tell(Player player, String key, Map<String, String> args) {
    player.sendMessage(
        plugin.getLocaleManager().component("command.graph.block-section." + key, args));
  }

  /** 参数由 Cloud 的固定子命令提供。仅创建者可更改其会话，管理员可提前清除。 */
  public void execute(Player player, String action) {
    try {
      if (current != null
          && !current.owner.equals(player.getUniqueId())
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
        var choice = selections.get(player.getUniqueId());
        if (choice == null
            || !choice.server.equals(ServerIdentity.id())
            || !choice.world.equals(player.getWorld().getUID())) {
          tell(player, "select", Map.of());
          return;
        }
        if (current != null && current.plan == null) {
          tell(player, "working", Map.of());
          return;
        }
        stop();
        current = new Session(player, choice);
        current.start();
        tell(player, "working", Map.of());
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

  /** 管理员在已准备好的监督会话中点名。本命令不会等待列车出现，也不会沿用旧试验。 */
  public void brake(Player player, String name) {
    if (!Boolean.getBoolean("fetarute.cbtc.brakeTrial")
        || !player.hasPermission("fetarute.admin")) {
      tell(player, "trial-disabled", Map.of());
      return;
    }
    try {
      if (current == null
          || !current.owner.equals(player.getUniqueId())
          || !current.arm(player, name)) {
        tell(player, "trial-refused", Map.of());
      }
    } catch (TrainObservations.BudgetExceeded exceeded) {
      tell(player, "trial-refused", Map.of());
    } catch (RuntimeException | LinkageError error) {
      failed(player, error);
    }
  }

  private void failed(Player player, Throwable error) {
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
    private final UUID owner;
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
    private final GraphWorker worker =
        GraphWorker.start("FTA-cbtc-preview", plugin.getLoggerManager()::warn);
    private CompletableFuture<SectionPlan> future;
    private SectionPlan plan;
    private SectionSurvey survey;
    private boolean ready;
    private TrainObservations observations;
    private ShadowReplay replay;
    private Optional<TickSupervision> supervision = Optional.empty();
    private Optional<BrakeTrial> trial = Optional.empty();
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

    Session(Player player, Selection choice) {
      owner = player.getUniqueId();
      world = player.getWorld();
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
    }

    void start() {
      routes.addChangeListener(changed);
      var definitions = routes.entries();
      var selected = choice;
      var view = graph;
      future =
          CompletableFuture.supplyAsync(
              () -> SectionPlan.inspect(view, selected.from, selected.to, definitions), worker);
      timer = plugin.getServer().getScheduler().runTaskTimer(plugin, this, 1L, 1L);
    }

    void validate(Player player, TrainObservations.Budget budget) {
      if (survey != null) {
        survey.watch().validate(budget);
      }
      graphs.validateTrackSource(choice.world, source);
      if (dirty
          || !choice.server.equals(ServerIdentity.id())
          || graphs.snapshotVersion() != version
          || world != player.getWorld()
          || graphs.getStaleState(world).isPresent()
          || !player.hasPermission("fetarute.graph.query")) {
        throw new IllegalStateException("stale");
      }
      blocks.validate(graphs.edgeOverrides(choice.world), Instant.now(), budget);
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
      for (var edge : plan.edges()) {
        budget.check();
        var rail = graph.findEdge(edge);
        if (rail.isEmpty()
            || OccupancyResourceResolver.resourcesForEdge(graph, rail.get()).size() != 1) {
          return false;
        }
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
      plugin.getLoggerManager().info("CBTC 限速试验 " + owner + " " + choice + " " + name);
      reportTrial(player, trial.get());
      return true;
    }

    private void reportTrial(Player player, BrakeTrial test) {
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
        Player player, TickSupervision guard, ShadowFrame frame, TrainObservations.Budget budget) {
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
          (bound, cap) -> {
            budget.check();
            if (!observations.contains(bound, test.headId())) {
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
                          && test.active()
                          && !dirty
                          && choice.server.equals(ServerIdentity.id())
                          && graphs.snapshotVersion() == version
                          && sampledMembers == survey.watch().membershipVersion()
                          && guard.current(plugin.getOccupancyManager(), System.nanoTime());
                    });
          });
    }

    /** 预算不足的任务保留会话、待查轨形和车体记录，下一轮重新建立连续性。 */
    void skipBudget() {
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
      Player player = plugin.getServer().getPlayer(owner);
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
            } else {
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

    void observe(Player player, String action) {
      boolean supervise = action.equals("supervise");
      boolean sync = supervise || action.equals("sync");
      boolean compare = action.equals("compare");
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
          supervision = Optional.of(new TickSupervision(manager, plan, ends));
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
      replay = new ShadowReplay(sync ? Runnable::run : worker, compare);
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

    void info(Player player, TrainObservations.Budget budget) {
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
        tell(
            player,
            "supervision",
            Map.of(
                "continuous", Long.toString(stats.consecutive()),
                "interruptions", Long.toString(stats.interruptions()),
                "conflicts", Long.toString(stats.conflicts()),
                "overruns", Long.toString(stats.overruns()),
                "braking", Long.toString(stats.braking())));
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

    void show(Player player, ShadowFrame.Prediction p, String tag) {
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
