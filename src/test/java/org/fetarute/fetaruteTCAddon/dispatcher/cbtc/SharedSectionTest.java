package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Server;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchService;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainCartsRuntimeHandle;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.AuthorizationPurpose;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.DirectedTraversalContext;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyRequest;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverLink;
import org.fetarute.fetaruteTCAddon.drive.session.DriveSessionManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 用正式申请依次取得同一边及两端普通节点。无同位豁免、无预置多车占用。 */
class SharedSectionTest {
  private final NodeId a = NodeId.of("A"),
      b = NodeId.of("B"),
      c = NodeId.of("C"),
      d = NodeId.of("D");
  private final EdgeId middle = EdgeId.undirected(b, c);
  private final OccupancyResource edge = OccupancyResource.forEdge(middle);
  private final SimpleOccupancyManager ledger =
      SimpleOccupancyManager.forReplay(List.of(), List.of());
  private final AtomicLong clock = new AtomicLong(50_000_000);
  private final UUID route = UUID.randomUUID();
  private final List<ShadowFrame.Train> trains =
      List.of(train(1, 750), train(2, 500), train(3, 240));
  private final SectionRoster roster =
      new SectionRoster(
          1,
          "local",
          UUID.randomUUID(),
          List.of("A", "B", "C", "D"),
          List.of(100., 800., 1200.),
          2,
          trains.stream().map(SectionRoster.Member::of).toList());
  private final SharedSection gate = new SharedSection(roster, clock::get);

  private ShadowFrame.Train train(int id, double head) {
    return train(id, head, 10);
  }

  private ShadowFrame.Train train(int id, double head, double speed) {
    return new ShadowFrame.Train(
        "T" + id,
        List.of(new UUID(1, id)),
        new ShadowFrame.Service(
            Optional.empty(), Optional.empty(), Optional.of("UID" + id), Optional.empty()),
        "R",
        route,
        1,
        head,
        head - 64,
        speed,
        1,
        2,
        SignalAspect.PROCEED);
  }

  private OccupancyRequest request(
      String name, NodeId from, NodeId to, AuthorizationPurpose purpose) {
    var id = EdgeId.undirected(from, to);
    var step = new DirectedTraversalContext.DirectedEdge(id, from, to);
    var code = Optional.of(RouteId.of("R"));
    var ctx =
        new DirectedTraversalContext(
            name,
            code,
            1,
            Optional.of(from),
            Optional.of(from),
            Optional.of(from),
            Optional.of(to),
            List.of(from, to),
            List.of(step),
            Map.of(),
            Map.of(),
            "PERIODIC_TICK",
            ledger.version(),
            1,
            "req",
            Optional.empty());
    return new OccupancyRequest(
        name,
        code,
        Instant.EPOCH,
        List.of(
            OccupancyResource.forNode(from),
            OccupancyResource.forEdge(id),
            OccupancyResource.forNode(to)),
        Map.of(),
        Map.of(),
        0,
        purpose,
        Map.of(),
        Map.of(),
        Optional.of(ctx));
  }

  private OccupancyRequest forward(String name) {
    return request(name, b, c, AuthorizationPurpose.RUNTIME_MOVE);
  }

  private MovingAuthority.Batch publish(
      SharedSection section, long sequence, List<ShadowFrame.Train> items) {
    var evidence = new HashMap<UUID, FixedReplay.Evidence>();
    var grants = new ArrayList<MovingAuthority.Grant>();
    for (var t : items) {
      var req =
          t.head() > 800
              ? request(t.name(), c, d, AuthorizationPurpose.RUNTIME_MOVE)
              : t.head() <= 100
                  ? request(t.name(), a, b, AuthorizationPurpose.RUNTIME_MOVE)
                  : forward(t.name());
      evidence.put(
          t.headId(),
          new FixedReplay.Evidence(req.movementPlanSnapshot().orElseThrow(), Optional.empty()));
      grants.add(
          new MovingAuthority.Grant(
              t, t.tail(), t.head(), t.head(), middle, 0, OptionalDouble.empty()));
    }
    var source =
        new ShadowFrame(
            sequence,
            clock.get(),
            1200,
            8,
            24,
            items,
            Optional.of(
                new FixedReplay.Frame(Map.of(middle, 800.), evidence, OptionalDouble.empty())));
    var batch =
        new MovingAuthority.Batch(sequence, clock.get(), ledger.version(), grants, 0, 0, Map.of());
    section.renew(source, batch, .75, new TrainObservations.Budget(clock.get(), clock::get));
    return batch;
  }

  private void start() {
    assertTrue(ledger.acquire(forward("T1")).allowed());
    assertFalse(ledger.canEnterPreview(forward("T2")).allowed());
    assertTrue(ledger.exchangeSectionFence(ledger.version(), Optional.empty(), Optional.of(gate)));
    assertFalse(ledger.acquire(forward("T2")).allowed());
    publish(gate, 1, trains);
  }

  /** 先在上游停车，随后通过真实的两边有向申请取得前车所在边，最后只续办中间边。 */
  @Test
  void followerMovesFromApproachIntoAlreadyOccupiedEdge() {
    start();
    clock.addAndGet(50_000_000);
    publish(gate, 2, List.of(train(1, 750), train(2, 500), train(3, 95)));
    assertTrue(ledger.acquire(forward("T2")).allowed());
    var r = request("T3", a, b, AuthorizationPurpose.RUNTIME_MOVE);
    var ctx = r.directedContext().orElseThrow();
    var path =
        new DirectedTraversalContext(
            "T3",
            r.routeId(),
            1,
            Optional.of(a),
            Optional.of(a),
            Optional.of(a),
            Optional.of(b),
            List.of(a, b, c),
            List.of(
                ctx.directedEdges().getFirst(),
                new DirectedTraversalContext.DirectedEdge(middle, b, c)),
            Map.of(),
            Map.of(),
            "PERIODIC_TICK",
            ledger.version(),
            2,
            "entry",
            Optional.empty());
    var resources = new ArrayList<>(r.resources());
    resources.add(edge);
    resources.add(OccupancyResource.forNode(c));
    var admission =
        new OccupancyRequest(
            "T3",
            r.routeId(),
            Instant.EPOCH,
            resources,
            Map.of(),
            Map.of(),
            0,
            r.purpose(),
            Map.of(),
            Map.of(),
            Optional.of(path));
    assertTrue(ledger.canEnterPreview(admission).allowed());
    assertTrue(ledger.acquire(admission).allowed());
    assertEquals(3, ledger.claimsOn(edge).size());
    assertTrue(ledger.holdsExactMovementClaims("T3", resources));
    assertFalse(
        ledger.acquire(request("outsider", a, b, AuthorizationPurpose.RUNTIME_MOVE)).allowed());
  }

  @Test
  void sequentialAdmissionAndIndependentRelease() {
    start();
    assertTrue(ledger.canEnterPreview(forward("T2")).allowed());
    assertEquals(1, ledger.claimsOn(edge).size());
    assertTrue(ledger.acquire(forward("T2")).allowed());
    assertTrue(ledger.acquire(forward("T3")).allowed());
    assertEquals(3, ledger.claimsOn(edge).size());
    assertTrue(ledger.holdsExactMovementClaims("T3", forward("T3").resources()));
    assertTrue(gate.speed("T3") > 0 && Double.isFinite(gate.speed("T3")));
    assertFalse(ledger.acquire(forward("T4")).allowed());
    assertTrue(ledger.releaseResource(edge, Optional.of("T2")));
    assertEquals(
        List.of("T1", "T3"), ledger.claimsOn(edge).stream().map(c -> c.trainName()).toList());
    assertTrue(ledger.acquire(forward("T2")).allowed());
  }

  @Test
  void wrongDirectionNonRuntimeAliasesAndFixedExitStayExclusive() {
    start();
    assertFalse(ledger.acquire(request("T2", c, b, AuthorizationPurpose.RUNTIME_MOVE)).allowed());
    assertFalse(ledger.acquire(forward("T2~1")).allowed());
    for (var purpose : AuthorizationPurpose.values()) {
      if (purpose != AuthorizationPurpose.RUNTIME_MOVE) {
        assertFalse(ledger.acquire(request("T2", b, c, purpose)).allowed());
      }
    }
    assertFalse(ledger.migrateAuthorityOwner("T1", "other"));
    assertFalse(ledger.acquire(request("T2", a, b, AuthorizationPurpose.RUNTIME_MOVE)).allowed());
    assertFalse(ledger.acquire(request("T2", c, d, AuthorizationPurpose.RUNTIME_MOVE)).allowed());
    assertFalse(gate.protects(OccupancyResource.forConflict("single:x")));
    assertFalse(gate.protects(OccupancyResource.forEdge(EdgeId.undirected(c, d))));
    assertFalse(gate.protects(OccupancyResource.forNode(a)));
  }

  @Test
  void removalOrReconstructionImmediatelyStopsNewAcquisitions() {
    start();
    assertTrue(ledger.acquire(forward("T2")).allowed());
    assertTrue(ledger.releaseByTrain("T1") > 0);
    assertEquals(0, gate.speed("T2"));
    assertFalse(ledger.acquire(forward("T3")).allowed());
    assertThrows(IllegalArgumentException.class, () -> publish(gate, 2, trains));
    assertEquals("T2", ledger.claimsOn(edge).getFirst().trainName());
    ledger.reconstructPhysicalSnapshot(List.of());
    assertFalse(ledger.acquire(forward("other")).allowed());
  }

  @Test
  void synchronousTrackChangeRevokesAdmissionAndSpeed() {
    start();
    var current = new java.util.concurrent.atomic.AtomicBoolean(true);
    gate.bind(current::get);
    assertTrue(ledger.canEnterPreview(forward("T2")).allowed());
    current.set(false);
    assertFalse(ledger.acquire(forward("T2")).allowed());
    assertEquals(0, gate.speed("T2"));
    assertEquals(0, gate.speed("T2~1"));
    assertTrue(Double.isInfinite(gate.speed("outside")));
  }

  /** 确认和首次许可之间没有旧许可可查。即使名单已经写完，也必须检查这一帧的连续资格。 */
  @Test
  void delayedFirstPermitCannotUsePreStallConfirmation(@TempDir Path directory) throws IOException {
    var plugin = mock(FetaruteTCAddon.class);
    var server = mock(Server.class);
    var scheduler = mock(BukkitScheduler.class);
    when(plugin.getDataFolder()).thenReturn(directory.toFile());
    when(plugin.getServer()).thenReturn(server);
    when(server.getScheduler()).thenReturn(scheduler);
    when(scheduler.runTaskTimer(eq(plugin), any(Runnable.class), eq(1L), eq(1L)))
        .thenReturn(mock(BukkitTask.class));
    var traffic = new SectionTraffic(plugin, ledger, mock(RuntimeDispatchService.class));
    var guard = mock(TickSupervision.class);
    var observations = mock(TrainObservations.class);
    assertTrue(ledger.acquire(forward("T1")).allowed());
    traffic.arm(
        roster, ledger.version(), new TrainObservations.Budget(clock.get(), clock::get), Map.of());
    traffic.finish();
    assertEquals(roster, new SectionRoster.Journal(directory).read().orElseThrow());

    clock.addAndGet(BrakeTrial.MAX_GAP_NANOS);
    var budget = new TrainObservations.Budget(clock.get(), clock::get);
    var frame = new ShadowFrame(4, clock.get(), 1200, 8, 24, trains);
    var batch = publish(gate, 4, trains);
    when(guard.eligible(4)).thenReturn(false);
    var failure =
        assertThrows(
            IllegalArgumentException.class,
            () -> traffic.advance(frame, batch, observations, guard, .75, () -> true, budget));
    assertEquals("section-continuity", failure.getMessage());
    verifyNoInteractions(observations);
    assertEquals("LOCKED", traffic.mode());
    assertFalse(ledger.acquire(forward("T2")).allowed());
    assertEquals(1, ledger.claimsOn(edge).size());
  }

  /** 已同边运行时，临界超时必须同时封住旧许可和新准入，时钟恢复也不能清除任何车的占用。 */
  @Test
  void delayedSharedFrameLocksBothOwnersUntilReverified() {
    start();
    clock.addAndGet(BrakeTrial.MAX_GAP_NANOS - 1);
    publish(gate, 2, trains);
    assertTrue(ledger.acquire(forward("T2")).allowed());
    assertTrue(ledger.canEnterPreview(forward("T3")).allowed());
    var owners = ledger.claimsOn(edge);
    assertEquals(2, owners.size());

    clock.addAndGet(BrakeTrial.MAX_GAP_NANOS);
    assertFalse(gate.fresh());
    assertEquals(0, gate.speed("T1"));
    assertEquals(0, gate.speed("T2"));
    assertFalse(ledger.holdsHardAuthority(forward("T1")));
    assertFalse(ledger.holdsHardAuthority(forward("T2")));
    assertFalse(ledger.acquire(forward("T3")).allowed());
    assertThrows(IllegalArgumentException.class, () -> publish(gate, 3, trains));
    clock.addAndGet(50_000_000);
    assertFalse(gate.active());
    assertFalse(ledger.acquire(forward("T3")).allowed());
    assertFalse(ledger.acquire(forward("other")).allowed());
    assertEquals(owners, ledger.claimsOn(edge));

    // 模拟重新核验后的账本替换。新保护必须等到自己的首帧才可放行。
    var replacement = new SharedSection(roster, clock::get);
    assertTrue(
        ledger.exchangeSectionFence(ledger.version(), Optional.of(gate), Optional.of(replacement)));
    assertFalse(ledger.acquire(forward("T3")).allowed());
    publish(replacement, 1, trains);
    assertTrue(ledger.acquire(forward("T3")).allowed());
    assertEquals(3, ledger.claimsOn(edge).size());
  }

  @Test
  void tpsLossAndMissingClaimsNeverOpenTheSection() {
    start();
    assertTrue(ledger.canEnterPreview(forward("T2")).allowed());
    clock.addAndGet(BrakeTrial.MAX_GAP_NANOS);
    assertEquals(0, gate.speed("T2"));
    assertFalse(ledger.acquire(forward("T2")).allowed());
    ledger.releaseByTrain("T1");
    assertTrue(ledger.claimsOn(edge).isEmpty());
    assertFalse(ledger.acquire(forward("T4")).allowed());
    assertThrows(IllegalArgumentException.class, () -> publish(gate, 2, trains));
    assertFalse(gate.active());
  }

  @Test
  void splitAliasesCannotChangeOwnerOrSilentlyRemoveProtection() {
    start();
    assertFalse(ledger.migrateAuthorityOwner("T1~a", "replacement"));
    assertFalse(ledger.releaseResource(edge, Optional.of("t1~a")));
    assertTrue(ledger.holdsHardAuthority(forward("T1")));
    assertTrue(ledger.releaseByTrain("t1~a") > 0);
    assertTrue(gate.revoked());
    assertFalse(ledger.acquire(forward("T2")).allowed());
    assertEquals(0, gate.speed("T2"));
  }

  @Test
  void expiredFrameCannotPublishExistingAuthorityOrCommitHandover() {
    start();
    var request = forward("T1");
    assertTrue(ledger.holdsHardAuthority(request));
    clock.addAndGet(BrakeTrial.MAX_GAP_NANOS);
    assertFalse(ledger.holdsHardAuthority(request));
    assertFalse(
        ledger.handoverSection(ledger.version(), gate, Optional.empty(), "T1", gate.resources()));
    assertTrue(ledger.holdsExactMovementClaims("T1", request.resources()));
    assertEquals(0, gate.speed("T1"));
  }

  @Test
  void lateHydrationInvalidatesSharingEvenWhenOnlyOneTrainIsReplaced() {
    start();
    var held =
        new OccupancyRequest("outsider", Optional.empty(), Instant.EPOCH, List.of(edge), Map.of())
            .withResourceIntents(
                Map.of(
                    edge,
                    org.fetarute
                        .fetaruteTCAddon
                        .dispatcher
                        .schedule
                        .occupancy
                        .ResourceIntent
                        .HOLD_ONLY));
    assertTrue(
        ledger
            .replaceTrainPhysicalFootprint(
                org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.FieldOccupancySnapshot
                    .allPhysical(held))
            .committed());
    assertTrue(gate.revoked());
    assertFalse(ledger.holdsHardAuthority(forward("T1")));
    assertEquals(2, ledger.claimsOn(edge).size());
  }

  @Test
  void unsafeGapAndLostMemberRevokeMovement() {
    start();
    clock.addAndGet(50_000_000);
    publish(gate, 2, List.of(train(1, 750), train(2, 680), train(3, 250)));
    assertEquals(0, gate.speed("T2"));
    assertFalse(ledger.canEnter(forward("T2")).allowed());
    clock.addAndGet(50_000_000);
    assertThrows(IllegalArgumentException.class, () -> publish(gate, 3, trains.subList(0, 2)));
    assertEquals(0, gate.speed("T1"));
    assertEquals(1, ledger.claimsOn(edge).size());
  }

  @Test
  void handoverRequiresExclusiveDownstreamAndTailClear() {
    start();
    assertTrue(ledger.acquire(forward("T2")).allowed());
    assertTrue(ledger.acquire(forward("T3")).allowed());
    var downstream = request("T1", c, d, AuthorizationPurpose.RUNTIME_MOVE);
    clock.addAndGet(50_000_000);
    var on = publish(gate, 2, List.of(train(1, 864), train(2, 500), train(3, 240)));
    assertFalse(SectionTraffic.canHandover(roster, on, ledger));
    clock.addAndGet(50_000_000);
    var after = publish(gate, 3, List.of(train(1, 865), train(2, 500), train(3, 240)));
    assertFalse(SectionTraffic.canHandover(roster, after, ledger));
    assertTrue(ledger.acquire(downstream).allowed());
    assertTrue(SectionTraffic.canHandover(roster, after, ledger));
    var remaining = new SharedSection(roster.following(), clock::get);
    remaining.inherit(gate);
    assertEquals(java.util.Set.of("t2", "t3"), gate.followers());
    assertEquals(java.util.Set.of("t3"), remaining.followers());
    long version = ledger.version();
    assertFalse(
        ledger.exchangeSectionFence(version - 1, Optional.of(gate), Optional.of(remaining)));
    assertFalse(
        ledger.handoverSection(version - 1, gate, Optional.of(remaining), "T1", gate.resources()));
    assertEquals(3, ledger.claimsOn(edge).size());
    var cleared = new java.util.HashSet<>(gate.resources());
    cleared.remove(OccupancyResource.forNode(c));
    assertTrue(ledger.handoverSection(version, gate, Optional.of(remaining), "T1", cleared));
    assertEquals(2, ledger.claimsOn(edge).size());
    assertTrue(ledger.holdsExactMovementClaims("T1", downstream.resources()));
    assertFalse(ledger.exchangeSectionFence(ledger.version(), Optional.of(gate), Optional.empty()));
    assertTrue(gate.revoked());
    assertTrue(remaining.fresh());
    assertFalse(remaining.member("T1"));
    assertTrue(remaining.member("T2"));
  }

  @Test
  void headAtExitJointCannotHandoverWithoutTheNextEdge() {
    var longer =
        new SectionRoster(
            1,
            "local",
            roster.world(),
            List.of("A", "B", "C", "D", "E"),
            List.of(100., 800., 1200., 1450.),
            2,
            roster.members());
    var section = new SharedSection(longer, clock::get);
    assertTrue(
        ledger.exchangeSectionFence(ledger.version(), Optional.empty(), Optional.of(section)));
    var near = publish(section, 1, List.of(train(1, 1199.9), train(2, 500), train(3, 240)));
    assertTrue(ledger.acquire(request("T1", c, d, AuthorizationPurpose.RUNTIME_MOVE)).allowed());
    assertTrue(SectionTraffic.canHandover(longer, near, ledger));
    clock.addAndGet(50_000_000);
    var joint = publish(section, 2, List.of(train(1, 1200), train(2, 500), train(3, 240)));
    assertFalse(SectionTraffic.canHandover(longer, joint, ledger));
    assertEquals(3, SectionPlan.lastCoveredEdge(longer.ends(), 1450.));
  }

  @Test
  void restartRestoresOnlyLockAndRequiresExactIdentity(@TempDir Path dir) throws IOException {
    var journal = new SectionRoster.Journal(dir);
    assertTrue(journal.read().isEmpty());
    journal.replace(Optional.of(roster));
    var restored = new SectionRoster.Journal(dir).read().orElseThrow();
    assertEquals(roster, restored);
    var frozen = new SharedSection(restored, clock::get);
    assertTrue(
        ledger.exchangeSectionFence(ledger.version(), Optional.empty(), Optional.of(frozen)));
    assertEquals(0, frozen.speed("T1"));
    assertFalse(ledger.acquire(forward("T1")).allowed());
    assertFalse(ledger.acquire(forward("outsider")).allowed());
    assertThrows(
        IllegalArgumentException.class,
        () -> publish(frozen, 1, List.of(train(1, 750), train(3, 500), train(2, 240))));
    assertFalse(frozen.active());
    publish(frozen, 2, trains);
    assertTrue(ledger.acquire(forward("T1")).allowed());
    journal.replace(Optional.of(roster.following()));
    assertEquals(2, journal.read().orElseThrow().members().size());
    journal.replace(Optional.empty());
    assertTrue(journal.read().isEmpty());
  }

  @Test
  void joiningRequiresStoppedAttendedDriverAndPinsControl(@TempDir Path directory) {
    var plugin = mock(FetaruteTCAddon.class);
    when(plugin.getDataFolder()).thenReturn(directory.toFile());
    var drive = mock(DriveSessionManager.class);
    when(plugin.getDriveSessionManager()).thenReturn(drive);
    var traffic = new SectionTraffic(plugin, ledger, mock(RuntimeDispatchService.class));
    var observations = mock(TrainObservations.class);
    var handle = mock(TrainCartsRuntimeHandle.class);
    var properties = mock(TrainProperties.class);
    when(handle.hasDriver()).thenReturn(true);
    when(handle.isValid()).thenReturn(true);
    when(handle.properties()).thenReturn(properties);
    when(properties.getTrainName()).thenReturn("T2");
    var stopped = train(2, 500, 0);
    var items = List.of(trains.getFirst(), stopped, trains.getLast());
    when(observations.handle(any())).thenReturn(mock(TrainCartsRuntimeHandle.class));
    when(observations.handle(stopped)).thenReturn(handle);
    var budget = new TrainObservations.Budget(clock.get(), clock::get);
    var batch = publish(gate, 1, items);
    assertThrows(IllegalArgumentException.class, () -> traffic.admit(batch, observations, budget));
    var link = new DriverLink(UUID.randomUUID(), "T2", properties, () -> 0, clock::get);
    when(drive.sectionDriver(properties, true)).thenReturn(Optional.of(link));
    when(handle.isMoving()).thenReturn(true);
    assertThrows(IllegalArgumentException.class, () -> traffic.admit(batch, observations, budget));
    when(handle.isMoving()).thenReturn(false);
    var admitted = traffic.admit(batch, observations, budget);
    assertEquals(1, admitted.size());
    var cab = admitted.get("T2");
    assertTrue(cab.manual());
    assertTrue(cab.current(link));
    assertFalse(
        cab.current(new DriverLink(link.playerId(), "T2", properties, () -> 0, clock::get)));
    link.enterAto();
    assertFalse(cab.current(link));
    assertFalse(traffic.admit(batch, observations, budget).get("T2").manual());
  }

  @Test
  void deskReadsOnlyLiveMembersAndKeepsOrderOnFreeze() {
    assertTrue(gate.indication("T1").orElseThrow().locked());
    start();
    assertTrue(gate.indication("T1").orElseThrow().limit().isEmpty());
    var following = gate.indication("T2").orElseThrow();
    assertEquals(2, following.position());
    assertEquals(3, following.count());
    assertEquals(gate.speed("T2"), following.limit().orElseThrow().capBps());
    assertEquals(173, following.limit().orElseThrow().blocks());
    assertTrue(gate.indication("T2~1").orElseThrow().locked());
    assertTrue(gate.indication("other").isEmpty());
    var claim = ledger.claimsOn(edge).iterator().next();
    assertTrue(gate.sharedClaim("T2", claim));
    assertFalse(gate.sharedClaim("other", claim));
    var next = new SharedSection(roster.following(), clock::get);
    next.inherit(gate);
    var leader = next.indication("T2").orElseThrow();
    assertEquals(1, leader.position());
    assertEquals(following.limit(), leader.limit());
    clock.addAndGet(BrakeTrial.MAX_GAP_NANOS);
    assertEquals(following.freeze(), gate.indication("T2").orElseThrow());
    assertFalse(gate.sharedClaim("T2", claim));
  }
}
