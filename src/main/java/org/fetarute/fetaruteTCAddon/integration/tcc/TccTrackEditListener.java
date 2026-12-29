package org.fetarute.fetaruteTCAddon.integration.tcc;

import com.bergerkiller.bukkit.coasters.events.CoasterAfterChangeNodeEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterBeforeChangeNodeEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterConnectionEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterCreateConnectionEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterCreateNodeEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterDeleteConnectionEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterDeleteNodeEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterEvent;
import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import com.bergerkiller.bukkit.coasters.tracks.TrackNodeState;
import com.bergerkiller.bukkit.common.bases.IntVector3;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.sync.RailNodeIncrementalSync.TrackEditOutcome;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;

/**
 * TCC 改轨处理：玩家改动的 TCC 节点或连接交给 {@link TrackEditSink}，落在调度图的区间上时封锁受影响的区间并把图标为失效，并提醒他重建。
 *
 * <p>调度图是建图时的快照，TCC 的轨道改动不经过节点牌子、不会同步进图；改动后 TrainCarts 立刻按新轨道开车，调度层却还按旧的区间长度、 足迹与自动闭塞点算距离与冲突。 定位规则见
 * {@link RailGraphService#placementOf}。
 *
 * <p>只改牌子不算改轨：TCC 改牌子也发 Before/After 改节点事件，但轨道几何不变，不拒绝、不封锁、也不让进行中的构建作废。 节点牌子的增删改走 {@link
 * TccNodeSignListener} 与节点牌子同步，和实体牌子同一套规则。
 *
 * <p>本类直接引用 TCC 的事件类，只能在 TCCoasters 已启用时实例化并注册。
 */
public final class TccTrackEditListener implements Listener {

  static final Duration NOTICE_INTERVAL = Duration.ofSeconds(30);

  /**
   * TCC 改牌子的入口：先发 Before，在同一次调用里改完牌子再发 After。拖动等改轨也发同样的 Before，事件本身不带要改什么，只能看调用栈。 {@code /fta node}
   * 写牌子也走这里。
   */
  static final String SIGN_EDIT_CLASS =
      "com.bergerkiller.bukkit.coasters.editor.history.HistoryChangeCollection";

  static final String SIGN_EDIT_METHOD = "addChangeBeforeSetSigns";

  /** 从监听方法回溯到 TCC 改牌入口只隔着 Bukkit 的事件分发，几十帧足够；找不到时按改轨处理。 */
  private static final int SIGN_EDIT_STACK_DEPTH = 64;

  /** 接收改轨的一方：定位、封锁、标失效与告警（{@code RailNodeIncrementalSync#markTrackEdited}）。 */
  @FunctionalInterface
  public interface TrackEditSink {
    /**
     * @param cells 改动涉及的足迹方块
     */
    TrackEditOutcome trackEdited(World world, Set<RailFootprintCell> cells);
  }

  private final RailGraphService railGraphService;
  private final TrackEditSink sink;
  private final BiPredicate<World, Set<RailFootprintCell>> editAllowed;
  private final LocaleManager locale;
  private final Consumer<String> debugLogger;
  private final Supplier<Instant> clock;
  private final BooleanSupplier signEditInProgress;

  /** 同一个 Before 事件要经过两个监听方法：调用栈只看一次。批量改牌时每个节点各发一次 Before。 */
  private CoasterBeforeChangeNodeEvent lastBefore;

  private boolean lastBeforeIsSignEdit;
  private final Map<UUID, Instant> lastNotice = new HashMap<>();

  /** 同一控制点可被多名玩家同时拖动；每对玩家与节点持有独立的来源 token。 */
  private final Map<TrackNode, Map<UUID, EditingNode>> editingNodes = new IdentityHashMap<>();

  /** 对象身份是来源 token；不能以同值的新 record 结束另一个节点或玩家的编辑。 */
  private record EditingNode(UUID worldId, UUID playerId) {}

  public TccTrackEditListener(
      RailGraphService railGraphService,
      TrackEditSink sink,
      BiPredicate<World, Set<RailFootprintCell>> editAllowed,
      LocaleManager locale,
      Consumer<String> debugLogger) {
    this(railGraphService, sink, editAllowed, locale, debugLogger, Instant::now);
  }

  TccTrackEditListener(
      RailGraphService railGraphService,
      TrackEditSink sink,
      BiPredicate<World, Set<RailFootprintCell>> editAllowed,
      LocaleManager locale,
      Consumer<String> debugLogger,
      Supplier<Instant> clock) {
    this(
        railGraphService,
        sink,
        editAllowed,
        locale,
        debugLogger,
        clock,
        TccTrackEditListener::calledFromSignEdit);
  }

  /**
   * @param signEditInProgress 当前的 Before 事件是否由 TCC 改牌入口发出
   */
  TccTrackEditListener(
      RailGraphService railGraphService,
      TrackEditSink sink,
      BiPredicate<World, Set<RailFootprintCell>> editAllowed,
      LocaleManager locale,
      Consumer<String> debugLogger,
      Supplier<Instant> clock,
      BooleanSupplier signEditInProgress) {
    this.railGraphService = Objects.requireNonNull(railGraphService, "railGraphService");
    this.sink = Objects.requireNonNull(sink, "sink");
    this.editAllowed = Objects.requireNonNull(editAllowed, "editAllowed");
    this.locale = Objects.requireNonNull(locale, "locale");
    this.debugLogger = debugLogger != null ? debugLogger : message -> {};
    this.clock = Objects.requireNonNull(clock, "clock");
    this.signEditInProgress = Objects.requireNonNull(signEditInProgress, "signEditInProgress");
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void onNodeChanging(CoasterBeforeChangeNodeEvent event) {
    if (isSignEdit(event)) {
      return;
    }
    check(event, trackPositions(event.getNode()));
  }

  /** 只在最终未取消的 Before 后登记；拖动跨多个 tick，期间不能发布任何探索结果。 */
  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onDragStarted(CoasterBeforeChangeNodeEvent event) {
    if (event.isCancelled() || isSignEdit(event)) {
      return;
    }
    UUID worldId = event.getWorld().getUID();
    UUID playerId = event.getPlayer().getUniqueId();
    EditingNode editing =
        editingNodes
            .computeIfAbsent(event.getNode(), ignored -> new HashMap<>())
            .computeIfAbsent(playerId, ignored -> new EditingNode(worldId, playerId));
    railGraphService.beginTrackSourceEdit(worldId, editing);
  }

  /** After 取消时 TCC 会回滚状态，仍需结束编辑，不能遗留永久的构建闸。 */
  @EventHandler(priority = EventPriority.MONITOR)
  public void onDragFinished(CoasterAfterChangeNodeEvent event) {
    finishEditing(event.getNode(), event.getPlayer().getUniqueId());
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void onNodeCreated(CoasterCreateNodeEvent event) {
    check(event, trackPositions(event.getNode()));
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void onNodeChanged(CoasterAfterChangeNodeEvent event) {
    if (geometryUnchanged(event)) {
      return;
    }
    List<Vector> positions = trackPositions(event.getNode());
    positions.add(event.getPreviousPosition());
    IntVector3 previousRail = event.getPreviousRailBlock();
    if (previousRail != null) {
      positions.add(new Vector(previousRail.x, previousRail.y, previousRail.z));
    }
    check(event, positions);
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void onNodeDeleted(CoasterDeleteNodeEvent event) {
    check(event, trackPositions(event.getNode()));
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onDeletedNodeFinished(CoasterDeleteNodeEvent event) {
    if (!event.isCancelled()) {
      finishEditing(event.getNode());
    }
  }

  /** 玩家退出或世界卸载可能中断编辑器的 After 通知，清理对应 token；待重建封锁继续保留。 */
  @EventHandler(priority = EventPriority.MONITOR)
  public void onPlayerQuit(PlayerQuitEvent event) {
    UUID playerId = event.getPlayer().getUniqueId();
    List.copyOf(editingNodes.keySet()).forEach(node -> finishEditing(node, playerId));
    lastNotice.remove(playerId);
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onWorldUnload(WorldUnloadEvent event) {
    UUID worldId = event.getWorld().getUID();
    List.copyOf(editingNodes.keySet()).stream()
        .filter(
            node ->
                editingNodes.get(node).values().stream()
                    .anyMatch(editing -> editing.worldId().equals(worldId)))
        .forEach(this::finishEditing);
  }

  /** 只解除指定玩家的编辑，其他玩家仍可持有同一控制点的发布保护。 */
  private void finishEditing(TrackNode node, UUID playerId) {
    Map<UUID, EditingNode> editors = editingNodes.get(node);
    if (editors == null) {
      return;
    }
    EditingNode editing = editors.remove(playerId);
    if (editing != null) {
      railGraphService.endTrackSourceEdit(editing.worldId(), editing);
    }
    if (editors.isEmpty()) {
      editingNodes.remove(node);
    }
  }

  /** 节点删除或世界卸载时，该节点的所有编辑会话都已无法继续。 */
  private void finishEditing(TrackNode node) {
    Map<UUID, EditingNode> editors = editingNodes.remove(node);
    if (editors != null) {
      editors
          .values()
          .forEach(editing -> railGraphService.endTrackSourceEdit(editing.worldId(), editing));
    }
  }

  private boolean isSignEdit(CoasterBeforeChangeNodeEvent event) {
    if (event != lastBefore) {
      lastBefore = event;
      lastBeforeIsSignEdit = signEditInProgress.getAsBoolean();
    }
    return lastBeforeIsSignEdit;
  }

  /**
   * 当前调用是否来自 TCC 的改牌入口。调用栈里找不到（TCC 改了方法名、或是别的入口）时为假，按改轨处理。
   *
   * <p>Bukkit 事件同步分发，监听方法就在 TCC 发事件的调用栈上。
   */
  static boolean calledFromSignEdit() {
    return calledFrom(SIGN_EDIT_CLASS, SIGN_EDIT_METHOD);
  }

  /** 调用栈上（{@value #SIGN_EDIT_STACK_DEPTH} 帧以内）有没有正在执行的指定方法。 */
  static boolean calledFrom(String className, String methodName) {
    return StackWalker.getInstance()
        .walk(
            frames ->
                frames
                    .limit(SIGN_EDIT_STACK_DEPTH)
                    .anyMatch(
                        frame ->
                            methodName.equals(frame.getMethodName())
                                && className.equals(frame.getClassName())));
  }

  /**
   * 改动前后节点的位置、朝向与轨道方块都相同：只改了牌子（或拖回了原处），轨道几何不变。
   *
   * <p>读不到旧状态或当前状态时为假，按改轨处理。
   */
  static boolean geometryUnchanged(CoasterAfterChangeNodeEvent event) {
    TrackNode node = event.getNode();
    Vector previousPosition = event.getPreviousPosition();
    Vector previousOrientation = event.getPreviousOrientation();
    if (node == null || previousPosition == null || previousOrientation == null) {
      return false;
    }
    TrackNodeState current = node.getState();
    if (current == null || current.position == null || current.orientation == null) {
      return false;
    }
    return previousPosition.equals(current.position)
        && previousOrientation.equals(current.orientation)
        && Objects.equals(event.getPreviousRailBlock(), current.railBlock);
  }

  /**
   * 每 tick 核对编辑器仍在拖动的节点，处理取消选择、切换模式和多节点回滚漏发 After 的情况。
   *
   * @param stillEditing 根据玩家身份与节点检查 TCC 当前选择和输入；释放输入后仍待收尾时必须返回 true
   */
  public void reconcileEdits(BiPredicate<UUID, TrackNode> stillEditing) {
    Objects.requireNonNull(stillEditing, "stillEditing");
    for (TrackNode node : List.copyOf(editingNodes.keySet())) {
      for (EditingNode editing : List.copyOf(editingNodes.get(node).values())) {
        if (!stillEditing.test(editing.playerId(), node)) {
          finishEditing(node, editing.playerId());
        }
      }
    }
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void onConnectionCreated(CoasterCreateConnectionEvent event) {
    checkConnection(event);
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void onConnectionDeleted(CoasterDeleteConnectionEvent event) {
    checkConnection(event);
  }

  private void checkConnection(CoasterConnectionEvent event) {
    List<Vector> positions = trackPositions(event.getConnection().getNodeA());
    positions.addAll(trackPositions(event.getConnection().getNodeB()));
    check(event, positions);
  }

  /**
   * 改动牵涉的位置：节点本身的位置与轨道方块（足迹按轨道方块记；设了自定义轨道方块时两者不同）。
   *
   * <p>节点变化会改变相邻节点的切线，继而改变再下一段轨道；与 TCC 的轨道刷新范围一致，包含两层邻居。 节点按对象身份去重，既覆盖环路与分岔，也避免沿连通分量无限扩散。
   */
  static List<Vector> trackPositions(TrackNode node) {
    List<Vector> positions = new ArrayList<>();
    for (TrackNode affected : TccTrackDependencies.affectedNodes(List.of(node))) {
      addTrackPositions(positions, affected);
    }
    return positions;
  }

  private static void addTrackPositions(List<Vector> positions, TrackNode node) {
    positions.add(node.getPosition());
    IntVector3 railBlock = node.getRailBlock(true);
    positions.add(new Vector(railBlock.x, railBlock.y, railBlock.z));
  }

  private void check(CoasterEvent event, List<Vector> positions) {
    World world = event.getWorld();
    if (world == null || event.isCancelled()) {
      return;
    }
    Set<RailFootprintCell> cells = cellsOf(positions);
    if (!editAllowed.test(world, cells)) {
      event.setCancelled(true);
      Player player = event.getPlayer();
      if (shouldNotify(player.getUniqueId())) {
        player.sendMessage(locale.component("graph.tcc-edit-denied-occupied"));
      }
      return;
    }
    // 即使首次建图还没有快照，或本次改动在旧图之外，也会使正在进行的探索过期。
    // 图已移出（失效）时也交给 sink：它要把失效写进库，见 RailNodeIncrementalSync#markTrackEdited。
    if ((railGraphService.getSnapshot(world).isEmpty()
        && railGraphService.getStaleState(world).isEmpty())) {
      railGraphService.recordTrackSourceChange(world.getUID());
      return;
    }
    TrackEditOutcome outcome = sink.trackEdited(world, cells);
    if (outcome == TrackEditOutcome.IGNORED) {
      return;
    }
    debugLogger.accept("TCC 改轨触及调度图: world=" + world.getName() + " outcome=" + outcome);
    // 这些事件都由 TCC 编辑器的操作记录发出，玩家就是正在编辑的人。
    Player player = event.getPlayer();
    if (shouldNotify(player.getUniqueId())) {
      player.sendMessage(
          locale.component(
              outcome == TrackEditOutcome.BLOCKED
                  ? "graph.tcc-edit-notice"
                  : "graph.tcc-edit-notice-evicted"));
    }
  }

  static Set<RailFootprintCell> cellsOf(List<Vector> positions) {
    Set<RailFootprintCell> cells = new LinkedHashSet<>();
    for (Vector position : positions) {
      if (position != null) {
        cells.add(
            new RailFootprintCell(
                position.getBlockX(), position.getBlockY(), position.getBlockZ()));
      }
    }
    return Set.copyOf(cells);
  }

  /** 同一名玩家在提示间隔内只提示一次。 */
  boolean shouldNotify(UUID playerId) {
    Instant now = clock.get();
    Instant last = lastNotice.get(playerId);
    if (last != null && now.isBefore(last.plus(NOTICE_INTERVAL))) {
      return false;
    }
    lastNotice.put(playerId, now);
    return true;
  }
}
