package org.fetarute.fetaruteTCAddon.integration.tcc;

import com.bergerkiller.bukkit.coasters.TCCoasters;
import com.bergerkiller.bukkit.coasters.editor.PlayerEditState;
import com.bergerkiller.bukkit.coasters.editor.history.ChangeCancelledException;
import com.bergerkiller.bukkit.coasters.editor.history.HistoryChange;
import com.bergerkiller.bukkit.coasters.signs.power.NamedPowerChannel;
import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import com.bergerkiller.bukkit.coasters.tracks.TrackNodeSign;
import com.bergerkiller.bukkit.common.bases.IntVector3;
import com.bergerkiller.bukkit.common.utils.LogicUtil;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BiPredicate;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.NodeSignLines;

/**
 * 给 TCC 编辑器里选中的节点写牌子：只经 TCC 公开的改牌流程，权限、占用检查、粒子与撤销记录都和手动加牌一样。
 *
 * <p>本类直接引用 TCC 的类，只能在 TCCoasters 已启用时调用。
 */
public final class TccNodeSignEditor {

  /** 操作结果。 */
  public enum Outcome {
    NO_SELECTION,
    ONE_NODE_ONLY,
    ANIMATED,
    AMBIGUOUS,
    UNCHANGED,
    DONE,
    FAILED
  }

  /**
   * @param changed 实际改动的节点数
   * @param selected 选中的节点数
   */
  public record Result(Outcome outcome, int changed, int selected) {}

  /**
   * 一个选中的节点。
   *
   * @param x 所在轨道方块的坐标，{@code y}、{@code z} 同
   * @param signs 各块牌子的文本
   */
  public record NodeSigns(int x, int y, int z, List<String[]> signs) {
    public NodeSigns {
      signs = List.copyOf(signs);
    }
  }

  private TccNodeSignEditor() {}

  /**
   * 写牌子：节点上已有同类牌子就替换（红石通道保留），没有就加一块。
   *
   * @param oneNodeOnly 节点 ID 不可重复，这类牌子只能写一个节点
   */
  public static Result set(Plugin coasters, Player player, String[] wanted, boolean oneNodeOnly) {
    return set(
        stateOf(coasters, player),
        player,
        wanted,
        oneNodeOnly,
        (sign, who) -> sign.fireBuildEvent(who, true));
  }

  /** 摘掉选中节点上的 FTA 牌子，其余牌子不动。 */
  public static Result clear(Plugin coasters, Player player) {
    return clear(stateOf(coasters, player), player);
  }

  /** 选中节点上的牌子。 */
  public static List<NodeSigns> selected(Plugin coasters, Player player) {
    List<NodeSigns> result = new ArrayList<>();
    for (TrackNode node : stateOf(coasters, player).getEditedNodes()) {
      IntVector3 rail = node.getRailBlock(true);
      result.add(new NodeSigns(rail.x, rail.y, rail.z, linesOf(node)));
    }
    return result;
  }

  static Result set(
      PlayerEditState state,
      Player player,
      String[] wanted,
      boolean oneNodeOnly,
      BiPredicate<TrackNodeSign, Player> build) {
    state.deselectLockedNodes();
    List<TrackNode> nodes = List.copyOf(state.getEditedNodes());
    if (nodes.isEmpty()) {
      return new Result(Outcome.NO_SELECTION, 0, 0);
    }
    if (oneNodeOnly && nodes.size() > 1) {
      return new Result(Outcome.ONE_NODE_ONLY, 0, nodes.size());
    }
    List<NodeSignLines.Plan> plans = new ArrayList<>();
    for (TrackNode node : nodes) {
      if (node.hasAnimationStates()) {
        return new Result(Outcome.ANIMATED, 0, nodes.size());
      }
      NodeSignLines.Plan plan = NodeSignLines.plan(linesOf(node), wanted);
      if (plan.action() == NodeSignLines.Plan.Action.AMBIGUOUS) {
        return new Result(Outcome.AMBIGUOUS, 0, nodes.size());
      }
      plans.add(plan);
    }
    if (plans.stream().allMatch(plan -> plan.action() == NodeSignLines.Plan.Action.UNCHANGED)) {
      return new Result(Outcome.UNCHANGED, 0, nodes.size());
    }
    HistoryChange changes = state.getHistory().addChangeGroup();
    int changed = 0;
    for (int i = 0; i < nodes.size(); i++) {
      NodeSignLines.Plan plan = plans.get(i);
      if (plan.action() == NodeSignLines.Plan.Action.UNCHANGED) {
        continue;
      }
      TrackNode node = nodes.get(i);
      TrackNodeSign added = new TrackNodeSign(wanted.clone());
      TrackNodeSign[] next;
      if (plan.action() == NodeSignLines.Plan.Action.REPLACE) {
        TrackNodeSign replaced = node.getSigns()[plan.index()];
        for (NamedPowerChannel channel : replaced.getInputPowerChannels()) {
          added.addInputPowerChannel(channel);
        }
        for (NamedPowerChannel channel : replaced.getOutputPowerChannels()) {
          added.addOutputPowerChannel(channel);
        }
        next = node.getSigns().clone();
        next[plan.index()] = added;
      } else {
        next = LogicUtil.appendArrayElement(node.getSigns(), added);
      }
      TrackNodeSign[] old = node.getSigns();
      if (!setSigns(changes, player, node, next) || !build.test(added, player)) {
        node.setSigns(old);
        return new Result(Outcome.FAILED, changed, nodes.size());
      }
      changed++;
    }
    return new Result(Outcome.DONE, changed, nodes.size());
  }

  static Result clear(PlayerEditState state, Player player) {
    state.deselectLockedNodes();
    List<TrackNode> nodes = List.copyOf(state.getEditedNodes());
    if (nodes.isEmpty()) {
      return new Result(Outcome.NO_SELECTION, 0, 0);
    }
    for (TrackNode node : nodes) {
      if (node.hasAnimationStates()) {
        return new Result(Outcome.ANIMATED, 0, nodes.size());
      }
    }
    if (nodes.stream().noneMatch(TccNodeSignEditor::hasOurSign)) {
      return new Result(Outcome.UNCHANGED, 0, nodes.size());
    }
    HistoryChange changes = state.getHistory().addChangeGroup();
    int changed = 0;
    for (TrackNode node : nodes) {
      TrackNodeSign[] old = node.getSigns();
      TrackNodeSign[] kept =
          Arrays.stream(old)
              .filter(sign -> NodeSignLines.familyOf(sign.getLines()).isEmpty())
              .toArray(TrackNodeSign[]::new);
      if (kept.length == old.length) {
        continue;
      }
      if (!setSigns(changes, player, node, kept)) {
        node.setSigns(old);
        return new Result(Outcome.FAILED, changed, nodes.size());
      }
      changed++;
    }
    return new Result(Outcome.DONE, changed, nodes.size());
  }

  private static PlayerEditState stateOf(Plugin coasters, Player player) {
    if (coasters instanceof TCCoasters tcc) {
      return tcc.getEditState(player);
    }
    throw new IllegalArgumentException("不是 TCCoasters 插件: " + coasters);
  }

  private static boolean hasOurSign(TrackNode node) {
    return Arrays.stream(node.getSigns())
        .anyMatch(sign -> NodeSignLines.familyOf(sign.getLines()).isPresent());
  }

  private static boolean setSigns(
      HistoryChange changes, Player player, TrackNode node, TrackNodeSign[] next) {
    TrackNodeSign[] old = node.getSigns();
    try {
      changes.addChangeBeforeSetSigns(player, node, next);
      node.setSigns(next);
      changes.handleChangeAfterSetSigns(player, node, old);
      return true;
    } catch (ChangeCancelledException ex) {
      return false;
    }
  }

  private static List<String[]> linesOf(TrackNode node) {
    return Arrays.stream(node.getSigns()).map(TrackNodeSign::getLines).toList();
  }
}
