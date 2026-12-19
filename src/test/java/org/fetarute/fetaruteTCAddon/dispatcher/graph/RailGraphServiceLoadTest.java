package org.fetarute.fetaruteTCAddon.dispatcher.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.bukkit.World;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphSignature;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailGraphSnapshotRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.storage.TransitTestStorage;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 从库载入调度图：按建图时的节点建图，读回待重建的位置；旧库沿用旧做法。 */
class RailGraphServiceLoadTest {

  private static final Instant BUILT_AT = Instant.parse("2026-01-01T00:00:00Z");
  private static final NodeId A = NodeId.of("A");
  private static final NodeId B = NodeId.of("B");
  private static final NodeId C = NodeId.of("C");
  private static final EdgeId AB = EdgeId.undirected(A, B);
  private static final EdgeId BC = EdgeId.undirected(B, C);

  @TempDir Path directory;

  private TransitTestStorage storage;
  private StorageProvider provider;
  private World world;
  private UUID worldId;

  @BeforeEach
  void setUp() throws Exception {
    storage = TransitTestStorage.open(directory);
    provider = storage.provider();
    worldId = UUID.randomUUID();
    world = mock(World.class);
    when(world.getUID()).thenReturn(worldId);
    when(world.getName()).thenReturn("world");
  }

  @AfterEach
  void tearDown() {
    storage.close();
  }

  @Test
  void signRemovedSinceTheBuildKeepsTheGraphAsBuiltAndMarksItStale() {
    List<RailNodeRecord> built = List.of(node(A, 0), node(B, 10), node(C, 20));
    writeBuild(built, true);
    // B 的牌子在建图后被拆掉。
    provider.railNodes().replaceWorld(worldId, List.of(node(A, 0), node(C, 20)));

    RailGraphService service = load();

    RailGraph graph = service.getSnapshot(world).orElseThrow().graph();
    assertTrue(graph.findNode(B).isPresent(), "图按建图时的节点建，不因为牌子拆了就丢掉相连区间");
    assertEquals(2, graph.edges().size());
    assertTrue(service.isServingRetainedStaleSnapshot(worldId));
  }

  @Test
  void pendingCellsSurviveARestart() {
    writeBuild(List.of(node(A, 0), node(B, 10), node(C, 20)), true);
    provider
        .railPendingRebuildCells()
        .replaceWorld(worldId, List.of(PendingRebuildCell.trackEdit(cell(5))));

    RailGraphService service = load();

    assertEquals(Set.of(AB), service.pendingRebuildBlockedEdges(worldId));
    assertTrue(service.isServingRetainedStaleSnapshot(worldId));
  }

  @Test
  void consistentGraphLoadsWithoutStaleState() {
    writeBuild(List.of(node(A, 0), node(B, 10), node(C, 20)), true);

    RailGraphService service = load();

    assertTrue(service.getSnapshot(world).isPresent());
    assertTrue(service.getStaleState(world).isEmpty());
  }

  @Test
  void legacyDatabaseWithMatchingSignsIsLoadedAndBackfilled() {
    List<RailNodeRecord> nodes = List.of(node(A, 0), node(B, 10), node(C, 20));
    writeBuild(nodes, false);

    RailGraphService service = load();

    assertTrue(service.getSnapshot(world).isPresent());
    assertTrue(service.getStaleState(world).isEmpty());
    assertEquals(nodes, provider.railSnapshotNodes().listByWorld(worldId), "补写建图时的节点");
  }

  @Test
  void legacyDatabaseWithChangedSignsIsEvicted() {
    writeBuild(List.of(node(A, 0), node(B, 10), node(C, 20)), false);
    provider.railNodes().replaceWorld(worldId, List.of(node(A, 0), node(C, 20)));

    RailGraphService service = load();

    assertTrue(service.getSnapshot(world).isEmpty(), "旧库没有建图时的节点：不知道改在哪里，整图失效");
    assertTrue(service.getStaleState(world).isPresent());
  }

  @Test
  void unsyncedSnapshotIsEvicted() {
    List<RailNodeRecord> nodes = List.of(node(A, 0), node(B, 10), node(C, 20));
    writeBuild(nodes, true);
    provider.railGraphSnapshots().save(new RailGraphSnapshotRecord(worldId, BUILT_AT, 3, 2, "未同步"));

    RailGraphService service = load();

    assertTrue(service.getSnapshot(world).isEmpty(), "写库失败过：库里的节点不可信");
  }

  @Test
  void pendingCellThatMayTouchAnUnindexedEdgeEvictsOnLoad() {
    List<RailNodeRecord> nodes = List.of(node(A, 0), node(B, 10), node(C, 20));
    provider.railNodes().replaceWorld(worldId, nodes);
    provider.railSnapshotNodes().replaceWorld(worldId, nodes);
    // B–C 没有足迹：x=15 附近的待重建位置判不了。
    provider
        .railEdges()
        .replaceWorld(
            worldId,
            List.of(
                new RailEdgeRecord(worldId, AB, 10, 0.0, true, cells(0, 10)),
                new RailEdgeRecord(worldId, BC, 10, 0.0, true)));
    saveSnapshotRecord(nodes);
    provider
        .railPendingRebuildCells()
        .replaceWorld(worldId, List.of(PendingRebuildCell.trackEdit(cell(15))));

    RailGraphService service = load();

    assertFalse(service.getSnapshot(world).isPresent());
  }

  private RailGraphService load() {
    RailGraphService service = new RailGraphService();
    service.loadFromStorage(provider, List.of(world));
    return service;
  }

  /** A–B 占 x=0..10，B–C 占 x=10..20；{@code withBuiltNodes} 为假时模拟没有建图时节点的旧库。 */
  private void writeBuild(List<RailNodeRecord> nodes, boolean withBuiltNodes) {
    provider.railNodes().replaceWorld(worldId, nodes);
    if (withBuiltNodes) {
      provider.railSnapshotNodes().replaceWorld(worldId, nodes);
    }
    provider
        .railEdges()
        .replaceWorld(
            worldId,
            List.of(
                new RailEdgeRecord(worldId, AB, 10, 0.0, true, cells(0, 10)),
                new RailEdgeRecord(worldId, BC, 10, 0.0, true, cells(10, 20))));
    saveSnapshotRecord(nodes);
  }

  private void saveSnapshotRecord(List<RailNodeRecord> nodes) {
    provider
        .railGraphSnapshots()
        .save(
            new RailGraphSnapshotRecord(
                worldId, BUILT_AT, nodes.size(), 2, RailGraphSignature.signatureForNodes(nodes)));
  }

  private RailNodeRecord node(NodeId id, int x) {
    return new RailNodeRecord(
        worldId, id, NodeType.WAYPOINT, x, 64, 0, Optional.of(id.value()), Optional.empty());
  }

  private static Set<RailFootprintCell> cells(int fromX, int toX) {
    Set<RailFootprintCell> cells = new TreeSet<>();
    for (int x = fromX; x <= toX; x++) {
      cells.add(cell(x));
    }
    return cells;
  }

  private static RailFootprintCell cell(int x) {
    return new RailFootprintCell(x, 64, 0);
  }
}
