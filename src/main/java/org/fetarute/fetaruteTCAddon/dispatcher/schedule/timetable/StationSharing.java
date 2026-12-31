package org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.model.RouteStopPassType;
import org.fetarute.fetaruteTCAddon.dispatcher.cbtc.StationSpan;
import org.fetarute.fetaruteTCAddon.dispatcher.eta.model.RunTimeModel;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableConflictChecker.RouteProfile;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableTimingCalculator.SegmentTiming;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.scope.NeighborTimetable;

/**
 * 同向共享站间。轨迹投影只在编表准备期进行，后续排班只读秒数。
 *
 * @param span 两停车点间完整走行，含中间通过点
 * @param enterClear 车尾离开发车站保护范围的时刻
 * @param tracking 前车作为领车时，所有后车型沿途制动前沿与其保护尾之间需要的最大发车时间差
 * @param stationNeed 本车制动前沿首次需要到达站的时刻
 * @param earliestNeed 同向所有后车型中最早需要到达站的时刻
 * @param exitTrajectory 出口有通过点时，固定前瞻复用的原始曲线
 * @param exitClear 到达站发车到保护尾出清的秒数
 */
record StationSharing(
    SegmentTiming span,
    int enterClear,
    int tracking,
    int stationNeed,
    int earliestNeed,
    Optional<RunTimeModel.Trajectory> exitTrajectory,
    int exitClear) {
  static final String CAPACITY = "#sharing";

  /** 用首边作为整段的资源键。局部复用、逆向和邻表在投影前已排除。 */
  EdgeId edge() {
    return span.edges().getFirst().id();
  }

  /** 到达站延长停站时须重新量出清时间，无需重算轨迹。 */
  int headway(int start, int clear) {
    return Math.max(tracking, clear - start - earliestNeed);
  }

  /** 邻表不参与本轮调相。选区内任一边可能反用、有外部占用或同一交路重复经过，都按固定闭塞。 */
  static Map<UUID, List<StationSharing>> select(
      RailGraph graph,
      Collection<RouteProfile> profiles,
      List<NeighborTimetable> neighbors,
      TimetableBuildOptions.Following rules,
      BlockingTimes.Trajectories trajectories) {
    if (!rules.cbtc() || graph == null || rules.trainLengthBlocks().isEmpty()) {
      return Map.of();
    }
    Set<EdgeId> excluded = new HashSet<>();
    for (var neighbor : neighbors) {
      for (var profile : neighbor.profiles().values()) {
        for (var segment : profile.segments()) {
          segment.edges().forEach(edge -> excluded.add(edge.id()));
        }
      }
    }
    Map<EdgeId, List<Use>> uses = new HashMap<>();
    Map<EdgeId, Integer> durations = new HashMap<>();
    for (RouteProfile profile : profiles) {
      Set<EdgeId> seen = new HashSet<>();
      var runs = new ArrayList<SegmentTiming>();
      var segments = profile.segments();
      for (int i = 0; i < segments.size(); ) {
        int start = i++;
        while (i < segments.size()
            && i < profile.stops().size()
            && profile.stops().get(i).passType() == RouteStopPassType.PASS) {
          i++;
        }
        runs.add(through(segments.subList(start, i)));
      }
      for (int i = 0; i < runs.size(); i++) {
        var run = runs.get(i);
        if (run.edges().isEmpty()) {
          continue;
        }
        var use = new Use(profile, runs, i);
        for (var rail : run.edges()) {
          var group = uses.computeIfAbsent(rail.id(), ignored -> new ArrayList<>());
          // 同一条物理边上只要有一条交路反用或只走局部，就不能用整段的两份窗口取代固定保护。
          if (!seen.add(rail.id())
              || !group.isEmpty() && !group.getFirst().segment().nodes().equals(run.nodes())) {
            excluded.add(rail.id());
          }
          group.add(use);
        }
        durations.merge(run.edges().getFirst().id(), duration(run), Math::max);
      }
    }
    // 同一入口或出口保护边不可同时属于两段。按走行时长优先，规范边号破同分。
    Map<UUID, List<StationSharing>> result = new HashMap<>();
    var candidates =
        durations.keySet().stream()
            .filter(edge -> !excluded.contains(edge))
            .sorted(
                Comparator.<EdgeId>comparingInt(durations::get)
                    .reversed()
                    .thenComparing(Comparator.naturalOrder()))
            .toList();
    for (EdgeId edge : candidates) {
      List<Use> group = uses.get(edge);
      long length =
          group.stream()
              .mapToLong(use -> rules.trainLength(use.profile.routeId()).orElse(0))
              .max()
              .orElseThrow();
      var projections = new ArrayList<Projection>();
      var protectedEdges = new HashSet<EdgeId>();
      for (Use use : group) {
        var projection = use.project(graph, excluded, protectedEdges, length, rules, trajectories);
        if (projection.isEmpty()) {
          break;
        }
        projections.add(projection.get());
      }
      if (projections.size() != group.size()) {
        continue;
      }
      excluded.addAll(protectedEdges);
      int earliest = projections.stream().mapToInt(Projection::stationNeed).min().orElseThrow();
      for (int i = 0; i < group.size(); i++) {
        var leader = projections.get(i);
        int gap = leader.enterClear();
        for (var follower : projections) {
          gap =
              Math.max(gap, leader.run().gap(follower.run(), StationSpan.clearance(length), rules));
        }
        var shared =
            new StationSharing(
                group.get(i).segment(),
                leader.enterClear(),
                gap,
                leader.stationNeed(),
                earliest,
                leader.exitTrajectory(),
                leader.exitClear());
        result
            .computeIfAbsent(group.get(i).profile().routeId(), unused -> new ArrayList<>())
            .add(shared);
      }
    }
    result.replaceAll(
        (id, spans) -> {
          spans.sort(Comparator.comparingInt(s -> s.span().fromStop()));
          return List.copyOf(spans);
        });
    return Map.copyOf(result);
  }

  /** 只在同一站间的车型相互核对期间保留逐点米秒数据。 */
  private record Projection(
      Curve run,
      int enterClear,
      int stationNeed,
      Optional<RunTimeModel.Trajectory> exitTrajectory,
      int exitClear) {}

  /** 还原算时分时从停车点到停车点的走行。交路明写的 PASS 与图展开的区间点使用相同里程。 */
  private static SegmentTiming through(List<SegmentTiming> legs) {
    var first = legs.getFirst();
    if (legs.size() == 1) {
      return first;
    }
    var nodes = new ArrayList<NodeId>();
    var edges = new ArrayList<RailEdge>();
    var offsets = new ArrayList<Integer>();
    nodes.add(first.nodes().getFirst());
    offsets.add(first.nodeOffsets().getFirst());
    for (var leg : legs) {
      nodes.addAll(leg.nodes().subList(1, leg.nodes().size()));
      edges.addAll(leg.edges());
      offsets.addAll(leg.nodeOffsets().subList(1, leg.nodeOffsets().size()));
    }
    return new SegmentTiming(first.fromStop(), legs.getLast().toStop(), nodes, edges, offsets);
  }

  private static int duration(SegmentTiming run) {
    return run.nodeOffsets().getLast() - run.nodeOffsets().getFirst();
  }

  /** 同一物理边上的所有车型必须能投影到相同边界，不能让固定足迹和分段足迹错开。 */
  private record Use(RouteProfile profile, List<SegmentTiming> runs, int index) {
    SegmentTiming segment() {
      return runs.get(index);
    }

    Optional<Projection> project(
        RailGraph graph,
        Set<EdgeId> excluded,
        Set<EdgeId> protectedEdges,
        long length,
        TimetableBuildOptions.Following rules,
        BlockingTimes.Trajectories trajectories) {
      if (index == 0
          || index + 1 >= runs.size()
          || rules.trainLength(profile.routeId()).isEmpty()) {
        return Optional.empty();
      }
      var before = runs.get(index - 1);
      var segment = segment();
      var after = runs.get(index + 1);
      if (before.edges().isEmpty()
          || after.edges().isEmpty()
          || after.toStop() >= profile.stops().size()
          || profile.stops().get(after.toStop()).passType() == RouteStopPassType.PASS) {
        return Optional.empty();
      }
      // 保护边取实际轨道上的相邻边，不要求相邻两站也都是直连。
      int until = after.toStop();
      NodeId end;
      if (after.edges().size() >= 2) {
        end = after.nodes().get(2);
      } else {
        if (index + 2 >= runs.size() || runs.get(index + 2).edges().isEmpty()) {
          return Optional.empty();
        }
        end = runs.get(index + 2).nodes().get(1);
        until++;
      }
      var segments = profile.segments();
      for (int stop = segment.fromStop() - 1; stop <= until; stop++) {
        var id =
            stop == 0
                ? segments.getFirst().nodes().getFirst()
                : segments.get(stop - 1).nodes().getLast();
        if (stop >= profile.stops().size()
            || stop >= profile.platforms().size()
            || !profile.stops().get(stop).nodeId().orElse("").equals(id.value())
            || profile.platforms().get(stop).dynamic()) {
          return Optional.empty();
        }
      }
      var path = new ArrayList<NodeId>();
      path.add(before.nodes().get(before.nodes().size() - 2));
      path.addAll(segment.nodes());
      path.add(after.nodes().get(1));
      path.add(end);
      for (int k = 1; k < path.size(); k++) {
        var protectedEdge = EdgeId.undirected(path.get(k - 1), path.get(k));
        protectedEdges.add(protectedEdge);
        if (excluded.contains(protectedEdge)) {
          return Optional.empty();
        }
      }
      double distance = segment.edges().stream().mapToDouble(RailEdge::lengthBlocks).sum();
      double clearance = StationSpan.clearance(length);
      if (distance <= 2 * clearance || !StationSpan.supported(graph, path, length)) {
        return Optional.empty();
      }
      var model = trajectories.forRoute(profile.routeId());
      var curve = curveOf(model, segment);
      var next = curveOf(model, after);
      if (curve.isEmpty() || next.isEmpty()) {
        return Optional.empty();
      }
      var run = curve.get();
      int need = run.need(distance - clearance, rules);
      int enter = run.clear(length + clearance);
      int exit = next.get().clear(clearance);
      if (need <= 0 || enter < 0 || exit < 0) {
        return Optional.empty();
      }
      return Optional.of(
          new Projection(
              run,
              enter,
              need,
              after.edges().size() > 1 ? Optional.of(next.get().source()) : Optional.empty(),
              exit));
    }
  }

  /** 与闭塞前沿一样将曲线对齐到表定时分。缺失或异常的采样不能用平均速度猜测交接。 */
  private static Optional<Curve> curveOf(BlockingTimes.Trajectories model, SegmentTiming segment) {
    var value = model.of(new RunTimeModel.Run(segment.nodes(), segment.edges(), 0, true));
    if (value.isEmpty() || value.get().samples() < 2) {
      return Optional.empty();
    }
    double[] x = value.get().distance();
    double[] t = value.get().seconds();
    double[] speed = value.get().speed();
    int last = x.length - 1;
    if (x[0] != 0 || t[0] != 0 || !(x[last] > 0) || !(t[last] > 0)) {
      return Optional.empty();
    }
    double scale = segment.edges().stream().mapToDouble(RailEdge::lengthBlocks).sum() / x[last];
    double seconds = duration(segment) / t[last];
    for (int s = 0; s <= last; s++) {
      x[s] *= scale;
      t[s] *= seconds;
      if (!Double.isFinite(x[s] + t[s] + speed[s])
          || speed[s] < 0
          || s > 0 && (x[s] <= x[s - 1] || t[s] <= t[s - 1])) {
        return Optional.empty();
      }
    }
    return Optional.of(new Curve(x, t, speed, value.get()));
  }

  private record Curve(double[] x, double[] t, double[] speed, RunTimeModel.Trajectory source) {
    /** 两条按里程排序的曲线只需各走一遍。后车的最远制动前沿不能越过前车保护尾，前沿回缩时沿用已核验的最远位置。到站后的等待由实际站停和出口出清另算，不把停站压进运行曲线。 */
    int gap(Curve follower, double clearance, TimetableBuildOptions.Following rules) {
      int leader = 0;
      int seconds = 0;
      for (int i = 0; i < follower.x.length; i++) {
        double target = follower.x[i] + BlockingTimes.reach(follower.speed[i], rules) + clearance;
        while (leader < x.length && x[leader] <= target) {
          leader++;
        }
        if (leader == x.length) {
          break;
        }
        seconds =
            Math.max(
                seconds,
                (int) Math.ceil(t[leader]) - (int) Math.floor(follower.t[Math.max(0, i - 1)]));
      }
      return seconds;
    }

    /** 释放取越界后的采样，要用取越界前的采样，避免离散采样多算可用时间。 */
    int clear(double position) {
      for (int i = 0; i < x.length; i++) {
        if (x[i] > position) {
          return (int) Math.ceil(t[i]);
        }
      }
      return -1;
    }

    int need(double position, TimetableBuildOptions.Following rules) {
      for (int i = 0; i < x.length; i++) {
        if (x[i] + BlockingTimes.reach(speed[i], rules) >= position) {
          return (int) Math.floor(t[Math.max(0, i - 1)]);
        }
      }
      return 0;
    }
  }
}
