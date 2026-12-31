package org.fetarute.fetaruteTCAddon.drive.hud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.UUID;
import org.bukkit.configuration.MemoryConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverDirective;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverStationStop;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.SectionIndication;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.drive.DriveConfig;
import org.fetarute.fetaruteTCAddon.drive.cab.CabConfig;
import org.fetarute.fetaruteTCAddon.drive.cab.CabSystems;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverDoorSide;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverGuidanceConfig;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverLink;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverSchedule;
import org.fetarute.fetaruteTCAddon.drive.dynamics.DriveMode;
import org.fetarute.fetaruteTCAddon.drive.dynamics.DriveParams;
import org.fetarute.fetaruteTCAddon.drive.dynamics.Notch;
import org.fetarute.fetaruteTCAddon.drive.energy.SuperCapacitor;
import org.fetarute.fetaruteTCAddon.drive.energy.SuperCapacitorConfig;
import org.fetarute.fetaruteTCAddon.drive.seat.SeatBinding;
import org.fetarute.fetaruteTCAddon.drive.session.DriveSession;
import org.fetarute.fetaruteTCAddon.drive.setup.PowerSupply;
import org.fetarute.fetaruteTCAddon.drive.setup.SetupTimings;
import org.fetarute.fetaruteTCAddon.drive.setup.TrainSetup;
import org.junit.jupiter.api.Test;

class DriveSidebarRowsTest {

  private static DriveSession session(CabSystems cab) {
    MemoryConfiguration section = new MemoryConfiguration();
    section.set("level", cab.enabled() ? "simulation" : "standard");
    List<ItemStack> hotbar = new ArrayList<>();
    for (int i = 0; i < Notch.SLOT_COUNT; i++) {
      hotbar.add(mock(ItemStack.class));
    }
    return new DriveSession(
        UUID.randomUUID(),
        "Steve",
        new SeatBinding("T1", 0, 0),
        new DriveParams(DriveMode.MU, 1.0, 1.0, 22.0, 0.5),
        DriveConfig.from(section, message -> {}),
        hotbar,
        new TrainSetup(PowerSupply.PTG5, SetupTimings.defaults()),
        cab);
  }

  private static DriveSidebarRows.Row row(List<DriveSidebarRows.Row> rows, String label) {
    return rows.stream()
        .filter(row -> ("drive.sidebar.label." + label).equals(row.labelKey()))
        .findFirst()
        .orElseThrow(() -> new AssertionError("没有 " + label));
  }

  @Test
  void previewSharesGuidanceWithSidebarAndNeverReplacesCurrentPermission() {
    DriveSession session = session(CabSystems.disabled());
    double[] distance = {0};
    long[] clock = {1};
    DriverLink link =
        new DriverLink(UUID.randomUUID(), "T1", null, () -> distance[0], () -> clock[0]);
    session.attachDriverLink(link);
    link.acceptDirective(
        new DriverDirective(SignalAspect.PROCEED, null, 22, 22, true, OptionalLong.empty(), null));
    var preview = link.signalPreview();
    preview.update(18, 1, 0, 5, 40);
    preview.observe(OptionalLong.of(250), 12);
    preview.approachingWindow(90);
    preview.caution(10);
    for (int travel : List.of(0, 12, 60)) {
      distance[0] = travel;
      var advice = session.updateGuidance(DriverGuidanceConfig.defaults()).orElseThrow();
      var rows = DriveSidebarRows.build(session, clock[0], false, false, advice.nextSignal());
      assertEquals("drive.sidebar.value.signal.proceed", row(rows, "current-signal").valueKey());
      assertEquals("79", row(rows, "current-signal").values().get("limit_kmh"));
      assertEquals("drive.sidebar.value.signal.caution", row(rows, "next-signal").valueKey());
      assertEquals("36", row(rows, "next-signal").values().get("limit_kmh"));
      assertEquals(
          String.valueOf(90 - travel), row(rows, "change-distance").values().get("distance"));
      var boss =
          DriverBossBarView.of(
              Optional.empty(), advice, OptionalLong.empty(), 0, false, true, false, "", 400);
      assertEquals("drive.bossbar.caution", boss.titleKey());
      assertEquals(
          row(rows, "change-distance").values().get("distance"), boss.values().get("distance"));
    }
    assertTrue(session.cueSnapshot(null).brakeAdvice());
    distance[0] = 91;
    var advice = session.updateGuidance(DriverGuidanceConfig.defaults()).orElseThrow();
    assertTrue(advice.nextSignal().isEmpty());
    var unknown =
        DriverBossBarView.of(
            Optional.empty(), advice, OptionalLong.empty(), 0, false, true, false, "", 400);
    assertEquals("drive.bossbar.unconfirmed", unknown.titleKey());
    clock[0] += 41;
    var rows = DriveSidebarRows.build(session, clock[0], false);
    assertEquals("drive.sidebar.value.signal.none", row(rows, "current-signal").valueKey());
    assertEquals("drive.sidebar.value.signal.unknown", row(rows, "next-signal").valueKey());
    link.enterAto();
    assertTrue(
        DriveSidebarRows.build(session, clock[0], false).stream()
            .noneMatch(r -> r.labelKey().endsWith("next-signal")));
  }

  @Test
  void displayedCautionWithStopAuthorityShowsTheRemainingStopDistance() {
    DriveSession session = session(CabSystems.disabled());
    session.resetSpeed(5.0);
    DriverLink link = new DriverLink(UUID.randomUUID(), "T1", null, () -> 0, () -> 1);
    session.attachDriverLink(link);
    link.acceptDirective(
        new DriverDirective(
            SignalAspect.STOP,
            null,
            0,
            10,
            false,
            OptionalLong.of(65),
            null,
            SignalAspect.CAUTION));
    var advice = session.updateGuidance(DriverGuidanceConfig.defaults()).orElseThrow();
    var rows = DriveSidebarRows.build(session, 1, false, false, advice.nextSignal());
    assertEquals("drive.sidebar.value.signal.caution", row(rows, "current-signal").valueKey());
    assertEquals("drive.sidebar.value.signal.stop-ahead", row(rows, "next-signal").valueKey());
    assertEquals("64", row(rows, "stop-distance").values().get("distance"));
    assertTrue(advice.suggestedBps() > 0, "尚有停车距离时，Boss 栏不能直接显示建议 0");
  }

  @Test
  void standardShowsOnlyTheDoorsBecauseOneOffStepsLiveInTheActionBar() {
    List<DriveSidebarRows.Row> rows =
        DriveSidebarRows.build(session(CabSystems.disabled()), 0, false);

    assertEquals(1, rows.size());
    assertEquals("drive.sidebar.value.doors.closed", row(rows, "doors").valueKey());
  }

  @Test
  void simulationAddsAirAndVigilance() {
    CabSystems cab = CabSystems.simulation(CabConfig.defaults(), true, 600, false, 0);
    List<DriveSidebarRows.Row> rows = DriveSidebarRows.build(session(cab), 0, false);

    assertEquals(3, rows.size());
    DriveSidebarRows.Row air = row(rows, "air");
    assertEquals("drive.sidebar.value.air.warn", air.valueKey());
    assertEquals(Map.of("mr", "600", "bc", "0", "pump", ""), air.values());
    assertEquals("drive.sidebar.value.vigilance.stopped", row(rows, "vigilance").valueKey());
  }

  @Test
  void aRunningCompressorIsMarkedOnTheAirRow() {
    CabSystems cab = CabSystems.simulation(CabConfig.defaults(), false, 300, false, 0);
    cab.tick(1, 0.05, true, 0, true, true);

    List<DriveSidebarRows.Row> rows = DriveSidebarRows.build(session(cab), 1, false);

    assertEquals("↑", row(rows, "air").values().get("pump"));
    assertTrue(row(rows, "air").valueKey().endsWith(".low"));
  }

  @Test
  void theStationRowShowsTheNextStationThenTheStopMarkThenTheStopPhase() {
    DriveSession session = session(CabSystems.disabled());
    double[] odometer = {0.0};
    DriverLink link = new DriverLink(UUID.randomUUID(), "T1", null, () -> odometer[0], () -> 0L);
    session.attachDriverLink(link);
    link.setTargetLabel("测试站");

    DriveSidebarRows.Row next = row(DriveSidebarRows.build(session, 0, false), "next-station");
    assertEquals("drive.sidebar.value.text", next.valueKey());
    assertEquals("测试站", next.values().get("text"));

    link.updateApproach(
        NodeId.of("OP:S:STA:1"), "station", OptionalDouble.of(50.0), Instant.EPOCH, 10.0);
    DriveSidebarRows.Row mark = row(DriveSidebarRows.build(session, 0, false), "stop-mark");
    assertEquals("drive.sidebar.value.stop.approach", mark.valueKey());
    assertEquals("60", mark.values().get("distance"));

    DriverStationStop stop =
        new DriverStationStop(
            NodeId.of("OP:S:STA:1"), "测试站", UUID.randomUUID(), new Vector(), null, false, true);
    link.beginStationStop(stop);
    link.setRequiredDoorSide(DriverDoorSide.LEFT);
    stop.markStopped();
    assertEquals(
        "drive.sidebar.value.stop.open-doors.left",
        row(DriveSidebarRows.build(session, 0, false), "stop").valueKey());
  }

  /** 停在人工控制区入口等信号员：信号一行下面写明怎么呼叫信号员；车上有车掌时两短铃呼叫的是车掌，改写命令。 */
  @Test
  void waitingForTheSignallerShowsHowToCall() {
    DriveSession session = session(CabSystems.disabled());
    DriverLink link = new DriverLink(UUID.randomUUID(), "T1", null, () -> 0.0, () -> 0L);
    session.attachDriverLink(link);

    assertTrue(
        DriveSidebarRows.build(session, 0, false).stream()
            .noneMatch(row -> row.labelKey().equals("drive.sidebar.label.signaller")));
    List<DriveSidebarRows.Row> rows = DriveSidebarRows.build(session, 0, true);
    assertEquals("drive.sidebar.value.signaller.waiting", row(rows, "signaller").valueKey());
    assertEquals(
        rows.indexOf(row(rows, "current-signal")) + 1,
        rows.indexOf(row(rows, "signaller")),
        "紧跟信号一行");

    link.setGuardAboard(true);
    assertEquals(
        "drive.sidebar.value.signaller.waiting-guard",
        row(DriveSidebarRows.build(session, 0, true), "signaller").valueKey());
  }

  /** 列检员在这列车上设着防护：信号一行下面写明为什么不能发车；没设时不出这一行。 */
  @Test
  void inspectorProtectionExplainsWhyTheTrainIsHeld() {
    DriveSession session = session(CabSystems.disabled());
    DriverLink link = new DriverLink(UUID.randomUUID(), "T1", null, () -> 0.0, () -> 0L);
    session.attachDriverLink(link);

    assertTrue(
        DriveSidebarRows.build(session, 0, false, false).stream()
            .noneMatch(row -> row.labelKey().equals("drive.sidebar.label.inspector")));
    List<DriveSidebarRows.Row> rows = DriveSidebarRows.build(session, 0, false, true);
    assertEquals("drive.sidebar.value.inspector.protecting", row(rows, "inspector").valueKey());
    assertEquals(
        rows.indexOf(row(rows, "current-signal")) + 1,
        rows.indexOf(row(rows, "inspector")),
        "紧跟信号一行");
  }

  /** 信号楼令越站：调度命令一行一直显示到过了那一站（越站令撤销或过站后显示层不再给站名）。 */
  @Test
  void aSkipOrderShowsAsADispatchOrderUntilTheStationIsPassed() {
    DriveSession session = session(CabSystems.disabled());
    DriverLink link = new DriverLink(UUID.randomUUID(), "T1", null, () -> 0.0, () -> 0L);
    session.attachDriverLink(link);
    assertTrue(
        DriveSidebarRows.build(session, 0, false).stream()
            .noneMatch(row -> row.labelKey().equals("drive.sidebar.label.dispatch-order")));

    link.setSkipOrder("中桥");
    List<DriveSidebarRows.Row> rows = DriveSidebarRows.build(session, 0, false);

    DriveSidebarRows.Row order = row(rows, "dispatch-order");
    assertEquals("drive.sidebar.value.dispatch-order.skip", order.valueKey());
    assertEquals(Map.of("station", "中桥"), order.values());
    assertEquals(rows.indexOf(row(rows, "current-signal")) + 1, rows.indexOf(order), "紧跟信号一行");

    link.setSkipOrder("");
    assertTrue(
        DriveSidebarRows.build(session, 0, false).stream()
            .noneMatch(row -> row.labelKey().equals("drive.sidebar.label.dispatch-order")));
  }

  @Test
  void waitingAtTheTerminalShowsStandbyAndTheNextTripInsteadOfTheFinishedTripSchedule() {
    DriveSession session = session(CabSystems.disabled());
    DriverLink link = new DriverLink(UUID.randomUUID(), "T1", null, () -> 0.0, () -> 0L);
    session.attachDriverLink(link);
    link.setTargetLabel("终点站");
    link.setSchedule(
        new DriverSchedule(true, Instant.parse("2026-10-07T08:49:35Z"), OptionalLong.of(157L)));
    link.setNextTrip(
        new org.fetarute.fetaruteTCAddon.drive.driver.DriverNextTrip(
            UUID.randomUUID(), "MT-1O-168", "绿洲农场", Instant.parse("2026-10-07T08:52:15Z")));
    link.setTurnbackPending(true);

    List<DriveSidebarRows.Row> rows = DriveSidebarRows.build(session, 0, false);
    assertEquals("drive.sidebar.value.stop.standby", row(rows, "stop").valueKey());
    assertTrue(
        rows.stream().noneMatch(r -> r.labelKey().startsWith("drive.sidebar.label.scheduled-")),
        "刚跑完那一趟的表定时刻不再显示");
    assertTrue(
        rows.stream().noneMatch(r -> r.labelKey().equals("drive.sidebar.label.next-station")));
    assertEquals("绿洲农场", row(rows, "next-trip").values().get("destination"));
  }

  @Test
  void waitingAtTheTerminalWithoutANextTripOnlySaysStandby() {
    DriveSession session = session(CabSystems.disabled());
    DriverLink link = new DriverLink(UUID.randomUUID(), "T1", null, () -> 0.0, () -> 0L);
    session.attachDriverLink(link);
    link.setTurnbackPending(true);

    assertEquals(
        "drive.sidebar.value.stop.standby-plain",
        row(DriveSidebarRows.build(session, 0, false), "stop").valueKey());
  }

  @Test
  void theScheduleRowFollowsTheStationRowWhenTheTrainRunsToATimetable() {
    DriveSession session = session(CabSystems.disabled());
    DriverLink link = new DriverLink(UUID.randomUUID(), "T1", null, () -> 0.0, () -> 0L);
    session.attachDriverLink(link);
    Instant planned = Instant.parse("2026-10-03T08:00:00Z");
    link.setSchedule(new DriverSchedule(false, planned, OptionalLong.of(95L)));

    List<DriveSidebarRows.Row> rows = DriveSidebarRows.build(session, 0, false);
    DriveSidebarRows.Row schedule = row(rows, "scheduled-arrival");

    assertEquals("drive.sidebar.value.schedule.late", schedule.valueKey());
    assertEquals(
        DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault()).format(planned),
        schedule.values().get("time"));
    assertEquals("1:35", schedule.values().get("deviation"));
    assertEquals(
        "drive.sidebar.label.next-station", rows.get(rows.indexOf(schedule) - 1).labelKey());

    link.setSchedule(new DriverSchedule(true, planned, OptionalLong.of(-20L)));
    assertEquals(
        "drive.sidebar.value.schedule.plain",
        row(DriveSidebarRows.build(session, 0, false), "scheduled-departure").valueKey());
  }

  @Test
  void supercapRowShowsPercentAndState() {
    SuperCapacitor cap = new SuperCapacitor(SuperCapacitorConfig.defaults(), 0.62);
    DriveSidebarRows.Row normal = DriveSidebarRows.supercapRow(cap);
    assertEquals("drive.sidebar.label.supercap", normal.labelKey());
    assertEquals("drive.sidebar.value.supercap.normal", normal.valueKey());
    assertEquals("62", normal.values().get("percent"));
    cap.reset(0.1);
    assertEquals("drive.sidebar.value.supercap.low", DriveSidebarRows.supercapRow(cap).valueKey());
    cap.charge(0.05);
    assertEquals(
        "drive.sidebar.value.supercap.charging", DriveSidebarRows.supercapRow(cap).valueKey());
    cap.reset(0.0);
    assertEquals(
        "drive.sidebar.value.supercap.depleted", DriveSidebarRows.supercapRow(cap).valueKey());
  }

  @Test
  void theDoorsRowShowsClosingUntilTheAnimationHasFinished() {
    DriveSession session = session(CabSystems.disabled());
    session.markDoorsClosing(40L);

    assertEquals(
        "drive.sidebar.value.doors.closing",
        row(DriveSidebarRows.build(session, 20L, false), "doors").valueKey());
    assertEquals(
        "drive.sidebar.value.doors.closed",
        row(DriveSidebarRows.build(session, 40L, false), "doors").valueKey());
  }

  /** 多模车的受电一行：当前方式，这一段要求换别的时后面跟要换成什么；单模车没有这一行。 */
  @Test
  void multiModeTrainsShowTheirPowerSupply() {
    List<org.fetarute.fetaruteTCAddon.drive.setup.PowerSupply> two =
        List.of(
            org.fetarute.fetaruteTCAddon.drive.setup.PowerSupply.PTG6,
            org.fetarute.fetaruteTCAddon.drive.setup.PowerSupply.DIESEL);

    DriveSidebarRows.Row current =
        DriveSidebarRows.powerRow(
                two,
                org.fetarute.fetaruteTCAddon.drive.setup.PowerSupply.PTG6,
                java.util.Optional.empty())
            .orElseThrow();
    DriveSidebarRows.Row pending =
        DriveSidebarRows.powerRow(
                two,
                org.fetarute.fetaruteTCAddon.drive.setup.PowerSupply.PTG6,
                java.util.Optional.of(org.fetarute.fetaruteTCAddon.drive.setup.PowerSupply.DIESEL))
            .orElseThrow();

    assertEquals("drive.sidebar.value.power.current", current.valueKey());
    assertEquals(Map.of("mode", "ptg6"), current.values());
    assertEquals("drive.sidebar.value.power.pending", pending.valueKey());
    assertEquals(Map.of("mode", "ptg6", "target", "diesel"), pending.values());
    assertTrue(
        DriveSidebarRows.powerRow(
                List.of(org.fetarute.fetaruteTCAddon.drive.setup.PowerSupply.PTG5),
                org.fetarute.fetaruteTCAddon.drive.setup.PowerSupply.PTG5,
                java.util.Optional.empty())
            .isEmpty());
  }

  @Test
  void sharedTrainShowsItsOrderAndLosesGreenOnFreeze() {
    var session = session(CabSystems.disabled());
    DriverLink link = new DriverLink(UUID.randomUUID(), "T1", null, () -> 0, () -> 1);
    session.attachDriverLink(link);
    link.acceptDirective(
        new DriverDirective(SignalAspect.PROCEED, null, 22, 22, true, OptionalLong.empty(), null));
    var permit =
        new SectionIndication(2, 3, false, Optional.of(new SectionIndication.Limit(87, 12)));
    link.observeSection(permit, () -> true);
    var rows = DriveSidebarRows.build(session, 1, false);
    assertEquals("drive.sidebar.value.cbtc.following", row(rows, "cbtc").valueKey());
    assertEquals(Map.of("position", "2", "count", "3"), row(rows, "cbtc").values());
    assertEquals("87", row(rows, "cbtc-distance").values().get("distance"));
    link.observeSection(permit, () -> false);
    var frozen = DriveSidebarRows.build(session, 1, false);
    assertEquals(
        "drive.sidebar.value.signal.cbtc-locked", row(frozen, "current-signal").valueKey());
    assertTrue(frozen.stream().noneMatch(r -> r.labelKey().endsWith("cbtc-distance")));
    var advice = session.updateGuidance(DriverGuidanceConfig.defaults()).orElseThrow();
    var boss =
        DriverBossBarView.of(
            Optional.empty(), advice, OptionalLong.empty(), 0, false, true, true, "", 400);
    assertEquals("drive.bossbar.cbtc-locked", boss.titleKey());
  }

  /** 停车后实际禁止牵引，下一信号不能再重复停车要求，跟驰解除后立即恢复原许可。 */
  @Test
  void holdingSuppressesSpeedAndDuplicateStopOnlyUntilRelease() {
    DriveSession session = session(CabSystems.disabled());
    DriverLink link = new DriverLink(UUID.randomUUID(), "T1", null, () -> 0, () -> 1);
    session.attachDriverLink(link);
    link.acceptDirective(
        new DriverDirective(
            SignalAspect.STOP,
            null,
            0,
            10,
            false,
            OptionalLong.of(65),
            null,
            SignalAspect.CAUTION));
    var guidance = DriverGuidanceConfig.defaults();
    var advice = session.updateGuidance(guidance).orElseThrow();
    var rows = DriveSidebarRows.build(session, 1, false, false, advice.nextSignal());
    assertEquals("drive.sidebar.value.signal.stop", row(rows, "current-signal").valueKey());
    assertTrue(rows.stream().noneMatch(r -> r.labelKey().endsWith("next-signal")));
    assertEquals(0, advice.suggestedBps());
    var view =
        DriverBossBarView.of(
            Optional.empty(), advice, OptionalLong.empty(), 0, false, true, true, "", 400);
    assertEquals("drive.bossbar.stop-hold", view.titleKey());
    assertTrue(view.suggestedKmh().isEmpty());
    link.acceptDirective(
        new DriverDirective(SignalAspect.PROCEED, null, 10, 10, true, OptionalLong.empty(), null));
    link.observeSection(
        new SectionIndication(2, 2, false, Optional.of(new SectionIndication.Limit(0.5, 3))),
        () -> true);
    advice = session.updateGuidance(guidance).orElseThrow();
    view =
        DriverBossBarView.of(
            Optional.empty(), advice, OptionalLong.empty(), 0, false, true, true, "", 400);
    assertEquals("drive.bossbar.cbtc-wait", view.titleKey());
    assertTrue(view.suggestedKmh().isEmpty());
    link.releaseSection();
    assertTrue(session.updateGuidance(guidance).orElseThrow().suggestedBps() > 0);
  }
}
