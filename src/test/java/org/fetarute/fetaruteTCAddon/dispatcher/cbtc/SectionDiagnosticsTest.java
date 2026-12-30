package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.config.ConfigManager;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.TrackSourceStamp;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.control.EdgeOverrideRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeOverrideRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteDefinitionCache;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchService;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.fetarute.fetaruteTCAddon.utils.LoggerManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

/** 选点本身不调度任务，后台预览完成前换图也必须撤销会话并解除监听。 */
class SectionDiagnosticsTest {
  /** 无需启动参数。仅管理员可暂停和恢复，重复恢复不得创建第二个任务，缺少运行条件时不扫描。 */
  @Test
  void automaticDiscoveryFollowsRuntimeSettingsAndAdminPause(@TempDir Path directory) {
    var plugin = mock(FetaruteTCAddon.class);
    var config = mock(ConfigManager.class);
    var server = mock(Server.class);
    var console = mock(ConsoleCommandSender.class);
    var viewer = mock(Player.class);
    var scheduler = mock(BukkitScheduler.class);
    var initial = mock(BukkitTask.class);
    var resumed = mock(BukkitTask.class);
    var runtime = mock(RuntimeDispatchService.class);
    var manager = mock(SimpleOccupancyManager.class);
    when(plugin.getServer()).thenReturn(server);
    when(plugin.getDataFolder()).thenReturn(directory.toFile());
    when(plugin.getOccupancyManager()).thenReturn(manager);
    when(plugin.getRuntimeDispatchService()).thenReturn(Optional.of(runtime));
    when(runtime.captureReadyStartupRecoveryEpoch()).thenReturn(java.util.OptionalLong.empty());
    when(plugin.getLocaleManager()).thenReturn(mock(LocaleManager.class));
    when(plugin.getLoggerManager()).thenReturn(mock(LoggerManager.class));
    when(plugin.getConfigManager()).thenReturn(config);
    var defaults = ConfigManager.parse(new YamlConfiguration(), Logger.getAnonymousLogger());
    when(config.current()).thenReturn(defaults);
    when(server.getConsoleSender()).thenReturn(console);
    when(console.hasPermission("fetarute.admin")).thenReturn(true);
    when(console.hasPermission("fetarute.graph.query")).thenReturn(true);
    when(viewer.hasPermission("fetarute.graph.query")).thenReturn(true);
    when(server.getScheduler()).thenReturn(scheduler);
    when(scheduler.runTaskTimer(eq(plugin), any(Runnable.class), eq(40L), eq(20L)))
        .thenReturn(initial, resumed);
    var diagnostics = new SectionDiagnostics(plugin);
    diagnostics.restore(runtime);
    var scan = ArgumentCaptor.forClass(Runnable.class);
    verify(scheduler).runTaskTimer(eq(plugin), scan.capture(), eq(40L), eq(20L));
    diagnostics.execute(viewer, "clear");
    verify(initial, never()).cancel();
    scan.getValue().run();
    verify(plugin).getRuntimeDispatchService();
    diagnostics.share(console);
    verify(plugin.getLocaleManager())
        .component("command.graph.block-section.share-unavailable", Map.of());
    diagnostics.execute(console, "info");
    verify(console).sendMessage("CBTC_AUTO_READY mode=FIXED scans=1 surveys=0");

    for (String key : java.util.List.of("movement-authority-enabled", "speed-curve-enabled")) {
      var yaml = new YamlConfiguration();
      yaml.set("runtime." + key, false);
      when(config.current()).thenReturn(ConfigManager.parse(yaml, Logger.getAnonymousLogger()));
      scan.getValue().run();
    }
    verify(plugin).getRuntimeDispatchService();
    when(config.current()).thenReturn(defaults);
    diagnostics.execute(console, "clear");
    verify(initial).cancel();
    scan.getValue().run();
    verify(plugin).getRuntimeDispatchService();
    diagnostics.execute(viewer, "auto");
    verify(scheduler).runTaskTimer(eq(plugin), any(Runnable.class), eq(40L), eq(20L));
    diagnostics.execute(console, "auto");
    diagnostics.execute(console, "auto");
    verify(scheduler, times(2)).runTaskTimer(eq(plugin), any(Runnable.class), eq(40L), eq(20L));
    diagnostics.shutdown();
    verify(resumed).cancel();
    // 恢复门关闭时应在访问 TC 的全服编组前返回。
    verify(runtime).captureReadyStartupRecoveryEpoch();
    verifyNoInteractions(manager);
  }

  @Test
  void blockChangesAndTtlExpiryAreVisibleBetweenSamplingTicks() {
    var now = Instant.EPOCH;
    var edge = EdgeId.undirected(NodeId.of("AA"), NodeId.of("BB"));
    var temporary =
        Map.of(
            edge,
            new RailEdgeOverrideRecord(
                UUID.randomUUID(),
                edge,
                OptionalDouble.empty(),
                OptionalDouble.empty(),
                Optional.empty(),
                false,
                Optional.of(now.plusMillis(40)),
                now));
    var budget = new TrainObservations.Budget(0, () -> 0);
    var blocked =
        new SectionBlocks(new EdgeOverrideRailGraph(SimpleRailGraph.empty(), temporary, now));
    blocked.validate(temporary, now, budget);
    blocked.validate(temporary, now.plusMillis(39), budget);
    assertTrue(blocked.current(now.plusMillis(39)));
    assertFalse(blocked.current(now.plusMillis(40)));
    assertFalse(blocked.current(now.minusMillis(1)));
    var remote =
        new SectionBlocks(
            new EdgeOverrideRailGraph(SimpleRailGraph.empty(), temporary, now), ignored -> false);
    remote.validate(temporary, now, budget);
    remote.validate(temporary, now.plusMillis(40), budget);
    assertTrue(remote.current(now.plusMillis(41)));
    assertThrows(
        IllegalStateException.class, () -> blocked.validate(temporary, now.plusMillis(40), budget));
    var open = new SectionBlocks(new EdgeOverrideRailGraph(SimpleRailGraph.empty(), Map.of(), now));
    open.validate(Map.of(), now, budget);
    assertThrows(
        IllegalStateException.class, () -> open.validate(temporary, now.plusMillis(1), budget));
  }

  @Test
  void sameWorldAndNodeNamesOnAnotherServerCannotReuseSelection() {
    var plugin = mock(FetaruteTCAddon.class);
    var player = mock(Player.class);
    var world = mock(World.class);
    when(player.getWorld()).thenReturn(world);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    when(plugin.getLocaleManager()).thenReturn(mock(LocaleManager.class));
    try (var servers =
        org.mockito.Mockito.mockStatic(
            org.fetarute.fetaruteTCAddon.interlink.ServerIdentity.class)) {
      servers
          .when(org.fetarute.fetaruteTCAddon.interlink.ServerIdentity::id)
          .thenReturn(Optional.of("a"), Optional.of("b"));
      var diagnostics = new SectionDiagnostics(plugin);
      diagnostics.select(player, NodeId.of("AA"), NodeId.of("BB"));
      diagnostics.execute(player, "preview");
      verify(plugin, never()).getRailGraphService();
      verify(plugin, never()).getRuntimeDispatchService();
    }
  }

  /** 控制台可无人值守试用，但不能借代理发送者身份接手，换世界实例立即终止。 */
  @Test
  void consolePilotRechecksWorldAndCannotBeHijacked() {
    var plugin = mock(FetaruteTCAddon.class);
    var server = mock(Server.class);
    var console = mock(ConsoleCommandSender.class);
    var sender = mock(CommandSender.class);
    var world = mock(World.class);
    var id = UUID.randomUUID();
    var scheduler = mock(BukkitScheduler.class);
    var task = mock(BukkitTask.class);
    var routes = mock(RouteDefinitionCache.class);
    var graphs = mock(RailGraphService.class);
    when(plugin.getServer()).thenReturn(server);
    when(plugin.getLocaleManager()).thenReturn(mock(LocaleManager.class));
    when(plugin.getLoggerManager()).thenReturn(mock(LoggerManager.class));
    when(plugin.getRouteDefinitionCache()).thenReturn(Optional.of(routes));
    when(plugin.getRailGraphService()).thenReturn(graphs);
    when(server.getConsoleSender()).thenReturn(console);
    when(server.getWorld("Towny")).thenReturn(world);
    when(server.getScheduler()).thenReturn(scheduler);
    when(world.getUID()).thenReturn(id);
    when(graphs.captureTrackSource(id)).thenReturn(new TrackSourceStamp(id, 1));
    when(graphs.getSnapshot(world))
        .thenReturn(
            Optional.of(
                new RailGraphService.RailGraphSnapshot(SimpleRailGraph.empty(), Instant.EPOCH)));
    when(scheduler.runTaskTimer(eq(plugin), any(Runnable.class), eq(1L), eq(1L))).thenReturn(task);
    var diagnostics = new SectionDiagnostics(plugin);
    var a = NodeId.of("A");
    var b = NodeId.of("B");
    diagnostics.pilot(console, "Towny", a, b);
    diagnostics.pilot(sender, "Towny", a, b);
    verifyNoInteractions(graphs, scheduler);
    when(console.hasPermission("fetarute.admin")).thenReturn(true);
    when(console.hasPermission("fetarute.graph.query")).thenReturn(true);
    diagnostics.pilot(console, "Towny", a, b);
    diagnostics.pilot(console, "Towny", a, b);
    diagnostics.execute(sender, "clear");
    diagnostics.leave(UUID.randomUUID());
    verify(task, never()).cancel();
    var tick = ArgumentCaptor.forClass(Runnable.class);
    verify(scheduler).runTaskTimer(eq(plugin), tick.capture(), eq(1L), eq(1L));
    when(server.getWorld(id)).thenReturn(mock(World.class));
    tick.getValue().run();
    verify(task).cancel();
    verify(plugin, never()).getRuntimeDispatchService();
    verify(plugin, never()).getOccupancyManager();
  }

  @Test
  void staleGraphDiscardsPendingSurveyWithoutDispatch() {
    var plugin = mock(FetaruteTCAddon.class);
    var graphs = mock(RailGraphService.class);
    var routes = mock(RouteDefinitionCache.class);
    var world = mock(World.class);
    var player = mock(Player.class);
    var server = mock(Server.class);
    var scheduler = mock(BukkitScheduler.class);
    var task = mock(BukkitTask.class);
    var id = UUID.randomUUID();
    var worldId = UUID.randomUUID();
    when(plugin.getRailGraphService()).thenReturn(graphs);
    when(plugin.getRouteDefinitionCache()).thenReturn(Optional.of(routes));
    when(plugin.getLocaleManager()).thenReturn(mock(LocaleManager.class));
    when(plugin.getLoggerManager()).thenReturn(mock(LoggerManager.class));
    when(player.getUniqueId()).thenReturn(id);
    when(player.getWorld()).thenReturn(world);
    when(player.hasPermission("fetarute.graph.query")).thenReturn(true);
    when(world.getUID()).thenReturn(worldId);
    when(graphs.captureTrackSource(worldId)).thenReturn(new TrackSourceStamp(worldId, 1));
    when(graphs.getSnapshot(world))
        .thenReturn(
            Optional.of(
                new RailGraphService.RailGraphSnapshot(SimpleRailGraph.empty(), Instant.EPOCH)));
    when(plugin.getServer()).thenReturn(server);
    when(server.getPlayer(id)).thenReturn(player);
    when(server.getScheduler()).thenReturn(scheduler);
    when(scheduler.runTaskTimer(eq(plugin), any(Runnable.class), eq(1L), eq(1L))).thenReturn(task);
    var diagnostics = new SectionDiagnostics(plugin);
    diagnostics.select(player, NodeId.of("A"), NodeId.of("B"));
    verifyNoInteractions(scheduler, graphs, routes);
    diagnostics.execute(player, "preview");
    var tick = ArgumentCaptor.forClass(Runnable.class);
    verify(scheduler).runTaskTimer(eq(plugin), tick.capture(), eq(1L), eq(1L));
    // 即使平台调度器取消失败，后续注销也不能中断，旧回调不能重新启动观察。
    org.mockito.Mockito.doThrow(new IllegalStateException("cancel")).when(task).cancel();
    when(graphs.snapshotVersion()).thenReturn(1L);
    tick.getValue().run();
    tick.getValue().run();
    verify(task).cancel();
    verify(server).getPlayer(id);
    var changed = ArgumentCaptor.forClass(Runnable.class);
    verify(routes).addChangeListener(changed.capture());
    verify(routes).removeChangeListener(changed.getValue());
    verify(plugin, never()).getOccupancyManager();
    verify(plugin, never()).getRuntimeDispatchService();
    verify(plugin, never()).getRouteProgressRegistry();
  }
}
