package org.fetarute.fetaruteTCAddon.dispatcher.graph.sync;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphLengthAudit;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService.RailGraphStaleState;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeTypeNames;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.fetarute.fetaruteTCAddon.utils.LoggerManager;

/**
 * 调度图失效告警：控制台记日志，在线且有 {@value #ALERT_PERMISSION} 权限的玩家收到提示，有权限的玩家上线时补一次提醒。
 *
 * <p>节点牌子可能被 WorldEdit 等批量编辑一次拆掉多块，同一 tick 内的变更合并成一条。只有失效程度上升的那一批向玩家广播 （正常 → 保留旧图、正常或保留旧图 →
 * 移出旧图）；程度不变时继续增删牌子只记控制台，建线时连续放牌子不会刷屏。
 */
public final class GraphStaleNotifier implements GraphStaleListener, Listener {

  /** 接收调度图失效告警的权限。 */
  public static final String ALERT_PERMISSION = "fetarute.graph.alert";

  static final int MAX_LISTED_CHANGES = 5;
  private static final int MAX_LOGGED_CHANGES = 20;
  private static final long JOIN_REMINDER_DELAY_TICKS = 40L;
  private static final String IMPACT = "重建前该世界的调度无法使用调度图，开启跨世界时经过该世界的交路也受影响";

  /** 调度与在线玩家的来源；测试用它替换 Bukkit 调度器。 */
  interface Host {
    Collection<? extends Player> onlinePlayers();

    List<World> worlds();

    void runNextTick(Runnable task);

    void runLater(Runnable task, long delayTicks);
  }

  private final Host host;
  private final RailGraphService railGraphService;
  private final LocaleManager locale;
  private final LoggerManager logger;
  private final Map<UUID, PendingBatch> pending = new LinkedHashMap<>();

  /** 各世界上次改轨告警：TCC 编辑会连续触发很多次，同一段失效期内只在首次、失效升级或封锁变多时再告警。 */
  private final Map<UUID, TrackEditAlert> trackEditAlerted = new HashMap<>();

  GraphStaleNotifier(
      Host host, RailGraphService railGraphService, LocaleManager locale, LoggerManager logger) {
    this.host = Objects.requireNonNull(host, "host");
    this.railGraphService = Objects.requireNonNull(railGraphService, "railGraphService");
    this.locale = Objects.requireNonNull(locale, "locale");
    this.logger = Objects.requireNonNull(logger, "logger");
  }

  public static GraphStaleNotifier forPlugin(
      Plugin plugin,
      RailGraphService railGraphService,
      LocaleManager locale,
      LoggerManager logger) {
    Objects.requireNonNull(plugin, "plugin");
    Host host =
        new Host() {
          @Override
          public Collection<? extends Player> onlinePlayers() {
            return plugin.getServer().getOnlinePlayers();
          }

          @Override
          public List<World> worlds() {
            return plugin.getServer().getWorlds();
          }

          @Override
          public void runNextTick(Runnable task) {
            plugin.getServer().getScheduler().runTask(plugin, task);
          }

          @Override
          public void runLater(Runnable task, long delayTicks) {
            plugin.getServer().getScheduler().runTaskLater(plugin, task, delayTicks);
          }
        };
    return new GraphStaleNotifier(host, railGraphService, locale, logger);
  }

  @Override
  public void onStale(World world, NodeChange change, Level before, Level after) {
    if (world == null || change == null) {
      return;
    }
    UUID worldId = world.getUID();
    PendingBatch batch = pending.get(worldId);
    boolean firstInTick = batch == null;
    if (firstInTick) {
      batch = new PendingBatch(world);
      pending.put(worldId, batch);
    }
    batch.add(change, before);
    if (firstInTick) {
      try {
        host.runNextTick(() -> flush(worldId));
      } catch (RuntimeException ex) {
        // 插件停用期间调度器拒绝新任务：就地发出，不丢告警。
        flush(worldId);
      }
    }
  }

  @Override
  public void onTrackEdited(World world, int blockedEdges, Level before, Level after) {
    if (world == null) {
      return;
    }
    UUID worldId = world.getUID();
    // 失效期以失效状态记录的建图时间区分：重建换上新图后再改轨是新的一段，哪怕中途没有恢复过（仍有没走到的改动）。
    Optional<Instant> episode =
        railGraphService.getStaleState(world).map(RailGraphStaleState::builtAt);
    TrackEditAlert alerted = trackEditAlerted.get(worldId);
    boolean sameEpisode =
        before != Level.NONE && alerted != null && alerted.episode().equals(episode);
    boolean escalated = after != before && after == Level.EVICTED;
    if (sameEpisode && !escalated && blockedEdges <= alerted.blockedEdges()) {
      logger.debug("TCC 改轨触及调度图: world=" + world.getName() + " blocked=" + blockedEdges);
      return;
    }
    trackEditAlerted.put(worldId, new TrackEditAlert(episode, blockedEdges));
    if (after == Level.EVICTED) {
      logger.warn("TCC 改轨触及调度图，无法定位受影响的区间，旧图已移出内存: world=" + world.getName() + "；" + IMPACT);
      broadcast(
          List.of(
              locale.component(
                  "graph.alert.track-edited-evicted", Map.of("world", world.getName())),
              locale.component("graph.alert.track-edited-hint")));
      return;
    }
    logger.warn(
        "TCC 改轨触及调度图，已封锁受影响的区间: world="
            + world.getName()
            + " blocked="
            + blockedEdges
            + "；重建前列车不会进入这些区间");
    broadcast(
        List.of(
            locale.component(
                "graph.alert.track-edited",
                Map.of("world", world.getName(), "count", String.valueOf(blockedEdges))),
            locale.component("graph.alert.track-edited-hint")));
  }

  @Override
  public void onRecovered(World world) {
    if (world == null) {
      return;
    }
    UUID worldId = world.getUID();
    trackEditAlerted.remove(worldId);
    PendingBatch batch = pending.remove(worldId);
    String detail = batch != null ? "；同一 tick 内的变更: " + batch.consoleSummary() : "";
    logger.info("调度图已恢复: world=" + world.getName() + "，节点牌子与快照重新一致" + detail);
    // 失效就发生在这一批里、告警还没发出：恢复也不用广播。其余情况（含开服时就失效、上线时提醒过的）都要告诉管理员。
    if (batch == null || batch.startLevel != Level.NONE) {
      broadcast(
          List.of(locale.component("graph.alert.recovered", Map.of("world", world.getName()))));
    }
  }

  /** 启动载入图并核对交路之后调用：控制台报告已经处于失效状态、或有待重建封锁的世界。 */
  public void logStaleWorlds() {
    for (World world : host.worlds()) {
      warnTooShortEdges(world);
      Level level = level(world);
      if (level == Level.EVICTED) {
        logger.warn(
            "调度图快照已失效: world="
                + world.getName()
                + "，节点牌子或 TCC 轨道与快照不一致，"
                + IMPACT
                + "；请执行 /fta graph build");
        continue;
      }
      int blocked = blockedEdges(world);
      if (level == Level.RETAINED && blocked > 0) {
        logger.warn(
            "调度图有待重建的区间: world="
                + world.getName()
                + " blocked="
                + blocked
                + "，建图后改过的轨道或有交路在用的节点牌子处已封锁，其余线路照常；请到改动处执行 /fta graph build");
      }
    }
  }

  /** 旧版量出的 TCC 长度偏短，几何核验不比长度，不提示的话换包后看不出修复没生效。 */
  private void warnTooShortEdges(World world) {
    railGraphService
        .getSnapshot(world.getUID())
        .map(snapshot -> RailGraphLengthAudit.tooShort(snapshot.graph()))
        .filter(edges -> !edges.isEmpty())
        .ifPresent(
            edges ->
                logger.warn(
                    "调度图有区间比两端直线距离还短: world="
                        + world.getName()
                        + " count="
                        + edges.size()
                        + " 例如 "
                        + edges.get(0).id()
                        + " 长 "
                        + edges.get(0).lengthBlocks()
                        + " 格；多半是旧版量出的长度，请执行 /fta graph build 并重编时刻表"));
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onPlayerJoin(PlayerJoinEvent event) {
    Player player = event.getPlayer();
    if (!player.hasPermission(ALERT_PERMISSION)) {
      return;
    }
    host.runLater(() -> remind(player), JOIN_REMINDER_DELAY_TICKS);
  }

  void remind(Player player) {
    if (!player.isOnline()) {
      return;
    }
    boolean signs = false;
    boolean pendingRebuild = false;
    for (World world : host.worlds()) {
      Level level = level(world);
      if (level == Level.NONE) {
        continue;
      }
      int blocked = blockedEdges(world);
      if (blocked > 0) {
        player.sendMessage(
            locale.component(
                "graph.alert.join-blocked",
                Map.of("world", world.getName(), "count", String.valueOf(blocked))));
        pendingRebuild = true;
        continue;
      }
      player.sendMessage(
          locale.component(
              level == Level.EVICTED ? "graph.alert.join" : "graph.alert.join-retained",
              Map.of("world", world.getName())));
      signs = true;
    }
    if (signs) {
      player.sendMessage(locale.component("graph.alert.hint"));
    }
    if (pendingRebuild) {
      player.sendMessage(locale.component("graph.alert.blocked-hint"));
    }
  }

  void flush(UUID worldId) {
    PendingBatch batch = pending.remove(worldId);
    if (batch == null) {
      return;
    }
    String summary = "world=" + batch.world.getName() + " " + batch.consoleSummary();
    Level now = level(batch.world);
    if (now == Level.NONE) {
      logger.info("节点牌子变更后调度图已重新有效: " + summary);
      return;
    }
    // 有交路在用的变化处被封锁了：程度没升也要告诉管理员，列车会停在那里。
    int blocked =
        now == Level.RETAINED
                && batch.changes.stream().anyMatch(change -> change.usage().isPresent())
            ? blockedEdges(batch.world)
            : 0;
    if (now.compareTo(batch.startLevel) <= 0 && blocked == 0) {
      logger.info(
          (now == Level.EVICTED ? "调度图仍处于失效状态" : "调度图仍与节点牌子不一致、继续使用原图") + "，又有节点牌子变更: " + summary);
      return;
    }
    if (now == Level.EVICTED) {
      logger.warn("调度图已失效: " + summary + "；" + IMPACT + "，请执行 /fta graph build");
    } else if (blocked > 0) {
      logger.warn(
          "调度图与节点牌子不一致，有交路在用的变化处已封锁 "
              + blocked
              + " 个区间，其余线路照常: "
              + summary
              + "；请执行 /fta graph build");
    } else {
      logger.info("调度图与节点牌子不一致，变化的节点均无交路使用，继续使用原图: " + summary);
    }
    broadcast(adminMessage(batch, now, blocked));
  }

  private int blockedEdges(World world) {
    return railGraphService.pendingRebuildBlockedOperatorEdges(world.getUID()).size();
  }

  private List<Component> adminMessage(PendingBatch batch, Level now, int blocked) {
    List<Component> lines = new ArrayList<>();
    String header =
        now == Level.EVICTED
            ? "graph.alert.stale"
            : blocked > 0 ? "graph.alert.retained-blocked" : "graph.alert.retained";
    lines.add(
        locale.component(
            header,
            Map.of(
                "world", batch.world.getName(),
                "removed", String.valueOf(batch.count(true)),
                "added", String.valueOf(batch.count(false)),
                "count", String.valueOf(blocked))));
    int listed = Math.min(batch.changes.size(), MAX_LISTED_CHANGES);
    for (int i = 0; i < listed; i++) {
      NodeChange change = batch.changes.get(i);
      lines.add(
          locale.component(
              change.usage().isPresent() ? "graph.alert.entry-used" : "graph.alert.entry",
              Map.of(
                  "usage",
                  change.usage().orElse(""),
                  "action",
                  locale.text(
                      change.removed() ? "graph.alert.action-removed" : "graph.alert.action-added"),
                  "type",
                  SignNodeTypeNames.localized(locale, change.definition()),
                  "node",
                  change.definition().nodeId().value(),
                  "x",
                  String.valueOf(change.x()),
                  "y",
                  String.valueOf(change.y()),
                  "z",
                  String.valueOf(change.z()))));
    }
    if (batch.changes.size() > listed) {
      lines.add(
          locale.component(
              "graph.alert.more", Map.of("count", String.valueOf(batch.changes.size() - listed))));
    }
    lines.add(locale.component(blocked > 0 ? "graph.alert.blocked-hint" : "graph.alert.hint"));
    return lines;
  }

  private void broadcast(List<Component> lines) {
    for (Player player : host.onlinePlayers()) {
      if (player.hasPermission(ALERT_PERMISSION)) {
        lines.forEach(player::sendMessage);
      }
    }
  }

  private Level level(World world) {
    if (world == null || railGraphService.getStaleState(world).isEmpty()) {
      return Level.NONE;
    }
    return railGraphService.isServingRetainedStaleSnapshot(world.getUID())
        ? Level.RETAINED
        : Level.EVICTED;
  }

  /**
   * 上次改轨告警。
   *
   * @param episode 告警时失效状态记录的建图时间，用来区分失效期
   * @param blockedEdges 告警时的封锁区间数
   */
  private record TrackEditAlert(Optional<Instant> episode, int blockedEdges) {}

  /** 同一世界在同一 tick 内的节点变更。 */
  private static final class PendingBatch {
    private final World world;
    private final List<NodeChange> changes = new ArrayList<>();
    private Level startLevel;

    private PendingBatch(World world) {
      this.world = world;
    }

    private void add(NodeChange change, Level before) {
      if (startLevel == null) {
        startLevel = before;
      }
      changes.add(change);
    }

    private long count(boolean removed) {
      return changes.stream().filter(change -> change.removed() == removed).count();
    }

    private String consoleSummary() {
      StringBuilder text =
          new StringBuilder("移除 ")
              .append(count(true))
              .append(" 处、新增 ")
              .append(count(false))
              .append(" 处: [");
      int listed = Math.min(changes.size(), MAX_LOGGED_CHANGES);
      for (int i = 0; i < listed; i++) {
        NodeChange change = changes.get(i);
        if (i > 0) {
          text.append(", ");
        }
        text.append(change.removed() ? "-" : "+")
            .append(change.definition().nodeId().value())
            .append('@')
            .append(change.x())
            .append(',')
            .append(change.y())
            .append(',')
            .append(change.z());
      }
      if (changes.size() > listed) {
        text.append(", …另有 ").append(changes.size() - listed).append(" 处");
      }
      return text.append(']').toString();
    }
  }
}
