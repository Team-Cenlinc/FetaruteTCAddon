package org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.junit.jupiter.api.Test;

/**
 * 软余量（周期层闭塞缓冲）的整表把关与降档：加缓冲的那份表与不加的那份逐项比——高峰车数、各组间隔、让不掉的残余、让车总秒数、运营车现场等的秒数
 * 不能更差，班距最多变两倍软余量；首末班边缘的取消至多多 1 班、交路至多多 1 条，其他取消一班都不能多。按 b、⌈b/2⌉ 降档，都超出就用不加的。 出入库走行在库外多等不算。
 *
 * <p>夹具：运营 05:00 开始，route R 保留下来的班次默认在 05:10、05:16、05:22。
 */
class TimetableSoftMarginGuardTest {

  private static final int MARGIN = 5;
  private static final UUID ROUTE = id("R");
  private static final int START = 5 * 3600;
  private static final int FIRST = START + 600;

  @Test
  void aSoftTableNoWorseOnEveryCountIsKept() {
    Outcome plain = new Outcome();
    Outcome soft = new Outcome();
    soft.absorbable = 40;
    assertTrue(TimetableBuilder.softMarginWorse(soft.result(), plain.result(), MARGIN).isEmpty());
  }

  @Test
  void anyWorseCountRejectsTheSoftTable() {
    Outcome plain = new Outcome();

    Outcome dropped = new Outcome();
    dropped.dropped = 1;
    assertEquals(
        Optional.of("多取消 1 班"),
        TimetableBuilder.softMarginWorse(dropped.result(), plain.result(), MARGIN));

    Outcome duties = new Outcome();
    duties.duties = plain.duties + 2;
    assertTrue(
        TimetableBuilder.softMarginWorse(duties.result(), plain.result(), MARGIN).isPresent());

    Outcome peak = new Outcome();
    peak.peak = plain.peak + 1;
    assertTrue(TimetableBuilder.softMarginWorse(peak.result(), plain.result(), MARGIN).isPresent());

    Outcome yields = new Outcome();
    yields.yieldSeconds = plain.yieldSeconds + 1;
    assertTrue(
        TimetableBuilder.softMarginWorse(yields.result(), plain.result(), MARGIN).isPresent());

    Outcome interval = new Outcome();
    interval.effective = plain.effective + 30;
    assertTrue(
        TimetableBuilder.softMarginWorse(interval.result(), plain.result(), MARGIN).isPresent());
  }

  /** 让不掉的冲突多一处就不用。 */
  @Test
  void oneMoreUnabsorbableConflictRejects() {
    Outcome plain = new Outcome();
    Outcome soft = new Outcome();
    soft.unabsorbable = 1;
    assertEquals(
        Optional.of("多 1 处让不掉的冲突"),
        TimetableBuilder.softMarginWorse(soft.result(), plain.result(), MARGIN));
  }

  @Test
  void aSoftBuildThatFailsIsRejectedEvenIfThePlainOneFailsToo() {
    TimetableBuildResult failed = TimetableBuildResult.failure("排不开", List.of());
    assertTrue(
        TimetableBuilder.softMarginWorse(failed, new Outcome().result(), MARGIN).isPresent());
    assertTrue(TimetableBuilder.softMarginWorse(failed, failed, MARGIN).isPresent());
    assertTrue(TimetableBuilder.softMarginWorse(new Outcome().result(), failed, MARGIN).isEmpty());
  }

  /** 班距最多变两倍软余量（一个班距两头各可能挪软余量那么多）；再多说明挪动传开了，不用。 */
  @Test
  void headwaysMayMoveByTwiceTheMarginButNoMore() {
    Outcome plain = new Outcome();
    plain.departures = offsets(0, 360, 720, 1080);

    Outcome nudged = new Outcome();
    nudged.departures = offsets(0, 360, 730, 1080);
    assertTrue(TimetableBuilder.softMarginWorse(nudged.result(), plain.result(), MARGIN).isEmpty());

    Outcome spread = new Outcome();
    spread.departures = offsets(0, 360, 736, 1080);
    assertTrue(
        TimetableBuilder.softMarginWorse(spread.result(), plain.result(), MARGIN).isPresent());
  }

  /** 只缩短了最短班距、最长的没变，同样不用。 */
  @Test
  void onlyTheShortestGapShrinkingAlsoRejects() {
    Outcome plain = new Outcome();
    plain.departures = offsets(0, 360, 720, 1080, 1500);
    Outcome soft = new Outcome();
    soft.departures = offsets(0, 360, 709, 1080, 1500);
    assertEquals(
        Optional.of("R 班距 349–420s（不留时 360–420s）"),
        TimetableBuilder.softMarginWorse(soft.result(), plain.result(), MARGIN));
  }

  /** 班距按相对运营开始的偏移算：过了零点的班次排在当天最后，跨零点的那个班距照常是 360 秒，不会算出一个近一天的班距。 */
  @Test
  void headwaysAcrossMidnightAreMeasuredFromServiceStart() {
    Outcome outcome = new Outcome();
    outcome.departures = List.of(23 * 3600 + 3000, 23 * 3600 + 3360, 120, 480);
    Map<UUID, int[]> gaps = TimetableBuilder.gapRanges(outcome.result().timetable().orElseThrow());
    assertEquals(360, gaps.get(ROUTE)[0]);
    assertEquals(360, gaps.get(ROUTE)[1]);
  }

  /** 运营车在可吸收残余里现场多等就不用；出入库走行在库外等主线是运营外的等待，多等也照用。 */
  @Test
  void onlyRevenueWaitingInResidualsCounts() {
    Outcome plain = new Outcome();
    plain.revenueWait = 30;

    Outcome depotWaitsLonger = new Outcome();
    depotWaitsLonger.revenueWait = 30;
    depotWaitsLonger.absorbable = 200;
    assertTrue(
        TimetableBuilder.softMarginWorse(depotWaitsLonger.result(), plain.result(), MARGIN)
            .isEmpty());

    Outcome revenueWaitsLonger = new Outcome();
    revenueWaitsLonger.revenueWait = 31;
    assertEquals(
        Optional.of("运营车现场多等 1 秒"),
        TimetableBuilder.softMarginWorse(revenueWaitsLonger.result(), plain.result(), MARGIN));
  }

  /** 同一对车相遇报出的几条残余只算最长的一条；出入库走行要等的不算。 */
  @Test
  void revenueWaitTakesTheLongestPerPairAndSkipsDepotLegs() {
    Outcome outcome = new Outcome();
    outcome.revenueWait = 30;
    outcome.absorbable = 3;
    assertEquals(30, TimetableBuilder.revenueWaitSeconds(outcome.result()));
  }

  /** 档位：b、⌈b/2⌉；一半与 b 相同（b = 1）时只试 b，不配软余量时不试。 */
  @Test
  void stepsHalveOnceRoundingUp() {
    assertEquals(List.of(5, 3), TimetableBuilder.softMarginSteps(5));
    assertEquals(List.of(4, 2), TimetableBuilder.softMarginSteps(4));
    assertEquals(List.of(2, 1), TimetableBuilder.softMarginSteps(2));
    assertEquals(List.of(1), TimetableBuilder.softMarginSteps(1));
    assertEquals(List.of(), TimetableBuilder.softMarginSteps(0));
  }

  /** b 档不差就用 b 档，一半那档不编。 */
  @Test
  void theFullStepIsTakenWhenNoWorse() {
    List<Integer> built = new ArrayList<>();
    TimetableBuildResult plain = new Outcome().result();
    TimetableBuilder.SoftMarginChoice choice =
        TimetableBuilder.chooseSoftMargin(
            List.of(5, 3),
            plain,
            step -> {
              built.add(step);
              return new Outcome().result();
            });
    assertEquals(5, choice.step());
    assertTrue(choice.rejected().isEmpty());
    assertFalse(choice.baselineFailed());
    assertEquals(List.of(5), built);
  }

  /** b 档更差就降一档，报告写明 b 档为什么退回。 */
  @Test
  void aWorseFullStepFallsBackToHalf() {
    TimetableBuildResult plain = new Outcome().result();
    TimetableBuilder.SoftMarginChoice choice =
        TimetableBuilder.chooseSoftMargin(
            List.of(5, 3),
            plain,
            step -> {
              Outcome outcome = new Outcome();
              outcome.peak = step == 5 ? outcome.peak + 1 : outcome.peak;
              return outcome.result();
            });
    assertEquals(3, choice.step());
    assertEquals(List.of("5s（高峰多用 1 列车）"), choice.rejected());
  }

  /** 各档都更差就不加缓冲，每档的原因都留着。 */
  @Test
  void everyStepWorseMeansNoBuffer() {
    TimetableBuildResult plain = new Outcome().result();
    TimetableBuilder.SoftMarginChoice choice =
        TimetableBuilder.chooseSoftMargin(
            List.of(5, 3),
            plain,
            step -> {
              Outcome outcome = new Outcome();
              outcome.dropped = 1;
              return outcome.result();
            });
    assertEquals(0, choice.step());
    assertEquals(List.of("5s（多取消 1 班）", "3s（多取消 1 班）"), choice.rejected());
  }

  /** 0 档排不出表时没有基准：b 档排得出就用，不算放宽，也不再编一半那档。 */
  @Test
  void aFailedBaselineTakesTheFullStepWithoutAllowance() {
    TimetableBuildResult failed = TimetableBuildResult.failure("排不开", List.of());
    List<Integer> built = new ArrayList<>();
    TimetableBuilder.SoftMarginChoice choice =
        TimetableBuilder.chooseSoftMargin(
            List.of(5, 3),
            failed,
            step -> {
              built.add(step);
              Outcome outcome = new Outcome();
              outcome.duties = 99;
              return outcome.result();
            });
    assertEquals(5, choice.step());
    assertTrue(choice.baselineFailed());
    assertTrue(choice.allowance().isEmpty());
    assertEquals(List.of(5), built);
  }

  /** 0 档与 b 档都排不出：到此为止，不再编一半那档。 */
  @Test
  void bothFailingStopsAfterTheFullStep() {
    TimetableBuildResult failed = TimetableBuildResult.failure("排不开", List.of());
    List<Integer> built = new ArrayList<>();
    TimetableBuilder.SoftMarginChoice choice =
        TimetableBuilder.chooseSoftMargin(
            List.of(5, 3),
            failed,
            step -> {
              built.add(step);
              return failed;
            });
    assertEquals(0, choice.step());
    assertTrue(choice.baselineFailed());
    assertEquals(List.of("5s（排不出表）"), choice.rejected());
    assertEquals(List.of(5), built);
  }

  /** 0 档放宽了间隔时取它实际采用的各组间隔；没放宽或没排出表为空。 */
  @Test
  void relaxedIntervalsComeFromTheBaselineOnlyWhenWidened() {
    Outcome plain = new Outcome();
    assertTrue(TimetableBuilder.relaxedIntervalsOf(plain.result()).isEmpty());
    Outcome widened = new Outcome();
    widened.effective = 390;
    assertEquals(Map.of("G", 390), TimetableBuilder.relaxedIntervalsOf(widened.result()));
    assertTrue(
        TimetableBuilder.relaxedIntervalsOf(TimetableBuildResult.failure("排不开", List.of()))
            .isEmpty());
  }

  /** 取消、交路、车数三项在一处比：任一项多了就算差，都不多为空。 */
  @Test
  void fleetComparesDroppedDutiesAndPeakTogether() {
    Outcome plain = new Outcome();
    assertTrue(TimetableBuilder.fleetWorse(new Outcome().result(), plain.result()).isEmpty());
    Outcome duties = new Outcome();
    duties.duties = plain.duties + 2;
    assertEquals(
        Optional.of("多 2 条交路"), TimetableBuilder.fleetWorse(duties.result(), plain.result()));
  }

  /** 首末班边缘（当天第一班之前起点出不了车）的取消可以多 1 班，多 2 班不行；报告按交路列出多取消的。 */
  @Test
  void oneExtraEdgeCancellationIsAllowedAndReported() {
    Outcome plain = new Outcome();
    plain.createDropped = List.of("05:01:35");

    Outcome oneMore = new Outcome();
    oneMore.createDropped = List.of("05:01:35", "05:07:35");
    assertTrue(
        TimetableBuilder.softMarginWorse(oneMore.result(), plain.result(), MARGIN).isEmpty());
    assertEquals(
        Optional.of("首末班多取消 1 班——R 起点出不了车 2 班（不加缓冲时 1 班）：05:01:35、05:07:35"),
        TimetableBuilder.fleetAllowance(oneMore.result(), plain.result()));

    Outcome twoMore = new Outcome();
    twoMore.createDropped = List.of("05:01:35", "05:07:35", "05:08:35");
    assertEquals(
        Optional.of("首末班多取消 2 班"),
        TimetableBuilder.softMarginWorse(twoMore.result(), plain.result(), MARGIN));
  }

  /** 末班之后终点回不了库的同样算首末班边缘，可以多 1 班。 */
  @Test
  void anEdgeReturnCancellationIsAllowedToo() {
    Outcome plain = new Outcome();
    Outcome soft = new Outcome();
    soft.returnDropped = List.of("23:00:00");
    assertTrue(TimetableBuilder.softMarginWorse(soft.result(), plain.result(), MARGIN).isEmpty());
    assertEquals(
        Optional.of("首末班多取消 1 班——R 终点回不了库 1 班（不加缓冲时 0 班）：23:00:00"),
        TimetableBuilder.fleetAllowance(soft.result(), plain.result()));
  }

  /** 白天的起点出不了车、终点回不了库（之前或之后还有保留下来的同 route 班次）不是首末班边缘，按其他取消算，一班都不能多。 */
  @Test
  void daytimeAccessCancellationsCountAsOthers() {
    Outcome plain = new Outcome();

    Outcome noCreate = new Outcome();
    noCreate.createDropped = List.of("12:00:00");
    assertEquals(
        Optional.of("多取消 1 班"),
        TimetableBuilder.softMarginWorse(noCreate.result(), plain.result(), MARGIN));

    Outcome noReturn = new Outcome();
    noReturn.returnDropped = List.of("05:12:00");
    assertEquals(
        Optional.of("多取消 1 班"),
        TimetableBuilder.softMarginWorse(noReturn.result(), plain.result(), MARGIN));
  }

  /** 取消原因互换：首末班的取消少了一班、别的取消多了一班，也不用——其他取消一班都不能多。 */
  @Test
  void swappingAnEdgeCancellationForAnotherRejects() {
    Outcome plain = new Outcome();
    plain.createDropped = List.of("05:01:35");
    Outcome soft = new Outcome();
    soft.dropped = 1;
    assertEquals(
        Optional.of("多取消 1 班"),
        TimetableBuilder.softMarginWorse(soft.result(), plain.result(), MARGIN));
  }

  /** 交路可以多 1 条（高峰车数不多），多 2 条不行；高峰多用车照样不行。 */
  @Test
  void oneExtraDutyIsAllowedOnlyWithoutMoreVehicles() {
    Outcome plain = new Outcome();
    Outcome oneMore = new Outcome();
    oneMore.duties = plain.duties + 1;
    assertTrue(
        TimetableBuilder.softMarginWorse(oneMore.result(), plain.result(), MARGIN).isEmpty());
    assertEquals(
        Optional.of("多 1 条交路（高峰车数不多）"),
        TimetableBuilder.fleetAllowance(oneMore.result(), plain.result()));

    Outcome withVehicle = new Outcome();
    withVehicle.duties = plain.duties + 1;
    withVehicle.peak = plain.peak + 1;
    assertEquals(
        Optional.of("高峰多用 1 列车"),
        TimetableBuilder.softMarginWorse(withVehicle.result(), plain.result(), MARGIN));
  }

  /** 采用的档靠放宽才通过时，取舍结果带上放宽了什么；没放宽时为空。 */
  @Test
  void theChoiceCarriesTheAllowanceItUsed() {
    Outcome plain = new Outcome();
    TimetableBuilder.SoftMarginChoice relaxed =
        TimetableBuilder.chooseSoftMargin(
            List.of(5, 3),
            plain.result(),
            step -> {
              Outcome outcome = new Outcome();
              outcome.duties = plain.duties + 1;
              outcome.peak = plain.peak - 1;
              outcome.returnDropped = List.of("22:40:00");
              return outcome.result();
            });
    assertEquals(5, relaxed.step());
    assertEquals(
        Optional.of("首末班多取消 1 班——R 终点回不了库 1 班（不加缓冲时 0 班）：22:40:00；多 1 条交路（高峰车数不多）"),
        relaxed.allowance());

    TimetableBuilder.SoftMarginChoice strict =
        TimetableBuilder.chooseSoftMargin(List.of(5, 3), plain.result(), step -> plain.result());
    assertTrue(strict.allowance().isEmpty());
  }

  /** 原有条件相同，仍须跳过把折返晚点转嫁给快车的档位。 */
  @Test
  void downgradeWhenRecoveryOrDisturbanceGetsWorse() {
    var base = new TimetableResilience(2, 2, 1, 1, 10, 1, 5);
    assertTrue(new TimetableResilience(2, 1, 1, 1, 10, 1, 5).worseThan(base).isPresent());
    assertTrue(new TimetableResilience(2, 2, 0, 1, 10, 1, 5).worseThan(base).isPresent());
    assertTrue(new TimetableResilience(2, 2, 1, 1, 11, 1, 5).worseThan(base).isPresent());
    var plain = new Outcome().result();
    var chosen =
        TimetableBuilder.chooseSoftMargin(
            List.of(5, 3),
            plain,
            step -> plain,
            step -> new TimetableResilience(2, 2, 1, 0, 0, 1, step + 1).worseThan(base));
    assertEquals(3, chosen.step());
  }

  /** 一分钟后失车与前车晚到一分钟是独立试验。折返余量在扣掉必需停站后计算。 */
  @Test
  void measureUsesActualTurnAndVerifiedDepotLead() {
    var table = TimetableDutyReplacementTest.passengerFirst(RouteOperationType.OPERATION);
    var delayed = new RapidCatchUp.Measure(0, 0, List.of(), 0);
    var turns = TurnaroundTable.ofSeconds(Map.of(), 21);
    var actual =
        TimetableResilience.measure(
            table, turns, java.util.Set.of(TimetableServiceTest.CREATE_ROUTE), id -> "", delayed);
    assertEquals(new TimetableResilience(2, 2, 1, 1, 21, 0, 0), actual);
    assertEquals(
        0,
        TimetableResilience.measure(table, turns, java.util.Set.of(), id -> "", delayed)
            .reachable());
    assertTrue(PeriodicSolver.turnPenalty(5, 15, false) > PeriodicSolver.turnPenalty(5, 15, true));
    assertEquals(0, PeriodicSolver.turnPenalty(60, 15, false));
  }

  private static List<Integer> offsets(int... seconds) {
    List<Integer> out = new ArrayList<>();
    for (int value : seconds) {
      out.add(FIRST + value);
    }
    return out;
  }

  /** 一份结果里参与比较的几项。 */
  private static final class Outcome {
    int dropped;
    int duties = 10;
    int peak = 8;
    int yieldSeconds = 100;
    int effective = 360;
    int absorbable;
    int unabsorbable;

    /** 起点出不了车而取消的班次，按发车时刻。 */
    List<String> createDropped = List.of();

    /** 终点回不了库而取消的班次，按发车时刻。 */
    List<String> returnDropped = List.of();

    /** 运营车 B-1 跟在 A-1 后要现场等的秒数；同一对车在占用格与闭塞格各报一条（闭塞格那条短 10 秒）。 */
    int revenueWait;

    /** 保留下来的 R 班次，当日秒数。 */
    List<Integer> departures = offsets(0, 360, 720);

    TimetableBuildResult result() {
      List<TimetableBuildResult.DroppedTrip> droppedTrips = new ArrayList<>();
      for (int i = 0; i < dropped; i++) {
        droppedTrips.add(
            new TimetableBuildResult.DroppedTrip(
                "R", "05:00", VehicleDutyPlanner.UnassignedReason.CONFLICT_CANCELLED));
      }
      for (String departure : createDropped) {
        droppedTrips.add(
            new TimetableBuildResult.DroppedTrip(
                "R", departure, VehicleDutyPlanner.UnassignedReason.NO_CREATE_ACCESS));
      }
      for (String departure : returnDropped) {
        droppedTrips.add(
            new TimetableBuildResult.DroppedTrip(
                "R", departure, VehicleDutyPlanner.UnassignedReason.NO_RETURN_ACCESS));
      }
      return new TimetableBuildResult(
          Optional.of(table()),
          List.of(),
          List.of(),
          droppedTrips,
          duties,
          duties,
          peak,
          1,
          0,
          true,
          0,
          360,
          effective,
          List.of(),
          List.of(),
          List.of(),
          List.of(),
          List.of(
              new TripYield(
                  TimetableConflictChecker.Kind.TRACK,
                  "edge:a~b#blocking",
                  "A-1",
                  Optional.empty(),
                  "B-1",
                  yieldSeconds,
                  0)),
          List.of(new TimetableBuildResult.GroupInterval("G", 360, effective)),
          List.of(),
          List.of(),
          List.of(),
          absorbableResiduals(),
          unabsorbableResiduals(),
          List.of(),
          List.of(),
          List.of(),
          TimetableBuildResult.CatchUp.NONE,
          CapacityReport.Report.NONE);
    }

    private Timetable table() {
      List<TimetableTrip> trips = new ArrayList<>();
      for (int i = 0; i < departures.size(); i++) {
        trips.add(
            new TimetableTrip(
                id("R-" + i),
                id("table"),
                ROUTE,
                i,
                "R-" + i,
                departures.get(i),
                Optional.empty()));
      }
      return new Timetable(
          id("table"),
          id("company"),
          id("operator"),
          id("line"),
          "TT",
          "夹具",
          TimetableStatus.DRAFT,
          ZoneId.of("UTC"),
          START,
          START + 20 * 3600,
          List.of(
              new TimetableRoutePlan(
                  ROUTE,
                  "R",
                  RouteOperationType.OPERATION,
                  1,
                  List.of(),
                  "A",
                  "B",
                  Optional.empty(),
                  Optional.empty(),
                  false)),
          trips,
          List.of(),
          Optional.empty(),
          Instant.EPOCH,
          Instant.EPOCH);
    }

    private List<ConflictAbsorption.Residual> absorbableResiduals() {
      List<ConflictAbsorption.Residual> out = new ArrayList<>();
      if (revenueWait > 0) {
        out.add(revenueResidual("edge:a~b", revenueWait, ConflictAbsorption.Verdict.ABSORBABLE));
        out.add(
            revenueResidual(
                "edge:a~b#blocking",
                Math.max(0, revenueWait - 10),
                ConflictAbsorption.Verdict.ABSORBABLE));
      }
      for (int i = 0; i < absorbable; i++) {
        out.add(
            new ConflictAbsorption.Residual(
                new TimetableConflictChecker.Conflict(
                    TimetableConflictChecker.Kind.TRACK,
                    "edge:a~b",
                    "D1-CREATE",
                    "B-" + i,
                    0,
                    10,
                    5,
                    15,
                    Optional.empty(),
                    Optional.empty()),
                "D1-CREATE",
                5,
                Optional.empty(),
                0,
                ConflictAbsorption.Verdict.ABSORBABLE));
      }
      return out;
    }

    private List<ConflictAbsorption.Residual> unabsorbableResiduals() {
      List<ConflictAbsorption.Residual> out = new ArrayList<>();
      for (int i = 0; i < unabsorbable; i++) {
        out.add(revenueResidual("edge:c~d", 60, ConflictAbsorption.Verdict.NO_WAITING_CAPACITY));
      }
      return out;
    }

    private static ConflictAbsorption.Residual revenueResidual(
        String resource, int wait, ConflictAbsorption.Verdict verdict) {
      return new ConflictAbsorption.Residual(
          new TimetableConflictChecker.Conflict(
              TimetableConflictChecker.Kind.TRACK,
              resource,
              "A-1",
              "B-1",
              0,
              10,
              5,
              15,
              Optional.empty(),
              Optional.empty()),
          "B-1",
          wait,
          Optional.empty(),
          0,
          verdict);
    }
  }

  private static UUID id(String code) {
    return UUID.nameUUIDFromBytes(code.getBytes(StandardCharsets.UTF_8));
  }
}
