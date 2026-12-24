package org.fetarute.fetaruteTCAddon.dispatcher.graph.geometry;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import org.bukkit.World;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.*;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeOverrideRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.node.*;
import org.junit.jupiter.api.Test;

class RailTrackGeometryVerifierTest {
  @Test
  void partialGeometryEvidenceCannotUnlockASection() {
    World world = mock(World.class);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    NodeId a = NodeId.of("A"), b = NodeId.of("B");
    EdgeId ab = EdgeId.undirected(a, b);
    var first = new RailFootprintCell(1, 64, 0);
    var second = new RailFootprintCell(2, 64, 0);
    var footprints = Map.of(ab, new RailEdgeFootprint(1, true, Set.of(first, second)));
    RailGraph graph =
        new SimpleRailGraph(
            Map.of(a, node(a), b, node(b)),
            Map.of(ab, edge(ab)),
            Set.of(),
            RailInterlockingState.from(world.getUID(), Set.of(ab), footprints),
            Map.of(ab, new RailTrackGeometry(Map.of(first, "same"))));
    var service = new RailGraphService();
    service.requireTrackGeometryVerification();
    service.putSnapshot(world, graph, Instant.now());
    var verifier = new RailTrackGeometryVerifier(service, (id, cell) -> Optional.of("same"));
    for (int i = 0; i < 10; i++) {
      verifier.run();
    }
    assertTrue(service.edgeOverrides(world.getUID()).get(ab).blockedManual());
    assertEquals(
        TrackGeometryStatus.MISSING, service.trackGeometryIssues(world.getUID()).get(ab).status());
  }

  @Test
  void offlineChangeBlocksOnlyTheChangedSectionBeforeItCanBeUsed() {
    World world = mock(World.class);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    NodeId a = NodeId.of("A"), b = NodeId.of("B"), c = NodeId.of("C");
    EdgeId ab = EdgeId.undirected(a, b), bc = EdgeId.undirected(b, c);
    RailFootprintCell first = new RailFootprintCell(1, 64, 0),
        second = new RailFootprintCell(2, 64, 0);
    RailGraph graph =
        new SimpleRailGraph(
            Map.of(a, node(a), b, node(b), c, node(c)),
            Map.of(ab, edge(ab), bc, edge(bc)),
            Set.of(),
            RailInterlockingState.from(
                world.getUID(),
                Set.of(ab, bc),
                Map.of(
                    ab,
                    new RailEdgeFootprint(1, true, Set.of(first)),
                    bc,
                    new RailEdgeFootprint(1, true, Set.of(second)))),
            Map.of(
                ab,
                new RailTrackGeometry(Map.of(first, "old")),
                bc,
                new RailTrackGeometry(Map.of(second, "same"))));
    RailGraphService service = new RailGraphService();
    service.requireTrackGeometryVerification();
    service.putSnapshot(world, graph, Instant.now());
    assertTrue(service.edgeOverrides(world.getUID()).get(ab).blockedManual());
    assertTrue(service.edgeOverrides(world.getUID()).get(bc).blockedManual());
    RailTrackGeometryVerifier verifier =
        new RailTrackGeometryVerifier(
            service, (id, cell) -> Optional.of(cell.equals(first) ? "changed" : "same"));
    for (int i = 0; i < 10; i++) {
      verifier.run();
    }
    assertTrue(service.edgeOverrides(world.getUID()).get(ab).blockedManual());
    assertFalse(service.edgeOverrides(world.getUID()).containsKey(bc));
  }

  @Test
  void successfulVerificationKeepsManualAndPendingBlocks() {
    var fixture = fixture(2);
    fixture.service.putEdgeOverride(
        new RailEdgeOverrideRecord(
            fixture.world.getUID(),
            fixture.ab,
            OptionalDouble.empty(),
            OptionalDouble.empty(),
            Optional.empty(),
            true,
            Optional.empty(),
            Instant.now()));
    fixture.service.markPendingRebuild(
        fixture.world.getUID(),
        Set.of(PendingRebuildCell.trackEdit(fixture.cells.iterator().next())));
    verifier(fixture, (id, cell) -> Optional.of("same")).run();
    assertTrue(fixture.service.trackGeometryIssues(fixture.world.getUID()).isEmpty());
    assertTrue(
        fixture.service.edgeOverrides(fixture.world.getUID()).get(fixture.ab).blockedManual());
    fixture.service.deleteEdgeOverride(fixture.world.getUID(), fixture.ab);
    assertTrue(
        fixture.service.edgeOverrides(fixture.world.getUID()).get(fixture.ab).blockedManual());
  }

  @Test
  void unreadableOrChangedEvidenceStaysBlockedUntilANewGraphIsActivated() {
    var fixture = fixture(2);
    assertTrue(fixture.service.hasPendingTrackGeometry(fixture.world.getUID()));
    verifier(fixture, (id, cell) -> Optional.empty()).run();
    assertFalse(fixture.service.hasPendingTrackGeometry(fixture.world.getUID()));
    assertEquals(
        TrackGeometryStatus.UNREADABLE,
        fixture.service.trackGeometryIssues(fixture.world.getUID()).get(fixture.ab).status());
    verifier(fixture, (id, cell) -> Optional.of("same")).run();
    assertTrue(
        fixture.service.trackGeometryBlockedEdges(fixture.world.getUID()).contains(fixture.ab));
    RailGraph replacement = RailTrackGeometries.with(fixture.graph, fixture.graph.trackGeometry());
    fixture.service.putSnapshot(fixture.world, replacement, Instant.now());
    fixture.service.finishTrackGeometryCheck(
        fixture.world.getUID(), fixture.graph, fixture.ab, TrackGeometryStatus.VERIFIED);
    assertTrue(
        fixture.service.trackGeometryBlockedEdges(fixture.world.getUID()).contains(fixture.ab));
    verifier(fixture, (id, cell) -> Optional.of("same")).run();
    assertTrue(fixture.service.trackGeometryBlockedEdges(fixture.world.getUID()).isEmpty());
  }

  @Test
  void verificationReadsAtMost128SamplesPerTickAndRechecksAfterSourceChanges() {
    var fixture = fixture(130);
    var reads = new java.util.concurrent.atomic.AtomicInteger();
    var verifier =
        verifier(
            fixture,
            (id, cell) -> {
              reads.incrementAndGet();
              return Optional.of("same");
            });
    verifier.run();
    assertEquals(128, reads.get());
    assertTrue(
        fixture.service.trackGeometryBlockedEdges(fixture.world.getUID()).contains(fixture.ab));
    fixture.service.recordTrackSourceChange(fixture.world.getUID());
    verifier.run();
    assertEquals(256, reads.get(), "来源变化后必须丢弃之前的半份结果");
    assertTrue(
        fixture.service.trackGeometryBlockedEdges(fixture.world.getUID()).contains(fixture.ab));
    verifier.run();
    assertEquals(258, reads.get());
    assertTrue(fixture.service.trackGeometryBlockedEdges(fixture.world.getUID()).isEmpty());
  }

  /** 已核完的区间在改轨后不再重核：改动处由待重建封锁拦着；只有正在核的那条从头读。 */
  @Test
  void sourceChangesDoNotRestartSectionsAlreadyVerified() {
    World world = mock(World.class);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    NodeId a = NodeId.of("A"), b = NodeId.of("B"), c = NodeId.of("C");
    EdgeId ab = EdgeId.undirected(a, b), bc = EdgeId.undirected(b, c);
    Map<RailFootprintCell, String> first = new HashMap<>();
    Map<RailFootprintCell, String> second = new HashMap<>();
    for (int i = 0; i < 100; i++) {
      first.put(new RailFootprintCell(i, 64, 0), "same");
      second.put(new RailFootprintCell(i, 64, 10), "same");
    }
    RailGraph graph =
        new SimpleRailGraph(
            Map.of(a, node(a), b, node(b), c, node(c)),
            Map.of(ab, edge(ab), bc, edge(bc)),
            Set.of(),
            RailInterlockingState.from(
                world.getUID(),
                Set.of(ab, bc),
                Map.of(
                    ab,
                    new RailEdgeFootprint(1, true, first.keySet()),
                    bc,
                    new RailEdgeFootprint(1, true, second.keySet()))),
            Map.of(ab, new RailTrackGeometry(first), bc, new RailTrackGeometry(second)));
    RailGraphService service = new RailGraphService();
    service.requireTrackGeometryVerification();
    service.putSnapshot(world, graph, Instant.now());
    var reads = new java.util.concurrent.atomic.AtomicInteger();
    var verifier =
        new RailTrackGeometryVerifier(
            service,
            (id, cell) -> {
              reads.incrementAndGet();
              return Optional.of("same");
            },
            () -> 0L,
            message -> {});

    verifier.run();
    assertEquals(Set.of(bc), service.trackGeometryIssues(world.getUID()).keySet(), "ab 已核完");
    service.recordTrackSourceChange(world.getUID());
    verifier.run();

    assertEquals(228, reads.get(), "bc 从头读 100 个方块，ab 不重读");
    assertTrue(service.trackGeometryIssues(world.getUID()).isEmpty());
  }

  /** 换图：旧图里核验通过、凭据原样保留的区间不再等；凭据变了的、旧图里没通过的照常核验。 */
  @Test
  void swapsOnlyWaitForSectionsWithoutTrustedEvidence() {
    var fixture = fixture(2);
    verifier(fixture, (id, cell) -> Optional.of("same")).run();
    assertTrue(fixture.service.trackGeometryIssues(fixture.world.getUID()).isEmpty());

    fixture.service.putSnapshot(
        fixture.world,
        RailTrackGeometries.with(fixture.graph, fixture.graph.trackGeometry()),
        Instant.now());
    assertTrue(fixture.service.trackGeometryIssues(fixture.world.getUID()).isEmpty(), "凭据没变，不必再核");

    Map<RailFootprintCell, String> changed = new HashMap<>();
    fixture.cells.forEach(cell -> changed.put(cell, "other"));
    fixture.service.putSnapshot(
        fixture.world,
        RailTrackGeometries.with(fixture.graph, Map.of(fixture.ab, new RailTrackGeometry(changed))),
        Instant.now());
    assertEquals(
        TrackGeometryStatus.WAITING,
        fixture.service.trackGeometryIssues(fixture.world.getUID()).get(fixture.ab).status(),
        "凭据变了要重新核验");
  }

  /** 旧图换上时还没开认证：没核过不算核过，换图后照样核验。 */
  @Test
  void graphsActivatedBeforeVerificationWasRequiredAreNotTrusted() {
    var fixture = fixture(2);
    World world = mock(World.class);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    RailGraphService service = new RailGraphService();
    service.putSnapshot(world, fixture.graph, Instant.now());
    service.requireTrackGeometryVerification();

    service.putSnapshot(
        world,
        RailTrackGeometries.with(fixture.graph, fixture.graph.trackGeometry()),
        Instant.now());

    assertEquals(
        TrackGeometryStatus.WAITING,
        service.trackGeometryIssues(world.getUID()).get(fixture.ab).status());
  }

  /** 同一张图再换上一次：新标的等待区间重新排队，不会一直等着。 */
  @Test
  void reactivatingTheSameGraphRequeuesWaitingSections() {
    var fixture = fixture(2);
    verifier(fixture, (id, cell) -> Optional.empty()).run();
    var verifier = verifier(fixture, (id, cell) -> Optional.of("same"));
    verifier.run();
    assertEquals(
        TrackGeometryStatus.UNREADABLE,
        fixture.service.trackGeometryIssues(fixture.world.getUID()).get(fixture.ab).status());

    fixture.service.putSnapshot(fixture.world, fixture.graph, Instant.now());
    verifier.run();

    assertTrue(fixture.service.trackGeometryIssues(fixture.world.getUID()).isEmpty());
  }

  /** 本次构建刚采集的凭据换上即可用；没有旧图（启动）时全部核验。 */
  @Test
  void freshlyCapturedSectionsAreTrustedOnSwap() {
    World world = mock(World.class);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    var fixture = fixture(2);
    RailGraphService service = new RailGraphService();
    service.requireTrackGeometryVerification();

    service.putSnapshot(world, fixture.graph, Instant.now(), Set.of(fixture.ab));

    assertTrue(service.trackGeometryIssues(world.getUID()).isEmpty());
    assertEquals(
        TrackGeometryStatus.WAITING,
        fixture.service.trackGeometryIssues(fixture.world.getUID()).get(fixture.ab).status(),
        "不带采集说明换上的（启动预热）全部等核验");
  }

  /** 凭据功能之前建的旧区间：足迹上全是普通轨道就采用；读出 TCC 轨道的仍判凭据缺失。 */
  @Test
  void legacyPlainTrackSectionsAreAdoptedButTccSectionsStillNeedRebuild() {
    var fixture = fixture(3);
    RailGraph legacy = RailTrackGeometries.with(fixture.graph, Map.of());
    fixture.service.putSnapshot(fixture.world, legacy, Instant.now());
    verifier(fixture, (id, cell) -> Optional.of(RailTrackGeometrySources.NO_TCC)).run();
    assertTrue(fixture.service.trackGeometryIssues(fixture.world.getUID()).isEmpty(), "普通轨道采用");

    fixture.service.putSnapshot(fixture.world, legacy, Instant.now());
    RailFootprintCell tcc = fixture.cells.iterator().next();
    verifier(
            fixture,
            (id, cell) ->
                Optional.of(cell.equals(tcc) ? "a".repeat(64) : RailTrackGeometrySources.NO_TCC))
        .run();
    assertEquals(
        TrackGeometryStatus.MISSING,
        fixture.service.trackGeometryIssues(fixture.world.getUID()).get(fixture.ab).status(),
        "有 TCC 轨道的旧区间要重建取得凭据");
  }

  @Test
  void partialRebuildPreservesUntouchedEvidenceAndCannotReuseRediscoveredEvidence() {
    var fixture = fixture(2);
    RailGraph updateWithoutEvidence = RailTrackGeometries.with(fixture.graph, Map.of());
    assertTrue(
        RailTrackGeometries.merged(
                fixture.graph, updateWithoutEvidence, Map.of(fixture.ab, edge(fixture.ab)))
            .isEmpty());
    RailGraph incomplete =
        RailTrackGeometries.captured(
            fixture.graph, Map.of(fixture.cells.iterator().next(), "same"), Set.of(fixture.ab));
    assertTrue(incomplete.trackGeometry().isEmpty());
    assertEquals(
        fixture.graph.trackGeometry(),
        RailTrackGeometries.captured(fixture.graph, Map.of(), Set.of()).trackGeometry());
  }

  @Test
  void persistedSparseInterlockingDoesNotMakeCompleteGeometryEvidenceMissing() {
    var fixture = fixture(2);
    var sparse =
        org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState
            .fromSnapshot(
                fixture.world.getUID(),
                Set.of(fixture.ab),
                new org.fetarute
                    .fetaruteTCAddon
                    .dispatcher
                    .graph
                    .interlocking
                    .RailInterlockingCoverage(1, 1, true),
                Map.of());
    var restored =
        new SimpleRailGraph(
            fixture.graph.nodes().stream()
                .collect(java.util.stream.Collectors.toMap(RailNode::id, node -> node)),
            Map.of(fixture.ab, edge(fixture.ab)),
            Set.of(),
            sparse,
            Map.of(
                fixture.ab,
                RailTrackGeometryCodec.decode(
                        RailTrackGeometryCodec.encode(
                            Optional.of(
                                new RailTrackGeometry(
                                    fixture.cells.stream()
                                        .collect(
                                            java.util.stream.Collectors.toMap(
                                                cell -> cell, cell -> "a".repeat(64)))))))
                    .orElseThrow()));
    fixture.service.putSnapshot(fixture.world, restored, Instant.now());
    verifier(fixture, (id, cell) -> Optional.of("a".repeat(64))).run();
    assertTrue(
        fixture.service.trackGeometryBlockedEdges(fixture.world.getUID()).isEmpty(),
        "重启后的稀疏联锁状态没有全线足迹，仍应使用已持久化的完整几何凭据认证");
  }

  @Test
  void longerRediscoveredGeometryCannotCertifyAnOldShorterDistance() {
    var fixture = fixture(2);
    var oldShorter =
        new RailEdge(fixture.ab, fixture.ab.a(), fixture.ab.b(), 50, 0, true, Optional.empty());
    assertTrue(
        RailTrackGeometries.merged(fixture.graph, fixture.graph, Map.of(fixture.ab, oldShorter))
            .isEmpty());
  }

  private static RailTrackGeometryVerifier verifier(
      Fixture fixture, BiFunction<UUID, RailFootprintCell, Optional<String>> reader) {
    return new RailTrackGeometryVerifier(fixture.service, reader, () -> 0L, message -> {});
  }

  private record Fixture(
      World world,
      RailGraphService service,
      RailGraph graph,
      EdgeId ab,
      Set<RailFootprintCell> cells) {}

  private static Fixture fixture(int count) {
    World world = mock(World.class);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    NodeId a = NodeId.of("A"), b = NodeId.of("B");
    EdgeId ab = EdgeId.undirected(a, b);
    Map<RailFootprintCell, String> cells = new HashMap<>();
    for (int i = 0; i < count; i++) {
      cells.put(new RailFootprintCell(i, 64, 0), "same");
    }
    RailGraph graph =
        new SimpleRailGraph(
            Map.of(a, node(a), b, node(b)),
            Map.of(ab, edge(ab)),
            Set.of(),
            RailInterlockingState.from(
                world.getUID(),
                Set.of(ab),
                Map.of(ab, new RailEdgeFootprint(1, true, cells.keySet()))),
            Map.of(ab, new RailTrackGeometry(cells)));
    var service = new RailGraphService();
    service.requireTrackGeometryVerification();
    service.putSnapshot(world, graph, Instant.now());
    return new Fixture(world, service, graph, ab, Set.copyOf(cells.keySet()));
  }

  private static RailNode node(NodeId id) {
    return new SignRailNode(
        id, NodeType.WAYPOINT, new Vector(), Optional.empty(), Optional.empty());
  }

  private static RailEdge edge(EdgeId id) {
    return new RailEdge(id, id.a(), id.b(), 100, 0, true, Optional.empty());
  }
}
