package org.fetarute.fetaruteTCAddon.display;

import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import java.util.Objects;
import java.util.Optional;
import org.bukkit.Bukkit;
import org.bukkit.event.HandlerList;
import org.bukkit.scheduler.BukkitTask;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.eta.EtaService;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.LayoverRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RouteProgressRegistry;
import org.fetarute.fetaruteTCAddon.display.hud.HudLanguageRotation;
import org.fetarute.fetaruteTCAddon.display.hud.TrainHudContext;
import org.fetarute.fetaruteTCAddon.display.hud.TrainHudContextResolver;
import org.fetarute.fetaruteTCAddon.display.hud.actionbar.ActionBarTrainHudManager;
import org.fetarute.fetaruteTCAddon.display.hud.bossbar.BossBarTrainHudManager;
import org.fetarute.fetaruteTCAddon.display.hud.scoreboard.ScoreboardTrainHudManager;
import org.fetarute.fetaruteTCAddon.display.hud.trip.TripDialogService;
import org.fetarute.fetaruteTCAddon.display.template.HudDefaultTemplateService;
import org.fetarute.fetaruteTCAddon.display.template.HudTemplateService;

/**
 * 展示层实现：车上 BossBar、ActionBar、车内显示屏与后续站点对话框。
 *
 * <p>三块 HUD 根据配置分别启动定时任务，互不影响，可独立启停；后续站点对话框由乘客按需打开，总是可用。
 */
public final class SimpleDisplayService implements DisplayService {

  private final FetaruteTCAddon plugin;
  private final ConfigManager configManager;
  private final BossBarTrainHudManager bossBarHud;
  private final ActionBarTrainHudManager actionBarHud;
  private final ScoreboardTrainHudManager scoreboardHud;
  private final TripDialogService tripDialog;
  private final PassengerHudListener passengerHud;
  private final TrainHudContextResolver resolver;

  private BukkitTask bossBarTask;
  private BukkitTask actionBarTask;
  private BukkitTask scoreboardTask;

  public SimpleDisplayService(
      FetaruteTCAddon plugin,
      ConfigManager configManager,
      EtaService etaService,
      RouteDefinitionCache routeDefinitions,
      RouteProgressRegistry routeProgressRegistry,
      LayoverRegistry layoverRegistry,
      HudTemplateService templateService) {
    this.plugin = Objects.requireNonNull(plugin, "plugin");
    this.configManager = Objects.requireNonNull(configManager, "configManager");
    HudDefaultTemplateService defaultTemplateService = plugin.getHudDefaultTemplateService();
    // 三块 HUD 与后续站点对话框共用一个解析器：同一 tick 内同一列车的上下文、占位符与前方各站只算一次。
    this.resolver =
        new TrainHudContextResolver(
            plugin,
            plugin.getLocaleManager(),
            etaService,
            routeDefinitions,
            routeProgressRegistry,
            layoverRegistry,
            templateService,
            plugin::debug,
            Bukkit::getCurrentTick);
    // 信号员令越过的站不当下一站：调度服务可能晚于显示服务就绪，每次现取
    this.resolver.setSkippedStops(
        (train, route, index) ->
            plugin
                .getRuntimeDispatchService()
                .map(dispatch -> dispatch.stationStops().stopSkips().skipped(train, route, index))
                .orElse(false));
    this.bossBarHud =
        new BossBarTrainHudManager(
            plugin.getLocaleManager(),
            configManager,
            resolver,
            templateService,
            defaultTemplateService,
            plugin::debug);
    this.actionBarHud =
        new ActionBarTrainHudManager(
            plugin,
            plugin.getLocaleManager(),
            configManager,
            resolver,
            templateService,
            defaultTemplateService,
            plugin::debug);
    this.scoreboardHud =
        new ScoreboardTrainHudManager(
            plugin,
            configManager,
            resolver,
            templateService,
            defaultTemplateService,
            plugin::debug);
    this.passengerHud =
        new PassengerHudListener(
            plugin,
            player -> resolver.resolveGroup(player).isPresent(),
            player -> {
              bossBarHud.clear(player);
              actionBarHud.clear(player);
              scoreboardHud.clear(player);
            });
    this.tripDialog = new TripDialogService(plugin, plugin.getLocaleManager(), resolver);
  }

  @Override
  /** 根据配置启动 HUD 定时刷新。 */
  public void start() {
    if (bossBarTask != null || actionBarTask != null || scoreboardTask != null) {
      return;
    }
    tripDialog.register();

    ConfigManager.ConfigView view = configManager.current();
    if (view == null || view.runtimeSettings() == null) {
      return;
    }
    // 三块 HUD 共用一个中英文切换周期（见 HudLanguageRotation），不取各模板自己的轮播周期。
    HudLanguageRotation.setLanguagePeriodTicks(
        plugin
            .getConfig()
            .getLong(
                "runtime.hud.language-rotate-ticks",
                HudLanguageRotation.DEFAULT_LANGUAGE_PERIOD_TICKS));

    if (view.runtimeSettings().hudBossBarEnabled()) {
      int interval = view.runtimeSettings().hudBossBarTickIntervalTicks();
      bossBarTask =
          plugin
              .getServer()
              .getScheduler()
              .runTaskTimer(plugin, bossBarHud::tick, (long) interval, (long) interval);
    }

    if (view.runtimeSettings().hudActionBarEnabled()) {
      int interval = view.runtimeSettings().hudActionBarTickIntervalTicks();
      actionBarTask =
          plugin
              .getServer()
              .getScheduler()
              .runTaskTimer(plugin, actionBarHud::tick, (long) interval, (long) interval);
    }

    if (view.runtimeSettings().hudPlayerDisplayEnabled()) {
      int interval = view.runtimeSettings().hudPlayerDisplayTickIntervalTicks();
      scoreboardTask =
          plugin
              .getServer()
              .getScheduler()
              .runTaskTimer(plugin, scoreboardHud::tick, (long) interval, (long) interval);
    }
    if (bossBarTask != null || actionBarTask != null || scoreboardTask != null) {
      Bukkit.getPluginManager().registerEvents(passengerHud, plugin);
    }
  }

  @Override
  /** 停止 HUD 并清理展示。 */
  public void stop() {
    if (bossBarTask != null) {
      bossBarTask.cancel();
      bossBarTask = null;
    }
    if (actionBarTask != null) {
      actionBarTask.cancel();
      actionBarTask = null;
    }
    if (scoreboardTask != null) {
      scoreboardTask.cancel();
      scoreboardTask = null;
    }
    HandlerList.unregisterAll(passengerHud);
    bossBarHud.shutdown();
    actionBarHud.shutdown();
    scoreboardHud.shutdown();
    tripDialog.unregister();
  }

  @Override
  public Optional<TrainHudContext> hudContext(MinecartGroup group) {
    return resolver.resolveContext(group);
  }

  @Override
  public Optional<TripDialogService> tripDialog() {
    return Optional.of(tripDialog);
  }
}
