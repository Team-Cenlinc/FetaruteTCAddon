package org.fetarute.fetaruteTCAddon.inspector;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.function.Supplier;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.StopAlignment;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.TimetableSpawnManager;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.TimetableSpawnManager.DepotForecast;
import org.fetarute.fetaruteTCAddon.drive.crew.SignallerCallDialog;
import org.fetarute.fetaruteTCAddon.drive.hud.CrewMarks;
import org.fetarute.fetaruteTCAddon.drive.hud.DriveSidebar;
import org.fetarute.fetaruteTCAddon.drive.hud.InspectionMarks;
import org.fetarute.fetaruteTCAddon.drive.inventory.CrewHotbar;
import org.fetarute.fetaruteTCAddon.drive.inventory.CrewMenuHolder;
import org.fetarute.fetaruteTCAddon.drive.inventory.SiteBoard;
import org.fetarute.fetaruteTCAddon.drive.session.DriveSessionManager;
import org.fetarute.fetaruteTCAddon.interlink.ServerIdentity;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;

/**
 * 列检模块在服务器上的外壳：建服务、每秒巡检、按住动作的采样、监听下线、死亡与换游戏模式，插件关闭时让所有列检员下岗。
 *
 * <p>配置在 {@code config.yml} 的 {@code inspector} 段；重载时整个模块重建（列检员下岗，车按原样出库）。
 */
public final class InspectorModule implements Listener {

  private static final long TICK_PERIOD = 20L;

  /** 按住动作的采样周期（tick）。 */
  private static final long SAMPLE_PERIOD = 2L;

  /** 快捷栏、侧边栏、标记每几次采样刷新一次。 */
  private static final long REFRESH_SAMPLES = 3L;

  /** 车厢罩子亮几次刷新、灭几次刷新。 */
  private static final long FLASH_REFRESHES = 2L;

  private static final float PITCH_JITTER = 0.03f;

  private final FetaruteTCAddon plugin;
  private final InspectorService service;
  private final InspectorConfig config;
  private final Map<UUID, PermissionAttachment> chestGuards = new HashMap<>();
  private final InspectorHotbar hotbar;
  private final DriveSidebar sidebar;
  private final Map<UUID, BossBar> bars = new HashMap<>();
  private final Map<UUID, CrewMarks> marks = new HashMap<>();
  private final Map<UUID, InspectionMarks> points = new HashMap<>();
  private final Messenger messenger;
  private final SiteBoard board = new SiteBoard("inspector.board");
  private static final DateTimeFormatter TIME =
      DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());
  private List<SiteBoard.Entry> entries = List.of();
  private Instant refreshBoardAt = Instant.MIN;

  /** 全服共用五秒任务板快照，时刻表查询只随打开窗口触发。 */
  public void openBoard(Player player) {
    LocaleManager locale = plugin.getLocaleManager();
    if (service.onDuty(player.getUniqueId())) {
      player.sendMessage(locale.component("inspector.duty.start.already-on-duty"));
      return;
    }
    Instant now = Instant.now();
    if (!now.isBefore(refreshBoardAt)) {
      List<InspectorService.DepotStatus> depots = service.depots();
      Map<String, DepotForecast> forecasts =
          depots.isEmpty()
              ? Map.of()
              : plugin
                  .getSpawnManager()
                  .filter(TimetableSpawnManager.class::isInstance)
                  .map(TimetableSpawnManager.class::cast)
                  .map(manager -> manager.depotForecast(now))
                  .orElse(Map.of());
      entries =
          depots.stream()
              .sorted(
                  Comparator.comparingInt(InspectorService.DepotStatus::inspectors)
                      .thenComparing(InspectorService.DepotStatus::depot))
              .map(depot -> boardEntry(depot, forecasts))
              .toList();
      refreshBoardAt = now.plusSeconds(5);
    }
    if (entries.isEmpty()) {
      player.sendMessage(locale.component("inspector.command.depots.no-tracks"));
      return;
    }
    board.open(player, locale, entries);
  }

  private SiteBoard.Entry boardEntry(
      InspectorService.DepotStatus depot, Map<String, DepotForecast> forecasts) {
    Optional<DepotForecast> forecast =
        depot.tracks().stream()
            .map(track -> forecasts.get(depot.depot().toUpperCase(Locale.ROOT) + ":" + track))
            .filter(Objects::nonNull)
            .reduce(DepotForecast::merge);
    return new SiteBoard.Entry(
        depot.inspectors() > 0,
        Map.of(
            "depot",
            depot.depot(),
            "tracks",
            String.valueOf(depot.tracks().size()),
            "staff",
            String.valueOf(depot.inspectors()),
            "next",
            forecast.map(value -> TIME.format(value.next())).orElse("—"),
            "count",
            String.valueOf(forecast.map(DepotForecast::count).orElse(0))),
        who ->
            service.startAt(
                who.getUniqueId(),
                who.getName(),
                who.hasPermission(InspectorService.PERMISSION),
                Optional.of(depot.depot())));
  }

  private long samples;
  private BukkitTask task;
  private BukkitTask sampleTask;

  public InspectorModule(FetaruteTCAddon plugin) {
    this.plugin = Objects.requireNonNull(plugin, "plugin");
    this.config =
        InspectorConfig.from(
            plugin.getConfig().getConfigurationSection("inspector"), plugin.getLogger()::warning);
    this.messenger = new Messenger(plugin, plugin::getLocaleManager, config);
    this.service =
        new InspectorService(
            new DispatcherInspectorWorld(plugin),
            () -> config,
            Instant::now,
            messenger,
            new SplittableRandom());

    this.hotbar =
        new InspectorHotbar(
            plugin,
            plugin::getLocaleManager,
            this::pressed,
            service::releaseTool,
            this::openMenu,
            this::clientMillis);
    service.setClientClock(this::clientMillis, hotbar::pending);
    this.sidebar = new DriveSidebar(plugin.getLocaleManager());
    service.setDutyListener(
        new InspectorService.DutyListener() {
          @Override
          public boolean secure(UUID player) {
            Player online = Bukkit.getPlayer(player);
            return online != null && blockTrainChest(online);
          }

          @Override
          public void started(UUID player) {
            Player online = Bukkit.getPlayer(player);
            if (online != null) {
              hotbar.startInput(player, online.getInventory().getHeldItemSlot());
              refresh(online);
            }
          }

          @Override
          public void ended(UUID player) {
            PermissionAttachment guard = chestGuards.remove(player);
            if (guard != null) {
              guard.remove();
            }
            Player online = Bukkit.getPlayer(player);
            if (online != null) {
              hotbar.remove(online);
              sidebar.hide(online);
              if (online.getOpenInventory().getTopInventory().getHolder()
                  instanceof CrewMenuHolder) {
                online.closeInventory();
              }
            } else {
              hotbar.forget(player);
            }
            sidebar.forget(player);
            hideBar(player, online);
            Optional.ofNullable(marks.remove(player)).ifPresent(mark -> mark.hide(online));
            Optional.ofNullable(points.remove(player)).ifPresent(mark -> mark.hide(online));
          }
        });
  }

  /** TC 可能在本插件的交互事件之前从附件命中转发收车，还会在方块交互中读真实主手。 当班期间仅屏蔽收放车权限，使用 TC 自己的判定复核，不能屏蔽时拒绝上岗。不移动或改写玩家物品。 */
  private boolean blockTrainChest(Player player) {
    PermissionAttachment guard = player.addAttachment(plugin, "train.command.chest.use", false);
    try {
      if (com.bergerkiller.bukkit.tc.Permission.COMMAND_STORAGE_CHEST_USE.has(player)) {
        return false;
      }
      chestGuards.put(player.getUniqueId(), guard);
      return true;
    } finally {
      if (!chestGuards.containsKey(player.getUniqueId())) {
        guard.remove();
      }
    }
  }

  /** 列检员的快捷栏：主类要把它接到驾驶模块的数据包监听上。 */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "数据包监听要问同一个快捷栏。")
  public CrewHotbar hotbar() {
    return hotbar;
  }

  /** 列检服务本体：主类要把它接到调度与在岗登记。 */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "故意交出服务本体：车库出车、命令与在岗查询都要问同一个服务。")
  public InspectorService service() {
    return service;
  }

  /** 只有首次启动会导入旧名单。异步返回前保持空名单，存储不可用时不会退回旧配置。 */
  private void loadDepots() {
    var storage = plugin.getStorageManager();
    if (storage == null || !storage.isReady() || storage.provider().isEmpty()) {
      plugin.getLogger().warning("存储未就绪，列检车库未加载");
      return;
    }
    var repository = storage.provider().orElseThrow().inspectorDepots();
    String server = ServerIdentity.id().orElse("");
    List<String> legacy = List.copyOf(plugin.getConfig().getStringList("inspector.depots"));
    Bukkit.getScheduler()
        .runTaskAsynchronously(
            plugin,
            () -> {
              try {
                var snapshot = repository.load(server, legacy);
                if (plugin.isEnabled()) {
                  Bukkit.getScheduler().runTask(plugin, () -> service.applyRoster(snapshot));
                }
              } catch (RuntimeException ex) {
                plugin.getLogger().severe("列检车库加载失败，暂不可上岗: " + ex);
              }
            });
  }

  /** 开始巡检、监听事件。 */
  public void start() {
    loadDepots();
    plugin.getServer().getPluginManager().registerEvents(this, plugin);
    plugin.getServer().getPluginManager().registerEvents(board, plugin);
    task =
        plugin
            .getServer()
            .getScheduler()
            .runTaskTimer(plugin, this::tick, TICK_PERIOD, TICK_PERIOD);
    sampleTask =
        plugin
            .getServer()
            .getScheduler()
            .runTaskTimer(plugin, this::sample, SAMPLE_PERIOD, SAMPLE_PERIOD);
  }

  /** 停止：所有列检员下岗。 */
  public void stop() {
    if (task != null) {
      task.cancel();
      task = null;
    }
    if (sampleTask != null) {
      sampleTask.cancel();
      sampleTask = null;
    }
    HandlerList.unregisterAll(this);
    HandlerList.unregisterAll(board);
    service.shutdown();
    hotbar.removeAll();
    sidebar.hideAll();
    for (UUID id : List.copyOf(bars.keySet())) {
      hideBar(id, Bukkit.getPlayer(id));
    }
    marks.forEach((id, mark) -> mark.hide(Bukkit.getPlayer(id)));
    marks.clear();
    points.forEach((id, mark) -> mark.hide(Bukkit.getPlayer(id)));
    points.clear();
  }

  private void tick() {
    try {
      service.tick();
    } catch (RuntimeException ex) {
      plugin.getLogger().warning("列检巡检失败：" + ex);
    }
  }

  private void sample() {
    if (!service.hasDuties()) {
      return;
    }
    try {
      service.sample();
      samples++;
      if (samples % REFRESH_SAMPLES != 0L) {
        return;
      }
      for (UUID id : service.onDutyPlayers()) {
        Player online = Bukkit.getPlayer(id);
        if (online != null) {
          refresh(online);
        }
      }
    } catch (RuntimeException ex) {
      plugin.getLogger().warning("列检采样失败：" + ex);
    }
  }

  /** 按此刻的样子刷新快捷栏与侧边栏（样子没变时不重发）。 */
  private void refresh(Player player) {
    UUID id = player.getUniqueId();
    service.view(id).ifPresent(view -> hotbar.show(player, view));
    hotbar.showHand(player);
    service
        .snapshot(id)
        .ifPresent(
            snapshot -> {
              sidebar.update(
                  player,
                  "inspector.sidebar.title",
                  snapshot.depot(),
                  InspectorDisplay.rows(snapshot));
              showBar(player, snapshot);
            });
    drawMarks(player);
  }

  private void showBar(Player player, InspectorDisplay.Snapshot snapshot) {
    LocaleManager locale = plugin.getLocaleManager();
    if (locale == null) {
      return;
    }
    InspectorDisplay.Bar shown = InspectorDisplay.bar(snapshot, config.earlySpawnSeconds());
    BossBar bar =
        bars.computeIfAbsent(
            player.getUniqueId(),
            id -> {
              BossBar created =
                  BossBar.bossBar(
                      Component.empty(), 1.0f, BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);
              player.showBossBar(created);
              return created;
            });
    bar.name(locale.component(shown.key(), shown.values()));
    bar.progress(shown.progress());
    bar.color(shown.urgent() ? BossBar.Color.GREEN : BossBar.Color.BLUE);
  }

  private void hideBar(UUID id, Player online) {
    BossBar bar = bars.remove(id);
    if (bar != null && online != null) {
      online.hideBossBar(bar);
    }
  }

  /** 车头标线一直画到这一列办完；车身罩子在设防护之前闪；设了防护后亮检查点。 */
  private void drawMarks(Player player) {
    UUID id = player.getUniqueId();
    Optional<InspectorDisplay.Marks> wanted = service.marks(id);
    if (wanted.isEmpty()) {
      Optional.ofNullable(marks.get(id)).ifPresent(mark -> mark.hide(player));
      Optional<List<InspectorDisplay.PointMark>> review = service.reviewMarks(id);
      if (review.isPresent() && !review.get().isEmpty()) {
        drawPoints(player, review.get());
      } else {
        Optional.ofNullable(points.get(id)).ifPresent(mark -> mark.hide(player));
      }
      return;
    }
    InspectorDisplay.Marks shown = wanted.get();
    World world = Bukkit.getWorld(shown.head().world());
    CrewMarks crew = marks.computeIfAbsent(id, ignored -> new CrewMarks());
    InspectionMarks checks =
        points.computeIfAbsent(
            id, ignored -> new InspectionMarks(config.hitboxWidth(), config.hitboxHeight()));
    if (world == null || !world.equals(player.getWorld())) {
      crew.hide(player);
      checks.hide(player);
      return;
    }
    crew.showStand(
        player,
        world,
        new Vector(shown.head().x(), shown.head().y(), shown.head().z()),
        new Vector(shown.forwardX(), 0.0, shown.forwardZ()));
    boolean lit = shown.flashing() && (samples / REFRESH_SAMPLES / FLASH_REFRESHES) % 2L == 0L;
    if (lit) {
      crew.showCars(player, world, cars(shown.trainName()));
    } else {
      crew.hideCars(player);
    }
    List<InspectionMarks.Mark> drawn = new ArrayList<>(shown.points().size());
    for (InspectorDisplay.PointMark mark : shown.points()) {
      drawn.add(
          new InspectionMarks.Mark(
              mark.index(),
              new Vector(mark.spot().x(), mark.spot().y(), mark.spot().z()),
              lookOf(mark.state())));
    }
    checks.show(player, world, drawn);
  }

  /** 复盘：只画检查点（按结果着色），不画车头标线与车身罩子；点击范围照旧，用来再听一次。 */
  private void drawPoints(Player player, List<InspectorDisplay.PointMark> shown) {
    World world = Bukkit.getWorld(shown.get(0).spot().world());
    InspectionMarks checks =
        points.computeIfAbsent(
            player.getUniqueId(),
            ignored -> new InspectionMarks(config.hitboxWidth(), config.hitboxHeight()));
    if (world == null || !world.equals(player.getWorld())) {
      checks.hide(player);
      return;
    }
    List<InspectionMarks.Mark> drawn = new ArrayList<>(shown.size());
    for (InspectorDisplay.PointMark mark : shown) {
      drawn.add(
          new InspectionMarks.Mark(
              mark.index(),
              new Vector(mark.spot().x(), mark.spot().y(), mark.spot().z()),
              lookOf(mark.state())));
    }
    checks.show(player, world, drawn);
  }

  private static InspectionMarks.Look lookOf(InspectorDisplay.PointState state) {
    return switch (state) {
      case PENDING -> InspectionMarks.Look.PENDING;
      case KNOCKED -> InspectionMarks.Look.KNOCKED;
      case REPAIRING -> InspectionMarks.Look.REPAIRING;
      case TREATED, RIGHT -> InspectionMarks.Look.TREATED;
      case MISSED -> InspectionMarks.Look.MISSED;
      case FALSE_CALL -> InspectionMarks.Look.FALSE_CALL;
      case SKIPPED -> InspectionMarks.Look.SKIPPED;
    };
  }

  private static List<CrewMarks.Car> cars(String trainName) {
    Optional<MinecartGroup> found = DispatcherInspectorWorld.group(trainName);
    if (found.isEmpty()) {
      return List.of();
    }
    MinecartGroup group = found.get();
    double length = 2.0 * StopAlignment.frontOffsetBlocks(group);
    List<CrewMarks.Car> cars = new ArrayList<>(group.size());
    for (MinecartMember<?> member : group) {
      Vector forward = member.getOrientationForward();
      cars.add(
          new CrewMarks.Car(
              member.getEntity().getLocation().toVector(),
              forward == null ? new Vector(1.0, 0.0, 0.0) : forward,
              length));
    }
    return cars;
  }

  /** 玩家的客户端时钟；驾驶模块没接上时按真实时间。 */
  private long clientMillis(UUID id) {
    DriveSessionManager drive = plugin.getDriveSessionManager();
    return drive == null ? System.currentTimeMillis() : drive.clientClock().now(id);
  }

  /** 快捷栏上的右键包（主线程）。 */
  private void pressed(
      Player player, InspectorHotbar.Button button, int entityId, boolean fresh, long at) {
    UUID id = player.getUniqueId();
    switch (button) {
      case PROTECT -> {
        if (fresh) {
          service.pressProtection(id);
          refresh(player);
        }
      }
      case HAMMER -> service.use(id, InspectorService.Tool.HAMMER, pointAt(id, entityId), at);
      case TREAT -> service.use(id, InspectorService.Tool.TREAT, pointAt(id, entityId), at);
    }
  }

  private OptionalInt pointAt(UUID player, int entityId) {
    InspectionMarks checks = points.get(player);
    return checks == null || entityId < 0 ? OptionalInt.empty() : checks.pointAt(entityId);
  }

  /** 打开菜单（F）。 */
  private void openMenu(Player player) {
    UUID id = player.getUniqueId();
    LocaleManager locale = plugin.getLocaleManager();
    Optional<InspectorDisplay.Snapshot> snapshot = service.snapshot(id);
    if (locale == null || snapshot.isEmpty() || hotbar.menuTopSize(id) > 0) {
      return;
    }
    Inventory inventory =
        InspectorMenu.create(
            locale,
            snapshot.get(),
            service.offConfirming(id),
            this::menuClicked,
            closed -> hotbar.setMenuOpen(closed.getUniqueId(), 0));
    hotbar.setMenuOpen(id, InspectorMenu.SIZE);
    if (player.openInventory(inventory) == null) {
      hotbar.setMenuOpen(id, 0);
    }
  }

  private void menuClicked(Player player, int slot) {
    UUID id = player.getUniqueId();
    Optional<InspectorMenu.Action> action = InspectorMenu.Action.at(slot);
    if (action.isEmpty()) {
      return;
    }
    switch (action.get()) {
      case CALL -> {
        player.closeInventory();
        openCall(player);
      }
      case OFF -> {
        service.pressOff(id);
        if (service.onDuty(id)) {
          Inventory top = player.getOpenInventory().getTopInventory();
          service
              .snapshot(id)
              .ifPresent(
                  snapshot ->
                      InspectorMenu.render(
                          top, plugin.getLocaleManager(), snapshot, service.offConfirming(id)));
        }
      }
      case LISTEN_NORMAL -> messenger.preview(player, KnockSound.NORMAL);
      case LISTEN_LOOSE -> messenger.preview(player, KnockSound.LOOSE);
      case LISTEN_DAMAGED -> messenger.preview(player, KnockSound.DAMAGED);
      case INFO -> {}
    }
  }

  /** 呼叫信号员：就手上这一列弹出选原因的对话框。 */
  private void openCall(Player player) {
    UUID id = player.getUniqueId();
    Optional<String> train = service.callTarget(id);
    LocaleManager locale = plugin.getLocaleManager();
    if (locale == null) {
      return;
    }
    if (train.isEmpty()) {
      player.sendMessage(locale.component("inspector.call.no-train"));
      return;
    }
    SignallerCallDialog.open(
        plugin,
        locale,
        player,
        service.depotName(id).orElse(""),
        false,
        (who, reason) -> service.call(who.getUniqueId(), train.get(), reason));
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onQuit(PlayerQuitEvent event) {
    service.playerQuit(event.getPlayer().getUniqueId());
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onDeath(PlayerDeathEvent event) {
    service.playerIncapacitated(event.getEntity().getUniqueId());
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onGameMode(PlayerGameModeChangeEvent event) {
    service.playerIncapacitated(event.getPlayer().getUniqueId());
  }

  private static NamespacedKey tipKey(Plugin plugin, InspectorMessenger.Tip tip) {
    return new NamespacedKey(plugin, "inspector_tip_" + tip.key().replace('-', '_'));
  }

  /** 重置列检员的第一次提示（与驾驶、车掌、站长提示一起，{@code /fta drive tutorial reset}）。 */
  public static void resetTips(Plugin plugin, Player player) {
    for (InspectorMessenger.Tip tip : InspectorMessenger.Tip.values()) {
      player.getPersistentDataContainer().remove(tipKey(plugin, tip));
    }
  }

  /** 发语言文件里的消息，放敲击声。第一次提示记在玩家持久数据里，每种只出一次。 */
  private static final class Messenger implements InspectorMessenger {

    private final Plugin plugin;
    private final Supplier<LocaleManager> locale;
    private final InspectorConfig config;
    private final SplittableRandom random = new SplittableRandom();

    Messenger(Plugin plugin, Supplier<LocaleManager> locale, InspectorConfig config) {
      this.plugin = plugin;
      this.locale = locale;
      this.config = config;
    }

    @Override
    public void tip(UUID player, Tip tip) {
      Player online = player == null ? null : Bukkit.getPlayer(player);
      LocaleManager manager = locale.get();
      if (online == null || manager == null) {
        return;
      }
      NamespacedKey flag = tipKey(plugin, tip);
      if (online.getPersistentDataContainer().has(flag, PersistentDataType.BYTE)) {
        return;
      }
      online.getPersistentDataContainer().set(flag, PersistentDataType.BYTE, (byte) 1);
      online.sendMessage(manager.component("inspector.tips." + tip.key()));
      online.playSound(online.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.6f, 1.6f);
    }

    @Override
    public void send(UUID player, String key, Map<String, String> values) {
      Player online = player == null ? null : Bukkit.getPlayer(player);
      LocaleManager manager = locale.get();
      if (online != null && manager != null) {
        online.sendMessage(manager.component(key, values));
      }
    }

    @Override
    public void alert(UUID player, String key, Map<String, String> values) {
      Player online = player == null ? null : Bukkit.getPlayer(player);
      LocaleManager manager = locale.get();
      if (online == null || manager == null) {
        return;
      }
      online.sendMessage(manager.component(key, values));
      online.sendActionBar(manager.component(key + "-bar", values));
      online.playSound(online.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 0.8f, 1.4f);
    }

    @Override
    public void cue(UUID player, String key, Map<String, String> values) {
      Player online = player == null ? null : Bukkit.getPlayer(player);
      LocaleManager manager = locale.get();
      if (online != null && manager != null) {
        online.sendActionBar(manager.component(key, values));
      }
    }

    @Override
    public void knock(UUID player, InspectorWorld.Spot at, KnockSound sound) {
      Player online = player == null ? null : Bukkit.getPlayer(player);
      World world = Bukkit.getWorld(at.world());
      if (online == null || world == null) {
        return;
      }
      Location location = new Location(world, at.x(), at.y(), at.z());
      play(online, location, sound);
      if (!config.knockParticles()) {
        return;
      }
      switch (sound) {
        case NORMAL -> online.spawnParticle(
            Particle.ELECTRIC_SPARK, location, 4, 0.1, 0.1, 0.1, 0.05);
        case LOOSE -> online.spawnParticle(Particle.ASH, location, 12, 0.15, 0.15, 0.15, 0.0);
        case DAMAGED -> {}
      }
    }

    @Override
    public void quiz(UUID player, UUID question, KnockSound sound, InspectorWorld.Spot at) {
      Player online = Bukkit.getPlayer(player);
      LocaleManager manager = locale.get();
      if (online == null || manager == null) {
        return;
      }
      preview(online, sound);
      Component prompt =
          manager.component(
              "inspector.quiz.prompt",
              Map.of("seconds", String.valueOf(InspectorService.QUIZ_SECONDS)));
      Component hover = manager.component("inspector.quiz.hover");
      for (KnockSound choice : KnockSound.values()) {
        prompt =
            prompt
                .append(Component.text("  "))
                .append(
                    manager
                        .component("inspector.quiz.option-" + choice.key())
                        .hoverEvent(hover)
                        .clickEvent(
                            ClickEvent.runCommand(
                                "/fta inspector answer " + question + " " + choice.key())));
      }
      online.sendMessage(prompt);
    }

    @Override
    public void quizResult(UUID player, String feedbackKey, KnockSound correct) {
      Player online = Bukkit.getPlayer(player);
      LocaleManager manager = locale.get();
      if (online != null && manager != null) {
        online.sendMessage(
            Component.empty()
                .append(manager.component(feedbackKey))
                .append(Component.space())
                .append(manager.component("inspector.quiz." + correct.key())));
      }
    }

    @Override
    public void leak(UUID player, InspectorWorld.Spot at) {
      Player online = player == null ? null : Bukkit.getPlayer(player);
      World world = Bukkit.getWorld(at.world());
      if (online == null || world == null) {
        return;
      }
      Location location = new Location(world, at.x(), at.y(), at.z());
      online.playSound(location, Sound.BLOCK_FIRE_EXTINGUISH, SoundCategory.MASTER, 0.15f, 1.8f);
      online.spawnParticle(Particle.CLOUD, location, 3, 0.1, 0.1, 0.1, 0.01);
    }

    /** 菜单上的试听：在玩家身边响。 */
    void preview(Player player, KnockSound sound) {
      play(player, player.getLocation(), sound);
    }

    private void play(Player player, Location location, KnockSound sound) {
      List<InspectorConfig.SoundLayer> layers = config.knockSounds().get(sound);
      if (layers == null) {
        return;
      }
      float jitter = 1.0f + (float) random.nextDouble(-PITCH_JITTER, PITCH_JITTER);
      for (InspectorConfig.SoundLayer layer : layers) {
        float pitch = layer.pitch() * jitter;
        if (layer.delayTicks() <= 0) {
          player.playSound(location, layer.sound(), SoundCategory.MASTER, layer.volume(), pitch);
        } else {
          Bukkit.getScheduler()
              .runTaskLater(
                  plugin,
                  () -> {
                    if (player.isOnline()) {
                      player.playSound(
                          location, layer.sound(), SoundCategory.MASTER, layer.volume(), pitch);
                    }
                  },
                  layer.delayTicks());
        }
      }
    }
  }
}
