package org.fetarute.fetaruteTCAddon.command;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.company.api.StationAutoSyncService;
import org.fetarute.fetaruteTCAddon.company.model.Company;
import org.fetarute.fetaruteTCAddon.company.model.Line;
import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.company.model.Route;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.model.Station;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.ExploredRailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphConflictSupport;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphInterlockingSupport;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphLocalEdit;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphMerger;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService.TrackSourceChangedException;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.TrackSourceStamp;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockShortfall;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockShortfallReport;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockSpans;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.ChunkLoadOptions;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.DuplicateNodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.EdgeExploreMode;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.NodeToNodeEdgeExplorer;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphBuildCompletion;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphBuildContinuation;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphBuildJob;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphBuildJob.BuildMode;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphBuildOutcome;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphBuildResult;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphBuildTask;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphEdgeExploreJob;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphExtension;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphSignature;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.SwitcherAuditJob;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.SwitcherNodeAudit;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.UnterminatedDirection;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.control.EdgeOverrideLister;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.control.EdgeOverrideRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.control.RailControlParsers;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.control.RailSpeed;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.TrainCartsAutoBlockTrackProbe;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.TrainCartsRailBlockAccess;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.geometry.RailTrackGeometries;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.InterlockingZoneInfo;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.PendingRailGraphStore;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeOverrideRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailGraphSnapshotRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPath;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPathFinder;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailTravelTimeModel;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.sync.GraphStaleNotifier;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointKind;
import org.fetarute.fetaruteTCAddon.dispatcher.route.DynamicStopMatcher;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteStopResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.NodeSignDefinitionParser;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.NodeSignLines;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.RealSignWriter;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignTextParser;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SwitcherSignDefinitionParser;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.TrainCartsPathNodes;
import org.fetarute.fetaruteTCAddon.integration.tcc.TccSelectionResolver;
import org.fetarute.fetaruteTCAddon.storage.StorageManager;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.component.CommandComponent;
import org.incendo.cloud.parser.flag.CommandFlag;
import org.incendo.cloud.parser.standard.IntegerParser;
import org.incendo.cloud.parser.standard.StringParser;
import org.incendo.cloud.permission.Permission;
import org.incendo.cloud.suggestion.Suggestion;
import org.incendo.cloud.suggestion.SuggestionProvider;

/**
 * 调度图诊断与运维命令：/fta graph
 * build|refresh|extend|continue|activate|status|cancel|info|delete|query|path|component|sign|portal。
 *
 * <p>图构建分为两个阶段：
 *
 * <ul>
 *   <li>discover_nodes：发现节点（扫描牌子；默认从脚下沿轨道连通性扩展，按需加载区块）
 *   <li>explore_edges：从各节点锚点沿轨道（TrainCarts 行走）探索到相邻节点，记录区间距离
 * </ul>
 *
 * <p>{@code build} 默认从脚下（或 {@code --tcc} 选中的轨道）沿轨道扩张并自动加载区块，用 {@code --maxChunks} 控制加载范围；{@code
 * --all} 只扫已加载区块，结果为局部。{@code refresh} 按现有节点重新探索区间，{@code extend} 只把新节点牌子往未探索方向增补。
 *
 * <p>续跑（continue）：扩张达到 {@code maxChunks} 限制时，build 会进入“暂停”并缓存 {@link RailGraphBuildContinuation}，可用
 * {@code /fta graph continue} 继续扩张。该缓存仅在内存中保存，服务器重启/插件重载后会失效。
 *
 * <p>清理（delete）：{@code /fta graph delete} 会清空内存快照与持久化快照（SQL），并移除该世界的续跑缓存； {@code /fta graph delete
 * here} 则只删除玩家附近所在的连通分量，便于局部重建。
 *
 * <p>图查询（query/path/component）：基于内存快照做可达性、最短路径与连通分量诊断；ETA 采用“按边限速优先、否则默认速度”的估算策略，默认速度来源为 {@code
 * config.yml} 的 {@code graph.default-speed-blocks-per-second}（单位 blocks/s）。
 *
 * <p>HERE 模式起点优先级：
 *
 * <ul>
 *   <li>若指定 {@code --tcc}：TCC 编辑器选中节点/轨道
 *   <li>否则：附近节点牌子 → 玩家脚下附近轨道
 * </ul>
 */
public final class FtaGraphCommand {

  private final FetaruteTCAddon plugin;
  private static final int VALIDATION_ISSUE_LIMIT = 20;

  /** {@code edge block list} 最多列出的待重建封锁区间数。 */
  private static final int PENDING_REBUILD_LISTED_EDGES = 10;

  /** 世界维度的构建任务：同一世界同一时间只允许一个 build/continue 任务运行。 */
  /** HERE 构建沿轨道加载区块时的并发上限。 */
  private static final int CONCURRENT_CHUNK_LOADS = 4;

  /** refresh/extend 核对道岔时最多新加载的区块数，与 build 的默认 maxChunks 一致。 */
  private static final int SWITCHER_AUDIT_MAX_CHUNKS = 256;

  private final ConcurrentMap<UUID, RailGraphBuildTask> jobs = new ConcurrentHashMap<>();
  private final PendingRailGraphStore pendingGraphs;

  /** 每位玩家只保留最新的局部预览，确认后立即消费。 */
  private final Map<UUID, LocalGraphPreview> localPreviews = new HashMap<>();

  /** 各世界最近一次交给后台保存的候选编号；落盘前比对，被更新的保存或清理取代的旧保存不再写出。 */
  private final ConcurrentMap<UUID, Long> pendingSaveTickets = new ConcurrentHashMap<>();

  private final java.util.concurrent.atomic.AtomicLong pendingSaveSequence =
      new java.util.concurrent.atomic.AtomicLong();

  /**
   * build 续跑缓存：仅用于 HERE 模式的“按轨道扩张”。
   *
   * <p>注意：该缓存只存在内存中，重启/重载后会丢失；因此命令层会在 build 完成/清理时主动移除，避免误用旧状态。
   */
  private final ConcurrentMap<GraphBuildCacheKey, RailGraphBuildContinuation> continuations =
      new ConcurrentHashMap<>();

  public FtaGraphCommand(FetaruteTCAddon plugin) {
    this.plugin = Objects.requireNonNull(plugin, "plugin");
    this.pendingGraphs =
        new PendingRailGraphStore(plugin.getDataFolder().toPath().resolve("pending-graphs"));
  }

  /**
   * 续跑缓存的 key：按世界 + 发起者隔离。
   *
   * <p>原因：HERE 模式依赖玩家位置，且多个玩家可能并行在不同区域进行 build；若只按 world 维度缓存 continuation，会导致玩家之间互相覆盖。
   *
   * <p>控制台/非玩家统一视为“匿名发起者”（ownerId 为空）。
   */
  private record GraphBuildCacheKey(UUID worldId, Optional<UUID> ownerId) {
    private GraphBuildCacheKey {
      Objects.requireNonNull(worldId, "worldId");
      ownerId = ownerId != null ? ownerId : Optional.empty();
    }
  }

  public void register(CommandManager<CommandSender> manager) {
    new FtaGraphRebuildCommand(plugin).register(manager);
    var tickBudgetMsFlag =
        CommandFlag.<CommandSender>builder("tickBudgetMs")
            .withComponent(
                CommandComponent.<CommandSender, Integer>builder(
                        "tickBudgetMs", IntegerParser.integerParser())
                    .suggestionProvider(CommandSuggestionProviders.placeholder("<ms>")))
            .build();
    CommandFlag<Void> isolatedFlag = CommandFlag.builder("isolated").build(); // 显示孤立节点
    var maxChunksFlag =
        CommandFlag.<CommandSender>builder("maxChunks")
            .withComponent(
                CommandComponent.<CommandSender, Integer>builder(
                        "maxChunks", IntegerParser.integerParser())
                    .suggestionProvider(CommandSuggestionProviders.placeholder("<n>")))
            .build();
    var worldFlag =
        CommandFlag.<CommandSender>builder("world")
            .withComponent(
                CommandComponent.<CommandSender, String>builder(
                        "world", StringParser.stringParser())
                    .suggestionProvider(
                        (ctx, input) ->
                            java.util.concurrent.CompletableFuture.completedFuture(
                                plugin.getServer().getWorlds().stream()
                                    .map(World::getName)
                                    .map(Suggestion::suggestion)
                                    .toList())))
            .build();
    CommandFlag<Void> allFlag = CommandFlag.builder("all").build();
    CommandFlag<Void> tccFlag = CommandFlag.builder("tcc").build();
    CommandFlag<Void> confirmFlag = CommandFlag.builder("confirm").build();
    CommandFlag<Void> hardFlag = CommandFlag.builder("hard").build();

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .permission("fetarute.graph")
            .handler(ctx -> sendHelp(ctx.sender())));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("build")
            .flag(tickBudgetMsFlag)
            .flag(maxChunksFlag)
            .flag(allFlag)
            .flag(tccFlag)
            .permission("fetarute.graph.build")
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  UUID worldId = world.getUID();
                  if (jobs.containsKey(worldId)) {
                    sender.sendMessage(locale.component("command.graph.build.running"));
                    return;
                  }
                  int tickBudgetMs = flagValue(ctx.flags().getValue(tickBudgetMsFlag, null), 10);
                  int maxChunks = flagValue(ctx.flags().getValue(maxChunksFlag, null), 256);
                  if (tickBudgetMs <= 0 || maxChunks <= 0) {
                    sender.sendMessage(locale.component("command.graph.build.invalid-budget"));
                    return;
                  }

                  // 玩家默认从脚下沿轨道扩张（自动加载区块，能覆盖整个连通分量）；--all 只扫已加载区块，结果永远是局部的。
                  boolean useTcc = ctx.flags().isPresent(tccFlag);
                  if (useTcc && !(sender instanceof Player)) {
                    sender.sendMessage(locale.component("command.graph.build.tcc-player-only"));
                    return;
                  }
                  boolean all = ctx.flags().isPresent(allFlag) || !(sender instanceof Player);
                  if (useTcc && all) {
                    sender.sendMessage(locale.component("command.graph.build.tcc-all-conflict"));
                    return;
                  }
                  BuildMode mode = all ? BuildMode.ALL : BuildMode.HERE;

                  TrackSourceStamp source;
                  try {
                    source = plugin.getRailGraphService().captureTrackSource(worldId);
                  } catch (TrackSourceChangedException changed) {
                    reportTrackSourceChanged(sender, locale, changed);
                    return;
                  }
                  ConfigManager.GraphSettings graphSettings =
                      plugin.getConfigManager().current().graphSettings();
                  int signAnchorRadius = graphSettings.signAnchorSearchRadius();
                  int switcherAnchorRadius = graphSettings.switcherAnchorSearchRadius();
                  Set<RailBlockPos> seedRails = Set.of();
                  if (sender instanceof Player player && mode == BuildMode.HERE) {
                    seedRails = resolveSeedRails(player, useTcc, signAnchorRadius, locale);
                    if (seedRails.isEmpty()) {
                      return;
                    }
                  }

                  ChunkLoadOptions chunkLoadOptions =
                      mode == BuildMode.HERE
                          ? new ChunkLoadOptions(true, maxChunks, CONCURRENT_CHUNK_LOADS)
                          : ChunkLoadOptions.disabled();
                  long startNanos = System.nanoTime();
                  RailGraphBuildJob job =
                      new RailGraphBuildJob(
                          plugin,
                          world,
                          mode,
                          seedRails,
                          tickBudgetMs,
                          chunkLoadOptions,
                          signAnchorRadius,
                          switcherAnchorRadius,
                          plugin.getConfigManager().current().graphSettings().autoBlock(),
                          buildFinished(sender, world, startNanos, locale, source),
                          buildFailed(sender, worldId, locale),
                          plugin.getLoggerManager()::debug);
                  if (jobs.putIfAbsent(worldId, job) != null) {
                    sender.sendMessage(locale.component("command.graph.build.running"));
                    return;
                  }
                  job.start();
                  sender.sendMessage(locale.component("command.graph.build.started"));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("refresh")
            .flag(tickBudgetMsFlag)
            .permission("fetarute.graph.build")
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  if (jobs.containsKey(world.getUID())) {
                    sender.sendMessage(locale.component("command.graph.build.running"));
                    return;
                  }
                  int tickBudgetMs = flagValue(ctx.flags().getValue(tickBudgetMsFlag, null), 10);
                  if (tickBudgetMs <= 0) {
                    sender.sendMessage(locale.component("command.graph.build.invalid-budget"));
                    return;
                  }
                  handleRefreshBuild(sender, world, tickBudgetMs, locale);
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("extend")
            .flag(tickBudgetMsFlag)
            .permission("fetarute.graph.build")
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  if (jobs.containsKey(world.getUID())) {
                    sender.sendMessage(locale.component("command.graph.build.running"));
                    return;
                  }
                  int tickBudgetMs = flagValue(ctx.flags().getValue(tickBudgetMsFlag, null), 10);
                  if (tickBudgetMs <= 0) {
                    sender.sendMessage(locale.component("command.graph.build.invalid-budget"));
                    return;
                  }
                  handleExtend(sender, world, tickBudgetMs, locale);
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("continue")
            .flag(tickBudgetMsFlag)
            .flag(maxChunksFlag)
            .permission("fetarute.graph.continue")
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  UUID worldId = world.getUID();
                  if (jobs.containsKey(worldId)) {
                    sender.sendMessage(locale.component("command.graph.build.running"));
                    return;
                  }

                  GraphBuildCacheKey cacheKey = cacheKey(worldId, sender);
                  RailGraphBuildContinuation continuation = continuations.get(cacheKey);
                  if (continuation == null) {
                    sender.sendMessage(locale.component("command.graph.continue.none"));
                    return;
                  }
                  TrackSourceStamp source;
                  try {
                    source = validateContinuation(world, continuation);
                  } catch (TrackSourceChangedException changed) {
                    replaceContinuation(cacheKey, Optional.empty());
                    reportTrackSourceChanged(sender, locale, changed);
                    return;
                  }
                  int tickBudgetMs = flagValue(ctx.flags().getValue(tickBudgetMsFlag, null), 10);
                  int maxChunks = flagValue(ctx.flags().getValue(maxChunksFlag, null), 256);
                  if (tickBudgetMs <= 0 || maxChunks <= 0) {
                    sender.sendMessage(locale.component("command.graph.build.invalid-budget"));
                    return;
                  }

                  ConfigManager.GraphSettings graphSettings =
                      plugin.getConfigManager().current().graphSettings();
                  long startNanos = System.nanoTime();
                  RailGraphBuildJob job =
                      new RailGraphBuildJob(
                          plugin,
                          world,
                          continuation,
                          tickBudgetMs,
                          new ChunkLoadOptions(true, maxChunks, CONCURRENT_CHUNK_LOADS),
                          graphSettings.signAnchorSearchRadius(),
                          graphSettings.switcherAnchorSearchRadius(),
                          graphSettings.autoBlock(),
                          buildFinished(sender, world, startNanos, locale, source),
                          buildFailed(sender, worldId, locale),
                          plugin.getLoggerManager()::debug);
                  if (jobs.putIfAbsent(worldId, job) != null) {
                    sender.sendMessage(locale.component("command.graph.build.running"));
                    return;
                  }
                  job.start();
                  sender.sendMessage(locale.component("command.graph.continue.started"));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("debugstick")
            .literal("give")
            .senderType(Player.class)
            .permission("fetarute.graph.query")
            .handler(
                ctx -> {
                  Player player = (Player) ctx.sender();
                  LocaleManager locale = plugin.getLocaleManager();
                  ItemStack stick = createDebugStick(locale);
                  var leftovers = player.getInventory().addItem(stick);
                  if (!leftovers.isEmpty()) {
                    player.getWorld().dropItemNaturally(player.getLocation(), stick);
                  }
                  player.sendMessage(locale.component("command.graph.debugstick.give.success"));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("sign")
            .literal("set")
            .literal("waypoint")
            .senderType(Player.class)
            .permission("fetarute.graph.sign")
            .required(
                "id",
                StringParser.greedyStringParser(),
                CommandSuggestionProviders.placeholder("<nodeId>"))
            .handler(
                ctx -> {
                  Player player = (Player) ctx.sender();
                  LocaleManager locale = plugin.getLocaleManager();

                  handleSignSet(
                      player,
                      locale,
                      "waypoint",
                      NodeType.WAYPOINT,
                      ctx.get("id"),
                      "command.graph.sign.waypoint.invalid-id",
                      "command.graph.sign.waypoint.success");
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("sign")
            .literal("set")
            .literal("autostation")
            .senderType(Player.class)
            .permission("fetarute.graph.sign")
            .required(
                "id",
                StringParser.greedyStringParser(),
                CommandSuggestionProviders.placeholder("<nodeId>"))
            .handler(
                ctx -> {
                  Player player = (Player) ctx.sender();
                  LocaleManager locale = plugin.getLocaleManager();
                  handleSignSet(
                      player,
                      locale,
                      "autostation",
                      NodeType.STATION,
                      ctx.get("id"),
                      "command.graph.sign.autostation.invalid-id",
                      "command.graph.sign.autostation.success");
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("sign")
            .literal("set")
            .literal("depot")
            .senderType(Player.class)
            .permission("fetarute.graph.sign")
            .required(
                "id",
                StringParser.greedyStringParser(),
                CommandSuggestionProviders.placeholder("<nodeId>"))
            .handler(
                ctx -> {
                  Player player = (Player) ctx.sender();
                  LocaleManager locale = plugin.getLocaleManager();
                  handleSignSet(
                      player,
                      locale,
                      "depot",
                      NodeType.DEPOT,
                      ctx.get("id"),
                      "command.graph.sign.depot.invalid-id",
                      "command.graph.sign.depot.success");
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("status")
            .permission("fetarute.graph.status")
            .handler(
                ctx -> {
                  World world = resolveWorld(ctx.sender());
                  if (world == null) {
                    ctx.sender()
                        .sendMessage(plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  RailGraphBuildTask job = jobs.get(world.getUID());
                  if (job == null) {
                    ctx.sender().sendMessage(locale.component("command.graph.status.idle"));
                    reportPendingGraph(ctx.sender(), world, locale);
                    return;
                  }
                  job.getStatus()
                      .ifPresentOrElse(
                          status ->
                              ctx.sender()
                                  .sendMessage(
                                      locale.component(
                                          "command.graph.status.running",
                                          Map.of(
                                              "phase",
                                              status.phase(),
                                              "visited",
                                              String.valueOf(status.visitedRailBlocks()),
                                              "queue",
                                              String.valueOf(status.queueSize()),
                                              "processed",
                                              String.valueOf(status.processedSteps()),
                                              "nodes",
                                              String.valueOf(status.nodesFound())))),
                          () ->
                              ctx.sender()
                                  .sendMessage(locale.component("command.graph.status.idle")));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("activate")
            .permission("fetarute.graph.build")
            .handler(
                ctx ->
                    activatePendingGraph(
                        ctx.sender(), resolveWorld(ctx.sender()), plugin.getLocaleManager())));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("cancel")
            .permission("fetarute.graph.cancel")
            .handler(
                ctx -> {
                  World world = resolveWorld(ctx.sender());
                  if (world == null) {
                    ctx.sender()
                        .sendMessage(plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  UUID worldId = world.getUID();
                  RailGraphBuildTask job = jobs.get(worldId);
                  if (job instanceof GraphWrite write) {
                    // 已提交的 SQL 可能还要撤回。不能把同世界的任务位提前交出去。
                    write.cancel();
                    ctx.sender().sendMessage(locale.component("command.graph.local.cancelling"));
                    return;
                  }
                  if (job == null) {
                    ctx.sender().sendMessage(locale.component("command.graph.cancel.none"));
                    return;
                  }
                  jobs.remove(worldId, job);
                  job.cancel();
                  ctx.sender().sendMessage(locale.component("command.graph.cancel.success"));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("delete")
            .flag(hardFlag)
            .flag(confirmFlag)
            .permission("fetarute.graph.delete")
            .handler(
                ctx -> {
                  World world = resolveWorld(ctx.sender());
                  if (world == null) {
                    ctx.sender()
                        .sendMessage(plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  UUID worldId = world.getUID();
                  if (jobs.containsKey(worldId)) {
                    ctx.sender().sendMessage(locale.component("command.graph.build.running"));
                    return;
                  }

                  boolean hard = ctx.flags().isPresent(hardFlag);
                  if (hard && !ctx.flags().isPresent(confirmFlag)) {
                    ctx.sender().sendMessage(locale.component("command.graph.delete.hard.confirm"));
                    return;
                  }

                  boolean hadSnapshot = plugin.getRailGraphService().getSnapshot(world).isPresent();
                  boolean deletedFromStorage;
                  try {
                    deletedFromStorage = deleteGraphFromStorage(world, hard);
                  } catch (RuntimeException failure) {
                    plugin.getLogger().warning("删除调度图失败: " + failure);
                    ctx.sender()
                        .sendMessage(locale.component("command.graph.build.persist-failed"));
                    return;
                  }
                  plugin.getRailGraphService().clearSnapshot(world);
                  dropContinuations(worldId);
                  clearPendingGraph(worldId);

                  if (!hadSnapshot && !deletedFromStorage) {
                    ctx.sender().sendMessage(locale.component("command.graph.delete.none"));
                    return;
                  }
                  ctx.sender()
                      .sendMessage(
                          locale.component(
                              "command.graph.delete.success", Map.of("world", world.getName())));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("delete")
            .literal("here")
            .senderType(Player.class)
            .permission("fetarute.graph.delete")
            .handler(
                ctx -> {
                  Player player = (Player) ctx.sender();
                  World world = player.getWorld();
                  LocaleManager locale = plugin.getLocaleManager();
                  UUID worldId = world.getUID();
                  if (jobs.containsKey(worldId)) {
                    player.sendMessage(locale.component("command.graph.build.running"));
                    return;
                  }

                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      plugin.getRailGraphService().getSnapshot(world);
                  if (snapshotOpt.isEmpty()) {
                    plugin
                        .getRailGraphService()
                        .getStaleState(world)
                        .ifPresentOrElse(
                            stale -> player.sendMessage(staleInfoMessage(locale, stale)),
                            () ->
                                player.sendMessage(locale.component("command.graph.info.missing")));
                    return;
                  }
                  RailGraphService.RailGraphSnapshot snapshot = snapshotOpt.get();
                  RailGraph graph = snapshot.graph();

                  Optional<RailNode> seedOpt =
                      findNearestGraphNode(
                          graph,
                          new Vector(
                              player.getLocation().getBlockX(),
                              player.getLocation().getBlockY(),
                              player.getLocation().getBlockZ()),
                          32);
                  if (seedOpt.isEmpty()) {
                    player.sendMessage(locale.component("command.graph.delete.here.no-seed"));
                    return;
                  }
                  startDeleteHere(player, world, seedOpt.get().id(), locale);
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("info")
            .permission("fetarute.graph.info")
            .flag(worldFlag)
            .flag(isolatedFlag)
            .handler(
                ctx -> {
                  World world =
                      ctx.flags()
                          .<String>getValue("world")
                          .map(name -> plugin.getServer().getWorld(name))
                          .orElseGet(() -> resolveWorld(ctx.sender()));
                  if (world == null) {
                    ctx.sender()
                        .sendMessage(plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  boolean showIsolated = ctx.flags().isPresent(isolatedFlag);
                  LocaleManager locale = plugin.getLocaleManager();
                  RailGraphService service = plugin.getRailGraphService();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      service.getSnapshot(world);
                  if (snapshotOpt.isEmpty()) {
                    service
                        .getStaleState(world)
                        .ifPresentOrElse(
                            stale -> ctx.sender().sendMessage(staleInfoMessage(locale, stale)),
                            () ->
                                ctx.sender()
                                    .sendMessage(locale.component("command.graph.info.missing")));
                    return;
                  }
                  RailGraphService.RailGraphSnapshot snapshot = snapshotOpt.get();
                  Instant now = Instant.now();
                  RailGraph graph = graphWithEdgeOverrides(world.getUID(), snapshot.graph(), now);

                  int blockedEdges = 0;
                  for (RailEdge edge : graph.edges()) {
                    if (edge == null) {
                      continue;
                    }
                    if (graph.isBlocked(edge.id())) {
                      blockedEdges++;
                    }
                  }

                  int waypointNodes = 0;
                  int stationNodes = 0;
                  int depotNodes = 0;
                  int destinationNodes = 0;
                  int switcherNodes = 0;
                  int switcherSignNodes = 0;
                  int switcherAutoNodes = 0;
                  int autoBlockNodes = 0;
                  int isolatedNodes = 0;
                  List<RailNode> isolatedNodeList = new ArrayList<>();
                  for (RailNode node : graph.nodes()) {
                    if (node == null) {
                      continue;
                    }
                    NodeType type = node.type();
                    if (type == null) {
                      continue;
                    }
                    switch (type) {
                      case WAYPOINT -> waypointNodes++;
                      case STATION -> stationNodes++;
                      case DEPOT -> depotNodes++;
                      case DESTINATION -> destinationNodes++;
                      case PORTAL -> {
                        // 传送门节点只用于跨世界连接，不计入站点统计。
                      }
                      case AUTO_BLOCK -> autoBlockNodes++;
                      case SWITCHER -> {
                        switcherNodes++;
                        // Switcher 节点不用于 TC destination，因此复用 trainCartsDestination 字段存放内部 marker，
                        // 用于区分“来自 switcher 牌子”与“自动分叉生成”（见 SwitcherSignDefinitionParser）。
                        if (node.trainCartsDestination()
                            .filter(SwitcherSignDefinitionParser.SWITCHER_SIGN_MARKER::equals)
                            .isPresent()) {
                          switcherSignNodes++;
                        } else {
                          switcherAutoNodes++;
                        }
                      }
                    }
                    if (graph.edgesFrom(node.id()).isEmpty()) {
                      isolatedNodes++;
                      isolatedNodeList.add(node);
                    }
                  }

                  int componentCount = 0;
                  Set<NodeId> visited = new HashSet<>();
                  ArrayDeque<NodeId> queue = new ArrayDeque<>();
                  for (RailNode node : graph.nodes()) {
                    if (node == null) {
                      continue;
                    }
                    NodeId nodeId = node.id();
                    if (nodeId == null || !visited.add(nodeId)) {
                      continue;
                    }
                    componentCount++;
                    queue.add(nodeId);
                    while (!queue.isEmpty()) {
                      NodeId current = queue.poll();
                      for (RailEdge edge : graph.edgesFrom(current)) {
                        if (edge == null) {
                          continue;
                        }
                        NodeId neighbor = current.equals(edge.from()) ? edge.to() : edge.from();
                        if (neighbor != null && visited.add(neighbor)) {
                          queue.add(neighbor);
                        }
                      }
                    }
                  }

                  ctx.sender()
                      .sendMessage(
                          locale.component(
                              "command.graph.info.header",
                              Map.of(
                                  "world",
                                  world.getName(),
                                  "nodes",
                                  String.valueOf(graph.nodes().size()),
                                  "edges",
                                  String.valueOf(graph.edges().size()))));
                  if (service.isServingRetainedStaleSnapshot(world.getUID())) {
                    service
                        .getStaleState(world)
                        .ifPresent(
                            stale ->
                                ctx.sender()
                                    .sendMessage(
                                        locale.component(
                                            "command.graph.info.stale-retained",
                                            Map.of(
                                                "snapshot_nodes",
                                                String.valueOf(stale.snapshotNodeCount()),
                                                "current_nodes",
                                                String.valueOf(stale.currentNodeCount())))));
                  }
                  ctx.sender()
                      .sendMessage(
                          locale.component(
                              "command.graph.info.meta",
                              Map.of(
                                  "built_at",
                                  snapshot.builtAt().toString(),
                                  "components",
                                  String.valueOf(componentCount),
                                  "blocked_edges",
                                  String.valueOf(blockedEdges),
                                  "isolated_nodes",
                                  String.valueOf(isolatedNodes))));
                  ctx.sender()
                      .sendMessage(
                          locale.component(
                              "command.graph.info.nodes",
                              Map.of(
                                  "waypoint",
                                  String.valueOf(waypointNodes),
                                  "station",
                                  String.valueOf(stationNodes),
                                  "depot",
                                  String.valueOf(depotNodes),
                                  "destination",
                                  String.valueOf(destinationNodes),
                                  "switcher",
                                  String.valueOf(switcherNodes))));
                  ctx.sender()
                      .sendMessage(
                          locale.component(
                              "command.graph.info.switcher",
                              Map.of(
                                  "switcher_sign",
                                  String.valueOf(switcherSignNodes),
                                  "switcher_auto",
                                  String.valueOf(switcherAutoNodes))));
                  if (autoBlockNodes > 0) {
                    ctx.sender()
                        .sendMessage(
                            locale.component(
                                "command.graph.info.auto-block",
                                Map.of(
                                    "count",
                                    String.valueOf(autoBlockNodes),
                                    "spans",
                                    String.valueOf(AutoBlockSpans.byNamedEdge(graph).size()))));
                  }
                  int pendingBlocked =
                      service.pendingRebuildBlockedOperatorEdges(world.getUID()).size();
                  int geometryBlocked = service.trackGeometryIssues(world.getUID()).size();
                  if (geometryBlocked > 0) {
                    ctx.sender()
                        .sendMessage(
                            locale
                                .component(
                                    "command.graph.rebuild.geometry-summary",
                                    Map.of("count", String.valueOf(geometryBlocked)))
                                .clickEvent(ClickEvent.suggestCommand("/fta graph rebuild list ")));
                  }
                  if (pendingBlocked > 0) {
                    ctx.sender()
                        .sendMessage(
                            locale.component(
                                "command.graph.info.pending-rebuild-blocked",
                                Map.of("count", String.valueOf(pendingBlocked))));
                  }

                  RailInterlockingState interlockingState =
                      graph instanceof RailGraphInterlockingSupport support
                          ? support.interlockingState()
                          : RailInterlockingState.unavailable();
                  var coverage = interlockingState.coverage();
                  int expectedEdges =
                      interlockingState.available()
                          ? coverage.inputEdgeCount()
                          : graph.edges().size();
                  String coverageStatus =
                      !interlockingState.available() ? "不可用" : coverage.complete() ? "完整" : "不完整";
                  ctx.sender()
                      .sendMessage(
                          locale.component(
                              "command.graph.info.interlocking",
                              Map.of(
                                  "status",
                                  coverageStatus,
                                  "captured",
                                  String.valueOf(coverage.participatingEdgeCount()),
                                  "expected",
                                  String.valueOf(expectedEdges),
                                  "zones",
                                  String.valueOf(interlockingState.exactZoneCount()),
                                  "cells",
                                  String.valueOf(interlockingState.indexedZoneCellCount()),
                                  "shared_cells",
                                  String.valueOf(interlockingState.multiZoneCellCount()))));

                  List<RailEdge> top =
                      graph.edges().stream()
                          .sorted(Comparator.comparingInt(RailEdge::lengthBlocks).reversed())
                          .limit(10)
                          .toList();
                  if (!top.isEmpty()) {
                    ctx.sender()
                        .sendMessage(locale.component("command.graph.info.edge-top-header"));
                  }
                  for (RailEdge edge : top) {
                    ctx.sender()
                        .sendMessage(
                            locale.component(
                                "command.graph.info.edge",
                                Map.of(
                                    "a",
                                    edge.from().value(),
                                    "b",
                                    edge.to().value(),
                                    "len",
                                    String.valueOf(edge.lengthBlocks()))));
                  }

                  // 显示孤立节点（仅当 --isolated 且有孤立节点）
                  if (showIsolated && !isolatedNodeList.isEmpty()) {
                    ctx.sender()
                        .sendMessage(
                            Component.text("- isolated nodes (no edges):")
                                .color(net.kyori.adventure.text.format.NamedTextColor.YELLOW));
                    int limit = Math.min(20, isolatedNodeList.size());
                    for (int i = 0; i < limit; i++) {
                      RailNode isolated = isolatedNodeList.get(i);
                      Vector pos = isolated.worldPosition();
                      String posStr =
                          pos != null
                              ? String.format(
                                  "(%d,%d,%d)", pos.getBlockX(), pos.getBlockY(), pos.getBlockZ())
                              : "(?)";
                      Component line =
                          Component.text("  - " + isolated.id().value() + " " + posStr)
                              .color(net.kyori.adventure.text.format.NamedTextColor.GRAY);
                      if (pos != null) {
                        line =
                            line.clickEvent(
                                    ClickEvent.runCommand(
                                        "/tp "
                                            + pos.getBlockX()
                                            + " "
                                            + pos.getBlockY()
                                            + " "
                                            + pos.getBlockZ()))
                                .hoverEvent(HoverEvent.showText(Component.text("点击传送")));
                      }
                      ctx.sender().sendMessage(line);
                    }
                    if (isolatedNodeList.size() > limit) {
                      ctx.sender()
                          .sendMessage(
                              Component.text("  ... 还有 " + (isolatedNodeList.size() - limit) + " 个")
                                  .color(net.kyori.adventure.text.format.NamedTextColor.GRAY));
                    }
                  }
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("block-section")
            .literal("brake")
            .senderType(Player.class)
            .permission("fetarute.admin")
            .required("train", StringParser.quotedStringParser())
            .literal("confirm")
            .handler(
                ctx ->
                    plugin
                        .getSectionDiagnostics()
                        .ifPresent(
                            session -> session.brake((Player) ctx.sender(), ctx.get("train")))));
    SuggestionProvider<CommandSender> nodeIdSuggestions = graphNodeIdSuggestions("\"<nodeId>\"");
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("delete")
            .literal("node")
            .senderType(Player.class)
            .permission("fetarute.graph.delete")
            .required("node", StringParser.quotedStringParser(), nodeIdSuggestions)
            .handler(
                ctx ->
                    startLocalEdit(
                        (Player) ctx.sender(),
                        NodeId.of(normalizeNodeIdArg(ctx.get("node"))),
                        Optional.empty(),
                        false,
                        0,
                        0)));
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("rebuild")
            .literal("section")
            .senderType(Player.class)
            .permission("fetarute.graph.build")
            .required("from", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("to", StringParser.quotedStringParser(), nodeIdSuggestions)
            .flag(tccFlag)
            .flag(tickBudgetMsFlag)
            .flag(maxChunksFlag)
            .handler(
                ctx ->
                    startLocalEdit(
                        (Player) ctx.sender(),
                        NodeId.of(normalizeNodeIdArg(ctx.get("from"))),
                        Optional.of(NodeId.of(normalizeNodeIdArg(ctx.get("to")))),
                        ctx.flags().isPresent(tccFlag),
                        flagValue(ctx.flags().getValue(tickBudgetMsFlag, null), 10),
                        flagValue(ctx.flags().getValue(maxChunksFlag, null), 256))));
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("apply")
            .senderType(Player.class)
            .permission(
                Permission.anyOf(
                    List.of(
                        Permission.of("fetarute.graph.delete"),
                        Permission.of("fetarute.graph.build"))))
            .required("token", StringParser.stringParser())
            .handler(ctx -> applyLocalEdit((Player) ctx.sender(), ctx.get("token"))));
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("block-section")
            .literal("pilot")
            .permission("fetarute.admin")
            .required(
                "world",
                StringParser.quotedStringParser(),
                (ctx, input) ->
                    java.util.concurrent.CompletableFuture.completedFuture(
                        plugin.getServer().getWorlds().stream()
                            .map(World::getName)
                            .map(Suggestion::suggestion)
                            .toList()))
            .required("a", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("b", StringParser.quotedStringParser(), nodeIdSuggestions)
            .handler(
                ctx ->
                    plugin
                        .getSectionDiagnostics()
                        .ifPresent(
                            session ->
                                session.pilot(
                                    ctx.sender(),
                                    ctx.get("world"),
                                    NodeId.of(normalizeNodeIdArg(ctx.get("a"))),
                                    NodeId.of(normalizeNodeIdArg(ctx.get("b")))))));
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("block-section")
            .literal("moving")
            .literal("confirm")
            .permission("fetarute.admin")
            .handler(
                ctx ->
                    plugin
                        .getSectionDiagnostics()
                        .ifPresent(session -> session.moving(ctx.sender()))));
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("block-section")
            .literal("share")
            .literal("confirm")
            .permission("fetarute.admin")
            .handler(
                ctx ->
                    plugin
                        .getSectionDiagnostics()
                        .ifPresent(session -> session.share(ctx.sender()))));
    for (String action : List.of("info", "clear", "auto")) {
      manager.command(
          manager
              .commandBuilder("fta")
              .literal("graph")
              .literal("block-section")
              .literal(action)
              .permission(action.equals("auto") ? "fetarute.admin" : "fetarute.graph.query")
              .handler(
                  ctx ->
                      plugin
                          .getSectionDiagnostics()
                          .ifPresent(session -> session.execute(ctx.sender(), action))));
    }
    for (String action : List.of("preview", "shadow", "sync", "replay", "compare", "supervise")) {
      manager.command(
          manager
              .commandBuilder("fta")
              .literal("graph")
              .literal("block-section")
              .literal(action)
              .senderType(Player.class)
              .permission("fetarute.graph.query")
              .handler(
                  ctx ->
                      plugin
                          .getSectionDiagnostics()
                          .ifPresent(session -> session.execute((Player) ctx.sender(), action))));
    }
    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("block-section")
            .literal("preview")
            .senderType(Player.class)
            .permission("fetarute.graph.query")
            .required("a", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("b", StringParser.quotedStringParser(), nodeIdSuggestions)
            .handler(
                ctx -> {
                  Player player = (Player) ctx.sender();
                  var session = plugin.getSectionDiagnostics().orElseThrow();
                  session.select(
                      player,
                      NodeId.of(normalizeNodeIdArg(ctx.get("a"))),
                      NodeId.of(normalizeNodeIdArg(ctx.get("b"))));
                  session.execute(player, "preview");
                }));
    SuggestionProvider<CommandSender> speedSuggestions = speedSuggestions("<speed>");
    SuggestionProvider<CommandSender> ttlSuggestions = ttlSuggestions("<ttl>");
    var nodeFilterFlag =
        CommandFlag.<CommandSender>builder("node")
            .withComponent(
                CommandComponent.<CommandSender, String>builder(
                        "node", StringParser.quotedStringParser())
                    .suggestionProvider(nodeIdSuggestions))
            .build();

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("speed")
            .literal("set")
            .permission("fetarute.graph.edge")
            .required("a", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("b", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("speed", StringParser.stringParser(), speedSuggestions)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }
                  Instant now = Instant.now();
                  RailGraph graph =
                      graphWithEdgeOverrides(world.getUID(), snapshotOpt.get().graph(), now);

                  NodeId a = NodeId.of(normalizeNodeIdArg(ctx.get("a")));
                  NodeId b = NodeId.of(normalizeNodeIdArg(ctx.get("b")));
                  if (graph.findNode(a).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", a.value())));
                    return;
                  }
                  if (graph.findNode(b).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", b.value())));
                    return;
                  }
                  EdgeId edgeId = EdgeId.undirected(a, b);
                  if (!graphHasEdge(graph, edgeId)) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.not-adjacent",
                            Map.of("a", a.value(), "b", b.value())));
                    return;
                  }
                  Optional<RailSpeed> speedOpt = parseSpeedArg(((String) ctx.get("speed")).trim());
                  if (speedOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.invalid-speed",
                            Map.of("raw", String.valueOf(ctx.get("speed")))));
                    return;
                  }
                  RailSpeed speed = speedOpt.get();

                  Optional<StorageProvider> providerOpt = requireStorageProvider(sender, locale);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();

                  RailGraphService service = plugin.getRailGraphService();
                  RailEdgeOverrideRecord current =
                      service != null
                          ? service.getEdgeOverride(world.getUID(), edgeId).orElse(null)
                          : null;
                  RailEdgeOverrideRecord next =
                      new RailEdgeOverrideRecord(
                          world.getUID(),
                          edgeId,
                          OptionalDouble.of(speed.blocksPerSecond()),
                          current != null
                              ? current.tempSpeedLimitBlocksPerSecond()
                              : OptionalDouble.empty(),
                          current != null ? current.tempSpeedLimitUntil() : Optional.empty(),
                          current != null && current.blockedManual(),
                          current != null ? current.blockedUntil() : Optional.empty(),
                          Instant.now());

                  try {
                    provider
                        .transactionManager()
                        .execute(
                            () -> {
                              provider.railEdgeOverrides().upsert(next);
                              return null;
                            });
                  } catch (Exception ex) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.storage-failed",
                            Map.of("error", ex.getMessage() != null ? ex.getMessage() : "")));
                    return;
                  }

                  if (service != null) {
                    service.putEdgeOverride(next);
                  }
                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.speed.set.success",
                          Map.of(
                              "a",
                              a.value(),
                              "b",
                              b.value(),
                              "speed",
                              speed.formatWithAllUnits())));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("speed")
            .literal("clear")
            .permission("fetarute.graph.edge")
            .required("a", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("b", StringParser.quotedStringParser(), nodeIdSuggestions)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<StorageProvider> providerOpt = requireStorageProvider(sender, locale);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();

                  NodeId a = NodeId.of(normalizeNodeIdArg(ctx.get("a")));
                  NodeId b = NodeId.of(normalizeNodeIdArg(ctx.get("b")));
                  EdgeId edgeId = EdgeId.undirected(a, b);

                  RailGraphService service = plugin.getRailGraphService();
                  RailEdgeOverrideRecord current =
                      service != null
                          ? service.getEdgeOverride(world.getUID(), edgeId).orElse(null)
                          : null;
                  if (current == null || current.speedLimitBlocksPerSecond().isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.clear.none",
                            Map.of("a", a.value(), "b", b.value())));
                    return;
                  }

                  RailEdgeOverrideRecord next =
                      new RailEdgeOverrideRecord(
                          world.getUID(),
                          edgeId,
                          OptionalDouble.empty(),
                          current.tempSpeedLimitBlocksPerSecond(),
                          current.tempSpeedLimitUntil(),
                          current.blockedManual(),
                          current.blockedUntil(),
                          Instant.now());

                  try {
                    provider
                        .transactionManager()
                        .execute(
                            () -> {
                              if (next.isEmpty()) {
                                provider.railEdgeOverrides().delete(world.getUID(), edgeId);
                              } else {
                                provider.railEdgeOverrides().upsert(next);
                              }
                              return null;
                            });
                  } catch (Exception ex) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.storage-failed",
                            Map.of("error", ex.getMessage() != null ? ex.getMessage() : "")));
                    return;
                  }

                  if (service != null) {
                    if (next.isEmpty()) {
                      service.deleteEdgeOverride(world.getUID(), edgeId);
                    } else {
                      service.putEdgeOverride(next);
                    }
                  }

                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.speed.clear.success",
                          Map.of("a", a.value(), "b", b.value())));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("speed")
            .literal("temp")
            .permission("fetarute.graph.edge")
            .required("a", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("b", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("speed", StringParser.stringParser(), speedSuggestions)
            .required("ttl", StringParser.stringParser(), ttlSuggestions)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }
                  Instant now = Instant.now();
                  RailGraph graph =
                      graphWithEdgeOverrides(world.getUID(), snapshotOpt.get().graph(), now);

                  NodeId a = NodeId.of(normalizeNodeIdArg(ctx.get("a")));
                  NodeId b = NodeId.of(normalizeNodeIdArg(ctx.get("b")));
                  if (graph.findNode(a).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", a.value())));
                    return;
                  }
                  if (graph.findNode(b).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", b.value())));
                    return;
                  }
                  EdgeId edgeId = EdgeId.undirected(a, b);
                  if (!graphHasEdge(graph, edgeId)) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.not-adjacent",
                            Map.of("a", a.value(), "b", b.value())));
                    return;
                  }

                  Optional<RailSpeed> speedOpt = parseSpeedArg(((String) ctx.get("speed")).trim());
                  if (speedOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.invalid-speed",
                            Map.of("raw", String.valueOf(ctx.get("speed")))));
                    return;
                  }
                  Optional<Duration> ttlOpt = parseTtlArg(((String) ctx.get("ttl")).trim());
                  if (ttlOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.invalid-ttl",
                            Map.of("raw", String.valueOf(ctx.get("ttl")))));
                    return;
                  }
                  RailSpeed speed = speedOpt.get();
                  Duration ttl = ttlOpt.get();
                  Instant until = now.plus(ttl);

                  Optional<StorageProvider> providerOpt = requireStorageProvider(sender, locale);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();

                  RailGraphService service = plugin.getRailGraphService();
                  RailEdgeOverrideRecord current =
                      service != null
                          ? service.getEdgeOverride(world.getUID(), edgeId).orElse(null)
                          : null;
                  RailEdgeOverrideRecord next =
                      new RailEdgeOverrideRecord(
                          world.getUID(),
                          edgeId,
                          current != null
                              ? current.speedLimitBlocksPerSecond()
                              : OptionalDouble.empty(),
                          OptionalDouble.of(speed.blocksPerSecond()),
                          Optional.of(until),
                          current != null && current.blockedManual(),
                          current != null ? current.blockedUntil() : Optional.empty(),
                          now);

                  try {
                    provider
                        .transactionManager()
                        .execute(
                            () -> {
                              provider.railEdgeOverrides().upsert(next);
                              return null;
                            });
                  } catch (Exception ex) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.storage-failed",
                            Map.of("error", ex.getMessage() != null ? ex.getMessage() : "")));
                    return;
                  }

                  if (service != null) {
                    service.putEdgeOverride(next);
                  }
                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.speed.temp.success",
                          Map.of(
                              "a",
                              a.value(),
                              "b",
                              b.value(),
                              "speed",
                              speed.formatWithAllUnits(),
                              "ttl",
                              formatDuration(ttl))));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("speed")
            .literal("temp-clear")
            .permission("fetarute.graph.edge")
            .required("a", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("b", StringParser.quotedStringParser(), nodeIdSuggestions)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<StorageProvider> providerOpt = requireStorageProvider(sender, locale);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();

                  NodeId a = NodeId.of(normalizeNodeIdArg(ctx.get("a")));
                  NodeId b = NodeId.of(normalizeNodeIdArg(ctx.get("b")));
                  EdgeId edgeId = EdgeId.undirected(a, b);

                  RailGraphService service = plugin.getRailGraphService();
                  RailEdgeOverrideRecord current =
                      service != null
                          ? service.getEdgeOverride(world.getUID(), edgeId).orElse(null)
                          : null;
                  if (current == null || current.tempSpeedLimitBlocksPerSecond().isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.temp-clear.none",
                            Map.of("a", a.value(), "b", b.value())));
                    return;
                  }

                  RailEdgeOverrideRecord next =
                      new RailEdgeOverrideRecord(
                          world.getUID(),
                          edgeId,
                          current.speedLimitBlocksPerSecond(),
                          OptionalDouble.empty(),
                          Optional.empty(),
                          current.blockedManual(),
                          current.blockedUntil(),
                          Instant.now());

                  try {
                    provider
                        .transactionManager()
                        .execute(
                            () -> {
                              if (next.isEmpty()) {
                                provider.railEdgeOverrides().delete(world.getUID(), edgeId);
                              } else {
                                provider.railEdgeOverrides().upsert(next);
                              }
                              return null;
                            });
                  } catch (Exception ex) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.storage-failed",
                            Map.of("error", ex.getMessage() != null ? ex.getMessage() : "")));
                    return;
                  }

                  if (service != null) {
                    if (next.isEmpty()) {
                      service.deleteEdgeOverride(world.getUID(), edgeId);
                    } else {
                      service.putEdgeOverride(next);
                    }
                  }

                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.speed.temp-clear.success",
                          Map.of("a", a.value(), "b", b.value())));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("speed")
            .literal("path")
            .permission("fetarute.graph.edge")
            .flag(confirmFlag)
            .required("from", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("to", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("speed", StringParser.stringParser(), speedSuggestions)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }
                  Instant now = Instant.now();
                  RailGraph graph =
                      graphWithEdgeOverrides(world.getUID(), snapshotOpt.get().graph(), now);

                  NodeId from = NodeId.of(normalizeNodeIdArg(ctx.get("from")));
                  NodeId to = NodeId.of(normalizeNodeIdArg(ctx.get("to")));
                  if (graph.findNode(from).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", from.value())));
                    return;
                  }
                  if (graph.findNode(to).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", to.value())));
                    return;
                  }

                  Optional<RailSpeed> speedOpt = parseSpeedArg(((String) ctx.get("speed")).trim());
                  if (speedOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.invalid-speed",
                            Map.of("raw", String.valueOf(ctx.get("speed")))));
                    return;
                  }
                  RailSpeed speed = speedOpt.get();

                  RailGraphPathFinder pathFinder = new RailGraphPathFinder();
                  RailGraphPathFinder.Options options =
                      new RailGraphPathFinder.Options(
                          RailGraphPathFinder.Options.shortestDistance().costModel(), true);
                  Optional<RailGraphPath> pathOpt =
                      pathFinder.shortestPath(graph, from, to, options);
                  if (pathOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.unreachable",
                            Map.of("from", from.value(), "to", to.value())));
                    return;
                  }

                  RailGraphPath path = pathOpt.get();
                  if (!ctx.flags().isPresent(confirmFlag)) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.path.preview",
                            Map.of(
                                "from",
                                from.value(),
                                "to",
                                to.value(),
                                "edges",
                                String.valueOf(AutoBlockSpans.foldPath(graph, path.edges()).size()),
                                "speed",
                                speed.formatWithAllUnits())));
                    sender.sendMessage(locale.component("command.common.confirm-required"));
                    return;
                  }

                  Optional<StorageProvider> providerOpt = requireStorageProvider(sender, locale);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  RailGraphService service = plugin.getRailGraphService();

                  List<RailEdgeOverrideRecord> updates = new ArrayList<>();
                  for (RailEdge edge : AutoBlockSpans.foldPath(graph, path.edges())) {
                    if (edge == null) {
                      continue;
                    }
                    EdgeId edgeId = EdgeId.undirected(edge.id().a(), edge.id().b());
                    RailEdgeOverrideRecord current =
                        service != null
                            ? service.getEdgeOverride(world.getUID(), edgeId).orElse(null)
                            : null;
                    RailEdgeOverrideRecord next =
                        new RailEdgeOverrideRecord(
                            world.getUID(),
                            edgeId,
                            OptionalDouble.of(speed.blocksPerSecond()),
                            current != null
                                ? current.tempSpeedLimitBlocksPerSecond()
                                : OptionalDouble.empty(),
                            current != null ? current.tempSpeedLimitUntil() : Optional.empty(),
                            current != null && current.blockedManual(),
                            current != null ? current.blockedUntil() : Optional.empty(),
                            now);
                    updates.add(next);
                  }

                  try {
                    provider
                        .transactionManager()
                        .execute(
                            () -> {
                              for (RailEdgeOverrideRecord update : updates) {
                                provider.railEdgeOverrides().upsert(update);
                              }
                              return null;
                            });
                  } catch (Exception ex) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.storage-failed",
                            Map.of("error", ex.getMessage() != null ? ex.getMessage() : "")));
                    return;
                  }

                  if (service != null) {
                    for (RailEdgeOverrideRecord update : updates) {
                      service.putEdgeOverride(update);
                    }
                  }

                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.speed.path.success",
                          Map.of(
                              "from",
                              from.value(),
                              "to",
                              to.value(),
                              "edges",
                              String.valueOf(updates.size()),
                              "speed",
                              speed.formatWithAllUnits())));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("speed")
            .literal("path")
            .literal("temp")
            .permission("fetarute.graph.edge")
            .flag(confirmFlag)
            .required("from", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("to", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("speed", StringParser.stringParser(), speedSuggestions)
            .required("ttl", StringParser.stringParser(), ttlSuggestions)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }
                  Instant now = Instant.now();
                  RailGraph graph =
                      graphWithEdgeOverrides(world.getUID(), snapshotOpt.get().graph(), now);

                  NodeId from = NodeId.of(normalizeNodeIdArg(ctx.get("from")));
                  NodeId to = NodeId.of(normalizeNodeIdArg(ctx.get("to")));
                  if (graph.findNode(from).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", from.value())));
                    return;
                  }
                  if (graph.findNode(to).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", to.value())));
                    return;
                  }

                  Optional<RailSpeed> speedOpt = parseSpeedArg(((String) ctx.get("speed")).trim());
                  if (speedOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.invalid-speed",
                            Map.of("raw", String.valueOf(ctx.get("speed")))));
                    return;
                  }
                  Optional<Duration> ttlOpt = parseTtlArg(((String) ctx.get("ttl")).trim());
                  if (ttlOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.invalid-ttl",
                            Map.of("raw", String.valueOf(ctx.get("ttl")))));
                    return;
                  }
                  RailSpeed speed = speedOpt.get();
                  Duration ttl = ttlOpt.get();

                  RailGraphPathFinder pathFinder = new RailGraphPathFinder();
                  RailGraphPathFinder.Options options =
                      new RailGraphPathFinder.Options(
                          RailGraphPathFinder.Options.shortestDistance().costModel(), true);
                  Optional<RailGraphPath> pathOpt =
                      pathFinder.shortestPath(graph, from, to, options);
                  if (pathOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.unreachable",
                            Map.of("from", from.value(), "to", to.value())));
                    return;
                  }

                  RailGraphPath path = pathOpt.get();
                  if (!ctx.flags().isPresent(confirmFlag)) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.path.temp.preview",
                            Map.of(
                                "from",
                                from.value(),
                                "to",
                                to.value(),
                                "edges",
                                String.valueOf(AutoBlockSpans.foldPath(graph, path.edges()).size()),
                                "speed",
                                speed.formatWithAllUnits(),
                                "ttl",
                                formatDuration(ttl))));
                    sender.sendMessage(locale.component("command.common.confirm-required"));
                    return;
                  }

                  Optional<StorageProvider> providerOpt = requireStorageProvider(sender, locale);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  RailGraphService service = plugin.getRailGraphService();

                  Instant until = now.plus(ttl);
                  List<RailEdgeOverrideRecord> updates = new ArrayList<>();
                  for (RailEdge edge : AutoBlockSpans.foldPath(graph, path.edges())) {
                    if (edge == null) {
                      continue;
                    }
                    EdgeId edgeId = EdgeId.undirected(edge.id().a(), edge.id().b());
                    RailEdgeOverrideRecord current =
                        service != null
                            ? service.getEdgeOverride(world.getUID(), edgeId).orElse(null)
                            : null;
                    RailEdgeOverrideRecord next =
                        new RailEdgeOverrideRecord(
                            world.getUID(),
                            edgeId,
                            current != null
                                ? current.speedLimitBlocksPerSecond()
                                : OptionalDouble.empty(),
                            OptionalDouble.of(speed.blocksPerSecond()),
                            Optional.of(until),
                            current != null && current.blockedManual(),
                            current != null ? current.blockedUntil() : Optional.empty(),
                            now);
                    updates.add(next);
                  }

                  try {
                    provider
                        .transactionManager()
                        .execute(
                            () -> {
                              for (RailEdgeOverrideRecord update : updates) {
                                provider.railEdgeOverrides().upsert(update);
                              }
                              return null;
                            });
                  } catch (Exception ex) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.storage-failed",
                            Map.of("error", ex.getMessage() != null ? ex.getMessage() : "")));
                    return;
                  }

                  if (service != null) {
                    for (RailEdgeOverrideRecord update : updates) {
                      service.putEdgeOverride(update);
                    }
                  }

                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.speed.path.temp.success",
                          Map.of(
                              "from",
                              from.value(),
                              "to",
                              to.value(),
                              "edges",
                              String.valueOf(updates.size()),
                              "speed",
                              speed.formatWithAllUnits(),
                              "ttl",
                              formatDuration(ttl))));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("speed")
            .literal("list")
            .permission("fetarute.graph.edge")
            .flag(nodeFilterFlag)
            .optional("page", IntegerParser.integerParser())
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<StorageProvider> providerOpt = requireStorageProvider(sender, locale);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();

                  List<RailEdgeOverrideRecord> overrides;
                  try {
                    overrides = provider.railEdgeOverrides().listByWorld(world.getUID());
                  } catch (Exception ex) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.storage-failed",
                            Map.of("error", ex.getMessage() != null ? ex.getMessage() : "")));
                    return;
                  }

                  Instant now = Instant.now();
                  RailGraphService service = plugin.getRailGraphService();
                  overrides =
                      cleanupExpiredTtlOverrides(provider, world.getUID(), service, now, overrides);
                  String nodeRaw = ctx.flags().getValue(nodeFilterFlag, null);
                  Optional<NodeId> nodeFilter =
                      nodeRaw == null || nodeRaw.isBlank()
                          ? Optional.empty()
                          : Optional.of(NodeId.of(normalizeNodeIdArg(nodeRaw)));
                  List<RailEdgeOverrideRecord> filtered =
                      EdgeOverrideLister.filter(
                          overrides,
                          now,
                          new EdgeOverrideLister.Query(
                              EdgeOverrideLister.Kind.SPEED, false, nodeFilter));
                  if (filtered.isEmpty()) {
                    sender.sendMessage(locale.component("command.graph.edge.speed.list.empty"));
                    return;
                  }

                  int page = ctx.optional("page").map(Integer.class::cast).orElse(1);
                  ListPage<RailEdgeOverrideRecord> pageResult = paginate(filtered, page, 10);

                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.speed.list.header",
                          Map.of(
                              "world", world.getName(), "count", String.valueOf(filtered.size()))));
                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.speed.list.page",
                          Map.of(
                              "page",
                              String.valueOf(pageResult.page()),
                              "pages",
                              String.valueOf(pageResult.totalPages()))));

                  for (RailEdgeOverrideRecord record : pageResult.items()) {
                    EdgeId id = EdgeId.undirected(record.edgeId().a(), record.edgeId().b());
                    String speedText =
                        RailSpeed.ofBlocksPerSecond(
                                record.speedLimitBlocksPerSecond().getAsDouble())
                            .formatWithAllUnits();
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.list.entry",
                            Map.of(
                                "a",
                                id.a().value(),
                                "b",
                                id.b().value(),
                                "speed",
                                speedText,
                                "updated_at",
                                record.updatedAt().toString())));
                  }
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("restrict")
            .literal("list")
            .permission("fetarute.graph.edge")
            .flag(nodeFilterFlag)
            .optional("page", IntegerParser.integerParser())
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<StorageProvider> providerOpt = requireStorageProvider(sender, locale);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();

                  List<RailEdgeOverrideRecord> overrides;
                  try {
                    overrides = provider.railEdgeOverrides().listByWorld(world.getUID());
                  } catch (Exception ex) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.storage-failed",
                            Map.of("error", ex.getMessage() != null ? ex.getMessage() : "")));
                    return;
                  }

                  Instant now = Instant.now();
                  RailGraphService service = plugin.getRailGraphService();
                  overrides =
                      cleanupExpiredTtlOverrides(provider, world.getUID(), service, now, overrides);
                  String nodeRaw = ctx.flags().getValue(nodeFilterFlag, null);
                  Optional<NodeId> nodeFilter =
                      nodeRaw == null || nodeRaw.isBlank()
                          ? Optional.empty()
                          : Optional.of(NodeId.of(normalizeNodeIdArg(nodeRaw)));
                  List<RailEdgeOverrideRecord> filtered =
                      EdgeOverrideLister.filter(
                          overrides,
                          now,
                          new EdgeOverrideLister.Query(
                              EdgeOverrideLister.Kind.RESTRICT, false, nodeFilter));
                  if (filtered.isEmpty()) {
                    sender.sendMessage(locale.component("command.graph.edge.restrict.list.empty"));
                    return;
                  }

                  int page = ctx.optional("page").map(Integer.class::cast).orElse(1);
                  ListPage<RailEdgeOverrideRecord> pageResult = paginate(filtered, page, 10);

                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.restrict.list.header",
                          Map.of(
                              "world", world.getName(), "count", String.valueOf(filtered.size()))));
                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.restrict.list.page",
                          Map.of(
                              "page",
                              String.valueOf(pageResult.page()),
                              "pages",
                              String.valueOf(pageResult.totalPages()))));

                  for (RailEdgeOverrideRecord record : pageResult.items()) {
                    EdgeId id = EdgeId.undirected(record.edgeId().a(), record.edgeId().b());
                    Instant until = record.tempSpeedLimitUntil().orElse(null);
                    boolean active = until != null && now.isBefore(until);
                    String statusText = locale.text("command.graph.edge.list.status.active");
                    String untilText = until != null ? until.toString() : "-";
                    String remainingText =
                        active ? formatDuration(Duration.between(now, until)) : "-";
                    String speedText =
                        RailSpeed.ofBlocksPerSecond(
                                record.tempSpeedLimitBlocksPerSecond().getAsDouble())
                            .formatWithAllUnits();
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.restrict.list.entry",
                            Map.of(
                                "a",
                                id.a().value(),
                                "b",
                                id.b().value(),
                                "speed",
                                speedText,
                                "status",
                                statusText,
                                "until",
                                untilText,
                                "remaining",
                                remainingText,
                                "updated_at",
                                record.updatedAt().toString())));
                  }
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("restrict")
            .literal("set")
            .permission("fetarute.graph.edge")
            .required("a", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("b", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("speed", StringParser.stringParser(), speedSuggestions)
            .required("ttl", StringParser.stringParser(), ttlSuggestions)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }
                  Instant now = Instant.now();
                  RailGraph graph =
                      graphWithEdgeOverrides(world.getUID(), snapshotOpt.get().graph(), now);

                  NodeId a = NodeId.of(normalizeNodeIdArg(ctx.get("a")));
                  NodeId b = NodeId.of(normalizeNodeIdArg(ctx.get("b")));
                  if (graph.findNode(a).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", a.value())));
                    return;
                  }
                  if (graph.findNode(b).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", b.value())));
                    return;
                  }
                  EdgeId edgeId = EdgeId.undirected(a, b);
                  if (!graphHasEdge(graph, edgeId)) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.not-adjacent",
                            Map.of("a", a.value(), "b", b.value())));
                    return;
                  }

                  Optional<RailSpeed> speedOpt = parseSpeedArg(((String) ctx.get("speed")).trim());
                  if (speedOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.invalid-speed",
                            Map.of("raw", String.valueOf(ctx.get("speed")))));
                    return;
                  }
                  Optional<Duration> ttlOpt = parseTtlArg(((String) ctx.get("ttl")).trim());
                  if (ttlOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.invalid-ttl",
                            Map.of("raw", String.valueOf(ctx.get("ttl")))));
                    return;
                  }
                  RailSpeed speed = speedOpt.get();
                  Duration ttl = ttlOpt.get();
                  Instant until = now.plus(ttl);

                  Optional<StorageProvider> providerOpt = requireStorageProvider(sender, locale);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();

                  RailGraphService service = plugin.getRailGraphService();
                  RailEdgeOverrideRecord current =
                      service != null
                          ? service.getEdgeOverride(world.getUID(), edgeId).orElse(null)
                          : null;
                  RailEdgeOverrideRecord next =
                      new RailEdgeOverrideRecord(
                          world.getUID(),
                          edgeId,
                          current != null
                              ? current.speedLimitBlocksPerSecond()
                              : OptionalDouble.empty(),
                          OptionalDouble.of(speed.blocksPerSecond()),
                          Optional.of(until),
                          current != null && current.blockedManual(),
                          current != null ? current.blockedUntil() : Optional.empty(),
                          now);

                  try {
                    provider
                        .transactionManager()
                        .execute(
                            () -> {
                              provider.railEdgeOverrides().upsert(next);
                              return null;
                            });
                  } catch (Exception ex) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.storage-failed",
                            Map.of("error", ex.getMessage() != null ? ex.getMessage() : "")));
                    return;
                  }

                  if (service != null) {
                    service.putEdgeOverride(next);
                  }
                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.speed.temp.success",
                          Map.of(
                              "a",
                              a.value(),
                              "b",
                              b.value(),
                              "speed",
                              speed.formatWithAllUnits(),
                              "ttl",
                              formatDuration(ttl))));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("restrict")
            .literal("clear")
            .permission("fetarute.graph.edge")
            .required("a", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("b", StringParser.quotedStringParser(), nodeIdSuggestions)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<StorageProvider> providerOpt = requireStorageProvider(sender, locale);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();

                  NodeId a = NodeId.of(normalizeNodeIdArg(ctx.get("a")));
                  NodeId b = NodeId.of(normalizeNodeIdArg(ctx.get("b")));
                  EdgeId edgeId = EdgeId.undirected(a, b);

                  RailGraphService service = plugin.getRailGraphService();
                  RailEdgeOverrideRecord current =
                      service != null
                          ? service.getEdgeOverride(world.getUID(), edgeId).orElse(null)
                          : null;
                  if (current == null || current.tempSpeedLimitBlocksPerSecond().isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.temp-clear.none",
                            Map.of("a", a.value(), "b", b.value())));
                    return;
                  }

                  RailEdgeOverrideRecord next =
                      new RailEdgeOverrideRecord(
                          world.getUID(),
                          edgeId,
                          current.speedLimitBlocksPerSecond(),
                          OptionalDouble.empty(),
                          Optional.empty(),
                          current.blockedManual(),
                          current.blockedUntil(),
                          Instant.now());

                  try {
                    provider
                        .transactionManager()
                        .execute(
                            () -> {
                              if (next.isEmpty()) {
                                provider.railEdgeOverrides().delete(world.getUID(), edgeId);
                              } else {
                                provider.railEdgeOverrides().upsert(next);
                              }
                              return null;
                            });
                  } catch (Exception ex) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.storage-failed",
                            Map.of("error", ex.getMessage() != null ? ex.getMessage() : "")));
                    return;
                  }

                  if (service != null) {
                    if (next.isEmpty()) {
                      service.deleteEdgeOverride(world.getUID(), edgeId);
                    } else {
                      service.putEdgeOverride(next);
                    }
                  }

                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.speed.temp-clear.success",
                          Map.of("a", a.value(), "b", b.value())));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("restrict")
            .literal("path")
            .permission("fetarute.graph.edge")
            .flag(confirmFlag)
            .required("from", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("to", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("speed", StringParser.stringParser(), speedSuggestions)
            .required("ttl", StringParser.stringParser(), ttlSuggestions)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }
                  Instant now = Instant.now();
                  RailGraph graph =
                      graphWithEdgeOverrides(world.getUID(), snapshotOpt.get().graph(), now);

                  NodeId from = NodeId.of(normalizeNodeIdArg(ctx.get("from")));
                  NodeId to = NodeId.of(normalizeNodeIdArg(ctx.get("to")));
                  if (graph.findNode(from).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", from.value())));
                    return;
                  }
                  if (graph.findNode(to).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", to.value())));
                    return;
                  }

                  Optional<RailSpeed> speedOpt = parseSpeedArg(((String) ctx.get("speed")).trim());
                  if (speedOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.invalid-speed",
                            Map.of("raw", String.valueOf(ctx.get("speed")))));
                    return;
                  }
                  Optional<Duration> ttlOpt = parseTtlArg(((String) ctx.get("ttl")).trim());
                  if (ttlOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.invalid-ttl",
                            Map.of("raw", String.valueOf(ctx.get("ttl")))));
                    return;
                  }
                  RailSpeed speed = speedOpt.get();
                  Duration ttl = ttlOpt.get();

                  RailGraphPathFinder pathFinder = new RailGraphPathFinder();
                  RailGraphPathFinder.Options options =
                      new RailGraphPathFinder.Options(
                          RailGraphPathFinder.Options.shortestDistance().costModel(), true);
                  Optional<RailGraphPath> pathOpt =
                      pathFinder.shortestPath(graph, from, to, options);
                  if (pathOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.unreachable",
                            Map.of("from", from.value(), "to", to.value())));
                    return;
                  }

                  RailGraphPath path = pathOpt.get();
                  if (!ctx.flags().isPresent(confirmFlag)) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.path.temp.preview",
                            Map.of(
                                "from",
                                from.value(),
                                "to",
                                to.value(),
                                "edges",
                                String.valueOf(AutoBlockSpans.foldPath(graph, path.edges()).size()),
                                "speed",
                                speed.formatWithAllUnits(),
                                "ttl",
                                formatDuration(ttl))));
                    sender.sendMessage(locale.component("command.common.confirm-required"));
                    return;
                  }

                  Optional<StorageProvider> providerOpt = requireStorageProvider(sender, locale);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  RailGraphService service = plugin.getRailGraphService();

                  Instant until = now.plus(ttl);
                  List<RailEdgeOverrideRecord> updates = new ArrayList<>();
                  for (RailEdge edge : AutoBlockSpans.foldPath(graph, path.edges())) {
                    if (edge == null) {
                      continue;
                    }
                    EdgeId edgeId = EdgeId.undirected(edge.id().a(), edge.id().b());
                    RailEdgeOverrideRecord current =
                        service != null
                            ? service.getEdgeOverride(world.getUID(), edgeId).orElse(null)
                            : null;
                    RailEdgeOverrideRecord next =
                        new RailEdgeOverrideRecord(
                            world.getUID(),
                            edgeId,
                            current != null
                                ? current.speedLimitBlocksPerSecond()
                                : OptionalDouble.empty(),
                            OptionalDouble.of(speed.blocksPerSecond()),
                            Optional.of(until),
                            current != null && current.blockedManual(),
                            current != null ? current.blockedUntil() : Optional.empty(),
                            now);
                    updates.add(next);
                  }

                  try {
                    provider
                        .transactionManager()
                        .execute(
                            () -> {
                              for (RailEdgeOverrideRecord update : updates) {
                                provider.railEdgeOverrides().upsert(update);
                              }
                              return null;
                            });
                  } catch (Exception ex) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.storage-failed",
                            Map.of("error", ex.getMessage() != null ? ex.getMessage() : "")));
                    return;
                  }

                  if (service != null) {
                    for (RailEdgeOverrideRecord update : updates) {
                      service.putEdgeOverride(update);
                    }
                  }

                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.speed.path.temp.success",
                          Map.of(
                              "from",
                              from.value(),
                              "to",
                              to.value(),
                              "edges",
                              String.valueOf(updates.size()),
                              "speed",
                              speed.formatWithAllUnits(),
                              "ttl",
                              formatDuration(ttl))));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("block")
            .literal("set")
            .permission("fetarute.graph.edge")
            .required("a", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("b", StringParser.quotedStringParser(), nodeIdSuggestions)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }
                  Instant nowForGraph = Instant.now();
                  RailGraph graph =
                      graphWithEdgeOverrides(
                          world.getUID(), snapshotOpt.get().graph(), nowForGraph);

                  NodeId a = NodeId.of(normalizeNodeIdArg(ctx.get("a")));
                  NodeId b = NodeId.of(normalizeNodeIdArg(ctx.get("b")));
                  if (graph.findNode(a).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", a.value())));
                    return;
                  }
                  if (graph.findNode(b).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", b.value())));
                    return;
                  }
                  EdgeId edgeId = EdgeId.undirected(a, b);
                  if (!graphHasEdge(graph, edgeId)) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.block.not-adjacent",
                            Map.of("a", a.value(), "b", b.value())));
                    return;
                  }

                  Optional<StorageProvider> providerOpt = requireStorageProvider(sender, locale);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();

                  RailGraphService service = plugin.getRailGraphService();
                  RailEdgeOverrideRecord current =
                      service != null
                          ? service.getEdgeOverride(world.getUID(), edgeId).orElse(null)
                          : null;
                  Instant now = Instant.now();
                  RailEdgeOverrideRecord next =
                      new RailEdgeOverrideRecord(
                          world.getUID(),
                          edgeId,
                          current != null
                              ? current.speedLimitBlocksPerSecond()
                              : OptionalDouble.empty(),
                          current != null
                              ? current.tempSpeedLimitBlocksPerSecond()
                              : OptionalDouble.empty(),
                          current != null ? current.tempSpeedLimitUntil() : Optional.empty(),
                          true,
                          current != null ? current.blockedUntil() : Optional.empty(),
                          now);

                  try {
                    provider
                        .transactionManager()
                        .execute(
                            () -> {
                              provider.railEdgeOverrides().upsert(next);
                              return null;
                            });
                  } catch (Exception ex) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.block.storage-failed",
                            Map.of("error", ex.getMessage() != null ? ex.getMessage() : "")));
                    return;
                  }

                  if (service != null) {
                    service.putEdgeOverride(next);
                  }
                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.block.set.success",
                          Map.of("a", a.value(), "b", b.value())));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("block")
            .literal("clear")
            .permission("fetarute.graph.edge")
            .required("a", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("b", StringParser.quotedStringParser(), nodeIdSuggestions)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<StorageProvider> providerOpt = requireStorageProvider(sender, locale);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();

                  NodeId a = NodeId.of(normalizeNodeIdArg(ctx.get("a")));
                  NodeId b = NodeId.of(normalizeNodeIdArg(ctx.get("b")));
                  EdgeId edgeId = EdgeId.undirected(a, b);

                  RailGraphService service = plugin.getRailGraphService();
                  RailEdgeOverrideRecord current =
                      service != null
                          ? service.getEdgeOverride(world.getUID(), edgeId).orElse(null)
                          : null;
                  if (current == null
                      || (!current.blockedManual() && current.blockedUntil().isEmpty())) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.block.clear.none",
                            Map.of("a", a.value(), "b", b.value())));
                    return;
                  }

                  Instant now = Instant.now();
                  RailEdgeOverrideRecord next =
                      new RailEdgeOverrideRecord(
                          world.getUID(),
                          edgeId,
                          current.speedLimitBlocksPerSecond(),
                          current.tempSpeedLimitBlocksPerSecond(),
                          current.tempSpeedLimitUntil(),
                          false,
                          Optional.empty(),
                          now);

                  try {
                    provider
                        .transactionManager()
                        .execute(
                            () -> {
                              if (next.isEmpty()) {
                                provider.railEdgeOverrides().delete(world.getUID(), edgeId);
                              } else {
                                provider.railEdgeOverrides().upsert(next);
                              }
                              return null;
                            });
                  } catch (Exception ex) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.block.storage-failed",
                            Map.of("error", ex.getMessage() != null ? ex.getMessage() : "")));
                    return;
                  }

                  if (service != null) {
                    if (next.isEmpty()) {
                      service.deleteEdgeOverride(world.getUID(), edgeId);
                    } else {
                      service.putEdgeOverride(next);
                    }
                  }

                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.block.clear.success",
                          Map.of("a", a.value(), "b", b.value())));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("block")
            .literal("temp")
            .permission("fetarute.graph.edge")
            .required("a", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("b", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("ttl", StringParser.stringParser(), ttlSuggestions)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }
                  Instant nowForGraph = Instant.now();
                  RailGraph graph =
                      graphWithEdgeOverrides(
                          world.getUID(), snapshotOpt.get().graph(), nowForGraph);

                  NodeId a = NodeId.of(normalizeNodeIdArg(ctx.get("a")));
                  NodeId b = NodeId.of(normalizeNodeIdArg(ctx.get("b")));
                  if (graph.findNode(a).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", a.value())));
                    return;
                  }
                  if (graph.findNode(b).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", b.value())));
                    return;
                  }
                  EdgeId edgeId = EdgeId.undirected(a, b);
                  if (!graphHasEdge(graph, edgeId)) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.block.not-adjacent",
                            Map.of("a", a.value(), "b", b.value())));
                    return;
                  }

                  Optional<Duration> ttlOpt = parseTtlArg(((String) ctx.get("ttl")).trim());
                  if (ttlOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.block.invalid-ttl",
                            Map.of("raw", String.valueOf(ctx.get("ttl")))));
                    return;
                  }
                  Duration ttl = ttlOpt.get();

                  Optional<StorageProvider> providerOpt = requireStorageProvider(sender, locale);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();

                  RailGraphService service = plugin.getRailGraphService();
                  RailEdgeOverrideRecord current =
                      service != null
                          ? service.getEdgeOverride(world.getUID(), edgeId).orElse(null)
                          : null;
                  Instant now = Instant.now();
                  Instant until = now.plus(ttl);
                  RailEdgeOverrideRecord next =
                      new RailEdgeOverrideRecord(
                          world.getUID(),
                          edgeId,
                          current != null
                              ? current.speedLimitBlocksPerSecond()
                              : OptionalDouble.empty(),
                          current != null
                              ? current.tempSpeedLimitBlocksPerSecond()
                              : OptionalDouble.empty(),
                          current != null ? current.tempSpeedLimitUntil() : Optional.empty(),
                          current != null && current.blockedManual(),
                          Optional.of(until),
                          now);

                  try {
                    provider
                        .transactionManager()
                        .execute(
                            () -> {
                              provider.railEdgeOverrides().upsert(next);
                              return null;
                            });
                  } catch (Exception ex) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.block.storage-failed",
                            Map.of("error", ex.getMessage() != null ? ex.getMessage() : "")));
                    return;
                  }

                  if (service != null) {
                    service.putEdgeOverride(next);
                  }
                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.block.temp.success",
                          Map.of("a", a.value(), "b", b.value(), "ttl", formatDuration(ttl))));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("block")
            .literal("temp-clear")
            .permission("fetarute.graph.edge")
            .required("a", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("b", StringParser.quotedStringParser(), nodeIdSuggestions)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<StorageProvider> providerOpt = requireStorageProvider(sender, locale);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();

                  NodeId a = NodeId.of(normalizeNodeIdArg(ctx.get("a")));
                  NodeId b = NodeId.of(normalizeNodeIdArg(ctx.get("b")));
                  EdgeId edgeId = EdgeId.undirected(a, b);

                  RailGraphService service = plugin.getRailGraphService();
                  RailEdgeOverrideRecord current =
                      service != null
                          ? service.getEdgeOverride(world.getUID(), edgeId).orElse(null)
                          : null;
                  if (current == null || current.blockedUntil().isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.block.temp-clear.none",
                            Map.of("a", a.value(), "b", b.value())));
                    return;
                  }

                  Instant now = Instant.now();
                  RailEdgeOverrideRecord next =
                      new RailEdgeOverrideRecord(
                          world.getUID(),
                          edgeId,
                          current.speedLimitBlocksPerSecond(),
                          current.tempSpeedLimitBlocksPerSecond(),
                          current.tempSpeedLimitUntil(),
                          current.blockedManual(),
                          Optional.empty(),
                          now);

                  try {
                    provider
                        .transactionManager()
                        .execute(
                            () -> {
                              if (next.isEmpty()) {
                                provider.railEdgeOverrides().delete(world.getUID(), edgeId);
                              } else {
                                provider.railEdgeOverrides().upsert(next);
                              }
                              return null;
                            });
                  } catch (Exception ex) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.block.storage-failed",
                            Map.of("error", ex.getMessage() != null ? ex.getMessage() : "")));
                    return;
                  }

                  if (service != null) {
                    if (next.isEmpty()) {
                      service.deleteEdgeOverride(world.getUID(), edgeId);
                    } else {
                      service.putEdgeOverride(next);
                    }
                  }

                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.block.temp-clear.success",
                          Map.of("a", a.value(), "b", b.value())));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("block")
            .literal("path")
            .permission("fetarute.graph.edge")
            .flag(confirmFlag)
            .required("from", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("to", StringParser.quotedStringParser(), nodeIdSuggestions)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }
                  Instant nowForGraph = Instant.now();
                  RailGraph graph =
                      graphWithEdgeOverrides(
                          world.getUID(), snapshotOpt.get().graph(), nowForGraph);

                  NodeId from = NodeId.of(normalizeNodeIdArg(ctx.get("from")));
                  NodeId to = NodeId.of(normalizeNodeIdArg(ctx.get("to")));
                  if (graph.findNode(from).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", from.value())));
                    return;
                  }
                  if (graph.findNode(to).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", to.value())));
                    return;
                  }

                  RailGraphPathFinder pathFinder = new RailGraphPathFinder();
                  RailGraphPathFinder.Options options =
                      new RailGraphPathFinder.Options(
                          RailGraphPathFinder.Options.shortestDistance().costModel(), true);
                  Optional<RailGraphPath> pathOpt =
                      pathFinder.shortestPath(graph, from, to, options);
                  if (pathOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.unreachable",
                            Map.of("from", from.value(), "to", to.value())));
                    return;
                  }

                  RailGraphPath path = pathOpt.get();
                  if (!ctx.flags().isPresent(confirmFlag)) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.block.path.preview",
                            Map.of(
                                "from",
                                from.value(),
                                "to",
                                to.value(),
                                "edges",
                                String.valueOf(
                                    AutoBlockSpans.foldPath(graph, path.edges()).size()))));
                    sender.sendMessage(locale.component("command.common.confirm-required"));
                    return;
                  }

                  Optional<StorageProvider> providerOpt = requireStorageProvider(sender, locale);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  RailGraphService service = plugin.getRailGraphService();

                  Instant now = Instant.now();
                  List<RailEdgeOverrideRecord> updates = new ArrayList<>();
                  for (RailEdge edge : AutoBlockSpans.foldPath(graph, path.edges())) {
                    if (edge == null) {
                      continue;
                    }
                    EdgeId edgeId = EdgeId.undirected(edge.id().a(), edge.id().b());
                    RailEdgeOverrideRecord current =
                        service != null
                            ? service.getEdgeOverride(world.getUID(), edgeId).orElse(null)
                            : null;
                    RailEdgeOverrideRecord next =
                        new RailEdgeOverrideRecord(
                            world.getUID(),
                            edgeId,
                            current != null
                                ? current.speedLimitBlocksPerSecond()
                                : OptionalDouble.empty(),
                            current != null
                                ? current.tempSpeedLimitBlocksPerSecond()
                                : OptionalDouble.empty(),
                            current != null ? current.tempSpeedLimitUntil() : Optional.empty(),
                            true,
                            current != null ? current.blockedUntil() : Optional.empty(),
                            now);
                    updates.add(next);
                  }

                  try {
                    provider
                        .transactionManager()
                        .execute(
                            () -> {
                              for (RailEdgeOverrideRecord update : updates) {
                                provider.railEdgeOverrides().upsert(update);
                              }
                              return null;
                            });
                  } catch (Exception ex) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.block.storage-failed",
                            Map.of("error", ex.getMessage() != null ? ex.getMessage() : "")));
                    return;
                  }

                  if (service != null) {
                    for (RailEdgeOverrideRecord update : updates) {
                      service.putEdgeOverride(update);
                    }
                  }

                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.block.path.success",
                          Map.of(
                              "from",
                              from.value(),
                              "to",
                              to.value(),
                              "edges",
                              String.valueOf(updates.size()))));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("block")
            .literal("path")
            .literal("temp")
            .permission("fetarute.graph.edge")
            .flag(confirmFlag)
            .required("from", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("to", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("ttl", StringParser.stringParser(), ttlSuggestions)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }
                  Instant nowForGraph = Instant.now();
                  RailGraph graph =
                      graphWithEdgeOverrides(
                          world.getUID(), snapshotOpt.get().graph(), nowForGraph);

                  NodeId from = NodeId.of(normalizeNodeIdArg(ctx.get("from")));
                  NodeId to = NodeId.of(normalizeNodeIdArg(ctx.get("to")));
                  if (graph.findNode(from).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", from.value())));
                    return;
                  }
                  if (graph.findNode(to).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", to.value())));
                    return;
                  }

                  Optional<Duration> ttlOpt = parseTtlArg(((String) ctx.get("ttl")).trim());
                  if (ttlOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.block.invalid-ttl",
                            Map.of("raw", String.valueOf(ctx.get("ttl")))));
                    return;
                  }
                  Duration ttl = ttlOpt.get();

                  RailGraphPathFinder pathFinder = new RailGraphPathFinder();
                  RailGraphPathFinder.Options options =
                      new RailGraphPathFinder.Options(
                          RailGraphPathFinder.Options.shortestDistance().costModel(), true);
                  Optional<RailGraphPath> pathOpt =
                      pathFinder.shortestPath(graph, from, to, options);
                  if (pathOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.unreachable",
                            Map.of("from", from.value(), "to", to.value())));
                    return;
                  }

                  RailGraphPath path = pathOpt.get();
                  if (!ctx.flags().isPresent(confirmFlag)) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.block.path.temp.preview",
                            Map.of(
                                "from",
                                from.value(),
                                "to",
                                to.value(),
                                "edges",
                                String.valueOf(AutoBlockSpans.foldPath(graph, path.edges()).size()),
                                "ttl",
                                formatDuration(ttl))));
                    sender.sendMessage(locale.component("command.common.confirm-required"));
                    return;
                  }

                  Optional<StorageProvider> providerOpt = requireStorageProvider(sender, locale);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();
                  RailGraphService service = plugin.getRailGraphService();

                  Instant now = Instant.now();
                  Instant until = now.plus(ttl);
                  List<RailEdgeOverrideRecord> updates = new ArrayList<>();
                  for (RailEdge edge : AutoBlockSpans.foldPath(graph, path.edges())) {
                    if (edge == null) {
                      continue;
                    }
                    EdgeId edgeId = EdgeId.undirected(edge.id().a(), edge.id().b());
                    RailEdgeOverrideRecord current =
                        service != null
                            ? service.getEdgeOverride(world.getUID(), edgeId).orElse(null)
                            : null;
                    RailEdgeOverrideRecord next =
                        new RailEdgeOverrideRecord(
                            world.getUID(),
                            edgeId,
                            current != null
                                ? current.speedLimitBlocksPerSecond()
                                : OptionalDouble.empty(),
                            current != null
                                ? current.tempSpeedLimitBlocksPerSecond()
                                : OptionalDouble.empty(),
                            current != null ? current.tempSpeedLimitUntil() : Optional.empty(),
                            current != null && current.blockedManual(),
                            Optional.of(until),
                            now);
                    updates.add(next);
                  }

                  try {
                    provider
                        .transactionManager()
                        .execute(
                            () -> {
                              for (RailEdgeOverrideRecord update : updates) {
                                provider.railEdgeOverrides().upsert(update);
                              }
                              return null;
                            });
                  } catch (Exception ex) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.block.storage-failed",
                            Map.of("error", ex.getMessage() != null ? ex.getMessage() : "")));
                    return;
                  }

                  if (service != null) {
                    for (RailEdgeOverrideRecord update : updates) {
                      service.putEdgeOverride(update);
                    }
                  }

                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.block.path.temp.success",
                          Map.of(
                              "from",
                              from.value(),
                              "to",
                              to.value(),
                              "edges",
                              String.valueOf(updates.size()),
                              "ttl",
                              formatDuration(ttl))));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("block")
            .literal("list")
            .permission("fetarute.graph.edge")
            .flag(nodeFilterFlag)
            .optional("page", IntegerParser.integerParser())
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<StorageProvider> providerOpt = requireStorageProvider(sender, locale);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();

                  List<RailEdgeOverrideRecord> overrides;
                  try {
                    overrides = provider.railEdgeOverrides().listByWorld(world.getUID());
                  } catch (Exception ex) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.block.storage-failed",
                            Map.of("error", ex.getMessage() != null ? ex.getMessage() : "")));
                    return;
                  }

                  Instant now = Instant.now();
                  RailGraphService service = plugin.getRailGraphService();
                  overrides =
                      cleanupExpiredTtlOverrides(provider, world.getUID(), service, now, overrides);
                  String nodeRaw = ctx.flags().getValue(nodeFilterFlag, null);
                  Optional<NodeId> nodeFilter =
                      nodeRaw == null || nodeRaw.isBlank()
                          ? Optional.empty()
                          : Optional.of(NodeId.of(normalizeNodeIdArg(nodeRaw)));
                  List<RailEdgeOverrideRecord> filtered =
                      EdgeOverrideLister.filter(
                          overrides,
                          now,
                          new EdgeOverrideLister.Query(
                              EdgeOverrideLister.Kind.BLOCK, false, nodeFilter));
                  List<EdgeId> pendingBlocked =
                      pendingRebuildBlockedEdges(service, world.getUID(), nodeFilter);
                  boolean geometryBlocked =
                      service != null
                          && service.trackGeometryBlockedEdges(world.getUID()).stream()
                              .anyMatch(
                                  edge ->
                                      nodeFilter.isEmpty()
                                          || edge.a().equals(nodeFilter.get())
                                          || edge.b().equals(nodeFilter.get()));
                  if (geometryBlocked) {
                    sender.sendMessage(
                        locale
                            .component("command.graph.rebuild.geometry-hint")
                            .clickEvent(ClickEvent.suggestCommand("/fta graph rebuild list ")));
                  }
                  if (filtered.isEmpty()) {
                    if (pendingBlocked.isEmpty() && !geometryBlocked) {
                      sender.sendMessage(locale.component("command.graph.edge.block.list.empty"));
                    } else if (!pendingBlocked.isEmpty()) {
                      sendPendingRebuildBlocks(sender, locale, pendingBlocked);
                    }
                    return;
                  }

                  int page = ctx.optional("page").map(Integer.class::cast).orElse(1);
                  ListPage<RailEdgeOverrideRecord> pageResult = paginate(filtered, page, 10);

                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.block.list.header",
                          Map.of(
                              "world", world.getName(), "count", String.valueOf(filtered.size()))));
                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.block.list.page",
                          Map.of(
                              "page",
                              String.valueOf(pageResult.page()),
                              "pages",
                              String.valueOf(pageResult.totalPages()))));

                  for (RailEdgeOverrideRecord record : pageResult.items()) {
                    EdgeId id = EdgeId.undirected(record.edgeId().a(), record.edgeId().b());
                    Instant until = record.blockedUntil().orElse(null);
                    boolean ttlActive = until != null && now.isBefore(until);
                    boolean manual = record.blockedManual();
                    String modeText;
                    if (manual && until != null) {
                      modeText = locale.text("command.graph.edge.block.list.mode.both");
                    } else if (manual) {
                      modeText = locale.text("command.graph.edge.block.list.mode.manual");
                    } else {
                      modeText = locale.text("command.graph.edge.block.list.mode.ttl");
                    }

                    String statusText = locale.text("command.graph.edge.list.status.active");
                    String untilText = until != null ? until.toString() : "-";
                    String remainingText =
                        ttlActive ? formatDuration(Duration.between(now, until)) : "-";

                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.block.list.entry",
                            Map.of(
                                "a",
                                id.a().value(),
                                "b",
                                id.b().value(),
                                "mode",
                                modeText,
                                "status",
                                statusText,
                                "until",
                                untilText,
                                "remaining",
                                remainingText,
                                "updated_at",
                                record.updatedAt().toString())));
                  }
                  if (!pendingBlocked.isEmpty()) {
                    sendPendingRebuildBlocks(sender, locale, pendingBlocked);
                  }
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("get")
            .permission("fetarute.graph.edge")
            .required("a", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("b", StringParser.quotedStringParser(), nodeIdSuggestions)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }
                  Optional<StorageProvider> providerOpt = requireStorageProvider(sender, locale);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();

                  Instant now = Instant.now();
                  RailGraph graph =
                      graphWithEdgeOverrides(world.getUID(), snapshotOpt.get().graph(), now);

                  NodeId a = NodeId.of(normalizeNodeIdArg(ctx.get("a")));
                  NodeId b = NodeId.of(normalizeNodeIdArg(ctx.get("b")));
                  if (graph.findNode(a).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", a.value())));
                    return;
                  }
                  if (graph.findNode(b).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", b.value())));
                    return;
                  }
                  EdgeId edgeId = EdgeId.undirected(a, b);
                  RailEdge edge = findEdgeOrNull(graph, edgeId);
                  if (edge == null) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.not-adjacent",
                            Map.of("a", a.value(), "b", b.value())));
                    return;
                  }

                  RailGraphService service = plugin.getRailGraphService();
                  RailEdgeOverrideRecord override =
                      service != null
                          ? service.getEdgeOverride(world.getUID(), edgeId).orElse(null)
                          : null;
                  if (override != null) {
                    override =
                        cleanupExpiredTtlOverride(provider, world.getUID(), service, now, override)
                            .orElse(null);
                  }

                  double defaultSpeed = defaultSpeedBlocksPerSecond();
                  double effectiveSpeed =
                      service != null
                          ? service.effectiveSpeedLimitBlocksPerSecond(
                              world.getUID(), edge, now, defaultSpeed)
                          : (edge.baseSpeedLimit() > 0.0 ? edge.baseSpeedLimit() : defaultSpeed);
                  String effectiveSpeedText =
                      RailSpeed.ofBlocksPerSecond(effectiveSpeed).formatWithAllUnits();
                  boolean blocked = graph.isBlocked(edge.id());
                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.get.edge.header",
                          Map.of(
                              "a",
                              a.value(),
                              "b",
                              b.value(),
                              "len_blocks",
                              String.valueOf(edge.lengthBlocks()),
                              "blocked",
                              blocked
                                  ? locale.text("command.common.yes")
                                  : locale.text("command.common.no"),
                              "effective_speed",
                              effectiveSpeedText)));

                  double baseFromEdge = edge.baseSpeedLimit();
                  double base =
                      Double.isFinite(baseFromEdge) && baseFromEdge > 0.0
                          ? baseFromEdge
                          : defaultSpeed;
                  String baseText = RailSpeed.ofBlocksPerSecond(base).formatWithAllUnits();
                  String speedLimitText =
                      override != null && override.speedLimitBlocksPerSecond().isPresent()
                          ? RailSpeed.ofBlocksPerSecond(
                                  override.speedLimitBlocksPerSecond().getAsDouble())
                              .formatWithAllUnits()
                          : "-";
                  String restrictText = "-";
                  String restrictUntilText = "-";
                  String restrictRemainingText = "-";
                  if (override != null && override.isTempSpeedActive(now)) {
                    restrictText =
                        RailSpeed.ofBlocksPerSecond(
                                override.tempSpeedLimitBlocksPerSecond().getAsDouble())
                            .formatWithAllUnits();
                    Instant until = override.tempSpeedLimitUntil().orElse(null);
                    if (until != null) {
                      restrictUntilText = until.toString();
                      restrictRemainingText = formatDuration(Duration.between(now, until));
                    }
                  }
                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.get.edge.speed",
                          Map.of(
                              "base_speed",
                              baseText,
                              "speed_limit",
                              speedLimitText,
                              "restrict_speed",
                              restrictText,
                              "restrict_until",
                              restrictUntilText,
                              "restrict_remaining",
                              restrictRemainingText,
                              "effective_speed",
                              effectiveSpeedText)));

                  String manualText =
                      override != null && override.blockedManual()
                          ? locale.text("command.common.yes")
                          : locale.text("command.common.no");
                  String blockUntilText = "-";
                  String blockRemainingText = "-";
                  if (override != null && override.blockedUntil().isPresent()) {
                    Instant until = override.blockedUntil().get();
                    blockUntilText = until.toString();
                    if (now.isBefore(until)) {
                      blockRemainingText = formatDuration(Duration.between(now, until));
                    }
                  }
                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.get.edge.block",
                          Map.of(
                              "blocked_manual",
                              manualText,
                              "blocked_until",
                              blockUntilText,
                              "blocked_remaining",
                              blockRemainingText)));
                  if (service != null
                      && service.pendingRebuildBlockedEdges(world.getUID()).contains(edgeId)) {
                    sender.sendMessage(
                        locale.component("command.graph.edge.get.edge.pending-rebuild-blocked"));
                  }
                  if (service != null
                      && service.trackGeometryBlockedEdges(world.getUID()).contains(edgeId)) {
                    sender.sendMessage(
                        locale
                            .component("command.graph.rebuild.geometry-hint")
                            .clickEvent(ClickEvent.suggestCommand("/fta graph rebuild list ")));
                  }
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("get")
            .literal("adjacent")
            .permission("fetarute.graph.edge")
            .required("node", StringParser.quotedStringParser(), nodeIdSuggestions)
            .optional("page", IntegerParser.integerParser())
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }
                  Instant now = Instant.now();
                  RailGraph graph =
                      graphWithEdgeOverrides(world.getUID(), snapshotOpt.get().graph(), now);

                  NodeId node = NodeId.of(normalizeNodeIdArg(ctx.get("node")));
                  if (graph.findNode(node).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", node.value())));
                    return;
                  }

                  List<RailEdge> edges = new ArrayList<>();
                  for (RailEdge edge : graph.edgesFrom(node)) {
                    if (edge != null) {
                      edges.add(edge);
                    }
                  }
                  if (edges.isEmpty()) {
                    sender.sendMessage(locale.component("command.graph.edge.get.adjacent.empty"));
                    return;
                  }

                  int page = ctx.optional("page").map(Integer.class::cast).orElse(1);
                  ListPage<RailEdge> pageResult = paginate(edges, page, 10);

                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.get.adjacent.header",
                          Map.of("node", node.value(), "count", String.valueOf(edges.size()))));
                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.get.adjacent.page",
                          Map.of(
                              "page",
                              String.valueOf(pageResult.page()),
                              "pages",
                              String.valueOf(pageResult.totalPages()))));

                  double defaultSpeed = defaultSpeedBlocksPerSecond();
                  RailGraphService service = plugin.getRailGraphService();
                  for (RailEdge edge : pageResult.items()) {
                    NodeId other = node.equals(edge.from()) ? edge.to() : edge.from();
                    EdgeId id = EdgeId.undirected(edge.from(), edge.to());
                    boolean blocked = graph.isBlocked(edge.id());
                    double effectiveSpeed =
                        service != null
                            ? service.effectiveSpeedLimitBlocksPerSecond(
                                world.getUID(), edge, now, defaultSpeed)
                            : (edge.baseSpeedLimit() > 0.0 ? edge.baseSpeedLimit() : defaultSpeed);
                    String speedText =
                        RailSpeed.ofBlocksPerSecond(effectiveSpeed).formatWithAllUnits();

                    String flags = "-";
                    if (service != null) {
                      RailEdgeOverrideRecord o =
                          service.getEdgeOverride(world.getUID(), id).orElse(null);
                      if (o != null) {
                        StringBuilder sb = new StringBuilder();
                        if (o.speedLimitBlocksPerSecond().isPresent()) {
                          sb.append('S');
                        }
                        if (o.isTempSpeedActive(now)) {
                          sb.append('R');
                        }
                        if (o.isBlockedEffective(now)) {
                          sb.append('B');
                        }
                        if (!sb.isEmpty()) {
                          flags = sb.toString();
                        }
                      }
                    }

                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.get.adjacent.entry",
                            Map.of(
                                "a",
                                id.a().value(),
                                "b",
                                id.b().value(),
                                "other",
                                other != null ? other.value() : "-",
                                "len_blocks",
                                String.valueOf(edge.lengthBlocks()),
                                "speed",
                                speedText,
                                "blocked",
                                blocked
                                    ? locale.text("command.common.yes")
                                    : locale.text("command.common.no"),
                                "flags",
                                flags)));
                  }
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("get")
            .literal("path")
            .permission("fetarute.graph.edge")
            .required("from", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("to", StringParser.quotedStringParser(), nodeIdSuggestions)
            .optional("page", IntegerParser.integerParser())
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }
                  Instant now = Instant.now();
                  RailGraph graph =
                      graphWithEdgeOverrides(world.getUID(), snapshotOpt.get().graph(), now);

                  NodeId from = NodeId.of(normalizeNodeIdArg(ctx.get("from")));
                  NodeId to = NodeId.of(normalizeNodeIdArg(ctx.get("to")));
                  if (graph.findNode(from).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", from.value())));
                    return;
                  }
                  if (graph.findNode(to).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", to.value())));
                    return;
                  }

                  RailGraphPathFinder pathFinder = new RailGraphPathFinder();
                  Optional<RailGraphPath> pathOpt =
                      pathFinder.shortestPath(
                          graph, from, to, RailGraphPathFinder.Options.shortestDistance());
                  if (pathOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.unreachable",
                            Map.of("from", from.value(), "to", to.value())));
                    return;
                  }
                  RailGraphPath path = pathOpt.get();

                  int page = ctx.optional("page").map(Integer.class::cast).orElse(1);
                  ListPage<RailEdge> pageResult =
                      paginate(AutoBlockSpans.foldPath(graph, path.edges()), page, 10);

                  double defaultSpeed = defaultSpeedBlocksPerSecond();
                  RailTravelTimeModel timeModel =
                      edgeSpeedTimeModel(world.getUID(), now, defaultSpeed);
                  Optional<Duration> etaOpt =
                      timeModel.pathTravelTime(graph, path.nodes(), path.edges());
                  String etaText = etaOpt.map(this::formatDuration).orElse("-");

                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.get.path.header",
                          Map.of(
                              "from",
                              from.value(),
                              "to",
                              to.value(),
                              "hops",
                              String.valueOf(AutoBlockSpans.foldPath(graph, path.edges()).size()),
                              "distance_blocks",
                              String.valueOf(path.totalLengthBlocks()),
                              "eta",
                              etaText)));
                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.get.path.page",
                          Map.of(
                              "page",
                              String.valueOf(pageResult.page()),
                              "pages",
                              String.valueOf(pageResult.totalPages()))));

                  RailGraphService service = plugin.getRailGraphService();
                  for (int i = 0; i < pageResult.items().size(); i++) {
                    RailEdge edge = pageResult.items().get(i);
                    if (edge == null) {
                      continue;
                    }
                    EdgeId id = EdgeId.undirected(edge.from(), edge.to());
                    boolean blocked = graph.isBlocked(edge.id());
                    double effectiveSpeed =
                        service != null
                            ? service.effectiveSpeedLimitBlocksPerSecond(
                                world.getUID(), edge, now, defaultSpeed)
                            : (edge.baseSpeedLimit() > 0.0 ? edge.baseSpeedLimit() : defaultSpeed);
                    String speedText =
                        RailSpeed.ofBlocksPerSecond(effectiveSpeed).formatWithAllUnits();

                    String flags = "-";
                    if (service != null) {
                      RailEdgeOverrideRecord o =
                          service.getEdgeOverride(world.getUID(), id).orElse(null);
                      if (o != null) {
                        StringBuilder sb = new StringBuilder();
                        if (o.speedLimitBlocksPerSecond().isPresent()) {
                          sb.append('S');
                        }
                        if (o.isTempSpeedActive(now)) {
                          sb.append('R');
                        }
                        if (o.isBlockedEffective(now)) {
                          sb.append('B');
                        }
                        if (!sb.isEmpty()) {
                          flags = sb.toString();
                        }
                      }
                    }

                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.get.path.entry",
                            Map.of(
                                "seq",
                                String.valueOf((pageResult.page() - 1) * 10 + i + 1),
                                "a",
                                id.a().value(),
                                "b",
                                id.b().value(),
                                "len_blocks",
                                String.valueOf(edge.lengthBlocks()),
                                "speed",
                                speedText,
                                "blocked",
                                blocked
                                    ? locale.text("command.common.yes")
                                    : locale.text("command.common.no"),
                                "flags",
                                flags)));
                  }
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("overrides")
            .literal("orphan")
            .literal("list")
            .permission("fetarute.graph.edge")
            .flag(nodeFilterFlag)
            .optional("page", IntegerParser.integerParser())
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }

                  Optional<StorageProvider> providerOpt = requireStorageProvider(sender, locale);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();

                  List<RailEdgeOverrideRecord> overrides;
                  try {
                    overrides = provider.railEdgeOverrides().listByWorld(world.getUID());
                  } catch (Exception ex) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.storage-failed",
                            Map.of("error", ex.getMessage() != null ? ex.getMessage() : "")));
                    return;
                  }

                  Instant now = Instant.now();
                  RailGraphService service = plugin.getRailGraphService();
                  overrides =
                      cleanupExpiredTtlOverrides(provider, world.getUID(), service, now, overrides);
                  String nodeRaw = ctx.flags().getValue(nodeFilterFlag, null);
                  Optional<NodeId> nodeFilter =
                      nodeRaw == null || nodeRaw.isBlank()
                          ? Optional.empty()
                          : Optional.of(NodeId.of(normalizeNodeIdArg(nodeRaw)));

                  List<RailEdgeOverrideRecord> orphans =
                      EdgeOverrideLister.orphanOverrides(overrides, snapshotOpt.get().graph());
                  if (nodeFilter.isPresent()) {
                    orphans =
                        EdgeOverrideLister.filter(
                            orphans,
                            Instant.now(),
                            new EdgeOverrideLister.Query(
                                EdgeOverrideLister.Kind.ANY, true, nodeFilter));
                  }
                  if (orphans.isEmpty()) {
                    sender.sendMessage(
                        locale.component("command.graph.edge.overrides.orphan.empty"));
                    return;
                  }

                  int page = ctx.optional("page").map(Integer.class::cast).orElse(1);
                  ListPage<RailEdgeOverrideRecord> pageResult = paginate(orphans, page, 10);

                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.overrides.orphan.header",
                          Map.of(
                              "world", world.getName(), "count", String.valueOf(orphans.size()))));
                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.overrides.orphan.page",
                          Map.of(
                              "page",
                              String.valueOf(pageResult.page()),
                              "pages",
                              String.valueOf(pageResult.totalPages()))));

                  for (RailEdgeOverrideRecord record : pageResult.items()) {
                    EdgeId id = EdgeId.undirected(record.edgeId().a(), record.edgeId().b());
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.overrides.orphan.entry",
                            Map.of(
                                "a",
                                id.a().value(),
                                "b",
                                id.b().value(),
                                "updated_at",
                                record.updatedAt().toString())));
                  }
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("edge")
            .literal("overrides")
            .literal("orphan")
            .literal("cleanup")
            .permission("fetarute.graph.edge")
            .flag(confirmFlag)
            .flag(nodeFilterFlag)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }

                  Optional<StorageProvider> providerOpt = requireStorageProvider(sender, locale);
                  if (providerOpt.isEmpty()) {
                    return;
                  }
                  StorageProvider provider = providerOpt.get();

                  List<RailEdgeOverrideRecord> overrides;
                  try {
                    overrides = provider.railEdgeOverrides().listByWorld(world.getUID());
                  } catch (Exception ex) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.storage-failed",
                            Map.of("error", ex.getMessage() != null ? ex.getMessage() : "")));
                    return;
                  }

                  Instant now = Instant.now();
                  RailGraphService service = plugin.getRailGraphService();
                  overrides =
                      cleanupExpiredTtlOverrides(provider, world.getUID(), service, now, overrides);
                  String nodeRaw = ctx.flags().getValue(nodeFilterFlag, null);
                  Optional<NodeId> nodeFilter =
                      nodeRaw == null || nodeRaw.isBlank()
                          ? Optional.empty()
                          : Optional.of(NodeId.of(normalizeNodeIdArg(nodeRaw)));

                  List<RailEdgeOverrideRecord> orphans =
                      EdgeOverrideLister.orphanOverrides(overrides, snapshotOpt.get().graph());
                  if (nodeFilter.isPresent()) {
                    orphans =
                        EdgeOverrideLister.filter(
                            orphans,
                            Instant.now(),
                            new EdgeOverrideLister.Query(
                                EdgeOverrideLister.Kind.ANY, true, nodeFilter));
                  }
                  if (orphans.isEmpty()) {
                    sender.sendMessage(
                        locale.component("command.graph.edge.overrides.orphan.empty"));
                    return;
                  }

                  List<RailEdgeOverrideRecord> orphansToDelete = List.copyOf(orphans);
                  if (!ctx.flags().isPresent(confirmFlag)) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.overrides.orphan.cleanup.preview",
                            Map.of(
                                "world",
                                world.getName(),
                                "count",
                                String.valueOf(orphansToDelete.size()))));
                    sender.sendMessage(locale.component("command.common.confirm-required"));
                    return;
                  }

                  UUID worldId = world.getUID();
                  try {
                    provider
                        .transactionManager()
                        .execute(
                            () -> {
                              for (RailEdgeOverrideRecord orphan : orphansToDelete) {
                                provider.railEdgeOverrides().delete(worldId, orphan.edgeId());
                              }
                              return null;
                            });
                  } catch (Exception ex) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.edge.speed.storage-failed",
                            Map.of("error", ex.getMessage() != null ? ex.getMessage() : "")));
                    return;
                  }

                  if (service != null) {
                    for (RailEdgeOverrideRecord orphan : orphansToDelete) {
                      service.deleteEdgeOverride(worldId, orphan.edgeId());
                    }
                  }

                  sender.sendMessage(
                      locale.component(
                          "command.graph.edge.overrides.orphan.cleanup.success",
                          Map.of(
                              "world",
                              world.getName(),
                              "count",
                              String.valueOf(orphansToDelete.size()))));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("query")
            .permission("fetarute.graph.query")
            .required("from", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("to", StringParser.quotedStringParser(), nodeIdSuggestions)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }
                  Instant now = Instant.now();
                  RailGraph graph =
                      graphWithEdgeOverrides(world.getUID(), snapshotOpt.get().graph(), now);

                  NodeId from = NodeId.of(normalizeNodeIdArg(ctx.get("from")));
                  NodeId to = NodeId.of(normalizeNodeIdArg(ctx.get("to")));
                  if (graph.findNode(from).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", from.value())));
                    return;
                  }
                  if (graph.findNode(to).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", to.value())));
                    return;
                  }

                  RailGraphPathFinder pathFinder = new RailGraphPathFinder();
                  Optional<RailGraphPath> pathOpt =
                      pathFinder.shortestPath(
                          graph, from, to, RailGraphPathFinder.Options.shortestDistance());
                  if (pathOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.unreachable",
                            Map.of("from", from.value(), "to", to.value())));
                    return;
                  }
                  RailGraphPath path = pathOpt.get();
                  double defaultSpeed = defaultSpeedBlocksPerSecond();
                  RailTravelTimeModel timeModel =
                      edgeSpeedTimeModel(world.getUID(), now, defaultSpeed);
                  Optional<Duration> etaOpt =
                      timeModel.pathTravelTime(graph, path.nodes(), path.edges());
                  String etaText = etaOpt.map(this::formatDuration).orElse("-");

                  String speedText = RailSpeed.ofBlocksPerSecond(defaultSpeed).formatWithAllUnits();
                  if (etaOpt.isPresent()
                      && path.totalLengthBlocks() > 0
                      && !etaOpt.get().isZero()
                      && etaOpt.get().toMillis() > 0) {
                    double seconds = etaOpt.get().toMillis() / 1000.0;
                    double avgSpeed = path.totalLengthBlocks() / seconds;
                    if (Double.isFinite(avgSpeed) && avgSpeed > 0.0) {
                      speedText = RailSpeed.ofBlocksPerSecond(avgSpeed).formatWithAllUnits();
                    }
                  }

                  sender.sendMessage(
                      locale
                          .component(
                              "command.graph.query.result",
                              Map.of(
                                  "from",
                                  from.value(),
                                  "to",
                                  to.value(),
                                  "hops",
                                  String.valueOf(path.edges().size()),
                                  "distance_blocks",
                                  String.valueOf(path.totalLengthBlocks()),
                                  "speed",
                                  speedText,
                                  "eta",
                                  etaText))
                          .append(Component.space())
                          .append(
                              CommandUx.actions(
                                  CommandUx.runAction(
                                      "[路径]",
                                      "/fta graph path "
                                          + CommandUx.quoteCommandArgument(from.value())
                                          + " "
                                          + CommandUx.quoteCommandArgument(to.value()),
                                      "查看分页最短路"),
                                  CommandUx.runAction(
                                      "[区间详情]",
                                      "/fta graph edge get path "
                                          + CommandUx.quoteCommandArgument(from.value())
                                          + " "
                                          + CommandUx.quoteCommandArgument(to.value()),
                                      "查看路径 edge 详情"))));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("path")
            .permission("fetarute.graph.query")
            .required("from", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("to", StringParser.quotedStringParser(), nodeIdSuggestions)
            .optional("page", IntegerParser.integerParser())
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }
                  Instant nowForGraph = Instant.now();
                  RailGraph graph =
                      graphWithEdgeOverrides(
                          world.getUID(), snapshotOpt.get().graph(), nowForGraph);

                  NodeId from = NodeId.of(normalizeNodeIdArg(ctx.get("from")));
                  NodeId to = NodeId.of(normalizeNodeIdArg(ctx.get("to")));
                  if (graph.findNode(from).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", from.value())));
                    return;
                  }
                  if (graph.findNode(to).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", to.value())));
                    return;
                  }

                  RailGraphPathFinder pathFinder = new RailGraphPathFinder();
                  Optional<RailGraphPath> pathOpt =
                      pathFinder.shortestPath(
                          graph, from, to, RailGraphPathFinder.Options.shortestDistance());
                  if (pathOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.unreachable",
                            Map.of("from", from.value(), "to", to.value())));
                    return;
                  }

                  int page = ctx.optional("page").map(Integer.class::cast).orElse(1);
                  sendPathPage(
                      locale, sender, world.getUID(), nowForGraph, graph, pathOpt.get(), page);
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("component")
            .literal("get")
            .permission("fetarute.graph.build")
            .literal("caution")
            .required("node", StringParser.quotedStringParser(), nodeIdSuggestions)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }

                  NodeId seed = NodeId.of(normalizeNodeIdArg(ctx.get("node")));
                  UUID worldId = world.getUID();
                  RailGraphService service = plugin.getRailGraphService();
                  Optional<String> componentKeyOpt =
                      service != null ? service.componentKey(worldId, seed) : Optional.empty();
                  String componentKey = componentKeyOpt.orElse(seed.value());
                  double defaultBps =
                      plugin.getConfigManager().current().runtimeSettings().cautionSpeedBps();
                  OptionalDouble override =
                      service != null
                          ? service.componentCautionSpeedBlocksPerSecond(worldId, componentKey)
                          : OptionalDouble.empty();
                  double effective = override.orElse(defaultBps);
                  sender.sendMessage(
                      locale.component(
                          "command.graph.component.caution.get",
                          Map.of(
                              "seed",
                              seed.value(),
                              "component_key",
                              componentKey,
                              "default_bps",
                              String.valueOf(defaultBps),
                              "override_bps",
                              override.isPresent() ? String.valueOf(override.getAsDouble()) : "-",
                              "effective_bps",
                              String.valueOf(effective))));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("component")
            .literal("set")
            .permission("fetarute.graph.build")
            .literal("caution")
            .required("node", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("speed", StringParser.stringParser(), speedSuggestions)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  String rawSpeed = ((String) ctx.get("speed")).trim();
                  Optional<RailSpeed> speedOpt = parseSpeedArg(rawSpeed);
                  if (speedOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.component.caution.invalid-speed",
                            Map.of("raw", rawSpeed)));
                    return;
                  }
                  double bps = speedOpt.get().blocksPerSecond();
                  StorageManager storage = plugin.getStorageManager();
                  if (storage == null || !storage.isReady() || storage.provider().isEmpty()) {
                    sender.sendMessage(locale.component("storage-unavailable"));
                    return;
                  }
                  RailGraphService service = plugin.getRailGraphService();
                  NodeId seed = NodeId.of(normalizeNodeIdArg(ctx.get("node")));
                  UUID worldId = world.getUID();
                  Optional<String> componentKeyOpt =
                      service != null ? service.componentKey(worldId, seed) : Optional.empty();
                  String componentKey = componentKeyOpt.orElse(seed.value());
                  Instant now = Instant.now();
                  var record =
                      new org.fetarute
                          .fetaruteTCAddon
                          .dispatcher
                          .graph
                          .persist
                          .RailComponentCautionRecord(worldId, componentKey, bps, now);
                  storage
                      .provider()
                      .ifPresent(
                          provider ->
                              provider
                                  .transactionManager()
                                  .execute(
                                      () -> {
                                        provider.railComponentCautions().upsert(record);
                                        return null;
                                      }));
                  if (service != null) {
                    service.putComponentCaution(record);
                  }
                  sender.sendMessage(
                      locale.component(
                          "command.graph.component.caution.set",
                          Map.of(
                              "component_key",
                              componentKey,
                              "bps",
                              String.valueOf(bps),
                              "speed",
                              speedOpt.get().formatWithAllUnits())));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("component")
            .literal("clear")
            .permission("fetarute.graph.build")
            .literal("caution")
            .required("node", StringParser.quotedStringParser(), nodeIdSuggestions)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  StorageManager storage = plugin.getStorageManager();
                  if (storage == null || !storage.isReady() || storage.provider().isEmpty()) {
                    sender.sendMessage(locale.component("storage-unavailable"));
                    return;
                  }
                  RailGraphService service = plugin.getRailGraphService();
                  NodeId seed = NodeId.of(normalizeNodeIdArg(ctx.get("node")));
                  UUID worldId = world.getUID();
                  Optional<String> componentKeyOpt =
                      service != null ? service.componentKey(worldId, seed) : Optional.empty();
                  String componentKey = componentKeyOpt.orElse(seed.value());
                  storage
                      .provider()
                      .ifPresent(
                          provider ->
                              provider
                                  .transactionManager()
                                  .execute(
                                      () -> {
                                        provider
                                            .railComponentCautions()
                                            .delete(worldId, componentKey);
                                        return null;
                                      }));
                  if (service != null) {
                    service.deleteComponentCaution(worldId, componentKey);
                  }
                  sender.sendMessage(
                      locale.component(
                          "command.graph.component.caution.clear",
                          Map.of("component_key", componentKey)));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("component")
            .literal("list")
            .permission("fetarute.graph.query")
            .required("node", StringParser.quotedStringParser(), nodeIdSuggestions)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }
                  Instant nowForGraph = Instant.now();
                  RailGraph graph =
                      graphWithEdgeOverrides(
                          world.getUID(), snapshotOpt.get().graph(), nowForGraph);

                  NodeId seed = NodeId.of(normalizeNodeIdArg(ctx.get("node")));
                  if (graph.findNode(seed).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", seed.value())));
                    return;
                  }

                  ComponentStats stats = componentStats(graph, seed);
                  RailGraphService service = plugin.getRailGraphService();
                  Optional<String> componentKeyOpt =
                      service != null
                          ? service.componentKey(world.getUID(), seed)
                          : Optional.empty();
                  sender.sendMessage(
                      locale.component(
                          "command.graph.component.result",
                          Map.of(
                              "seed",
                              seed.value(),
                              "component_key",
                              componentKeyOpt.orElse(seed.value()),
                              "nodes",
                              String.valueOf(stats.nodeCount()),
                              "edges",
                              String.valueOf(stats.edgeCount()),
                              "blocked_edges",
                              String.valueOf(stats.blockedEdgeCount()))));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("conflict")
            .literal("list")
            .permission("fetarute.graph.query")
            .flag(nodeFilterFlag)
            .optional("page", IntegerParser.integerParser())
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }
                  Instant nowForGraph = Instant.now();
                  RailGraph graph =
                      graphWithEdgeOverrides(
                          world.getUID(), snapshotOpt.get().graph(), nowForGraph);
                  if (!(graph instanceof RailGraphConflictSupport support)) {
                    sender.sendMessage(locale.component("command.graph.conflict.not-supported"));
                    return;
                  }

                  String nodeRaw = ctx.flags().getValue(nodeFilterFlag, null);
                  Optional<NodeId> nodeFilter =
                      nodeRaw == null || nodeRaw.isBlank()
                          ? Optional.empty()
                          : Optional.of(NodeId.of(normalizeNodeIdArg(nodeRaw)));

                  Map<String, ConflictGroup> groups = new HashMap<>();
                  for (RailEdge edge : graph.edges()) {
                    if (edge == null) {
                      continue;
                    }
                    EdgeId edgeId = EdgeId.undirected(edge.from(), edge.to());
                    if (nodeFilter.isPresent()
                        && !edgeId.a().equals(nodeFilter.get())
                        && !edgeId.b().equals(nodeFilter.get())) {
                      continue;
                    }
                    Optional<String> keyOpt = support.conflictKeyForEdge(edgeId);
                    if (keyOpt.isEmpty()) {
                      continue;
                    }
                    String key = keyOpt.get();
                    ConflictGroup group = groups.computeIfAbsent(key, ConflictGroup::new);
                    group.edges().add(edgeId);
                    group.nodes().add(edgeId.a());
                    group.nodes().add(edgeId.b());
                  }

                  if (groups.isEmpty()) {
                    sender.sendMessage(locale.component("command.graph.conflict.list.empty"));
                    return;
                  }

                  List<ConflictGroup> sorted = new ArrayList<>(groups.values());
                  sorted.sort(Comparator.comparing(ConflictGroup::key));
                  int page = ctx.optional("page").map(Integer.class::cast).orElse(1);
                  ListPage<ConflictGroup> pageResult = paginate(sorted, page, 10);

                  sender.sendMessage(
                      locale.component(
                          "command.graph.conflict.list.header",
                          Map.of(
                              "world", world.getName(), "count", String.valueOf(sorted.size()))));
                  sender.sendMessage(
                      locale.component(
                          "command.graph.conflict.list.page",
                          Map.of(
                              "page",
                              String.valueOf(pageResult.page()),
                              "pages",
                              String.valueOf(pageResult.totalPages()))));

                  for (ConflictGroup group : pageResult.items()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.conflict.list.entry",
                            Map.of(
                                "key",
                                group.key(),
                                "edges",
                                String.valueOf(group.edges().size()),
                                "nodes",
                                String.valueOf(group.nodes().size()))));
                  }
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("conflict")
            .literal("edge")
            .permission("fetarute.graph.query")
            .required("a", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("b", StringParser.quotedStringParser(), nodeIdSuggestions)
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }
                  Instant nowForGraph = Instant.now();
                  RailGraph graph =
                      graphWithEdgeOverrides(
                          world.getUID(), snapshotOpt.get().graph(), nowForGraph);
                  if (!(graph instanceof RailGraphConflictSupport support)) {
                    sender.sendMessage(locale.component("command.graph.conflict.not-supported"));
                    return;
                  }
                  NodeId a = NodeId.of(normalizeNodeIdArg(ctx.get("a")));
                  NodeId b = NodeId.of(normalizeNodeIdArg(ctx.get("b")));
                  if (graph.findNode(a).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", a.value())));
                    return;
                  }
                  if (graph.findNode(b).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", b.value())));
                    return;
                  }
                  EdgeId edgeId = EdgeId.undirected(a, b);
                  if (!graphHasEdge(graph, edgeId)) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.conflict.edge.not-adjacent",
                            Map.of("a", a.value(), "b", b.value())));
                    return;
                  }
                  String key = support.conflictKeyForEdge(edgeId).orElse("-");
                  sender.sendMessage(
                      locale.component(
                          "command.graph.conflict.edge.result",
                          Map.of("a", a.value(), "b", b.value(), "key", key)));
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("conflict")
            .literal("path")
            .permission("fetarute.graph.query")
            .required("from", StringParser.quotedStringParser(), nodeIdSuggestions)
            .required("to", StringParser.quotedStringParser(), nodeIdSuggestions)
            .optional("page", IntegerParser.integerParser())
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }
                  Instant nowForGraph = Instant.now();
                  RailGraph graph =
                      graphWithEdgeOverrides(
                          world.getUID(), snapshotOpt.get().graph(), nowForGraph);
                  if (!(graph instanceof RailGraphConflictSupport support)) {
                    sender.sendMessage(locale.component("command.graph.conflict.not-supported"));
                    return;
                  }
                  NodeId from = NodeId.of(normalizeNodeIdArg(ctx.get("from")));
                  NodeId to = NodeId.of(normalizeNodeIdArg(ctx.get("to")));
                  if (graph.findNode(from).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", from.value())));
                    return;
                  }
                  if (graph.findNode(to).isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.node-not-found", Map.of("node", to.value())));
                    return;
                  }
                  RailGraphPathFinder finder = new RailGraphPathFinder();
                  Optional<RailGraphPath> pathOpt =
                      finder.shortestPath(
                          graph, from, to, RailGraphPathFinder.Options.shortestDistance());
                  if (pathOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.query.unreachable",
                            Map.of("from", from.value(), "to", to.value())));
                    return;
                  }

                  RailGraphPath path = pathOpt.get();
                  Set<String> keys = new HashSet<>();
                  for (RailEdge edge : path.edges()) {
                    support.conflictKeyForEdge(edge.id()).ifPresent(keys::add);
                  }
                  if (keys.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.conflict.path.empty",
                            Map.of("from", from.value(), "to", to.value())));
                    return;
                  }

                  List<String> sorted = new ArrayList<>(keys);
                  sorted.sort(String.CASE_INSENSITIVE_ORDER);
                  int page = ctx.optional("page").map(Integer.class::cast).orElse(1);
                  ListPage<String> pageResult = paginate(sorted, page, 10);

                  sender.sendMessage(
                      locale.component(
                          "command.graph.conflict.path.header",
                          Map.of(
                              "from",
                              from.value(),
                              "to",
                              to.value(),
                              "edges",
                              String.valueOf(path.edges().size()),
                              "conflicts",
                              String.valueOf(sorted.size()))));
                  sender.sendMessage(
                      locale.component(
                          "command.graph.conflict.path.page",
                          Map.of(
                              "page",
                              String.valueOf(pageResult.page()),
                              "pages",
                              String.valueOf(pageResult.totalPages()))));
                  for (String key : pageResult.items()) {
                    sender.sendMessage(
                        locale.component("command.graph.conflict.path.entry", Map.of("key", key)));
                  }
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("conflict")
            .literal("interlocking")
            .literal("list")
            .permission("fetarute.graph.query")
            .optional("page", IntegerParser.integerParser())
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }
                  RailGraph graph =
                      graphWithEdgeOverrides(
                          world.getUID(), snapshotOpt.get().graph(), Instant.now());
                  if (!(graph instanceof RailGraphInterlockingSupport support)
                      || !support.interlockingState().available()) {
                    sender.sendMessage(locale.component("command.graph.conflict.not-supported"));
                    return;
                  }
                  RailInterlockingState state = support.interlockingState();
                  List<InterlockingZoneInfo> zones = new ArrayList<>(state.exactZones().values());
                  zones.sort(Comparator.comparing(InterlockingZoneInfo::zoneKey));
                  if (zones.isEmpty()) {
                    sender.sendMessage(
                        locale.component("command.graph.conflict.interlocking.list.empty"));
                    return;
                  }
                  int page = ctx.optional("page").map(Integer.class::cast).orElse(1);
                  ListPage<InterlockingZoneInfo> pageResult = paginate(zones, page, 10);
                  sender.sendMessage(
                      locale.component(
                          "command.graph.conflict.interlocking.list.header",
                          Map.of("world", world.getName(), "count", String.valueOf(zones.size()))));
                  sender.sendMessage(
                      locale.component(
                          "command.graph.conflict.interlocking.page",
                          Map.of(
                              "page",
                              String.valueOf(pageResult.page()),
                              "pages",
                              String.valueOf(pageResult.totalPages()))));
                  for (InterlockingZoneInfo zone : pageResult.items()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.conflict.interlocking.list.entry",
                            Map.of(
                                "key",
                                zone.zoneKey(),
                                "first_edge",
                                formatEdgeId(zone.firstEdge()),
                                "second_edge",
                                formatEdgeId(zone.secondEdge()),
                                "cells",
                                String.valueOf(zone.overlapCells().size()))));
                  }
                }));

    manager.command(
        manager
            .commandBuilder("fta")
            .literal("graph")
            .literal("conflict")
            .literal("interlocking")
            .literal("get")
            .permission("fetarute.graph.query")
            .required("key", StringParser.quotedStringParser())
            .optional("page", IntegerParser.integerParser())
            .handler(
                ctx -> {
                  CommandSender sender = ctx.sender();
                  World world = resolveWorld(sender);
                  if (world == null) {
                    sender.sendMessage(
                        plugin.getLocaleManager().component("command.graph.no-world"));
                    return;
                  }
                  LocaleManager locale = plugin.getLocaleManager();
                  Optional<RailGraphService.RailGraphSnapshot> snapshotOpt =
                      requireGraphSnapshot(sender, world, locale);
                  if (snapshotOpt.isEmpty()) {
                    return;
                  }
                  RailGraph graph =
                      graphWithEdgeOverrides(
                          world.getUID(), snapshotOpt.get().graph(), Instant.now());
                  if (!(graph instanceof RailGraphInterlockingSupport support)
                      || !support.interlockingState().available()) {
                    sender.sendMessage(locale.component("command.graph.conflict.not-supported"));
                    return;
                  }
                  String key = ctx.get("key");
                  Optional<InterlockingZoneInfo> zoneOpt =
                      support.interlockingState().zoneInfo(key);
                  if (zoneOpt.isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.conflict.interlocking.get.not-found",
                            Map.of("key", key)));
                    return;
                  }
                  InterlockingZoneInfo zone = zoneOpt.get();
                  List<RailFootprintCell> cells = new ArrayList<>(zone.overlapCells());
                  cells.sort(Comparator.naturalOrder());
                  int page = ctx.optional("page").map(Integer.class::cast).orElse(1);
                  ListPage<RailFootprintCell> pageResult = paginate(cells, page, 10);
                  sender.sendMessage(
                      locale.component(
                          "command.graph.conflict.interlocking.get.header",
                          Map.of(
                              "key",
                              zone.zoneKey(),
                              "first_edge",
                              formatEdgeId(zone.firstEdge()),
                              "second_edge",
                              formatEdgeId(zone.secondEdge()),
                              "cells",
                              String.valueOf(cells.size()))));
                  sender.sendMessage(
                      locale.component(
                          "command.graph.conflict.interlocking.page",
                          Map.of(
                              "page",
                              String.valueOf(pageResult.page()),
                              "pages",
                              String.valueOf(pageResult.totalPages()))));
                  for (RailFootprintCell cell : pageResult.items()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.conflict.interlocking.get.cell",
                            Map.of(
                                "x",
                                String.valueOf(cell.x()),
                                "y",
                                String.valueOf(cell.y()),
                                "z",
                                String.valueOf(cell.z()))));
                  }
                }));
  }

  private static String formatEdgeId(EdgeId edgeId) {
    return edgeId.a().value() + " ↔ " + edgeId.b().value();
  }

  private static Component staleInfoMessage(
      LocaleManager locale, RailGraphService.RailGraphStaleState stale) {
    Objects.requireNonNull(locale, "locale");
    Objects.requireNonNull(stale, "stale");
    return locale.component(
        "command.graph.info.stale",
        Map.of(
            "built_at",
            stale.builtAt().toString(),
            "snapshot_sig",
            shortSignature(stale.snapshotSignature()),
            "current_sig",
            shortSignature(stale.currentSignature()),
            "snapshot_nodes",
            String.valueOf(stale.snapshotNodeCount()),
            "snapshot_edges",
            String.valueOf(stale.snapshotEdgeCount()),
            "current_nodes",
            String.valueOf(stale.currentNodeCount())));
  }

  private static String shortSignature(String signature) {
    if (signature == null || signature.isEmpty()) {
      return "";
    }
    if (signature.length() <= 12) {
      return signature;
    }
    return signature.substring(0, 12);
  }

  private GraphBuildCacheKey cacheKey(UUID worldId, CommandSender sender) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(sender, "sender");
    Optional<UUID> ownerId =
        sender instanceof Player player ? Optional.of(player.getUniqueId()) : Optional.empty();
    return new GraphBuildCacheKey(worldId, ownerId);
  }

  /**
   * 输出 {@code /fta graph} 二级帮助。
   *
   * <p>帮助条目为可点击/可悬浮文本：
   *
   * <ul>
   *   <li>按权限过滤：仅展示调用者可用的子命令
   *   <li>按 sender 类型过滤：控制台不展示 player-only 子命令
   * </ul>
   */
  private void sendHelp(CommandSender sender) {
    LocaleManager locale = plugin.getLocaleManager();
    sender.sendMessage(locale.component("command.graph.help.header"));

    if (sender.hasPermission("fetarute.graph.build")) {
      sendHelpEntry(
          sender,
          locale.component("command.graph.help.entry-build"),
          ClickEvent.suggestCommand("/fta graph build "),
          locale.component("command.graph.help.hover-build"));
      sendHelpEntry(
          sender,
          locale.component("command.graph.help.entry-refresh"),
          ClickEvent.suggestCommand("/fta graph refresh"),
          locale.component("command.graph.help.hover-refresh"));
      if (sender instanceof Player) {
        sendHelpEntry(
            sender,
            locale.component("command.graph.help.entry-section"),
            ClickEvent.suggestCommand("/fta graph rebuild section "),
            locale.component("command.graph.help.hover-section"));
        sendHelpEntry(
            sender,
            locale.component("command.graph.help.entry-extend"),
            ClickEvent.suggestCommand("/fta graph extend"),
            locale.component("command.graph.help.hover-extend"));
      }
    }
    if (sender.hasPermission("fetarute.graph.continue")) {
      sendHelpEntry(
          sender,
          locale.component("command.graph.help.entry-continue"),
          ClickEvent.suggestCommand("/fta graph continue "),
          locale.component("command.graph.help.hover-continue"));
    }
    if (sender.hasPermission("fetarute.graph.build")) {
      sendHelpEntry(
          sender,
          locale.component("command.graph.help.entry-activate"),
          ClickEvent.runCommand("/fta graph activate"),
          locale.component("command.graph.help.hover-activate"));
    }
    if (sender.hasPermission("fetarute.graph.status")) {
      sendHelpEntry(
          sender,
          locale.component("command.graph.help.entry-status"),
          ClickEvent.runCommand("/fta graph status"),
          locale.component("command.graph.help.hover-status"));
    }
    if (sender.hasPermission("fetarute.graph.cancel")) {
      sendHelpEntry(
          sender,
          locale.component("command.graph.help.entry-cancel"),
          ClickEvent.runCommand("/fta graph cancel"),
          locale.component("command.graph.help.hover-cancel"));
    }
    if (sender.hasPermission("fetarute.graph.info")) {
      sendHelpEntry(
          sender,
          locale.component("command.graph.help.entry-info"),
          ClickEvent.runCommand("/fta graph info"),
          locale.component("command.graph.help.hover-info"));
    }
    if (sender.hasPermission("fetarute.graph.delete")) {
      sendHelpEntry(
          sender,
          locale.component("command.graph.help.entry-delete"),
          ClickEvent.suggestCommand("/fta graph delete "),
          locale.component("command.graph.help.hover-delete"));
      if (sender instanceof Player) {
        sendHelpEntry(
            sender,
            locale.component("command.graph.help.entry-node-delete"),
            ClickEvent.suggestCommand("/fta graph delete node "),
            locale.component("command.graph.help.hover-node-delete"));
        sendHelpEntry(
            sender,
            locale.component("command.graph.help.entry-delete-here"),
            ClickEvent.suggestCommand("/fta graph delete here"),
            locale.component("command.graph.help.hover-delete-here"));
      }
    }
    if (sender.hasPermission("fetarute.graph.sign") && sender instanceof Player) {
      sendHelpEntry(
          sender,
          locale.component("command.graph.help.entry-sign-set"),
          ClickEvent.suggestCommand("/fta graph sign set "),
          locale.component("command.graph.help.hover-sign-set"));
    }
    if (sender.hasPermission("fetarute.graph.edge")) {
      sendHelpEntry(
          sender,
          locale.component("command.graph.help.entry-edge-speed"),
          ClickEvent.suggestCommand("/fta graph edge speed "),
          locale.component("command.graph.help.hover-edge-speed"));
      sendHelpEntry(
          sender,
          locale.component("command.graph.help.entry-edge-restrict"),
          ClickEvent.suggestCommand("/fta graph edge restrict "),
          locale.component("command.graph.help.hover-edge-restrict"));
      sendHelpEntry(
          sender,
          locale.component("command.graph.help.entry-edge-block"),
          ClickEvent.suggestCommand("/fta graph edge block "),
          locale.component("command.graph.help.hover-edge-block"));
      sendHelpEntry(
          sender,
          locale.component("command.graph.help.entry-edge-overrides"),
          ClickEvent.suggestCommand("/fta graph edge overrides orphan "),
          locale.component("command.graph.help.hover-edge-overrides"));
    }
    if (sender.hasPermission("fetarute.graph.query")) {
      sendHelpEntry(
          sender,
          locale.component("command.graph.help.entry-rebuild"),
          ClickEvent.runCommand("/fta graph rebuild list"),
          locale.component("command.graph.help.hover-rebuild"));
      sendHelpEntry(
          sender,
          locale.component("command.graph.help.entry-query"),
          ClickEvent.suggestCommand("/fta graph query "),
          locale.component("command.graph.help.hover-query"));
      if (sender instanceof Player) {
        sendHelpEntry(
            sender,
            locale.component("command.graph.block-section.entry"),
            ClickEvent.suggestCommand("/fta graph block-section preview "),
            locale.component("command.graph.block-section.select"));
      }
      sendHelpEntry(
          sender,
          locale.component("command.graph.help.entry-path"),
          ClickEvent.suggestCommand("/fta graph path "),
          locale.component("command.graph.help.hover-path"));
      sendHelpEntry(
          sender,
          locale.component("command.graph.help.entry-component"),
          ClickEvent.suggestCommand("/fta graph component list "),
          locale.component("command.graph.help.hover-component"));
      sendHelpEntry(
          sender,
          locale.component("command.graph.help.entry-conflict"),
          ClickEvent.suggestCommand("/fta graph conflict list "),
          locale.component("command.graph.help.hover-conflict"));
    }
    if (sender.hasPermission("fetarute.graph.portal")) {
      sendHelpEntry(
          sender,
          locale.component("command.graph.help.entry-portal"),
          ClickEvent.suggestCommand("/fta graph portal "),
          locale.component("command.graph.help.hover-portal"));
    }

    sender.sendMessage(locale.component("command.graph.help.footer"));
  }

  /** 输出一条可点击/可悬浮的帮助条目。 */
  private void sendHelpEntry(
      CommandSender sender, Component text, ClickEvent clickEvent, Component hoverText) {
    Objects.requireNonNull(sender, "sender");
    Objects.requireNonNull(text, "text");
    Objects.requireNonNull(clickEvent, "clickEvent");
    Objects.requireNonNull(hoverText, "hoverText");
    sender.sendMessage(text.clickEvent(clickEvent).hoverEvent(HoverEvent.showText(hoverText)));
  }

  /**
   * 获取指定世界的调度图内存快照；若不存在则输出缺失/失效提示并返回 empty。
   *
   * <p>用于 query/path/component 等只读诊断命令，避免调用方重复处理 stale/missing 分支。
   */
  private Optional<RailGraphService.RailGraphSnapshot> requireGraphSnapshot(
      CommandSender sender, World world, LocaleManager locale) {
    Objects.requireNonNull(sender, "sender");
    Objects.requireNonNull(world, "world");
    Objects.requireNonNull(locale, "locale");
    RailGraphService service = plugin.getRailGraphService();
    if (service == null) {
      sender.sendMessage(locale.component("command.graph.info.missing"));
      return Optional.empty();
    }
    Optional<RailGraphService.RailGraphSnapshot> snapshotOpt = service.getSnapshot(world);
    if (snapshotOpt.isPresent()) {
      return snapshotOpt;
    }
    service
        .getStaleState(world)
        .ifPresentOrElse(
            stale -> sender.sendMessage(staleInfoMessage(locale, stale)),
            () -> sender.sendMessage(locale.component("command.graph.info.missing")));
    return Optional.empty();
  }

  /** 获取存储后端 provider（不可用则输出提示并返回 empty）。 */
  private Optional<StorageProvider> requireStorageProvider(
      CommandSender sender, LocaleManager locale) {
    Objects.requireNonNull(sender, "sender");
    Objects.requireNonNull(locale, "locale");
    var storageManager = plugin.getStorageManager();
    if (storageManager == null || !storageManager.isReady()) {
      sender.sendMessage(locale.component("error.storage-unavailable"));
      return Optional.empty();
    }
    return storageManager.provider();
  }

  /**
   * NodeId 参数补全：从“当前世界内存快照”枚举节点并做前缀过滤。
   *
   * <p>约束与策略：
   *
   * <ul>
   *   <li>不访问存储后端：仅依赖内存快照，避免 tab 补全阻塞主线程/刷 SQL
   *   <li>候选数量最多 20 条：避免刷屏
   *   <li>快照不存在则仅返回占位符
   * </ul>
   */
  private SuggestionProvider<CommandSender> graphNodeIdSuggestions(String placeholder) {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String prefix = input != null ? input.lastRemainingToken() : "";
          prefix = prefix.trim();
          if (!prefix.isEmpty() && (prefix.charAt(0) == '"' || prefix.charAt(0) == '\'')) {
            prefix = prefix.substring(1);
          }
          if (!prefix.isEmpty()
              && (prefix.charAt(prefix.length() - 1) == '"'
                  || prefix.charAt(prefix.length() - 1) == '\'')) {
            prefix = prefix.substring(0, prefix.length() - 1);
          }
          prefix = prefix.trim().toLowerCase(Locale.ROOT);

          List<String> suggestions = new ArrayList<>();
          if (prefix.isBlank() && placeholder != null && !placeholder.isBlank()) {
            suggestions.add(placeholder);
          }

          World world = resolveWorld(ctx.sender());
          if (world == null) {
            return suggestions;
          }
          RailGraphService service = plugin.getRailGraphService();
          if (service == null) {
            return suggestions;
          }
          Optional<RailGraphService.RailGraphSnapshot> snapshotOpt = service.getSnapshot(world);
          if (snapshotOpt.isEmpty()) {
            return suggestions;
          }

          List<String> nodeIds = new ArrayList<>();
          for (RailNode node : snapshotOpt.get().graph().nodes()) {
            if (node == null || node.id() == null) {
              continue;
            }
            String raw = node.id().value();
            if (raw == null) {
              continue;
            }
            String lower = raw.toLowerCase(Locale.ROOT);
            if (prefix.isBlank() || lower.startsWith(prefix)) {
              nodeIds.add('"' + raw + '"');
            }
          }
          nodeIds.stream().distinct().sorted().limit(20).forEach(suggestions::add);
          return suggestions;
        });
  }

  /** 速度参数补全：输出占位符与常用单位示例（kmh/bps/bpt）。 */
  private static SuggestionProvider<CommandSender> speedSuggestions(String placeholder) {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String prefix = input != null ? input.lastRemainingToken() : "";
          prefix = prefix.trim().toLowerCase(Locale.ROOT);
          List<String> suggestions = new ArrayList<>();
          if (prefix.isBlank()) {
            suggestions.add(placeholder);
          }
          List<String> candidates = List.of("80kmh", "40kmh", "8bps", "0.4bpt");
          for (String candidate : candidates) {
            if (prefix.isBlank() || candidate.startsWith(prefix)) {
              suggestions.add(candidate);
            }
          }
          return suggestions;
        });
  }

  /** TTL 参数补全：输出占位符与常用时长示例（支持 s/m/h/d）。 */
  private static SuggestionProvider<CommandSender> ttlSuggestions(String placeholder) {
    return SuggestionProvider.blockingStrings(
        (ctx, input) -> {
          String prefix = input != null ? input.lastRemainingToken() : "";
          prefix = prefix.trim().toLowerCase(Locale.ROOT);
          List<String> suggestions = new ArrayList<>();
          if (prefix.isBlank()) {
            suggestions.add(placeholder);
          }
          List<String> candidates = List.of("90s", "5m", "15m", "1h");
          for (String candidate : candidates) {
            if (prefix.isBlank() || candidate.startsWith(prefix)) {
              suggestions.add(candidate);
            }
          }
          return suggestions;
        });
  }

  /**
   * 解析速度参数并统一为 blocks/s。
   *
   * <p>支持：{@code 80kmh} / {@code 8bps} / {@code 0.4bpt}；省略单位时默认视为 {@code kmh}。
   */
  private static Optional<RailSpeed> parseSpeedArg(String raw) {
    return RailControlParsers.parseSpeed(raw);
  }

  /** 解析 TTL 参数：支持 {@code 90s}、{@code 1m}、{@code 2h}、{@code 1d}，以及组合形式（如 {@code 1h30m}）。 */
  private static Optional<Duration> parseTtlArg(String raw) {
    return RailControlParsers.parseTtl(raw);
  }

  /** 两节点之间有直连区间，或由自动闭塞点串起来的有名区间（运维按两端有名节点操作）。 */
  private static boolean graphHasEdge(RailGraph graph, EdgeId edgeId) {
    Objects.requireNonNull(graph, "graph");
    Objects.requireNonNull(edgeId, "edgeId");
    for (RailEdge edge : graph.edgesFrom(edgeId.a())) {
      if (edge != null && edge.id() != null && edge.id().equals(edgeId)) {
        return true;
      }
    }
    return AutoBlockSpans.byNamedEdge(graph).containsKey(EdgeId.undirected(edgeId.a(), edgeId.b()));
  }

  private static RailEdge findEdgeOrNull(RailGraph graph, EdgeId edgeId) {
    Objects.requireNonNull(graph, "graph");
    Objects.requireNonNull(edgeId, "edgeId");
    EdgeId normalized = EdgeId.undirected(edgeId.a(), edgeId.b());
    for (RailEdge edge : graph.edgesFrom(normalized.a())) {
      if (edge == null) {
        continue;
      }
      EdgeId id = edge.id();
      EdgeId candidate;
      if (id != null) {
        candidate = EdgeId.undirected(id.a(), id.b());
      } else {
        NodeId from = edge.from();
        NodeId to = edge.to();
        if (from == null || to == null) {
          continue;
        }
        candidate = EdgeId.undirected(from, to);
      }
      if (candidate.equals(normalized)) {
        return edge;
      }
    }
    // 中间串着自动闭塞点时，按两端有名节点合成一条区间给运维看。
    return AutoBlockSpans.spanEdge(graph, normalized).orElse(null);
  }

  /**
   * 读取图查询的默认速度（blocks/s）。
   *
   * <p>用于 {@code /fta graph query/path} 的 ETA 估算：ETA = shortestDistanceBlocks / speed。
   */
  private double defaultSpeedBlocksPerSecond() {
    ConfigManager.GraphSettings defaults = ConfigManager.GraphSettings.defaults();
    ConfigManager configManager = plugin.getConfigManager();
    if (configManager == null) {
      return defaults.defaultSpeedBlocksPerSecond();
    }
    ConfigManager.ConfigView view = configManager.current();
    if (view == null || view.graphSettings() == null) {
      return defaults.defaultSpeedBlocksPerSecond();
    }
    double speed = view.graphSettings().defaultSpeedBlocksPerSecond();
    if (!Double.isFinite(speed) || speed <= 0.0) {
      return defaults.defaultSpeedBlocksPerSecond();
    }
    return speed;
  }

  /**
   * 将 Duration 格式化为简短中文文本。
   *
   * <p>输出示例：{@code 59秒}、{@code 2分10秒}、{@code 1小时5分}。
   */
  private String formatDuration(Duration duration) {
    if (duration == null || duration.isNegative()) {
      return "-";
    }
    long seconds = duration.toSeconds();
    if (seconds < 60) {
      return seconds + "秒";
    }
    long minutes = seconds / 60;
    long remainSeconds = seconds % 60;
    if (minutes < 60) {
      return remainSeconds == 0 ? minutes + "分" : minutes + "分" + remainSeconds + "秒";
    }
    long hours = minutes / 60;
    long remainMinutes = minutes % 60;
    return remainMinutes == 0 ? hours + "小时" : hours + "小时" + remainMinutes + "分";
  }

  private Optional<RailEdgeOverrideRecord> cleanupExpiredTtlOverride(
      StorageProvider provider,
      UUID worldId,
      RailGraphService service,
      Instant now,
      RailEdgeOverrideRecord record) {
    Objects.requireNonNull(provider, "provider");
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(now, "now");
    Objects.requireNonNull(record, "record");

    if (!worldId.equals(record.worldId())) {
      return Optional.of(record);
    }

    boolean changed = false;
    OptionalDouble speedLimit = record.speedLimitBlocksPerSecond();
    OptionalDouble tempSpeed = record.tempSpeedLimitBlocksPerSecond();
    Optional<Instant> tempUntil = record.tempSpeedLimitUntil();
    boolean blockedManual = record.blockedManual();
    Optional<Instant> blockedUntil = record.blockedUntil();

    if (tempUntil.isPresent() && !now.isBefore(tempUntil.get())) {
      tempSpeed = OptionalDouble.empty();
      tempUntil = Optional.empty();
      changed = true;
    }

    if (blockedUntil.isPresent() && !now.isBefore(blockedUntil.get())) {
      blockedUntil = Optional.empty();
      changed = true;
    }

    if (!changed) {
      return Optional.of(record);
    }

    RailEdgeOverrideRecord updated =
        new RailEdgeOverrideRecord(
            worldId,
            record.edgeId(),
            speedLimit,
            tempSpeed,
            tempUntil,
            blockedManual,
            blockedUntil,
            record.updatedAt());
    try {
      provider
          .transactionManager()
          .execute(
              () -> {
                if (updated.isEmpty()) {
                  provider.railEdgeOverrides().delete(worldId, record.edgeId());
                } else {
                  provider.railEdgeOverrides().upsert(updated);
                }
                return null;
              });
    } catch (Exception ex) {
      return Optional.of(record);
    }

    if (service != null) {
      if (updated.isEmpty()) {
        service.deleteEdgeOverride(worldId, record.edgeId());
      } else {
        service.putEdgeOverride(updated);
      }
    }
    return updated.isEmpty() ? Optional.empty() : Optional.of(updated);
  }

  /**
   * 清理已过期的 TTL 运维覆盖，避免 rail_edge_overrides 由于临时限速/临时封锁堆积。
   *
   * <p>策略：仅在命令查询/list/get 场景做“被动清理”，不会在运行时循环中触发写库。
   */
  private List<RailEdgeOverrideRecord> cleanupExpiredTtlOverrides(
      StorageProvider provider,
      UUID worldId,
      RailGraphService service,
      Instant now,
      List<RailEdgeOverrideRecord> overrides) {
    Objects.requireNonNull(provider, "provider");
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(now, "now");
    Objects.requireNonNull(overrides, "overrides");

    List<RailEdgeOverrideRecord> upserts = new ArrayList<>();
    List<EdgeId> deletes = new ArrayList<>();
    List<RailEdgeOverrideRecord> normalized = new ArrayList<>(overrides.size());

    for (RailEdgeOverrideRecord record : overrides) {
      if (record == null || record.edgeId() == null || record.worldId() == null) {
        continue;
      }
      if (!worldId.equals(record.worldId())) {
        normalized.add(record);
        continue;
      }

      boolean changed = false;
      OptionalDouble speedLimit = record.speedLimitBlocksPerSecond();
      OptionalDouble tempSpeed = record.tempSpeedLimitBlocksPerSecond();
      Optional<Instant> tempUntil = record.tempSpeedLimitUntil();
      boolean blockedManual = record.blockedManual();
      Optional<Instant> blockedUntil = record.blockedUntil();

      if (tempUntil.isPresent() && !now.isBefore(tempUntil.get())) {
        if (tempSpeed.isPresent() || tempUntil.isPresent()) {
          tempSpeed = OptionalDouble.empty();
          tempUntil = Optional.empty();
          changed = true;
        }
      }

      if (blockedUntil.isPresent() && !now.isBefore(blockedUntil.get())) {
        blockedUntil = Optional.empty();
        changed = true;
      }

      RailEdgeOverrideRecord effective = record;
      if (changed) {
        effective =
            new RailEdgeOverrideRecord(
                worldId,
                record.edgeId(),
                speedLimit,
                tempSpeed,
                tempUntil,
                blockedManual,
                blockedUntil,
                record.updatedAt());
        if (effective.isEmpty()) {
          deletes.add(record.edgeId());
        } else {
          upserts.add(effective);
        }
      }

      if (!effective.isEmpty()) {
        normalized.add(effective);
      }
    }

    if (upserts.isEmpty() && deletes.isEmpty()) {
      return overrides;
    }

    List<RailEdgeOverrideRecord> upsertsCopy = List.copyOf(upserts);
    List<EdgeId> deletesCopy = List.copyOf(deletes);
    try {
      provider
          .transactionManager()
          .execute(
              () -> {
                for (RailEdgeOverrideRecord upsert : upsertsCopy) {
                  provider.railEdgeOverrides().upsert(upsert);
                }
                for (EdgeId delete : deletesCopy) {
                  provider.railEdgeOverrides().delete(worldId, delete);
                }
                return null;
              });
    } catch (Exception ex) {
      // 清理失败不影响读操作；仅避免堆积的 best-effort。
      return overrides;
    }

    if (service != null) {
      for (RailEdgeOverrideRecord upsert : upsertsCopy) {
        service.putEdgeOverride(upsert);
      }
      for (EdgeId delete : deletesCopy) {
        service.deleteEdgeOverride(worldId, delete);
      }
    }
    return normalized;
  }

  /** 简单分页结果。 */
  private record ListPage<T>(int page, int totalPages, List<T> items) {}

  private static final class ConflictGroup {
    private final String key;
    private final java.util.Set<EdgeId> edges = new java.util.HashSet<>();
    private final java.util.Set<NodeId> nodes = new java.util.HashSet<>();

    private ConflictGroup(String key) {
      this.key = key == null ? "" : key;
    }

    public String key() {
      return key;
    }

    public java.util.Set<EdgeId> edges() {
      return edges;
    }

    public java.util.Set<NodeId> nodes() {
      return nodes;
    }
  }

  private static <T> ListPage<T> paginate(List<T> items, int page, int pageSize) {
    Objects.requireNonNull(items, "items");
    int effectivePageSize = Math.max(1, pageSize);
    int totalEntries = items.size();
    int totalPages = Math.max(1, (totalEntries + effectivePageSize - 1) / effectivePageSize);
    int effectivePage = Math.max(1, Math.min(page, totalPages));
    int startIndex = (effectivePage - 1) * effectivePageSize;
    int endIndex = Math.min(totalEntries, startIndex + effectivePageSize);
    return new ListPage<>(effectivePage, totalPages, items.subList(startIndex, endIndex));
  }

  /**
   * 分页输出最短路径，并为玩家提供“点击传送”与“点击翻页”交互。
   *
   * <p>注意：路径中节点坐标来自图快照记录的 sign 坐标，不保证在轨道上；仅用于诊断定位。
   */
  private void sendPathPage(
      LocaleManager locale,
      CommandSender sender,
      UUID worldId,
      Instant now,
      RailGraph graph,
      RailGraphPath path,
      int page) {
    Objects.requireNonNull(locale, "locale");
    Objects.requireNonNull(sender, "sender");
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(now, "now");
    Objects.requireNonNull(graph, "graph");
    Objects.requireNonNull(path, "path");

    int pageSize = 10;
    int totalEntries = path.nodes().size();
    int totalPages = Math.max(1, (totalEntries + pageSize - 1) / pageSize);
    int effectivePage = Math.max(1, Math.min(page, totalPages));
    int startIndex = (effectivePage - 1) * pageSize;
    int endIndex = Math.min(totalEntries, startIndex + pageSize);

    double defaultSpeed = defaultSpeedBlocksPerSecond();
    RailTravelTimeModel timeModel = edgeSpeedTimeModel(worldId, now, defaultSpeed);
    Optional<Duration> etaOpt = timeModel.pathTravelTime(graph, path.nodes(), path.edges());
    String etaText = etaOpt.map(this::formatDuration).orElse("-");

    sender.sendMessage(
        locale.component(
            "command.graph.path.header",
            Map.of(
                "from",
                path.from().value(),
                "to",
                path.to().value(),
                "hops",
                String.valueOf(path.edges().size()),
                "distance_blocks",
                String.valueOf(path.totalLengthBlocks()),
                "eta",
                etaText)));
    sender.sendMessage(
        locale.component(
            "command.graph.path.page",
            Map.of("page", String.valueOf(effectivePage), "pages", String.valueOf(totalPages))));

    for (int i = startIndex; i < endIndex; i++) {
      NodeId nodeId = path.nodes().get(i);
      String idText = nodeId != null ? nodeId.value() : "-";

      String locationText = "-";
      net.kyori.adventure.text.Component locationComponent =
          net.kyori.adventure.text.Component.text(locationText);
      Optional<RailNode> nodeOpt = nodeId != null ? graph.findNode(nodeId) : Optional.empty();
      if (nodeOpt.isPresent()) {
        Vector pos = nodeOpt.get().worldPosition();
        if (pos != null) {
          int x = pos.getBlockX();
          int y = pos.getBlockY();
          int z = pos.getBlockZ();
          locationText = x + " " + y + " " + z;
          locationComponent = net.kyori.adventure.text.Component.text(locationText);
          if (sender instanceof Player) {
            String tp = "/tp " + x + " " + y + " " + z;
            locationComponent =
                locationComponent
                    .clickEvent(net.kyori.adventure.text.event.ClickEvent.runCommand(tp))
                    .hoverEvent(
                        net.kyori.adventure.text.event.HoverEvent.showText(
                            net.kyori.adventure.text.Component.text(tp)));
          }
        }
      }

      sender.sendMessage(
          locale.component(
              "command.graph.path.entry",
              net.kyori.adventure.text.minimessage.tag.resolver.TagResolver.builder()
                  .resolver(
                      net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed(
                          "seq", String.valueOf(i + 1)))
                  .resolver(
                      net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed(
                          "id", idText))
                  .resolver(
                      net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.component(
                          "location", locationComponent))
                  .build()));
    }

    sender.sendMessage(buildPathNav(locale, path, effectivePage, totalPages));
  }

  /** 构建 {@code /fta graph path} 的分页导航（上一页/下一页）。 */
  private Component buildPathNav(
      LocaleManager locale, RailGraphPath path, int page, int totalPages) {
    net.kyori.adventure.text.Component pageText =
        net.kyori.adventure.text.Component.text("")
            .append(locale.component("command.graph.path.nav.hint"));

    net.kyori.adventure.text.Component prev =
        page > 1
            ? locale
                .component("command.graph.path.nav.prev")
                .clickEvent(
                    net.kyori.adventure.text.event.ClickEvent.runCommand(
                        "/fta graph path "
                            + path.from().value()
                            + " "
                            + path.to().value()
                            + " "
                            + (page - 1)))
            : locale.component("command.graph.path.nav.prev-disabled");
    net.kyori.adventure.text.Component next =
        page < totalPages
            ? locale
                .component("command.graph.path.nav.next")
                .clickEvent(
                    net.kyori.adventure.text.event.ClickEvent.runCommand(
                        "/fta graph path "
                            + path.from().value()
                            + " "
                            + path.to().value()
                            + " "
                            + (page + 1)))
            : locale.component("command.graph.path.nav.next-disabled");

    return net.kyori.adventure.text.Component.empty()
        .append(prev)
        .append(net.kyori.adventure.text.Component.space())
        .append(next)
        .append(net.kyori.adventure.text.Component.space())
        .append(pageText);
  }

  /**
   * 以“按边限速优先、否则默认速度”的规则构建 ETA 模型。
   *
   * <p>速度来源：edge.baseSpeedLimit（未来可由建图阶段填充）→ rail_edge_overrides.speed_limit_bps →
   * rail_edge_overrides.temp_speed_limit_bps（若 TTL 仍有效）→ graph.default-speed-blocks-per-second。
   */
  private RailTravelTimeModel edgeSpeedTimeModel(
      UUID worldId, Instant now, double defaultSpeedBlocksPerSecond) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(now, "now");
    if (!Double.isFinite(defaultSpeedBlocksPerSecond) || defaultSpeedBlocksPerSecond <= 0.0) {
      throw new IllegalArgumentException("defaultSpeedBlocksPerSecond 必须为正数");
    }

    RailGraphService service = plugin.getRailGraphService();
    return (graph, edge, from, to) -> {
      if (edge == null) {
        return Optional.empty();
      }
      int lengthBlocks = edge.lengthBlocks();
      if (lengthBlocks <= 0) {
        return Optional.empty();
      }

      double speedBlocksPerSecond;
      if (service != null) {
        speedBlocksPerSecond =
            service.effectiveSpeedLimitBlocksPerSecond(
                worldId, edge, now, defaultSpeedBlocksPerSecond);
      } else {
        double baseFromEdge = edge.baseSpeedLimit();
        speedBlocksPerSecond =
            Double.isFinite(baseFromEdge) && baseFromEdge > 0.0
                ? baseFromEdge
                : defaultSpeedBlocksPerSecond;
      }
      if (!Double.isFinite(speedBlocksPerSecond) || speedBlocksPerSecond <= 0.0) {
        return Optional.empty();
      }

      double seconds = lengthBlocks / speedBlocksPerSecond;
      if (!Double.isFinite(seconds) || seconds < 0.0) {
        return Optional.empty();
      }
      long millis = (long) Math.round(seconds * 1000.0);
      if (millis < 0) {
        return Optional.empty();
      }
      return Optional.of(Duration.ofMillis(millis));
    };
  }

  /**
   * 待重建而封锁的区间（运维视角，见 {@link RailGraphService#pendingRebuildBlockedOperatorEdges}），按端点排序。
   *
   * @param nodeFilter 只列一端是该节点的区间
   */
  private static List<EdgeId> pendingRebuildBlockedEdges(
      RailGraphService service, UUID worldId, Optional<NodeId> nodeFilter) {
    if (service == null) {
      return List.of();
    }
    return service.pendingRebuildBlockedOperatorEdges(worldId).stream()
        .filter(
            id -> nodeFilter.map(node -> id.a().equals(node) || id.b().equals(node)).orElse(true))
        .sorted(
            Comparator.comparing((EdgeId id) -> id.a().value()).thenComparing(id -> id.b().value()))
        .toList();
  }

  private static void sendPendingRebuildBlocks(
      CommandSender sender, LocaleManager locale, List<EdgeId> edges) {
    sender.sendMessage(
        locale.component(
            "command.graph.edge.block.list.pending-rebuild-header",
            Map.of("count", String.valueOf(edges.size()))));
    int listed = Math.min(edges.size(), PENDING_REBUILD_LISTED_EDGES);
    for (EdgeId id : edges.subList(0, listed)) {
      sender.sendMessage(
          locale.component(
              "command.graph.edge.block.list.pending-rebuild-entry",
              Map.of("a", id.a().value(), "b", id.b().value())));
    }
    if (edges.size() > listed) {
      sender.sendMessage(
          locale.component(
              "command.graph.edge.block.list.pending-rebuild-more",
              Map.of("count", String.valueOf(edges.size() - listed))));
    }
  }

  private RailGraph graphWithEdgeOverrides(UUID worldId, RailGraph graph, Instant now) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(graph, "graph");
    Objects.requireNonNull(now, "now");

    RailGraphService service = plugin.getRailGraphService();
    if (service == null) {
      return graph;
    }
    Map<EdgeId, RailEdgeOverrideRecord> overrides = service.edgeOverrides(worldId);
    if (overrides.isEmpty()) {
      return graph;
    }
    return new EdgeOverrideRailGraph(graph, overrides, now);
  }

  /**
   * 计算以 seed 为起点的连通分量统计信息。
   *
   * <p>实现为基于图邻接表的 BFS：
   *
   * <ul>
   *   <li>nodeCount：分量内节点数
   *   <li>edgeCount：分量内边数（按 EdgeId 去重）
   *   <li>blockedEdgeCount：其中被标记为 blocked 的边数
   * </ul>
   */
  private static ComponentStats componentStats(RailGraph graph, NodeId seed) {
    Objects.requireNonNull(graph, "graph");
    Objects.requireNonNull(seed, "seed");

    Set<NodeId> visited = new HashSet<>();
    ArrayDeque<NodeId> queue = new ArrayDeque<>();
    visited.add(seed);
    queue.add(seed);

    Set<EdgeId> edges = new HashSet<>();
    while (!queue.isEmpty()) {
      NodeId current = queue.poll();
      for (RailEdge edge : graph.edgesFrom(current)) {
        if (edge == null) {
          continue;
        }
        edges.add(edge.id());
        NodeId neighbor = current.equals(edge.from()) ? edge.to() : edge.from();
        if (neighbor != null && visited.add(neighbor)) {
          queue.add(neighbor);
        }
      }
    }

    int blockedEdges = 0;
    for (EdgeId edgeId : edges) {
      if (edgeId != null && graph.isBlocked(edgeId)) {
        blockedEdges++;
      }
    }
    return new ComponentStats(visited.size(), edges.size(), blockedEdges);
  }

  /** 连通分量统计结果（nodes/edges/blockedEdges）。 */
  private record ComponentStats(int nodeCount, int edgeCount, int blockedEdgeCount) {}

  /**
   * 写入节点牌子内容：统一填充 {@link NodeSignLines#HEADER} 头 + action + nodeId。
   *
   * <p>校验规则：
   *
   * <ul>
   *   <li>{@code waypoint}：只接受区间点/咽喉（5 段 interval 或 5 段 S/D throat）
   *   <li>{@code autostation}：只接受站点本体（4 段 S）
   *   <li>{@code depot}：只接受车库本体（4 段 D）
   * </ul>
   *
   * <p>写入经 {@link RealSignWriter} 走和手写牌子同一套建牌流程；建牌被拒（例如节点 ID 已被别处占用）时牌子不动。
   *
   * @param actionName SignAction 名称（写入牌子第 2 行）
   * @param nodeType 注册用的节点类型（用于复用解析器）
   */
  private void handleSignSet(
      Player player,
      LocaleManager locale,
      String actionName,
      NodeType nodeType,
      String rawId,
      String invalidLocaleKey,
      String successLocaleKey) {
    Objects.requireNonNull(player, "player");
    Objects.requireNonNull(locale, "locale");
    Objects.requireNonNull(actionName, "actionName");
    Objects.requireNonNull(nodeType, "nodeType");
    Objects.requireNonNull(invalidLocaleKey, "invalidLocaleKey");
    Objects.requireNonNull(successLocaleKey, "successLocaleKey");

    String normalizedId = normalizeNodeIdArg(rawId);
    Optional<SignNodeDefinition> defOpt =
        SignTextParser.parseWaypointLike(normalizedId, nodeType)
            .filter(
                definition ->
                    definition
                        .waypointMetadata()
                        .map(
                            metadata -> {
                              WaypointKind kind = metadata.kind();
                              if (kind == null) {
                                return false;
                              }
                              if (nodeType == NodeType.WAYPOINT) {
                                return kind == WaypointKind.INTERVAL
                                    || kind == WaypointKind.STATION_THROAT
                                    || kind == WaypointKind.DEPOT_THROAT;
                              }
                              if (nodeType == NodeType.STATION) {
                                return kind == WaypointKind.STATION;
                              }
                              if (nodeType == NodeType.DEPOT) {
                                return kind == WaypointKind.DEPOT;
                              }
                              return false;
                            })
                        .orElse(false));
    if (defOpt.isEmpty()) {
      player.sendMessage(locale.component(invalidLocaleKey, Map.of("id", normalizedId)));
      return;
    }

    org.bukkit.block.Block target = player.getTargetBlockExact(5);
    if (target == null) {
      player.sendMessage(locale.component("command.graph.sign.no-target"));
      return;
    }
    SignNodeRegistry registry = plugin.getSignNodeRegistry();
    // TrainCarts 建牌时先撤掉这块牌子原有内容的登记、再查重名：重名被拒时牌子没动，原登记却没了。重名先在这里拦下，不发改牌事件。
    Optional<SignNodeRegistry.SignNodeInfo> duplicate =
        registry.findByNodeId(defOpt.get().nodeId(), target);
    if (duplicate.isPresent()) {
      player.sendMessage(
          locale.component(
              "command.graph.sign.duplicate",
              Map.of("id", normalizedId, "location", duplicate.get().locationText())));
      return;
    }
    // 和玩家手写牌子走同一套建牌流程：查重名、写注册表与存储、开门方向提醒都在节点牌子的建牌逻辑里
    RealSignWriter.Outcome outcome =
        RealSignWriter.write(
            target,
            player,
            new String[] {NodeSignLines.HEADER, actionName, defOpt.get().nodeId().value(), ""},
            plugin.getServer().getPluginManager());
    if (outcome == RealSignWriter.Outcome.NOT_A_SIGN) {
      player.sendMessage(locale.component("command.graph.sign.not-a-sign"));
      return;
    }
    if (outcome == RealSignWriter.Outcome.REJECTED) {
      player.sendMessage(locale.component("command.graph.sign.rejected"));
      return;
    }
    // 注册表一块方块只记一条：这块牌子已登记了别的节点（背面或旧记录）时，建牌不会换掉它，新节点没进注册表
    Optional<SignNodeDefinition> registered = registry.get(target);
    if (registered.isEmpty() || !registered.get().nodeId().equals(defOpt.get().nodeId())) {
      player.sendMessage(
          locale.component(
              "command.graph.sign.not-registered",
              Map.of(
                  "id",
                  normalizedId,
                  "registered",
                  registered.map(definition -> definition.nodeId().value()).orElse("-"))));
      return;
    }

    player.sendMessage(locale.component(successLocaleKey, Map.of("id", normalizedId)));
  }

  /**
   * 规范化 NodeId 命令参数：去掉首尾空白，并容忍一对包裹引号。
   *
   * <p>原因：玩家侧命令输入有时会尝试用引号包裹含 {@code :} 的节点 ID；这里在不改变实际 NodeId 语义的前提下做一次兼容处理。
   */
  private static String normalizeNodeIdArg(String raw) {
    if (raw == null) {
      return "";
    }
    String trimmed = raw.trim();
    if (trimmed.length() >= 2) {
      char first = trimmed.charAt(0);
      char last = trimmed.charAt(trimmed.length() - 1);
      if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
        return trimmed.substring(1, trimmed.length() - 1).trim();
      }
    }
    return trimmed;
  }

  /** 探索、预览及确认共用同一批版本凭据。这里不读节点、交路或边表。 */
  LocalGraphPreview.Inputs localInputs(World world) {
    UUID id = world.getUID();
    var service = plugin.getRailGraphService();
    var snapshot =
        service.getSnapshot(world).orElseThrow(() -> new IllegalStateException("没有生效的调度图"));
    if (pendingSaveTickets.containsKey(id)
        || continuations.keySet().stream().anyMatch(key -> key.worldId().equals(id))) {
      throw new IllegalStateException("请先处理本世界的续跑或候选图");
    }
    try {
      if (pendingGraphs.summary(id).isPresent()) {
        throw new IllegalStateException("请先处理本世界的待激活图");
      }
    } catch (java.io.IOException ex) {
      throw new IllegalStateException("无法核对待激活图", ex);
    }
    var cache =
        plugin.getRouteDefinitionCache().orElseThrow(() -> new IllegalStateException("交路缓存未就绪"));
    return new LocalGraphPreview.Inputs(
        id,
        snapshot.graph(),
        snapshot.builtAt(),
        service.captureTrackSource(id),
        service.snapshotVersion(),
        cache,
        cache.revision());
  }

  /** 单删直接生成候选，区间重建复用 HERE 的区块票、逐 tick 探索与取消机制。 */
  void startLocalEdit(
      Player player, NodeId from, Optional<NodeId> to, boolean tcc, int budget, int maxChunks) {
    var locale = plugin.getLocaleManager();
    World world = player.getWorld();
    UUID id = world.getUID();
    if (jobs.containsKey(id)) {
      player.sendMessage(locale.component("command.graph.build.running"));
      return;
    }
    localPreviews.remove(player.getUniqueId());
    try {
      var inputs = localInputs(world);
      var provider = graphProvider();
      if (to.isEmpty()) {
        var task = new SwitchTask();
        jobs.put(id, task);
        planLocalEdit(
            player,
            world,
            task,
            inputs,
            () -> LocalGraphPreview.Baseline.read(inputs, provider),
            () -> RailGraphLocalEdit.delete(inputs.graph(), from));
        return;
      }
      if (budget <= 0 || maxChunks <= 0) {
        player.sendMessage(locale.component("command.graph.build.invalid-budget"));
        return;
      }
      NodeId end = to.orElseThrow();
      var settings = plugin.getConfigManager().current().graphSettings();
      var seeds = resolveSeedRails(player, tcc, settings.signAnchorSearchRadius(), locale);
      if (seeds.isEmpty()) {
        return;
      }
      var task = new SwitchTask();
      jobs.put(id, task);
      new GraphSwitch<LocalGraphPreview.Inputs, LocalGraphPreview.Baseline>(
          world, task, player, locale, "读取局部建图基线") {
        @Override
        LocalGraphPreview.Inputs capture() {
          return inputs.equals(localInputs(world)) ? inputs : null;
        }

        @Override
        LocalGraphPreview.Baseline compute(LocalGraphPreview.Inputs current) {
          RailGraphLocalEdit.sectionOwner(current.graph(), from, end);
          return LocalGraphPreview.Baseline.read(current, provider);
        }

        @Override
        void apply(LocalGraphPreview.Baseline baseline) {
          if (!player.isOnline()
              || !world.getUID().equals(player.getWorld().getUID())
              || !inputs.equals(localInputs(world))) {
            unavailable();
            return;
          }
          var job =
              new RailGraphBuildJob(
                  plugin,
                  world,
                  BuildMode.HERE,
                  seeds,
                  budget,
                  new ChunkLoadOptions(true, maxChunks, CONCURRENT_CHUNK_LOADS),
                  settings.signAnchorSearchRadius(),
                  settings.switcherAnchorSearchRadius(),
                  settings.autoBlock(),
                  Set.of(from, end),
                  (paused, outcome) ->
                      planLocalEdit(
                          player,
                          world,
                          jobs.get(id),
                          inputs,
                          () -> baseline,
                          () ->
                              RailGraphLocalEdit.rebuild(inputs.graph(), from, end, outcome.get())),
                  exploreFailed(player, id, locale),
                  plugin.getLoggerManager()::debug);
          jobs.put(id, job);
          try {
            job.start();
          } catch (RuntimeException ex) {
            jobs.remove(id, job);
            throw ex;
          }
          player.sendMessage(locale.component("command.graph.build.started"));
        }

        @Override
        void unavailable() {
          player.sendMessage(locale.component("command.graph.local.retry"));
        }
      }.start();
    } catch (RuntimeException ex) {
      jobs.remove(id);
      player.sendMessage(failureMessage(locale, ex));
    }
  }

  /** 计算与预建交给后台。图在此期间变动时一律废弃本轮，不对新图重放旧操作。 */
  private void planLocalEdit(
      Player player,
      World world,
      RailGraphBuildTask task,
      LocalGraphPreview.Inputs inputs,
      java.util.function.Supplier<LocalGraphPreview.Baseline> baseline,
      java.util.function.Supplier<RailGraphLocalEdit> edit) {
    var locale = plugin.getLocaleManager();
    var service = plugin.getRailGraphService();
    new GraphSwitch<SignNodeRegistry, LocalGraphPreview>(world, task, player, locale, "局部维护预览") {
      @Override
      SignNodeRegistry capture() {
        return inputs.equals(localInputs(world)) ? plugin.getSignNodeRegistry() : null;
      }

      @Override
      LocalGraphPreview compute(SignNodeRegistry registry) {
        var preview = LocalGraphPreview.create(baseline.get(), edit.get(), service);
        preview.verifyRegistry(registry);
        return preview;
      }

      @Override
      void apply(LocalGraphPreview preview) {
        if (!player.isOnline() || !player.getWorld().getUID().equals(world.getUID())) {
          return;
        }
        preview.verify(preview.token().toString(), localInputs(world), Instant.now());
        showLocalPreview(player, preview);
      }

      @Override
      void unavailable() {
        player.sendMessage(locale.component("command.graph.local.retry"));
      }
    }.start();
  }

  /** 明示删除的节点和区间。点击只填入命令，玩家可检查后再发送。 */
  void showLocalPreview(Player player, LocalGraphPreview preview) {
    UUID owner = player.getUniqueId();
    var locale = plugin.getLocaleManager();
    var edit = preview.edit();
    verifyLocalRegistry(preview);
    localPreviews.put(owner, preview);
    UUID token = preview.token();
    long seconds =
        Math.max(
            1L,
            Math.ceilDiv(Duration.between(Instant.now(), preview.expiresAt()).toMillis(), 1000L));
    plugin
        .getServer()
        .getScheduler()
        .runTaskLater(
            plugin,
            () -> {
              var current = localPreviews.get(owner);
              if (current != null && current.token().equals(token)) {
                localPreviews.remove(owner);
              }
            },
            seconds * 20L);
    String command = "/fta graph apply " + preview.token();
    player.sendMessage(
        locale.component(
            "command.graph.local.preview",
            Map.of(
                "operator",
                edit.operator(),
                "world",
                player.getWorld().getName(),
                "removed",
                preview.removedNames())));
    player.sendMessage(
        locale.component("command.graph.local.before", Map.of("edges", preview.beforeEdges())));
    if (edit.explored().isPresent()) {
      player.sendMessage(
          locale.component("command.graph.local.after", Map.of("edges", preview.afterEdges())));
    } else {
      player.sendMessage(locale.component("command.graph.local.disconnect"));
    }
    player.sendMessage(
        locale
            .component(
                "command.graph.local.confirm",
                Map.of("command", command, "seconds", Long.toString(seconds)))
            .clickEvent(ClickEvent.suggestCommand(command)));
  }

  /** 遗留库可能有跨公司的同名运营商，只有 NodeId 时不足以确定归属。 */
  private SignNodeRegistry verifyLocalRegistry(LocalGraphPreview preview) {
    var cache =
        plugin.getRouteDefinitionCache().orElseThrow(() -> new IllegalStateException("交路缓存未就绪"));
    if (cache.ambiguousOperator(preview.edit().operator())) {
      throw new IllegalStateException("运营商编号重复，无法确定本段归属 " + preview.edit().operator());
    }
    var registry = plugin.getSignNodeRegistry();
    if (registry == null) {
      throw new IllegalStateException("牌子注册表尚未就绪");
    }
    return registry;
  }

  /** 只在确认复核的短窗口内绑定注册表版本，不让玩家查看预览期间的无关登记使其失效。 */
  private record LocalCheck(StorageProvider provider, SignNodeRegistry registry, long revision) {}

  private static boolean canApplyLocal(Player player, LocalGraphPreview preview) {
    return player.hasPermission(
        preview.edit().explored().isPresent() ? "fetarute.graph.build" : "fetarute.graph.delete");
  }

  /** 后台复核、写入各占一段时间。每次回到主线程都要核对同一个发起人、世界实例和存储后端。 */
  private boolean stillConfirmed(
      Player player, World world, LocalGraphPreview preview, LocalCheck check) {
    return player.isOnline()
        && world == player.getWorld()
        && localPreviews.get(player.getUniqueId()) == preview
        && check.provider() == graphProvider()
        && check.registry() == verifyLocalRegistry(preview)
        && check.revision() == check.registry().revision()
        && canApplyLocal(player, preview);
  }

  /** 只允许本人在原世界提交预览。占用冲突不生成可被全局 activate 激活的候选。 */
  void applyLocalEdit(Player player, String token) {
    UUID owner = player.getUniqueId();
    World world = player.getWorld();
    var locale = plugin.getLocaleManager();
    var preview = localPreviews.get(owner);
    if (preview == null
        || !preview.token().toString().equals(token)
        || !canApplyLocal(player, preview)) {
      player.sendMessage(locale.component("command.graph.local.retry"));
      return;
    }
    if (jobs.containsKey(world.getUID())) {
      player.sendMessage(locale.component("command.graph.build.running"));
      return;
    }
    var task = new SwitchTask();
    jobs.put(world.getUID(), task);
    new GraphSwitch<LocalCheck, LocalCheck>(world, task, player, locale, "局部维护提交复核") {
      @Override
      LocalCheck capture() {
        preview.verify(token, localInputs(world), Instant.now());
        var registry = verifyLocalRegistry(preview);
        return new LocalCheck(graphProvider(), registry, registry.revision());
      }

      @Override
      LocalCheck compute(LocalCheck check) {
        preview.baseline().verifyStorage(check.provider());
        preview.verifyRegistry(check.registry());
        return check;
      }

      @Override
      void apply(LocalCheck check) {
        if (!stillConfirmed(player, world, preview, check)) {
          unavailable();
          return;
        }
        preview.verify(token, localInputs(world), Instant.now());
        validateLocalActivation(world, preview);
        new GraphWrite(
            player,
            world,
            locale,
            check.provider(),
            preview.baseline().inputs().source(),
            preview.result(),
            preview.prepared(),
            preview.delta(),
            preview.captured()) {
          @Override
          void verifyExtra() {
            var inputs = preview.baseline().inputs();
            if (inputs.routes().revision() != inputs.routeRevision()
                || check.registry().revision() != check.revision()
                || !Instant.now().isBefore(preview.expiresAt())) {
              throw new IllegalStateException("预览已失效，请重新预览");
            }
          }

          @Override
          void validatePublication() {
            if (!stillConfirmed(player, world, preview, check)) {
              throw new IllegalStateException("局部维护的确认条件已变化，请重新预览");
            }
            preview.verify(token, localInputs(world), Instant.now());
            validateLocalActivation(world, preview);
          }

          @Override
          void activated(int blockedEdges) {
            var edit = preview.edit();
            check.registry().removeNodes(world.getUID(), edit.removed());
            var localNodes = preview.registryNodes();
            syncSignNodeRegistry(world, localNodes);
            player.sendMessage(
                locale.component("command.graph.local.applied", Map.of("world", world.getName())));
            reportPendingRebuild(player, locale, blockedEdges);
            if (edit.explored().isPresent()) {
              scheduleStationAutoSync(world, localNodes);
              announceLocalGraph(world, edit);
            }
          }

          @Override
          void finished() {
            localPreviews.remove(owner, preview);
          }
        }.start(task);
      }

      @Override
      void unavailable() {
        player.sendMessage(locale.component("command.graph.local.retry"));
      }
    }.start();
  }

  /** 现场条件不能冻结在预览时。写库前和发布前分别读取待重建位置、列车占用、排队与联锁投影。 */
  private void validateLocalActivation(World world, LocalGraphPreview preview) {
    var service = plugin.getRailGraphService();
    var released = preview.edit().validatePending(service.pendingRebuildCells(world.getUID()));
    if (!released.equals(preview.delta().released())) {
      throw new IllegalStateException("局部待重建封锁已变化，请重新预览");
    }
    service.validateComponentCautions(world.getUID(), preview.impact().changedComponentKeys());
    findHeldResource(preview.impact().resources())
        .ifPresent(
            reason -> {
              throw new IllegalStateException(reason);
            });
    service.validatePreparedActivation(world, preview.prepared());
  }

  /** 建图和局部维护共用一次性写入阶段。后台提交和可能的撤回都占用同一世界任务位。 只有主线程能核对列车占用与换图，不能跨线程持有 JDBC 连接，也不能重放已提交的任务。 */
  private abstract class GraphWrite extends SwitchTask {
    private final CommandSender sender;
    private final World world;
    private final UUID id;
    private final StorageProvider provider;
    private final TrackSourceStamp source;
    private final RailGraphBuildResult result;
    private final RailGraphService.PreparedSnapshot prepared;
    private final GraphDelta delta;
    private final Set<EdgeId> captured;
    private final RailGraphService service;
    private final long version;
    private final SignNodeRegistry registry;
    private final long registryVersion;
    private final BukkitScheduler scheduler;
    private final LocaleManager locale;
    private final java.util.logging.Logger logger;
    private volatile boolean cancelled;
    private final CompletableFuture<Void> done = new CompletableFuture<>();

    GraphWrite(
        CommandSender sender,
        World world,
        LocaleManager locale,
        StorageProvider provider,
        TrackSourceStamp source,
        RailGraphBuildResult result,
        RailGraphService.PreparedSnapshot prepared,
        GraphDelta delta,
        Set<EdgeId> captured) {
      this.sender = sender;
      this.world = world;
      this.id = world.getUID();
      this.provider = provider;
      this.source = source;
      this.result = result;
      this.prepared = prepared;
      this.delta = delta;
      this.captured = captured;
      this.service = plugin.getRailGraphService();
      this.version = service.snapshotVersion();
      this.registry = plugin.getSignNodeRegistry();
      this.registryVersion = registry == null ? 0 : registry.revision();
      this.scheduler = plugin.getServer().getScheduler();
      this.locale = locale;
      this.logger = plugin.getLogger();
    }

    /** 额外版本检查在事务内也会执行，只能读取线程安全的数据。 */
    void verifyExtra() {}

    abstract void validatePublication();

    abstract void activated(int blockedEdges);

    void finished() {}

    void aborted() {}

    /** 按事务读回的时间发布，兼容只存整秒的快照列，避免后续建图误判版本冲突。 */
    void install(Instant builtAt) {
      service.putSnapshot(world, prepared, builtAt, captured);
    }

    final void start(RailGraphBuildTask previous) {
      if (!id.equals(delta.before().world())
          || result.graph() != prepared.graph()
          || provider != graphProvider()) {
        throw new IllegalStateException("提交的世界、存储或候选图已变化");
      }
      service.beginGraphWrite(id, done);
      try {
        if (!jobs.replace(id, previous, this)) {
          throw new IllegalStateException("建图任务已被取消");
        }
        scheduler.runTaskAsynchronously(plugin, this::write);
      } catch (RuntimeException ex) {
        release();
        throw ex;
      }
    }

    @Override
    public boolean cancel() {
      cancelled = true;
      return true;
    }

    /** 后台只核对线程安全的版本凭据，不访问 Bukkit 世界、玩家或占用管理器。 */
    private void verifyVersions() {
      if (cancelled
          || jobs.get(id) != this
          || service.snapshotVersion() != version
          || (registry != null && registry.revision() != registryVersion)) {
        throw new IllegalStateException("建图已取消或图、牌子已变化，请重试");
      }
      service.validateTrackSource(id, source);
      verifyExtra();
    }

    /** 读写、提交和关闭都在同一后台线程。返回主线程时连接已经归还。 */
    private void write() {
      GraphDelta.Receipt receipt;
      try {
        verifyVersions();
        receipt = delta.commit(provider, this::verifyVersions);
      } catch (Throwable ex) {
        reportFromWorker(
            ex, cancelled ? "command.graph.cancel.success" : "command.graph.build.persist-failed");
        return;
      }
      try {
        scheduler.runTask(plugin, () -> publish(receipt));
      } catch (RuntimeException ex) {
        // 插件停用时回调可能被拒绝。此刻仍在后台，可直接撤回。
        undo(receipt, ex);
      }
    }

    /** 只有换图本身尚未发生时才能撤回；换图后的通知失败不能令数据库退回旧图。 */
    private void publish(GraphDelta.Receipt receipt) {
      boolean wasStale;
      boolean installing = false;
      try {
        verifyVersions();
        receipt.verifyNodes(provider);
        if (service != plugin.getRailGraphService()
            || provider != graphProvider()
            || registry != plugin.getSignNodeRegistry()) {
          throw new IllegalStateException("提交期间服务已更换");
        }
        validatePublication();
        wasStale = service.getStaleState(world).isPresent();
        installing = true;
        if (delta.clearSnapshot()) {
          service.clearSnapshot(world);
        } else {
          install(receipt.saved().orElseThrow().builtAt());
        }
      } catch (Throwable ex) {
        if (installing
            && service
                .getSnapshot(id)
                .map(s -> s.graph() == result.graph())
                .orElse(delta.clearSnapshot())) {
          report(ex, "command.graph.local.post-failed");
          return;
        }
        try {
          scheduler.runTaskAsynchronously(plugin, () -> undo(receipt, ex));
        } catch (RuntimeException rejected) {
          // 调度器开始关闭时，已完成的 SQL 仍需尽力撤回，不能改在主线程借连接。
          ex.addSuppressed(rejected);
          try {
            CompletableFuture.runAsync(() -> undo(receipt, ex));
          } catch (RuntimeException unavailable) {
            unavailable.addSuppressed(ex);
            report(unavailable, "command.graph.local.undo-failed");
          }
        }
        return;
      }
      try {
        service.applyReleases(id, delta.released());
        var status =
            plugin
                .getRailNodeSync()
                .map(sync -> sync.retainPendingBlocks(world))
                .orElseGet(() -> service.pendingRebuildBlockedOperatorEdges(id).size());
        notifyRecovered(world, wasStale);
        activated(status);
      } catch (RuntimeException ex) {
        logger.warning("换图后续处理失败: " + ex);
        sender.sendMessage(locale.component("command.graph.local.post-failed"));
      } finally {
        release();
      }
    }

    /** 只有发布被拒绝才有第二次差异事务；该事务同样不能在主线程执行。 */
    private void undo(GraphDelta.Receipt receipt, Throwable reason) {
      try {
        delta.undo(provider, receipt);
      } catch (Throwable failure) {
        failure.addSuppressed(reason);
        reportFromWorker(failure, "command.graph.local.undo-failed");
        return;
      }
      reportFromWorker(reason, "command.graph.local.reverted");
    }

    private void reportFromWorker(Throwable ex, String message) {
      try {
        scheduler.runTask(plugin, () -> report(ex, message));
      } catch (RuntimeException rejected) {
        logger.warning("调度图维护无法回到主线程: world=" + id + " " + message + " " + ex);
        jobs.remove(id, this);
        done.cancel(false);
      }
    }

    private void report(Throwable ex, String message) {
      try {
        if (message.equals("command.graph.local.reverted")
            || message.equals("command.graph.cancel.success")) {
          logger.fine("调度图维护已中止: world=" + id + " " + ex);
        } else {
          logger.log(
              message.equals("command.graph.local.undo-failed")
                  ? java.util.logging.Level.SEVERE
                  : java.util.logging.Level.WARNING,
              "调度图维护: world=" + id + " " + message,
              ex);
        }
        if (!message.equals("command.graph.local.post-failed")) {
          aborted();
        }
        sender.sendMessage(locale.component(message));
      } finally {
        release();
      }
    }

    private void release() {
      finished();
      jobs.remove(id, this);
      done.complete(null);
    }
  }

  /** 局部重扫只通知加载中的本段牌子，不遍历世界里其余 TCC 线路。 */
  private void announceLocalGraph(World world, RailGraphLocalEdit edit) {
    try {
      for (RailNode node : edit.explored().orElseThrow().nodes()) {
        if (node.type() == NodeType.AUTO_BLOCK || node.type() == NodeType.SWITCHER) {
          continue;
        }
        Vector pos = node.worldPosition();
        if (!world.isChunkLoaded(pos.getBlockX() >> 4, pos.getBlockZ() >> 4)) {
          continue;
        }
        TrainCartsPathNodes.railOf(
                world.getBlockAt(pos.getBlockX(), pos.getBlockY(), pos.getBlockZ()))
            .ifPresent(rail -> TrainCartsPathNodes.afterRename(rail, Optional.empty()));
      }
    } catch (RuntimeException | LinkageError ex) {
      plugin.getLogger().warning("局部建图后通知 TrainCarts 失败 " + ex);
    }
  }

  /** 主线程只截取不可变快照和存储句柄。后台读不到旧图时须中止，不得按空图覆盖同世界其他线路。 */
  private BuildInput buildInput(World world, TrackSourceStamp source) {
    var service = plugin.getRailGraphService();
    UUID id = world.getUID();
    service.validateTrackSource(id, source);
    return new BuildInput(
        id, service, graphProvider(), service.getSnapshot(world), service.snapshotVersion());
  }

  private record BuildInput(
      UUID world,
      RailGraphService service,
      StorageProvider provider,
      Optional<RailGraphService.RailGraphSnapshot> active,
      long version) {

    GraphDelta.Stored read() {
      var stored = GraphDelta.Stored.read(provider, world);
      if (active.isPresent()
          && stored.metadata().isPresent()
          && !stored.metadata().get().matchesBuildTime(active.get().builtAt())) {
        throw new IllegalStateException("存储与生效图版本不一致，请先核对快照");
      }
      active.ifPresent(snapshot -> stored.checkCoverage(snapshot.graph()));
      return stored;
    }

    Optional<RailGraph> base(GraphDelta.Stored stored) {
      return active.map(RailGraphService.RailGraphSnapshot::graph).or(stored::graph);
    }

    Optional<Instant> builtAt(GraphDelta.Stored stored) {
      return active
          .map(RailGraphService.RailGraphSnapshot::builtAt)
          .or(() -> stored.metadata().map(RailGraphSnapshotRecord::builtAt));
    }

    /** 耗时的索引、足迹编码、差异和候选签名均在后台计算。 */
    Publication prepare(
        GraphDelta.Stored stored, RailGraphBuildResult result, Optional<RailGraph> explored) {
      var graph = result.graph();
      var prepared = service.prepareSnapshot(world, graph);
      var released =
          RailGraphService.planReleases(graph, explored, service.pendingRebuildCells(world));
      return new Publication(
          this,
          result,
          prepared,
          GraphDelta.full(stored, result, released),
          explored.map(walked -> freshlyCaptured(walked, graph)).orElse(Set.of()),
          RailGraphSignature.signatureForNodes(List.copyOf(stored.signs())));
    }
  }

  private record Publication(
      BuildInput input,
      RailGraphBuildResult result,
      RailGraphService.PreparedSnapshot prepared,
      GraphDelta delta,
      Set<EdgeId> captured,
      String baseSignature) {}

  /** 完整探索可替换实测区间，缺区块或暂停时仅合并已知结果。 */
  private record BuildPlan(Publication publication, Optional<RailGraphMerger.MergeResult> merge) {
    static BuildPlan compute(
        BuildInput input, RailGraphBuildResult result, RailGraphBuildCompletion completion) {
      var worldId = input.world();
      var stored = input.read();
      var base = input.base(stored);
      RailGraphBuildResult applied = result;
      Optional<RailGraphMerger.MergeResult> merge = Optional.empty();
      if (base.isPresent()) {
        RailGraphMerger.MergeResult merged =
            completion != null && completion.canReplaceComponents()
                ? RailGraphMerger.appendOrReplaceComponents(base.get(), result.graph())
                : RailGraphMerger.upsert(base.get(), result.graph());
        if (!result.duplicateNodeIds().isEmpty()
            && base.get().nodes().stream()
                .anyMatch(
                    node ->
                        node.type() != NodeType.AUTO_BLOCK
                            && merged.graph().findNode(node.id()).isEmpty())) {
          throw new IllegalArgumentException("发现重复编号，无法安全判断原位改号");
        }
        List<RailNodeRecord> mergedNodes = nodeRecordsFromGraph(worldId, merged.graph());
        applied =
            new RailGraphBuildResult(
                merged.graph(),
                result.builtAt(),
                RailGraphSignature.signatureForNodes(mergedNodes),
                mergedNodes,
                result.missingSwitcherJunctions(),
                result.duplicateNodeIds());
        merge = Optional.of(merged);
      }
      var publication = input.prepare(stored, applied, Optional.of(result.graph()));
      publication.delta().checkUnexplored(result.graph());
      return new BuildPlan(publication, merge);
    }
  }

  /** 换图收尾最多交给后台几次：每次回到主线程发现调度图已被换过，就按当前图再交一次。 */
  private static final int SWITCH_ATTEMPTS = 3;

  /**
   * 一次换图收尾：主线程取输入 → 后台读取基线、合并和预建索引→ 回到主线程核验本世界的调度图没被换过 → 落地。
   *
   * <p>回到主线程时调度图已被换过（期间别的命令或牌子同步换了图），按当前图重取输入、再交一次后台，最多 {@link #SWITCH_ATTEMPTS} 次；
   * 仍被换过或无法调度时中止。旧图上算出的结果从不拿来切换。
   *
   * <p>绑定的建图任务在此期间被 {@code /fta graph cancel} 取消（或换成了别的任务）时不再落地；结束时只把自己这个任务移出任务表。
   * 后台抛出的任何异常（含栈溢出、内存不足这类 Error）都回主线程回显并解锁；落地这一步漏出的异常只回显，不当作“没切换”处理。
   *
   * <p>{@link #compute} 在后台线程调用，只能使用 {@link #capture} 取好的服务、存储与不可变数据，不能碰 Bukkit
   * 世界、实体与牌子；其余方法都在主线程调用。
   *
   * @param <S> 主线程取好、交给后台的输入
   * @param <T> 后台算出的结果
   */
  private abstract class GraphSwitch<S, T> {

    private final World world;
    private final UUID worldId;
    private final RailGraphBuildTask task;
    private final CommandSender sender;
    private final LocaleManager locale;
    private final String label;

    /**
     * @param task 本世界登记的建图任务；为 {@code null} 时不检查取消，也不移出任务
     * @param label 日志里的这一步，如“调度图构建收尾”
     */
    GraphSwitch(
        World world,
        RailGraphBuildTask task,
        CommandSender sender,
        LocaleManager locale,
        String label) {
      this.world = world;
      this.worldId = world.getUID();
      this.task = task;
      this.sender = sender;
      this.locale = locale;
      this.label = label;
    }

    /** 取后台要用的输入；返回 {@code null} 表示没法交给后台（如图已不在），直接走 {@link #unavailable}。 */
    abstract S capture();

    /** 后台读取存储或计算，不得访问 Bukkit 对象。 */
    abstract T compute(S input);

    /** 调度图没被换过时由主线程核验结果，按需把任务位转交给后台写入。 */
    abstract void apply(T result);

    /** 调度不可用或重试耗尽时拒绝本轮结果，绝不改为在主线程访问存储。 */
    void unavailable() {
      failed(new IllegalStateException("无法安排后台建图或图已变化，请重试"));
    }

    /** 后台计算出错（没有切换）。默认记日志并回显。 */
    void failed(Throwable ex) {
      reportFailure(ex);
    }

    /** 建图任务在此期间被取消，结果不再采用。 */
    void abandoned() {}

    /** 开始：交给后台；交不出去时中止。 */
    final void start() {
      boolean dispatched;
      try {
        dispatched = dispatch(1);
      } catch (RuntimeException ex) {
        finish(() -> failed(ex));
        return;
      }
      if (!dispatched) {
        finish(this::unavailable);
      }
    }

    /** 主线程：取输入并交给后台；取不到输入或交不出去时返回 false。 */
    private boolean dispatch(int attempt) {
      S input = capture();
      if (input == null) {
        return false;
      }
      RailGraph expected = currentGraph(plugin.getRailGraphService(), world);
      try {
        var scheduler = plugin.getServer().getScheduler();
        scheduler.runTaskAsynchronously(
            plugin, () -> computeInBackground(scheduler, attempt, expected, input));
        return true;
      } catch (RuntimeException ex) {
        return false;
      }
    }

    private void computeInBackground(
        org.bukkit.scheduler.BukkitScheduler scheduler, int attempt, RailGraph expected, S input) {
      Runnable back;
      try {
        T result = compute(input);
        back = () -> land(attempt, expected, result);
      } catch (Throwable ex) {
        // 含 Error：照样回主线程回显并解锁，不让本世界的建图任务一直挂着。
        back = () -> finish(() -> failed(ex));
      }
      try {
        scheduler.runTask(plugin, back);
      } catch (RuntimeException ex) {
        // 插件已停用：回不到主线程，直接解锁，免得本世界的建图任务一直显示在进行中。
        release();
      }
    }

    /** 主线程：核验后落地；调度图被换过就按当前图再交一次后台，次数用完则中止。 */
    private void land(int attempt, RailGraph expected, T result) {
      if (abandonedMeanwhile() || currentGraph(plugin.getRailGraphService(), world) == expected) {
        finish(() -> apply(result));
        return;
      }
      boolean dispatched = false;
      if (attempt < SWITCH_ATTEMPTS) {
        try {
          dispatched = dispatch(attempt + 1);
        } catch (RuntimeException ex) {
          finish(() -> failed(ex));
          return;
        }
      }
      if (!dispatched) {
        finish(this::unavailable);
      }
    }

    /** 主线程：做最后一步（任务已被取消时改为 {@link #abandoned}），然后解锁。 */
    private void finish(Runnable last) {
      try {
        if (abandonedMeanwhile()) {
          abandoned();
        } else {
          last.run();
        }
      } catch (RuntimeException ex) {
        reportFailure(ex);
      } finally {
        release();
      }
    }

    private boolean abandonedMeanwhile() {
      return task != null && jobs.get(world.getUID()) != task;
    }

    private void release() {
      if (task != null) {
        jobs.remove(worldId, task);
      }
    }

    void reportFailure(Throwable ex) {
      plugin.getLogger().warning(label + "失败: " + ex);
      sender.sendMessage(failureMessage(locale, ex));
    }
  }

  /** 换图收尾占着本世界建图任务时的占位：没有分段任务可取消，取消只是让收尾不再落地。 */
  private static class SwitchTask implements RailGraphBuildTask {

    private final Instant startedAt = Instant.now();

    @Override
    public Optional<RailGraphBuildJob.RailGraphBuildStatus> getStatus() {
      return Optional.of(
          new RailGraphBuildJob.RailGraphBuildStatus(startedAt, "switch", 0, 0, 0, 0, 0, 0, 0, 0));
    }

    @Override
    public boolean cancel() {
      return false;
    }
  }

  /** 建图收尾出错时回显的消息：带上异常消息，没有消息时用异常类名。 */
  private static Component failureMessage(LocaleManager locale, Throwable ex) {
    String error = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
    return locale.component("command.graph.build.failed", Map.of("error", error));
  }

  /**
   * 结果不再采用（任务期间被取消）时，释放它暂停的发现会话所持的区块票，相当于任务还在跑时取消会做的那样；续跑表里仍有记录引用同一个会话 （continue 沿用的会话）时不动，留给下次续跑。
   */
  private void releaseUnusedContinuation(Optional<RailGraphBuildContinuation> paused) {
    paused.ifPresent(
        continuation -> {
          boolean kept =
              continuations.values().stream()
                  .anyMatch(other -> other.discoverySession() == continuation.discoverySession());
          if (!kept) {
            continuation.discoverySession().releaseChunkTickets();
          }
        });
  }

  private static RailGraph currentGraph(RailGraphService service, World world) {
    return service.getSnapshot(world).map(RailGraphService.RailGraphSnapshot::graph).orElse(null);
  }

  /** 删除最后一个分量时保留现行牌子，照常核对旧图和联锁、异步提交，避免绕过版本检查整世界清表。 */
  private record DeleteHerePlan(
      NodeId seed, RailGraphMerger.RemoveResult removed, Publication publication) {
    static DeleteHerePlan compute(BuildInput input, NodeId seed) {
      var graph = input.active().orElseThrow().graph();
      var removed = RailGraphLocalEdit.deleteComponent(graph, seed);
      var stored = input.read();
      var result = buildResult(input.world(), removed.graph());
      if (removed.totalNodes() == 0) {
        var pending = input.provider().railPendingRebuildCells().listByWorld(input.world());
        var prepared = input.service().prepareSnapshot(input.world(), result.graph());
        return new DeleteHerePlan(
            seed,
            removed,
            new Publication(
                input,
                result,
                prepared,
                GraphDelta.clear(stored, Set.copyOf(pending)),
                Set.of(),
                result.nodeSignature()));
      }
      var plan = input.prepare(stored, result, Optional.empty());
      // 删分量没有重测保留区，不能顺便把旁线的现行牌子改回建图时的版本。
      plan.delta().checkUnexplored(SimpleRailGraph.empty());
      return new DeleteHerePlan(seed, removed, plan);
    }
  }

  /** 重用组装好的不可变图，节点记录和签名只在工作线程生成。 */
  private static RailGraphBuildResult buildResult(UUID id, RailGraph graph) {
    var nodes = nodeRecordsFromGraph(id, graph);
    return new RailGraphBuildResult(
        graph,
        Instant.now(),
        RailGraphSignature.signatureForNodes(nodes),
        nodes,
        List.of(),
        List.of());
  }

  /**
   * 局部删除：拆分量、组装落库记录与切换前准备交给后台（{@link GraphSwitch}），主线程核验后安排后台写库，回到主线程切换。
   *
   * <p>期间占着本世界的建图任务：build、continue、refresh、extend 与整世界删图都要等它结束，免得删光时清掉正在跑的续跑所用的区块票。
   */
  private void startDeleteHere(Player player, World world, NodeId seed, LocaleManager locale) {
    UUID worldId = world.getUID();
    RailGraphService service = plugin.getRailGraphService();
    TrackSourceStamp source;
    try {
      source = service.captureTrackSource(worldId);
    } catch (TrackSourceChangedException changed) {
      reportTrackSourceChanged(player, locale, changed);
      return;
    }
    RailGraphBuildTask task = new SwitchTask();
    if (jobs.putIfAbsent(worldId, task) != null) {
      player.sendMessage(locale.component("command.graph.build.running"));
      return;
    }
    new GraphSwitch<BuildInput, DeleteHerePlan>(world, task, player, locale, "局部删除调度图") {
      @Override
      BuildInput capture() {
        var input = buildInput(world, source);
        if (input.active().flatMap(snapshot -> snapshot.graph().findNode(seed)).isEmpty()) {
          throw new IllegalStateException("待删除分量已变化");
        }
        return input;
      }

      @Override
      DeleteHerePlan compute(BuildInput input) {
        return DeleteHerePlan.compute(input, seed);
      }

      @Override
      void apply(DeleteHerePlan plan) {
        submitGraph(
            player,
            world,
            locale,
            task,
            plan.publication(),
            source,
            Submission.DELETE,
            () -> {
              if (plan.publication().delta().clearSnapshot()) {
                dropContinuations(worldId);
              }
              reportDeleteHere(player, plan, locale);
            },
            ignored -> {});
      }

      @Override
      void failed(Throwable ex) {
        var graph = currentGraph(service, world);
        if (graph == null) {
          service
              .getStaleState(world)
              .ifPresentOrElse(
                  stale -> player.sendMessage(staleInfoMessage(locale, stale)),
                  () -> player.sendMessage(locale.component("command.graph.info.missing")));
        } else if (graph.findNode(seed).isEmpty()) {
          player.sendMessage(locale.component("command.graph.delete.here.no-seed"));
        } else {
          super.failed(ex);
        }
      }
    }.start();
  }

  private void reportDeleteHere(Player player, DeleteHerePlan plan, LocaleManager locale) {
    var removed = plan.removed();
    player.sendMessage(
        locale.component(
            "command.graph.delete.here.success",
            Map.of(
                "seed",
                plan.seed().value(),
                "removed_components",
                String.valueOf(removed.removedComponentCount()),
                "removed_nodes",
                String.valueOf(removed.removedNodes()),
                "removed_edges",
                String.valueOf(removed.removedEdges()),
                "total_nodes",
                String.valueOf(removed.totalNodes()),
                "total_edges",
                String.valueOf(removed.totalEdges()))));
  }

  /** build 完成后异步自愈 Station 主数据（用于 PIDS/站点显示）。 */
  private void scheduleStationAutoSync(World world, List<RailNodeRecord> nodes) {
    if (world == null || nodes == null || nodes.isEmpty()) {
      return;
    }
    if (plugin.getStorageManager() == null || !plugin.getStorageManager().isReady()) {
      return;
    }
    Optional<StorageProvider> providerOpt = plugin.getStorageManager().provider();
    if (providerOpt.isEmpty()) {
      return;
    }
    StorageProvider provider = providerOpt.get();
    String worldName = world.getName();
    plugin
        .getServer()
        .getScheduler()
        .runTaskAsynchronously(
            plugin,
            () -> {
              try {
                java.util.function.Consumer<String> debug =
                    plugin.getLoggerManager() != null ? plugin.getLoggerManager()::debug : m -> {};
                StationAutoSyncService sync = new StationAutoSyncService(debug);
                StationAutoSyncService.StationAutoSyncResult result =
                    sync.syncFromRailNodes(provider, worldName, nodes);
                if (result.created() > 0 || result.updated() > 0) {
                  // 新建/补全了车站：回主线程刷新车站目录（停靠点站名、停靠线路随之更新）。
                  plugin
                      .getServer()
                      .getScheduler()
                      .runTask(plugin, plugin::refreshStationDirectory);
                }
              } catch (Exception ex) {
                plugin.getLogger().warning("站点自愈失败: " + ex.getMessage());
              }
            });
  }

  private void validateRoutesAfterBuild(CommandSender sender, World world, RailGraph graph) {
    // 构建完成后做一次“路由可达性扫描”，仅针对当前世界涉及的路线。
    if (sender == null || world == null || graph == null) {
      return;
    }
    if (plugin.getStorageManager() == null || !plugin.getStorageManager().isReady()) {
      return;
    }
    Optional<StorageProvider> providerOpt = plugin.getStorageManager().provider();
    if (providerOpt.isEmpty()) {
      return;
    }
    StorageProvider provider = providerOpt.get();
    plugin
        .getServer()
        .getScheduler()
        .runTaskAsynchronously(
            plugin,
            () -> {
              RouteValidationSummary summary = buildValidationSummary(provider, graph);
              if (summary.routesChecked() <= 0) {
                return;
              }
              plugin
                  .getServer()
                  .getScheduler()
                  .runTask(
                      plugin,
                      () -> {
                        if (sender instanceof Player player && !player.isOnline()) {
                          return;
                        }
                        sendValidationSummary(sender, summary);
                      });
            });
  }

  private RouteValidationSummary buildValidationSummary(StorageProvider provider, RailGraph graph) {
    List<RouteValidationEntry> entries = new ArrayList<>();
    int routesChecked = 0;
    int routeIssueCount = 0;

    for (Company company : provider.companies().listAll()) {
      if (company == null) {
        continue;
      }
      for (Operator operator : provider.operators().listByCompany(company.id())) {
        if (operator == null) {
          continue;
        }
        for (Line line : provider.lines().listByOperator(operator.id())) {
          if (line == null) {
            continue;
          }
          for (Route route : provider.routes().listByLine(line.id())) {
            if (route == null) {
              continue;
            }
            List<RouteStop> stops = provider.routeStops().listByRoute(route.id());
            if (stops.isEmpty()) {
              continue;
            }
            if (!routeTouchesWorld(provider, graph, stops)) {
              continue;
            }
            routesChecked++;
            List<RouteValidationIssue> issues = validateStopsInGraph(provider, graph, stops);
            if (issues.isEmpty()) {
              continue;
            }
            routeIssueCount++;
            for (RouteValidationIssue issue : issues) {
              entries.add(new RouteValidationEntry(route.code(), issue));
            }
          }
        }
      }
    }
    return new RouteValidationSummary(routesChecked, routeIssueCount, List.copyOf(entries));
  }

  private void sendValidationSummary(CommandSender sender, RouteValidationSummary summary) {
    LocaleManager locale = plugin.getLocaleManager();
    sender.sendMessage(
        locale.component(
            "command.route.validate.header",
            Map.of("count", String.valueOf(summary.routesChecked()))));
    if (summary.entries().isEmpty()) {
      sender.sendMessage(
          locale.component(
              "command.route.validate.ok",
              Map.of("count", String.valueOf(summary.routesChecked()))));
      return;
    }
    sender.sendMessage(
        locale.component(
            "command.route.validate.summary",
            Map.of(
                "routes",
                String.valueOf(summary.routeIssueCount()),
                "issues",
                String.valueOf(summary.entries().size()))));
    int limit = Math.min(summary.entries().size(), VALIDATION_ISSUE_LIMIT);
    for (int i = 0; i < limit; i++) {
      RouteValidationEntry entry = summary.entries().get(i);
      Component error = locale.component(entry.issue().key(), entry.issue().params());
      sender.sendMessage(
          locale.component(
              "command.route.validate.entry",
              TagResolver.builder()
                  .resolver(Placeholder.unparsed("route", entry.routeCode()))
                  .resolver(Placeholder.component("error", error))
                  .build()));
    }
    if (summary.entries().size() > limit) {
      sender.sendMessage(
          locale.component(
              "command.route.validate.more",
              Map.of("count", String.valueOf(summary.entries().size() - limit))));
    }
  }

  private boolean routeTouchesWorld(
      StorageProvider provider, RailGraph graph, List<RouteStop> stops) {
    // 只要 stop 节点存在于当前图快照，就视为该路线“涉及该世界”。
    if (graph == null || stops == null || stops.isEmpty()) {
      return false;
    }
    for (RouteStop stop : stops) {
      if (stop == null) {
        continue;
      }
      Optional<NodeId> nodeIdOpt = RouteStopResolver.resolveNodeId(provider, stop);
      if (nodeIdOpt.isPresent() && graph.findNode(nodeIdOpt.get()).isPresent()) {
        return true;
      }
    }
    return false;
  }

  private List<RouteValidationIssue> validateStopsInGraph(
      StorageProvider provider, RailGraph graph, List<RouteStop> stops) {
    // 仅检查“节点存在 + 相邻 stop 边可达性”。
    if (graph == null || stops == null || stops.isEmpty()) {
      return List.of();
    }
    List<RouteValidationIssue> issues = new ArrayList<>();
    // DYNAMIC 停靠点**不解析到单一节点**（运行时才在若干站台里选一个），
    // 所以它会被 resolveNodeId 判为空。若直接报 `node-missing`，
    // 每次 `/fta graph build` 之后，凡是带 DYNAMIC 的路线都会刷出一串
    // "第 N 个停靠点缺少节点"的误报。
    //
    // route 包里本就有共享的 DynamicStopMatcher（isDynamicStop / matchesStop），
    // FtaRouteCommand 定义路线时也用它做 DYNAMIC 校验；这里同样复用，避免两处各写各的而分叉。
    //
    // 按**分段**处理：DYNAMIC 停靠点切断可达性链条。既不报缺节点，
    // 也不随便挑一个站台候选去连边——那会造出假的 `edge-unreachable`。
    List<List<NodeId>> segments = new ArrayList<>();
    List<NodeId> current = new ArrayList<>();
    boolean missingNode = false;
    for (RouteStop stop : stops) {
      if (stop == null) {
        continue;
      }
      Optional<NodeId> nodeIdOpt = RouteStopResolver.resolveNodeId(provider, stop);
      if (nodeIdOpt.isPresent()) {
        current.add(nodeIdOpt.get());
        continue;
      }
      if (DynamicStopMatcher.isDynamicStop(stop)) {
        List<NodeId> candidates = dynamicGraphCandidates(graph, stop);
        if (candidates.isEmpty()) {
          // 真的一个站台都不存在——这才是问题，且用 DYNAMIC 专用文案而不是 node-missing。
          missingNode = true;
          issues.add(
              new RouteValidationIssue(
                  "command.route.define.dynamic-no-valid-tracks",
                  Map.of(
                      "seq", String.valueOf(stop.sequence()),
                      "spec", dynamicSpecText(stop),
                      "range", "-")));
        }
        // 有候选 ⇒ 这个停靠点没问题；但选哪个站台要到运行时才知道，因此在此断段。
        if (!current.isEmpty()) {
          segments.add(List.copyOf(current));
          current.clear();
        }
        continue;
      }
      missingNode = true;
      addMissingNodeIssue(provider, stop, issues);
    }
    if (!current.isEmpty()) {
      segments.add(List.copyOf(current));
    }
    if (missingNode) {
      return List.copyOf(issues);
    }
    RailGraphPathFinder pathFinder = new RailGraphPathFinder();
    for (List<NodeId> segment : segments) {
      for (int i = 0; i < segment.size() - 1; i++) {
        NodeId from = segment.get(i);
        NodeId to = segment.get(i + 1);
        boolean reachable =
            pathFinder
                .shortestPath(graph, from, to, RailGraphPathFinder.Options.shortestDistance())
                .isPresent();
        if (!reachable) {
          issues.add(
              new RouteValidationIssue(
                  "command.route.define.edge-unreachable",
                  Map.of("from", from.value(), "to", to.value())));
        }
      }
    }
    return List.copyOf(issues);
  }

  /** 图中与该 DYNAMIC 停靠点规格相符的全部候选节点。 */
  private static List<NodeId> dynamicGraphCandidates(RailGraph graph, RouteStop stop) {
    if (graph == null || stop == null) {
      return List.of();
    }
    List<NodeId> candidates = new ArrayList<>();
    for (RailNode node : graph.nodes()) {
      if (node != null && DynamicStopMatcher.matchesStop(node.id(), stop)) {
        candidates.add(node.id());
      }
    }
    return List.copyOf(candidates);
  }

  /** DYNAMIC 规格的可读文本，仅用于校验提示。 */
  private static String dynamicSpecText(RouteStop stop) {
    return DynamicStopMatcher.parseDynamicSpec(stop).map(Object::toString).orElse("-");
  }

  private void addMissingNodeIssue(
      StorageProvider provider, RouteStop stop, List<RouteValidationIssue> issues) {
    // 站点缺失与节点缺失分别输出不同提示。
    if (stop == null) {
      return;
    }
    if (stop.stationId().isPresent()) {
      Optional<Station> stationOpt = RouteStopResolver.resolveStation(provider, stop);
      if (stationOpt.isEmpty()) {
        issues.add(
            new RouteValidationIssue(
                "command.route.define.station-missing",
                Map.of("seq", String.valueOf(stop.sequence()))));
        return;
      }
      Station station = stationOpt.get();
      issues.add(
          new RouteValidationIssue(
              "command.route.define.station-graph-missing",
              Map.of("seq", String.valueOf(stop.sequence()), "station", station.code())));
      return;
    }
    issues.add(
        new RouteValidationIssue(
            "command.route.define.node-missing", Map.of("seq", String.valueOf(stop.sequence()))));
  }

  /**
   * 将 build 结果中的节点列表写回节点注册表，确保重建图后仍能进行 NodeId 冲突检测。
   *
   * <p>注册表仅用于 waypoint/autostation/depot 牌子的冲突检测，因此这里只同步 WAYPOINT/STATION/DEPOT 三类节点。
   */
  void syncSignNodeRegistry(World world, List<RailNodeRecord> nodes) {
    Objects.requireNonNull(world, "world");
    Objects.requireNonNull(nodes, "nodes");
    // 建图、刷新与增补都会重扫牌子：顺带作废停车位置标缓存，WorldEdit 等不触发建牌事件放下的标志随之生效。
    if (plugin.getStopMarkIndex() != null) {
      plugin.getStopMarkIndex().invalidate();
    }
    SignNodeRegistry registry = plugin.getSignNodeRegistry();
    if (registry == null) {
      return;
    }

    UUID worldId = world.getUID();
    Map<NodeId, RailBlockPos> locations = new java.util.HashMap<>();
    for (RailNodeRecord node : nodes) {
      if (node == null) {
        continue;
      }
      if (node.nodeType() != NodeType.WAYPOINT
          && node.nodeType() != NodeType.STATION
          && node.nodeType() != NodeType.DEPOT) {
        continue;
      }
      registry.put(
          worldId,
          world.getName(),
          node.x(),
          node.y(),
          node.z(),
          new SignNodeDefinition(
              node.nodeId(),
              node.nodeType(),
              node.trainCartsDestination(),
              node.waypointMetadata(),
              node.doorDirection()));
      locations.put(node.nodeId(), new RailBlockPos(node.x(), node.y(), node.z()));
    }
    registry.retainLocations(worldId, locations);
  }

  /** 刷新和增补先占住世界任务位。读库期间可取消，归还连接后再在主线程启动道岔核对。 */
  private void loadAuditNodes(
      CommandSender sender,
      World world,
      LocaleManager locale,
      TrackSourceStamp source,
      java.util.function.Consumer<List<RailNodeRecord>> next) {
    UUID id = world.getUID();
    var task = new SwitchTask();
    if (jobs.putIfAbsent(id, task) != null) {
      sender.sendMessage(locale.component("command.graph.build.running"));
      return;
    }
    new GraphSwitch<StorageProvider, List<RailNodeRecord>>(world, task, sender, locale, "读取建图节点") {
      @Override
      StorageProvider capture() {
        return graphProvider();
      }

      @Override
      List<RailNodeRecord> compute(StorageProvider provider) {
        return provider.railNodes().listByWorld(id);
      }

      @Override
      void apply(List<RailNodeRecord> rows) {
        plugin.getRailGraphService().validateTrackSource(id, source);
        jobs.remove(id, task);
        next.accept(rows);
      }
    }.start();
  }

  /**
   * 快速刷新：跳过节点发现，按库里当前的节点重新探索边。
   *
   * <p>适用场景：
   *
   * <ul>
   *   <li>节点牌子未变，但轨道布局变化（如新增渡线）
   *   <li>TrainCarts reroute 后想同步边距离
   *   <li>快速修复边数据
   * </ul>
   *
   * <p>刷新不沿轨道做连通发现，不能证明 Edge universe 完整，联锁按不完整发布（已测到的足迹保留）。库里已经没有的节点（牌子拆了）不会被旧图带回来。
   */
  private void handleRefreshBuild(
      CommandSender sender, World world, int tickBudgetMs, LocaleManager locale) {
    UUID worldId = world.getUID();
    TrackSourceStamp source;
    try {
      source = plugin.getRailGraphService().captureTrackSource(worldId);
    } catch (TrackSourceChangedException changed) {
      reportTrackSourceChanged(sender, locale, changed);
      return;
    }
    loadAuditNodes(
        sender,
        world,
        locale,
        source,
        loaded ->
            auditSwitchersThen(
                sender,
                world,
                tickBudgetMs,
                locale,
                "refresh",
                loaded,
                audit ->
                    startRefreshExploration(
                        sender, world, tickBudgetMs, locale, loaded, audit.stale(), source)));
  }

  /**
   * 道岔核对完之后的快速刷新：按除去作废道岔的节点找锚点、建边探索任务（由调用方登记并启动）。
   *
   * <p>作废道岔节点此时不删，留到刷新结果写库时按键删除（{@link #startRefreshSwitch}）。
   */
  private Optional<RailGraphEdgeExploreJob> startRefreshExploration(
      CommandSender sender,
      World world,
      int tickBudgetMs,
      LocaleManager locale,
      List<RailNodeRecord> loaded,
      List<RailNodeRecord> stale,
      TrackSourceStamp source) {
    UUID worldId = world.getUID();
    plugin.getRailGraphService().validateTrackSource(worldId, source);
    // 自动闭塞点由本轮探索重新生成，旧的不参与探索；合并时按有名区间整段替换或保留。
    List<RailNodeRecord> nodes = signNodes(withoutNodes(loaded, stale));
    if (nodes.isEmpty()) {
      sender.sendMessage(locale.component("command.graph.build.no-nodes"));
      return Optional.empty();
    }
    ConfigManager.GraphSettings graphSettings = plugin.getConfigManager().current().graphSettings();
    int signAnchorRadius = graphSettings.signAnchorSearchRadius();
    int switcherAnchorRadius = graphSettings.switcherAnchorSearchRadius();
    TrainCartsRailBlockAccess access = new TrainCartsRailBlockAccess(world);

    Map<NodeId, Set<RailBlockPos>> anchorsByNode = new HashMap<>();
    Map<RailBlockPos, NodeId> anchorIndex = new HashMap<>();
    Set<NodeId> switcherNodeIds = new HashSet<>();
    int missingAnchors = 0;
    for (RailNodeRecord node : nodes) {
      if (node.nodeType() == NodeType.SWITCHER) {
        switcherNodeIds.add(node.nodeId());
      }
      Set<RailBlockPos> anchors =
          access.findNodeRailAnchors(
              new RailBlockPos(node.x(), node.y(), node.z()),
              node.nodeType(),
              RailGraphBuildJob.anchorRadius(
                  node.nodeType(), signAnchorRadius, switcherAnchorRadius));
      if (anchors.isEmpty()) {
        missingAnchors++;
        continue;
      }
      anchorsByNode.put(node.nodeId(), anchors);
      for (RailBlockPos anchor : anchors) {
        anchorIndex.put(anchor, node.nodeId());
      }
    }
    if (anchorsByNode.isEmpty()) {
      sender.sendMessage(Component.text("未找到任何有效锚点，请检查节点位置是否在已加载区块内", NamedTextColor.RED));
      return Optional.empty();
    }

    NodeToNodeEdgeExplorer explorer =
        new NodeToNodeEdgeExplorer(
            world,
            anchorIndex,
            switcherNodeIds,
            EdgeExploreMode.NODE_TO_NODE_MAX_DISTANCE,
            plugin.getLoggerManager()::debug,
            plugin.getLogger()::warning,
            graphSettings.autoBlock(),
            new TrainCartsAutoBlockTrackProbe(access));
    anchorsByNode.forEach(explorer::addNode);

    long startNanos = System.nanoTime();
    int finalMissingAnchors = missingAnchors;
    RailGraphEdgeExploreJob job =
        new RailGraphEdgeExploreJob(
            plugin,
            explorer,
            "refresh",
            nodes.size(),
            anchorsByNode.size(),
            missingAnchors,
            tickBudgetMs,
            // 收尾结束（含交给后台再回来）时由收尾自己解锁本世界的建图任务。
            done ->
                startRefreshSwitch(
                    sender,
                    world,
                    loaded,
                    stale,
                    done,
                    finalMissingAnchors,
                    startNanos,
                    locale,
                    jobs.get(worldId),
                    source),
            exploreFailed(sender, worldId, locale));
    sender.sendMessage(
        Component.text("快速刷新模式: 从存储加载 " + nodes.size() + " 个节点，开始边探索...", NamedTextColor.YELLOW));
    return Optional.of(job);
  }

  /** 刷新复用探索阶段捕获的不可变边，读库、合并、编码与写库均不占用主线程。 */
  void startRefreshSwitch(
      CommandSender sender,
      World world,
      List<RailNodeRecord> loaded,
      List<RailNodeRecord> stale,
      NodeToNodeEdgeExplorer explorer,
      int missingAnchors,
      long startNanos,
      LocaleManager locale,
      RailGraphBuildTask task,
      TrackSourceStamp source) {
    UUID worldId = world.getUID();
    List<RailNodeRecord> nodes = signNodes(withoutNodes(loaded, stale));
    Map<EdgeId, ExploredRailEdge> explored = explorer.getExploredEdges();
    Map<RailFootprintCell, String> geometry = explorer.trackGeometry();
    new GraphSwitch<BuildInput, Optional<RefreshPlan>>(world, task, sender, locale, "调度图快速刷新收尾") {
      @Override
      BuildInput capture() {
        return buildInput(world, source);
      }

      @Override
      Optional<RefreshPlan> compute(BuildInput input) {
        var stored = input.read();
        if (!stored.signs().equals(Set.copyOf(loaded))) {
          return Optional.empty();
        }
        var fresh = RailGraphBuildJob.buildGraph(worldId, nodes, explored, geometry);
        return Optional.of(RefreshPlan.compute(input, stored, nodes, fresh));
      }

      @Override
      void apply(Optional<RefreshPlan> checked) {
        if (checked.isEmpty()
            || graphProvider().railNodes().revision(worldId)
                != checked.get().publication().delta().before().currentRevision()) {
          sender.sendMessage(locale.component("command.graph.refresh.nodes-changed"));
          return;
        }
        var plan = checked.get();
        submitGraph(
            sender,
            world,
            locale,
            task,
            plan.publication(),
            source,
            Submission.BUILD,
            () ->
                reportRefresh(
                    sender, world, stale, plan, explorer, missingAnchors, startNanos, locale),
            ignored -> {});
      }
    }.start();
  }

  /** 缺锚点时保留旧区间，已明确作废的节点不再带回。 */
  private record RefreshPlan(Publication publication, RailGraph explored, int preservedEdges) {
    static RefreshPlan compute(
        BuildInput input, GraphDelta.Stored stored, List<RailNodeRecord> nodes, RailGraph fresh) {
      var existing = input.base(stored);
      RailGraph finalGraph = fresh;
      int preservedEdges = 0;
      if (existing.isPresent()) {
        Set<NodeId> currentNodes = new HashSet<>();
        nodes.forEach(node -> currentNodes.add(node.nodeId()));
        RailGraphMerger.MergeResult merge =
            RailGraphMerger.upsert(
                RailGraphMerger.retainNodes(existing.get(), currentNodes), fresh);
        finalGraph = merge.graph();
        preservedEdges = Math.max(0, merge.totalEdges() - fresh.edges().size());
      }
      finalGraph = markRefreshInterlockingCatalogIncomplete(finalGraph);

      return new RefreshPlan(
          input.prepare(stored, buildResult(input.world(), finalGraph), Optional.of(fresh)),
          fresh,
          preservedEdges);
    }
  }

  private void reportRefresh(
      CommandSender sender,
      World world,
      List<RailNodeRecord> stale,
      RefreshPlan plan,
      NodeToNodeEdgeExplorer explorer,
      int missingAnchors,
      long startNanos,
      LocaleManager locale) {
    long tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    var result = plan.publication().result();
    var finalGraph = result.graph();
    var finalNodes = result.nodes();
    int preservedEdges = plan.preservedEdges();
    syncSignNodeRegistry(world, finalNodes);
    scheduleStationAutoSync(world, finalNodes);
    reportRemovedStaleSwitchers(sender, stale, locale);

    sender.sendMessage(
        locale.component(
            "command.graph.build.success",
            Map.of(
                "world",
                world.getName(),
                "nodes",
                String.valueOf(finalGraph.nodes().size()),
                "edges",
                String.valueOf(finalGraph.edges().size()),
                "took_ms",
                String.valueOf(tookMs))));
    if (missingAnchors > 0) {
      sender.sendMessage(
          Component.text(
              "提示: " + missingAnchors + " 个节点未找到锚点（可能在未加载区块），保留了 " + preservedEdges + " 条现有边",
              NamedTextColor.YELLOW));
    }
    sender.sendMessage(locale.component("command.graph.refresh.coverage-incomplete"));
    reportUnterminatedDirections(sender, world, explorer.unterminatedDirections());
    reportMissingSwitcherJunctions(sender, world, explorer.missingSwitcherJunctions());
    reportAutoBlockShortfalls(
        sender,
        world,
        () -> AutoBlockShortfallReport.collect(explorer.getExploredEdges(), plan.explored()));
    announceGraphToTrainCarts(world);
    sender.sendMessage(locale.component("command.graph.build.reroute-hint"));
  }

  /**
   * 先核对库里的道岔节点，再继续 refresh/extend。
   *
   * <p>核对按需分批异步加载区块（见 {@link SwitcherNodeAudit}），期间占住本世界的建图任务位；完成后在主线程报告未核对的数量，再把核对结果交给 {@code
   * then}。核对本身不改库：作废的道岔节点由 refresh 随新图一起写掉，extend 遇到则拒绝。{@code then} 返回边探索任务时原位换上并启动，返回空则释放任务位。
   */
  private void auditSwitchersThen(
      CommandSender sender,
      World world,
      int tickBudgetMs,
      LocaleManager locale,
      String phase,
      List<RailNodeRecord> loaded,
      java.util.function.Function<SwitcherNodeAudit.Result, Optional<RailGraphEdgeExploreJob>>
          then) {
    UUID worldId = world.getUID();
    TrainCartsRailBlockAccess access = new TrainCartsRailBlockAccess(world);
    SwitcherNodeAudit audit =
        new SwitcherNodeAudit(
            loaded,
            SwitcherNodeAudit.bukkitChunks(world, plugin),
            access::hasOnlyConditionalSwitchers,
            CONCURRENT_CHUNK_LOADS,
            SWITCHER_AUDIT_MAX_CHUNKS);
    SwitcherAuditJob job =
        new SwitcherAuditJob(
            plugin,
            audit,
            phase,
            loaded.size(),
            tickBudgetMs,
            (self, result) -> {
              try {
                if (!result.unverified().isEmpty()) {
                  sender.sendMessage(
                      locale.component(
                          "command.graph.switcher-audit.unverified",
                          Map.of("count", String.valueOf(result.unverified().size()))));
                }
                Optional<RailGraphEdgeExploreJob> next = then.apply(result);
                if (next.isPresent() && jobs.replace(worldId, self, next.get())) {
                  next.get().start();
                } else {
                  jobs.remove(worldId, self);
                }
              } catch (RuntimeException ex) {
                jobs.remove(worldId, self);
                sender.sendMessage(failureMessage(locale, ex));
              }
            },
            exploreFailed(sender, worldId, locale));
    if (jobs.putIfAbsent(worldId, job) != null) {
      audit.close();
      sender.sendMessage(locale.component("command.graph.build.running"));
      return;
    }
    job.start();
  }

  /** 去掉自动闭塞点，只留牌子节点（含道岔、传送门）。 */
  private static List<RailNodeRecord> signNodes(List<RailNodeRecord> nodes) {
    return nodes.stream().filter(node -> node.nodeType() != NodeType.AUTO_BLOCK).toList();
  }

  private static List<RailNodeRecord> withoutNodes(
      List<RailNodeRecord> nodes, List<RailNodeRecord> removed) {
    if (removed.isEmpty()) {
      return nodes;
    }
    Set<NodeId> ids = new HashSet<>();
    removed.forEach(node -> ids.add(node.nodeId()));
    return nodes.stream().filter(node -> !ids.contains(node.nodeId())).toList();
  }

  /** 刷新写库成功后，告知随新图一起从节点表去掉的作废道岔节点。 */
  private void reportRemovedStaleSwitchers(
      CommandSender sender, List<RailNodeRecord> stale, LocaleManager locale) {
    if (stale.isEmpty()) {
      return;
    }
    for (RailNodeRecord node : stale) {
      plugin
          .getLogger()
          .warning("道岔 " + node.nodeId().value() + " 的牌子已改为写条件或 tag 的道岔（不进调度图），已随刷新从库中移除该节点");
    }
    sender.sendMessage(
        locale.component(
            "command.graph.refresh.stale-switchers-removed",
            Map.of("count", String.valueOf(stale.size()))));
  }

  /**
   * 增量增补：把库里有、图里还没有的节点牌子补进图，只往从未探索过的轨道方向走，不改动任何已有区间。
   *
   * <p>新牌子落在已有区间中间、新轨道接进已有区间中间、新轨道上有没挂牌子的道岔、有节点被拆或换了位置时都拒绝，提示用 build。 区块必须已加载（新轨道附近要有人）。
   */
  private void handleExtend(
      CommandSender sender, World world, int tickBudgetMs, LocaleManager locale) {
    UUID worldId = world.getUID();
    RailGraphService service = plugin.getRailGraphService();
    TrackSourceStamp source;
    try {
      source = service.captureTrackSource(worldId);
    } catch (TrackSourceChangedException changed) {
      reportTrackSourceChanged(sender, locale, changed);
      return;
    }
    Optional<RailGraph> served =
        service.getSnapshot(world).map(RailGraphService.RailGraphSnapshot::graph);
    if (served.isEmpty()) {
      sender.sendMessage(locale.component("command.graph.extend.no-graph"));
      return;
    }
    loadAuditNodes(
        sender,
        world,
        locale,
        source,
        loaded ->
            auditSwitchersThen(
                sender,
                world,
                tickBudgetMs,
                locale,
                "extend",
                loaded,
                audit -> {
                  if (!audit.stale().isEmpty()) {
                    sender.sendMessage(
                        locale.component(
                            "command.graph.extend.stale-switchers",
                            Map.of("count", String.valueOf(audit.stale().size()))));
                    return Optional.empty();
                  }
                  return startExtendExploration(
                      sender, world, tickBudgetMs, locale, loaded, source);
                }));
  }

  /**
   * 道岔核对完之后的增补：规划新节点、建边探索任务（由调用方登记并启动）。
   *
   * <p>核对出作废道岔节点时调用方已拒绝：正在用的图里还有这些节点，增补只往从未探索过的方向走，消不掉它们；须 refresh 或 build。
   */
  private Optional<RailGraphEdgeExploreJob> startExtendExploration(
      CommandSender sender,
      World world,
      int tickBudgetMs,
      LocaleManager locale,
      List<RailNodeRecord> stored,
      TrackSourceStamp source) {
    UUID worldId = world.getUID();
    plugin.getRailGraphService().validateTrackSource(worldId, source);
    Optional<RailGraph> served =
        plugin
            .getRailGraphService()
            .getSnapshot(world)
            .map(RailGraphService.RailGraphSnapshot::graph);
    if (served.isEmpty()) {
      sender.sendMessage(locale.component("command.graph.extend.no-graph"));
      return Optional.empty();
    }
    RailGraph base = served.get();
    TrainCartsRailBlockAccess access = new TrainCartsRailBlockAccess(world);
    RailGraphExtension.Planned planned = RailGraphExtension.plan(base, stored);
    if (planned.refusal().isPresent()) {
      sendExtendRefusal(sender, locale, planned.refusal().get());
      return Optional.empty();
    }

    ConfigManager.GraphSettings graphSettings = plugin.getConfigManager().current().graphSettings();
    int signAnchorRadius = graphSettings.signAnchorSearchRadius();
    int switcherAnchorRadius = graphSettings.switcherAnchorSearchRadius();
    java.util.function.ToIntFunction<NodeType> radiusFor =
        type -> RailGraphBuildJob.anchorRadius(type, signAnchorRadius, switcherAnchorRadius);
    Map<NodeId, Set<RailBlockPos>> newAnchors = new HashMap<>();
    Map<RailBlockPos, NodeId> newAnchorIndex = new HashMap<>();
    Set<NodeId> newSwitcherIds = new HashSet<>();
    for (RailNodeRecord node : planned.newNodes()) {
      if (node.nodeType() == NodeType.SWITCHER) {
        newSwitcherIds.add(node.nodeId());
      }
      Set<RailBlockPos> anchors =
          access.findNodeRailAnchors(
              new RailBlockPos(node.x(), node.y(), node.z()),
              node.nodeType(),
              radiusFor.applyAsInt(node.nodeType()));
      if (anchors.isEmpty()) {
        sendExtendRefusal(
            sender, locale, "节点 " + node.nodeId().value() + " 附近找不到轨道（区块未加载？）；请靠近新轨道重试");
        return Optional.empty();
      }
      newAnchors.put(node.nodeId(), anchors);
      anchors.forEach(anchor -> newAnchorIndex.put(anchor, node.nodeId()));
    }
    RailInterlockingState state =
        base instanceof RailGraphInterlockingSupport support
            ? support.interlockingState()
            : RailInterlockingState.unavailable();
    Optional<String> explored = RailGraphExtension.checkUnexplored(state, newAnchors);
    if (explored.isPresent()) {
      sendExtendRefusal(sender, locale, explored.get());
      return Optional.empty();
    }

    RailGraphExtension.AnchorLookup lookup =
        new RailGraphExtension.AnchorLookup(
            newAnchorIndex,
            base.nodes(),
            node ->
                access.findNodeRailAnchors(
                    new RailBlockPos(
                        node.worldPosition().getBlockX(),
                        node.worldPosition().getBlockY(),
                        node.worldPosition().getBlockZ()),
                    node.type(),
                    radiusFor.applyAsInt(node.type())),
            state,
            Math.max(signAnchorRadius, switcherAnchorRadius));
    NodeToNodeEdgeExplorer explorer =
        new NodeToNodeEdgeExplorer(
            world,
            lookup,
            newSwitcherIds,
            EdgeExploreMode.NODE_TO_NODE_MAX_DISTANCE,
            plugin.getLoggerManager()::debug,
            plugin.getLogger()::warning);
    newAnchors.forEach(explorer::addNode);

    long startNanos = System.nanoTime();
    RailGraphEdgeExploreJob job =
        new RailGraphEdgeExploreJob(
            plugin,
            explorer,
            "extend",
            planned.newNodes().size(),
            newAnchors.size(),
            0,
            tickBudgetMs,
            done -> {
              // 交给收尾（含后台合并）后由收尾结束时自己解锁本世界的建图任务。
              RailGraphBuildTask self = jobs.get(worldId);
              boolean handedOff = false;
              try {
                handedOff =
                    finishExtend(
                        sender,
                        world,
                        base,
                        planned.newNodes(),
                        done,
                        lookup,
                        access,
                        startNanos,
                        locale,
                        self,
                        source);
              } finally {
                if (!handedOff) {
                  jobs.remove(worldId);
                }
              }
            },
            exploreFailed(sender, worldId, locale));
    sender.sendMessage(
        locale.component(
            "command.graph.extend.started",
            Map.of("nodes", String.valueOf(planned.newNodes().size()))));
    return Optional.of(job);
  }

  /**
   * 增补收尾（主线程）：核验新区间（要读世界里的道岔），再把合并、受影响资源与运维限速的核算交给后台线程——它们只读不可变的图，大网上要算全网足迹；
   * 主线程核验占用，后台提交后回主线程激活（{@link #completeExtend}）。期间调度图被换过就拒绝（新区间是对着旧图核验的），任务被取消就不再激活。
   *
   * @param task 本世界登记的这次增补任务；交给收尾后由收尾结束时移出
   * @return 是否已交给收尾（{@link GraphSwitch}）；为 false 时已回显拒绝，由调用方移出任务
   */
  private boolean finishExtend(
      CommandSender sender,
      World world,
      RailGraph base,
      List<RailNodeRecord> newNodes,
      NodeToNodeEdgeExplorer explorer,
      RailGraphExtension.AnchorLookup lookup,
      TrainCartsRailBlockAccess access,
      long startNanos,
      LocaleManager locale,
      RailGraphBuildTask task,
      TrackSourceStamp source) {
    UUID worldId = world.getUID();
    RailGraphService service = plugin.getRailGraphService();
    try {
      service.validateTrackSource(worldId, source);
    } catch (TrackSourceChangedException changed) {
      reportTrackSourceChanged(sender, locale, changed);
      return false;
    }
    if (service.getSnapshot(world).map(RailGraphService.RailGraphSnapshot::graph).orElse(null)
        != base) {
      sendExtendRefusal(sender, locale, "增补期间调度图被更新过；请重试");
      return false;
    }
    Map<NodeId, RailNode> nodesById = new HashMap<>();
    base.nodes().forEach(node -> nodesById.put(node.id(), node));
    List<RailNode> newRailNodes = new ArrayList<>();
    for (RailNodeRecord record : newNodes) {
      SignRailNode node =
          new SignRailNode(
              record.nodeId(),
              record.nodeType(),
              new Vector(record.x(), record.y(), record.z()),
              record.trainCartsDestination(),
              record.waypointMetadata(),
              record.doorDirection());
      newRailNodes.add(node);
      nodesById.put(node.id(), node);
    }
    RailGraphExtension.Verified verified =
        RailGraphExtension.verify(
            explorer.getExploredEdges(),
            explorer.hasCompleteFootprintEvidence(),
            pos -> access.junctionCount(pos) >= 3 && lookup.get(pos) == null,
            nodesById);
    if (verified.refusal().isPresent()) {
      sendExtendRefusal(sender, locale, verified.refusal().get());
      return false;
    }
    Map<RailFootprintCell, String> geometry = explorer.trackGeometry();
    Set<EdgeId> explored = Set.copyOf(explorer.getExploredEdges().keySet());
    new GraphSwitch<BuildInput, ExtendPlan>(world, task, sender, locale, "调度图增补收尾") {
      @Override
      BuildInput capture() {
        if (currentGraph(service, world) != base) {
          throw new IllegalStateException("增补期间调度图被更新过，请重试");
        }
        return buildInput(world, source);
      }

      @Override
      ExtendPlan compute(BuildInput input) {
        return ExtendPlan.compute(input, base, newRailNodes, verified, geometry, explored);
      }

      @Override
      void apply(ExtendPlan plan) {
        completeExtend(sender, world, task, plan, explorer, startNanos, locale, source);
      }

      @Override
      void failed(Throwable ex) {
        plugin.getLogger().warning("调度图增补收尾失败: " + ex);
        sendExtendRefusal(sender, locale, "增补收尾出错：" + ex.getMessage());
      }
    }.start();
    return true;
  }

  /** 增补只允许增加区间。后台预先计算受影响的资源和会失效的限速，仍按增补专用条件激活。 */
  private record ExtendPlan(
      Publication publication,
      int addedNodes,
      int addedEdges,
      Set<OccupancyResource> changed,
      Set<String> changedComponentKeys,
      Set<EdgeId> captured) {
    static ExtendPlan compute(
        BuildInput input,
        RailGraph base,
        List<RailNode> newRailNodes,
        RailGraphExtension.Verified verified,
        Map<RailFootprintCell, String> geometry,
        Set<EdgeId> explored) {
      RailGraph appended =
          RailTrackGeometries.captured(
              RailGraphMerger.append(base, newRailNodes, verified.edges(), verified.footprints()),
              geometry,
              explored);
      var stored = input.read();
      var result = buildResult(input.world(), appended);
      if (storedNodesDiffer(stored.signs(), result.nodes())) {
        throw new IllegalStateException("增补期间节点牌子有增删或移动，请重试");
      }
      var publication = input.prepare(stored, result, Optional.empty());
      List<NodeId> newIds = newRailNodes.stream().map(RailNode::id).toList();
      if (publication.delta().current().writes() != 0) {
        throw new IllegalStateException("增补期间节点内容已变化，请重试");
      }
      return new ExtendPlan(
          publication,
          newRailNodes.size(),
          verified.edges().size(),
          RailGraphExtension.changedResources(base, appended, newIds),
          RailGraphExtension.changedComponentKeys(base, appended, newIds),
          explored.stream()
              .filter(
                  edge -> {
                    var credential = appended.trackGeometry().get(edge);
                    return credential != null && !credential.cells().isEmpty();
                  })
              .collect(Collectors.toUnmodifiableSet()));
    }
  }

  /** 增补收尾的后半（主线程）：核验期间图与牌子没变、受影响资源空闲，再提交后台写库并安排激活。 */
  private void completeExtend(
      CommandSender sender,
      World world,
      RailGraphBuildTask task,
      ExtendPlan plan,
      NodeToNodeEdgeExplorer explorer,
      long startNanos,
      LocaleManager locale,
      TrackSourceStamp source) {
    var publication = plan.publication();
    var input = publication.input();
    var result = publication.result();
    checkInput(input, source);
    Optional<String> busy = findHeldResource(plan.changed());
    if (busy.isPresent()) {
      sendExtendRefusal(sender, locale, busy.get());
      return;
    }
    try {
      input.service().validateComponentCautions(input.world(), plan.changedComponentKeys());
    } catch (IllegalArgumentException ex) {
      sendExtendRefusal(sender, locale, ex.getMessage());
      return;
    }
    new GraphWrite(
        sender,
        world,
        locale,
        input.provider(),
        source,
        result,
        publication.prepared(),
        publication.delta(),
        plan.captured()) {
      @Override
      void validatePublication() {
        input.service().validateComponentCautions(input.world(), plan.changedComponentKeys());
        findHeldResource(plan.changed())
            .ifPresent(
                reason -> {
                  throw new IllegalStateException(reason);
                });
      }

      @Override
      void install(Instant builtAt) {
        input
            .service()
            .putVerifiedAppendSnapshot(world, publication.prepared(), builtAt, plan.captured());
      }

      @Override
      void activated(int blockedEdges) {
        reportExtended(sender, world, plan, explorer, startNanos, locale, blockedEdges);
      }
    }.start(task);
  }

  private void reportExtended(
      CommandSender sender,
      World world,
      ExtendPlan plan,
      NodeToNodeEdgeExplorer explorer,
      long startNanos,
      LocaleManager locale,
      int pendingRebuild) {
    var appended = plan.publication().result().graph();
    var finalNodes = plan.publication().result().nodes();
    syncSignNodeRegistry(world, finalNodes);
    scheduleStationAutoSync(world, finalNodes);

    long tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    sender.sendMessage(
        locale.component(
            "command.graph.extend.success",
            Map.of(
                "world",
                world.getName(),
                "added_nodes",
                String.valueOf(plan.addedNodes()),
                "added_edges",
                String.valueOf(plan.addedEdges()),
                "nodes",
                String.valueOf(appended.nodes().size()),
                "edges",
                String.valueOf(appended.edges().size()),
                "took_ms",
                String.valueOf(tookMs))));
    reportPendingRebuild(sender, locale, pendingRebuild);
    reportUnterminatedDirections(sender, world, explorer.unterminatedDirections());
    reportMissingSwitcherJunctions(sender, world, explorer.missingSwitcherJunctions());
    validateRoutesAfterBuild(sender, world, appended);
    announceGraphToTrainCarts(world);
    sender.sendMessage(locale.component("command.graph.build.reroute-hint"));
  }

  /** 建图后把节点告诉 TrainCarts：出错不影响建图本身，发车时还有兜底。 */
  private void announceGraphToTrainCarts(World world) {
    try {
      plugin
          .getRailGraphService()
          .getSnapshot(world)
          .ifPresent(
              snapshot ->
                  org.fetarute.fetaruteTCAddon.dispatcher.sign.TrainCartsPathNodes.afterGraphBuild(
                      world,
                      snapshot.graph().nodes(),
                      org.fetarute.fetaruteTCAddon.dispatcher.graph.build.VirtualSignRails.of(
                          world, plugin.getLogger()::warning)));
    } catch (RuntimeException | LinkageError ex) {
      plugin.getLogger().warning("建图后通知 TrainCarts 登记节点失败: " + ex);
    }
  }

  /** 变了键的旧资源里，第一个正被占用或有列车排队的；都空闲时为空。 */
  private Optional<String> findHeldResource(Set<OccupancyResource> changed) {
    if (changed.isEmpty()) {
      return Optional.empty();
    }
    var occupancy = plugin.getOccupancyManager();
    if (occupancy == null) {
      return Optional.of("占用管理器未就绪，无法核验受影响的占用；请稍后重试");
    }
    for (var claim : occupancy.snapshotClaims()) {
      if (changed.contains(claim.resource())) {
        return Optional.of(
            "列车 "
                + claim.trainName()
                + " 正占用 "
                + claim.resource().key()
                + "，换图会改变这里的占用资源；请等列车离开后重试");
      }
    }
    if (occupancy
        instanceof
        org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyQueueSupport
        queues) {
      for (var queue : queues.snapshotQueues()) {
        if (changed.contains(queue.resource()) && !queue.entries().isEmpty()) {
          return Optional.of("有列车正在 " + queue.resource().key() + " 排队，换图会改变这里的占用资源；请等排队清空后重试");
        }
      }
    }
    return Optional.empty();
  }

  private static void sendExtendRefusal(CommandSender sender, LocaleManager locale, String reason) {
    sender.sendMessage(locale.component("command.graph.extend.refused", Map.of("reason", reason)));
  }

  /** 后台核对增补过程中是否有牌子新增、拆除或移动。 */
  static boolean storedNodesDiffer(
      Collection<RailNodeRecord> stored, Collection<RailNodeRecord> expected) {
    return !nodePositions(stored).equals(nodePositions(expected));
  }

  private static Map<NodeId, RailBlockPos> nodePositions(Collection<RailNodeRecord> nodes) {
    Map<NodeId, RailBlockPos> positions = new HashMap<>();
    for (RailNodeRecord node : nodes) {
      positions.put(node.nodeId(), new RailBlockPos(node.x(), node.y(), node.z()));
    }
    return positions;
  }

  private static void reportPendingRebuild(
      CommandSender sender, LocaleManager locale, int blockedEdges) {
    if (blockedEdges > 0) {
      sender.sendMessage(
          locale.component(
              "command.graph.build.pending-rebuild-remaining",
              Map.of("count", String.valueOf(blockedEdges))));
    }
  }

  /** 原本失效的世界换上了与牌子一致的新图：告诉收到过失效告警的管理员。 */
  private void notifyRecovered(World world, boolean wasStale) {
    GraphStaleNotifier notifier = plugin.getGraphStaleNotifier();
    if (wasStale
        && notifier != null
        && plugin.getRailGraphService().getStaleState(world).isEmpty()) {
      notifier.onRecovered(world);
    }
  }

  /**
   * 把快速刷新结果的稀疏联锁目录整体降级为不完整（足迹保留，供写库与之后的完整 build 合并）。
   *
   * <p>refresh 跳过沿轨道的连通发现与区块加载，即使所有节点 anchor 当前可见，也无法证明中间区块、新增分支和 edge universe
   * 已被完整观察。降级必须发生在旧图与本轮结果合并之后，防止未认证的局部结果冒充完整目录；普通轨道不会因此写入持久化或常驻索引。
   */
  static RailGraph markRefreshInterlockingCatalogIncomplete(RailGraph graph) {
    return RailGraphMerger.markInterlockingCatalogIncomplete(graph);
  }

  private static Component mergeBuildMessage(
      LocaleManager locale, RailGraphMerger.MergeResult merge) {
    String action =
        switch (merge.action()) {
          case APPEND -> "append";
          case UPSERT -> "upsert";
          case REPLACE_EDGES -> "replace";
        };
    return locale.component(
        "command.graph.build.merged",
        Map.of(
            "action",
            action,
            "removed_edges",
            String.valueOf(merge.removedEdges()),
            "total_nodes",
            String.valueOf(merge.totalNodes()),
            "total_edges",
            String.valueOf(merge.totalEdges())));
  }

  /**
   * 将内存图转换为可持久化的节点记录列表。
   *
   * <p>注意：这里会按 nodeId 排序，确保签名计算/持久化输出稳定（deterministic），避免因迭代顺序不稳定导致的“重复快照”。
   */
  static List<RailNodeRecord> nodeRecordsFromGraph(UUID worldId, RailGraph graph) {
    Objects.requireNonNull(worldId, "worldId");
    Objects.requireNonNull(graph, "graph");
    List<RailNodeRecord> records = new ArrayList<>();
    for (RailNode node : graph.nodes()) {
      if (node == null) {
        continue;
      }
      Vector pos = node.worldPosition();
      records.add(
          new RailNodeRecord(
              worldId,
              node.id(),
              node.type(),
              pos.getBlockX(),
              pos.getBlockY(),
              pos.getBlockZ(),
              node.trainCartsDestination(),
              node.waypointMetadata(),
              node.doorDirection()));
    }
    records.sort(Comparator.comparing(r -> r.nodeId().value()));
    return List.copyOf(records);
  }

  private record AppliedGraphBuild(
      RailGraphBuildResult result, Optional<RailGraphMerger.MergeResult> merge) {
    private AppliedGraphBuild {
      Objects.requireNonNull(result, "result");
      Objects.requireNonNull(merge, "merge");
    }
  }

  private record RouteValidationIssue(String key, Map<String, String> params) {}

  private record RouteValidationEntry(String routeCode, RouteValidationIssue issue) {}

  private record RouteValidationSummary(
      int routesChecked, int routeIssueCount, List<RouteValidationEntry> entries) {}

  /** 只有建图被阻挡时才保存新候选，删除分量须由操作者重新选择和核对。 */
  private enum Submission {
    BUILD,
    ACTIVATE,
    DELETE
  }

  /** 首次投影检查在写库之前。占用冲突时保留探索时的来源和旧图基线，供玩家稍后激活。 写库后由 GraphWrite 在主线程重新检查，期间新出现的占用会触发后台撤回。 */
  private void submitGraph(
      CommandSender sender,
      World world,
      LocaleManager locale,
      RailGraphBuildTask task,
      Publication plan,
      TrackSourceStamp source,
      Submission submission,
      Runnable success,
      java.util.function.Consumer<Boolean> onBlockedOrAborted) {
    var input = plan.input();
    var service = input.service();
    var id = input.world();
    var result = plan.result();
    checkInput(input, source);
    try {
      service.validatePreparedActivation(world, plan.prepared());
    } catch (IllegalStateException blocked) {
      if (submission == Submission.DELETE) {
        throw blocked;
      }
      if (submission == Submission.BUILD) {
        savePendingGraphAsync(
            sender,
            id,
            new PendingRailGraphStore.Candidate(
                result,
                input.builtAt(plan.delta().before()),
                plan.baseSignature(),
                Optional.of(source)),
            locale);
      }
      onBlockedOrAborted.accept(true);
      sender.sendMessage(
          locale.component(
              submission == Submission.ACTIVATE
                  ? "command.graph.pending.still-blocked"
                  : "command.graph.build.activation-blocked"));
      return;
    }
    new GraphWrite(
        sender,
        world,
        locale,
        input.provider(),
        source,
        result,
        plan.prepared(),
        plan.delta(),
        plan.captured()) {
      @Override
      void validatePublication() {
        service.validatePreparedActivation(world, plan.prepared());
      }

      @Override
      void activated(int blockedEdges) {
        clearPendingGraph(id);
        reportPendingRebuild(sender, locale, blockedEdges);
        success.run();
      }

      @Override
      void aborted() {
        onBlockedOrAborted.accept(false);
      }
    }.start(task);
  }

  /** 计算期间切过存储或更改了封锁时，不允许使用旧的差异清单。 */
  private void checkInput(BuildInput input, TrackSourceStamp source) {
    var service = plugin.getRailGraphService();
    service.validateTrackSource(input.world(), source);
    if (service != input.service()
        || input.provider() != graphProvider()
        || input.version() != service.snapshotVersion()) {
      throw new IllegalStateException("建图期间服务或调度图已变化，请重试");
    }
  }

  /** 本次探索采集的几何凭据原样进了新图的区间；局部合并没选这次的走法、凭据被拿掉的不算。 */
  static Set<EdgeId> freshlyCaptured(RailGraph walked, RailGraph result) {
    Set<EdgeId> captured = new HashSet<>();
    walked
        .trackGeometry()
        .forEach(
            (edge, geometry) -> {
              if (!geometry.cells().isEmpty()
                  && geometry.equals(result.trackGeometry().get(edge))) {
                captured.add(edge);
              }
            });
    return Set.copyOf(captured);
  }

  /** 后台线程序列化并写盘候选，结果回主线程告知；同一世界只有最近交出的那份会落盘。 */
  private void savePendingGraphAsync(
      CommandSender sender,
      UUID worldId,
      PendingRailGraphStore.Candidate candidate,
      LocaleManager locale) {
    Long ticket = pendingSaveSequence.incrementAndGet();
    pendingSaveTickets.put(worldId, ticket);
    var scheduler = plugin.getServer().getScheduler();
    try {
      scheduler.runTaskAsynchronously(
          plugin,
          () -> {
            Runnable report;
            try {
              boolean saved =
                  pendingGraphs.save(
                      worldId, candidate, () -> ticket.equals(pendingSaveTickets.get(worldId)));
              report =
                  saved
                      ? () -> sender.sendMessage(locale.component("command.graph.pending.stored"))
                      : () -> {};
            } catch (java.io.IOException | RuntimeException failure) {
              plugin.getLogger().warning("候选图缓存保存失败: " + failure.getMessage());
              String error =
                  failure.getMessage() != null
                      ? failure.getMessage()
                      : failure.getClass().getSimpleName();
              report =
                  () ->
                      sender.sendMessage(
                          locale.component(
                              "command.graph.pending.save-failed", Map.of("error", error)));
            } finally {
              pendingSaveTickets.remove(worldId, ticket);
            }
            try {
              scheduler.runTask(plugin, report);
            } catch (RuntimeException ex) {
              // 插件已停用：回不到主线程，保存失败时日志里已有记录。
            }
          });
    } catch (RuntimeException ex) {
      pendingSaveTickets.remove(worldId, ticket);
      throw new IllegalStateException("候选图缓存保存失败", ex);
    }
  }

  private StorageProvider graphProvider() {
    StorageManager storage = plugin.getStorageManager();
    if (storage == null || !storage.isReady()) {
      throw new IllegalStateException("调度图存储未就绪");
    }
    return storage.provider().orElseThrow(() -> new IllegalStateException("调度图存储不可用"));
  }

  /** 删除候选文件，并让还在后台的保存作废，免得清理之后又写出旧候选。 */
  private void clearPendingGraph(UUID worldId) {
    pendingSaveTickets.remove(worldId);
    try {
      pendingGraphs.delete(worldId);
    } catch (java.io.IOException ex) {
      plugin.getLogger().warning("清理候选图缓存失败: " + ex.getMessage());
    }
  }

  /** 显示待激活图的节点数、区间数与构建时间（只读候选文件开头的元数据）；debug stick 始终查询生效图。 */
  private void reportPendingGraph(CommandSender sender, World world, LocaleManager locale) {
    try {
      pendingGraphs
          .summary(world.getUID())
          .ifPresent(
              summary ->
                  sender.sendMessage(
                      locale.component(
                          "command.graph.pending.saved",
                          Map.of(
                              "nodes",
                              String.valueOf(summary.nodeCount()),
                              "edges",
                              String.valueOf(summary.edgeCount()),
                              "built_at",
                              summary.builtAt().toString()))));
    } catch (java.io.IOException ex) {
      sender.sendMessage(
          locale.component("command.graph.pending.failed", Map.of("error", ex.getMessage())));
    }
  }

  /** 重试完整候选的激活，沿用 active claim 校验和先 SQL 后内存的提交顺序；仍被拦下时候选原样保留。 */
  void activatePendingGraph(CommandSender sender, World world, LocaleManager locale) {
    if (world == null) {
      sender.sendMessage(locale.component("command.graph.no-world"));
      return;
    }
    if (jobs.containsKey(world.getUID())) {
      sender.sendMessage(locale.component("command.graph.build.running"));
      return;
    }
    StorageManager storage = plugin.getStorageManager();
    if (storage == null || !storage.isReady() || storage.provider().isEmpty()) {
      sender.sendMessage(locale.component("command.graph.build.storage-not-ready"));
      return;
    }
    UUID id = world.getUID();
    var task = new SwitchTask();
    if (jobs.putIfAbsent(id, task) != null) {
      sender.sendMessage(locale.component("command.graph.build.running"));
      return;
    }
    record Pending(Publication plan, TrackSourceStamp source) {}
    new GraphSwitch<BuildInput, Optional<Pending>>(world, task, sender, locale, "激活候选图") {
      @Override
      BuildInput capture() {
        var service = plugin.getRailGraphService();
        return buildInput(world, service.captureTrackSource(id));
      }

      @Override
      Optional<Pending> compute(BuildInput input) {
        try {
          var pending = pendingGraphs.load(id);
          if (pending.isEmpty()) {
            return Optional.empty();
          }
          var candidate = pending.get();
          var source =
              candidate
                  .sourceStamp()
                  .orElseThrow(() -> new TrackSourceChangedException("候选缺少轨道来源凭据，请重新构建"));
          input.service().validateTrackSource(id, source);
          var stored = input.read();
          if (!candidate.matchesBase(
              input.builtAt(stored),
              RailGraphSignature.signatureForNodes(List.copyOf(stored.signs())))) {
            throw new TrackSourceChangedException("候选图基线已变化");
          }
          return Optional.of(
              new Pending(input.prepare(stored, candidate.result(), Optional.empty()), source));
        } catch (java.io.IOException ex) {
          throw new java.io.UncheckedIOException(ex);
        }
      }

      @Override
      void apply(Optional<Pending> prepared) {
        if (prepared.isEmpty()) {
          sender.sendMessage(locale.component("command.graph.pending.none"));
          return;
        }
        var pending = prepared.get();
        try {
          submitGraph(
              sender,
              world,
              locale,
              task,
              pending.plan(),
              pending.source(),
              Submission.ACTIVATE,
              () -> {
                var nodes = pending.plan().result().nodes();
                syncSignNodeRegistry(world, nodes);
                scheduleStationAutoSync(world, nodes);
                sender.sendMessage(locale.component("command.graph.pending.activated"));
              },
              ignored -> {});
        } catch (RuntimeException ex) {
          failed(ex);
        }
      }

      @Override
      void failed(Throwable ex) {
        if (ex instanceof TrackSourceChangedException) {
          sender.sendMessage(locale.component("command.graph.pending.outdated"));
        } else {
          plugin.getLogger().warning("候选调度图激活失败: " + ex);
          sender.sendMessage(
              locale.component("command.graph.pending.failed", Map.of("error", ex.toString())));
        }
      }
    }.start();
  }

  /**
   * 从存储后端删除指定世界的调度图快照。
   *
   * @return 存储中是否存在该世界的快照记录（用于命令提示“没有可删的快照”）
   */
  private boolean deleteGraphFromStorage(World world, boolean hard) {
    StorageProvider provider = graphProvider();
    UUID worldId = world.getUID();
    return provider
        .transactionManager()
        .execute(
            () -> {
              boolean existed = provider.railGraphSnapshots().findByWorld(worldId).isPresent();
              provider.railEdges().deleteWorld(worldId);
              provider.railSnapshotNodes().deleteWorld(worldId);
              provider.railPendingRebuildCells().deleteWorld(worldId);
              provider.railInterlockingSnapshots().delete(worldId);
              provider.railGraphSnapshots().delete(worldId);
              if (hard) {
                provider.railNodes().deleteWorld(worldId);
                provider.railEdgeOverrides().deleteWorld(worldId);
              }
              return existed;
            });
  }

  private static int flagValue(Integer value, int fallback) {
    return value != null ? value : fallback;
  }

  /**
   * HERE 构建的起始轨道：TCC 选中的轨道，否则附近节点牌子挂的轨道，否则脚下的轨道。
   *
   * @return 起始轨道；找不到时已向玩家说明原因并返回空集合
   */
  private Set<RailBlockPos> resolveSeedRails(
      Player player, boolean useTcc, int signAnchorRadius, LocaleManager locale) {
    TrainCartsRailBlockAccess railAccess = new TrainCartsRailBlockAccess(player.getWorld());
    if (useTcc) {
      Optional<RailBlockPos> selected = TccSelectionResolver.findSelectedRailBlock(player);
      // TCC 选中位置不一定就是可遍历的轨道方块（自定义轨道可能映射到相邻方块）：先精确匹配，再小半径兜底。
      Set<RailBlockPos> rails =
          selected.map(pos -> railAccess.findNearestRailBlocks(pos, 0)).orElse(Set.of());
      if (rails.isEmpty() && selected.isPresent()) {
        rails = railAccess.findNearestRailBlocks(selected.get(), signAnchorRadius);
      }
      if (rails.isEmpty()) {
        player.sendMessage(locale.component("command.graph.build.no-tcc-selection"));
      }
      return rails;
    }
    var nearbyNode = findNearbyNodeSign(player, 4);
    Set<RailBlockPos> rails =
        nearbyNode
            .map(
                node ->
                    railAccess.findNodeRailAnchors(
                        new RailBlockPos(node.x(), node.y(), node.z()),
                        node.nodeType(),
                        signAnchorRadius))
            .orElseGet(
                () ->
                    railAccess.findNearestRailBlocks(
                        new RailBlockPos(
                            player.getLocation().getBlockX(),
                            player.getLocation().getBlockY(),
                            player.getLocation().getBlockZ()),
                        signAnchorRadius));
    if (rails.isEmpty()) {
      player.sendMessage(locale.component("command.graph.build.no-start-node"));
    }
    return rails;
  }

  /**
   * build 与 continue 共用的收尾：与旧图合并、切换前准备交给后台（{@link BuildPlan#compute}），回到主线程核验后激活新图、更新续跑状态、回显结果；
   * 任何结局都把任务从任务表移出（见 {@link GraphSwitch}）。
   *
   * <p>任务在收尾期间被取消时不再激活，只释放结果里暂停的发现会话的区块票（续跑表还在用的不动）；后台合并出错按没切换处理，丢掉续跑状态。
   */
  java.util.function.BiConsumer<
          Optional<RailGraphBuildContinuation>, java.util.function.Supplier<RailGraphBuildOutcome>>
      buildFinished(
          CommandSender sender,
          World world,
          long startNanos,
          LocaleManager locale,
          TrackSourceStamp source) {
    UUID worldId = world.getUID();
    var cacheKey = cacheKey(worldId, sender);
    return (paused, assemble) -> {
      var task = jobs.get(worldId);
      if (task == null) {
        releaseUnusedContinuation(paused);
        return;
      }
      new GraphSwitch<BuildInput, BuildPlan>(world, task, sender, locale, "调度图构建收尾") {
        // 切换前若需重新合并，复用已组装的实测图，不再访问轨道。
        private RailGraphBuildOutcome outcome;

        @Override
        BuildInput capture() {
          return buildInput(world, source);
        }

        @Override
        BuildPlan compute(BuildInput input) {
          if (outcome == null) {
            outcome = assemble.get();
          }
          return BuildPlan.compute(input, outcome.result(), outcome.completion());
        }

        @Override
        void apply(BuildPlan plan) {
          var result = plan.publication().result();
          try {
            submitGraph(
                sender,
                world,
                locale,
                task,
                plan.publication(),
                source,
                Submission.BUILD,
                () -> {
                  keepContinuation();
                  syncSignNodeRegistry(world, result.nodes());
                  scheduleStationAutoSync(world, result.nodes());
                  var applied = new AppliedGraphBuild(result, plan.merge());
                  long tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
                  plugin
                      .getServer()
                      .getScheduler()
                      .runTask(
                          plugin,
                          () ->
                              reportBuildApplied(sender, world, outcome, applied, tookMs, locale));
                },
                blocked -> {
                  if (blocked) {
                    keepContinuation();
                  } else {
                    discardContinuation(cacheKey, paused);
                  }
                });
          } catch (RuntimeException ex) {
            failed(ex);
          }
        }

        private void keepContinuation() {
          replaceContinuation(cacheKey, paused.map(cont -> cont.withSourceStamp(source)));
        }

        @Override
        void failed(Throwable ex) {
          if (ex instanceof IllegalArgumentException && paused.isPresent()) {
            replaceContinuation(cacheKey, paused.map(cont -> cont.withSourceStamp(source)));
          } else {
            discardContinuation(cacheKey, paused);
          }
          super.failed(ex);
        }

        @Override
        void abandoned() {
          releaseUnusedContinuation(paused);
        }
      }.start();
    };
  }

  /** 续跑必须使用首次探索的凭据；缺失、改轨或尚在编辑时丢弃旧探索状态。 */
  TrackSourceStamp validateContinuation(World world, RailGraphBuildContinuation continuation) {
    TrackSourceStamp source =
        continuation
            .sourceStamp()
            .orElseThrow(() -> new TrackSourceChangedException("续跑缺少轨道来源凭据，请从头重新构建"));
    plugin.getRailGraphService().validateTrackSource(world.getUID(), source);
    return source;
  }

  /** 来源失效与占用拦截分别回显，要求重新探索，不能引导激活旧候选。 */
  private void reportTrackSourceChanged(
      CommandSender sender, LocaleManager locale, TrackSourceChangedException changed) {
    sender.sendMessage(
        locale.component("command.graph.build.failed", Map.of("error", changed.getMessage())));
  }

  private void reportBuildApplied(
      CommandSender sender,
      World world,
      RailGraphBuildOutcome outcome,
      AppliedGraphBuild applied,
      long tookMs,
      LocaleManager locale) {
    sender.sendMessage(
        locale.component(
            "command.graph.build.success",
            Map.of(
                "world",
                world.getName(),
                "nodes",
                String.valueOf(applied.result().graph().nodes().size()),
                "edges",
                String.valueOf(applied.result().graph().edges().size()),
                "took_ms",
                String.valueOf(tookMs))));
    applied.merge().ifPresent(merge -> sender.sendMessage(mergeBuildMessage(locale, merge)));
    outcome
        .continuation()
        .ifPresent(
            cont ->
                sender.sendMessage(
                    locale.component(
                        "command.graph.build.paused",
                        Map.of(
                            "pending_chunks",
                            String.valueOf(cont.discoverySession().pendingChunksToLoad())))));
    sendDuplicateNodeIdWarnings(sender, world, applied.result());
    reportUnterminatedDirections(sender, world, outcome.unterminatedDirections());
    reportMissingSwitcherJunctions(sender, world, outcome.result().missingSwitcherJunctions());
    reportAutoBlockShortfalls(sender, world, outcome::autoBlockShortfalls);
    validateRoutesAfterBuild(sender, world, applied.result().graph());
    announceGraphToTrainCarts(world);
    sender.sendMessage(locale.component("command.graph.build.reroute-hint"));
  }

  private java.util.function.Consumer<Throwable> buildFailed(
      CommandSender sender, UUID worldId, LocaleManager locale) {
    return ex -> {
      try {
        plugin.getLogger().warning("调度图构建失败: " + ex.getMessage());
        plugin
            .getServer()
            .getScheduler()
            .runTask(
                plugin,
                () -> {
                  if (ex instanceof IllegalStateException) {
                    sender.sendMessage(locale.component("command.graph.build.no-nodes"));
                    return;
                  }
                  sender.sendMessage(failureMessage(locale, ex));
                });
      } finally {
        jobs.remove(worldId);
      }
    };
  }

  /** refresh 与 extend 的失败回调：只回显异常本身，不像 build 那样把 IllegalStateException 解释成没找到节点。 */
  private java.util.function.Consumer<Throwable> exploreFailed(
      CommandSender sender, UUID worldId, LocaleManager locale) {
    return ex -> {
      try {
        plugin.getLogger().warning("调度图边探索失败: " + ex);
        plugin
            .getServer()
            .getScheduler()
            .runTask(plugin, () -> sender.sendMessage(failureMessage(locale, ex)));
      } finally {
        jobs.remove(worldId);
      }
    };
  }

  /** 激活失败时不留续跑状态：暂停的发现会话持有区块票，留着会一直强制加载这些区块。 */
  private void discardContinuation(
      GraphBuildCacheKey key, Optional<RailGraphBuildContinuation> paused) {
    releaseUnusedContinuation(paused);
    replaceContinuation(key, Optional.empty());
  }

  /** 换上新的续跑状态；被换下、且不是同一个发现会话的旧状态要释放它持有的区块票。 */
  private void replaceContinuation(
      GraphBuildCacheKey key, Optional<RailGraphBuildContinuation> next) {
    RailGraphBuildContinuation previous =
        next.isPresent() ? continuations.put(key, next.get()) : continuations.remove(key);
    if (previous != null
        && (next.isEmpty() || previous.discoverySession() != next.get().discoverySession())) {
      previous.discoverySession().releaseChunkTickets();
    }
  }

  /** 丢弃该世界的全部续跑状态并释放区块票。 */
  private void dropContinuations(UUID worldId) {
    continuations
        .entrySet()
        .removeIf(
            entry -> {
              if (!worldId.equals(entry.getKey().worldId())) {
                return false;
              }
              entry.getValue().discoverySession().releaseChunkTickets();
              return true;
            });
  }

  private World resolveWorld(CommandSender sender) {
    if (sender instanceof Player player) {
      return player.getWorld();
    }
    List<World> worlds = plugin.getServer().getWorlds();
    return worlds.isEmpty() ? null : worlds.get(0);
  }

  private Optional<RailNodeRecord> findNearbyNodeSign(Player player, int radius) {
    Objects.requireNonNull(player, "player");
    if (radius < 0) {
      throw new IllegalArgumentException("radius 不能为负");
    }
    World world = player.getWorld();
    UUID worldId = world.getUID();
    int baseX = player.getLocation().getBlockX();
    int baseY = player.getLocation().getBlockY();
    int baseZ = player.getLocation().getBlockZ();

    RailNodeRecord best = null;
    int bestDist = Integer.MAX_VALUE;

    for (int dy = -2; dy <= 2; dy++) {
      int y = baseY + dy;
      for (int dx = -radius; dx <= radius; dx++) {
        int x = baseX + dx;
        for (int dz = -radius; dz <= radius; dz++) {
          int z = baseZ + dz;
          if (!world.isChunkLoaded(x >> 4, z >> 4)) {
            continue;
          }
          BlockState state = world.getBlockAt(x, y, z).getState();
          if (!(state instanceof Sign sign)) {
            continue;
          }
          Optional<org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition> defOpt =
              NodeSignDefinitionParser.parse(sign);
          if (defOpt.isEmpty()) {
            continue;
          }
          var def = defOpt.get();
          int dist = Math.abs(dx) + Math.abs(dy) + Math.abs(dz);
          if (dist < bestDist) {
            bestDist = dist;
            best =
                new RailNodeRecord(
                    worldId,
                    def.nodeId(),
                    def.nodeType(),
                    sign.getLocation().getBlockX(),
                    sign.getLocation().getBlockY(),
                    sign.getLocation().getBlockZ(),
                    def.trainCartsDestination(),
                    def.waypointMetadata(),
                    def.doorDirection());
          }
        }
      }
    }

    // TCC 节点牌子没有牌子方块，上面扫不到，按注册表里的轨道坐标找。
    SignNodeRegistry registry = plugin.getSignNodeRegistry();
    if (best == null && registry != null) {
      for (SignNodeRegistry.SignNodeInfo info : registry.snapshotInfos().values()) {
        int dx = Math.abs(info.x() - baseX);
        int dy = Math.abs(info.y() - baseY);
        int dz = Math.abs(info.z() - baseZ);
        if (!worldId.equals(info.worldId()) || dx > radius || dy > 2 || dz > radius) {
          continue;
        }
        if (dx + dy + dz < bestDist) {
          bestDist = dx + dy + dz;
          best =
              new RailNodeRecord(
                  worldId,
                  info.definition().nodeId(),
                  info.definition().nodeType(),
                  info.x(),
                  info.y(),
                  info.z(),
                  info.definition().trainCartsDestination(),
                  info.definition().waypointMetadata(),
                  info.definition().doorDirection());
        }
      }
    }

    return Optional.ofNullable(best);
  }

  /**
   * 在图中寻找距离指定坐标最近的节点。
   *
   * <p>用途：{@code /fta graph delete here} 需要先找到玩家附近的一个“种子节点”，再删除其所在的连通分量。
   *
   * <p>注意：这里仅使用节点记录的世界坐标做欧氏距离比较（squared distance）；不做寻路/不访问轨道方块。
   */
  private static Optional<RailNode> findNearestGraphNode(
      RailGraph graph, Vector center, int maxDistanceBlocks) {
    Objects.requireNonNull(graph, "graph");
    Objects.requireNonNull(center, "center");
    if (maxDistanceBlocks <= 0) {
      throw new IllegalArgumentException("maxDistanceBlocks 必须为正数");
    }

    double maxDistanceSquared = maxDistanceBlocks * (double) maxDistanceBlocks;
    RailNode best = null;
    double bestDistanceSquared = Double.POSITIVE_INFINITY;
    for (RailNode node : graph.nodes()) {
      if (node == null) {
        continue;
      }
      Vector nodePos = node.worldPosition();
      if (nodePos == null) {
        continue;
      }
      double dx = nodePos.getX() - center.getX();
      double dy = nodePos.getY() - center.getY();
      double dz = nodePos.getZ() - center.getZ();
      double distanceSquared = dx * dx + dy * dy + dz * dz;
      if (!Double.isFinite(distanceSquared) || distanceSquared > maxDistanceSquared) {
        continue;
      }
      if (distanceSquared < bestDistanceSquared) {
        bestDistanceSquared = distanceSquared;
        best = node;
      }
    }
    return Optional.ofNullable(best);
  }

  private void sendDuplicateNodeIdWarnings(
      CommandSender sender, World world, RailGraphBuildResult result) {
    if (result == null || result.duplicateNodeIds().isEmpty()) {
      return;
    }

    LocaleManager locale = plugin.getLocaleManager();
    int count = result.duplicateNodeIds().size();
    sender.sendMessage(
        locale.component(
            "command.graph.build.duplicate-node-id.header",
            Map.of("count", String.valueOf(count), "world", world.getName())));

    int limit = Math.min(10, count);
    for (int i = 0; i < limit; i++) {
      DuplicateNodeId dup = result.duplicateNodeIds().get(i);
      if (dup == null) {
        continue;
      }
      int showLocations = Math.min(3, dup.occurrences().size());
      net.kyori.adventure.text.Component locations = net.kyori.adventure.text.Component.empty();
      for (int j = 0; j < showLocations; j++) {
        DuplicateNodeId.Occurrence occ = dup.occurrences().get(j);
        if (occ == null) {
          continue;
        }
        String tp = "/tp " + occ.x() + " " + occ.y() + " " + occ.z();
        net.kyori.adventure.text.Component entry =
            net.kyori.adventure.text.Component.text(
                occ.nodeType().name()
                    + " "
                    + occ.x()
                    + " "
                    + occ.y()
                    + " "
                    + occ.z()
                    + (occ.virtualSign() ? " (virtual)" : ""));
        if (sender instanceof Player) {
          entry =
              entry
                  .clickEvent(net.kyori.adventure.text.event.ClickEvent.runCommand(tp))
                  .hoverEvent(
                      net.kyori.adventure.text.event.HoverEvent.showText(
                          net.kyori.adventure.text.Component.text(tp)));
        }
        if (!locations.equals(net.kyori.adventure.text.Component.empty())) {
          locations = locations.append(net.kyori.adventure.text.Component.text(" | "));
        }
        locations = locations.append(entry);
      }
      if (dup.occurrences().size() > showLocations) {
        locations =
            locations.append(
                net.kyori.adventure.text.Component.text(
                    " | +" + (dup.occurrences().size() - showLocations)));
      }

      sender.sendMessage(
          locale.component(
              "command.graph.build.duplicate-node-id.entry",
              net.kyori.adventure.text.minimessage.tag.resolver.TagResolver.builder()
                  .resolver(
                      net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed(
                          "node", dup.nodeId().value()))
                  .resolver(
                      net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.component(
                          "locations", locations))
                  .build()));
    }

    if (count > limit) {
      sender.sendMessage(
          locale.component(
              "command.graph.build.duplicate-node-id.more",
              Map.of("more", String.valueOf(count - limit))));
    }
  }

  /**
   * 汇报按尽头线处理的超距方向。
   *
   * <p>控制台始终写一行完整清单；玩家执行时另在聊天栏列出前 10 条并附可点击传送，便于现场核对该延伸线确实没有 FTA 节点。若其中本应有一条真实区间，它已从图中缺失，
   * 需补节点牌子或截断轨道后重建。
   */
  private void reportUnterminatedDirections(
      CommandSender sender, World world, List<UnterminatedDirection> directions) {
    if (directions == null || directions.isEmpty()) {
      return;
    }
    plugin
        .getLogger()
        .warning(
            "调度图构建：以下探索方向超过上限仍未遇到节点，已按尽头线处理（另一侧视为无 FTA 节点或施工中）: world="
                + world.getName()
                + " "
                + directions.stream()
                    .map(
                        direction ->
                            direction.startNode().value()
                                + "@"
                                + direction.stopPosition().x()
                                + ","
                                + direction.stopPosition().y()
                                + ","
                                + direction.stopPosition().z())
                    .collect(Collectors.joining("; ")));
    if (!(sender instanceof Player)) {
      return;
    }

    LocaleManager locale = plugin.getLocaleManager();
    int count = directions.size();
    sender.sendMessage(
        locale.component(
            "command.graph.build.unterminated.header",
            Map.of("count", String.valueOf(count), "world", world.getName())));
    int limit = Math.min(10, count);
    for (UnterminatedDirection direction : directions.subList(0, limit)) {
      RailBlockPos stop = direction.stopPosition();
      String tp = "/tp " + stop.x() + " " + stop.y() + " " + stop.z();
      Component location =
          Component.text(stop.x() + " " + stop.y() + " " + stop.z())
              .clickEvent(net.kyori.adventure.text.event.ClickEvent.runCommand(tp))
              .hoverEvent(net.kyori.adventure.text.event.HoverEvent.showText(Component.text(tp)));
      sender.sendMessage(
          locale.component(
              "command.graph.build.unterminated.entry",
              net.kyori.adventure.text.minimessage.tag.resolver.TagResolver.builder()
                  .resolver(
                      net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed(
                          "node", direction.startNode().value()))
                  .resolver(
                      net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.component(
                          "location", location))
                  .build()));
    }
    if (count > limit) {
      sender.sendMessage(
          locale.component(
              "command.graph.build.unterminated.more",
              Map.of("more", String.valueOf(count - limit))));
    }
  }

  /**
   * 汇报没挂道岔牌子的 TCC 分岔。
   *
   * <p>控制台始终写一行完整清单；玩家执行时另在聊天栏列出前 10 处，附可点击传送。只是诊断：发不出时记一行日志，不打断后面的收尾。
   */
  private void reportMissingSwitcherJunctions(
      CommandSender sender, World world, List<RailBlockPos> junctions) {
    try {
      sendMissingSwitcherJunctions(sender, world, junctions);
    } catch (RuntimeException ex) {
      plugin.getLogger().warning("调度图构建：缺道岔牌子提示失败: " + ex);
    }
  }

  private void sendMissingSwitcherJunctions(
      CommandSender sender, World world, List<RailBlockPos> junctions) {
    if (junctions == null || junctions.isEmpty()) {
      return;
    }
    plugin
        .getLogger()
        .warning(
            "调度图构建：以下 TCC 分岔没有道岔牌子，TrainCarts 不会在这里按目的地扳道岔: world="
                + world.getName()
                + " "
                + junctions.stream()
                    .map(at -> at.x() + "," + at.y() + "," + at.z())
                    .collect(Collectors.joining("; ")));
    if (!(sender instanceof Player)) {
      return;
    }

    LocaleManager locale = plugin.getLocaleManager();
    int count = junctions.size();
    sender.sendMessage(
        locale.component(
            "command.graph.build.missing-switcher.header",
            Map.of("count", String.valueOf(count), "world", world.getName())));
    int limit = Math.min(10, count);
    for (RailBlockPos at : junctions.subList(0, limit)) {
      String tp = "/tp " + at.x() + " " + at.y() + " " + at.z();
      Component location =
          Component.text(at.x() + " " + at.y() + " " + at.z())
              .clickEvent(net.kyori.adventure.text.event.ClickEvent.runCommand(tp))
              .hoverEvent(net.kyori.adventure.text.event.HoverEvent.showText(Component.text(tp)));
      sender.sendMessage(
          locale.component(
              "command.graph.build.missing-switcher.entry",
              TagResolver.builder().resolver(Placeholder.component("location", location)).build()));
    }
    if (count > limit) {
      sender.sendMessage(
          locale.component(
              "command.graph.build.missing-switcher.more",
              Map.of("more", String.valueOf(count - limit))));
    }
  }

  /**
   * 汇报没按间隔切够自动闭塞点的 TCC 区间。
   *
   * <p>只是诊断：算不出或发不出时记一行日志，不打断后面的收尾（通知 TrainCarts 登记节点等）。
   */
  private void reportAutoBlockShortfalls(
      CommandSender sender,
      World world,
      java.util.function.Supplier<List<AutoBlockShortfallReport>> reports) {
    try {
      sendAutoBlockShortfalls(sender, world, reports.get());
    } catch (RuntimeException ex) {
      plugin.getLogger().warning("调度图构建：自动闭塞少切汇报失败: " + ex);
    }
  }

  /** 控制台始终写一行完整清单；玩家执行时另在聊天栏列出前 10 条，附原因与可点击传送的核对位置。这些区间按较长的闭塞区间运行，前车较远时也会出黄灯。 */
  private void sendAutoBlockShortfalls(
      CommandSender sender, World world, List<AutoBlockShortfallReport> reports) {
    if (reports == null || reports.isEmpty()) {
      return;
    }
    LocaleManager locale = plugin.getLocaleManager();
    plugin
        .getLogger()
        .warning(
            "调度图构建：以下 TCC 区间未按间隔切够自动闭塞点: world="
                + world.getName()
                + " "
                + reports.stream()
                    .map(
                        report ->
                            report.edge().a().value()
                                + "~"
                                + report.edge().b().value()
                                + " len="
                                + report.lengthBlocks()
                                + " wanted="
                                + report.shortfall().wanted()
                                + " placed="
                                + report.shortfall().placed()
                                + " reasons="
                                + autoBlockShortfallReasons(locale, report.shortfall())
                                + report
                                    .shortfall()
                                    .location()
                                    .map(at -> " at=" + at.x() + "," + at.y() + "," + at.z())
                                    .orElse(""))
                    .collect(Collectors.joining("; ")));
    if (!(sender instanceof Player)) {
      return;
    }

    int count = reports.size();
    sender.sendMessage(
        locale.component(
            "command.graph.build.auto-block-shortfall.header",
            Map.of("count", String.valueOf(count), "world", world.getName())));
    int limit = Math.min(10, count);
    for (AutoBlockShortfallReport report : reports.subList(0, limit)) {
      Component location =
          report
              .shortfall()
              .location()
              .map(
                  at -> {
                    String tp = "/tp " + at.x() + " " + at.y() + " " + at.z();
                    return (Component)
                        Component.text(at.x() + " " + at.y() + " " + at.z())
                            .clickEvent(net.kyori.adventure.text.event.ClickEvent.runCommand(tp))
                            .hoverEvent(
                                net.kyori.adventure.text.event.HoverEvent.showText(
                                    Component.text(tp)));
                  })
              .orElse(Component.empty());
      sender.sendMessage(
          locale.component(
              "command.graph.build.auto-block-shortfall.entry",
              TagResolver.builder()
                  .resolver(Placeholder.unparsed("from", report.edge().a().value()))
                  .resolver(Placeholder.unparsed("to", report.edge().b().value()))
                  .resolver(Placeholder.unparsed("length", String.valueOf(report.lengthBlocks())))
                  .resolver(
                      Placeholder.unparsed("wanted", String.valueOf(report.shortfall().wanted())))
                  .resolver(
                      Placeholder.unparsed("placed", String.valueOf(report.shortfall().placed())))
                  .resolver(
                      Placeholder.unparsed(
                          "reasons", autoBlockShortfallReasons(locale, report.shortfall())))
                  .resolver(Placeholder.component("location", location))
                  .build()));
    }
    if (count > limit) {
      sender.sendMessage(
          locale.component(
              "command.graph.build.auto-block-shortfall.more",
              Map.of("more", String.valueOf(count - limit))));
    }
  }

  /** 少切原因的本地化文本，按枚举顺序连起来。 */
  private static String autoBlockShortfallReasons(
      LocaleManager locale, AutoBlockShortfall shortfall) {
    return shortfall.reasons().stream()
        .map(reason -> locale.enumText("command.graph.build.auto-block-shortfall.reason", reason))
        .collect(
            Collectors.joining(locale.text("command.graph.build.auto-block-shortfall.separator")));
  }

  private ItemStack createDebugStick(LocaleManager locale) {
    ItemStack stick = new ItemStack(Material.STICK, 1);
    if (locale == null) {
      return stick;
    }
    ItemMeta meta = stick.getItemMeta();
    if (meta == null) {
      return stick;
    }
    meta.displayName(locale.component("command.graph.debugstick.name"));
    meta.lore(
        List.of(
            locale.component("command.graph.debugstick.lore-1"),
            locale.component("command.graph.debugstick.lore-2"),
            locale.component("command.graph.debugstick.lore-3")));
    meta.getPersistentDataContainer()
        .set(new NamespacedKey(plugin, "graph_debug_stick"), PersistentDataType.BYTE, (byte) 1);
    stick.setItemMeta(meta);
    return stick;
  }
}
