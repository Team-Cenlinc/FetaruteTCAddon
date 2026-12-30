package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.Random;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.junit.jupiter.api.Test;

/** 仅注入数值和可手动推进的执行器，能确定性地复现后台停摆与突停。 */
class ShadowReplayTest {
  private ShadowFrame.Train train(int id, double head, double speed) {
    return new ShadowFrame.Train(
        "T" + id,
        List.of(new UUID(id, 1), new UUID(id, 2)),
        new ShadowFrame.Service(
            java.util.Optional.empty(),
            java.util.Optional.empty(),
            java.util.Optional.empty(),
            java.util.Optional.empty()),
        "R",
        new UUID(0, id),
        1,
        head,
        head - 10,
        speed,
        2,
        4,
        SignalAspect.PROCEED);
  }

  private ShadowFrame frame(long tick, ShadowFrame.Train... trains) {
    return new ShadowFrame(tick, tick * 1_000_000, 640, 2, 8, List.of(trains));
  }

  @Test
  void sameEdgeAcrossDifferentRoutesUsesNearestRearAndNoFutureCredit() {
    var follower = train(1, 200, 20);
    var front = train(2, 250, 0);
    var result = frame(4, follower, train(3, 560, 15), front).evaluate().predictions();
    assertTrue(result.getFirst().leader().isEmpty());
    assertEquals("T3", result.get(1).leader().orElseThrow());
    var p = result.getLast();
    assertEquals("T2", p.leader().orElseThrow());
    assertEquals(240 - 8 - 0.16, p.limit(), 1e-8);
    assertEquals(31, p.remaining());
    assertEquals(SignalAspect.STOP, p.aspect());
    // 同一距离，固定回放必须把停车界限收至车头，旁路对照仍保留实际间距。
    var fixed = frame(4, follower, front).replay(follower, p.leader(), front.tail(), 500);
    assertEquals(SignalAspect.STOP, fixed.aspect());
    assertEquals(500, fixed.fixedEnd().orElseThrow());
    assertEquals(follower.head(), fixed.limit());
    assertEquals(0, fixed.remaining());
    assertEquals(0, fixed.speedCap().orElseThrow());
    assertEquals(p, frame(5, train(2, 250, 30), follower).evaluate().predictions().getLast());
    assertEquals(SignalAspect.PROCEED, follower.fixed());
    assertEquals(
        SignalAspect.STOP,
        frame(6, train(4, 638, 10)).evaluate().predictions().getFirst().aspect());
  }

  @Test
  void syntheticLoadsGiveIdenticalSyncAndAsyncResults() {
    for (int count : List.of(100, 300)) {
      List<ShadowFrame.Train> trains = new ArrayList<>();
      for (int i = 1; i <= count; i++) {
        trains.add(train(i, i * 20.0, i % 20));
      }
      Collections.shuffle(trains, new Random(42));
      var frame = new ShadowFrame(1, 0, 6400, 2, 8, trains);
      var sync = new ShadowReplay(Runnable::run);
      Queue<Runnable> queue = new ArrayDeque<>();
      var async = new ShadowReplay(queue::add);
      sync.offer(frame);
      sync.poll(1);
      async.offer(frame);
      async.poll(1);
      assertTrue(async.latest(1).isEmpty());
      queue.remove().run();
      async.poll(2);
      var results = async.latest(2).orElseThrow().predictions();
      assertEquals(count, results.size());
      assertEquals(sync.latest(1).orElseThrow().predictions(), results);
      assertEquals(sync.firstDifference(), async.firstDifference());
      assertTrue(async.differences() > 0);
      assertTrue(async.latest(ShadowFrame.MAX_AGE_NANOS).isEmpty());
    }
  }

  @Test
  void stallOnlyKeepsLatestAndInvalidationPreventsPublication() {
    Queue<Runnable> queue = new ArrayDeque<>();
    var replay = new ShadowReplay(queue::add);
    for (int i = 1; i <= 10; i++) {
      replay.offer(frame(i, train(1, 100 + i, 1)));
    }
    assertEquals(1, queue.size());
    assertEquals(8, replay.discarded());
    queue.remove().run();
    replay.poll(11_000_000);
    assertTrue(replay.latest(11_000_000).isEmpty());
    assertTrue(replay.firstDifference().isEmpty());
    assertEquals(0, replay.accepted());
    replay.invalidate();
    queue.remove().run();
    replay.poll(20_000_000);
    assertTrue(replay.latest(20_000_000).isEmpty());
    assertThrows(IllegalArgumentException.class, () -> replay.offer(frame(8)));
    replay.offer(frame(11, train(1, 110, 1)));
    queue.remove().run();
    replay.poll(500_000_000);
    assertEquals(11, replay.discarded());
    assertEquals(0, replay.accepted());
  }

  @Test
  void emptyFramesWithdrawAdviceWithoutCountingOrScheduling() {
    Queue<Runnable> queue = new ArrayDeque<>();
    var replay = new ShadowReplay(queue::add);
    replay.offer(frame(1, train(1, 100, 0), train(2, 150, 0)));
    queue.remove().run();
    replay.poll(2_000_000);
    assertTrue(replay.latest(2_000_000).isPresent());
    replay.offer(frame(2, train(1, 100, 0)));
    assertTrue(replay.latest(2_000_000).isEmpty());
    replay.offer(frame(3));
    queue.remove().run();
    replay.poll(4_000_000);
    assertTrue(queue.isEmpty());
    assertTrue(replay.latest(4_000_000).isEmpty());
    assertEquals(1, replay.empty());
    assertEquals(1, replay.accepted());
    assertEquals(2, replay.trains());
    assertEquals(1, replay.pairs());
  }

  @Test
  void changedServiceWhileComputingNeverPublishes() {
    var replay = new ShadowReplay(Runnable::run);
    replay.offer(frame(1, train(1, 610, 20)));
    replay.poll(2_000_000, () -> false);
    assertTrue(replay.latest(2_000_000).isEmpty());
    assertTrue(replay.firstDifference().isEmpty());
    assertEquals(1, replay.discarded());
    assertEquals(0, replay.accepted());
  }

  @Test
  void overlapRejectsOnlyTheAffectedFrame() {
    var replay = new ShadowReplay(Runnable::run);
    replay.offer(frame(1, train(1, 40, 0), train(2, 45, 0)));
    replay.poll(1_000_000);
    assertTrue(replay.failure().isPresent());
    assertEquals(1, replay.discarded());
    replay.offer(frame(2, train(1, 40, 0), train(2, 60, 0)));
    replay.poll(2_000_000);
    assertTrue(replay.failure().isEmpty());
    assertEquals(1, replay.accepted());
  }

  private boolean continuous(ShadowFrame.Train a, ShadowFrame.Train b) {
    return TrainObservations.continuous(a, b, 200_000_000L);
  }

  @Test
  void rejectRenameReverseTeleportAndConsistChanges() {
    var a = train(1, 40, 2);
    assertTrue(continuous(a, train(1, 41, 2)));
    assertFalse(continuous(a, train(1, 39, 2)));
    assertFalse(continuous(a, train(1, 440, 2)));
    assertFalse(
        continuous(
            a,
            new ShadowFrame.Train(
                "other", a.cars(), a.service(), "R", a.route(), 1, 40, 30, 2, 2, 4, a.fixed())));
    assertFalse(
        continuous(
            a,
            new ShadowFrame.Train(
                a.name(),
                List.of(a.headId(), UUID.randomUUID(), a.cars().getLast()),
                a.service(),
                "R",
                a.route(),
                1,
                40,
                30,
                2,
                2,
                4,
                a.fixed())));
  }
}
