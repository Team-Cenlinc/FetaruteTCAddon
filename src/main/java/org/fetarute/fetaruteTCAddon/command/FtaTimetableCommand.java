package org.fetarute.fetaruteTCAddon.command;

import static org.fetarute.fetaruteTCAddon.command.CompanyAccessChecker.canManageCompany;
import static org.fetarute.fetaruteTCAddon.command.CompanyAccessChecker.canReadCompany;
import static org.fetarute.fetaruteTCAddon.command.CompanyAccessChecker.canReadCompanyNoCreateIdentity;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.company.api.CompanyQueryService;
import org.fetarute.fetaruteTCAddon.company.model.Company;
import org.fetarute.fetaruteTCAddon.company.model.Line;
import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.company.model.Route;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistPlanService;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistProfile;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistProfiles;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ResolvedConsistPlan;
import org.fetarute.fetaruteTCAddon.dispatcher.eta.model.RunCurveModel;
import org.fetarute.fetaruteTCAddon.dispatcher.eta.model.RunTimeModel;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.DepotSpawnPattern;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.LineSpawnMetadata;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.RouteDispatchMetadata;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnDirectiveParser;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnGroup;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnManager;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnPatternLength;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnPlan;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.BuildPool;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.CapacityReport;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.ConsistFleet;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.PublishedTimetables;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.ServiceGroupClassifier;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.Timetable;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableBuildOptions;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableBuildProgress;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableBuildResult;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableBuilder;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableConflictChecker;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableCsvExporter;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableEdgeSpeeds;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableHeadwayDefaults;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableOccupancyProjector;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetablePlatformPlanner;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableRouteMetadata;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableRoutePlan;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableService;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableSetBuilder;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableStatus;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableStop;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableTimingCalculator;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableTrip;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TurnaroundTable;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.VehicleDuty;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.VehicleDutyPlanner;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.scope.NeighborTimetable;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.scope.TimetableBaseline;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.scope.TimetableFootprint;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.scope.TimetableNeighborhoodLoader;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;
import org.fetarute.fetaruteTCAddon.storage.api.TransactionCallback;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.component.CommandComponent;
import org.incendo.cloud.context.CommandContext;
import org.incendo.cloud.context.CommandInput;
import org.incendo.cloud.parser.flag.CommandFlag;
import org.incendo.cloud.parser.standard.IntegerParser;
import org.incendo.cloud.parser.standard.StringParser;
import org.incendo.cloud.suggestion.SuggestionProvider;

/**
 * {@code /fta timetable} 命令：从运行网络生成时刻表并投入运行。
 *
 * <p>只有两步，不需要先在服务器上录制一遍实际运行：
 *
 * <ol>
 *   <li>{@code build} —— 按 route 定义、调度图限速与运营参数算出整份表，同时报出目标/实际服务比例与车辆交路边界。
 *   <li>{@code publish} —— 只有这一步才会改变列车行为。
 * </ol>
 *
 * <p>时刻表以<b>线路</b>为单位：一条线下的多条 route 通过 weight 分配服务比例，因此参数里没有 route。
 */
public final class FtaTimetableCommand {

  private static final int SUGGESTION_LIMIT = 20;
  private static final int PAGE_SIZE = 10;

  private final FetaruteTCAddon plugin;
  private final TimetableBuildJobs buildJobs = new TimetableBuildJobs();

  public FtaTimetableCommand(FetaruteTCAddon plugin) {
    this.plugin = Objects.requireNonNull(plugin, "plugin");
  }

  /** 报告里最多列出几条让车明细。 */
  static final int YIELD_DETAIL_LIMIT = 5;

  /** 「不设闲置上限」：一整天，计划窗口内等价于永不回收。回收关着时用它。 */
  private static final int NO_IDLE_LIMIT_SECONDS = 86_400;

  /** 注册 {@code /fta timetable} 子命令与补全。 */
  public void register(CommandManager<CommandSender> manager) {
    SuggestionProvider<CommandSender> companySuggestions = companySuggestions();
    SuggestionProvider<CommandSender> operatorSuggestions = operatorSuggestions();
    SuggestionProvider<CommandSender> lineSuggestions = lineSuggestions();
    SuggestionProvider<CommandSender> codeSuggestions = timetableCodeSuggestions(false);

    CommandFlag<Void> confirmFlag = CommandFlag.builder("confirm").build();
    var nameFlag = stringFlag("name", "\"<name>\"");
    var prefixFlag = stringFlag("prefix", "<tripCodePrefix>");
    var startFlag = stringFlag("start", "<HH:mm>");
    var endFlag = stringFlag("end", "<HH:mm>");
    var headwayFlag = intFlag("headway", "<seconds>", 10, 7200);
    var groupHeadwayFlag =
        CommandFlag.<CommandSender>builder("group-headway")
            .withComponent(
                CommandComponent.<CommandSender, String>builder(
                        "group-headway", StringParser.quotedStringParser())
                    .suggestionProvider(groupHeadwaySuggestions()))
            .asRepeatable()
            .build();
    var maxWaitFlag = intFlag("max-wait", "<seconds>", 0, 1800);
    var maxIdleFlag = intFlag("max-idle", "<seconds>", 30, 86400);
    var dwellFlag = intFlag("dwell", "<seconds>", 0, 600);
    var maxTripsFlag = intFlag("max-trips", "<trips>", 1, MAX_TRIPS_CEILING);
    var maxDutyFlag = intFlag("max-duty-minutes", "<minutes>", 1, 1440);
    var turnaroundFlag = intFlag("turnaround", "<seconds>", 0, 3600);
    var separationFlag = intFlag("separation", "<seconds>", 0, 3600);
    var maxCancelFlag = intFlag("max-cancel", "<trips>", 0, TimetableBuildOptions.MAX_TRIPS);
    CommandFlag<Void> strictFlag = CommandFlag.builder("strict").build();
    CommandFlag<Void> rapidStaggerFlag = CommandFlag.builder("rapid-stagger").build();
    var staggerMinutesFlag = intFlag("stagger-minutes", "<minutes>", 0, 1440);

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("timetable")
            .permission("fetarute.timetable")
            .handler(ctx -> sendHelp(ctx.sender())));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("timetable")
            .literal("build")
            .permission("fetarute.timetable.manage")
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("code", StringParser.quotedStringParser(), timetableCodeSuggestions(true))
            .flag(headwayFlag)
            .flag(groupHeadwayFlag)
            .flag(startFlag)
            .flag(endFlag)
            .flag(dwellFlag)
            .flag(maxTripsFlag)
            .flag(maxDutyFlag)
            .flag(turnaroundFlag)
            .flag(separationFlag)
            .flag(maxWaitFlag)
            .flag(maxIdleFlag)
            .flag(strictFlag)
            .flag(maxCancelFlag)
            .flag(rapidStaggerFlag)
            .flag(staggerMinutesFlag)
            .flag(nameFlag)
            .flag(prefixFlag)
            .handler(
                ctx ->
                    handleBuild(
                        ctx,
                        new BuildFlags(
                            ctx.flags().getValue(headwayFlag).orElse(null),
                            new ArrayList<>(ctx.flags().getAll(groupHeadwayFlag)),
                            ctx.flags().getValue(startFlag).orElse(null),
                            ctx.flags().getValue(endFlag).orElse(null),
                            intValue(ctx, dwellFlag, TimetableBuildOptions.DEFAULT_DWELL_SECONDS),
                            ctx.flags().getValue(maxTripsFlag).orElse(null),
                            intValue(
                                ctx,
                                maxDutyFlag,
                                VehicleDutyPlanner.Limits.DEFAULT_MAX_DURATION_SECONDS / 60),
                            ctx.flags().getValue(turnaroundFlag).orElse(null),
                            intValue(
                                ctx,
                                separationFlag,
                                TimetableBuildOptions.DEFAULT_SEPARATION_SECONDS),
                            ctx.flags().getValue(maxWaitFlag).orElse(null),
                            ctx.flags().getValue(maxIdleFlag).orElse(null),
                            ctx.flags().isPresent(strictFlag),
                            intValue(
                                ctx, maxCancelFlag, TimetableBuildOptions.DEFAULT_MAX_CANCEL_TRIPS),
                            ctx.flags().isPresent(rapidStaggerFlag),
                            ctx.flags().getValue(staggerMinutesFlag).orElse(null),
                            ctx.flags().getValue(nameFlag).orElse(null),
                            ctx.flags().getValue(prefixFlag).orElse(null)))));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("timetable")
            .literal("config")
            .permission("fetarute.timetable")
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .handler(this::handleConfig));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("timetable")
            .literal("list")
            .permission("fetarute.timetable")
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .handler(this::handleList));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("timetable")
            .literal("info")
            .permission("fetarute.timetable")
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("code", StringParser.quotedStringParser(), codeSuggestions)
            .optional(
                "page",
                IntegerParser.integerParser(1, 1000),
                CommandSuggestionProviders.placeholder("<page>"))
            .handler(this::handleInfo));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("timetable")
            .literal("duties")
            .permission("fetarute.timetable")
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("code", StringParser.quotedStringParser(), codeSuggestions)
            .optional(
                "page",
                IntegerParser.integerParser(1, 1000),
                CommandSuggestionProviders.placeholder("<page>"))
            .handler(this::handleDuties));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("timetable")
            .literal("neighbors")
            .permission("fetarute.timetable")
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("code", StringParser.quotedStringParser(), codeSuggestions)
            .handler(this::handleNeighbors));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("timetable")
            .literal("publish")
            .permission("fetarute.timetable.manage")
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("code", StringParser.quotedStringParser(), codeSuggestions)
            .handler(ctx -> handleStatusChange(ctx, TimetableStatus.PUBLISHED)));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("timetable")
            .literal("unpublish")
            .permission("fetarute.timetable.manage")
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("code", StringParser.quotedStringParser(), codeSuggestions)
            .handler(ctx -> handleStatusChange(ctx, TimetableStatus.DRAFT)));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("timetable")
            .literal("delete")
            .permission("fetarute.timetable.manage")
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("code", StringParser.quotedStringParser(), codeSuggestions)
            .flag(confirmFlag)
            .handler(ctx -> handleDelete(ctx, ctx.flags().isPresent(confirmFlag))));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("timetable")
            .literal("export")
            .permission("fetarute.timetable")
            .required("company", StringParser.quotedStringParser(), companySuggestions)
            .required("operator", StringParser.quotedStringParser(), operatorSuggestions)
            .required("line", StringParser.quotedStringParser(), lineSuggestions)
            .required("code", StringParser.quotedStringParser(), codeSuggestions)
            .optional(
                "limit",
                IntegerParser.integerParser(1, 200),
                CommandSuggestionProviders.placeholder("<limit>"))
            .handler(this::handleExport));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("timetable")
            .literal("status")
            .permission("fetarute.timetable")
            .handler(ctx -> handleRuntimeStatus(ctx.sender())));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("timetable")
            .literal("cancel")
            .permission("fetarute.timetable.manage")
            .required("job", StringParser.quotedStringParser(), buildJobSuggestions())
            .handler(ctx -> handleCancelBuild(ctx.sender(), ctx.get("job"))));
  }

  // ---------------------------------------------------------------- handlers

  private void sendHelp(CommandSender sender) {
    sender.sendMessage(Component.text("===== /fta timetable =====", NamedTextColor.DARK_AQUA));
    sender.sendMessage(hint("编表", "/fta timetable build <company> <operator> <line> <code>"));
    sender.sendMessage(
        Component.text(
            "    可选: --headway --group-headway <组>=<秒>（可重复） --start --end --dwell --max-trips"
                + " --max-duty-minutes --turnaround --separation --max-wait --max-idle --strict"
                + " --max-cancel（缺省为运营班次的 "
                + TimetableBuildOptions.DEFAULT_MAX_CANCEL_PERCENT
                + "%，至少 1 班） --name --prefix",
            NamedTextColor.DARK_GRAY));
    sender.sendMessage(hint("参数一览", "/fta timetable config <company> <operator> <line>"));
    sender.sendMessage(hint("列表", "/fta timetable list <company> <operator> <line>"));
    sender.sendMessage(hint("详情", "/fta timetable info <company> <operator> <line> <code>"));
    sender.sendMessage(hint("车辆交路", "/fta timetable duties <company> <operator> <line> <code>"));
    sender.sendMessage(hint("邻表", "/fta timetable neighbors <company> <operator> <line> <code>"));
    sender.sendMessage(hint("投入运行", "/fta timetable publish <company> <operator> <line> <code>"));
    sender.sendMessage(hint("撤出运行", "/fta timetable unpublish <company> <operator> <line> <code>"));
    sender.sendMessage(hint("导出 CSV", "/fta timetable export <company> <operator> <line> <code>"));
    sender.sendMessage(hint("运行态与编表进度", "/fta timetable status"));
    sender.sendMessage(hint("取消编表", "/fta timetable cancel <任务号|\"线路/code\">"));
    sender.sendMessage(hint("运行计划书（分时段频率与定点发车）", "/fta timetable plan"));
    sender.sendMessage(Component.text("时刻表由 FTCA 按路网算出，不需要先去实服录制。", NamedTextColor.GRAY));
    sender.sendMessage(
        Component.text(
            "同一 operator 下几条线写成 \"WS,MT\" 可以一起编表：共享相位与让车，每线一张表、整组发布、撤下、删除。"
                + "逗号要放在双引号里，不加引号客户端会把整条命令判错。",
            NamedTextColor.GRAY));
  }

  private void handleBuild(CommandContext<CommandSender> ctx, BuildFlags flags) {
    CommandSender sender = ctx.sender();
    Optional<StorageProvider> providerOpt = readyProvider(sender);
    if (providerOpt.isEmpty()) {
      return;
    }
    StorageProvider provider = providerOpt.get();
    List<ResolvedLine> lines = resolveLines(ctx, provider, true);
    if (lines == null) {
      return;
    }
    String code = ((String) ctx.get("code")).trim();
    if (code.isBlank()) {
      sender.sendMessage(Component.text("时刻表 code 不能为空。", NamedTextColor.RED));
      return;
    }
    // 时刻表一律用服务器时区：表上的时刻就是服务器钟面上的时刻。
    ZoneId zone = ZoneId.systemDefault();
    Optional<Integer> start = parseClock(flags.start());
    Optional<Integer> end = parseClock(flags.end());
    if ((flags.start() != null && start.isEmpty()) || (flags.end() != null && end.isEmpty())) {
      sender.sendMessage(Component.text("首末班时刻格式应为 HH:mm。", NamedTextColor.RED));
      return;
    }
    int serviceStart = start.orElse(TimetableBuildOptions.DEFAULT_SERVICE_START);
    int serviceEnd = end.orElse(TimetableBuildOptions.DEFAULT_SERVICE_END);
    Optional<String> windowProblem = serviceWindowProblem(serviceStart, serviceEnd);
    if (windowProblem.isPresent()) {
      sender.sendMessage(Component.text(windowProblem.get(), NamedTextColor.RED));
      return;
    }

    // 每条线各自收集 route（含本 operator 的走行线路）；几条线一起编时它们必须在同一个世界。
    boolean joint = lines.size() > 1;
    List<LineRoutes> members = new ArrayList<>();
    WorldGraph graph = null;
    for (ResolvedLine resolved : lines) {
      Optional<Timetable> existing =
          provider.timetables().findByLineAndCode(resolved.line().id(), code);
      if (existing.filter(Timetable::published).isPresent()) {
        sender.sendMessage(
            Component.text(
                resolved.line().code() + "/" + code + " 正在运行中，请先 unpublish 再重新 build。",
                NamedTextColor.RED));
        return;
      }
      LineRoutes member =
          collectRouteInputs(sender, provider, resolved, existing.map(Timetable::id));
      if (member == null) {
        return;
      }
      if (graph == null) {
        graph = member.graph();
      } else if (member.graph() != null && !member.graph().worldId().equals(graph.worldId())) {
        sender.sendMessage(
            Component.text(
                "联编的几条线必须在同一个世界：" + resolved.line().code() + " 不在。", NamedTextColor.RED));
        return;
      }
      members.add(member);
    }
    if (graph == null) {
      sender.sendMessage(
          Component.text("找不到覆盖这些线路的调度图快照，请先 /fta graph build。", NamedTextColor.RED));
      return;
    }

    // 每个交路组一个间隔：--group-headway 点名的 > --headway（全部组）> 组 baseline > 线路 baseline > 默认。
    // 多线联编时组键带线前缀（WS/full），--group-headway 既接受 full=150（凡有 full 组的线都用）也接受 WS/full=150。
    Map<String, Integer> explicitByGroup = parseGroupHeadways(sender, flags.groupHeadways());
    if (explicitByGroup == null) {
      return;
    }
    Map<String, Integer> groupIntervals = new java.util.TreeMap<>();
    Map<String, String> groupSources = new java.util.TreeMap<>();
    TimetableHeadwayDefaults.Choice headway = null;
    for (LineRoutes member : members) {
      Line line = member.line().line();
      TimetableHeadwayDefaults.Choice lineChoice =
          TimetableHeadwayDefaults.resolve(
              Optional.ofNullable(flags.headwaySeconds()),
              line.spawnFreqBaselineSec(),
              LineSpawnMetadata.parseGroups(line.metadata()));
      if (headway == null) {
        headway = lineChoice;
      }
      List<String> groupNames =
          ServiceGroupClassifier.classify(member.inputs()).groups().stream()
              .map(ServiceGroupClassifier.Group::name)
              .toList();
      Map<String, Integer> explicitForLine = new java.util.TreeMap<>();
      explicitByGroup.forEach(
          (key, seconds) -> {
            int slash = key.indexOf('/');
            if (slash < 0) {
              explicitForLine.put(key, seconds);
            } else if (key.substring(0, slash).equalsIgnoreCase(line.code())) {
              explicitForLine.put(key.substring(slash + 1), seconds);
            }
          });
      Map<String, TimetableHeadwayDefaults.Choice> groupChoices =
          TimetableHeadwayDefaults.resolveGroups(
              Optional.ofNullable(flags.headwaySeconds()),
              explicitForLine,
              line.spawnFreqBaselineSec(),
              LineSpawnMetadata.parseGroups(line.metadata()),
              groupNames);
      groupChoices.forEach(
          (group, choice) -> {
            String key = TimetableSetBuilder.groupKey(line.code(), Optional.of(group), joint);
            groupIntervals.put(key, choice.seconds());
            groupSources.put(key, choice.description());
          });
    }
    List<SpawnGroup> spawnGroups = new ArrayList<>();
    for (LineRoutes member : members) {
      spawnGroups.addAll(LineSpawnMetadata.parseGroups(member.line().line().metadata()));
    }
    MaxTripsChoice maxTrips = resolveMaxTrips(flags.maxTripsPerDuty(), spawnGroups);
    Map<UUID, Integer> maxTripsByRoute = maxTripsByRoute(flags.maxTripsPerDuty(), members);
    // 组上配了上限、却没有一条 route 认得这些组（route 没写 spawn_group）：实际全按默认排，来源照实写。
    String maxTripsSource =
        flags.maxTripsPerDuty() == null && maxTripsByRoute.isEmpty()
            ? "默认"
            : maxTrips.description();
    List<String> buildWarnings = new ArrayList<>();
    maxTripsOverrideWarning(flags.maxTripsPerDuty(), spawnGroups).ifPresent(buildWarnings::add);
    // --separation 不随表保存，而 publish 重检写死按默认值复算（见 scopeCheck）。两个数不一样时，
    // 同一张表在 build 与 publish 会被两把尺子量——设计里写明了两次分类必须一致，所以至少要说出来。
    if (flags.separationSeconds() != TimetableBuildOptions.DEFAULT_SEPARATION_SECONDS) {
      buildWarnings.add(
          "这次用的 --separation "
              + flags.separationSeconds()
              + "s 不会随表保存：publish 重检按默认的 "
              + TimetableBuildOptions.DEFAULT_SEPARATION_SECONDS
              + "s 复算，两次判据可能不一致。要长期生效得改默认值，不能只靠这个 flag。");
    }
    // 快车被卡按闭塞时间量：跟车规则取运行时配置，车长按出车编组。
    Map<UUID, Long> trainLengths = new java.util.HashMap<>();
    java.util.Set<String> unknownLength = new java.util.TreeSet<>();
    for (LineRoutes member : members) {
      member
          .trainLengths()
          .forEach((route, length) -> trainLengths.merge(route, length, Math::max));
    }
    for (LineRoutes member : members) {
      if (!member.consistPlans().byRoute().isEmpty()) {
        // 绑了编组方案的线由编表器按车型档案补车长，不看出车编组。
        continue;
      }
      for (TimetableBuilder.RouteInput route : member.inputs()) {
        if (!trainLengths.containsKey(route.routeId())) {
          unknownLength.add(route.routeCode());
        }
      }
    }
    TimetableBuildOptions.Following following =
        followingRules(
                plugin.getConfigManager() == null ? null : plugin.getConfigManager().current())
            .withTrainLengths(trainLengths);
    if (!unknownLength.isEmpty()) {
      buildWarnings.add(
          "读不到出车编组、车长未知：" + String.join("、", unknownLength) + "。快车跟在它们后面时，被卡按占用区间量，不按闭塞时间。");
    }
    TimetableBuildOptions unplanned =
        new TimetableBuildOptions(
            serviceStart,
            serviceEnd,
            Duration.ofSeconds(headway.seconds()),
            Duration.ofSeconds(flags.dwellSeconds()),
            new VehicleDutyPlanner.Limits(
                maxTrips.trips(),
                flags.maxDutyMinutes() * 60,
                // 不传 --turnaround 就不存在全线折返数：builder 按各 route 终到站的 dwell 建表。
                flags.turnaroundSeconds() == null
                    ? TurnaroundTable.none()
                    : TurnaroundTable.fixed(flags.turnaroundSeconds()),
                resolveMaxIdleSeconds(flags.maxIdleSeconds()),
                maxTripsByRoute,
                // 没给 --max-idle 时按发车间隔放宽：等下一班的车运行时不会被回收。
                flags.maxIdleSeconds() == null,
                0),
            flags.tripCodePrefix() == null ? "" : flags.tripCodePrefix(),
            zone,
            Duration.ofSeconds(flags.separationSeconds()),
            flags.strict(),
            groupIntervals,
            repairOptions(sender, flags.maxWaitSeconds()),
            following,
            // 顺推按运行时晚点追赶的停站压缩判：与运行时用同一份配置。
            timetableSettings().recoveryMinDwellSeconds(),
            flags.maxCancelTrips(),
            // 表上的喂车多停靠早到等点兑现：上限与运行时同一份配置，再被调度层的硬上限封顶。
            (int)
                Math.min(
                    holdMaxSeconds(),
                    org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationStopCoordinator
                        .HOLD_CEILING.toSeconds()));
    // 运行计划书：按（运营商，表编号）绑定；书里有错就不编表，不悄悄按没有计划书编。
    Optional<org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.plan.ResolvedPlan> plan =
        org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.plan.TimetablePlans.resolve(
            provider, members.get(0).line().operator().id(), code);
    if (plan.isPresent() && !plan.get().issues().isEmpty()) {
      sender.sendMessage(
          Component.text(
              "运行计划书 "
                  + plan.get().planCode()
                  + " 解析失败，没有编表："
                  + String.join("；", plan.get().issues()),
              NamedTextColor.RED));
      return;
    }
    org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.ServiceSchedule schedule =
        org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.ServiceSchedule.NONE;
    if (plan.isPresent()) {
      Map<String, List<String>> groupsByLine = new java.util.LinkedHashMap<>();
      java.util.Set<String> explicit = new java.util.HashSet<>();
      for (LineRoutes member : members) {
        String lineCode = member.line().line().code();
        List<String> names =
            ServiceGroupClassifier.classify(member.inputs()).groups().stream()
                .map(ServiceGroupClassifier.Group::name)
                .toList();
        groupsByLine.put(lineCode, names);
        for (String name : names) {
          // 与上面解析间隔同一规则：线路编号不分大小写，组名按原样比。两边口径不一时，被点名的组两个间隔都不生效。
          if (explicitByGroup.containsKey(name)
              || explicitByGroup.keySet().stream()
                  .anyMatch(
                      key -> {
                        int slash = key.indexOf('/');
                        return slash > 0
                            && key.substring(0, slash).equalsIgnoreCase(lineCode)
                            && key.substring(slash + 1).equals(name);
                      })) {
            explicit.add(TimetableSetBuilder.groupKey(lineCode, Optional.of(name), joint));
          }
        }
      }
      schedule =
          org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.ServiceSchedule.of(
              plan.get().pattern(), groupsByLine, joint, explicit);
      buildWarnings.add(
          "按运行计划书 "
              + plan.get().planCode()
              + " 编表：时段 "
              + plan.get().pattern().bands().size()
              + " 条、定点 "
              + plan.get().pattern().pins().size()
              + " 班"
              + (explicit.isEmpty()
                  ? ""
                  : "；--group-headway 点名的 " + String.join("、", explicit) + " 全天按命令给的间隔"));
    }
    TimetableBuildOptions options = unplanned.withSchedule(schedule);
    String timetableName = flags.name() == null ? code : flags.name();

    // 邻表输入（已发布表、无表线路的 route 与停靠）、足迹计算、邻表投影与 build 一起在异步线程做：已发布表一读就是
    // 几千行车次，放主线程每次 build 都要卡一两个 tick。一起编的几条线互相不算邻表——它们在同一次相位选择与修复里。
    Map<UUID, List<RouteStop>> myStops = new java.util.HashMap<>();
    Map<UUID, RouteDefinition> myDefinitions = new java.util.HashMap<>();
    List<TimetableNeighborhoodLoader.RouteCandidate> myRoutes = new ArrayList<>();
    List<UUID> lineIds = new ArrayList<>();
    List<TimetableSetBuilder.Member> setMembers = new ArrayList<>();
    RailGraph graphSnapshot = graph.graph();
    RunCurveModel model = runTimeModel(graph.worldId());
    for (LineRoutes member : members) {
      String display = displayCodeOf(member.line());
      lineIds.add(member.line().line().id());
      for (TimetableBuilder.RouteInput route : member.inputs()) {
        myStops.put(route.routeId(), route.stops());
        myDefinitions.put(route.routeId(), route.definition());
        if (member.ownRouteIds().contains(route.routeId())
            || myRoutes.stream().noneMatch(c -> c.routeId().equals(route.routeId()))) {
          myRoutes.add(
              new TimetableNeighborhoodLoader.RouteCandidate(
                  route.routeId(), route.routeCode(), display));
        }
      }
      setMembers.add(
          new TimetableSetBuilder.Member(
              new TimetableBuilder.BuildInput(
                      member.timetableId(),
                      member.line().company().id(),
                      member.line().operator().id(),
                      member.line().line().id(),
                      code,
                      timetableName,
                      member.inputs(),
                      graphSnapshot,
                      model,
                      Optional.empty())
                  .withFleet(fleetOf(member.consistPlans(), graph.worldId()))
                  .withCouplings(member.couplings()),
              member.line().line().code(),
              display,
              member.ownRouteIds()));
    }
    UUID footprintId =
        joint ? TimetableSetBuilder.jointTimetableId(code, lineIds) : members.get(0).timetableId();

    // 构建是纯 CPU 运算：时分积分、SWRR、派车、串行、让车、冲突扫描，目标间隔有真冲突时还要向上搜索几十次。
    // 输入全是不可变快照，放到异步线程跑；报告回到主线程，落库再交给异步事务（writeAsync）。
    String scope = lineArgumentOf(lines) + "/" + code;
    Optional<TimetableBuildJobs.Job> started =
        buildJobs.start(scope, sender.getName(), new java.util.HashSet<>(lineIds), code);
    if (started.isEmpty()) {
      String running =
          buildJobs
              .conflicting(new java.util.HashSet<>(lineIds), code)
              .map(job -> job.scope() + "（" + job.requester() + " 发起）")
              .orElse(scope);
      sender.sendMessage(
          Component.text("同一张表正在编：" + running + "，请等它编完。", NamedTextColor.RED)
              .append(Component.text(" "))
              .append(CommandUx.runAction("[查看进度]", "/fta timetable status", "正在进行的编表与所处阶段")));
      return;
    }
    TimetableBuildJobs.Job job = started.get();
    TimetableBuildProgress progress = job.progress();
    sender.sendMessage(
        Component.text(joint ? "正在按路网联编 " + lines.size() + " 条线…" : "正在按路网编表…", NamedTextColor.GRAY)
            .append(Component.text(" "))
            .append(CommandUx.runAction("[查看进度]", "/fta timetable status", "正在进行的编表与所处阶段")));
    if (flags.rapidStagger() || flags.staggerMinutes() != null) {
      sender.sendMessage(
          Component.text(
              "快车错峰已并入默认编表（周期层把快车被卡作为目标并允许慢车待避越行），--rapid-stagger 与 --stagger-minutes 不再需要，这次忽略。",
              NamedTextColor.GRAY));
    }
    Instant builtAt = Instant.now();
    int threads = buildThreads();
    TimetableHeadwayDefaults.Choice headwayChoice = headway;
    plugin
        .getServer()
        .getScheduler()
        .runTaskAsynchronously(
            plugin,
            () -> {
              TimetableSetBuilder.SetResult result;
              NeighborReport neighborReport;
              TimetablePlatformPlanner.Result platformPlans;
              try {
                progress.stage(TimetableBuildProgress.Stage.NEIGHBORS);
                NeighborInputs neighborInputs =
                    collectNeighborInputs(provider, lines, myRoutes, myStops, myDefinitions, model);
                TimetableConflictChecker.GraphIndex index =
                    TimetableConflictChecker.GraphIndex.of(graphSnapshot);
                TimetableFootprint footprint =
                    neighborInputs.footprint(graphSnapshot, index, footprintId);
                neighborReport = neighborInputs.report(graphSnapshot, index, footprint);
                List<NeighborTimetable> neighbors =
                    neighborInputs.project(graphSnapshot, index, footprint, options);
                progress.checkpoint();
                result =
                    new TimetableSetBuilder(progress, threads)
                        .build(
                            new TimetableSetBuilder.SetInput(setMembers, neighbors),
                            options,
                            builtAt);
                progress.checkpoint();
                progress.stage(TimetableBuildProgress.Stage.PLATFORMS);
                Map<UUID, Map<UUID, TimetableConflictChecker.RouteProfile>> tableProfiles =
                    tableProfiles(result, neighborInputs, graphSnapshot, index);
                platformPlans =
                    planPlatforms(
                        result,
                        tableProfiles,
                        neighborInputs,
                        graphSnapshot,
                        index,
                        neighbors,
                        options);
                platformPlans.requireFeasibleRestrictedAssignments();
                result =
                    withCapacity(
                        result, tableProfiles, platformPlans, index, options, model, graphSnapshot);
              } catch (TimetableBuildProgress.Cancelled cancelled) {
                plugin
                    .getServer()
                    .getScheduler()
                    .runTask(plugin, () -> sendBuildStopped(sender, scope));
                return;
              } catch (RuntimeException ex) {
                buildJobs.finish(job.id());
                plugin
                    .getServer()
                    .getScheduler()
                    .runTask(
                        plugin,
                        () ->
                            sender.sendMessage(
                                ex
                                        instanceof
                                        TimetablePlatformPlanner.RestrictedPlatformException
                                        restricted
                                    ? plugin
                                        .getLocaleManager()
                                        .component(
                                            restricted.messageKey(), restricted.placeholders())
                                    : Component.text(
                                        "编表失败：" + ex.getMessage(), NamedTextColor.RED)));
                return;
              } catch (Error error) {
                buildJobs.finish(job.id());
                throw error;
              }
              progress.stage(TimetableBuildProgress.Stage.REPORT);
              TimetableSetBuilder.SetResult built = result;
              NeighborReport neighbors = neighborReport;
              TimetablePlatformPlanner.Result platforms = platformPlans;
              plugin
                  .getServer()
                  .getScheduler()
                  .runTask(
                      plugin,
                      () -> {
                        // 编完到回主线程之间被取消：锁已经放掉，可能已有新的 build 在编同一张表，这份不能再落库。
                        // 抢到了就开始保存，此后取消不了。
                        if (!progress.beginSaving()) {
                          sendBuildStopped(sender, scope);
                          return;
                        }
                        Runnable release = () -> buildJobs.finish(job.id());
                        boolean saving = false;
                        try {
                          saving =
                              finishBuild(
                                  sender,
                                  provider,
                                  lines,
                                  built,
                                  platforms,
                                  options,
                                  model.settings(),
                                  headwayChoice,
                                  neighbors,
                                  groupSources,
                                  maxTripsSource,
                                  buildWarnings,
                                  progress.snapshot(),
                                  release);
                        } finally {
                          // 交给了落库就等事务结束再解锁；没走到落库（编表失败、拆表出错）当场解锁。
                          if (!saving) {
                            release.run();
                          }
                        }
                      });
            });
  }

  /**
   * 一条线在 build 里的输入。
   *
   * @param line 线路
   * @param inputs 参与的 route（含本 operator 的走行线路与显式指定的外方线路）
   * @param ownRouteIds 属于这条线的 route（车池与拆表归属）
   * @param graph 覆盖这条线的图快照
   * @param timetableId 这条线这份表的 id（已有草稿则沿用）
   * @param trainLengths 各 route 的保守车长（{@link #trainLengthsOf}）；读不到出车编组的不在里面
   * @param consistPlans 各 route 绑定的编组方案
   */
  private record LineRoutes(
      ResolvedLine line,
      List<TimetableBuilder.RouteInput> inputs,
      java.util.Set<UUID> ownRouteIds,
      WorldGraph graph,
      UUID timetableId,
      Map<UUID, Long> trainLengths,
      ConsistPlans consistPlans,
      org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.CouplingInputs couplings) {}

  /**
   * 一条线各 route 绑定的编组方案。
   *
   * @param byRoute route → 解析好的方案
   * @param routeCodes route → 代码（报告用）
   * @param issues 绑定了却查不到的方案等提示：这些 route 按没绑方案编表，与运行时一致
   */
  private record ConsistPlans(
      Map<UUID, ResolvedConsistPlan> byRoute, Map<UUID, String> routeCodes, List<String> issues) {
    static final ConsistPlans NONE = new ConsistPlans(Map.of(), Map.of(), List.of());
  }

  /** 收集一条线参与 build 的 route；没有可编表的班次或缺定义时提示并返回 null。 */
  private LineRoutes collectRouteInputs(
      CommandSender sender,
      StorageProvider provider,
      ResolvedLine resolved,
      Optional<UUID> existingId) {
    List<TimetableBuilder.RouteInput> routeInputs = new ArrayList<>();
    WorldGraph graph = null;
    boolean anyOperation = false;
    java.util.Set<UUID> own = new java.util.HashSet<>();
    for (Route route : provider.routes().listByLine(resolved.line().id())) {
      if (route != null && !spawnDisabled(route)) {
        own.add(route.id());
      }
    }
    // 停用发车的 route 不进表：按表运行只能给发车计划里的 route 出票，排进表里的班次到点发不出车，
    // 接这些班次的车会停在终点等一张永远不来的票，回库票又因为交路没跑完被拒。
    java.util.Set<String> disabled = new java.util.TreeSet<>();
    List<Route> routes = new ArrayList<>();
    for (Route route : collectRoutes(provider, resolved)) {
      if (spawnDisabled(route)) {
        disabled.add(route.code());
      } else {
        routes.add(route);
      }
    }
    // 直通运转：运营 route 显式指定的外方出库/回库线路也进 build，并优先于本 operator 搜到的同站线路。
    DeclaredRoutes declared = resolveDeclaredRoutes(sender, provider, routes);
    // 本 operator 范围之外的走行线路：借用它出库/回库，但它不受本表管辖（它所在线路自己的 headway 票照常发）。
    java.util.Set<UUID> externalRoutes = new java.util.HashSet<>();
    for (Route extra : declared.routes()) {
      if (spawnDisabled(extra)) {
        disabled.add(extra.code());
        continue;
      }
      if (routes.stream().noneMatch(route -> route.id().equals(extra.id()))) {
        routes.add(extra);
        externalRoutes.add(extra.id());
      }
    }
    if (!disabled.isEmpty()) {
      sender.sendMessage(
          Component.text(
              resolved.line().code()
                  + "：跳过停用发车（spawn_enabled=false）的 route "
                  + String.join("、", disabled)
                  + "。按表运行只能给发车计划里的 route 出票，排进表里也发不出车；要让它们进表，先 /fta route set … --spawn-enabled true。",
              NamedTextColor.YELLOW));
    }
    for (Route route : routes) {
      Optional<RouteDefinition> definitionOpt = plugin.findRouteDefinitionById(route.id());
      if (definitionOpt.isEmpty()) {
        sender.sendMessage(
            Component.text("跳过 route " + route.code() + "：交路定义未加载。", NamedTextColor.YELLOW));
        continue;
      }
      RouteDefinition definition = definitionOpt.get();
      if (graph == null) {
        graph = resolveGraph(definition).orElse(null);
      }
      List<RouteStop> stops = plugin.listRouteStopsById(route.id());
      TimetableBuilder.RouteInput routeInput =
          new TimetableBuilder.RouteInput(
              route.id(),
              route.code(),
              route.operationType(),
              readWeight(route),
              definition,
              stops,
              Optional.empty(),
              Optional.ofNullable(declared.typeOf().get(route.id())),
              externalRoutes.contains(route.id()),
              readSpawnGroup(route),
              RouteDispatchMetadata.enabled(route));
      // 带客的出库班（CREATE 且中途有停站）也是班次：DS 那种只有 CREATE + RETURN 的线一样能编表。
      anyOperation |=
          own.contains(route.id())
              && (route.operationType() == RouteOperationType.OPERATION
                  || (route.operationType() == RouteOperationType.CREATE
                      && !routeInput.dispatchByOperation()
                      && ServiceGroupClassifier.carriesPassengers(routeInput)));
      routeInputs.add(routeInput);
    }
    warnDeclaredWithoutSpawnService(sender, declared);
    if (!anyOperation) {
      sender.sendMessage(
          Component.text(
              resolved.line().code() + " 下没有可编表的班次：既没有 OPERATION route，也没有带客的 CREATE route。",
              NamedTextColor.RED));
      return null;
    }
    return new LineRoutes(
        resolved,
        routeInputs,
        own,
        graph,
        existingId.orElseGet(UUID::randomUUID),
        trainLengthsOf(routes, routeInputs),
        consistPlansOf(provider, routes),
        couplingInputsOf(routes, routeInputs));
  }

  /**
   * 加解编编表要用的出车编组与组合写法各段节数（主线程读 TrainCarts）。线上没有一条交路写了 DECP/COPL 时不读。
   *
   * <p>编组写法的来源与车长同一套：route metadata 写明的，其次首站 CRET 指向的车库牌子。
   */
  private org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.CouplingInputs
      couplingInputsOf(List<Route> routes, List<TimetableBuilder.RouteInput> inputs) {
    boolean any =
        inputs.stream()
            .flatMap(input -> input.stops().stream())
            .anyMatch(
                stop ->
                    org.fetarute
                            .fetaruteTCAddon
                            .dispatcher
                            .route
                            .RouteCouplingDirectives
                            .rawDecouple(stop)
                            .isPresent()
                        || org.fetarute
                            .fetaruteTCAddon
                            .dispatcher
                            .route
                            .RouteCouplingDirectives
                            .rawCouple(stop)
                            .isPresent());
    if (!any) {
      return org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.CouplingInputs.NONE;
    }
    SignNodeRegistry registry = plugin.getSignNodeRegistry();
    Map<UUID, String> patterns = new java.util.HashMap<>();
    Map<String, List<Integer>> sizes = new java.util.HashMap<>();
    for (TimetableBuilder.RouteInput input : inputs) {
      Optional<Route> route =
          routes.stream().filter(candidate -> candidate.id().equals(input.routeId())).findFirst();
      Optional<String> pattern =
          route
              .flatMap(DepotSpawnPattern::fromRoute)
              .or(
                  () ->
                      registry == null
                          ? Optional.empty()
                          : SpawnDirectiveParser.findDirectiveTarget(input.stops(), "CRET")
                              .map(NodeId::of)
                              .flatMap(depot -> DepotSpawnPattern.read(registry, depot)))
              .flatMap(org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistKey::tidy);
      if (pattern.isEmpty()) {
        continue;
      }
      patterns.put(input.routeId(), pattern.get());
      if (!sizes.containsKey(pattern.get())) {
        org.fetarute
            .fetaruteTCAddon
            .dispatcher
            .consist
            .CompositeSpawnPattern
            .parse(com.bergerkiller.bukkit.tc.TrainCarts.plugin, pattern.get())
            .ifPresent(parsed -> sizes.put(pattern.get(), parsed.partSizes()));
      }
    }
    return new org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.CouplingInputs(
        patterns, sizes);
  }

  /**
   * 各 route 绑定的编组方案（在 route 所属运营商下查）。没绑或编组方案服务未就绪的 route 不在其中；绑了却查不到方案的 route
   * 也不在其中（运行时同样按没绑方案出车），只记一条提示。
   *
   * <p>方案与车型档案取编组方案服务的快照（主线程解析好的），构建线程只读它。
   */
  private ConsistPlans consistPlansOf(StorageProvider provider, List<Route> routes) {
    Optional<ConsistPlanService> service = plugin.getConsistPlanService();
    if (service.isEmpty()) {
      return ConsistPlans.NONE;
    }
    Map<UUID, ResolvedConsistPlan> out = new java.util.LinkedHashMap<>();
    Map<UUID, String> codes = new java.util.LinkedHashMap<>();
    List<String> issues = new ArrayList<>();
    Map<UUID, Optional<UUID>> operatorByLine = new java.util.HashMap<>();
    for (Route route : routes) {
      Optional<String> name = ConsistPlanService.planNameOf(route.metadata());
      if (name.isEmpty()) {
        continue;
      }
      Optional<ResolvedConsistPlan> plan =
          operatorByLine
              .computeIfAbsent(
                  route.lineId(),
                  lineId -> provider.lines().findById(lineId).map(line -> line.operatorId()))
              .flatMap(operatorId -> service.get().plan(operatorId, name.get()));
      if (plan.isEmpty()) {
        issues.add(
            "route " + route.code() + " 绑定的编组方案 " + name.get() + " 不存在，按没绑方案编表（运行时同样按车库牌子出车）");
        continue;
      }
      out.put(route.id(), plan.get());
      codes.put(route.id(), route.code());
    }
    return new ConsistPlans(out, codes, issues);
  }

  /**
   * 编表用的车型：各方案里档案可用的车型各配一个走行模型（加减速取车型档案，限速再按车型最高速度封顶），以及各 route 的配比。 一条线都没绑方案时为空，编表与从前相同。
   *
   * <p>档案读不到的车型不参与编表，记一条提示；方案里一个可用车型都没有的 route 不能编表（运行时同样出不了车）。
   */
  private ConsistFleet fleetOf(ConsistPlans plans, UUID worldId) {
    if (plans.byRoute().isEmpty()) {
      return plans.issues().isEmpty()
          ? ConsistFleet.none()
          : new ConsistFleet(Map.of(), Map.of(), java.util.Set.of(), Map.of(), plans.issues());
    }
    RunCurveModel.Settings base =
        runCurveSettings(
            plugin.getConfigManager() == null ? null : plugin.getConfigManager().current());
    RunCurveModel.EdgeSpeedResolver edges =
        TimetableEdgeSpeeds.resolver(
            worldId == null ? Map.of() : plugin.getRailGraphService().edgeOverrides(worldId));
    Map<String, ConsistFleet.Consist> consists = new java.util.TreeMap<>();
    Map<UUID, List<ConsistFleet.Share>> shares = new java.util.LinkedHashMap<>();
    Map<UUID, String> blocked = new java.util.LinkedHashMap<>();
    List<String> issues = new ArrayList<>(plans.issues());
    plans
        .byRoute()
        .forEach(
            (routeId, plan) -> {
              String routeCode = plans.routeCodes().getOrDefault(routeId, routeId.toString());
              List<ConsistFleet.Share> routeShares = new ArrayList<>();
              for (ResolvedConsistPlan.Member member : plan.members()) {
                if (member.profile().isEmpty()) {
                  issues.add(
                      "route "
                          + routeCode
                          + " 的编组方案 "
                          + plan.plan().name()
                          + "：车型 "
                          + member.entry().pattern()
                          + " 读不到档案"
                          + describeIssues(member.resolution().issues())
                          + "，不参与编表");
                  continue;
                }
                ConsistProfile profile = member.profile().get();
                consists.computeIfAbsent(
                    member.key(),
                    key ->
                        new ConsistFleet.Consist(
                            key,
                            profile.pattern(),
                            new RunCurveModel(
                                base.withTrain(profile.accelBps2(), profile.decelBps2()),
                                capped(edges, profile.maxSpeedBps())),
                            profile.lengthBlocks(),
                            profile.spawnLimit()));
                routeShares.add(new ConsistFleet.Share(member.key(), member.weight()));
              }
              if (routeShares.isEmpty()) {
                blocked.put(routeId, "编组方案 " + plan.plan().name() + " 里没有读得到档案的车型");
              } else {
                shares.put(routeId, routeShares);
              }
            });
    return new ConsistFleet(consists, shares, java.util.Set.of(), blocked, issues);
  }

  private static String describeIssues(List<ConsistProfiles.Issue> issues) {
    List<String> parts = new ArrayList<>();
    for (ConsistProfiles.Issue issue : issues) {
      if (issue.blocking()) {
        parts.add(issue.kind().name() + (issue.detail().isBlank() ? "" : " " + issue.detail()));
      }
    }
    return parts.isEmpty() ? "" : "（" + String.join("；", parts) + "）";
  }

  /** 边限速按车型最高速度封顶；车型不限速时原样返回。 */
  private static RunCurveModel.EdgeSpeedResolver capped(
      RunCurveModel.EdgeSpeedResolver edges, java.util.OptionalDouble maxSpeedBps) {
    if (maxSpeedBps.isEmpty()) {
      return edges;
    }
    double max = maxSpeedBps.getAsDouble();
    return (graph, edge, fallback) -> Math.min(edges.resolve(graph, edge, fallback), max);
  }

  /**
   * route 显式停用了发车（{@code spawn_enabled=false}）。
   *
   * <p>发车计划不含这样的 route（{@code StorageSpawnManager} 同一口径），时刻表的票也就无处可出。缺省或写得认不出来都不算停用。
   */
  private static boolean spawnDisabled(Route route) {
    return !LineSpawnMetadata.readBoolean(route.metadata(), "spawn_enabled").orElse(true);
  }

  /**
   * 各 route 的保守车长，编表按它估前车何时把身后的线路放出来（与运行时尾部保护量车身同一口径，见 {@link SpawnPatternLength}）。
   *
   * <p>route 自己读得到出车编组（metadata 写明的，其次首站 CRET 指向的车库牌子，与出库同一来源）就用自己的； 读不到的（运营、回库 route 上的车是别的 route
   * 出的）取同一交路组里最长的，组里也没有就取这批 route 里最长的。都读不到时不放进结果，由编表报告车长未知。
   */
  private Map<UUID, Long> trainLengthsOf(
      List<Route> routes, List<TimetableBuilder.RouteInput> inputs) {
    SignNodeRegistry registry = plugin.getSignNodeRegistry();
    Map<String, java.util.OptionalLong> byPattern = new java.util.HashMap<>();
    Map<UUID, Long> own = new java.util.HashMap<>();
    Map<String, Long> byGroup = new java.util.HashMap<>();
    long longest = 0L;
    for (TimetableBuilder.RouteInput input : inputs) {
      Optional<Route> route =
          routes.stream().filter(candidate -> candidate.id().equals(input.routeId())).findFirst();
      Optional<String> pattern =
          route
              .flatMap(DepotSpawnPattern::fromRoute)
              .or(
                  () ->
                      registry == null
                          ? Optional.empty()
                          : SpawnDirectiveParser.findDirectiveTarget(input.stops(), "CRET")
                              .map(NodeId::of)
                              .flatMap(depot -> DepotSpawnPattern.read(registry, depot)));
      java.util.OptionalLong length =
          pattern
              .map(text -> byPattern.computeIfAbsent(text, SpawnPatternLength::of))
              .orElse(java.util.OptionalLong.empty());
      if (length.isEmpty()) {
        continue;
      }
      long blocks = length.getAsLong();
      own.put(input.routeId(), blocks);
      input.spawnGroup().ifPresent(group -> byGroup.merge(group, blocks, Math::max));
      longest = Math.max(longest, blocks);
    }
    Map<UUID, Long> out = new java.util.HashMap<>();
    for (TimetableBuilder.RouteInput input : inputs) {
      Long length = own.get(input.routeId());
      if (length == null) {
        length = input.spawnGroup().map(byGroup::get).orElse(null);
      }
      if (length == null && longest > 0L) {
        length = longest;
      }
      if (length != null) {
        out.put(input.routeId(), length);
      }
    }
    return Map.copyOf(out);
  }

  /**
   * 给编出来的表排计划站台（异步线程）：时刻用表上落库的时刻（{@link NeighborInputs#myProfiles}），与运行时、邻表同一口径。 编表失败时不排。
   *
   * <p>受限的允许集合（小于该站实际股道数）需要整段可用股道的证明，排程出错则拒绝保存；不限股道或覆盖全部股道的交路保留计划偏好兜底。 只看本次编的表，邻表的写法不影响。
   */
  private static TimetablePlatformPlanner.Result planPlatforms(
      TimetableSetBuilder.SetResult result,
      Map<UUID, Map<UUID, TimetableConflictChecker.RouteProfile>> profiles,
      NeighborInputs inputs,
      RailGraph graph,
      TimetableConflictChecker.GraphIndex index,
      List<NeighborTimetable> neighbors,
      TimetableBuildOptions options) {
    if (!result.success()) {
      return new TimetablePlatformPlanner.Result(Map.of(), 0, 0);
    }
    TimetablePlatformPlanner.Input input =
        new TimetablePlatformPlanner.Input(
            List.copyOf(result.tables().values()),
            profiles,
            inputs.stopsByRoute(),
            inputs.definitions(),
            graph,
            index,
            neighbors,
            options.serviceStartSecondOfDay(),
            (int) options.separation().toSeconds());
    try {
      return TimetablePlatformPlanner.plan(input);
    } catch (RuntimeException ex) {
      if (TimetablePlatformPlanner.hasRestrictedStops(input)) {
        throw new TimetablePlatformPlanner.RestrictedPlatformException(
            "command.timetable.build.restricted-plan-failed", "reason", String.valueOf(ex), ex);
      }
      return TimetablePlatformPlanner.Result.failed(ex.toString());
    }
  }

  /** 各张成品表的 route 投影（异步线程），时刻用表上落库的时刻：排计划站台与量瓶颈共用。编表失败时为空。 */
  private static Map<UUID, Map<UUID, TimetableConflictChecker.RouteProfile>> tableProfiles(
      TimetableSetBuilder.SetResult result,
      NeighborInputs inputs,
      RailGraph graph,
      TimetableConflictChecker.GraphIndex index) {
    Map<UUID, Map<UUID, TimetableConflictChecker.RouteProfile>> out = new java.util.HashMap<>();
    if (!result.success()) {
      return out;
    }
    for (Timetable table : result.tables().values()) {
      out.put(table.id(), inputs.myProfiles(table, graph, index));
    }
    return out;
  }

  /**
   * 给联编结果补上瓶颈报告（异步线程）：排完计划站台之后量，动态站台的停靠才有具体股道（{@link CapacityReport}）。
   *
   * <p>瓶颈只是报告：量的时候出错就不报这一节，表照常落库。
   */
  private TimetableSetBuilder.SetResult withCapacity(
      TimetableSetBuilder.SetResult result,
      Map<UUID, Map<UUID, TimetableConflictChecker.RouteProfile>> profiles,
      TimetablePlatformPlanner.Result platforms,
      TimetableConflictChecker.GraphIndex index,
      TimetableBuildOptions options,
      RunCurveModel model,
      RailGraph graph) {
    if (!result.success()) {
      return result;
    }
    try {
      CapacityReport.Report report =
          CapacityReport.measure(
              List.copyOf(result.tables().values()),
              profiles,
              platforms.plans(),
              index,
              options.following(),
              model,
              graph,
              options.serviceStartSecondOfDay(),
              CapacityReport.LIMIT);
      return new TimetableSetBuilder.SetResult(
          result.joint().withCapacity(report), result.tables(), result.baselines());
    } catch (RuntimeException ex) {
      plugin.getLogger().warning("瓶颈报告计算失败：" + ex);
      return result;
    }
  }

  /**
   * 构建完成后的主线程收尾：报告（联编时一份）、逐线落库、给出发布与查看入口。落库交给异步事务。
   *
   * @param progress 编完时的进度：报告里写用时与各用途的完整构建次数
   * @param saved 落库事务结束（成功、被拒或出错）后在主线程调用；返回 false 时不会被调用
   * @return 交给了落库为 true
   */
  private boolean finishBuild(
      CommandSender sender,
      StorageProvider provider,
      List<ResolvedLine> lines,
      TimetableSetBuilder.SetResult set,
      TimetablePlatformPlanner.Result platforms,
      TimetableBuildOptions options,
      RunCurveModel.Settings run,
      TimetableHeadwayDefaults.Choice headway,
      NeighborReport neighbors,
      Map<String, String> groupSources,
      String maxTripsSource,
      List<String> warnings,
      TimetableBuildProgress.Snapshot progress,
      Runnable saved) {
    TimetableBuildResult result = set.joint();
    TimetableBuildReportSender report = new TimetableBuildReportSender(sender, holdMaxSeconds());
    report.sendBuildReport(
        result, options, headway, groupSources, maxTripsSource, describeRun(run));
    sender.sendMessage(
        field(
            "编表用时",
            elapsed(progress.elapsed())
                + "，完整构建 "
                + progress.fullBuilds()
                + " 次（"
                + progress.describeTrials()
                + "）"));
    for (String warning : warnings) {
      sender.sendMessage(Component.text("  ! " + warning, NamedTextColor.YELLOW));
    }
    report.sendNeighborReport(neighbors, result.neighbors());
    report.sendExternalConflicts(
        result.externalConflictsAtTarget(),
        options.serviceStartSecondOfDay(),
        result.headwayRelaxed());
    if (!set.success()) {
      return false;
    }
    platforms
        .failure()
        .ifPresent(
            reason -> {
              plugin.getLogger().warning("计划站台排程失败：" + reason);
              sender.sendMessage(
                  Component.text("计划站台未排定（排程出错，详见控制台），运行时照常临时选台。", NamedTextColor.YELLOW));
            });
    if (!platforms.empty()) {
      sender.sendMessage(
          Component.text(
              "计划站台：已为 "
                  + platforms.planned()
                  + " 段动态站台停留排定股道"
                  + (platforms.unplaced() > 0
                      ? "；" + platforms.unplaced() + " 段在计划时段内没有空闲股道，运行时临时选台"
                      : "")
                  + "。",
              NamedTextColor.GRAY));
    }
    List<Timetable> tables = new ArrayList<>();
    for (ResolvedLine line : lines) {
      Timetable timetable = set.tables().get(line.line().id());
      if (timetable == null) {
        sender.sendMessage(
            Component.text(line.line().code() + " 没有拆出表来，这是一个不应发生的状态。", NamedTextColor.RED));
        return false;
      }
      tables.add(timetable);
    }
    // 联编的几张表一起落库：要么都存上，要么都不存。
    writeAsync(
        sender,
        provider,
        "保存时刻表失败",
        () -> {
          // 编表要几分钟，build 时查过的库况可能已经变了：先全部查完再写，有一张不行就都不写。
          for (int i = 0; i < tables.size(); i++) {
            Timetable timetable = tables.get(i);
            Optional<String> stale =
                staleSaveReason(
                    lines.get(i).line().code(),
                    timetable,
                    provider.timetables().findByLineAndCode(timetable.lineId(), timetable.code()));
            if (stale.isPresent()) {
              return stale;
            }
          }
          for (Timetable timetable : tables) {
            provider.timetables().save(timetable);
            provider
                .timetables()
                .replaceBaselines(
                    timetable.id(), set.baselines().getOrDefault(timetable.lineId(), List.of()));
            provider
                .timetables()
                .replacePlatformPlans(
                    timetable.id(), platforms.plans().getOrDefault(timetable.id(), List.of()));
          }
          return Optional.empty();
        },
        false,
        () -> report.sendSavedActions(lines, tables, lineArgumentOf(lines), options, result),
        saved);
    return true;
  }

  /**
   * 编完准备落库时，库里同线同 code 的表已经不是 build 开始时的样子：编表期间被投入运行（存草稿会把它改回未发布），或者冒出了另一张（存进去会撞同线同 code 的唯一约束）。
   *
   * @param lineCode 线路 code，用于提示
   * @param built 编出来的表
   * @param current 库里现在的同线同 code 表
   * @return 不能保存的理由
   */
  static Optional<String> staleSaveReason(
      String lineCode, Timetable built, Optional<Timetable> current) {
    if (current.isEmpty()) {
      return Optional.empty();
    }
    String table = lineCode + "/" + built.code();
    if (current.get().published()) {
      return Optional.of(table + " 在编表期间已投入运行，这次编表结果没有保存；如需替换，请先 unpublish 再重新 build。");
    }
    if (!current.get().id().equals(built.id())) {
      return Optional.of(table + " 在编表期间另有一份草稿存入，这次编表结果没有保存；请重新 build。");
    }
    return Optional.empty();
  }

  /**
   * 时刻表写库：在异步线程里用一个事务写完，需要时刷新已发布时刻表缓存，再回主线程收尾。
   *
   * <p>一张表就是几千行车次与交路。在主线程逐行自动提交要数秒，整个服务器跟着卡； 合成一个事务只需几十毫秒，放到异步线程后主线程完全不等。
   *
   * <p>{@code write} 返回拒绝理由时不刷新缓存、不执行收尾，理由原样回给发令者。拒绝必须在写任何东西之前判断： 事务照常提交，没有写入就没有副作用。
   *
   * @param failurePrefix 写库失败时提示的前缀
   * @param write 在事务里执行的写入；返回拒绝理由表示什么也没写
   * @param reloadPublished 写完是否刷新已发布时刻表缓存（改了发布状态或删了表时要）
   * @param onWritten 写成功后回到主线程执行
   */
  private void writeAsync(
      CommandSender sender,
      StorageProvider provider,
      String failurePrefix,
      TransactionCallback<Optional<String>> write,
      boolean reloadPublished,
      Runnable onWritten) {
    writeAsync(sender, provider, failurePrefix, write, reloadPublished, onWritten, () -> {});
  }

  /**
   * @param onSettled 事务结束后在主线程调用，不论写成、被拒还是出错；在 {@code onWritten} 之后
   */
  private void writeAsync(
      CommandSender sender,
      StorageProvider provider,
      String failurePrefix,
      TransactionCallback<Optional<String>> write,
      boolean reloadPublished,
      Runnable onWritten,
      Runnable onSettled) {
    plugin
        .getServer()
        .getScheduler()
        .runTaskAsynchronously(
            plugin,
            () -> {
              Optional<String> rejected;
              try {
                rejected = provider.transactionManager().execute(write);
                if (rejected.isEmpty() && reloadPublished) {
                  plugin.getTimetableService().ifPresent(service -> service.reload(provider));
                }
              } catch (StorageException ex) {
                String reason = failurePrefix + "：" + rootMessage(ex);
                plugin
                    .getServer()
                    .getScheduler()
                    .runTask(
                        plugin,
                        () -> {
                          try {
                            sender.sendMessage(Component.text(reason, NamedTextColor.RED));
                          } finally {
                            onSettled.run();
                          }
                        });
                return;
              } catch (RuntimeException | Error ex) {
                // 不是存储层的异常：照常抛出去留下堆栈，但事务已经结束，收尾不能漏。
                plugin.getServer().getScheduler().runTask(plugin, onSettled);
                throw ex;
              }
              Optional<String> outcome = rejected;
              plugin
                  .getServer()
                  .getScheduler()
                  .runTask(
                      plugin,
                      () -> {
                        try {
                          if (outcome.isPresent()) {
                            sender.sendMessage(Component.text(outcome.get(), NamedTextColor.RED));
                            return;
                          }
                          onWritten.run();
                        } finally {
                          onSettled.run();
                        }
                      });
            });
  }

  /** 事务管理器会把回调里的异常包一层"事务执行失败"，提示里要的是最里面那句。 */
  private static String rootMessage(Throwable error) {
    Throwable current = error;
    while (current.getCause() != null && current.getCause() != current) {
      current = current.getCause();
    }
    return current.getMessage() == null ? error.getMessage() : current.getMessage();
  }

  /** 几条线的写法：逗号分隔、不加引号，用于提示文字；填进可点命令时由 {@link CommandUx#quotedArguments} 加引号。 */
  private static String lineArgumentOf(List<ResolvedLine> lines) {
    List<String> codes = new ArrayList<>();
    for (ResolvedLine line : lines) {
      codes.add(line.line().code());
    }
    return String.join(",", codes);
  }

  /**
   * 运营 route 在 metadata 里显式指定的出库/回库走行线路（{@link TimetableRouteMetadata}）。
   *
   * @param routes 解析成功的线路（可能属于别的 operator / company）
   * @param typeOf 每条线路被指定为的类型；同一条线路被同时指定为出库与回库时按先读到的算
   */
  private record DeclaredRoutes(List<Route> routes, Map<UUID, RouteOperationType> typeOf) {}

  /** 解析本线路各运营 route 指定的走行线路：四段 code 逐级查库；找不到只警告不中断，因为没有它 build 也能照常做（只是该站班次可能被取消并说明原因）。 */
  private static DeclaredRoutes resolveDeclaredRoutes(
      CommandSender sender, StorageProvider provider, List<Route> routes) {
    Map<UUID, Route> found = new java.util.LinkedHashMap<>();
    Map<UUID, RouteOperationType> typeOf = new java.util.LinkedHashMap<>();
    for (Route route : routes) {
      if (route.operationType() != RouteOperationType.OPERATION) {
        continue;
      }
      for (String key :
          List.of(
              TimetableRouteMetadata.KEY_CREATE_ROUTE, TimetableRouteMetadata.KEY_RETURN_ROUTE)) {
        Optional<TimetableRouteMetadata.RouteRef> ref =
            TimetableRouteMetadata.read(route.metadata(), key);
        if (ref.isEmpty()) {
          continue;
        }
        Optional<Route> target = findRouteByRef(provider, ref.get());
        if (target.isEmpty()) {
          sender.sendMessage(
              Component.text(
                  "运营线路 " + route.code() + " 指定的走行线路 " + ref.get().format() + " 不存在，忽略。",
                  NamedTextColor.YELLOW));
          continue;
        }
        found.putIfAbsent(target.get().id(), target.get());
        typeOf.putIfAbsent(target.get().id(), TimetableRouteMetadata.typeOf(key));
      }
    }
    return new DeclaredRoutes(List.copyOf(found.values()), Map.copyOf(typeOf));
  }

  /** {@code <company>/<operator>/<line>/<route>} 四段 code 逐级查库。 */
  private static Optional<Route> findRouteByRef(
      StorageProvider provider, TimetableRouteMetadata.RouteRef ref) {
    return provider
        .companies()
        .findByCode(ref.company())
        .flatMap(company -> provider.operators().findByCompanyAndCode(company.id(), ref.operator()))
        .flatMap(operator -> provider.lines().findByOperatorAndCode(operator.id(), ref.line()))
        .flatMap(line -> provider.routes().findByLineAndCode(line.id(), ref.route()));
  }

  /**
   * 被指定的走行线路必须本身是可发车服务（所在 line 配了车库并开了发车），否则票发不出去 （运行时 {@code TIMETABLE_SPAWN_SKIP
   * reason=no-spawn-service}）。编表时就提醒，别等到运营那天。
   */
  private void warnDeclaredWithoutSpawnService(CommandSender sender, DeclaredRoutes declared) {
    if (declared.routes().isEmpty()) {
      return;
    }
    Optional<SpawnPlan> plan = plugin.getSpawnManager().map(SpawnManager::snapshotPlan);
    if (plan.isEmpty()) {
      return;
    }
    for (Route route : declared.routes()) {
      boolean served =
          plan.get().services().stream()
              .anyMatch(service -> service != null && route.id().equals(service.routeId()));
      if (!served) {
        sender.sendMessage(
            Component.text(
                "指定的走行线路 " + route.code() + " 不是可发车服务（所在线路未配置车库或未开启发车），按表运行时它的票会被跳过。",
                NamedTextColor.YELLOW));
      }
    }
  }

  /**
   * 参与编表的 route：本线路的全部 route，外加本运营商其他线路上的 CREATE/RETURN。
   *
   * <p>出库/回库线路经常挂在车库所在的那条线上而不是被服务的线路上；回收侧（ReclaimManager）也是按运营商范围找 RETURN 的，
   * 编表时用同一范围，才不会出现"回收能找到、编表却说没有回库线路"。
   */
  private static List<Route> collectRoutes(StorageProvider provider, ResolvedLine resolved) {
    Map<UUID, Route> out = new java.util.LinkedHashMap<>();
    for (Route route : provider.routes().listByLine(resolved.line().id())) {
      if (route != null) {
        out.put(route.id(), route);
      }
    }
    for (Line line : provider.lines().listByOperator(resolved.operator().id())) {
      if (line == null || line.id().equals(resolved.line().id())) {
        continue;
      }
      for (Route route : provider.routes().listByLine(line.id())) {
        if (route != null && route.operationType() != RouteOperationType.OPERATION) {
          out.putIfAbsent(route.id(), route);
        }
      }
    }
    return List.copyOf(out.values());
  }

  /**
   * 邻表计算需要的输入：全部在主线程读好，异步线程只做纯运算。
   *
   * @param published 已发布时刻表
   * @param displayCodeById 已发布时刻表的显示码
   * @param mine 我这份表的 route
   * @param unscheduled 本世界里不属于任何已发布表、也不属于我这条 line 的 route
   * @param stopsByRoute 上述全部 route 的停靠配置
   * @param definitions 上述全部 route 的交路定义（主线程解析好，异步线程不碰缓存）
   * @param runTimeModel 走行时分模型（与 build 同一个）
   * @param lineIds 我这几条 line（联编时不止一条）：它们名下的表互相不算邻表
   * @param myDisplayCode 我这份表的显示码
   */
  private record NeighborInputs(
      List<Timetable> published,
      Map<UUID, String> displayCodeById,
      List<TimetableNeighborhoodLoader.RouteCandidate> mine,
      List<TimetableNeighborhoodLoader.RouteCandidate> unscheduled,
      Map<UUID, List<RouteStop>> stopsByRoute,
      Map<UUID, RouteDefinition> definitions,
      RunTimeModel runTimeModel,
      java.util.Set<UUID> lineIds,
      String myDisplayCode,
      TimetableNeighborhoodLoader loader) {

    /** 主线程读好的 stops / definitions 变成 loader；同一份输入只建一个 loader，它内部缓存重算结果。 */
    static TimetableNeighborhoodLoader loaderOf(
        Map<UUID, RouteDefinition> definitions,
        Map<UUID, List<RouteStop>> stopsByRoute,
        Map<UUID, String> displayCodeById,
        RunTimeModel runTimeModel) {
      return new TimetableNeighborhoodLoader(
          new TimetableTimingCalculator(),
          runTimeModel,
          routeId -> Optional.ofNullable(definitions.get(routeId)),
          routeId -> stopsByRoute.getOrDefault(routeId, List.of()),
          timetable -> displayCodeById.getOrDefault(timetable.id(), timetable.code()));
    }

    /** build 用：我的 route 还没有落库时分，按当前图算足迹。 */
    TimetableFootprint footprint(
        RailGraph graph, TimetableConflictChecker.GraphIndex index, UUID timetableId) {
      return loader.footprintOf(timetableId, myDisplayCode, mine, graph, index);
    }

    /** 已落库的表用：路径按当前图、时刻按落库值，检查的是将要运行的那张表。 */
    Map<UUID, TimetableConflictChecker.RouteProfile> myProfiles(
        Timetable timetable, RailGraph graph, TimetableConflictChecker.GraphIndex index) {
      return loader.rebasedProfilesOf(timetable, graph, index);
    }

    NeighborReport report(
        RailGraph graph, TimetableConflictChecker.GraphIndex index, TimetableFootprint footprint) {
      return new NeighborReport(
          loader.footprints(published, lineIds, graph, index, footprint),
          loader.unscheduled(unscheduled, graph, index, footprint));
    }

    List<NeighborTimetable> project(
        RailGraph graph,
        TimetableConflictChecker.GraphIndex index,
        TimetableFootprint footprint,
        TimetableBuildOptions options) {
      return project(
          graph,
          index,
          footprint,
          options.serviceStartSecondOfDay(),
          options.horizonSeconds(),
          options.zoneId());
    }

    List<NeighborTimetable> project(
        RailGraph graph,
        TimetableConflictChecker.GraphIndex index,
        TimetableFootprint footprint,
        int serviceStartSecondOfDay,
        int horizonSeconds,
        ZoneId zone) {
      return loader.project(
          published,
          lineIds,
          graph,
          index,
          footprint,
          serviceStartSecondOfDay,
          horizonSeconds,
          zone,
          java.time.LocalDate.now(zone));
    }
  }

  record NeighborReport(
      List<TimetableNeighborhoodLoader.FootprintNeighbor> scheduled,
      List<TimetableNeighborhoodLoader.UnscheduledNeighbor> unscheduled) {}

  /** 对一份已落库的表做作用域检查的结果：邻表、基线是否仍对得上、与邻表的冲突。 */
  private record ScopeCheck(
      List<NeighborTimetable> neighbors,
      NeighborReport report,
      boolean baselinesMatch,
      TimetableConflictChecker.Report conflicts) {}

  private static String displayCodeOf(ResolvedLine resolved) {
    return resolved.company().code()
        + "/"
        + resolved.operator().code()
        + "/"
        + resolved.line().code();
  }

  /** 主线程读库：已发布表及其显示码、无表线路的 route、全部相关 route 的停靠配置与交路定义。 */
  private NeighborInputs collectNeighborInputs(
      StorageProvider provider,
      List<ResolvedLine> lines,
      List<TimetableNeighborhoodLoader.RouteCandidate> mine,
      Map<UUID, List<RouteStop>> knownStops,
      Map<UUID, RouteDefinition> knownDefinitions,
      RunTimeModel model) {
    Map<UUID, List<RouteStop>> stopsByRoute = new java.util.HashMap<>(knownStops);
    Map<UUID, RouteDefinition> definitions = new java.util.HashMap<>(knownDefinitions);
    for (TimetableNeighborhoodLoader.RouteCandidate route : mine) {
      stopsByRoute.computeIfAbsent(route.routeId(), id -> plugin.listRouteStopsById(id));
      if (!definitions.containsKey(route.routeId())) {
        plugin
            .findRouteDefinitionById(route.routeId())
            .ifPresent(def -> definitions.put(route.routeId(), def));
      }
    }
    java.util.Set<UUID> lineIds = new java.util.LinkedHashSet<>();
    List<String> displayCodes = new ArrayList<>();
    for (ResolvedLine resolved : lines) {
      lineIds.add(resolved.line().id());
      displayCodes.add(displayCodeOf(resolved));
    }
    List<Timetable> published = provider.timetables().listPublished();
    Map<UUID, String> displayCodeById = new java.util.HashMap<>();
    java.util.Set<UUID> scheduledLines = new java.util.HashSet<>();
    for (Timetable timetable : published) {
      scheduledLines.add(timetable.lineId());
      displayCodeById.put(
          timetable.id(), displayCodeOf(provider, timetable) + "/" + timetable.code());
      for (UUID routeId : timetable.routeIds()) {
        stopsByRoute.computeIfAbsent(routeId, id -> plugin.listRouteStopsById(id));
        plugin.findRouteDefinitionById(routeId).ifPresent(def -> definitions.put(routeId, def));
      }
    }
    List<TimetableNeighborhoodLoader.RouteCandidate> unscheduled = new ArrayList<>();
    for (Company company : provider.companies().listAll()) {
      for (Operator operator : provider.operators().listByCompany(company.id())) {
        for (Line line : provider.lines().listByOperator(operator.id())) {
          if (lineIds.contains(line.id()) || scheduledLines.contains(line.id())) {
            continue;
          }
          String lineCode = company.code() + "/" + operator.code() + "/" + line.code();
          for (Route route : provider.routes().listByLine(line.id())) {
            stopsByRoute.computeIfAbsent(route.id(), id -> plugin.listRouteStopsById(id));
            plugin
                .findRouteDefinitionById(route.id())
                .ifPresent(def -> definitions.put(route.id(), def));
            unscheduled.add(
                new TimetableNeighborhoodLoader.RouteCandidate(route.id(), route.code(), lineCode));
          }
        }
      }
    }
    return new NeighborInputs(
        published,
        displayCodeById,
        mine,
        unscheduled,
        stopsByRoute,
        definitions,
        model,
        lineIds,
        String.join("+", displayCodes),
        NeighborInputs.loaderOf(definitions, stopsByRoute, displayCodeById, model));
  }

  /** 已落库的表的 route 集合，供 publish 重检与 neighbors 命令。 */
  private static List<TimetableNeighborhoodLoader.RouteCandidate> routesOf(
      Timetable timetable, String displayCode) {
    List<TimetableNeighborhoodLoader.RouteCandidate> out = new ArrayList<>();
    for (TimetableRoutePlan plan : timetable.routePlans()) {
      if (plan.consist().isPresent()) {
        // 车型变体与基础 route 是同一条 route。
        continue;
      }
      out.add(
          new TimetableNeighborhoodLoader.RouteCandidate(
              plan.routeId(), plan.routeCode(), displayCode));
    }
    return out;
  }

  /**
   * 对一份已落库的表做作用域检查（异步线程）：投影邻表与我的表，比对基线，扫外部冲突。
   *
   * <p>基线全部对得上就不需要重扫——邻表没变，build 时的结论仍然成立。
   */
  private static ScopeCheck scopeCheck(
      NeighborInputs inputs, RailGraph graph, Timetable timetable, List<TimetableBaseline> stored) {
    TimetableConflictChecker.GraphIndex index = TimetableConflictChecker.GraphIndex.of(graph);
    // 我的表已经落库：投影用落库时分（与邻表同一口径），足迹直接从这份投影算，不再按当前图另算一遍。
    Map<UUID, TimetableConflictChecker.RouteProfile> profiles =
        new java.util.HashMap<>(inputs.myProfiles(timetable, graph, index));
    TimetableFootprint footprint =
        TimetableFootprint.of(timetable.id(), inputs.myDisplayCode(), profiles.values(), index);
    NeighborReport report = inputs.report(graph, index, footprint);
    List<NeighborTimetable> neighbors =
        inputs.project(
            graph,
            index,
            footprint,
            timetable.serviceStartSecondOfDay(),
            timetable.serviceEndSecondOfDay() - timetable.serviceStartSecondOfDay(),
            timetable.zoneId());
    boolean baselinesMatch =
        neighbors.size() == stored.size()
            && neighbors.stream()
                .allMatch(neighbor -> stored.stream().anyMatch(b -> b.matches(neighbor)));
    TimetableOccupancyProjector.Occupancy mine =
        TimetableOccupancyProjector.project(
            timetable, profiles, timetable.serviceStartSecondOfDay());
    List<TimetableConflictChecker.Movement> movements = new ArrayList<>(mine.movements());
    List<TimetableConflictChecker.Stay> stays = new ArrayList<>(mine.stays());
    for (NeighborTimetable neighbor : neighbors) {
      neighbor.profiles().forEach(profiles::putIfAbsent);
      movements.addAll(neighbor.movements());
      stays.addAll(neighbor.stays());
    }
    TimetableConflictChecker.Report conflicts =
        TimetableConflictChecker.check(
            index,
            profiles,
            movements,
            stays,
            TimetableBuildOptions.DEFAULT_SEPARATION_SECONDS,
            TimetableConflictChecker.vehicleOf(timetable));
    return new ScopeCheck(neighbors, report, baselinesMatch, conflicts);
  }

  private static List<TimetableBaseline> baselinesOf(Timetable timetable, ScopeCheck check) {
    Map<String, Integer> byOwner = check.conflicts().externalByOwner();
    List<TimetableBaseline> out = new ArrayList<>();
    for (NeighborTimetable neighbor : check.neighbors()) {
      out.add(
          TimetableBaseline.of(
              timetable.id(), neighbor, byOwner.getOrDefault(neighbor.displayCode(), 0)));
    }
    return out;
  }

  private static String displayCodeOf(StorageProvider provider, Timetable timetable) {
    String company =
        provider.companies().findById(timetable.companyId()).map(Company::code).orElse("?");
    String operator =
        provider.operators().findById(timetable.operatorId()).map(Operator::code).orElse("?");
    String line = provider.lines().findById(timetable.lineId()).map(Line::code).orElse("?");
    return company + "/" + operator + "/" + line;
  }

  /**
   * 编表参数一览：每项的<b>生效值</b>与<b>来源</b>，并给出改它的入口。
   *
   * <p>参数散在三处——命令行 flag、交路组 metadata、{@code config.yml}——而且各自的优先级链不一样。最难受的
   * 不是选项多，是不知道某个值到底从哪来、改哪里才生效：在交路组上配了 {@code maxOperationTrips} 却按默认值
   * 排表，症状会是「大交路的班次被大量取消」，离病因十万八千里。所以这里把来源和入口一起摆出来。
   *
   * <p>能持久化的给 {@code [改]}（写进交路组，之后每次构建都算数），只有 flag 的给 {@code [本次覆盖]}。
   * 两者的区别本身就是信息：点了才发现只能临时覆盖的那些，就是还缺持久化位置的。
   */
  private void handleConfig(CommandContext<CommandSender> ctx) {
    CommandSender sender = ctx.sender();
    Optional<StorageProvider> providerOpt = readyProvider(sender);
    if (providerOpt.isEmpty()) {
      return;
    }
    StorageProvider provider = providerOpt.get();
    ResolvedLine resolved = resolveLine(ctx, provider, false);
    if (resolved == null) {
      return;
    }
    // 取最新那张表的 code 会把这条线路的每张表连同它们的发车表与交路整个读出来（一张就可能有近千个
    // 班次），放在主线程上做会卡一跳。读在异步线程，渲染回主线程。
    plugin
        .getServer()
        .getScheduler()
        .runTaskAsynchronously(
            plugin,
            () -> {
              // build 的第四个位置参数是时刻表 code：线路已经有表就拿最新那张的，没有就留占位让用户填。
              // listByLine 按 code 字典序排，findFirst 拿到的是字典序第一张而不是最新那张——面板给出的
              // 每一条命令都会指向它，点下去就把别的表重建了。按 updatedAt 取最大才是"最新"。
              String tableCode =
                  provider.timetables().listByLine(resolved.line().id()).stream()
                      .max(Comparator.comparing(Timetable::updatedAt))
                      .map(Timetable::code)
                      .map(CommandUx::quoteCommandArgument)
                      .orElse("<code>");
              plugin
                  .getServer()
                  .getScheduler()
                  .runTask(plugin, () -> sendConfigPanel(sender, resolved, tableCode));
            });
  }

  /** 把参数面板发出去。{@code tableCode} 由 {@link #handleConfig} 在异步线程上取好。 */
  private void sendConfigPanel(CommandSender sender, ResolvedLine resolved, String tableCode) {
    Line line = resolved.line();
    List<SpawnGroup> groups = LineSpawnMetadata.parseGroups(line.metadata());
    // 命令参数认的是 code 不是 name，与报告里的重建命令同一口径。
    String scope =
        CommandUx.quotedArguments(
            resolved.company().code(), resolved.operator().code(), line.code());
    String buildPrefix = "/fta timetable build " + scope + " " + tableCode;
    String groupPrefix = "/fta route group set " + scope + " ";

    sender.sendMessage(
        Component.text("===== 编表参数 " + line.code() + " =====", NamedTextColor.DARK_AQUA));

    // 发车间隔走 build 用的同一个解析器。面板自己再推一条链的话，两边迟早算出不同的数，
    // 而"这个值到底从哪来"正是这个面板存在的唯一理由。
    Map<String, TimetableHeadwayDefaults.Choice> intervals =
        TimetableHeadwayDefaults.resolveGroups(
            Optional.empty(),
            Map.of(),
            line.spawnFreqBaselineSec(),
            groups,
            groups.stream().map(SpawnGroup::name).toList());
    if (groups.isEmpty()) {
      TimetableHeadwayDefaults.Choice headway =
          TimetableHeadwayDefaults.resolve(Optional.empty(), line.spawnFreqBaselineSec(), groups);
      sender.sendMessage(
          configRow(
              "发车间隔",
              headway.seconds() + "s",
              headway.description(),
              CommandUx.suggestAction("[本次覆盖]", buildPrefix + " --headway ", "只对这一次构建生效")));
    }
    intervals.forEach(
        (name, choice) ->
            sender.sendMessage(
                configRow(
                    "发车间隔 " + name,
                    choice.seconds() + "s",
                    choice.description(),
                    CommandUx.suggestAction(
                        "[改]",
                        groupPrefix + CommandUx.quoteCommandArgument(name) + " --baseline ",
                        "写进交路组，之后每次构建都算数"))));

    // 交路上限按组生效：每个组一行，[改] 写进那个组自己。
    for (SpawnGroup group : groups) {
      Optional<Integer> configured = group.maxOperationTrips().filter(trips -> trips > 0);
      int trips =
          configured
              .map(FtaTimetableCommand::clampMaxTrips)
              .orElse(VehicleDutyPlanner.Limits.DEFAULT_MAX_TRIPS);
      sender.sendMessage(
          configRow(
              "交路上限 " + group.name(),
              trips + " 班/交路",
              configured.isPresent() ? "交路组 maxOperationTrips" : "默认（组上没配）",
              CommandUx.suggestAction(
                  "[改]",
                  groupPrefix + CommandUx.quoteCommandArgument(group.name()) + " --max-trips ",
                  "写进交路组，之后每次构建都算数")));
    }
    if (groups.isEmpty()) {
      sender.sendMessage(
          configRow(
              "交路上限",
              VehicleDutyPlanner.Limits.DEFAULT_MAX_TRIPS + " 班/交路",
              "默认",
              CommandUx.suggestAction("[本次覆盖]", buildPrefix + " --max-trips ", "只对这一次构建生效")));
    }

    MaxIdleChoice idle = resolveMaxIdle(null);
    sender.sendMessage(
        configRow(
            "端点闲置上限",
            idle.seconds() >= NO_IDLE_LIMIT_SECONDS
                ? "不限"
                : idle.seconds() + "s（到站后的第一班放宽到一个半发车间隔）",
            idle.description(),
            CommandUx.suggestAction("[本次覆盖]", buildPrefix + " --max-idle ", "只对这一次构建生效")));

    ConfigManager.TimetableSettings settings =
        plugin.getConfigManager() != null && plugin.getConfigManager().current() != null
            ? plugin.getConfigManager().current().timetableSettings()
            : ConfigManager.TimetableSettings.defaults();
    sender.sendMessage(
        configRow(
            "单处让车上限",
            settings.assignToleranceSeconds() + "s",
            "config.yml 的 timetable.assign-tolerance-seconds",
            CommandUx.suggestAction("[本次覆盖]", buildPrefix + " --max-wait ", "只对这一次构建生效")));
    sender.sendMessage(
        configRow(
            "顺推可追回",
            settings.recoveryMinDwellSeconds() > 0
                ? "途中站最短停 " + settings.recoveryMinDwellSeconds() + "s"
                : "不按追回量判",
            "config.yml 的 timetable.recovery.min-dwell-seconds",
            Component.empty()));
    sender.sendMessage(
        configRow(
            "严格模式取消上限",
            "运营班次的 " + TimetableBuildOptions.DEFAULT_MAX_CANCEL_PERCENT + "%（至少 1 班）",
            "默认（无持久化位置），仅 --strict 时生效；--max-cancel 给绝对班数",
            CommandUx.suggestAction("[本次覆盖]", buildPrefix + " --max-cancel ", "只对这一次构建生效")));
    sender.sendMessage(
        configRow(
            "占用裕量",
            TimetableBuildOptions.DEFAULT_SEPARATION_SECONDS + "s",
            "默认（无持久化位置）",
            CommandUx.suggestAction("[本次覆盖]", buildPrefix + " --separation ", "只对这一次构建生效")));
    sender.sendMessage(
        configRow(
            "软余量",
            settings.softMarginSeconds() > 0 ? settings.softMarginSeconds() + "s" : "不留",
            "config.yml 的 timetable.soft-margin-seconds：周期层闭塞缓冲，前后车在同一闭塞分区上隔开的秒数；按它与它的一半降档试，与不加缓冲的表逐项比过才采用（车数不能多；首末班取消至多多 1 班、交路至多多 1 条）",
            Component.empty()));
    sender.sendMessage(
        configRow(
            "缺省停站",
            TimetableBuildOptions.DEFAULT_DWELL_SECONDS + "s",
            "默认（无持久化位置）",
            CommandUx.suggestAction("[本次覆盖]", buildPrefix + " --dwell ", "只对这一次构建生效")));
    RunCurveModel.Settings run =
        runCurveSettings(
            plugin.getConfigManager() == null ? null : plugin.getConfigManager().current());
    sender.sendMessage(
        configRow(
            "走行",
            describeRun(run),
            "config.yml 的 train（默认车种）与 runtime.approach-*，与运行时控车同一组",
            Component.empty()));
    sender.sendMessage(
        configRow(
            "停站开销",
            run.stationStopOverheadSeconds() + "s",
            "config.yml 的 timetable.station-stop-overhead-seconds：车站停车在 dwell 之外多算的秒数",
            Component.empty()));
    sender.sendMessage(
        configRow(
            "编表线程",
            buildThreads() + " 个",
            settings.buildThreads() == ConfigManager.TimetableSettings.AUTO_BUILD_THREADS
                ? "config.yml 的 timetable.build-threads（auto：核数的一半，至多 "
                    + BuildPool.DEFAULT_MAX_THREADS
                    + " 个）；只影响编表快慢，不影响结果"
                : "config.yml 的 timetable.build-threads；只影响编表快慢，不影响结果",
            Component.empty()));
    sender.sendMessage(
        configRow(
            "交路最长在线",
            VehicleDutyPlanner.Limits.DEFAULT_MAX_DURATION_SECONDS / 60 + " 分钟",
            "默认（无持久化位置）",
            CommandUx.suggestAction("[本次覆盖]", buildPrefix + " --max-duty-minutes ", "只对这一次构建生效")));
    sender.sendMessage(
        configRow(
            "折返时间",
            "按各 route 终到站停站（车站另加停站开销）",
            "默认（无持久化位置）",
            CommandUx.suggestAction("[本次覆盖]", buildPrefix + " --turnaround ", "给全线钉一个固定值")));

    maxTripsOverrideWarning(null, groups)
        .ifPresent(
            text -> sender.sendMessage(Component.text("  ! " + text, NamedTextColor.YELLOW)));
    sender.sendMessage(
        Component.text("  ")
            .append(CommandUx.suggestAction("[按这些参数构建]", buildPrefix, "不带任何覆盖 flag")));
  }

  /** 参数表的一行：名称、生效值、来源、动作。 */
  private static Component configRow(String name, String value, String source, Component action) {
    return Component.text("  " + name + ": ", NamedTextColor.GRAY)
        .append(Component.text(value, NamedTextColor.WHITE))
        .append(Component.text("  (" + source + ")  ", NamedTextColor.DARK_GRAY))
        .append(action);
  }

  private void handleList(CommandContext<CommandSender> ctx) {
    CommandSender sender = ctx.sender();
    Optional<StorageProvider> providerOpt = readyProvider(sender);
    if (providerOpt.isEmpty()) {
      return;
    }
    StorageProvider provider = providerOpt.get();
    ResolvedLine resolved = resolveLine(ctx, provider, false);
    if (resolved == null) {
      return;
    }
    List<Timetable> timetables = provider.timetables().listByLine(resolved.line().id());
    if (timetables.isEmpty()) {
      sender.sendMessage(Component.text("该线路下没有时刻表。", NamedTextColor.YELLOW));
      return;
    }
    sender.sendMessage(
        Component.text("===== 时刻表 " + resolved.line().code() + " =====", NamedTextColor.DARK_AQUA));
    for (Timetable timetable : timetables) {
      NamedTextColor color = timetable.published() ? NamedTextColor.GREEN : NamedTextColor.WHITE;
      sender.sendMessage(
          Component.text(
              "  "
                  + timetable.code()
                  + "  "
                  + timetable.status().name()
                  + "  班次="
                  + timetable.trips().size()
                  + "  route="
                  + timetable.routeIds().size()
                  + "  交路="
                  + timetable.duties().size(),
              color));
    }
  }

  private void handleInfo(CommandContext<CommandSender> ctx) {
    CommandSender sender = ctx.sender();
    Optional<StorageProvider> providerOpt = readyProvider(sender);
    if (providerOpt.isEmpty()) {
      return;
    }
    ResolvedTimetable resolved = resolveTimetable(ctx, providerOpt.get(), false);
    if (resolved == null) {
      return;
    }
    Timetable timetable = resolved.timetable();
    sender.sendMessage(
        Component.text("===== " + timetable.code() + " =====", NamedTextColor.DARK_AQUA));
    sender.sendMessage(field("名称", timetable.name()));
    sender.sendMessage(field("状态", timetable.status().name()));
    sender.sendMessage(field("时区", timetable.zoneId().getId()));
    sender.sendMessage(
        field(
            "计划窗口",
            TimetableCsvExporter.clock(timetable.serviceStartSecondOfDay())
                + " → "
                + TimetableCsvExporter.clock(timetable.serviceEndSecondOfDay())));
    List<TimetableBaseline> baselines =
        providerOpt.get().timetables().listBaselines(timetable.id());
    sender.sendMessage(
        field(
            "邻表基线",
            baselines.isEmpty()
                ? "无"
                : baselines.size() + " 份（用 /fta timetable neighbors 查看是否仍一致）"));
    sender.sendMessage(Component.text("  各 route 计划:", NamedTextColor.GRAY));
    // 区分车型时同一条 route 有基础计划与各车型的变体：基础计划数全部班次，变体只数这个车型跑的班次。
    Map<UUID, String> consistByDuty = new java.util.HashMap<>();
    for (VehicleDuty duty : timetable.duties()) {
      duty.consist().ifPresent(key -> consistByDuty.put(duty.id(), key));
    }
    Map<UUID, Integer> tripsByRoute = new java.util.HashMap<>();
    Map<String, Integer> tripsByRouteConsist = new java.util.HashMap<>();
    for (TimetableTrip trip : timetable.trips()) {
      tripsByRoute.merge(trip.routeId(), 1, Integer::sum);
      trip.dutyId()
          .map(consistByDuty::get)
          .ifPresent(key -> tripsByRouteConsist.merge(trip.routeId() + "|" + key, 1, Integer::sum));
    }
    for (TimetableRoutePlan plan : timetable.routePlans()) {
      Optional<String> consist = plan.consist().map(TimetableRoutePlan.ConsistVariant::key);
      long tripCount =
          consist
              .map(key -> tripsByRouteConsist.getOrDefault(plan.routeId() + "|" + key, 0))
              .orElseGet(() -> tripsByRoute.getOrDefault(plan.routeId(), 0));
      sender.sendMessage(
          Component.text(
              "    "
                  + plan.routeCode()
                  + consist.map(key -> " <" + key + ">").orElse("")
                  + (plan.operation() ? "  w=" + plan.weight() : "  [" + plan.kind().name() + "]")
                  + "  停靠="
                  + plan.stops().size()
                  + "  全程="
                  + plan.totalRunSeconds()
                  + "s  班次="
                  + tripCount,
              NamedTextColor.WHITE));
      for (TimetableStop stop : plan.stops()) {
        sender.sendMessage(
            Component.text(
                "      #"
                    + stop.stopSequence()
                    + "  "
                    + stop.stationCode().orElse(stop.nodeId().orElse("-"))
                    + "  到+"
                    + stop.arrivalOffsetSeconds()
                    + "s  开+"
                    + stop.departureOffsetSeconds()
                    + "s",
                NamedTextColor.GRAY));
      }
    }
    int page = ctx.<Integer>optional("page").orElse(1);
    List<TimetableTrip> trips = timetable.trips();
    int pages = Math.max(1, (trips.size() + PAGE_SIZE - 1) / PAGE_SIZE);
    int current = Math.min(page, pages);
    sender.sendMessage(
        Component.text(
            "  发车表（第 " + current + "/" + pages + " 页，共 " + trips.size() + " 趟）:",
            NamedTextColor.GRAY));
    int from = (current - 1) * PAGE_SIZE;
    int to = Math.min(trips.size(), from + PAGE_SIZE);
    for (int i = from; i < to; i++) {
      TimetableTrip trip = trips.get(i);
      String routeCode =
          timetable.routePlan(trip.routeId()).map(TimetableRoutePlan::routeCode).orElse("?");
      String dutyCode =
          trip.dutyId().flatMap(timetable::duty).map(VehicleDuty::dutyCode).orElse("-");
      sender.sendMessage(
          Component.text(
              "    "
                  + trip.tripCode()
                  + "  "
                  + trip.departureText()
                  + "  route="
                  + routeCode
                  + "  交路="
                  + dutyCode,
              NamedTextColor.WHITE));
    }
  }

  private void handleDuties(CommandContext<CommandSender> ctx) {
    CommandSender sender = ctx.sender();
    Optional<StorageProvider> providerOpt = readyProvider(sender);
    if (providerOpt.isEmpty()) {
      return;
    }
    ResolvedTimetable resolved = resolveTimetable(ctx, providerOpt.get(), false);
    if (resolved == null) {
      return;
    }
    Timetable timetable = resolved.timetable();
    List<VehicleDuty> duties = timetable.duties();
    if (duties.isEmpty()) {
      sender.sendMessage(Component.text("这份时刻表没有车辆交路。", NamedTextColor.YELLOW));
      return;
    }
    int page = ctx.<Integer>optional("page").orElse(1);
    int pages = Math.max(1, (duties.size() + PAGE_SIZE - 1) / PAGE_SIZE);
    int current = Math.min(page, pages);
    sender.sendMessage(
        Component.text(
            "===== 车辆交路 "
                + timetable.code()
                + "（第 "
                + current
                + "/"
                + pages
                + " 页，共 "
                + duties.size()
                + " 个）=====",
            NamedTextColor.DARK_AQUA));
    int from = (current - 1) * PAGE_SIZE;
    int to = Math.min(duties.size(), from + PAGE_SIZE);
    for (int i = from; i < to; i++) {
      VehicleDuty duty = duties.get(i);
      sender.sendMessage(
          Component.text(
              "  "
                  + duty.dutyCode()
                  + "  "
                  + TimetableCsvExporter.clock(duty.plannedStartSecondOfDay())
                  + " → "
                  + TimetableCsvExporter.clock(duty.plannedEndSecondOfDay())
                  + "  班次="
                  + duty.tripCount()
                  + "  在线="
                  + duty.plannedDurationSeconds()
                  + "s  收尾="
                  + duty.closeReason().name()
                  + duty.consist().map(consist -> "  车型=" + consist).orElse(""),
              NamedTextColor.WHITE));
      String createLeg =
          duty.createRouteId()
              .flatMap(timetable::routePlan)
              .map(plan -> "经 " + plan.routeCode() + " ")
              .orElse("首班自车库始发 ");
      String returnLeg =
          duty.returnRouteId()
              .flatMap(timetable::routePlan)
              .map(
                  plan ->
                      "经 "
                          + plan.routeCode()
                          + " "
                          + TimetableCsvExporter.clock(duty.returnSecondOfDay())
                          + " 发 ")
              .orElse("末班以销毁收尾 ");
      sender.sendMessage(
          Component.text(
              "      出库 "
                  + duty.startDepotNodeId()
                  + " "
                  + createLeg
                  + "→ 回库 "
                  + duty.endDepotNodeId()
                  + " "
                  + returnLeg,
              NamedTextColor.GRAY));
    }
  }

  private void handleStatusChange(CommandContext<CommandSender> ctx, TimetableStatus next) {
    CommandSender sender = ctx.sender();
    Optional<StorageProvider> providerOpt = readyProvider(sender);
    if (providerOpt.isEmpty()) {
      return;
    }
    StorageProvider provider = providerOpt.get();
    List<ResolvedLine> lines = resolveLines(ctx, provider, true);
    if (lines == null) {
      return;
    }
    String code = ((String) ctx.get("code")).trim();
    List<Timetable> tables = new ArrayList<>();
    for (ResolvedLine line : lines) {
      Optional<Timetable> timetable =
          provider.timetables().findByLineAndCode(line.line().id(), code);
      if (timetable.isEmpty()) {
        sender.sendMessage(
            Component.text("未找到时刻表：" + line.line().code() + "/" + code, NamedTextColor.RED));
        return;
      }
      tables.add(timetable.get());
    }
    if (next != TimetableStatus.PUBLISHED) {
      applyStatus(sender, provider, tables, next);
      return;
    }
    for (Timetable timetable : tables) {
      if (timetable.trips().isEmpty()) {
        sender.sendMessage(
            Component.text(
                timetable.code()
                    + "（"
                    + lineCodeOf(lines, timetable)
                    + "）一趟车都没有，publish 之后这条线会发不出车。",
                NamedTextColor.RED));
        return;
      }
    }
    // 发布前重检：邻表集合较 build 时有变化就重新扫一遍外部冲突。谁后发布谁避让，没有 --force。
    // 几张表一起发时互相不算邻表（它们本来就是一起编的），任一张与外部邻表撞上则整组不发。
    Map<UUID, List<TimetableBaseline>> stored = new java.util.LinkedHashMap<>();
    for (Timetable timetable : tables) {
      stored.put(timetable.id(), provider.timetables().listBaselines(timetable.id()));
    }
    WorldGraph worldGraph = graphForTimetable(tables.get(0));
    if (worldGraph == null) {
      boolean anyBaseline = stored.values().stream().anyMatch(list -> !list.isEmpty());
      if (anyBaseline) {
        sender.sendMessage(
            Component.text("找不到覆盖这条线路的调度图快照，无法对照邻表基线重检；请先 /fta graph build。", NamedTextColor.RED));
        return;
      }
      // build 时没有邻表：没有需要重检的路权约束，不该因为图快照还没建而把线路卡在 DRAFT。
      sender.sendMessage(Component.text("找不到调度图快照，跳过发布前重检（build 时没有邻表基线）。", NamedTextColor.YELLOW));
      publishAll(sender, provider, tables, Map.of(), Map.of());
      return;
    }
    RailGraph graph = worldGraph.graph();
    RunTimeModel model = runTimeModel(worldGraph.worldId());
    sender.sendMessage(Component.text("正在对照已发布邻表重检…", NamedTextColor.GRAY));
    // 邻表输入要读全部已发布表（几千行车次），与重检一起放异步线程。
    plugin
        .getServer()
        .getScheduler()
        .runTaskAsynchronously(
            plugin,
            () -> {
              Map<UUID, ScopeCheck> checks = new java.util.LinkedHashMap<>();
              try {
                for (int i = 0; i < tables.size(); i++) {
                  Timetable timetable = tables.get(i);
                  NeighborInputs inputs =
                      collectNeighborInputs(
                          provider,
                          lines,
                          routesOf(timetable, displayCodeOf(lines.get(i))),
                          Map.of(),
                          Map.of(),
                          model);
                  checks.put(
                      timetable.id(),
                      scopeCheck(
                          inputs,
                          graph,
                          timetable,
                          stored.getOrDefault(timetable.id(), List.of())));
                }
              } catch (RuntimeException ex) {
                String reason = "发布前重检失败：" + rootMessage(ex);
                plugin
                    .getServer()
                    .getScheduler()
                    .runTask(
                        plugin,
                        () -> sender.sendMessage(Component.text(reason, NamedTextColor.RED)));
                return;
              }
              plugin
                  .getServer()
                  .getScheduler()
                  .runTask(plugin, () -> finishPublish(sender, provider, tables, checks, stored));
            });
  }

  private static String lineCodeOf(List<ResolvedLine> lines, Timetable timetable) {
    for (ResolvedLine line : lines) {
      if (line.line().id().equals(timetable.lineId())) {
        return line.line().code();
      }
    }
    return "";
  }

  /**
   * 发布重检的主线程收尾：基线没变直接发；变了且有外部冲突则拒绝（整组）；变了但无冲突则更新基线再发。
   *
   * <p>重检在异步线程跑了一会儿，期间表可能被重新 build 或删除。这件事在写库的事务里回读核对（{@link #publishAll}）， 变了就拒绝，不把重检前的判断套到新表上。
   */
  private void finishPublish(
      CommandSender sender,
      StorageProvider provider,
      List<Timetable> tables,
      Map<UUID, ScopeCheck> checks,
      Map<UUID, List<TimetableBaseline>> stored) {
    boolean rejected = false;
    for (Timetable timetable : tables) {
      ScopeCheck check = checks.get(timetable.id());
      if (check.baselinesMatch()) {
        continue;
      }
      List<TimetableConflictChecker.Conflict> external = check.conflicts().external();
      if (!external.isEmpty()) {
        sender.sendMessage(
            Component.text(
                "TIMETABLE_PUBLISH_REJECTED：邻表自 build 以来有变化，与已发布邻表有 "
                    + external.size()
                    + " 处冲突，拒绝发布。请重新 build 避让后再发布。",
                NamedTextColor.RED));
        new TimetableBuildReportSender(sender, holdMaxSeconds())
            .sendExternalConflicts(external, timetable.serviceStartSecondOfDay(), false);
        rejected = true;
      }
    }
    if (rejected) {
      if (tables.size() > 1) {
        sender.sendMessage(Component.text("整组一张都没有发布。", NamedTextColor.RED));
      }
      return;
    }
    publishAll(sender, provider, tables, checks, stored);
  }

  /**
   * 把几张表一起置为 PUBLISHED：同一个时刻，互相的基线也记这个时刻（它们从此互为已发布邻表，updatedAt 要对得上）；外部邻表的基线按重检结果更新。
   *
   * <p>写库在一个事务里：先回读核对重检期间表没被删、没被重新 build，再写基线、翻状态。只翻状态，不重写车次。
   *
   * <p>同一线路时段重叠的旧表在同一事务里撤为草稿：两张表同时生效时每个班次都会出两张票，接不到车的那张挂满容差作废、登记取消。
   */
  private void publishAll(
      CommandSender sender,
      StorageProvider provider,
      List<Timetable> tables,
      Map<UUID, ScopeCheck> checks,
      Map<UUID, List<TimetableBaseline>> stored) {
    Instant now = Instant.now();
    java.util.Set<UUID> setIds = new java.util.HashSet<>();
    for (Timetable timetable : tables) {
      setIds.add(timetable.id());
    }
    Map<UUID, List<TimetableBaseline>> refreshed = new java.util.LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    List<String> replaced = new java.util.concurrent.CopyOnWriteArrayList<>();
    for (Timetable timetable : tables) {
      ScopeCheck check = checks.get(timetable.id());
      boolean refresh = tables.size() > 1 || (check != null && !check.baselinesMatch());
      if (!refresh) {
        continue;
      }
      List<TimetableBaseline> baselines =
          check == null ? new ArrayList<>() : new ArrayList<>(baselinesOf(timetable, check));
      for (TimetableBaseline old : stored.getOrDefault(timetable.id(), List.of())) {
        if (setIds.contains(old.neighborTimetableId())) {
          baselines.add(
              new TimetableBaseline(
                  timetable.id(),
                  old.neighborTimetableId(),
                  old.neighborCode(),
                  now,
                  old.sharedResources(),
                  old.conflictsAtTarget(),
                  old.staleAgainstGraph()));
        }
      }
      refreshed.put(timetable.id(), baselines);
      if (check != null && !check.baselinesMatch()) {
        notes.add(timetable.code() + "：邻表有变化但无冲突，已更新基线。");
      }
    }
    writeAsync(
        sender,
        provider,
        "发布失败",
        () -> {
          for (Timetable before : tables) {
            Optional<Timetable> current = provider.timetables().findById(before.id());
            if (current.isEmpty()) {
              return Optional.of(before.code() + " 在重检期间被删除，取消发布。");
            }
            if (!current.get().updatedAt().equals(before.updatedAt())) {
              return Optional.of(before.code() + " 在重检期间被修改（例如重新 build），请重新 publish。");
            }
          }
          refreshed.forEach(provider.timetables()::replaceBaselines);
          for (Timetable timetable : tables) {
            for (Timetable other : provider.timetables().listByLine(timetable.lineId())) {
              if (other.published()
                  && !setIds.contains(other.id())
                  && PublishedTimetables.overlaps(timetable, other)) {
                provider.timetables().updateStatus(other.id(), TimetableStatus.DRAFT, now);
                replaced.add(other.code() + " → DRAFT（被 " + timetable.code() + " 取代）");
              }
            }
            provider.timetables().updateStatus(timetable.id(), TimetableStatus.PUBLISHED, now);
          }
          return Optional.empty();
        },
        true,
        () -> {
          for (String note : notes) {
            sender.sendMessage(Component.text(note, NamedTextColor.GRAY));
          }
          for (String line : replaced) {
            sender.sendMessage(Component.text(line, NamedTextColor.YELLOW));
          }
          for (Timetable timetable : tables) {
            sender.sendMessage(
                Component.text(timetable.code() + " → PUBLISHED", NamedTextColor.GREEN));
          }
          boolean enabled =
              plugin
                  .getTimetableService()
                  .map(service -> service.settings().enabled())
                  .orElse(false);
          if (!enabled) {
            sender.sendMessage(
                Component.text(
                    "注意：config.yml 的 timetable.enabled 仍为 false，这份表暂时不会影响任何列车。",
                    NamedTextColor.YELLOW));
          }
        });
  }

  /** 撤下或归档：只翻状态，写完刷新已发布时刻表缓存。发布走 {@link #publishAll}（要先对照邻表重检）。 */
  private void applyStatus(
      CommandSender sender,
      StorageProvider provider,
      List<Timetable> tables,
      TimetableStatus next) {
    Instant now = Instant.now();
    writeAsync(
        sender,
        provider,
        "更新时刻表状态失败",
        () -> {
          for (Timetable timetable : tables) {
            provider.timetables().updateStatus(timetable.id(), next, now);
          }
          return Optional.empty();
        },
        true,
        () -> {
          for (Timetable timetable : tables) {
            sender.sendMessage(
                Component.text(timetable.code() + " → " + next.name(), NamedTextColor.YELLOW));
          }
        });
  }

  /** 从表里任意一条 route 的定义找到它所在世界的图快照。 */
  private WorldGraph graphForTimetable(Timetable timetable) {
    for (TimetableRoutePlan plan : timetable.routePlans()) {
      Optional<WorldGraph> graph =
          plugin.findRouteDefinitionById(plan.routeId()).flatMap(this::resolveGraph);
      if (graph.isPresent()) {
        return graph.get();
      }
    }
    return null;
  }

  /** 图快照连同它所属的世界：限速覆盖表按世界存，编表要拿对世界的那份。 */
  private record WorldGraph(UUID worldId, RailGraph graph) {}

  /** 只读：列出与本表共用资源的邻表、基线是否仍对得上、当前外部冲突。 */
  private void handleNeighbors(CommandContext<CommandSender> ctx) {
    CommandSender sender = ctx.sender();
    Optional<StorageProvider> providerOpt = readyProvider(sender);
    if (providerOpt.isEmpty()) {
      return;
    }
    StorageProvider provider = providerOpt.get();
    ResolvedTimetable resolved = resolveTimetable(ctx, provider, false);
    if (resolved == null) {
      return;
    }
    Timetable timetable = resolved.timetable();
    ResolvedLine line = new ResolvedLine(resolved.company(), resolved.operator(), resolved.line());
    WorldGraph worldGraph = graphForTimetable(timetable);
    if (worldGraph == null) {
      sender.sendMessage(Component.text("找不到覆盖这条线路的调度图快照。", NamedTextColor.RED));
      return;
    }
    RailGraph graph = worldGraph.graph();
    NeighborInputs inputs =
        collectNeighborInputs(
            provider,
            List.of(line),
            routesOf(timetable, displayCodeOf(line)),
            Map.of(),
            Map.of(),
            runTimeModel(worldGraph.worldId()));
    List<TimetableBaseline> stored = provider.timetables().listBaselines(timetable.id());
    plugin
        .getServer()
        .getScheduler()
        .runTaskAsynchronously(
            plugin,
            () -> {
              ScopeCheck check = scopeCheck(inputs, graph, timetable, stored);
              plugin
                  .getServer()
                  .getScheduler()
                  .runTask(
                      plugin,
                      () -> {
                        sender.sendMessage(
                            Component.text(
                                "===== 邻表 "
                                    + timetable.code()
                                    + "（"
                                    + timetable.status().name()
                                    + "）=====",
                                NamedTextColor.DARK_AQUA));
                        sender.sendMessage(
                            field(
                                "基线",
                                stored.isEmpty()
                                    ? "无（build 时没有邻表，或基线尚未落库）"
                                    : check.baselinesMatch() ? "与当前邻表一致" : "已过期：邻表自 build 以来有变化"));
                        List<TimetableBuildResult.NeighborSummary> summaries = new ArrayList<>();
                        Map<String, Integer> byOwner = check.conflicts().externalByOwner();
                        for (NeighborTimetable neighbor : check.neighbors()) {
                          summaries.add(
                              TimetableBuildResult.NeighborSummary.of(
                                  neighbor, byOwner.getOrDefault(neighbor.displayCode(), 0)));
                        }
                        TimetableBuildReportSender neighborReport =
                            new TimetableBuildReportSender(sender, holdMaxSeconds());
                        neighborReport.sendNeighborReport(check.report(), summaries);
                        neighborReport.sendExternalConflicts(
                            check.conflicts().external(),
                            timetable.serviceStartSecondOfDay(),
                            false);
                      });
            });
  }

  private void handleDelete(CommandContext<CommandSender> ctx, boolean confirmed) {
    CommandSender sender = ctx.sender();
    Optional<StorageProvider> providerOpt = readyProvider(sender);
    if (providerOpt.isEmpty()) {
      return;
    }
    StorageProvider provider = providerOpt.get();
    List<ResolvedLine> lines = resolveLines(ctx, provider, true);
    if (lines == null) {
      return;
    }
    String code = ((String) ctx.get("code")).trim();
    List<Timetable> tables = new ArrayList<>();
    for (ResolvedLine line : lines) {
      Optional<Timetable> timetable =
          provider.timetables().findByLineAndCode(line.line().id(), code);
      if (timetable.isEmpty()) {
        sender.sendMessage(
            Component.text("未找到时刻表：" + line.line().code() + "/" + code, NamedTextColor.RED));
        return;
      }
      tables.add(timetable.get());
    }
    if (!confirmed) {
      sender.sendMessage(locale().component("command.common.confirm-required"));
      return;
    }
    writeAsync(
        sender,
        provider,
        "删除时刻表失败",
        () -> {
          for (Timetable timetable : tables) {
            provider.timetables().delete(timetable.id());
          }
          return Optional.empty();
        },
        true,
        () ->
            sender.sendMessage(
                Component.text(
                    "已删除时刻表 "
                        + lineArgumentOf(lines)
                        + "/"
                        + code
                        + (tables.size() > 1 ? "（" + tables.size() + " 张）" : ""),
                    NamedTextColor.DARK_AQUA)));
  }

  private void handleExport(CommandContext<CommandSender> ctx) {
    CommandSender sender = ctx.sender();
    Optional<StorageProvider> providerOpt = readyProvider(sender);
    if (providerOpt.isEmpty()) {
      return;
    }
    ResolvedTimetable resolved = resolveTimetable(ctx, providerOpt.get(), false);
    if (resolved == null) {
      return;
    }
    int limit = ctx.<Integer>optional("limit").orElse(40);
    List<String> lines =
        TimetableCsvExporter.export(resolved.timetable()).lines().limit(limit + 1L).toList();
    for (String line : lines) {
      sender.sendMessage(Component.text(line, NamedTextColor.GRAY));
    }
    sender.sendMessage(Component.text("（仅显示前 " + limit + " 行，完整数据请查库）", NamedTextColor.DARK_GRAY));
  }

  private void handleRuntimeStatus(CommandSender sender) {
    sendRuntimeStatus(sender);
    sendBuildJobs(sender);
  }

  /** 正在进行的编表：阶段、正在试什么、完整构建了几次。次数在涨就是在干活，不是卡死。 */
  private void sendBuildJobs(CommandSender sender) {
    describeBuildJobs(buildJobs.list()).forEach(sender::sendMessage);
  }

  static List<Component> describeBuildJobs(List<TimetableBuildJobs.Job> jobs) {
    List<Component> lines = new ArrayList<>();
    lines.add(Component.text("===== 编表 =====", NamedTextColor.DARK_AQUA));
    if (jobs.isEmpty()) {
      lines.add(Component.text("  当前没有正在进行的编表。", NamedTextColor.GRAY));
      return lines;
    }
    for (TimetableBuildJobs.Job job : jobs) {
      TimetableBuildProgress.Snapshot snapshot = job.progress().snapshot();
      Component header =
          Component.text("  " + job.scope(), NamedTextColor.WHITE)
              .append(
                  Component.text(
                      "  " + job.requester() + " 发起，已用 " + elapsed(snapshot.elapsed()) + " ",
                      NamedTextColor.GRAY));
      lines.add(
          job.progress().saving()
              ? header.append(Component.text("（正在保存，不能取消）", NamedTextColor.GRAY))
              : header.append(
                  CommandUx.runAction(
                      "[取消]",
                      "/fta timetable cancel " + job.shortId(),
                      "停止这次编表，不保存；等完当前这一次完整构建就停")));
      lines.add(
          field(
              "  阶段", snapshot.stage().label() + "（本阶段 " + elapsed(snapshot.stageElapsed()) + "）"));
      if (!snapshot.detail().isBlank()) {
        lines.add(field("  正在", snapshot.detail()));
      }
      lines.add(field("  完整构建", snapshot.fullBuilds() + " 次（" + snapshot.describeTrials() + "）"));
    }
    return lines;
  }

  private void handleCancelBuild(CommandSender sender, String ref) {
    Optional<TimetableBuildJobs.Cancellation> cancelled = buildJobs.cancel(ref);
    if (cancelled.isEmpty()) {
      sender.sendMessage(
          Component.text("找不到唯一对应的编表任务：" + ref + "。", NamedTextColor.RED)
              .append(Component.text(" "))
              .append(CommandUx.runAction("[查看进度]", "/fta timetable status", "正在进行的编表与任务号")));
      return;
    }
    TimetableBuildJobs.Job job = cancelled.get().job();
    if (!cancelled.get().stopped()) {
      sender.sendMessage(
          Component.text(
              job.scope() + " 已编完、正在保存，取消不了；保存完成后可以 unpublish 或重新 build。", NamedTextColor.RED));
      return;
    }
    sender.sendMessage(
        Component.text(
            "已取消 " + job.scope() + "：不会保存，同一张表现在就可以重新 build。编表线程会在当前这一次完整构建结束后停下。",
            NamedTextColor.YELLOW));
  }

  /** 编表线程已因取消停下：告诉发起者。 */
  private static void sendBuildStopped(CommandSender sender, String scope) {
    sender.sendMessage(Component.text("编表 " + scope + " 已取消，没有保存。", NamedTextColor.YELLOW));
  }

  private SuggestionProvider<CommandSender> buildJobSuggestions() {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          // 任务号与范围（线路/code，联编为“线路,线路/code”）都能取消；范围带 / 与逗号，候选加引号。
          String prefix = CommandUx.suggestionPrefix(input.lastRemainingToken());
          List<String> out = new ArrayList<>();
          for (TimetableBuildJobs.Job job : buildJobs.list()) {
            if (matches(job.shortId(), prefix)) {
              out.add(job.shortId());
            }
            if (matches(job.scope(), prefix)) {
              out.add(CommandUx.quoteCommandArgument(job.scope()));
            }
          }
          if (out.isEmpty() && prefix.isBlank()) {
            out.add("<job>");
          }
          return out;
        });
  }

  private static String elapsed(Duration duration) {
    long seconds = duration.toSeconds();
    return seconds >= 60
        ? String.format(Locale.ROOT, "%d 分 %02d 秒", seconds / 60, seconds % 60)
        : seconds + " 秒";
  }

  private void sendRuntimeStatus(CommandSender sender) {
    Optional<TimetableService> serviceOpt = plugin.getTimetableService();
    if (serviceOpt.isEmpty()) {
      sender.sendMessage(Component.text("按表运行服务尚未初始化。", NamedTextColor.RED));
      return;
    }
    TimetableService.StatusSnapshot status = serviceOpt.get().status();
    sender.sendMessage(Component.text("===== 按表运行 =====", NamedTextColor.DARK_AQUA));
    sender.sendMessage(field("总开关", status.enabled() ? "开" : "关"));
    sender.sendMessage(field("时刻表驱动发车", status.spawnEnabled() ? "开" : "关"));
    sender.sendMessage(field("已发布时刻表", String.valueOf(status.publishedTimetables())));
    sender.sendMessage(field("受管辖 route", String.valueOf(status.managedRoutes())));
    sender.sendMessage(field("绑定失败累计", status.assignMisses() + "（详情看 TIMETABLE_ASSIGN_MISS 日志）"));
    if (status.deviations().isEmpty()) {
      sender.sendMessage(Component.text("  当前没有列车绑定到表定车次。", NamedTextColor.GRAY));
      return;
    }
    sender.sendMessage(Component.text("  绑定中的列车:", NamedTextColor.GRAY));
    for (TimetableService.DeviationEntry entry : status.deviations()) {
      long deviation = entry.initialDeviationSeconds();
      NamedTextColor color =
          deviation > 60
              ? NamedTextColor.RED
              : deviation < -60 ? NamedTextColor.AQUA : NamedTextColor.WHITE;
      sender.sendMessage(
          Component.text(
              "    "
                  + entry.trainName()
                  + "  车次="
                  + entry.tripCode()
                  + " ("
                  + entry.plannedDeparture()
                  + ")  交路="
                  + entry.duty()
                  + "  绑定时偏差="
                  + (deviation >= 0 ? "+" : "")
                  + deviation
                  + "s",
              color));
    }
  }

  // ---------------------------------------------------------------- 构建辅助

  /**
   * 编表用的走行时分模型：边限速取该世界的永久限速覆盖（{@link TimetableEdgeSpeeds}），其余参数见 {@link
   * #runCurveSettings}。图里的边基础限速多半是 0，不接覆盖表全线就按默认速度算，时分会慢两到三倍。
   */
  private RunCurveModel runTimeModel(UUID worldId) {
    return new RunCurveModel(
        runCurveSettings(
            plugin.getConfigManager() == null ? null : plugin.getConfigManager().current()),
        TimetableEdgeSpeeds.resolver(
            worldId == null ? Map.of() : plugin.getRailGraphService().edgeOverrides(worldId)));
  }

  /**
   * 走行参数的一句话说明：参数面板与构建报告共用，两处说的永远是同一组数。
   *
   * @param run 走行参数
   */
  static String describeRun(RunCurveModel.Settings run) {
    return String.format(
        java.util.Locale.ROOT,
        "起步 %.2f / 制动 %.2f 格/秒²（常用制动的 %.0f%%），车站、区间停车点与车库咽喉刹到停车点，进车库 %.0f 格内限 %.1f 格/秒，"
            + "车站停站 = dwell + %ds",
        run.motion().accelBps2(),
        run.motion().decelBps2(),
        run.atoBrakeFraction() * 100.0,
        run.approach().windowBlocks(),
        run.approach().depotSpeedBps(),
        run.stationStopOverheadSeconds());
  }

  /**
   * 编表的跟车规则：与运行时控车读同一组配置，快车被卡按它算闭塞时间。减速度按默认车种（与 {@link #runCurveSettings} 同一来源）。 车长不在配置里，由 build
   * 按出车编组补上（{@link #trainLengthsOf}）。软余量取 {@code timetable.soft-margin-seconds}。
   *
   * @param config 当前配置；为空时（插件未加载配置）不按闭塞时间算
   */
  static TimetableBuildOptions.Following followingRules(ConfigManager.ConfigView config) {
    if (config == null) {
      return TimetableBuildOptions.Following.NONE;
    }
    ConfigManager.RuntimeSettings runtime = config.runtimeSettings();
    double margin =
        Math.max(
            runtime.followingMinClearBlocks(),
            runtime.followingStopMarginBlocks() + runtime.movementAuthorityCautionMarginBlocks());
    // 后车在信号与移动授权前按常用制动刹停（不乘自动运行的舒适比例），闭塞时间按它算。
    ConfigManager.TrainConfigSettings trains = config.trainConfigSettings();
    return new TimetableBuildOptions.Following(
        trains.forType(trains.defaultTrainType()).decelBps2(),
        margin,
        runtime.rearGuardEdges(),
        runtime.dispatchTickIntervalTicks() / 20.0D,
        Math.max(runtime.lookaheadEdges(), runtime.minClearEdges()),
        Map.of(),
        config.timetableSettings().softMarginSeconds());
  }

  /**
   * 编表的走行参数：与运行时控车、ETA 读同一组配置（{@link RunCurveModel.Settings#fromConfig}）。参数面板、构建报告与 build
   * 共用这一个方法，面板上显示的就是 build 用的。
   *
   * @param config 当前配置；为空时（插件未加载配置）退回默认加减速、不做进站限速
   */
  static RunCurveModel.Settings runCurveSettings(ConfigManager.ConfigView config) {
    return RunCurveModel.Settings.forTimetable(config);
  }

  /** 找到覆盖这条交路全部节点的调度图快照。 */
  private Optional<WorldGraph> resolveGraph(RouteDefinition definition) {
    List<NodeId> waypoints = definition.waypoints();
    return plugin
        .getRailGraphService()
        .findNetworkWorldForPath(waypoints)
        .flatMap(
            worldId ->
                plugin
                    .getRailGraphService()
                    .getNetworkSnapshot(worldId)
                    .map(snapshot -> new WorldGraph(worldId, snapshot.graph())));
  }

  /**
   * 交路上限的来源。
   *
   * @param trips 生效的单交路最多班次
   * @param description 来源说明，进报告
   */
  record MaxTripsChoice(int trips, String description) {}

  /** 交路上限的上界：与 {@code --max-trips} 的取值范围共用一个数，组配置不能绕过它。 */
  static final int MAX_TRIPS_CEILING = 64;

  /**
   * 解析单个交路最多几班：{@code --max-trips}（整次构建统一覆盖）> 各交路组自己的 {@code maxOperationTrips} > 默认。
   *
   * <p>组上配置的 {@code maxOperationTrips} 按组生效（见 {@link #maxTripsByRoute}）：哪个组配了就管哪个组的 route，没配的组用默认值，
   * 不借别的组、别的线的数。按全网最大值统一卡会让短交路线（一个来回十几分钟）借到长交路线的上限，跑一个多小时就回库换车， 换车的出入库走行满线跑，排表排不开。 返回的 {@code
   * trips} 是没有按组配置的 route 用的值。
   */
  static MaxTripsChoice resolveMaxTrips(Integer flag, List<SpawnGroup> groups) {
    if (flag != null) {
      return new MaxTripsChoice(clampMaxTrips(flag), "--max-trips");
    }
    List<String> configured = new ArrayList<>();
    for (SpawnGroup group : groups == null ? List.<SpawnGroup>of() : groups) {
      Optional<Integer> trips = group.maxOperationTrips();
      if (trips.isPresent() && trips.get() > 0) {
        int capped = clampMaxTrips(trips.get());
        configured.add(group.name() + " " + capped + (capped == trips.get() ? "" : "（已收到上限）"));
      }
    }
    int fallback = VehicleDutyPlanner.Limits.DEFAULT_MAX_TRIPS;
    if (configured.isEmpty()) {
      return new MaxTripsChoice(fallback, "默认");
    }
    return new MaxTripsChoice(
        fallback, "按组生效：" + String.join("、", configured) + "；其余组默认 " + fallback);
  }

  /**
   * 按组生效的班次上限：route → 它所在交路组的 {@code maxOperationTrips}。带了 {@code --max-trips} 时为空（统一覆盖）。
   *
   * <p>组名按线查：多线联编时各线各有自己的组配置，同名组互不相干。route 没有组、或组没配上限时不放进来，用 {@link #resolveMaxTrips} 的默认值。
   */
  static Map<UUID, Integer> maxTripsByRoute(Integer flag, List<LineRoutes> members) {
    if (flag != null) {
      return Map.of();
    }
    Map<UUID, Integer> byRoute = new java.util.LinkedHashMap<>();
    for (LineRoutes member : members) {
      Map<String, Integer> byGroup = new java.util.HashMap<>();
      for (SpawnGroup group : LineSpawnMetadata.parseGroups(member.line().line().metadata())) {
        group
            .maxOperationTrips()
            .filter(trips -> trips > 0)
            .ifPresent(trips -> byGroup.put(group.name(), clampMaxTrips(trips)));
      }
      for (TimetableBuilder.RouteInput input : member.inputs()) {
        input
            .spawnGroup()
            .map(byGroup::get)
            .ifPresent(trips -> byRoute.put(input.routeId(), trips));
      }
    }
    return byRoute;
  }

  /**
   * 收进 {@code --max-trips} 的取值范围。
   *
   * <p>{@code /fta route group set --max-trips} 认到 1000（它那边是运行时的每车上限），编表这边的 flag 只认到 {@value
   * #MAX_TRIPS_CEILING}。组配置走进来时得受同一个上界，否则等于从旁边绕过了 flag 的校验， 排出一条几百班的交路。
   */
  private static int clampMaxTrips(int trips) {
    return Math.max(1, Math.min(MAX_TRIPS_CEILING, trips));
  }

  /**
   * 编表上限与运行时回收对不上时的提醒。
   *
   * <p>运行时是<b>按组</b>卡的：{@code SimpleTicketAssigner} 把该班所属组的 {@code maxOperationTrips} 写进车的 {@code
   * FTA_OP_MAX}，{@code ReclaimManager} 一到数就回收。对不上的有两种：整次构建用 flag 统一覆盖、覆盖值大过某组的配置；或者不带 flag、
   * 各组配得不一样——跨组接班的交路按跑过各组中最大的上限排，配得小的组上的车可能先被收走。两种的症状都是后面几班到点没车 （「班次被大量取消」），离病因很远。
   */
  static Optional<String> maxTripsOverrideWarning(Integer flag, List<SpawnGroup> groups) {
    if (flag == null) {
      return crossGroupWarning(groups);
    }
    int override = clampMaxTrips(flag);
    List<String> smaller = new ArrayList<>();
    for (SpawnGroup group : groups == null ? List.<SpawnGroup>of() : groups) {
      Optional<Integer> configured = group.maxOperationTrips();
      if (configured.isPresent() && configured.get() > 0 && configured.get() < override) {
        smaller.add(group.name() + " " + configured.get());
      }
    }
    if (smaller.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(
        "这次 --max-trips "
            + override
            + " 大于交路组 "
            + String.join("、", smaller)
            + " 的 maxOperationTrips：运行时这些组的车跑到组上限就会被回收，后面的班次到点没车（症状是班次被大量取消）。"
            + "要长期这样排，把组上的 maxOperationTrips 一起改大。");
  }

  /** 不带 flag、各组配得不一样时的提醒：跨组接班的交路按最大的排，配得小的组运行时先回收。 */
  private static Optional<String> crossGroupWarning(List<SpawnGroup> groups) {
    int max = 0;
    int min = Integer.MAX_VALUE;
    String smallest = "";
    for (SpawnGroup group : groups == null ? List.<SpawnGroup>of() : groups) {
      Optional<Integer> configured = group.maxOperationTrips();
      if (configured.isEmpty() || configured.get() <= 0) {
        continue;
      }
      max = Math.max(max, configured.get());
      if (configured.get() < min) {
        min = configured.get();
        smallest = group.name();
      }
    }
    if (max <= 0 || min >= max) {
      return Optional.empty();
    }
    return Optional.of(
        "交路组 "
            + smallest
            + " 的 maxOperationTrips 是 "
            + min
            + "，小于别的组的 "
            + max
            + "：跨组接班的交路按跑过各组中最大的上限排，运行时 "
            + smallest
            + " 上的车跑到第 "
            + min
            + " 班就可能被回收，后面的班次到点没车（症状是班次被大量取消）。要避免就把这些组配成一样。");
  }

  /** route metadata 的交路组名；没配返回空，编表时按起点站台组推导。 */
  private static Optional<String> readSpawnGroup(Route route) {
    Object raw = route.metadata() == null ? null : route.metadata().get("spawn_group");
    if (raw == null) {
      return Optional.empty();
    }
    String group = String.valueOf(raw).trim();
    return group.isBlank() ? Optional.empty() : Optional.of(group);
  }

  /**
   * 解析 {@code --group-headway A=150 --group-headway B=300}（也接受一个值里逗号分隔）；格式不对时提示并返回 null。
   *
   * <p>组名按 metadata 原样匹配，不改大小写；秒数必须为正。
   */

  /**
   * 让车参数：{@code --max-wait} 缺省取 {@code timetable.assign-tolerance-seconds}，上限 1800 s。
   *
   * <p>它<b>不</b>被 {@code timetable.hold-max-seconds} 封顶。{@code hold-max} 约束的是"早到的车在站台被扣多久"，
   * 超了运行时直接放行；而车在资源前排队是占用队列的事，无界。两者不是同一种等待，用前者去限制后者会把大量 现实可行的表判成不可行——超过封顶的让车会全被判成真冲突。 报告里仍用
   * hold-max 区分让车发生在哪：{@code ≤ hold-max} 是站台扣留，超过的那部分由资源前的排队兑现。
   *
   * <p>累计上限跟 assign-tolerance（超过它车次就对不上了），但不小于单步上限——否则第一处让车就会把交路截断。
   */
  private TimetableBuildOptions.Repair repairOptions(CommandSender sender, Integer requested) {
    ConfigManager.TimetableSettings settings =
        plugin.getConfigManager() != null && plugin.getConfigManager().current() != null
            ? plugin.getConfigManager().current().timetableSettings()
            : ConfigManager.TimetableSettings.defaults();
    int tolerance = settings.assignToleranceSeconds();
    int maxWait = requested == null ? tolerance : requested;
    if (maxWait > TimetableBuildOptions.Repair.MAX_WAIT_CEILING_SECONDS) {
      sender.sendMessage(
          Component.text(
              "--max-wait "
                  + maxWait
                  + " 超过上限 "
                  + TimetableBuildOptions.Repair.MAX_WAIT_CEILING_SECONDS
                  + " s，按上限计。",
              NamedTextColor.YELLOW));
      maxWait = TimetableBuildOptions.Repair.MAX_WAIT_CEILING_SECONDS;
    }
    return new TimetableBuildOptions.Repair(
        Duration.ofSeconds(maxWait), Duration.ofSeconds(tolerance));
  }

  /** 编表线程数：{@code timetable.build-threads} 换算后的值（auto 按核数取）。 */
  private int buildThreads() {
    return BuildPool.resolveThreads(timetableSettings().buildThreads());
  }

  /** 当前的时刻表配置；读不到时用缺省值。 */
  private ConfigManager.TimetableSettings timetableSettings() {
    return plugin.getConfigManager() != null && plugin.getConfigManager().current() != null
        ? plugin.getConfigManager().current().timetableSettings()
        : ConfigManager.TimetableSettings.defaults();
  }

  /** 站台扣留上限：报告里用它区分让车发生在站台还是资源前。 */
  private int holdMaxSeconds() {
    if (plugin.getConfigManager() != null && plugin.getConfigManager().current() != null) {
      return plugin.getConfigManager().current().timetableSettings().holdMaxSeconds();
    }
    return ConfigManager.TimetableSettings.defaults().holdMaxSeconds();
  }

  /**
   * 端点闲置上限：不传时取 {@code reclaim.max-idle-seconds}，编表再按发车间隔放宽（{@link
   * VehicleDutyPlanner.Limits#coveringInterval}）。
   *
   * <p>运行时回收不收交路还有班次的车（回库闸），这个键只管不按表待命的车；车在端点等本方向下一班， 编表最多让它等到一个半间隔，不因为键配得比间隔短就拆成回库再出库。
   */
  private int resolveMaxIdleSeconds(Integer requested) {
    return resolveMaxIdle(requested).seconds();
  }

  /** 端点闲置上限的生效值与来源。 */
  record MaxIdleChoice(int seconds, String description) {}

  /**
   * 同上，另外交回来源。
   *
   * <p>三个分支来源各不相同，面板不能一律写成「config.yml 的 reclaim.max-idle-seconds」：
   * 回收关着的时候值是"不限"，与那个键没有关系，照着去改那个键不会有任何变化。
   */
  private MaxIdleChoice resolveMaxIdle(Integer requested) {
    if (requested != null) {
      return new MaxIdleChoice(requested, "--max-idle");
    }
    if (plugin.getConfigManager() != null && plugin.getConfigManager().current() != null) {
      ConfigManager.ReclaimSettings reclaim = plugin.getConfigManager().current().reclaimSettings();
      if (!reclaim.enabled()) {
        // 回收关着：运行时的待命车不会被收走，会一直等到下一班。编表也必须让它等，
        // 否则会把运行时实际跑得了的班次当成"没有车"取消掉。
        return new MaxIdleChoice(NO_IDLE_LIMIT_SECONDS, "config.yml 的 reclaim.enabled 关着");
      }
      long configured = reclaim.maxIdleSeconds();
      if (configured > 0 && configured <= NO_IDLE_LIMIT_SECONDS) {
        return new MaxIdleChoice((int) configured, "config.yml 的 reclaim.max-idle-seconds");
      }
    }
    return new MaxIdleChoice(VehicleDutyPlanner.Limits.DEFAULT_MAX_IDLE_SECONDS, "默认");
  }

  /**
   * {@code --group-headway} 的补全：线路 metadata 里的交路组名加 {@code =}，没配组时给默认组。几条线联编时给各线组名的并集， 另给带线前缀的
   * {@code <线>/<组>=}（只作用于那一条线）。
   */
  private SuggestionProvider<CommandSender> groupHeadwaySuggestions() {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String matchPrefix = normalizePrefix(input);
          List<String> out = new ArrayList<>();
          if (matchPrefix.isBlank()) {
            out.add("<group>=<seconds>");
          }
          List<LinePair> lines = resolveLinesForSuggestion(ctx);
          java.util.Set<String> candidates = new java.util.LinkedHashSet<>();
          for (LinePair pair : lines) {
            List<String> names = new ArrayList<>();
            for (SpawnGroup group : LineSpawnMetadata.parseGroups(pair.line().metadata())) {
              names.add(group.name());
            }
            if (names.isEmpty()) {
              names.add(ServiceGroupClassifier.DEFAULT_GROUP);
            }
            names.forEach(name -> candidates.add(name + "="));
            if (lines.size() > 1) {
              names.forEach(name -> candidates.add(pair.line().code() + "/" + name + "="));
            }
          }
          candidates.stream()
              .filter(candidate -> matches(candidate, matchPrefix))
              .limit(SUGGESTION_LIMIT)
              // 数值仍待填写，保留开引号和等号，输入秒数后再闭合。
              .map(CommandUx::quoteCommandArgument)
              .map(value -> value.substring(0, value.length() - 1))
              .forEach(out::add);
          return out;
        });
  }

  private static Map<String, Integer> parseGroupHeadways(
      CommandSender sender, List<String> entries) {
    Map<String, Integer> out = new java.util.TreeMap<>();
    if (entries == null || entries.isEmpty()) {
      return out;
    }
    List<String> parts = new ArrayList<>();
    for (String entry : entries) {
      if (entry == null || entry.isBlank()) {
        continue;
      }
      for (String part : entry.split(",")) {
        if (!part.isBlank()) {
          parts.add(part);
        }
      }
    }
    for (String part : parts) {
      String[] kv = part.trim().split("=", 2);
      Integer seconds = null;
      if (kv.length == 2 && !kv[0].isBlank()) {
        try {
          seconds = Integer.parseInt(kv[1].trim());
        } catch (NumberFormatException ignored) {
          seconds = null;
        }
      }
      if (seconds == null || seconds <= 0) {
        sender.sendMessage(
            Component.text(
                "--group-headway 格式应为 <组名>=<秒>[,<组名>=<秒>...]，秒数为正：" + part.trim(),
                NamedTextColor.RED));
        return null;
      }
      out.put(kv[0].trim(), seconds);
    }
    return out;
  }

  /** 读取 route 的目标服务比例权重；未配置时按 1 处理。 */
  private static int readWeight(Route route) {
    Object raw = route.metadata() == null ? null : route.metadata().get("spawn_weight");
    if (raw instanceof Number number) {
      return Math.max(0, number.intValue());
    }
    if (raw instanceof String text) {
      try {
        return Math.max(0, Integer.parseInt(text.trim()));
      } catch (NumberFormatException ignored) {
        return 1;
      }
    }
    return 1;
  }

  /**
   * 检查计划窗口，返回要回给发令者的问题；窗口可用时为空。
   *
   * <p>首班只能落在当天（00:00–23:59），跨零点只写在末班上。{@link #parseClock} 为了让末班能写成 {@code 25:00} 放宽到了 47 点，而
   * {@link TimetableBuildOptions} 要求首班在一天之内；缺了这一道，{@code --start 24:00} 会越过命令层， 在主线程构造选项时抛出没人接的异常。
   *
   * @param serviceStart 首班，当日秒数
   * @param serviceEnd 末班必须跑完的时刻，当日秒数（可以超过一天）
   * @return 问题描述；窗口可用时为空
   */
  static Optional<String> serviceWindowProblem(int serviceStart, int serviceEnd) {
    if (serviceStart >= TimetableTrip.SECONDS_PER_DAY) {
      return Optional.of("首班时刻应在 00:00–23:59 之间：跨零点只写在末班上，例如 --start 05:00 --end 25:00。");
    }
    if (serviceEnd <= serviceStart) {
      return Optional.of(
          "末班时刻不能早于首班：跨零点请写成 25:00 这样的形式（当前首班 "
              + TimetableCsvExporter.clock(serviceStart)
              + "，末班 "
              + TimetableCsvExporter.clock(serviceEnd)
              + "）。");
    }
    return Optional.empty();
  }

  /** 解析 {@code HH:mm} 为当日秒数。 */
  private static Optional<Integer> parseClock(String raw) {
    if (raw == null || raw.isBlank()) {
      return Optional.empty();
    }
    String[] parts = raw.trim().split(":");
    if (parts.length < 2) {
      return Optional.empty();
    }
    try {
      int hour = Integer.parseInt(parts[0].trim());
      int minute = Integer.parseInt(parts[1].trim());
      if (hour < 0 || hour > 47 || minute < 0 || minute > 59) {
        return Optional.empty();
      }
      return Optional.of(hour * 3600 + minute * 60);
    } catch (NumberFormatException ignored) {
      return Optional.empty();
    }
  }

  // ------------------------------------------------------------- resolution

  private ResolvedLine resolveLine(
      CommandContext<CommandSender> ctx, StorageProvider provider, boolean requireManage) {
    CommandSender sender = ctx.sender();
    LocaleManager locale = locale();
    CompanyQueryService query = new CompanyQueryService(provider);
    String companyArg = ((String) ctx.get("company")).trim();
    Optional<Company> companyOpt = query.findCompany(companyArg);
    if (companyOpt.isEmpty()) {
      sender.sendMessage(
          locale.component("command.company.info.not-found", Map.of("company", companyArg)));
      return null;
    }
    Company company = companyOpt.get();
    boolean allowed =
        requireManage
            ? canManageCompany(sender, provider, company.id())
            : canReadCompany(sender, provider, company.id());
    if (!allowed) {
      sender.sendMessage(locale.component("error.no-permission"));
      return null;
    }
    String operatorArg = ((String) ctx.get("operator")).trim();
    Optional<Operator> operatorOpt = query.findOperator(company.id(), operatorArg);
    if (operatorOpt.isEmpty()) {
      sender.sendMessage(
          locale.component("command.operator.not-found", Map.of("operator", operatorArg)));
      return null;
    }
    String lineArg = ((String) ctx.get("line")).trim();
    Optional<Line> lineOpt = query.findLine(operatorOpt.get().id(), lineArg);
    if (lineOpt.isEmpty()) {
      sender.sendMessage(locale.component("command.line.not-found", Map.of("line", lineArg)));
      return null;
    }
    return new ResolvedLine(company, operatorOpt.get(), lineOpt.get());
  }

  /**
   * 解析 {@code <line>} 参数：逗号分隔的一到多条线，全部在同一 company/operator 下；重复的去掉，顺序保留。 build / publish /
   * unpublish / delete 用它；单线命令仍走 {@link #resolveLine}。
   */
  private List<ResolvedLine> resolveLines(
      CommandContext<CommandSender> ctx, StorageProvider provider, boolean requireManage) {
    CommandSender sender = ctx.sender();
    LocaleManager locale = locale();
    CompanyQueryService query = new CompanyQueryService(provider);
    String companyArg = ((String) ctx.get("company")).trim();
    Optional<Company> companyOpt = query.findCompany(companyArg);
    if (companyOpt.isEmpty()) {
      sender.sendMessage(
          locale.component("command.company.info.not-found", Map.of("company", companyArg)));
      return null;
    }
    Company company = companyOpt.get();
    boolean allowed =
        requireManage
            ? canManageCompany(sender, provider, company.id())
            : canReadCompany(sender, provider, company.id());
    if (!allowed) {
      sender.sendMessage(locale.component("error.no-permission"));
      return null;
    }
    String operatorArg = ((String) ctx.get("operator")).trim();
    Optional<Operator> operatorOpt = query.findOperator(company.id(), operatorArg);
    if (operatorOpt.isEmpty()) {
      sender.sendMessage(
          locale.component("command.operator.not-found", Map.of("operator", operatorArg)));
      return null;
    }
    Operator operator = operatorOpt.get();
    List<ResolvedLine> out = new ArrayList<>();
    java.util.Set<UUID> seen = new java.util.HashSet<>();
    for (String part : ((String) ctx.get("line")).split(",")) {
      String lineArg = part.trim();
      if (lineArg.isEmpty()) {
        continue;
      }
      Optional<Line> lineOpt = query.findLine(operator.id(), lineArg);
      if (lineOpt.isEmpty()) {
        sender.sendMessage(locale.component("command.line.not-found", Map.of("line", lineArg)));
        return null;
      }
      if (seen.add(lineOpt.get().id())) {
        out.add(new ResolvedLine(company, operator, lineOpt.get()));
      }
    }
    if (out.isEmpty()) {
      sender.sendMessage(locale.component("command.line.not-found", Map.of("line", "")));
      return null;
    }
    return out;
  }

  private ResolvedTimetable resolveTimetable(
      CommandContext<CommandSender> ctx, StorageProvider provider, boolean requireManage) {
    ResolvedLine line = resolveLine(ctx, provider, requireManage);
    if (line == null) {
      return null;
    }
    String code = ((String) ctx.get("code")).trim();
    Optional<Timetable> timetableOpt =
        provider.timetables().findByLineAndCode(line.line().id(), code);
    if (timetableOpt.isEmpty()) {
      ctx.sender().sendMessage(Component.text("未找到时刻表：" + code, NamedTextColor.RED));
      return null;
    }
    return new ResolvedTimetable(line.company(), line.operator(), line.line(), timetableOpt.get());
  }

  // ------------------------------------------------------------ suggestions

  private SuggestionProvider<CommandSender> companySuggestions() {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String prefix = normalizePrefix(input);
          List<String> out = new ArrayList<>();
          if (prefix.isBlank()) {
            out.add("<company>");
          }
          providerIfReady()
              .ifPresent(
                  provider ->
                      provider.companies().listAll().stream()
                          .filter(
                              company ->
                                  canReadCompanyNoCreateIdentity(
                                      ctx.sender(), provider, company.id()))
                          .map(Company::code)
                          .filter(code -> matches(code, prefix))
                          .limit(SUGGESTION_LIMIT)
                          .map(CommandSuggestionProviders.quoteSuggestions(input))
                          .forEach(out::add));
          return out;
        });
  }

  private SuggestionProvider<CommandSender> operatorSuggestions() {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String prefix = normalizePrefix(input);
          List<String> out = new ArrayList<>();
          if (prefix.isBlank()) {
            out.add("<operator>");
          }
          resolveCompanyForSuggestion(ctx)
              .ifPresent(
                  pair ->
                      pair.provider().operators().listByCompany(pair.company().id()).stream()
                          .map(Operator::code)
                          .filter(code -> matches(code, prefix))
                          .limit(SUGGESTION_LIMIT)
                          .map(CommandSuggestionProviders.quoteSuggestions(input))
                          .forEach(out::add));
          return out;
        });
  }

  /**
   * 线路补全：支持逗号分隔的多条线（联编，或几张表一起发布、撤下、删除）。光标在最后一段上补全，前面已选的原样保留、不再重复建议。
   *
   * <p>客户端不认不带引号的逗号，多条线时候选一律带双引号（{@link CommaListInput}）：给收好引号的 {@code "MT,WS"} 与接着写下一条的 {@code
   * "MT,WS,}。
   */
  private SuggestionProvider<CommandSender> lineSuggestions() {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          CommaListInput typed = CommaListInput.of(input == null ? "" : input.lastRemainingToken());
          java.util.Set<String> chosen = typed.chosen();
          List<String> out = new ArrayList<>();
          if (typed.blank()) {
            out.add("<line>");
            out.add("\"<line>,<line>\"");
          }
          resolveOperatorForSuggestion(ctx)
              .ifPresent(
                  pair ->
                      pair.provider().lines().listByOperator(pair.operator().id()).stream()
                          .map(Line::code)
                          .filter(code -> matches(code, typed.prefix()))
                          .filter(code -> !chosen.contains(code.toLowerCase(Locale.ROOT)))
                          .limit(SUGGESTION_LIMIT)
                          .forEach(code -> out.addAll(typed.complete(code))));
          return out;
        });
  }

  /**
   * 时刻表编号补全。几条线时只给每条线都有的编号（联表发布、撤下要每条线都找得到）。
   *
   * @param forBuild 编表用：给各线草稿的编号（重新 build 覆盖草稿；运行中的表要先撤下，不给），另给占位符
   */
  private SuggestionProvider<CommandSender> timetableCodeSuggestions(boolean forBuild) {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String prefix = normalizePrefix(input);
          List<String> out = new ArrayList<>();
          if (prefix.isBlank()) {
            out.add("<code>");
          }
          java.util.Set<String> codes = null;
          for (LinePair pair : resolveLinesForSuggestion(ctx)) {
            java.util.Set<String> lineCodes = new java.util.LinkedHashSet<>();
            pair.provider().timetables().listByLine(pair.line().id()).stream()
                .filter(timetable -> !forBuild || !timetable.published())
                .map(Timetable::code)
                .forEach(lineCodes::add);
            if (codes == null) {
              codes = lineCodes;
            } else if (forBuild) {
              codes.addAll(lineCodes);
            } else {
              codes.retainAll(lineCodes);
            }
          }
          if (codes != null) {
            codes.stream()
                .filter(code -> matches(code, prefix))
                .limit(SUGGESTION_LIMIT)
                .map(CommandSuggestionProviders.quoteSuggestions(input))
                .forEach(out::add);
          }
          return out;
        });
  }

  private Optional<CompanyPair> resolveCompanyForSuggestion(CommandContext<CommandSender> ctx) {
    Optional<StorageProvider> providerOpt = providerIfReady();
    Optional<String> companyArg = ctx.optional("company").map(String.class::cast).map(String::trim);
    if (providerOpt.isEmpty() || companyArg.isEmpty() || companyArg.get().isBlank()) {
      return Optional.empty();
    }
    StorageProvider provider = providerOpt.get();
    return new CompanyQueryService(provider)
        .findCompany(companyArg.get())
        .filter(company -> canReadCompanyNoCreateIdentity(ctx.sender(), provider, company.id()))
        .map(company -> new CompanyPair(provider, company));
  }

  private Optional<OperatorPair> resolveOperatorForSuggestion(CommandContext<CommandSender> ctx) {
    Optional<String> operatorArg =
        ctx.optional("operator").map(String.class::cast).map(String::trim);
    if (operatorArg.isEmpty() || operatorArg.get().isBlank()) {
      return Optional.empty();
    }
    return resolveCompanyForSuggestion(ctx)
        .flatMap(
            pair ->
                new CompanyQueryService(pair.provider())
                    .findOperator(pair.company().id(), operatorArg.get())
                    .map(operator -> new OperatorPair(pair.provider(), operator)));
  }

  /** 补全时已输入的线路（逗号分隔的一到多条）；有一条找不到就当作都没有，免得给出只对部分线成立的候选。 */
  private List<LinePair> resolveLinesForSuggestion(CommandContext<CommandSender> ctx) {
    Optional<String> lineArg = ctx.optional("line").map(String.class::cast).map(String::trim);
    if (lineArg.isEmpty() || lineArg.get().isBlank()) {
      return List.of();
    }
    Optional<OperatorPair> operator = resolveOperatorForSuggestion(ctx);
    if (operator.isEmpty()) {
      return List.of();
    }
    CompanyQueryService query = new CompanyQueryService(operator.get().provider());
    List<LinePair> out = new ArrayList<>();
    for (String part : lineArg.get().split(",")) {
      if (part.isBlank()) {
        continue;
      }
      Optional<Line> line = query.findLine(operator.get().operator().id(), part.trim());
      if (line.isEmpty()) {
        return List.of();
      }
      out.add(new LinePair(operator.get().provider(), line.get()));
    }
    return out;
  }

  // ----------------------------------------------------------------- helpers

  private static CommandFlag<String> stringFlag(String name, String placeholder) {
    return CommandFlag.<CommandSender>builder(name)
        .withComponent(
            CommandComponent.<CommandSender, String>builder(name, StringParser.quotedStringParser())
                .suggestionProvider(CommandSuggestionProviders.placeholder(placeholder)))
        .build();
  }

  private static CommandFlag<Integer> intFlag(String name, String placeholder, int min, int max) {
    return CommandFlag.<CommandSender>builder(name)
        .withComponent(
            CommandComponent.<CommandSender, Integer>builder(
                    name, IntegerParser.integerParser(min, max))
                .suggestionProvider(CommandSuggestionProviders.placeholder(placeholder)))
        .build();
  }

  /**
   * 读取整数 flag 并落地成 {@code int}。
   *
   * <p>{@code flags().getValue(flag, default)} 的返回类型是 {@code Integer}，赋给 {@code int} 时会隐式拆箱； 缺省值本身为
   * null 的那条路径就成了一次 NPE。统一走 {@link Optional}，缺省值只有一处来源。
   */
  private static int intValue(
      CommandContext<CommandSender> ctx, CommandFlag<Integer> flag, int fallback) {
    return ctx.flags().getValue(flag).orElse(fallback);
  }

  private static boolean matches(String value, String prefix) {
    return value != null && (prefix.isBlank() || value.toLowerCase(Locale.ROOT).startsWith(prefix));
  }

  private static String normalizePrefix(CommandInput input) {
    return CommandUx.suggestionPrefix(input == null ? "" : input.lastRemainingToken());
  }

  static Component field(String key, String value) {
    return Component.text("  " + key + ": ", NamedTextColor.GRAY)
        .append(Component.text(value, NamedTextColor.WHITE));
  }

  private static Component hint(String label, String command) {
    return Component.text("  " + label + " ", NamedTextColor.GRAY)
        .append(Component.text(command, NamedTextColor.WHITE))
        .clickEvent(ClickEvent.suggestCommand(command + " "));
  }

  private LocaleManager locale() {
    return plugin.getLocaleManager();
  }

  private Optional<StorageProvider> readyProvider(CommandSender sender) {
    return CommandStorageProviders.readyProvider(sender, plugin);
  }

  private Optional<StorageProvider> providerIfReady() {
    return CommandStorageProviders.providerIfReady(plugin);
  }

  record ResolvedLine(Company company, Operator operator, Line line) {}

  private record ResolvedTimetable(
      Company company, Operator operator, Line line, Timetable timetable) {}

  private record CompanyPair(StorageProvider provider, Company company) {}

  private record OperatorPair(StorageProvider provider, Operator operator) {}

  private record LinePair(StorageProvider provider, Line line) {}

  /**
   * {@code build} 的参数集合。
   *
   * @param headwaySeconds 全线基准发车间隔；未显式给出时为 {@code null}，由线路 baseline 决定
   * @param start 首班时刻 {@code HH:mm}
   * @param end 运营结束时刻 {@code HH:mm}：末班须在此之前跑完
   * @param dwellSeconds 缺省停站时长
   * @param maxTripsPerDuty 单个车辆交路最多班次；未显式给出时为 {@code null}，由交路组的 {@code maxOperationTrips} 决定
   * @param maxDutyMinutes 单个车辆交路最长在线分钟
   * @param turnaroundSeconds 终端折返时间；{@code null} 表示不覆盖，按各 route 终到站的 dwell 算
   * @param separationSeconds 冲突检查里相邻占用之间的最小间隔
   * @param strict 目标 headway 有冲突时构建失败而不是回退
   * @param maxCancelTrips 严格模式最多取消几班让不掉的班次；0 表示不取消；没给 {@code --max-cancel} 时为负，按运营班次的比例定
   * @param rapidStagger 带了 {@code --rapid-stagger}：已并入默认编表，只用来回显"不再需要"
   * @param staggerMinutes 给了 {@code --stagger-minutes}：同上；没给时为空
   * @param name 时刻表展示名
   * @param tripCodePrefix 车次号前缀
   */
  private record BuildFlags(
      Integer headwaySeconds,
      List<String> groupHeadways,
      String start,
      String end,
      int dwellSeconds,
      Integer maxTripsPerDuty,
      int maxDutyMinutes,
      Integer turnaroundSeconds,
      int separationSeconds,
      Integer maxWaitSeconds,
      Integer maxIdleSeconds,
      boolean strict,
      int maxCancelTrips,
      boolean rapidStagger,
      Integer staggerMinutes,
      String name,
      String tripCodePrefix) {}
}
