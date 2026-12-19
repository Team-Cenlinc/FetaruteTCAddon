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

  /** 同一条交路原路折回：车持着正向的单线方向，到折返点原子换向后回到起点。 */
  @Test
  void reversingInsideOneRouteGoesBackToTheStart() {
    List<NodeId> path = new ArrayList<>(LINE);
    path.addAll(reversed(LINE).subList(1, LINE.size()));
    DispatchScenarioHarness harness =
        DispatchScenarioHarness.builder()
            .nodes(LINE)
            .train("reverser", "there-and-back", List.copyOf(path), List.copyOf(path), 0)
            .build();

    harness.runTicks(LEG_TICKS * 2);

    assertEquals(ALFA, harness.positionOf("reverser"), harness.describeState());
    assertEquals(8, harness.progressOf("reverser"), harness.describeState());
    harness.assertNoViolationsOf("I1", "I2", "I3", "I4", "I6");
  }

  /** 在折返站停站：门控挡着信号 tick，换向要在发车门控里做。 */
  @Test
  void reversingAtAStoppingStationDepartsThroughTheGate() {
    List<NodeId> path = new ArrayList<>(LINE);
    path.addAll(reversed(LINE).subList(1, LINE.size()));
    DispatchScenarioHarness harness =
        DispatchScenarioHarness.builder()
            .nodes(LINE)
            .train("reverser", "there-and-back", List.copyOf(path), List.copyOf(path), 0)
            .build();
    for (int tick = 0; tick < LEG_TICKS && !ECHO.equals(harness.positionOf("reverser")); tick++) {
      harness.runTicks(1);
    }
    assertEquals(ECHO, harness.positionOf("reverser"), harness.describeState());

    String session = harness.holdAtStation("reverser");
    harness.runTicks(50);
    assertEquals(ECHO, harness.positionOf("reverser"), "门控在时不该发车");
    assertTrue(harness.departFromStation("reverser", session), harness.describeState());

    harness.runTicks(LEG_TICKS * 2);
    assertEquals(ALFA, harness.positionOf("reverser"), harness.describeState());
    harness.assertNoViolationsOf("I1", "I2", "I3", "I4", "I6");
  }

  /** 不在折返点时方向对不上是账本出了错：不能借换向掩盖，继续拦住。 */
  @Test
  void aWrongDirectionAwayFromAReversalStaysBlocked() {
    DispatchScenarioHarness harness =
        DispatchScenarioHarness.builder()
            .nodes(LINE)
            .train("confused", "out", LINE, LINE, 1)
            .build();
    harness.holdSingleRegion(
        "confused",
        "single:section:bridge:OP:S:ALFA:1~OP:S:ECHO:1",
        org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.CorridorDirection.B_TO_A);

    harness.runTicks(LEG_TICKS);

    assertEquals(BRAVO, harness.positionOf("confused"), harness.describeState());
    assertEquals("BLOCKED_BY_OCCUPANCY", harness.stopReasonOf("confused"), harness.describeState());
  }

  /** 换向后前方还有车：靠区间占用停在它身后，不共占。 */
  @Test
  void reversalStopsBehindATrainStillOnTheLine() {
    List<NodeId> path = new ArrayList<>(LINE);
    path.addAll(reversed(LINE).subList(1, LINE.size()));
    List<NodeId> toBravo = List.of(ALFA, BRAVO);
    DispatchScenarioHarness harness =
        DispatchScenarioHarness.builder()
            .nodes(LINE)
            .train("parked", "to-bravo", toBravo, toBravo, 1)
            .train("reverser", "there-and-back", List.copyOf(path), List.copyOf(path), 2)
            .build();

    harness.runTicks(LEG_TICKS * 2);

    assertEquals(BRAVO, harness.positionOf("parked"), harness.describeState());
    assertEquals(CHARLIE, harness.positionOf("reverser"), harness.describeState());
    assertEquals("BLOCKED_BY_OCCUPANCY", harness.stopReasonOf("reverser"), harness.describeState());
    harness.assertNoViolationsOf("I1", "I2", "I3", "I4", "I6");
  }
}
