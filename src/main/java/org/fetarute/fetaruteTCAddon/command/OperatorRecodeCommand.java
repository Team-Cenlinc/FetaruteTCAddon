package org.fetarute.fetaruteTCAddon.command;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.stream.Collectors;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Sign;
import org.bukkit.entity.Player;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.company.api.CompanyQueryService;
import org.fetarute.fetaruteTCAddon.company.api.InspectorRename;
import org.fetarute.fetaruteTCAddon.company.api.OperatorDispatchRename;
import org.fetarute.fetaruteTCAddon.company.api.OperatorRenameService;
import org.fetarute.fetaruteTCAddon.company.api.OperatorRenameService.Plan;
import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.company.repository.OperatorRepository.DuplicateCodeException;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.model.TripSource;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.NodeSignRename;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.TrainCartsPathNodes;
import org.fetarute.fetaruteTCAddon.integration.tcc.TccNodeSignEditor;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;

/** 改码须由同一玩家确认同一份清单。后台只读预览，世界与 TrainCarts 操作全部在主线程执行。 */
final class OperatorRecodeCommand {
  /** 注册与确认按钮共用子命令名，保证点击预览后填入的命令可执行。 */
  static final String SUBCOMMAND = "recode";

  private static final String KEY = "command.operator." + SUBCOMMAND + ".";
  private final FetaruteTCAddon plugin;
  private final Map<UUID, Plan> previews = new HashMap<>();
  private boolean busy;

  OperatorRecodeCommand(FetaruteTCAddon plugin) {
    this.plugin = plugin;
  }

  void run(
      Player player,
      StorageProvider db,
      String companyArg,
      String operatorArg,
      String code,
      boolean confirm) {
    var locale = plugin.getLocaleManager();
    if (busy) {
      message(player, "busy");
      return;
    }
    var query = new CompanyQueryService(db);
    var company = query.findCompany(companyArg);
    if (company.isEmpty()) {
      player.sendMessage(
          locale.component("command.company.info.not-found", Map.of("company", companyArg)));
      return;
    }
    if (!CompanyAccessChecker.canRenameOperator(player, db, company.get().id())) {
      player.sendMessage(locale.component("error.no-permission"));
      return;
    }
    var match = query.findOperator(company.get().id(), operatorArg);
    if (match.isEmpty()) {
      player.sendMessage(
          locale.component("command.operator.not-found", Map.of("operator", operatorArg)));
      return;
    }
    if (!Operator.validCode(code)) {
      message(player, "invalid");
      return;
    }
    UUID id = match.get().id();
    Plan last = previews.remove(player.getUniqueId());
    if (confirm) {
      if (last == null || !last.operator().equals(match.get()) || !last.code().equals(code)) {
        message(player, "expired");
        return;
      }
      if (allowed(player, last)) {
        load(player, db, last);
      }
      return;
    }
    plugin
        .getServer()
        .getScheduler()
        .runTaskAsynchronously(
            plugin,
            () -> {
              try {
                Plan plan = service(db).preview(id, code);
                sync(
                    () -> {
                      if (!player.isOnline()
                          || !CompanyAccessChecker.canRenameOperator(
                              player, db, plan.operator().companyId())) {
                        return;
                      }
                      player.sendMessage(
                          locale.component(
                              KEY + "preview",
                              Map.of(
                                  "company",
                                  company.get().code(),
                                  "old",
                                  plan.operator().code(),
                                  "code",
                                  code,
                                  "nodes",
                                  String.valueOf(plan.nodes().size()),
                                  "stops",
                                  String.valueOf(plan.stops().size()),
                                  "stations",
                                  String.valueOf(plan.stations().size()),
                                  "lines",
                                  String.valueOf(plan.lines().size()),
                                  "routes",
                                  String.valueOf(
                                      java.util.stream.Stream.concat(
                                              plan.stops().keySet().stream().map(s -> s.routeId()),
                                              plan.accessRoutes().keySet().stream()
                                                  .map(r -> r.id()))
                                          .distinct()
                                          .count()))));
                      player.sendMessage(
                          locale.component(
                              KEY + "pids",
                              Map.of(
                                  "screens", String.valueOf(plan.screens().size()),
                                  "bulletins", String.valueOf(plan.bulletins().size()))));
                      player.sendMessage(
                          locale.component(
                              KEY + "operations",
                              Map.of(
                                  "tables",
                                  String.valueOf(plan.timetables().size()),
                                  "calls",
                                  String.valueOf(plan.calls().size()),
                                  "history",
                                  String.valueOf(plan.history().size()),
                                  "cautions",
                                  String.valueOf(plan.cautions().size()))));
                      var inspector = plan.inspector();
                      if (inspector.registrations() > 0 || inspector.tracks().isPresent()) {
                        player.sendMessage(
                            locale.component(
                                KEY + "inspector",
                                Map.of(
                                    "depots",
                                    String.valueOf(inspector.registrations()),
                                    "tracks",
                                    String.valueOf(
                                        inspector
                                            .tracks()
                                            .map(change -> change.count())
                                            .orElse(0)))));
                      }
                      plan.achievements()
                          .ifPresent(
                              change ->
                                  player.sendMessage(
                                      locale.component(
                                          KEY + "achievements",
                                          Map.of("count", String.valueOf(change.count())))));
                      if (!plan.nodes().isEmpty()
                          && (!plan.crossCompany() || player.hasPermission("fetarute.admin"))) {
                        detail(
                            player,
                            "sample",
                            plan.nodes().keySet().stream()
                                .map(n -> n.nodeId().value())
                                .collect(Collectors.toSet()));
                      }
                      if (!allowed(player, plan)) {
                        return;
                      }
                      previews.put(player.getUniqueId(), plan);
                      plugin
                          .getServer()
                          .getScheduler()
                          .runTaskLater(
                              plugin,
                              () ->
                                  previews.computeIfPresent(
                                      player.getUniqueId(),
                                      (key, current) -> current == plan ? null : current),
                              3600L);
                      String command =
                          "/fta operator "
                              + SUBCOMMAND
                              + " "
                              + company.get().id()
                              + " "
                              + id
                              + " "
                              + code
                              + " --confirm";
                      player.sendMessage(
                          locale
                              .component(KEY + "confirm")
                              .clickEvent(ClickEvent.suggestCommand(command)));
                    });
              } catch (OperatorRenameService.AmbiguousSourceException ex) {
                sync(() -> message(player, "ambiguous"));
              } catch (DuplicateCodeException ex) {
                sync(
                    () ->
                        player.sendMessage(
                            locale.component(
                                "command.operator.create.exists", Map.of("code", code))));
              } catch (RuntimeException ex) {
                sync(() -> failed(player, ex));
              }
            });
  }

  private OperatorRenameService service(StorageProvider db) {
    return new OperatorRenameService(
        db, java.util.Optional.ofNullable(plugin.getDataFolder()).map(java.io.File::toPath));
  }

  private boolean allowed(Player player, Plan plan) {
    boolean admin = player.hasPermission("fetarute.admin");
    if (plan.crossCompany()) {
      message(player, admin ? "external" : "admin");
      if (!admin) {
        return false;
      }
    }
    if (!plan.conflicts().isEmpty()) {
      detail(player, "conflict", plan.conflicts());
    }
    var drive = plugin.getDriveSessionManager();
    if (plugin.getCallService().filter(c -> c.savingCalls()).isPresent()
        || plugin.getPassportService().filter(p -> p.savingRides()).isPresent()
        || (drive != null && drive.savingShifts())) {
      message(player, "saving");
      return false;
    }
    var rename = new OperatorDispatchRename(plan);
    if (!plan.canApply(admin)) {
      return false;
    }
    String code = plan.operator().code();
    if (plugin.getInspectorService().filter(service -> service.onDutyAt(code)).isPresent()) {
      message(player, "inspector-busy");
      return false;
    }
    if (plugin.getStationMasterService().filter(service -> service.onDutyAt(code)).isPresent()
        || plugin.getSignallerService().stream()
            .flatMap(service -> service.status().stream())
            .anyMatch(
                box -> code.equalsIgnoreCase(box.operator()) && box.signallerId().isPresent())) {
      message(player, "crew");
      return false;
    }
    boolean active =
        plugin
                .getSectionDiagnostics()
                .filter(section -> section.usesNodes(id -> !id.equals(rename.node(id))))
                .isPresent()
            || activeServices(plugin, plan.routes(), rename);
    if (active) {
      message(player, "active");
    }
    return !active;
  }

  /** 改码共用同一套在途、排队和已领票检查，防止已下发的旧代码在提交后重新写回。 */
  static boolean activeServices(
      FetaruteTCAddon plugin, Set<UUID> routes, OperatorDispatchRename rename) {
    return plugin.getRouteProgressRegistry().stream()
            .flatMap(r -> r.snapshot().values().stream())
            .anyMatch(
                e ->
                    e.routeUuid() != null
                        ? routes.contains(e.routeUuid())
                        : plugin
                            .getRouteDefinitionCache()
                            .flatMap(cache -> cache.findUuid(e.routeId()))
                            .filter(routes::contains)
                            .isPresent())
        || plugin.getSpawnManager().stream()
            .flatMap(m -> m.snapshotQueue().stream())
            .anyMatch(t -> t.source() != TripSource.ON_DEMAND && rename.affected(t))
        || plugin.getSpawnTicketAssigner().stream()
            .flatMap(a -> a.dispatchingTickets().stream())
            .anyMatch(rename::affected);
  }

  private record Area(World world, int x, int z) {}

  /** 仅确认后为登记过的牌子分批加载区块。只释放这次实际取得的票，不撤掉其他作业的票。 */
  private void load(Player player, StorageProvider db, Plan plan) {
    Set<Area> areas = new HashSet<>();
    for (var row : plan.nodes().keySet()) {
      World world = plugin.getServer().getWorld(row.worldId());
      if (world == null) {
        failed(player, NodeSignRename.invalid(row));
        return;
      }
      areas.add(new Area(world, row.x() >> 4, row.z() >> 4));
    }
    busy = true;
    message(player, "loading");
    Set<Area> held = new HashSet<>();
    var queue = new ArrayDeque<>(areas);
    class Batch implements Runnable {
      private final List<Area> pending = new ArrayList<>();

      public void run() {
        try {
          if (!player.isOnline()
              || CommandStorageProviders.providerIfReady(plugin).orElse(null) != db
              || !CompanyAccessChecker.canRenameOperator(player, db, plan.operator().companyId())) {
            message(player, "expired");
            finish();
            return;
          }
          pending.forEach(this::hold);
          pending.clear();
          List<CompletableFuture<?>> loads = new ArrayList<>();
          while (!queue.isEmpty() && loads.size() < 8) {
            Area area = queue.remove();
            if (area.world().isChunkLoaded(area.x(), area.z())) {
              hold(area);
            } else {
              pending.add(area);
              loads.add(area.world().getChunkAtAsync(area.x(), area.z(), false));
            }
          }
          if (!loads.isEmpty()) {
            CompletableFuture.allOf(loads.toArray(CompletableFuture[]::new))
                .whenComplete(
                    (v, error) ->
                        sync(
                            () -> {
                              if (error != null) {
                                finish();
                                failed(player, error);
                              } else {
                                run();
                              }
                            }));
            return;
          }
          if (allowed(player, plan)) {
            apply(player, db, plan, areas);
          }
          finish();
        } catch (RuntimeException ex) {
          finish();
          failed(player, ex);
        }
      }

      private void hold(Area area) {
        if (!area.world().isChunkLoaded(area.x(), area.z())) {
          throw new IllegalStateException(area.toString());
        }
        if (area.world().addPluginChunkTicket(area.x(), area.z(), plugin)) {
          held.add(area);
        }
      }

      private void finish() {
        busy = false;
        held.forEach(a -> a.world().removePluginChunkTicket(a.x(), a.z(), plugin));
        held.clear();
      }
    }
    new Batch().run();
  }

  /** 先核对所有实体与虚拟牌，再按逆序保留补偿操作，连 SQL 提交失败也走同一条恢复路径。 */
  private void apply(Player player, StorageProvider db, Plan plan, Set<Area> areas) {
    Set<World> worlds = new HashSet<>();
    areas.forEach(a -> worlds.add(a.world()));
    Map<RailNodeRecord, NodeSignRename> edits = new HashMap<>();
    var tcc = plugin.getServer().getPluginManager().getPlugin("TCCoasters");
    if (tcc != null && tcc.isEnabled()) {
      for (World world : worlds) {
        edits.putAll(TccNodeSignEditor.prepareRename(tcc, world, player, plan.nodes()));
      }
    }
    var registry = plugin.getSignNodeRegistry();
    Set<String> registered =
        registry.snapshotInfos().values().stream()
            .map(info -> info.definition().nodeId().value().toLowerCase(java.util.Locale.ROOT))
            .collect(Collectors.toSet());
    Map<RailNodeRecord, Block> blocks = new HashMap<>();
    plan.nodes()
        .forEach(
            (old, next) -> {
              World world = plugin.getServer().getWorld(old.worldId());
              if (world == null || !world.isChunkLoaded(old.x() >> 4, old.z() >> 4)) {
                throw NodeSignRename.invalid(old);
              }
              Block block = world.getBlockAt(old.x(), old.y(), old.z());
              blocks.put(old, block);
              if (registry.get(block).filter(d -> !d.nodeId().equals(old.nodeId())).isPresent()
                  || registered.contains(
                      next.nodeId().value().toLowerCase(java.util.Locale.ROOT))) {
                throw NodeSignRename.invalid(old);
              }
              if (block.getState() instanceof Sign sign) {
                if (edits.containsKey(old)) {
                  throw NodeSignRename.invalid(old);
                }
                edits.put(old, NodeSignRename.real(player, sign, old, next));
              }
              if (!edits.containsKey(old)) {
                throw NodeSignRename.invalid(old);
              }
            });
    var undo = new ArrayDeque<Runnable>();
    try {
      service(db)
          .commit(
              plan,
              player.hasPermission("fetarute.admin"),
              () -> {
                plan.achievements()
                    .ifPresent(
                        change -> {
                          change.write(false);
                          undo.push(() -> change.write(true));
                        });
                plan.inspector()
                    .tracks()
                    .ifPresent(
                        change -> {
                          change.write(false);
                          undo.push(() -> change.write(true));
                        });
                edits.forEach(
                    (row, edit) -> {
                      Block block = blocks.get(row);
                      undo.push(() -> registry.duringRename(block, edit.restore()));
                      registry.duringRename(block, edit.write());
                    });
              });
    } catch (RuntimeException ex) {
      boolean restored = true;
      while (!undo.isEmpty()) {
        try {
          undo.pop().run();
        } catch (RuntimeException restore) {
          restored = false;
          ex.addSuppressed(restore);
        }
      }
      if (!restored) {
        message(player, "restore");
      }
      throw ex;
    }
    try {
      var inspector = plan.inspector();
      inspector
          .tracks()
          .ifPresent(
              change -> plugin.getConfig().set(InspectorRename.RETURN_TRACKS, change.values()));
      plugin.getInspectorService().ifPresent(service -> service.afterOperatorRename(inspector));
      plan.nodes()
          .forEach(
              (old, n) ->
                  registry.put(
                      blocks.get(old),
                      new SignNodeDefinition(
                          n.nodeId(),
                          n.nodeType(),
                          n.trainCartsDestination(),
                          n.waypointMetadata(),
                          n.doorDirection())));
      plan.overrides()
          .forEach(
              (old, next) -> {
                plugin.getRailGraphService().deleteEdgeOverride(old.worldId(), old.edgeId());
                plugin.getRailGraphService().putEdgeOverride(next);
              });
      plan.cautions()
          .keySet()
          .forEach(
              row ->
                  plugin
                      .getRailGraphService()
                      .deleteComponentCaution(row.worldId(), row.componentKey()));
      plan.cautions()
          .values()
          .forEach(row -> plugin.getRailGraphService().putComponentCaution(row));
      var rename = new OperatorDispatchRename(plan);
      plugin.getSpawnManager().ifPresent(manager -> manager.afterOperatorRename(rename));
      plugin.getCallService().ifPresent(calls -> calls.afterOperatorRename(rename, plan.calls()));
      plugin.reloadRouteDefinitions(db);
      plugin.refreshStationDirectory();
      plugin.refreshControlZones();
      plan.achievements()
          .ifPresent(
              change ->
                  plugin
                      .getPassportService()
                      .ifPresent(passports -> passports.afterOperatorRename(change)));

      plugin
          .getPidsService()
          .ifPresent(
              pids -> pids.afterOperatorRename(plan.screens().values(), plan.bulletins().values()));
      plugin.getHudTemplateService().reload();
      plugin.getRailNodeSync().ifPresent(s -> worlds.forEach(w -> s.afterRename(w, plan.nodes())));
      blocks.forEach(
          (old, block) ->
              TrainCartsPathNodes.railOf(block)
                  .ifPresent(
                      rail -> TrainCartsPathNodes.afterRename(rail, old.trainCartsDestination())));
      if (!plan.timetables().isEmpty()
          && plugin.getTimetableService().map(t -> t.reload(db) < 0).orElse(false)) {
        message(player, "refresh");
        return;
      }
      player.sendMessage(
          plugin
              .getLocaleManager()
              .component(
                  KEY + "success", Map.of("old", plan.operator().code(), "code", plan.code())));
      if (!worlds.isEmpty()) {
        message(player, "refresh-then-build");
      }
    } catch (RuntimeException ex) {
      plugin.getLogger().log(Level.SEVERE, "改码已提交，刷新缓存失败", ex);
      message(player, "refresh");
    }
  }

  private void sync(Runnable task) {
    plugin.getServer().getScheduler().runTask(plugin, task);
  }

  private void message(Player player, String key) {
    player.sendMessage(plugin.getLocaleManager().component(KEY + key));
  }

  private void detail(Player player, String key, Set<String> entries) {
    var sorted = entries.stream().sorted().toList();
    int limit = key.equals("sample") ? Math.min(8, sorted.size()) : sorted.size();
    for (int start = 0; start < limit; start += 8) {
      player.sendMessage(
          plugin
              .getLocaleManager()
              .component(
                  KEY + key,
                  Map.of(
                      "count",
                      String.valueOf(sorted.size()),
                      "detail",
                      String.join(", ", sorted.subList(start, Math.min(start + 8, limit))))));
    }
  }

  private void failed(Player player, Throwable error) {
    plugin.getLogger().log(Level.WARNING, "运营商改码中止", error);
    Throwable cause = error;
    while (cause.getCause() != null && cause.getCause() != cause) {
      cause = cause.getCause();
    }
    player.sendMessage(
        plugin
            .getLocaleManager()
            .component(
                KEY + "failed",
                Map.of(
                    "detail",
                    cause instanceof IllegalStateException
                        ? String.valueOf(cause.getMessage())
                        : cause.getClass().getSimpleName())));
  }
}
