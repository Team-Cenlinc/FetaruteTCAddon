package org.fetarute.fetaruteTCAddon.dispatcher.graph.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.PendingRebuildCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphSignature;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailEdgeFootprint;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailInterlockingState;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailGraphSnapshotRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailGraphSnapshotRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailNodeRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailPendingRebuildCellRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.sync.RailNodeIncrementalSync.TrackEditOutcome;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.fetarute.fetaruteTCAddon.integration.tcc.TccTrackCommandGuard;
import org.fetarute.fetaruteTCAddon.storage.StorageManager;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;
import org.fetarute.fetaruteTCAddon.storage.api.StorageTransaction;
import org.fetarute.fetaruteTCAddon.storage.api.StorageTransactionManager;
import org.fetarute.fetaruteTCAddon.storage.api.TransactionCallback;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

final class RailNodeIncrementalSyncTest {

  private final RailPendingRebuildCellRepository pendingCells =
      mock(RailPendingRebuildCellRepository.class);

  /** 插件日志：用字段持有，否则 Logger 只被弱引用，挂上的 Handler 可能随它一起被回收。 */
  private static final java.util.logging.Logger PLUGIN_LOGGER =
      java.util.logging.Logger.getLogger("FetaruteTCAddon");

  private static final class DirectTransactionManager implements StorageTransactionManager {

    @Override
    public StorageTransaction begin() {
      throw new UnsupportedOperationException("begin() 不应在该测试中被调用");
    }

    @Override
    public <T> T execute(TransactionCallback<T> callback) throws StorageException {
      try {
        return callback.doInTransaction();
      } catch (StorageException ex) {
        throw ex;
      } catch (Exception ex) {
        throw new StorageException("事务执行失败", ex);
      }
    }
  }

  @Test
  void upsertMarksGraphStaleWhenSignatureMismatch() {
    UUID worldId = UUID.randomUUID();
    World world = mock(World.class);
    when(world.getUID()).thenReturn(worldId);

    Block block = mockBlock(world, 1, 64, 2);
    SignNodeDefinition definition =
        new SignNodeDefinition(
            NodeId.of("SURN:PTK:GPT:1:00"),
            NodeType.WAYPOINT,
            Optional.of("SURN:PTK:GPT:1:00"),
            Optional.empty());

    RailNodeRecord existingNode =
        new RailNodeRecord(
            worldId,
            definition.nodeId(),
            definition.nodeType(),
            1,
            64,
            2,
            definition.trainCartsDestination(),
            Optional.empty());
    List<RailNodeRecord> nodes = List.of(existingNode);
    String currentSignature = RailGraphSignature.signatureForNodes(nodes);

    RailGraphSnapshotRecord snapshot =
        new RailGraphSnapshotRecord(worldId, Instant.EPOCH, 1, 0, "deadbeef");

    RailNodeRepository nodeRepo = mock(RailNodeRepository.class);
    when(nodeRepo.listByWorld(worldId)).thenReturn(nodes);

    RailGraphSnapshotRepository snapshotRepo = mock(RailGraphSnapshotRepository.class);
    when(snapshotRepo.findByWorld(worldId)).thenReturn(Optional.of(snapshot));

    StorageProvider provider = mock(StorageProvider.class);
    when(provider.railNodes()).thenReturn(nodeRepo);
    when(provider.railGraphSnapshots()).thenReturn(snapshotRepo);
    when(provider.railPendingRebuildCells()).thenReturn(pendingCells);
    when(provider.transactionManager()).thenReturn(directTransactionManager());

    StorageManager storageManager = mock(StorageManager.class);
    when(storageManager.isReady()).thenReturn(true);
    when(storageManager.provider()).thenReturn(Optional.of(provider));

    RailGraphService railGraphService = mock(RailGraphService.class);
    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(storageManager, railGraphService, null);

    sync.upsert(block, definition);

    // 同一位置原本没有节点：不删任何行，直接写入。
    verify(nodeRepo, never()).delete(any(), any());
    ArgumentCaptor<RailNodeRecord> recordCaptor = ArgumentCaptor.forClass(RailNodeRecord.class);
    verify(nodeRepo).upsert(recordCaptor.capture());
    assertEquals(definition.nodeId(), recordCaptor.getValue().nodeId());

    ArgumentCaptor<RailGraphService.RailGraphStaleState> staleCaptor =
        ArgumentCaptor.forClass(RailGraphService.RailGraphStaleState.class);
    verify(railGraphService).markStale(eq(world), staleCaptor.capture());
    RailGraphService.RailGraphStaleState stale = staleCaptor.getValue();
    assertEquals("deadbeef", stale.snapshotSignature());
    assertEquals(currentSignature, stale.currentSignature());
    verify(railGraphService, never()).reloadFromStorage(any(), any(), any(), any());
  }

  @Test
  void upsertKeepsAutoBlockRowAtSamePositionAndReplacesSignRowById() {
    UUID worldId = UUID.randomUUID();
    World world = mock(World.class);
    when(world.getUID()).thenReturn(worldId);

    Block block = mockBlock(world, 1, 64, 2);
    SignNodeDefinition definition =
        new SignNodeDefinition(
            NodeId.of("SURN:PTK:GPT:1:01"),
            NodeType.WAYPOINT,
            Optional.of("SURN:PTK:GPT:1:01"),
            Optional.empty());
    // 自动闭塞点的锚点方块与新牌子所在的轨道方块重合，另有一块旧牌子被顶掉。
    RailNodeRecord autoBlock =
        new RailNodeRecord(
            worldId,
            NodeId.of("AUTO:world:1:64:2"),
            NodeType.AUTO_BLOCK,
            1,
            64,
            2,
            Optional.empty(),
            Optional.empty());
    RailNodeRecord oldSign =
        new RailNodeRecord(
            worldId,
            NodeId.of("SURN:PTK:GPT:1:00"),
            NodeType.WAYPOINT,
            1,
            64,
            2,
            Optional.of("SURN:PTK:GPT:1:00"),
            Optional.empty());

    RailNodeRepository nodeRepo = mock(RailNodeRepository.class);
    when(nodeRepo.listByPosition(worldId, 1, 64, 2)).thenReturn(List.of(autoBlock, oldSign));
    when(nodeRepo.listByWorld(worldId)).thenReturn(List.of(autoBlock));

    RailGraphSnapshotRepository snapshotRepo = mock(RailGraphSnapshotRepository.class);
    when(snapshotRepo.findByWorld(worldId)).thenReturn(Optional.empty());

    StorageProvider provider = mock(StorageProvider.class);
    when(provider.railNodes()).thenReturn(nodeRepo);
    when(provider.railGraphSnapshots()).thenReturn(snapshotRepo);
    when(provider.railPendingRebuildCells()).thenReturn(pendingCells);
    when(provider.transactionManager()).thenReturn(directTransactionManager());

    StorageManager storageManager = mock(StorageManager.class);
    when(storageManager.isReady()).thenReturn(true);
    when(storageManager.provider()).thenReturn(Optional.of(provider));

    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(storageManager, mock(RailGraphService.class), null);

    sync.upsert(block, definition);

    verify(nodeRepo).delete(worldId, oldSign.nodeId());
    verify(nodeRepo, never()).delete(worldId, autoBlock.nodeId());
    verify(nodeRepo, never()).deleteByPosition(any(), anyInt(), anyInt(), anyInt());
    verify(nodeRepo).upsert(any(RailNodeRecord.class));
  }

  @Test
  void upsertReloadsSnapshotWhenSignatureMatchesAndStalePresent() {
    UUID worldId = UUID.randomUUID();
    World world = mock(World.class);
    when(world.getUID()).thenReturn(worldId);

    Block block = mockBlock(world, 1, 64, 2);
    SignNodeDefinition definition =
        new SignNodeDefinition(
            NodeId.of("SURN:PTK:GPT:1:00"),
            NodeType.WAYPOINT,
            Optional.of("SURN:PTK:GPT:1:00"),
            Optional.empty());

    RailNodeRecord existingNode =
        new RailNodeRecord(
            worldId,
            definition.nodeId(),
            definition.nodeType(),
            1,
            64,
            2,
            definition.trainCartsDestination(),
            Optional.empty());
    List<RailNodeRecord> nodes = List.of(existingNode);
    String currentSignature = RailGraphSignature.signatureForNodes(nodes);

    RailGraphSnapshotRecord snapshot =
        new RailGraphSnapshotRecord(worldId, Instant.EPOCH, 1, 0, currentSignature);

    RailNodeRepository nodeRepo = mock(RailNodeRepository.class);
    when(nodeRepo.listByWorld(worldId)).thenReturn(nodes);

    RailGraphSnapshotRepository snapshotRepo = mock(RailGraphSnapshotRepository.class);
    when(snapshotRepo.findByWorld(worldId)).thenReturn(Optional.of(snapshot));

    StorageProvider provider = mock(StorageProvider.class);
    when(provider.railNodes()).thenReturn(nodeRepo);
    when(provider.railGraphSnapshots()).thenReturn(snapshotRepo);
    when(provider.railPendingRebuildCells()).thenReturn(pendingCells);
    when(provider.transactionManager()).thenReturn(directTransactionManager());

    StorageManager storageManager = mock(StorageManager.class);
    when(storageManager.isReady()).thenReturn(true);
    when(storageManager.provider()).thenReturn(Optional.of(provider));

    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getSnapshot(world)).thenReturn(Optional.empty());
    when(railGraphService.getStaleState(world))
        .thenReturn(
            Optional.of(
                new RailGraphService.RailGraphStaleState(Instant.EPOCH, "a", "b", 1, 0, 1)));

    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(storageManager, railGraphService, null);

    sync.upsert(block, definition);

    verify(nodeRepo, never()).delete(any(), any());
    verify(nodeRepo).upsert(any(RailNodeRecord.class));
    verify(railGraphService).reloadFromStorage(eq(provider), eq(world), any(), any());
    verify(railGraphService, never()).markStale(any(), any());
  }

  @Test
  void deleteMarksGraphStaleWhenSignatureMismatch() {
    UUID worldId = UUID.randomUUID();
    World world = mock(World.class);
    when(world.getUID()).thenReturn(worldId);

    Block block = mockBlock(world, 1, 64, 2);
    SignNodeDefinition definition =
        new SignNodeDefinition(
            NodeId.of("SURN:PTK:GPT:1:00"),
            NodeType.WAYPOINT,
            Optional.of("SURN:PTK:GPT:1:00"),
            Optional.empty());

    RailNodeRecord existingNode =
        new RailNodeRecord(
            worldId,
            definition.nodeId(),
            definition.nodeType(),
            1,
            64,
            2,
            definition.trainCartsDestination(),
            Optional.empty());
    List<RailNodeRecord> nodes = List.of(existingNode);
    String currentSignature = RailGraphSignature.signatureForNodes(nodes);

    RailGraphSnapshotRecord snapshot =
        new RailGraphSnapshotRecord(worldId, Instant.EPOCH, 1, 0, "deadbeef");

    RailNodeRepository nodeRepo = mock(RailNodeRepository.class);
    when(nodeRepo.listByWorld(worldId)).thenReturn(nodes);

    RailGraphSnapshotRepository snapshotRepo = mock(RailGraphSnapshotRepository.class);
    when(snapshotRepo.findByWorld(worldId)).thenReturn(Optional.of(snapshot));

    StorageProvider provider = mock(StorageProvider.class);
    when(provider.railNodes()).thenReturn(nodeRepo);
    when(provider.railGraphSnapshots()).thenReturn(snapshotRepo);
    when(provider.railPendingRebuildCells()).thenReturn(pendingCells);
    when(provider.transactionManager()).thenReturn(directTransactionManager());

    StorageManager storageManager = mock(StorageManager.class);
    when(storageManager.isReady()).thenReturn(true);
    when(storageManager.provider()).thenReturn(Optional.of(provider));

    RailGraphService railGraphService = mock(RailGraphService.class);
    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(storageManager, railGraphService, null);

    sync.delete(block, definition);

    verify(nodeRepo).delete(worldId, definition.nodeId());
    ArgumentCaptor<RailGraphService.RailGraphStaleState> staleCaptor =
        ArgumentCaptor.forClass(RailGraphService.RailGraphStaleState.class);
    verify(railGraphService).markStale(eq(world), staleCaptor.capture());
    RailGraphService.RailGraphStaleState stale = staleCaptor.getValue();
    assertEquals("deadbeef", stale.snapshotSignature());
    assertEquals(currentSignature, stale.currentSignature());
  }

  @Test
  void noOpWhenStorageNotReady() {
    UUID worldId = UUID.randomUUID();
    World world = mock(World.class);
    when(world.getUID()).thenReturn(worldId);

    Block block = mockBlock(world, 1, 64, 2);
    SignNodeDefinition definition =
        new SignNodeDefinition(
            NodeId.of("SURN:PTK:GPT:1:00"),
            NodeType.WAYPOINT,
            Optional.of("SURN:PTK:GPT:1:00"),
            Optional.empty());

    StorageManager storageManager = mock(StorageManager.class);
    when(storageManager.isReady()).thenReturn(false);
    RailGraphService railGraphService = mock(RailGraphService.class);
    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(storageManager, railGraphService, null);

    sync.upsert(block, definition);
    sync.delete(block, definition);

    verify(storageManager, never()).provider();
    verifyNoInteractions(railGraphService);
  }

  private Block mockBlock(World world, int x, int y, int z) {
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

  /** 单节点、单快照的存储桩：库里只有 {@code definition} 这一个节点，快照签名为 {@code snapshotSignature}。 */
  private StorageManager storageWith(
      UUID worldId, SignNodeDefinition definition, String snapshotSignature) {
    RailNodeRecord node =
        new RailNodeRecord(
            worldId,
            definition.nodeId(),
            definition.nodeType(),
            1,
            64,
            2,
            definition.trainCartsDestination(),
            Optional.empty());
    return storageWith(worldId, List.of(node), snapshotSignature);
  }

  private StorageManager storageWith(
      UUID worldId, List<RailNodeRecord> nodes, String snapshotSignature) {
    RailNodeRepository nodeRepo = mock(RailNodeRepository.class);
    when(nodeRepo.listByWorld(worldId)).thenReturn(nodes);
    when(nodeRepo.listByPosition(eq(worldId), anyInt(), anyInt(), anyInt()))
        .thenAnswer(
            invocation ->
                nodes.stream()
                    .filter(
                        node ->
                            node.x() == invocation.<Integer>getArgument(1)
                                && node.y() == invocation.<Integer>getArgument(2)
                                && node.z() == invocation.<Integer>getArgument(3))
                    .toList());
    when(nodeRepo.delete(eq(worldId), any()))
        .thenAnswer(
            invocation ->
                (int)
                    nodes.stream()
                        .filter(node -> node.nodeId().equals(invocation.getArgument(1)))
                        .count());
    RailGraphSnapshotRepository snapshotRepo = mock(RailGraphSnapshotRepository.class);
    when(snapshotRepo.findByWorld(worldId))
        .thenReturn(
            Optional.of(
                new RailGraphSnapshotRecord(worldId, Instant.EPOCH, 1, 0, snapshotSignature)));
    StorageProvider provider = mock(StorageProvider.class);
    when(provider.railNodes()).thenReturn(nodeRepo);
    when(provider.railGraphSnapshots()).thenReturn(snapshotRepo);
    when(provider.railPendingRebuildCells()).thenReturn(pendingCells);
    when(provider.transactionManager()).thenReturn(directTransactionManager());
    StorageManager storageManager = mock(StorageManager.class);
    when(storageManager.isReady()).thenReturn(true);
    when(storageManager.provider()).thenReturn(Optional.of(provider));
    return storageManager;
  }

  private static SignNodeDefinition waypoint() {
    return new SignNodeDefinition(
        NodeId.of("SURN:PTK:GPT:1:00"),
        NodeType.WAYPOINT,
        Optional.of("SURN:PTK:GPT:1:00"),
        Optional.empty());
  }

  private static RailGraphService.RailGraphStaleState staleState() {
    return new RailGraphService.RailGraphStaleState(Instant.EPOCH, "a", "b", 1, 0, 1);
  }

  @Test
  void usedAdditionRemovesServedGraph() {
    World world = world();
    SignNodeDefinition definition = waypoint();
    RailGraphService service = servedService(world);
    GraphStaleListener listener = mock(GraphStaleListener.class);
    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(
            storageWith(world.getUID(), definition, "deadbeef"),
            service,
            null,
            listener,
            (w, def) -> Optional.of("交路 X 第 1 站"));

    sync.upsert(mockBlock(world, 1, 64, 2), definition);

    assertTrue(service.getSnapshot(world).isEmpty());
    verify(listener)
        .onStale(
            world,
            new GraphStaleListener.NodeChange(
                definition, 1, 64, 2, false, Optional.of("交路 X 第 1 站")),
            GraphStaleListener.Level.NONE,
            GraphStaleListener.Level.EVICTED);
    verify(listener, never()).onRecovered(any());
  }

  @Test
  void unusedRemovalKeepsServingTheOldGraph() {
    World world = world();
    SignNodeDefinition definition = waypoint();
    RailGraphService service = servedService(world, definition.nodeId());
    GraphStaleListener listener = mock(GraphStaleListener.class);
    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(
            storageWith(world.getUID(), definition, "deadbeef"),
            service,
            null,
            listener,
            (w, def) -> Optional.empty());

    sync.delete(mockBlock(world, 1, 64, 2), definition);

    assertTrue(service.getSnapshot(world).isPresent());
    assertTrue(service.isServingRetainedStaleSnapshot(world.getUID()));
    verify(listener)
        .onStale(
            world,
            new GraphStaleListener.NodeChange(definition, 1, 64, 2, true),
            GraphStaleListener.Level.NONE,
            GraphStaleListener.Level.RETAINED);
  }

  @Test
  void usedChangeOnRetainedWorldEscalatesToEviction() {
    World world = world();
    SignNodeDefinition definition = waypoint();
    RailGraphService service = servedService(world, definition.nodeId());
    GraphStaleListener listener = mock(GraphStaleListener.class);
    java.util.concurrent.atomic.AtomicReference<Optional<String>> usage =
        new java.util.concurrent.atomic.AtomicReference<>(Optional.empty());
    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(
            storageWith(world.getUID(), definition, "deadbeef"),
            service,
            null,
            listener,
            (w, def) -> usage.get());
    sync.delete(mockBlock(world, 1, 64, 2), definition);

    usage.set(Optional.of("交路 X 第 2 站"));
    sync.delete(mockBlock(world, 1, 64, 2), definition);

    assertTrue(service.getSnapshot(world).isEmpty());
    verify(listener)
        .onStale(
            eq(world),
            any(),
            eq(GraphStaleListener.Level.RETAINED),
            eq(GraphStaleListener.Level.EVICTED));
  }

  @Test
  void evictedWorldStaysEvictedWithoutConsultingUsage() {
    World world = world();
    SignNodeDefinition definition = waypoint();
    RailGraphService service = servedService(world);
    service.markStale(world, staleState());
    GraphStaleListener listener = mock(GraphStaleListener.class);
    GraphNodeUsage usage = mock(GraphNodeUsage.class);
    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(
            storageWith(world.getUID(), definition, "deadbeef"), service, null, listener, usage);

    sync.delete(mockBlock(world, 1, 64, 2), definition);

    verifyNoInteractions(usage);
    assertTrue(service.getSnapshot(world).isEmpty());
    verify(listener)
        .onStale(
            world,
            new GraphStaleListener.NodeChange(definition, 1, 64, 2, true),
            GraphStaleListener.Level.EVICTED,
            GraphStaleListener.Level.EVICTED);
  }

  @Test
  void additionWhoseIdIsAlreadyInTheServedGraphCountsAsUsed() {
    World world = world();
    SignNodeDefinition definition = waypoint();
    RailGraphService service = servedService(world, definition.nodeId());
    GraphStaleListener listener = mock(GraphStaleListener.class);
    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(
            storageWith(world.getUID(), List.of(), "deadbeef"),
            service,
            null,
            listener,
            (w, def) -> Optional.empty());

    // 拆掉后换了个地方放回：旧图里这个节点还在原位置。
    sync.upsert(mockBlock(world, 9, 64, 9), definition);

    assertTrue(service.getSnapshot(world).isEmpty());
    verify(listener)
        .onStale(
            world,
            new GraphStaleListener.NodeChange(
                definition, 9, 64, 9, false, Optional.of("旧图里已有同名节点")),
            GraphStaleListener.Level.NONE,
            GraphStaleListener.Level.EVICTED);
  }

  @Test
  void nodeReplacedAtTheSamePositionIsJudgedToo() {
    World world = world();
    SignNodeDefinition replacement =
        new SignNodeDefinition(
            NodeId.of("SURN:PTK:GPT:1:01"), NodeType.WAYPOINT, Optional.empty(), Optional.empty());
    RailNodeRecord old =
        new RailNodeRecord(
            world.getUID(),
            NodeId.of("SURN:PTK:GPT:1:00"),
            NodeType.WAYPOINT,
            1,
            64,
            2,
            Optional.empty(),
            Optional.empty());
    RailGraphService service = servedService(world, old.nodeId());
    GraphStaleListener listener = mock(GraphStaleListener.class);
    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(
            storageWith(world.getUID(), List.of(old), "deadbeef"),
            service,
            null,
            listener,
            (w, def) ->
                def.nodeId().equals(old.nodeId())
                    ? Optional.of("交路 X 第 1 个途经点")
                    : Optional.empty());

    sync.upsert(mockBlock(world, 1, 64, 2), replacement);

    assertTrue(service.getSnapshot(world).isEmpty());
    verify(listener)
        .onStale(
            eq(world),
            eq(
                new GraphStaleListener.NodeChange(
                    new SignNodeDefinition(
                        old.nodeId(), NodeType.WAYPOINT, Optional.empty(), Optional.empty()),
                    1,
                    64,
                    2,
                    true,
                    Optional.of("交路 X 第 1 个途经点"))),
            eq(GraphStaleListener.Level.NONE),
            eq(GraphStaleListener.Level.EVICTED));
    verify(listener)
        .onStale(
            eq(world),
            eq(new GraphStaleListener.NodeChange(replacement, 1, 64, 2, false)),
            eq(GraphStaleListener.Level.NONE),
            eq(GraphStaleListener.Level.EVICTED));
  }

  @Test
  void usageFailureCountsAsInUse() {
    World world = world();
    SignNodeDefinition definition = waypoint();
    RailGraphService service = servedService(world, definition.nodeId());
    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(
            storageWith(world.getUID(), definition, "deadbeef"),
            service,
            null,
            GraphStaleListener.noop(),
            (w, def) -> {
              throw new IllegalStateException("cache gone");
            });

    sync.delete(mockBlock(world, 1, 64, 2), definition);

    assertTrue(service.getSnapshot(world).isEmpty());
  }

  @Test
  void deleteOnAlreadyStaleWorldReportsNoTransition() {
    UUID worldId = UUID.randomUUID();
    World world = mock(World.class);
    when(world.getUID()).thenReturn(worldId);
    SignNodeDefinition definition = waypoint();
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getStaleState(world)).thenReturn(Optional.of(staleState()));
    GraphStaleListener listener = mock(GraphStaleListener.class);
    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(
            storageWith(worldId, definition, "deadbeef"), railGraphService, null, listener);

    sync.delete(mockBlock(world, 7, 70, -3), definition);

    verify(listener)
        .onStale(
            world,
            new GraphStaleListener.NodeChange(definition, 7, 70, -3, true),
            GraphStaleListener.Level.EVICTED,
            GraphStaleListener.Level.EVICTED);
  }

  @Test
  void recoveryIsReportedOnlyWhenReloadClearsStale() {
    UUID worldId = UUID.randomUUID();
    World world = mock(World.class);
    when(world.getUID()).thenReturn(worldId);
    SignNodeDefinition definition = waypoint();
    String matching =
        RailGraphSignature.signatureForNodes(
            List.of(
                new RailNodeRecord(
                    worldId,
                    definition.nodeId(),
                    definition.nodeType(),
                    1,
                    64,
                    2,
                    definition.trainCartsDestination(),
                    Optional.empty())));
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getStaleState(world))
        .thenReturn(Optional.of(staleState()), Optional.empty());
    runReloadCallbackInline(railGraphService);
    GraphStaleListener listener = mock(GraphStaleListener.class);
    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(
            storageWith(worldId, definition, matching), railGraphService, null, listener);

    sync.upsert(mockBlock(world, 1, 64, 2), definition);

    verify(railGraphService).reloadFromStorage(any(), eq(world), any(), any());
    verify(listener).onRecovered(world);
    verify(listener, never()).onStale(any(), any(), any(), any());
  }

  @Test
  void restoredSignaturesOnRetainedWorldClearTheMarkWithoutReloading() {
    World world = world();
    UUID worldId = world.getUID();
    SignNodeDefinition definition = waypoint();
    String matching =
        RailGraphSignature.signatureForNodes(
            List.of(
                new RailNodeRecord(
                    worldId,
                    definition.nodeId(),
                    definition.nodeType(),
                    1,
                    64,
                    2,
                    definition.trainCartsDestination(),
                    Optional.empty())));
    RailGraphService service = servedService(world, definition.nodeId());
    service.markStale(
        world,
        new RailGraphService.RailGraphStaleState(Instant.EPOCH, matching, "b", 1, 0, 2, true));
    RailGraph served = service.getSnapshot(world).orElseThrow().graph();
    long version = service.snapshotVersion();
    GraphStaleListener listener = mock(GraphStaleListener.class);
    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(
            storageWith(worldId, definition, matching),
            service,
            null,
            listener,
            (w, def) -> Optional.empty());

    sync.upsert(mockBlock(world, 1, 64, 2), definition);

    assertTrue(service.getStaleState(world).isEmpty(), "撤掉失效标记");
    assertSame(served, service.getSnapshot(world).orElseThrow().graph(), "旧图原样继续供，不从库重载");
    assertEquals(version, service.snapshotVersion(), "缓存不作废");
    verify(listener).onRecovered(world);
  }

  @Test
  void recoveryIsNotReportedWhenReloadLeavesGraphStale() {
    UUID worldId = UUID.randomUUID();
    World world = mock(World.class);
    when(world.getUID()).thenReturn(worldId);
    SignNodeDefinition definition = waypoint();
    String matching =
        RailGraphSignature.signatureForNodes(
            List.of(
                new RailNodeRecord(
                    worldId,
                    definition.nodeId(),
                    definition.nodeType(),
                    1,
                    64,
                    2,
                    definition.trainCartsDestination(),
                    Optional.empty())));
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getStaleState(world)).thenReturn(Optional.of(staleState()));
    runReloadCallbackInline(railGraphService);
    GraphStaleListener listener = mock(GraphStaleListener.class);
    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(
            storageWith(worldId, definition, matching), railGraphService, null, listener);

    sync.upsert(mockBlock(world, 1, 64, 2), definition);

    verify(railGraphService).reloadFromStorage(any(), eq(world), any(), any());
    verify(listener, never()).onRecovered(any());
  }

  @Test
  void deleteOfAlreadyRemovedNodeOnStaleWorldChangesNothing() {
    UUID worldId = UUID.randomUUID();
    World world = mock(World.class);
    when(world.getUID()).thenReturn(worldId);
    SignNodeDefinition definition = waypoint();
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getStaleState(world)).thenReturn(Optional.of(staleState()));
    GraphStaleListener listener = mock(GraphStaleListener.class);
    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(
            storageWith(worldId, List.of(), "deadbeef"), railGraphService, null, listener);

    // 拆牌监听已经删过一次；TC 下一 tick 的 destroy 再删同一个节点。
    sync.delete(mockBlock(world, 1, 64, 2), definition);

    verify(railGraphService, never()).markStale(any(), any());
    verify(listener, never()).onStale(any(), any(), any(), any());
  }

  @Test
  void doorDirectionOnlyChangeIsWrittenButDoesNotCountAsAGraphChange() {
    UUID worldId = UUID.randomUUID();
    World world = mock(World.class);
    when(world.getUID()).thenReturn(worldId);
    SignNodeDefinition station =
        new SignNodeDefinition(
            NodeId.of("SURC:S:PPK:1"),
            NodeType.STATION,
            Optional.of("SURC:S:PPK:1"),
            Optional.empty(),
            Optional.of("NORTH"));
    RailNodeRecord stored =
        new RailNodeRecord(
            worldId,
            station.nodeId(),
            station.nodeType(),
            1,
            64,
            2,
            station.trainCartsDestination(),
            station.waypointMetadata(),
            Optional.of("NORTH"));
    RailGraphService railGraphService = mock(RailGraphService.class);
    when(railGraphService.getStaleState(world)).thenReturn(Optional.of(staleState()));
    GraphStaleListener listener = mock(GraphStaleListener.class);
    StorageManager storage = storageWith(worldId, List.of(stored), "deadbeef");
    RailNodeRepository nodeRepo = storage.provider().orElseThrow().railNodes();
    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(storage, railGraphService, null, listener);

    // 原样重放：库没变，已失效的世界不再重复上报。
    sync.upsert(mockBlock(world, 1, 64, 2), station);
    verify(listener, never()).onStale(any(), any(), any(), any());

    // 只改开门方向：照常写库，但不算图的变化，不上报、不移出旧图。
    SignNodeDefinition both = station.withDoorDirection(Optional.of("BOTH"));
    sync.upsert(mockBlock(world, 1, 64, 2), both);

    ArgumentCaptor<RailNodeRecord> written = ArgumentCaptor.forClass(RailNodeRecord.class);
    verify(nodeRepo, times(2)).upsert(written.capture());
    assertEquals(Optional.of("NORTH"), written.getAllValues().get(0).doorDirection());
    assertEquals(Optional.of("BOTH"), written.getAllValues().get(1).doorDirection());
    verify(listener, never()).onStale(any(), any(), any(), any());
  }

  @Test
  void sameTickChangesShareOneSignatureCheck() {
    World world = world();
    SignNodeDefinition first = waypoint();
    SignNodeDefinition second =
        new SignNodeDefinition(
            NodeId.of("SURN:PTK:GPT:1:01"), NodeType.WAYPOINT, Optional.empty(), Optional.empty());
    RailNodeRecord secondRecord =
        new RailNodeRecord(
            world.getUID(),
            second.nodeId(),
            NodeType.WAYPOINT,
            5,
            64,
            2,
            Optional.empty(),
            Optional.empty());
    RailNodeRecord firstRecord =
        new RailNodeRecord(
            world.getUID(),
            first.nodeId(),
            NodeType.WAYPOINT,
            1,
            64,
            2,
            Optional.empty(),
            Optional.empty());
    StorageManager storage =
        storageWith(world.getUID(), List.of(firstRecord, secondRecord), "deadbeef");
    RailGraphService service = servedService(world, first.nodeId(), second.nodeId());
    GraphStaleListener listener = mock(GraphStaleListener.class);
    List<Runnable> nextTick = new java.util.ArrayList<>();
    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(
            storage, service, null, listener, (w, def) -> Optional.empty(), nextTick::add);

    sync.delete(mockBlock(world, 1, 64, 2), first);
    sync.delete(mockBlock(world, 5, 64, 2), second);
    assertEquals(1, nextTick.size(), "同一世界同一 tick 只排一次比对");
    verify(listener, never()).onStale(any(), any(), any(), any());
    nextTick.forEach(Runnable::run);

    StorageProvider provider = storage.provider().orElseThrow();
    verify(provider.railNodes(), times(1)).listByWorld(world.getUID());
    verify(listener, times(2))
        .onStale(
            eq(world),
            any(),
            eq(GraphStaleListener.Level.NONE),
            eq(GraphStaleListener.Level.RETAINED));
  }

  @Test
  void noOpDeleteInTheSameTickAsARealChangeIsNotReported() {
    World world = world();
    SignNodeDefinition real = waypoint();
    SignNodeDefinition ghost =
        new SignNodeDefinition(
            NodeId.of("SURN:PTK:GPT:1:02"), NodeType.WAYPOINT, Optional.empty(), Optional.empty());
    RailNodeRecord realRecord =
        new RailNodeRecord(
            world.getUID(),
            real.nodeId(),
            NodeType.WAYPOINT,
            1,
            64,
            2,
            Optional.empty(),
            Optional.empty());
    StorageManager storage = storageWith(world.getUID(), List.of(realRecord), "deadbeef");
    RailGraphService service = servedService(world, real.nodeId(), ghost.nodeId());
    GraphStaleListener listener = mock(GraphStaleListener.class);
    List<Runnable> nextTick = new java.util.ArrayList<>();
    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(
            storage, service, null, listener, (w, def) -> Optional.empty(), nextTick::add);

    // 拆牌监听已经删过 ghost；同一 tick 里 TC 的 destroy 再删一次（0 行），另有一块真实拆除。
    sync.delete(mockBlock(world, 1, 64, 2), real);
    sync.delete(mockBlock(world, 9, 64, 2), ghost);
    nextTick.forEach(Runnable::run);

    verify(listener, times(1)).onStale(eq(world), any(), any(), any());
    verify(listener)
        .onStale(
            eq(world),
            org.mockito.ArgumentMatchers.argThat(
                change -> change.definition().nodeId().equals(real.nodeId())),
            any(),
            any());
  }

  @Test
  void listenerFailureDoesNotUndoStaleMarking() {
    UUID worldId = UUID.randomUUID();
    World world = mock(World.class);
    when(world.getUID()).thenReturn(worldId);
    SignNodeDefinition definition = waypoint();
    RailGraphService railGraphService = mock(RailGraphService.class);
    GraphStaleListener listener = mock(GraphStaleListener.class);
    doThrow(new IllegalStateException("boom")).when(listener).onStale(any(), any(), any(), any());
    java.util.List<String> debug = new java.util.ArrayList<>();
    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(
            storageWith(worldId, definition, "deadbeef"), railGraphService, debug::add, listener);

    sync.delete(mockBlock(world, 1, 64, 2), definition);

    verify(railGraphService).markStale(eq(world), any());
    assertEquals(1, debug.size());
    assertTrue(debug.get(0).startsWith("调度图失效告警失败"), debug.get(0));
  }

  /** 写库失败：控制台告警，图按在用规则标为失效（这里节点没有交路在用，只打标记）。 */
  @Test
  void failedWriteWarnsAndMarksServedGraphStale() {
    World world = world();
    SignNodeDefinition definition = waypoint();
    RailGraphService service = servedService(world, definition.nodeId());
    GraphStaleListener listener = mock(GraphStaleListener.class);
    java.util.concurrent.atomic.AtomicBoolean failing =
        new java.util.concurrent.atomic.AtomicBoolean(true);
    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(
            switchableStorage(
                world.getUID(),
                definition,
                failing,
                new java.util.concurrent.atomic.AtomicReference<>("deadbeef")),
            service,
            null,
            listener,
            (w, def) -> Optional.empty());
    List<java.util.logging.LogRecord> warnings = new java.util.ArrayList<>();
    java.util.logging.Handler capture = capturing(warnings);
    PLUGIN_LOGGER.addHandler(capture);
    try {
      sync.delete(mockBlock(world, 1, 64, 2), definition);
    } finally {
      PLUGIN_LOGGER.removeHandler(capture);
    }

    assertTrue(
        warnings.stream()
            .anyMatch(
                record ->
                    record.getLevel() == java.util.logging.Level.WARNING
                        && record.getMessage().contains("节点牌子写入存储失败")
                        && record.getMessage().contains(definition.nodeId().value())));
    assertTrue(service.isServingRetainedStaleSnapshot(world.getUID()));
    assertEquals(
        RailNodeIncrementalSync.UNSYNCED_SIGNATURE,
        service.getStaleState(world).orElseThrow().currentSignature());
    verify(listener)
        .onStale(
            world,
            new GraphStaleListener.NodeChange(definition, 1, 64, 2, true),
            GraphStaleListener.Level.NONE,
            GraphStaleListener.Level.RETAINED);
  }

  /** 写库失败后库里签名仍与快照一致：库没跟上世界里的牌子，失效标记不能因此撤销；重建图之后恢复正常的撤销。 */
  @Test
  void staleMarkFromFailedWriteSurvivesMatchingSignatureUntilRebuild() {
    World world = world();
    UUID worldId = world.getUID();
    SignNodeDefinition definition = waypoint();
    String matching =
        RailGraphSignature.signatureForNodes(
            List.of(
                new RailNodeRecord(
                    worldId,
                    definition.nodeId(),
                    definition.nodeType(),
                    1,
                    64,
                    2,
                    definition.trainCartsDestination(),
                    Optional.empty())));
    RailGraphService service = servedService(world, definition.nodeId());
    RailGraph served = service.getSnapshot(world).orElseThrow().graph();
    GraphStaleListener listener = mock(GraphStaleListener.class);
    java.util.concurrent.atomic.AtomicBoolean failing =
        new java.util.concurrent.atomic.AtomicBoolean(true);
    java.util.concurrent.atomic.AtomicReference<String> snapshotSignature =
        new java.util.concurrent.atomic.AtomicReference<>(matching);
    StorageManager storage = switchableStorage(worldId, definition, failing, snapshotSignature);
    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(storage, service, null, listener, (w, def) -> Optional.empty());
    Block block = mockBlock(world, 1, 64, 2);

    sync.delete(block, definition);
    failing.set(false);
    sync.delete(block, definition);

    assertTrue(service.getStaleState(world).isPresent(), "签名一致也不撤销写库失败标出的失效");
    verify(listener, never()).onRecovered(any());
    // 库恢复后补写：快照记录的签名改成"未同步"，重启后从库载入同样判为失效。
    verify(storage.provider().orElseThrow().railGraphSnapshots())
        .save(
            org.mockito.ArgumentMatchers.argThat(
                record ->
                    RailNodeIncrementalSync.UNSYNCED_SIGNATURE.equals(record.nodeSignature())));

    // 重建图：失效标记被撤掉，之后的签名比对照常工作。
    service.putSnapshot(world, served, Instant.EPOCH);
    snapshotSignature.set("deadbeef");
    sync.delete(block, definition);
    assertTrue(service.isServingRetainedStaleSnapshot(worldId));
    snapshotSignature.set(matching);
    sync.delete(block, definition);

    assertTrue(service.getStaleState(world).isEmpty());
    verify(listener).onRecovered(world);
  }

  /** 写库失败时同一位置原来的节点在世界里被顶掉了：它有交路在用，旧图就得移出，不能只看新节点。 */
  @Test
  void failedUpsertJudgesTheDisplacedNodeToo() {
    World world = world();
    SignNodeDefinition displaced = waypoint();
    SignNodeDefinition replacement =
        new SignNodeDefinition(
            NodeId.of("SURN:PTK:GPT:1:01"),
            NodeType.WAYPOINT,
            Optional.of("SURN:PTK:GPT:1:01"),
            Optional.empty());
    RailGraphService service = servedService(world, displaced.nodeId());
    RailNodeIncrementalSync sync =
        new RailNodeIncrementalSync(
            switchableStorage(
                world.getUID(),
                displaced,
                new java.util.concurrent.atomic.AtomicBoolean(true),
                new java.util.concurrent.atomic.AtomicReference<>("deadbeef")),
            service,
            null,
            mock(GraphStaleListener.class),
            (w, def) ->
                def.nodeId().equals(displaced.nodeId())
                    ? Optional.of("交路 X 第 1 站")
                    : Optional.empty());

    sync.upsert(mockBlock(world, 1, 64, 2), replacement);

    assertTrue(service.getSnapshot(world).isEmpty(), "被顶掉的节点在用：旧图移出");
    assertTrue(service.getStaleState(world).isPresent());
  }

  /** 写库可切换失败的存储桩：库里只有 {@code definition} 这一个节点，快照签名随时可改。 */
  private StorageManager switchableStorage(
      UUID worldId,
      SignNodeDefinition definition,
      java.util.concurrent.atomic.AtomicBoolean failing,
      java.util.concurrent.atomic.AtomicReference<String> snapshotSignature) {
    RailNodeRecord node =
        new RailNodeRecord(
            worldId,
            definition.nodeId(),
            definition.nodeType(),
            1,
            64,
            2,
            definition.trainCartsDestination(),
            Optional.empty());
    RailNodeRepository nodeRepo = mock(RailNodeRepository.class);
    when(nodeRepo.listByWorld(worldId)).thenReturn(List.of(node));
    when(nodeRepo.listByPosition(eq(worldId), anyInt(), anyInt(), anyInt()))
        .thenReturn(List.of(node));
    when(nodeRepo.delete(eq(worldId), any())).thenReturn(1);
    RailGraphSnapshotRepository snapshotRepo = mock(RailGraphSnapshotRepository.class);
    when(snapshotRepo.findByWorld(worldId))
        .thenAnswer(
            invocation ->
                Optional.of(
                    new RailGraphSnapshotRecord(
                        worldId, Instant.EPOCH, 1, 0, snapshotSignature.get())));
    StorageTransactionManager direct = directTransactionManager();
    StorageTransactionManager switchable =
        new StorageTransactionManager() {
          @Override
          public StorageTransaction begin() {
            throw new UnsupportedOperationException("begin() 不应在该测试中被调用");
          }

          @Override
          public <T> T execute(TransactionCallback<T> callback) {
            if (failing.get()) {
              throw new StorageException("写库失败");
            }
            return direct.execute(callback);
          }
        };
    StorageProvider provider = mock(StorageProvider.class);
    when(provider.railNodes()).thenReturn(nodeRepo);
    when(provider.railGraphSnapshots()).thenReturn(snapshotRepo);
    when(provider.railPendingRebuildCells()).thenReturn(pendingCells);
    when(provider.transactionManager()).thenReturn(switchable);
    StorageManager storageManager = mock(StorageManager.class);
    when(storageManager.isReady()).thenReturn(true);
    when(storageManager.provider()).thenReturn(Optional.of(provider));
    return storageManager;
  }

  private static java.util.logging.Handler capturing(List<java.util.logging.LogRecord> records) {
    return new java.util.logging.Handler() {
      @Override
      public void publish(java.util.logging.LogRecord record) {
        records.add(record);
      }

      @Override
      public void flush() {}

      @Override
      public void close() {}
    };
  }

  private static World world() {
    World world = mock(World.class);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    when(world.getName()).thenReturn("surn");
    return world;
  }

  @Test
  void locatedTrackEditBlocksOnlyThoseEdgesAndPersistsTheCellsOnce() {
    World world = trackEditWorld();
    RailGraphService service = new RailGraphService();
    service.putSnapshot(world, indexedGraph(world.getUID()), Instant.EPOCH);
    RailGraphSnapshotRepository snapshotRepo = mock(RailGraphSnapshotRepository.class);
    GraphStaleListener listener = mock(GraphStaleListener.class);
    RailNodeIncrementalSync sync = trackEditSync(world, service, snapshotRepo, listener);
    RailFootprintCell edited = new RailFootprintCell(5, 64, 0);

    assertEquals(TrackEditOutcome.BLOCKED, sync.markTrackEdited(world, Set.of(edited)));

    assertTrue(service.isServingRetainedStaleSnapshot(world.getUID()), "封锁受影响区间、旧图继续用");
    verify(pendingCells).replaceWorld(world.getUID(), Set.of(PendingRebuildCell.trackEdit(edited)));
    // 待重建的位置写进了库，重启后只封锁这一段：不再把整张图标为未同步。
    verify(snapshotRepo, never()).save(any());
    verify(listener)
        .onTrackEdited(
            eq(world),
            eq(1),
            eq(GraphStaleListener.Level.NONE),
            eq(GraphStaleListener.Level.RETAINED));

    sync.markTrackEdited(world, Set.of(edited));

    verify(pendingCells, times(1)).replaceWorld(any(), any());
  }

  @Test
  void trackEditOffTheGraphIsIgnored() {
    World world = trackEditWorld();
    RailGraphService service = new RailGraphService();
    service.putSnapshot(world, indexedGraph(world.getUID()), Instant.EPOCH);
    GraphStaleListener listener = mock(GraphStaleListener.class);
    RailNodeIncrementalSync sync =
        trackEditSync(world, service, mock(RailGraphSnapshotRepository.class), listener);

    assertEquals(
        TrackEditOutcome.IGNORED,
        sync.markTrackEdited(world, Set.of(new RailFootprintCell(500, 64, 0))));

    assertTrue(service.getStaleState(world).isEmpty());
    verify(listener, never()).onTrackEdited(any(), anyInt(), any(), any());
    verifyNoInteractions(pendingCells);
  }

  @Test
  void trackEditThatMayTouchAnUnindexedEdgeEvictsAndPersistsTheStaleMarker() {
    World world = trackEditWorld();
    RailGraphService service = servedService(world, NodeId.of("A"));
    RailGraphSnapshotRepository snapshotRepo = mock(RailGraphSnapshotRepository.class);
    GraphStaleListener listener = mock(GraphStaleListener.class);
    RailNodeIncrementalSync sync = trackEditSync(world, service, snapshotRepo, listener);

    assertEquals(
        TrackEditOutcome.EVICTED,
        sync.markTrackEdited(world, Set.of(new RailFootprintCell(1, 64, 2))));

    assertTrue(service.getSnapshot(world).isEmpty(), "判不了位置：旧图移出内存");
    verify(snapshotRepo)
        .save(
            argThat(
                record ->
                    RailNodeIncrementalSync.UNSYNCED_SIGNATURE.equals(record.nodeSignature())));
    verify(listener)
        .onTrackEdited(
            eq(world),
            eq(0),
            eq(GraphStaleListener.Level.NONE),
            eq(GraphStaleListener.Level.EVICTED));
  }

  @Test
  void trackEditOnAnEvictedWorldPersistsTheStaleMarker() {
    World world = trackEditWorld();
    RailGraphService service = servedService(world);
    service.markStale(world, staleState());
    RailGraphSnapshotRepository snapshotRepo = mock(RailGraphSnapshotRepository.class);
    GraphStaleListener listener = mock(GraphStaleListener.class);
    RailNodeIncrementalSync sync = trackEditSync(world, service, snapshotRepo, listener);

    assertEquals(
        TrackEditOutcome.IGNORED,
        sync.markTrackEdited(world, Set.of(new RailFootprintCell(1, 64, 2))));

    // 图已移出，判不了改动在不在图里：写下未同步，免得图因牌子恢复原样重新载入时漏掉这次改轨。
    verify(snapshotRepo)
        .save(
            argThat(
                record ->
                    RailNodeIncrementalSync.UNSYNCED_SIGNATURE.equals(record.nodeSignature())));
    verify(listener, never()).onTrackEdited(any(), anyInt(), any(), any());
  }

  @Test
  void trackEditWithoutAnyGraphIsIgnored() {
    World world = trackEditWorld();
    GraphStaleListener listener = mock(GraphStaleListener.class);
    RailGraphSnapshotRepository snapshotRepo = mock(RailGraphSnapshotRepository.class);
    RailNodeIncrementalSync sync =
        trackEditSync(world, new RailGraphService(), snapshotRepo, listener);

    assertEquals(
        TrackEditOutcome.IGNORED,
        sync.markTrackEdited(world, Set.of(new RailFootprintCell(1, 64, 0))));

    verify(listener, never()).onTrackEdited(any(), anyInt(), any(), any());
    verify(snapshotRepo, never()).save(any());
  }

  @Test
  void unknownTrackSourceChangeEvictsAndPersistsEvenAcrossRepeatedCommands() {
    World world = trackEditWorld();
    RailGraphService service = servedService(world);
    RailGraphSnapshotRepository snapshotRepo = mock(RailGraphSnapshotRepository.class);
    RailNodeIncrementalSync sync =
        trackEditSync(world, service, snapshotRepo, mock(GraphStaleListener.class));
    var source = service.captureTrackSource(world.getUID());

    sync.invalidateTrackSource(world);
    sync.invalidateTrackSource(world);

    assertTrue(service.getSnapshot(world).isEmpty());
    assertThrows(
        RailGraphService.TrackSourceChangedException.class,
        () -> service.validateTrackSource(world.getUID(), source));
    verify(snapshotRepo, times(1))
        .save(
            argThat(
                record ->
                    RailNodeIncrementalSync.UNSYNCED_SIGNATURE.equals(record.nodeSignature())));
  }

  /** 失效标记没有落库时拒绝命令；存储恢复后的重试必须补写，不能把内存失效当成持久化成功。 */
  @Test
  void trackCommandWaitsForDurableInvalidationBeforeItMayRun() {
    World world = trackEditWorld();
    RailGraphService service = servedService(world);
    RailGraphSnapshotRepository snapshotRepo = mock(RailGraphSnapshotRepository.class);
    RailNodeIncrementalSync sync =
        trackEditSync(world, service, snapshotRepo, mock(GraphStaleListener.class));
    when(snapshotRepo.save(any()))
        .thenThrow(new StorageException("写入失败"))
        .thenAnswer(invocation -> invocation.getArgument(0));
    var guard =
        new TccTrackCommandGuard(
            root -> root.equals("tcc"),
            sender -> true,
            () -> false,
            () -> sync.invalidateTrackSource(world),
            sender -> {},
            sender -> {});
    var player = mock(Player.class);
    var first = new PlayerCommandPreprocessEvent(player, "/tcc reload", Set.of());

    guard.onPlayerCommand(first);

    assertTrue(first.isCancelled(), "失效标记写入失败时，不能让命令修改轨道");
    assertTrue(service.getSnapshot(world).isEmpty(), "内存仍应保持失效，不能继续使用旧图");
    var retry = new PlayerCommandPreprocessEvent(player, "/tcc reload", Set.of());
    guard.onPlayerCommand(retry);
    assertFalse(retry.isCancelled(), "补写成功后允许重试");
    verify(snapshotRepo, times(2)).save(any());
  }

  /** 存储不可用时连续重试，不能把第一次记录的内存失效状态误认为已经落库。 */
  @Test
  void unavailableStorageNeverCountsAsDurableTrackInvalidation() {
    World world = trackEditWorld();
    RailGraphService service = servedService(world);
    StorageManager storage = mock(StorageManager.class);
    when(storage.isReady()).thenReturn(false);
    var sync = new RailNodeIncrementalSync(storage, service, null);

    assertFalse(sync.invalidateTrackSource(world));
    assertFalse(sync.invalidateTrackSource(world));
    assertTrue(service.getSnapshot(world).isEmpty());
  }

  @Test
  void rebuildThatMissedTheEditKeepsItBlockedWithoutRewritingTheCells() {
    World world = trackEditWorld();
    RailGraphService service = new RailGraphService();
    service.putSnapshot(world, indexedGraph(world.getUID()), Instant.EPOCH);
    RailGraphSnapshotRepository snapshotRepo = mock(RailGraphSnapshotRepository.class);
    RailNodeIncrementalSync sync =
        trackEditSync(world, service, snapshotRepo, mock(GraphStaleListener.class));
    sync.markTrackEdited(world, Set.of(new RailFootprintCell(5, 64, 0)));
    // 重建换上新图并重写了库里的快照签名，但没有重新走到改动处。
    service.putSnapshot(world, indexedGraph(world.getUID()), Instant.EPOCH.plusSeconds(1));
    assertTrue(service.getStaleState(world).isEmpty());

    assertEquals(
        new RailNodeIncrementalSync.PendingRebuildStatus(1, false),
        sync.settleAfterActivation(world, Optional.empty()));

    assertTrue(service.isServingRetainedStaleSnapshot(world.getUID()), "继续用新图，只封锁改动处");
    verify(pendingCells, times(1)).replaceWorld(any(), any());
    verify(snapshotRepo, never()).save(any());
  }

  @Test
  void rebuildThatWalkedTheEditUnblocksItAndClearsTheCells() {
    World world = trackEditWorld();
    RailGraphService service = new RailGraphService();
    service.putSnapshot(world, indexedGraph(world.getUID()), Instant.EPOCH);
    RailNodeIncrementalSync sync =
        trackEditSync(
            world,
            service,
            mock(RailGraphSnapshotRepository.class),
            mock(GraphStaleListener.class));
    sync.markTrackEdited(world, Set.of(new RailFootprintCell(5, 64, 0)));
    service.putSnapshot(world, indexedGraph(world.getUID()), Instant.EPOCH.plusSeconds(1));

    assertEquals(
        new RailNodeIncrementalSync.PendingRebuildStatus(0, false),
        sync.settleAfterActivation(world, Optional.of(indexedGraph(world.getUID()))));

    assertTrue(service.getStaleState(world).isEmpty());
    verify(pendingCells).replaceWorld(world.getUID(), Set.of());
  }

  @Test
  void settleWithoutPendingCellsChangesNothing() {
    World world = trackEditWorld();
    RailGraphService service = new RailGraphService();
    service.putSnapshot(world, indexedGraph(world.getUID()), Instant.EPOCH);
    RailGraphSnapshotRepository snapshotRepo = mock(RailGraphSnapshotRepository.class);
    RailNodeIncrementalSync sync =
        trackEditSync(world, service, snapshotRepo, mock(GraphStaleListener.class));

    assertEquals(
        new RailNodeIncrementalSync.PendingRebuildStatus(0, false),
        sync.settleAfterActivation(world, Optional.empty()));

    assertTrue(service.getStaleState(world).isEmpty());
    verifyNoInteractions(pendingCells);
    verify(snapshotRepo, never()).save(any());
  }

  @Test
  void settleEvictsWhenAPendingCellMayLieOnAnUnindexedEdge() {
    World world = trackEditWorld();
    RailGraphService service = new RailGraphService();
    service.putSnapshot(world, indexedGraph(world.getUID()), Instant.EPOCH);
    RailGraphSnapshotRepository snapshotRepo = mock(RailGraphSnapshotRepository.class);
    RailNodeIncrementalSync sync =
        trackEditSync(world, service, snapshotRepo, mock(GraphStaleListener.class));
    sync.markTrackEdited(world, Set.of(new RailFootprintCell(5, 64, 0)));
    // 新图里 A–B 的足迹不完整、没进方块索引：改动处还在不在它上面判不了。
    service.putSnapshot(world, unindexedGraph(), Instant.EPOCH.plusSeconds(1));

    assertEquals(
        new RailNodeIncrementalSync.PendingRebuildStatus(0, true),
        sync.settleAfterActivation(world, Optional.empty()));

    assertTrue(service.getSnapshot(world).isEmpty());
    verify(snapshotRepo)
        .save(
            argThat(
                record ->
                    RailNodeIncrementalSync.UNSYNCED_SIGNATURE.equals(record.nodeSignature())));
  }

  /** A(0,64,0)–B(9,64,0) 一条区间，足迹占 x=0..9，进了方块索引。 */
  private static RailGraph indexedGraph(UUID worldId) {
    EdgeId ab = EdgeId.undirected(NodeId.of("A"), NodeId.of("B"));
    Set<RailFootprintCell> cells = new java.util.TreeSet<>();
    for (int x = 0; x <= 9; x++) {
      cells.add(new RailFootprintCell(x, 64, 0));
    }
    Map<EdgeId, RailEdge> edges =
        Map.of(ab, new RailEdge(ab, ab.a(), ab.b(), 10, 0.0, true, Optional.empty()));
    return new SimpleRailGraph(
        abNodes(),
        edges,
        Set.of(),
        RailInterlockingState.from(
            worldId,
            edges.keySet(),
            Map.of(
                ab, new RailEdgeFootprint(RailEdgeFootprint.CURRENT_FORMAT_VERSION, true, cells))));
  }

  /** 同样的 A–B，但没有方块索引（足迹不完整）。 */
  private static RailGraph unindexedGraph() {
    EdgeId ab = EdgeId.undirected(NodeId.of("A"), NodeId.of("B"));
    return new SimpleRailGraph(
        abNodes(),
        Map.of(ab, new RailEdge(ab, ab.a(), ab.b(), 10, 0.0, true, Optional.empty())),
        Set.of());
  }

  private static Map<NodeId, org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode> abNodes() {
    Map<NodeId, org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode> nodes = new HashMap<>();
    nodes.put(NodeId.of("A"), node(NodeId.of("A"), new org.bukkit.util.Vector(0, 64, 0)));
    nodes.put(NodeId.of("B"), node(NodeId.of("B"), new org.bukkit.util.Vector(9, 64, 0)));
    return nodes;
  }

  private static World trackEditWorld() {
    World world = mock(World.class);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    when(world.getName()).thenReturn("world");
    return world;
  }

  private RailNodeIncrementalSync trackEditSync(
      World world,
      RailGraphService service,
      RailGraphSnapshotRepository snapshotRepo,
      GraphStaleListener listener) {
    // 先取出世界 ID：在另一个 mock 的打桩里调用 mock 会被 Mockito 当成未完成的打桩。
    UUID worldId = world.getUID();
    when(snapshotRepo.findByWorld(worldId))
        .thenReturn(Optional.of(new RailGraphSnapshotRecord(worldId, Instant.EPOCH, 1, 0, "sig")));
    StorageProvider provider = mock(StorageProvider.class);
    when(provider.railGraphSnapshots()).thenReturn(snapshotRepo);
    when(provider.railPendingRebuildCells()).thenReturn(pendingCells);
    when(provider.transactionManager()).thenReturn(directTransactionManager());
    StorageManager storageManager = mock(StorageManager.class);
    when(storageManager.isReady()).thenReturn(true);
    when(storageManager.provider()).thenReturn(Optional.of(provider));
    return new RailNodeIncrementalSync(storageManager, service, null, listener);
  }

  /**
   * 内存里供着一张图：给出的节点都在原点，各有一条连向辅助节点 H1 的区间；另有 H1(0,64,2)–H2(10,64,2)。所有区间都没有方块索引（足迹不完整），
   * 所以有交路在用的变化都定位不到、按整图失效处理。
   */
  private static RailGraphService servedService(World world, NodeId... nodes) {
    NodeId h1 = NodeId.of("TEST:H1");
    NodeId h2 = NodeId.of("TEST:H2");
    Map<NodeId, org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode> byId = new HashMap<>();
    byId.put(h1, node(h1, new org.bukkit.util.Vector(0, 64, 2)));
    byId.put(h2, node(h2, new org.bukkit.util.Vector(10, 64, 2)));
    Map<EdgeId, RailEdge> edges = new HashMap<>();
    edges.put(unindexedEdge(h1, h2, 10).id(), unindexedEdge(h1, h2, 10));
    for (NodeId id : nodes) {
      byId.put(id, node(id));
      RailEdge edge = unindexedEdge(id, h1, 64);
      edges.put(edge.id(), edge);
    }
    RailGraphService service = new RailGraphService();
    service.putSnapshot(world, new SimpleRailGraph(byId, edges, Set.of()), Instant.EPOCH);
    return service;
  }

  private static RailEdge unindexedEdge(NodeId a, NodeId b, int length) {
    EdgeId id = EdgeId.undirected(a, b);
    return new RailEdge(id, id.a(), id.b(), length, 0.0, true, Optional.empty());
  }

  private static org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode node(NodeId id) {
    return node(id, new org.bukkit.util.Vector(0, 0, 0));
  }

  private static org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode node(
      NodeId id, org.bukkit.util.Vector position) {
    return new org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode() {
      @Override
      public NodeId id() {
        return id;
      }

      @Override
      public NodeType type() {
        return NodeType.WAYPOINT;
      }

      @Override
      public org.bukkit.util.Vector worldPosition() {
        return position.clone();
      }

      @Override
      public Optional<String> trainCartsDestination() {
        return Optional.empty();
      }
    };
  }

  private StorageTransactionManager directTransactionManager() {
    return new DirectTransactionManager();
  }

  /** 模拟的服务在重载时当场执行"处理结束"回调（真实服务在没设执行器时也是同步执行）。 */
  private static void runReloadCallbackInline(RailGraphService railGraphService) {
    doAnswer(
            invocation -> {
              invocation.<Runnable>getArgument(3).run();
              return null;
            })
        .when(railGraphService)
        .reloadFromStorage(any(), any(), any(), any());
  }
}
