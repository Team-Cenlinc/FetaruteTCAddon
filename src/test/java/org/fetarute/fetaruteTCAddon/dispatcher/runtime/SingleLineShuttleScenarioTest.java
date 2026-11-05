package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.junit.jupiter.api.Test;

/**
 * 没有道岔的单线往复：单股道中间站不截断单线链，全线合成一个单线区。
 *
 * <p>折返走生产的 {@code dispatchLayover}。骨架不模拟到库销毁，车到终点后一直留在线上。
 */
class SingleLineShuttleScenarioTest {

  private static final NodeId ALFA = NodeId.of("OP:S:ALFA:1");
  private static final NodeId CHARLIE = NodeId.of("OP:S:CHARLIE:1");
  private static final NodeId BRAVO = NodeId.of("OP:S:BRAVO:1");
  private static final NodeId ECHO = NodeId.of("OP:S:ECHO:1");
  private static final List<NodeId> LINE =
      List.of(ALFA, BRAVO, CHARLIE, NodeId.of("OP:S:DELTA:1"), ECHO);
  private static final int LEG_TICKS = 1200;

  private static List<NodeId> reversed(List<NodeId> nodes) {
    List<NodeId> copy = new ArrayList<>(nodes);
    Collections.reverse(copy);
    return List.copyOf(copy);
  }

  /** 接一张折返票：先待命一段，再派发；返回改名后的车名。 */
  private static String turnBack(DispatchScenarioHarness harness, String train, String route) {
    harness.registerLayover(train);
    harness.runTicks(100);
    LayoverDispatchResult result = harness.dispatchTurnback(train, route);
    assertTrue(result.dispatched(), () -> result.reason() + "\n" + harness.describeState());
    return result.trainName().orElseThrow();
  }

  /** 一列车在全线单线区里来回跑：折返交接把单线方向整个换过来，出口落在硬窗口外也放行。 */
  @Test
  void oneTrainShuttlesBackAndForth() {
    DispatchScenarioHarness harness =
        DispatchScenarioHarness.builder()
            .nodes(LINE)
            .turnbackRoute("back", reversed(LINE))
            .turnbackRoute("again", LINE)
            .train("shuttle", "out", LINE, LINE, 0)
            .build();

    harness.runTicks(LEG_TICKS);
    assertEquals(ECHO, harness.positionOf("shuttle"), harness.describeState());

    String back = turnBack(harness, "shuttle", "back");
    harness.runTicks(LEG_TICKS);
    assertEquals(ALFA, harness.positionOf(back), harness.describeState());

    String again = turnBack(harness, back, "again");
    harness.runTicks(LEG_TICKS);
    assertEquals(ECHO, harness.positionOf(again), harness.describeState());

    harness.assertNoViolationsOf("I1", "I2", "I3", "I4", "I6");
  }

  /** 中间站短折返：对向车一直等在区外，折返车顺利回到起点。 */
  @Test
  void shortTurnKeepsTheOppositeTrainOutOfTheRegion() {
    List<NodeId> shortOut = List.of(ALFA, BRAVO, CHARLIE);
    DispatchScenarioHarness harness =
        DispatchScenarioHarness.builder()
            .nodes(LINE)
            .turnbackRoute("short-back", reversed(shortOut))
            .train("short", "short-out", shortOut, shortOut, 0)
            .train("west", "west-route", reversed(LINE), reversed(LINE), 0)
            .build();

    harness.runTicks(LEG_TICKS);
    assertEquals(CHARLIE, harness.positionOf("short"), harness.describeState());
    assertEquals(ECHO, harness.positionOf("west"), harness.describeState());

    String back = turnBack(harness, "short", "short-back");
    harness.runTicks(LEG_TICKS);

    assertEquals(ALFA, harness.positionOf(back), harness.describeState());
    assertEquals(ECHO, harness.positionOf("west"), harness.describeState());
    harness.assertNoViolationsOf("I1", "I2", "I3", "I4", "I6");
  }

  /**
   * 线上有第二列车而没有会让的地方：前车折返后迎着后车开，停在相邻站，两车一直僵持。
   *
   * <p>一条股道放不下对向的两列车，没有调度办法。这里钉住的是形态：不共占、不越过，只是谁也走不了。
   */
  @Test
  void aSecondTrainOnTheLineEndsInAStandoff() {
    DispatchScenarioHarness harness =
        DispatchScenarioHarness.builder()
            .nodes(LINE)
            .turnbackRoute("back", reversed(LINE))
            .train("lead", "out", LINE, LINE, 2)
            .train("follow", "out", LINE, LINE, 0)
            .build();

    harness.runTicks(LEG_TICKS);
    assertEquals(ECHO, harness.positionOf("lead"), harness.describeState());
    assertEquals(ALFA, harness.positionOf("follow"), "后车不进前车所在的单线区");

    String back = turnBack(harness, "lead", "back");
    harness.runTicks(LEG_TICKS * 2);

    assertEquals(BRAVO, harness.positionOf(back), harness.describeState());
    assertEquals(ALFA, harness.positionOf("follow"), harness.describeState());
    assertEquals("BLOCKED_BY_OCCUPANCY", harness.stopReasonOf(back));
    assertEquals("WAITING_FOR_SINGLE_ZONE", harness.stopReasonOf("follow"));
    harness.assertNoViolationsOf("I1", "I2", "I3", "I4", "I6");
  }

  /**
   * <b>当前已知缺陷</b>：同一条交路原路折回，车停在折返点走不了。
   *
   * <p>车持着正向的单线方向，折回时申请反向，被 {@code self-owned-single-opposite-direction} 拒绝。方向只在待命折返的原子交接里替换，
   * 交路内折返不走那条路；挡它的是它自己的硬授权，恢复层也不会清。
   *
   * <p><b>修好后本用例会失败</b>，到时改成断言车回到起点。
   */
  @Test
  void reversingInsideOneRouteCurrentlyBlocksItself() {
    List<NodeId> path = new ArrayList<>(LINE);
    path.addAll(reversed(LINE).subList(1, LINE.size()));
    DispatchScenarioHarness harness =
        DispatchScenarioHarness.builder()
            .nodes(LINE)
            .smartRecoveryLayer(true)
            .train("reverser", "there-and-back", List.copyOf(path), List.copyOf(path), 0)
            .build();

    harness.runTicks(LEG_TICKS * 2);

    assertEquals(ECHO, harness.positionOf("reverser"), harness.describeState());
    assertEquals("BLOCKED_BY_OCCUPANCY", harness.stopReasonOf("reverser"));
    harness.assertNoViolationsOf("I1", "I2", "I3", "I4", "I6");
  }
}
