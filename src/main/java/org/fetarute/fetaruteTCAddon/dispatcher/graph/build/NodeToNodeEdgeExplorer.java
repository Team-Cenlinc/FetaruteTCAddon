package org.fetarute.fetaruteTCAddon.dispatcher.graph.build;

import com.bergerkiller.bukkit.tc.controller.components.RailJunction;
import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.controller.components.RailState;
import com.bergerkiller.bukkit.tc.rails.RailLookup.TrackedSign;
import com.bergerkiller.bukkit.tc.rails.type.RailType;
import com.bergerkiller.bukkit.tc.utils.TrackWalkingPoint;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.ExploredRailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.ExploredRailEdgeAccumulator;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockIds;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockPlanner;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockSettings;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockShortfall;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockSplit;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockTrackProbe;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.TrainCartsAutoBlockTrackProbe;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.geometry.RailTrackGeometrySources;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailPathFootprintRasterizer;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SwitcherSignDefinitionParser;
import org.fetarute.fetaruteTCAddon.integration.tcc.TccNodePositions;

/**
 * 使用 TrainCarts 的 {@link TrackWalkingPoint} 从节点出发探索到下一个节点的边。
 *
 * <p>优势：
 *
 * <ul>
 *   <li>不会遍历无节点的轨道（如废弃矿井）
 *   <li>遇到节点就停止，边长取 TC 几何距离与实际轨道方块步数的较大值
 *   <li>使用 TC 原生轨道行走逻辑，更准确
 * </ul>
 *
 * <p>流程：
 *
 * <ol>
 *   <li>从节点锚点获取 RailState
 *   <li>获取该位置的所有 RailJunction（道岔方向）
 *   <li>沿每个方向用 TrackWalkingPoint 走
 *   <li>每走一步检查是否到达另一个节点的锚点
 *   <li>到达则记录边，否则继续走直到超过 maxDistance
 * </ol>
 *
 * <p>超过 maxDistance 仍未遇到节点的方向按尽头线处理（{@link UnterminatedDirection}）：另一侧视为没有 FTA 节点（非 FTA
 * 轨道或施工中），不产生区间，也不降级本轮足迹证据。上限默认取 {@link EdgeExploreMode#NODE_TO_NODE_MAX_DISTANCE}，
 * 远大于正常区间长度，使"很长但确实接回线网"的区间仍能被发现，而不是被误当成尽头线。
 *
 * <p>开启自动闭塞时，walker 顺路记下经过的每段轨道（进入距离、足迹、能否放点），到达对端后按 {@link AutoBlockPlanner}
 * 给区间附上切分方案；方案随区间证据交给组图，在跨股道过滤之后才执行。
 */
public final class NodeToNodeEdgeExplorer {

  private static final double DEFAULT_MAX_DISTANCE = EdgeExploreMode.NODE_TO_NODE_MAX_DISTANCE;

  /** 每 tick 最大移动步数（大幅增加以提升速度） */
  private static final int DEFAULT_MAX_STEPS_PER_TICK = 2048;

  private static final BlockFace[] FALLBACK_NEIGHBOR_FACES = {
    BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST, BlockFace.UP, BlockFace.DOWN
  };

  private final World world;
  private final Map<RailBlockPos, NodeId> anchorIndex;
  private Optional<Set<RailBlockPos>> sectionRails = Optional.empty();

  /** 端点会向两侧发出 walker，走到本次发现范围外的第一步就结束，不采集外侧轨道。 */
  void limitToRails(Set<RailBlockPos> rails) {
    sectionRails = Optional.of(Set.copyOf(rails));
  }

  private final Set<NodeId> switcherNodeIds;
  private final double maxDistance;
  private final Consumer<String> debugLogger;
  private final Consumer<String> warnLogger;
  private final AutoBlockSettings autoBlockSettings;
  private final AutoBlockTrackProbe autoBlockProbe;

  /** 节点段里短于这个长度就只算节点所在的方块。 */
  private static final double MIN_NODE_SEGMENT_BLOCKS = 1.0e-3;

  /** 哪些轨道的节点段跨着半条连接，长度要沿路径补回；只有 TCC 是这样。 */
  private Predicate<RailPiece> spansConnections = TrainCartsAutoBlockTrackProbe::isTcc;

  /** 读节点真实坐标；写成 lambda，没装 TCC 时不去加载 TCC 的类。 */
  private Function<RailPiece, Optional<Vector>> nodePositions = piece -> TccNodePositions.of(piece);

  /** 已经告警过的零长度区间（同一对节点从几个方向都会撞上，只报一次）。 */
  private final Set<EdgeId> zeroLengthEdges = new HashSet<>();

  private final Queue<EdgeExplorationTask> pendingTasks = new ArrayDeque<>();
  private final Map<EdgeId, ExploredRailEdgeAccumulator> discoveredEdges = new HashMap<>();

  private EdgeExplorationTask currentTask;
  private boolean done = false;
  private boolean footprintEvidenceComplete = true;
  private final Map<RailFootprintCell, Optional<String>> trackGeometry = new HashMap<>();

  /** 本次探索时取得的几何摘要；缺证据的方块不返回，不能在完成时重读现场补齐。 */
  public Map<RailFootprintCell, String> trackGeometry() {
    Map<RailFootprintCell, String> captured = new HashMap<>();
    trackGeometry.forEach(
        (cell, signature) -> signature.ifPresent(value -> captured.put(cell, value)));
    return Map.copyOf(captured);
  }

  /** 超距方向：按尽头线处理，构建结束后汇总提示。 */
  private final Set<UnterminatedDirection> unterminatedDirections = new TreeSet<>();

  /** 走到的 TCC 分岔里一块道岔牌子都没有的（轨道方块），构建结束后汇总提示。 */
  private final Set<RailBlockPos> missingSwitcherJunctions =
      new TreeSet<>(
          Comparator.comparingInt(RailBlockPos::x)
              .thenComparingInt(RailBlockPos::y)
              .thenComparingInt(RailBlockPos::z));

  /** 已经看过有没有道岔牌子的 TCC 轨道段：几条 walker 走过同一段只看一次。 */
  private final Set<RailBlockPos> inspectedTccPieces = new HashSet<>();

  /**
   * 创建边探索器，零长度区间等告警写进调试日志。
   *
   * @param world 世界
   * @param anchorIndex 锚点位置 → 节点 ID 的映射（用于检测是否到达另一个节点）
   * @param debugLogger 调试日志输出
   */
  public NodeToNodeEdgeExplorer(
      World world, Map<RailBlockPos, NodeId> anchorIndex, Consumer<String> debugLogger) {
    this(world, anchorIndex, Set.of(), DEFAULT_MAX_DISTANCE, debugLogger, debugLogger);
  }

  /**
   * 创建边探索器。
   *
   * @param world 世界
   * @param anchorIndex 锚点位置 → 节点 ID 的映射（用于检测是否到达另一个节点）
   * @param switcherNodeIds 道岔节点
   * @param maxDistance 单个方向的探索上限，超过按尽头线处理；非正数取默认值
   * @param debugLogger 调试日志输出
   * @param warnLogger 需要运维处理的告警（零长度区间等）；为空时写进调试日志
   */
  public NodeToNodeEdgeExplorer(
      World world,
      Map<RailBlockPos, NodeId> anchorIndex,
      Set<NodeId> switcherNodeIds,
      double maxDistance,
      Consumer<String> debugLogger,
      Consumer<String> warnLogger) {
    this(
        world,
        anchorIndex,
        switcherNodeIds,
        maxDistance,
        debugLogger,
        warnLogger,
        AutoBlockSettings.disabled(),
        AutoBlockTrackProbe.NONE);
  }

  /**
   * 创建带自动闭塞切分的边探索器。
   *
   * @param autoBlockSettings 自动闭塞配置；关闭时与不切分的构造一致
   * @param autoBlockProbe 判断轨道能否放闭塞点的现场查询
   */
  public NodeToNodeEdgeExplorer(
      World world,
      Map<RailBlockPos, NodeId> anchorIndex,
      Set<NodeId> switcherNodeIds,
      double maxDistance,
      Consumer<String> debugLogger,
      Consumer<String> warnLogger,
      AutoBlockSettings autoBlockSettings,
      AutoBlockTrackProbe autoBlockProbe) {
    this.world = Objects.requireNonNull(world, "world");
    this.anchorIndex = Objects.requireNonNull(anchorIndex, "anchorIndex");
    this.switcherNodeIds = switcherNodeIds == null ? Set.of() : Set.copyOf(switcherNodeIds);
    this.maxDistance = maxDistance > 0 ? maxDistance : DEFAULT_MAX_DISTANCE;
    this.debugLogger = debugLogger != null ? debugLogger : msg -> {};
    this.warnLogger = warnLogger != null ? warnLogger : this.debugLogger;
    this.autoBlockSettings = Objects.requireNonNull(autoBlockSettings, "autoBlockSettings");
    this.autoBlockProbe = Objects.requireNonNull(autoBlockProbe, "autoBlockProbe");
  }

  /**
   * 添加一个节点的所有锚点作为探索起点。
   *
   * @param nodeId 节点 ID
   * @param anchors 该节点的锚点集合
   */
  public void addNode(NodeId nodeId, Set<RailBlockPos> anchors) {
    if (nodeId == null || anchors == null || anchors.isEmpty()) {
      return;
    }
    for (RailBlockPos anchor : anchors) {
      if (anchor == null) {
        continue;
      }
      pendingTasks.add(new EdgeExplorationTask(nodeId, anchor));
    }
  }

  /**
   * 执行一个 tick 的探索。
   *
   * @param deadlineNanos tick 结束时间
   * @return 本 tick 处理的步数
   */
  public int step(long deadlineNanos) {
    return step(deadlineNanos, DEFAULT_MAX_STEPS_PER_TICK);
  }

  /**
   * 执行探索步骤（指定最大步数）。
   *
   * @param deadlineNanos tick 结束时间
   * @param maxSteps 最大步数（-1 表示无限制）
   * @return 本 tick 处理的步数
   */
  public int step(long deadlineNanos, int maxSteps) {
    if (done) {
      return 0;
    }

    int stepsThisTick = 0;

    while (System.nanoTime() < deadlineNanos && (maxSteps < 0 || stepsThisTick < maxSteps)) {
      // 如果没有当前任务，取下一个
      if (currentTask == null) {
        currentTask = pendingTasks.poll();
        if (currentTask == null) {
          done = true;
          return stepsThisTick;
        }
        initializeTask(currentTask);
      }

      // 执行当前任务的一步
      boolean taskDone = stepCurrentTask();
      stepsThisTick++;

      if (taskDone) {
        currentTask = null;
      }
    }

    return stepsThisTick;
  }

  private void initializeTask(EdgeExplorationTask task) {
    RailBlockPos anchor = task.startAnchor;
    Block railBlock = world.getBlockAt(anchor.x(), anchor.y(), anchor.z());

    // 检查是否是有效轨道
    RailPiece piece = RailPiece.create(railBlock);
    if (piece == null || piece.isNone()) {
      markFootprintEvidenceIncomplete("invalid-anchor-rail:" + task.startNodeId.value());
      debugLogger.accept("无效轨道块: " + anchor + " for node " + task.startNodeId);
      return;
    }
    noteJunctionWithoutSwitcher(piece, anchor);

    // 获取该轨道的所有可能方向（道岔）
    List<RailJunction> junctions = piece.getJunctions();
    if (junctions.isEmpty()) {
      // 没有道岔，尝试获取默认方向
      RailState state = RailState.getSpawnState(piece);
      if (state != null && state.railType() != RailType.NONE) {
        task.walkers.add(createWalker(state));
        // 反方向也探索
        RailState reversed = state.clone();
        reversed.position().invertMotion();
        task.walkers.add(createWalker(reversed));
      }
    } else {
      // 从每个道岔方向探索
      for (RailJunction junction : junctions) {
        RailPath.Position pos = junction.position().clone();
        RailState state = new RailState();
        state.setRailPiece(piece);
        // 设置位置 - position 可能是相对或绝对的
        if (pos.relative) {
          pos.makeAbsolute(railBlock);
        }
        RailPath.Position statePos = state.position();
        statePos.posX = pos.posX;
        statePos.posY = pos.posY;
        statePos.posZ = pos.posZ;
        statePos.motX = pos.motX;
        statePos.motY = pos.motY;
        statePos.motZ = pos.motZ;
        statePos.relative = false;
        state.initEnterDirection();
        task.walkers.add(createWalker(state));
      }
    }

    if (switcherNodeIds.contains(task.startNodeId)) {
      addSwitcherNeighborWalkers(task, railBlock);
    }

    if (task.walkers.isEmpty()) {
      markFootprintEvidenceIncomplete("no-walker-direction:" + task.startNodeId.value());
    }

    debugLogger.accept(
        "初始化探索任务: node="
            + task.startNodeId
            + " anchor="
            + anchor
            + " directions="
            + task.walkers.size());
  }

  private void addSwitcherNeighborWalkers(EdgeExplorationTask task, Block railBlock) {
    if (task == null || railBlock == null) {
      return;
    }
    Set<RailBlockPos> visited = new HashSet<>();
    RailBlockPos center = new RailBlockPos(railBlock.getX(), railBlock.getY(), railBlock.getZ());
    for (BlockFace face : FALLBACK_NEIGHBOR_FACES) {
      if (face == null || face == BlockFace.SELF) {
        continue;
      }
      Block candidate = railBlock.getRelative(face);
      if (!world.isChunkLoaded(candidate.getX() >> 4, candidate.getZ() >> 4)) {
        continue;
      }
      RailPiece neighborPiece = RailPiece.create(candidate);
      if (neighborPiece == null || neighborPiece.isNone()) {
        continue;
      }
      Block neighborRailBlock = neighborPiece.block();
      if (neighborRailBlock == null) {
        continue;
      }
      RailBlockPos neighborPos =
          new RailBlockPos(
              neighborRailBlock.getX(), neighborRailBlock.getY(), neighborRailBlock.getZ());
      if (sectionRails.isPresent() && !sectionRails.get().contains(neighborPos)) {
        continue;
      }
      if (neighborPos.equals(center) || !visited.add(neighborPos)) {
        continue;
      }
      RailState state = RailState.getSpawnState(neighborPiece);
      if (state == null || state.railType() == RailType.NONE) {
        continue;
      }
      Vector away =
          new Vector(
              neighborRailBlock.getX() - railBlock.getX(),
              neighborRailBlock.getY() - railBlock.getY(),
              neighborRailBlock.getZ() - railBlock.getZ());
      if (away.lengthSquared() <= 0.0) {
        continue;
      }
      state.setMotionVector(away);
      state.initEnterDirection();
      task.walkers.add(createWalker(state, Optional.of(neighborPos)));
      RailState reversed = state.cloneAndInvertMotion();
      task.walkers.add(createWalker(reversed, Optional.of(neighborPos)));
    }
  }

  private WalkerState createWalker(RailState state) {
    return createWalker(state, Optional.empty());
  }

  private WalkerState createWalker(RailState state, Optional<RailBlockPos> neighborStart) {
    TrackWalkingPoint walker = new TrackWalkingPoint(state);
    walker.setLoopFilter(true); // 防止环路
    return new WalkerState(walker, autoBlockSettings.enabled(), neighborStart);
  }

  private boolean stepCurrentTask() {
    if (currentTask == null || currentTask.walkers.isEmpty()) {
      return true;
    }

    // 处理每个方向的 walker
    List<WalkerState> remaining = new ArrayList<>();
    for (WalkerState ws : currentTask.walkers) {
      if (!stepWalker(ws, currentTask.startNodeId)) {
        // walker 还没完成
        remaining.add(ws);
      }
    }

    currentTask.walkers.clear();
    currentTask.walkers.addAll(remaining);

    return currentTask.walkers.isEmpty();
  }

  /**
   * 执行一个 walker 的一步。
   *
   * @return true 如果 walker 完成（到达节点或失败）
   */
  private boolean stepWalker(WalkerState ws, NodeId startNodeId) {
    TrackWalkingPoint walker = ws.walker;

    // 起点那段轨道只在第一步取一次；之后每步移动后取新的一段，上一步的终点就是这一步的起点，不必重复光栅化。
    if (!ws.startCaptured) {
      Set<RailFootprintCell> startCells = captureCurrentPath(ws, true);
      ws.startCaptured = true;
      ws.startSegment = lengthToNode(walker);
      ws.previousRailPos = currentTask.startAnchor;
      if (ws.samples != null) {
        WalkSample start =
            new WalkSample(
                currentTask.startAnchor,
                0.0,
                Optional.of(AutoBlockShortfall.Reason.SIGNED),
                null,
                null);
        start.cells.addAll(startCells);
        ws.samples.add(start);
      }
    }

    // 移动一个轨道块
    if (!walker.moveFull()) {
      // 无法继续移动（轨道结束、环路等）
      if (walker.failReason == TrackWalkingPoint.FailReason.LIMIT_REACHED
          || walker.failReason == TrackWalkingPoint.FailReason.NONE) {
        markFootprintEvidenceIncomplete(
            "walker-failed:" + startNodeId.value() + ":" + walker.failReason);
      }
      debugLogger.accept(
          "Walker 停止: node="
              + startNodeId
              + " reason="
              + walker.failReason
              + " distance="
              + walker.movedTotal);
      return true;
    }
    Block currentBlock = walker.state.railBlock();
    if (currentBlock == null) {
      markFootprintEvidenceIncomplete("rail-block-missing:" + startNodeId.value());
      return true;
    }

    RailBlockPos currentPos =
        new RailBlockPos(currentBlock.getX(), currentBlock.getY(), currentBlock.getZ());
    if (sectionRails.isPresent() && !sectionRails.get().contains(currentPos)) {
      return true;
    }
    NodeId targetNodeId = anchorIndex.get(currentPos);
    Set<RailFootprintCell> capturedCells = captureCurrentPath(ws, targetNodeId != null);
    if (!currentPos.equals(ws.previousRailPos)) {
      ws.railBlockSteps++;
      ws.previousRailPos = currentPos;
      noteJunctionWithoutSwitcher(walker.state.railPiece(), currentPos);
      if (ws.samples != null) {
        ws.samples.add(sampleAt(ws, currentPos, targetNodeId == null));
      }
    }
    if (ws.samples != null && !ws.samples.isEmpty()) {
      ws.samples.get(ws.samples.size() - 1).cells.addAll(capturedCells);
    }
    double measuredDistance =
        measuredDistance(walker.movedTotal + ws.startSegment, ws.railBlockSteps);
    WalkerStep step = classifyStep(startNodeId, targetNodeId, measuredDistance, maxDistance);
    if (step == WalkerStep.UNTERMINATED) {
      recordUnterminatedDirection(new UnterminatedDirection(startNodeId, currentPos));
      debugLogger.accept(
          "Walker 超过最大距离，按尽头线处理: node="
              + startNodeId
              + " distance="
              + walker.movedTotal
              + " stop="
              + currentPos);
      return true;
    }

    if (step == WalkerStep.ARRIVED) {
      measuredDistance += lengthToNode(walker);
      int distance = (int) Math.round(measuredDistance);
      EdgeId edgeId = EdgeId.undirected(startNodeId, targetNodeId);
      if (distance <= 0) {
        // 跨进相邻轨道至少按 1 格计（见 measuredDistance），为零只能是还没离开起点那段轨道就撞上别的节点：
        // 两个节点的锚点落在同一段轨道上，锚点索引里这一格登记成了另一个节点。告警，区间按 1 格记，不让整次建图失败。
        // 不能跳过：同一段轨道上的两块牌子，其中一个节点的每个方向都会先撞上另一个，跳过就一条区间都没有了。
        if (zeroLengthEdges.add(edgeId)) {
          warnLogger.accept(
              zeroLengthWarning(startNodeId, currentTask.startAnchor, targetNodeId, currentPos));
        }
        distance = 1;
      }

      CandidateSplit split =
          ws.samples == null
              ? CandidateSplit.NONE
              : planAutoBlockSplit(ws.samples, startNodeId, measuredDistance, distance);
      var accumulator =
          discoveredEdges.computeIfAbsent(edgeId, ignored -> new ExploredRailEdgeAccumulator());
      var interior =
          ws.recordEndpoints(accumulator, startNodeId, targetNodeId, currentTask.startAnchor);
      accumulator.recordCandidate(
          distance,
          ws.footprintCells,
          ws.footprintCaptured,
          split.split(),
          split.shortfall(),
          interior);
      debugLogger.accept(
          "发现边: " + startNodeId + " ↔ " + targetNodeId + " len=" + distance + " blocks");

      return true;
    }

    return false;
  }

  /**
   * 区间的实测长度：按 TrainCarts 累计的几何长度。
   *
   * <p>moveFull 从 junction 端点出发、首次进入相邻轨道时几何距离可以为零，跨过了轨道却不到一格时按一格计。 不能拿步数当下限：原版斜线轨道每块只有约 0.707
   * 格，按步数取大值会把斜线区间放大约 41%，进而影响时分、ETA 与超距判定。
   *
   * @param movedTotal TrainCarts 累计的几何长度（格）
   * @param railBlockSteps 跨过的轨道方块数
   */
  static double measuredDistance(double movedTotal, int railBlockSteps) {
    return movedTotal < 1.0 && railBlockSteps > 0 ? 1.0 : movedTotal;
  }

  /** 零长度区间的告警文字：两端节点与各自的锚点轨道坐标。 */
  static String zeroLengthWarning(
      NodeId from, RailBlockPos fromAnchor, NodeId to, RailBlockPos toAnchor) {
    return "调度图区间长度为 0，按 1 格计: "
        + from.value()
        + " "
        + formatPos(fromAnchor)
        + " ↔ "
        + to.value()
        + " "
        + formatPos(toAnchor)
        + "；请核对 TrainCarts 的牌子轨道关联及锚点索引；不同股道映射到同一坐标可能是关联异常";
  }

  private static String formatPos(RailBlockPos pos) {
    return pos == null ? "(?)" : "(" + pos.x() + ", " + pos.y() + ", " + pos.z() + ")";
  }

  /** 单步推进后的判定结果。 */
  enum WalkerStep {
    /** 到达另一个节点的锚点，记录区间。 */
    ARRIVED,
    /** 超过探索上限仍未到达节点，按尽头线处理。 */
    UNTERMINATED,
    /** 继续前进。 */
    CONTINUE
  }

  /**
   * 判定 walker 本步的结果。
   *
   * <p>先判到达、再判超距：走到上限的同一步恰好踏上节点锚点时，这是一条真实区间，不能当成尽头线丢掉。回到起点自身的锚点不算到达。
   */
  static WalkerStep classifyStep(
      NodeId startNodeId, NodeId nodeAtPosition, double movedTotal, double maxDistance) {
    if (nodeAtPosition != null && !nodeAtPosition.equals(startNodeId)) {
      return WalkerStep.ARRIVED;
    }
    return movedTotal > maxDistance ? WalkerStep.UNTERMINATED : WalkerStep.CONTINUE;
  }

  /**
   * 记下 walker 当前这段轨道的足迹。
   *
   * @param nodeSegment 这段是区间两头的节点段：TCC 的节点段跨到节点另一侧，只算朝本区间这一半，否则相邻区间的足迹大段重合，被当成物理冲突
   */
  private Set<RailFootprintCell> captureCurrentPath(WalkerState walkerState, boolean nodeSegment) {
    TrackWalkingPoint walker = walkerState.walker;
    Block railBlock = walker.state.railBlock();
    RailPath path = walker.currentRailPath;
    if (railBlock == null || path == null || path.isEmpty()) {
      walkerState.footprintCaptured = false;
      return Set.of();
    }
    RailBlockPos rail = new RailBlockPos(railBlock.getX(), railBlock.getY(), railBlock.getZ());
    Set<RailFootprintCell> cells =
        nodeSegment
            ? cellsToNode(walker, path, rail)
            : RailPathFootprintRasterizer.rasterize(path, rail);
    if (cells.isEmpty()) {
      walkerState.footprintCaptured = false;
      return Set.of();
    }
    walkerState.footprintCells.addAll(cells);
    cells.forEach(
        cell ->
            trackGeometry.computeIfAbsent(
                cell, position -> RailTrackGeometrySources.read(world, position)));
    return cells;
  }

  /**
   * 记下 walker 刚进入的一段轨道。
   *
   * <p>能放闭塞点的段另存进入时的状态与路径，切分时从这里沿路径前进到锚点；节点自己的轨道段不放点。
   */
  private WalkSample sampleAt(WalkerState ws, RailBlockPos pos, boolean notNodeAnchor) {
    TrackWalkingPoint walker = ws.walker;
    double entry = walker.movedTotal + ws.startSegment;
    RailPiece piece = walker.state.railPiece();
    // 普通轨锚点就是轨道格。仅在规划器真正选中该格时查侧线与牌子，不给数千个格子逐一复制 RailState。
    if (notNodeAnchor && TrainCartsAutoBlockTrackProbe.regular(piece)) {
      return new WalkSample(pos, entry, piece);
    }
    var blocker =
        notNodeAnchor
            ? autoBlockProbe.blocker(piece)
            : Optional.of(AutoBlockShortfall.Reason.SIGNED);
    return blocker.isEmpty()
        ? new WalkSample(pos, entry, blocker, walker.state.clone(), walker.currentRailPath)
        : new WalkSample(pos, entry, blocker, null, null);
  }

  /**
   * walker 现在的位置沿当前轨道段到节点的长度。
   *
   * <p>TC 只累计走完的轨道段：walker 从起点段的出口出发，一进对端段就算到达。TCC 的节点段从前一连接的中点延伸到后一连接的中点，两头各漏半条连接，
   * 两个节点直连时量出来是零。普通轨道一段不足一格，不补。
   */
  private double lengthToNode(TrackWalkingPoint walker) {
    return spanToNode(walker).map(NodeSegmentDistance.Span::length).orElse(0.0);
  }

  /** walker 现在的位置到节点这一段的里程范围；普通轨道为空。 */
  private Optional<NodeSegmentDistance.Span> spanToNode(TrackWalkingPoint walker) {
    RailPiece piece = walker.state.railPiece();
    Block rail = walker.state.railBlock();
    RailPath path = walker.currentRailPath;
    if (rail == null || path == null || !spansConnections.test(piece)) {
      return Optional.empty();
    }
    Location position = walker.state.positionLocation();
    double x = position.getX() - rail.getX();
    double y = position.getY() - rail.getY();
    double z = position.getZ() - rail.getZ();
    Optional<Vector> node = nodePosition(piece);
    return Optional.of(
        node.isPresent()
            ? NodeSegmentDistance.span(
                path,
                x,
                y,
                z,
                node.get().getX() - rail.getX(),
                node.get().getY() - rail.getY(),
                node.get().getZ() - rail.getZ())
            : NodeSegmentDistance.spanToRailBlockCenter(path, x, y, z));
  }

  /** 节点段只算 walker 到节点这一段，节点所在的方块总算在内；普通轨道整段算。 */
  private Set<RailFootprintCell> cellsToNode(
      TrackWalkingPoint walker, RailPath path, RailBlockPos rail) {
    Optional<NodeSegmentDistance.Span> span = spanToNode(walker);
    if (span.isEmpty()) {
      return RailPathFootprintRasterizer.rasterize(path, rail);
    }
    Set<RailFootprintCell> cells = new TreeSet<>();
    cells.add(new RailFootprintCell(rail.x(), rail.y(), rail.z()));
    if (span.get().length() > MIN_NODE_SEGMENT_BLOCKS) {
      RailPathFootprintRasterizer.rasterize(path, rail, span.get().from(), span.get().to())
          .ifPresent(cells::addAll);
    }
    return cells;
  }

  /** 节点的世界坐标；读不到（改过轨道方块时才有差别）就退回方块中心。 */
  private Optional<Vector> nodePosition(RailPiece piece) {
    try {
      return nodePositions.apply(piece);
    } catch (RuntimeException | LinkageError ex) {
      return Optional.empty();
    }
  }

  /** 测试用：不装 TCC 也能走补长度的分支。 */
  void spansConnections(Predicate<RailPiece> predicate) {
    spansConnections = Objects.requireNonNull(predicate, "predicate");
  }

  /** 测试用：不装 TCC 也能给出节点坐标。 */
  void nodePositions(Function<RailPiece, Optional<Vector>> positions) {
    nodePositions = Objects.requireNonNull(positions, "positions");
  }

  /**
   * 按一次行走的证据给区间算切分方案。
   *
   * <p>锚点从所在段的进入状态沿路径前进得到。路径走不到、或锚点方块按位置反查不唯一（运行时无法确认车头是否在这股道上）时， 规划器换位置再试；都不行才少切，并记下原因。
   *
   * @param samples 行走依次经过的轨道段，最后一段是对端节点
   * @param from 行走起点节点
   * @param measuredDistance 区间实测长度
   * @param lengthBlocks 区间长度（取整）
   */
  private CandidateSplit planAutoBlockSplit(
      List<WalkSample> samples, NodeId from, double measuredDistance, int lengthBlocks) {
    List<AutoBlockPlanner.Piece> pieces = new ArrayList<>(samples.size());
    for (int index = 0; index < samples.size(); index++) {
      WalkSample sample = samples.get(index);
      double exit = index + 1 < samples.size() ? samples.get(index + 1).entry : measuredDistance;
      pieces.add(
          sample.regular != null
              ? AutoBlockPlanner.Piece.regular(sample.entry, exit)
              : new AutoBlockPlanner.Piece(sample.entry, exit, sample.blocker));
    }
    Map<AutoBlockPlanner.Cut, RailBlockPos> anchorBlocks = new HashMap<>();
    // 逐格重试时相邻几格常落在同一个方块：反查过、不行的方块不再查世界
    Set<Map.Entry<RailBlockPos, RailBlockPos>> rejectedAnchors = new HashSet<>();
    AutoBlockPlanner.Plan plan =
        AutoBlockPlanner.plan(
            pieces,
            measuredDistance,
            autoBlockSettings,
            (pieceIndex, distance) -> {
              WalkSample sample = samples.get(pieceIndex);
              if (sample.regular != null) {
                if (!world.isChunkLoaded(sample.rail.x() >> 4, sample.rail.z() >> 4)
                    || !autoBlockProbe.resolvesUniquely(sample.rail, sample.rail)) {
                  return Optional.of(AutoBlockShortfall.Reason.ANCHOR_AMBIGUOUS);
                }
                var blocked = autoBlockProbe.blocker(sample.regular);
                if (blocked.isEmpty()) {
                  anchorBlocks.put(new AutoBlockPlanner.Cut(pieceIndex, distance), sample.rail);
                }
                return blocked;
              }
              RailState state = sample.entryState.clone();
              double offset = distance - sample.entry;
              // 同一轨道方块下换了路径时，进入时的那条路径可能不够长；走不到就换位置，锚点不能比图里的位置靠前。
              if (Math.abs(sample.path.move(state, offset) - offset) > 1.0e-3) {
                return Optional.of(AutoBlockShortfall.Reason.PATH_SHORT);
              }
              Location location = state.positionLocation();
              RailBlockPos anchorBlock =
                  new RailBlockPos(
                      location.getBlockX(), location.getBlockY(), location.getBlockZ());
              Map.Entry<RailBlockPos, RailBlockPos> tried = Map.entry(anchorBlock, sample.rail);
              if (rejectedAnchors.contains(tried)
                  || !autoBlockProbe.resolvesUniquely(anchorBlock, sample.rail)) {
                rejectedAnchors.add(tried);
                return Optional.of(AutoBlockShortfall.Reason.ANCHOR_AMBIGUOUS);
              }
              anchorBlocks.put(new AutoBlockPlanner.Cut(pieceIndex, distance), anchorBlock);
              return Optional.empty();
            });
    Optional<AutoBlockShortfall> shortfall =
        plan.shortfall()
            ? Optional.of(
                new AutoBlockShortfall(
                    plan.wanted(),
                    plan.cuts().size(),
                    plan.reasons(),
                    plan.firstMissedPiece().stream()
                        .mapToObj(index -> samples.get(index).rail)
                        .filter(Objects::nonNull)
                        .findFirst()))
            : Optional.empty();
    shortfall.ifPresent(
        missing ->
            debugLogger.accept(
                "自动闭塞点少切: from="
                    + from.value()
                    + " wanted="
                    + missing.wanted()
                    + " placed="
                    + missing.placed()
                    + " reasons="
                    + missing.reasons()));
    if (plan.cuts().isEmpty()) {
      return new CandidateSplit(Optional.empty(), shortfall);
    }
    List<AutoBlockSplit.Anchor> anchors = new ArrayList<>();
    List<Double> distances = new ArrayList<>();
    List<Integer> pieceIndexes = new ArrayList<>();
    for (AutoBlockPlanner.Cut cut : plan.cuts()) {
      RailBlockPos anchorBlock = anchorBlocks.get(cut);
      anchors.add(
          new AutoBlockSplit.Anchor(
              AutoBlockIds.nodeIdFor(world.getName(), anchorBlock), anchorBlock));
      distances.add(cut.distance());
      pieceIndexes.add(cut.pieceIndex());
    }
    List<Set<RailFootprintCell>> cells = new ArrayList<>(anchors.size() + 1);
    int segmentStart = 0;
    for (int pieceIndex : pieceIndexes) {
      cells.add(cellsOf(samples, segmentStart, pieceIndex));
      segmentStart = pieceIndex;
    }
    cells.add(cellsOf(samples, segmentStart, samples.size() - 1));
    return new CandidateSplit(
        Optional.of(
            new AutoBlockSplit(
                from, anchors, AutoBlockPlanner.segmentLengths(distances, lengthBlocks), cells)),
        shortfall);
  }

  /** 一次行走算出的切分方案与少切情况。 */
  private record CandidateSplit(
      Optional<AutoBlockSplit> split, Optional<AutoBlockShortfall> shortfall) {
    static final CandidateSplit NONE = new CandidateSplit(Optional.empty(), Optional.empty());
  }

  /** 第 {@code from} 到第 {@code to} 段（含两端）的足迹。 */
  private static Set<RailFootprintCell> cellsOf(List<WalkSample> samples, int from, int to) {
    Set<RailFootprintCell> cells = new TreeSet<>();
    for (int index = from; index <= to; index++) {
      cells.addAll(samples.get(index).cells);
    }
    return cells;
  }

  public boolean isDone() {
    return done && currentTask == null && pendingTasks.isEmpty();
  }

  /**
   * 返回当前已经发现的区间证据。
   *
   * <p>所有起点与方向尚未走完时，足迹会保持 {@code complete=false}，避免分段构建中途把部分线网误报为已完整取证。
   */
  public Map<EdgeId, ExploredRailEdge> getExploredEdges() {
    Map<EdgeId, ExploredRailEdge> snapshot = new HashMap<>();
    boolean complete = isDone() && footprintEvidenceComplete;
    discoveredEdges.forEach(
        (edgeId, accumulator) -> snapshot.put(edgeId, accumulator.snapshot(complete)));
    return Map.copyOf(snapshot);
  }

  /**
   * 返回本轮探索是否仍具备发布精确物理足迹的完整证据。
   *
   * <p>无效 anchor、无可用 walker 或异常缺失轨道状态都会永久将本轮降级为不完整；已经成功发现的 edge 坐标仍保留，但最终联锁进入 fail-closed
   * 哨兵模式。超距不在此列，见 {@link #unterminatedDirections()}。
   */
  public boolean hasCompleteFootprintEvidence() {
    return footprintEvidenceComplete;
  }

  /**
   * 返回按尽头线处理的超距方向（按起点节点、停止位置排序）。
   *
   * <p>这些方向走满 maxDistance 仍未遇到任何节点。若其中本应有一条真实区间，它会从图中缺失，需要在停止位置附近补节点牌或截断轨道。
   */
  public List<UnterminatedDirection> unterminatedDirections() {
    return List.copyOf(unterminatedDirections);
  }

  void recordUnterminatedDirection(UnterminatedDirection direction) {
    unterminatedDirections.add(Objects.requireNonNull(direction, "direction"));
  }

  /**
   * 返回走到的、一块道岔牌子都没挂的 TCC 分岔（轨道方块，按坐标排序）。
   *
   * <p>TrainCarts 只在挂了 switcher 牌子的分岔按目的地扳道岔；没挂时列车按当时的扳向走，可能开上别的线，建图也只沿当时的扳向探索。 只看本次 walker
   * 走到的分岔：扳向另一侧、一次都没走到的分岔不在其中。
   */
  public List<RailBlockPos> missingSwitcherJunctions() {
    return List.copyOf(missingSwitcherJunctions);
  }

  /**
   * 第一次走到一段 TCC 轨道时看它是不是没挂道岔牌子的分岔。
   *
   * <p>寻路道岔与写了条件或 tag 的道岔都算挂了：后者是有意手工扳道。只是诊断，读不出（版本不匹配、现场状态异常）就跳过这一段。
   */
  private void noteJunctionWithoutSwitcher(RailPiece piece, RailBlockPos pos) {
    if (piece == null || pos == null || !spansConnections.test(piece)) {
      return;
    }
    if (!inspectedTccPieces.add(pos)) {
      return;
    }
    try {
      if (junctionWithoutSwitcher(piece.getJunctions().size(), piece.signs())) {
        missingSwitcherJunctions.add(pos);
      }
    } catch (RuntimeException | LinkageError ex) {
      debugLogger.accept("读不出分岔的道岔牌子，跳过: " + formatPos(pos) + " " + ex);
    }
  }

  /**
   * 三个及以上出入口、上面没有任何道岔牌子。
   *
   * @param junctions 这段轨道的出入口个数
   * @param signs 挂在这段轨道上的牌子（含 TCC 的虚拟牌子）
   */
  static boolean junctionWithoutSwitcher(int junctions, TrackedSign[] signs) {
    if (junctions <= 2) {
      return false;
    }
    if (signs == null) {
      return true;
    }
    for (TrackedSign sign : signs) {
      if (SwitcherSignDefinitionParser.kindOf(sign) != SwitcherSignDefinitionParser.Kind.NONE) {
        return false;
      }
    }
    return true;
  }

  void markFootprintEvidenceIncomplete(String reason) {
    footprintEvidenceComplete = false;
    debugLogger.accept(
        "轨道足迹证据降级: reason=" + (reason == null || reason.isBlank() ? "unknown" : reason.trim()));
  }

  public int pendingTaskCount() {
    return pendingTasks.size() + (currentTask != null ? 1 : 0);
  }

  public int discoveredEdgeCount() {
    return discoveredEdges.size();
  }

  private static class EdgeExplorationTask {
    final NodeId startNodeId;
    final RailBlockPos startAnchor;
    final List<WalkerState> walkers = new ArrayList<>();

    EdgeExplorationTask(NodeId startNodeId, RailBlockPos startAnchor) {
      this.startNodeId = startNodeId;
      this.startAnchor = startAnchor;
    }
  }

  private static class WalkerState {
    final TrackWalkingPoint walker;
    final Set<RailFootprintCell> footprintCells = new TreeSet<>();

    /** 依次经过的轨道段；不做自动闭塞时为 null，不占内存。 */
    final List<WalkSample> samples;

    boolean footprintCaptured = true;
    boolean startCaptured;

    /** 起点节点到 walker 出发位置的长度：TC 不计这一段。 */
    double startSegment;

    RailBlockPos previousRailPos;
    int railBlockSteps;

    private final Optional<RailBlockPos> neighborStart;

    WalkerState(
        TrackWalkingPoint walker, boolean recordSamples, Optional<RailBlockPos> neighborStart) {
      this.neighborStart = neighborStart;
      this.walker = walker;
      this.samples = recordSamples ? new ArrayList<>() : null;
    }

    /**
     * 记录自动闭塞切分后仍需保留的两端足迹，返回用于比较各候选的中间轨迹。
     *
     * <p>第 0 段预留给起点，TC 首次 moveFull 原地报告出发轨。道岔补探从邻轨起步时， 若第 1 段是该邻轨、第 2 段立即回到起点道岔，两段都在区间入口之前。
     * 直接向外走的邻轨仍属于区间。绕行后才回到起点也不能裁掉。
     */
    Set<RailFootprintCell> recordEndpoints(
        ExploredRailEdgeAccumulator accumulator, NodeId from, NodeId to, RailBlockPos startAnchor) {
      if (samples == null) {
        return Set.of();
      }
      boolean viaStart =
          neighborStart.isPresent()
              && samples.size() >= 3
              && neighborStart.get().equals(samples.get(1).rail)
              && samples.get(2).rail.equals(startAnchor);
      int firstInterior = viaStart ? 3 : 1;
      for (int i = 0; i < firstInterior; i++) {
        accumulator.recordEndpoint(from, samples.get(i).cells);
      }
      accumulator.recordEndpoint(to, samples.get(samples.size() - 1).cells);
      return cellsOf(samples, firstInterior, samples.size() - 2);
    }
  }

  /** walker 经过的一段轨道。 */
  private static final class WalkSample {
    final RailBlockPos rail;
    final double entry;
    final Set<RailFootprintCell> cells = new TreeSet<>();

    /** 不能放闭塞点的原因；能放时为空。 */
    final Optional<AutoBlockShortfall.Reason> blocker;

    /** 普通轨按方块中心取点，只有 TCC 等长段需要保存入段状态与路径。 */
    final RailPiece regular;

    WalkSample(RailBlockPos rail, double entry, RailPiece regular) {
      this.rail = rail;
      this.entry = entry;
      this.regular = regular;
      blocker = Optional.empty();
      entryState = null;
      path = null;
    }

    final RailState entryState;

    final RailPath path;

    /** 能放点的段必须留下进入状态与路径，留不下（读不到路径）时按路径不够长计。 */
    WalkSample(
        RailBlockPos rail,
        double entry,
        Optional<AutoBlockShortfall.Reason> blocker,
        RailState entryState,
        RailPath path) {
      this.regular = null;
      boolean placeable = blocker.isEmpty() && entryState != null && path != null;
      this.rail = rail;
      this.entry = entry;
      this.blocker =
          placeable || blocker.isPresent()
              ? blocker
              : Optional.of(AutoBlockShortfall.Reason.PATH_SHORT);
      this.entryState = placeable ? entryState : null;
      this.path = placeable ? path : null;
    }
  }
}
