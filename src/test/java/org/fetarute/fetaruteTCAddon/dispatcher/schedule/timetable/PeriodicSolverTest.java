package org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 周期层求解：合成夹具上的相位错开、超容量如实报、靠途中多停排开、避开邻表、确定性。 */
class PeriodicSolverTest {

  private static final TimetableConflictChecker.Footprints FOOTPRINTS =
      new TimetableConflictChecker.Footprints(TimetableConflictChecker.GraphIndex.of(null));

  /** 走行超过两个超周期，前几圈的到达仍应在当前周期接上同股道发车。 */
  @Test
  void longRunFeedsTheSinglePlatformAcrossCycles() {
    assertLongTurnback(1);
  }

  /** 多股道站场同样从前几圈接车，不能将已知容量当成无限停车场或吞掉跨周期接续。 */
  @Test
  void twoPlatformsRetainTheCrossCycleFeed() {
    assertLongTurnback(2);
  }

  private void assertLongTurnback(int capacity) {
    UUID inbound = route("in");
    UUID outbound = route("out");
    var stub = Optional.of(new TimetableConflictChecker.Platform("OP:S:X:1", "OP:S:X", false));
    var index = new TimetableConflictChecker.GraphIndex(null, Map.of("OP:S:X", capacity), Map.of());
    var arriving =
        new PeriodicSolver.Shape(
            inbound,
            "",
            List.of(),
            new int[0],
            new int[0],
            320,
            Optional.empty(),
            stub,
            10,
            true,
            true,
            false,
            List.of());
    var departing =
        new PeriodicSolver.Shape(
            outbound,
            "",
            List.of(),
            new int[0],
            new int[0],
            25,
            stub,
            Optional.empty(),
            0,
            true,
            false,
            false,
            List.of());
    var input =
        new PeriodicSolver.Input(
            List.of(flow("in", 100, inbound), flow("out", 100, outbound)),
            Map.of(inbound, arriving, outbound, departing),
            new TimetableConflictChecker.Footprints(index),
            5,
            60,
            0,
            Map.of("in", 0, "out", 35),
            4,
            List.of(),
            0,
            java.util.Set.of("in", "out"),
            60);
    var solution = PeriodicSolver.solve(input);
    assertEquals(0, solution.stranded());
    assertEquals(java.util.Set.of(inbound), solution.feeders().get(outbound));
  }

  /** 两股道先到两车，随后连续发两班。首班不能把较早的可回库车底提前挤走。 */
  @Test
  void twoReadyVehiclesCanFeedConsecutiveDepartures() {
    var platform = Optional.of(new TimetableConflictChecker.Platform("OP:S:X:1", "OP:S:X", true));
    var index = new TimetableConflictChecker.GraphIndex(null, Map.of("OP:S:X", 2), Map.of());
    var phases = Map.of("in1", 0, "in2", 10, "out1", 40, "out2", 55);
    var shapes = new java.util.LinkedHashMap<UUID, PeriodicSolver.Shape>();
    var flows = new java.util.ArrayList<PeriodicSolver.Flow>();
    for (String name : List.of("in1", "in2", "out1", "out2")) {
      boolean inbound = name.startsWith("in");
      UUID id = route(name);
      flows.add(flow(name, 100, id));
      shapes.put(
          id,
          new PeriodicSolver.Shape(
              id,
              "",
              List.of(),
              new int[0],
              new int[0],
              10,
              inbound ? Optional.empty() : platform,
              inbound ? platform : Optional.empty(),
              5,
              true,
              inbound,
              false,
              List.of()));
    }
    var result =
        PeriodicSolver.solve(
            new PeriodicSolver.Input(
                flows,
                shapes,
                new TimetableConflictChecker.Footprints(index),
                0,
                60,
                0,
                phases,
                4,
                List.of(),
                0,
                phases.keySet(),
                60));
    assertEquals(0, result.stranded(), result::describe);
    assertEquals(java.util.Set.of(route("in1")), result.feeders().get(route("out1")));
    assertEquals(java.util.Set.of(route("in2")), result.feeders().get(route("out2")));
  }

  @Test
  void twoFlowsOnOneTrackAreStaggered() {
    UUID a = route("a");
    UUID b = route("b");
    PeriodicSolver.Solution solution =
        PeriodicSolver.solve(
            input(
                List.of(flow("A", 100, a), flow("B", 100, b)),
                Map.of(a, shape(a, cell("e1", 0, 40)), b, shape(b, cell("e1", 0, 40))),
                0));
    assertEquals(0, solution.conflicts());
    int gap = Math.floorMod(solution.phases().get("B") - solution.phases().get("A"), 100);
    assertTrue(gap >= 40 && gap <= 60, "两条流在同一股道上须错开至少一格: " + gap);
  }

  @Test
  void overCapacityIsReportedNotHidden() {
    UUID a = route("a");
    UUID b = route("b");
    UUID c = route("c");
    PeriodicSolver.Solution solution =
        PeriodicSolver.solve(
            input(
                List.of(flow("A", 100, a), flow("B", 100, b), flow("C", 100, c)),
                Map.of(
                    a, shape(a, cell("e1", 0, 40)),
                    b, shape(b, cell("e1", 0, 40)),
                    c, shape(c, cell("e1", 0, 40))),
                0));
    assertTrue(solution.conflicts() > 0, "三条 40 秒的流挤不进 100 秒的环");
  }

  @Test
  void intermediateHoldResolvesWhatPhaseAloneCannot() {
    // B 先放（键序在前）：e1 占 [0,40)，e2 占 [10,50)。A 过 e1 到中途站（停 5 秒，40 到 45 发），再过 e2。
    // 只挪相位时 A 的 e1 只能放在 [40,60]，此时 e2 必撞；在中途站多停 45–70 秒才错得开。
    UUID a = route("a");
    UUID b = route("b");
    PeriodicSolver.Shape held =
        new PeriodicSolver.Shape(
            a,
            "",
            List.of(cell("e1", 0, 40), cell("e2", 45, 85)),
            new int[] {45},
            new int[] {1},
            85,
            Optional.empty(),
            Optional.empty(),
            0,
            true,
            true,
            false,
            List.of());
    PeriodicSolver.Solution solution =
        PeriodicSolver.solve(
            input(
                List.of(flow("A-follow", 100, a), flow("A-base", 100, b)),
                Map.of(a, held, b, shape(b, cell("e1", 0, 40), cell("e2", 10, 50))),
                70));
    assertEquals(0, solution.conflicts());
    assertFalse(solution.holds().isEmpty(), "须靠中途多停排开");
    int hold = solution.holds().get(a).get(1);
    assertTrue(hold >= 45 && hold <= 70, "多停应在 45–70 秒: " + hold);
  }

  @Test
  void aNeighborRunIsAvoidedByPhase() {
    UUID a = route("a");
    PeriodicSolver.Solution solution =
        PeriodicSolver.solve(
            withNeighbor(
                List.of(flow("A", 100, a)),
                Map.of(a, shape(a, cell("e1", 0, 40))),
                cell("e1", 0, 40)));
    int phase = solution.phases().get("A");
    assertTrue(phase >= 40 && phase <= 60, "邻表占 [0,40)，本表 40 秒的运行只能放在 [40,60]: " + phase);
  }

  @Test
  void aSingleLineNeighborOnlyRepelsOpposingRuns() {
    UUID a = route("a");
    PeriodicSolver.Solution following =
        PeriodicSolver.solve(
            withNeighbor(
                List.of(flow("A", 100, a)),
                Map.of(a, shape(a, single(0, 40, 1))),
                single(0, 40, 1)));
    assertEquals(0, following.phases().get("A"), "单线同向跟着邻表走不算相撞，不必挪");

    PeriodicSolver.Solution opposing =
        PeriodicSolver.solve(
            withNeighbor(
                List.of(flow("A", 100, a)),
                Map.of(a, shape(a, single(0, 40, -1))),
                single(0, 40, 1)));
    int phase = opposing.phases().get("A");
    assertTrue(phase >= 40 && phase <= 60, "单线对向须避开邻表: " + phase);
  }

  @Test
  void sameInputSameSolution() {
    UUID a = route("a");
    UUID b = route("b");
    PeriodicSolver.Input input =
        input(
            List.of(flow("A", 120, a), flow("B", 180, b)),
            Map.of(
                a, shape(a, cell("e1", 0, 30), cell("e2", 30, 50)),
                b, shape(b, cell("e2", 0, 25), cell("e1", 25, 45))),
            0);
    assertEquals(PeriodicSolver.solve(input), PeriodicSolver.solve(input));
    assertEquals(360, PeriodicSolver.solve(input).hyperperiod());
  }

  /**
   * 先放的流挡住后放的流时，局部修复把先放的那条挪开。A、B 各占股道 60 秒，偏好相位分别在 0 与 100；Z 占 100 秒、最后放。 贪心按偏好把 A、B 放在 [0,60) 与
   * [100,160)，只剩 40 秒与 80 秒两个空档，Z 放不下；回溯的候选只在偏好相位附近几秒，也挪不出 100 秒的空档。 把 A 拿出来按 B、Z 已放好的位置重放，就落进 Z
   * 后面的空档，整环排开。
   */
  @Test
  void localRepairMovesAnEarlierFlowOutOfTheWay() {
    UUID a = route("a");
    UUID b = route("b");
    UUID z = route("z");
    PeriodicSolver.Solution solution =
        PeriodicSolver.solve(
            new PeriodicSolver.Input(
                List.of(flow("A", 240, a), flow("B", 240, b), flow("Z", 240, z)),
                Map.of(
                    a, shape(a, cell("e1", 0, 60)),
                    b, shape(b, cell("e1", 0, 60)),
                    z, shape(z, cell("e1", 0, 100))),
                FOOTPRINTS,
                0,
                600,
                0,
                Map.of("B", 100)));
    assertEquals(0, solution.conflicts(), solution::describe);
    assertTrue(solution.repairs() > 0, "回溯解不出、须经局部修复: " + solution.describe());
    assertTrue(solution.describe().contains("逐流重放调整"), solution::describe);
  }

  /** 回溯已经排开的输入不做局部修复：报告里也不提。 */
  @Test
  void aSettledSolutionIsNotRepaired() {
    UUID a = route("a");
    UUID b = route("b");
    PeriodicSolver.Solution solution =
        PeriodicSolver.solve(
            input(
                List.of(flow("A", 100, a), flow("B", 100, b)),
                Map.of(a, shape(a, cell("e1", 0, 40)), b, shape(b, cell("e1", 0, 40))),
                0));
    assertEquals(0, solution.conflicts());
    assertEquals(0, solution.repairs());
    assertFalse(solution.describe().contains("逐流重放"), solution::describe);
  }

  /** 闭塞格缓冲：两条流在同一闭塞格上各占 40 秒，缓冲 10 秒，环 100 秒里只剩前后各隔 10 秒这一种排法。 */
  @Test
  void theBlockingBufferSpacesRunsOnABlockingCell() {
    UUID a = route("a");
    UUID b = route("b");
    PeriodicSolver.Solution solution =
        PeriodicSolver.solve(
            buffered(
                List.of(flow("A", 100, a), flow("B", 100, b)),
                Map.of(
                    a, shape(a, blockingCell("e1", 0, 40)),
                    b, shape(b, blockingCell("e1", 0, 40))),
                List.of(),
                10));
    assertEquals(0, solution.conflicts(), solution::describe);
    assertEquals(50, Math.floorMod(solution.phases().get("B") - solution.phases().get("A"), 100));
  }

  /** 缓冲只加在闭塞格上：两条流各占同一占用格 40 秒，30 秒的缓冲若也加在占用格上，环 100 秒就排不下；不加才排得开。 */
  @Test
  void theBlockingBufferLeavesOccupationCellsAlone() {
    UUID a = route("a");
    UUID b = route("b");
    PeriodicSolver.Solution solution =
        PeriodicSolver.solve(
            buffered(
                List.of(flow("A", 100, a), flow("B", 100, b)),
                Map.of(a, shape(a, cell("e1", 0, 40)), b, shape(b, cell("e1", 0, 40))),
                List.of(),
                30));
    assertEquals(0, solution.conflicts(), solution::describe);
  }

  /** 邻表在闭塞格上的那一趟同样加缓冲：本表这一班要落在它放出之后再隔 10 秒，也要在它下一趟之前留出 10 秒。 */
  @Test
  void aNeighborRunOnABlockingCellIsBufferedToo() {
    UUID a = route("a");
    PeriodicSolver.Solution solution =
        PeriodicSolver.solve(
            buffered(
                List.of(flow("A", 100, a)),
                Map.of(a, shape(a, blockingCell("e1", 0, 40))),
                List.of(new PeriodicSolver.Fixed(blockingCell("e1", 0, 40), 0)),
                10));
    assertEquals(50, solution.phases().get("A"), solution::describe);
  }

  /**
   * 出入库走行的闭塞格同样加缓冲。A 每班从车库出车，出库走行在闭塞格 x 上占 25 秒；B 的运营班次也占 x 25 秒，环 60 秒。不加缓冲两段排得开； 缓冲 10
   * 秒只加在运营格上也刚好排得开（35 + 25 = 60）；走行格也加才排不开（70 > 60），出入库走行碰撞数大于 0。
   */
  @Test
  void depotLegCellsCarryTheBufferToo() {
    UUID a = route("a");
    UUID b = route("b");
    TimetableConflictChecker.Slot leg = blockingCell("x", 0, 25);
    PeriodicSolver.Shape fromDepot =
        new PeriodicSolver.Shape(
            a,
            "",
            List.of(cell("a", 0, 10)),
            new int[0],
            new int[0],
            10,
            Optional.empty(),
            Optional.empty(),
            0,
            true,
            true,
            false,
            List.of(),
            Optional.of(new PeriodicSolver.Leg(List.of(leg), 25, 0)),
            Optional.of(new PeriodicSolver.Leg(List.of(), 10, 0)),
            false,
            "X",
            "Y");
    Map<UUID, PeriodicSolver.Shape> shapes =
        Map.of(a, fromDepot, b, shape(b, blockingCell("x", 0, 25)));
    List<PeriodicSolver.Flow> flows = List.of(flow("A", 60, a), flow("B", 60, b));
    assertEquals(0, PeriodicSolver.solve(oneTripDuties(flows, shapes, 0)).depotConflicts());
    assertTrue(PeriodicSolver.solve(oneTripDuties(flows, shapes, 10)).depotConflicts() > 0);
  }

  /** 局部修复只换严格更好的：开着它的解不比关掉的差；同一输入解两次逐字相同。 */
  @Test
  void localRepairNeverMakesItWorseAndIsRepeatable() {
    UUID a = route("a");
    UUID b = route("b");
    UUID z = route("z");
    PeriodicSolver.Input blocked =
        new PeriodicSolver.Input(
            List.of(flow("A", 240, a), flow("B", 240, b), flow("Z", 240, z)),
            Map.of(
                a, shape(a, cell("e1", 0, 60)),
                b, shape(b, cell("e1", 0, 60)),
                z, shape(z, cell("e1", 0, 100))),
            FOOTPRINTS,
            0,
            600,
            0,
            Map.of("B", 100));
    UUID c = route("c");
    PeriodicSolver.Input overfull =
        input(
            List.of(flow("A", 100, a), flow("B", 100, b), flow("C", 100, c)),
            Map.of(
                a, shape(a, cell("e1", 0, 40)),
                b, shape(b, cell("e1", 0, 40)),
                c, shape(c, cell("e1", 0, 40))),
            0);
    for (PeriodicSolver.Input input : List.of(blocked, overfull)) {
      PeriodicSolver.Solution repaired = PeriodicSolver.solve(input, true);
      PeriodicSolver.Solution plain = PeriodicSolver.solve(input, false);
      assertTrue(repaired.score() <= plain.score(), repaired.describe() + " / " + plain.describe());
      assertEquals(repaired, PeriodicSolver.solve(input, true));
    }
    assertTrue(PeriodicSolver.solve(blocked, false).conflicts() > 0);
    assertEquals(0, PeriodicSolver.solve(blocked, true).conflicts());
  }

  /**
   * 解里的冲突只数不加缓冲也撞的；只差缓冲的另计，报告也分开说。两条流在同一闭塞格上各占 45 秒、缓冲 10 秒，环 100 秒放不下缓冲； B 偏好相位 50，落在 A 后面：真占用
   * [0,45) 与 [50,95) 不撞，只是互相压着对方的缓冲。
   */
  @Test
  void bufferOnlyOverlapsAreNotCountedAsConflicts() {
    UUID a = route("a");
    UUID b = route("b");
    PeriodicSolver.Solution solution =
        PeriodicSolver.solve(
            new PeriodicSolver.Input(
                List.of(flow("A", 100, a), flow("B", 100, b)),
                Map.of(
                    a, shape(a, blockingCell("e1", 0, 45)),
                    b, shape(b, blockingCell("e1", 0, 45))),
                FOOTPRINTS,
                0,
                600,
                0,
                Map.of("B", 50),
                Integer.MAX_VALUE,
                List.of(),
                0,
                java.util.Set.of(),
                600,
                10));
    assertEquals(50, Math.floorMod(solution.phases().get("B") - solution.phases().get("A"), 100));
    assertEquals(0, solution.conflicts(), solution::describe);
    assertTrue(solution.bufferOverlaps() > 0, solution::describe);
    assertTrue(solution.describe().contains("超周期内排开"), solution::describe);
    assertTrue(solution.describe().contains("只差闭塞缓冲"), solution::describe);
  }

  /** 格后余量：占用格加最小间隔，闭塞格只加缓冲。 */
  @Test
  void marginsAddTheBufferToBlockingCellsOnly() {
    assertEquals(25, PeriodicSolver.marginOf("edge:a~b", 25, 5));
    assertEquals(
        5, PeriodicSolver.marginOf("edge:a~b" + TimetableConflictChecker.BLOCKING_SUFFIX, 25, 5));
    assertEquals(
        0, PeriodicSolver.marginOf("edge:a~b" + TimetableConflictChecker.BLOCKING_SUFFIX, 25, 0));
  }

  /** 间隔组合的最小公倍数超过上限时不解、给出原因，而不是铺一张几十小时的环。 */
  @Test
  void hyperperiodBeyondTheCapIsRefused() {
    UUID a = route("a");
    UUID b = route("b");
    PeriodicSolver.HyperperiodTooLong refused =
        org.junit.jupiter.api.Assertions.assertThrows(
            PeriodicSolver.HyperperiodTooLong.class,
            () ->
                PeriodicSolver.solve(
                    input(
                        List.of(flow("A", 317, a), flow("B", 476, b)),
                        Map.of(a, shape(a, cell("e1", 0, 40)), b, shape(b, cell("e2", 0, 40))),
                        0)));
    assertTrue(refused.getMessage().contains("最小公倍数"), refused.getMessage());
  }

  /**
   * 两端都有车库的往返：相位挑得让两端都在闲置上限内接上车，不把车拆成回库再出库。
   *
   * <p>X→Y、Y→X 各 100 秒一班，跑 40 秒、不折返。两端等车之和恒为 20 秒（模 100）；闲置上限 30 秒时，B 的相位落在 [40, 60] 两端都接得上。
   * 多停、碰撞都一样时，不记这项代价的求解器按偏离取相位 0，两端各等 60 秒、每班都回库再出库。
   */
  @Test
  void phasesKeepBothDepotEndsWithinTheIdleLimit() {
    UUID a = route("a");
    UUID b = route("b");
    PeriodicSolver.Solution solution =
        PeriodicSolver.solve(
            new PeriodicSolver.Input(
                List.of(flow("A", 100, a), flow("B", 100, b)),
                Map.of(
                    a, depotEnds(a, "X", "Y", cell("e1", 0, 40)),
                    b, depotEnds(b, "Y", "X", cell("e2", 0, 40))),
                FOOTPRINTS,
                0,
                30,
                0,
                Map.of()));
    assertEquals(0, solution.conflicts());
    int phase = Math.floorMod(solution.phases().get("B") - solution.phases().get("A"), 100);
    assertTrue(phase >= 40 && phase <= 60, "两端都要在 30 秒内接上车: " + phase);
  }

  /** 同一往返，到站后的第一班放宽到 100 秒：哪个相位两端都接得上，不再为躲拆车挪相位，按偏离取 0。 */
  @Test
  void theFirstSlotAfterArrivalMayWaitBeyondTheIdleLimit() {
    UUID a = route("a");
    UUID b = route("b");
    PeriodicSolver.Solution solution =
        PeriodicSolver.solve(
            new PeriodicSolver.Input(
                List.of(flow("A", 100, a), flow("B", 100, b)),
                Map.of(
                    a, depotEnds(a, "X", "Y", cell("e1", 0, 40)),
                    b, depotEnds(b, "Y", "X", cell("e2", 0, 40))),
                FOOTPRINTS,
                0,
                30,
                0,
                Map.of(),
                Integer.MAX_VALUE,
                List.of(),
                0,
                java.util.Set.of(),
                100));
    assertEquals(0, solution.conflicts());
    assertEquals(0, Math.floorMod(solution.phases().get("B") - solution.phases().get("A"), 100));
  }

  /**
   * 错过第一班的车只按闲置上限等：Y 上 A、C 两车 40、50 秒就绪，60 秒那班 B 接走 A，C 看着它开走，只能等 110 秒那班。
   *
   * <p>C 等 60 秒，过了 30 秒的闲置上限、没过 100 秒的第一班上限；Y 没有回库线路，C 接不上车，每个周期记一班。相位全部固定，不让求解器挪开。
   */
  @Test
  void aVehicleThatWatchedASlotLeaveWaitsOnlyTheIdleLimit() {
    UUID a = route("a");
    UUID c = route("c");
    UUID b = route("b");
    PeriodicSolver.Solution solution =
        PeriodicSolver.solve(
            new PeriodicSolver.Input(
                List.of(flow("A", 100, a), flow("C", 100, c), flow("B", 50, b)),
                Map.of(
                    a, noReturnAtTerminal(a, "X", "Y", cell("e1", 0, 40)),
                    c, noReturnAtTerminal(c, "Z", "Y", cell("e2", 0, 40)),
                    b, depotEnds(b, "Y", "X", cell("e3", 0, 40))),
                FOOTPRINTS,
                0,
                30,
                0,
                Map.of("A", 0, "C", 10, "B", 60),
                Integer.MAX_VALUE,
                List.of(),
                0,
                java.util.Set.of("A", "C", "B"),
                100));
    assertEquals(1, solution.stranded(), solution::describe);
  }

  /** 起点有出库走行、终点没有回库线路：等不到下一班的车卡在终点。 */
  private static PeriodicSolver.Shape noReturnAtTerminal(
      UUID route, String origin, String terminal, TimetableConflictChecker.Slot cell) {
    return new PeriodicSolver.Shape(
        route,
        "",
        List.of(cell),
        new int[0],
        new int[0],
        cell.to(),
        Optional.empty(),
        Optional.empty(),
        0,
        false,
        true,
        false,
        List.of(),
        Optional.of(new PeriodicSolver.Leg(List.of(), 10, 0)),
        Optional.empty(),
        false,
        origin,
        terminal);
  }

  /** 起终点都不是站台、两端都有出入库走行：配对按节点，不占站台。 */
  private static PeriodicSolver.Shape depotEnds(
      UUID route, String origin, String terminal, TimetableConflictChecker.Slot cell) {
    return new PeriodicSolver.Shape(
        route,
        "",
        List.of(cell),
        new int[0],
        new int[0],
        cell.to(),
        Optional.empty(),
        Optional.empty(),
        0,
        true,
        true,
        false,
        List.of(),
        Optional.of(new PeriodicSolver.Leg(List.of(), 10, 0)),
        Optional.of(new PeriodicSolver.Leg(List.of(), 10, 0)),
        false,
        origin,
        terminal);
  }

  private static PeriodicSolver.Input input(
      List<PeriodicSolver.Flow> flows, Map<UUID, PeriodicSolver.Shape> shapes, int holdLimit) {
    return new PeriodicSolver.Input(flows, shapes, FOOTPRINTS, 0, 600, holdLimit, Map.of());
  }

  /** 邻表在 0 秒跑一趟 {@code neighbor}；计划窗口为零，不做整体旋转。 */
  private static PeriodicSolver.Input withNeighbor(
      List<PeriodicSolver.Flow> flows,
      Map<UUID, PeriodicSolver.Shape> shapes,
      TimetableConflictChecker.Slot neighbor) {
    return new PeriodicSolver.Input(
        flows,
        shapes,
        FOOTPRINTS,
        0,
        600,
        0,
        Map.of(),
        1,
        List.of(new PeriodicSolver.Fixed(neighbor, 0)),
        0,
        java.util.Set.of());
  }

  /** 带闭塞格缓冲与邻表的输入；计划窗口为零，不做整体旋转。 */
  private static PeriodicSolver.Input buffered(
      List<PeriodicSolver.Flow> flows,
      Map<UUID, PeriodicSolver.Shape> shapes,
      List<PeriodicSolver.Fixed> fixed,
      int buffer) {
    return new PeriodicSolver.Input(
        flows,
        shapes,
        FOOTPRINTS,
        0,
        600,
        0,
        Map.of(),
        Integer.MAX_VALUE,
        fixed,
        0,
        java.util.Set.of(),
        600,
        buffer);
  }

  /** 每条交路只跑一班（每班出库、回库）、带闭塞格缓冲的输入；计划窗口为零，不做整体旋转。 */
  private static PeriodicSolver.Input oneTripDuties(
      List<PeriodicSolver.Flow> flows, Map<UUID, PeriodicSolver.Shape> shapes, int buffer) {
    return new PeriodicSolver.Input(
        flows,
        shapes,
        FOOTPRINTS,
        0,
        600,
        0,
        Map.of(),
        1,
        List.of(),
        0,
        java.util.Set.of(),
        600,
        buffer);
  }

  private static TimetableConflictChecker.Slot blockingCell(String key, int from, int to) {
    return cell(key + TimetableConflictChecker.BLOCKING_SUFFIX, from, to);
  }

  private static PeriodicSolver.Flow flow(String key, int interval, UUID route) {
    return new PeriodicSolver.Flow(key, key, interval, List.of(route), false);
  }

  private static PeriodicSolver.Shape shape(UUID route, TimetableConflictChecker.Slot... cells) {
    int arrival = 0;
    for (TimetableConflictChecker.Slot cell : cells) {
      arrival = Math.max(arrival, cell.to());
    }
    return new PeriodicSolver.Shape(
        route,
        "",
        List.of(cells),
        new int[0],
        new int[0],
        arrival,
        Optional.empty(),
        Optional.empty(),
        0,
        true,
        true,
        false,
        List.of());
  }

  private static TimetableConflictChecker.Slot cell(String key, int from, int to) {
    return new TimetableConflictChecker.Slot(
        key, TimetableConflictChecker.Kind.TRACK, 1, from, to, 0);
  }

  private static TimetableConflictChecker.Slot single(int from, int to, int direction) {
    return new TimetableConflictChecker.Slot(
        "s1", TimetableConflictChecker.Kind.SINGLE_LINE, 1, from, to, direction);
  }

  private static UUID route(String name) {
    return UUID.nameUUIDFromBytes(name.getBytes(java.nio.charset.StandardCharsets.UTF_8));
  }
}
