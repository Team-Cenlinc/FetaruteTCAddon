package org.fetarute.fetaruteTCAddon.drive.guard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverStationStop;
import org.fetarute.fetaruteTCAddon.drive.driver.task.DriverTask;
import org.fetarute.fetaruteTCAddon.drive.driver.task.TaskKey;
import org.fetarute.fetaruteTCAddon.passport.CareerProgress;
import org.junit.jupiter.api.Test;

/** 车掌值乘按车次分趟：车次换了才结算，结算时的成绩包括离站后才采完的出站监视。 */
class GuardTripTest {

  private static final TaskKey TRIP =
      new TaskKey(UUID.randomUUID(), "1023", LocalDate.of(2026, 10, 9));

  @Test
  void aTripEndsWhenTheTrainRunsAnotherTrip() {
    GuardTrip trip = new GuardTrip(TRIP, "L1-A", Instant.EPOCH);
    assertFalse(trip.endedBy(null), "没做过作业的不结算");
    trip.addStop("A", new GuardStopWork(GuardConfig.defaults()), false);
    assertFalse(trip.endedBy(TRIP));
    assertTrue(trip.endedBy(new TaskKey(TRIP.timetableId(), "1025", TRIP.serviceDate())));
    assertTrue(trip.endedBy(null), "列车不再担当车次（终到收车）");
    GuardTrip untracked = new GuardTrip(null, "", Instant.EPOCH);
    untracked.addStop("A", new GuardStopWork(GuardConfig.defaults()), false);
    assertFalse(untracked.endedBy(null));
    assertEquals(Optional.empty(), untracked.key());
  }

  /** 出站监视在离站后还要采样：结算时才折成成绩，采样不合格照样扣分。 */
  @Test
  void theScoreIsReadAtSettlement() {
    GuardTrip trip = new GuardTrip(TRIP, "L1-A", Instant.EPOCH);
    GuardStopWork work = new GuardStopWork(GuardConfig.defaults());
    trip.addStop("A", work, false);
    assertEquals(100, trip.score().evaluate(true).points());
    work.sampleDeparture(false);
    assertEquals(98, trip.score().evaluate(true).points());
  }

  @Test
  void distanceIgnoresJumps() {
    GuardTrip trip = new GuardTrip(TRIP, "", Instant.EPOCH);
    trip.addBlocks(2.5, false);
    trip.addBlocks(-1.0, false);
    trip.addBlocks(Double.NaN, false);
    assertEquals(2.5, trip.blocks(), 1e-9);
  }

  /** 同车加成：驾驶员人工驾驶时做的站与走的里程另记一份。 */
  @Test
  void crewPartIsCountedSeparately() {
    GuardTrip trip = new GuardTrip(TRIP, "", Instant.EPOCH);
    trip.addStop("A", new GuardStopWork(GuardConfig.defaults()), true);
    trip.addStop("B", new GuardStopWork(GuardConfig.defaults()), false);
    trip.addBlocks(100.0, true);
    trip.addBlocks(40.0, false);

    assertEquals(1, trip.crewStops());
    assertEquals(100.0, trip.crewBlocks(), 1e-9);
    assertEquals(140.0, trip.blocks(), 1e-9);
  }

  /** 结束原因：中途离开为放弃、被撤下为中断（都按做过的站发），连续超时、漏乘、换端没坐进车尾为未完成（不发）。 */
  @Test
  void endReasonsMapToTaskStates() {
    assertEquals(DriverTask.State.ABANDONED, GuardTrip.stateFor(GuardSession.EndReason.COMMAND));
    assertEquals(DriverTask.State.ABANDONED, GuardTrip.stateFor(GuardSession.EndReason.OFFLINE));
    assertEquals(DriverTask.State.INTERRUPTED, GuardTrip.stateFor(GuardSession.EndReason.ADMIN));
    assertEquals(
        DriverTask.State.INTERRUPTED, GuardTrip.stateFor(GuardSession.EndReason.TRAIN_GONE));
    assertEquals(DriverTask.State.FAILED, GuardTrip.stateFor(GuardSession.EndReason.TIMEOUTS));
    assertEquals(DriverTask.State.FAILED, GuardTrip.stateFor(GuardSession.EndReason.LEFT_BEHIND));
    assertEquals(DriverTask.State.FAILED, GuardTrip.stateFor(GuardSession.EndReason.CAB_CHANGE));
    assertEquals(
        DriverTask.State.INTERRUPTED,
        GuardTrip.stateFor(GuardSession.EndReason.EXAM),
        "考试没过被撤下：考试中的这一趟本来就不发");
    assertTrue(GuardTrip.rewarded(DriverTask.State.COMPLETED));
    assertTrue(GuardTrip.rewarded(DriverTask.State.ABANDONED));
    assertTrue(GuardTrip.rewarded(DriverTask.State.INTERRUPTED));
    assertFalse(GuardTrip.rewarded(DriverTask.State.FAILED));
  }

  /** 分行、联挂中途结束：普通任务算开完；设了交班站、考试与练习派的任务按中断了结（与驾驶员中途结算同一口径）。 */
  @Test
  void midTripEndsOnlyCompleteOpenEndedTasks() {
    for (GuardSession.EndReason reason :
        List.of(
            GuardSession.EndReason.SPLIT_END,
            GuardSession.EndReason.SPLIT_SWITCH,
            GuardSession.EndReason.COUPLING)) {
      assertEquals(
          DriverTask.State.COMPLETED, GuardTrip.taskStateFor(reason, -1, GuardTask.SOURCE_BOARD));
      assertEquals(
          DriverTask.State.INTERRUPTED,
          GuardTrip.taskStateFor(reason, 5, GuardTask.SOURCE_BOARD),
          "交班站在后面");
      assertEquals(
          DriverTask.State.INTERRUPTED, GuardTrip.taskStateFor(reason, -1, DriverTask.SOURCE_EXAM));
      assertEquals(
          DriverTask.State.INTERRUPTED,
          GuardTrip.taskStateFor(reason, -1, DriverTask.SOURCE_TRAINING));
    }
    assertEquals(
        DriverTask.State.COMPLETED,
        GuardTrip.taskStateFor(GuardSession.EndReason.HANDOVER, 5, DriverTask.SOURCE_EXAM),
        "到交班站交班照旧算开完");
    assertEquals(
        DriverTask.State.ABANDONED,
        GuardTrip.taskStateFor(GuardSession.EndReason.COMMAND, -1, GuardTask.SOURCE_BOARD));
  }

  /** 联挂和分行的成绩记录必须与当前车次任务一致，否则护照会把中断的区间任务计成 S 级完乘。 */
  @Test
  void interruptedIntervalDoesNotCreditGuardAchievements() {
    var trip = new GuardTrip(TRIP, "L1-A", Instant.EPOCH);
    trip.addStop("A", new GuardStopWork(GuardConfig.defaults()), false);
    GuardTask task = mock(GuardTask.class);
    when(task.key()).thenReturn(TRIP);
    when(task.state()).thenReturn(GuardTask.State.ON_DUTY);
    when(task.source()).thenReturn(GuardTask.SOURCE_BOARD);
    when(task.handoverStopSequence()).thenReturn(5);
    var duty = Optional.of(task);
    for (var reason :
        List.of(
            GuardSession.EndReason.SPLIT_END,
            GuardSession.EndReason.SPLIT_SWITCH,
            GuardSession.EndReason.COUPLING)) {
      var state = trip.settlementState(reason, duty);
      assertEquals(DriverTask.State.INTERRUPTED, state);
      assertEquals(
          CareerProgress.EMPTY, CareerProgress.EMPTY.include("GUARD", state.name(), "S", "{}"));
      assertEquals(DriverTask.State.COMPLETED, trip.settlementState(reason, Optional.empty()));
    }
    assertEquals(
        DriverTask.State.COMPLETED, trip.settlementState(GuardSession.EndReason.HANDOVER, duty));
    when(task.handoverStopSequence()).thenReturn(-1);
    when(task.source()).thenReturn(DriverTask.SOURCE_EXAM);
    assertEquals(
        DriverTask.State.INTERRUPTED, trip.settlementState(GuardSession.EndReason.COUPLING, duty));
    when(task.key()).thenReturn(new TaskKey(TRIP.timetableId(), "1025", TRIP.serviceDate()));
    assertEquals(
        DriverTask.State.COMPLETED, trip.settlementState(GuardSession.EndReason.COUPLING, duty));
  }

  /** 站结算时进队列，同一拍里下一站开始也不会丢。 */
  @Test
  void settledStopsQueueUntilDrained() {
    GuardLink link = new GuardLink(UUID.randomUUID(), "T", null, GuardConfig.defaults(), () -> 0L);
    DriverStationStop first = mock(DriverStationStop.class);
    DriverStationStop second = mock(DriverStationStop.class);
    link.beginStationStop(first);
    link.beginStationStop(second);
    List<GuardLink.Settled> drained = link.drainSettled();
    assertEquals(1, drained.size());
    assertEquals(first, drained.get(0).stop());
    assertTrue(link.drainSettled().isEmpty());
    link.settle();
    assertEquals(second, link.drainSettled().get(0).stop());
  }

  /** 越站、开门前就结束的停站不算做过作业；车门放行过、或站台代开过的才算。 */
  @Test
  void onlyWorkedStopsCount() {
    DriverStationStop stop = mock(DriverStationStop.class);
    GuardStopWork work = new GuardStopWork(GuardConfig.defaults());
    work.tick(DriverStationStop.Phase.APPROACH);
    work.tick(DriverStationStop.Phase.OPEN_DOORS);
    assertFalse(new GuardLink.Settled(stop, work).worked(), "开门前就结束");
    work.tick(DriverStationStop.Phase.DWELL);
    assertTrue(new GuardLink.Settled(stop, work).worked());
    when(stop.skipped()).thenReturn(true);
    assertFalse(new GuardLink.Settled(stop, work).worked(), "越站");
    GuardStopWork forced = new GuardStopWork(GuardConfig.defaults());
    for (long i = 0; i <= GuardConfig.defaults().openDoorsTicks(); i++) {
      forced.tick(DriverStationStop.Phase.OPEN_DOORS);
    }
    assertTrue(new GuardLink.Settled(mock(DriverStationStop.class), forced).worked(), "站台代开也算一站");
  }

  @Test
  void theRecordDetailListsEachStop() {
    GuardStopWork work = new GuardStopWork(GuardConfig.defaults());
    work.markWrongDoor();
    work.sampleClosing(true);
    GuardScore score = new GuardScore();
    score.add(GuardScore.Stop.of("A", work));
    JsonObject json =
        JsonParser.parseString(GuardRecordCodec.encode(score, 1234.56)).getAsJsonObject();
    assertEquals(GuardRecordCodec.FORMAT_VERSION, json.get("formatVersion").getAsInt());
    assertEquals(1234.6, json.get("blocks").getAsDouble(), 1e-9);
    JsonObject stop = json.getAsJsonArray("stops").get(0).getAsJsonObject();
    assertEquals("A", stop.get("station").getAsString());
    assertTrue(stop.get("wrongDoor").getAsBoolean());
    assertTrue(stop.get("closingWatch").getAsBoolean());
    assertFalse(stop.has("departureWatch"), "没采样不写");
  }
}
