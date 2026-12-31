package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.MovementAuthorityService;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.TrainNameNormalizer;

/**
 * 一次成功 acquire 后生成、并在相同物理授权下复用的运动授权令牌。
 *
 * <p>destination 写入、发车与健康恢复不得依赖 TrainCarts 残留 destination；必须能追溯到当前 hard authority。完全相同的 物理授权复用既有
 * token，不得仅因周期检查再次签发 claim version。
 *
 * <p>{@code destinationNode} 是交给 TrainCarts 寻路的远端目标；{@code authorityEndNode}/{@code
 * authorizedEdgeCount} 是本轮实际取得硬资源的连续前缀边界。两者不得互相替代：远端目标可以位于授权边界之外，但跟驰、Smart feedback 与信号发布只能把后者视为
 * Movement Authority。
 */
public record MovementAuthorizationToken(
    String trainName,
    long claimVersion,
    Instant issuedAt,
    NodeId fromNode,
    NodeId destinationNode,
    Optional<NodeId> authorityEndNode,
    int authorizedEdgeCount,
    List<OccupancyResource> resources,
    SignalAspect aspect,
    boolean active,
    Optional<String> committedDestination,
    SignalAspect acquiredAspect) {

  public MovementAuthorizationToken {
    trainName = Objects.requireNonNull(trainName, "trainName").trim();
    issuedAt = issuedAt == null ? Instant.now() : issuedAt;
    resources = resources == null ? List.of() : List.copyOf(resources);
    aspect = aspect == null ? SignalAspect.STOP : aspect;
    acquiredAspect = Objects.requireNonNull(acquiredAspect, "acquiredAspect");
    authorityEndNode = authorityEndNode == null ? Optional.empty() : authorityEndNode;
    authorizedEdgeCount = Math.max(0, authorizedEdgeCount);
    if (authorityEndNode.isEmpty() || authorizedEdgeCount == 0) {
      authorityEndNode = Optional.empty();
      authorizedEdgeCount = 0;
    }
    committedDestination =
        committedDestination == null ? Optional.empty() : committedDestination.map(String::trim);
    if (trainName.isBlank()) {
      throw new IllegalArgumentException("trainName 不能为空");
    }
  }

  /** 初次签发时，尚未经过前瞻收紧，申请等级和生效等级相同。 */
  public MovementAuthorizationToken(
      String trainName,
      long claimVersion,
      Instant issuedAt,
      NodeId fromNode,
      NodeId destinationNode,
      Optional<NodeId> authorityEndNode,
      int authorizedEdgeCount,
      List<OccupancyResource> resources,
      SignalAspect aspect,
      boolean active,
      Optional<String> committedDestination) {
    this(
        trainName,
        claimVersion,
        issuedAt,
        fromNode,
        destinationNode,
        authorityEndNode,
        authorizedEdgeCount,
        resources,
        aspect,
        active,
        committedDestination,
        aspect == null ? SignalAspect.STOP : aspect);
  }

  public MovementAuthorizationToken(
      String trainName,
      long claimVersion,
      Instant issuedAt,
      NodeId fromNode,
      NodeId destinationNode,
      List<OccupancyResource> resources,
      SignalAspect aspect) {
    this(
        trainName,
        claimVersion,
        issuedAt,
        fromNode,
        destinationNode,
        Optional.empty(),
        0,
        resources,
        aspect,
        false,
        Optional.empty());
  }

  /** 构造携带明确硬授权边界、但尚未提交 destination 的 token。 */
  public MovementAuthorizationToken(
      String trainName,
      long claimVersion,
      Instant issuedAt,
      NodeId fromNode,
      NodeId destinationNode,
      Optional<NodeId> authorityEndNode,
      int authorizedEdgeCount,
      List<OccupancyResource> resources,
      SignalAspect aspect) {
    this(
        trainName,
        claimVersion,
        issuedAt,
        fromNode,
        destinationNode,
        authorityEndNode,
        authorizedEdgeCount,
        resources,
        aspect,
        false,
        Optional.empty());
  }

  /**
   * 核对本轮申请是否仍为同一段硬授权。对比原始申请等级，前瞻收紧的生效信号不参与申请身份。
   *
   * <p>签发时间和版本都是结果。不能把它们当成申请条件，否则在同一轨段上每次巡检都会重签。
   */
  boolean matchesAcquisition(
      String train,
      NodeId from,
      NodeId destination,
      Optional<NodeId> end,
      int edgeCount,
      List<OccupancyResource> hardResources,
      SignalAspect requested) {
    return TrainNameNormalizer.sameLogicalTrain(trainName, train)
        && Objects.equals(fromNode, from)
        && Objects.equals(destinationNode, destination)
        && acquiredAspect == requested
        && authorityEndNode.equals(end)
        && authorizedEdgeCount == edgeCount
        && resources.equals(hardResources);
  }

  /** 返回 destination 已提交后的 active token。 */
  public MovementAuthorizationToken activate(String destinationName) {
    return activate(destinationName, aspect);
  }

  /** 在原硬授权内提交本拍信号。前瞻可以收紧申请等级，但不能扩大许可或改变物理边界。 保留申请等级供下一拍判断是否仍是同一笔占用，避免稳定黄灯反复签发。 */
  MovementAuthorizationToken activate(String destinationName, SignalAspect candidate) {
    SignalAspect effective = MovementAuthorityService.strictest(acquiredAspect, candidate);
    if (active
        && aspect == effective
        && committedDestination.filter(dest -> dest.equals(destinationName)).isPresent()) {
      return this;
    }
    return new MovementAuthorizationToken(
        trainName,
        claimVersion,
        issuedAt,
        fromNode,
        destinationNode,
        authorityEndNode,
        authorizedEdgeCount,
        resources,
        effective,
        true,
        destinationName == null || destinationName.isBlank()
            ? Optional.empty()
            : Optional.of(destinationName.trim()),
        acquiredAspect);
  }

  /**
   * 保留 TrainCarts 现有 destination 作为可恢复等待证据，但不激活该 token。
   *
   * <p>用于 Smart Dispatcher recoverable hold：当前 hard authority 片段已释放，需要下一轮重新 acquire；但 destination
   * 本身未损坏， 诊断与恢复链路不应把它误判为缺失。
   */
  public MovementAuthorizationToken retainDestination(String destinationName) {
    Optional<String> retained =
        destinationName == null || destinationName.isBlank()
            ? committedDestination
            : Optional.of(destinationName.trim());
    return new MovementAuthorizationToken(
        trainName,
        claimVersion,
        issuedAt,
        fromNode,
        destinationNode,
        authorityEndNode,
        authorizedEdgeCount,
        resources,
        aspect,
        false,
        retained,
        acquiredAspect);
  }

  /**
   * 返回该 token 是否携带至少一条连续区间的真实硬授权边界。
   *
   * <p>远端 destination、非空资源列表或 active 状态都不能替代该证据。信号发布、发车与跟驰预测必须在此条件成立后，才可把 token 解释为可执行的 Movement
   * Authority。
   */
  public boolean hasPhysicalAuthorityBoundary() {
    return authorityEndNode.isPresent() && authorizedEdgeCount > 0;
  }
}
