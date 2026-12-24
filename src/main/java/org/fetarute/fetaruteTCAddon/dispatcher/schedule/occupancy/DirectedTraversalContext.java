package org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;

/**
 * 一次占用请求的有向路径上下文。
 *
 * <p>轨道图的物理资源仍使用无向 {@link EdgeId}，但运行时信号、单线方向、队列和健康监控需要稳定的 from→to
 * 视角。该上下文只描述“本次请求从哪里向哪里走”，不改变图模型，也不直接参与资源互斥。
 *
 * <p>{@code canonicalRearRetainPathPlan} 是 builder 在同一次图快照上验证的、严格终止于当前有效节点的最近已走行路径。它只供运行时识别同 route
 * 的 {@code PROTECTIVE_RETAIN} 是否确实位于车后；不得用于扩大硬授权、推导单线方向或直接释放 claim。
 */
public record DirectedTraversalContext(
    String trainKey,
    Optional<RouteId> routeId,
    int currentIndex,
    Optional<NodeId> currentNode,
    Optional<NodeId> lastPassedGraphNode,
    Optional<NodeId> effectiveFromNode,
    Optional<NodeId> effectiveToNode,
    List<NodeId> expandedPathNodes,
    List<DirectedEdge> directedEdges,
    Map<String, CorridorDirection> singleConflictDirections,
    Map<String, SwitcherPathSignature> switcherPathSignatures,
    String source,
    long occupancyVersion,
    long progressVersion,
    String requestId,
    Optional<String> authorityTokenId,
    Optional<ExpandedPathPlan> canonicalRearRetainPathPlan) {

  public DirectedTraversalContext {
    trainKey = trainKey == null ? "" : TrainNameNormalizer.normalizeKey(trainKey);
    routeId = routeId == null ? Optional.empty() : routeId;
    currentNode = currentNode == null ? Optional.empty() : currentNode;
    lastPassedGraphNode = lastPassedGraphNode == null ? Optional.empty() : lastPassedGraphNode;
    effectiveFromNode = effectiveFromNode == null ? Optional.empty() : effectiveFromNode;
    effectiveToNode = effectiveToNode == null ? Optional.empty() : effectiveToNode;
    expandedPathNodes = expandedPathNodes == null ? List.of() : List.copyOf(expandedPathNodes);
    directedEdges = directedEdges == null ? List.of() : List.copyOf(directedEdges);
    singleConflictDirections =
        singleConflictDirections == null ? Map.of() : Map.copyOf(singleConflictDirections);
    switcherPathSignatures =
        switcherPathSignatures == null ? Map.of() : Map.copyOf(switcherPathSignatures);
    source = source == null || source.isBlank() ? "UNKNOWN" : source.trim();
    requestId =
        requestId == null || requestId.isBlank() ? UUID.randomUUID().toString() : requestId.trim();
    authorityTokenId =
        authorityTokenId == null ? Optional.empty() : authorityTokenId.map(String::trim);
    canonicalRearRetainPathPlan =
        canonicalRearRetainPathPlan == null ? Optional.empty() : canonicalRearRetainPathPlan;
  }

  /** 保留旧调用点的便捷构造器；未由 builder 明确提供时，不得假定存在规范尾部路径。 */
  public DirectedTraversalContext(
      String trainKey,
      Optional<RouteId> routeId,
      int currentIndex,
      Optional<NodeId> currentNode,
      Optional<NodeId> lastPassedGraphNode,
      Optional<NodeId> effectiveFromNode,
      Optional<NodeId> effectiveToNode,
      List<NodeId> expandedPathNodes,
      List<DirectedEdge> directedEdges,
      Map<String, CorridorDirection> singleConflictDirections,
      Map<String, SwitcherPathSignature> switcherPathSignatures,
      String source,
      long occupancyVersion,
      long progressVersion,
      String requestId,
      Optional<String> authorityTokenId) {
    this(
        trainKey,
        routeId,
        currentIndex,
        currentNode,
        lastPassedGraphNode,
        effectiveFromNode,
        effectiveToNode,
        expandedPathNodes,
        directedEdges,
        singleConflictDirections,
        switcherPathSignatures,
        source,
        occupancyVersion,
        progressVersion,
        requestId,
        authorityTokenId,
        Optional.empty());
  }

  /** 返回同一路径但替换来源标签后的上下文。 */
  public DirectedTraversalContext withSource(String nextSource) {
    return new DirectedTraversalContext(
        trainKey,
        routeId,
        currentIndex,
        currentNode,
        lastPassedGraphNode,
        effectiveFromNode,
        effectiveToNode,
        expandedPathNodes,
        directedEdges,
        singleConflictDirections,
        switcherPathSignatures,
        nextSource,
        occupancyVersion,
        progressVersion,
        requestId,
        authorityTokenId,
        canonicalRearRetainPathPlan);
  }

  /** 返回同一路径但迁移到新列车身份后的上下文。 */
  public DirectedTraversalContext withTrainKey(String nextTrainKey) {
    return new DirectedTraversalContext(
        nextTrainKey,
        routeId,
        currentIndex,
        currentNode,
        lastPassedGraphNode,
        effectiveFromNode,
        effectiveToNode,
        expandedPathNodes,
        directedEdges,
        singleConflictDirections,
        switcherPathSignatures,
        source,
        occupancyVersion,
        progressVersion,
        requestId,
        authorityTokenId,
        canonicalRearRetainPathPlan);
  }

  /** 返回同一路径但替换占用快照版本后的上下文。 */
  public DirectedTraversalContext withOccupancyVersion(long nextOccupancyVersion) {
    return new DirectedTraversalContext(
        trainKey,
        routeId,
        currentIndex,
        currentNode,
        lastPassedGraphNode,
        effectiveFromNode,
        effectiveToNode,
        expandedPathNodes,
        directedEdges,
        singleConflictDirections,
        switcherPathSignatures,
        source,
        nextOccupancyVersion,
        progressVersion,
        requestId,
        authorityTokenId,
        canonicalRearRetainPathPlan);
  }

  /**
   * 返回同一路径但绑定构建时刻真实进度锚点后的上下文。
   *
   * <p>builder 无法访问运行时进度表，构造时只能留空。运行时在下发前补上该锚点，下游才能把“请求建立时列车在哪” 与“现在列车在哪”做同类比较；缺失只表示无从判断，不得当作列车已移动。
   */
  public DirectedTraversalContext withLastPassedGraphNode(Optional<NodeId> nextLastPassed) {
    return new DirectedTraversalContext(
        trainKey,
        routeId,
        currentIndex,
        currentNode,
        nextLastPassed == null ? Optional.empty() : nextLastPassed,
        effectiveFromNode,
        effectiveToNode,
        expandedPathNodes,
        directedEdges,
        singleConflictDirections,
        switcherPathSignatures,
        source,
        occupancyVersion,
        progressVersion,
        requestId,
        authorityTokenId,
        canonicalRearRetainPathPlan);
  }

  /** 返回同一路径但替换运行进度快照版本后的上下文。 */
  public DirectedTraversalContext withProgressVersion(long nextProgressVersion) {
    return new DirectedTraversalContext(
        trainKey,
        routeId,
        currentIndex,
        currentNode,
        lastPassedGraphNode,
        effectiveFromNode,
        effectiveToNode,
        expandedPathNodes,
        directedEdges,
        singleConflictDirections,
        switcherPathSignatures,
        source,
        occupancyVersion,
        nextProgressVersion,
        requestId,
        authorityTokenId,
        canonicalRearRetainPathPlan);
  }

  /** 返回同一前向语义但附加 builder 已验证的规范尾部路径。 */
  public DirectedTraversalContext withCanonicalRearRetainPathPlan(
      Optional<ExpandedPathPlan> rearPathPlan) {
    return new DirectedTraversalContext(
        trainKey,
        routeId,
        currentIndex,
        currentNode,
        lastPassedGraphNode,
        effectiveFromNode,
        effectiveToNode,
        expandedPathNodes,
        directedEdges,
        singleConflictDirections,
        switcherPathSignatures,
        source,
        occupancyVersion,
        progressVersion,
        requestId,
        authorityTokenId,
        rearPathPlan);
  }

  /** 有向边：保留无向物理 edgeId，同时记录本次 traversal 的 from/to。 */
  public record DirectedEdge(EdgeId edgeId, NodeId fromNode, NodeId toNode) {
    public DirectedEdge {
      Objects.requireNonNull(edgeId, "edgeId");
      Objects.requireNonNull(fromNode, "fromNode");
      Objects.requireNonNull(toNode, "toNode");
    }

    /** 固定区的硬授权必须连续覆盖两端节点和物理边。调用方只传入已核实的前进资源。 */
    public boolean coveredBy(Set<OccupancyResource> hardResources) {
      return hardResources.contains(OccupancyResource.forNode(fromNode))
          && hardResources.contains(OccupancyResource.forEdge(edgeId))
          && hardResources.contains(OccupancyResource.forNode(toNode));
    }

    @Override
    public String toString() {
      return fromNode.value() + "->" + toNode.value() + "@" + edgeId;
    }
  }

  /**
   * 道岔区路径签名。
   *
   * <p>除诊断外，实体 switcher 出清模块会把该签名与 current/effective node、首条有向边及精确 conflict key
   * 交叉验证；签名本身不授予放行资格，也不改变 switcher 共享语义。
   */
  public record SwitcherPathSignature(String switcherKey, List<NodeId> pathNodes) {
    public SwitcherPathSignature {
      switcherKey = switcherKey == null ? "" : switcherKey.trim();
      pathNodes = pathNodes == null ? List.of() : List.copyOf(pathNodes);
    }

    @Override
    public String toString() {
      return switcherKey + ":" + pathNodes;
    }
  }
}
