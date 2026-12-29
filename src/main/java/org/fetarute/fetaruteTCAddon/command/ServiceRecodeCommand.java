package org.fetarute.fetaruteTCAddon.command;

import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.company.api.CompanyQueryService;
import org.fetarute.fetaruteTCAddon.company.api.OperatorDispatchRename;
import org.fetarute.fetaruteTCAddon.company.api.ServiceRecode;
import org.fetarute.fetaruteTCAddon.company.api.ServiceRecode.Plan;
import org.fetarute.fetaruteTCAddon.company.model.Company;
import org.fetarute.fetaruteTCAddon.company.model.Line;
import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.company.model.Route;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;

/** 线路和交路共用的改码流程。只读扫描移到后台，玩家、权限、运行态和缓存均在主线程复核。 */
final class ServiceRecodeCommand {
  private static final String KEY = "command.service-recode.";
  private final FetaruteTCAddon plugin;

  private record Preview(UUID request, StorageProvider provider, Plan plan) {}

  private final Map<UUID, Preview> previews = new HashMap<>();
  private final Map<UUID, UUID> requests = new HashMap<>();

  ServiceRecodeCommand(FetaruteTCAddon plugin) {
    this.plugin = plugin;
  }

  /** 详情页只预填预览命令。逐段引用名称，兼容包含冒号的旧代码。 */
  void offer(
      CommandSender sender,
      StorageProvider provider,
      Company company,
      Operator operator,
      Line line,
      Optional<Route> route) {
    if (!(sender instanceof Player player)
        || !CompanyAccessChecker.canRenameOperator(player, provider, company.id())) {
      return;
    }
    String prefix =
        CommandUx.quotedCommand(
            route.isPresent() ? "/fta route recode" : "/fta line recode",
            company.code(),
            operator.code(),
            line.code());
    String text =
        prefix + route.map(r -> " " + CommandUx.quoteCommandArgument(r.code())).orElse("") + " ";
    player.sendMessage(
        plugin
            .getLocaleManager()
            .component(KEY + "action")
            .clickEvent(ClickEvent.suggestCommand(text)));
  }

  /** 确认时以同一玩家最后一次预览的主键和目标代码为准，异步返回的旧预览不可覆盖新请求。 */
  void run(
      Player player,
      StorageProvider db,
      String companyArg,
      String opArg,
      String lineArg,
      Optional<String> routeArg,
      String code,
      boolean confirm) {
    var id = player.getUniqueId();
    var saved = Optional.ofNullable(previews.remove(id));
    requests.remove(id);
    if (CommandStorageProviders.providerIfReady(plugin)
        .filter(current -> current == db)
        .isEmpty()) {
      tell(player, "expired");
      return;
    }
    if (!ServiceRecode.valid(code)) {
      tell(player, "invalid");
      return;
    }
    var query = new CompanyQueryService(db);
    var company = query.findCompany(companyArg);
    if (company.isEmpty()) {
      tell(player, "missing");
      return;
    }
    if (!CompanyAccessChecker.canRenameOperator(player, db, company.get().id())) {
      tell(player, "denied");
      return;
    }
    var line =
        query
            .findOperator(company.get().id(), opArg)
            .flatMap(op -> query.findLine(op.id(), lineArg));
    var route =
        routeArg
            .flatMap(arg -> line.flatMap(l -> query.findRoute(l.id(), arg)))
            .filter(r -> r.bookSource().isEmpty());
    if (line.isEmpty() || routeArg.isPresent() != route.isPresent()) {
      tell(player, "missing");
      return;
    }
    var service =
        new ServiceRecode(db, Optional.ofNullable(plugin.getDataFolder()).map(File::toPath));
    if (confirm) {
      var plan =
          saved
              .filter(v -> v.provider() == db)
              .map(Preview::plan)
              .filter(
                  p ->
                      p.target().code().equals(code)
                          && p.target().line().equals(line.get())
                          && p.target().route().equals(route));
      if (plan.isEmpty()) {
        tell(player, "expired");
        return;
      }
      if (ready(player, plan.get())) {
        apply(player, db, service, plan.get());
      }
      return;
    }
    UUID request = UUID.randomUUID();
    requests.put(id, request);
    var scheduler = plugin.getServer().getScheduler();
    scheduler.runTaskAsynchronously(
        plugin,
        () -> {
          try {
            var plan = service.preview(line.get().id(), route.map(Route::id), code);
            scheduler.runTask(
                plugin,
                () -> {
                  if (!requests.remove(id, request) || !player.isOnline()) {
                    return;
                  }
                  if (CommandStorageProviders.providerIfReady(plugin)
                      .filter(current -> current == db)
                      .isEmpty()) {
                    tell(player, "expired");
                    return;
                  }
                  if (!CompanyAccessChecker.canRenameOperator(
                      player, db, plan.target().operator().companyId())) {
                    tell(player, "denied");
                    return;
                  }
                  show(player, request, db, plan);
                });
          } catch (RuntimeException ex) {
            scheduler.runTask(
                plugin,
                () -> {
                  if (requests.remove(id, request) && player.isOnline()) {
                    failed(player, ex);
                  }
                });
          }
        });
  }

  /** 超时回调只保留请求编号，后续预览不用等三分钟才能释放旧时刻表快照。 */
  private void show(Player player, UUID request, StorageProvider db, Plan plan) {
    var t = plan.target();
    var locale = plugin.getLocaleManager();
    player.sendMessage(
        locale.component(
            KEY + "preview",
            Map.of(
                "path",
                t.path(),
                "code",
                t.code(),
                "routes",
                "" + plan.affected().size(),
                "stops",
                "" + plan.stops().size(),
                "tables",
                "" + plan.tables().size(),
                "books",
                "" + plan.books().size(),
                "screens",
                "" + plan.screens().size(),
                "bulletins",
                "" + plan.bulletins().size(),
                "stamps",
                "" + plan.stamps().size(),
                "achievements",
                "" + plan.achievements().map(a -> a.count()).orElse(0))));
    if (plan.external()) {
      tell(player, "external");
    }
    if (!plan.conflicts().isEmpty()) {
      player.sendMessage(
          locale.component(
              KEY + "conflict",
              Map.of(
                  "detail",
                  String.join(", ", plan.conflicts().stream().sorted().limit(6).toList()))));
      return;
    }
    if (!ready(player, plan)) {
      return;
    }
    UUID id = player.getUniqueId();
    previews.put(id, new Preview(request, db, plan));
    plugin
        .getServer()
        .getScheduler()
        .runTaskLater(
            plugin,
            () ->
                previews.computeIfPresent(
                    id, (k, current) -> current.request().equals(request) ? null : current),
            3600L);
    String command =
        CommandUx.quotedCommand(
                t.isLine() ? "/fta line recode" : "/fta route recode",
                t.operator().companyId().toString(),
                t.operator().id().toString(),
                t.line().id().toString())
            + t.route().map(r -> " " + CommandUx.quoteCommandArgument(r.id().toString())).orElse("")
            + " "
            + t.code()
            + " --confirm";
    player.sendMessage(
        locale.component(KEY + "confirm").clickEvent(ClickEvent.suggestCommand(command)));
  }

  private boolean ready(Player player, Plan plan) {
    if (!plan.allowed(player.hasPermission("fetarute.admin"))) {
      tell(player, "denied");
      return false;
    }
    var op = plan.target().operator().code();
    var drive = plugin.getDriveSessionManager();
    if (plugin.getCallService().filter(c -> c.savingCalls()).isPresent()
        || plugin.getPassportService().filter(p -> p.savingRides()).isPresent()
        || drive != null && drive.savingShifts()
        || plugin.getStationMasterService().filter(s -> s.onDutyAt(op)).isPresent()
        || plugin.getSignallerService().stream()
            .flatMap(s -> s.status().stream())
            .anyMatch(box -> op.equalsIgnoreCase(box.operator()) && box.signallerId().isPresent())
        || OperatorRecodeCommand.activeServices(
            plugin, plan.affected(), new OperatorDispatchRename(plan))) {
      tell(player, "busy");
      return false;
    }
    return true;
  }

  private void apply(Player player, StorageProvider db, ServiceRecode service, Plan plan) {
    try {
      service.commit(plan, player.hasPermission("fetarute.admin"));
    } catch (RuntimeException ex) {
      failed(player, ex);
      return;
    }
    try {
      var rename = new OperatorDispatchRename(plan);
      plugin.getSpawnManager().ifPresent(manager -> manager.afterOperatorRename(rename));
      plugin.getCallService().ifPresent(calls -> calls.invalidate());
      plugin.reloadRouteDefinitions(db);
      plugin.refreshStationDirectory();
      plugin.refreshControlZones();
      plan.achievements()
          .ifPresent(
              change ->
                  plugin
                      .getPassportService()
                      .ifPresent(service1 -> service1.afterOperatorRename(change)));
      plugin
          .getPidsService()
          .ifPresent(
              pids -> pids.afterOperatorRename(plan.screens().values(), plan.bulletins().values()));
      plugin.getHudTemplateService().reload();
      if (plugin.getTimetableService().map(s -> s.reload(db) < 0).orElse(false)) {
        tell(player, "refresh");
        return;
      }
      player.sendMessage(
          plugin
              .getLocaleManager()
              .component(
                  KEY + "success",
                  Map.of("path", plan.target().path(), "code", plan.target().code())));
    } catch (RuntimeException ex) {
      plugin.getLogger().log(Level.SEVERE, "改码已提交，刷新缓存失败", ex);
      tell(player, "refresh");
    }
  }

  private void failed(Player player, RuntimeException ex) {
    plugin.getLogger().log(Level.WARNING, "线路或交路改码失败", ex);
    tell(player, ex instanceof NoSuchElementException ? "missing" : "failed");
  }

  private void tell(Player player, String key) {
    player.sendMessage(plugin.getLocaleManager().component(KEY + key));
  }
}
