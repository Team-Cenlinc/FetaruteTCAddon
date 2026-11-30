package org.fetarute.fetaruteTCAddon.dispatcher.graph.build;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockShortfallReport;

/**
 * 一次调度图 build 的最终输出（可能带续跑状态）。
 *
 * <p>当 {@link #completion()} 不是 {@link RailGraphBuildCompletion#COMPLETE} 时，结果可能缺失（例如未加载区块、达到配额上限
 * 或区块加载失败）；命令层应避免直接“替换连通分量”，以免误删旧图数据。
 *
 * <p>当 {@link #continuation()} 存在时，表示 discovery 阶段因 {@code maxChunks} 限制暂停，可用 {@code /fta graph
 * continue} 续跑（内存缓存，不保证跨重启）。
 *
 * <p>{@link #unterminatedDirections()} 列出按尽头线处理的超距方向，命令层需提示运维核对：若其中本应有真实区间，它已从图中缺失。
 *
 * <p>{@link #autoBlockShortfalls()} 列出没按间隔切够自动闭塞点的 TCC 区间及原因，命令层需提示运维到现场核对。
 */
public record RailGraphBuildOutcome(
    RailGraphBuildResult result,
    RailGraphBuildCompletion completion,
    Optional<RailGraphBuildContinuation> continuation,
    List<UnterminatedDirection> unterminatedDirections,
    List<AutoBlockShortfallReport> autoBlockShortfalls) {

  public RailGraphBuildOutcome {
    Objects.requireNonNull(result, "result");
    Objects.requireNonNull(completion, "completion");
    continuation = continuation != null ? continuation : Optional.empty();
    unterminatedDirections =
        unterminatedDirections != null ? List.copyOf(unterminatedDirections) : List.of();
    autoBlockShortfalls =
        autoBlockShortfalls != null ? List.copyOf(autoBlockShortfalls) : List.of();
  }

  /** 没有少切汇报的输出。 */
  public RailGraphBuildOutcome(
      RailGraphBuildResult result,
      RailGraphBuildCompletion completion,
      Optional<RailGraphBuildContinuation> continuation,
      List<UnterminatedDirection> unterminatedDirections) {
    this(result, completion, continuation, unterminatedDirections, List.of());
  }
}
