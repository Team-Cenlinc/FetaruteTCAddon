package org.fetarute.fetaruteTCAddon.integration.tcc;

import com.bergerkiller.bukkit.coasters.events.CoasterAfterChangeNodeEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterConnectionEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterCreateConnectionEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterDeleteConnectionEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterDeleteNodeEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterEvent;
import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import com.bergerkiller.bukkit.common.bases.IntVector3;
import java.lang.ref.WeakReference;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphInterlockingSupport;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;

/**
 * TCC 改轨处理：玩家改动的 TCC 节点或连接落在调度图的区间上时，封锁受影响的区间并把图标为失效，提醒他重建。
 *
 * <p>调度图是建图时的快照，TCC 的轨道改动不经过节点牌子、不会同步进图；改动后 TrainCarts 立刻按新轨道开车，调度层却还按旧的区间长度、 足迹与自动闭塞点算距离与冲突。
 *
 * <p>定位分两步：
 *
 * <ul>
 *   <li>先按生效图的方块索引找足迹含改动位置的区间，找到就只封锁它们；
 *   <li>足迹没进索引的区间（不完整取证建的）没法精确定位：改动位置离它某一端不超过半个区间长度时可能落在它上面（长 L 的轨道上任一点离较近一端不超过
 *       L/2），按判不了处理，整图失效；更远的改动与它无关。
 * </ul>
 *
 * <p>本类直接引用 TCC 的事件类，只能在 TCCoasters 已启用时实例化并注册。
 */
public final class TccTrackEditListener implements Listener {

  static final Duration NOTICE_INTERVAL = Duration.ofSeconds(30);

  /** 几何上界的余量（格）：节点位置到轨道路径的距离与取整误差。 */
  static final double REACH_MARGIN_BLOCKS = 2.0;

  /** 接收改轨的一方：封锁、标失效与告警（{@code RailNodeIncrementalSync#markTrackEdited}）。 */
  @FunctionalInterface
  public interface TrackEditSink {
    /**
     * @param cells 改动涉及的足迹方块
     * @param located 是否已按方块索引定位到受影响的区间；为 false 表示判不了
     */
    void trackEdited(World world, Set<RailFootprintCell> cells, boolean located);
  }

  private final RailGraphService railGraphService;
  private final TrackEditSink sink;
  private final LocaleManager locale;
  private final Consumer<String> debugLogger;
  private final Supplier<Instant> clock;
  private final Map<UUID, Instant> lastNotice = new HashMap<>();

  /** 上次算过"足迹进了索引的区间"的图：TCC 拖动节点会连续触发，图不换就不重算（反转索引要遍历全部足迹）。弱引用：换图后旧图不该因这份缓存留在内存里。 */
  private WeakReference<RailGraph> indexedEdgesGraph = new WeakReference<>(null);

  private Set<EdgeId> indexedEdges = Set.of();

  public TccTrackEditListener(
      RailGraphService railGraphService,
      TrackEditSink sink,
      LocaleManager locale,
      Consumer<String> debugLogger) {
    this(railGraphService, sink, locale, debugLogger, Instant::now);
  }

  TccTrackEditListener(
      RailGraphService railGraphService,
      TrackEditSink sink,
      LocaleManager locale,
      Consumer<String> debugLogger,
      Supplier<Instant> clock) {
    this.railGraphService = Objects.requireNonNull(railGraphService, "railGraphService");
    this.sink = Objects.requireNonNull(sink, "sink");
    this.locale = Objects.requireNonNull(locale, "locale");
    this.debugLogger = debugLogger != null ? debugLogger : message -> {};
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onNodeChanged(CoasterAfterChangeNodeEvent event) {
    List<Vector> positions = trackPositions(event.getNode(), true);
    positions.add(event.getPreviousPosition());
    check(event, positions);
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onNodeDeleted(CoasterDeleteNodeEvent event) {
    check(event, trackPositions(event.getNode(), true));
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onConnectionCreated(CoasterCreateConnectionEvent event) {
    checkConnection(event);
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onConnectionDeleted(CoasterDeleteConnectionEvent event) {
    checkConnection(event);
  }

  private void checkConnection(CoasterConnectionEvent event) {
    List<Vector> positions = trackPositions(event.getConnection().getNodeA(), false);
    positions.addAll(trackPositions(event.getConnection().getNodeB(), false));
    check(event, positions);
  }

  /**
   * 改动牵涉的位置：节点本身的位置与轨道方块（足迹按轨道方块记；设了自定义轨道方块时两者不同）。
   *
   * <p>移动或删除节点会改变它两侧连接的形状，相邻节点的轨道段各占这条连接的一半，所以连同相邻节点一起算（{@code withNeighbours}）； 新建或删除连接只改两端节点的轨道段。
   */
  static List<Vector> trackPositions(TrackNode node, boolean withNeighbours) {
    List<Vector> positions = new ArrayList<>();
    addTrackPositions(positions, node);
    if (withNeighbours) {
      for (TrackNode neighbour : node.getNeighbours()) {
        addTrackPositions(positions, neighbour);
      }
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
    if (world == null) {
      return;
    }
    RailGraph graph =
        railGraphService
            .getSnapshot(world)
            .map(RailGraphService.RailGraphSnapshot::graph)
            .orElse(null);
    if (graph == null) {
      return;
    }
    Set<RailFootprintCell> cells = cellsOf(positions);
    RailInterlockingState state =
        graph instanceof RailGraphInterlockingSupport support
            ? support.interlockingState()
            : RailInterlockingState.unavailable();
    boolean located = touchesIndexedEdge(state, cells);
    if (!located && !mayTouchUnindexedEdge(graph, indexedEdges(graph, state), positions)) {
      return;
    }
    debugLogger.accept("TCC 改轨触及调度图: world=" + world.getName() + " located=" + located);
    sink.trackEdited(world, cells, located);
    // 这些事件都由 TCC 编辑器的操作记录发出，玩家就是正在编辑的人。
    Player player = event.getPlayer();
    if (shouldNotify(player.getUniqueId())) {
      player.sendMessage(
          locale.component(located ? "graph.tcc-edit-notice" : "graph.tcc-edit-notice-evicted"));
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

  static boolean touchesIndexedEdge(RailInterlockingState state, Set<RailFootprintCell> cells) {
    if (!state.cellCoverageAvailable()) {
      return false;
    }
    return cells.stream().anyMatch(cell -> !state.edgesForCell(cell).isEmpty());
  }

  private Set<EdgeId> indexedEdges(RailGraph graph, RailInterlockingState state) {
    if (graph != indexedEdgesGraph.get()) {
      indexedEdges = indexedEdgesOf(state);
      indexedEdgesGraph = new WeakReference<>(graph);
    }
    return indexedEdges;
  }

  /** 足迹进了方块索引的区间。 */
  static Set<EdgeId> indexedEdgesOf(RailInterlockingState state) {
    return state.cellCoverageAvailable()
        ? Set.copyOf(state.footprintCellsByEdge().keySet())
        : Set.of();
  }

  /**
   * 改动位置是否可能落在足迹没进索引的区间上。
   *
   * <p>长 L 的区间上任一点离较近一端不超过 L/2，所以离两端都超过 L/2（加余量）的位置一定不在它上面。
   *
   * @param indexed 足迹进了方块索引的区间（见 {@link #indexedEdgesOf}）
   */
  static boolean mayTouchUnindexedEdge(
      RailGraph graph, Set<EdgeId> indexed, List<Vector> positions) {
    for (RailEdge edge : graph.edges()) {
      if (indexed.contains(edge.id())) {
        continue;
      }
      double reach = edge.lengthBlocks() / 2.0 + REACH_MARGIN_BLOCKS;
      double reachSquared = reach * reach;
      Vector a = graph.findNode(edge.from()).map(RailNode::worldPosition).orElse(null);
      Vector b = graph.findNode(edge.to()).map(RailNode::worldPosition).orElse(null);
      for (Vector position : positions) {
        if (position == null) {
          continue;
        }
        if ((a != null && a.distanceSquared(position) <= reachSquared)
            || (b != null && b.distanceSquared(position) <= reachSquared)) {
          return true;
        }
      }
    }
    return false;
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
