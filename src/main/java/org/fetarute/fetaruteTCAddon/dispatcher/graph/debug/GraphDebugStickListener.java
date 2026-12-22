package org.fetarute.fetaruteTCAddon.dispatcher.graph.debug;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.Color;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.control.EdgeOverrideRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interaction.GraphNodeClickResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interaction.NodeClickRepeats;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPath;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.query.RailGraphPathFinder;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeRegistry;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;

/**
 * 调度图诊断工具：debug 棍。
 *
 * <p>交互：
 *
 * <ul>
 *   <li>左键牌子/牌子对应轨道：两次选点，输出 edge 或最短路 path 摘要
 *   <li>潜行左键：输出该节点的基本信息（不进入两点选择流程）
 *   <li>潜行右键方块：短暂标出附近自动闭塞点的锚点方块，输出最近空间候选及封锁来源
 * </ul>
 *
 * <p>潜行左键无牌子方块时补充查询 3 格内最近的自动点；空间候选仅用于诊断。其它无节点点击输出“无牌子”提示。
 */
public final class GraphDebugStickListener implements Listener {

  private static final double AUTO_BLOCK_RADIUS = 64.0;
  private static final int AUTO_BLOCK_LIMIT = 32;
  private static final long PREVIEW_COOLDOWN_NANOS = 500_000_000L;
  private static final Particle.DustOptions OPEN_DUST = new Particle.DustOptions(Color.AQUA, 1.2f);
  private static final Particle.DustOptions BLOCKED_DUST =
      new Particle.DustOptions(Color.RED, 1.2f);
  private static final Particle.DustOptions UNRESOLVED_DUST =
      new Particle.DustOptions(Color.ORANGE, 1.2f);

  private final FetaruteTCAddon plugin;
  private final GraphNodeClickResolver nodeClickResolver;
  private final RailGraphService railGraphService;
  private final LocaleManager locale;
  private final Consumer<String> debugLogger;
  private final NamespacedKey debugStickKey;
  private final NamespacedKey selectedNodeKey;
  private final NamespacedKey selectedWorldKey;
  private final AutoBlockDiagnostics autoBlockDiagnostics;
  private final Map<UUID, Long> lastPreviews = new HashMap<>();
  private final NodeClickRepeats clickRepeats;

  public GraphDebugStickListener(
      FetaruteTCAddon plugin,
      SignNodeRegistry registry,
      RailGraphService railGraphService,
      LocaleManager locale,
      Consumer<String> debugLogger) {
    this(plugin, registry, railGraphService, locale, new NodeClickRepeats(), debugLogger);
  }

  GraphDebugStickListener(
      FetaruteTCAddon plugin,
      SignNodeRegistry registry,
      RailGraphService railGraphService,
      LocaleManager locale,
      NodeClickRepeats clickRepeats,
      Consumer<String> debugLogger) {
    this.clickRepeats = Objects.requireNonNull(clickRepeats, "clickRepeats");
    this.plugin = Objects.requireNonNull(plugin, "plugin");
    this.nodeClickResolver =
        new GraphNodeClickResolver(plugin, Objects.requireNonNull(registry, "registry"));
    this.railGraphService = Objects.requireNonNull(railGraphService, "railGraphService");
    this.autoBlockDiagnostics = new AutoBlockDiagnostics(railGraphService);
    this.locale = Objects.requireNonNull(locale, "locale");
    this.debugLogger = debugLogger != null ? debugLogger : message -> {};
    this.debugStickKey = new NamespacedKey(plugin, "graph_debug_stick");
    this.selectedNodeKey = new NamespacedKey(plugin, "graph_debug_stick_node");
    this.selectedWorldKey = new NamespacedKey(plugin, "graph_debug_stick_world");
  }

  /** 生成带 PDC 标记的 debug 棍物品。 */
  public ItemStack createDebugStickItem() {
    ItemStack stick = new ItemStack(org.bukkit.Material.STICK, 1);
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
    meta.getPersistentDataContainer().set(debugStickKey, PersistentDataType.BYTE, (byte) 1);
    stick.setItemMeta(meta);
    return stick;
  }

  /** 点空气的事件默认算已取消，所以不能 ignoreCancelled：悬空的 TCC 轨道只有这条事件。 */
  @EventHandler(priority = EventPriority.NORMAL)
  public void onLeftClick(PlayerInteractEvent event) {
    boolean air = event.getAction() == Action.LEFT_CLICK_AIR;
    if (!air
        && (event.getAction() != Action.LEFT_CLICK_BLOCK
            || event.useInteractedBlock() == Event.Result.DENY)) {
      return;
    }
    if (event.getHand() != org.bukkit.inventory.EquipmentSlot.HAND) {
      return;
    }
    Player player = event.getPlayer();
    ItemStack item = player.getInventory().getItemInMainHand();
    if (!isDebugStick(item) || !player.hasPermission("fetarute.graph.query")) {
      return;
    }

    Block clicked = event.getClickedBlock();
    Optional<SignNodeDefinition> sight = nodeClickResolver.alongSight(player, clicked);
    if (clicked == null && sight.isEmpty()) {
      return;
    }

    Optional<SignNodeDefinition> defOpt =
        sight.or(() -> nodeClickResolver.resolveNodeFromBlock(clicked));
    if (defOpt.isEmpty()) {
      if (player.isSneaking()) {
        Optional<AutoBlockDiagnostics.Report> nearby =
            autoBlockDiagnostics.nearby(
                clicked.getWorld().getUID(),
                clicked.getLocation().toVector().add(new org.bukkit.util.Vector(0.5, 0.5, 0.5)),
                3.0,
                1,
                Instant.now());
        if (nearby.isPresent() && !nearby.get().points().isEmpty()) {
          showAutoBlock(player, nearby.get().points().get(0));
          event.setCancelled(true);
          return;
        }
      }
      player.sendMessage(
          locale.component(
              "command.graph.debugstick.no-sign",
              Map.of(
                  "x",
                  String.valueOf(clicked.getX()),
                  "y",
                  String.valueOf(clicked.getY()),
                  "z",
                  String.valueOf(clicked.getZ()))));
      event.setCancelled(true);
      return;
    }

    NodeId nodeId = defOpt.get().nodeId();
    if (clickRepeats.repeated(player.getUniqueId(), nodeId)) {
      event.setCancelled(true);
      return;
    }
    if (player.isSneaking()) {
      sendNodeInfo(player, nodeId);
      event.setCancelled(true);
      return;
    }

    PersistentDataContainer container = player.getPersistentDataContainer();
    String worldValue = player.getWorld().getUID().toString();
    String selectedWorld = container.get(selectedWorldKey, PersistentDataType.STRING);
    String selectedNode = container.get(selectedNodeKey, PersistentDataType.STRING);
    if (air && nodeId.value().equals(selectedNode)) {
      return;
    }
    if (selectedWorld == null || selectedNode == null || !selectedWorld.equals(worldValue)) {
      container.set(selectedWorldKey, PersistentDataType.STRING, worldValue);
      container.set(selectedNodeKey, PersistentDataType.STRING, nodeId.value());
      player.sendMessage(
          locale.component(
              "command.graph.debugstick.select.first", Map.of("node", nodeId.value())));
      debugLogger.accept("debugstick 选点: player=" + player.getName() + " node=" + nodeId.value());
      event.setCancelled(true);
      return;
    }

    container.remove(selectedWorldKey);
    container.remove(selectedNodeKey);
    NodeId first = NodeId.of(selectedNode);
    plugin.getSectionDiagnostics().ifPresent(session -> session.select(player, first, nodeId));
    sendEdgeOrPath(player, first, nodeId);
    event.setCancelled(true);
  }

  /**
   * 潜行右键方块时，仅为操作者短暂标出附近锚点方块，并输出最近候选的邻接区间。
   *
   * <p>不安排周期任务、不加载区块；每次最多 32 个点、每秒最多两次。粒子表示快照锚点范围，既不是轨道控制点，也不表示列车已获运动授权。
   */
  @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
  public void onPreviewAutoBlocks(PlayerInteractEvent event) {
    if (event.getAction() != Action.RIGHT_CLICK_BLOCK
        || event.getHand() != org.bukkit.inventory.EquipmentSlot.HAND) {
      return;
    }
    Player player = event.getPlayer();
    if (!player.isSneaking()
        || !player.hasPermission("fetarute.graph.query")
        || !isDebugStick(player.getInventory().getItemInMainHand())) {
      return;
    }
    event.setCancelled(true);
    long nowNanos = System.nanoTime();
    Long previous = lastPreviews.get(player.getUniqueId());
    if (previous != null && nowNanos - previous < PREVIEW_COOLDOWN_NANOS) {
      return;
    }
    lastPreviews.put(player.getUniqueId(), nowNanos);
    Optional<AutoBlockDiagnostics.Report> report =
        autoBlockDiagnostics.nearby(
            player.getWorld().getUID(),
            player.getLocation().toVector(),
            AUTO_BLOCK_RADIUS,
            AUTO_BLOCK_LIMIT,
            Instant.now());
    if (report.isEmpty()) {
      player.sendMessage(locale.component("command.graph.info.missing"));
      return;
    }
    AutoBlockDiagnostics.Report result = report.get();
    player.sendMessage(
        locale.component(
            "command.graph.debugstick.auto-block.preview",
            Map.of(
                "shown",
                String.valueOf(result.points().size()),
                "total",
                String.valueOf(result.total()),
                "radius",
                "64",
                "built_at",
                result.builtAt().toString())));
    result.points().forEach(point -> markAutoBlock(player, point));
    result.points().stream().findFirst().ifPresent(point -> showAutoBlock(player, point));
  }

  /** 玩家退出后清除预览节流记录，不保留离线玩家身份。 */
  @EventHandler
  public void onQuit(PlayerQuitEvent event) {
    lastPreviews.remove(event.getPlayer().getUniqueId());
    plugin
        .getSectionDiagnostics()
        .ifPresent(session -> session.leave(event.getPlayer().getUniqueId()));
  }

  private void showAutoBlock(Player player, AutoBlockDiagnostics.Point point) {
    player.sendMessage(
        locale.component(
            "command.graph.debugstick.auto-block.point",
            Map.of(
                "node",
                point.nodeId().value(),
                "x",
                String.valueOf(point.anchor().x()),
                "y",
                String.valueOf(point.anchor().y()),
                "z",
                String.valueOf(point.anchor().z()))));
    if (point.namedEdge().isPresent()) {
      EdgeId named = point.namedEdge().get();
      player.sendMessage(
          locale.component(
              "command.graph.debugstick.auto-block.span",
              Map.of("from", named.a().value(), "to", named.b().value())));
    } else {
      player.sendMessage(locale.component("command.graph.debugstick.auto-block.unresolved"));
    }
    for (AutoBlockDiagnostics.Segment segment : point.segments()) {
      player.sendMessage(
          locale.component(
              "command.graph.debugstick.auto-block.segment",
              Map.of(
                  "neighbour",
                  segment.neighbour().value(),
                  "length",
                  String.valueOf(segment.lengthBlocks()),
                  "status",
                  locale.enumText(
                      "command.graph.debugstick.auto-block.status", segment.status()))));
    }
  }

  private static void markAutoBlock(Player player, AutoBlockDiagnostics.Point point) {
    Particle.DustOptions color =
        point.blocked() ? BLOCKED_DUST : point.namedEdge().isEmpty() ? UNRESOLVED_DUST : OPEN_DUST;
    for (int x = 0; x <= 1; x++) {
      for (int y = 0; y <= 1; y++) {
        for (int z = 0; z <= 1; z++) {
          player.spawnParticle(
              Particle.DUST,
              point.anchor().x() + x,
              point.anchor().y() + y,
              point.anchor().z() + z,
              1,
              0,
              0,
              0,
              0,
              color);
        }
      }
    }
  }

  private boolean isDebugStick(ItemStack item) {
    if (item == null || item.getType() != org.bukkit.Material.STICK) {
      return false;
    }
    ItemMeta meta = item.getItemMeta();
    if (meta == null) {
      return false;
    }
    return meta.getPersistentDataContainer().has(debugStickKey, PersistentDataType.BYTE);
  }

  private void sendNodeInfo(Player player, NodeId nodeId) {
    if (player == null || nodeId == null) {
      return;
    }
    World world = player.getWorld();
    Optional<RailGraphService.RailGraphSnapshot> snapshotOpt = railGraphService.getSnapshot(world);
    if (snapshotOpt.isEmpty()) {
      player.sendMessage(locale.component("command.graph.info.missing"));
      return;
    }
    RailGraph graph = snapshotOpt.get().graph();
    Optional<org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode> nodeOpt =
        graph.findNode(nodeId);
    if (nodeOpt.isEmpty()) {
      player.sendMessage(
          locale.component("command.graph.query.node-not-found", Map.of("node", nodeId.value())));
      return;
    }
    var node = nodeOpt.get();
    int edges = graph.edgesFrom(nodeId).size();
    String componentKey = railGraphService.componentKey(world.getUID(), nodeId).orElse("-");
    org.bukkit.util.Vector pos = node.worldPosition();
    player.sendMessage(
        locale.component(
            "command.graph.debugstick.node.header",
            Map.of(
                "node",
                nodeId.value(),
                "type",
                node.type().name(),
                "x",
                String.valueOf(pos.getBlockX()),
                "y",
                String.valueOf(pos.getBlockY()),
                "z",
                String.valueOf(pos.getBlockZ()),
                "edges",
                String.valueOf(edges),
                "component",
                componentKey)));
  }

  private void sendEdgeOrPath(Player player, NodeId a, NodeId b) {
    if (player == null || a == null || b == null) {
      return;
    }
    World world = player.getWorld();
    UUID worldId = world.getUID();
    Optional<RailGraphService.RailGraphSnapshot> snapshotOpt = railGraphService.getSnapshot(world);
    if (snapshotOpt.isEmpty()) {
      player.sendMessage(locale.component("command.graph.info.missing"));
      return;
    }
    Instant now = Instant.now();
    RailGraph graph =
        new EdgeOverrideRailGraph(
            snapshotOpt.get().graph(), railGraphService.edgeOverrides(worldId), now);

    if (graph.findNode(a).isEmpty()) {
      player.sendMessage(
          locale.component("command.graph.query.node-not-found", Map.of("node", a.value())));
      return;
    }
    if (graph.findNode(b).isEmpty()) {
      player.sendMessage(
          locale.component("command.graph.query.node-not-found", Map.of("node", b.value())));
      return;
    }

    RailEdge edge = findEdgeOrNull(graph, a, b);
    if (edge != null) {
      sendEdgeInfo(player, worldId, graph, edge, a, b, now);
      return;
    }

    RailGraphPathFinder finder = new RailGraphPathFinder();
    Optional<RailGraphPath> pathOpt =
        finder.shortestPath(graph, a, b, RailGraphPathFinder.Options.shortestDistance());
    if (pathOpt.isEmpty()) {
      player.sendMessage(
          locale.component(
              "command.graph.query.unreachable", Map.of("from", a.value(), "to", b.value())));
      return;
    }
    RailGraphPath path = pathOpt.get();
    double defaultSpeed = defaultSpeedBlocksPerSecond();
    Duration eta = estimateEta(path.totalLengthBlocks(), defaultSpeed);
    player.sendMessage(
        locale.component(
            "command.graph.path.header",
            Map.of(
                "from",
                a.value(),
                "to",
                b.value(),
                "hops",
                String.valueOf(path.nodes().size() - 1),
                "distance_blocks",
                String.valueOf(path.totalLengthBlocks()),
                "eta",
                formatEta(eta))));
  }

  private void sendEdgeInfo(
      Player player,
      UUID worldId,
      RailGraph graph,
      RailEdge edge,
      NodeId a,
      NodeId b,
      Instant now) {
    double defaultSpeed = defaultSpeedBlocksPerSecond();
    double baseSpeed =
        Double.isFinite(edge.baseSpeedLimit()) && edge.baseSpeedLimit() > 0.0
            ? edge.baseSpeedLimit()
            : defaultSpeed;
    String baseText = formatSpeed(baseSpeed);
    String overrideText = "-";
    String tempText = "-";
    var overrides = railGraphService.edgeOverrides(worldId);
    if (overrides != null) {
      var override = overrides.get(EdgeId.undirected(edge.from(), edge.to()));
      if (override != null) {
        if (override.speedLimitBlocksPerSecond().isPresent()) {
          overrideText = formatSpeed(override.speedLimitBlocksPerSecond().getAsDouble());
        }
        if (override.isTempSpeedActive(now)) {
          tempText = formatSpeed(override.tempSpeedLimitBlocksPerSecond().getAsDouble());
        }
      }
    }
    double effectiveSpeed =
        railGraphService.effectiveSpeedLimitBlocksPerSecond(worldId, edge, now, defaultSpeed);
    String effectiveText = formatSpeed(effectiveSpeed);
    boolean blocked = graph.isBlocked(edge.id());

    player.sendMessage(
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
                blocked ? locale.text("command.common.yes") : locale.text("command.common.no"),
                "base_speed",
                baseText,
                "override_speed",
                overrideText,
                "temp_speed",
                tempText,
                "effective_speed",
                effectiveText)));
  }

  private RailEdge findEdgeOrNull(RailGraph graph, NodeId a, NodeId b) {
    if (graph == null || a == null || b == null) {
      return null;
    }
    for (RailEdge edge : graph.edgesFrom(a)) {
      if (edge == null) {
        continue;
      }
      if (Objects.equals(edge.from(), a) && Objects.equals(edge.to(), b)) {
        return edge;
      }
      if (Objects.equals(edge.from(), b) && Objects.equals(edge.to(), a)) {
        return edge;
      }
    }
    return null;
  }

  private double defaultSpeedBlocksPerSecond() {
    ConfigManager manager = plugin.getConfigManager();
    if (manager == null) {
      return ConfigManager.GraphSettings.defaults().defaultSpeedBlocksPerSecond();
    }
    ConfigManager.ConfigView current = manager.current();
    if (current == null || current.graphSettings() == null) {
      return ConfigManager.GraphSettings.defaults().defaultSpeedBlocksPerSecond();
    }
    return current.graphSettings().defaultSpeedBlocksPerSecond();
  }

  private Duration estimateEta(long distanceBlocks, double speedBlocksPerSecond) {
    if (distanceBlocks <= 0) {
      return Duration.ZERO;
    }
    if (!Double.isFinite(speedBlocksPerSecond) || speedBlocksPerSecond <= 0.0) {
      return Duration.ZERO;
    }
    double seconds = distanceBlocks / speedBlocksPerSecond;
    long millis = (long) Math.round(seconds * 1000.0);
    if (millis < 0) {
      return Duration.ZERO;
    }
    return Duration.ofMillis(millis);
  }

  private String formatSpeed(double speedBlocksPerSecond) {
    if (!Double.isFinite(speedBlocksPerSecond) || speedBlocksPerSecond <= 0.0) {
      return "-";
    }
    return org.fetarute
        .fetaruteTCAddon
        .dispatcher
        .graph
        .control
        .RailSpeed
        .ofBlocksPerSecond(speedBlocksPerSecond)
        .formatWithAllUnits();
  }

  private String formatEta(Duration duration) {
    if (duration == null) {
      return "-";
    }
    long seconds = Math.max(0L, duration.getSeconds());
    if (seconds < 60) {
      return seconds + "s";
    }
    long minutes = seconds / 60;
    long remain = seconds % 60;
    if (minutes < 60) {
      return remain == 0 ? (minutes + "m") : (minutes + "m " + remain + "s");
    }
    long hours = minutes / 60;
    long minRemain = minutes % 60;
    return minRemain == 0 ? (hours + "h") : (hours + "h " + minRemain + "m");
  }
}
