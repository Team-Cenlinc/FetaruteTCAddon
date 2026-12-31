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
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import org.bukkit.Server;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeDispatchService;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.StopControlMode;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TrainCartsRuntimeHandle;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.control.DriverDirective;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.AuthorizationPurpose;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ClaimRole;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.DirectedTraversalContext;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyRequest;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SimpleOccupancyManager;
import org.fetarute.fetaruteTCAddon.drive.DriveConfig;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverLink;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverProtection;
import org.fetarute.fetaruteTCAddon.drive.driver.DriverProtection.Intervention;
import org.fetarute.fetaruteTCAddon.drive.dynamics.DriveDynamics;
import org.fetarute.fetaruteTCAddon.drive.dynamics.DriveMode;
import org.fetarute.fetaruteTCAddon.drive.dynamics.DriveParams;
import org.fetarute.fetaruteTCAddon.drive.dynamics.Notch;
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

  /** 同一组无向边反向登记时顺序相反，首次登记和重新确认均不能借用其位置表。 */
  @Test
  void reversedPathCannotInstallOrReplaceTheFence() {
    var reversed = new SectionPath(roster.nodes().reversed());
    assertThrows(
        IllegalArgumentException.class, () -> new SharedSection(roster, clock::get, reversed));
    assertThrows(
        IllegalArgumentException.class,
        () -> fail("反向路径被接纳 " + gate.lockedReplacement(reversed).roster().nodes()));
    assertFalse(gate.active());
  }

  /** 较长编组缩短共享范围后，多留出的固定边及其末端不得跟着前一次的出口共享。 */
  @Test
  void sharedPathKeepsEachRostersOwnExit() {
    var nodes = List.of("A", "B", "C", "D", "E", "F");
    var path = new SectionPath(nodes);
    var ends = List.of(100., 800., 1200., 1500., 1900.);
    var full = new SectionRoster(1, "local", roster.world(), nodes, ends, 3, roster.members());
    var shortExit = new SectionRoster(1, "local", roster.world(), nodes, ends, 2, roster.members());
    var first = new SharedSection(full, clock::get, path);
    var second = new SharedSection(shortExit, clock::get, path);
    var outgoing = OccupancyResource.forEdge(EdgeId.undirected(c, d));
    assertTrue(first.protects(outgoing));
    assertTrue(first.protects(OccupancyResource.forNode(d)));
    assertFalse(second.protects(outgoing));
    assertFalse(second.protects(OccupancyResource.forNode(d)));
    assertEquals(
        java.util.Set.of(OccupancyResource.forNode(b), edge, OccupancyResource.forNode(c)),
        second.resources());
    assertThrows(UnsupportedOperationException.class, () -> second.resources().clear());
    assertTrue(first.conflictsWith(second));
  }

  private ShadowFrame.Train train(int id, double head) {
    return train(id, head, 10);
  }

  private ShadowFrame.Train train(int id, double head, double speed) {
    return train(id, head, speed, 2);
  }

  private ShadowFrame.Train train(int id, double head, double speed, double decel) {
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
        decel,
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
    return publish(section, sequence, items, 0);
  }

  private MovingAuthority.Batch publish(
      SharedSection section, long sequence, List<ShadowFrame.Train> items, double room) {
    return publish(section, sequence, items, room, () -> true);
  }

  private MovingAuthority.Batch publish(
      SharedSection section,
      long sequence,
      List<ShadowFrame.Train> items,
      double room,
      BooleanSupplier current) {
    var evidence = new HashMap<UUID, FixedReplay.Evidence>();
    var grants = new ArrayList<MovingAuthority.Grant>();
    for (var t : items) {
      var span = section.roster();
      int at = SectionPlan.edgeAt(span.ends(), t.head());
      var req =
          request(
              t.name(),
              NodeId.of(span.nodes().get(at)),
              NodeId.of(span.nodes().get(at + 1)),
              AuthorizationPurpose.RUNTIME_MOVE);
      evidence.put(
          t.headId(),
          new FixedReplay.Evidence(req.movementPlanSnapshot().orElseThrow(), Optional.empty()));
      grants.add(
          new MovingAuthority.Grant(
              t, t.tail(), t.head() + room, t.head() + room, middle, 0, OptionalDouble.empty()));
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
    if (section.roster().stationSpan()) {
      source =
          new ShadowFrame(
              sequence,
              clock.get(),
              1200,
              8,
              24,
              items,
              source.fixedReplay(),
              OptionalDouble.of(720));
    }
    section.renew(
        source, batch, .75, current, new TrainObservations.Budget(clock.get(), clock::get));
    return batch;
  }

  /** WSD 后车 12.7 km/h 惰行逼近静止前车。逐拍重算取整许可和真实 B4 建立，不能等到 7 格才制动、6 格直接清零。 */
  @Test
  void coastingFollowerBrakesBeforeTheQuantizedStopAndCanRestart() {
    var config = DriveConfig.defaults();
    var dynamics = new DriveDynamics(new DriveParams(DriveMode.MU, 1, 1.2, 22, .5), config);
    dynamics.reset(3.55);
    double[] head = {666};
    var driver =
        new DriverLink(
            UUID.randomUUID(), "T2", null, () -> head[0], () -> clock.get() / 50_000_000);
    var green =
        new DriverDirective(
            SignalAspect.PROCEED,
            StopControlMode.BRAKING_TO_PLANNED_STOP,
            10,
            10,
            true,
            OptionalLong.empty(),
            null);
    boolean braking = false;
    for (int tick = 1; tick <= 240; tick++) {
      clock.addAndGet(50_000_000);
      double v = dynamics.speedBps();
      var leader = train(1, tick <= 200 ? 750 : 770, 0);
      publish(gate, tick, List.of(leader, train(2, head[0], v, 1.2), train(3, 240, 0)));
      var indication = gate.indication("T2").orElseThrow();
      driver.observeSection(indication, gate::fresh);
      var decision =
          driver.supervise(
              new DriverProtection.Input(
                  v,
                  v <= config.stoppedSpeedBps(),
                  green,
                  0,
                  0,
                  1.2,
                  dynamics.emergencyStoppingDistanceBlocks(),
                  dynamics.serviceResponseSeconds(),
                  false,
                  driver.serviceLatched()),
              config.driver(),
              tick);
      assertEquals(Intervention.NONE, decision.scoredIntervention());
      assertTrue(
          decision.intervention().ordinal() <= Intervention.SERVICE.ordinal(), "tick " + tick);
      if (!braking && decision.intervention() == Intervention.SERVICE) {
        assertTrue(indication.limit().orElseThrow().blocks() >= 8);
        braking = true;
      }
      Notch notch =
          decision.intervention() == Intervention.SERVICE
              ? Notch.B4
              : tick <= 200 || decision.tractionInhibited() ? Notch.N : Notch.P1;
      head[0] += dynamics.step(.05, notch, decision.sectionCapBps()) * .05;
      assertTrue(leader.tail() - head[0] >= 8);
      if (tick == 200) {
        assertTrue(braking);
        assertEquals(0, dynamics.speedBps());
      }
    }
    assertTrue(dynamics.speedBps() > 0);
  }

  /** 两站之间同一条边按里程跟驰。到站前预留整列和交接余量，不能凭站台预告申请下一条边。 */
  @Test
  void stationPairProtectsPlatformAndReleasesOnlyAfterClearance() {
    var pair = trains.subList(0, 2);
    var span =
        new SectionRoster(
            2,
            "local",
            roster.world(),
            List.of("A", "B", "C", "D", "E"),
            List.of(100., 800., 1000., 1200.),
            2,
            pair.stream().map(SectionRoster.Member::of).toList());
    var section = new SharedSection(span, clock::get);
    assertEquals(Optional.of(c), section.followingStop("T2"));
    assertTrue(section.followingStop("T1").isEmpty());
    assertTrue(gate.followingStop("T2").isEmpty());
    assertTrue(ledger.acquire(forward("T1")).allowed());
    assertFalse(ledger.canEnterPreview(forward("T2")).allowed());
    assertTrue(
        ledger.exchangeSectionFence(ledger.version(), Optional.empty(), Optional.of(section)));
    publish(section, 1, pair);
    assertTrue(ledger.acquire(forward("T2")).allowed());
    assertEquals(2, ledger.claimsOn(edge).size());
    assertFalse(section.permits(request("T2", c, d, AuthorizationPurpose.RUNTIME_MOVE)));
    assertFalse(section.permits(request("T2", c, d, AuthorizationPurpose.STATION_DEPARTURE)));
    assertFalse(section.permits(request("T2", c, b, AuthorizationPurpose.RUNTIME_MOVE)));
    assertFalse(section.permits(forward("T3")));
    clock.addAndGet(50_000_000);
    publish(section, 2, List.of(train(1, 940), train(2, 719, 0)));
    assertEquals(0, section.speed("T2"));
    clock.addAndGet(50_000_000);
    assertThrows(
        IllegalArgumentException.class,
        () -> publish(section, 3, List.of(train(1, 940), train(2, 720, 0))));
    assertFalse(section.fresh());
    assertEquals(2, ledger.claimsOn(edge).size());
    assertEquals(0, section.speed("T1"));
  }

  /** 后车已过第一个通过点时仍按实际到达站封顶，不能把第一个通过点当作到达站。 */
  @Test
  void stationPairUsesLastSharedEdgeAndKeepsBothFixedExits() {
    var pair = trains.subList(0, 2);
    var span =
        new SectionRoster(
            2,
            "local",
            roster.world(),
            List.of("A", "B", "WP1", "WP2", "C", "D", "E"),
            List.of(100., 300., 450., 800., 1000., 1200.),
            4,
            pair.stream().map(SectionRoster.Member::of).toList());
    var section = new SharedSection(span, clock::get);
    publish(section, 1, pair);
    assertEquals(Optional.of(c), section.followingStop("T2"));
    assertTrue(
        section.permits(request("T2", NodeId.of("WP2"), c, AuthorizationPurpose.RUNTIME_MOVE)));
    assertFalse(section.permits(request("T2", c, d, AuthorizationPurpose.STATION_DEPARTURE)));
    assertFalse(
        section.permits(request("T2", NodeId.of("WP2"), b, AuthorizationPurpose.RUNTIME_MOVE)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new SectionRoster(
                2, "local", roster.world(), span.nodes(), span.ends(), 3, span.members()));
    clock.addAndGet(50_000_000);
    assertThrows(
        IllegalArgumentException.class,
        () -> publish(section, 2, List.of(train(1, 940), train(2, 720, 0))));
    assertFalse(section.fresh());
  }

  private void start() {
    start(() -> true);
  }

  private void start(BooleanSupplier current) {
    assertTrue(ledger.acquire(forward("T1")).allowed());
    assertFalse(ledger.canEnterPreview(forward("T2")).allowed());
    assertTrue(ledger.exchangeSectionFence(ledger.version(), Optional.empty(), Optional.of(gate)));
    assertFalse(ledger.acquire(forward("T2")).allowed());
    publish(gate, 1, trains, 0, current);
  }

  /** 后车只跟到直接前车尾界。前车车头先过出口不算出清，独占出口不能被同向预告放行。 */
  @Test
  void fixedWindowStopsAtExitUntilThePrecedingTailClears() {
    start();
    assertTrue(gate.followingStop("T1").isEmpty());
    assertEquals(Optional.of(c), gate.followingStop("T2"));
    assertEquals(Optional.of(c), gate.followingStop("T3"));
    var exit = request("T1", c, d, AuthorizationPurpose.RUNTIME_MOVE);
    var outside = OccupancyResource.forEdge(EdgeId.undirected(c, d));
    clock.addAndGet(50_000_000);
    publish(gate, 2, List.of(train(1, 864), train(2, 500), train(3, 240)));
    assertEquals(Optional.of(c), gate.followingStop("T2"));
    assertTrue(ledger.acquire(exit).allowed());
    assertTrue(ledger.acquire(forward("T2")).allowed());
    var holder = ledger.claimsOn(outside).getFirst();
    assertFalse(gate.shares(forward("T2").asLookaheadPreview(), outside, holder));
    assertFalse(gate.permits(request("T2", c, d, AuthorizationPurpose.RUNTIME_MOVE)));
    clock.addAndGet(50_000_000);
    publish(gate, 3, List.of(train(1, 865), train(2, 500), train(3, 240)));
    assertTrue(gate.followingStop("T2").isEmpty());
    assertEquals(Optional.of(c), gate.followingStop("T3"));
    gate.freeze();
    assertTrue(gate.followingStop("T3").isEmpty());
    assertFalse(gate.permits(forward("T3")));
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

  /** 车头到 B 时上一帧仍从 A 申请。只准已提交 B 的车续办内边，不能假借进度跳过节点或越出选区。 */
  @Test
  void committedIntermediateSignNeedsBothPhysicalAndAuthorityCoverage() {
    var crossing = List.of(train(1, 750), train(2, 500), train(3, 100));
    var next = forward("T3");
    publish(gate, 1, List.of(train(1, 750), train(2, 500), train(3, 99.99)), 10);
    assertFalse(gate.permits(next));
    clock.addAndGet(50_000_000);
    publish(gate, 2, crossing);
    assertFalse(gate.permits(next));
    clock.addAndGet(50_000_000);
    publish(gate, 3, crossing, 10);
    assertFalse(gate.permits(next.withDirectedLastPassedGraphNode(Optional.of(a))));
    assertFalse(gate.permits(next.withDirectedLastPassedGraphNode(Optional.empty())));
    assertFalse(gate.permits(request("T3", c, d, AuthorizationPurpose.RUNTIME_MOVE)));
    assertFalse(gate.permits(request("T3", b, a, AuthorizationPurpose.RUNTIME_MOVE)));
    assertTrue(gate.permits(next));
    assertTrue(ledger.acquire(forward("T1")).allowed());
    var lead = ledger.claimsOn(edge);
    assertTrue(gate.shares(next.asLookaheadPreview(), edge, lead.getFirst()));
    assertFalse(
        gate.shares(
            next.withDirectedLastPassedGraphNode(Optional.empty()).asLookaheadPreview(),
            edge,
            lead.getFirst()));
    clock.addAndGet(BrakeTrial.MAX_GAP_NANOS);
    assertFalse(gate.permits(next));
  }

  /** WSD 两列同向车停车后，预告不能把同边伙伴重复当作零距离障碍，尤其不能用后车挡前车。 */
  @Test
  void sharedLookaheadStillRequiresTheLiveDirectedPath() {
    start();
    assertTrue(ledger.acquire(forward("T2")).allowed());
    long before = ledger.version();
    var lead = forward("T1").asLookaheadPreview();
    var rear = forward("T2").asLookaheadPreview();
    assertTrue(ledger.scanAdvisoryRisks(lead).isEmpty());
    assertTrue(ledger.scanAdvisoryRisks(rear).isEmpty());
    assertFalse(ledger.scanAdvisoryRisks(forward("T4").asLookaheadPreview()).isEmpty());
    assertFalse(ledger.scanAdvisoryRisks(forward("T2~a").asLookaheadPreview()).isEmpty());
    var reverse = request("T2", c, b, AuthorizationPurpose.RUNTIME_MOVE).asLookaheadPreview();
    assertFalse(ledger.scanAdvisoryRisks(reverse).isEmpty());
    assertEquals(before, ledger.version());
    assertEquals(2, ledger.claimsOn(edge).size());
    gate.freeze();
    assertFalse(ledger.scanAdvisoryRisks(lead).isEmpty());
    assertFalse(ledger.canEnterPreview(forward("T1")).allowed());
  }

  /** 双车停在同一边后失去监督。旧帧只能留住已有车身，绝不能让重申跳过首帧校验。 */
  @Test
  void budgetLockRetainsBothBodiesButNoMovement() {
    start();
    assertTrue(ledger.acquire(forward("T2")).allowed());
    gate.freeze();
    var replacement = gate.lockedReplacement(new SectionPath(roster.nodes()));
    assertTrue(
        ledger.exchangeSectionFence(ledger.version(), Optional.of(gate), Optional.of(replacement)));
    for (var name : List.of("T1", "T2")) {
      assertTrue(ledger.retainSectionFootprint(name, edge));
      assertFalse(ledger.holdsExactMovementClaims(name, List.of(edge)));
      assertEquals(0, replacement.speed(name));
      assertFalse(ledger.canEnterPreview(forward(name)).allowed());
    }
    assertFalse(ledger.retainSectionFootprint("T3", edge));
    assertEquals(2, ledger.claimsOn(edge).size());
    assertFalse(replacement.active());
    assertFalse(replacement.fresh());
  }

  /** 车头已经越过 C，车尾仍压住 B-C。后车已有前进许可时不允许先释放前车再尝试取回。 */
  @Test
  void rollingWindowDowngradesOnlyTheExistingOwnerUntilItsTailClears() {
    start();
    assertTrue(ledger.acquire(forward("T2")).allowed());
    clock.addAndGet(50_000_000);
    publish(gate, 2, List.of(train(1, 864), trains.get(1), trains.get(2)));
    long before = ledger.version();
    assertFalse(ledger.retainSectionFootprint("T3", edge));
    assertFalse(ledger.retainSectionFootprint("T1~a", edge));
    assertFalse(ledger.retainSectionFootprint("T1", OccupancyResource.forNode(c)));
    assertTrue(ledger.retainSectionFootprint("T1", edge));
    assertEquals(before + 1, ledger.version());
    assertTrue(ledger.retainSectionFootprint("T1", edge));
    assertEquals(before + 1, ledger.version());
    assertEquals(2, ledger.claimsOn(edge).size());
    assertTrue(
        ledger.claimsOn(edge).stream()
            .anyMatch(
                claim ->
                    claim.trainName().equals("T1")
                        && claim.role() == ClaimRole.PHYSICAL_FOOTPRINT));
    assertFalse(ledger.holdsExactMovementClaims("T1", List.of(edge)));
    assertTrue(ledger.holdsExactMovementClaims("T2", List.of(edge)));
    assertFalse(ledger.acquire(forward("T4")).allowed());
    clock.addAndGet(50_000_000);
    publish(gate, 3, List.of(train(1, 865), trains.get(1), trains.get(2)));
    assertFalse(ledger.retainSectionFootprint("T1", edge));
    assertTrue(ledger.releaseResource(edge, Optional.of("T1")));
    assertEquals("T2", ledger.claimsOn(edge).getFirst().trainName());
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
    var current = new AtomicBoolean(true);
    start(current::get);
    assertEquals(gate.speed("T2"), gate.requiredSpeed("T2"));
    assertThrows(IllegalArgumentException.class, () -> gate.requiredSpeed("T2~1"));
    assertTrue(ledger.canEnterPreview(forward("T2")).allowed());
    current.set(false);
    assertFalse(ledger.acquire(forward("T2")).allowed());
    assertEquals(0, gate.speed("T2"));
    assertThrows(IllegalArgumentException.class, () -> gate.requiredSpeed("T2"));
    assertEquals(0, gate.speed("T2~1"));
    assertTrue(Double.isInfinite(gate.speed("outside")));
  }

  /** 新帧仍在核对现场时，旧帧不能借用新帧的有效条件恢复速度或准入。 */
  @Test
  void validationOfNextFrameCannotReviveOldPermit() {
    var oldValid = new AtomicBoolean(true);
    start(oldValid::get);
    assertTrue(gate.speed("T2") > 0);
    clock.addAndGet(50_000_000);
    var checking = new AtomicBoolean();
    BooleanSupplier candidate =
        () -> {
          if (!checking.compareAndSet(false, true)) {
            return true;
          }
          oldValid.set(false);
          assertEquals(0, gate.speed("T2"));
          assertFalse(ledger.canEnterPreview(forward("T2")).allowed());
          return false;
        };
    assertThrows(IllegalArgumentException.class, () -> publish(gate, 2, trains, 0, candidate));
    assertTrue(checking.get());
    assertFalse(gate.active());
  }

  /** 校验过程中撤权后，本次读取也不能把刚才取得的许可交出去。 */
  @Test
  void revocationDuringReadInvalidatesTheCapturedFrame() {
    var revoke = new AtomicBoolean();
    start(
        () -> {
          if (revoke.get()) {
            gate.revoke();
          }
          return true;
        });
    assertTrue(gate.speed("T2") > 0);
    revoke.set(true);
    assertEquals(0, gate.speed("T2"));
    assertFalse(gate.active());
  }

  /** 现场复核恰好跨过 150 ms 时效的当次读取也要锁闭。 */
  @Test
  void expiryDuringReadCannotReturnSpeed() {
    var delay = new AtomicLong();
    start(
        () -> {
          clock.addAndGet(delay.getAndSet(0));
          return true;
        });
    clock.addAndGet(BrakeTrial.MAX_GAP_NANOS - 1);
    assertTrue(gate.speed("T2") > 0);
    delay.set(1);
    assertEquals(0, gate.speed("T2"));
    delay.set(1);
    assertTrue(gate.indication("T2").orElseThrow().locked());
    assertFalse(ledger.canEnterPreview(forward("T2")).allowed());
    assertEquals(1, delay.get());
  }

  private SectionTraffic.Zone waitingZone(Path directory) throws IOException {
    var plugin = mock(FetaruteTCAddon.class);
    var server = mock(Server.class);
    var scheduler = mock(BukkitScheduler.class);
    when(plugin.getDataFolder()).thenReturn(directory.toFile());
    when(plugin.getServer()).thenReturn(server);
    when(server.getScheduler()).thenReturn(scheduler);
    when(scheduler.runTaskTimer(eq(plugin), any(Runnable.class), eq(1L), eq(1L)))
        .thenReturn(mock(BukkitTask.class));
    var traffic = new SectionTraffic(plugin, ledger, mock(RuntimeDispatchService.class));
    assertTrue(ledger.acquire(forward("T1")).allowed());
    var zone =
        traffic.arm(
            roster,
            new SectionPath(roster.nodes()),
            ledger.version(),
            new TrainObservations.Budget(clock.get(), clock::get),
            Map.of(),
            false);
    traffic.finish();
    assertEquals(roster, new SectionRoster.Journal(directory).read().getFirst());
    return zone;
  }

  /** 未获得过首帧时超时，必须在锁闭状态重新攒够连续资格，不得使用先前的确认。 */
  @Test
  void firstMissKeepsTheFenceWhileEligibilityRebuilds(@TempDir Path directory) throws IOException {
    var zone = waitingZone(directory);
    var guard = mock(TickSupervision.class);
    var observations = mock(TrainObservations.class);
    assertTrue(zone.miss(1, observations, guard));
    verify(guard).interrupt();
    for (int tick = 2; tick <= 3; tick++) {
      clock.addAndGet(50_000_000L);
      var batch = publish(gate, tick, trains);
      var frame = new ShadowFrame(tick, clock.get(), 1200, 8, 24, trains);
      assertTrue(
          zone.advance(
              frame,
              batch,
              observations,
              guard,
              .75,
              () -> true,
              new TrainObservations.Budget(clock.get(), clock::get)));
      assertFalse(zone.live());
      assertFalse(ledger.acquire(forward("T2")).allowed());
    }
    assertFalse(zone.miss(4, observations, guard));
    verifyNoInteractions(observations);
  }

  /** 确认和首次许可之间没有旧许可可查。即使名单已经写完，也必须检查这一帧的连续资格。 */
  @Test
  void delayedFirstPermitCannotUsePreStallConfirmation(@TempDir Path directory) throws IOException {
    var zone = waitingZone(directory);
    var guard = mock(TickSupervision.class);
    var observations = mock(TrainObservations.class);
    clock.addAndGet(BrakeTrial.MAX_GAP_NANOS);
    var budget = new TrainObservations.Budget(clock.get(), clock::get);
    var frame = new ShadowFrame(4, clock.get(), 1200, 8, 24, trains);
    var batch = publish(gate, 4, trains);
    when(guard.eligible(4)).thenReturn(false);
    var failure =
        assertThrows(
            IllegalArgumentException.class,
            () -> zone.advance(frame, batch, observations, guard, .75, () -> true, budget));
    assertEquals("section-continuity", failure.getMessage());
    verifyNoInteractions(observations);
    assertFalse(zone.live());
    assertFalse(ledger.acquire(forward("T2")).allowed());
    assertEquals(1, ledger.claimsOn(edge).size());
  }

  /** 最后一次同步复核也在两毫秒内，检查过程中禁止提前发布新许可。 */
  @Test
  void finalValidationCannotPublishAnOverBudgetFrame() {
    BooleanSupplier current =
        () -> {
          assertFalse(gate.active());
          clock.addAndGet(TrainObservations.Budget.LIMIT_NANOS);
          return true;
        };
    assertThrows(
        TrainObservations.BudgetExceeded.class, () -> publish(gate, 1, trains, 0, current));
    assertFalse(gate.active());
    assertEquals(0, gate.speed("T2"));
    assertTrue(gate.indication("T2").orElseThrow().locked());
    assertFalse(gate.coversBody("T2", edge));
  }

  /** 只允许原车在最后一次完整边界内制动。丢失的一拍不能转成新许可或延长时效。 */
  @Test
  void oneBudgetMissOnlyTightensAndRequiresTheVeryNextFrame() {
    start();
    assertTrue(ledger.acquire(forward("T2")).allowed());
    clock.addAndGet(50_000_000L);
    var base = publish(gate, 2, trains, 30);
    var observations = mock(TrainObservations.class);
    when(observations.holdsToken(any(), any())).thenReturn(true);
    var claims = ledger.claimsOn(edge);
    clock.addAndGet(50_000_000L);
    assertSame(
        base,
        gate.brake(3, ledger.version(), (i, train) -> i == 0 ? 0 : 8, observations).orElseThrow());
    assertTrue(gate.limitsValid());
    assertFalse(gate.fresh());
    assertThrows(IllegalStateException.class, gate::following);
    assertEquals(0, gate.speed("T1"));
    assertTrue(gate.speed("T2") > 0 && gate.speed("T2") < 8);
    var link = new DriverLink(UUID.randomUUID(), "T2", null, () -> 0, clock::get);
    var cab = new SectionTraffic.Cab(link, true);
    var indication = cab.publish(gate, "T2");
    assertEquals(indication, link.section().orElseThrow());
    var limit = indication.limit().orElseThrow();
    assertTrue(limit.blocks() < 30);
    assertEquals(gate.speed("T2"), limit.capBps());
    assertTrue(limit.capBps() <= trains.get(1).brakingLimit(limit.blocks(), .75));
    for (String train : List.of("T1", "T2", "T3", "outsider")) {
      assertFalse(ledger.acquire(forward(train)).allowed());
    }
    assertEquals(claims, ledger.claimsOn(edge));
    clock.addAndGet(50_000_000L);
    publish(gate, 4, trains, 30);
    assertTrue(gate.fresh());
    assertTrue(ledger.canEnterPreview(forward("T2")).allowed());
  }

  /** 预算在下发后才耗尽时使用上一批保护，第二次丢拍、150 ms 到期都不能继续制动授权。 */
  @Test
  void lateMissCannotRefreshDeadlineOrSurviveASecondMiss() {
    start();
    clock.addAndGet(50_000_000L);
    var old = publish(gate, 2, trains, 15);
    clock.addAndGet(50_000_000L);
    publish(gate, 3, trains, 45);
    var observations = mock(TrainObservations.class);
    when(observations.holdsToken(any(), any())).thenReturn(true);
    assertSame(old, gate.brake(3, ledger.version(), (i, train) -> 9, observations).orElseThrow());
    assertTrue(gate.indication("T2").orElseThrow().limit().orElseThrow().blocks() < 15);
    assertTrue(gate.brake(4, ledger.version(), (i, train) -> 9, observations).isEmpty());
    clock.set(old.sampledAt() + BrakeTrial.MAX_GAP_NANOS);
    assertFalse(gate.limitsValid());
    assertEquals(0, gate.speed("T2"));
    assertThrows(IllegalArgumentException.class, () -> publish(gate, 4, trains));
    assertFalse(gate.active());
  }

  /** 现场改动、换票或漏了不止一拍时均不得恢复旧许可。 */
  @Test
  void brakeCannotBypassRevocationIdentityOrFixedToken() {
    var valid = new AtomicBoolean(true);
    start(valid::get);
    clock.addAndGet(50_000_000L);
    publish(gate, 2, trains, 30, valid::get);
    var observations = mock(TrainObservations.class);
    assertTrue(gate.brake(4, ledger.version(), (i, train) -> 9, observations).isEmpty());
    assertTrue(gate.brake(3, ledger.version() + 1, (i, train) -> 9, observations).isEmpty());
    assertTrue(gate.brake(3, ledger.version(), (i, train) -> 9, observations).isEmpty());
    when(observations.holdsToken(any(), any())).thenReturn(true);
    assertTrue(gate.brake(3, ledger.version(), (i, train) -> 9, observations).isPresent());
    valid.set(false);
    assertFalse(gate.limitsValid());
    assertThrows(IllegalArgumentException.class, () -> publish(gate, 4, trains));
    assertFalse(gate.active());
  }

  /** 本拍下发到一半才触及截止时间时，回退不能放宽刚刚收紧的终点。 */
  @Test
  void lateMissKeepsTheMoreRestrictiveNewBoundary() {
    start();
    clock.addAndGet(50_000_000L);
    publish(gate, 2, trains, 30);
    clock.addAndGet(50_000_000L);
    publish(gate, 3, trains, 0);
    var observations = mock(TrainObservations.class);
    when(observations.holdsToken(any(), any())).thenReturn(true);
    assertTrue(gate.brake(3, ledger.version(), (i, train) -> 9, observations).isPresent());
    assertTrue(gate.indication("T2").orElseThrow().prohibitsMovement());
    assertEquals(0, gate.speed("T2"));
    assertTrue(gate.coversBody("T2", edge));
  }

  /** 在最终核验期间耗尽预算时必须先撤下旧许可，降级后也只保留制动能力。 */
  @Test
  void interruptedRenewalCannotLeaveTheFormerPermitExecutable() {
    start();
    clock.addAndGet(50_000_000L);
    var old = publish(gate, 2, trains, 30);
    clock.addAndGet(50_000_000L);
    assertThrows(
        TrainObservations.BudgetExceeded.class,
        () ->
            publish(
                gate,
                3,
                trains,
                30,
                () -> {
                  clock.addAndGet(TrainObservations.Budget.LIMIT_NANOS);
                  return true;
                }));
    assertEquals(0, gate.speed("T2"));
    assertFalse(ledger.canEnterPreview(forward("T2")).allowed());
    var observations = mock(TrainObservations.class);
    when(observations.holdsToken(any(), any())).thenReturn(true);
    assertSame(old, gate.brake(3, ledger.version(), (i, train) -> 9, observations).orElseThrow());
    assertTrue(gate.speed("T2") > 0 && gate.speed("T2") < 9);
    assertFalse(ledger.canEnterPreview(forward("T2")).allowed());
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
    var remaining = gate.following();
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

  private SectionRoster secondRoster(List<String> nodes) {
    return new SectionRoster(
        1,
        "local",
        roster.world(),
        nodes,
        roster.ends(),
        2,
        List.of(train(4, 750), train(5, 500)).stream().map(SectionRoster.Member::of).toList());
  }

  /** 人工恢复和逐拍监督必须核对相同字段。单独换票、换任务或调转编组也须拒绝原授权。 */
  @Test
  void recoveryAndRenewalRequireTheSameOrderedIdentity() {
    var cars = List.of(UUID.randomUUID(), UUID.randomUUID());
    var service =
        new ShadowFrame.Service(
            Optional.of("ticket"), Optional.of("duty"), Optional.of("uid"), Optional.of("run"));
    var train =
        new ShadowFrame.Train(
            "T", cars, service, "R", route, 1, 500, 450, 0, 1, 2, SignalAspect.PROCEED);
    var expected = SectionRoster.Member.of(train);
    assertTrue(expected.matches(train));
    assertEquals(expected, SectionRoster.Member.of(train));
    for (var changed :
        List.of(
            new SectionRoster.Member("t", route, "R", cars, "uid", "run", "ticket", "duty"),
            new SectionRoster.Member(
                "T", UUID.randomUUID(), "R", cars, "uid", "run", "ticket", "duty"),
            new SectionRoster.Member("T", route, "S", cars, "uid", "run", "ticket", "duty"),
            new SectionRoster.Member(
                "T", route, "R", cars.reversed(), "uid", "run", "ticket", "duty"),
            new SectionRoster.Member("T", route, "R", cars, "", "run", "ticket", "duty"),
            new SectionRoster.Member("T", route, "R", cars, "uid", "", "ticket", "duty"),
            new SectionRoster.Member("T", route, "R", cars, "uid", "run", "", "duty"),
            new SectionRoster.Member("T", route, "R", cars, "uid", "run", "ticket", ""))) {
      assertFalse(changed.matches(train));
      assertFalse(expected.equals(changed));
    }
  }

  /** 两份同交路名单可以并存，固定缓冲、运营身份和车身不能跨区复用。 */
  @Test
  void independentFencesRevokeOnlyTheirOwnMembers() {
    start();
    var second = secondRoster(List.of("E", "F", "G", "H"));
    var other = new SharedSection(second, clock::get);
    var overlap = new SharedSection(secondRoster(List.of("C", "D", "G", "H")), clock::get);
    assertFalse(
        ledger.exchangeSectionFence(ledger.version(), Optional.empty(), Optional.of(overlap)));
    var member = second.members().getFirst();
    var alias =
        new SectionRoster.Member(member.name(), route, "R", member.cars(), "UID4", "UID1", "", "");
    var duplicate =
        new SectionRoster(
            1,
            "local",
            roster.world(),
            second.nodes(),
            second.ends(),
            2,
            List.of(alias, second.members().getLast()));
    assertTrue(gate.conflictsWith(new SharedSection(duplicate, clock::get)));
    var f = NodeId.of("F");
    var g = NodeId.of("G");
    var leader = request("T4", f, g, AuthorizationPurpose.RUNTIME_MOVE);
    var follower = request("T5", f, g, AuthorizationPurpose.RUNTIME_MOVE);
    assertTrue(ledger.acquire(leader).allowed());
    assertFalse(ledger.canEnterPreview(follower).allowed());
    assertTrue(ledger.exchangeSectionFence(ledger.version(), Optional.empty(), Optional.of(other)));
    publish(other, 1, List.of(train(4, 750), train(5, 500)));
    assertTrue(ledger.acquire(follower).allowed());
    assertTrue(ledger.acquire(forward("T2")).allowed());
    assertFalse(
        ledger.canEnterPreview(request("T2", f, g, AuthorizationPurpose.RUNTIME_MOVE)).allowed());
    assertTrue(ledger.releaseByTrain("T1") > 0);
    assertFalse(gate.fresh());
    assertTrue(other.fresh());
    assertTrue(ledger.canEnterPreview(follower).allowed());
    assertFalse(ledger.canEnterPreview(forward("outsider")).allowed());
  }

  private SectionTraffic traffic(
      Path directory, FetaruteTCAddon plugin, BukkitScheduler scheduler) {
    var server = mock(Server.class);
    when(plugin.getLoggerManager())
        .thenReturn(mock(org.fetarute.fetaruteTCAddon.utils.LoggerManager.class));
    when(plugin.getDataFolder()).thenReturn(directory.toFile());
    when(plugin.getServer()).thenReturn(server);
    when(server.getScheduler()).thenReturn(scheduler);
    when(scheduler.runTaskTimer(eq(plugin), any(Runnable.class), eq(1L), eq(1L)))
        .thenReturn(mock(BukkitTask.class));
    return new SectionTraffic(plugin, ledger, mock(RuntimeDispatchService.class));
  }

  /** 新区登记和交接使用同一份快照，既有区间的封锁不能被后写覆盖。 */
  @Test
  void twoZonesShareWatchdogAndPersistTogether(@TempDir Path directory) throws IOException {
    var scheduler = mock(BukkitScheduler.class);
    var plugin = mock(FetaruteTCAddon.class);
    var traffic = traffic(directory, plugin, scheduler);
    var journal = new SectionRoster.Journal(directory);
    var second = secondRoster(List.of("E", "F", "G", "H"));
    var budget = new TrainObservations.Budget(clock.get(), clock::get);
    traffic.arm(roster, new SectionPath(roster.nodes()), ledger.version(), budget, Map.of(), true);
    traffic.finish();
    clock.addAndGet(TrainObservations.Budget.LIMIT_NANOS);
    assertThrows(
        TrainObservations.BudgetExceeded.class,
        () ->
            traffic.arm(
                second, new SectionPath(second.nodes()), ledger.version(), budget, Map.of(), true));
    assertEquals(List.of(roster), journal.read());
    traffic.arm(
        second,
        new SectionPath(second.nodes()),
        ledger.version(),
        new TrainObservations.Budget(clock.get(), clock::get),
        Map.of(),
        true);
    traffic.finish();
    verify(scheduler, times(1)).runTaskTimer(eq(plugin), any(Runnable.class), eq(1L), eq(1L));
    assertEquals(List.of(roster, second), journal.read());
    assertEquals(8, traffic.protectedNodes().size());
    assertEquals("LOCKED", traffic.mode());
    journal.replace(List.of(second));
    assertEquals(List.of(second), journal.read());
    var file = directory.resolve("cbtc-occupied.json");
    java.nio.file.Files.writeString(file, new com.google.gson.Gson().toJson(roster));
    assertEquals(List.of(roster), journal.read());
    java.nio.file.Files.writeString(file, "[]");
    assertThrows(IOException.class, journal::read);
  }

  /** 日志目录不可写时第一份封锁仍在。即使文件系统恢复，另一区也不能覆盖失败的提交。 */
  @Test
  void failedSnapshotCannotBeOverwrittenByAnotherZone(@TempDir Path directory) throws IOException {
    var traffic = traffic(directory, mock(FetaruteTCAddon.class), mock(BukkitScheduler.class));
    var budget = new TrainObservations.Budget(clock.get(), clock::get);
    var obstruction = java.nio.file.Files.createDirectory(directory.resolve("cbtc-occupied.tmp"));
    traffic.arm(roster, new SectionPath(roster.nodes()), ledger.version(), budget, Map.of(), true);
    traffic.finish();
    java.nio.file.Files.delete(obstruction);
    var other = secondRoster(List.of("E", "F", "G", "H"));
    var failure =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                traffic.arm(
                    other,
                    new SectionPath(other.nodes()),
                    ledger.version(),
                    budget,
                    Map.of(),
                    true));
    assertEquals("section-storage", failure.getMessage());
    assertEquals("LOCKED", traffic.mode());
    assertEquals(roster.nodes(), traffic.protectedNodes());
    assertFalse(java.nio.file.Files.exists(directory.resolve("cbtc-occupied.json")));
  }

  @Test
  void restartRestoresOnlyLockAndRequiresExactIdentity(@TempDir Path dir) throws IOException {
    var journal = new SectionRoster.Journal(dir);
    assertTrue(journal.read().isEmpty());
    journal.replace(List.of(roster));
    var restored = new SectionRoster.Journal(dir).read().getFirst();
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
    journal.replace(List.of(roster.following()));
    assertEquals(2, journal.read().getFirst().members().size());
    journal.replace(List.of());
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
    assertFalse(cab.holdsStopped(handle, drive, false, true));
    var indication = cab.publish(gate, "T2");
    assertEquals(gate.requiredSpeed("T2"), indication.limit().orElseThrow().capBps());
    assertEquals(indication, link.section().orElseThrow());
    assertFalse(cab.holdsStopped(handle, drive, false, true));
    link.observeSection(indication.freeze(), () -> false);
    assertFalse(cab.holdsStopped(handle, drive, false, false));
    assertTrue(cab.holdsStopped(handle, drive, false, true));
    when(handle.isMoving()).thenReturn(true);
    assertFalse(cab.holdsStopped(handle, drive, false, true));
    when(handle.isMoving()).thenReturn(false);
    when(drive.sectionDriver(properties, true)).thenReturn(Optional.empty());
    assertFalse(cab.holdsStopped(handle, drive, false, true));
    when(drive.sectionDriver(properties, true)).thenReturn(Optional.of(link));
    link.enterAto();
    assertFalse(cab.holdsStopped(handle, drive, false, true));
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
    var next = gate.following();
    var leader = next.indication("T2").orElseThrow();
    assertEquals(1, leader.position());
    assertEquals(following.limit(), leader.limit());
    clock.addAndGet(BrakeTrial.MAX_GAP_NANOS);
    assertEquals(following.freeze(), gate.indication("T2").orElseThrow());
    assertFalse(gate.sharedClaim("T2", claim));
  }
}
