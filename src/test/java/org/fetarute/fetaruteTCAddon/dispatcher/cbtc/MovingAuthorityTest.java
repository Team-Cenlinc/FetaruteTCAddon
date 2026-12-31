package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.SpeedLimitRamp.Tightening;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverDirective;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.CoLocationPolicy;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyRequest;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
import org.fetarute.fetaruteTCAddon.drive.DriveConfig;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverProtection;
import org.fetarute.fetaruteTCAddon.drive.dynamics.DriveDynamics;
import org.fetarute.fetaruteTCAddon.drive.dynamics.DriveMode;
import org.fetarute.fetaruteTCAddon.drive.dynamics.DriveParams;
import org.fetarute.fetaruteTCAddon.drive.dynamics.Notch;
import org.junit.jupiter.api.Test;

/** 用同一正式管理器核对附加范围、固定否决、跨边及同步写入时的失效。 */
class MovingAuthorityTest {
  private final UUID route = UUID.randomUUID();
  private final NodeId a = NodeId.of("A"), b = NodeId.of("B"), c = NodeId.of("C");
  private final EdgeId ab = EdgeId.undirected(a, b), bc = EdgeId.undirected(b, c);
  private final OccupancyResource edge = OccupancyResource.forEdge(ab);
  private final SectionPlan plan =
      new SectionPlan(
          List.of(node(a), node(b), node(c)), List.of(ab, bc), Map.of(route, "R"), Set.of(), 640);
  private final SimpleOccupancyManager manager =
      SimpleOccupancyManager.forReplay(List.of(), List.of());
  private final TickSupervision guard =
      new TickSupervision(manager, plan, Map.of(ab, 310.25, bc, 640.0));
  private final MovingAuthority ranges = guard.trackRanges(0.7);

  private static RailNode node(NodeId id) {
    return new SignRailNode(
        id, NodeType.AUTO_BLOCK, new Vector(), Optional.empty(), Optional.empty());
  }

  private ShadowFrame.Train train(int id, double head, double length) {
    return new ShadowFrame.Train(
        "T" + id,
        List.of(new UUID(1, id)),
        new ShadowFrame.Service(
            Optional.empty(), Optional.empty(), Optional.of("uid" + id), Optional.empty()),
        "R",
        route,
        1,
        head,
        head - length,
        10,
        1,
        2,
        SignalAspect.PROCEED);
  }

  private OccupancyRequest request(int id, OccupancyResource... resources) {
    return new OccupancyRequest(
        "T" + id, Optional.empty(), Instant.EPOCH, List.of(resources), Map.of());
  }

  /** 只在造数阶段模拟现场已经存在的多个实占者，随后立即恢复整边互斥。 */
  private void occupants(int count) {
    manager.setCoLocationPolicy((request, resource, claim) -> resource.equals(edge));
    try {
      for (int i = 1; i <= count; i++) {
        assertTrue(manager.acquire(request(i, edge)).allowed());
      }
    } finally {
      manager.setCoLocationPolicy(CoLocationPolicy.NONE);
    }
  }

  private static TrainObservations.Budget at(long tick) {
    return new TrainObservations.Budget(tick * 50_000_000L, () -> tick * 50_000_000L);
  }

  private ShadowFrame.Result frame(long tick, double hardEnd, ShadowFrame.Train... trains) {
    var source = new ShadowFrame(tick, at(tick).begin(), 640, 8, 24, List.of(trains));
    double ahead = 640;
    var predictions = new ArrayList<ShadowFrame.Prediction>();
    Optional<String> leader = Optional.empty();
    for (var train : source.ordered()) {
      predictions.add(source.replay(train, leader, ahead, hardEnd));
      leader = Optional.of(train.name());
      ahead = train.tail();
    }
    return new ShadowFrame.Result(tick, source.sampledAt(), predictions, Map.of(), 0);
  }

  private MovingAuthority.Batch commit(ShadowFrame.Result result) {
    guard.check(manager.version(), result, at(result.sequence()), 8);
    return ranges.current().orElseThrow();
  }

  /**
   * 人工跟驰的离线对照。授权内还有 39 格，自动上限尚高于实速，但常用制动只能发挥七成、且存在建立时间。 只把边界代入既有停车曲线验证最迟介入点，不向实车签发
   * STOP、参与同边共享或改动账本。
   */
  @Test
  void manualFollowingNeedsDistanceSupervisionEvenBelowAutomaticCap() {
    occupants(2);
    var claims = manager.snapshotClaims();
    var leader = train(1, 270, 64);
    var follower = train(2, 154, 32);
    var grant = commit(frame(1, 310.25, leader, follower)).grants().getLast();
    double remaining = grant.end() - follower.head();
    assertEquals(39, remaining, 1e-9);
    double cap = grant.capBps().orElseThrow();
    assertTrue(cap > follower.speed());
    var config = DriveConfig.defaults();
    var dynamics = new DriveDynamics(new DriveParams(DriveMode.MU, 1, 2, 22, 1), config);
    dynamics.reset(follower.speed());
    double service = follower.decel() * config.brakeFraction(Notch.B4) * 0.7;
    double lag = 0.5;
    var speedOnly =
        new DriverDirective(SignalAspect.PROCEED, null, 22, cap, true, OptionalLong.empty(), null);
    var speedCheck =
        DriverProtection.evaluate(
            new DriverProtection.Input(
                follower.speed(),
                false,
                speedOnly,
                0,
                0,
                service,
                dynamics.emergencyStoppingDistanceBlocks(),
                lag,
                false,
                false),
            config.driver());
    assertEquals(DriverProtection.Intervention.NONE, speedCheck.intervention());
    var boundary =
        new DriverDirective(
            SignalAspect.STOP, null, 0, cap, false, OptionalLong.of((long) remaining), null);
    var distanceCheck =
        DriverProtection.evaluate(
            new DriverProtection.Input(
                follower.speed(),
                false,
                boundary,
                0,
                0,
                service,
                dynamics.emergencyStoppingDistanceBlocks(),
                lag,
                false,
                false),
            config.driver());
    assertEquals(DriverProtection.Intervention.SERVICE, distanceCheck.intervention());
    assertTrue(distanceCheck.permittedBps() < follower.speed());
    assertEquals(claims, manager.snapshotClaims());
  }

  /** 普通监督允许重新积累资格。即便 tick 序号连续，掉速期间也不能沿用上次的三帧。 */
  @Test
  void supervisionRebuildsEligibilityAfterSlowTicks() {
    occupants(3);
    var claims = manager.snapshotClaims();
    long[] intervalsMillis = {50, 100, 100, 150, 200, 200, 50, 50};
    long now = 0;
    for (int i = 0; i < intervalsMillis.length; i++) {
      now += intervalsMillis[i] * 1_000_000;
      long sample = now;
      long tick = i + 1;
      var frame = frame(tick, 310.25, train(1, 270, 64), train(2, 150, 32), train(3, 60, 16));
      var result = new ShadowFrame.Result(tick, sample, frame.predictions(), Map.of(), 0);
      guard.check(manager.version(), result, new TrainObservations.Budget(sample, () -> sample), 8);
      assertEquals(tick == 3 || tick == 8, guard.eligible(tick), "tick " + tick);
      assertEquals(claims, manager.snapshotClaims());
    }
  }

  @Test
  void threeOwnersHaveSeparateRangesAndForeignAdmissionStillFails() {
    occupants(3);
    var claims = manager.snapshotClaims();
    var stamp = manager.version();
    for (int i = 1; i <= 3; i++) {
      var batch = commit(frame(i, 310.25, train(3, 60, 16), train(1, 270, 64), train(2, 150, 32)));
      assertEquals(i == 3, guard.eligible(i));
      assertEquals(2, batch.shared());
      assertEquals(3, batch.sharedOwners().get(edge).size());
      var grants = batch.grants();
      assertEquals(3, grants.size());
      assertTrue(grants.get(2).through() < grants.get(1).tail());
      assertTrue(grants.get(1).through() < grants.getFirst().tail());
      for (var grant : grants) {
        assertEquals(ab, grant.edge());
        assertEquals(grant.end(), grant.offset(), 1e-9);
      }
    }
    assertEquals(stamp, manager.version());
    assertEquals(claims, manager.snapshotClaims());
    assertFalse(manager.canEnterPreview(request(4, edge)).allowed());
    assertFalse(manager.acquire(request(4, edge)).allowed());
    manager.releaseByTrain("T2");
    assertEquals(2, manager.claimsOn(edge).size());
    assertThrows(
        IllegalArgumentException.class,
        () -> commit(frame(4, 310.25, train(1, 270, 64), train(2, 150, 32), train(3, 60, 16))));
    assertTrue(ranges.current().isEmpty());
    assertEquals(2, manager.claimsOn(edge).size());
  }

  /** 前车尾恰好压线。第一帧越线后保留旧边，第二帧只清掉该车，后车继续持有。 */
  @Test
  void sharedJointRemainsProtectedUntilTwoClearSamples() {
    occupants(2);
    var next = OccupancyResource.forEdge(bc);
    assertTrue(manager.acquire(request(1, next)).allowed());
    var rear = train(2, 245, 64);
    commit(frame(1, 640, train(1, 374.25, 64), rear));
    var crossing = commit(frame(2, 640, train(1, 374.75, 64), rear));
    assertEquals(Set.of("T1", "T2"), crossing.sharedOwners().get(edge));
    assertEquals(0, crossing.cleared());
    manager.releaseByTrain("T1");
    assertTrue(manager.acquire(request(1, next)).allowed());
    var after = commit(frame(3, 640, train(1, 375.25, 64), rear));
    assertEquals(1, after.cleared());
    assertTrue(after.sharedOwners().isEmpty());
    assertEquals("T2", manager.claimsOn(edge).getFirst().trainName());
    assertTrue(guard.eligible(3));
  }

  /** 后车已有下一边许可，扣余量后的限速终点仍在旧边。不能据此误报异车或提前扩展限速终点。 */
  @Test
  void handoverKeepsRearProtectionAndContinuityWithoutReplayingOldBatch() {
    occupants(3);
    var front = train(1, 270, 64);
    var middle = train(2, 150, 32);
    var rear = train(3, 60, 16);
    var old = commit(frame(1, 310.25, front, middle, rear));
    guard.handover(front);
    manager.releaseByTrain("T1");
    var second = commit(frame(2, 175, train(2, 150.5, 32), rear));
    assertEquals(middle.tail(), second.grants().getFirst().tail());
    assertEquals(old.grants().get(1).through(), second.grants().getFirst().through());
    assertEquals(2, guard.stats().consecutive());
    assertFalse(ranges.apply(old, manager, 1, at(1), (grant, speed) -> fail()));
    assertThrows(IllegalArgumentException.class, () -> guard.handover(middle));
  }

  @Test
  void hardWindowMayCrossJointBeforeComfortLimit() {
    var next = OccupancyResource.forEdge(bc);
    assertTrue(manager.acquire(request(1, next)).allowed());
    manager.setCoLocationPolicy((request, resource, claim) -> resource.equals(next));
    try {
      assertTrue(manager.acquire(request(2, edge, OccupancyResource.forNode(b), next)).allowed());
    } finally {
      manager.setCoLocationPolicy(CoLocationPolicy.NONE);
    }
    var batch = commit(frame(1, 640, train(1, 380, 64), train(2, 255, 64)));
    assertEquals(Set.of("T1", "T2"), batch.sharedOwners().get(next));
    assertEquals(ab, batch.grants().getLast().edge());
    assertEquals(0, batch.shared());
    assertFalse(manager.acquire(request(3, next)).allowed());
  }

  @Test
  void tailOnJointNeedsTwoPositiveSamplesAndDoesNotReleaseFixedResources() {
    assertTrue(
        manager
            .acquire(request(1, edge, OccupancyResource.forNode(b), OccupancyResource.forEdge(bc)))
            .allowed());
    var first = commit(frame(1, 640, train(1, 374.25, 64))).grants().getFirst();
    assertEquals(bc, first.edge());
    assertEquals(first.end() - 310.25, first.offset(), 1e-9);
    assertTrue(first.capBps().isEmpty(), "人工截断出口不得让首车减速");
    assertEquals(0, commit(frame(2, 640, train(1, 374.75, 64))).cleared());
    assertEquals(1, commit(frame(3, 640, train(1, 375.25, 64))).cleared());
    assertEquals(0, commit(frame(4, 640, train(1, 375.75, 64))).cleared());
    assertEquals(1, manager.claimsOn(edge).size());
  }

  @Test
  void staleVersionOrCallbackInvalidatesWholeBatchAndNeverRestoresTheLimit() {
    occupants(3);
    var batch = commit(frame(1, 310.25, train(1, 270, 20), train(2, 180, 20), train(3, 90, 20)));
    var writes = new ArrayList<String>();
    assertFalse(
        ranges.apply(
            batch,
            manager,
            1,
            at(1),
            (grant, cap) -> {
              writes.add(grant.train().name());
              manager.releaseByTrain("T3");
              return Tightening.LOWERED;
            }));
    assertEquals(List.of("T1"), writes);
    assertEquals(1, ranges.stats().writes());
    assertFalse(ranges.apply(batch, manager, 1, at(1), (grant, cap) -> fail()));
    assertFalse(guard.current(manager, at(1).begin()));
  }

  @Test
  void unknownOwnerOrMissingHardClaimCannotBeExcusedBySameDirection() {
    occupants(3);
    assertThrows(
        IllegalArgumentException.class,
        () -> commit(frame(1, 310.25, train(1, 250, 20), train(2, 130, 20))));
    manager.releaseByTrain("T3");
    manager.releaseByTrain("T2");
    assertThrows(
        IllegalArgumentException.class,
        () -> commit(frame(2, 310.25, train(1, 250, 20), train(2, 130, 20))));
    assertEquals(0, ranges.stats().frames());
  }

  @Test
  void shrinkingPermissionRetainsOldProtectionAndLossDoesNotClearClaims() {
    occupants(1);
    var first = commit(frame(1, 310.25, train(1, 110, 50))).grants().getFirst();
    var second = commit(frame(2, 200, train(1, 110.5, 50))).grants().getFirst();
    assertTrue(second.end() < first.end());
    assertEquals(first.through(), second.through());
    var batch = ranges.current().orElseThrow();
    assertFalse(ranges.apply(batch, manager, 2, at(5), (grant, cap) -> fail()));
    guard.interrupt();
    assertTrue(ranges.current().isEmpty());
    assertEquals(1, manager.claimsOn(edge).size());
    assertFalse(ranges.apply(batch, manager, 2, at(2), (grant, cap) -> fail()));
  }

  @Test
  void hardStopOrOverlapNeverProducesAControlCommand() {
    occupants(1);
    var batch = commit(frame(1, 115, train(1, 110, 32)));
    assertEquals(110, batch.grants().getFirst().end());
    assertTrue(ranges.apply(batch, manager, 1, at(1), (grant, cap) -> fail()));
    assertThrows(
        IllegalArgumentException.class,
        () -> commit(frame(2, 310.25, train(1, 110, 32), train(2, 79, 20))));
    assertTrue(ranges.current().isEmpty());
  }

  /** 车头过节点时终点按同一条弧长量，新的固定令牌允许收紧，不能执行上个节点的命令。 */
  @Test
  void refreshedBoundaryDoesNotResetDistanceOrReplayAPreviousCommand() {
    assertTrue(
        manager
            .acquire(request(1, edge, OccupancyResource.forNode(b), OccupancyResource.forEdge(bc)))
            .allowed());
    var before = commit(frame(1, 450, train(1, 310, 64)));
    var after = commit(frame(2, 450, train(1, 310.5, 64)));
    var first = before.grants().getFirst();
    var second = after.grants().getFirst();
    assertEquals(bc, second.edge());
    assertEquals(first.offset(), second.offset(), 1);
    assertTrue(second.capBps().orElseThrow() <= first.capBps().orElseThrow());
    assertFalse(ranges.apply(before, manager, 1, at(1), (grant, cap) -> fail()));
    assertTrue(ranges.apply(after, manager, 2, at(2), (grant, cap) -> Tightening.LOWERED));
    assertFalse(ranges.apply(after, manager, 2, at(2), (grant, cap) -> fail()));
    assertEquals(1, ranges.stats().writes());
  }

  /** 丢拍取消新增资格，上一完整批次仅用于保护既有车尾和核对恢复时的同序位移。 */
  @Test
  void brakingGapRetainsProtectionWithoutReplayingTheOldGrant() {
    occupants(1);
    var first = commit(frame(1, 310.25, train(1, 120, 24)));
    var second = commit(frame(2, 310.25, train(1, 120.5, 24)));
    guard.retainBaseline(second);
    assertTrue(ranges.current().isEmpty());
    assertFalse(ranges.apply(second, manager, 2, at(2), (grant, cap) -> fail()));
    var after = commit(frame(4, 230, train(1, 121.5, 24)));
    assertEquals(first.grants().getFirst().train().tail(), after.grants().getFirst().tail());
    assertEquals(second.grants().getFirst().through(), after.grants().getFirst().through());
    assertFalse(guard.eligible(4));
    guard.retainBaseline(after);
    assertThrows(IllegalArgumentException.class, () -> commit(frame(6, 230, train(1, 175, 24))));
    assertTrue(ranges.current().isEmpty());
  }

  @Test
  void missedFrameAndBudgetCannotReusePreviousOrder() {
    occupants(1);
    for (int i = 1; i <= 3; i++) {
      commit(frame(i, 310.25, train(1, 120, 24)));
    }
    assertTrue(guard.eligible(3));
    commit(frame(5, 310.25, train(1, 121, 24)));
    assertFalse(guard.eligible(5));
    var stale = new TrainObservations.Budget(0, () -> at(6).begin());
    assertThrows(
        TrainObservations.BudgetExceeded.class,
        () -> guard.check(manager.version(), frame(6, 310.25, train(1, 121, 24)), stale, 8));
    assertTrue(ranges.current().isEmpty());
    assertEquals(1, manager.claimsOn(edge).size());
  }
}
