package org.fetarute.fetaruteTCAddon.dispatcher.graph;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockShortfall;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockSplit;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;

/**
 * 汇总同一 {@link EdgeId} 的多条成功探索候选。
 *
 * <p>长度始终取最短值，但物理足迹保留每条成功候选经过的全部方块。这样道岔存在多个可达进路时，不会因为较短候选先到达就漏掉另一条进路上的真实平交冲突。
 *
 * <p>自动闭塞切分只在各候选走的是同一条轨迹时才保留（取最短候选的方案）：轨迹不同说明中间有按当时扳向走的道岔，按其中一条切会漏掉另一条进路， 宁可整段不切。
 * 比较的是去掉两端节点自身轨道段之后的中间轨迹：道岔节点还会从相邻轨道起步，这类候选少了道岔那一段，但中间走的是同一条线。
 * 少切的情况同样取最短候选的；方案因轨迹不同或没取全被整段放弃时，另记成一次少切。
 *
 * <p>该累加器由主线程探索任务独占，不提供并发写入保证。
 */
public final class ExploredRailEdgeAccumulator {

  private int shortestLengthBlocks = Integer.MAX_VALUE;
  private final Set<RailFootprintCell> cells = new TreeSet<>();
  private final Map<NodeId, Set<RailFootprintCell>> endpointCells = new HashMap<>();
  private boolean hasCandidate;
  private boolean everyCandidateCaptured = true;
  private Set<RailFootprintCell> firstInteriorCells;
  private boolean singleTrack = true;
  private Optional<AutoBlockSplit> shortestSplit = Optional.empty();
  private Optional<AutoBlockShortfall> shortestShortfall = Optional.empty();

  /**
   * 按有名端点汇总候选在中间轨迹之外的足迹。反向探索时起终点互换，不能按候选到达顺序决定归属。
   *
   * @param endpoint 当前候选的起点或终点
   * @param footprint 已计入候选总足迹的端部轨道段
   */
  public void recordEndpoint(NodeId endpoint, Collection<RailFootprintCell> footprint) {
    endpointCells.computeIfAbsent(endpoint, ignored -> new TreeSet<>()).addAll(footprint);
  }

  /**
   * 记录一条已到达目标节点的候选进路。
   *
   * @param lengthBlocks 候选长度
   * @param candidateCells 该候选的实际三维轨迹方块；空集合表示本次足迹取证失败
   */
  public void recordCandidate(int lengthBlocks, Collection<RailFootprintCell> candidateCells) {
    Objects.requireNonNull(candidateCells, "candidateCells");
    recordCandidate(lengthBlocks, candidateCells, !candidateCells.isEmpty());
  }

  /**
   * 记录一条候选进路，并显式声明全过程是否均取得可解释的轨迹。
   *
   * @param lengthBlocks 候选长度
   * @param candidateCells 已成功取得的三维轨迹方块
   * @param footprintCaptured 是否完整取得该候选经过的每段轨迹
   */
  public void recordCandidate(
      int lengthBlocks, Collection<RailFootprintCell> candidateCells, boolean footprintCaptured) {
    recordCandidate(lengthBlocks, candidateCells, footprintCaptured, Optional.empty(), Set.of());
  }

  /**
   * 记录一条候选进路及其自动闭塞切分方案（切够了或不需要切）。
   *
   * @see #recordCandidate(int, Collection, boolean, Optional, Optional, Collection)
   */
  public void recordCandidate(
      int lengthBlocks,
      Collection<RailFootprintCell> candidateCells,
      boolean footprintCaptured,
      Optional<AutoBlockSplit> split,
      Collection<RailFootprintCell> interiorCells) {
    recordCandidate(
        lengthBlocks, candidateCells, footprintCaptured, split, Optional.empty(), interiorCells);
  }

  /**
   * 记录一条候选进路及其自动闭塞切分方案。
   *
   * @param lengthBlocks 候选长度
   * @param candidateCells 已成功取得的三维轨迹方块
   * @param footprintCaptured 是否完整取得该候选经过的每段轨迹
   * @param split 按这条候选的行走证据算出的切分方案
   * @param shortfall 这条候选没切够时的情况
   * @param interiorCells 去掉两端节点自身轨道段后的中间轨迹，用来判断各候选是否同一条线
   */
  public void recordCandidate(
      int lengthBlocks,
      Collection<RailFootprintCell> candidateCells,
      boolean footprintCaptured,
      Optional<AutoBlockSplit> split,
      Optional<AutoBlockShortfall> shortfall,
      Collection<RailFootprintCell> interiorCells) {
    if (lengthBlocks <= 0) {
      throw new IllegalArgumentException("lengthBlocks 必须为正数");
    }
    Objects.requireNonNull(candidateCells, "candidateCells");
    Objects.requireNonNull(split, "split");
    Objects.requireNonNull(shortfall, "shortfall");
    Objects.requireNonNull(interiorCells, "interiorCells");
    if (!hasCandidate || lengthBlocks < shortestLengthBlocks) {
      shortestSplit = split;
      shortestShortfall = shortfall;
    }
    hasCandidate = true;
    shortestLengthBlocks = Math.min(shortestLengthBlocks, lengthBlocks);
    if (!footprintCaptured || candidateCells.isEmpty()) {
      everyCandidateCaptured = false;
    }
    if (firstInteriorCells == null) {
      firstInteriorCells = new TreeSet<>(interiorCells);
    } else if (singleTrack && !firstInteriorCells.equals(new TreeSet<>(interiorCells))) {
      singleTrack = false;
    }
    cells.addAll(candidateCells);
  }

  /**
   * 生成当前不可变快照。
   *
   * @param explorationComplete 所属探索任务是否已经自然完成
   * @return 长度与足迹快照
   * @throws IllegalStateException 尚未记录任何成功候选时抛出
   */
  public ExploredRailEdge snapshot(boolean explorationComplete) {
    if (!hasCandidate) {
      throw new IllegalStateException("尚未记录成功候选");
    }
    boolean footprintComplete = explorationComplete && everyCandidateCaptured && !cells.isEmpty();
    boolean splitKept = singleTrack && everyCandidateCaptured;
    return new ExploredRailEdge(
        shortestLengthBlocks,
        new RailEdgeFootprint(RailEdgeFootprint.CURRENT_FORMAT_VERSION, footprintComplete, cells),
        splitKept ? shortestSplit.map(this::includeEndpoints) : Optional.empty(),
        splitKept || shortestSplit.isEmpty() ? shortestShortfall : Optional.of(abandoned()));
  }

  /** 最短走行决定里程和切点。其他走行多出的端部足迹仅并入同一端的子区间，保留中间各段的独立联锁范围。 */
  private AutoBlockSplit includeEndpoints(AutoBlockSplit split) {
    var segments = new ArrayList<>(split.cells());
    boolean changed = false;
    for (var entry : endpointCells.entrySet()) {
      int index = split.from().equals(entry.getKey()) ? 0 : segments.size() - 1;
      var original = segments.get(index);
      if (!original.containsAll(entry.getValue())) {
        var merged = new TreeSet<>(original);
        merged.addAll(entry.getValue());
        segments.set(index, merged);
        changed = true;
      }
    }
    return changed
        ? new AutoBlockSplit(split.from(), split.anchors(), split.lengths(), segments)
        : split;
  }

  /**
   * 最短候选的方案被整段放弃：应切个数照旧，一个都没切。
   *
   * <p>核对位置先取原来没切成的目标；方案本来切够了（或说不出那个位置）时取方案的第一个闭塞点方块，那里就在这条区间上。
   */
  private AutoBlockShortfall abandoned() {
    AutoBlockShortfall.Reason reason =
        singleTrack
            ? AutoBlockShortfall.Reason.FOOTPRINT_INCOMPLETE
            : AutoBlockShortfall.Reason.TRACKS_DIFFER;
    AutoBlockSplit split = shortestSplit.orElseThrow();
    var firstAnchor = Optional.of(split.anchors().get(0).anchorBlock());
    return shortestShortfall
        .map(partial -> partial.dropped(reason, 0))
        .map(
            dropped ->
                dropped.location().isPresent()
                    ? dropped
                    : new AutoBlockShortfall(dropped.wanted(), 0, dropped.reasons(), firstAnchor))
        .orElseGet(
            () ->
                new AutoBlockShortfall(
                    split.anchors().size(), 0, java.util.EnumSet.of(reason), firstAnchor));
  }
}
