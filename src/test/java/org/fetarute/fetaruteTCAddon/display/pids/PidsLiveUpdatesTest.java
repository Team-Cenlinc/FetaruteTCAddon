package org.fetarute.fetaruteTCAddon.display.pids;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.PlatformResolution;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StationStopEvent;
import org.fetarute.fetaruteTCAddon.display.pids.announce.PidsPlatformChanges;
import org.junit.jupiter.api.Test;

/** 同一份旧站牌跨过进站、扣停、到站、换台和发车，覆盖多屏共读以及与后台采样交错。 */
class PidsLiveUpdatesTest {
  private static final Instant START = Instant.parse("2026-12-24T10:00:00Z");
  private static final PidsStationKey AAA = new PidsStationKey("OP", "AAA");
  private static final PidsStationKey BBB = new PidsStationKey("OP", "BBB");
  private static final String ROUTE = "OP:L1:R1";
  private static final String NODE = "OP:S:AAA:1";
  private final AtomicReference<Instant> now = new AtomicReference<>(START.plusSeconds(1));
  private final PidsPlatformChanges platforms = PidsPlatformChanges.none();
  private boolean blocked;
  private Optional<Instant> sampled = Optional.empty();
  private final PidsLiveUpdates updates =
      new PidsLiveUpdates(
          now::get,
          platforms,
          train -> blocked,
          train -> sampled,
          (station, event) ->
              Optional.of(row(event.trainName(), event.stopIndex(), PidsRow.Status.BOARDING)));

  private static PidsRow row(String train, int index, PidsRow.Status phase) {
    return new PidsRow(
        phase,
        "L1",
        ROUTE,
        "CCC",
        Optional.of("OP:CCC"),
        "1",
        START.plusSeconds(index * 10L),
        OptionalLong.empty(),
        index,
        false,
        false,
        false,
        Optional.of(train));
  }

  private StationStopEvent event(int index) {
    return new StationStopEvent("T1", Optional.empty(), ROUTE, index, 8, NODE, now.get());
  }

  @Test
  void onlyTheLeadingTrainAnnouncesApproachUntilHandover() {
    var front = row("T1", 2, PidsRow.Status.ARRIVING);
    var rear = row("T2~a", 3, PidsRow.Status.ARRIVING);
    var base = new PidsSnapshot(AAA, START, List.of(front, rear));
    assertSame(base, updates.project(base));
    updates.flush(Set.of("t2"));
    var shown = updates.project(base);
    assertEquals(PidsRow.Status.ARRIVING, shown.rows().getFirst().status());
    var following = shown.rows().getLast();
    assertEquals(PidsRow.Status.EN_ROUTE, following.status());
    assertEquals(rear.expectedAt(), following.expectedAt());
    assertTrue(updates.approachBlocked(following));
    updates.flush(Set.of("t2"));
    assertSame(shown, updates.project(base));
    updates.flush(Set.of());
    assertSame(base, updates.project(base));
    assertFalse(updates.approachBlocked(rear));
  }

  @Test
  void confirmedStopsWinOverSameTickNotifications() {
    var base = new PidsSnapshot(AAA, START, List.of(row("T1", 2, PidsRow.Status.EN_ROUTE)));
    var stop = event(2);
    now.set(stop.at().plusMillis(1));
    updates.onStationApproach("T1", ROUTE, 2, NODE, true);
    updates.onTrainHoldChanged("T1", false);
    updates.onStationArrival(stop);
    updates.flush(Set.of());
    assertEquals(PidsRow.Status.BOARDING, updates.project(base).rows().getFirst().status());
    updates.onStationDeparture(stop);
    updates.onStationArrival(stop);
    updates.flush(Set.of());
    assertTrue(updates.project(base).rows().isEmpty());
  }

  @Test
  void withdrawalWaitsForBothTheTrainAndBoardToCatchUp() {
    updates.onStationApproach("T1", ROUTE, 2, NODE, false);
    updates.flush(Set.of());
    sampled = Optional.of(START);
    var late =
        new PidsSnapshot(AAA, START.plusSeconds(2), List.of(row("T1", 2, PidsRow.Status.ARRIVING)));
    assertEquals(PidsRow.Status.EN_ROUTE, updates.project(late).rows().getFirst().status());
    sampled = Optional.of(START.plusSeconds(3));
    var current = new PidsSnapshot(AAA, START.plusSeconds(4), late.rows());
    assertSame(current, updates.project(current));
  }

  @Test
  void aNewSampleCanRetireTheSupplementaryArrivalWithoutDeparture() {
    updates.onStationArrival(event(2));
    updates.flush(Set.of());
    assertEquals(1, updates.project(new PidsSnapshot(AAA, START, List.of())).rows().size());
    sampled = Optional.of(START.plusSeconds(2));
    var newer = new PidsSnapshot(AAA, START.plusSeconds(3), List.of());
    assertSame(newer, updates.project(newer));
    sampled = Optional.of(START.plusSeconds(5));
    assertTrue(
        updates.project(new PidsSnapshot(AAA, START.plusSeconds(4), List.of())).rows().isEmpty());
  }

  @Test
  void sharedProjectionChangesWithoutResampling() {
    var base =
        new PidsSnapshot(
            AAA,
            START,
            List.of(row("t1", 2, PidsRow.Status.EN_ROUTE), row("t1", 6, PidsRow.Status.EN_ROUTE)));
    var other = new PidsSnapshot(BBB, START, List.of(row("t2", 1, PidsRow.Status.EN_ROUTE)));
    assertSame(base, updates.project(base));
    assertSame(other, updates.project(other));
    updates.onStationApproach("T1", ROUTE, 2, NODE, true);
    assertSame(base, updates.project(base), "调度路径只投递事件");
    updates.flush(Set.of());
    var approaching = updates.project(base);
    assertEquals(PidsRow.Status.ARRIVING, approaching.rows().getFirst().status());
    assertSame(approaching, updates.project(base));
    blocked = true;
    updates.onTrainHoldChanged("T1", true);
    updates.flush(Set.of());
    assertEquals(PidsRow.Status.EN_ROUTE, updates.project(base).rows().getFirst().status());
    blocked = false;
    updates.onTrainHoldChanged("T1", false);
    updates.flush(Set.of());
    assertEquals(approaching, updates.project(base));
    updates.onStationArrival(event(2));
    updates.flush(Set.of());
    assertEquals(PidsRow.Status.BOARDING, updates.project(base).rows().getFirst().status());
    assertEquals(PidsRow.Status.EN_ROUTE, updates.project(base).rows().getLast().status());
    var late =
        new PidsSnapshot(
            AAA, START.plusMillis(500), List.of(row("t1", 2, PidsRow.Status.ARRIVING)));
    assertEquals(
        PidsRow.Status.BOARDING, updates.project(late).rows().getFirst().status(), "旧后台任务不能覆盖到站");
    updates.onStationDeparture(event(2));
    updates.flush(Set.of());
    assertTrue(updates.project(late).rows().isEmpty());
    assertEquals(6, updates.project(base).rows().getFirst().stopSequence());
    assertEquals(0L, updates.revision(BBB));
    assertSame(other, updates.project(other));
  }

  @Test
  void releaseAfterSamplingAHoldResumesApproachImmediately() {
    updates.onStationApproach("T1", ROUTE, 2, NODE, true);
    blocked = true;
    updates.onTrainHoldChanged("T1", true);
    updates.flush(Set.of());
    sampled = Optional.of(START.plusSeconds(2));
    var held =
        new PidsSnapshot(AAA, START.plusSeconds(3), List.of(row("T1", 2, PidsRow.Status.EN_ROUTE)));
    assertSame(held, updates.project(held));
    blocked = false;
    now.set(START.plusSeconds(4));
    updates.onTrainHoldChanged("T1", false);
    updates.flush(Set.of());
    assertEquals(PidsRow.Status.ARRIVING, updates.project(held).rows().getFirst().status());
    updates.onStationApproach("T1", ROUTE, 2, NODE, false);
    updates.flush(Set.of());
    assertSame(held, updates.project(held));
  }

  @Test
  void releaseFollowedByWithdrawalInOneTickDoesNotReopenTheApproach() {
    var base = new PidsSnapshot(AAA, START, List.of(row("T1", 2, PidsRow.Status.EN_ROUTE)));
    updates.onStationApproach("T1", ROUTE, 2, NODE, true);
    updates.flush(Set.of());
    now.set(START.plusSeconds(2));
    updates.onTrainHoldChanged("T1", false);
    updates.onStationApproach("T1", ROUTE, 2, NODE, false);
    now.set(START.plusSeconds(3));
    updates.flush(Set.of());
    assertSame(base, updates.project(base));
  }

  @Test
  void approachCanResumeAfterALongHold() {
    updates.onStationApproach("T1", ROUTE, 2, NODE, true);
    updates.onTrainHoldChanged("T1", true);
    updates.flush(Set.of());
    now.set(START.plusSeconds(40));
    updates.flush(Set.of());
    sampled = Optional.of(now.get());
    var held = new PidsSnapshot(AAA, now.get(), List.of(row("T1", 2, PidsRow.Status.EN_ROUTE)));
    assertSame(held, updates.project(held));
    now.set(START.plusSeconds(41));
    updates.onTrainHoldChanged("T1", false);
    updates.onStationApproach("T1", ROUTE, 2, NODE, true);
    updates.flush(Set.of());
    assertEquals(PidsRow.Status.ARRIVING, updates.project(held).rows().getFirst().status());
  }

  @Test
  void sameTickUsesFinalTrackAndCoalescesChanges() {
    var base = new PidsSnapshot(AAA, START, List.of(row("T1", 2, PidsRow.Status.EN_ROUTE)));
    updates.project(base);
    String track = "OP:S:AAA:02";
    updates.onStationApproach("T1", ROUTE, 2, track, true);
    platforms.record("T1", track, "1", "2", now.get());
    updates.onPlatformResolved(
        new PlatformResolution(
            "T1",
            ROUTE,
            2,
            NodeId.of(NODE),
            Optional.of(NodeId.of(NODE)),
            NodeId.of(track),
            Optional.empty(),
            true,
            now.get().minusMillis(1)));
    updates.flush(Set.of());
    assertEquals(1L, updates.revision(AAA));
    var moved = updates.project(base).rows().getFirst();
    assertEquals(PidsRow.Status.ARRIVING, moved.status());
    assertEquals("2", moved.platform());
    assertEquals(Optional.of("1"), moved.previousPlatform());
    updates.onStationArrival(event(2));
    updates.onStationDeparture(event(2));
    updates.flush(Set.of());
    assertEquals(2L, updates.revision(AAA));
    assertTrue(updates.project(base).rows().isEmpty());
  }

  @Test
  void arrivalBeforeFirstSampleIsClearedOnRelease() {
    var empty = new PidsSnapshot(AAA, START, List.of());
    updates.onStationArrival(event(2));
    updates.flush(Set.of());
    assertEquals(PidsRow.Status.BOARDING, updates.project(empty).rows().getFirst().status());
    updates.onTrainReleased("T1", "destroyed");
    updates.flush(Set.of());
    assertTrue(updates.project(empty).rows().isEmpty());
    assertTrue(
        updates
            .project(new PidsSnapshot(AAA, START, List.of(row("T1", 2, PidsRow.Status.ARRIVING))))
            .rows()
            .isEmpty());
    var stale =
        new PidsSnapshot(AAA, START.plusSeconds(3), List.of(row("T1", 2, PidsRow.Status.ARRIVING)));
    assertTrue(updates.project(stale).rows().isEmpty(), "站牌新但旧车采样还在，不能复活旧车");
    sampled = Optional.of(START.plusSeconds(4));
    var reused = new PidsSnapshot(AAA, START.plusSeconds(5), stale.rows());
    assertSame(reused, updates.project(reused), "同名新车采用新采样");
  }

  @Test
  void aFasterSamplerCannotUndoTheBoardsHandover() {
    var row = row("T1", 2, PidsRow.Status.EN_ROUTE);
    updates.onStationApproach("T1", ROUTE, 2, NODE, true);
    updates.flush(Set.of());
    sampled = Optional.of(START.plusSeconds(2));
    var first = new PidsSnapshot(AAA, START.plusSeconds(3), List.of(row));
    assertSame(first, updates.project(first));
    sampled = Optional.of(START.plusSeconds(5));
    var late = new PidsSnapshot(AAA, START.plusSeconds(4), first.rows());
    assertSame(late, updates.project(late), "站牌已追上过进站事件，不能再闪回进站中");
  }

  @Test
  void reusedNameSurvivesAnOvertakingSampleButOlderBoardsStayHidden() {
    updates.onTrainReleased("T1", "unloaded");
    updates.flush(Set.of());
    var row = row("T1", 2, PidsRow.Status.EN_ROUTE);
    sampled = Optional.of(START.plusSeconds(3));
    var older = new PidsSnapshot(AAA, START.plusSeconds(2), List.of(row));
    assertTrue(updates.project(older).rows().isEmpty());
    sampled = Optional.of(START.plusSeconds(5));
    var next = new PidsSnapshot(AAA, START.plusSeconds(4), older.rows());
    assertSame(next, updates.project(next), "曾经读到的采样已能证明这是同名新车");
    assertTrue(updates.project(older).rows().isEmpty(), "另一块屏取回的旧站牌依然要过滤");
  }

  @Test
  void anApproachDoesNotOverrideANewerSampleOrAPassingTrain() {
    var base = new PidsSnapshot(AAA, START, List.of(row("T1", 2, PidsRow.Status.EN_ROUTE)));
    updates.onStationApproach("T1", ROUTE, 2, NODE, true);
    updates.flush(Set.of());
    assertEquals(PidsRow.Status.ARRIVING, updates.project(base).rows().getFirst().status());
    sampled = Optional.of(START.plusSeconds(2));
    var newer = new PidsSnapshot(AAA, START.plusSeconds(3), base.rows());
    assertSame(newer, updates.project(newer));
    var passing =
        new PidsRow(
            PidsRow.Status.EN_ROUTE,
            "L1",
            ROUTE,
            "CCC",
            Optional.of("OP:CCC"),
            "1",
            START.plusSeconds(60),
            OptionalLong.empty(),
            2,
            true,
            false,
            false,
            Optional.of("T1"));
    var skipped = new PidsSnapshot(AAA, START, List.of(passing));
    assertSame(skipped, updates.project(skipped));
  }

  @Test
  void periodicBoardCanRecoverWhenAnEventIsMissing() {
    var base = new PidsSnapshot(AAA, START, List.of(row("T1", 2, PidsRow.Status.EN_ROUTE)));
    updates.onStationApproach("T1", ROUTE, 2, NODE, true);
    updates.flush(Set.of());
    assertEquals(PidsRow.Status.ARRIVING, updates.project(base).rows().getFirst().status());
    now.set(START.plusSeconds(40));
    updates.flush(Set.of());
    assertSame(base, updates.project(base));
  }
}
