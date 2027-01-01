package org.fetarute.fetaruteTCAddon.drive.driver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StopControlMode;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverDirective;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SectionIndication;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SpeedEnvelope;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverProtection.Decision;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverProtection.Intervention;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("DriverLink 控制链路")
class DriverLinkTest {

  private final AtomicLong clock = new AtomicLong(100L);
  private final double[] odometer = {0.0};
  private final DriverLink link =
      new DriverLink(UUID.randomUUID(), "T-1", null, () -> odometer[0], clock::get);

  private static DriverDirective directive(SignalAspect aspect) {
    return new DriverDirective(
        aspect,
        StopControlMode.BRAKING_TO_PLANNED_STOP,
        10.0,
        10.0,
        true,
        OptionalLong.empty(),
        null);
  }

  private Intervention driveAt(double speed) {
    var input =
        new DriverProtection.Input(
            speed,
            false,
            link.directive(),
            link.ticksSinceDirective(),
            link.travelledSinceDirective(),
            1.2,
            speed * speed / 3,
            1.0 / 3,
            false,
            false);
    return link.supervise(input, DriverConfig.defaults(), clock.get()).intervention();
  }

  /** CSB 004 转绿时仍在 B4，上限从 36 放到 51，制动曲线允许 44。此时不能同时提示制动和提高建议。 */
  @Test
  void brakeDuringReleaseDoesNotRaiseThePreviousSuggestionOrDelayProtection() {
    var target = new DriverGuidance.Target(DriverGuidance.TargetKind.CAUTION, 33, 10);
    var next = Optional.of(target);
    var coast = new DriverGuidance.Advice(target, 10, DriverGuidance.Action.COAST, next);
    var brake = new DriverGuidance.Advice(target, 44 / 3.6, DriverGuidance.Action.BRAKE, next);
    link.signalPreview().configureDynamics(1.1, 22, 1);
    link.guideTraction(coast, 49 / 3.6, true);
    clock.addAndGet(5);
    var held = link.guideTraction(brake, 46 / 3.6, true);
    assertTrue(held.brake());
    assertEquals(next, held.nextSignal());
    assertEquals(10, held.suggestedBps());
    var tighter = new DriverGuidance.Advice(target, 8, DriverGuidance.Action.BRAKE, next);
    assertEquals(tighter, link.guideTraction(tighter, 46 / 3.6, true));
    link.enterAto();
    link.enterManual();
    assertEquals(brake, link.guideTraction(brake, 46 / 3.6, true));
    link.guideTraction(coast, 46 / 3.6, true);
    assertEquals(brake, link.guideTraction(brake, 46 / 3.6, false));
    assertEquals(brake, link.guideTraction(brake, 46 / 3.6, true));
  }

  /** 按巡检与过牌两种先后顺序下发许可。简化黄灯有来源证明才可按 B4 降速。 */
  @Test
  void progressCautionRetainsItsSourceAndCannotEraseFullLimits() {
    double line = 60 / 3.6;
    var green =
        new DriverDirective(
            SignalAspect.PROCEED,
            null,
            line,
            line,
            true,
            OptionalLong.empty(),
            SpeedEnvelope.empty());
    var signal = SpeedEnvelope.empty().withCautionCap(10, line);
    var progress =
        new DriverDirective(
            SignalAspect.PROCEED_WITH_CAUTION,
            null,
            10,
            10,
            true,
            OptionalLong.empty(),
            signal.asProgress());
    var slow =
        new DriverDirective(
            SignalAspect.CAUTION,
            null,
            10,
            10,
            true,
            OptionalLong.of(100),
            signal.with(distance -> 10.5));
    for (int kmh : java.util.List.of(49, 50)) {
      double speed = kmh / 3.6;
      clock.incrementAndGet();
      link.acceptDirective(green);
      assertEquals(Intervention.NONE, driveAt(speed));
      clock.incrementAndGet();
      link.acceptDirective(progress);
      assertEquals(Intervention.SERVICE, driveAt(speed));
      for (boolean first : java.util.List.of(false, true)) {
        clock.incrementAndGet();
        link.acceptDirective(green);
        assertEquals(Intervention.NONE, driveAt(speed));
        clock.incrementAndGet();
        link.acceptDirective(first ? progress : slow);
        link.acceptDirective(first ? slow : progress);
        assertEquals(OptionalLong.of(100), link.directive().distanceBlocks());
        assertEquals(Intervention.EMERGENCY, driveAt(speed));
      }
    }
  }

  @Test
  void simultaneousGreenEdgeAndProgressCautionRetainBothRestrictions() {
    for (double edge : java.util.List.of(9.0, 10.0, 11.0)) {
      clock.incrementAndGet();
      link.acceptDirective(
          new DriverDirective(
              SignalAspect.PROCEED,
              null,
              edge,
              edge,
              true,
              OptionalLong.empty(),
              SpeedEnvelope.empty()));
      link.acceptDirective(
          new DriverDirective(
              SignalAspect.PROCEED_WITH_CAUTION,
              null,
              10,
              10,
              true,
              OptionalLong.empty(),
              SpeedEnvelope.empty().withCautionCap(10, 17).asProgress()));
      assertEquals(SignalAspect.PROCEED_WITH_CAUTION, link.directive().displayAspect());
      assertEquals(Math.min(10, edge), link.directive().permittedBps());
      assertEquals(edge, link.directive().envelope().cautionTransitionLimitBps(10, 0));
    }
  }

  @Test
  void sameTickProgressCannotReopenStopOrReleaseAuthority() {
    var progress =
        new DriverDirective(
            SignalAspect.PROCEED,
            null,
            17,
            17,
            true,
            OptionalLong.empty(),
            SpeedEnvelope.empty().asProgress());
    var limited =
        new DriverDirective(
            SignalAspect.CAUTION,
            null,
            10,
            10,
            true,
            OptionalLong.of(45),
            SpeedEnvelope.empty().withCautionCap(10, 11));
    link.acceptDirective(limited);
    link.acceptDirective(progress);
    assertEquals(SignalAspect.CAUTION, link.directive().aspect());
    assertEquals(OptionalLong.of(45), link.directive().distanceBlocks());
    assertEquals(11, link.directive().envelope().cautionTransitionLimitBps(10, 0));
    var stop = directive(SignalAspect.STOP);
    link.acceptDirective(stop);
    link.acceptDirective(progress);
    assertEquals(stop, link.directive());
    clock.incrementAndGet();
    link.acceptDirective(progress);
    assertEquals(progress, link.directive());
  }

  @Test
  void requestRealPermissionBeforeExpiryWithoutRenewingItLocally() {
    link.acceptDirective(directive(SignalAspect.PROCEED));
    clock.addAndGet(19);
    assertFalse(link.requestSignalRefresh(40));
    clock.incrementAndGet();
    assertTrue(link.requestSignalRefresh(40));
    assertFalse(link.requestSignalRefresh(40));
    clock.addAndGet(21);
    assertTrue(link.ticksSinceDirective() > 40);
    link.enterAto();
    assertFalse(link.requestSignalRefresh(40));
  }

  @Test
  void passingShortEdgesDoesNotPostponeFullPreview() {
    var green = directive(SignalAspect.PROCEED);
    link.acceptDirective(green);
    link.signalPreview().update(18, 1, 0, 5, 40);
    assertTrue(link.requestSignalRefresh(40));
    link.signalPreview().observe(OptionalLong.empty(), 12);
    clock.addAndGet(19);
    link.acceptDirective(green);
    assertFalse(link.requestSignalRefresh(40));
    clock.incrementAndGet();
    assertTrue(link.requestSignalRefresh(40));
    assertEquals(1, link.ticksSinceDirective());

    var preview = link.signalPreview();
    preview.observe(OptionalLong.of(100), 12);
    preview.caution(10);
    clock.addAndGet(19);
    link.acceptDirective(
        new DriverDirective(
            SignalAspect.CAUTION,
            null,
            10,
            10,
            true,
            OptionalLong.empty(),
            SpeedEnvelope.empty().withCautionCap(10, 18).asProgress()));
    assertTrue(preview.next(green).isEmpty());
    clock.incrementAndGet();
    assertTrue(link.requestSignalRefresh(40));
  }

  @Test
  void previewUsesOdometerAndLeavesActualSignalAndAcknowledgementAlone() {
    var signal = directive(SignalAspect.PROCEED);
    link.acceptDirective(signal);
    var preview = link.signalPreview();
    preview.update(18, 1, 0, DriverConfig.defaults().cautionLeadSeconds(), 40);
    // 制动距离 162 格，5 秒反应 90 格，另留线路余量 12 格。
    preview.observe(OptionalLong.of(265), 12);
    assertFalse(preview.active(signal));
    odometer[0] = 1;
    assertTrue(preview.active(signal));
    assertEquals(SignalAspect.PROCEED, link.directive().displayAspect());
    assertFalse(link.signalAcknowledge().pending());
    assertFalse(preview.active(directive(SignalAspect.CAUTION)));
    assertFalse(preview.active(directive(SignalAspect.STOP)));
    preview.update(10, 1, 0, 5, 40);
    assertFalse(preview.active(signal));
    preview.update(18, 1, 0, 5, 40);
    preview.observe(OptionalLong.empty(), 12);
    assertFalse(preview.active(signal));
    preview.observe(OptionalLong.of(100), 12);
    clock.addAndGet(41);
    assertFalse(preview.active(signal));
    preview.observe(OptionalLong.of(100), 12);
    preview.update(18, 1, 0, 0, 40);
    assertFalse(preview.active(signal));
    assertEquals(0, preview.scanBlocks());
    preview.update(18, 1, 0, 5, 40);
    preview.observe(OptionalLong.of(100), 12);
    link.enterAto();
    assertFalse(preview.active(signal));
  }

  @Test
  @DisplayName("指令的时间与里程从收到时起算")
  void directiveAgeAndDistance() {
    assertEquals(Long.MAX_VALUE, link.ticksSinceDirective());
    odometer[0] = 5.0;
    link.acceptDirective(directive(SignalAspect.PROCEED));
    clock.addAndGet(7L);
    odometer[0] = 8.5;
    assertEquals(7L, link.ticksSinceDirective());
    assertEquals(3.5, link.travelledSinceDirective(), 1.0e-9);
  }

  @Test
  @DisplayName("调度要求停车：下一条非停车指令解除；已请求交还时不解除")
  void serviceStopReleaseRules() {
    link.requestServiceStop();
    link.acceptDirective(directive(SignalAspect.STOP));
    assertTrue(link.serviceStopRequested());
    link.acceptDirective(directive(SignalAspect.PROCEED));
    assertFalse(link.serviceStopRequested());

    link.requestHandback("deadlock");
    link.acceptDirective(directive(SignalAspect.PROCEED));
    assertTrue(link.serviceStopRequested(), "请求交还后必须停车，新的行车许可不能解除");
    assertEquals("deadlock", link.handbackReason());
    link.requestHandback("admin");
    assertEquals("deadlock", link.handbackReason(), "保留第一次交还的原因");
  }

  @Test
  @DisplayName("介入计数只在介入加重时增加")
  void interventionCounting() {
    link.recordDecision(new Decision(Intervention.SERVICE, 5.0, true, false));
    link.recordDecision(new Decision(Intervention.SERVICE, 5.0, true, false));
    link.recordDecision(new Decision(Intervention.EMERGENCY, 5.0, true, false));
    link.recordDecision(new Decision(Intervention.NONE, 5.0, false, false));
    link.recordDecision(new Decision(Intervention.CLAMP, 0.0, true, false));
    assertEquals(1, link.serviceInterventions());
    assertEquals(1, link.emergencyInterventions());
    assertEquals(1, link.forcedStops());
  }

  @Test
  @DisplayName("ATO 下不由驾驶员物理控车")
  void atoDoesNotControlPhysically() {
    assertTrue(link.controlsPhysically());
    link.setMode(DrivingMode.ATO);
    assertFalse(link.controlsPhysically());
  }

  @Test
  @DisplayName("换端扣车只在 ATO 下生效；开始与解除都清掉手上的行车许可，转人工驾驶时解除")
  void cabHoldOnlyAppliesUnderAto() {
    assertFalse(link.setCabHold(true), "人工驾驶本就由驾驶员控车");
    assertFalse(link.cabHold());

    link.setMode(DrivingMode.ATO);
    link.acceptDirective(directive(SignalAspect.PROCEED));
    assertTrue(link.setCabHold(true));
    assertTrue(link.cabHold());
    assertEquals(null, link.directive(), "扣车前的旧许可不算放行");
    assertFalse(link.setCabHold(true), "没有变化");

    link.acceptDirective(directive(SignalAspect.PROCEED));
    assertTrue(link.setCabHold(false));
    assertFalse(link.cabHold());
    assertEquals(null, link.directive());

    link.setCabHold(true);
    link.enterManual();
    assertFalse(link.cabHold());
    link.setMode(DrivingMode.ATO);
    assertFalse(link.cabHold(), "转回 ATO 不会自己恢复扣车");
  }

  @Test
  @DisplayName("收到行车许可的 tick 可查：终点站据此只认结算之后新收到的许可")
  void directiveTickIsKnown() {
    assertEquals(Long.MIN_VALUE, link.directiveTick());
    clock.set(500L);
    link.acceptDirective(directive(SignalAspect.PROCEED));
    assertEquals(500L, link.directiveTick());
  }

  @Test
  @DisplayName("接管时已说过的下一趟，待命期间查到同一趟不再另说")
  void nextTripAnnouncedElsewhereIsNotRepeated() {
    UUID trip = UUID.randomUUID();
    link.markNextTripAnnounced(trip);
    link.setNextTrip(new DriverNextTrip(trip, "T1", "终点", java.time.Instant.EPOCH));
    assertTrue(link.takeNextTripAnnouncement().isEmpty());

    UUID other = UUID.randomUUID();
    link.setNextTrip(new DriverNextTrip(other, "T2", "终点", java.time.Instant.EPOCH));
    assertEquals("T2", link.takeNextTripAnnouncement().orElseThrow().tripCode());
  }

  @Test
  @DisplayName("进站估计：按采样后走过的里程推算；已停过的站在采样刷新前不再当作前方")
  void approachEstimate() {
    org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId node =
        org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId.of("OP:S:STA:1");
    link.updateApproach(
        node, "station", java.util.OptionalDouble.of(50.0), java.time.Instant.EPOCH, 8.0);
    odometer[0] = 20.0;
    DriverLink.StationTarget target = link.stationTarget().orElseThrow();
    assertEquals(38.0, target.remainingBlocks(), 1.0e-9);
    assertFalse(target.precise());

    link.updateApproach(
        node, "depot", java.util.OptionalDouble.of(50.0), java.time.Instant.ofEpochSecond(1), 8.0);
    assertTrue(link.stationTarget().isEmpty(), "只认车站与区间停车点");

    org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverStationStop stop =
        new org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverStationStop(
            node, "站", UUID.randomUUID(), new org.bukkit.util.Vector(), null, false, true);
    link.beginStationStop(stop);
    stop.updateOffset(-3.0);
    DriverLink.StationTarget precise = link.stationTarget().orElseThrow();
    assertEquals(3.0, precise.remainingBlocks(), 1.0e-9);
    assertTrue(precise.precise());
    stop.markStopped();
    assertTrue(link.stationTarget().isEmpty(), "停妥后不再有进站目标");
    stop.end();
    link.updateApproach(
        node, "station", java.util.OptionalDouble.of(0.0), java.time.Instant.ofEpochSecond(2), 8.0);
    assertTrue(link.stationTarget().isEmpty(), "刚停过的站在调度采样刷新前不能又变成前方停车点");
    link.updateApproach(
        org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId.of("OP:S:NXT:1"),
        "station",
        java.util.OptionalDouble.of(400.0),
        java.time.Instant.ofEpochSecond(3),
        8.0);
    assertEquals(408.0, link.stationTarget().orElseThrow().remainingBlocks(), 1.0e-9);
  }

  @Test
  @DisplayName("转人工：清掉 ATO 前的旧许可与等着的确认；转 ATO：清掉防护结论")
  void modeSwitchClearsStaleState() {
    link.acceptDirective(directive(SignalAspect.STOP));
    link.recordDecision(new Decision(Intervention.SERVICE, 0.0, true, false));
    link.setMode(DrivingMode.ATO);
    link.enterManual();
    assertTrue(link.directive() == null, "旧许可的距离与包络早已过时");
    assertTrue(link.lastDecision() == null);
    assertFalse(link.signalAcknowledge().pending());
    assertTrue(link.controlsPhysically());

    link.recordDecision(new Decision(Intervention.EMERGENCY, 0.0, true, false));
    link.enterAto();
    assertTrue(link.lastDecision() == null);
    assertFalse(link.controlsPhysically());
  }

  @Test
  @DisplayName("站台刚交来停站、偏移还没量出时沿用进站估计；停站结束后不再把这一站当作前方")
  void unmeasuredOffsetFallsBackToEstimate() {
    org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId node =
        org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId.of("OP:S:STA:1");
    link.updateApproach(
        node, "station", java.util.OptionalDouble.of(20.0), java.time.Instant.EPOCH, 5.0);
    org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverStationStop stop =
        new org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverStationStop(
            node, "站", UUID.randomUUID(), new org.bukkit.util.Vector(), null, false, true);
    link.beginStationStop(stop);
    DriverLink.StationTarget estimate = link.stationTarget().orElseThrow();
    assertFalse(estimate.precise());
    assertEquals(25.0, estimate.remainingBlocks(), 1.0e-9);

    stop.updateOffset(-2.0);
    assertTrue(link.stationTarget().orElseThrow().precise());

    stop.markStopped();
    stop.end();
    assertTrue(link.stationTarget().isEmpty(), "停过的站在调度采样刷新前就不再是前方停车点");
  }

  @Test
  @DisplayName("停车窗口随链路交给每一次停站")
  void stopWindowFlowsToStationStop() {
    org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.StopWindow window =
        new org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.StopWindow(1.0, 3.0, 6.0);
    link.setStopWindow(window);
    org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverStationStop stop =
        new org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverStationStop(
            org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId.of("OP:S:STA:1"),
            "站",
            UUID.randomUUID(),
            new org.bukkit.util.Vector(),
            null,
            false,
            true);
    link.beginStationStop(stop);
    assertEquals(window, stop.window());
  }

  @Test
  @DisplayName("行车许可还能走多远：没有指令为 0，非停车信号无限，停车信号按授权末端减去已走里程")
  void authorityAhead() {
    assertEquals(0.0, link.authorityAheadBlocks(), 1.0e-9);
    link.acceptDirective(directive(SignalAspect.PROCEED));
    assertTrue(Double.isInfinite(link.authorityAheadBlocks()));
    link.acceptDirective(
        new DriverDirective(
            SignalAspect.STOP,
            StopControlMode.BRAKING_TO_PLANNED_STOP,
            0.0,
            5.0,
            false,
            OptionalLong.of(30L),
            null));
    odometer[0] = 12.0;
    assertEquals(18.0, link.authorityAheadBlocks(), 1.0e-9);
  }

  @Test
  @DisplayName("停车位置标：按车头对准，距离为车头到车站牌子再加标志在牌子前方的距离")
  void headReferencedApproach() {
    org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId node =
        org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId.of("OP:S:STA:1");
    link.updateApproach(
        node,
        "station",
        java.util.OptionalDouble.of(40.0),
        java.time.Instant.EPOCH,
        12.0,
        org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.StopAlignment.Reference.HEAD);
    odometer[0] = 10.0;
    DriverLink.StationTarget target = link.stationTarget().orElseThrow();
    assertEquals(42.0, target.remainingBlocks(), 1.0e-9);
    assertEquals(
        org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.StopAlignment.Reference.HEAD,
        target.reference());

    link.updateApproach(
        node,
        "station",
        java.util.OptionalDouble.of(40.0),
        java.time.Instant.ofEpochSecond(1),
        6.0);
    assertEquals(
        org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.StopAlignment.Reference.CENTER,
        link.stationTarget().orElseThrow().reference(),
        "没有标志时按列车中心对准");
  }

  @Test
  @DisplayName("越站：停站结束时记一次越站，提示只取一次")
  void skippedStationNoticeIsTakenOnce() {
    org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverStationStop stop =
        new org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverStationStop(
            org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId.of("OP:S:STA:1"),
            "测试站",
            UUID.randomUUID(),
            new org.bukkit.util.Vector(),
            null,
            false,
            true);
    link.beginStationStop(stop);
    stop.updateOffset(15.0);
    stop.markSkipped();
    assertTrue(link.stationStop().isEmpty());
    assertEquals(java.util.Optional.of("测试站"), link.takeSkippedStation());
    assertTrue(link.takeSkippedStation().isEmpty());
    assertEquals(
        org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.StopAlignment.Outcome.SKIPPED,
        link.score().stops().get(0).outcome());
  }

  @Test
  @DisplayName("停在站内结束驾驶：已停妥的这一站在评分时记下，只记一次；还在进站的不记")
  void finalizeRecordsTheStopInProgress() {
    org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverStationStop stop =
        new org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverStationStop(
            org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId.of("OP:S:STA:1"),
            "终点站",
            UUID.randomUUID(),
            new org.bukkit.util.Vector(),
            null,
            false,
            true);
    link.beginStationStop(stop);
    stop.updateOffset(0.5);
    stop.markStopped();

    assertEquals(1, link.finalizeScore().stopCount());
    assertEquals("终点站", link.score().stops().get(0).station());
    stop.end();
    assertTrue(link.stationStop().isEmpty());
    assertEquals(1, link.finalizeScore().stopCount(), "站台随后收尾不再重复记");

    DriverLink approaching = new DriverLink(UUID.randomUUID(), "T-2", null, () -> 0.0, clock::get);
    approaching.beginStationStop(
        new org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverStationStop(
            org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId.of("OP:S:STA:2"),
            "进站中",
            UUID.randomUUID(),
            new org.bukkit.util.Vector(),
            null,
            false,
            true));
    assertEquals(0, approaching.finalizeScore().stopCount());
  }

  @Test
  void movingAuthorityCanOnlyTightenAndNeverRenewsFixedPermission() {
    link.acceptDirective(directive(SignalAspect.PROCEED));
    var permit =
        new SectionIndication(2, 3, false, Optional.of(new SectionIndication.Limit(39, 10.45)));
    var input =
        new DriverProtection.Input(10, false, link.directive(), 0, 0, 1.4, 20, 0.5, false, false);
    link.observeSection(permit, () -> clock.get() < 103);
    var decision = link.supervise(input, DriverConfig.defaults(), clock.get());
    assertEquals(Intervention.SERVICE, decision.intervention());
    assertTrue(decision.permittedBps() < 10);
    odometer[0] += 2;
    assertEquals(37, link.section().orElseThrow().limit().orElseThrow().blocks());
    clock.set(103);
    assertEquals(
        Intervention.CLAMP,
        link.supervise(input, DriverConfig.defaults(), clock.get()).intervention());
    assertTrue(link.section().orElseThrow().locked());
    assertTrue(link.section().orElseThrow().limit().isEmpty());
    var stopped =
        new DriverProtection.Input(0, true, link.directive(), 3, 2, 1.4, 0, 0.5, false, false);
    var hold = link.supervise(stopped, DriverConfig.defaults(), clock.get());
    assertTrue(hold.tractionInhibited());
    assertEquals(Intervention.NONE, hold.intervention());
    link.observeSection(new SectionIndication(1, 2, false, Optional.empty()), () -> true);
    assertEquals(3, link.ticksSinceDirective());
    var red =
        new DriverProtection.Input(
            0, true, directive(SignalAspect.STOP), 0, 0, 1.4, 0, 0.5, false, false);
    assertTrue(link.supervise(red, DriverConfig.defaults(), clock.get()).tractionInhibited());
    link.releaseSection();
    assertTrue(link.section().isEmpty());
  }

  @Test
  void hardLimitLeavesSpaceForServiceBeforeEmergencyAndClamp() {
    var input =
        new DriverProtection.Input(
            10, false, directive(SignalAspect.PROCEED), 0, 0, 1.4, 20, 0.5, false, false);
    for (double distance : new double[] {39, 20.25, 19}) {
      link.observeSection(
          new SectionIndication(
              2, 2, false, Optional.of(new SectionIndication.Limit(distance, 10.45))),
          () -> true);
      var result = link.supervise(input, DriverConfig.defaults(), clock.incrementAndGet());
      assertEquals(10.45, result.sectionCapBps());
      assertEquals(
          distance > 21
              ? Intervention.SERVICE
              : distance > 20 ? Intervention.EMERGENCY : Intervention.CLAMP,
          result.intervention());
    }
    link.observeSection(
        new SectionIndication(2, 2, false, Optional.of(new SectionIndication.Limit(0, 0))),
        () -> true);
    var atRest =
        new DriverProtection.Input(
            0, true, directive(SignalAspect.PROCEED), 0, 0, 1.4, 0, 0.5, false, false);
    var hold = link.supervise(atRest, DriverConfig.defaults(), clock.incrementAndGet());
    assertTrue(hold.tractionInhibited());
    assertEquals(0, hold.sectionCapBps());
    assertEquals(Intervention.NONE, hold.intervention());
    assertEquals(0, link.serviceInterventions());
    assertEquals(0, link.emergencyInterventions());
    assertEquals(0, link.forcedStops());
    assertEquals(100, link.liveResult(OptionalLong.empty()).points());
  }

  /** 上拍跟驰介入的 B4 保持在物理层，下一拍回差不能误记一次固定侧超速。 */
  @Test
  void followingHysteresisDoesNotCreateAnOverspeedPenalty() {
    var config = DriverConfig.defaults();
    var green = directive(SignalAspect.PROCEED);
    link.observeSection(
        new SectionIndication(2, 2, false, Optional.of(new SectionIndication.Limit(39, 10.45))),
        () -> true);
    for (int i = 0; i < 3; i++) {
      var input =
          new DriverProtection.Input(
              10, false, green, 0, 0, 1.4, 20, 0.5, false, link.serviceLatched());
      var decision = link.supervise(input, config, clock.incrementAndGet());
      assertEquals(Intervention.SERVICE, decision.intervention());
      assertEquals(Intervention.NONE, decision.scoredIntervention());
    }
    assertEquals(0, link.serviceInterventions());
    for (double speed : new double[] {11.5, 15}) {
      var fast =
          new DriverProtection.Input(
              speed, false, green, 0, 0, 1.4, 20, 0.5, false, link.serviceLatched());
      link.supervise(fast, config, clock.incrementAndGet());
    }
    assertEquals(1, link.serviceInterventions());
    assertEquals(1, link.emergencyInterventions());
    assertEquals(93, link.liveResult(OptionalLong.empty()).points());
  }

  /** 停车余量内的手动车仍被切断牵引，前车拉开或退出共享后才能恢复卡住计时。 */
  @Test
  void manualStopMarginExcusesWaitingOnlyWhileTractionIsBlocked() {
    var config = DriverConfig.defaults();
    var rest =
        new DriverProtection.Input(
            0, true, directive(SignalAspect.PROCEED), 0, 0, 1.4, 0, 0.5, false, false);
    var limit = new SectionIndication.Limit(config.stopMarginBlocks(), 1);
    link.observeSection(new SectionIndication(2, 2, false, Optional.of(limit)), () -> true);
    assertEquals(0, link.supervise(rest, config, clock.incrementAndGet()).sectionCapBps());
    assertTrue(link.heldBySection());
    link.observeSection(
        new SectionIndication(2, 2, false, Optional.of(new SectionIndication.Limit(50, 5))),
        () -> true);
    link.supervise(rest, config, clock.incrementAndGet());
    assertFalse(link.heldBySection());
    link.observeSection(new SectionIndication(2, 2, false, Optional.of(limit)), () -> false);
    assertTrue(link.heldBySection());
    link.releaseSection();
    assertFalse(link.heldBySection());
  }

  /** 同一趟中共享保护失效可以连续停车，随后真正越过固定许可时仍须计分。 */
  @Test
  void sectionClampDoesNotChargeOrMaskAnIndependentFixedStop() {
    var config = DriverConfig.defaults();
    var proceed =
        new DriverProtection.Input(
            10, false, directive(SignalAspect.PROCEED), 0, 0, 1.4, 20, 0.5, false, false);
    var section =
        new SectionIndication(2, 2, false, Optional.of(new SectionIndication.Limit(19, 10)));
    link.observeSection(section, () -> true);
    assertEquals(
        Intervention.CLAMP,
        link.supervise(proceed, config, clock.incrementAndGet()).intervention());
    link.observeSection(section, () -> false);
    assertEquals(
        Intervention.CLAMP,
        link.supervise(proceed, config, clock.incrementAndGet()).intervention());
    assertEquals(100, link.liveResult(OptionalLong.empty()).points());
    assertEquals(0, link.forcedStops());

    var red =
        new DriverDirective(
            SignalAspect.STOP,
            StopControlMode.BRAKING_TO_PLANNED_STOP,
            0,
            10,
            false,
            OptionalLong.of(10),
            null);
    var overrun = new DriverProtection.Input(10, false, red, 0, 0, 1.4, 20, 0.5, false, false);
    link.supervise(overrun, config, clock.incrementAndGet());
    link.supervise(overrun, config, clock.incrementAndGet());
    assertEquals(85, link.liveResult(OptionalLong.empty()).points());
    assertEquals(1, link.finalizeScore().forcedStops());
  }

  @Test
  void invalidDistanceRequiresAnotherFrame() {
    var permit =
        new SectionIndication(2, 2, false, Optional.of(new SectionIndication.Limit(19, 6)));
    odometer[0] = 15;
    link.observeSection(permit, () -> true);
    odometer[0] = 0;
    assertTrue(link.section().orElseThrow().locked());
    odometer[0] = 15;
    assertTrue(link.section().orElseThrow().locked());
    link.observeSection(permit, () -> true);
    assertEquals(permit, link.section().orElseThrow());
  }

  /** HAS 过牌时先发简化绿灯，五拍后才收到 STOP。不能短暂提速，也不能重置前瞻原点。 */
  @Test
  void crossingANodeWaitsForAFullClearBeforeReleasingCaution() {
    var yellow =
        new DriverDirective(
            SignalAspect.PROCEED_WITH_CAUTION,
            null,
            10,
            10,
            true,
            OptionalLong.of(111),
            SpeedEnvelope.empty().withCautionCap(10, 22).with(x -> 20 - x));
    link.acceptDirective(yellow);
    var preview = link.signalPreview();
    preview.update(8, 1.2, 0.3, 5, 40);
    preview.observeStopRisk(OptionalLong.of(95), 2);
    clock.addAndGet(16);
    odometer[0] = 6.5;
    link.acceptDirective(
        new DriverDirective(
            SignalAspect.PROCEED,
            null,
            22,
            22,
            true,
            OptionalLong.empty(),
            SpeedEnvelope.empty().asProgress()));
    assertEquals(SignalAspect.PROCEED_WITH_CAUTION, link.directive().aspect());
    assertEquals(10, link.directive().permittedBps());
    assertEquals(16, link.ticksSinceDirective());
    assertEquals(6.5, link.travelledSinceDirective());
    assertEquals(86.5, preview.next(link.directive()).orElseThrow().distanceBlocks());
    assertFalse(preview.active(link.directive()));
    assertEquals(
        13.5,
        link.directive().envelope().cautionTransitionLimitBps(10, link.travelledSinceDirective()));
    clock.addAndGet(4);
    assertTrue(link.requestSignalRefresh(40));
    link.acceptDirective(
        new DriverDirective(
            SignalAspect.PROCEED,
            null,
            8,
            8,
            true,
            OptionalLong.of(30),
            SpeedEnvelope.empty().asProgress()));
    assertEquals(8, link.directive().permittedBps());
    assertEquals(36, link.directive().distanceBlocks().orElseThrow());
    assertEquals(20, link.ticksSinceDirective());
    clock.incrementAndGet();
    link.acceptDirective(directive(SignalAspect.STOP));
    assertTrue(preview.next(link.directive()).isEmpty());
    assertTrue(link.directive().isStop());
    var green = directive(SignalAspect.PROCEED);
    link.acceptDirective(green);
    assertEquals(green, link.directive());
    assertEquals(0, link.ticksSinceDirective());
  }

  /** 黄灯下的停车风险只能来自当前巡检，不能泄漏到下一次绿灯或解除后的空样本。 */
  @Test
  void onlyFreshCautionCanShowAStopRisk() {
    var preview = link.signalPreview();
    var yellow = directive(SignalAspect.CAUTION);
    preview.update(8, 1.2, 0.3, 5, 40);
    preview.observeStopRisk(OptionalLong.of(46), 2);
    assertTrue(preview.next(directive(SignalAspect.PROCEED)).isEmpty());
    assertTrue(preview.next(directive(SignalAspect.STOP)).isEmpty());
    assertTrue(preview.next(yellow).orElseThrow().riskOnly());
    assertEquals(44, preview.next(yellow).orElseThrow().distanceBlocks());
    clock.addAndGet(41);
    assertTrue(preview.next(yellow).isEmpty());
    preview.observeStopRisk(OptionalLong.of(2), 2);
    assertTrue(preview.next(yellow).isEmpty());
    preview.observeStopRisk(OptionalLong.of(46), 2);
    preview.observeStopRisk(OptionalLong.empty(), 2);
    assertTrue(preview.next(yellow).isEmpty());
  }

  /** 变灯位置、实际阻塞和黄灯可用授权是三个不同的位置，不能相互冒充或借下一次过牌续期。 */
  @Test
  void stopWarningIsBoundToTheMeasuredObstacleAndOriginalSample() {
    var preview = link.signalPreview();
    var green = directive(SignalAspect.PROCEED);
    var yellow = directive(SignalAspect.CAUTION);
    preview.update(10, 1.2, .3, 5, 40);
    preview.observe(OptionalLong.of(170), 12);
    preview.approachingWindow(15);
    preview.caution(10);
    assertTrue(preview.possibleStopBlocks(green).isEmpty());
    preview.includeObstacle(OptionalLong.of(170), 2);
    preview.includeObstacle(OptionalLong.of(180), 2);
    assertEquals(15, preview.next(green).orElseThrow().distanceBlocks());
    assertEquals(168, preview.possibleStopBlocks(green).orElseThrow());
    odometer[0] = 16;
    assertTrue(preview.next(green).isEmpty());
    assertEquals(152, preview.possibleStopBlocks(green).orElseThrow());
    assertTrue(preview.possibleStopBlocks(yellow).isEmpty());
    preview.observeStopRisk(OptionalLong.of(2), OptionalLong.of(110), 2);
    assertTrue(preview.next(yellow).isEmpty());
    assertEquals(0, preview.possibleStopBlocks(yellow).orElseThrow());
    preview.observeStopRisk(OptionalLong.of(10), OptionalLong.of(110), 2);
    odometer[0] += 8.1;
    assertTrue(preview.next(yellow).isEmpty());
    assertEquals(0, preview.possibleStopBlocks(yellow).orElseThrow());
    assertTrue(preview.possibleStopBlocks(green).isEmpty());
    clock.addAndGet(41);
    assertTrue(preview.possibleStopBlocks(yellow).isEmpty());
    preview.observe(OptionalLong.empty(), 0);
    assertTrue(preview.possibleStopBlocks(green).isEmpty());
  }
}
