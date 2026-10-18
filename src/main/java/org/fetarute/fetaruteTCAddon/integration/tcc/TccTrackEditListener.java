package org.fetarute.fetaruteTCAddon.integration.tcc;

import com.bergerkiller.bukkit.coasters.events.CoasterAfterChangeNodeEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterConnectionEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterCreateConnectionEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterDeleteConnectionEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterDeleteNodeEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterEvent;
import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import com.bergerkiller.bukkit.common.bases.IntVector3;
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
 * <p>本类直接引用 TCC 的事件类，只能在 TCCoasters 已启用时实例化并注册。
 */
public final class TccTrackEditListener implements Listener {

  static final Duration NOTICE_INTERVAL = Duration.ofSeconds(30);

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
  private final LocaleManager locale;
  private final Consumer<String> debugLogger;
  private final Supplier<Instant> clock;
  private final Map<UUID, Instant> lastNotice = new HashMap<>();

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
    // 图已移出（失效）时也交给 sink：它要把失效写进库，见 RailNodeIncrementalSync#markTrackEdited。
    if (world == null
        || (railGraphService.getSnapshot(world).isEmpty()
            && railGraphService.getStaleState(world).isEmpty())) {
      return;
    }
    TrackEditOutcome outcome = sink.trackEdited(world, cellsOf(positions));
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
