package org.fetarute.fetaruteTCAddon.integration.tcc;

import com.bergerkiller.bukkit.coasters.events.CoasterAfterChangeNodeEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterConnectionEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterCreateConnectionEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterDeleteConnectionEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterDeleteNodeEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterEvent;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphInterlockingSupport;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;

/**
 * TCC 改轨提示：玩家改动的 TCC 节点或连接落在调度图的区间足迹上时，提醒他重建调度图。
 *
 * <p>TCC 的轨道改动不经过节点牌子，调度图（区间长度、足迹与自动闭塞点）不会跟着更新，直到运维重新 build。这里只提示，不改图： 失效机制按节点牌子签名判断，与轨道几何无关。每名玩家
 * {@link #NOTICE_INTERVAL} 内最多提示一次。
 *
 * <p>本类直接引用 TCC 的事件类，只能在 TCCoasters 已启用时实例化并注册。
 */
public final class TccTrackEditListener implements Listener {

  static final Duration NOTICE_INTERVAL = Duration.ofSeconds(30);

  private final RailGraphService railGraphService;
  private final LocaleManager locale;
  private final Consumer<String> debugLogger;
  private final Supplier<Instant> clock;
  private final Map<UUID, Instant> lastNotice = new HashMap<>();

  public TccTrackEditListener(
      RailGraphService railGraphService, LocaleManager locale, Consumer<String> debugLogger) {
    this(railGraphService, locale, debugLogger, Instant::now);
  }

  TccTrackEditListener(
      RailGraphService railGraphService,
      LocaleManager locale,
      Consumer<String> debugLogger,
      Supplier<Instant> clock) {
    this.railGraphService = Objects.requireNonNull(railGraphService, "railGraphService");
    this.locale = Objects.requireNonNull(locale, "locale");
    this.debugLogger = debugLogger != null ? debugLogger : message -> {};
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onNodeChanged(CoasterAfterChangeNodeEvent event) {
    check(event, List.of(event.getNode().getPosition(), event.getPreviousPosition()));
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onNodeDeleted(CoasterDeleteNodeEvent event) {
    check(event, List.of(event.getNode().getPosition()));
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
    check(
        event,
        List.of(
            event.getConnection().getNodeA().getPosition(),
            event.getConnection().getNodeB().getPosition()));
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
    if (!(graph instanceof RailGraphInterlockingSupport support)) {
      return;
    }
    RailInterlockingState state = support.interlockingState();
    if (!state.cellCoverageAvailable() || !touchesGraph(state, positions)) {
      return;
    }
    debugLogger.accept("TCC 改轨触及调度图: world=" + world.getName());
    // 这些事件都由 TCC 编辑器的操作记录发出，玩家就是正在编辑的人。
    Player player = event.getPlayer();
    if (shouldNotify(player.getUniqueId())) {
      player.sendMessage(locale.component("graph.tcc-edit-notice"));
    }
  }

  private static boolean touchesGraph(RailInterlockingState state, List<Vector> positions) {
    for (Vector position : positions) {
      if (position == null) {
        continue;
      }
      RailFootprintCell cell =
          new RailFootprintCell(position.getBlockX(), position.getBlockY(), position.getBlockZ());
      if (!state.edgesForCell(cell).isEmpty()) {
        return true;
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
