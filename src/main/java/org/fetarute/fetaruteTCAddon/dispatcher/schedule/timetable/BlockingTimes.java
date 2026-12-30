package org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.dispatcher.eta.model.RunTimeModel;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.RearGuardWindow;

/**
 * 闭塞时间：按运行时同向跟车的规则，算一条交路沿途每个互斥资源（区间、道岔、具体股道）的两个时刻—— 作为后车，最晚什么时候要拿到它才不减速；作为前车，最早什么时候把它放出来。
 *
 * <h2>为什么不能只看占用区间</h2>
 *
 * <p>冲突模型按资源的占用区间 {@code [进入, 离开]} 判先后，再在相邻占用之间留一个固定的 separation。运行时放行不是这样：
 *
 * <ul>
 *   <li>后车要不减速，得在车头前方"制动距离 + 授权余量"之内都拿到资源；朝停车站开时只要到停车点为止，起步时才往停车点之后要。
 *   <li>前车身后的资源，要等车头走过下一个能记进度的节点（交路节点、路径点或道岔）、那段资源落到车身与尾部保护之外，下一个调度 tick 才释放。
 *   <li>授权按整条边要：窗口一伸进某条边，这条边连同它两端的节点一起要。边的终点节点与下一条边一起放出， 所以后车伸进一条边，实际要等前车把下一条边也放出来。
 *   <li>停站发车前先要拿到前方若干条边（发车门控），不在下一停车点截止。
 *   <li>后车被挡之后不随前车释放立即放行，要等自己的下一个调度 tick 重新申请。
 * </ul>
 *
 * 两车之间真正需要的间隔因此随地点变，一个全网通用的裕量要么在这里不够、要么在那里白占。这里把同一套规则搬过来逐个资源算， 两条交路 A 在前、B 在后时，B 至少要比 A 晚发 {@code
 * max(A 放出 − B 要用)} 秒才一路不受阻（见 {@link #lead}）。
 *
 * <p>站间共享仅替换 {@link StationSharing} 选中的整段站间走行。跟驰间隔和双车容量分开计时，交接范围以外仍由原前瞻和尾部保护约束。
 *
 * <p>尾部保护的范围与运行时共用 {@link RearGuardWindow}，车长取自出车编组（{@link
 * TimetableBuildOptions.Following#trainLength}）。 车长未知的交路只有"要用"、没有"放出"：作为前车量不出间隔，调用方按占用区间算。
 */
final class BlockingTimes {

  /**
   * 一段走行（停车点到停车点、从静止起步）的逐点轨迹，与编表算时分用的是同一条曲线（{@link RunTimeModel#trajectory}）。
   *
   * <p>"要用"时刻取决于每一处的速度：进站前列车先减到进站限速，制动距离随之变短；只按节点到达秒数推平均速度， 长边上会把这段减速当成线路速度，前沿算得太远。
   */
  @FunctionalInterface
  interface Trajectories {

    /** 没有轨迹：按节点到达秒数推每条边的平均速度。 */
    Trajectories NONE = run -> Optional.empty();

    Optional<RunTimeModel.Trajectory> of(RunTimeModel.Run run);

    /**
     * 这条交路用的轨迹。各交路的走行模型不同时（多车型混跑：每个车型一条曲线）按交路取；默认所有交路同一份。
     *
     * @param routeId 交路（编表内部可以是车型变体）
     */
    default Trajectories forRoute(UUID routeId) {
      return this;
    }
  }

  /** 作为后车，最晚什么时候要拿到；相对这条交路的发车。 */
  private final Map<String, Integer> need;

  /** 作为前车，最早什么时候放出；车长未知时为空。 */
  private final Map<String, Integer> release;

  private BlockingTimes(Map<String, Integer> need, Map<String, Integer> release) {
    this.need = Map.copyOf(need);
    this.release = Map.copyOf(release);
  }

  /** 作为后车，最晚什么时候要拿到这个资源（相对发车）；路过不到的资源为空。 */
  OptionalInt need(String key) {
    Integer seconds = need.get(key);
    return seconds == null ? OptionalInt.empty() : OptionalInt.of(seconds);
  }

  /** 作为前车，最早什么时候放出这个资源（相对发车）；路过不到或车长未知时为空。 */
  OptionalInt release(String key) {
    Integer seconds = release.get(key);
    return seconds == null ? OptionalInt.empty() : OptionalInt.of(seconds);
  }

  /**
   * 两条交路在一串共用资源上：后车至少要比前车晚发多少秒才一路不受阻。
   *
   * @param ahead 前车
   * @param behind 后车
   * @param keys 共用的资源
   * @return 最小发车间隔；没有一个资源两边都有、或前车车长未知时为空
   */
  static Optional<Integer> lead(BlockingTimes ahead, BlockingTimes behind, List<String> keys) {
    Integer lead = null;
    for (String key : keys) {
      Integer first = ahead.release.get(key);
      Integer second = behind.need.get(key);
      if (first != null && second != null) {
        int gap = first - second;
        lead = lead == null ? gap : Math.max(lead, gap);
      }
    }
    return Optional.ofNullable(lead);
  }

  /**
   * 同 {@link #of(TimetableConflictChecker.RouteProfile, TimetableConflictChecker.GraphIndex,
   * TimetableBuildOptions.Following, Trajectories)}，没有轨迹。
   */
  static BlockingTimes of(
      TimetableConflictChecker.RouteProfile profile,
      TimetableConflictChecker.GraphIndex index,
      TimetableBuildOptions.Following rules) {
    return of(profile, index, rules, Trajectories.NONE);
  }

  /**
   * 按运行时规则算一条交路的闭塞时间。
   *
   * @param profile 交路投影
   * @param index 图索引（判节点是道岔、路径点还是车站）
   * @param rules 跟车规则与各交路车长
   * @param trajectories 停车点之间的逐点轨迹；拿不到的段按平均速度
   */
  static BlockingTimes of(
      TimetableConflictChecker.RouteProfile profile,
      TimetableConflictChecker.GraphIndex index,
      TimetableBuildOptions.Following rules,
      Trajectories trajectories) {
    Path path = new Path(profile, index.blocking().sharing(profile.routeId()));
    int points = path.nodes.size();
    if (points < 2) {
      return new BlockingTimes(Map.of(), Map.of());
    }
    Map<NodeId, NodeType> types = index.nodeTypes();
    Front front =
        needTimes(
            path,
            rules,
            (trajectories == null ? Trajectories.NONE : trajectories).forRoute(profile.routeId()));
    OptionalLong length = rules.trainLength(profile.routeId());
    double[] release =
        length.isPresent() ? releaseTimes(path, types, rules, length.getAsLong()) : null;
    Map<String, Integer> needOut = new HashMap<>();
    Map<String, Integer> releaseOut = new HashMap<>();
    // 后车被挡后要等自己的下一个 tick 才重新申请：要用的时刻提前一个 tick，与放出一侧的 tick 对称。
    double tick = rules.tickSeconds();
    for (int k = 0; k + 1 < points; k++) {
      // 边 k 从点 k 到点 k+1：前沿越过它的起点、伸进这条边时才要用（停在点 k 的车要到起步才要）。
      // 尾部保护按整条边往回量，边 k 与点 k 同时落到保护之外；可它的终点 k+1 是下一条边的起点，要随边 k+1 才放出，
      // 而后车伸进边 k 时连 k+1 一起要——路径点不单独登记，这一截算在边上。
      String key = TimetableConflictChecker.edgeKey(path.edges.get(k));
      var sharing = path.entries.get(k);
      if (sharing != null && release != null) {
        // 整段只登记一次追踪和一次两列容量。更早车站发车的实际申请时刻仍从原有前瞻读取。
        int exit = k + sharing.span().edges().size();
        int start = (int) path.departure[k];
        int clear = (int) path.departure[exit] + sharing.exitClear();
        int need = (int) Math.floor(front.edges[k] - tick);
        needOut.put(key, need);
        releaseOut.put(key, (int) Math.ceil(start + sharing.headway(start, clear) + tick));
        needOut.put(key + StationSharing.CAPACITY, need);
        releaseOut.put(key + StationSharing.CAPACITY, (int) Math.ceil(clear + tick));
        k = exit - 1;
      } else {
        put(needOut, releaseOut, key, front.edges[k] - tick, release, k + 1);
      }
    }
    for (int k = 0; k < points; k++) {
      NodeId node = path.nodes.get(k);
      NodeType type = types.get(node);
      // 固定边一进就要终点。共享边到制动前沿碰到站界时才要到达站。
      double need =
          (k == 0 || path.exits.containsKey(k) ? front.points[k] : front.edges[k - 1]) - tick;
      if (type == NodeType.SWITCHER) {
        put(needOut, releaseOut, TimetableConflictChecker.junctionKey(node), need, release, k);
      } else if (type == NodeType.STATION) {
        put(needOut, releaseOut, "platform:" + node.value(), need, release, k);
      }
    }
    return new BlockingTimes(needOut, releaseOut);
  }

  /** 同一个资源路过两次时取第一次；放出取点 {@code releaseAt} 的放出时刻。 */
  private static void put(
      Map<String, Integer> needOut,
      Map<String, Integer> releaseOut,
      String key,
      double need,
      double[] release,
      int releaseAt) {
    if (needOut.putIfAbsent(key, (int) Math.floor(need)) == null && release != null) {
      releaseOut.put(key, (int) Math.ceil(release[releaseAt]));
    }
  }

  /**
   * 作为后车，每个点最晚什么时候要拿到。
   *
   * <p>运行时的硬授权窗口：制动距离 {@code v²/2a} 加授权余量，至少到车头所在这条边的末端，封顶到前方第一个计划停车点；停在站里时速度为零，
   * 窗口只剩余量，而且要到起步时才用得上。这里按停车点之间一段一段走：有轨迹时逐个采样点算窗口前沿，没有时按每条边两端的平均速度算、
   * 边内按时间线性插值。前沿第一次越过某个点的时刻就是那个点的"要用"时刻。
   */
  private static Front needTimes(
      Path path, TimetableBuildOptions.Following rules, Trajectories trajectories) {
    int points = path.nodes.size();
    Front front = new Front(path);
    int from = 0;
    for (int to = 1; to < points; to++) {
      if (!path.stop[to] && to < points - 1) {
        continue;
      }
      if (path.stop[from]) {
        front.hold(path.departure[from]);
        front.advance(path.departure[from], departureGate(path, from, rules));
      }
      // 固定直连边起步即整边申请。共享段只含普通通过点，直接用选区时量出的站界时刻，
      // 不为相同走行再生成一次逐格曲线。
      if ((to == from + 1 || path.entries.containsKey(from) && path.exits.containsKey(to))
          && path.stop[from]
          && path.stop[to]) {
        double at = path.departure[from];
        if (path.entries.containsKey(from)) {
          front.advance(at, path.x[from] + rules.marginBlocks());
          at += path.entries.get(from).stationNeed();
          front.hold(at);
        }
        front.advance(at, path.x[to]);
        from = to;
        continue;
      }
      Optional<RunTimeModel.Trajectory> trajectory =
          path.exits.containsKey(from)
              ? path.exits.get(from).exitTrajectory()
              : trajectories.of(
                  new RunTimeModel.Run(
                      path.nodes.subList(from, to + 1), path.edges.subList(from, to), 0.0D, true));
      if (trajectory.isPresent() && trajectory.get().samples() >= 2) {
        sampled(path, from, to, trajectory.get(), rules, front);
      } else {
        for (int k = from; k < to; k++) {
          edgeAverage(path, k, rules, front);
        }
      }
      from = to;
    }
    front.finish();
    return front;
  }

  /** 窗口前沿的推进：前沿只往前走。点在前沿到达它时要用；边在前沿越过它的起点、伸进这条边时才要用——停在站里的车前沿封顶在站上， 站后那条边要到起步时才要。 */
  private static final class Front {
    private final Path path;
    final double[] points;
    final double[] edges;
    private int covered;
    private int passed;
    private double position = Double.NEGATIVE_INFINITY;
    private double at = Double.NaN;

    Front(Path path) {
      this.path = path;
      int n = path.nodes.size();
      this.points = new double[n];
      this.edges = new double[Math.max(0, n - 1)];
      java.util.Arrays.fill(points, Double.NaN);
      java.util.Arrays.fill(edges, Double.NaN);
      points[0] = path.departure[0];
    }

    /** 前沿停在原处直到 {@code time}：停站期间不往前要，起步那一刻才跳。 */
    void hold(double time) {
      if (!Double.isInfinite(position)) {
        at = Double.isNaN(at) ? time : Math.max(at, time);
      }
    }

    /** 时刻 {@code time} 前沿到了 {@code reach}；上一次记录到这一次之间按时间线性插值。前沿没往前走时只把时刻推到现在。 */
    void advance(double time, double reach) {
      if (reach <= position) {
        hold(time);
        return;
      }
      double fromPosition = Double.isInfinite(position) ? reach : position;
      double fromTime = Double.isNaN(at) ? time : at;
      while (covered + 1 < path.nodes.size() && path.x[covered + 1] <= reach + 1.0E-9) {
        covered++;
        points[covered] = interpolate(path.x[covered], fromPosition, fromTime, reach, time);
      }
      while (passed < edges.length && path.x[passed] < reach - 1.0E-9) {
        edges[passed] = interpolate(path.x[passed], fromPosition, fromTime, reach, time);
        passed++;
      }
      position = reach;
      at = time;
    }

    private static double interpolate(
        double target, double fromPosition, double fromTime, double reach, double time) {
      if (target <= fromPosition + 1.0E-9 || reach - fromPosition < 1.0E-9) {
        return fromTime;
      }
      return fromTime + (target - fromPosition) / (reach - fromPosition) * (time - fromTime);
    }

    /** 窗口拿不到的：点最晚车头到达时、边最晚车头驶入时一定要有。 */
    void finish() {
      for (int k = 1; k < points.length; k++) {
        if (Double.isNaN(points[k]) || points[k] > path.arrival[k]) {
          points[k] = path.arrival[k];
        }
      }
      for (int k = 0; k < edges.length; k++) {
        if (Double.isNaN(edges[k]) || edges[k] > path.departure[k]) {
          edges[k] = path.departure[k];
        }
      }
    }
  }

  /** 按轨迹逐个采样点推前沿；轨迹里程与秒数按这一段在投影里的两端缩放，与节点时刻对齐。 */
  private static void sampled(
      Path path,
      int from,
      int to,
      RunTimeModel.Trajectory trajectory,
      TimetableBuildOptions.Following rules,
      Front front) {
    int last = trajectory.samples() - 1;
    double[] distances = trajectory.distance();
    double[] seconds = trajectory.seconds();
    double[] speeds = trajectory.speed();
    double length = path.x[to] - path.x[from];
    double duration = path.arrival[to] - path.departure[from];
    double distanceScale = distances[last] > 0.0D ? length / distances[last] : 0.0D;
    double timeScale = seconds[last] > 0.0D ? duration / seconds[last] : 0.0D;
    double cap = path.x[to];
    int edge = from;
    for (int s = 0; s <= last; s++) {
      double x = path.x[from] + distances[s] * distanceScale;
      double time = path.departure[from] + seconds[s] * timeScale;
      while (edge + 1 < to && path.x[edge + 1] <= x) {
        edge++;
      }
      if (s == 0) {
        front.hold(time);
      }
      double reach = Math.max(path.x[edge + 1], x + reach(speeds[s], rules));
      front.advance(time, Math.min(cap, reach));
    }
  }

  /** 没有轨迹的一条边：两端按平均速度算前沿（停车点起步时速度为零），进停车站时封顶到站。 */
  private static void edgeAverage(
      Path path, int k, TimetableBuildOptions.Following rules, Front front) {
    int points = path.nodes.size();
    double cap = path.x[path.nextStopAfter(k)];
    double speed = path.speed(k);
    double startSpeed = path.stop[k] ? 0.0D : speed;
    front.hold(path.departure[k]);
    front.advance(
        path.departure[k],
        Math.min(cap, Math.max(path.x[k + 1], path.x[k] + reach(startSpeed, rules))));
    int after = Math.min(points - 1, k + 2);
    double end =
        path.stop[k + 1]
            ? path.x[k + 1]
            : Math.min(cap, Math.max(path.x[after], path.x[k + 1] + reach(speed, rules)));
    front.advance(path.arrival[k + 1], end);
  }

  /**
   * 从停车点 {@code from} 发车前要先拿到的前沿：至少 {@code departureGateEdges} 条边，不足授权余量时继续往前，不在下一停车点截止；
   * 没有发车门控时只到停车点本身（起步后由制动距离加余量往前要）。
   */
  private static double departureGate(Path path, int from, TimetableBuildOptions.Following rules) {
    int last = path.nodes.size() - 1;
    int gate = rules.departureGateEdges();
    if (gate <= 0) {
      return path.x[from];
    }
    int to = Math.min(last, from + gate);
    while (to < last && path.x[to] - path.x[from] < rules.marginBlocks()) {
      to++;
    }
    // 只有后车已完整进入选区，才可在共享站间按制动前沿估算。前一站出发时车尾仍在入口外，
    // MovingAuthority 不能接管，先前要求的固定资源不能被之后的曲线覆盖。
    if (path.entries.containsKey(from)) {
      return Math.min(path.x[to], path.x[from] + Math.max(1.0D, rules.marginBlocks()));
    }
    return path.x[to];
  }

  /** 制动距离加授权余量。 */
  static double reach(double speed, TimetableBuildOptions.Following rules) {
    return speed * speed / (2.0D * rules.decelBps2()) + rules.marginBlocks();
  }

  /**
   * 作为前车，每个点（以及从它出发的那条边）最早什么时候放出。
   *
   * <p>运行时在车头走到交路节点、或经过路径点与道岔（{@link RearGuardWindow#tracksIntermediateNode}）时记一次进度，
   * 尾部保护从那个节点往回量：先覆盖车长，再多留 {@code rearGuardEdges} 条边（{@link RearGuardWindow#retainedEdges}），
   * 这之外的资源在下一个调度 tick 释放。所以点 k 在车头第一次到达"往回量落不到 k"的进度节点时放出，再加一个 tick；走完交路也落不到的， 按终点到达再加一个 tick 算。
   */
  private static double[] releaseTimes(
      Path path,
      Map<NodeId, NodeType> types,
      TimetableBuildOptions.Following rules,
      long trainLengthBlocks) {
    int points = path.nodes.size();
    double[] release = new double[points];
    double tick = rules.tickSeconds();
    int released = 0;
    for (int head = 1; head < points && released < points; head++) {
      if (!path.routeNode[head]
          && !RearGuardWindow.tracksIntermediateNode(types.get(path.nodes.get(head)))) {
        continue;
      }
      int at = head;
      int retained =
          RearGuardWindow.retainedEdges(
              at,
              back -> path.edges.get(at - 1 - back).lengthBlocks(),
              trainLengthBlocks,
              rules.rearGuardEdges());
      for (; released < at - retained; released++) {
        release[released] = path.arrival[at] + tick;
      }
    }
    for (; released < points; released++) {
      release[released] = path.arrival[points - 1] + tick;
    }
    for (var selected : path.entries.entrySet()) {
      // 只有入口节点可解除整条站间边的额外拖延。不得提前释放入口固定边自己的车身和尾部保护。
      int entry = selected.getKey();
      double clear = path.departure[entry] + selected.getValue().enterClear() + tick;
      release[entry] = Math.min(release[entry], Math.max(release[entry - 1], clear));
    }
    return release;
  }

  /** 交路走过的点与边：相邻两段在停车站处共用一个点，那个点的到达与发车不同。 */
  private static final class Path {
    final List<NodeId> nodes = new ArrayList<>();
    final List<RailEdge> edges = new ArrayList<>();
    final double[] x;
    final double[] arrival;
    final double[] departure;
    final boolean[] routeNode;
    final boolean[] stop;

    final Map<Integer, StationSharing> entries = new HashMap<>();
    final Map<Integer, StationSharing> exits = new HashMap<>();

    private Path(TimetableConflictChecker.RouteProfile profile, List<StationSharing> sharing) {
      List<Double> x = new ArrayList<>();
      List<Double> arrival = new ArrayList<>();
      List<Double> departure = new ArrayList<>();
      List<Boolean> routeNode = new ArrayList<>();
      List<Boolean> stop = new ArrayList<>();

      List<TimetableStop> stops = profile.stops();
      for (TimetableTimingCalculator.SegmentTiming segment : profile.segments()) {
        List<NodeId> segmentNodes = segment.nodes();
        if (segmentNodes.isEmpty()) {
          continue;
        }
        if (nodes.isEmpty()) {
          nodes.add(segmentNodes.get(0));
          x.add(0.0D);
          arrival.add((double) segment.nodeOffsets().get(0));
          departure.add((double) segment.nodeOffsets().get(0));
          routeNode.add(true);
          stop.add(true);
        } else {
          // 与上一段的末点是同一个点：到达已记，这里记发车（停站之后）。
          departure.set(departure.size() - 1, (double) segment.nodeOffsets().get(0));
        }
        for (int k = 0; k < segment.edges().size(); k++) {
          RailEdge edge = segment.edges().get(k);
          edges.add(edge);
          nodes.add(segmentNodes.get(k + 1));
          x.add(x.get(x.size() - 1) + Math.max(0, edge.lengthBlocks()));
          double at = segment.nodeOffsets().get(k + 1);
          arrival.add(at);
          departure.add(at);
          boolean end = k + 1 == segment.edges().size();
          routeNode.add(end);
          stop.add(end && stopsAt(stops, segment.toStop()));
        }
      }
      // 选区已按交路顺序排列，整条路径只向前扫描一次。
      int entry = 0;
      for (var span : sharing) {
        while (entry < edges.size() && !edges.get(entry).id().equals(span.edge())) {
          entry++;
        }
        int exit = entry + span.span().edges().size();
        if (entry < 1
            || exit >= nodes.size()
            || !nodes.subList(entry, exit + 1).equals(span.span().nodes())) {
          throw new IllegalArgumentException("shared-path");
        }
        entries.put(entry, span);
        exits.put(exit, span);
        entry = exit;
      }
      int n = nodes.size();
      this.x = new double[n];
      this.arrival = new double[n];
      this.departure = new double[n];
      this.routeNode = new boolean[n];
      this.stop = new boolean[n];
      for (int k = 0; k < n; k++) {
        this.x[k] = x.get(k);
        this.arrival[k] = arrival.get(k);
        this.departure[k] = departure.get(k);
        this.routeNode[k] = routeNode.get(k);
        this.stop[k] = stop.get(k);
      }
    }

    private static boolean stopsAt(List<TimetableStop> stops, int index) {
      return index >= 0
          && index < stops.size()
          && stops.get(index).passType() != RouteStopPassType.PASS;
    }

    /** 车头在边 k 上时前方第一个计划停车点（含 k+1）；没有就是最后一个点。 */
    int nextStopAfter(int k) {
      for (int p = k + 1; p < nodes.size(); p++) {
        if (stop[p]) {
          return p;
        }
      }
      return nodes.size() - 1;
    }

    /** 边 k 上的平均速度。 */
    double speed(int k) {
      double seconds = arrival[k + 1] - departure[k];
      double length = x[k + 1] - x[k];
      return seconds > 0.0D ? length / seconds : length;
    }
  }
}
