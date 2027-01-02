package org.fetarute.fetaruteTCAddon.dispatcher.graph.persist;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.PendingRebuildCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphInterlockingSupport;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphBuildResult;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphSignature;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingEdgeSignature;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.WaypointMetadata;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PendingRailGraphStoreTest {
  @TempDir Path directory;

  @Test
  void restartRestoresCandidateMetadataAndSparseInterlockingWithoutChangingItsBaseline()
      throws Exception {
    UUID world = UUID.randomUUID();
    NodeId a = NodeId.of("OP:S:A:1"), b = NodeId.of("OP:S:B:1");
    EdgeId edge = EdgeId.undirected(a, b);
    RailFootprintCell cell = new RailFootprintCell(2, 64, 3);
    List<RailNodeRecord> nodes =
        List.of(
            new RailNodeRecord(
                world,
                a,
                NodeType.STATION,
                0,
                64,
                0,
                Optional.of(a.value()),
                Optional.of(WaypointMetadata.station("OP", "A", 1))),
            new RailNodeRecord(
                world,
                b,
                NodeType.STATION,
                10,
                64,
                0,
                Optional.of(b.value()),
                Optional.of(WaypointMetadata.station("OP", "B", 1))));
    var graph =
        RailGraphService.buildGraphFromRecords(
            nodes,
            List.of(
                new RailEdgeRecord(
                    world,
                    edge,
                    10,
                    8.0,
                    true,
                    Set.of(cell),
                    Optional.of(
                        new org.fetarute
                            .fetaruteTCAddon
                            .dispatcher
                            .graph
                            .geometry
                            .RailTrackGeometry(Map.of(cell, "a".repeat(64)))))));
    Instant base = Instant.parse("2026-10-12T00:00:00.123456789Z");
    var result =
        new RailGraphBuildResult(
            graph,
            base.plusSeconds(60),
            RailGraphSignature.signatureForNodes(nodes),
            nodes,
            List.of(),
            List.of());
    new PendingRailGraphStore(directory)
        .save(
            world,
            new PendingRailGraphStore.Candidate(
                result,
                Optional.of(base),
                "old-nodes",
                Optional.of(
                    new org.fetarute.fetaruteTCAddon.dispatcher.graph.TrackSourceStamp(
                        UUID.randomUUID(), 23L))));
    var restored = new PendingRailGraphStore(directory).load(world).orElseThrow();
    assertEquals(23L, restored.sourceStamp().orElseThrow().epoch());
    assertThrows(
        RailGraphService.TrackSourceChangedException.class,
        () ->
            new RailGraphService().validateTrackSource(world, restored.sourceStamp().orElseThrow()),
        "重启后即使数字 epoch 相等，也不能复用上次来源会话");
    assertEquals(graph.trackGeometry(), restored.result().graph().trackGeometry());
    assertEquals(nodes, restored.result().nodes());
    assertEquals(result.builtAt(), restored.result().builtAt());
    assertTrue(restored.matchesBase(Optional.of(base), "old-nodes"));
    assertTrue(
        restored.matchesBase(Optional.of(Instant.ofEpochMilli(base.toEpochMilli())), "old-nodes"),
        "SQLite 重载后的毫秒精度仍是同一份基线");
    assertFalse(restored.matchesBase(Optional.of(base.plusSeconds(1)), "old-nodes"));
    assertFalse(restored.matchesBase(Optional.of(base), "edited-nodes"));
    // 激活时要原样写库：候选不带逐边足迹的话，写库会把库里的足迹清空，尾部保护从此保守到重新 build。
    var state = ((RailGraphInterlockingSupport) restored.result().graph()).interlockingState();
    assertTrue(state.cellCoverageAvailable(), "候选带回逐边足迹，cell 索引可用");
    assertEquals(Set.of(edge), state.edgesForCell(cell));
    assertEquals(Map.of(edge, Set.of(cell)), state.footprintCellsByEdge());
    assertTrue(new PendingRailGraphStore(directory).load(UUID.randomUUID()).isEmpty());
    new PendingRailGraphStore(directory).delete(world);
    assertTrue(new PendingRailGraphStore(directory).load(world).isEmpty());
  }

  /**
   * 新旧缓存都只恢复真实平交 Zone，普通轨道不建立全图反查索引。
   *
   * <p>固定世界标识包含普通轨道坐标的数字片段，确保缓存断言检查真实结构而不是随机元数据。
   */
  @Test
  void legacyCandidatesRestoreCrossingZonesWithoutOrdinaryRailCells() throws Exception {
    UUID world = UUID.fromString("00000000-0000-4000-8000-000000000000");
    List<RailNodeRecord> nodes =
        java.util.stream.IntStream.range(0, 4)
            .mapToObj(
                i ->
                    new RailNodeRecord(
                        world,
                        NodeId.of("N" + i),
                        NodeType.WAYPOINT,
                        i * 10,
                        64,
                        0,
                        Optional.empty(),
                        Optional.empty()))
            .toList();
    EdgeId first = EdgeId.undirected(nodes.get(0).nodeId(), nodes.get(1).nodeId());
    EdgeId second = EdgeId.undirected(nodes.get(2).nodeId(), nodes.get(3).nodeId());
    RailFootprintCell crossing = new RailFootprintCell(5, 64, 0);
    RailFootprintCell ordinary = new RailFootprintCell(4000, 64, 4000);
    List<RailEdgeRecord> edges =
        List.of(
            new RailEdgeRecord(world, first, 10, 8.0, true, Set.of(crossing, ordinary)),
            new RailEdgeRecord(world, second, 10, 8.0, true, Set.of(crossing)));
    var sourceState =
        RailInterlockingState.from(
            world,
            Set.of(first, second),
            Map.of(
                first, new RailEdgeFootprint(1, true, Set.of(crossing, ordinary)),
                second, new RailEdgeFootprint(1, true, Set.of(crossing))));
    var snapshot =
        new RailInterlockingSnapshotRecord(
            world,
            1,
            RailInterlockingEdgeSignature.of(Set.of(first, second)),
            sourceState.coverage(),
            sourceState.exactZones());
    var result =
        new RailGraphBuildResult(
            RailGraphService.buildGraphFromRecords(nodes, edges, Optional.of(snapshot)),
            Instant.EPOCH,
            RailGraphSignature.signatureForNodes(nodes),
            nodes,
            List.of(),
            List.of());
    var store = new PendingRailGraphStore(directory);
    store.save(world, new PendingRailGraphStore.Candidate(result, Optional.empty(), ""));
    Path file = directory.resolve(world + ".json");
    var saved = com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
    var savedState =
        RailInterlockingSnapshotCodec.decode(world, saved.get("interlocking").getAsString())
            .orElseThrow();
    assertTrue(
        savedState.zones().values().stream()
            .noneMatch(zone -> zone.overlapCells().contains(ordinary)),
        "稀疏 Zone 不保存非交叉轨道采样");
    // 改写成旧格式：v2 没有足迹栏与计数，读回只有稀疏 Zone。
    var json = com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
    json.addProperty("version", 2);
    json.remove("nodeCount");
    json.remove("edgeCount");
    for (var edge : json.getAsJsonArray("edges")) {
      edge.getAsJsonObject().remove("footprint");
    }
    Files.writeString(file, json.toString());
    var legacySummary = store.summary(world).orElseThrow();
    assertEquals(4, legacySummary.nodeCount(), "旧缓存没有计数：读整份候选得出");
    assertEquals(2, legacySummary.edgeCount());
    var restored =
        ((RailGraphInterlockingSupport) store.load(world).orElseThrow().result().graph())
            .interlockingState();
    assertTrue(restored.coverage().complete());
    assertTrue(sourceState.sameResourceProjection(restored));
    assertFalse(restored.cellCoverageAvailable());
    assertTrue(restored.footprintCellsByEdge().isEmpty());
    assertTrue(restored.observeLiveCells(Set.of(crossing)).complete());
    assertEquals(
        sourceState.zoneKeysForEdge(first),
        restored.observeLiveCells(Set.of(crossing)).occupiedZoneKeys());
    assertTrue(restored.observeLiveCells(Set.of(ordinary)).complete());
    assertTrue(restored.observeLiveCells(Set.of(ordinary)).occupiedZoneKeys().isEmpty());
    var data = com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
    var interlocking =
        com.google.gson.JsonParser.parseString(data.get("interlocking").getAsString())
            .getAsJsonObject();
    interlocking.addProperty("edgeSignature", "changed-edges");
    data.addProperty("interlocking", interlocking.toString());
    Files.writeString(file, data.toString());
    assertThrows(java.io.IOException.class, () -> store.load(world), "联锁与拓扑不匹配时拒绝候选");
  }

  /** 节点的开门方向随候选写盘；旧缓存没有这一栏时读回为空，照常可以激活。 */
  @Test
  void doorDirectionRoundTripsAndLegacyCacheReadsAsEmpty() throws Exception {
    UUID world = UUID.randomUUID();
    NodeId a = NodeId.of("OP:S:A:1"), b = NodeId.of("OP:S:B:1");
    List<RailNodeRecord> nodes =
        List.of(
            new RailNodeRecord(
                world,
                a,
                NodeType.STATION,
                0,
                64,
                0,
                Optional.of(a.value()),
                Optional.of(WaypointMetadata.station("OP", "A", 1)),
                Optional.of("WEST")),
            new RailNodeRecord(
                world,
                b,
                NodeType.STATION,
                10,
                64,
                0,
                Optional.of(b.value()),
                Optional.of(WaypointMetadata.station("OP", "B", 1))));
    var graph =
        RailGraphService.buildGraphFromRecords(
            nodes,
            List.of(
                new RailEdgeRecord(
                    world,
                    EdgeId.undirected(a, b),
                    10,
                    8.0,
                    true,
                    Set.of(new RailFootprintCell(5, 64, 0)))));
    var result =
        new RailGraphBuildResult(
            graph,
            Instant.parse("2026-10-12T00:01:00Z"),
            RailGraphSignature.signatureForNodes(nodes),
            nodes,
            List.of(),
            List.of());
    var store = new PendingRailGraphStore(directory);
    store.save(world, new PendingRailGraphStore.Candidate(result, Optional.empty(), ""));

    var restored = store.load(world).orElseThrow();
    assertEquals(nodes, restored.result().nodes());
    assertEquals(
        Optional.of("WEST"), restored.result().graph().findNode(a).orElseThrow().doorDirection());

    // 旧缓存：节点没有 door 这一栏
    Path file = directory.resolve(world + ".json");
    var json = com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
    assertTrue(json.toString().contains("\"door\":\"WEST\""));
    json.getAsJsonArray("nodes").forEach(node -> node.getAsJsonObject().remove("door"));
    Files.writeString(file, json.toString());

    var legacy = store.load(world).orElseThrow();
    assertTrue(
        legacy.result().nodes().stream().allMatch(node -> node.doorDirection().isEmpty()),
        "旧缓存读回没有开门方向");
    assertEquals(2, legacy.result().graph().nodes().size());
  }

  /** 只重走一条线。平交方块、旁线和未重访的牌子都不能借合并图里的旧足迹解封。 */
  @Test
  void retryOnlyReleasesTheSameRecordsProvenByTheOriginalWalk() throws Exception {
    UUID world = UUID.randomUUID();
    var rows = twoNodeResult(world).nodes();
    var a = rows.get(0).nodeId();
    var b = rows.get(1).nodeId();
    var c = NodeId.of("OP:S:C:1");
    var d = NodeId.of("OP:S:D:1");
    var nodes =
        List.of(
            rows.get(0),
            rows.get(1),
            new RailNodeRecord(
                world, c, NodeType.WAYPOINT, 5, 64, -5, Optional.empty(), Optional.empty()),
            new RailNodeRecord(
                world, d, NodeType.WAYPOINT, 5, 64, 5, Optional.empty(), Optional.empty()));
    var walked = new RailFootprintCell(4, 64, 0);
    var shared = new RailFootprintCell(5, 64, 0);
    var other = new RailFootprintCell(5, 64, 1);
    var ab =
        new RailEdgeRecord(world, EdgeId.undirected(a, b), 10, 8, true, Set.of(walked, shared));
    var cd = new RailEdgeRecord(world, EdgeId.undirected(c, d), 10, 8, true, Set.of(shared, other));
    var merged = RailGraphService.buildGraphFromRecords(nodes, List.of(ab, cd));
    var explored = RailGraphService.buildGraphFromRecords(rows, List.of(ab));
    var result =
        new RailGraphBuildResult(
            merged,
            Instant.EPOCH,
            RailGraphSignature.signatureForNodes(nodes),
            nodes,
            List.of(),
            List.of());
    var track = PendingRebuildCell.trackEdit(walked);
    var sign = PendingRebuildCell.signChange(walked, a);
    var pending =
        Set.of(
            track,
            sign,
            PendingRebuildCell.signChange(walked, c),
            PendingRebuildCell.trackEdit(shared),
            PendingRebuildCell.trackEdit(other));
    var reviewed = RailGraphService.planReleases(merged, Optional.of(explored), pending);
    assertEquals(Set.of(track, sign), reviewed);
    var store = new PendingRailGraphStore(directory);
    store.save(
        world,
        new PendingRailGraphStore.Candidate(
            result, Optional.empty(), "", Optional.empty(), reviewed));
    var restored = store.load(world).orElseThrow();
    assertEquals(reviewed, restored.planReleases(pending));
    var replacement =
        new PendingRebuildCell(
            walked, sign.cause(), Optional.of(sign.firstSeen().orElseThrow().plusNanos(1)));
    assertTrue(
        restored
            .planReleases(Set.of(replacement, PendingRebuildCell.signChange(walked, b)))
            .isEmpty());
    var gone = PendingRebuildCell.trackEdit(new RailFootprintCell(500, 64, 0));
    assertEquals(Set.of(gone), restored.planReleases(Set.of(gone)));
  }

  /** v5 只有合并足迹；v6 的重扫记录也必须与恢复出的足迹一致。 */
  @Test
  void legacyOrInconsistentCoverageCannotUnlockAnEdge() throws Exception {
    UUID world = UUID.randomUUID();
    var store = new PendingRailGraphStore(directory);
    var pending = Set.of(PendingRebuildCell.trackEdit(new RailFootprintCell(5, 64, 0)));
    store.save(
        world,
        new PendingRailGraphStore.Candidate(
            twoNodeResult(world), Optional.empty(), "", Optional.empty(), pending));
    var file = directory.resolve(world + ".json");
    var json = com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
    json.getAsJsonArray("reviewed").get(0).getAsJsonObject().getAsJsonArray("edges").remove(0);
    Files.writeString(file, json.toString());
    assertThrows(java.io.IOException.class, () -> store.load(world));
    json.addProperty("version", 5);
    json.remove("reviewed");
    Files.writeString(file, json.toString());
    assertTrue(store.load(world).orElseThrow().planReleases(pending).isEmpty());
  }

  /** 状态显示只读文件开头的元数据：后面的拓扑与联锁即使损坏也不去解码。 */
  @Test
  void summaryReadsOnlyTheHeader() throws Exception {
    UUID world = UUID.randomUUID();
    var store = new PendingRailGraphStore(directory);
    store.save(
        world, new PendingRailGraphStore.Candidate(twoNodeResult(world), Optional.empty(), ""));
    Path file = directory.resolve(world + ".json");
    String text = Files.readString(file);
    int nodes = text.indexOf("\"nodes\"");
    assertTrue(nodes > 0 && text.indexOf("\"nodeCount\"") < nodes, "计数写在拓扑之前");
    Files.writeString(file, text.substring(0, nodes) + "\"nodes\": [ broken");

    var summary = store.summary(world).orElseThrow();
    assertEquals(2, summary.nodeCount());
    assertEquals(1, summary.edgeCount());
    assertEquals(Instant.parse("2026-10-12T00:01:00Z"), summary.builtAt());
    assertThrows(java.io.IOException.class, () -> store.load(world), "激活仍要读整份并校验");
    assertTrue(store.summary(UUID.randomUUID()).isEmpty());
  }

  /** 候选格式从 v2 起才写盘，v1 从未存在过，按损坏处理。 */
  @Test
  void versionOneIsRejected() throws Exception {
    UUID world = UUID.randomUUID();
    var store = new PendingRailGraphStore(directory);
    store.save(
        world, new PendingRailGraphStore.Candidate(twoNodeResult(world), Optional.empty(), ""));
    Path file = directory.resolve(world + ".json");
    var json = com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
    json.addProperty("version", 1);
    Files.writeString(file, json.toString());
    assertThrows(java.io.IOException.class, () -> store.load(world));
    assertThrows(java.io.IOException.class, () -> store.summary(world));
  }

  /** 后台保存在落盘前发现自己已被更新的保存或清理取代时，不写文件。 */
  @Test
  void supersededSaveLeavesNoFile() throws Exception {
    UUID world = UUID.randomUUID();
    var store = new PendingRailGraphStore(directory);
    assertFalse(
        store.save(
            world,
            new PendingRailGraphStore.Candidate(twoNodeResult(world), Optional.empty(), ""),
            () -> false));
    assertTrue(store.load(world).isEmpty());
    try (var files = Files.list(directory)) {
      assertEquals(0, files.count(), "临时文件也要清掉");
    }
  }

  private static RailGraphBuildResult twoNodeResult(UUID world) {
    NodeId a = NodeId.of("OP:S:A:1"), b = NodeId.of("OP:S:B:1");
    List<RailNodeRecord> nodes =
        List.of(
            new RailNodeRecord(
                world, a, NodeType.WAYPOINT, 0, 64, 0, Optional.empty(), Optional.empty()),
            new RailNodeRecord(
                world, b, NodeType.WAYPOINT, 10, 64, 0, Optional.empty(), Optional.empty()));
    var graph =
        RailGraphService.buildGraphFromRecords(
            nodes,
            List.of(
                new RailEdgeRecord(
                    world,
                    EdgeId.undirected(a, b),
                    10,
                    8.0,
                    true,
                    Set.of(new RailFootprintCell(5, 64, 0)))));
    return new RailGraphBuildResult(
        graph,
        Instant.parse("2026-10-12T00:01:00Z"),
        RailGraphSignature.signatureForNodes(nodes),
        nodes,
        List.of(),
        List.of());
  }

  @Test
  void malformedCandidateCannotActivate() throws Exception {
    UUID world = UUID.randomUUID();
    Files.writeString(directory.resolve(world + ".json"), "{\"version\":999}");
    assertThrows(java.io.IOException.class, () -> new PendingRailGraphStore(directory).load(world));
  }
}
