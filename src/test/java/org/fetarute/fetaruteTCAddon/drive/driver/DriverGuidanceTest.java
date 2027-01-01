package org.fetarute.fetaruteTCAddon.drive.driver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverSignalPreview;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SectionIndication;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SignalLookahead;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DriverGuidanceTest {

  private static final DriverGuidanceConfig CONFIG = DriverGuidanceConfig.defaults();

  private static DriverGuidance.Input input(
      double speed,
      double permitted,
      double stopSignal,
      double station,
      List<SignalLookahead.EdgeSpeedConstraint> edges,
      double travelled,
      boolean wasAdvising) {
    return new DriverGuidance.Input(
        speed,
        speed <= 0.0,
        Double.POSITIVE_INFINITY,
        permitted,
        stopSignal,
        station,
        edges,
        travelled,
        1.0,
        0.5,
        1.0,
        wasAdvising);
  }

  /** 每 5 tick 看一次 HUD。匀速接近时司机至少有五秒，准备提示不得自行收紧建议速度。 */
  @Test
  void preparationPrecedesBrakeAdviceByHumanReactionTime() {
    for (double speed : List.of(10.0, 18.0, 22.0)) {
      double warning = Double.NaN;
      double brake = Double.NaN;
      for (int frame = 0; frame < 250; frame++) {
        double time = frame * 0.25;
        double distance = 550 - speed * time;
        var in = input(speed, speed, distance, Double.NaN, List.of(), 0, false);
        var advice = DriverGuidance.evaluate(in, CONFIG, Optional.empty(), 5.25);
        if (advice.prepare() && Double.isNaN(warning)) {
          warning = time;
          assertFalse(advice.brake());
          assertEquals(
              DriverGuidance.evaluate(in, CONFIG).suggestedBps(), advice.suggestedBps(), 1e-9);
          assertFalse(DriverGuidance.evaluate(in, CONFIG).prepare());
        }
        if (advice.brake()) {
          brake = time;
          assertFalse(advice.prepare());
          break;
        }
      }
      assertTrue(brake - warning >= 5.0, "车速 " + speed + " 预告 " + warning + " 制动 " + brake);
    }
  }

  /** 牵引估算只扩大既有取样的距离，不能提前第二次巡检，也不能让停稳或已关闭的预告继续取样。 */
  @Test
  void projectingTractionKeepsTheSameSamplingIntervalAndRespectsTheSpeedCap() {
    var preview = new DriverSignalPreview(() -> 0, () -> 0);
    preview.update(7.4, 1.2, 0.3, 5, 40);
    long original = preview.scanBlocks();
    assertEquals(7.4, preview.reachableSpeedBps(7.4, 5));
    preview.configureDynamics(1.1, 12, 1);
    preview.observe(java.util.OptionalLong.empty(), 0);
    preview.update(7.4, 1.2, 0.3, 5, 40);
    assertEquals(12, preview.reachableSpeedBps(7.4, 5));
    assertTrue(preview.scanBlocks() > original);
    assertFalse(preview.needsSample(20));
    preview.update(7.4, 1.2, 0.3, 0, 40);
    assertEquals(0, preview.scanBlocks());
    preview.update(0, 1.2, 0.3, 5, 40);
    assertEquals(0, preview.scanBlocks());
    assertEquals(0, preview.reachableSpeedBps(0, 5));
  }

  /** OFL 至 MLU 出慢速区前已知黄灯。先惰行再满牵引，预告位置随前车移动而后移一条边。 */
  @Test
  void preparationCoversAccelerationOutOfSlowEdge() {
    var preview = new DriverSignalPreview(() -> 0, () -> 0);
    preview.configureDynamics(1.1, 80 / 3.6, 1);
    for (int phase = 0; phase < 5; phase++) {
      int prepare = -1;
      int brake = -1;
      for (int tick = phase; tick < 200; tick += 5) {
        double time = tick / 20.0;
        double accelerating = Math.max(0, time - 4);
        double speed = 7.4 + 1.1 * accelerating;
        double permitted = time < 4 ? 8 : 80 / 3.6;
        double distance = 46 - 7.4 * time - 0.55 * accelerating * accelerating;
        if (distance < 2) {
          distance += 41;
        }
        var in = input(speed, permitted, Double.NaN, Double.NaN, List.of(), 0, false);
        var yellow =
            Optional.of(
                new DriverSignalPreview.Indication(SignalAspect.CAUTION, 10, distance, false));
        var advice =
            DriverGuidance.evaluate(
                in, CONFIG, yellow, 5.25, Optional.empty(), preview.reachableSpeedBps(speed, 5.25));
        assertEquals(10, advice.target().endSpeedBps());
        assertTrue(advice.suggestedBps() <= permitted);
        if (advice.brake()) {
          brake = tick;
          break;
        }
        if (advice.prepare() && prepare < 0) {
          prepare = tick;
          assertTrue(time < 4);
        }
        if (prepare >= 0) {
          assertTrue(advice.prepare(), "目标后移一边也不能丢失仍需准备的提示");
        }
      }
      assertTrue(prepare >= 0 && brake - prepare >= 100, "prepare=" + prepare + ", brake=" + brake);
    }
  }

  /** SURC 独驾五组、双人七组。取首次收到放行提示时相邻的服务端车速和距变灯点的格数。 此处验证同一时刻的驾驶建议，不把已处于黄灯的时间计作放行后的预告。 */
  @ParameterizedTest
  @CsvSource({
    "34.095,20.63",
    "29.408,33",
    "34.238,38.05",
    "37.844,47.47",
    "26.732,53.8",
    "34.347,34.52",
    "33.678,16.06",
    "29.301,34.38",
    "25.189,61.3",
    "36.189,51",
    "33.671,41.6",
    "28.102,47.22"
  })
  void shortGreenDoesNotInviteAccelerationPastTheUpcomingLimit(double kmh, double distance) {
    var preview = new DriverSignalPreview(() -> 0, () -> 0);
    preview.configureDynamics(1.1, 80 / 3.6, 1);
    var recovery = new DriverGuidance.Recovery();
    var active =
        new DriverGuidance.Target(DriverGuidance.TargetKind.CAUTION_ACTIVE, Double.NaN, 10);
    double speed = kmh / 3.6;
    recovery.apply(
        new DriverGuidance.Advice(active, 10, DriverGuidance.Action.RUN, Optional.empty()),
        speed,
        0,
        preview);
    var green = input(speed, 80 / 3.6, Double.NaN, Double.NaN, List.of(), 0, false);
    var next =
        Optional.of(new DriverSignalPreview.Indication(SignalAspect.CAUTION, 10, distance, false));
    var evaluated =
        DriverGuidance.evaluate(
            green, CONFIG, next, 5.25, Optional.empty(), preview.reachableSpeedBps(speed, 5.25));
    var advice = recovery.apply(evaluated, speed, 5, preview);
    assertEquals(
        speed > 10 + CONFIG.brakeAdviceToleranceBps()
            ? DriverGuidance.Action.COAST
            : DriverGuidance.Action.HOLD,
        advice.action());
    assertEquals(10, advice.suggestedBps(), 1e-9);
    assertEquals(distance, advice.nextSignal().orElseThrow().distanceBlocks());
    assertTrue(advice.prepare());
    assertFalse(advice.brake());
    assertTrue(DriverGuidance.evaluate(green, CONFIG, next, 0).suggestedBps() > 10);
  }

  /** 跟驰界限向前跳动一帧时不追速。持续放宽后按牵引曲线提速，重新收紧时立即采用更低曲线。 */
  @Test
  void followingCoastsAndRecoversOnlyWhenThereIsRoom() {
    var preview = new DriverSignalPreview(() -> 0, () -> 0);
    preview.configureDynamics(1.1, 22, 1);
    var recovery = new DriverGuidance.Recovery();
    var in = input(10, 22, Double.NaN, Double.NaN, List.of(), 0, false);
    var near =
        new SectionIndication(2, 2, false, Optional.of(new SectionIndication.Limit(130, 14)));
    var far = new SectionIndication(2, 2, false, Optional.of(new SectionIndication.Limit(420, 21)));
    double projected = preview.reachableSpeedBps(10, 5.25);
    var coast =
        DriverGuidance.evaluate(in, CONFIG, Optional.empty(), 5.25, Optional.of(near), projected);
    assertEquals(DriverGuidance.Action.COAST, coast.action());
    assertEquals(10, coast.suggestedBps());
    assertEquals(0, coast.target().endSpeedBps());
    var open =
        DriverGuidance.evaluate(in, CONFIG, Optional.empty(), 5.25, Optional.of(far), projected);
    assertTrue(open.suggestedBps() > 10);
    recovery.apply(coast, 10, 0, preview);
    assertEquals(10, recovery.apply(open, 10, 5, preview).suggestedBps());
    recovery.apply(coast, 10, 10, preview);
    assertEquals(10, recovery.apply(open, 10, 30, preview).suggestedBps());
    var rising = recovery.apply(open, 10, 35, preview);
    assertEquals(preview.reachableSpeedBps(10, 0.25), rising.suggestedBps(), 1e-9);
    assertEquals(420, rising.target().distanceBlocks());
    var tight = new SectionIndication(2, 2, false, Optional.of(new SectionIndication.Limit(20, 6)));
    var brake =
        DriverGuidance.evaluate(in, CONFIG, Optional.empty(), 5.25, Optional.of(tight), projected);
    assertTrue(brake.brake());
    assertEquals(brake, recovery.apply(brake, 10, 40, preview));
    var locked =
        DriverGuidance.evaluate(
            in, CONFIG, Optional.empty(), 5.25, Optional.of(tight.freeze()), projected);
    assertEquals(0, recovery.apply(locked, 10, 45, preview).suggestedBps());
    assertEquals(open, recovery.apply(open, 10, 50, preview));
  }

  /** 后车忽略惰行提示时，开始制动的时机仍取原曲线。每个 HUD 相位都必须留足五秒。 */
  @Test
  void followingStillBrakesOnTheOriginalCurveWithFiveSecondsNotice() {
    var in = input(14, 22, Double.NaN, Double.NaN, List.of(), 0, false);
    for (int phase = 0; phase < 5; phase++) {
      int first = -1;
      int braking = -1;
      for (int tick = phase; tick < 500; tick += 5) {
        var limit = new SectionIndication.Limit(330 - 14 * tick / 20.0, 22);
        var section = Optional.of(new SectionIndication(2, 2, false, Optional.of(limit)));
        var actual = DriverGuidance.evaluate(in, CONFIG, Optional.empty(), 5.25, section, 19);
        var base = DriverGuidance.evaluate(in, CONFIG, Optional.empty(), 0, section);
        assertEquals(base.brake(), actual.brake());
        if (first < 0 && actual.prepare()) {
          first = tick;
          assertEquals(DriverGuidance.Action.COAST, actual.action());
        }
        if (actual.brake()) {
          braking = tick;
          break;
        }
      }
      assertTrue(first >= 0 && braking - first >= 100);
    }
  }

  @Test
  void closestLimitCanDifferFromBindingStationAndDoesNotPredictPastIt() {
    var edges =
        List.of(
            new SignalLookahead.EdgeSpeedConstraint(35, 19),
            new SignalLookahead.EdgeSpeedConstraint(120, 5));
    var advice = DriverGuidance.evaluate(input(18, 20, Double.NaN, 60, edges, 5, false), CONFIG);
    var next = advice.nextSignal().orElseThrow();
    assertEquals(DriverGuidance.TargetKind.SPEED_LIMIT, next.kind());
    assertEquals(30, next.distanceBlocks());
    assertEquals(19, next.endSpeedBps());
    assertEquals(DriverGuidance.TargetKind.STATION, advice.target().kind());
    assertTrue(
        DriverGuidance.evaluate(input(18, 20, Double.NaN, 60, edges, 36, false), CONFIG)
            .nextSignal()
            .isEmpty());
  }

  @Test
  void riskDistanceIsNotTheChangePointAndSlowerEdgeWinsAtSamePosition() {
    var risk = Optional.of(new DriverSignalPreview.Indication(SignalAspect.CAUTION, 10, 80, true));
    var advice =
        DriverGuidance.evaluate(
            input(16, 22, Double.NaN, Double.NaN, List.of(), 0, false), CONFIG, risk, 0);
    assertEquals(DriverGuidance.TargetKind.RISK, advice.target().kind());
    assertEquals(DriverGuidance.TargetKind.RISK, advice.nextSignal().orElseThrow().kind());
    var low =
        DriverGuidance.evaluate(
            input(
                16,
                22,
                Double.NaN,
                Double.NaN,
                List.of(new SignalLookahead.EdgeSpeedConstraint(80, 7)),
                0,
                false),
            CONFIG,
            risk,
            0);
    assertEquals(7, low.nextSignal().orElseThrow().endSpeedBps());
    assertEquals(7, low.target().endSpeedBps());
  }

  @Test
  void nothingAheadIsClearAndSuggestsThePermittedSpeed() {
    DriverGuidance.Advice advice =
        DriverGuidance.evaluate(
            input(10.0, 20.0, Double.POSITIVE_INFINITY, Double.NaN, List.of(), 0.0, false), CONFIG);

    assertEquals(DriverGuidance.TargetKind.CLEAR, advice.target().kind());
    assertEquals(20.0, advice.suggestedBps(), 1.0e-9);
    assertFalse(advice.brake());
    assertEquals(1.0, advice.progress(CONFIG.rangeBlocks()), 1.0e-9);
  }

  @Test
  void requestedSpeedCapsTheSuggestion() {
    DriverGuidance.Input in =
        new DriverGuidance.Input(
            10.0,
            false,
            12.0,
            20.0,
            Double.POSITIVE_INFINITY,
            Double.NaN,
            List.of(),
            0.0,
            1.0,
            0.5,
            1.0,
            false);

    assertEquals(12.0, DriverGuidance.evaluate(in, CONFIG).suggestedBps(), 1.0e-9);
  }

  @Test
  void stopSignalAheadSuggestsTheTimetableBrakingCurveAndAsksToBrakeWhenFaster() {
    DriverGuidance.Advice advice =
        DriverGuidance.evaluate(
            input(15.0, 20.0, 100.0, Double.NaN, List.of(), 0.0, false), CONFIG);

    double expected =
        DriverGuidance.curveBps(99.0, 0.0, 20.0, CONFIG.adviceBrakeFraction(), 0.5, 15.0);
    assertEquals(DriverGuidance.TargetKind.STOP_SIGNAL, advice.target().kind());
    assertEquals(99.0, advice.target().distanceBlocks(), 1.0e-9);
    assertEquals(expected, advice.suggestedBps(), 1.0e-9);
    assertTrue(advice.brake());
    assertEquals(99.0 / CONFIG.rangeBlocks(), advice.progress(CONFIG.rangeBlocks()), 1.0e-9);
  }

  @Test
  void theNearerStopWins() {
    DriverGuidance.Advice advice =
        DriverGuidance.evaluate(input(10.0, 20.0, 300.0, 120.0, List.of(), 0.0, false), CONFIG);

    assertEquals(DriverGuidance.TargetKind.STATION, advice.target().kind());
    assertEquals(120.0, advice.target().distanceBlocks(), 1.0e-9);
  }

  @Test
  void lowerSpeedLimitAheadIsMeasuredFromTheCurrentPosition() {
    List<SignalLookahead.EdgeSpeedConstraint> edges =
        List.of(
            new SignalLookahead.EdgeSpeedConstraint(200L, 8.0),
            new SignalLookahead.EdgeSpeedConstraint(30L, 5.0),
            new SignalLookahead.EdgeSpeedConstraint(100L, 25.0));

    DriverGuidance.Advice advice =
        DriverGuidance.evaluate(
            input(12.0, 20.0, Double.POSITIVE_INFINITY, Double.NaN, edges, 50.0, false), CONFIG);

    // 30 格处的限速边已经驶入（体现在容许速度里），25 格/秒不低于容许速度，只剩 200 格处的那条。
    assertEquals(DriverGuidance.TargetKind.SPEED_LIMIT, advice.target().kind());
    assertEquals(150.0, advice.target().distanceBlocks(), 1.0e-9);
    assertEquals(8.0, advice.target().endSpeedBps(), 1.0e-9);
    assertEquals(
        DriverGuidance.curveBps(150.0, 8.0, 20.0, CONFIG.adviceBrakeFraction(), 0.5, 12.0),
        advice.suggestedBps(),
        1.0e-9);
  }

  @Test
  void targetsBeyondTheRangeAreIgnored() {
    DriverGuidance.Advice advice =
        DriverGuidance.evaluate(input(10.0, 20.0, 900.0, 800.0, List.of(), 0.0, false), CONFIG);

    assertEquals(DriverGuidance.TargetKind.CLEAR, advice.target().kind());
  }

  @Test
  void brakeAdviceHasHysteresis() {
    // 建议速度随车速变（扣掉制动力爬升期间走过的距离）：按“车速 ≈ 建议速度”求出那个点。
    double between = 10.0;
    for (int i = 0; i < 50; i++) {
      double suggested =
          DriverGuidance.curveBps(99.0, 0.0, 20.0, CONFIG.adviceBrakeFraction(), 0.5, between);
      between = suggested + CONFIG.brakeAdviceToleranceBps() / 2.0;
    }

    assertFalse(
        DriverGuidance.evaluate(
                input(between, 20.0, 100.0, Double.NaN, List.of(), 0.0, false), CONFIG)
            .brake());
    assertTrue(
        DriverGuidance.evaluate(
                input(between, 20.0, 100.0, Double.NaN, List.of(), 0.0, true), CONFIG)
            .brake());
  }

  @Test
  void noBrakeAdviceWhileTheCapIsWhatBinds() {
    // 目标很远，起作用的是此刻的容许速度：超速由防护管，不提示“开始制动”。
    DriverGuidance.Advice advice =
        DriverGuidance.evaluate(
            input(25.0, 20.0, 380.0, Double.NaN, List.of(), 0.0, false), CONFIG);

    assertEquals(DriverGuidance.TargetKind.STOP_SIGNAL, advice.target().kind());
    assertFalse(advice.brake());
  }

  @Test
  void stoppedTrainIsNeverAskedToBrake() {
    DriverGuidance.Advice advice =
        DriverGuidance.evaluate(input(0.0, 0.0, 0.5, Double.NaN, List.of(), 0.0, true), CONFIG);

    assertFalse(advice.brake());
    assertEquals(0.0, advice.suggestedBps(), 1.0e-9);
  }

  @Test
  void curveHoldsTheEndSpeedAtTheTarget() {
    assertEquals(8.0, DriverGuidance.curveBps(0.0, 8.0, 20.0, 0.8, 0.5, 10.0), 1.0e-9);
    assertEquals(
        Double.POSITIVE_INFINITY, DriverGuidance.curveBps(50.0, 0.0, 20.0, 0.0, 0.5, 10.0), 1.0e-9);
    assertEquals(
        20.0, DriverGuidance.curveBps(5000.0, 0.0, 20.0, 1.0, 0.5, 20.0), 1.0e-9, "远处不超过巡航速度");
  }

  @Test
  void curveIsTheTimetableBrakingCurveShiftedByTheReactionDistance() {
    double cruise = 22.0;
    double speed = 18.0;
    double reaction = 0.4;
    double expected =
        org.fetarute.fetaruteTCAddon.dispatcher.eta.model.SpeedCeiling.brakingLimitBps(
            new org.fetarute.fetaruteTCAddon.dispatcher.eta.model.SpeedCurve(1.2, 1.2),
            cruise,
            0.0,
            120.0 - speed * reaction);
    assertEquals(
        expected, DriverGuidance.curveBps(120.0, 0.0, cruise, 1.2, reaction, speed), 1.0e-9);
  }

  @Test
  void movingLimitWarnsBeforeBrakingAndYieldsToCloserFixedStops() {
    var clear = input(10, 10, Double.NaN, Double.NaN, List.of(), 0, false);
    var follow =
        new SectionIndication(2, 3, false, Optional.of(new SectionIndication.Limit(100, 14)));
    var early = DriverGuidance.evaluate(clear, CONFIG, Optional.empty(), 5.25, Optional.of(follow));
    assertEquals(DriverGuidance.TargetKind.MOVING_LIMIT, early.target().kind());
    assertTrue(early.prepare());
    assertFalse(early.brake());
    assertEquals(10, early.suggestedBps());
    var close =
        new SectionIndication(2, 3, false, Optional.of(new SectionIndication.Limit(55, 11)));
    assertTrue(
        DriverGuidance.evaluate(clear, CONFIG, Optional.empty(), 5.25, Optional.of(close)).brake());
    var red = input(10, 10, 24, Double.NaN, List.of(), 0, false);
    assertEquals(
        DriverGuidance.TargetKind.STOP_SIGNAL,
        DriverGuidance.evaluate(red, CONFIG, Optional.empty(), 5.25, Optional.of(close))
            .target()
            .kind());
    var station = input(10, 10, Double.NaN, 21, List.of(), 0, false);
    assertEquals(
        DriverGuidance.TargetKind.STATION,
        DriverGuidance.evaluate(station, CONFIG, Optional.empty(), 5.25, Optional.of(close))
            .target()
            .kind());
    var frozen =
        DriverGuidance.evaluate(
            clear, CONFIG, Optional.empty(), 5.25, Optional.of(follow.freeze()));
    assertEquals(DriverGuidance.TargetKind.SECTION_LOCKED, frozen.target().kind());
    assertEquals(0, frozen.suggestedBps());
  }

  /** WSD 短边 46 格的阻塞在黄灯中已经可见。按五秒内可提到的速度预备停车，避免回到牵引。 */
  @Test
  void cautionWithLocatedBlockerPreparesForAPossibleStopWithoutAnnouncingRed() {
    var risk = Optional.of(new DriverSignalPreview.Indication(SignalAspect.STOP, 0, 44, true));
    var in = input(4, 10, Double.NaN, Double.NaN, List.of(), 0, false);
    var early = DriverGuidance.evaluate(in, CONFIG, risk, 5.25, Optional.empty(), 9.5);
    assertEquals(DriverGuidance.TargetKind.STOP_RISK, early.target().kind());
    assertEquals(43, early.target().distanceBlocks());
    assertEquals(DriverGuidance.Action.COAST, early.action());
    assertEquals(4, early.suggestedBps());
    assertFalse(early.brake());
    var stop = input(7, 10, 29, Double.NaN, List.of(), 0, false);
    var actual = DriverGuidance.evaluate(stop, CONFIG, risk, 5.25, Optional.empty(), 10);
    assertEquals(DriverGuidance.TargetKind.STOP_SIGNAL, actual.target().kind());
    var station = input(4, 10, Double.NaN, 20, List.of(), 0, false);
    assertEquals(
        DriverGuidance.TargetKind.STATION,
        DriverGuidance.evaluate(station, CONFIG, risk, 5.25, Optional.empty(), 10).target().kind());
  }

  /** 复现放行、短边变黄和降速 29 三种提示重叠。所有 HUD 相位都应在 STOP 前连续显示风险。 */
  @Test
  void measuredStopSurvivesCautionAndSlowerEdgeForAllRefreshPhases() {
    for (int phase = 0; phase < 5; phase++) {
      int first = 0;
      for (int tick = -120 + phase; tick < 0; tick += 5) {
        double distance = 40 - tick * .47;
        boolean green = tick < -70;
        var signal =
            new DriverSignalPreview.Indication(
                green ? SignalAspect.CAUTION : SignalAspect.STOP,
                green ? 10 : 0,
                green ? (-tick - 70) * .47 : distance,
                !green);
        var edges =
            tick < -34
                ? List.<SignalLookahead.EdgeSpeedConstraint>of()
                : List.of(new SignalLookahead.EdgeSpeedConstraint(11, 8));
        var in = input(9.4, green ? 22 : 10, Double.NaN, Double.NaN, edges, 0, false);
        var advice =
            DriverGuidance.evaluate(
                in,
                CONFIG,
                Optional.of(signal),
                5.25,
                Optional.empty(),
                14,
                OptionalDouble.of(green ? distance + 90 : distance));
        assertTrue(
            advice.additionalStopRisk()
                || advice.target().kind() == DriverGuidance.TargetKind.STOP_RISK);
        if (green) {
          assertEquals(DriverGuidance.TargetKind.CAUTION, advice.nextSignal().orElseThrow().kind());
        }
        if (!edges.isEmpty()) {
          assertEquals(
              DriverGuidance.TargetKind.SPEED_LIMIT, advice.nextSignal().orElseThrow().kind());
          assertTrue(advice.suggestedBps() <= DriverGuidance.evaluate(in, CONFIG).suggestedBps());
        }
        if (first == 0) {
          first = tick;
        }
      }
      assertTrue(first <= -100);
    }
  }

  /** 绿灯下实测阻塞的停车曲线可以先于黄灯收紧，正式停车和计划停站截断后方的风险。 */
  @Test
  void realObstacleUsesStopCurveWithoutReplacingCautionInSidebar() {
    var caution =
        Optional.of(new DriverSignalPreview.Indication(SignalAspect.CAUTION, 10, 30, false));
    var in = input(12, 22, Double.NaN, Double.NaN, List.of(), 0, false);
    var advice =
        DriverGuidance.evaluate(
            in, CONFIG, caution, 5.25, Optional.empty(), 15, OptionalDouble.of(45));
    assertEquals(DriverGuidance.TargetKind.STOP_RISK, advice.target().kind());
    assertEquals(44, advice.target().distanceBlocks());
    assertEquals(DriverGuidance.TargetKind.CAUTION, advice.nextSignal().orElseThrow().kind());
    assertFalse(advice.additionalStopRisk());
    assertTrue(advice.brake());
    for (var other :
        List.of(
            input(12, 22, Double.NaN, 15, List.of(), 0, false),
            input(12, 22, 8, Double.NaN, List.of(), 0, false))) {
      assertEquals(
          DriverGuidance.evaluate(other, CONFIG, caution, 5.25, Optional.empty(), 15),
          DriverGuidance.evaluate(
              other, CONFIG, caution, 5.25, Optional.empty(), 15, OptionalDouble.of(45)));
    }
  }
}
