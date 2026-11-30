package org.fetarute.fetaruteTCAddon.dispatcher.graph.build;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;

/**
 * 图构建结果。
 *
 * <p>{@code missingSwitcherJunctions}：本次探索走到的、一块道岔牌子都没挂的 TCC 分岔（轨道方块），命令层提示运维补挂。build 填写，
 * 合并进旧图时沿用；refresh 与 extend 直接从探索器取，删除与载入暂存图时为空。
 */
public record RailGraphBuildResult(
    RailGraph graph,
    Instant builtAt,
    String nodeSignature,
    List<RailNodeRecord> nodes,
    List<RailBlockPos> missingSwitcherJunctions,
    List<DuplicateNodeId> duplicateNodeIds) {

  public RailGraphBuildResult {
    Objects.requireNonNull(graph, "graph");
    Objects.requireNonNull(builtAt, "builtAt");
    nodeSignature = nodeSignature == null ? "" : nodeSignature;
    nodes = nodes != null ? List.copyOf(nodes) : List.of();
    missingSwitcherJunctions =
        missingSwitcherJunctions != null ? List.copyOf(missingSwitcherJunctions) : List.of();
    duplicateNodeIds = duplicateNodeIds != null ? List.copyOf(duplicateNodeIds) : List.of();
  }
}
