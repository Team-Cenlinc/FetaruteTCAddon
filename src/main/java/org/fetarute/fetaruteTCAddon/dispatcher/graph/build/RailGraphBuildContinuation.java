package org.fetarute.fetaruteTCAddon.dispatcher.graph.build;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.TrackSourceStamp;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;

/**
 * 调度图构建的“续跑”状态快照：用于在达到 chunk 限制或玩家掉线后继续沿轨道扩张。
 *
 * <p>该对象仅用于内存缓存：不保证跨服务器重启/插件重载可用。
 */
public record RailGraphBuildContinuation(
    Instant createdAt,
    ConnectedRailNodeDiscoverySession discoverySession,
    List<RailNodeRecord> nodes,
    Optional<TrackSourceStamp> sourceStamp) {

  /** 探索任务先生成原始暂停状态，由命令收尾附上首次探索前捕获的凭据。 */
  public RailGraphBuildContinuation(
      Instant createdAt,
      ConnectedRailNodeDiscoverySession discoverySession,
      List<RailNodeRecord> nodes) {
    this(createdAt, discoverySession, nodes, Optional.empty());
  }

  public RailGraphBuildContinuation {
    Objects.requireNonNull(createdAt, "createdAt");
    Objects.requireNonNull(discoverySession, "discoverySession");
    Objects.requireNonNull(sourceStamp, "sourceStamp");
    nodes = nodes != null ? List.copyOf(nodes) : List.of();
  }

  /** 保留发现会话与区块票，附上原始来源凭据；续跑时禁止重新捕获以掩盖中间的改轨。 */
  public RailGraphBuildContinuation withSourceStamp(TrackSourceStamp source) {
    return new RailGraphBuildContinuation(createdAt, discoverySession, nodes, Optional.of(source));
  }
}
