package org.fetarute.fetaruteTCAddon.dispatcher.sign;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class NodeSignLinesTest {

  private static final String STATION = "SURC:S:PPK:1";
  private static final String INTERVAL = "SURC:PPK:RVS:1:001";
  private static final String DEPOT = "SURC:D:OFL:1";

  /** 写出来的四行要能被手写牌子的解析认回同一个节点。 */
  @Test
  void writtenLinesParseBackToTheSameNode() {
    String[] station = NodeSignLines.autoStation(STATION, "ne").orElseThrow();
    assertArrayEquals(new String[] {"[+train]", "autostation", STATION, "NE"}, station);
    SignNodeDefinition parsed = NodeSignDefinitionParser.parseLines(station).orElseThrow();
    assertEquals(STATION, parsed.nodeId().value());
    assertEquals(Optional.of("NORTH_EAST"), parsed.doorDirection());

    assertEquals(
        INTERVAL,
        NodeSignDefinitionParser.parseLines(NodeSignLines.waypoint(INTERVAL).orElseThrow())
            .orElseThrow()
            .nodeId()
            .value());
    assertArrayEquals(
        new String[] {"[+train]", "depot", DEPOT, "4m"},
        NodeSignLines.depot(DEPOT, "4m").orElseThrow());
    assertArrayEquals(
        new String[] {"[+train]", "depot", DEPOT, ""},
        NodeSignLines.depot(DEPOT, null).orElseThrow());
  }

  /** 节点 ID 要和牌子类型对得上：站台 ID 不能写进区间点牌子。 */
  @Test
  void idMustMatchTheSignKind() {
    assertTrue(NodeSignLines.waypoint(STATION).isEmpty());
    assertTrue(NodeSignLines.autoStation(INTERVAL, "N").isEmpty());
    assertTrue(NodeSignLines.depot(STATION, null).isEmpty());
    assertTrue(NodeSignLines.waypoint("不是节点").isEmpty());
  }

  /** 开门方向写错不能退成不开门：手写牌子会悄悄不开，命令当场拒绝。NONE 是明确的写法。 */
  @Test
  void doorMustBeRecognised() {
    assertTrue(NodeSignLines.validDoor("n"));
    assertTrue(NodeSignLines.validDoor("BOTH"));
    assertTrue(NodeSignLines.validDoor("none"));
    assertFalse(NodeSignLines.validDoor("up"));
    assertFalse(NodeSignLines.validDoor(""));
    assertFalse(NodeSignLines.validDoor(null));
  }

  /** 停车位置标必须写 car:，door: 可选。 */
  @Test
  void stopMarkRequiresCar() {
    assertArrayEquals(
        new String[] {"[+train]", "stopmark", "car:4", "door:1"},
        NodeSignLines.stopMark("car:4", "door:1").orElseThrow());
    assertArrayEquals(
        new String[] {"[+train]", "stopmark", "car:4", ""},
        NodeSignLines.stopMark("car:4", null).orElseThrow());
    assertTrue(NodeSignLines.stopMark("door:1", null).isEmpty());
  }

  @Test
  void familyOnlyCoversTrainAndCartSignsOfOurOwn() {
    assertEquals(
        Optional.of(NodeSignLines.Family.NODE),
        NodeSignLines.familyOf(new String[] {"[cart]", "AutoStation", "写错的 ID", ""}));
    assertEquals(
        Optional.of(NodeSignLines.Family.STOP_MARK),
        NodeSignLines.familyOf(new String[] {"[train]", "stopmark", "car:4", ""}));
    assertTrue(NodeSignLines.familyOf(new String[] {"[train]", "property", "", ""}).isEmpty());
    assertTrue(NodeSignLines.familyOf(new String[] {"随便写", "waypoint", "", ""}).isEmpty());
    assertTrue(NodeSignLines.familyOf(new String[] {"[train]"}).isEmpty());
  }

  /** 寻路道岔自成一类，但不算本插件的牌子；写了条件的道岔不归任何一类。 */
  @Test
  void switcherFamilyCoversOnlyPathFindingSwitchers() {
    assertEquals(
        Optional.of(NodeSignLines.Family.SWITCHER),
        NodeSignLines.familyOf(NodeSignLines.switcher()));
    assertEquals(
        Optional.of(NodeSignLines.Family.SWITCHER),
        NodeSignLines.familyOf(new String[] {"[cart]", "Switcher"}));
    String[] conditional = {"[train]", "switcher", "", "tag1"};
    assertTrue(NodeSignLines.familyOf(conditional).isEmpty());
    assertTrue(NodeSignLines.isConditionalSwitcher(conditional));
    assertFalse(NodeSignLines.isConditionalSwitcher(NodeSignLines.switcher()));
    assertFalse(NodeSignLines.isConditionalSwitcher(new String[] {"[train]", "tag", "a", ""}));
    assertFalse(NodeSignLines.isConditionalSwitcher(new String[] {"[train]", "switcher", "", ""}));
    // 反相红石、逐车厢触发的寻路道岔是手工配的，换成常开牌头会改掉原意
    assertTrue(NodeSignLines.isConditionalSwitcher(new String[] {"[!train]", "switcher", "", ""}));
    assertTrue(NodeSignLines.isConditionalSwitcher(new String[] {"[cart]", "switcher", "", ""}));

    assertFalse(NodeSignLines.isFtaSign(NodeSignLines.switcher()));
    assertTrue(NodeSignLines.isFtaSign(new String[] {"[train]", "stopmark", "car:4", ""}));
    assertTrue(NodeSignLines.isFtaSign(new String[] {"[+train]", "waypoint", "写错的 ID", ""}));
    assertFalse(NodeSignLines.isFtaSign(new String[] {"[train]", "property", "", ""}));
  }

  /** 牌头是常开的：TC 真按常开解析，不是只有文字带加号。 */
  @Test
  void writtenHeaderIsAlwaysOn() {
    com.bergerkiller.bukkit.tc.SignActionHeader header =
        com.bergerkiller.bukkit.tc.SignActionHeader.parse(NodeSignLines.HEADER);
    assertTrue(header.isTrain());
    assertTrue(header.isAlwaysOn());
  }

  /** 先前写成不带加号的牌子，重跑同一条命令会换成常开牌头；已是常开的不动。 */
  @Test
  void planUpgradesAPlainHeaderToAlwaysOn() {
    String[] wanted = NodeSignLines.autoStation(STATION, "N").orElseThrow();
    String[] plain = {"[train]", "autostation", STATION, "N"};

    assertEquals(
        new NodeSignLines.Plan(NodeSignLines.Plan.Action.REPLACE, 0),
        NodeSignLines.plan(List.<String[]>of(plain), wanted));
    assertEquals(
        NodeSignLines.Plan.Action.UNCHANGED,
        NodeSignLines.plan(List.<String[]>of(wanted.clone()), wanted).action());
  }

  /** 只和同类牌子比：节点牌子换节点牌子，别的牌子不算。 */
  @Test
  void planReplacesOnlyTheSameFamily() {
    String[] wanted = NodeSignLines.autoStation(STATION, "N").orElseThrow();
    String[] otherSign = {"[train]", "property", "speed", "1"};
    String[] oldNode = NodeSignLines.waypoint(INTERVAL).orElseThrow();
    String[] stopMark = NodeSignLines.stopMark("car:4", null).orElseThrow();

    assertEquals(
        NodeSignLines.Plan.Action.ADD,
        NodeSignLines.plan(List.of(otherSign, stopMark), wanted).action());
    assertEquals(
        new NodeSignLines.Plan(NodeSignLines.Plan.Action.REPLACE, 1),
        NodeSignLines.plan(List.of(otherSign, oldNode), wanted));
    assertEquals(
        NodeSignLines.Plan.Action.UNCHANGED,
        NodeSignLines.plan(List.<String[]>of(wanted.clone()), wanted).action());
    assertEquals(
        NodeSignLines.Plan.Action.AMBIGUOUS,
        NodeSignLines.plan(List.of(oldNode, wanted.clone()), wanted).action());
  }
}
