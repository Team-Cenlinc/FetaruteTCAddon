package org.fetarute.fetaruteTCAddon.drive.driver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.OptionalLong;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StopControlMode;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverDirective;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SpeedEnvelope;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.drive.DriveConfig;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverProtection.Decision;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverProtection.Input;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverProtection.Intervention;
import org.fetarute.fetaruteTCAddon.drive.dynamics.DriveDynamics;
import org.fetarute.fetaruteTCAddon.drive.dynamics.DriveMode;
import org.fetarute.fetaruteTCAddon.drive.dynamics.DriveParams;
import org.fetarute.fetaruteTCAddon.drive.dynamics.Notch;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("DriverProtection 保护包络")
class DriverProtectionTest {

  private static final DriverConfig CONFIG = DriverConfig.defaults();
  private static final double SERVICE = 1.0;

  /** 测试车按 1.4 格/秒² 紧急制动，另留 0.15 秒建压距离。 */
  private static double emergencyDistance(double speed) {
    return speed * speed / (2.0 * 1.4) + speed * 0.15;
  }

  private static final double REACTION = 0.3;

  private final DriverProtection protection = new DriverProtection();

  private static DriverDirective yellow(SpeedEnvelope envelope) {
    return new DriverDirective(
        SignalAspect.CAUTION, null, 10, 10, true, OptionalLong.empty(), envelope);
  }

  private static DriverDirective yellow() {
    return yellow(SpeedEnvelope.empty().withCautionCap(10, 22));
  }

  private Intervention supervise(long tick, double speed, DriverDirective directive) {
    return protection
        .evaluateTick(
            new Input(
                speed,
                false,
                directive,
                0,
                0,
                SERVICE,
                emergencyDistance(speed),
                REACTION,
                false,
                false),
            CONFIG,
            tick)
        .intervention();
  }

  @Test
  void repeatedCautionDoesNotRestartBraking() {
    assertEquals(Intervention.NONE, supervise(0, 18, proceed(22)));
    assertEquals(Intervention.SERVICE, supervise(1, 18, yellow()));
    assertEquals(Intervention.SERVICE, supervise(21, 18, yellow()));
    assertEquals(Intervention.EMERGENCY, supervise(101, 18, yellow()));
  }

  @Test
  void brakingToCautionKeepsServiceAndEndsTransitionAtTarget() {
    supervise(0, 18, proceed(22));
    for (int second = 0; second < 7; second++) {
      assertEquals(Intervention.SERVICE, supervise(1 + second * 20, 18 - second, yellow()));
    }
    assertEquals(Intervention.NONE, supervise(161, 10, yellow()));
    assertEquals(Intervention.EMERGENCY, supervise(162, 14, yellow()));
  }

  @Test
  void overspeedBeforeYellowAndFreshTakeoverReceiveNoTransition() {
    assertEquals(Intervention.SERVICE, supervise(0, 18, proceed(16)));
    assertEquals(Intervention.EMERGENCY, supervise(1, 18, yellow()));
    supervise(2, 18, proceed(22));
    protection.reset();
    assertEquals(Intervention.EMERGENCY, supervise(3, 18, yellow()));
  }

  @Test
  void cautionCannotMaskOtherLimitsOrUnknownSource() {
    for (var envelope :
        java.util.List.of(
            SpeedEnvelope.empty().withCautionCap(10, 12),
            SpeedEnvelope.empty().withCautionCap(10, 22).with(distance -> 11),
            SpeedEnvelope.empty().withSignalCap(10))) {
      supervise(0, 18, proceed(22));
      assertEquals(Intervention.EMERGENCY, supervise(1, 18, yellow(envelope)));
    }
  }

  @Test
  void proceedWithCautionOnlyTransitionsAtTheActualSignalCap() {
    var envelope = SpeedEnvelope.empty().withCautionCap(10, 22).withOrigin("T1", 5);
    assertEquals(10, envelope.holdLimitBps(0));
    assertEquals(10, envelope.limitBps(0));
    supervise(0, 18, proceed(22));
    var caution =
        new DriverDirective(
            SignalAspect.PROCEED_WITH_CAUTION, null, 10, 10, true, OptionalLong.of(300), envelope);
    assertEquals(Intervention.SERVICE, supervise(1, 18, caution));
    supervise(2, 18, proceed(22));
    var tighter =
        new DriverDirective(
            SignalAspect.PROCEED_WITH_CAUTION,
            null,
            10,
            Math.nextDown(10.0),
            true,
            OptionalLong.empty(),
            envelope);
    assertEquals(Intervention.EMERGENCY, supervise(3, 18, tighter));
  }

  @Test
  void shortAuthorityOrStationAndStaleDirectiveStillApply() {
    supervise(0, 18, proceed(22));
    var near =
        new DriverDirective(
            SignalAspect.PROCEED_WITH_CAUTION,
            null,
            10,
            10,
            true,
            OptionalLong.of(60),
            yellow().envelope());
    assertEquals(Intervention.EMERGENCY, supervise(1, 18, near));
    supervise(2, 18, proceed(22));
    assertEquals(
        Intervention.EMERGENCY,
        protection
            .evaluateTick(
                new Input(
                    18,
                    false,
                    yellow(),
                    0,
                    0,
                    SERVICE,
                    emergencyDistance(18),
                    REACTION,
                    false,
                    false,
                    1,
                    true,
                    true),
                CONFIG,
                3)
            .intervention());
    supervise(4, 18, proceed(22));
    assertEquals(Intervention.SERVICE, supervise(5, 18, yellow()));
    assertEquals(
        Intervention.EMERGENCY,
        protection
            .evaluateTick(
                new Input(
                    18,
                    false,
                    yellow(),
                    CONFIG.directiveStaleTicks() + 1,
                    0,
                    SERVICE,
                    emergencyDistance(18),
                    REACTION,
                    false,
                    false),
                CONFIG,
                60)
            .intervention());
  }

  @Test
  void stopDisplayedAsYellowStillClamps() {
    supervise(0, 18, proceed(22));
    supervise(1, 18, yellow());
    var stop =
        new DriverDirective(
            SignalAspect.STOP,
            null,
            0,
            10,
            false,
            OptionalLong.of(10),
            yellow().envelope(),
            SignalAspect.CAUTION);
    assertEquals(Intervention.CLAMP, supervise(2, 18, stop));
  }

  @Test
  void brakingYellowUsesAvailableDistanceWithoutNeedingEmergency() {
    var dynamics =
        new DriveDynamics(new DriveParams(DriveMode.MU, 1, 1, 22, 0.5), DriveConfig.defaults());
    dynamics.reset(18);
    double traveled = 0;
    boolean latched = false;
    DriverDirective directive = null;
    double sampledAt = 0;
    for (int tick = 0; tick < 500 && dynamics.speedBps() > 0.05; tick++) {
      if (tick % 20 == 0) {
        sampledAt = traveled;
        long left = (long) (180 - sampledAt);
        double speed = dynamics.speedBps();
        double permitted = Math.min(speed, Math.sqrt(2.0 * left));
        directive =
            new DriverDirective(
                SignalAspect.STOP,
                StopControlMode.BRAKING_WITHIN_AUTHORITY,
                0,
                permitted,
                false,
                OptionalLong.of(left),
                null,
                speed <= permitted ? SignalAspect.CAUTION : SignalAspect.STOP);
      }
      var input =
          new Input(
              dynamics.speedBps(),
              false,
              directive,
              tick % 20,
              traveled - sampledAt,
              1,
              dynamics.emergencyStoppingDistanceBlocks(),
              dynamics.serviceResponseSeconds(),
              false,
              latched);
      var decision = protection.evaluateTick(input, CONFIG, tick);
      latched = decision.intervention() == Intervention.SERVICE;
      assertTrue(
          latched || decision.intervention() == Intervention.NONE,
          "在第 " + tick + " 拍误触 " + decision.intervention());
      traveled += dynamics.step(0.05, latched ? Notch.B4 : Notch.N, 22) * 0.05;
    }
    assertTrue(dynamics.speedBps() <= 0.05);
    assertTrue(traveled > 175 && traveled < 180, "实际停车距离 " + traveled);
  }

  private static DriverDirective proceed(double permitted) {
    return new DriverDirective(
        SignalAspect.PROCEED,
        StopControlMode.BRAKING_TO_PLANNED_STOP,
        permitted,
        permitted,
        true,
        OptionalLong.empty(),
        null);
  }

  /** 停车信号；执行层给出的容许速度：硬停为 0，其余取一个宽松值，让保护自己的制动曲线起作用。 */
  private static DriverDirective stop(long distance, StopControlMode mode) {
    double permitted = mode == StopControlMode.HARD_STOP ? 0.0 : 30.0;
    return new DriverDirective(
        SignalAspect.STOP, mode, 0.0, permitted, false, OptionalLong.of(distance), null);
  }

  private static Decision eval(double speed, DriverDirective directive) {
    return eval(speed, directive, 0L, 0.0, false, false);
  }

  private static Decision eval(
      double speed,
      DriverDirective directive,
      long ticksSince,
      double travelled,
      boolean serviceStop,
      boolean latched) {
    return DriverProtection.evaluate(
        new Input(
            speed,
            speed <= 0.05,
            directive,
            ticksSince,
            travelled,
            SERVICE,
            emergencyDistance(speed),
            REACTION,
            serviceStop,
            latched),
        CONFIG);
  }

  @Test
  @DisplayName("还没收到指令：停着不许起步，动着按限制速度")
  void noDirective() {
    Decision stopped = eval(0.0, null);
    assertEquals(0.0, stopped.permittedBps(), 1.0e-9);
    assertTrue(stopped.tractionInhibited());
    assertEquals(Intervention.NONE, stopped.intervention());

    Decision rolling =
        eval(CONFIG.restrictedSpeedBps() + CONFIG.overspeedToleranceBps() + 0.5, null);
    assertEquals(Intervention.SERVICE, rolling.intervention());
  }

  @Test
  @DisplayName("超速分级：容差内不介入、超过容差常用制动、超出比例紧急制动")
  void overspeedLevels() {
    DriverDirective d = proceed(10.0);
    assertEquals(Intervention.NONE, eval(10.5, d).intervention());
    assertEquals(Intervention.SERVICE, eval(11.5, d).intervention());
    assertEquals(Intervention.EMERGENCY, eval(13.0, d).intervention());
  }

  @Test
  @DisplayName("常用制动带回差：降到容许速度以下一段才松开")
  void serviceHysteresis() {
    DriverDirective d = proceed(10.0);
    assertEquals(Intervention.SERVICE, eval(9.8, d, 0L, 0.0, false, true).intervention());
    assertEquals(Intervention.NONE, eval(9.4, d, 0L, 0.0, false, true).intervention());
  }

  @Test
  @DisplayName("到了容许速度切除牵引，低于时允许牵引")
  void tractionCutOffAtPermitted() {
    DriverDirective d = proceed(10.0);
    assertTrue(eval(10.0, d).tractionInhibited());
    assertFalse(eval(9.0, d).tractionInhibited());
  }

  @Test
  @DisplayName("停车信号：按到停车点（减余量）的常用制动曲线限速")
  void stopCurveLimitsPermitted() {
    Decision far = eval(5.0, stop(100L, StopControlMode.BRAKING_TO_PLANNED_STOP));
    double expected =
        DriverProtection.brakingCurveBps(100.0 - CONFIG.stopMarginBlocks(), SERVICE, REACTION);
    assertEquals(expected, far.permittedBps(), 1.0e-9);
    assertEquals(Intervention.NONE, far.intervention());
  }

  @Test
  @DisplayName("停车信号下紧急制动也停不住或已越过停车点：立即停住")
  void clampWhenEmergencyCannotStopInTime() {
    assertEquals(
        Intervention.CLAMP,
        eval(12.0, stop(10L, StopControlMode.BRAKING_TO_PLANNED_STOP)).intervention());
    assertEquals(
        Intervention.CLAMP,
        eval(1.0, stop(3L, StopControlMode.BRAKING_TO_PLANNED_STOP), 0L, 3.5, false, false)
            .intervention());
  }

  @Test
  @DisplayName("闭塞硬停：还来得及停时紧急制动")
  void hardStopIsEmergency() {
    assertEquals(
        Intervention.EMERGENCY, eval(3.0, stop(200L, StopControlMode.HARD_STOP)).intervention());
  }

  @Test
  @DisplayName("停稳时停车信号切除牵引、不介入")
  void stoppedAtStopSignal() {
    Decision decision = eval(0.0, stop(0L, StopControlMode.HARD_STOP));
    assertEquals(Intervention.NONE, decision.intervention());
    assertTrue(decision.tractionInhibited());
  }

  @Test
  @DisplayName("指令过期：先按限制速度，再请求交还")
  void staleDirective() {
    DriverDirective d = proceed(20.0);
    Decision restricted = eval(4.0, d, CONFIG.directiveStaleTicks() + 1L, 0.0, false, false);
    assertEquals(CONFIG.restrictedSpeedBps(), restricted.permittedBps(), 1.0e-9);
    assertFalse(restricted.handbackRequested());

    Decision handback = eval(4.0, d, CONFIG.staleHandbackTicks() + 1L, 0.0, false, false);
    assertTrue(handback.handbackRequested());
    assertFalse(
        eval(0.0, d, CONFIG.staleHandbackTicks() + 1L, 0.0, false, false).handbackRequested(),
        "停着时指令不来是正常的（驻站），不请求交还");
  }

  @Test
  @DisplayName("调度要求停车：容许速度为 0，动着就制动")
  void serviceStopRequest() {
    Decision decision = eval(3.0, proceed(20.0), 0L, 0.0, true, false);
    assertEquals(0.0, decision.permittedBps(), 1.0e-9);
    assertEquals(Intervention.SERVICE, decision.intervention());
    assertTrue(eval(0.5, proceed(20.0), 0L, 0.0, true, false).tractionInhibited());
  }

  @Test
  @DisplayName("制动曲线满足 v·t + v²/(2a) = s")
  void brakingCurveSolvesStoppingDistance() {
    double v = DriverProtection.brakingCurveBps(50.0, 1.2, 0.4);
    assertEquals(50.0, v * 0.4 + v * v / (2.0 * 1.2), 1.0e-9);
    assertEquals(0.0, DriverProtection.brakingCurveBps(-1.0, 1.2, 0.4), 1.0e-9);
  }

  private static Decision evalStation(double speed, double remaining, boolean precise) {
    return evalStation(speed, remaining, precise, false);
  }

  private static Decision evalStation(
      double speed, double remaining, boolean precise, boolean terminal) {
    return DriverProtection.evaluate(
        new Input(
            speed,
            speed <= 0.05,
            proceed(20.0),
            0L,
            0.0,
            SERVICE,
            emergencyDistance(speed),
            REACTION,
            false,
            false,
            remaining,
            precise,
            terminal),
        CONFIG);
  }

  @Test
  @DisplayName("进站曲线：最远停到停车窗口末端")
  void stationCurve() {
    Decision decision = evalStation(3.0, 20.0, false);
    double expected =
        DriverProtection.brakingCurveBps(20.0 + CONFIG.stopSkipBlocks(), SERVICE, REACTION);
    assertEquals(expected, decision.permittedBps(), 1.0e-9);
    assertEquals(Intervention.NONE, decision.intervention());
    assertEquals(Intervention.SERVICE, evalStation(expected + 1.5, 20.0, false).intervention());
  }

  @Test
  @DisplayName("停过头不强制停车：进站曲线最远只许冲到越站阈值，超过曲线用常用制动")
  void stationOverrun() {
    double beyond = -(CONFIG.stopAcceptBlocks() + 1.0);
    assertEquals(
        Intervention.NONE, evalStation(1.0, beyond, true).intervention(), "越过可开门范围但还没到越站阈值");
    double overCurve =
        DriverProtection.brakingCurveBps(CONFIG.stopSkipBlocks(), SERVICE, REACTION) + 1.5;
    assertEquals(Intervention.SERVICE, evalStation(overCurve, beyond, true).intervention());
    assertEquals(Intervention.NONE, evalStation(0.0, beyond, true).intervention(), "停稳后不再介入");
  }

  @Test
  @DisplayName("中途站越过停车点后不再收紧：冲过越站阈值就是越站，防护不在阈值前把车刹停")
  void intermediateStationKeepsTheSkipBehaviour() {
    double atSkip = -CONFIG.stopSkipBlocks();
    double expected = DriverProtection.brakingCurveBps(CONFIG.stopSkipBlocks(), SERVICE, REACTION);
    assertEquals(expected, evalStation(1.0, atSkip + 2.0, true).permittedBps(), 1.0e-9);
    assertEquals(expected, evalStation(1.0, atSkip, true).permittedBps(), 1.0e-9);
    assertEquals(Intervention.NONE, evalStation(expected - 0.5, atSkip, true).intervention());
  }

  @Test
  @DisplayName("终点站：界限配得比停车余量还小时，曲线余量取界限的一半，停车点处容许速度不为 0")
  void terminalMarginNeverExceedsHalfTheLimit() {
    DriverConfig tight =
        new DriverConfig(
            CONFIG.enabled(),
            CONFIG.cbtcSharing(),
            CONFIG.hotHandover(),
            CONFIG.overspeedToleranceBps(),
            CONFIG.serviceReleaseHysteresisBps(),
            CONFIG.emergencyOverspeedRatio(),
            CONFIG.restrictedSpeedBps(),
            CONFIG.directiveStaleTicks(),
            CONFIG.staleHandbackTicks(),
            CONFIG.cautionLeadSeconds(),
            1.0,
            CONFIG.stopAccurateBlocks(),
            CONFIG.stopAcceptBlocks(),
            CONFIG.stopSkipBlocks(),
            CONFIG.stopMarker(),
            CONFIG.pickupWaitSeconds(),
            CONFIG.pickupTeleport(),
            CONFIG.recovery(),
            CONFIG.guidance(),
            CONFIG.cabSeatNames(),
            CONFIG.cabChange(),
            CONFIG.pickupAdvanceSeconds(),
            CONFIG.recordRetentionDays(),
            0.5,
            CONFIG.skipStationHandback());
    Decision atStopPoint =
        DriverProtection.evaluate(
            new Input(
                0.5,
                false,
                proceed(20.0),
                0L,
                0.0,
                SERVICE,
                emergencyDistance(0.5),
                REACTION,
                false,
                false,
                0.0,
                true,
                true),
            tight);
    assertTrue(atStopPoint.permittedBps() > 0.0, "停车点处还能对标");
  }

  @Test
  @DisplayName("终点站：最远只许越过停车点 terminal-overrun-blocks，曲线再留停车余量")
  void terminalCurveEndsShortOfTheOverrunLimit() {
    double limit = CONFIG.terminalOverrunBlocks();
    double margin = CONFIG.stopMarginBlocks();
    assertEquals(
        DriverProtection.brakingCurveBps(20.0 + limit - margin, SERVICE, REACTION),
        evalStation(3.0, 20.0, true, true).permittedBps(),
        1.0e-9);
    assertEquals(
        0.0,
        evalStation(0.5, -(limit - margin), true, true).permittedBps(),
        1.0e-9,
        "越过停车点后余量随之缩短，到界限前一个停车余量处为 0");
  }

  @Test
  @DisplayName("终点站：紧急制动也停不进界限时紧急制动，到界限还在动时强制停车")
  void terminalClampsBeforeTheOverrunLimit() {
    double limit = CONFIG.terminalOverrunBlocks();
    assertEquals(
        Intervention.CLAMP, evalStation(0.3, -limit, true, true).intervention(), "到了界限还在动");
    assertEquals(
        Intervention.EMERGENCY,
        evalStation(15.0, 2.0, true, true).intervention(),
        "离界限 5 格还有 54 km/h，紧急制动也停不进");
    double permitted = evalStation(5.0, 30.0, true, true).permittedBps();
    assertEquals(
        Intervention.NONE,
        evalStation(permitted - 0.1, 30.0, true, true).intervention(),
        "按曲线进站不介入");
  }

  @Test
  @DisplayName("终点站：距离只是估计时不强制停车，到界限只用常用制动")
  void terminalEstimateNeverClamps() {
    double limit = CONFIG.terminalOverrunBlocks();
    assertEquals(Intervention.SERVICE, evalStation(0.3, -limit, false, true).intervention());
    assertTrue(evalStation(15.0, 2.0, false, true).intervention() != Intervention.CLAMP);
  }
}
