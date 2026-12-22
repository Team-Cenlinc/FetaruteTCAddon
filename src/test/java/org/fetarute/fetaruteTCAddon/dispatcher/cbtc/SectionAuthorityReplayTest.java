package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.cbtc.SectionAuthorityReplay.Crossing;
import org.fetarute.fetaruteTCAddon.dispatcher.cbtc.SectionAuthorityReplay.Round;
import org.fetarute.fetaruteTCAddon.dispatcher.cbtc.SectionAuthorityReplay.Window;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.route.RouteId;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ClaimRole;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.DirectedTraversalContext;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.DirectedTraversalContext.DirectedEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyRequest;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyRequestBuilder;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.OccupancyResource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.ResourceIntent;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy.SignalAspect;
import org.junit.jupiter.api.Test;

/** 合成无岔区间。每次申请均包含原占用资源和有向行车计划，不依赖服务器或调度任务。 */
class SectionAuthorityReplayTest {
  private final NodeId a = NodeId.of("AA"),
      b = NodeId.of("WP"),
      c = NodeId.of("CC"),
      d = NodeId.of("DD");
  private final EdgeId ab = EdgeId.undirected(a, b),
      bc = EdgeId.undirected(b, c),
      cd = EdgeId.undirected(c, d);
  private final OccupancyResource first = OccupancyResource.forEdge(ab),
      second = OccupancyResource.forEdge(bc),
      middle = OccupancyResource.forNode(b),
      platform = OccupancyResource.forNode(c),
      onward = OccupancyResource.forEdge(cd),
      far = OccupancyResource.forNode(d),
      conflict = OccupancyResource.forConflict("switcher:yard");
  private final UUID world = UUID.randomUUID();
  private final SectionPlan plan =
      new SectionPlan(
          List.of(
              node(a, NodeType.STATION), node(b, NodeType.AUTO_BLOCK), node(c, NodeType.STATION)),
          List.of(ab, bc),
          Map.of(route(1), "R1", route(2), "R2"),
          Set.of(),
          639);
  private final SectionAuthorityReplay replay = create(List.of());

  private RailNode node(NodeId id, NodeType type) {
    return new SignRailNode(id, type, new Vector(), Optional.empty(), Optional.empty());
  }

  private UUID route(int id) {
    return new UUID(0, id);
  }

  private SectionAuthorityReplay create(List<OccupancyRequest> fixed) {
    return new SectionAuthorityReplay(
        "east",
        world,
        7,
        plan,
        List.of(310.25, 640.0),
        fixed,
        Map.of(platform, 640.0, onward, 645.0, far, 645.0));
  }

  private ShadowFrame.Train train(int id, double head) {
    return new ShadowFrame.Train(
        "T" + id,
        List.of(new UUID(1, id)),
        new ShadowFrame.Service(
            Optional.of("ticket" + id),
            Optional.empty(),
            Optional.of("uid" + id),
            Optional.empty()),
        "R" + id,
        route(id),
        1,
        head,
        head - 10,
        10,
        0,
        4,
        SignalAspect.PROCEED);
  }

  private OccupancyRequest fixed(String name, OccupancyResource... resources) {
    return new OccupancyRequest(
        name, Optional.empty(), Instant.EPOCH, List.of(resources), Map.of());
  }

  private Window window(
      SectionAuthorityReplay subject,
      ShadowFrame.Train train,
      double end,
      OccupancyResource... extra) {
    var resources = new ArrayList<>(List.of(first, middle, second));
    resources.addAll(List.of(extra));
    var path = train.head() <= 310.25 ? List.of(a, b, c, d) : List.of(b, c, d);
    return new Window(request(subject, train, path, resources), end);
  }

  private OccupancyRequest request(
      SectionAuthorityReplay subject,
      ShadowFrame.Train train,
      List<NodeId> path,
      List<OccupancyResource> resources) {
    var directed = new ArrayList<DirectedEdge>();
    for (int i = 1; i < path.size(); i++) {
      var from = path.get(i - 1);
      var to = path.get(i);
      directed.add(new DirectedEdge(EdgeId.undirected(from, to), from, to));
    }
    var route = Optional.of(RouteId.of(train.routeCode()));
    var ctx =
        new DirectedTraversalContext(
            train.name(),
            route,
            train.routeIndex(),
            Optional.of(path.getFirst()),
            Optional.empty(),
            Optional.of(path.getFirst()),
            Optional.of(path.get(1)),
            path,
            directed,
            Map.of(),
            Map.of(),
            "test",
            subject.revision().number(),
            1,
            "request",
            Optional.empty());
    return new OccupancyRequest(train.name(), route, Instant.EPOCH, resources, Map.of())
        .withDirectedContext(Optional.of(ctx));
  }

  private Round round(
      SectionAuthorityReplay subject,
      int tick,
      List<ShadowFrame.Train> trains,
      Window... requests) {
    return new Round(
        subject.revision(),
        new ShadowFrame(tick, tick * 100_000_000L, 640, 2, 8, trains),
        List.of(requests),
        List.of());
  }

  private Window downstream(ShadowFrame.Train train) {
    return train.head() <= 640
        ? window(replay, train, 700, platform, onward, far)
        : new Window(request(replay, train, List.of(c, d), List.of(platform, onward, far)), 700);
  }

  private Crossing crossing(SectionAuthorityReplay.Token old, ShadowFrame.Train next) {
    return new Crossing(old, next, downstream(next));
  }

  private boolean cross(int tick, Crossing proof) {
    var next = round(replay, tick, List.of());
    return replay.commit(
        new Round(next.expected(), next.frame(), List.of(), List.of(proof)), tick * 100_000_000L);
  }

  private ShadowFrame.Train sample(
      double head, double tail, double speed, int index, SignalAspect aspect) {
    var t = train(1, head);
    return new ShadowFrame.Train(
        t.name(),
        t.cars(),
        t.service(),
        t.routeCode(),
        t.route(),
        index,
        head,
        tail,
        speed,
        t.accel(),
        t.decel(),
        aspect);
  }

  @Test
  void acceptsBuilderWindowsWithOptionalRearGuardButNeverPromotesProtection() {
    var graph =
        new SimpleRailGraph(
            Map.of(a, plan.nodes().get(0), b, plan.nodes().get(1), c, plan.nodes().get(2)),
            Map.of(
                ab, new RailEdge(ab, a, b, 310, 20, true, Optional.empty()),
                bc, new RailEdge(bc, b, c, 329, 20, true, Optional.empty())),
            Set.of());
    var before = sample(310, 300, 10, 0, SignalAspect.PROCEED);
    var t = train(1, 311);
    for (int rear : List.of(0, 1)) {
      var subject = create(List.of());
      var builder = new OccupancyRequestBuilder(graph, 2, 1, rear, 0);
      var entry =
          builder
              .buildFromNodes(
                  "T1", Optional.of(RouteId.of("R1")), List.of(a, b, c), 0, Instant.EPOCH, 0)
              .orElseThrow()
              .withDirectedOccupancyVersion(0)
              .withDirectedProgressVersion(0);
      assertTrue(
          subject.commit(round(subject, 1, List.of(before), new Window(entry, 600)), 100_000_000));
      var req =
          builder
              .buildFromNodes(
                  "T1", Optional.of(RouteId.of("R1")), List.of(a, b, c), 1, Instant.EPOCH, 0)
              .orElseThrow()
              .withDirectedOccupancyVersion(1)
              .withDirectedProgressVersion(1);
      var intents = new java.util.HashMap<>(req.resourceIntents());
      intents.put(second, ResourceIntent.PROTECTIVE_RETAIN);
      assertFalse(
          subject.commit(
              round(subject, 2, List.of(t), new Window(req.withResourceIntents(intents), 600)),
              200_000_000));
      assertTrue(subject.commit(round(subject, 2, List.of(t), new Window(req, 600)), 200_000_000));
      assertFalse(subject.canEnterFixed(fixed("other", first)));
      assertFalse(subject.canEnterFixed(fixed("other", platform)));
      if (rear == 1) {
        assertTrue(
            subject.claims().stream()
                .anyMatch(
                    claim ->
                        claim.resource().equals(first)
                            && claim.role() == ClaimRole.PROTECTIVE_RETAIN));
      } else {
        assertTrue(
            subject.claims().stream()
                .anyMatch(
                    claim ->
                        claim.resource().equals(first)
                            && claim.role() == ClaimRole.PHYSICAL_FOOTPRINT));
      }
    }
  }

  @Test
  void brakingAfterStopDoesNotRestoreAnOldMovementGrant() {
    var t = train(1, 100);
    assertTrue(replay.commit(round(replay, 1, List.of(t), window(replay, t, 300)), 100_000_000));
    var stop = sample(101, 91, 10, 1, SignalAspect.STOP);
    assertTrue(
        replay.commit(round(replay, 2, List.of(stop), window(replay, stop, 300)), 200_000_000));
    for (var invalid :
        List.of(
            train(1, 102),
            sample(102, 92, 10, 1, SignalAspect.STOP),
            sample(101.98, 91.98, 9.6, 1, SignalAspect.PROCEED))) {
      assertFalse(
          replay.commit(
              round(replay, 3, List.of(invalid), window(replay, invalid, 300)), 300_000_000));
    }
    var brake = sample(101.98, 91.98, 9.6, 1, SignalAspect.STOP);
    assertTrue(
        replay.commit(round(replay, 3, List.of(brake), window(replay, brake, 300)), 300_000_000));
    var held = replay.token("T1").orElseThrow();
    assertEquals(SignalAspect.STOP, held.aspect());
    assertEquals(brake.head(), held.end());
    assertEquals(296, held.protectedThrough());
  }

  @Test
  void sharesOnlyVerifiedResourcesAndKeepsExactEnd() {
    var front = train(1, 450);
    var rear = train(2, 350);
    var batch =
        round(
            replay,
            1,
            List.of(rear, front),
            window(replay, rear, 416.75),
            window(replay, front, 620));
    var preview = replay.preview(batch, 100_000_000).orElseThrow();
    assertTrue(replay.claims().isEmpty());
    assertEquals(0, replay.revision().number());
    assertTrue(replay.commit(batch, 100_000_000));
    var token = replay.token("T2").orElseThrow();
    assertEquals(preview.get("t2"), token);
    assertEquals(412.75, token.end());
    assertEquals(102.5, token.offset());
    assertEquals(bc, token.edge());
    assertEquals(
        2, replay.claims().stream().filter(claim -> claim.resource().equals(second)).count());
    for (var resource : List.of(first, second, middle)) {
      assertFalse(replay.canEnterFixed(fixed("other", resource)));
      assertFalse(replay.canEnterFixed(fixed("T2~a", resource)));
    }
    assertTrue(replay.canEnterFixed(fixed("other", platform)));
    assertFalse(replay.commit(batch, 100_000_001));
    assertFalse(create(List.of()).commit(batch, 100_000_000));
  }

  @Test
  void deniesPartialWindowsOpposingTrafficAndStaleEvidence() {
    var t = train(1, 120);
    var normal = window(replay, t, 300);
    var original = normal.request();
    for (var invalid :
        List.of(
            request(replay, t, List.of(c, b, a), List.of(first, middle, second)),
            request(replay, t, List.of(a, b, c), List.of(first, second)),
            request(replay, t, List.of(a, b, d), List.of(first, middle, second)),
            original.withDirectedOccupancyVersion(1),
            original.asLookaheadPreview(),
            fixed("T1", first))) {
      assertFalse(
          replay.commit(round(replay, 1, List.of(t), new Window(invalid, 300)), 100_000_000));
    }
    for (double end : List.of(100.0, 641.0, Double.NaN, Double.POSITIVE_INFINITY)) {
      assertFalse(replay.commit(round(replay, 1, List.of(t), window(replay, t, end)), 100_000_000));
    }
    var valid = round(replay, 1, List.of(t), normal);
    assertFalse(replay.commit(valid, 99_999_999));
    assertFalse(replay.commit(valid, 500_000_000));
    assertTrue(replay.claims().isEmpty());
  }

  @Test
  void blockedPlatformOrConflictDoesNotPartiallyCommit() {
    var rear = train(1, 100);
    var front = train(2, 200);
    for (var resource : List.of(platform, conflict, first)) {
      var subject = create(List.of(fixed("owner", resource)));
      var before = subject.claims();
      var batch =
          round(
              subject,
              1,
              List.of(rear, front),
              window(subject, front, 400),
              window(subject, rear, 180, resource));
      assertTrue(subject.preview(batch, 100_000_000).isEmpty());
      assertFalse(subject.commit(batch, 100_000_000));
      assertEquals(before, subject.claims());
      assertEquals(0, subject.revision().number());
    }
    var both =
        round(
            replay,
            1,
            List.of(front, rear),
            window(replay, rear, 180, platform),
            window(replay, front, 400, platform));
    assertFalse(replay.commit(both, 100_000_000));
    assertTrue(replay.claims().isEmpty());
  }

  @Test
  void fixedIndexReplaysOnlyConnectedRequestsInOriginalOrder() {
    var distant =
        java.util.stream.IntStream.range(0, 1000)
            .mapToObj(i -> fixed("owner" + i, OccupancyResource.forNode(NodeId.of("OUT" + i))))
            .toList();
    var requests = new ArrayList<>(distant);
    var indirect = fixed("indirect", conflict, far);
    var direct = fixed("direct", conflict, platform);
    requests.add(indirect);
    requests.add(direct);
    var index = new SectionAuthorityReplay.FixedIndex(requests);
    assertEquals(List.of(indirect, direct), index.related(List.of(fixed("change", platform))));
    assertTrue(index.related(List.of(fixed("change", onward))).isEmpty());
    var subject = create(distant);
    var t = train(1, 450);
    assertTrue(
        subject.commit(
            round(subject, 1, List.of(t), window(subject, t, 600, platform)), 100_000_000L));
    var remote = distant.getFirst().resources().getFirst();
    assertFalse(subject.canEnterFixed(fixed("other", remote)));
    assertFalse(subject.canEnterFixed(fixed("other", platform)));
    assertTrue(subject.claims().stream().anyMatch(claim -> claim.resource().equals(remote)));
    assertFalse(
        subject.commit(
            round(subject, 2, List.of(t), window(subject, t, 600, platform, remote)),
            200_000_000L));
    assertEquals(1, subject.revision().number());
  }

  @Test
  void occupiedExitCannotBeBypassedByOmittingEitherBoundaryNode() {
    var t = train(1, 620);
    var blocked = create(List.of(fixed("other", far)));
    for (var incomplete :
        List.of(
            window(blocked, t, 640, platform, onward),
            window(blocked, t, 640, platform, onward, far),
            window(blocked, t, 640, onward, far))) {
      assertFalse(blocked.commit(round(blocked, 1, List.of(t), incomplete), 100_000_000L));
    }
    var protectedOnly =
        window(replay, t, 640, platform, onward, far)
            .request()
            .withResourceIntents(Map.of(far, ResourceIntent.PROTECTIVE_RETAIN));
    assertFalse(
        replay.commit(round(replay, 1, List.of(t), new Window(protectedOnly, 640)), 100_000_000L));
    var stopped = sample(630, 620, 0, 1, SignalAspect.PROCEED);
    var occupied = create(List.of(fixed("other", platform)));
    assertFalse(
        occupied.commit(
            round(occupied, 1, List.of(stopped), window(occupied, stopped, 640)), 100_000_000L));
    assertTrue(
        occupied.commit(
            round(occupied, 1, List.of(stopped), window(occupied, stopped, 635)), 100_000_000L));
  }

  @Test
  void previousEvidenceMustStillBeFreshWhenCommitting() {
    var t = train(1, 620);
    assertTrue(
        replay.commit(
            round(replay, 1, List.of(t), window(replay, t, 640, platform, onward, far)),
            100_000_000L));
    var held = replay.token("T1").orElseThrow();
    var next = train(1, 621);
    var empty = round(replay, 2, List.of());
    var proof =
        new Round(empty.expected(), empty.frame(), List.of(), List.of(crossing(held, next)));
    var regular = round(replay, 2, List.of(next), window(replay, next, 640, platform, onward, far));
    for (var batch : List.of(regular, proof)) {
      assertTrue(replay.preview(batch, 499_999_999L).isPresent());
      assertFalse(replay.commit(batch, 500_000_000L));
      assertFalse(replay.commit(batch, 599_000_000L));
      assertSame(held, replay.token("T1").orElseThrow());
    }
  }

  @Test
  void realWindowsCrossTheExitWithAndWithoutRearGuard() {
    var graph =
        new SimpleRailGraph(
            Map.of(
                a,
                plan.nodes().get(0),
                b,
                plan.nodes().get(1),
                c,
                plan.nodes().get(2),
                d,
                node(d, NodeType.STATION)),
            Map.of(
                ab,
                new RailEdge(ab, a, b, 310, 20, true, Optional.empty()),
                bc,
                new RailEdge(bc, b, c, 329, 20, true, Optional.empty()),
                cd,
                new RailEdge(cd, c, d, 80, 20, true, Optional.empty())),
            Set.of());
    for (int rear : List.of(0, 1)) {
      var subject = create(List.of());
      var builder = new OccupancyRequestBuilder(graph, 3, 1, rear, 0);
      for (int i = 0; i <= 31; i++) {
        int idx = i <= 20 ? 1 : 2;
        var t = sample(620 + i, 610 + i, 10, idx, SignalAspect.PROCEED);
        var req =
            builder
                .buildFromNodes(
                    "T1", Optional.of(RouteId.of("R1")), List.of(a, b, c, d), idx, Instant.EPOCH, 0)
                .orElseThrow()
                .withDirectedOccupancyVersion(i)
                .withDirectedProgressVersion(idx);
        var empty = round(subject, i + 1, List.of());
        var batch =
            i == 0
                ? round(subject, 1, List.of(t), new Window(req, 640))
                : new Round(
                    empty.expected(),
                    empty.frame(),
                    List.of(),
                    List.of(
                        new Crossing(subject.token("T1").orElseThrow(), t, new Window(req, 720))));
        assertTrue(
            subject.commit(batch, (i + 1) * 100_000_000L), "rear=" + rear + " head=" + t.head());
        assertFalse(subject.canEnterFixed(fixed("other", far)));
        assertEquals(i == 31, subject.canEnterFixed(fixed("other", first)));
      }
      assertTrue(subject.transferred().isPresent());
      assertTrue(subject.canEnterFixed(fixed("other", OccupancyResource.forNode(a))));
    }
  }

  @Test
  void clearanceRequiresCommittedExitAndStrictTailEvidence() {
    var t = train(1, 620);
    var batch = round(replay, 1, List.of(t), window(replay, t, 640, platform, onward, far));
    var preview = replay.preview(batch, 100_000_000).orElseThrow().get("t1");
    assertTrue(replay.commit(batch, 100_000_000));
    var held = replay.token("T1").orElseThrow();
    assertTrue(held.exitHeld());
    var empty = round(replay, 2, List.of());
    assertFalse(replay.commit(empty, 200_000_000));
    for (var proof :
        List.of(
            crossing(preview, train(1, 621)),
            crossing(held, train(1, 651)),
            new Crossing(held, train(1, 621), new Window(held.request(), 700)),
            new Crossing(held, train(1, 621), window(replay, train(1, 621), 700, platform, first)),
            new Crossing(
                held, train(1, 621), window(replay, train(1, 621), 625, platform, onward, far)),
            crossing(held, sample(621, 611, 10, 99, SignalAspect.PROCEED)),
            crossing(held, sample(621, 611, 10, 2, SignalAspect.PROCEED)),
            crossing(held, sample(621, 611, 10, 1, SignalAspect.STOP)),
            crossing(held, train(2, 621)))) {
      assertFalse(
          replay.commit(
              new Round(empty.expected(), empty.frame(), List.of(), List.of(proof)), 200_000_000));
      assertFalse(replay.canEnterFixed(fixed("other", first)));
    }
    for (int tick = 2; tick <= 32; tick++) {
      var next = round(replay, tick, List.of());
      var current = replay.token("T1").orElseThrow();
      if (tick == 32) {
        assertTrue(
            replay.claims().stream()
                .anyMatch(
                    claim ->
                        claim.resource().equals(second)
                            && claim.role() == ClaimRole.PHYSICAL_FOOTPRINT));
        assertFalse(cross(tick, crossing(current, sample(650, 640.5, 0, 1, SignalAspect.PROCEED))));
        assertFalse(replay.canEnterFixed(fixed("other", first)));
      }
      var proof = crossing(current, train(1, 619 + tick));
      assertTrue(
          replay.commit(
              new Round(next.expected(), next.frame(), List.of(), List.of(proof)),
              tick * 100_000_000L));
      assertEquals(tick == 32, replay.canEnterFixed(fixed("other", first)));
      assertFalse(replay.canEnterFixed(fixed("other", onward)));
    }
    assertTrue(replay.canEnterFixed(fixed("other", first)));
    assertFalse(replay.canEnterFixed(fixed("other", platform)));
    assertFalse(replay.canEnterFixed(fixed("other", onward)));
    var renamed =
        new ShadowFrame.Train(
            "alias",
            t.cars(),
            t.service(),
            t.routeCode(),
            t.route(),
            t.routeIndex(),
            50,
            40,
            10,
            0,
            4,
            SignalAspect.PROCEED);
    assertFalse(
        replay.commit(
            round(replay, 33, List.of(renamed), window(replay, renamed, 250)), 3_300_000_000L));
    var other = train(2, 50);
    assertTrue(
        replay.commit(
            round(replay, 33, List.of(other), window(replay, other, 250)), 3_300_000_000L));
  }

  @Test
  void crossingCannotClearWithStationaryDrift() {
    var firstTrain = train(1, 620);
    assertTrue(
        replay.commit(
            round(
                replay,
                1,
                List.of(firstTrain),
                window(replay, firstTrain, 640, platform, onward, far)),
            100_000_000));
    for (int tick = 2; tick <= 31; tick++) {
      var previous = replay.token("T1").orElseThrow();
      assertTrue(cross(tick, crossing(previous, train(1, 619 + tick))));
    }
    var still = sample(650, 640, 0, 1, SignalAspect.PROCEED);
    assertTrue(cross(32, crossing(replay.token("T1").orElseThrow(), still)));
    var old = replay.token("T1").orElseThrow();
    assertFalse(cross(33, crossing(old, sample(650.5, 640.5, 0, 1, SignalAspect.PROCEED))));
    assertFalse(cross(33, crossing(old, sample(650, 640.5, 0, 1, SignalAspect.PROCEED))));
    assertFalse(replay.canEnterFixed(fixed("other", first)));
  }

  @Test
  void downstreamClearsOnlyAfterItsOwnStrictTailBoundary() {
    var t = train(1, 620);
    assertTrue(
        replay.commit(
            round(replay, 1, List.of(t), window(replay, t, 640, platform, onward, far)),
            100_000_000));
    for (int tick = 2; tick <= 37; tick++) {
      var old = replay.token("T1").or(replay::transferred).orElseThrow();
      var next = train(1, 619 + tick);
      assertFalse(cross(tick, new Crossing(old, next, new Window(old.request(), 700))));
      assertTrue(cross(tick, crossing(old, next)));
      assertEquals(tick == 37, replay.canEnterFixed(fixed("other", onward)));
    }
    assertTrue(replay.transferred().isEmpty());
    var other = train(2, 620);
    assertTrue(
        replay.commit(
            round(replay, 38, List.of(other), window(replay, other, 640, platform, onward, far)),
            3_800_000_000L));
  }

  @Test
  void oldAuthorityAndMissingTailRemainProtectedUntilHandoff() {
    var rear = train(1, 100);
    assertTrue(
        replay.commit(
            round(replay, 1, List.of(rear), window(replay, rear, 400, platform)), 100_000_000));
    var empty = round(replay, 2, List.of());
    var held = replay.token("T1").orElseThrow();
    assertFalse(
        replay.commit(
            new Round(
                empty.expected(), empty.frame(), List.of(), List.of(crossing(held, train(1, 101)))),
            200_000_000));
    assertTrue(
        replay.commit(
            round(replay, 2, List.of(rear), window(replay, rear, 120, platform)), 200_000_000));
    assertEquals(396, replay.token("T1").orElseThrow().protectedThrough());
    var front = train(2, 380);
    assertFalse(
        replay.commit(
            round(
                replay,
                3,
                List.of(front, rear),
                window(replay, front, 600),
                window(replay, rear, 120, platform)),
            300_000_000));
    var before = replay.claims();
    replay.freeze();
    assertFalse(
        replay.commit(
            round(replay, 3, List.of(rear), window(replay, rear, 500, platform)), 300_000_000));
    assertEquals(before, replay.claims());
    assertFalse(replay.canEnterFixed(fixed("other", first)));
  }

  @Test
  void stoppedLeaderStillLimitsTheFollowerAndCannotSpendTheOldToken() {
    var t = train(1, 450);
    var stopped =
        new ShadowFrame.Train(
            t.name(),
            t.cars(),
            t.service(),
            t.routeCode(),
            t.route(),
            t.routeIndex(),
            t.head(),
            t.tail(),
            0,
            0,
            t.decel(),
            SignalAspect.STOP);
    var rear = train(2, 350);
    var batch =
        round(
            replay,
            1,
            List.of(rear, stopped),
            window(replay, rear, 620),
            window(replay, stopped, 640, platform, onward, far));
    assertTrue(replay.commit(batch, 100_000_000));
    var token = replay.token("T1").orElseThrow();
    assertEquals(SignalAspect.STOP, token.aspect());
    assertEquals(stopped.head(), token.end());
    assertFalse(token.exitHeld());
    assertEquals(436, replay.token("T2").orElseThrow().end());
    var stale =
        round(
            replay,
            5,
            List.of(rear, stopped),
            window(replay, rear, 620),
            window(replay, stopped, 640, platform, onward, far));
    assertFalse(replay.commit(stale, 500_000_000));
    assertSame(token, replay.token("T1").orElseThrow());
  }

  /** 同一边上以长编组实测车尾限制后车。漏报前车不得让出其保护范围。 */
  @Test
  void longLeaderKeepsTailProtectionAcrossMissingFrame() {
    var front = sample(610, 514, 10, 1, SignalAspect.PROCEED);
    var rear = train(2, 400);
    var both =
        round(
            replay, 1, List.of(front, rear), window(replay, front, 630), window(replay, rear, 630));
    assertTrue(replay.commit(both, 100_000_000L));
    var ranges = replay.ranges(bc);
    assertEquals(2, ranges.size());
    assertEquals(510 - 310.25, ranges.getFirst().through());
    assertEquals(514 - 310.25, ranges.getLast().from());
    var missing = round(replay, 2, List.of(rear), window(replay, rear, 630));
    assertFalse(replay.commit(missing, 200_000_000L));
    assertEquals(ranges, replay.ranges(bc));
  }

  /** 两列同边列车逐帧前进。前车车尾压线时保留两个车主，整列越界后只能释放前车自己的范围。 */
  @Test
  void sameEdgeReleasesOnlyClearedOwnerAndNeverUsesPreviewOrStaleToken() {
    var front = train(1, 640);
    var rear = train(2, 550);
    var firstRound =
        round(
            replay,
            1,
            List.of(front, rear),
            window(replay, front, 640, platform, onward, far),
            window(replay, rear, 610));
    // 首次必须在边界内取得出口许可，不能在已越界或余量不足时补签。
    assertTrue(replay.commit(firstRound, 100_000_000L));
    assertFalse(replay.token("T1").orElseThrow().exitHeld());
    var subject = create(List.of());
    front = train(1, 620);
    var initial =
        round(
            subject,
            1,
            List.of(front, rear),
            window(subject, front, 640, platform, onward, far),
            window(subject, rear, 610));
    var preview = subject.preview(initial, 100_000_000L).orElseThrow().get("t2");
    assertTrue(subject.commit(initial, 100_000_000L));
    var old = subject.token("T2").orElseThrow();
    assertFalse(subject.usable(preview, 100_000_000L));
    assertTrue(subject.usable(old, 100_000_000L));
    assertFalse(subject.usable(old, 500_000_000L));
    for (int tick = 2; tick <= 32; tick++) {
      var observed = train(1, 619 + tick);
      var trailing = train(2, 549 + tick);
      var follow = round(subject, tick, List.of(trailing), window(subject, trailing, 620));
      var down =
          observed.head() <= 640
              ? window(subject, observed, 700, platform, onward, far)
              : new Window(
                  request(subject, observed, List.of(c, d), List.of(platform, onward, far)), 700);
      var crossing = new Crossing(subject.token("T1").orElseThrow(), observed, down);
      assertTrue(
          subject.commit(
              new Round(follow.expected(), follow.frame(), follow.windows(), List.of(crossing)),
              tick * 100_000_000L));
      var ranges = subject.ranges(bc);
      assertEquals(tick == 32 ? 1 : 2, ranges.size());
      assertEquals("T2", ranges.getFirst().owner());
      if (tick <= 31) {
        assertTrue(ranges.getFirst().through() < ranges.getLast().from());
        assertEquals("T1", ranges.getLast().owner());
      }
      assertFalse(subject.usable(old, tick * 100_000_000L));
      assertTrue(
          subject
              .acquireFixed(
                  subject.revision(), "external", fixed("other", second), Optional.empty())
              .isEmpty());
    }
    assertTrue(subject.transferred().isPresent());
    assertTrue(subject.token("T1").isEmpty());
    var current = subject.token("T2").orElseThrow();
    assertTrue(subject.usable(current, 3_200_000_000L));
    subject.freeze();
    assertFalse(subject.usable(current, 3_200_000_000L));
    assertEquals(1, subject.ranges(bc).size());
  }

  /** 入口车已排在道岔队头，但必须先等区内先行车让出同一条边。队位不能反锁出区车。 */
  @Test
  void queuedEntryCannotTrapMovingLeaderButHardPlatformStillBlocks() {
    for (boolean occupied : List.of(false, true)) {
      var subject = create(occupied ? List.of(fixed("occupant", platform)) : List.of());
      var front = train(1, 620);
      assertTrue(
          subject.commit(
              round(subject, 1, List.of(front), window(subject, front, 633)), 100_000_000L));
      var entering = train(2, 400);
      var gate =
          request(subject, entering, List.of(b, c), List.of(middle, second, platform, conflict));
      var queued = subject.queueFixed(subject.revision(), "uid2", gate).orElseThrow();
      // 让出首位后还会出现新队首，每位都必须确实等待同一条边。
      for (int i = 3; i <= 9; i++) {
        var waiting =
            request(
                subject, train(i, 400), List.of(b, c), List.of(middle, second, platform, conflict));
        assertTrue(subject.queueFixed(subject.revision(), "uid" + i, waiting).isPresent());
      }
      var attempt =
          round(
              subject,
              2,
              List.of(front),
              window(subject, front, 640, platform, onward, far, conflict));
      var before = subject.claims();
      assertEquals(!occupied, subject.preview(attempt, 200_000_000L).isPresent());
      assertEquals(before, subject.claims());
      assertEquals(!occupied, subject.commit(attempt, 200_000_000L));
      assertEquals(!occupied, subject.token("T1").orElseThrow().exitHeld());
      assertTrue(subject.dispatch(subject.revision(), List.of()).isEmpty());
      assertTrue(subject.releaseFixed(subject.revision(), queued, Set.of()));
      assertEquals(1, subject.ranges(bc).size());
    }
  }

  /** 固定车一旦排队，允许已在区间内的车继续，禁止新跟驰车抢在固定申请前持续入区。 */
  @Test
  void fixedQueueDrainsIncumbentsAndReopensAfterWithdrawal() {
    for (boolean occupied : List.of(false, true)) {
      var s = create(List.of());
      var head = train(1, 500);
      if (occupied) {
        assertTrue(s.commit(round(s, 1, List.of(head), window(s, head, 630)), 100000000));
      }
      var incoming =
          request(s, train(3, 400), List.of(b, c), List.of(middle, second, platform, conflict));
      var waiting = s.queueFixed(s.revision(), "uid3", incoming).orElseThrow();
      assertEquals(!occupied, s.recommend(s.revision(), List.of(), true).isPresent());
      var follow = train(2, 350);
      var batch = round(s, 2, List.of(head, follow), window(s, head, 630), window(s, follow, 630));
      assertFalse(s.commit(batch, 200000000));
      if (occupied) {
        assertTrue(s.commit(round(s, 2, List.of(head), window(s, head, 630)), 200000000));
      }
      assertTrue(s.releaseFixed(s.revision(), waiting, Set.of()));
      assertTrue(
          s.commit(
              round(s, 3, List.of(head, follow), window(s, head, 630), window(s, follow, 630)),
              300000000));
    }
  }

  @Test
  void fixedAndMovingRequestsRaceOnOneVersionAndNeverShareAnEdge() throws Exception {
    var t = train(1, 120);
    var task = round(replay, 1, List.of(t), window(replay, t, 300));
    var fixed = fixed("legacy", first);
    var version = replay.revision();
    assertTrue(replay.previewFixed(version, "legacy", fixed, Optional.empty()));
    assertTrue(replay.preview(task, 100_000_000L).isPresent());
    try (var pool = Executors.newFixedThreadPool(2)) {
      var results =
          pool.invokeAll(
              List.<Callable<Boolean>>of(
                  () -> replay.commit(task, 100_000_000L),
                  () ->
                      replay.acquireFixed(version, "legacy", fixed, Optional.empty()).isPresent()));
      assertNotEquals(results.get(0).get(), results.get(1).get());
    }
    assertEquals(1, replay.revision().number());
    assertEquals(1, replay.claims().stream().filter(c -> c.resource().equals(first)).count());
    var subject = create(List.of());
    var pass =
        subject.acquireFixed(subject.revision(), "legacy", fixed, Optional.empty()).orElseThrow();
    var blocked = round(subject, 1, List.of(t), window(subject, t, 300));
    assertFalse(subject.commit(blocked, 100_000_000L));
    assertTrue(subject.releaseFixed(subject.revision(), pass, Set.of(first)));
    assertFalse(subject.commit(blocked, 100_000_000L));
    assertTrue(
        subject.commit(round(subject, 1, List.of(t), window(subject, t, 300)), 100_000_000L));
    assertTrue(
        subject
            .acquireFixed(subject.revision(), "uid1", fixed("new-name", platform), Optional.empty())
            .isEmpty());
    assertFalse(subject.releaseFixed(subject.revision(), pass, Set.of(first)));
  }

  @Test
  void simultaneousTransactionsCannotSpendTheSameVersionTwice() throws Exception {
    var t = train(1, 120);
    var task = round(replay, 1, List.of(t), window(replay, t, 300));
    Callable<Boolean> attempt = () -> replay.commit(task, 100_000_000);
    try (var pool = Executors.newFixedThreadPool(4)) {
      int grants = 0;
      for (var result : pool.invokeAll(java.util.Collections.nCopies(16, attempt))) {
        if (result.get()) {
          grants++;
        }
      }
      assertEquals(1, grants);
    }
  }
}
