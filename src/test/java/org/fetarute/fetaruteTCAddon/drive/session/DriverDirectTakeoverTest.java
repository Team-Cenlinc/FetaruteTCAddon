package org.fetarute.fetaruteTCAddon.drive.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginManager;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.api.timetable.TimetableApi;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.Timetable;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableService;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableTrip;
import org.fetarute.fetaruteTCAddon.drive.DriveConfig;
import org.fetarute.fetaruteTCAddon.drive.DrivePermissions;
import org.fetarute.fetaruteTCAddon.drive.driver.CongestionProtection;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverRecovery;
import org.fetarute.fetaruteTCAddon.drive.driver.DrivingMode;
import org.fetarute.fetaruteTCAddon.drive.driver.record.DriveTaskRecord;
import org.fetarute.fetaruteTCAddon.drive.driver.record.DriveTaskRecordRepository;
import org.fetarute.fetaruteTCAddon.drive.driver.score.TaskScore;
import org.fetarute.fetaruteTCAddon.drive.driver.task.DriverTask;
import org.fetarute.fetaruteTCAddon.drive.driver.task.DriverTaskManager;
import org.fetarute.fetaruteTCAddon.drive.driver.task.TaskBoardEntries;
import org.fetarute.fetaruteTCAddon.drive.driver.task.TaskKey;
import org.fetarute.fetaruteTCAddon.drive.session.DriveSessionManager.StartOutcome;
import org.fetarute.fetaruteTCAddon.storage.StorageManager;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

@DisplayName("正式司机现场接管调度列车")
class DriverDirectTakeoverTest {
  private static final String TRAIN = "T-1";
  private static final TaskKey TRIP =
      new TaskKey(UUID.randomUUID(), "X1", LocalDate.of(2026, 10, 3));

  private final FetaruteTCAddon plugin = mock(FetaruteTCAddon.class);
  private final TimetableService timetable = mock(TimetableService.class);
  private final Player driver = player("Alice");
  private DriveSessionManager drive;

  @BeforeEach
  void setUp() {
    when(plugin.namespace()).thenReturn("fetarutetcaddon");
    when(plugin.getLocaleManager()).thenReturn(mock(LocaleManager.class));
    when(plugin.getTimetableService()).thenReturn(Optional.of(timetable));
    drive = new DriveSessionManager(plugin, DriveConfig.defaults());
    when(driver.hasPermission(DrivePermissions.DRIVER)).thenReturn(true);
  }

  private static Player player(String name) {
    Player player = mock(Player.class);
    when(player.getName()).thenReturn(name);
    when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    return player;
  }

  private void claim(Player owner, String train) {
    var row =
        new TaskBoardEntries.Row(
            TRIP,
            UUID.randomUUID(),
            "R1",
            3,
            "OP:S:STA:1",
            Instant.now(),
            false,
            false,
            train,
            true);
    assertEquals(
        DriverTaskManager.ClaimOutcome.CLAIMED,
        drive.tasks().claim(owner, row, "OP", "STA", "站", DrivingMode.ATO, true, Instant.now()));
  }

  @Test
  @DisplayName("免领任务仍要正式权限，拥堵期间暂停接班，训练专车也受保护")
  void permissionAndCongestion() {
    assertTrue(drive.takeoverRefusal(driver, TRAIN, false, false).isEmpty());
    when(driver.hasPermission(DrivePermissions.DRIVER)).thenReturn(false);
    assertEquals(
        Optional.of(StartOutcome.DRIVER_REQUIRED),
        drive.takeoverRefusal(driver, TRAIN, false, false));
    assertTrue(drive.takeoverRefusal(driver, TRAIN, true, false).isEmpty());
    when(driver.hasPermission(DrivePermissions.DRIVER)).thenReturn(true);
    DriverRecovery recovery = DriverRecovery.defaults();
    Map<String, CongestionProtection.Hold> holds = new HashMap<>();
    for (int i = 0; i < recovery.protectionHeldTrains(); i++) {
      holds.put(
          "blocked-" + i, new CongestionProtection.Hold(Duration.ofMinutes(5), Set.of(TRAIN)));
    }
    assertTrue(
        drive
            .tasks()
            .congestionProtection()
            .evaluate(holds, Set.of(TRAIN), recovery, Instant.now()));
    assertEquals(
        Optional.of(StartOutcome.PROTECTION_ACTIVE),
        drive.takeoverRefusal(driver, TRAIN, false, false));
    when(driver.hasPermission(DrivePermissions.DRIVER_ADMIN)).thenReturn(true);
    assertTrue(drive.takeoverRefusal(driver, TRAIN, false, false).isEmpty());
    assertEquals(
        Optional.of(StartOutcome.PROTECTION_ACTIVE),
        drive.takeoverRefusal(driver, TRAIN, true, false));
  }

  @Test
  @DisplayName("领过任务只能接原车，保留原 ATO 模式，其他司机和管理员都不能抢车")
  void existingClaim() {
    try (var bukkit = mockStatic(Bukkit.class)) {
      bukkit.when(Bukkit::getPluginManager).thenReturn(mock(PluginManager.class));
      claim(driver, TRAIN);
      assertEquals(
          Optional.of(StartOutcome.TASK_MISMATCH),
          drive.takeoverRefusal(driver, "T-2", false, false));
      assertTrue(drive.takeoverRefusal(driver, TRAIN, false, false).isEmpty());
      drive.tasks().onSessionStarted(driver.getUniqueId(), TRAIN, 42);
      drive.adoptTakeover(driver, mock(DriveSession.class), TRAIN);
      assertEquals(
          DrivingMode.ATO, drive.tasks().activeTaskOf(driver.getUniqueId()).orElseThrow().mode());
      Player other = player("Bob");
      when(other.hasPermission(DrivePermissions.DRIVER)).thenReturn(true);
      assertEquals(
          Optional.of(StartOutcome.RESERVED_BY_OTHER),
          drive.takeoverRefusal(other, TRAIN, false, false));
      when(other.hasPermission(DrivePermissions.DRIVER_ADMIN)).thenReturn(true);
      assertEquals(
          Optional.of(StartOutcome.RESERVED_BY_OTHER),
          drive.takeoverRefusal(other, TRAIN, false, false));
    }
  }

  private TimetableApi.TrainAssignment assign(MockedStatic<DriverTaskManager> api) {
    var current = mock(TimetableApi.TrainAssignment.class);
    when(current.timetableId()).thenReturn(TRIP.timetableId());
    when(current.tripCode()).thenReturn(TRIP.tripCode());
    when(current.serviceDate()).thenReturn(TRIP.serviceDate());
    when(current.lastStopSequence()).thenReturn(Optional.of(3));
    when(current.nextStopSequence()).thenReturn(Optional.of(4));
    TimetableApi times = mock(TimetableApi.class);
    when(times.getAssignment(TRAIN)).thenReturn(Optional.of(current));
    api.when(DriverTaskManager::timetables).thenReturn(Optional.of(times));
    return current;
  }

  @Test
  @DisplayName("车名还没写入任务也能按车次查到领取人，接续预留不会被旧任务遮住")
  void reservationBeforeTrainBinding() {
    try (var bukkit = mockStatic(Bukkit.class);
        var api = mockStatic(DriverTaskManager.class)) {
      bukkit.when(Bukkit::getPluginManager).thenReturn(mock(PluginManager.class));
      assign(api);
      Player other = player("Bob");
      claim(other, null);
      assertEquals(
          Optional.of(StartOutcome.RESERVED_BY_OTHER),
          drive.takeoverRefusal(driver, TRAIN, false, false));
      assertTrue(drive.tasks().abandon(other.getUniqueId(), "test"));
      assertTrue(drive.tasks().reserve(driver.getUniqueId(), "Alice", TRIP));
      assertTrue(drive.takeoverRefusal(driver, TRAIN, false, false).isEmpty());
      assertEquals(Optional.of("Alice"), drive.reservedBy(other.getUniqueId(), TRAIN));
    }
  }

  @Test
  @DisplayName("中途可接当前车次，终到待命时不能抢下一班的预约")
  void respectsNextReservationAtTerminal() {
    try (var api = mockStatic(DriverTaskManager.class)) {
      var current = assign(api);
      var key = nextDeparture("X2");
      assertTrue(drive.tasks().reserve(UUID.randomUUID(), "Bob", key));
      assertTrue(drive.takeoverRefusal(driver, TRAIN, false, false).isEmpty());
      when(current.nextStopSequence()).thenReturn(Optional.empty());
      assertEquals(
          Optional.of(StartOutcome.RESERVED_BY_OTHER),
          drive.takeoverRefusal(driver, TRAIN, false, false));
    }
  }

  private TaskKey nextDeparture(String code) {
    var table = mock(Timetable.class);
    when(table.id()).thenReturn(TRIP.timetableId());
    var trip = mock(TimetableTrip.class);
    when(trip.tripCode()).thenReturn(code);
    var next = new TimetableService.DueTrip(table, trip, TRIP.serviceDate(), Instant.now());
    when(timetable.nextDepartureOf(TRAIN)).thenReturn(Optional.of(next));
    return new TaskKey(TRIP.timetableId(), code, TRIP.serviceDate());
  }

  @Test
  @DisplayName("待命中换班时释放原预约，改派到他人的车次必须交还，起步同拍换班也不能抢车")
  void reassignmentWhileWaiting() {
    try (var bukkit = mockStatic(Bukkit.class);
        var api = mockStatic(DriverTaskManager.class)) {
      UUID id = driver.getUniqueId();
      bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(driver);
      var current = assign(api);
      when(current.nextStopSequence()).thenReturn(Optional.empty());
      DriveSession session = mock(DriveSession.class);
      when(session.playerId()).thenReturn(id);
      when(session.isStopped()).thenReturn(true);
      TaskKey original = nextDeparture("X2");
      assertTrue(drive.refreshContinuation(session, TRAIN, TRIP));
      assertEquals(Optional.of(original), drive.tasks().reservationOf(id));

      UUID other = UUID.randomUUID();
      TaskKey replacement = nextDeparture("X3");
      assertTrue(drive.tasks().reserve(other, "Bob", replacement));
      assertFalse(drive.refreshContinuation(session, TRAIN, TRIP));
      assertTrue(drive.tasks().reservationOf(id).isEmpty());
      assertEquals(Optional.of(replacement), drive.tasks().reservationOf(other));

      when(current.tripCode()).thenReturn(replacement.tripCode());
      when(session.isStopped()).thenReturn(false);
      assertFalse(drive.refreshContinuation(session, TRAIN, TRIP));
      assertTrue(drive.tasks().activeTaskOf(id).isEmpty());
      assertEquals(Optional.of(replacement), drive.tasks().reservationOf(other));
    }
  }

  @Test
  @DisplayName("现场接管从本站登记时刻表车次，终点结算后离座不会重复写记录")
  void adoptsAndSettlesOnce() {
    try (var bukkit = mockStatic(Bukkit.class);
        var api = mockStatic(DriverTaskManager.class)) {
      bukkit.when(Bukkit::getPluginManager).thenReturn(mock(PluginManager.class));
      UUID id = driver.getUniqueId();
      bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(driver);
      assign(api);
      var plan =
          new TimetableService.TripPlan(
              UUID.randomUUID(),
              TRIP.tripCode(),
              UUID.randomUUID(),
              "R1",
              List.of(stop(1), stop(3), stop(4)));
      when(timetable.tripPlan(TRIP.timetableId(), TRIP.tripCode(), TRIP.serviceDate()))
          .thenReturn(Optional.of(plan));
      DriveSession session = mock(DriveSession.class);
      when(session.playerId()).thenReturn(id);
      when(session.trainName()).thenReturn(TRAIN);
      assertTrue(drive.takeoverRefusal(driver, TRAIN, false, false).isEmpty());
      drive.adoptTakeover(driver, session, TRAIN);
      DriverTask task = drive.tasks().activeTaskOf(id).orElseThrow();
      assertEquals(TRIP, task.key());
      assertEquals(3, task.takeoverStopSequence());
      assertEquals(DrivingMode.MANUAL, task.mode());
      assertEquals(DriverTask.SOURCE_TAKEOVER, task.source());
      assertEquals(DriverTask.State.DRIVING, task.state());
      assertTrue(drive.recordTask(session, TaskScore::new).isEmpty());

      StorageManager storage = mock(StorageManager.class);
      StorageProvider provider = mock(StorageProvider.class);
      var records = mock(DriveTaskRecordRepository.class);
      when(plugin.getStorageManager()).thenReturn(storage);
      when(storage.isReady()).thenReturn(true);
      when(storage.provider()).thenReturn(Optional.of(provider));
      when(provider.driveTaskRecords()).thenReturn(records);
      drive.tasks().complete(id);
      assertTrue(DriveSessionManager.earnsReward(task.state(), task.source(), task.rewards()));
      assertTrue(drive.recordTask(session, TaskScore::new).isPresent());
      drive.tasks().onSessionEnded(id, DriverTask.State.ABANDONED, "left seat");
      assertTrue(drive.recordTask(session, TaskScore::new).isEmpty());
      var saved = ArgumentCaptor.forClass(DriveTaskRecord.class);
      verify(records).save(saved.capture());
      assertEquals(TRIP.tripCode(), saved.getValue().tripCode());
      assertEquals("COMPLETED", saved.getValue().state());
    }
  }

  private static TimetableService.PlannedStop stop(int sequence) {
    return new TimetableService.PlannedStop(
        sequence,
        Optional.of("STA"),
        Optional.of("OP:S:STA:1"),
        true,
        Optional.empty(),
        Optional.of(Instant.now()));
  }
}
