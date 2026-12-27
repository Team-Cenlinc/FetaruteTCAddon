package org.fetarute.fetaruteTCAddon.drive.driver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverSignalPreview;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SectionIndication;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SignalLookahead;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.junit.jupiter.api.Test;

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
}
