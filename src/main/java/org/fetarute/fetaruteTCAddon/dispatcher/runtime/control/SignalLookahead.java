package org.fetarute.fetaruteTCAddon.dispatcher.runtime.control;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import org.fetarute.fetaruteTCAddon.dispatcher.eta.model.SpeedCeiling;
import org.fetarute.fetaruteTCAddon.dispatcher.eta.model.SpeedCurve;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyClaim;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyDecision;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyRequestContext;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ResourceKind;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;

/**
 * 信号前瞻：沿路径计算到前方各限制点的距离。
 *
 * <p>用于提前减速：列车不仅考虑"到下一节点"的距离，还考虑"到前方最近红灯/限速信号"的距离。
 *
 * <p>性能注意：结果应在同一 tick 内复用，避免重复计算。
 */
public final class SignalLookahead {

  private SignalLookahead() {}

  /**
   * 边限速约束：记录前方限速边的距离和有效限速值。
   *
   * <p>用于边限速前瞻：当前方边限速低于当前速度时，需要提前减速。
   *
   * @param distanceBlocks 到该限速边起点的距离（方块数）
   * @param speedLimitBps 该边的有效限速（blocks/s，已考虑 override）
   */
  public record EdgeSpeedConstraint(long distanceBlocks, double speedLimitBps) {
    public EdgeSpeedConstraint {
      if (distanceBlocks < 0) {
        throw new IllegalArgumentException("distanceBlocks must be non-negative");
      }
      if (!Double.isFinite(speedLimitBps) || speedLimitBps < 0.0) {
        throw new IllegalArgumentException("speedLimitBps must be a non-negative finite number");
      }
    }
  }

  /**
   * 前瞻结果：包含到各类限制点的距离。
   *
   * @param locatedTrafficOnly 全部阻塞都来自已定位的节点或边。存在未定位资源或冲突组时不能据远处一项延后黄灯
   * @param distanceToBlocker 到首个阻塞资源的距离（STOP 信号来源）
   * @param distanceToCaution 到首个 CAUTION 限速区域的距离
   * @param distanceToApproach 到需要 approaching 限速的节点（Station/Depot）的距离
   * @param effectiveSignal 综合信号（考虑前瞻后的最严格信号）
   * @param edgeSpeedConstraints 前方边的限速约束列表（按距离排序，已考虑 override）
   */
  public record LookaheadResult(
      OptionalLong distanceToBlocker,
      OptionalLong distanceToCaution,
      OptionalLong distanceToApproach,
      SignalAspect effectiveSignal,
      List<EdgeSpeedConstraint> edgeSpeedConstraints,
      boolean locatedTrafficOnly) {

    /** 手工构造的约束没有整批阻塞的定位证据，不能用于延后黄灯。 */
    public LookaheadResult(
        OptionalLong distanceToBlocker,
        OptionalLong distanceToCaution,
        OptionalLong distanceToApproach,
        SignalAspect effectiveSignal,
        List<EdgeSpeedConstraint> edgeSpeedConstraints) {
      this(
          distanceToBlocker,
          distanceToCaution,
          distanceToApproach,
          effectiveSignal,
          edgeSpeedConstraints,
          false);
    }

    public LookaheadResult {
      Objects.requireNonNull(distanceToBlocker, "distanceToBlocker");
      Objects.requireNonNull(distanceToCaution, "distanceToCaution");
      Objects.requireNonNull(distanceToApproach, "distanceToApproach");
      Objects.requireNonNull(effectiveSignal, "effectiveSignal");
      edgeSpeedConstraints =
          edgeSpeedConstraints != null
              ? Collections.unmodifiableList(new ArrayList<>(edgeSpeedConstraints))
              : Collections.emptyList();
    }

    /** 兼容旧 API：不含 edgeSpeedConstraints 的构造。 */
    public LookaheadResult(
        OptionalLong distanceToBlocker,
        OptionalLong distanceToCaution,
        OptionalLong distanceToApproach,
        SignalAspect effectiveSignal) {
      this(
          distanceToBlocker,
          distanceToCaution,
          distanceToApproach,
          effectiveSignal,
          Collections.emptyList());
    }

    /**
     * 返回限速边距离改为从车头量起的副本。
     *
     * <p>前瞻沿路径从当前图节点起算，而车头已驶过该节点 {@code headProgressBlocks}。起点已被车头越过的限速边记 0（车头已在该边上，
     * 限速即刻生效）。只平移限速边：阻塞/caution/approach 距离仍按节点起算，信号判定与诊断沿用原口径。
     *
     * @param headProgressBlocks 车头已驶过当前图节点的距离；不大于 0 时原样返回
     */
    public LookaheadResult withEdgeSpeedConstraintsShiftedBy(long headProgressBlocks) {
      if (headProgressBlocks <= 0L || edgeSpeedConstraints.isEmpty()) {
        return this;
      }
      List<EdgeSpeedConstraint> shifted = new ArrayList<>(edgeSpeedConstraints.size());
      for (EdgeSpeedConstraint constraint : edgeSpeedConstraints) {
        shifted.add(
            new EdgeSpeedConstraint(
                Math.max(0L, constraint.distanceBlocks() - headProgressBlocks),
                constraint.speedLimitBps()));
      }
      return new LookaheadResult(
          distanceToBlocker,
          distanceToCaution,
          distanceToApproach,
          effectiveSignal,
          shifted,
          locatedTrafficOnly);
    }

    /** 获取到最近限制点的距离（用于速度曲线计算）。 */
    public OptionalLong minConstraintDistance() {
      return minStopConstraintDistance();
    }

    /**
     * 获取到最近停车约束点的距离（blocker/caution，不含 approaching）。
     *
     * <p>Approaching 限速有独立的目标速度（如 4 bps），不应与 stop（0 bps）混用。
     */
    public OptionalLong minStopConstraintDistance() {
      long min = Long.MAX_VALUE;
      if (distanceToBlocker.isPresent()) {
        min = Math.min(min, distanceToBlocker.getAsLong());
      }
      if (distanceToCaution.isPresent()) {
        min = Math.min(min, distanceToCaution.getAsLong());
      }
      // 注意：不包含 distanceToApproach，因为 approaching 有独立目标速度
      return min == Long.MAX_VALUE ? OptionalLong.empty() : OptionalLong.of(min);
    }

    /** 空结果：无任何前方限制。 */
    public static LookaheadResult empty(SignalAspect currentSignal) {
      return new LookaheadResult(
          OptionalLong.empty(),
          OptionalLong.empty(),
          OptionalLong.empty(),
          currentSignal,
          Collections.emptyList());
    }
  }

  /** 边限速解析函数：给定边，返回其有效限速（blocks/s）。 */
  @FunctionalInterface
  public interface EdgeSpeedResolver {
    double resolve(RailEdge edge);
  }

  /**
   * 计算前瞻结果。
   *
   * @param decision 当前占用判定结果
   * @param context 占用请求上下文（含路径信息）
   * @param currentSignal 当前信号状态
   * @param approachNodePredicate 判断节点是否需要 approaching 限速
   * @return 前瞻结果
   */
  public static LookaheadResult compute(
      OccupancyDecision decision,
      OccupancyRequestContext context,
      SignalAspect currentSignal,
      java.util.function.Predicate<NodeId> approachNodePredicate) {
    return computeWithEdgeSpeed(decision, context, currentSignal, approachNodePredicate, null);
  }

  /**
   * 计算前瞻结果（含边限速约束）。
   *
   * @param decision 当前占用判定结果
   * @param context 占用请求上下文（含路径信息）
   * @param currentSignal 当前信号状态
   * @param approachNodePredicate 判断节点是否需要 approaching 限速
   * @param edgeSpeedResolver 边限速解析函数（考虑 override），可为 null
   * @return 前瞻结果（含边限速约束列表）
   */
  public static LookaheadResult computeWithEdgeSpeed(
      OccupancyDecision decision,
      OccupancyRequestContext context,
      SignalAspect currentSignal,
      java.util.function.Predicate<NodeId> approachNodePredicate,
      EdgeSpeedResolver edgeSpeedResolver) {
    if (decision == null || context == null || currentSignal == null) {
      return LookaheadResult.empty(currentSignal != null ? currentSignal : SignalAspect.STOP);
    }

    List<NodeId> nodes = context.pathNodes();
    List<RailEdge> edges = context.edges();
    if (nodes.isEmpty() || edges.isEmpty()) {
      return LookaheadResult.empty(currentSignal);
    }

    // 构建节点距离表（一次遍历）
    List<Long> nodeDistances = computeNodeDistances(nodes, edges);

    // 1. 到阻塞资源的距离
    var nearest =
        decision.blockers().isEmpty()
            ? Optional.<BlockerPosition>empty()
            : nearestBlocker(decision, context, nodeDistances);
    OptionalLong distanceToBlocker =
        nearest.isPresent()
            ? OptionalLong.of(nearest.get().distanceBlocks())
            : OptionalLong.empty();

    // 2. 到 CAUTION 区域的距离
    OptionalLong distanceToCaution = OptionalLong.empty();
    if (currentSignal == SignalAspect.PROCEED
        && decision.signal() == SignalAspect.PROCEED_WITH_CAUTION) {
      distanceToCaution = distanceToBlocker;
    }

    // 3. 到 approaching 节点的距离
    OptionalLong distanceToApproach = OptionalLong.empty();
    if (approachNodePredicate != null) {
      distanceToApproach = findApproachNodeDistance(nodes, nodeDistances, approachNodePredicate);
    }

    // 4. 边限速约束列表
    List<EdgeSpeedConstraint> edgeSpeedConstraints =
        edgeSpeedResolver != null
            ? collectEdgeSpeedConstraints(edges, edgeSpeedResolver)
            : Collections.emptyList();

    // 综合信号
    SignalAspect effectiveSignal = currentSignal;
    if (distanceToBlocker.isPresent() && distanceToBlocker.getAsLong() <= 0) {
      effectiveSignal = SignalAspect.STOP;
    } else if (!decision.allowed()) {
      effectiveSignal = SignalAspect.STOP;
    }

    return new LookaheadResult(
        distanceToBlocker,
        distanceToCaution,
        distanceToApproach,
        effectiveSignal,
        edgeSpeedConstraints,
        nearest.isPresent() && nearest.get().locatedTrafficOnly());
  }

  /**
   * 一段路径的限速包络：列车所在区间（首条边）的限速，与刹得住前方每条边限速的最高速度中的最小值。
   *
   * <p>制动按编表运行曲线同一条 S 形曲线（{@link SpeedCeiling#brakingLimitBps}），以所在区间限速为巡航速度。前方各边的距离从车头量起：
   * 按累计边长扣掉车头已驶过首节点的距离。没有加减速曲线（关闭速度曲线）时退回整段最小限速——不能按制动曲线放宽，就不放宽。
   *
   * @param edges 从列车当前图节点出发、按行驶顺序排列的路径边
   * @param resolver 边限速解析（已考虑 override 与临时限速）
   * @param curve 加减速曲线；不按制动曲线放宽时传 {@code null}
   * @param headProgressBlocks 车头已驶过首节点的距离（blocks），取不到时传 0
   * @return 包络速度（blocks/s）；没有任何边给出有效限速时为空
   */
  public static OptionalDouble pathSpeedEnvelope(
      List<RailEdge> edges, EdgeSpeedResolver resolver, SpeedCurve curve, long headProgressBlocks) {
    if (edges == null || edges.isEmpty() || resolver == null) {
      return OptionalDouble.empty();
    }
    double envelope = Double.POSITIVE_INFINITY;
    double cruise = Double.NaN;
    long edgeStart = 0L;
    boolean first = true;
    for (RailEdge edge : edges) {
      if (edge == null) {
        continue;
      }
      double limit = resolver.resolve(edge);
      if (Double.isFinite(limit) && limit > 0.0) {
        long distance = first ? 0L : Math.max(0L, edgeStart - Math.max(0L, headProgressBlocks));
        double allowed = limit;
        if (Double.isNaN(cruise)) {
          cruise = limit;
        } else if (curve != null) {
          allowed = SpeedCeiling.brakingLimitBps(curve, cruise, limit, distance);
        }
        envelope = Math.min(envelope, allowed);
      }
      edgeStart += Math.max(0, edge.lengthBlocks());
      first = false;
    }
    return Double.isFinite(envelope) ? OptionalDouble.of(envelope) : OptionalDouble.empty();
  }

  /**
   * 收集前方边的限速约束。
   *
   * <p>遍历路径上的边，记录每条边的"到边起点的距离"和"有效限速"。
   */
  private static List<EdgeSpeedConstraint> collectEdgeSpeedConstraints(
      List<RailEdge> edges, EdgeSpeedResolver resolver) {
    if (edges == null || edges.isEmpty() || resolver == null) {
      return Collections.emptyList();
    }
    List<EdgeSpeedConstraint> constraints = new ArrayList<>();
    long distance = 0;
    for (RailEdge edge : edges) {
      if (edge == null) {
        continue;
      }
      double speedLimit = resolver.resolve(edge);
      if (Double.isFinite(speedLimit) && speedLimit > 0.0) {
        constraints.add(new EdgeSpeedConstraint(distance, speedLimit));
      }
      distance += Math.max(0, edge.lengthBlocks());
    }
    return constraints;
  }

  /** 计算路径上每个节点到起点的累计距离；前瞻给阻塞者定位用的就是这张表，别处要与之对齐时复用它。 */
  public static List<Long> computeNodeDistances(List<NodeId> nodes, List<RailEdge> edges) {
    List<Long> distances = new ArrayList<>(nodes.size());
    long distance = 0;
    distances.add(0L); // 起点距离为 0

    int maxIndex = Math.min(edges.size(), nodes.size() - 1);
    for (int i = 0; i < maxIndex; i++) {
      RailEdge edge = edges.get(i);
      if (edge != null) {
        distance += Math.max(0, edge.lengthBlocks());
      }
      distances.add(distance);
    }
    return distances;
  }

  /** 距离量到资源入口。到达节点即能看见节点占用，同处起步的边和冲突还需多纳入一条边。 */
  public record BlockerPosition(
      long distanceBlocks, int requiredEdges, boolean locatedTrafficOnly) {}

  /** 只读预告与正式信号使用同一份路径定位，等距资源优先取先进入窗口的那个。 */
  public static Optional<BlockerPosition> nearestBlocker(
      OccupancyDecision decision, OccupancyRequestContext context) {
    if (decision.blockers().isEmpty() || context.pathNodes().isEmpty()) {
      return Optional.empty();
    }
    return nearestBlocker(
        decision, context, computeNodeDistances(context.pathNodes(), context.edges()));
  }

  private static Optional<BlockerPosition> nearestBlocker(
      OccupancyDecision decision, OccupancyRequestContext context, List<Long> nodeDistances) {
    boolean locatedTrafficOnly =
        context.pathNodes().size() == nodeDistances.size()
            && context.edges().size() + 1 == nodeDistances.size();
    java.util.Map<String, Integer> entries = new java.util.HashMap<>();
    for (int i = 0; i < nodeDistances.size(); i++) {
      NodeId node = context.pathNodes().get(i);
      if (node != null) {
        entries.putIfAbsent(node.value(), i);
      } else {
        locatedTrafficOnly = false;
      }
      if (i < context.edges().size()) {
        var edge = context.edges().get(i);
        if (edge == null) {
          locatedTrafficOnly = false;
        } else {
          entries.putIfAbsent(OccupancyResource.forEdge(edge.id()).key(), i);
        }
      }
    }
    long best = Long.MAX_VALUE;
    int required = Integer.MAX_VALUE;
    for (OccupancyClaim claim : decision.blockers()) {
      if (claim == null || claim.resource() == null) {
        locatedTrafficOnly = false;
        continue;
      }
      OccupancyResource resource = claim.resource();
      boolean traffic =
          resource.kind() == ResourceKind.NODE || resource.kind() == ResourceKind.EDGE;
      locatedTrafficOnly &= traffic;
      Integer index =
          traffic
              ? entries.get(resource.key())
              : context.request().conflictEntryOrders().get(resource.key());
      if (index == null || index < 0 || index >= nodeDistances.size()) {
        locatedTrafficOnly = false;
        continue;
      }
      long distance = nodeDistances.get(index);
      int edges = resource.kind() == ResourceKind.NODE ? index : index + 1;
      if (distance < best || (distance == best && edges < required)) {
        best = distance;
        required = edges;
      }
    }
    return best == Long.MAX_VALUE
        ? Optional.empty()
        : Optional.of(new BlockerPosition(best, required, locatedTrafficOnly));
  }

  /** 查找路径上首个需要 approaching 限速的节点。 */
  private static OptionalLong findApproachNodeDistance(
      List<NodeId> nodes,
      List<Long> nodeDistances,
      java.util.function.Predicate<NodeId> predicate) {
    // 从第二个节点开始查找（跳过当前节点）
    for (int i = 1; i < nodes.size() && i < nodeDistances.size(); i++) {
      NodeId node = nodes.get(i);
      if (node != null && predicate.test(node)) {
        return OptionalLong.of(nodeDistances.get(i));
      }
    }
    return OptionalLong.empty();
  }
}
