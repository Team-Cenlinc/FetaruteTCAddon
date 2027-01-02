package org.fetarute.fetaruteTCAddon.editor;

import static org.fetarute.fetaruteTCAddon.editor.EditorJson.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.fetarute.fetaruteTCAddon.command.CompanyAccessChecker.Scope;
import org.fetarute.fetaruteTCAddon.company.api.StationDirectory;
import org.fetarute.fetaruteTCAddon.company.model.*;
import org.fetarute.fetaruteTCAddon.company.repository.RouteStopRepository.DwellReceipt;
import org.fetarute.fetaruteTCAddon.company.repository.RouteStopRepository.StopReceipt;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.route.DynamicStopMatcher;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteTerminals;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignTextParser;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;

/** 网页提交有序的停靠修改。预览、提交都从本服正式交路重建候选，不接收整张停靠表。 */
final class EditorRoutes {
  private EditorRoutes() {}

  /** 每次预览、确认各读取一次本服目录和路网。停靠表只存节点号，跨世界重号无法唯一定位。 */
  record Rules(
      StationDirectory.Snapshot directory,
      RailGraphService graph,
      Predicate<List<RouteStop>> valid) {
    /** 同一组动态候选必须全都能在同一世界唯一解析，不能静默丢掉无权或失效的股道。 */
    boolean platform(StopChange.Platform change, Scope scope) {
      if (change.nodeId().isPresent()) {
        return platform(change.nodeId().get(), scope).isPresent();
      }
      var spec = change.spec().orElseThrow();
      var worlds =
          spec.tracks().firstTracks(DynamicStopMatcher.MAX_TRACK_CANDIDATES).stream()
              .map(track -> platform(spec.nodeIdForTrack(track).value(), scope))
              .distinct()
              .toList();
      return worlds.size() == 1 && worlds.getFirst().isPresent();
    }

    private Optional<UUID> platform(String node, Scope scope) {
      var id = NodeId.of(node);
      var matches =
          graph.snapshotAll().entrySet().stream()
              .filter(entry -> entry.getValue().graph().findNode(id).isPresent())
              .limit(2)
              .toList();
      if (matches.size() != 1
          || graph.isServingRetainedStaleSnapshot(matches.getFirst().getKey())) {
        return Optional.empty();
      }
      var point = matches.getFirst().getValue().graph().findNode(id).orElseThrow();
      return point.type() == NodeType.STATION
              && EditorGraph.owned(
                  point,
                  code ->
                      directory
                          .uniqueOperator(code)
                          .filter(op -> scope.managed().contains(op.companyId()))
                          .isPresent())
              && directory
                  .stationOfNode(node)
                  .map(s -> scope.managed().contains(s.companyId()))
                  .orElse(true)
          ? Optional.of(matches.getFirst().getKey())
          : Optional.empty();
    }
  }

  /** 游戏只展示插件从完整停靠表生成的差异。缺省停时与显式值在回执中保持区分。 */
  record Draft(
      UUID id,
      UUID routeId,
      String revision,
      StopChange change,
      String routeName,
      String label,
      Optional<Integer> before,
      String from,
      String to,
      long expiresAt) {
    String token() {
      return encode(
          ByteBuffer.allocate(16)
              .putLong(id.getMostSignificantBits())
              .putLong(id.getLeastSignificantBits())
              .array());
    }

    EditorReply preview(JsonObject query) {
      var body = new JsonObject();
      body.addProperty("previewId", token());
      body.addProperty("expiresAt", expiresAt);
      if (change instanceof StopChange.Dwell) {
        body.addProperty("beforeSeconds", before.orElse(null));
      }
      body.add("change", query);
      return new EditorReply("preview.ready", body);
    }
  }

  record Target(Company company, Operator operator, Line line, Route route, List<RouteStop> stops) {
    Target {
      stops = List.copyOf(stops);
    }

    String name() {
      return String.join("/", company.code(), operator.code(), line.code(), route.code());
    }

    /** 包含不可见的动作、引用、真实序号和缺省状态，防止别处改过停靠表后覆盖新内容。 */
    String revision() {
      JsonArray all = new JsonArray();
      for (var key : List.of(company.id(), operator.id(), line.id(), route.id())) {
        all.add(key.toString());
      }
      all.add(name());
      all.add(route.updatedAt().toString());
      for (var stop : stops) {
        var row = new JsonArray();
        row.add(stop.sequence());
        row.add(stop.stationId().map(UUID::toString).orElse(null));
        row.add(stop.waypointNodeId().orElse(null));
        row.add(stop.passType().name());
        row.add(stop.dwellSeconds().orElse(null));
        row.add(stop.notes().orElse(null));
        all.add(row);
      }
      try {
        return encode(
            MessageDigest.getInstance("SHA-256")
                .digest(all.toString().getBytes(StandardCharsets.UTF_8)));
      } catch (NoSuchAlgorithmException ex) {
        throw new IllegalStateException(ex);
      }
    }

    private static Optional<String> node(
        RouteStop stop, Scope scope, StationDirectory.Snapshot directory) {
      return stop.waypointNodeId()
          .filter(id -> !id.regionMatches(true, 0, "SWITCHER:", 0, 9))
          .filter(
              id ->
                  SignTextParser.parseWaypointLike(id, NodeType.WAYPOINT)
                      .flatMap(def -> def.waypointMetadata())
                      .flatMap(meta -> directory.uniqueOperator(meta.operator()))
                      .filter(owner -> scope.managed().contains(owner.companyId()))
                      .isPresent());
    }

    /** 按车站引用查找可读目录条目，不解析或透传无关的作业指令。 */
    private static Optional<StationDirectory.StationEntry> station(
        RouteStop stop, Scope scope, StationDirectory.Snapshot directory) {
      return stop.stationId()
          .flatMap(directory::station)
          .or(
              () ->
                  RouteTerminals.stationRef(stop)
                      .flatMap(ref -> directory.findStation(ref.operatorCode(), ref.stationCode())))
          .filter(s -> scope.readable().contains(s.companyId()));
    }

    String label(int index, Scope scope, StationDirectory.Snapshot directory) {
      RouteStop stop = stops.get(index);
      return station(stop, scope, directory)
          .map(StationDirectory.StationEntry::name)
          .filter(s -> !s.isBlank())
          .or(() -> node(stop, scope, directory))
          .orElse("#" + (index + 1));
    }

    /** 只向申请了结构编辑的管理者给出可用操作，不发送动作原文。 */
    private static Optional<String> edit(
        RouteStop stop, Scope scope, StationDirectory.Snapshot directory) {
      if (StopChange.anchor(stop)) {
        return Optional.of("anchor");
      }
      if (!RouteTerminals.isStationStop(stop)) {
        return Optional.empty();
      }
      if (stop.stationId().isPresent()
          || stop.waypointNodeId().isEmpty()
          || DynamicStopMatcher.isDynamicStop(stop)) {
        if (station(stop, scope, directory)
            .filter(s -> scope.managed().contains(s.companyId()))
            .filter(s -> directory.uniqueOperator(s.operator().code()).isPresent())
            .isEmpty()) {
          return Optional.empty();
        }
      }
      if (stop.waypointNodeId().isPresent() && node(stop, scope, directory).isEmpty()) {
        return Optional.empty();
      }
      return Optional.of(StopChange.removable(stop) ? "station" : "keep");
    }

    EditorReply data(
        Scope scope, StationDirectory.Snapshot directory, boolean edits, boolean platforms) {
      var body = new JsonObject();
      body.addProperty("routeId", route.id().toString());
      body.addProperty("revision", revision());
      body.addProperty("editable", scope.managed().contains(company.id()));
      var rows = new JsonArray();
      for (int i = 0; i < stops.size(); i++) {
        RouteStop stop = stops.get(i);
        var row = new JsonObject();
        row.addProperty("sequence", i);
        row.addProperty("label", label(i, scope, directory));
        row.addProperty("passType", stop.passType().name());
        row.addProperty("dwellSeconds", stop.dwellSeconds().orElse(null));
        node(stop, scope, directory)
            .ifPresentOrElse(
                id -> row.addProperty("nodeId", id),
                () ->
                    station(stop, scope, directory)
                        .filter(s -> scope.managed().contains(s.companyId()))
                        .filter(s -> directory.uniqueOperator(s.operator().code()).isPresent())
                        .ifPresent(
                            s ->
                                row.addProperty(
                                    "stationKey", s.operator().code() + ":S:" + s.code())));
        if (edits && scope.managed().contains(company.id())) {
          var mode = edit(stop, scope, directory);
          mode.ifPresent(value -> row.addProperty("edit", value));
          if (platforms && mode.filter("station"::equals).isPresent()) {
            DynamicStopMatcher.parseDynamicSpec(stop)
                .ifPresent(spec -> row.addProperty("dynamic", spec.payload()));
          }
        }
        rows.add(row);
      }
      body.add("stops", rows);
      return body.toString().getBytes(StandardCharsets.UTF_8).length > 120 * 1024
          ? EditorReply.error("TOO_LARGE")
          : new EditorReply("route.data", body);
    }

    boolean accepts(int index, long seconds) {
      return index >= 0
          && index < stops.size()
          && seconds >= 0
          && seconds <= Integer.MAX_VALUE
          && stops.get(index).passType() == RouteStopPassType.STOP
          && !stops.get(index).dwellSeconds().equals(Optional.of((int) seconds));
    }

    /** 预览和提交共用同一候选构造入口。写入后必须仍能通过 route.get 完整读回。 */
    Optional<Target> changed(StopChange change, Scope scope, Rules rules) {
      if (!scope.managed().contains(company.id())) {
        return Optional.empty();
      }
      var steps =
          change instanceof StopChange.Batch batch
              ? batch.steps()
              : List.of((StopChange.Step) change);
      Target current = this;
      boolean structural = false;
      for (var step : steps) {
        var rows = step.apply(current);
        if (rows.isEmpty()) {
          return Optional.empty();
        }
        var next = new Target(company, operator, line, route, rows.get());
        if (!(step instanceof StopChange.Dwell)) {
          structural = true;
          if (step instanceof StopChange.Add add) {
            if (rules.platform(add.node(), scope).isEmpty()) {
              return Optional.empty();
            }
          } else {
            int index = step.index();
            var old = current.stops.get(index);
            if (edit(old, scope, rules.directory())
                .filter(mode -> !mode.equals("anchor"))
                .isEmpty()) {
              return Optional.empty();
            }
            if (step instanceof StopChange.Platform platform) {
              var replacement = next.stops.get(index);
              var original = station(old, scope, rules.directory());
              if (original.isEmpty()
                  || !original.equals(station(replacement, scope, rules.directory()))
                  || !rules.platform(platform, scope)) {
                return Optional.empty();
              }
            }
          }
        }
        current = next;
      }
      // 中间步骤并不运行列车。只对最终结果做一次完整的交路校验。
      if (StopChange.unchanged(stops, current.stops)
          || (structural && !rules.valid().test(current.stops))) {
        return Optional.empty();
      }
      return current.data(scope, rules.directory(), true, true).type().equals("route.data")
          ? Optional.of(current)
          : Optional.empty();
    }

    private String summary(int index, Scope scope, StationDirectory.Snapshot directory) {
      var row = stops.get(index);
      String ref =
          DynamicStopMatcher.parseDynamicSpec(row)
              .filter(spec -> edit(row, scope, directory).isPresent())
              .map(spec -> "DYNAMIC:" + spec.payload())
              .or(() -> node(row, scope, directory))
              .or(
                  () ->
                      station(row, scope, directory)
                          .map(s -> s.operator().code() + ":S:" + s.code()))
              .orElse("");
      return "#" + (index + 1) + " " + ref + " " + row.passType().name();
    }

    Draft draft(
        UUID id,
        StopChange change,
        Target updated,
        Scope scope,
        StationDirectory.Snapshot directory,
        long expiresAt) {
      if (change instanceof StopChange.Batch batch) {
        // 每步使用当时的行号和服务端实际值，不能用最终站序反推早先操作的对象。
        Target current = this;
        var lines = new java.util.ArrayList<String>();
        for (var step : batch.steps()) {
          var next = new Target(company, operator, line, route, step.apply(current).orElseThrow());
          int at = step.index();
          String from =
              step instanceof StopChange.Add ? "—" : current.summary(at, scope, directory);
          int dest = step instanceof StopChange.Move move ? move.to() : at;
          String to =
              step instanceof StopChange.Remove ? "—" : next.summary(dest, scope, directory);
          if (step instanceof StopChange.Dwell dwell) {
            from +=
                " "
                    + current
                        .stops
                        .get(at)
                        .dwellSeconds()
                        .map(String::valueOf)
                        .orElse("~" + RouteStop.DEFAULT_DWELL_SECONDS)
                    + "s";
            to = dwell.seconds() + "s";
          }
          lines.add(from + " → " + to);
          current = next;
        }
        return new Draft(
            id,
            route.id(),
            revision(),
            change,
            name(),
            "×" + lines.size(),
            Optional.empty(),
            Integer.toString(stops.size()),
            updated.stops.size() + "\n" + String.join("\n", lines),
            expiresAt);
      }
      int index = ((StopChange.Step) change).index();
      boolean adding = change instanceof StopChange.Add;
      boolean dwell = change instanceof StopChange.Dwell;
      int to = change instanceof StopChange.Move move ? move.to() : index;
      return new Draft(
          id,
          route.id(),
          revision(),
          change,
          name(),
          (adding ? updated : this).label(index, scope, directory),
          adding ? Optional.empty() : stops.get(index).dwellSeconds(),
          adding || dwell ? "—" : summary(index, scope, directory),
          change instanceof StopChange.Remove || dwell
              ? "—"
              : updated.summary(to, scope, directory),
          expiresAt);
    }
  }

  /** 先核对正式交路所属公司。读取时仅为可见对象加载停靠表，提交时复用事务锁定的版本。 */
  static Optional<Target> find(
      StorageProvider storage, UUID id, Scope scope, Supplier<List<RouteStop>> stops) {
    return storage
        .routes()
        .findById(id)
        .filter(route -> route.bookSource().isEmpty())
        .flatMap(
            route ->
                storage
                    .lines()
                    .findById(route.lineId())
                    .flatMap(
                        line ->
                            storage
                                .operators()
                                .findById(line.operatorId())
                                .filter(op -> scope.readable().contains(op.companyId()))
                                .flatMap(
                                    op ->
                                        storage
                                            .companies()
                                            .findById(op.companyId())
                                            .map(
                                                company ->
                                                    new Target(
                                                        company, op, line, route, stops.get())))));
  }

  static UUID parseToken(String token) {
    var bytes = ByteBuffer.wrap(decode(token, 16));
    require(bytes.remaining() == 16);
    return new UUID(bytes.getLong(), bytes.getLong());
  }

  /** 事务先锁住停靠表，再复核权限、版本、节点和动作，写入的数据必须与游戏中确认的预览一致。 */
  static Optional<Target> commit(
      StorageProvider storage, UUID identity, Supplier<Scope> scope, Draft draft, Rules rules) {
    return storage
        .transactionManager()
        .execute(
            () -> {
              var repo = storage.routeStops();
              var stops = repo.listForEdit(draft.routeId());
              Scope current = scope.get();
              var found =
                  find(storage, draft.routeId(), current, () -> stops)
                      .filter(t -> t.revision().equals(draft.revision()));
              if (found.isEmpty()) {
                return Optional.empty();
              }
              var route = found.get();
              var changed = route.changed(draft.change(), current, rules);
              if (changed.isEmpty()
                  || !draft.equals(
                      route.draft(
                          draft.id(),
                          draft.change(),
                          changed.get(),
                          current,
                          rules.directory(),
                          draft.expiresAt()))
                  || Instant.now().getEpochSecond() >= draft.expiresAt()) {
                return Optional.empty();
              }
              var updated = changed.get();
              if (draft.change() instanceof StopChange.Dwell dwell) {
                var old = stops.get(dwell.index());
                repo.applyDwell(
                    new DwellReceipt(
                        draft.id(),
                        identity,
                        draft.routeId(),
                        old.sequence(),
                        old.dwellSeconds(),
                        dwell.seconds(),
                        updated.revision(),
                        Instant.now()));
              } else {
                repo.replaceStops(
                    new StopReceipt(
                        draft.id(),
                        identity,
                        draft.routeId(),
                        draft.from(),
                        draft.to(),
                        updated.revision(),
                        Instant.now()),
                    updated.stops());
              }
              return changed;
            });
  }
}
