package org.fetarute.fetaruteTCAddon.dispatcher.graph.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.PendingRebuildCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphSignature;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailGraphSnapshotRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.fetarute.fetaruteTCAddon.storage.StorageManager;
import org.fetarute.fetaruteTCAddon.storage.TransitTestStorage;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 有交路在用的节点牌子变化只封锁变化处：记为待重建、写进库、重启后照旧；牌子按原样放回时撤销；载入交路后补记停服期间的变化。
 *
 * <p>牌子挂在轨道下方两格：牌子在 y=62，轨道（足迹）在 y=64。A(x=0)–B(x=9)–C(x=20)。
 */
class RailNodeIncrementalSyncLocalBlockTest {

  private static final Instant BUILT_AT = Instant.parse("2026-01-01T00:00:00Z");
  private static final NodeId A = NodeId.of("A");
  private static final NodeId B = NodeId.of("B");
  private static final NodeId C = NodeId.of("C");
  private static final EdgeId AB = EdgeId.undirected(A, B);
  private static final EdgeId BC = EdgeId.undirected(B, C);

  @TempDir Path directory;

  private TransitTestStorage storage;
  private StorageProvider provider;
  private StorageManager storageManager;
  private World world;
  private UUID worldId;
  private final GraphStaleListener listener = mock(GraphStaleListener.class);
  private final AtomicReference<Optional<String>> usage =
      new AtomicReference<>(Optional.of("交路 X 第 1 站"));

  @BeforeEach
  void setUp() throws Exception {
    storage = TransitTestStorage.open(directory);
    provider = storage.provider();
    storageManager = mock(StorageManager.class);
    when(storageManager.isReady()).thenReturn(true);
    when(storageManager.provider()).thenReturn(Optional.of(provider));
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
  void usedRemovalBlocksOnlyTheAdjacentEdges() {
    writeBuild(true);
    RailGraphService service = load();

    sync(service).delete(block(0, 62, 0), definition(A));

    assertTrue(service.isServingRetainedStaleSnapshot(worldId), "其余线路照常，图继续用");
    assertEquals(Set.of(AB), service.pendingRebuildBlockedEdges(worldId));
    assertEquals(
        List.of(PendingRebuildCell.signChange(rail(0), A)),
        provider.railPendingRebuildCells().listByWorld(worldId));
    verify(listener)
        .onStale(
            eq(world),
            any(),
            eq(GraphStaleListener.Level.NONE),
            eq(GraphStaleListener.Level.RETAINED));
  }

  @Test
  void restoringTheSignLiftsTheBlock() {
    writeBuild(true);
    RailGraphService service = load();
    RailNodeIncrementalSync sync = sync(service);
    sync.delete(block(0, 62, 0), definition(A));

    sync.upsert(block(0, 62, 0), definition(A));

    assertTrue(service.getStaleState(world).isEmpty());
    assertTrue(service.pendingRebuildBlockedEdges(worldId).isEmpty());
    assertTrue(provider.railPendingRebuildCells().listByWorld(worldId).isEmpty());
    verify(listener).onRecovered(world);
  }

  @Test
  void movedSignBlocksWhereItUsedToBe() {
    writeBuild(true);
    RailGraphService service = load();
    usage.set(Optional.empty());

    // 没有交路用它也要封：图里这个节点的位置已经不对了。
    sync(service).upsert(block(0, 62, 40), definition(A));

    assertTrue(service.isServingRetainedStaleSnapshot(worldId));
    assertEquals(Set.of(AB), service.pendingRebuildBlockedEdges(worldId));
  }

  @Test
  void unusedRemovalDoesNotBlock() {
    writeBuild(true);
    RailGraphService service = load();
    usage.set(Optional.empty());

    sync(service).delete(block(0, 62, 0), definition(A));

    assertTrue(service.isServingRetainedStaleSnapshot(worldId));
    assertTrue(service.pendingRebuildBlockedEdges(worldId).isEmpty());
  }

  @Test
  void usedRemovalNextToAnUnindexedEdgeEvicts() {
    writeBuild(false);
    RailGraphService service = load();

    sync(service).delete(block(0, 62, 0), definition(A));

    assertTrue(service.getSnapshot(world).isEmpty(), "A–B 的足迹没进索引：定位不到，整图失效");
  }

  @Test
  void localBlockSurvivesARestart() {
    writeBuild(true);
    sync(load()).delete(block(0, 62, 0), definition(A));

    RailGraphService restarted = load();

    assertTrue(restarted.isServingRetainedStaleSnapshot(worldId));
    assertEquals(Set.of(AB), restarted.pendingRebuildBlockedEdges(worldId));
  }

  @Test
  void reconcileAfterLoadBlocksUsedSignsRemovedWhileTheServerWasDown() {
    writeBuild(true);
    provider.railNodes().replaceWorld(worldId, List.of(node(B, 9), node(C, 20)));
    RailGraphService service = load();
    assertTrue(service.isServingRetainedStaleSnapshot(worldId));
    assertTrue(service.pendingRebuildBlockedEdges(worldId).isEmpty(), "载入时还判不了交路");

    sync(service).reconcileAfterLoad(List.of(world));

    assertEquals(Set.of(AB), service.pendingRebuildBlockedEdges(worldId));
    assertEquals(1, provider.railPendingRebuildCells().listByWorld(worldId).size());
  }

  @Test
  void reconcileAfterLoadLeavesUnusedChangesUnblocked() {
    writeBuild(true);
    provider.railNodes().replaceWorld(worldId, List.of(node(B, 9), node(C, 20)));
    RailGraphService service = load();
    usage.set(Optional.empty());

    sync(service).reconcileAfterLoad(List.of(world));

    assertTrue(service.isServingRetainedStaleSnapshot(worldId));
    assertTrue(service.pendingRebuildBlockedEdges(worldId).isEmpty());
  }

  private RailGraphService load() {
    RailGraphService service = new RailGraphService();
    service.loadFromStorage(provider, List.of(world));
    return service;
  }

  private RailNodeIncrementalSync sync(RailGraphService service) {
    return new RailNodeIncrementalSync(
        storageManager, service, null, listener, (w, definition) -> usage.get());
  }

  /** A–B 足迹 x=0..9、B–C 足迹 x=9..20（y=64）；{@code abIndexed} 为假时 A–B 没有足迹。 */
  private void writeBuild(boolean abIndexed) {
    List<RailNodeRecord> nodes = List.of(node(A, 0), node(B, 9), node(C, 20));
    provider.railNodes().replaceWorld(worldId, nodes);
    provider.railSnapshotNodes().replaceWorld(worldId, nodes);
    provider
        .railEdges()
        .replaceWorld(
            worldId,
            List.of(
                abIndexed
                    ? new RailEdgeRecord(worldId, AB, 9, 0.0, true, rails(0, 9))
                    : new RailEdgeRecord(worldId, AB, 9, 0.0, true),
                new RailEdgeRecord(worldId, BC, 11, 0.0, true, rails(9, 20))));
    provider
        .railGraphSnapshots()
        .save(
            new RailGraphSnapshotRecord(
                worldId, BUILT_AT, nodes.size(), 2, RailGraphSignature.signatureForNodes(nodes)));
  }

  private RailNodeRecord node(NodeId id, int x) {
    return new RailNodeRecord(
        worldId, id, NodeType.WAYPOINT, x, 62, 0, Optional.of(id.value()), Optional.empty());
  }

  private static SignNodeDefinition definition(NodeId id) {
    return new SignNodeDefinition(id, NodeType.WAYPOINT, Optional.of(id.value()), Optional.empty());
  }

  private static Set<RailFootprintCell> rails(int fromX, int toX) {
    Set<RailFootprintCell> cells = new TreeSet<>();
    for (int x = fromX; x <= toX; x++) {
      cells.add(rail(x));
    }
    return cells;
  }

  private static RailFootprintCell rail(int x) {
    return new RailFootprintCell(x, 64, 0);
  }

  private Block block(int x, int y, int z) {
    Location location = mock(Location.class);
    when(location.getWorld()).thenReturn(world);
    when(location.getBlockX()).thenReturn(x);
    when(location.getBlockY()).thenReturn(y);
    when(location.getBlockZ()).thenReturn(z);
    Block block = mock(Block.class);
    when(block.getWorld()).thenReturn(world);
    when(block.getLocation()).thenReturn(location);
    when(block.getX()).thenReturn(x);
    when(block.getY()).thenReturn(y);
    when(block.getZ()).thenReturn(z);
    return block;
  }
}
