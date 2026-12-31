package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.MovementAuthorizationToken;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeStopState;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeTrainHandle;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.SpeedLimitRamp.Tightening;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ClaimRole;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.DirectedTraversalContext.DirectedEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ExpandedPathPlan;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.MovementPlanSnapshot;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyClaim;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyDecision;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyRequest;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.RearGuardWindow;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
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
    return plan(train, List.of(a, b, c), 1);
  }

  /** 真实前向路径可覆盖整个区间，当前申请只取前几条边。 */
  private MovementPlanSnapshot plan(ShadowFrame.Train train, List<NodeId> path, int count) {
    var directed = new ArrayList<DirectedEdge>();
    var required = new ArrayList<OccupancyResource>();
    required.add(OccupancyResource.forNode(path.getFirst()));
    for (int i = 1; i < path.size(); i++) {
      var from = path.get(i - 1);
      var to = path.get(i);
      var id = EdgeId.undirected(from, to);
      directed.add(new DirectedEdge(id, from, to));
      if (i <= count) {
        required.add(OccupancyResource.forEdge(id));
        required.add(OccupancyResource.forNode(to));
      }
    }
    return new MovementPlanSnapshot(
        train.name(),
        Optional.of(RouteId.of(train.routeCode())),
        train.routeIndex(),
        Optional.of(path.getFirst()),
        Optional.of(path.getFirst()),
        Optional.of(path.getFirst()),
        Optional.of(path.get(1)),
        new ExpandedPathPlan(path, directed, Map.of(), Map.of()),
        required,
        12,
        5,
        "window");
  }

  private MovementAuthorizationToken grant(NodeId end, List<OccupancyResource> hard) {
    return new MovementAuthorizationToken(
            "T1", 4, Instant.EPOCH, a, c, Optional.of(end), 1, hard, SignalAspect.PROCEED)
        .activate("C");
  }

  private ShadowFrame.Result observed(long tick, double head, SignalAspect signal) {
    var item = train(1, head, signal);
    var replay = new FixedReplay(ends, (name, now) -> Optional.of(grant(b, resources)));
    replay.capture(item, plan(item), Instant.EPOCH);
    return new ShadowFrame(
            tick, tick * 50_000_000L, 640, 2, 8, List.of(item), Optional.of(replay.snapshot()))
        .evaluate();
  }

  private TrainObservations.Budget at(long tick) {
    return new TrainObservations.Budget(tick * 50_000_000L, () -> tick * 50_000_000L);
  }

  private OccupancyRequest hard(String name, List<OccupancyResource> hard) {
    return new OccupancyRequest(name, Optional.empty(), Instant.EPOCH, hard, Map.of());
  }

  /** 无论外车先取得占用，还是在读版本之后才取得，都不能跨版本显示旧的推演建议。 */
  @Test
  void supervisionNeverChangesClaimsAndRejectsStaleOrForeignOwners() {
    var manager = SimpleOccupancyManager.forReplay(List.of(), List.of());
    var guard = new TickSupervision(manager, section, ends);
    long empty = guard.begin(manager);
    var result = observed(1, 100, SignalAspect.PROCEED);
    assertThrows(IllegalArgumentException.class, () -> guard.check(empty, result, at(1)));
    assertTrue(manager.acquire(hard("T2", resources)).allowed());
    assertThrows(IllegalArgumentException.class, () -> guard.check(empty, result, at(1)));
    assertThrows(
        IllegalArgumentException.class, () -> guard.check(guard.begin(manager), result, at(1)));
    assertEquals(1, guard.stats().conflicts());
    manager.releaseByTrain("T2");
    assertTrue(manager.acquire(hard("T1", resources)).allowed());
    long version = guard.begin(manager);
    var claims = manager.snapshotClaims();
    guard.check(version, result, at(1));
    assertEquals(claims, manager.snapshotClaims());
    assertEquals(version, manager.version());
    assertTrue(guard.current(manager, 50_000_000L));
    assertFalse(guard.current(manager, 450_000_000L));
    manager.releaseByTrain("T1");
    assertFalse(guard.current(manager, 60_000_000L));
    assertTrue(manager.acquire(hard("T2", resources)).allowed());
    assertThrows(
        IllegalArgumentException.class,
        () -> guard.check(guard.begin(manager), observed(2, 100.5, SignalAspect.STOP), at(2)));
    assertEquals(0, guard.stats().consecutive());
    assertEquals(1, guard.stats().interruptions());
  }

  /** 区间出口附近只有旁路计算出 STOP 时，不能把车头前移记成固定信号停车或越过准行终点。 */
  @Test
  void shadowStopMotionIsReportedSeparately() {
    var manager = SimpleOccupancyManager.forReplay(List.of(hard("T1", resources)), List.of());
    var guard = new TickSupervision(manager, section, ends);
    var first = observed(1, 309, SignalAspect.PROCEED);
    assertEquals(SignalAspect.STOP, first.predictions().getFirst().aspect());
    guard.check(manager.version(), first, at(1));
    guard.check(manager.version(), observed(2, 309.5, SignalAspect.PROCEED), at(2));
    assertEquals(1, guard.stats().afterShadowStop());
    assertEquals(0, guard.stats().afterFixedStop());
    assertEquals(0, guard.stats().overruns());
  }

  /** 相邻两帧才核对旧终点。长间隔、缺帧、重启和预算中断均不得沿用旧建议。 */
  @Test
  void supervisionTracksPreviousStopWithoutBridgingGapsOrRestarts() {
    var manager = SimpleOccupancyManager.forReplay(List.of(hard("T1", resources)), List.of());
    var guard = new TickSupervision(manager, section, ends);
    long v = guard.begin(manager);
    guard.check(v, observed(1, 100, SignalAspect.STOP), at(1));
    guard.check(v, observed(2, 100.5, SignalAspect.STOP), at(2));
    assertEquals(2, guard.stats().consecutive());
    assertEquals(0, guard.stats().overruns());
    assertEquals(1, guard.stats().afterFixedStop());
    assertEquals(0, guard.stats().afterShadowStop());
    assertEquals(2, guard.stats().braking());
    guard.check(v, observed(4, 101, SignalAspect.STOP), at(4));
    assertEquals(1, guard.stats().consecutive());
    assertEquals(0, guard.stats().overruns());
    assertEquals(1, guard.stats().afterFixedStop());
    assertEquals(0, guard.stats().afterShadowStop());
    var restarted = SimpleOccupancyManager.forReplay(List.of(hard("T1", resources)), List.of());
    assertFalse(guard.current(restarted, 200_000_000L));
    assertThrows(IllegalStateException.class, () -> guard.begin(restarted));
    var expired = new TrainObservations.Budget(0, () -> 250_000_000L);
    assertThrows(
        TrainObservations.BudgetExceeded.class,
        () -> guard.check(v, observed(5, 101.5, SignalAspect.STOP), expired));
    assertFalse(guard.current(manager, 250_000_000L));
    assertThrows(
        IllegalArgumentException.class,
        () -> guard.check(v, observed(6, 102, SignalAspect.STOP), at(14)));
  }

  /** 从第三帧才允许点名。只下发点名后的本帧速度，断帧后即使重新满足连续条件也不恢复。 */
  @Test
  void trialRequiresFreshConsecutiveSameConsistAndNeverRearms() {
    var manager = SimpleOccupancyManager.forReplay(List.of(hard("T1", resources)), List.of());
    var guard = new TickSupervision(manager, section, ends);
    long v = manager.version();
    for (int i = 1; i <= 3; i++) {
      guard.check(v, observed(i, 100, SignalAspect.PROCEED), at(i));
      assertEquals(i == 3, guard.candidate("T1", i).isPresent());
    }
    assertTrue(guard.candidate("t1", 3).isEmpty());
    assertTrue(guard.candidate("T1", 4).isEmpty());
    var token = Optional.of(grant(b, resources));
    var group = new BrakeTrial.Target(mock(RuntimeTrainHandle.class), token.orElseThrow());
    var train = guard.candidate("T1", 3).orElseThrow().train();
    var trial = new BrakeTrial(group, train, 3, 150000000L);
    var stale = new BrakeTrial(group, train, 3, 150000000L);
    var replaced = new BrakeTrial(group, train, 3, 150000000L);
    var revoked = new BrakeTrial(group, train, 3, 150000000L);
    var next = observed(4, 100.5, SignalAspect.PROCEED);
    guard.check(v, next, at(4));
    stale.advance(guard, 4, 300000000L, token, (bound, cap) -> fail());
    replaced.advance(
        guard, 4, next.sampledAt(), Optional.of(grant(b, resources)), (bound, cap) -> fail());
    revoked.advance(guard, 4, next.sampledAt(), token, (bound, cap) -> Tightening.UNAVAILABLE);
    assertFalse(stale.active());
    assertFalse(replaced.active());
    assertEquals("authority", replaced.state());
    assertFalse(revoked.active());
    trial.advance(
        guard,
        4,
        next.sampledAt(),
        token,
        (bound, cap) -> {
          assertSame(group, bound);
          assertEquals(next.predictions().getFirst().speedCap().orElseThrow(), cap);
          return Tightening.LOWERED;
        });
    assertTrue(trial.active());
    guard.check(v, observed(5, 101, SignalAspect.STOP), at(5));
    trial.advance(guard, 5, 250000000L, token, (bound, cap) -> fail());
    assertFalse(trial.active());
    guard.check(v, observed(6, 101, SignalAspect.PROCEED), at(6));
    trial.advance(guard, 6, 300000000L, token, (bound, cap) -> fail());
    assertEquals(1, trial.writes());
    assertEquals(v, manager.version());
  }

  /** 封闭试验有独立时限，长时间无须降低限速也不能无限保留控制入口。 */
  @Test
  void trialExpiresEvenWithPerfectFrames() {
    var manager = SimpleOccupancyManager.forReplay(List.of(hard("T1", resources)), List.of());
    var guard = new TickSupervision(manager, section, ends);
    var token = Optional.of(grant(b, resources));
    var group = new BrakeTrial.Target(mock(RuntimeTrainHandle.class), token.orElseThrow());
    for (int tick = 1; tick <= 3; tick++) {
      guard.check(manager.version(), observed(tick, 100, SignalAspect.PROCEED), at(tick));
    }
    var trial =
        new BrakeTrial(group, guard.candidate("T1", 3).orElseThrow().train(), 3, 150000000L);
    for (int tick = 4; tick <= 203; tick++) {
      var sample = observed(tick, 100 + (tick - 3) * 0.5, SignalAspect.PROCEED);
      guard.check(manager.version(), sample, at(tick));
      trial.advance(guard, tick, sample.sampledAt(), token, (bound, cap) -> Tightening.UNCHANGED);
      assertEquals(tick < 203, trial.active());
    }
    assertEquals("timeout", trial.state());
    assertEquals(0, trial.writes());
  }

  /** 逐 tick 主线程路径不创建后台任务，拒绝的占用帧不算通过，空场不保留上轮建议。 */
  @Test
  void supervisionPublishesOnlyCheckedFramesAndRequiresFreshBaseline() {
    var manager = SimpleOccupancyManager.forReplay(List.of(hard("T1", resources)), List.of());
    var guard = new TickSupervision(manager, section, ends);
    var replay = new ShadowReplay(task -> fail());
    var item = train(1, 100, SignalAspect.PROCEED);
    var fixed = new FixedReplay(ends, (name, now) -> Optional.of(grant(b, resources)));
    fixed.capture(item, plan(item), Instant.EPOCH);
    for (int i = 1; i <= 5; i++) {
      long time = (i >= 3 ? i + 2 : i) * 50000000L;
      var frame = new ShadowFrame(i, time, 640, 2, 8, List.of(item), Optional.of(fixed.snapshot()));
      assertTrue(
          replay.supervise(
              frame, guard, manager.version(), new TrainObservations.Budget(time, () -> time)));
      assertEquals(i == 5, guard.candidate("T1", i).isPresent());
    }
    assertEquals(5, replay.accepted());
    assertFalse(
        replay.supervise(
            new ShadowFrame(6, 400000000L, 640, 2, 8, List.of()), guard, manager.version(), at(8)));
    assertEquals(0, guard.stats().consecutive());
    manager.releaseByTrain("T1");
    var rejected =
        new ShadowFrame(7, 450000000L, 640, 2, 8, List.of(item), Optional.of(fixed.snapshot()));
    assertThrows(
        IllegalArgumentException.class,
        () -> replay.supervise(rejected, guard, manager.version(), at(9)));
    assertEquals(5, replay.accepted());
    assertTrue(replay.latest(450000000L).isEmpty());
  }

  /** 长前车与同边停车后车只产生观察结果，不能因为同处一条边给后车补发授权。 */
  @Test
  void supervisionDoesNotUpgradeStoppedFollowerOrDropLongLeader() {
    var manager = SimpleOccupancyManager.forReplay(List.of(), List.of());
    var guard = new TickSupervision(manager, section, ends);
    var t = train(1, 270, SignalAspect.STOP);
    var front =
        new ShadowFrame.Train(
            t.name(),
            t.cars(),
            t.service(),
            t.routeCode(),
            t.route(),
            1,
            270,
            174,
            0,
            0,
            4,
            SignalAspect.STOP);
    var rear = train(2, 100, SignalAspect.STOP);
    var replay = new FixedReplay(ends, (name, now) -> fail("STOP 不应查询可执行令牌"));
    replay.capture(front, plan(front), Instant.EPOCH);
    replay.capture(rear, plan(rear), Instant.EPOCH);
    var result =
        new ShadowFrame(
                1, 50000000L, 640, 2, 8, List.of(rear, front), Optional.of(replay.snapshot()))
            .evaluate();
    guard.check(guard.begin(manager), result, at(1));
    assertEquals(1, guard.stats().consecutive());
    assertEquals(1, guard.stats().braking());
    assertEquals(100, result.predictions().getLast().limit());
    assertTrue(manager.snapshotClaims().isEmpty());
    var noFixed = new ShadowFrame(2, 100000000L, 640, 2, 8, List.of(rear, front)).evaluate();
    assertThrows(
        IllegalArgumentException.class, () -> guard.check(guard.begin(manager), noFixed, at(2)));
    assertEquals(0, guard.stats().consecutive());
  }

  /** 车头已过分边点，但尾部恰在该点时前一条边仍须检查。 */
  @Test
  void supervisionIncludesTailExactlyAtEdgeBoundary() {
    var manager =
        SimpleOccupancyManager.forReplay(List.of(hard("other", List.of(edge))), List.of());
    var guard = new TickSupervision(manager, section, ends);
    var v = guard.begin(manager);
    assertThrows(
        IllegalArgumentException.class,
        () -> guard.check(v, observed(1, 320.25, SignalAspect.STOP), at(1)));
    guard.check(v, observed(2, 320.26, SignalAspect.STOP), at(2));
    assertEquals(1, guard.stats().conflicts());
    assertEquals(1, guard.stats().consecutive());
    assertEquals(v, manager.version());
  }

  @Test
  void reusesOnlyIdenticalPlanAndLiveGrantAndAlwaysChecksCurrentHead() {
    var current = new AtomicReference<>(grant(b, resources));
    var replay = new FixedReplay(ends, (name, now) -> Optional.ofNullable(current.get()));
    var train = train(1, 100, SignalAspect.PROCEED);
    var plan = plan(train);
    replay.capture(train, plan, Instant.EPOCH);
    var first = replay.snapshot();
    assertEquals(310.25, first.end(train, 640));
    replay.reset();
    replay.capture(train, plan, Instant.EPOCH);
    var next = replay.snapshot();
    assertSame(first, next);
    assertThrows(
        IllegalArgumentException.class, () -> next.end(train(1, 311, SignalAspect.PROCEED), 640));
    replay.reset();
    current.set(grant(b, resources));
    replay.capture(train, plan, Instant.EPOCH);
    assertNotSame(next, replay.snapshot());
    var replaced = replay.snapshot().evidence().get(train.headId());
    assertNotSame(next.evidence().get(train.headId()), replaced);
    replay.reset();
    replay.capture(train, plan(train), Instant.EPOCH);
    assertNotSame(replaced, replay.snapshot().evidence().get(train.headId()));
    replay.reset();
    assertTrue(replay.snapshot().evidence().isEmpty());
    assertTrue(next.evidence().containsKey(train.headId()));
    current.set(null);
    assertThrows(IllegalArgumentException.class, () -> replay.capture(train, plan, Instant.EPOCH));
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

  private final OccupancyResource edge = OccupancyResource.forEdge(ab);
  private final Map<OccupancyResource, List<OccupancyClaim>> ledger = new HashMap<>();
  private final AtomicReference<RuntimeStopState> stop = new AtomicReference<>();
  private final SectionPlan section =
      new SectionPlan(
          List.of(
              new SignRailNode(
                  a, NodeType.STATION, new Vector(), Optional.empty(), Optional.empty()),
              new SignRailNode(
                  b, NodeType.AUTO_BLOCK, new Vector(), Optional.empty(), Optional.empty()),
              new SignRailNode(
                  c, NodeType.STATION, new Vector(), Optional.empty(), Optional.empty())),
          List.of(ab, bc),
          Map.of(new UUID(0, 1), "R"),
          Set.of(),
          640);
  private boolean inhibited;
  private final WaitComparison.Source source =
      new WaitComparison.Source(
          section,
          ends,
          4,
          name -> inhibited,
          name -> Optional.ofNullable(stop.get()),
          resource -> ledger.getOrDefault(resource, List.of()));
  private final MovementAuthorizationToken authorization = grant(b, resources);
  private final FixedReplay compare =
      new FixedReplay(ends, (name, now) -> Optional.of(authorization), Optional.of(source));

  private OccupancyClaim owned(OccupancyResource resource, String owner) {
    var claim =
        new OccupancyClaim(
            resource, owner, Optional.empty(), Instant.EPOCH, Duration.ZERO, Optional.empty());
    ledger.put(resource, List.of(claim));
    return claim;
  }

  private void block(OccupancyClaim... claims) {
    stop.set(
        RuntimeStopState.occupancyHold(
            "T2",
            "BLOCKED_BY_OCCUPANCY",
            new OccupancyDecision(false, Instant.EPOCH, SignalAspect.STOP, List.of(claims)),
            Instant.EPOCH));
  }

  private ShadowFrame.Train car(int id, double head, double span, double speed, String ticket) {
    var train = train(id, head, id == 1 ? SignalAspect.PROCEED : SignalAspect.STOP);
    return new ShadowFrame.Train(
        train.name(),
        train.cars(),
        new ShadowFrame.Service(
            Optional.of(ticket), Optional.empty(), train.service().uid(), Optional.empty()),
        train.routeCode(),
        train.route(),
        1,
        head,
        head - span,
        speed,
        1,
        1,
        train.fixed());
  }

  private ShadowFrame pair(long tick, long millis, double frontTail) {
    return pair(tick, millis, frontTail, "duty2");
  }

  private ShadowFrame pair(long tick, long millis, double frontTail, String ticket) {
    var leader = car(1, frontTail + 64, 64, 10, "duty1");
    var follower = car(2, 100, 64, 0, ticket);
    compare.reset();
    for (var train : List.of(leader, follower)) {
      compare.capture(train, plan(train), Instant.EPOCH);
    }
    return new ShadowFrame(
        tick,
        millis * 1_000_000L,
        640,
        2,
        8,
        List.of(follower, leader),
        Optional.of(compare.snapshot()));
  }

  private void accept(ShadowReplay replay, ShadowFrame batch) {
    replay.offer(batch);
    replay.poll(batch.sampledAt() + 1, () -> compare.current(Instant.EPOCH, budget));
  }

  /** 逐 tick 试用按真实时间计算可提前起步窗口，超时、跳帧和断样都不能补算。 */
  @Test
  void pilotComparesEveryTickButNeverBridgesAStall() {
    var replay = new ShadowReplay(task -> fail(), true, true);
    var totals = replay.comparison().orElseThrow();
    block(owned(edge, "T1"));
    var first = pair(1, 50, 120).evaluate();
    totals.accept(first);
    totals.accept(pair(2, 100, 120.5).evaluate());
    assertEquals(.05, totals.all.potential());
    assertEquals(.05, totals.longFront.potential());
    totals.accept(pair(3, 250, 121).evaluate());
    totals.accept(pair(5, 300, 121.5).evaluate());
    assertEquals(.05, totals.all.seconds());
    totals.resetContinuity();
    totals.accept(pair(6, 350, 122).evaluate());
    assertEquals(.05, totals.all.seconds());
    assertEquals(SignalAspect.STOP, first.predictions().getLast().aspect());
  }

  /** 只在固定账本核验成功后计入同边跟驰、长编组和净距。拒绝帧不影响已采集的计数。 */
  @Test
  void sharedEdgeCoverageIsAtomicAndReadOnly() {
    var manager = SimpleOccupancyManager.forReplay(List.of(), List.of());
    var guard = new TickSupervision(manager, section, ends);
    var version = manager.version();
    var leader = car(2, 200, 64, 0, "front");
    var follower = car(3, 110, 10, 0, "rear");
    var fixed = new FixedReplay(ends, (name, now) -> fail());
    fixed.capture(leader, plan(leader), Instant.EPOCH);
    fixed.capture(follower, plan(follower), Instant.EPOCH);
    var frame =
        new ShadowFrame(
            1, 50000000L, 640, 2, 8, List.of(follower, leader), Optional.of(fixed.snapshot()));
    var replay = new ShadowReplay(task -> fail(), true, true);
    assertTrue(replay.supervise(frame, guard, version, at(1)));
    var accepted = guard.coverage();
    assertEquals(1, accepted.sharedEdges());
    assertEquals(1, accepted.longConsists());
    assertEquals(26, accepted.minimumGap().orElseThrow());
    assertEquals(version, manager.version());
    assertTrue(manager.snapshotClaims().isEmpty());
    assertTrue(manager.acquire(hard("another", resources)).allowed());
    assertThrows(
        IllegalArgumentException.class, () -> guard.check(version, frame.evaluate(), at(1)));
    assertEquals(accepted, guard.coverage());
    assertFalse(guard.current(manager, 50000000L));
  }

  /** 允许的毫米级投影回摆不应重复计算同一次出清。 */
  @Test
  void tailJitterDoesNotDoubleCount() {
    var manager = SimpleOccupancyManager.forReplay(List.of(), List.of());
    var guard = new TickSupervision(manager, section, ends);
    for (int tick = 1; tick <= 4; tick++) {
      guard.check(
          manager.version(),
          observed(tick, tick % 2 == 0 ? 320.253 : 320.25, SignalAspect.STOP),
          at(tick));
    }
    assertEquals(1, guard.coverage().tailCrossings());
  }

  /** 车尾压线不出清，跨帧中断也不能补记一次越界。 */
  @Test
  void countRearClearanceOnlyAfterTheBoundary() {
    var manager = SimpleOccupancyManager.forReplay(List.of(), List.of());
    var guard = new TickSupervision(manager, section, ends);
    var version = manager.version();
    guard.check(version, observed(1, 320, SignalAspect.STOP), at(1));
    guard.check(version, observed(2, 320.25, SignalAspect.STOP), at(2));
    assertEquals(0, guard.coverage().tailCrossings());
    guard.check(version, observed(3, 320.5, SignalAspect.STOP), at(3));
    assertEquals(1, guard.coverage().tailCrossings());
    guard.interrupt();
    guard.check(version, observed(4, 320.25, SignalAspect.STOP), at(4));
    guard.check(version, observed(6, 320.5, SignalAspect.STOP), at(6));
    assertEquals(1, guard.coverage().tailCrossings());
    assertEquals(3, guard.coverage().longest());
  }

  @Test
  void compareKeepsFixedStopAndAccumulatesOnlyWhenBothEndsHaveRoom() {
    block(owned(edge, "T1"), owned(OccupancyResource.forNode(b), "T1"));
    var replay = new ShadowReplay(Runnable::run, true);
    var stats = replay.comparison().orElseThrow();
    accept(replay, pair(4, 0, 105));
    accept(replay, pair(8, 200, 107));
    assertEquals(0, stats.all.potential());
    accept(replay, pair(12, 425, 109));
    var result = replay.latest(425_000_001).orElseThrow();
    var rear = result.predictions().getLast();
    assertEquals(SignalAspect.STOP, rear.aspect());
    assertEquals(100, rear.limit());
    assertEquals(0, rear.speedCap().orElseThrow());
    assertEquals(0, replay.differences());
    assertEquals(.425, stats.all.seconds());
    assertEquals(.225, stats.all.potential());
    assertEquals(.225, stats.longFront.potential());
    assertEquals(.225, stats.longRear.potential());
    assertEquals(0, stats.unknownSeconds());
    assertTrue(new ShadowReplay(Runnable::run).comparison().isEmpty());
  }

  /** 展开路径一直到 C，但实际申请只到 B。更远的边仍有同车实占时，不能沿用旧停因。 */
  @Test
  void rejectsBlockerBeyondCurrentMovementWindow() {
    var rear = car(2, 100, 16, 0, "duty2");
    var future = owned(OccupancyResource.forEdge(bc), "T1");
    block(future);
    assertTrue(source.capture(rear, plan(rear), Instant.EPOCH).isEmpty());
    block(owned(edge, "T1"), future);
    assertTrue(source.capture(rear, plan(rear), Instant.EPOCH).isEmpty());
  }

  /** 等待和禁动状态由不同链路维护。禁动生效时不计收益，也不接收已经计算好的旧样本。 */
  @Test
  void independentInhibitorExcludesWaitAndRejectsPendingFrame() {
    block(owned(edge, "T1"));
    var replay = new ShadowReplay(Runnable::run, true);
    var stats = replay.comparison().orElseThrow();
    accept(replay, pair(4, 0, 150));
    var pending = pair(8, 200, 152);
    replay.offer(pending);
    inhibited = true;
    replay.poll(pending.sampledAt() + 1, () -> compare.current(Instant.EPOCH, budget));
    assertEquals(1, replay.discarded());
    accept(replay, pair(12, 400, 154));
    accept(replay, pair(16, 600, 156));
    assertEquals(.2, stats.unknownSeconds());
    assertEquals(0, stats.all.seconds());
    assertEquals(0, stats.all.potential());
    inhibited = false;
    accept(replay, pair(20, 800, 158));
    accept(replay, pair(24, 1000, 160));
    assertEquals(.2, stats.all.potential());
  }

  @Test
  void mixedOwnersConflictsEndpointHoldsAndStaleClaimsAreNotSavings() {
    var rear = car(2, 100, 16, 0, "duty2");
    var front = owned(edge, "T1");
    for (var resource :
        List.of(
            OccupancyResource.forNode(a),
            OccupancyResource.forNode(c),
            OccupancyResource.forConflict("gate"))) {
      block(front, owned(resource, "T1"));
      assertTrue(source.capture(rear, plan(rear), Instant.EPOCH).isEmpty());
    }
    block(owned(OccupancyResource.forNode(b), "T1"));
    assertTrue(source.capture(rear, plan(rear), Instant.EPOCH).isEmpty());
    block(front, owned(OccupancyResource.forNode(b), "Other"));
    var replay = new ShadowReplay(Runnable::run, true);
    accept(replay, pair(4, 0, 150));
    accept(replay, pair(8, 200, 152));
    var stats = replay.comparison().orElseThrow();
    assertEquals(.2, stats.unknownSeconds());
    assertEquals(0, stats.all.seconds());
    stop.set(RuntimeStopState.stopContextMissing("T2", Instant.EPOCH));
    assertTrue(source.capture(rear, plan(rear), Instant.EPOCH).isEmpty());
    block(front);
    assertTrue(source.capture(car(2, 100, 16, 0.1, "duty2"), plan(rear), Instant.EPOCH).isEmpty());
    replay.offer(pair(12, 400, 154));
    ledger.put(
        edge,
        List.of(
            new OccupancyClaim(
                edge,
                "T1",
                Optional.empty(),
                Instant.EPOCH.plusSeconds(1),
                Duration.ZERO,
                Optional.empty())));
    assertFalse(compare.current(Instant.EPOCH.plusSeconds(1), budget));
    owned(edge, "T1~a");
    replay.poll(400_000_001L, () -> compare.current(Instant.EPOCH, budget));
    assertTrue(replay.latest(400_000_001L).isEmpty());
    assertEquals(1, replay.discarded());
    assertEquals(0, stats.all.potential());
  }

  /** 后台只能使用投递时封存的事实。领取时按真实停因重新核对，拒绝旧结果。 */
  @Test
  void backgroundHasNoLiveCallbacksAndRechecksStopLifecycleAtAcceptance() {
    block(owned(edge, "T1"));
    var frame = pair(4, 0, 150);
    var tasks = new java.util.ArrayDeque<Runnable>();
    var replay = new ShadowReplay(tasks::add, true);
    replay.offer(frame);
    stop.set(RuntimeStopState.stopContextMissing("T2", Instant.EPOCH.plusMillis(1)));
    ledger.clear();
    tasks.remove().run();
    assertTrue(frame.evaluate().waits().values().iterator().next().room());
    replay.poll(1, () -> compare.current(Instant.EPOCH.plusMillis(1), budget));
    assertEquals(1, replay.discarded());
    assertEquals(0, replay.comparison().orElseThrow().all.seconds());
    assertTrue(replay.latest(1).isEmpty());
  }

  @Test
  void noBackfillAcrossLostFramesStaleResultsTicketChangeOrNewStop() {
    var claim = owned(edge, "T1");
    block(claim);
    var replay = new ShadowReplay(Runnable::run, true);
    var stats = replay.comparison().orElseThrow();
    accept(replay, pair(4, 0, 150));
    accept(replay, pair(12, 300, 151));
    accept(replay, pair(16, 700, 152));
    accept(replay, pair(20, 900, 153, "next"));
    block(claim);
    accept(replay, pair(24, 1100, 154, "next"));
    replay.invalidate();
    accept(replay, pair(28, 1300, 155, "next"));
    replay.offer(pair(32, 1500, 156, "next"));
    replay.poll(1_900_000_000L);
    assertEquals(0, stats.all.seconds());
    assertEquals(0, stats.all.potential());
    assertEquals(1, replay.discarded());
  }

  /** DS 备份的 WSD 1 到 JBS 1 里程。仅模拟 107 至 142 格这一条边还在前车后窗内的等待， 不附加节点、调度轮询或下游站台。保护跨度是试验参数，不是真实编组记录。 */
  @Test
  void longConsistsOnWsdToJbsReleaseTheSameEdgeAtLaterProgressPoints() {
    int[] lengths = {45, 32, 30, 35, 24, 26, 28, 28, 24, 33, 33};
    int[] positions = new int[lengths.length + 1];
    for (int i = 0; i < lengths.length; i++) {
      positions[i + 1] = positions[i] + lengths[i];
    }
    assertEquals(338, positions[lengths.length]);
    var path = new ArrayList<NodeId>();
    path.add(NodeId.of("SURC:S:WSD:1"));
    for (int i = 10; i >= 1; i--) {
      path.add(NodeId.of(String.format(java.util.Locale.ROOT, "SURC:JBS:WSD:1:%03d", i)));
    }
    path.add(NodeId.of("SURC:S:JBS:1"));
    var nodes = new ArrayList<RailNode>();
    var edges = new ArrayList<EdgeId>();
    var distances = new HashMap<EdgeId, Double>();
    for (int i = 0; i < path.size(); i++) {
      var type = i == 0 || i == lengths.length ? NodeType.STATION : NodeType.WAYPOINT;
      nodes.add(
          new SignRailNode(path.get(i), type, new Vector(), Optional.empty(), Optional.empty()));
      if (i > 0) {
        var id = EdgeId.undirected(path.get(i - 1), path.get(i));
        edges.add(id);
        distances.put(id, (double) positions[i]);
      }
    }
    var ds = new SectionPlan(nodes, edges, Map.of(), Set.of(), 338);
    var evidence =
        new WaitComparison.Source(
            ds,
            distances,
            4,
            name -> false,
            name -> Optional.ofNullable(stop.get()),
            resource -> ledger.getOrDefault(resource, List.of()));
    var grant = new AtomicReference<MovementAuthorizationToken>();
    var lane =
        new FixedReplay(
            distances, (name, now) -> Optional.ofNullable(grant.get()), Optional.of(evidence));
    var rear = car(2, 96, 64, 0, "duty2");
    var rearPlan = plan(rear, path.subList(2, path.size()), 2);
    var protectedEdge = OccupancyResource.forEdge(edges.get(3));
    var claim =
        new OccupancyClaim(
            protectedEdge,
            "T1",
            Optional.of(RouteId.of("R")),
            Instant.EPOCH,
            Duration.ZERO,
            Optional.empty(),
            ClaimRole.PROTECTIVE_RETAIN);
    ledger.put(protectedEdge, List.of(claim));
    stop.set(
        RuntimeStopState.occupancyHold(
            "T2",
            "PROTECTIVE_RETAIN_HOLD",
            new OccupancyDecision(false, Instant.EPOCH, SignalAspect.STOP, List.of(claim)),
            Instant.EPOCH));
    for (int span : List.of(32, 64, 96)) {
      var replay = new ShadowReplay(Runnable::run, true);
      var stats = replay.comparison().orElseThrow();
      int at = 0;
      for (int i = 0; i < 70; i++) {
        int head = 194 + 2 * i;
        while (positions[at + 1] <= head) {
          at++;
        }
        int progress = at;
        int retained =
            RearGuardWindow.retainedEdges(at, back -> lengths[progress - 1 - back], span, 1);
        if (at - retained > 3) {
          break;
        }
        var front = car(1, head, span, 10, "duty1");
        var frontPlan = plan(front, path.subList(at, path.size()), 1);
        grant.set(
            new MovementAuthorizationToken(
                    "T1",
                    4,
                    Instant.EPOCH,
                    path.get(at),
                    path.getLast(),
                    Optional.of(path.get(at + 1)),
                    1,
                    frontPlan.movementRequiredResources(),
                    SignalAspect.PROCEED)
                .activate(path.getLast().value()));
        Instant now = Instant.EPOCH.plusMillis(i * 200L);
        lane.reset();
        lane.capture(front, frontPlan, now);
        lane.capture(rear, rearPlan, now);
        var frame =
            new ShadowFrame(
                4L * (i + 1),
                i * 200_000_000L,
                338,
                2,
                8,
                List.of(front, rear),
                Optional.of(lane.snapshot()));
        replay.offer(frame);
        replay.poll(frame.sampledAt() + 1, () -> lane.current(now, budget));
      }
      assertEquals(0, replay.discarded());
      assertEquals(0, stats.unknownSeconds());
      assertEquals(
          switch (span) {
            case 32 -> 220;
            case 64 -> 248;
            default -> 272;
          },
          positions[at]);
      double fixed =
          switch (span) {
            case 32 -> 2.4;
            case 64 -> 5.2;
            default -> 7.6;
          };
      assertEquals(fixed, stats.all.seconds());
      assertEquals(span == 96 ? 7.2 : fixed, stats.all.potential());
      assertEquals(span >= 64 ? fixed : 0, stats.longFront.seconds());
    }
  }
}
