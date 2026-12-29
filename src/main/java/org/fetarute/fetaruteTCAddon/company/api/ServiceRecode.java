package org.fetarute.fetaruteTCAddon.company.api;

import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.fetarute.fetaruteTCAddon.company.model.Line;
import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.company.model.Route;
import org.fetarute.fetaruteTCAddon.company.model.RouteStop;
import org.fetarute.fetaruteTCAddon.company.repository.OperatorHistoryRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteStopDirectives;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableNodes;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableRouteMetadata;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableRoutePlan;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.plan.TimetablePlan;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.plan.TimetablePlanBook;
import org.fetarute.fetaruteTCAddon.display.pids.bulletin.PidsBulletin;
import org.fetarute.fetaruteTCAddon.display.pids.screen.PidsScreen;
import org.fetarute.fetaruteTCAddon.passport.AchievementLineRename;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;

/** 线路与交路改码。主键、节点名、班次号、计划时刻和结算快照保持原样；只迁移结构化代码引用。 */
public final class ServiceRecode {
  private static final Pattern CODE = Pattern.compile("[a-zA-Z0-9_-]{1,64}");
  private final StorageProvider db;
  private final Optional<Path> folder;

  public ServiceRecode(StorageProvider db, Optional<Path> folder) {
    this.db = db;
    this.folder = folder;
  }

  /** 按主键约束父子关系。未指定交路时改线路，指定后只改该线路下的一条常规交路。 */
  public record Target(
      String company, Operator operator, Line line, Optional<Route> route, String code) {
    public String before() {
      return route.map(Route::code).orElse(line.code());
    }

    public boolean isLine() {
      return route.isEmpty();
    }

    public String path() {
      return company
          + "/"
          + operator.code()
          + "/"
          + line.code()
          + route.map(r -> "/" + r.code()).orElse("");
    }

    private String access(TimetableRouteMetadata.RouteRef ref) {
      if (!ref.company().equals(company)
          || !ref.operator().equalsIgnoreCase(operator.code())
          || !ref.line().equals(line.code())
          || route.filter(r -> !ref.route().equals(r.code())).isPresent()) {
        return ref.format();
      }
      return new TimetableRouteMetadata.RouteRef(
              company, ref.operator(), isLine() ? code : line.code(), isLine() ? ref.route() : code)
          .format();
    }

    private String qualified(String raw) {
      String[] parts = raw.split(":", -1);
      return parts.length == 2
              && parts[0].strip().equalsIgnoreCase(operator.code())
              && parts[1].strip().equalsIgnoreCase(line.code())
          ? parts[0] + ":" + code
          : raw;
    }

    /** 裸线路按屏幕绑定的运营商解析，带限定的线路按自己的前缀解析。 */
    private String filter(String raw, boolean own) {
      if (own && raw.equalsIgnoreCase(line.code())) {
        return code.toUpperCase(Locale.ROOT);
      }
      String replacement = qualified(raw);
      return replacement.equals(raw) ? raw : replacement.toUpperCase(Locale.ROOT);
    }

    private String stamp(String key) {
      int slash = key.indexOf('/');
      if (slash >= 0
          && !key.substring(0, slash).equalsIgnoreCase(operator.companyId().toString())) {
        return key;
      }
      String raw = key.substring(slash + 1);
      return qualified(raw).equals(raw)
          ? key
          : operator.companyId()
              + "/"
              + operator.code().toUpperCase(Locale.ROOT)
              + ":"
              + code.toUpperCase(Locale.ROOT);
    }
  }

  /** 同时保存修改前后的记录。确认时在写事务内重算，原值或引用范围改变都必须重新预览。 */
  public record Plan(
      Target target,
      Map<Route, Route> routes,
      Map<RouteStop, RouteStop> stops,
      Map<TimetableNodes, TimetableNodes> tables,
      Map<TimetablePlan, TimetablePlan> books,
      Map<PidsScreen, PidsScreen> screens,
      Map<PidsBulletin, PidsBulletin> bulletins,
      Set<OperatorHistoryRepository.Change> stamps,
      Optional<AchievementLineRename> achievements,
      Set<UUID> affected,
      boolean external,
      Set<String> conflicts) {
    public Plan {
      routes = Map.copyOf(routes);
      stops = Map.copyOf(stops);
      tables = Map.copyOf(tables);
      books = Map.copyOf(books);
      screens = Map.copyOf(screens);
      bulletins = Map.copyOf(bulletins);
      stamps = Set.copyOf(stamps);
      affected = Set.copyOf(affected);
      conflicts = Set.copyOf(conflicts);
    }

    public boolean allowed(boolean admin) {
      return conflicts.isEmpty() && (!external || admin);
    }
  }

  /** 改码生成的值必须能直接用作命令、换线和运行计划书中的一个独立代码。 */
  public static boolean valid(String code) {
    return code != null && CODE.matcher(code).matches() && !code.equalsIgnoreCase("all");
  }

  /** 按实际层级与 UUID 重新读源对象。带冒号的线路过滤和换线动作要求运营商代码无歧义。 */
  public Plan preview(UUID lineId, Optional<UUID> routeId, String code) {
    if (!valid(code)) {
      throw new IllegalArgumentException("无效代码");
    }
    Line line = db.lines().findById(lineId).orElseThrow();
    Operator op = db.operators().findById(line.operatorId()).orElseThrow();
    String company = db.companies().findById(op.companyId()).orElseThrow().code();
    Optional<Route> route =
        routeId.map(
            id ->
                db.routes()
                    .findById(id)
                    .filter(r -> r.lineId().equals(lineId) && r.bookSource().isEmpty())
                    .orElseThrow());
    Target t = new Target(company, op, line, route, code);
    Set<String> conflicts = new HashSet<>();
    var index = OperatorCodeIndex.load(db);
    if (!op.equals(index.unique().get(Operator.codeKey(op.code())))) {
      conflicts.add(op.code());
    }
    var lines = db.lines().listAll();
    var all = db.routes().listAll();
    var lineOwners = lines.stream().collect(Collectors.toMap(Line::id, Line::operatorId));
    var owners = index.all().stream().collect(Collectors.toMap(Operator::id, Operator::companyId));
    var siblings =
        t.isLine()
            ? lines.stream().filter(l -> l.operatorId().equals(op.id())).map(Line::code).toList()
            : all.stream().filter(r -> r.lineId().equals(lineId)).map(Route::code).toList();
    if (siblings.stream().anyMatch(code::equalsIgnoreCase)
        || siblings.stream().filter(t.before()::equalsIgnoreCase).count() != 1) {
      conflicts.add(t.path() + " → " + code);
    }
    Set<UUID> affected = new HashSet<>();
    Map<Route, Route> routes = new HashMap<>();
    for (var r : all) {
      boolean selected = routeId.filter(r.id()::equals).isPresent();
      if (selected || t.isLine() && r.lineId().equals(lineId)) {
        affected.add(r.id());
      }
      var metadata = new HashMap<>(r.metadata());
      for (String key :
          List.of(
              TimetableRouteMetadata.KEY_CREATE_ROUTE, TimetableRouteMetadata.KEY_RETURN_ROUTE)) {
        TimetableRouteMetadata.read(metadata, key)
            .ifPresent(
                ref -> {
                  String replacement = t.access(ref);
                  if (!ref.format().equals(replacement)) {
                    metadata.put(key, replacement);
                  }
                });
      }
      if (selected || !metadata.equals(r.metadata())) {
        routes.put(r, copy(r, selected ? code : r.code(), metadata, r.updatedAt()));
        affected.add(r.id());
      }
    }
    Map<RouteStop, RouteStop> stops = new HashMap<>();
    Map<PidsScreen, PidsScreen> screens = new HashMap<>();
    Map<PidsBulletin, PidsBulletin> bulletins = new HashMap<>();
    Set<OperatorHistoryRepository.Change> stamps = Set.of();
    Optional<AchievementLineRename> achievements = Optional.empty();
    if (t.isLine()) {
      for (var stop : db.routeStops().listAll()) {
        var notes =
            stop.notes()
                .map(
                    text ->
                        RouteStopDirectives.mapChangeLines(
                            text,
                            (operator, old) ->
                                op.code().equalsIgnoreCase(operator)
                                        && old.equalsIgnoreCase(line.code())
                                    ? code
                                    : old));
        if (notes.equals(stop.notes())) {
          continue;
        }
        stops.put(
            stop,
            new RouteStop(
                stop.routeId(),
                stop.sequence(),
                stop.stationId(),
                stop.waypointNodeId(),
                stop.dwellSeconds(),
                stop.passType(),
                notes));
        affected.add(stop.routeId());
      }
      for (var screen : db.pidsScreens().listAll()) {
        boolean own = screen.operatorCode().filter(op.code()::equalsIgnoreCase).isPresent();
        var filters =
            screen.lines().stream().map(raw -> t.filter(raw, own)).collect(Collectors.toSet());
        if (filters.size() != screen.lines().size()) {
          conflicts.add("PIDS " + screen.id());
        }
        if (!filters.equals(screen.lines())) {
          screens.put(
              screen,
              screen.withBinding(
                  screen.station(), screen.platforms(), filters, screen.updatedAt()));
        }
      }
      for (var b : db.pidsBulletins().listAll()) {
        if (!b.companyId().equals(op.companyId())
            || !b.operatorCode().equalsIgnoreCase(op.code())) {
          continue;
        }
        var filters =
            b.lines().stream()
                .map(v -> v.equalsIgnoreCase(line.code()) ? code.toUpperCase(Locale.ROOT) : v)
                .collect(Collectors.toSet());
        if (filters.size() != b.lines().size()) {
          conflicts.add("PIDS " + b.id());
        }
        if (!filters.equals(b.lines())) {
          bulletins.put(
              b,
              b.edited(
                  b.stations(),
                  filters,
                  b.level(),
                  b.title(),
                  b.body(),
                  b.startsAt(),
                  b.endsAt(),
                  b.updatedAt()));
        }
      }
      stamps =
          db.operatorHistory()
              .preview(
                  raw -> OperatorHistoryRename.mapStamps(raw, List.of("lines"), t::stamp),
                  UnaryOperator.identity());
      achievements = folder.flatMap(f -> AchievementLineRename.preview(f, t::qualified));
    }
    var books = books(t, all, lineOwners, conflicts);
    var tables = tables(t, affected);
    boolean external =
        new PidsOperatorRename(op, op.code(), index).involvesOtherCompany(screens.keySet())
            || all.stream()
                .filter(r -> affected.contains(r.id()))
                .anyMatch(r -> !op.companyId().equals(owners.get(lineOwners.get(r.lineId()))))
            || tables.keySet().stream()
                .anyMatch(table -> !op.companyId().equals(owners.get(table.operatorId())));
    return new Plan(
        t,
        routes,
        stops,
        tables,
        books,
        screens,
        bulletins,
        stamps,
        achievements,
        affected,
        external,
        conflicts);
  }

  /** 组键用线路前缀定位，定点只存裸交路码。新旧任一代码跨线路重名时，不猜测定点属于哪条交路。 */
  private Map<TimetablePlan, TimetablePlan> books(
      Target t, List<Route> routes, Map<UUID, UUID> owners, Set<String> conflicts) {
    Map<TimetablePlan, TimetablePlan> result = new HashMap<>();
    boolean ambiguous =
        !t.isLine()
            && routes.stream()
                .filter(
                    r ->
                        t.operator().id().equals(owners.get(r.lineId()))
                            && !r.lineId().equals(t.line().id())
                            && r.bookSource().isEmpty())
                .anyMatch(
                    r ->
                        r.code().equalsIgnoreCase(t.before())
                            || r.code().equalsIgnoreCase(t.code()));
    for (var book : db.timetablePlans().listByOperator(t.operator().id())) {
      String label = book.code();
      UnaryOperator<String> rename =
          value -> {
            if (value.equals(t.code()) || ambiguous && value.equals(t.before())) {
              conflicts.add(label);
            }
            return value.equals(t.before()) ? t.code() : value;
          };
      String body =
          TimetablePlanBook.mapCodes(
              book.body(),
              t.isLine() ? rename : UnaryOperator.identity(),
              t.isLine() ? UnaryOperator.identity() : rename);
      if (!body.equals(book.body())) {
        if (!TimetablePlanBook.parse(body).ok()) {
          conflicts.add(label);
        }
        result.put(
            book,
            new TimetablePlan(
                book.id(),
                book.operatorId(),
                book.code(),
                book.name(),
                body,
                book.createdAt(),
                book.updatedAt()));
      }
    }
    return result;
  }

  /** 已发布表按基础交路 UUID 命中车型变体，保留车次键和交路组，不按编号前缀匹配。 */
  private Map<TimetableNodes, TimetableNodes> tables(Target t, Set<UUID> affected) {
    Map<TimetableNodes, TimetableNodes> result = new HashMap<>();
    var tables = db.timetables().listNodes();
    if (t.isLine()) {
      var owners =
          tables.stream().collect(Collectors.toMap(TimetableNodes::id, TimetableNodes::operatorId));
      for (var table : tables) {
        Map<UUID, String> neighbors = new HashMap<>(table.neighbors());
        neighbors.replaceAll(
            (id, path) -> {
              String[] parts = path.split("/", -1);
              if (parts.length == 4
                  && parts[0].equals(t.company())
                  && parts[1].equalsIgnoreCase(t.operator().code())
                  && parts[2].equals(t.line().code())
                  && t.operator().id().equals(owners.getOrDefault(id, t.operator().id()))) {
                parts[2] = t.code();
                return String.join("/", parts);
              }
              return path;
            });
        if (!neighbors.equals(table.neighbors())) {
          result.put(
              table,
              new TimetableNodes(
                  table.id(),
                  table.operatorId(),
                  table.status(),
                  table.routes(),
                  table.duties(),
                  table.platforms(),
                  neighbors));
        }
      }
      return result;
    }
    UUID id = t.route().orElseThrow().id();
    for (var table : tables) {
      if (table.routes().stream().noneMatch(r -> id.equals(r.baseRouteId()))) {
        continue;
      }
      var plans =
          table.routes().stream()
              .map(
                  r -> {
                    if (!id.equals(r.baseRouteId())) {
                      return r;
                    }
                    affected.add(r.routeId());
                    return new TimetableRoutePlan(
                        r.routeId(),
                        t.code(),
                        r.kind(),
                        r.weight(),
                        r.stops(),
                        r.originNodeId(),
                        r.terminalNodeId(),
                        r.depotNodeId(),
                        r.notes(),
                        r.external(),
                        r.consist());
                  })
              .toList();
      result.put(
          table,
          new TimetableNodes(
              table.id(),
              table.operatorId(),
              table.status(),
              plans,
              table.duties(),
              table.platforms(),
              table.neighbors()));
    }
    return result;
  }

  private static Route copy(Route r, String code, Map<String, Object> meta, Instant time) {
    return new Route(
        r.id(),
        code,
        r.lineId(),
        r.name(),
        r.secondaryName(),
        r.patternType(),
        r.operationType(),
        r.distanceMeters(),
        r.runtimeSeconds(),
        meta,
        r.createdAt(),
        time);
  }

  /** 同一事务内复核并批量改引用。成就文件在最后写入，提交失败时恢复文件原文。 */
  public void commit(Plan plan, boolean admin) {
    var target = plan.target();
    var line = target.line();
    var written = new AtomicBoolean();
    try {
      db.transactionManager()
          .execute(
              () -> {
                if (!plan.allowed(admin)
                    || !plan.equals(
                        preview(line.id(), target.route().map(Route::id), target.code()))) {
                  throw new StorageException("改码清单已失效");
                }
                Instant now = Instant.now();
                if (target.isLine()) {
                  db.lines()
                      .save(
                          new Line(
                              line.id(),
                              target.code(),
                              line.operatorId(),
                              line.name(),
                              line.secondaryName(),
                              line.serviceType(),
                              line.color(),
                              line.status(),
                              line.spawnFreqBaselineSec(),
                              line.metadata(),
                              line.createdAt(),
                              now));
                }
                for (var route : plan.routes().values()) {
                  db.routes().save(copy(route, route.code(), route.metadata(), now));
                }
                db.routeStops().updateReferences(plan.stops().values());
                plan.screens().values().forEach(db.pidsScreens()::save);
                plan.bulletins().values().forEach(db.pidsBulletins()::save);
                db.timetables().renameNodes(plan.tables());
                for (var book : plan.books().values()) {
                  db.timetablePlans()
                      .save(
                          new TimetablePlan(
                              book.id(),
                              book.operatorId(),
                              book.code(),
                              book.name(),
                              book.body(),
                              book.createdAt(),
                              now));
                }
                if (!plan.stamps().isEmpty()) {
                  db.operatorHistory().apply(plan.stamps());
                }
                plan.achievements()
                    .ifPresent(
                        file -> {
                          file.write(false);
                          written.set(true);
                        });
                return true;
              });
    } catch (RuntimeException ex) {
      if (written.get()) {
        try {
          plan.achievements().orElseThrow().write(true);
        } catch (RuntimeException restore) {
          ex.addSuppressed(restore);
        }
      }
      throw ex;
    }
  }
}
