package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.MovementAuthorizationToken;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.DirectedTraversalContext.DirectedEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ExpandedPathPlan;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.MovementPlanSnapshot;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.junit.jupiter.api.Test;

/** 正式目的地在 C，但当前固定授权仅到 B。验证回放能按真实里程收紧，且不会跨帧使用旧令牌。 */
class FixedReplayTest {
  private final NodeId a = NodeId.of("A"), b = NodeId.of("B"), c = NodeId.of("C");
  private final EdgeId ab = EdgeId.undirected(a, b), bc = EdgeId.undirected(b, c);
  private final List<OccupancyResource> resources =
      List.of(
          OccupancyResource.forNode(a),
          OccupancyResource.forEdge(ab),
          OccupancyResource.forNode(b));
  private final Map<EdgeId, Double> ends = Map.of(ab, 310.25, bc, 640.0);
  private final TrainObservations.Budget budget = new TrainObservations.Budget(0, () -> 0);

  private ShadowFrame.Train train(int id, double head, SignalAspect signal) {
    return new ShadowFrame.Train(
        "T" + id,
        List.of(new UUID(1, id)),
        new ShadowFrame.Service(
            Optional.empty(), Optional.empty(), Optional.of("uid" + id), Optional.empty()),
        "R",
        new UUID(0, id),
        1,
        head,
        head - 10,
        10,
        0,
        4,
        signal);
  }

  private MovementPlanSnapshot plan(ShadowFrame.Train train) {
    return new MovementPlanSnapshot(
        train.name(),
        Optional.of(RouteId.of("R")),
        1,
        Optional.of(a),
        Optional.of(a),
        Optional.of(a),
        Optional.of(b),
        new ExpandedPathPlan(
            List.of(a, b, c),
            List.of(new DirectedEdge(ab, a, b), new DirectedEdge(bc, b, c)),
            Map.of(),
            Map.of()),
        resources,
        12,
        5,
        "window");
  }

  private MovementAuthorizationToken grant(NodeId end, List<OccupancyResource> hard) {
    return new MovementAuthorizationToken(
            "T1", 4, Instant.EPOCH, a, c, Optional.of(end), 1, hard, SignalAspect.PROCEED)
        .activate("C");
  }

  @Test
  void replayUsesHeldEndInsteadOfDestinationAndRechecksOwnership() {
    var current = new AtomicReference<>(grant(b, resources));
    var replay = new FixedReplay(ends, (name, now) -> Optional.ofNullable(current.get()));
    var t = train(1, 100, SignalAspect.PROCEED);
    replay.capture(t, plan(t), Instant.EPOCH);
    var frame = new ShadowFrame(1, 0, 640, 2, 8, List.of(t), Optional.of(replay.snapshot()));
    var prediction = frame.evaluate().predictions().getFirst();
    assertEquals(310.25, prediction.fixedEnd().orElseThrow());
    assertEquals(306.25, prediction.limit());
    assertTrue(replay.current(Instant.EPOCH, budget));
    current.set(grant(b, resources));
    assertFalse(replay.current(Instant.EPOCH, budget));
    var worker = new ShadowReplay(Runnable::run);
    worker.offer(frame);
    worker.poll(1, () -> replay.current(Instant.EPOCH, budget));
    assertTrue(worker.latest(1).isEmpty());
    assertEquals(1, worker.discarded());
    current.set(null);
    assertThrows(IllegalArgumentException.class, () -> replay.capture(t, plan(t), Instant.EPOCH));
  }

  @Test
  void stoppedLeaderNeedsNoGrantAndStillConstrainsFollowingTrain() {
    var replay =
        new FixedReplay(
            ends,
            (name, now) -> {
              assertEquals("T1", name);
              return Optional.of(grant(b, resources));
            });
    var front = train(2, 200, SignalAspect.STOP);
    var rear = train(1, 100, SignalAspect.PROCEED);
    replay.capture(front, plan(front), Instant.EPOCH);
    replay.capture(rear, plan(rear), Instant.EPOCH);
    var batch =
        new ShadowFrame(1, 0, 640, 2, 8, List.of(rear, front), Optional.of(replay.snapshot()));
    replay.reset();
    var results = batch.evaluate().predictions();
    assertEquals(SignalAspect.STOP, results.getFirst().aspect());
    assertEquals(200, results.getFirst().limit());
    assertEquals(0, results.getFirst().speedCap().orElseThrow());
    assertEquals(186, results.getLast().limit());
    assertEquals(Optional.of("T2"), results.getLast().leader());
  }

  @Test
  void rejectsMissingBoundaryInconsistentGrantAndSignalDrift() {
    var t = train(1, 100, SignalAspect.PROCEED);
    for (var held :
        List.of(
            grant(c, resources),
            grant(b, resources.subList(0, 2)),
            grant(b, resources).retainDestination("C"))) {
      var evidence = new FixedReplay.Evidence(plan(t), Optional.of(held));
      assertThrows(IllegalArgumentException.class, () -> evidence.end(t, ends, 640));
    }
    var evidence = new FixedReplay.Evidence(plan(t), Optional.of(grant(b, resources)));
    assertThrows(IllegalArgumentException.class, () -> evidence.end(t, Map.of(), 640));
    assertThrows(
        IllegalArgumentException.class,
        () -> evidence.end(train(1, 311, SignalAspect.PROCEED), ends, 640));
    assertThrows(
        IllegalArgumentException.class,
        () -> evidence.end(train(1, 100, SignalAspect.CAUTION), ends, 640));
  }
}
