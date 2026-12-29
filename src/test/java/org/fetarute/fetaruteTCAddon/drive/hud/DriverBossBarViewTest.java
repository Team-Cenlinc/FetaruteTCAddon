package org.fetarute.fetaruteTCAddon.drive.hud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverDirective;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverSignalPreview;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverGuidance;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("驾驶员 Boss 栏的内容")
class DriverBossBarViewTest {

  private static DriverGuidance.Advice advice(
      DriverGuidance.TargetKind kind,
      double distance,
      double end,
      double suggested,
      boolean brake) {
    return new DriverGuidance.Advice(
        new DriverGuidance.Target(kind, distance, end),
        suggested,
        brake ? DriverGuidance.Action.BRAKE : DriverGuidance.Action.RUN,
        kind == DriverGuidance.TargetKind.CLEAR
            ? Optional.of(new DriverGuidance.Target(kind, 120, end))
            : Optional.empty());
  }

  private static DriverBossBarView view(
      Optional<DriverStationHint.Hint> hint, DriverGuidance.Advice advice, boolean ato) {
    return DriverBossBarView.of(
        hint, advice, OptionalLong.empty(), 0L, ato, true, false, "人民广场", 400.0);
  }

  @Test
  void prepareIsDistinctFromBraking() {
    var target = new DriverGuidance.Target(DriverGuidance.TargetKind.CAUTION, 186, 10);
    var upcoming =
        new DriverGuidance.Advice(target, 20, DriverGuidance.Action.PREPARE, Optional.of(target));
    var view = view(Optional.empty(), upcoming, false);
    assertEquals("drive.bossbar.prepare-limit", view.titleKey());
    assertEquals("36", view.values().get("limit_kmh"));
    assertEquals("186", view.values().get("distance"));
    assertFalse(view.brake());
    var stop = new DriverGuidance.Target(DriverGuidance.TargetKind.STOP_SIGNAL, 200, 0);
    assertEquals(
        "drive.bossbar.prepare-stop",
        view(
                Optional.empty(),
                new DriverGuidance.Advice(
                    stop, 16, DriverGuidance.Action.PREPARE, Optional.of(stop)),
                false)
            .titleKey());
  }

  /** 控速、惰行与实际制动各用独立文案，固定信号和移动界限均保留其有效距离。 */
  @Test
  void holdingAndCoastingKeepTheActualTarget() {
    var fixed = new DriverGuidance.Target(DriverGuidance.TargetKind.CAUTION, 21, 10);
    var hold =
        view(
            Optional.empty(),
            new DriverGuidance.Advice(fixed, 10, DriverGuidance.Action.HOLD, Optional.of(fixed)),
            false);
    assertEquals("drive.bossbar.hold-limit", hold.titleKey());
    assertEquals(36, hold.suggestedKmh().orElseThrow());
    assertEquals("21", hold.values().get("distance"));
    assertFalse(hold.brake());
    var coast =
        view(
            Optional.empty(),
            new DriverGuidance.Advice(fixed, 12, DriverGuidance.Action.COAST, Optional.of(fixed)),
            false);
    assertEquals("drive.bossbar.coast-limit", coast.titleKey());
    assertEquals("36", coast.values().get("limit_kmh"));
    var moving = new DriverGuidance.Target(DriverGuidance.TargetKind.MOVING_LIMIT, 90, 0);
    var following =
        view(
            Optional.empty(),
            new DriverGuidance.Advice(moving, 10, DriverGuidance.Action.COAST, Optional.empty()),
            false);
    assertEquals("drive.bossbar.cbtc-coast", following.titleKey());
    assertEquals("90", following.values().get("distance"));
    assertFalse(following.brake());
  }

  /** OFL 过 003 后下一次完整巡检才会定位到 004。不能补一段虚构里程，也不能藏掉已生效的限速。 */
  @Test
  void cautionRemainsVisibleUntilTheNextSampleWithoutReusingAnExpiredLocation() {
    long[] tick = {0};
    double[] distance = {0};
    var preview = new DriverSignalPreview(() -> distance[0], () -> tick[0]);
    preview.update(9, 1.2, 0.3, 5, 40);
    preview.observe(OptionalLong.of(188), 12);
    preview.approachingWindow(6);
    preview.caution(10);
    var green =
        new DriverDirective(SignalAspect.PROCEED, null, 22, 22, true, OptionalLong.empty(), null);
    var yellow =
        new DriverDirective(
            SignalAspect.PROCEED_WITH_CAUTION, null, 10, 10, true, OptionalLong.of(182), null);
    var unknown =
        new DriverGuidance.Advice(
            new DriverGuidance.Target(DriverGuidance.TargetKind.CLEAR, Double.NaN, 22),
            22,
            DriverGuidance.Action.RUN,
            Optional.empty());
    assertTrue(preview.pendingCautionBps(green).isEmpty());
    distance[0] = 6.1;
    tick[0] = 14;
    assertTrue(preview.next(green).isEmpty());
    var waiting = unknown.withCautionStatus(green, preview);
    assertTrue(waiting.nextSignal().isEmpty());
    assertTrue(waiting.prepare());
    assertFalse(waiting.brake());
    assertEquals(22, waiting.suggestedBps());
    var bar = view(Optional.empty(), waiting, false);
    assertEquals("drive.bossbar.caution-pending", bar.titleKey());
    assertEquals(Map.of("limit_kmh", "36"), bar.values());
    assertTrue(bar.suggestedKmh().isEmpty());
    var active = view(Optional.empty(), unknown.withCautionStatus(yellow, preview), false);
    assertEquals("drive.bossbar.current-limit", active.titleKey());
    assertEquals("36", active.values().get("limit_kmh"));
    var stop = advice(DriverGuidance.TargetKind.STOP_SIGNAL, 20, 0, 4, true);
    assertEquals(stop, stop.withCautionStatus(green, preview));
    // MLU → KON 实测第 21 tick 先刷新 HUD，随后才完成新取样。
    tick[0] = 21;
    assertTrue(preview.needsSample(20));
    assertEquals(waiting, unknown.withCautionStatus(green, preview));
    preview.observe(OptionalLong.empty(), 12);
    assertEquals(unknown, unknown.withCautionStatus(green, preview));
    preview.observe(OptionalLong.of(188), 12);
    preview.approachingWindow(6);
    preview.caution(10);
    distance[0] += 7;
    tick[0] += 41;
    assertEquals(unknown, unknown.withCautionStatus(green, preview));
  }

  @Test
  @DisplayName("前方畅通：绿色满格，写允许速度与建议速度")
  void clear() {
    DriverBossBarView view =
        view(
            Optional.empty(),
            advice(DriverGuidance.TargetKind.CLEAR, Double.NaN, 20.0, 19.5, false),
            false);
    assertEquals("drive.bossbar.clear", view.titleKey());
    assertEquals(Map.of("limit_kmh", "72"), view.values());
    assertEquals(OptionalInt.of(70), view.suggestedKmh());
    assertEquals(DriverBossBarView.Tone.GREEN, view.tone());
    assertEquals(1.0, view.progress(), 1.0e-9);
  }

  @Test
  @DisplayName("停车信号：红色，进度按距离，提示开始制动")
  void stopSignal() {
    DriverBossBarView view =
        view(
            Optional.empty(),
            advice(DriverGuidance.TargetKind.STOP_SIGNAL, 120.0, 0.0, 11.4, true),
            false);
    assertEquals("drive.bossbar.stop-signal", view.titleKey());
    assertEquals(Map.of("distance", "120"), view.values());
    assertTrue(view.brake());
    assertEquals(DriverBossBarView.Tone.RED, view.tone());
    assertEquals(0.3, view.progress(), 1.0e-9);
  }

  @Test
  @DisplayName("前方限速：黄色，写目标限速与距离")
  void speedLimit() {
    DriverBossBarView view =
        view(
            Optional.empty(),
            advice(DriverGuidance.TargetKind.SPEED_LIMIT, 280.0, 12.5, 18.0, false),
            false);
    assertEquals("drive.bossbar.limit", view.titleKey());
    assertEquals(Map.of("limit_kmh", "45", "distance", "280"), view.values());
    assertEquals(DriverBossBarView.Tone.YELLOW, view.tone());
  }

  @Test
  @DisplayName("ATO：不给建议速度，畅通时写下一站")
  void ato() {
    DriverBossBarView approach =
        view(
            Optional.empty(),
            advice(DriverGuidance.TargetKind.STATION, 160.0, 0.0, 15.0, false),
            true);
    assertEquals("drive.bossbar.station-approach", approach.titleKey());
    assertTrue(approach.ato());
    assertTrue(approach.suggestedKmh().isEmpty());

    DriverBossBarView clear =
        view(
            Optional.empty(),
            advice(DriverGuidance.TargetKind.CLEAR, Double.NaN, 0.0, 0.0, false),
            true);
    assertEquals("drive.bossbar.ato-clear", clear.titleKey());
    assertEquals(Map.of("station", "人民广场"), clear.values());
  }

  @Test
  @DisplayName("还没收到行车许可：白色提示")
  void noDirective() {
    DriverBossBarView view =
        DriverBossBarView.of(
            Optional.empty(),
            advice(DriverGuidance.TargetKind.CLEAR, Double.NaN, 0.0, 0.0, false),
            OptionalLong.empty(),
            0L,
            false,
            false,
            true,
            "",
            400.0);
    assertEquals("drive.bossbar.no-signal", view.titleKey());
  }

  @Test
  @DisplayName("停站中显示停站阶段，进度是剩余停站时间")
  void dwell() {
    DriverStationHint.Hint hint =
        new DriverStationHint.Hint(
            DriverStationHint.Kind.DWELL, "", Map.of("station", "人民广场", "seconds", "18"));
    DriverBossBarView view =
        DriverBossBarView.of(
            Optional.of(hint),
            advice(DriverGuidance.TargetKind.CLEAR, Double.NaN, 0.0, 0.0, false),
            OptionalLong.of(800L),
            360L,
            false,
            true,
            true,
            "人民广场",
            400.0);
    assertEquals("drive.bossbar.station.dwell", view.titleKey());
    assertEquals(0.45, view.progress(), 1.0e-9);
    assertFalse(view.brake());
  }

  @Test
  @DisplayName("停妥待开门：键名带站台侧")
  void openDoors() {
    DriverStationHint.Hint hint =
        new DriverStationHint.Hint(
            DriverStationHint.Kind.OPEN_DOORS, "left", Map.of("station", "人民广场"));
    DriverBossBarView view =
        view(
            Optional.of(hint),
            advice(DriverGuidance.TargetKind.CLEAR, Double.NaN, 0.0, 0.0, false),
            false);
    assertEquals("drive.bossbar.station.open-doors.left", view.titleKey());
    assertEquals(DriverBossBarView.Tone.BLUE, view.tone());
  }

  @Test
  @DisplayName("停稳时建议 0 不显示")
  void hideZeroSuggestionWhenStopped() {
    DriverBossBarView view =
        DriverBossBarView.of(
            Optional.empty(),
            advice(DriverGuidance.TargetKind.STOP_SIGNAL, 0.0, 0.0, 0.0, false),
            OptionalLong.empty(),
            0L,
            false,
            true,
            true,
            "",
            400.0);
    assertTrue(view.suggestedKmh().isEmpty());
  }

  @Test
  @DisplayName("停车信号就在车头处：写就地停车")
  void stopHere() {
    DriverBossBarView view =
        view(
            Optional.empty(),
            advice(DriverGuidance.TargetKind.STOP_SIGNAL, 0.0, 0.0, 0.0, false),
            false);
    assertEquals("drive.bossbar.stop-signal-here", view.titleKey());
  }

  @Test
  @DisplayName("折返换端：提前告知写第几节；计时中进度是剩余时间")
  void cabChange() {
    assertTrue(
        DriverBossBarView.cabChange(
                org.fetarute.fetaruteTCAddon.drive.driver.CabChange.Stage.IDLE, 1, -1L, 30L)
            .isEmpty());
    DriverBossBarView announced =
        DriverBossBarView.cabChange(
                org.fetarute.fetaruteTCAddon.drive.driver.CabChange.Stage.ANNOUNCED, 6, -1L, 30L)
            .orElseThrow();
    assertEquals("drive.bossbar.cab-change.announced", announced.titleKey());
    assertEquals(Map.of("car", "6"), announced.values());
    DriverBossBarView active =
        DriverBossBarView.cabChange(
                org.fetarute.fetaruteTCAddon.drive.driver.CabChange.Stage.ACTIVE, 6, 12L, 30L)
            .orElseThrow();
    assertEquals("drive.bossbar.cab-change.active", active.titleKey());
    assertEquals(0.4, active.progress(), 1.0e-9);
  }

  @Test
  void possibleStopIsYellowAndSeparateFromAnActualStopSignal() {
    var target = new DriverGuidance.Target(DriverGuidance.TargetKind.STOP_RISK, 43, 0);
    var coast =
        view(
            Optional.empty(),
            new DriverGuidance.Advice(target, 4, DriverGuidance.Action.COAST, Optional.of(target)),
            false);
    assertEquals("drive.bossbar.stop-risk-coast", coast.titleKey());
    assertEquals("43", coast.values().get("distance"));
    assertFalse(coast.brake());
    var braking = view(Optional.empty(), advice(target.kind(), 15, 0, 4, true), false);
    assertEquals("drive.bossbar.stop-risk", braking.titleKey());
    assertTrue(braking.brake());
  }
}
