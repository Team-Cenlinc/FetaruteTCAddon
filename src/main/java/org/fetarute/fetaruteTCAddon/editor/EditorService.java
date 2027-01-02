package org.fetarute.fetaruteTCAddon.editor;

import static org.fetarute.fetaruteTCAddon.editor.EditorJson.*;

import com.google.gson.JsonObject;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Supplier;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.command.CompanyAccessChecker;
import org.fetarute.fetaruteTCAddon.command.CompanyAccessChecker.Scope;
import org.fetarute.fetaruteTCAddon.company.api.PlayerIdentityService;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.repository.RouteRepository.CatalogEntry;
import org.fetarute.fetaruteTCAddon.interlink.ServerIdentity;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;

/** 管理在线玩家的一次性编辑授权。玩家、权限和会话表只在主线程访问。 每个会话在独立虚拟线程顺序收发密文，通过主线程回调重新确认登录实例和权限。 */
public final class EditorService implements Listener {
  public static final String PERMISSION = "fetarute.editor";
  private static final String ALL_GRAPH = "fetarute.editor.graph.all";
  private final FetaruteTCAddon plugin;
  private final Map<UUID, Session> active = new HashMap<>();

  private final BiPredicate<StorageProvider, List<RouteStop>> validStops;

  /** 与游戏书本命令共享交路定义校验，不在网页侧复制运行规则。 */
  public EditorService(
      FetaruteTCAddon plugin, BiPredicate<StorageProvider, List<RouteStop>> validStops) {
    this.validStops = validStops;
    this.plugin = plugin;
    plugin.getServer().getPluginManager().registerEvents(this, plugin);
    plugin.getServer().getScheduler().runTaskTimer(plugin, this::expire, 20, 20);
  }

  /** 只允许原游戏登录发起配对，重复打开会撤销之前的邀请。 */
  public void open(Player player) {
    if (!player.hasPermission(PERMISSION)) {
      return;
    }
    Optional<EditorSettings> settings;
    try {
      settings = EditorSettings.read(plugin.getConfig());
    } catch (IllegalArgumentException ex) {
      tell(player, "config");
      return;
    }
    if (settings.isEmpty()) {
      tell(player, "disabled");
      return;
    }
    if (!plugin.getServer().getOnlineMode() && !settings.get().trustedLogin()) {
      tell(player, "identity");
      return;
    }
    if (!plugin.getStorageManager().isReady()) {
      tell(player, "unavailable");
      return;
    }
    end(player);
    StorageProvider provider = plugin.getStorageManager().provider().orElseThrow();
    UUID identity =
        new PlayerIdentityService(provider.playerIdentities()).requireIdentity(player).id();
    Session session =
        new Session(
            player,
            identity,
            settings.get(),
            CompanyAccessChecker.companyScope(
                player.hasPermission("fetarute.admin"), provider, identity),
            provider);
    active.put(player.getUniqueId(), session);
    tell(player, "opening");
    session.worker.start();
  }

  /** 两项指纹由玩家从自己的浏览器带回，不能由中转消息批准。 */
  public void pair(Player player, String sid, String signing, String encryption) {
    Session session = active.get(player.getUniqueId());
    if (session == null
        || session.player != player
        || !session.invited
        || !player.hasPermission(PERMISSION)
        || !session.proof.complete(new Proof(sid, signing, encryption))) {
      tell(player, "missing");
    }
  }

  /** 只消费当前玩家、当前登录、当前预览的一次选择。网页没有对应的提交消息。 */
  public void decide(Player player, String token, boolean confirm) {
    Session session = active.get(player.getUniqueId());
    if (session == null
        || session.player != player
        || !session.allowed()
        || session
            .pending
            .filter(
                p ->
                    p.draft().token().equals(token)
                        && System.nanoTime() < p.deadline()
                        && p.choice().complete(confirm))
            .isEmpty()) {
      tell(player, "missing-preview");
    }
  }

  /** 断线后仅由原操作者查询持久回执，查不到时不能据此认定回滚。 */
  public void status(Player player, String token) {
    try {
      var settings = EditorSettings.read(plugin.getConfig());
      if (!player.hasPermission(PERMISSION)
          || settings.isEmpty()
          || (!plugin.getServer().getOnlineMode() && !settings.get().trustedLogin())
          || !plugin.getStorageManager().isReady()) {
        tell(player, "unavailable");
        return;
      }
      var provider = plugin.getStorageManager().provider().orElseThrow();
      UUID preview = EditorRoutes.parseToken(token);
      var owner = provider.playerIdentities().findByPlayerUuid(player.getUniqueId());
      var receipt = owner.flatMap(id -> provider.routeStops().receipt(preview, id.id()));
      if (receipt.isPresent()) {
        var row = receipt.get();
        player.sendMessage(
            plugin
                .getLocaleManager()
                .component(
                    "command.editor.receipt",
                    Map.of(
                        "route",
                        row.route().toString(),
                        "seconds",
                        Integer.toString(row.seconds()),
                        "time",
                        row.committedAt().toString())));
      } else {
        owner
            .flatMap(id -> provider.routeStops().stopReceipt(preview, id.id()))
            .ifPresentOrElse(
                row ->
                    player.sendMessage(
                        plugin
                            .getLocaleManager()
                            .component(
                                "command.editor.stop-receipt",
                                Map.of(
                                    "route",
                                    row.route().toString(),
                                    "old",
                                    row.before(),
                                    "new",
                                    row.after(),
                                    "time",
                                    row.committedAt().toString()))),
                () -> tell(player, "unknown"));
      }
    } catch (IllegalArgumentException | StorageException ex) {
      tell(player, "unknown");
    }
  }

  public void close(Player player) {
    end(player);
    tell(player, "closed");
  }

  @EventHandler
  public void onQuit(PlayerQuitEvent event) {
    end(event.getPlayer());
  }

  private void end(Player player) {
    Session session = active.remove(player.getUniqueId());
    if (session != null) {
      session.worker.interrupt();
    }
  }

  /** 重载和停服时先撤销全部授权，旧任务晚到的主线程回调不会影响新会话。 */
  public void revokeAll() {
    active.values().forEach(s -> s.worker.interrupt());
    active.clear();
  }

  private void expire() {
    for (Session s : List.copyOf(active.values())) {
      if (!s.allowed() || System.nanoTime() >= s.deadline) {
        close(s.player);
      }
    }
  }

  private void tell(Player player, String key) {
    player.sendMessage(plugin.getLocaleManager().component("command.editor." + key));
  }

  private record Proof(String sid, String signing, String encryption) {}

  private record Pending(
      EditorRoutes.Draft draft, long deadline, CompletableFuture<Boolean> choice) {}

  private final class Session implements Runnable {
    private final Player player;
    private final UUID playerId;
    private final UUID identity;
    private final EditorSettings settings;
    private final Scope initial;
    private final StorageProvider storage;
    private final boolean allowAll;
    private final EditorGraph graph = new EditorGraph();
    private Optional<Pending> pending = Optional.empty();
    private final Thread worker = Thread.ofVirtual().name("FTA-editor").unstarted(this);
    private final CompletableFuture<Proof> proof = new CompletableFuture<>();
    private final long started = System.nanoTime();
    private final long absolute = started + Duration.ofMinutes(30).toNanos();
    private final Instant expires = Instant.now().plusSeconds(1800);
    private volatile long deadline = started + Duration.ofSeconds(25).toNanos();
    private boolean invited;

    Session(
        Player player,
        UUID identity,
        EditorSettings settings,
        Scope initial,
        StorageProvider storage) {
      this.player = player;
      this.playerId = player.getUniqueId();
      this.identity = identity;
      this.settings = settings;
      this.initial = initial;
      this.storage = storage;
      this.allowAll = player.hasPermission(ALL_GRAPH) && player.hasPermission("fetarute.admin");
    }

    private boolean allowed() {
      return !worker.isInterrupted()
          && player.isOnline()
          && player.hasPermission(PERMISSION)
          && active.get(playerId) == this;
    }

    private void verifyIdentity() {
      require(
          storage
              .playerIdentities()
              .findByPlayerUuid(playerId)
              .filter(id -> identity.equals(id.id()))
              .isPresent());
    }

    /** 在会话线程查身份，释放数据库连接后才等主线程核对当前登录和存储实例。 */
    private <T> T main(Supplier<T> action) throws Exception {
      verifyIdentity();
      return onServer(action);
    }

    /** 只核对 Bukkit 状态。采集管理员标志时不持有数据库连接，也不读取业务数据。 */
    private <T> T onServer(Supplier<T> action) throws Exception {
      Future<T> task =
          plugin
              .getServer()
              .getScheduler()
              .callSyncMethod(
                  plugin,
                  () -> {
                    require(
                        allowed()
                            && System.nanoTime() < deadline
                            && plugin.getStorageManager().isReady()
                            && plugin.getStorageManager().provider().orElseThrow() == storage);
                    return action.get();
                  });
      try {
        return task.get(5, TimeUnit.SECONDS);
      } catch (TimeoutException | InterruptedException ex) {
        // 主线程积压时取消尚未开始的回调，避免会话结束后再弹预览或触发写入。
        task.cancel(false);
        throw ex;
      }
    }

    private EditorRoutes.Rules rules() {
      return new EditorRoutes.Rules(
          plugin.getStationDirectory().orElseThrow().snapshot(),
          plugin.getRailGraphService(),
          rows -> validStops.test(storage, rows));
    }

    private boolean isAdmin() {
      return player.hasPermission("fetarute.admin");
    }

    private Scope current(boolean admin) {
      return initial.intersect(CompanyAccessChecker.companyScope(admin, storage, identity));
    }

    /** 目录、路网和配对均按最新公司范围授权。查库期间管理员身份改变则丢弃结果。 */
    private <T> T withScope(Function<Scope, T> action) throws Exception {
      boolean admin = onServer(this::isAdmin);
      Scope scope = current(admin);
      return main(
          () -> {
            require(admin == isAdmin());
            return action.apply(scope);
          });
    }

    private boolean fullGraph() {
      return allowAll && player.hasPermission(ALL_GRAPH) && isAdmin();
    }

    /** 目录查库后按邀请范围和最新权限的交集过滤。 */
    private List<CatalogEntry> entries() throws Exception {
      var rows = storage.routes().listCatalog();
      return EditorCatalog.visible(rows, initial.readable(), withScope(Scope::readable));
    }

    private EditorGraph.Stamp stamp(Scope scope) {
      return new EditorGraph.Stamp(
          plugin.getRailGraphService().snapshotVersion(),
          plugin.getStationDirectory().orElseThrow().revision(),
          plugin.getPortalLinks().revision(),
          scope.managed(),
          fullGraph());
    }

    private EditorReply page(JsonObject request) throws Exception {
      var before = withScope(this::stamp);
      var settings = plugin.getConfigManager().current().graphSettings();
      var result =
          graph.page(
              request,
              before,
              plugin.getRailGraphService(),
              plugin.getStationDirectory().orElseThrow().snapshot(),
              settings.defaultSpeedBlocksPerSecond(),
              settings.crossWorld() && before.all() ? plugin.getPortalLinks().links() : List.of(),
              System.nanoTime());
      return withScope(this::stamp).equals(before) ? result : EditorReply.error("STALE_CURSOR");
    }

    /** 站序、动作、目标与版本都由本服解释，预览回执发出后才接受游戏确认。 */
    private EditorReply route(
        EditorCrypto.Request request, EditorSocket channel, EditorCrypto crypto) throws Exception {
      var query = request.body();
      boolean editing = "draft.preview".equals(request.type());
      boolean edits = !editing && query.has("stopEdits");
      if (edits) {
        if (query.has("platforms")) {
          fields(query, "routeId", "stopEdits", "platforms");
          require(
              query.get("platforms").isJsonPrimitive()
                  && query.getAsJsonPrimitive("platforms").isBoolean()
                  && query.get("platforms").getAsBoolean());
        } else {
          fields(query, "routeId", "stopEdits");
        }
        require(
            query.get("stopEdits").isJsonPrimitive()
                && query.getAsJsonPrimitive("stopEdits").isBoolean()
                && query.get("stopEdits").getAsBoolean());
      } else if (!editing) {
        fields(query, "routeId");
      }
      UUID id = UUID.fromString(text(query, "routeId"));
      require(id.toString().equals(text(query, "routeId")));
      // 交路按目录逐条预取。把两次范围查询夹在原有的两次主线程复核之间，不额外占用 tick。
      boolean admin = main(this::isAdmin);
      var scope = current(admin);
      var target =
          EditorRoutes.find(storage, id, scope, () -> storage.routeStops().listByRoute(id));
      boolean unchanged = current(admin).equals(scope);
      require(main(this::isAdmin) == admin);
      if (target.isEmpty() || !unchanged) {
        return EditorReply.error("NOT_FOUND");
      }
      var route = target.get();
      var directory = plugin.getStationDirectory().orElseThrow().snapshot();
      if (!editing) {
        return route.data(scope, directory, edits, query.has("platforms"));
      }
      if (!scope.managed().contains(route.company().id())) {
        return EditorReply.error("FORBIDDEN");
      }
      String revision = route.revision();
      if (!revision.equals(text(query, "baseRevision"))) {
        return EditorReply.error("CONFLICT");
      }
      StopChange change;
      try {
        change = StopChange.parse(query);
      } catch (IllegalArgumentException ex) {
        return EditorReply.error("VALIDATION_FAILED");
      }
      // 书本校验会枚举 Bukkit 世界。预览也必须回主线程，网络等待仍在会话线程。
      var updated = main(() -> route.changed(change, scope, rules()));
      if (updated.isEmpty()) {
        return EditorReply.error("VALIDATION_FAILED");
      }
      var draft =
          route.draft(
              UUID.randomUUID(),
              change,
              updated.get(),
              scope,
              directory,
              Math.min(expires.getEpochSecond(), Instant.now().getEpochSecond() + 60));
      var preview =
          new Pending(
              draft,
              Math.min(absolute, System.nanoTime() + Duration.ofSeconds(60).toNanos()),
              new CompletableFuture<>());
      var ready = draft.preview(query);
      channel.send(crypto.seal(ready.type(), ready.body(), request.seq(), Instant.now()));
      main(
          () -> {
            pending = Optional.of(preview);
            show(draft);
            return true;
          });
      boolean confirm;
      try {
        confirm =
            preview.choice().get(preview.deadline() - System.nanoTime(), TimeUnit.NANOSECONDS);
      } catch (TimeoutException ex) {
        main(
            () -> {
              pending = Optional.empty();
              tell(player, "expired");
              return true;
            });
        return EditorReply.error("PREVIEW_EXPIRED");
      }
      return onServer(
          () -> {
            pending = Optional.empty();
            if (!confirm) {
              tell(player, "cancelled");
              return EditorReply.error("CANCELLED");
            }
            if (System.nanoTime() >= preview.deadline()
                || Instant.now().getEpochSecond() >= draft.expiresAt()) {
              tell(player, "expired");
              return EditorReply.error("PREVIEW_EXPIRED");
            }
            return apply(draft);
          });
    }

    private void show(EditorRoutes.Draft draft) {
      var locale = plugin.getLocaleManager();
      var values = new HashMap<String, String>();
      values.put("server", ServerIdentity.id().orElse(plugin.getServer().getName()));
      values.put("route", draft.routeName());
      values.put("label", draft.label());
      String key;
      if (draft.change() instanceof StopChange.Dwell dwell) {
        key = "preview";
        values.put("seq", Integer.toString(dwell.index() + 1));
        values.put(
            "old",
            draft.before().map(String::valueOf).orElse("~" + RouteStop.DEFAULT_DWELL_SECONDS));
        values.put("new", Integer.toString(dwell.seconds()));
      } else {
        key = "stop-preview";
        values.put("old", draft.from());
        values.put("new", draft.to());
      }
      player.sendMessage(
          locale
              .component("command.editor." + key, values)
              .append(
                  locale
                      .component("command.editor.confirm")
                      .clickEvent(ClickEvent.runCommand("/fta editor confirm " + draft.token())))
              .append(
                  locale
                      .component("command.editor.cancel")
                      .clickEvent(ClickEvent.runCommand("/fta editor cancel " + draft.token())))
              .append(
                  locale
                      .component("command.editor.status")
                      .clickEvent(ClickEvent.runCommand("/fta editor status " + draft.token()))));
    }

    /** 与游戏命令在主线程串行提交；数据库提交成功后刷新失败也不能再写第二次。 */
    private EditorReply apply(EditorRoutes.Draft draft) {
      Optional<EditorRoutes.Target> result;
      try {
        result =
            EditorRoutes.commit(
                storage,
                identity,
                () -> {
                  // 写入仍与游戏命令串行，在事务内锁定停靠表后复核身份和公司管理权。
                  verifyIdentity();
                  return current(isAdmin());
                },
                draft,
                rules());
      } catch (StorageException ex) {
        tell(player, "unknown");
        return EditorReply.error("WRITE_UNKNOWN");
      }
      if (result.isEmpty()) {
        tell(player, "conflict");
        return EditorReply.error("CONFLICT");
      }
      var saved = result.get();
      boolean refreshed;
      try {
        refreshed =
            plugin
                .refreshRouteDefinition(storage, saved.operator(), saved.line(), saved.route())
                .isPresent();
      } catch (RuntimeException ex) {
        refreshed = false;
      }
      tell(
          player,
          refreshed
              ? (draft.change() instanceof StopChange.Dwell ? "applied" : "stop-applied")
              : "refresh");
      var body = new JsonObject();
      body.addProperty("previewId", draft.token());
      body.addProperty("revision", saved.revision());
      body.addProperty("status", refreshed ? "applied" : "refresh_pending");
      return new EditorReply("commit.result", body);
    }

    @Override
    public void run() {
      String result = "failed";
      try (HttpClient client =
              HttpClient.newBuilder()
                  .connectTimeout(Duration.ofSeconds(8))
                  .version(HttpClient.Version.HTTP_1_1)
                  .build();
          EditorSocket channel = new EditorSocket()) {
        JsonObject room = EditorSocket.create(client, settings);
        String sid = text(room, "sid");
        EditorCrypto crypto = new EditorCrypto(sid);
        channel.attach(client, settings, room);
        deadline = started + Duration.ofSeconds(120).toNanos();
        String url =
            settings.site()
                + "#v=2&sid="
                + sid
                + "&ticket="
                + text(room, "browserTicket")
                + crypto.invitationKeys();
        main(
            () -> {
              invited = true;
              player.sendMessage(
                  plugin
                      .getLocaleManager()
                      .component("command.editor.invitation")
                      .clickEvent(ClickEvent.openUrl(url)));
              return true;
            });
        EditorCrypto.Request hello = crypto.open(channel.read(remaining()), Instant.now());
        Proof pins = proof.get(remaining(), TimeUnit.NANOSECONDS);
        JsonObject ready = crypto.confirm(pins.sid(), pins.signing(), pins.encryption(), expires);
        withScope(
            scope -> {
              var capabilities = ready.getAsJsonArray("capabilities");
              capabilities.add("route.get");
              boolean manages = !scope.managed().isEmpty();
              boolean all = fullGraph();
              if (manages || all) {
                capabilities.add("graph.page");
              }
              if (manages) {
                capabilities.add("route.stop.setDwell");
                capabilities.add("route.stop.edit");
                capabilities.add("route.stop.batch");
              }
              if (all) {
                capabilities.add("graph.all");
              }
              tell(player, "paired");
              return true;
            });
        channel.reply(crypto.seal("session.ready", ready, hello.seq(), Instant.now()));
        serve(channel, crypto);
        result = "closed";
      } catch (InterruptedException ex) {
        Thread.currentThread().interrupt();
        result = "closed";
      } catch (Exception ex) {
        // 不向日志或聊天输出网络异常、密钥、链接和明文内容。
        result = "failed";
      } finally {
        String message = result;
        if (plugin.isEnabled()) {
          plugin
              .getServer()
              .getScheduler()
              .runTask(
                  plugin,
                  () -> {
                    if (active.remove(playerId, this) && player.isOnline()) {
                      tell(player, message);
                    }
                  });
        }
      }
    }

    private long remaining() throws TimeoutException {
      long nanos = deadline - System.nanoTime();
      if (nanos <= 0) {
        throw new TimeoutException();
      }
      return nanos;
    }

    private void serve(EditorSocket channel, EditorCrypto crypto) throws Exception {
      EditorCatalog catalog = new EditorCatalog();
      long period = System.nanoTime();
      int requests = 0;
      while (!Thread.currentThread().isInterrupted()) {
        deadline = Math.min(absolute, System.nanoTime() + Duration.ofMinutes(5).toNanos());
        String wire = channel.read(remaining());
        long now = System.nanoTime();
        if (now - period >= TimeUnit.SECONDS.toNanos(1)) {
          period = now;
          requests = 0;
        }
        require(++requests <= 10 && now < deadline);
        var request = crypto.open(wire, Instant.now());
        if ("session.close".equals(request.type())) {
          fields(request.body());
          return;
        }
        EditorReply response =
            switch (request.type()) {
              case "catalog.list" -> catalog.list(
                  request.body(),
                  entries(),
                  plugin.getStationDirectory().orElseThrow().snapshot(),
                  System.nanoTime());
              case "graph.page" -> page(request.body());
              case "route.get", "draft.preview" -> route(request, channel, crypto);
              default -> EditorReply.error("UNSUPPORTED");
            };
        channel.reply(crypto.seal(response.type(), response.body(), request.seq(), Instant.now()));
      }
    }
  }
}
