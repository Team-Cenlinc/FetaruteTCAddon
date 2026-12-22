package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.cbtc.SectionAuthorityReplay.Exit;
import org.fetarute.fetaruteTCAddon.dispatcher.cbtc.SectionAuthorityReplay.Reason;
import org.fetarute.fetaruteTCAddon.dispatcher.cbtc.SectionGate.Pass;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.AuthorizationPurpose;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.CorridorDirection;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.DirectedTraversalContext;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyRequest;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
import org.fetarute.fetaruteTCAddon.interlink.InterlinkGateway;
import org.fetarute.fetaruteTCAddon.interlink.LoopbackInterlinkGateway;
import org.fetarute.fetaruteTCAddon.interlink.RailBoundaryLink;
import org.fetarute.fetaruteTCAddon.interlink.TrainHandoff;
import org.junit.jupiter.api.Test;

/** 同一组站前申请分别走旧队列和候选仲裁。任何排队调整都不能跳过硬资源与方向检查。 */
class SectionGateTest {
  private final NodeId a = NodeId.of("A"),
      b = NodeId.of("B"),
      c = NodeId.of("C"),
      d = NodeId.of("D");
  private final OccupancyResource single = OccupancyResource.forConflict("single:comp:B~C"),
      throat = OccupancyResource.forConflict("switcher:throat"),
      zone = OccupancyResource.forConflict("interlocking:cross"),
      platform = OccupancyResource.forNode(c),
      yard = OccupancyResource.forNode(d),
      bc = OccupancyResource.forEdge(EdgeId.undirected(b, c)),
      bd = OccupancyResource.forEdge(EdgeId.undirected(b, d));
  private final SectionPlan plan =
      new SectionPlan(
          List.of(
              new SignRailNode(
                  a, NodeType.STATION, new Vector(), Optional.empty(), Optional.empty()),
              new SignRailNode(
                  b, NodeType.STATION, new Vector(), Optional.empty(), Optional.empty())),
          List.of(EdgeId.undirected(a, b)),
          Map.of(new UUID(0, 1), "R"),
          Set.of(),
          640);
  private final SectionAuthorityReplay ledger =
      new SectionAuthorityReplay(
          "east", UUID.randomUUID(), 9, plan, List.of(640.0), List.of(), Map.of());

  private OccupancyRequest request(String name, int priority, OccupancyResource... resources) {
    return new OccupancyRequest(
        name, Optional.empty(), Instant.EPOCH, List.of(resources), Map.of(), priority);
  }

  private OccupancyRequest line(
      String name, CorridorDirection direction, OccupancyResource... resources) {
    return new OccupancyRequest(
        name, Optional.empty(), Instant.EPOCH, List.of(resources), Map.of(single.key(), direction));
  }

  private OccupancyRequest directed(OccupancyRequest request, NodeId from, NodeId to) {
    return request.withDirectedContext(
        Optional.of(
            new DirectedTraversalContext(
                request.trainName(),
                request.routeId(),
                0,
                Optional.of(from),
                Optional.of(from),
                Optional.of(from),
                Optional.of(to),
                List.of(from, to),
                List.of(
                    new DirectedTraversalContext.DirectedEdge(
                        EdgeId.undirected(from, to), from, to)),
                request.corridorDirections(),
                Map.of(),
                "test",
                ledger.revision().number(),
                1,
                "request",
                Optional.empty())));
  }

  private Pass enter(OccupancyRequest request) {
    return ledger
        .acquireFixed(ledger.revision(), request.trainName(), request, Optional.empty())
        .orElseThrow();
  }

  private Pass queue(OccupancyRequest request) {
    var from = OccupancyResource.forNode(b);
    var all = new java.util.ArrayList<>(request.resources());
    all.add(from);
    var complete =
        new OccupancyRequest(
            request.trainName(),
            request.routeId(),
            request.now(),
            all,
            request.corridorDirections(),
            request.priority());
    var route = directed(complete, b, all.contains(bc) ? c : d);
    return ledger.queueFixed(ledger.revision(), request.trainName(), route).orElseThrow();
  }

  private void clear(Pass pass) {
    assertTrue(
        ledger.releaseFixed(ledger.revision(), pass, Set.copyOf(pass.request().resources())));
  }

  @Test
  void blockedPlatformCanYieldOnceAndRetainsItsOriginalPlace() {
    var occupying = enter(request("stopped", 0, platform));
    var first = queue(request("express", 20, throat, zone, bc, platform));
    queue(request("local", 0, throat, zone, bd, yard));
    var revision = ledger.revision();
    var before = ledger.claims();
    assertTrue(ledger.recommend(revision, List.of(), false).isEmpty());
    var choice = ledger.recommend(revision, List.of(), true).orElseThrow();
    assertSame(choice, ledger.recommend(revision, List.of(), true).orElseThrow());
    assertEquals("local", choice.train());
    assertEquals(Reason.BLOCKED_EXIT, choice.reason());
    assertEquals(List.of("express"), choice.deferred());
    assertEquals(before, ledger.claims());
    assertEquals(revision, ledger.revision());
    var admitted = ledger.dispatch(revision, List.of()).orElseThrow();
    assertTrue(ledger.recommend(revision, List.of(), true).isEmpty());
    assertTrue(ledger.dispatch(revision, List.of()).isEmpty());
    assertTrue(ledger.claims().containsAll(before));
    assertFalse(ledger.releaseFixed(ledger.revision(), first, Set.of(platform)));
    clear(admitted);
    queue(request("later", 0, throat, zone, bd, yard));
    assertTrue(ledger.recommend(ledger.revision(), List.of(), true).isEmpty());
    clear(occupying);
    assertEquals(
        "express",
        ledger.dispatch(ledger.revision(), List.of()).orElseThrow().request().trainName());
  }

  /** 批量恢复应产生与逐车 touch 相同的方向、优先级和首见顺序，包括单线与联锁混合队列。 */
  @Test
  void batchedReplayMatchesExistingQueuesAndDoesNotTouchOriginal() {
    var original = SimpleOccupancyManager.forReplay(List.of(), List.of());
    var start = OccupancyResource.forNode(b);
    var requests =
        List.of(
            directed(
                line("first", CorridorDirection.A_TO_B, single, zone, throat, start, bc, platform),
                b,
                c),
            directed(
                    line("second", CorridorDirection.B_TO_A, single, zone, throat, start, bd, yard),
                    b,
                    d)
                .withSchedulingMetadata(Instant.EPOCH.plusSeconds(1), 20));
    requests.forEach(original::touchQueues);
    var revision = original.version();
    var copy = SimpleOccupancyManager.forReplay(List.of(), requests);
    assertEquals(original.snapshotQueues(), copy.snapshotQueues());
    for (var request : requests) {
      assertEquals(original.canEnterPreview(request), copy.canEnterPreview(request));
    }
    copy.removeQueueEntries("first", requests.getFirst().resources());
    assertTrue(original.hasQueueEntry("first"));
    assertEquals(revision, original.version());
  }

  /** 同一批次跨越队列存活期必须重采，不能静默丢失已经排在前面的申请。 */
  @Test
  void staleQueueCannotBeSilentlyDroppedByRebuild() {
    queue(request("first", 10, throat, bc, platform));
    var revision = ledger.revision();
    var late =
        directed(
            request("late", 0, throat, bd, yard, OccupancyResource.forNode(b))
                .withSchedulingMetadata(Instant.EPOCH.plusSeconds(60), 0),
            b,
            d);
    assertTrue(ledger.queueFixed(revision, "late", late).isEmpty());
    assertEquals(revision, ledger.revision());
    assertEquals("first", ledger.dispatch(revision, List.of()).orElseThrow().request().trainName());
  }

  /** 同一冲突区内，真实排序落在胜者后面的车不消耗让位次数。 */
  @Test
  void onlyEarlierBlockerSpendsYieldAndLaterWaiterCanYieldNext() {
    enter(request("parked", 0, platform));
    var express = queue(request("express", 20, throat, zone, bc, platform));
    queue(request("local", 10, throat, zone, bd, yard));
    queue(request("slow", 0, throat, zone, bc, platform));
    var revision = ledger.revision();
    assertEquals(
        List.of("express"), ledger.recommend(revision, List.of(), true).orElseThrow().deferred());
    clear(ledger.dispatch(revision, List.of()).orElseThrow());
    assertTrue(ledger.releaseFixed(ledger.revision(), express, Set.of()));
    queue(request("later", 0, throat, zone, bd, yard));
    var result = ledger.recommend(ledger.revision(), List.of(), true).orElseThrow();
    assertEquals("later", result.train());
    assertEquals(List.of("slow"), result.deferred());
  }

  /** 方向标签不变也必须拒绝原路折返、中途改岔和丢失有向计划，允许从旧终点向前续行。 */
  @Test
  void continuationRequiresMatchingDirectedSuffixAndProgress() {
    var start = OccupancyResource.forNode(b);
    var forward = CorridorDirection.A_TO_B;
    var held = enter(directed(line("inside", forward, single, start, bc, platform), b, c));
    var req = line("inside", forward, single, start, bc, platform, bd, yard);
    var reversal =
        req.withDirectedContext(
            Optional.of(
                new DirectedTraversalContext(
                    "inside",
                    Optional.empty(),
                    1,
                    Optional.of(c),
                    Optional.of(c),
                    Optional.of(c),
                    Optional.of(d),
                    List.of(c, b, d),
                    List.of(
                        new DirectedTraversalContext.DirectedEdge(EdgeId.undirected(b, c), c, b),
                        new DirectedTraversalContext.DirectedEdge(EdgeId.undirected(b, d), b, d)),
                    req.corridorDirections(),
                    Map.of(),
                    "test",
                    ledger.revision().number(),
                    2,
                    "req2",
                    Optional.empty())));
    var cd = OccupancyResource.forEdge(EdgeId.undirected(c, d));
    var onward = directed(line("inside", forward, single, start, bc, platform, cd, yard), c, d);
    var rev = ledger.revision();
    for (var invalid : List.of(reversal, directed(req, b, d), req, onward)) {
      assertTrue(ledger.acquireFixed(rev, "inside", invalid, Optional.of(held)).isEmpty());
      assertTrue(ledger.dispatch(rev, List.of(new Exit(held, invalid))).isEmpty());
    }
    var next = onward.withDirectedProgressVersion(2);
    assertTrue(ledger.dispatch(rev, List.of(new Exit(held, next))).isPresent());
  }

  @Test
  void frozenLedgerNeverReusesCachedChoice() {
    queue(request("local", 0, throat, zone, bd, yard));
    var revision = ledger.revision();
    assertTrue(ledger.recommend(revision, List.of(), true).isPresent());
    ledger.freeze();
    assertTrue(ledger.recommend(revision, List.of(), true).isEmpty());
    assertTrue(ledger.dispatch(revision, List.of()).isEmpty());
  }

  @Test
  void priorityAndFifoStillOrderFeasibleRoutesAndWithdrawalOnlyRemovesWaiting() {
    queue(request("first", 0, throat, bc, platform));
    var second = queue(request("second", 20, throat, bd, yard));
    queue(request("third", 20, throat, bc, platform));
    for (boolean improved : List.of(false, true)) {
      assertEquals(
          "second", ledger.recommend(ledger.revision(), List.of(), improved).orElseThrow().train());
    }
    assertTrue(ledger.releaseFixed(ledger.revision(), second, Set.of()));
    assertTrue(ledger.claims().isEmpty());
    assertEquals(
        "third", ledger.dispatch(ledger.revision(), List.of()).orElseThrow().request().trainName());
    assertFalse(ledger.releaseFixed(ledger.revision(), second, Set.of()));
  }

  @Test
  void opposingSingleQueueCannotBackLockIncumbentOrChangeDirection() {
    var forward = CorridorDirection.A_TO_B;
    var reverse = CorridorDirection.B_TO_A;
    var inside = enter(line("inside", forward, single, platform));
    queue(line("opposing", reverse, single, bd, yard));
    var missing = new Exit(inside, line("inside", forward, single, platform, bc));
    assertTrue(ledger.dispatch(ledger.revision(), List.of(missing)).isEmpty());
    var extend =
        new Exit(
            inside,
            directed(
                line("inside", forward, single, platform, bc, OccupancyResource.forNode(b)), c, b));
    var reversed = new Exit(inside, line("inside", reverse, single, platform, bc));
    assertTrue(ledger.dispatch(ledger.revision(), List.of(reversed)).isEmpty());
    assertTrue(ledger.recommend(ledger.revision(), List.of(), true).isEmpty());
    assertEquals(
        Reason.CLEAR_OCCUPIED,
        ledger.recommend(ledger.revision(), List.of(extend), true).orElseThrow().reason());
    var renewed = ledger.dispatch(ledger.revision(), List.of(extend)).orElseThrow();
    assertFalse(
        ledger.releaseFixed(ledger.revision(), inside, Set.copyOf(inside.request().resources())));
    assertTrue(ledger.dispatch(ledger.revision(), List.of()).isEmpty());
    clear(renewed);
    assertEquals(
        "opposing",
        ledger.dispatch(ledger.revision(), List.of()).orElseThrow().request().trainName());
  }

  @Test
  void provenWaitCycleMayYieldQueuesButCannotStealHardExit() {
    var inside = enter(request("inside", 0, zone, platform));
    var external = enter(request("outside", 0, bd));
    queue(request("waiting", 20, throat, bc, platform));
    var cd = OccupancyResource.forEdge(EdgeId.undirected(c, d));
    var clear =
        new Exit(
            inside, directed(request("inside", 0, zone, platform, throat, bd, yard, cd), c, d));
    var before = ledger.claims();
    assertTrue(ledger.dispatch(ledger.revision(), List.of(clear)).isEmpty());
    assertEquals(before, ledger.claims());
    clear(external);
    assertFalse(
        ledger
            .recommend(ledger.revision(), List.of(clear), true)
            .filter(x -> x.reason() == Reason.CLEAR_OCCUPIED)
            .isPresent());
    var fresh =
        new Exit(inside, clear.request().withDirectedOccupancyVersion(ledger.revision().number()));
    var renewed = ledger.dispatch(ledger.revision(), List.of(fresh)).orElseThrow();
    assertEquals("inside", renewed.request().trainName());
    assertFalse(ledger.releaseFixed(ledger.revision(), renewed, Set.of(bd)));
    clear(renewed);
    assertEquals(
        "waiting",
        ledger.dispatch(ledger.revision(), List.of()).orElseThrow().request().trainName());
  }

  /** 跨服确认只转移整车归属。即使两服节点、图版本、列车和世界 UUID 全相同，凭据也不能串用。 */
  @Test
  void handoffAckDoesNotReleaseEitherServersClaims() {
    var hub = new LoopbackInterlinkGateway.Hub();
    var east = new LoopbackInterlinkGateway(hub, "east");
    var west = new LoopbackInterlinkGateway(hub, "west");
    var peer =
        new SectionAuthorityReplay(
            "west", ledger.revision().world(), 9, plan, List.of(640.0), List.of(), Map.of());
    var source = enter(request("T", 0, platform));
    var destination = new java.util.concurrent.atomic.AtomicReference<Pass>();
    var req =
        new InterlinkGateway.BoundaryRequest(
            "r1",
            "west",
            new RailBoundaryLink("C", Optional.of("west"), "C"),
            source.uid(),
            "T",
            Instant.EPOCH);
    west.onBoundaryReservation(
        incoming -> {
          var permit =
              peer.acquireFixed(
                      peer.revision(),
                      incoming.trainUid(),
                      request(incoming.trainName(), 0, platform),
                      Optional.empty())
                  .orElseThrow();
          destination.set(permit);
          var offer =
              new InterlinkGateway.BoundaryGrant(
                  incoming.requestId(), true, Optional.of(permit.grantId()), "", Optional.empty());
          return new LoopbackInterlinkGateway.Reservation(
              offer,
              () -> assertTrue(peer.releaseFixed(peer.revision(), permit, Set.of(platform))));
        });
    west.onHandoff(
        h ->
            new InterlinkGateway.HandoffAck(
                h.handoffId(), destination.get().uid().equals(h.trainUid()), ""));
    var grant = east.requestBoundary(req).join();
    var transfer =
        new TrainHandoff(
            "move",
            "east",
            "west",
            grant.grantId().orElseThrow(),
            "T",
            "T",
            "C",
            "members: []",
            Optional.empty(),
            1,
            Optional.empty(),
            Optional.empty(),
            0,
            Instant.EPOCH);
    assertTrue(east.sendHandoff(transfer).join().accepted());
    assertTrue(east.sendHandoff(transfer).join().accepted());
    east.releaseBoundary("west", transfer.grantId());
    assertFalse(peer.releaseFixed(ledger.revision(), destination.get(), Set.of(platform)));
    assertFalse(peer.releaseFixed(peer.revision(), source, Set.of(platform)));
    assertFalse(ledger.releaseFixed(ledger.revision(), destination.get(), Set.of(platform)));
    assertEquals(1, ledger.claims().size());
    assertEquals(1, peer.claims().size());
    clear(source);
    assertEquals(1, peer.claims().size());
    assertTrue(peer.releaseFixed(peer.revision(), destination.get(), Set.of(platform)));
    // 同一会话的下一列车不能复用上次的 grantId。
    var second =
        new InterlinkGateway.BoundaryRequest("r2", "west", req.boundary(), "U", "U", Instant.EPOCH);
    var secondGrant = east.requestBoundary(second).join();
    assertTrue(secondGrant.granted());
    assertNotEquals(grant.grantId(), secondGrant.grantId());
    assertEquals(secondGrant, east.requestBoundary(second).join());
    assertEquals(1, peer.claims().size());
    east.releaseBoundary("west", secondGrant.grantId().orElseThrow());
    assertTrue(peer.releaseFixed(peer.revision(), destination.get(), Set.of(platform)));

    // 强制重放旧编号。网关拒绝登记时仅撤销这份尚未发布的本地预约。
    var rollbacks = new java.util.concurrent.atomic.AtomicInteger();
    west.onBoundaryReservation(
        incoming -> {
          var pass =
              peer.acquireFixed(
                      peer.revision(),
                      incoming.trainUid(),
                      request(incoming.trainName(), 0, platform),
                      Optional.empty())
                  .orElseThrow();
          var duplicate =
              new InterlinkGateway.BoundaryGrant(
                  incoming.requestId(), true, grant.grantId(), "", Optional.empty());
          return new LoopbackInterlinkGateway.Reservation(
              duplicate,
              () -> {
                rollbacks.incrementAndGet();
                assertTrue(peer.releaseFixed(peer.revision(), pass, Set.of(platform)));
              });
        });
    var third =
        new InterlinkGateway.BoundaryRequest("r3", "west", req.boundary(), "V", "V", Instant.EPOCH);
    assertFalse(east.requestBoundary(third).join().granted());
    assertFalse(east.requestBoundary(third).join().granted());
    assertEquals(1, rollbacks.get());
    assertTrue(peer.claims().isEmpty());
    east.close();
    west.close();
  }

  /** 同一物理联锁区已有占用时，没有任何优先级能预占它。未核实路径也不能进入候选池。 */
  @Test
  void queueOrderingCannotOverridePhysicalInterlockingOrInventExit() {
    var holder = enter(request("incumbent", 0, zone));
    var bad = directed(request("bad", 100, throat, bc, yard), b, d);
    assertTrue(ledger.queueFixed(ledger.revision(), "bad", bad).isEmpty());
    queue(request("express", 100, zone, throat, bc, platform));
    queue(request("local", 0, zone, throat, bd, yard));
    assertTrue(ledger.dispatch(ledger.revision(), List.of()).isEmpty());
    assertEquals(1, ledger.claims().size());
    clear(holder);
    assertEquals(
        "express",
        ledger.dispatch(ledger.revision(), List.of()).orElseThrow().request().trainName());
  }

  @Test
  void refusesUnverifiedDirectionUnlockAliasAndCopiedReceipt() {
    var version = ledger.revision();
    for (var req :
        List.of(
            request("T", 0, single),
            line("T", CorridorDirection.UNKNOWN, single),
            request("T", 0, zone).withPurpose(AuthorizationPurpose.CONFLICT_CLEARING),
            request("T", 0, zone).withPurpose(AuthorizationPurpose.UNLOCK_RESERVATION))) {
      assertFalse(ledger.previewFixed(version, "uid", req, Optional.empty()));
      assertTrue(ledger.acquireFixed(version, "uid", req, Optional.empty()).isEmpty());
    }
    var pass = enter(request("T", 0, zone));
    assertTrue(ledger.acquireFixed(version, "U", request("U", 0, bc), Optional.empty()).isEmpty());
    assertTrue(
        ledger
            .acquireFixed(ledger.revision(), "U", request("T~a", 0, bc), Optional.empty())
            .isEmpty());
    assertTrue(
        ledger
            .acquireFixed(ledger.revision(), "T", request("other", 0, bc), Optional.empty())
            .isEmpty());
    var copy = new Pass(pass.issued(), pass.uid(), pass.request());
    assertFalse(ledger.releaseFixed(ledger.revision(), copy, Set.of(zone)));
    ledger.freeze();
    assertFalse(ledger.releaseFixed(ledger.revision(), pass, Set.of(zone)));
    assertEquals(1, ledger.claims().size());
  }
}
