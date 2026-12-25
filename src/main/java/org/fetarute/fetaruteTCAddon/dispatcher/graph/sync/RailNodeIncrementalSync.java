package org.fetarute.fetaruteTCAddon.dispatcher.graph.sync;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.PendingRebuildCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService.RailGraphSnapshot;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService.RailGraphStaleState;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphSignature;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailGraphSnapshotRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailGraphSnapshotRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeStorageSynchronizer;
import org.fetarute.fetaruteTCAddon.storage.StorageManager;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;

/**
 * rail_nodes 增量同步：在建牌/拆牌时按单节点 upsert/delete 更新存储，并在节点集合变化时标记旧图失效。
 *
 * <p>写入来自节点牌子（waypoint/autostation/depot）的建牌与拆牌；道岔节点只在建图时写入，这里只负责删除——道岔牌子改成写条件或 tag 的道岔时，由 {@link
 * org.fetarute.fetaruteTCAddon.dispatcher.sign.SwitcherSignChangeListener}
 * 经此删掉库里的道岔节点。轨道拓扑/边变化仍需运维执行 /fta graph build 或 refresh。
 *
 * <p>失效时旧图都继续在用，只是程度不同：变化的节点没有交路在用（{@link GraphNodeUsage}）时只打标记；有交路在用时把变化处记为待重建 （{@link
 * org.fetarute.fetaruteTCAddon.dispatcher.graph.PendingRebuildCell}），只封锁那里的区间；定位不到变化处（相连区间的足迹没进方块索引等）时旧图移出内存。
 * 都会通知 {@link GraphStaleListener}。牌子按原样放回时，它引起的封锁随之撤销。
 *
 * <p>待重建的位置写进库（TCC 改轨的也在这里记），重启后照样只封锁这些地方；载入交路后再由 {@link #reconcileAfterLoad} 补记停服前没来得及记下的。
 *
 * <p>每次增删只做单行读写；签名比对（整表读 + SHA）与在用判定按世界合并到下一 tick 做一次。WorldEdit 一次拆掉 K 块牌子时， 开销是 N log N + K 而不是 K
 * 次整表比对。
 *
 * <p>写库失败时牌子与内存登记已经变了、rail_nodes 没跟上：控制台告警，并按同样的在用规则把该世界的图标为失效（{@link
 * #UNSYNCED_SIGNATURE}）。这个标记在重建图之前不会因为之后某次签名比对一致而撤销——库里签名一致不代表与世界里的牌子一致； 它也写进库里的快照记录，重启后照样判为失效。
 */
public final class RailNodeIncrementalSync implements SignNodeStorageSynchronizer {

  /** 写库失败标出的失效状态里"当前签名"一栏：库读不了，不知道真实签名。 */
  static final String UNSYNCED_SIGNATURE = "未同步";

  private static final Logger LOGGER = Logger.getLogger("FetaruteTCAddon");

  private final StorageManager storageManager;
  private final RailGraphService railGraphService;
  private final Consumer<String> debugLogger;
  private final GraphStaleListener staleListener;
  private final GraphNodeUsage nodeUsage;
  private final Consumer<Runnable> checkScheduler;
  private final Map<UUID, PendingCheck> pendingChecks = new LinkedHashMap<>();

  /** 写库失败过、图被标为失效且尚未重建的世界。 */
  private final Set<UUID> unsyncedWorlds = new HashSet<>();

  /** 写库失败后，"快照已失效"还没能写进库的世界。 */
  private final Set<UUID> unpersistedWorlds = new HashSet<>();

  public RailNodeIncrementalSync(
      StorageManager storageManager,
      RailGraphService railGraphService,
      Consumer<String> debugLogger) {
    this(storageManager, railGraphService, debugLogger, GraphStaleListener.noop());
  }

  public RailNodeIncrementalSync(
      StorageManager storageManager,
      RailGraphService railGraphService,
      Consumer<String> debugLogger,
      GraphStaleListener staleListener) {
    this(
        storageManager, railGraphService, debugLogger, staleListener, GraphNodeUsage.alwaysInUse());
  }

  public RailNodeIncrementalSync(
      StorageManager storageManager,
      RailGraphService railGraphService,
      Consumer<String> debugLogger,
      GraphStaleListener staleListener,
      GraphNodeUsage nodeUsage) {
    this(storageManager, railGraphService, debugLogger, staleListener, nodeUsage, Runnable::run);
  }

  /**
   * @param checkScheduler 签名比对的调度：生产环境排到下一 tick，把同一 tick 的变更合并成一次；测试可直接执行
   */
  public RailNodeIncrementalSync(
      StorageManager storageManager,
      RailGraphService railGraphService,
      Consumer<String> debugLogger,
      GraphStaleListener staleListener,
      GraphNodeUsage nodeUsage,
      Consumer<Runnable> checkScheduler) {
    this.storageManager = Objects.requireNonNull(storageManager, "storageManager");
    this.railGraphService = Objects.requireNonNull(railGraphService, "railGraphService");
    this.debugLogger = debugLogger != null ? debugLogger : message -> {};
    this.staleListener = staleListener != null ? staleListener : GraphStaleListener.noop();
    this.nodeUsage = nodeUsage != null ? nodeUsage : GraphNodeUsage.alwaysInUse();
    this.checkScheduler = checkScheduler != null ? checkScheduler : Runnable::run;
  }

  @Override
  public void upsert(Block block, SignNodeDefinition definition) {
    Objects.requireNonNull(block, "block");
    Objects.requireNonNull(definition, "definition");
    World world = block.getWorld();
    UUID worldId = world.getUID();
    Location location = block.getLocation();
    RailNodeRecord record =
        new RailNodeRecord(
            worldId,
            definition.nodeId(),
            definition.nodeType(),
            location.getBlockX(),
            location.getBlockY(),
            location.getBlockZ(),
            definition.trainCartsDestination(),
            definition.waypointMetadata(),
            definition.doorDirection());

    provider()
        .ifPresent(
            provider -> {
              try {
                Written written =
                    provider
                        .transactionManager()
                        .execute(
                            () -> {
                              List<GraphStaleListener.NodeChange> changes = new ArrayList<>();
                              boolean unchanged = false;
                              List<RailNodeRecord> replaced = new ArrayList<>();
                              for (RailNodeRecord existing :
                                  provider
                                      .railNodes()
                                      .listByPosition(
                                          worldId, record.x(), record.y(), record.z())) {
                                if (existing.nodeType() == NodeType.AUTO_BLOCK) {
                                  // 自动闭塞点的坐标是锚点方块，可能正好与 TCC 节点的轨道方块重合；它不是这块牌子顶掉的，留给重建处理。
                                  continue;
                                }
                                replaced.add(existing);
                                if (existing.nodeId().equals(record.nodeId())) {
                                  // 同一节点只改了开门方向不算图的变化：照常写库，内存里的节点等下次建图或刷新时换上
                                  unchanged = true;
                                } else {
                                  // 同一位置原来的节点被顶掉：它的移除也要判在不在用。
                                  changes.add(removalOf(existing));
                                }
                              }
                              changes.add(
                                  new GraphStaleListener.NodeChange(
                                      definition, record.x(), record.y(), record.z(), false));
                              for (RailNodeRecord existing : replaced) {
                                provider.railNodes().delete(worldId, existing.nodeId());
                              }
                              provider.railNodes().upsert(record);
                              return new Written(!unchanged || changes.size() > 1, changes);
                            });
                enqueueCheck(world, written);
              } catch (Exception ex) {
                markUnsynced(
                    provider,
                    world,
                    "upsert",
                    record.nodeId(),
                    changesAfterFailedUpsert(provider, record, definition),
                    ex);
              }
            });
  }

  @Override
  public void delete(Block block, SignNodeDefinition definition) {
    Objects.requireNonNull(block, "block");
    Objects.requireNonNull(definition, "definition");
    World world = block.getWorld();
    UUID worldId = world.getUID();
    GraphStaleListener.NodeChange change =
        new GraphStaleListener.NodeChange(
            definition, block.getX(), block.getY(), block.getZ(), true);

    provider()
        .ifPresent(
            provider -> {
              try {
                int removed =
                    provider
                        .transactionManager()
                        .execute(() -> provider.railNodes().delete(worldId, definition.nodeId()));
                enqueueCheck(world, new Written(removed > 0, List.of(change)));
              } catch (Exception ex) {
                markUnsynced(provider, world, "delete", definition.nodeId(), List.of(change), ex);
              }
            });
  }

  /** 写库失败后要报的变更：新节点，加上同一位置原来的节点——它在世界里被顶掉了，也要判在不在用。原来的节点读不到就判不了，按在用处理。 */
  private List<GraphStaleListener.NodeChange> changesAfterFailedUpsert(
      StorageProvider provider, RailNodeRecord record, SignNodeDefinition definition) {
    GraphStaleListener.NodeChange added =
        new GraphStaleListener.NodeChange(definition, record.x(), record.y(), record.z(), false);
    List<GraphStaleListener.NodeChange> changes = new ArrayList<>();
    try {
      for (RailNodeRecord existing :
          provider
              .railNodes()
              .listByPosition(record.worldId(), record.x(), record.y(), record.z())) {
        if (!existing.nodeId().equals(record.nodeId())) {
          changes.add(removalOf(existing));
        }
      }
    } catch (RuntimeException readFailure) {
      added = added.withUsage(Optional.of("同一位置原来的节点读不到"));
    }
    changes.add(added);
    return changes;
  }

  /** TCC 改轨的处理结果，供监听器提示改动的玩家。 */
  public enum TrackEditOutcome {
    /** 与调度图无关。 */
    IGNORED,
    /** 只封锁了受影响的区间。 */
    BLOCKED,
    /** 判不了受影响的区间，整张图失效。 */
    EVICTED
  }

  /**
   * TCC 改轨触及调度图：把改动位置记为待重建（封锁受影响的区间），并把该世界的图标为失效（继续使用）。
   *
   * <p>TCC 的轨道改动不经过节点牌子，节点签名不会变，现有的签名比对发现不了；改动处的区间长度、足迹与自动闭塞点从此与现场不符，
   * 在重建前不能再为它们授权。待重建的位置写进库，重启后照样只封锁这些地方。
   *
   * <p>某个位置可能落在足迹没进索引的区间上（判不了）时按在用处理：旧图移出内存，失效写进库，重启后同样失效。图已经移出时无从判断改动在不在图里，
   * 也把失效写进库：免得之后图因牌子恢复原样而重新载入时，漏掉这次改轨。
   *
   * @param cells 改动涉及的足迹方块
   */
  public TrackEditOutcome markTrackEdited(World world, Collection<RailFootprintCell> cells) {
    Objects.requireNonNull(world, "world");
    Objects.requireNonNull(cells, "cells");
    UUID worldId = world.getUID();
    Optional<RailGraphSnapshot> snapshot = railGraphService.getSnapshot(world);
    Optional<RailGraphStaleState> existing = railGraphService.getStaleState(world);
    if (snapshot.isEmpty()) {
      if (existing.isPresent()) {
        persistUnsyncedOnce(world, existing);
      }
      return TrackEditOutcome.IGNORED;
    }
    List<PendingRebuildCell> indexed = new ArrayList<>();
    boolean locatable = true;
    for (RailFootprintCell cell : cells) {
      switch (railGraphService.placementOf(worldId, cell)) {
        case INDEXED -> indexed.add(PendingRebuildCell.trackEdit(cell));
        case MAY_TOUCH_UNINDEXED -> locatable = false;
        case OFF_GRAPH -> {}
      }
    }
    if (locatable && indexed.isEmpty()) {
      return TrackEditOutcome.IGNORED;
    }
    GraphStaleListener.Level before = level(world);
    if (locatable) {
      if (railGraphService.markPendingRebuild(worldId, indexed)) {
        persistPendingRebuild(world);
      }
    } else {
      persistUnsyncedOnce(world, existing);
    }
    railGraphService.markStale(world, unsyncedStaleState(existing, snapshot, locatable));
    int blocked = railGraphService.pendingRebuildBlockedOperatorEdges(worldId).size();
    GraphStaleListener.Level after = level(world);
    notifyListener(() -> staleListener.onTrackEdited(world, blocked, before, after));
    return locatable ? TrackEditOutcome.BLOCKED : TrackEditOutcome.EVICTED;
  }

  /**
   * 无法取得逐节点变化范围的 TCC 历史回放或磁盘重载：持久化未同步标记并移出该世界的生效图。
   *
   * <p>普通编辑仍通过 {@link #markTrackEdited} 只封锁受影响区间。历史可跨世界，调用方必须对所有可能受影响的世界调用，
   * 并在允许命令执行前完成占用检查；不能把当前选区误当作历史操作的完整范围。
   *
   * @param world 可能被无逐节点事件操作修改的世界
   * @return 失效标记已持久化或该世界没有图时为 true；存储不可用或写入失败时为 false，调用方必须取消命令
   */
  public boolean invalidateTrackSource(World world) {
    Objects.requireNonNull(world, "world");
    railGraphService.recordTrackSourceChange(world.getUID());
    Optional<RailGraphSnapshot> snapshot = railGraphService.getSnapshot(world);
    Optional<RailGraphStaleState> existing = railGraphService.getStaleState(world);
    if (snapshot.isEmpty() && existing.isEmpty()) {
      return true;
    }
    GraphStaleListener.Level before = level(world);
    boolean persisted = persistUnsyncedOnce(world, existing);
    railGraphService.markStale(world, unsyncedStaleState(existing, snapshot, false));
    GraphStaleListener.Level after = level(world);
    notifyListener(() -> staleListener.onTrackEdited(world, 0, before, after));
    if (!persisted) {
      LOGGER.warning("[FTA] 轨道失效标记未能持久化，拒绝执行 TCC 改轨命令: world=" + world.getName());
    }
    return persisted;
  }

  /**
   * 换上新图之后的待重建状态。
   *
   * @param blockedEdges 仍因待重建而封锁的区间数（运维视角）
   * @param evicted 有位置可能落在足迹没进索引的区间上，整张图已失效
   */
  public record PendingRebuildStatus(int blockedEdges, boolean evicted) {}

  /**
   * 激活新图之后整理待重建的位置：解封本次重新走过的（见 {@link RailGraphService#resolvePendingRebuild}），有变化时写进库；
   * 仍有封锁时把图重新标为失效（继续使用），判不了时让整张图失效。
   *
   * <p>激活会撤掉失效状态、按新图重写库里的快照签名；本次没有重新走到的位置若不重新标出，图就显得已经恢复。
   *
   * @param explored 本次重新走过的部分（合并前的探索结果）；没有重新走任何轨道时为空
   */
  public PendingRebuildStatus settleAfterActivation(World world, Optional<RailGraph> explored) {
    Objects.requireNonNull(world, "world");
    Objects.requireNonNull(explored, "explored");
    UUID worldId = world.getUID();
    Optional<RailGraphSnapshot> snapshot = railGraphService.getSnapshot(world);
    if (snapshot.isEmpty()) {
      return new PendingRebuildStatus(0, false);
    }
    if (railGraphService.resolvePendingRebuild(worldId, explored)) {
      persistPendingRebuild(world);
    }
    Optional<RailGraphStaleState> existing = railGraphService.getStaleState(world);
    if (!railGraphService.pendingRebuildLocatable(worldId)) {
      persistUnsyncedOnce(world, existing);
      railGraphService.markStale(world, unsyncedStaleState(existing, snapshot, false));
      return new PendingRebuildStatus(0, true);
    }
    int blocked = railGraphService.pendingRebuildBlockedOperatorEdges(worldId).size();
    if (blocked > 0) {
      railGraphService.markStale(world, unsyncedStaleState(existing, snapshot, true));
    }
    return new PendingRebuildStatus(blocked, false);
  }

  /**
   * 载入交路之后核对一次：建图后改过、有交路在用的节点牌子记为待重建（只封锁变化处），判不了的让整张图失效。
   *
   * <p>运行时改牌子当场就记下了待重建的位置并写进库；这里补的是记下之前就停服、以及停服期间交路改过而变成在用的那些。 载入图时还判不了交路（交路在图之后载入），
   * 所以分两步。只核对正在供图的失效世界：没有失效的世界节点与图一致，已移出的没有图可封锁。
   */
  public void reconcileAfterLoad(List<World> worlds) {
    Objects.requireNonNull(worlds, "worlds");
    provider()
        .ifPresent(
            provider -> {
              for (World world : worlds) {
                if (world == null || level(world) != GraphStaleListener.Level.RETAINED) {
                  continue;
                }
                try {
                  reconcile(provider, world);
                } catch (RuntimeException ex) {
                  LOGGER.warning(
                      "[FTA] 载入后核对节点牌子失败，调度图按失效处理: world=" + world.getName() + " error=" + ex);
                  railGraphService.markStale(
                      world,
                      unsyncedStaleState(
                          railGraphService.getStaleState(world),
                          railGraphService.getSnapshot(world),
                          false));
                }
              }
            });
  }

  private void reconcile(StorageProvider provider, World world) {
    RailGraph graph = railGraphService.getSnapshot(world).orElseThrow().graph();
    UUID worldId = world.getUID();
    Set<PendingRebuildCell> blocks = new HashSet<>();
    for (GraphStaleListener.NodeChange change :
        nodeChanges(graph, provider.railNodes().listByWorld(worldId))) {
      if (usageOf(world, change).isEmpty()) {
        continue;
      }
      Optional<Set<RailFootprintCell>> cells = locate(world, graph, change);
      if (cells.isEmpty()) {
        LOGGER.warning(
            "[FTA] 建图后改过的节点牌子有交路在用、但定位不到受影响的区间，调度图按失效处理: world="
                + world.getName()
                + " node="
                + change.definition().nodeId().value()
                + "；请执行 /fta graph build");
        railGraphService.markStale(
            world,
            unsyncedStaleState(
                railGraphService.getStaleState(world), railGraphService.getSnapshot(world), false));
        return;
      }
      NodeId nodeId = change.definition().nodeId();
      cells.get().forEach(cell -> blocks.add(PendingRebuildCell.signChange(cell, nodeId)));
    }
    if (railGraphService.markPendingRebuild(worldId, blocks)) {
      persistPendingRebuild(world);
    }
  }

  /** 图里的节点与当前节点牌子的差异：拆掉的、新放的、换了位置的（报新位置）。 */
  static List<GraphStaleListener.NodeChange> nodeChanges(
      RailGraph graph, List<RailNodeRecord> current) {
    Map<NodeId, RailNodeRecord> byId = new LinkedHashMap<>();
    current.forEach(record -> byId.put(record.nodeId(), record));
    List<GraphStaleListener.NodeChange> changes = new ArrayList<>();
    for (RailNode node : graph.nodes()) {
      RailNodeRecord record = byId.remove(node.id());
      Vector position = node.worldPosition();
      if (record == null) {
        changes.add(
            new GraphStaleListener.NodeChange(
                new SignNodeDefinition(
                    node.id(), node.type(), node.trainCartsDestination(), node.waypointMetadata()),
                position.getBlockX(),
                position.getBlockY(),
                position.getBlockZ(),
                true));
      } else if (record.x() != position.getBlockX()
          || record.y() != position.getBlockY()
          || record.z() != position.getBlockZ()) {
        changes.add(changeOf(record, false));
      }
    }
    byId.values().forEach(record -> changes.add(changeOf(record, false)));
    return changes;
  }

  /**
   * 一处有交路在用的牌子变化要封锁的方块：图里这个节点相连的区间，加上新位置附近的区间。
   *
   * @return 判不了时为空
   */
  private Optional<Set<RailFootprintCell>> locate(
      World world, RailGraph graph, GraphStaleListener.NodeChange change) {
    UUID worldId = world.getUID();
    Optional<Set<RailFootprintCell>> old =
        SignChangeLocator.cellsOfGraphNode(
            railGraphService, worldId, graph, change.definition().nodeId());
    if (change.removed() || old.isEmpty()) {
      return old;
    }
    Optional<Set<RailFootprintCell>> near =
        SignChangeLocator.cellsNear(
            railGraphService, worldId, graph, change.x(), change.y(), change.z());
    if (near.isEmpty()) {
      return Optional.empty();
    }
    Set<RailFootprintCell> cells = new HashSet<>(old.get());
    cells.addAll(near.get());
    return Optional.of(Set.copyOf(cells));
  }

  /** 变化后这个节点与生效图一致：按原样放回了图里的位置，或拆掉的本就不在图里。 */
  private static boolean consistentWithGraph(
      RailGraph graph, GraphStaleListener.NodeChange change) {
    Optional<RailNode> node = graph.findNode(change.definition().nodeId());
    if (change.removed()) {
      return node.isEmpty();
    }
    return node.map(RailNode::worldPosition)
        .filter(
            position ->
                position.getBlockX() == change.x()
                    && position.getBlockY() == change.y()
                    && position.getBlockZ() == change.z())
        .isPresent();
  }

  /**
   * 这一批里与生效图重新一致的牌子：撤掉它们引起的待重建位置。
   *
   * @return 是否撤掉了
   */
  private boolean liftRestored(World world, List<GraphStaleListener.NodeChange> changes) {
    Optional<RailGraph> graph = railGraphService.getSnapshot(world).map(RailGraphSnapshot::graph);
    if (graph.isEmpty()) {
      return false;
    }
    boolean lifted = false;
    for (GraphStaleListener.NodeChange change : changes) {
      if (consistentWithGraph(graph.get(), change)) {
        lifted |= railGraphService.liftPendingRebuild(world.getUID(), change.definition().nodeId());
      }
    }
    return lifted;
  }

  /** 把待重建的位置整体写进库。写不进去时退回到"整图失效写进库"：重启后宁可整图失效，也不能按旧几何放行。 */
  private void persistPendingRebuild(World world) {
    UUID worldId = world.getUID();
    provider()
        .ifPresent(
            provider -> {
              try {
                provider
                    .transactionManager()
                    .execute(
                        () -> {
                          provider
                              .railPendingRebuildCells()
                              .replaceWorld(worldId, railGraphService.pendingRebuildCells(worldId));
                          return null;
                        });
              } catch (RuntimeException failure) {
                LOGGER.warning(
                    "[FTA] 待重建的位置写库失败，重启后该世界的调度图将按失效处理: world="
                        + world.getName()
                        + " error="
                        + failure);
                persistUnsyncedOrRemember(provider, worldId);
                unsyncedWorlds.add(worldId);
              }
            });
  }

  /**
   * 把库里的快照标为未同步，同一段失效期内只写一次。
   *
   * <p>TCC 拖动节点会连续触发很多次：失效标记写进库一次就够。重建会撤掉失效状态，之后再标要重新写。写不进去时记下，下次签名比对时补写。
   *
   * @param existing 标记前的失效状态
   * @return 失效标记已经持久化时为 true；缺少存储同样视为失败，留待后续重试
   */
  private boolean persistUnsyncedOnce(World world, Optional<RailGraphStaleState> existing) {
    UUID worldId = world.getUID();
    boolean alreadyPersisted =
        existing.isPresent()
            && unsyncedWorlds.contains(worldId)
            && !unpersistedWorlds.contains(worldId);
    boolean persisted =
        alreadyPersisted
            || provider()
                .map(provider -> persistUnsyncedOrRemember(provider, worldId))
                .orElse(false);
    if (!persisted) {
      unpersistedWorlds.add(worldId);
    }
    unsyncedWorlds.add(worldId);
    return persisted;
  }

  /** 把库里的快照标为未同步；写不进去时记下，下次签名比对时补写。 */
  private boolean persistUnsyncedOrRemember(StorageProvider provider, UUID worldId) {
    try {
      provider
          .transactionManager()
          .execute(
              () -> {
                persistUnsynced(provider, worldId);
                return null;
              });
      unpersistedWorlds.remove(worldId);
      return true;
    } catch (RuntimeException persistFailure) {
      unpersistedWorlds.add(worldId);
      return false;
    }
  }

  /**
   * 写库失败：告警，并把该世界的图标为失效。
   *
   * <p>在用判定与签名不一致时相同：变化的节点都没有交路在用就只打标记、旧图继续在用，否则旧图移出内存。该世界还没有图时只告警——重建图会按世界里的牌子重写 rail_nodes。
   *
   * <p>失效同时写进库里的快照记录（{@link #persistUnsynced}），重启后从库载入时同样判为失效。
   */
  private void markUnsynced(
      StorageProvider provider,
      World world,
      String op,
      NodeId nodeId,
      List<GraphStaleListener.NodeChange> changes,
      Exception failure) {
    LOGGER.warning(
        "[FTA] 节点牌子写入存储失败，存储中的节点已与世界中的牌子不一致: op="
            + op
            + " node="
            + nodeId.value()
            + " world="
            + world.getName()
            + " error="
            + failure.getClass().getSimpleName()
            + ":"
            + failure.getMessage()
            + "；请执行 /fta graph build 重建调度图");
    // 库还写不进去时记下：下次签名比对时先补写。
    persistUnsyncedOrRemember(provider, world.getUID());
    Optional<RailGraphSnapshot> snapshot = railGraphService.getSnapshot(world);
    Optional<RailGraphStaleState> existing = railGraphService.getStaleState(world);
    if (snapshot.isEmpty() && existing.isEmpty()) {
      return;
    }
    unsyncedWorlds.add(world.getUID());
    GraphStaleListener.Level before = level(world);
    boolean snapshotServed = before != GraphStaleListener.Level.EVICTED && snapshot.isPresent();
    List<GraphStaleListener.NodeChange> judged = new ArrayList<>(changes.size());
    boolean retain = snapshotServed;
    for (GraphStaleListener.NodeChange change : changes) {
      GraphStaleListener.NodeChange withUsage =
          snapshotServed && change.usage().isEmpty()
              ? change.withUsage(usageOf(world, change))
              : change;
      retain &= withUsage.usage().isEmpty();
      judged.add(withUsage);
    }
    railGraphService.markStale(world, unsyncedStaleState(existing, snapshot, retain));
    GraphStaleListener.Level after = level(world);
    for (GraphStaleListener.NodeChange change : judged) {
      notifyListener(() -> staleListener.onStale(world, change, before, after));
    }
  }

  /**
   * 把库里的快照签名改成 {@link #UNSYNCED_SIGNATURE}：库里的快照与 rail_nodes 从此对不上，重启载入与之后的签名比对都判为失效，直到重建图整条重写快照。
   */
  private static void persistUnsynced(StorageProvider provider, UUID worldId) {
    RailGraphSnapshotRepository snapshots = provider.railGraphSnapshots();
    snapshots
        .findByWorld(worldId)
        .ifPresent(
            snapshot ->
                snapshots.save(
                    new RailGraphSnapshotRecord(
                        worldId,
                        snapshot.builtAt(),
                        snapshot.nodeCount(),
                        snapshot.edgeCount(),
                        UNSYNCED_SIGNATURE)));
  }

  private static RailGraphStaleState unsyncedStaleState(
      Optional<RailGraphStaleState> existing,
      Optional<RailGraphSnapshot> snapshot,
      boolean retain) {
    if (existing.isPresent()) {
      RailGraphStaleState state = existing.get();
      return new RailGraphStaleState(
          state.builtAt(),
          state.snapshotSignature(),
          state.currentSignature(),
          state.snapshotNodeCount(),
          state.snapshotEdgeCount(),
          state.currentNodeCount(),
          retain);
    }
    RailGraph graph = snapshot.orElseThrow().graph();
    int nodeCount = graph.nodes().size();
    return new RailGraphStaleState(
        snapshot.get().builtAt(),
        "",
        UNSYNCED_SIGNATURE,
        nodeCount,
        graph.edges().size(),
        nodeCount,
        retain);
  }

  /** 同一世界的变更攒到一起，下一 tick 做一次签名比对。 */
  /** 改码事务已经换过节点主键。整批按先拆后建核对图签名，不重复写库。 */
  public void afterRename(World world, Map<RailNodeRecord, RailNodeRecord> nodes) {
    List<GraphStaleListener.NodeChange> changes = new ArrayList<>();
    nodes.forEach(
        (old, next) -> {
          if (old.worldId().equals(world.getUID())) {
            changes.add(removalOf(old));
            changes.add(changeOf(next, false));
          }
        });
    if (!changes.isEmpty()) {
      railGraphService.recordTrackSourceChange(world.getUID());
      enqueueCheck(world, new Written(true, changes));
      runCheck(world.getUID());
    }
  }

  private void enqueueCheck(World world, Written written) {
    UUID worldId = world.getUID();
    PendingCheck pending = pendingChecks.get(worldId);
    boolean first = pending == null;
    if (first) {
      pending = new PendingCheck(world);
      pendingChecks.put(worldId, pending);
    }
    pending.add(written);
    if (!first) {
      return;
    }
    try {
      checkScheduler.accept(() -> runCheck(worldId));
    } catch (RuntimeException ex) {
      // 插件停用期间调度器拒绝新任务：就地比对。
      runCheck(worldId);
    }
  }

  private void runCheck(UUID worldId) {
    PendingCheck pending = pendingChecks.remove(worldId);
    if (pending == null) {
      return;
    }
    provider()
        .ifPresent(
            provider -> {
              try {
                SignatureCheckResult check =
                    provider
                        .transactionManager()
                        .execute(
                            () -> {
                              if (unpersistedWorlds.contains(worldId)) {
                                persistUnsynced(provider, worldId);
                              }
                              return checkSignature(provider, worldId);
                            });
                unpersistedWorlds.remove(worldId);
                // 这一批里有真实变更时只报真实的那些；全是空操作（如重复删除）时才报它们，免得静默移出旧图。
                applySignatureCheck(
                    provider,
                    pending.world,
                    new WriteResult(
                        pending.changed,
                        List.copyOf(pending.changed ? pending.changes : pending.noopChanges),
                        check));
              } catch (Exception ex) {
                debugLogger.accept(
                    "rail_nodes 签名比对失败: world=" + worldId + " msg=" + ex.getMessage());
              }
            });
  }

  private Optional<StorageProvider> provider() {
    if (!storageManager.isReady()) {
      return Optional.empty();
    }
    return storageManager.provider();
  }

  private SignatureCheckResult checkSignature(StorageProvider provider, UUID worldId) {
    Optional<RailGraphSnapshotRecord> snapshotOpt =
        provider.railGraphSnapshots().findByWorld(worldId);
    if (snapshotOpt.isEmpty()) {
      return SignatureCheckResult.noSnapshot();
    }
    RailGraphSnapshotRecord snapshot = snapshotOpt.get();
    List<RailNodeRecord> nodes = provider.railNodes().listByWorld(worldId);
    String currentSignature = RailGraphSignature.signatureForNodes(nodes);
    boolean mismatch =
        !snapshot.nodeSignature().isEmpty()
            && !currentSignature.isEmpty()
            && !snapshot.nodeSignature().equals(currentSignature);
    return new SignatureCheckResult(snapshotOpt, currentSignature, nodes.size(), mismatch);
  }

  private void applySignatureCheck(StorageProvider provider, World world, WriteResult result) {
    Objects.requireNonNull(provider, "provider");
    Objects.requireNonNull(world, "world");
    SignatureCheckResult check = result.check();
    if (check.snapshot().isEmpty()) {
      return;
    }
    RailGraphSnapshotRecord snapshot = check.snapshot().get();
    UUID worldId = world.getUID();
    if (unsyncedWorlds.contains(worldId) && railGraphService.getStaleState(world).isEmpty()) {
      // 写库失败标出的失效已被重建图撤掉：重建按世界里的牌子重写了 rail_nodes。
      unsyncedWorlds.remove(worldId);
    }
    // 先撤掉按原样放回的牌子引起的封锁：这一步与签名一不一致无关（局部重建会把拆掉的牌子写回 rail_nodes，放回时库可能根本没变）。
    if (liftRestored(world, result.changes())) {
      persistPendingRebuild(world);
    }
    GraphStaleListener.Level before = level(world);

    if (check.mismatch()) {
      // 同一块牌子会被删两次（拆牌监听当 tick 一次，TC 下一 tick 核验时 destroy 再一次）：库没变，失效状态也不变。
      if (!result.changed() && before != GraphStaleListener.Level.NONE) {
        return;
      }
      Optional<RailGraph> served =
          before == GraphStaleListener.Level.EVICTED
              ? Optional.empty()
              : railGraphService.getSnapshot(world).map(RailGraphSnapshot::graph);
      List<GraphStaleListener.NodeChange> changes = new ArrayList<>();
      boolean retain = served.isPresent();
      Set<PendingRebuildCell> blocks = new HashSet<>();
      for (GraphStaleListener.NodeChange change : result.changes()) {
        if (served.isEmpty() || consistentWithGraph(served.get(), change)) {
          changes.add(change);
          continue;
        }
        GraphStaleListener.NodeChange judged = change.withUsage(usageOf(world, change));
        changes.add(judged);
        if (judged.usage().isEmpty()) {
          continue;
        }
        // 有交路在用：只封锁变化处；定位不到才让整张图失效。
        Optional<Set<RailFootprintCell>> cells = locate(world, served.get(), change);
        if (cells.isEmpty()) {
          retain = false;
          continue;
        }
        NodeId nodeId = change.definition().nodeId();
        cells.get().forEach(cell -> blocks.add(PendingRebuildCell.signChange(cell, nodeId)));
      }
      if (retain && railGraphService.markPendingRebuild(worldId, blocks)) {
        persistPendingRebuild(world);
      }
      railGraphService.markStale(
          world,
          new RailGraphStaleState(
              snapshot.builtAt(),
              snapshot.nodeSignature(),
              check.currentSignature(),
              snapshot.nodeCount(),
              snapshot.edgeCount(),
              check.currentNodeCount(),
              retain));
      GraphStaleListener.Level after = level(world);
      for (GraphStaleListener.NodeChange change : changes) {
        notifyListener(() -> staleListener.onStale(world, change, before, after));
      }
      return;
    }

    if (unsyncedWorlds.contains(worldId)) {
      // 写库失败过：库里签名一致不代表与世界里的牌子一致，失效标记留到重建图为止。
      return;
    }
    if (before == GraphStaleListener.Level.RETAINED
        && !railGraphService.pendingRebuildCells(worldId).isEmpty()) {
      // 牌子与快照一致了，但还有待重建的位置（TCC 改轨，或局部重建没走到的牌子变化）：继续封锁那些地方。
      return;
    }
    // 若此前处于 stale 状态，且当前签名已恢复一致：还在供的旧图就是库里那份，撤标记即可；已移出的从库重新加载。
    boolean wasStale = before != GraphStaleListener.Level.NONE;
    if (before == GraphStaleListener.Level.RETAINED && railGraphService.clearRetainedStale(world)) {
      notifyListener(() -> staleListener.onRecovered(world));
      return;
    }
    if (railGraphService.getSnapshot(world).isEmpty() || wasStale) {
      // 组装图与切换前准备可能交给后台：切换（或放弃）之后再看是否已恢复。
      railGraphService.reloadFromStorage(
          provider,
          world,
          checkScheduler::accept,
          () -> {
            if (wasStale && railGraphService.getStaleState(world).isEmpty()) {
              notifyListener(() -> staleListener.onRecovered(world));
            }
          });
    }
  }

  private GraphStaleListener.Level level(World world) {
    Optional<RailGraphStaleState> state = railGraphService.getStaleState(world);
    if (state.isEmpty()) {
      return GraphStaleListener.Level.NONE;
    }
    return railGraphService.isServingRetainedStaleSnapshot(world.getUID())
        ? GraphStaleListener.Level.RETAINED
        : GraphStaleListener.Level.EVICTED;
  }

  /** 判不了按在用处理：宁可移出旧图，也不让列车按可能已经不存在的节点跑。 */
  private Optional<String> usageOf(World world, GraphStaleListener.NodeChange change) {
    // 旧图里已有同名节点（换了位置、或拆掉后换个地方放回）：旧图的位置已经不对了。
    if (!change.removed()
        && railGraphService
            .getSnapshot(world)
            .flatMap(snapshot -> snapshot.graph().findNode(change.definition().nodeId()))
            .isPresent()) {
      return Optional.of("旧图里已有同名节点");
    }
    try {
      Optional<String> usage = nodeUsage.findUse(world, change.definition());
      return usage != null ? usage : Optional.of("交路判定无结果");
    } catch (RuntimeException ex) {
      debugLogger.accept("交路判定失败: node=" + change.definition().nodeId().value() + " " + ex);
      return Optional.of("交路判定失败");
    }
  }

  /** 告警失败不能让存储同步看起来失败：库已经写好了。 */
  private void notifyListener(Runnable notification) {
    try {
      notification.run();
    } catch (RuntimeException ex) {
      debugLogger.accept("调度图失效告警失败: " + ex);
    }
  }

  private static GraphStaleListener.NodeChange removalOf(RailNodeRecord record) {
    return changeOf(record, true);
  }

  private static GraphStaleListener.NodeChange changeOf(RailNodeRecord record, boolean removed) {
    return new GraphStaleListener.NodeChange(
        new SignNodeDefinition(
            record.nodeId(),
            record.nodeType(),
            record.trainCartsDestination(),
            record.waypointMetadata(),
            record.doorDirection()),
        record.x(),
        record.y(),
        record.z(),
        removed);
  }

  /**
   * 一次写库带回的变更。
   *
   * @param changed 库里是否真的变了（删掉了行、写入了新节点或顶掉了旧节点）
   * @param changes 要判在不在用并报告的节点变更
   */
  private record Written(boolean changed, List<GraphStaleListener.NodeChange> changes) {}

  /** 一个世界在同一 tick 内攒下的变更。 */
  private static final class PendingCheck {
    private final World world;
    private final List<GraphStaleListener.NodeChange> changes = new ArrayList<>();
    private final List<GraphStaleListener.NodeChange> noopChanges = new ArrayList<>();
    private boolean changed;

    private PendingCheck(World world) {
      this.world = world;
    }

    private void add(Written written) {
      changed |= written.changed();
      (written.changed() ? changes : noopChanges).addAll(written.changes());
    }
  }

  /**
   * 合并后的一次签名比对输入。
   *
   * @param changed 这一批里库是否真的变了
   * @param changes 要判在不在用并报告的节点变更
   */
  private record WriteResult(
      boolean changed, List<GraphStaleListener.NodeChange> changes, SignatureCheckResult check) {}

  private record SignatureCheckResult(
      Optional<RailGraphSnapshotRecord> snapshot,
      String currentSignature,
      int currentNodeCount,
      boolean mismatch) {
    private SignatureCheckResult {
      Objects.requireNonNull(snapshot, "snapshot");
      currentSignature = currentSignature == null ? "" : currentSignature;
    }

    private static SignatureCheckResult noSnapshot() {
      return new SignatureCheckResult(Optional.empty(), "", 0, false);
    }
  }
}
