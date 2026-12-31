package org.fetarute.fetaruteTCAddon.drive.guard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverStationStop;
import org.fetarute.fetaruteTCAddon.drive.DriveConfig;
import org.fetarute.fetaruteTCAddon.drive.crew.CrewDuty;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverControlRegistry;
import org.fetarute.fetaruteTCAddon.drive.driver.task.DriverTaskManager;
import org.fetarute.fetaruteTCAddon.drive.driver.task.TaskKey;
import org.fetarute.fetaruteTCAddon.drive.inventory.ClientClock;
import org.fetarute.fetaruteTCAddon.drive.seat.CabSeatKey;
import org.fetarute.fetaruteTCAddon.drive.seat.SeatBinding;
import org.fetarute.fetaruteTCAddon.drive.sound.DriveSounds;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.MockedStatic;

/** 模拟站台收尾、折返派车与车掌离岗的不同顺序，核对发放、记录和任务终态。 */
class GuardTurnbackSettlementTest {
  private final UUID id = UUID.randomUUID();
  private final TaskKey first = new TaskKey(UUID.randomUUID(), "101", LocalDate.of(2026, 12, 26));
  private final TaskKey next = new TaskKey(first.timetableId(), "102", first.serviceDate());
  private final GuardSessionManager.DriverSide drivers = mock(GuardSessionManager.DriverSide.class);
  private final GuardLink link = new GuardLink(id, "T", null, GuardConfig.defaults(), () -> 0L);
  private final GuardSession session =
      new GuardSession(
          id,
          "Alex",
          link,
          new CabSeatKey(UUID.randomUUID(), 0),
          new SeatBinding("T", 1, 0),
          new BuzzerPress(5, 5),
          0L);
  private final DriverStationStop terminal = mock(DriverStationStop.class);
  private GuardSessionManager manager;
  private MockedStatic<Bukkit> bukkit;

  @BeforeEach
  void setUp() {
    bukkit = mockStatic(Bukkit.class);
    var events = mock(PluginManager.class);
    bukkit.when(Bukkit::getPluginManager).thenReturn(events);
    Plugin plugin = mock(Plugin.class);
    when(plugin.namespace()).thenReturn("fta");
    manager =
        new GuardSessionManager(
            plugin,
            new DriverControlRegistry(),
            new DriveSounds(),
            mock(LocaleManager.class),
            DriveConfig::defaults,
            () -> null,
            drivers,
            new ClientClock(),
            new CrewDuty());
    session.setTrip(new GuardTrip(first, "L", Instant.EPOCH));
    when(drivers.tripOf("T")).thenReturn(Optional.of(first));
    when(terminal.stationName()).thenReturn("终点");
    link.beginStationStop(terminal);
    manager.trackStop(null, session, terminal);
    link.work().orElseThrow().tick(DriverStationStop.Phase.DWELL);
  }

  @AfterEach
  void close() {
    bukkit.close();
  }

  private GuardTask startTask(boolean rewards) {
    var spec =
        new DriverTaskManager.TaskSpec(
            first,
            "L",
            "OP",
            "A",
            "起点",
            "OP:S:A:1",
            0,
            Instant.EPOCH,
            "T",
            -1,
            null,
            null,
            false,
            GuardTask.SOURCE_BOARD,
            Map.of(),
            rewards);
    GuardTask task = new GuardTask(id, "Alex", spec, Instant.EPOCH);
    task.start("T");
    session.setTask(task);
    return task;
  }

  @ParameterizedTest
  @EnumSource(
      value = GuardSession.EndReason.class,
      names = {"CAB_CHANGE", "LEFT_BEHIND", "COMMAND"})
  void changedTripBeforeNextPoll(GuardSession.EndReason reason) {
    GuardTask task = startTask(true);
    link.settle();
    when(drivers.tripOf("T")).thenReturn(Optional.of(next));
    manager.settleDuty(null, session, reason);
    assertEquals(GuardTask.State.COMPLETED, task.state());
    assertEquals(100, task.points());
    verifyFirstPaid();
  }

  @Test
  void endedStopBeforeGuardTick() {
    when(drivers.tripOf("T")).thenReturn(Optional.of(next));
    manager.settleDuty(null, session, GuardSession.EndReason.COMMAND);
    verifyFirstPaid();
  }

  @Test
  void incomingStopStillActiveAtCabChange() {
    when(terminal.active()).thenReturn(true);
    when(drivers.tripOf("T")).thenReturn(Optional.of(next));
    manager.settleDuty(null, session, GuardSession.EndReason.CAB_CHANGE);
    verifyFirstPaid();
  }

  @Test
  void replacementStopSettlesIncomingOnceAndScoresReturnSeparately() {
    when(drivers.tripOf("T")).thenReturn(Optional.of(next));
    var returning = mock(DriverStationStop.class);
    when(returning.stationName()).thenReturn("返程站");
    link.beginStationStop(returning);
    manager.trackStop(null, session, returning);
    verifyFirstPaid();
    assertEquals(Optional.of(next), session.trip().key());
    link.work().orElseThrow().tick(DriverStationStop.Phase.DWELL);
    manager.settleDuty(null, session, GuardSession.EndReason.COMMAND);
    verify(drivers, times(2)).payGuard(eq(id), eq("Alex"), argThat(r -> r.money() > 0), eq(false));
    verify(drivers, times(2)).saveRecord(any());
    verify(drivers)
        .saveRecord(
            argThat(
                r ->
                    r.tripCode().equals("102")
                        && r.state().equals("ABANDONED")
                        && r.detailJson().contains("返程站")
                        && !r.detailJson().contains("终点")));
  }

  @Test
  void sameTripCabFailureStillForfeits() {
    link.settle();
    manager.settleDuty(null, session, GuardSession.EndReason.CAB_CHANGE);
    verify(drivers).payGuard(eq(id), eq("Alex"), argThat(r -> r.empty()), eq(true));
    verify(drivers).saveRecord(argThat(r -> r.state().equals("FAILED")));
  }

  @Test
  void incomingTimeoutsStillForfeit() {
    when(drivers.tripOf("T")).thenReturn(Optional.of(next));
    manager.settleDuty(null, session, GuardSession.EndReason.TIMEOUTS);
    verify(drivers).payGuard(eq(id), eq("Alex"), argThat(r -> r.empty()), eq(true));
    verify(drivers).saveRecord(argThat(r -> r.state().equals("FAILED")));
  }

  @Test
  void noAssignmentDoesNotProveTurnback() {
    link.settle();
    when(drivers.tripOf("T")).thenReturn(Optional.empty());
    manager.settleDuty(null, session, GuardSession.EndReason.COMMAND);
    verify(drivers).saveRecord(argThat(r -> r.state().equals("ABANDONED")));
  }

  @Test
  void unfinishedSameTripStopDoesNotPay() {
    when(terminal.active()).thenReturn(true);
    manager.settleDuty(null, session, GuardSession.EndReason.COMMAND);
    verify(drivers, never()).payGuard(any(), any(), any(), anyBoolean());
    verify(drivers, never()).saveRecord(any());
  }

  @Test
  void disabledTaskRewardStaysDisabled() {
    GuardTask task = startTask(false);
    when(drivers.tripOf("T")).thenReturn(Optional.of(next));
    manager.settleDuty(null, session, GuardSession.EndReason.CAB_CHANGE);
    assertEquals(GuardTask.State.COMPLETED, task.state());
    verify(drivers).payGuard(eq(id), eq("Alex"), argThat(r -> r.empty()), eq(false));
  }

  private void verifyFirstPaid() {
    verify(drivers)
        .payGuard(eq(id), eq("Alex"), argThat(r -> r.money() > 0 && r.experience() > 0), eq(false));
    verify(drivers)
        .saveRecord(
            argThat(
                r ->
                    r.tripCode().equals("101")
                        && r.state().equals("COMPLETED")
                        && r.detailJson().contains("终点")));
  }
}
