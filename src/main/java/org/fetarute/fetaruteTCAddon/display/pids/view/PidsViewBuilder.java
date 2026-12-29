package org.fetarute.fetaruteTCAddon.display.pids.view;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.fetarute.fetaruteTCAddon.api.graph.GraphApi;
import org.fetarute.fetaruteTCAddon.api.route.RouteApi;
import org.fetarute.fetaruteTCAddon.display.Lateness;
import org.fetarute.fetaruteTCAddon.display.pids.PidsPlatformNode;
import org.fetarute.fetaruteTCAddon.display.pids.PidsPlatformSelection;
import org.fetarute.fetaruteTCAddon.display.pids.PidsRow;
import org.fetarute.fetaruteTCAddon.display.pids.PidsSnapshot;
import org.fetarute.fetaruteTCAddon.display.pids.PidsStationKey;
import org.fetarute.fetaruteTCAddon.display.pids.render.PidsTheme;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Arrival;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.ArrivalMode;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Badge;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Destination;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Label;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Names;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.PlatformCell;
import org.fetarute.fetaruteTCAddon.display.pids.view.PidsView.Tone;

/**
 * 由快照算出一块屏幕的 {@link PidsView}：按站台过滤、解析名称与颜色、决定每行的状态词。
 *
 * <p>纯函数，依赖只有名称目录与文案。状态词口径：
 *
 * <ul>
 *   <li>取消：色牌与站台空心，终点划掉，到站写“取消”（红）。只在计划到达之前列出；正在进站、停靠中的车排在它前面；行数不够时真会来的车优先， 取消行只占剩下的行
 *   <li>回库：色牌空心写“—”，终点写“回库”，不显示时间
 *   <li>停靠中、进站、即将通过：到站格反白
 *   <li>通过：终点用次要色，状态写“通过”，优先于晚点
 *   <li>计划（未出票）：分钟数与“计划”框用次要色
 *   <li>晚点：按表运行时才显示状态；不足 1 分为准点，5 分以上为严重晚点（红），其余为晚点（琥珀）
 *   <li>站台待定：有站台列的屏，站台方块空心写“-”；没有站台列的单站台屏，候选里有本站台就列出， 状态写“站台待定”（琥珀），不显示“进站”
 *   <li>站台变更：站台方块用琥珀色，状态写“站台变更”（琥珀），进站、停靠中照旧反白；原定停本站台、改去别处的车仍在本站台的屏上列出， 状态写“改至 N 站台”（琥珀），不写“进站”
 * </ul>
 *
 * <p>空位页（{@link #vacancy}）：首行是可以上车的运行中列车（不是还没开出、通过、本站终到或回库）且读得到载客时，给出各节车有多满与空位数。
 *
 * <p>车厢页时段（{@link #carPage}）依次取分行页（含刚在本站拆开以后的一张）、联挂页（{@link #join}）、空位页。
 *
 * <p>备注（末班车、直通、经由，见 {@link PidsRemarks}）只在显示要求轮到备注时写进终点，渲染器把英文那一格换成备注。
 *
 * <p>2×1 停站屏（{@link #stopList}）：本屏站台下一班可以上车的列车往后停哪些站，直通与经由与备注同一口径。
 */
public final class PidsViewBuilder {

  /** 屏幕时钟与计划时刻的写法。 */
  static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");

  /** 屏幕上写的当前时间（{@code HH:mm}）。 */
  public static String clock(Instant now, ZoneId zone) {
    return CLOCK.format(now.atZone(zone));
  }

  /** 回库车色牌上的代码。 */
  private static final String OUT_OF_SERVICE_CODE = "—";

  /** 在座达到一半算座位较少，达到八成算座位紧张。 */
  private static final double HALF = 0.5;

  private static final double CROWDED = 0.8;

  /** 2×1 停站屏每站最多画几条可换乘线路的小方块。 */
  private static final int MAX_TRANSFERS = 3;

  /** 屏幕“向右”与行车方向的夹角余弦至少这么大才算屏幕顺着轨道，否则说不清车头朝哪一侧。 */
  private static final double ALONG_TRACK = 0.5;

  private final PidsDirectory directory;
  private final PidsVocabulary vocabulary;
  private final PidsRemarks remarks;

  public PidsViewBuilder(PidsDirectory directory, PidsVocabulary vocabulary) {
    this.directory = Objects.requireNonNull(directory, "directory");
    this.vocabulary = Objects.requireNonNull(vocabulary, "vocabulary");
    this.remarks = new PidsRemarks(directory, vocabulary);
  }

  /**
   * 一块屏幕的显示要求。
   *
   * @param snapshot 车站快照
   * @param now 当前时刻
   * @param zone 时钟时区（服务器时区）
   * @param theme 配色
   * @param platforms 只显示这些站台；为空表示全部
   * @param platformLabels 站台号方块里写的站台；车站统屏为空
   * @param capacity 布局最多显示的行数
   * @param platformColumn 到发表有站台列
   * @param placement 屏幕在世界里的朝向；不知道时为空，空位页车头画在左侧、不画前进方向
   * @param remarks 此刻轮到备注：有备注的行把英文那一格换成备注
   * @param calls 叫车：本屏此刻能不能叫车、哪些车是叫来的
   */
  public record Request(
      PidsSnapshot snapshot,
      Instant now,
      ZoneId zone,
      PidsTheme theme,
      Set<String> platforms,
      List<String> platformLabels,
      int capacity,
      boolean platformColumn,
      Optional<Placement> placement,
      boolean remarks,
      Calls calls) {

    public Request {
      Objects.requireNonNull(snapshot, "snapshot");
      Objects.requireNonNull(now, "now");
      Objects.requireNonNull(zone, "zone");
      Objects.requireNonNull(theme, "theme");
      platforms = Set.copyOf(platforms);
      platformLabels = List.copyOf(platformLabels);
      placement = placement == null ? Optional.empty() : placement;
      calls = calls == null ? Calls.NONE : calls;
    }

    /** 不看叫车。 */
    public Request(
        PidsSnapshot snapshot,
        Instant now,
        ZoneId zone,
        PidsTheme theme,
        Set<String> platforms,
        List<String> platformLabels,
        int capacity,
        boolean platformColumn,
        Optional<Placement> placement,
        boolean remarks) {
      this(
          snapshot,
          now,
          zone,
          theme,
          platforms,
          platformLabels,
          capacity,
          platformColumn,
          placement,
          remarks,
          Calls.NONE);
    }

    /** 改台、候选股道、进站状态都按本场的裸号判断，未选中的场不参与合并。 */
    Optional<Request> forMember(PidsSnapshot member) {
      return PidsPlatformSelection.selectedAt(platforms, member.station())
          .map(
              local ->
                  new Request(
                      member,
                      now,
                      zone,
                      theme,
                      local,
                      platformLabels,
                      capacity,
                      platformColumn,
                      placement,
                      remarks,
                      calls));
    }

    /** 同一要求，但不轮到备注（只取色牌、终点、到站的页用，免得备注轮换让内容标识跟着变）。 */
    Request withoutRemarks() {
      return new Request(
          snapshot,
          now,
          zone,
          theme,
          platforms,
          platformLabels,
          capacity,
          platformColumn,
          placement,
          false,
          calls);
    }

    /** 不轮到备注。 */
    public Request(
        PidsSnapshot snapshot,
        Instant now,
        ZoneId zone,
        PidsTheme theme,
        Set<String> platforms,
        List<String> platformLabels,
        int capacity,
        boolean platformColumn,
        Optional<Placement> placement) {
      this(
          snapshot,
          now,
          zone,
          theme,
          platforms,
          platformLabels,
          capacity,
          platformColumn,
          placement,
          false);
    }

    /** 不知道屏幕位置。 */
    public Request(
        PidsSnapshot snapshot,
        Instant now,
        ZoneId zone,
        PidsTheme theme,
        Set<String> platforms,
        List<String> platformLabels,
        int capacity,
        boolean platformColumn) {
      this(
          snapshot,
          now,
          zone,
          theme,
          platforms,
          platformLabels,
          capacity,
          platformColumn,
          Optional.empty(),
          false);
    }
  }

  /**
   * 叫车相关的显示。
   *
   * @param hint 本屏此刻能不能叫车（能叫时空行写“可右键本屏叫车”）：要写空行时才问，屏上排满了班次就不问——判定要排车源，不便宜
   * @param calledTrains 叫来的车（列车名）：状态格写“叫车”
   * @param extraTrains 管理员加开的车（列车名）：状态格写“加开”
   */
  public record Calls(BooleanSupplier hint, Set<String> calledTrains, Set<String> extraTrains) {

    public static final Calls NONE = new Calls(false, Set.of());

    public Calls {
      hint = hint == null ? () -> false : hint;
      calledTrains = calledTrains == null ? Set.of() : Set.copyOf(calledTrains);
      extraTrains = extraTrains == null ? Set.of() : Set.copyOf(extraTrains);
    }

    /** 没有加开的车。 */
    public Calls(BooleanSupplier hint, Set<String> calledTrains) {
      this(hint, calledTrains, Set.of());
    }

    /**
     * @param callable 本屏此刻能叫车
     */
    public Calls(boolean callable, Set<String> calledTrains) {
      this(() -> callable, calledTrains, Set.of());
    }

    /** 本屏此刻能叫车。 */
    public boolean callable() {
      return hint.getAsBoolean();
    }
  }

  /**
   * 屏幕在世界里的朝向，用来让空位页的车头朝向对上现场。
   *
   * @param worldId 世界
   * @param rightX 站在屏幕前看去“向右”的 x 分量
   * @param rightZ 同上，z 分量
   */
  public record Placement(UUID worldId, int rightX, int rightZ) {

    public Placement {
      Objects.requireNonNull(worldId, "worldId");
    }
  }

  /** 将两股道投影到观看者右轴。缺少站牌坐标时按站台号稳定排列，背面反序。 */
  public List<Request> sides(
      Request request, java.util.function.Function<String, Calls> callsByTrack) {
    var station = request.snapshot().station();
    var placement = request.placement().orElseThrow();
    var tracks = new ArrayList<>(request.platformLabels());
    if (tracks.size() == 2) {
      var positions =
          tracks.stream()
              .map(
                  track ->
                      directory
                          .nodePosition(
                              placement.worldId(),
                              station.operatorCode() + ":S:" + station.stationCode() + ":" + track)
                          .map(at -> at.x() * placement.rightX() + at.z() * placement.rightZ()))
              .toList();
      double delta =
          positions
              .get(1)
              .flatMap(right -> positions.get(0).map(left -> (double) (right - left)))
              .orElse(0.0);
      if (delta < 0 || (delta == 0 && placement.rightX() + placement.rightZ() < 0)) {
        java.util.Collections.reverse(tracks);
      }
    }
    return tracks.stream()
        .limit(2)
        .map(
            track -> {
              var snapshot = request.snapshot();
              var rows =
                  live(request)
                      .filter(r -> !r.platformPending() && track.equals(r.platform()))
                      .toList();
              return new Request(
                  new PidsSnapshot(station, snapshot.takenAt(), rows),
                  request.now(),
                  request.zone(),
                  request.theme(),
                  Set.of(track),
                  List.of(track),
                  2,
                  false,
                  request.placement(),
                  request.remarks(),
                  callsByTrack.apply(track));
            })
        .toList();
  }

  /** 竖屏分页始终保留同一可乘班次，后续页也不拿取消班次替代它。 */
  public Optional<PidsView.Row> stopLead(Request request) {
    var rows = platformRows(request);
    int index = nextIndex(rows);
    return index < 0 ? Optional.empty() : Optional.of(row(rows.get(index), request));
  }

  /** 车厢副页跳过已改站台的车，确保时间与编组属于同一班。 */
  public Optional<PidsView.Row> carLead(Request request) {
    return firstRideable(request, shown(request)).map(train -> row(train, request));
  }

  /** 只有真正驶入该站台的首班客车才能触发进站画面。 */
  public boolean arriving(Request request) {
    return shown(request).stream()
        .findFirst()
        .filter(PidsRow::rideable)
        .filter(
            row ->
                !row.platformPending()
                    && !row.movedAwayFrom(request.platforms())
                    && row.status() == PidsRow.Status.ARRIVING)
        .isPresent();
  }

  /** 构建视图。 */
  public PidsView build(Request request) {
    return build(request, OptionalLong.empty());
  }

  /** 仅对声明分页的到发表取当前窗口。先筛选再分页，避免空页；只为当前页查站名和生成文案。 */
  public PidsView build(Request request, OptionalLong round) {
    return build(request, round, false);
  }

  /** 宽屏可单独查询首班的第一个经由站，不受备注轮换时相影响。 */
  public PidsView build(Request request, OptionalLong round, boolean withVia) {
    return build(request, round, withVia, Optional.empty());
  }

  /** 组内逐站的实时快照。成员顺序也是同一到达时刻的显示顺序。 */
  public record GroupBoard(PidsDirectory.StationGroup group, List<PidsSnapshot> boards) {
    public GroupBoard {
      boards = List.copyOf(boards);
    }
  }

  /** 仅在到发表排序和分页期间携带来源，避免改写叫车与广播共享的单站快照。 */
  private record Departure(Request request, PidsRow row) {
    PidsStationKey station() {
      return request.snapshot().station();
    }

    PidsPlatformNode platformKey() {
      return new PidsPlatformNode(station(), row.platform());
    }

    boolean cancelled() {
      return PidsViewBuilder.cancelled(row);
    }
  }

  /** 合屏共用同一套筛选、分页和行排版，标题用组名，分别保留线路和停靠站的归属。 */
  public PidsView build(
      Request request, OptionalLong round, boolean withVia, Optional<GroupBoard> group) {
    int capacity = request.capacity();
    boolean paged = round.isPresent() && capacity > 0;
    var departures =
        group
            .map(
                board ->
                    board.boards().stream()
                        .flatMap(snapshot -> request.forMember(snapshot).stream())
                        .flatMap(PidsViewBuilder::filtered)
                        .sorted(Comparator.comparing(item -> item.row().expectedAt())))
            .orElseGet(() -> filtered(request));
    var ordered = atPlatformFirst(departures.toList());
    var all = paged ? ordered : fit(ordered, capacity, Departure::cancelled);
    int pages = paged ? Math.max(1, (all.size() + capacity - 1) / capacity) : 1;
    int index = Math.floorMod(round.orElse(0L), pages);
    int from = index * capacity;
    var shownRows = paged ? all.subList(from, Math.min(from + capacity, all.size())) : all;
    List<PidsView.Row> rows =
        shownRows.stream()
            .map(
                item ->
                    row(
                        item.row(),
                        item.request(),
                        group.map(board -> board.group().owner(item.station()))))
            .toList();
    if (withVia && !shownRows.isEmpty()) {
      var first = shownRows.get(0).row();
      var via =
          remarks
              .journey(first)
              .flatMap(trip -> remarks.via(first, trip).stream().findFirst())
              .map(
                  id -> {
                    var station = stationNames(id, PidsRemarks.code(id));
                    var tag = vocabulary.stopListLabels().via();
                    return new Names(
                        tag.primary() + " " + station.primary(),
                        station.secondary().isBlank()
                            ? ""
                            : tag.secondary() + " " + station.secondary());
                  });
      if (via.isPresent()) {
        var lead = rows.get(0);
        rows = new ArrayList<>(rows);
        rows.set(
            0,
            new PidsView.Row(
                lead.badge(),
                lead.destination(),
                lead.platform(),
                lead.arrival(),
                lead.departure(),
                via,
                lead.terminating()));
      }
    }
    // 排车源开销较大，整屏排满时不问。经典表格与紧凑布局共用同一次判定。
    Optional<Names> hint =
        all.size() < capacity && request.calls().callable()
            ? Optional.of(vocabulary.callHint())
            : Optional.empty();
    return new PidsView(
        request.theme(),
        CLOCK.format(request.now().atZone(request.zone())),
        request.platformLabels(),
        group
            .map(board -> board.group().name())
            .or(
                () ->
                    Optional.of(
                        stationNames(
                            request.snapshot().station().toString(),
                            request.snapshot().station().stationCode()))),
        directory.linesServing(request.snapshot().station()),
        bandColors(request, rows),
        rows,
        vocabulary.labels(),
        emptyMessages(hint, all),
        index + 1,
        pages,
        hint);
  }

  /**
   * 到发表空行写的话：不开放叫车时只写“暂无后续列车”；能叫车时，一班车都没有写“暂无后续列车”与叫车提示，后面还有车可乘时只写叫车提示（不改动已有班次），
   * 只剩终到、通过、回库的车时写“暂无后续列车，可右键本屏叫车”。
   */
  private List<Names> emptyMessages(Optional<Names> hint, List<Departure> shownRows) {
    if (hint.isEmpty()) {
      return List.of(vocabulary.labels().noMoreTrains());
    }
    if (shownRows.isEmpty()) {
      return List.of(vocabulary.labels().noMoreTrains(), hint.get());
    }
    if (shownRows.stream().anyMatch(item -> item.row().rideable())) {
      return List.of(hint.get());
    }
    return List.of(vocabulary.noMoreTrainsCall());
  }

  /** 本屏显示的行：按站台过滤，进站、停靠中的车排在取消行之前，至多布局行数（真会来的车优先）。 */
  private static List<PidsRow> shown(Request request) {
    return fit(
            atPlatformFirst(filtered(request).toList()), request.capacity(), Departure::cancelled)
        .stream()
        .map(Departure::row)
        .toList();
  }

  private static Stream<Departure> filtered(Request request) {
    return live(request)
        .filter(row -> request.platforms().isEmpty() || row.mayUse(request.platforms()))
        .map(row -> new Departure(request, row));
  }

  /** 快照里此刻还该显示的行：取消行到计划到达为止。快照有有效期，按显示时刻再筛一遍。 */
  private static Stream<PidsRow> live(Request request) {
    return request.snapshot().rows().stream()
        .filter(row -> !cancelled(row) || row.expectedAt().isAfter(request.now()));
  }

  /**
   * 正在进站或停靠的车排在它之前、同一站台的取消行前面：首行留给站台上真有的车，取消行接在其后，其余照旧按时间。
   *
   * <p>只挪同一站台的取消行：统屏上别的站台有车进站，不打乱这个站台按时间排的取消行。
   */
  private static List<Departure> atPlatformFirst(List<Departure> rows) {
    Map<PidsPlatformNode, Integer> lastAt = new HashMap<>();
    for (int i = 0; i < rows.size(); i++) {
      if (atPlatform(rows.get(i).row())) {
        lastAt.put(rows.get(i).platformKey(), i);
      }
    }
    if (lastAt.isEmpty()) {
      return rows;
    }
    List<Departure> out = new ArrayList<>(rows.size());
    Map<PidsPlatformNode, List<Departure>> held = new HashMap<>();
    for (int i = 0; i < rows.size(); i++) {
      var row = rows.get(i);
      var key = row.platformKey();
      Integer last = lastAt.get(key);
      if (row.cancelled() && last != null && i < last) {
        held.computeIfAbsent(key, ignored -> new ArrayList<>()).add(row);
        continue;
      }
      out.add(row);
      if (last != null && i == last) {
        out.addAll(held.getOrDefault(key, List.of()));
      }
    }
    return out;
  }

  /** 至多 {@code limit} 行，真会来的车优先：取消行只占真车用剩的行（按先后取），保持原来的顺序。 */
  private static <T> List<T> fit(List<T> rows, int limit, Predicate<T> cancelled) {
    int real = (int) Math.min(rows.stream().filter(row -> !cancelled.test(row)).count(), limit);
    int spare = Math.max(0, limit - real);
    List<T> out = new ArrayList<>();
    for (T row : rows) {
      if (real == 0 && spare == 0) {
        break;
      }
      if (!cancelled.test(row) && real > 0) {
        out.add(row);
        real--;
      } else if (cancelled.test(row) && spare > 0) {
        out.add(row);
        spare--;
      }
    }
    return out;
  }

  private static boolean cancelled(PidsRow row) {
    return row.status() == PidsRow.Status.CANCELLED;
  }

  /** 真车正在进站或停靠。 */
  private static boolean atPlatform(PidsRow row) {
    return !cancelled(row)
        && (row.status() == PidsRow.Status.ARRIVING || row.status() == PidsRow.Status.BOARDING);
  }

  /**
   * 空位页：本屏下一班真会来的列车（改去别的站台的不算）是可以上车的运行中列车、且读得到载客（全车有座位）时才有。 色牌、终点、到站与主页上这一行相同，色带与主页相同。
   *
   * <p>屏幕朝向已知时，按本站站台节点处的行车方向定车头朝屏幕哪一侧。
   *
   * @param request 与主页相同的显示要求
   * @return 空位页；没有可显示的空位时为空，轮播跳过这一页
   */
  public Optional<PidsVacancyView> vacancy(Request request) {
    return vacancy(request, shown(request));
  }

  private Optional<PidsVacancyView> vacancy(Request request, List<PidsRow> shown) {
    Optional<PidsRow> found = vacancyRow(request, shown);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    PidsRow next = found.get();
    PidsView.Row view = row(next, request);
    List<PidsView.Row> rows = shown.stream().map(row -> row(row, request)).toList();
    return Optional.of(
        new PidsVacancyView(
            request.theme(),
            view.badge(),
            view.destination().names(),
            view.arrival(),
            next.cars().stream().map(PidsViewBuilder::car).toList(),
            request
                .placement()
                .flatMap(placement -> front(next, request.snapshot().station(), placement)),
            vocabulary.vacancyLabels(),
            bandColors(request, rows)));
  }

  /**
   * 分行页：本屏下一班真会来的列车（改去别的站台的不算）乘客能上、在本站或前方某站分行时才有；还没开出的一班按表预告，不等车开出来。
   * 色牌与到站与主页上这一行相同，车头朝向与空位页相同，色带与主页相同。
   *
   * @param request 与主页相同的显示要求
   * @return 分行页；不分行时为空
   */
  public Optional<PidsDivisionView> division(Request request) {
    return division(request, shown(request));
  }

  private Optional<PidsDivisionView> division(Request request, List<PidsRow> shown) {
    Optional<PidsRow> found = divisionRow(request, shown);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    PidsRow next = found.get();
    Optional<PidsRow.Division> divided = next.dividedHere();
    if (divided.isPresent()) {
      return Optional.of(divided(request, shown, next, divided.get()));
    }
    PidsRow.Division division = next.dividing().orElseThrow();
    PidsView.Row view = row(next, request);
    List<PidsView.Row> rows = shown.stream().map(row -> row(row, request)).toList();
    Optional<Names> station =
        next.dividesHere()
            ? Optional.empty()
            : Optional.of(
                stationNames(division.stationId(), PidsRemarks.code(division.stationId())));
    List<PidsDivisionView.Segment> segments = new ArrayList<>();
    for (int i = 0; i < division.parts().size(); i++) {
      PidsRow.Division.Part part = division.parts().get(i);
      Optional<Names> destination =
          part.destinationId().map(id -> stationNames(id, PidsRemarks.code(id)));
      segments.add(
          new PidsDivisionView.Segment(
              part.cars(),
              vocabulary.divisionSegment(i == 0, part.cars(), destination, station),
              part.detached() ? PidsDivisionView.Style.HOLLOW : PidsDivisionView.Style.SOLID,
              false,
              destination));
    }
    return Optional.of(
        new PidsDivisionView(
            request.theme(),
            view.badge(),
            vocabulary.divisionTitle(station),
            view.arrival(),
            segments,
            request
                .placement()
                .flatMap(placement -> front(next, request.snapshot().station(), placement)),
            vocabulary.labels().minutes(),
            bandColors(request, rows)));
  }

  /**
   * 拆开以后的车厢页：这一行是刚在本站解下、接着载客的一段，另一段还停在站台上。两段之间留空；本列车实心，写“开往 X，即将发车”；另一段不再载客时灰色虚线，写“不载客，请勿上车”，
   * 仍载客时空心，写它开往哪里。
   *
   * <p>车头朝向：解下的一段在车头一侧时顺着它接着跑的方向；在车尾一侧时它要倒着开走（留下的一段还挡在前面），原来的车头在它行进方向的另一侧。
   */
  private PidsDivisionView divided(
      Request request, List<PidsRow> shown, PidsRow next, PidsRow.Division division) {
    PidsView.Row view = row(next, request);
    List<PidsView.Row> rows = shown.stream().map(row -> row(row, request)).toList();
    Names title = view.destination().names();
    List<PidsDivisionView.Segment> segments = new ArrayList<>();
    for (int i = 0; i < division.parts().size(); i++) {
      PidsRow.Division.Part part = division.parts().get(i);
      Optional<Names> destination =
          part.destinationId().map(id -> stationNames(id, PidsRemarks.code(id)));
      if (part.detached()) {
        Names to = destination.orElse(view.destination().names());
        title = vocabulary.dividedTitle(i == 0, part.cars(), to);
        segments.add(
            new PidsDivisionView.Segment(
                part.cars(),
                vocabulary.dividedDeparting(to),
                PidsDivisionView.Style.SOLID,
                i > 0,
                Optional.of(to)));
      } else if (destination.isPresent()) {
        segments.add(
            new PidsDivisionView.Segment(
                part.cars(),
                vocabulary.divisionSegment(i == 0, part.cars(), destination, Optional.empty()),
                PidsDivisionView.Style.HOLLOW,
                i > 0,
                destination));
      } else {
        segments.add(
            new PidsDivisionView.Segment(
                part.cars(),
                vocabulary.dividedNotInService(),
                PidsDivisionView.Style.INACTIVE,
                i > 0));
      }
    }
    boolean detachedAtFront = division.detachedAtFront();
    return new PidsDivisionView(
        request.theme(),
        view.badge(),
        title,
        view.arrival(),
        segments,
        request
            .placement()
            .flatMap(placement -> front(next, request.snapshot().station(), placement))
            .map(front -> detachedAtFront ? front : opposite(front)),
        vocabulary.labels().minutes(),
        bandColors(request, rows));
  }

  private static PidsVacancyView.Front opposite(PidsVacancyView.Front front) {
    return front == PidsVacancyView.Front.LEFT
        ? PidsVacancyView.Front.RIGHT
        : PidsVacancyView.Front.LEFT;
  }

  /**
   * 联挂页：本屏下一班真会来的列车乘客能上（还没开出的按表预告），在前方站联挂（回程支线车）或就在本站联挂（主干）、两列车各几节都读得到时才有。与分行页同一几何。
   *
   * <p>前方站联挂：本列车实心，写“本列车 4 节，无需换乘”；要挂上的几节虚线，写“在 X 挂上 4 节”。本站联挂：已在站台的几节实心，还没到的几节虚线；标题写联挂以后一共几节、开往哪里。
   * 两列车谁接在谁的哪一头读不到，本列车画在车头一侧。
   *
   * @param request 与主页相同的显示要求
   * @return 联挂页；不联挂时为空
   */
  public Optional<PidsDivisionView> join(Request request) {
    return join(request, shown(request));
  }

  private Optional<PidsDivisionView> join(Request request, List<PidsRow> shown) {
    Optional<PidsRow> found = joinRow(request, shown);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    PidsRow next = found.get();
    PidsView.Row view = row(next, request);
    List<PidsView.Row> rows = shown.stream().map(row -> row(row, request)).toList();
    Optional<PidsRow.Joining> here = next.joiningHere();
    List<PidsDivisionView.Segment> segments = new ArrayList<>();
    Names title;
    if (here.isPresent()) {
      PidsRow.Joining joining = here.get();
      boolean ownArriving = joining.joiningStanding() && next.status() != PidsRow.Status.BOARDING;
      title =
          vocabulary.joinTitle(
              Optional.empty(),
              joining.ownCars() + joining.joiningCars(),
              view.destination().names());
      segments.add(
          new PidsDivisionView.Segment(
              joining.ownCars(),
              vocabulary.joinSegment(
                  ownArriving
                      ? PidsVocabulary.JoinPart.OWN_ARRIVING
                      : PidsVocabulary.JoinPart.OWN_HERE,
                  joining.ownCars(),
                  Optional.empty()),
              ownArriving ? PidsDivisionView.Style.DASHED : PidsDivisionView.Style.SOLID,
              false));
      segments.add(
          new PidsDivisionView.Segment(
              joining.joiningCars(),
              vocabulary.joinSegment(
                  joining.joiningStanding()
                      ? PidsVocabulary.JoinPart.STANDING
                      : PidsVocabulary.JoinPart.JOINING,
                  joining.joiningCars(),
                  Optional.empty()),
              joining.joiningStanding()
                  ? PidsDivisionView.Style.SOLID
                  : PidsDivisionView.Style.DASHED,
              false));
    } else {
      PidsRow.Joining joining = next.joiningAhead().orElseThrow();
      Names station = stationNames(joining.stationId(), PidsRemarks.code(joining.stationId()));
      title = vocabulary.joinTitle(Optional.of(station), 0, view.destination().names());
      segments.add(
          new PidsDivisionView.Segment(
              joining.ownCars(),
              vocabulary.joinSegment(
                  PidsVocabulary.JoinPart.OWN_AHEAD, joining.ownCars(), Optional.empty()),
              PidsDivisionView.Style.SOLID,
              false));
      segments.add(
          new PidsDivisionView.Segment(
              joining.joiningCars(),
              vocabulary.joinSegment(
                  PidsVocabulary.JoinPart.ADDED_AHEAD, joining.joiningCars(), Optional.of(station)),
              PidsDivisionView.Style.DASHED,
              false));
    }
    return Optional.of(
        new PidsDivisionView(
            request.theme(),
            view.badge(),
            title,
            view.arrival(),
            segments,
            request
                .placement()
                .flatMap(placement -> front(next, request.snapshot().station(), placement)),
            vocabulary.labels().minutes(),
            bandColors(request, rows)));
  }

  /** 本屏此刻有没有分行页（轮播据此让车厢页时段先放分行页）。只看那一行，不构建视图。 */
  public boolean hasDivision(Request request) {
    return divisionRow(request, shown(request)).isPresent();
  }

  /** 本屏此刻有没有车厢页（分行页、联挂页或空位页）：轮播据此决定副页能不能轮到车厢页。只看那一行，不构建视图。 */
  public boolean hasCarPage(Request request) {
    List<PidsRow> shown = shown(request);
    return divisionRow(request, shown).isPresent()
        || joinRow(request, shown).isPresent()
        || vacancyRow(request, shown).isPresent();
  }

  /**
   * 车厢页时段放的那一页：下一班要分行（或刚在本站拆开）时是分行页（乘客要按去向选车厢），其次是联挂页，否则是空位页。
   *
   * @return 分行页、联挂页或空位页；都没有时为空
   */
  public Optional<Object> carPage(Request request) {
    List<PidsRow> shown = shown(request);
    Optional<PidsDivisionView> division = division(request, shown).or(() -> join(request, shown));
    return division.isPresent()
        ? Optional.of(division.get())
        : vacancy(request, shown).map(Object.class::cast);
  }

  /** 分行页画的那一班：本屏首个真会来本站台的行，且乘客能上（还没开出的按表预告）、在本站或前方分行，或刚在本站拆开。 */
  private static Optional<PidsRow> divisionRow(Request request, List<PidsRow> shown) {
    return firstRideable(request, shown)
        .filter(row -> row.dividing().isPresent() || row.dividedHere().isPresent());
  }

  /** 联挂页画的那一班：本屏首个真会来本站台的行，且乘客能上（还没开出的按表预告）、在前方站或本站联挂、两列车各几节都读得到。 */
  private static Optional<PidsRow> joinRow(Request request, List<PidsRow> shown) {
    return firstRideable(request, shown)
        .filter(
            row ->
                row.joiningHere()
                    .or(() -> row.joiningAhead().filter(found -> !found.stationId().isBlank()))
                    .filter(PidsRow.Joining::carsKnown)
                    .isPresent());
  }

  /** 本屏首个真会来本站台的行（改去别的站台的不算），且是可以上车的运行中列车。 */
  private static Optional<PidsRow> firstBoardable(Request request, List<PidsRow> shown) {
    return shown.stream()
        .filter(row -> !row.movedAwayFrom(request.platforms()))
        .findFirst()
        .filter(PidsViewBuilder::boardable);
  }

  /** 本屏首个真会来本站台的行，且乘客能上（还没开出的也算）：分行页、联挂页按表预告，不等车开出来。 */
  private static Optional<PidsRow> firstRideable(Request request, List<PidsRow> shown) {
    return shown.stream()
        .filter(row -> !row.movedAwayFrom(request.platforms()))
        .findFirst()
        .filter(PidsRow::rideable);
  }

  /** 本屏此刻有没有空位页：轮播据此决定副页能不能轮到空位页。只看那一行，不构建视图。 */
  public boolean hasVacancy(Request request) {
    return vacancyRow(request, shown(request)).isPresent();
  }

  /**
   * 2×1 停站屏：本屏站台下一班可以上车的列车（不是取消、通过、本站终到或回库，改去别的站台的不算）往后停哪些站，到终点为止。
   *
   * <p>色牌、终点、多久到达与站台屏首行相同；要提醒的状态（站台待定、站台变更、晚点）另写一行。终点下面一行依次写：
   * 下一班之前本站台被取消、计划到达还没到的班次（终点与计划时刻；下一班已在进站或停靠时不写，这一行留给它自己），直通（换入的线路、从哪站起），第一个经由站。停站表上的经由站、换线站与备注同一口径
   * （{@link PidsRemarks}）。换线站之后的站按新线路着色，可换乘的线路不含列车所属的线路。
   *
   * @param request 显示要求；不看 {@code capacity}，按站台过滤后取第一班可以上车的
   * @return 第 0 页；合成器按布局每页行数与时钟翻页
   */
  public PidsStopListView stopList(Request request) {
    return stopList(request, true);
  }

  /**
   * 按停站屏布局生成首班和停站表。分页前就决定是否标出经由站，避免隐藏提示后仍少显示一站。
   *
   * @param request 站台与班次筛选条件，备注轮换仍控制联挂和分行的语言
   * @param showVia 关闭时不查询经由站，保留实际停站、直通和其他运营提示
   */
  public PidsStopListView stopList(Request request, boolean showVia) {
    List<PidsRow> here = platformRows(request);
    int index = nextIndex(here);
    Optional<PidsRow> next = index < 0 ? Optional.empty() : Optional.of(here.get(index));
    Optional<PidsRow> cancelled =
        next.filter(PidsViewBuilder::atPlatform).isPresent()
            ? Optional.empty()
            : here.stream()
                .filter(PidsViewBuilder::cancelled)
                .filter(row -> next.isEmpty() || !row.expectedAt().isAfter(next.get().expectedAt()))
                .findFirst();
    // 停站屏单独编排提示，不需要到发表替换终点译名的备注。
    List<PidsView.Row> rows =
        next.map(row -> List.of(row(row, request.withoutRemarks()))).orElse(List.of());
    return new PidsStopListView(
        request.theme(),
        CLOCK.format(request.now().atZone(request.zone())),
        request.platformLabels(),
        next.map(row -> train(row, rows.get(0), request, showVia)),
        cancelled.map(row -> cancelledNote(row, request)),
        0,
        vocabulary.stopListLabels(),
        bandColors(request, rows),
        request.calls().callable()
            ? Optional.of(Label.of(vocabulary.callHint(), Tone.NORMAL))
            : Optional.empty());
  }

  /**
   * 2×1 停站屏的后续列车页：本屏站台下一班可以上车的列车之后，可以上车的列车与取消的班次（通过、本站终到、回库的不列）。 放不下时可以上车的列车优先，取消的班次只占剩下的位置。
   *
   * <p>每班沿用站台屏一行的写法：色牌（取消时空心）、终点（取消时划掉）、多久到达与状态。
   *
   * @param request 显示要求；不看 {@code capacity}
   * @param limit 一页放得下几班
   * @return 没有下一班或下一班之后没有车时，列车为空，合成器跳过这一页
   */
  public PidsFollowingView following(Request request, int limit) {
    Request plain = request.withoutRemarks();
    List<PidsRow> here = platformRows(plain);
    int next = nextIndex(here);
    List<PidsView.Row> trains =
        fit(followingRows(here, next).toList(), Math.max(0, limit), PidsViewBuilder::cancelled)
            .stream()
            .map(row -> row(row, plain))
            .toList();
    List<PidsView.Row> bands = next < 0 ? List.of() : List.of(row(here.get(next), plain));
    return new PidsFollowingView(
        request.theme(),
        CLOCK.format(request.now().atZone(request.zone())),
        request.platformLabels(),
        trains,
        vocabulary.following(),
        vocabulary.labels().minutes(),
        bandColors(request, bands));
  }

  /** 本屏站台有没有后续列车页可放：下一班之后还有可以上车的列车或取消的班次。只看行，不构建视图。 */
  public boolean hasFollowing(Request request) {
    List<PidsRow> here = platformRows(request);
    return followingRows(here, nextIndex(here)).findAny().isPresent();
  }

  /**
   * 本屏站台停车的列车里有没有不同的停站方式：不同线路，或同一线路既有快速又有各停。有才放“确认终点”宣传页。
   *
   * <p>读不到停站类型的交路不算另一种停站方式：只有一条线路时，要两种读得到的类型才算。
   *
   * @param request 显示要求；按站台过滤，看窗口内全部可以上车的列车
   */
  public boolean mixedServices(Request request) {
    Map<String, Set<RouteApi.OperationType>> byLine =
        platformRows(request).stream()
            .filter(PidsRow::rideable)
            .collect(
                Collectors.groupingBy(
                    PidsRow::lineName,
                    Collectors.flatMapping(
                        row -> directory.serviceType(row.routeId()).stream(), Collectors.toSet())));
    return byLine.size() > 1 || byLine.values().stream().anyMatch(types -> types.size() > 1);
  }

  /** 本屏站台此刻还该显示的行：会停在本屏站台之一、且没有改去别的股道（统屏不过滤）。 */
  private static List<PidsRow> platformRows(Request request) {
    return live(request)
        .filter(row -> request.platforms().isEmpty() || row.mayUse(request.platforms()))
        .filter(row -> !row.movedAwayFrom(request.platforms()))
        .toList();
  }

  /** 本屏站台下一班可以上车的列车在 {@code here} 里的下标；没有时为 -1。停站表与后续列车页共用这一口径。 */
  private static int nextIndex(List<PidsRow> here) {
    for (int i = 0; i < here.size(); i++) {
      if (here.get(i).rideable()) {
        return i;
      }
    }
    return -1;
  }

  /** 下一班之后可以上车的列车与取消的班次（通过、本站终到、回库的不列）。 */
  private static Stream<PidsRow> followingRows(List<PidsRow> here, int next) {
    return next < 0
        ? Stream.empty()
        : here.subList(next + 1, here.size()).stream()
            .filter(row -> row.rideable() || row.status() == PidsRow.Status.CANCELLED);
  }

  /** 取消的班次：红色“取消”标签，第一行终点与计划时刻，第二行终点英文名。 */
  private PidsStopListView.Note cancelledNote(PidsRow row, Request request) {
    Names destination = destination(row, true, request).names();
    return new PidsStopListView.Note(
        vocabulary.cancelled(),
        request.theme().red(),
        destination.primary() + " " + CLOCK.format(row.expectedAt().atZone(request.zone())),
        Optional.empty(),
        destination.secondary());
  }

  /** 停站屏要提醒的状态：站台变更（含已进站、停靠中的），以及琥珀、红色的状态（站台待定、晚点）。 */
  private Optional<Label> attention(PidsView.Row view) {
    if (view.platform().changed()) {
      return Optional.of(Label.of(vocabulary.platformChanged(), Tone.AMBER));
    }
    return view.arrival()
        .status()
        .filter(label -> label.tone() == Tone.AMBER || label.tone() == Tone.RED);
  }

  /** 这一班的身份：运行中的车按列车名；计划班次按交路与计划时刻；其余（票据、预测，到站时刻会随估算变动）按交路与停靠序号。 同一交路相邻两班的色牌、终点与停站都一样，要靠它区分。 */
  private static String identity(PidsRow row) {
    return row.trainName()
        .map(name -> "train:" + name)
        .orElseGet(
            () ->
                row.status() == PidsRow.Status.PLANNED
                    ? "planned:" + row.routeId() + "@" + row.expectedAt().getEpochSecond()
                    : "route:" + row.routeId() + "#" + row.stopSequence());
  }

  private PidsStopListView.Train train(
      PidsRow row, PidsView.Row view, Request request, boolean showVia) {
    PidsTheme theme = request.theme();
    Marks marks = marks(row, view, request.remarks());
    Optional<PidsRemarks.Trip> trip = remarks.journey(row);
    if (trip.isEmpty()) {
      return new PidsStopListView.Train(
          identity(row),
          view.badge(),
          view.destination().names(),
          view.arrival(),
          attention(view),
          Optional.empty(),
          List.of(),
          marks.coupling(),
          marks.advice());
    }
    Optional<PidsRemarks.Through> through = remarks.through(trip.get());
    List<String> via = showVia ? remarks.via(row, trip.get()) : List.of();
    Optional<PidsStopListView.Note> note =
        through
            .map(found -> throughNote(found, trip.get(), theme))
            .or(() -> via.stream().findFirst().map(station -> viaNote(station, theme)));
    return new PidsStopListView.Train(
        identity(row),
        view.badge(),
        view.destination().names(),
        view.arrival(),
        attention(view),
        note,
        stops(trip.get(), Set.copyOf(via), view.badge(), theme, marks),
        marks.coupling(),
        marks.advice());
  }

  /**
   * 停站屏上的分行与联挂：终点下面一行、分行站与联挂站的标记、分行站之后只有部分车厢开到的站。
   *
   * @param divideAt 停站表里的分行站下标（本站分行时是本站）
   * @param joinAt 停站表里的联挂站下标
   * @param only 分行站之后各站右侧的“仅前 N 节”
   * @param coupling 终点下面一行
   * @param advice 本站分行时最底下一行的提示
   */
  private record Marks(
      OptionalInt divideAt,
      OptionalInt joinAt,
      Optional<Names> only,
      Optional<PidsStopListView.Coupling> coupling,
      Optional<Names> advice) {

    static final Marks NONE =
        new Marks(
            OptionalInt.empty(),
            OptionalInt.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty());
  }

  /**
   * 分行车：开往终点的那一段在车头一侧写“仅前 N 节”，另一段到此止写“后 N 节到此止”、仍载客写它开往哪里；本站分行时第一行写“本站分行”，最底下一行写“前往 X 请乘前 N 节”。
   * 回程支线车：第一行写联挂站，说明写“在此联挂，无需换乘”。分行优先于联挂。对不上开往终点的那一段时不写。
   */
  private Marks marks(PidsRow row, PidsView.Row view, boolean english) {
    Optional<PidsRow.Division> dividing = row.dividing();
    if (dividing.isPresent()) {
      PidsRow.Division division = dividing.get();
      Optional<PidsRow.Division.Part> onward = PidsRemarks.onward(row, division);
      if (onward.isEmpty()) {
        return Marks.NONE;
      }
      PidsRow.Division.Part part = onward.get();
      boolean front = division.parts().indexOf(part) == 0;
      PidsRow.Division.Part other = division.parts().get(front ? 1 : 0);
      boolean here = row.dividesHere();
      Optional<Names> otherTo =
          other.destinationId().map(id -> stationNames(id, PidsRemarks.code(id)));
      Names detail =
          otherTo.isPresent()
              ? vocabulary.divisionSegment(!front, other.cars(), otherTo, Optional.empty())
              : here
                  ? vocabulary.stopListEndsHere(!front, other.cars())
                  : vocabulary.stopListEndsThere(!front, other.cars());
      Names place =
          here
              ? vocabulary.divisionTagNames(true)
              : stationNames(division.stationId(), PidsRemarks.code(division.stationId()));
      Names to =
          part.destinationId()
              .map(id -> stationNames(id, PidsRemarks.code(id)))
              .orElse(view.destination().names());
      return new Marks(
          OptionalInt.of(division.stopSequence()),
          OptionalInt.empty(),
          Optional.of(vocabulary.stopListOnly(front, part.cars())),
          Optional.of(
              new PidsStopListView.Coupling(
                  vocabulary.divisionTagNames(false), place, detail, english)),
          here
              ? Optional.of(vocabulary.stopListBoardPart(front, part.cars(), to))
              : Optional.empty());
    }
    return row.joiningAhead()
        .filter(joining -> !joining.stationId().isBlank())
        .map(
            joining ->
                new Marks(
                    OptionalInt.empty(),
                    OptionalInt.of(joining.stopSequence()),
                    Optional.empty(),
                    Optional.of(
                        new PidsStopListView.Coupling(
                            vocabulary.joinTagNames(),
                            stationNames(
                                joining.stationId(), PidsRemarks.code(joining.stationId())),
                            vocabulary.stopListJoinsThere(),
                            english)),
                    Optional.empty()))
        .orElse(Marks.NONE);
  }

  private PidsStopListView.Note throughNote(
      PidsRemarks.Through through, PidsRemarks.Trip trip, PidsTheme theme) {
    String from =
        trip.stops()
            .get(through.index())
            .stationId()
            .map(id -> stationNames(id, PidsRemarks.code(id)).primary())
            .orElse("");
    return new PidsStopListView.Note(
        vocabulary.stopListLabels().through(),
        through.color().orElse(theme.outline()),
        through.name(),
        through.name().equals(through.code()) ? Optional.empty() : Optional.of(through.code()),
        vocabulary.throughFrom(from));
  }

  private PidsStopListView.Note viaNote(String station, PidsTheme theme) {
    Names names = stationNames(station, PidsRemarks.code(station));
    return new PidsStopListView.Note(
        vocabulary.stopListLabels().via(),
        theme.amber(),
        names.primary(),
        Optional.empty(),
        names.secondary());
  }

  /** 本站之后的停车站，到终点为止；换线站之后按新线路着色；分行站、联挂站加标记，分行站之后的站只有部分车厢开到。 */
  private List<PidsStopListView.Stop> stops(
      PidsRemarks.Trip trip, Set<String> via, Badge badge, PidsTheme theme, Marks marks) {
    List<PidsStopListView.Stop> out = new ArrayList<>();
    int color = badge.color();
    String line = badge.code();
    for (int i = trip.here() + 1; i <= trip.end(); i++) {
      PidsDirectory.RouteStop stop = trip.stops().get(i);
      Optional<RouteApi.LineRef> change = i < trip.end() ? stop.lineChange() : Optional.empty();
      int after = color;
      String afterLine = line;
      if (change.isPresent()) {
        Optional<PidsDirectory.LineStyle> style =
            directory.line(change.get().operatorCode(), change.get().lineCode());
        after = style.map(PidsDirectory.LineStyle::color).orElse(theme.outline());
        afterLine = style.map(PidsDirectory.LineStyle::code).orElse(change.get().lineCode());
      }
      if (stop.stops() && stop.stationId().isPresent()) {
        String station = PidsRemarks.normalize(stop.stationId().get());
        int index = i;
        PidsStopListView.Kind kind =
            i == trip.end()
                ? PidsStopListView.Kind.TERMINAL
                : marks.divideAt().stream().anyMatch(at -> at == index)
                    ? PidsStopListView.Kind.DIVIDE
                    : marks.joinAt().stream().anyMatch(at -> at == index)
                        ? PidsStopListView.Kind.JOIN
                        : change.isPresent()
                            ? PidsStopListView.Kind.CHANGE
                            : via.contains(station)
                                ? PidsStopListView.Kind.VIA
                                : out.isEmpty()
                                    ? PidsStopListView.Kind.NEXT
                                    : PidsStopListView.Kind.STOP;
        boolean partial = marks.divideAt().stream().anyMatch(at -> index > at);
        out.add(
            new PidsStopListView.Stop(
                stationNames(station, PidsRemarks.code(station)),
                kind,
                color,
                after,
                transfers(station, Set.copyOf(List.of(line, afterLine))),
                partial,
                partial ? marks.only() : Optional.empty()));
      }
      color = after;
      line = afterLine;
    }
    return out;
  }

  /** 这一站可换乘的其他线路颜色，按目录顺序，至多 {@value #MAX_TRANSFERS} 条。 */
  private List<Integer> transfers(String station, Set<String> ownLines) {
    return PidsRemarks.stationKey(station).stream()
        .flatMap(key -> directory.linesServing(key).stream())
        .filter(chip -> !ownLines.contains(chip.code()))
        .map(PidsView.LineChip::color)
        .distinct()
        .limit(MAX_TRANSFERS)
        .toList();
  }

  /** 空位页画的那一班：本屏首个真会来本站台的行，且可以上车、读得到座位。 */
  private static Optional<PidsRow> vacancyRow(Request request, List<PidsRow> shown) {
    return firstBoardable(request, shown)
        .filter(row -> row.cars().stream().mapToInt(PidsRow.Car::seats).sum() > 0);
  }

  /**
   * 车头朝屏幕哪一侧：站台节点到下一个途经节点（终点站为上一个节点到站台节点）的方向与屏幕“向右”的夹角余弦。 屏幕不顺着轨道（余弦绝对值不到 {@value
   * #ALONG_TRACK}）、或节点坐标不全时为空。
   */
  private Optional<PidsVacancyView.Front> front(
      PidsRow row, PidsStationKey station, Placement placement) {
    List<String> waypoints = directory.waypoints(row.routeId());
    int stop = row.stopSequence();
    if (stop < 0 || stop >= waypoints.size()) {
      return Optional.empty();
    }
    Optional<GraphApi.Position> at =
        Optional.of(row.platform())
            .filter(platform -> !row.platformPending() && !"-".equals(platform))
            .flatMap(
                platform ->
                    directory.nodePosition(
                        placement.worldId(),
                        station.operatorCode() + ":S:" + station.stationCode() + ":" + platform))
            .or(() -> directory.nodePosition(placement.worldId(), waypoints.get(stop)));
    if (at.isEmpty()) {
      return Optional.empty();
    }
    Optional<GraphApi.Position> next =
        stop + 1 < waypoints.size()
            ? directory.nodePosition(placement.worldId(), waypoints.get(stop + 1))
            : Optional.empty();
    Optional<GraphApi.Position> previous =
        stop > 0
            ? directory.nodePosition(placement.worldId(), waypoints.get(stop - 1))
            : Optional.empty();
    double dx;
    double dz;
    if (next.isPresent()) {
      dx = next.get().x() - at.get().x();
      dz = next.get().z() - at.get().z();
    } else if (previous.isPresent()) {
      dx = at.get().x() - previous.get().x();
      dz = at.get().z() - previous.get().z();
    } else {
      return Optional.empty();
    }
    double norm = Math.hypot(dx, dz);
    if (norm < 1.0e-6) {
      return Optional.empty();
    }
    double along = (dx * placement.rightX() + dz * placement.rightZ()) / norm;
    if (Math.abs(along) < ALONG_TRACK) {
      return Optional.empty();
    }
    return Optional.of(along > 0 ? PidsVacancyView.Front.RIGHT : PidsVacancyView.Front.LEFT);
  }

  /** 乘客可以上的运行中列车：不是还没开出、通过、本站终到或回库。 */
  private static boolean boardable(PidsRow row) {
    return row.rideable()
        && (row.status() == PidsRow.Status.EN_ROUTE
            || row.status() == PidsRow.Status.ARRIVING
            || row.status() == PidsRow.Status.BOARDING);
  }

  private static PidsVacancyView.Car car(PidsRow.Car car) {
    if (car.seats() <= 0) {
      return new PidsVacancyView.Car(PidsVacancyView.Level.NONE, 0);
    }
    int occupied = Math.min(car.occupied(), car.seats());
    double filled = (double) occupied / car.seats();
    PidsVacancyView.Level level =
        filled >= CROWDED
            ? PidsVacancyView.Level.FEW
            : filled >= HALF ? PidsVacancyView.Level.SOME : PidsVacancyView.Level.MANY;
    return new PidsVacancyView.Car(level, car.seats() - occupied);
  }

  /** 站台屏色带：停靠这些站台的线路，按代码去重、保持目录给出的顺序；目录查不到时按到发行里出现过的线路（不含回库）。 */
  private List<Integer> bandColors(Request request, List<PidsView.Row> rows) {
    Map<String, Integer> lines = new LinkedHashMap<>();
    for (String platform : new TreeSet<>(request.platforms())) {
      for (PidsView.LineChip chip :
          directory.linesServingPlatform(request.snapshot().station(), platform)) {
        lines.putIfAbsent(chip.code(), chip.color());
      }
    }
    if (lines.isEmpty()) {
      for (PidsView.Row row : rows) {
        if (!row.badge().code().equals(OUT_OF_SERVICE_CODE)) {
          lines.putIfAbsent(row.badge().code(), row.badge().lineColor());
        }
      }
    }
    return List.copyOf(lines.values());
  }

  private PidsView.Row row(PidsRow row, Request request) {
    return row(row, request, Optional.empty());
  }

  private PidsView.Row row(PidsRow row, Request request, Optional<PidsView.PlatformOwner> owner) {
    boolean cancelled = row.status() == PidsRow.Status.CANCELLED;
    Badge badge = badge(row, cancelled, request.theme(), owner.isPresent());
    Arrival arrival = arrival(row, cancelled, request, badge);
    if (arrival.mode() == ArrivalMode.COUNTDOWN
        && !row.restricted()
        && row.trainName().filter(request.calls().extraTrains()::contains).isPresent()) {
      // 加开的车：状态格写“加开”，与“正点”同一排法（加开的车同样带叫车标签，先认加开）
      arrival =
          new Arrival(
              arrival.mode(),
              arrival.minutes(),
              arrival.minutesTone(),
              Optional.of(Label.of(vocabulary.extra(), Tone.NORMAL)));
    } else if (arrival.mode() == ArrivalMode.COUNTDOWN
        && !row.restricted()
        && row.trainName().filter(request.calls().calledTrains()::contains).isPresent()) {
      // 叫来的车：状态格写“叫车”，与“正点”同一排法
      arrival =
          new Arrival(
              arrival.mode(),
              arrival.minutes(),
              arrival.minutesTone(),
              Optional.of(Label.of(vocabulary.onCall(), Tone.NORMAL)));
    }
    if (row.platformPending() && !request.platformColumn()) {
      arrival = platformPending(arrival);
    }
    boolean changed = !cancelled && !row.passing() && row.previousPlatform().isPresent();
    return new PidsView.Row(
        badge,
        destination(row, cancelled, request),
        new PlatformCell(row.platform(), cancelled || row.platformPending(), changed, owner),
        changed ? platformChanged(row, request, arrival) : arrival,
        row.plannedDeparture().map(at -> clock(at, request.zone())),
        Optional.empty(),
        row.terminating());
  }

  /** 站台变更的行。换到本站台（或统屏、多站台屏上看得到新站台）的写“站台变更”，进站、停靠中照旧反白；原定停本站台、现在改去别处的写“改至 N 站台”， 不写“进站”——车不来这里。 */
  private Arrival platformChanged(PidsRow row, Request request, Arrival arrival) {
    if (row.movedAwayFrom(request.platforms())) {
      Label moved = Label.of(vocabulary.movedTo(row.platform()), Tone.AMBER);
      return arrival.mode() == ArrivalMode.HIGHLIGHT
          ? new Arrival(
              ArrivalMode.COUNTDOWN,
              minutesUntil(row.expectedAt(), request.now()),
              Tone.NORMAL,
              Optional.of(moved))
          : new Arrival(
              arrival.mode(), arrival.minutes(), arrival.minutesTone(), Optional.of(moved));
    }
    if (arrival.mode() == ArrivalMode.HIGHLIGHT) {
      return arrival;
    }
    return new Arrival(
        arrival.mode(),
        arrival.minutes(),
        arrival.minutesTone(),
        Optional.of(Label.of(vocabulary.platformChanged(), Tone.AMBER)));
  }

  /** 单站台屏上站台待定的行：列车可能停在别的站台，不能写“进站”；状态改写“站台待定”，分钟数照常倒数。 */
  private Arrival platformPending(Arrival arrival) {
    Label pending = Label.of(vocabulary.platformPending(), Tone.AMBER);
    return arrival.mode() == ArrivalMode.HIGHLIGHT
        ? new Arrival(ArrivalMode.COUNTDOWN, 0, Tone.NORMAL, Optional.of(pending))
        : new Arrival(
            arrival.mode(), arrival.minutes(), arrival.minutesTone(), Optional.of(pending));
  }

  private Badge badge(PidsRow row, boolean cancelled, PidsTheme theme, boolean grouped) {
    if (row.outOfService() && !row.restricted()) {
      return new Badge(OUT_OF_SERVICE_CODE, Optional.empty(), theme.outline(), true);
    }
    String operator = directory.lineOperator(row);
    PidsDirectory.LineStyle line =
        directory
            .line(operator, row.lineName())
            .orElse(new PidsDirectory.LineStyle(row.lineName(), theme.outline()));
    Optional<Names> type =
        row.purposeKey().isPresent() || row.expressName().isPresent()
            ? Optional.of(vocabulary.specialType(row.purposeKey()))
            : directory.serviceType(row.routeId()).flatMap(vocabulary::typeNames);
    return new Badge(
        line.code(),
        type.map(Names::primary),
        row.restricted() ? PidsTheme.DARK.amber() : line.color(),
        cancelled,
        line.color(),
        type.map(Names::secondary).orElse(""),
        grouped ? Optional.of(operator) : Optional.empty());
  }

  private Destination destination(PidsRow row, boolean cancelled, Request request) {
    if (row.restricted()) {
      return new Destination(
          vocabulary.restrictedTrain(row.purposeKey().orElseThrow()),
          cancelled ? Tone.MUTED : Tone.AMBER,
          cancelled,
          Optional.empty());
    }
    Names names;
    if (row.terminating()) {
      names = vocabulary.terminating();
    } else if (row.outOfService()) {
      names = vocabulary.outOfService();
    } else {
      names =
          row.destinationId()
              .map(id -> stationNames(id, row.destination()))
              .orElse(new Names(row.destination(), ""));
    }
    Optional<Names> brand =
        row.express()
            .filter(ignored -> !row.terminating())
            .map(value -> new Names(value.name(), value.secondaryName().orElse("")));
    Tone tone = cancelled || row.passing() ? Tone.MUTED : Tone.NORMAL;
    return new Destination(
        names,
        tone,
        cancelled,
        request.remarks() ? remarks.of(row, request.theme()) : Optional.empty(),
        brand);
  }

  private Arrival arrival(PidsRow row, boolean cancelled, Request request, Badge badge) {
    Instant now = request.now();
    if (cancelled) {
      return new Arrival(
          ArrivalMode.DASH, 0, Tone.MUTED, Optional.of(Label.of(vocabulary.cancelled(), Tone.RED)));
    }
    if (row.outOfService() && !row.restricted()) {
      return new Arrival(ArrivalMode.DASH, 0, Tone.MUTED, Optional.empty());
    }
    switch (row.status()) {
      case BOARDING -> {
        if (row.restricted()) {
          return highlight(vocabulary.restrictedTrain(row.purposeKey().orElseThrow()));
        }
        return request.theme().boardingLineFill() && !row.passing()
            ? Arrival.lineHighlight(vocabulary.boarding(), badge.lineColor())
            : highlight(vocabulary.boarding());
      }
      case ARRIVING -> {
        if (row.passing()) {
          return highlight(vocabulary.passing());
        }
        return row.restricted()
            ? highlight(vocabulary.arriving())
            : Arrival.lineHighlight(vocabulary.arriving(), badge.lineColor());
      }
      default -> {
        int minutes = minutesUntil(row.expectedAt(), now);
        if (request.theme().timing() == PidsTheme.Timing.SIGNAL && !row.passing()) {
          // 出票不等于发车，只有能关联到列车的在途预测才显示信号。
          return row.status() == PidsRow.Status.EN_ROUTE && row.trainName().isPresent()
              ? Arrival.liveCountdown(minutes)
              : new Arrival(ArrivalMode.COUNTDOWN, minutes, Tone.MUTED, Optional.empty());
        }
        if (row.status() == PidsRow.Status.PLANNED
            && request.theme().timing() != PidsTheme.Timing.SIGNAL) {
          return new Arrival(
              ArrivalMode.COUNTDOWN,
              minutes,
              Tone.MUTED,
              Optional.of(Label.boxed(vocabulary.planned(), Tone.MUTED)));
        }
        Optional<Label> status =
            row.passing()
                ? Optional.of(Label.of(vocabulary.passing(), Tone.NORMAL))
                : request.theme().countdownOnly()
                    ? Optional.empty()
                    : delayStatus(row.delaySeconds());
        return new Arrival(ArrivalMode.COUNTDOWN, minutes, Tone.NORMAL, status);
      }
    }
  }

  private static Arrival highlight(Names text) {
    return new Arrival(
        ArrivalMode.HIGHLIGHT, 0, Tone.NORMAL, Optional.of(Label.of(text, Tone.NORMAL)));
  }

  private Optional<Label> delayStatus(OptionalLong delaySeconds) {
    if (delaySeconds.isEmpty()) {
      return Optional.empty();
    }
    long delay = delaySeconds.getAsLong();
    long minutes = Lateness.minutes(delay);
    return Optional.of(
        switch (Lateness.of(delay)) {
          case ON_TIME -> Label.of(vocabulary.onTime(), Tone.NORMAL);
          case LATE -> Label.of(vocabulary.late(minutes), Tone.AMBER);
          case SEVERELY_LATE -> Label.of(vocabulary.severelyLate(minutes), Tone.RED)
              .withCompact(vocabulary.late(minutes));
        });
  }

  /** 距到达的分钟数，向上取整、不小于 0：还差 10 秒也显示 1 分，到点之前不显示 0。 */
  static int minutesUntil(Instant expectedAt, Instant now) {
    long millis = Duration.between(now, expectedAt).toMillis();
    if (millis <= 0L) {
      return 0;
    }
    return (int) Math.min(Integer.MAX_VALUE, (millis + 59_999L) / 60_000L);
  }

  private Names stationNames(String stationId, String fallbackCode) {
    Names names = directory.stationName(stationId).orElse(new Names(fallbackCode, ""));
    return new Names(PidsText.compactSeparators(names.primary()), names.secondary());
  }
}
