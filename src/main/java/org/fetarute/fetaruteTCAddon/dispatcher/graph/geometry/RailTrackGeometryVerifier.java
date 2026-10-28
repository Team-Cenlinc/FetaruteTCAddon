package org.fetarute.fetaruteTCAddon.dispatcher.graph.geometry;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;

/**
 * 在主线程分批核对快照几何；未完成核对的区间始终封锁。
 *
 * <p>每 tick 最多读取 128 个方块，时间预算 2ms；不加载区块，不在异步线程访问 Bukkit/TCC。 区间中任一摘要变化、不可读或凭据缺失都保留封锁，只有新图能重新开始认证。
 * 只核对换图时仍在等待的区间（见 {@code RailGraphService#activateSnapshot}）。
 *
 * <p>编辑 epoch 变化后不从头重来：已读的方块摘要作废，正在核对的区间从第一个方块重读，已核完的区间不再重核——编辑之后改动处由待重建封锁拦住。 一直有人改轨时核对仍能推进。
 *
 * <p>建图内存态额外对照完整足迹；重启后的稀疏联锁目录不含全线足迹，此时使用探索时完整采集、经存储校验的独立几何凭据，不能把缺少联锁足迹误判为几何凭据缺失。
 *
 * <p>没有凭据的旧区间（凭据功能之前建的图）若带完整足迹且足迹上全是普通轨道，按现场采用；有 TCC 轨道或没有足迹的仍判凭据缺失，须重建。采用不写库，每次启动重新核对。
 */
public final class RailTrackGeometryVerifier implements Runnable {
  private final RailGraphService graphs;
  private final BiFunction<UUID, RailFootprintCell, Optional<String>> reader;
  private final Map<UUID, Check> checks = new HashMap<>();
  private final LongSupplier nanoTime;
  private final Consumer<String> warning;

  public RailTrackGeometryVerifier(
      RailGraphService graphs, BiFunction<UUID, RailFootprintCell, Optional<String>> reader) {
    this(graphs, reader, System::nanoTime, message -> {});
  }

  public RailTrackGeometryVerifier(
      RailGraphService graphs,
      BiFunction<UUID, RailFootprintCell, Optional<String>> reader,
      Consumer<String> warning) {
    this(graphs, reader, System::nanoTime, warning);
  }

  RailTrackGeometryVerifier(
      RailGraphService graphs,
      BiFunction<UUID, RailFootprintCell, Optional<String>> reader,
      LongSupplier nanoTime,
      Consumer<String> warning) {
    this.graphs = Objects.requireNonNull(graphs, "graphs");
    this.reader = Objects.requireNonNull(reader, "reader");
    this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
    this.warning = Objects.requireNonNull(warning, "warning");
  }

  @Override
  public void run() {
    var snapshots = graphs.snapshotAll();
    checks.keySet().retainAll(snapshots.keySet());
    long deadline = nanoTime.getAsLong() + 2_000_000L;
    int remaining = 128;
    for (var entry : snapshots.entrySet()) {
      UUID world = entry.getKey();
      RailGraphService.RailGraphSnapshot snapshot = entry.getValue();
      RailGraph graph = snapshot.graph();
      long epoch = graphs.trackSourceEpoch(world);
      Check check = checks.get(world);
      // 按快照对象认换没换图：同一张图再换上一次，等待名单也是新的
      if (check == null || check.snapshot != snapshot) {
        check = new Check(snapshot, epoch, waiting(world));
        checks.put(world, check);
      } else if (check.epoch != epoch) {
        check.restartReads(epoch);
      }
      while (!check.edges.isEmpty() && remaining > 0 && nanoTime.getAsLong() < deadline) {
        EdgeId edge = check.edges.peek();
        if (check.cells == null) {
          Optional<Expected> expected = expected(check, graph, edge);
          if (expected.isEmpty()) {
            graphs.finishTrackGeometryCheck(world, graph, edge, TrackGeometryStatus.MISSING);
            report(check, world, TrackGeometryStatus.MISSING);
            check.edges.remove();
            remaining--;
            continue;
          }
          check.cells = expected.get().cells().entrySet().iterator();
          check.mismatch = expected.get().mismatch();
        }
        var sample = check.cells.next();
        Optional<String> actual;
        try {
          actual =
              Objects.requireNonNull(
                  check.actual.computeIfAbsent(sample.getKey(), cell -> reader.apply(world, cell)));
        } catch (RuntimeException | LinkageError ex) {
          actual = Optional.empty();
        }
        remaining--;
        TrackGeometryStatus failure =
            actual.isEmpty()
                ? TrackGeometryStatus.UNREADABLE
                : actual.get().equals(sample.getValue())
                    ? TrackGeometryStatus.VERIFIED
                    : check.mismatch;
        if (failure != TrackGeometryStatus.VERIFIED || !check.cells.hasNext()) {
          graphs.finishTrackGeometryCheck(
              world, graph, edge, failure, Optional.of(sample.getKey()));
          report(check, world, failure);
          check.edges.remove();
          check.cells = null;
        }
      }
    }
  }

  /** 换图时仍在等待核验的区间，按区间排好（核对次序每次一样）。 */
  private Set<EdgeId> waiting(UUID world) {
    Set<EdgeId> waiting = new TreeSet<>();
    graphs
        .trackGeometryIssues(world)
        .forEach(
            (edge, issue) -> {
              if (issue.status() == TrackGeometryStatus.WAITING) {
                waiting.add(edge);
              }
            });
    return waiting;
  }

  /**
   * 区间要逐个方块对上的摘要；凭据缺失时为空。
   *
   * <p>有凭据：建图内存态的足迹与凭据方块须一致，对不上算凭据缺失；摘要不一致算轨道变了。没有凭据但有足迹的旧区间：足迹上每个方块都该读出普通轨道，读出 TCC
   * 轨道仍算凭据缺失（要重建取得凭据，不能拿现场给旧图背书）。
   */
  private static Optional<Expected> expected(Check check, RailGraph graph, EdgeId edge) {
    RailTrackGeometry geometry = graph.trackGeometry().get(edge);
    Set<RailFootprintCell> footprint = check.footprints.getOrDefault(edge, Set.of());
    if (geometry != null && !geometry.cells().isEmpty()) {
      if (check.hasFootprints && !geometry.cells().keySet().equals(footprint)) {
        return Optional.empty();
      }
      return Optional.of(new Expected(geometry.cells(), TrackGeometryStatus.CHANGED));
    }
    if (footprint.isEmpty()) {
      return Optional.empty();
    }
    Map<RailFootprintCell, String> plain = new TreeMap<>();
    footprint.forEach(cell -> plain.put(cell, RailTrackGeometrySources.NO_TCC));
    return Optional.of(new Expected(plain, TrackGeometryStatus.MISSING));
  }

  /**
   * 一条区间的核对依据。
   *
   * @param cells 方块 → 应读出的摘要
   * @param mismatch 读出的摘要对不上时的结论
   */
  private record Expected(Map<RailFootprintCell, String> cells, TrackGeometryStatus mismatch) {}

  /** 每个图版本的每类问题只提醒一次，旧快照缺凭据时也不会按区间刷屏。 */
  private void report(Check check, UUID world, TrackGeometryStatus failure) {
    if (failure != TrackGeometryStatus.VERIFIED && check.reported.add(failure)) {
      warning.accept(
          "轨道几何核验未通过，相关有名区间保持封锁: world="
              + world
              + " reason="
              + failure
              + "；请用 /fta graph rebuild list 查看明细，重建相关区间后恢复");
    }
  }

  private static final class Check {
    private final RailGraphService.RailGraphSnapshot snapshot;
    private long epoch;
    private final ArrayDeque<EdgeId> edges;
    private final Map<EdgeId, Set<RailFootprintCell>> footprints;
    private final boolean hasFootprints;
    private final Map<RailFootprintCell, Optional<String>> actual = new HashMap<>();
    private final Set<TrackGeometryStatus> reported = new HashSet<>();
    private Iterator<Map.Entry<RailFootprintCell, String>> cells;
    private TrackGeometryStatus mismatch = TrackGeometryStatus.CHANGED;

    private Check(RailGraphService.RailGraphSnapshot snapshot, long epoch, Set<EdgeId> waiting) {
      this.snapshot = snapshot;
      RailGraph graph = snapshot.graph();
      this.epoch = epoch;
      hasFootprints = RailGraphService.cellIndexOf(graph).isPresent();
      footprints =
          RailGraphService.cellIndexOf(graph)
              .map(state -> state.footprintCellsByEdge())
              .orElse(Map.of());
      edges = new ArrayDeque<>(waiting);
    }

    /** 轨道改过：已读的摘要作废，正在核对的区间从头读。 */
    private void restartReads(long epoch) {
      this.epoch = epoch;
      actual.clear();
      cells = null;
    }
  }
}
