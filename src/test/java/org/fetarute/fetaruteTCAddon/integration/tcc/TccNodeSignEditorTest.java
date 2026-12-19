package org.fetarute.fetaruteTCAddon.integration.tcc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.coasters.editor.PlayerEditHistory;
import com.bergerkiller.bukkit.coasters.editor.PlayerEditState;
import com.bergerkiller.bukkit.coasters.editor.history.ChangeCancelledException;
import com.bergerkiller.bukkit.coasters.editor.history.HistoryChange;
import com.bergerkiller.bukkit.coasters.tracks.TrackConnection;
import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import com.bergerkiller.bukkit.coasters.tracks.TrackNodeSign;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiPredicate;
import org.bukkit.entity.Player;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.NodeSignLines;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TccNodeSignEditorTest {

  private static final String[] STATION =
      NodeSignLines.autoStation("SURC:S:PPK:1", "N").orElseThrow();
  private static final String[] WAYPOINT =
      NodeSignLines.waypoint("SURC:PPK:RVS:1:001").orElseThrow();
  private static final String[] PROPERTY = {"[train]", "property", "speed", "1"};

  private final Player player = mock(Player.class);
  private final PlayerEditState state = mock(PlayerEditState.class);
  private final HistoryChange changes = mock(HistoryChange.class);
  private final Set<TrackNode> selected = new LinkedHashSet<>();
  private final List<TrackNodeSign> built = new ArrayList<>();
  private final BiPredicate<TrackNodeSign, Player> accept =
      (sign, who) -> {
        built.add(sign);
        return true;
      };

  @BeforeEach
  void setUp() {
    PlayerEditHistory history = mock(PlayerEditHistory.class);
    when(state.getHistory()).thenReturn(history);
    when(history.addChangeGroup()).thenReturn(changes);
    when(state.getEditedNodes()).thenReturn(selected);
  }

  /** 假节点：记下牌子，不接 TCC 世界。 */
  private TrackNode node(String[]... signs) {
    TrackNode node = mock(TrackNode.class);
    TrackNodeSign[][] current = {
      java.util.Arrays.stream(signs)
          .map(lines -> new TrackNodeSign(lines.clone()))
          .toArray(TrackNodeSign[]::new)
    };
    when(node.getSigns()).thenAnswer(invocation -> current[0]);
    doAnswer(
            invocation -> {
              current[0] = invocation.getArgument(0);
              return null;
            })
        .when(node)
        .setSigns(any());
    selected.add(node);
    return node;
  }

  private TccNodeSignEditor.Result set(String[] wanted, boolean oneNodeOnly) {
    return TccNodeSignEditor.set(state, player, wanted, oneNodeOnly, accept);
  }

  private static void assertSigns(TrackNode node, String[]... expected) {
    TrackNodeSign[] signs = node.getSigns();
    assertEquals(expected.length, signs.length);
    for (int i = 0; i < expected.length; i++) {
      assertArrayEquals(expected[i], signs[i].getLines());
    }
  }

  /** 新加一块：别的牌子留着，经 TCC 的改牌流程，并发建牌事件。 */
  @Test
  void addsASignAndKeepsTheOthers() throws Exception {
    TrackNode node = node(PROPERTY);

    TccNodeSignEditor.Result result = set(STATION, true);

    assertEquals(TccNodeSignEditor.Outcome.DONE, result.outcome());
    assertEquals(1, result.changed());
    assertSigns(node, PROPERTY, STATION);
    verify(changes).addChangeBeforeSetSigns(any(), any(), any());
    verify(changes).handleChangeAfterSetSigns(any(), any(), any());
    assertEquals(1, built.size());
    assertSame(node.getSigns()[1], built.get(0));
  }

  /** 重复设置：替换同类牌子，位置不变。 */
  @Test
  void replacesTheExistingNodeSign() {
    TrackNode node = node(WAYPOINT, PROPERTY);

    assertEquals(TccNodeSignEditor.Outcome.DONE, set(STATION, true).outcome());

    assertSigns(node, STATION, PROPERTY);
  }

  @Test
  void unchangedSignIsNotRewritten() {
    TrackNode node = node(STATION);

    assertEquals(TccNodeSignEditor.Outcome.UNCHANGED, set(STATION, true).outcome());

    verify(node, never()).setSigns(any());
    assertTrue(built.isEmpty());
  }

  @Test
  void noSelectionIsReported() {
    assertEquals(TccNodeSignEditor.Outcome.NO_SELECTION, set(STATION, true).outcome());
    assertEquals(
        TccNodeSignEditor.Outcome.NO_SELECTION, TccNodeSignEditor.clear(state, player).outcome());
  }

  /** 节点 ID 不能重复：选中多个节点时一个都不写。 */
  @Test
  void nodeSignsGoOnExactlyOneNode() {
    TrackNode first = node();
    TrackNode second = node();

    TccNodeSignEditor.Result result = set(STATION, true);

    assertEquals(TccNodeSignEditor.Outcome.ONE_NODE_ONLY, result.outcome());
    assertEquals(2, result.selected());
    verify(first, never()).setSigns(any());
    verify(second, never()).setSigns(any());
  }

  /** 停车位置标没有 ID，可以一次写多个节点。 */
  @Test
  void stopMarksGoOnEverySelectedNode() {
    String[] mark = NodeSignLines.stopMark("car:4", null).orElseThrow();
    TrackNode first = node();
    TrackNode second = node(mark);

    TccNodeSignEditor.Result result = set(mark, false);

    assertEquals(TccNodeSignEditor.Outcome.DONE, result.outcome());
    assertEquals(1, result.changed());
    assertSigns(first, mark);
    assertSigns(second, mark);
  }

  /** 动画节点的牌子还存在动画状态里，只改当前的会被动画切回去：拒绝。 */
  @Test
  void animatedNodesAreRefused() {
    TrackNode node = node();
    when(node.hasAnimationStates()).thenReturn(true);

    assertEquals(TccNodeSignEditor.Outcome.ANIMATED, set(STATION, true).outcome());
    assertEquals(
        TccNodeSignEditor.Outcome.ANIMATED, TccNodeSignEditor.clear(state, player).outcome());
    verify(node, never()).setSigns(any());
  }

  @Test
  void severalSignsOfTheSameFamilyAreRefused() {
    TrackNode node = node(WAYPOINT, WAYPOINT);

    assertEquals(TccNodeSignEditor.Outcome.AMBIGUOUS, set(STATION, true).outcome());
    verify(node, never()).setSigns(any());
  }

  /** 建牌被拒（ID 冲突、没权限）：牌子退回原样。 */
  @Test
  void refusedBuildRestoresTheSigns() {
    TrackNode node = node(WAYPOINT);

    TccNodeSignEditor.Result result =
        TccNodeSignEditor.set(state, player, STATION, true, (sign, who) -> false);

    assertEquals(TccNodeSignEditor.Outcome.FAILED, result.outcome());
    assertSigns(node, WAYPOINT);
  }

  /** TCC 拦下改牌（没权限、或别的插件取消了事件）：牌子退回原样，也不发建牌事件。 */
  @Test
  void cancelledChangeRestoresTheSigns() throws Exception {
    TrackNode node = node(WAYPOINT);
    doThrow(new ChangeCancelledException())
        .when(changes)
        .handleChangeAfterSetSigns(any(), any(), any());

    assertEquals(TccNodeSignEditor.Outcome.FAILED, set(STATION, true).outcome());

    assertSigns(node, WAYPOINT);
    assertTrue(built.isEmpty());
  }

  /** 清除：只摘 FTA 的牌子，别的牌子留着；没有可摘的不算改动。 */
  @Test
  void clearRemovesOnlyOurSigns() {
    TrackNode ours = node(STATION, PROPERTY, NodeSignLines.stopMark("car:4", null).orElseThrow());
    TrackNode other = node(PROPERTY);

    TccNodeSignEditor.Result result = TccNodeSignEditor.clear(state, player);

    assertEquals(TccNodeSignEditor.Outcome.DONE, result.outcome());
    assertEquals(1, result.changed());
    assertSigns(ours, PROPERTY);
    verify(other, never()).setSigns(any());
  }

  private static final String[] SWITCHER = NodeSignLines.switcher();
  private static final String[] CONDITIONAL_SWITCHER = {"[train]", "switcher", "tag1", ""};

  /** 分岔节点：连着三条轨道。 */
  private TrackNode junction(String[]... signs) {
    TrackNode node = node(signs);
    List<TrackConnection> connections =
        List.of(
            mock(TrackConnection.class), mock(TrackConnection.class), mock(TrackConnection.class));
    when(node.getConnections()).thenReturn(connections);
    return node;
  }

  private TccNodeSignEditor.SwitcherResult setSwitchers() {
    return TccNodeSignEditor.setSwitchers(state, player, accept);
  }

  /** 选一片：只给分岔节点写寻路道岔牌子，别的牌子留着，普通节点跳过并计数。 */
  @Test
  void switchersGoOnlyOnJunctions() {
    TrackNode first = junction(WAYPOINT);
    TrackNode second = junction();
    TrackNode plain = node();

    TccNodeSignEditor.SwitcherResult result = setSwitchers();

    assertEquals(TccNodeSignEditor.Outcome.DONE, result.result().outcome());
    assertEquals(2, result.result().changed());
    assertEquals(3, result.result().selected());
    assertEquals(1, result.plain());
    assertEquals(0, result.conditional());
    assertArrayEquals(new String[] {"[+train]", "switcher", "", ""}, SWITCHER);
    assertSigns(first, WAYPOINT, SWITCHER);
    assertSigns(second, SWITCHER);
    verify(plain, never()).setSigns(any());
    assertEquals(2, built.size());
  }

  @Test
  void switchersNeedAJunction() {
    TrackNode plain = node();

    TccNodeSignEditor.SwitcherResult result = setSwitchers();

    assertEquals(TccNodeSignEditor.Outcome.NO_JUNCTION, result.result().outcome());
    assertEquals(1, result.plain());
    verify(plain, never()).setSigns(any());
    assertEquals(
        TccNodeSignEditor.Outcome.NO_SELECTION,
        TccNodeSignEditor.setSwitchers(mock(PlayerEditState.class), player, accept)
            .result()
            .outcome());
  }

  /** 已是常开寻路道岔的不动；不带加号的换成常开牌头，位置不变。 */
  @Test
  void existingPathFindingSwitchersAreKeptOrUpgraded() {
    String[] plainHeader = {"[train]", "switcher", "", ""};
    TrackNode upgraded = junction(plainHeader, PROPERTY);
    TrackNode current = junction(SWITCHER.clone());

    TccNodeSignEditor.SwitcherResult result = setSwitchers();

    assertEquals(TccNodeSignEditor.Outcome.DONE, result.result().outcome());
    assertEquals(1, result.result().changed());
    assertSigns(upgraded, SWITCHER, PROPERTY);
    verify(current, never()).setSigns(any());
  }

  /** 写了条件的道岔牌子是手工配的扳道逻辑：这个节点不动，也不另加寻路道岔。 */
  @Test
  void conditionalSwitchersAreLeftAlone() {
    TrackNode conditional = junction(CONDITIONAL_SWITCHER);

    TccNodeSignEditor.SwitcherResult result = setSwitchers();

    assertEquals(TccNodeSignEditor.Outcome.UNCHANGED, result.result().outcome());
    assertEquals(1, result.conditional());
    assertEquals(0, result.plain());
    verify(conditional, never()).setSigns(any());
    assertTrue(built.isEmpty());
  }

  /** 动画分岔节点和写别的牌子一样拒绝。 */
  @Test
  void animatedJunctionsAreRefused() {
    TrackNode node = junction();
    when(node.hasAnimationStates()).thenReturn(true);

    assertEquals(TccNodeSignEditor.Outcome.ANIMATED, setSwitchers().result().outcome());
    verify(node, never()).setSigns(any());
  }

  /** 道岔牌子是 TrainCarts 的牌子：清除时留着，只有道岔牌子的节点不算有可摘的。 */
  @Test
  void clearKeepsSwitchers() {
    TrackNode both = junction(STATION, SWITCHER.clone());
    TrackNode onlySwitcher = junction(SWITCHER.clone());

    TccNodeSignEditor.Result result = TccNodeSignEditor.clear(state, player);

    assertEquals(TccNodeSignEditor.Outcome.DONE, result.outcome());
    assertEquals(1, result.changed());
    assertSigns(both, SWITCHER);
    verify(onlySwitcher, never()).setSigns(any());
  }
}
