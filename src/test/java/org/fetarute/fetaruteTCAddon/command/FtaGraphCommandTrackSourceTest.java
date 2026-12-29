package org.fetarute.fetaruteTCAddon.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.PendingRebuildCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.ConnectedRailNodeDiscoverySession;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.NodeToNodeEdgeExplorer;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphBuildContinuation;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphBuildResult;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.build.RailGraphSignature;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.PendingRailGraphStore;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailEdgeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailNodeRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.sync.RailNodeIncrementalSync;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.storage.StorageManager;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.execution.ExecutionCoordinator;
import org.incendo.cloud.internal.CommandRegistrationHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 改轨发生在探索之后时，旧结果不能写 SQL、解除 pending，或伪装成占用阻止的可重试候选。 */
final class FtaGraphCommandTrackSourceTest {
  @TempDir Path directory;

  @Test
  void productionBuildRefusesInitialCaptureDuringAnEditEvenWithoutAGraph() {
    Fixture f = fixture(new RailGraphService());
    f.graphs().clearSnapshot(f.world());
    f.graphs().beginTrackSourceEdit(f.worldId(), new Object());

    manager(f).commandExecutor().executeCommand(f.sender(), "fta graph build").join();

    verify(f.locale()).component(eq("command.graph.build.failed"), anyMap());
    verify(f.plugin(), never()).getConfigManager();
    verify(f.provider(), never()).transactionManager();
  }

  @Test
  void productionRefreshRefusesInitialCaptureBeforeReadingNodes() {
    Fixture f = fixture(new RailGraphService());
    f.graphs().beginTrackSourceEdit(f.worldId(), new Object());

    manager(f).commandExecutor().executeCommand(f.sender(), "fta graph refresh").join();

    verify(f.locale()).component(eq("command.graph.build.failed"), anyMap());
    verify(f.nodes(), never()).listByWorld(any());
    verify(f.provider(), never()).transactionManager();
  }

  @Test
  void productionExtendRefusesInitialCaptureBeforeReadingNodes() {
    Fixture f = fixture(new RailGraphService());
    f.graphs().beginTrackSourceEdit(f.worldId(), new Object());

    manager(f).commandExecutor().executeCommand(f.sender(), "fta graph extend").join();

    verify(f.locale()).component(eq("command.graph.build.failed"), anyMap());
    verify(f.nodes(), never()).listByWorld(any());
    verify(f.provider(), never()).transactionManager();
  }

  @Test
  void productionContinueRejectsOriginalStampAfterAnEditAndReleasesTickets() throws Exception {
    Fixture f = fixture(new RailGraphService());
    var source = f.graphs().captureTrackSource(f.worldId());
    var session = mock(ConnectedRailNodeDiscoverySession.class);
    cacheContinuation(
        f,
        new RailGraphBuildContinuation(Instant.EPOCH, session, f.result().nodes())
            .withSourceStamp(source));
    f.graphs().recordTrackSourceChange(f.worldId());

    manager(f).commandExecutor().executeCommand(f.sender(), "fta graph continue").join();

    verify(session).releaseChunkTickets();
    verify(f.locale()).component(eq("command.graph.build.failed"), anyMap());
    verify(f.plugin(), never()).getConfigManager();
    verify(f.provider(), never()).transactionManager();
  }

  @Test
  void productionContinueRejectsMissingCredentialsRatherThanCapturingANewStamp() throws Exception {
    Fixture f = fixture(new RailGraphService());
    var session = mock(ConnectedRailNodeDiscoverySession.class);
    cacheContinuation(
        f, new RailGraphBuildContinuation(Instant.EPOCH, session, f.result().nodes()));

    manager(f).commandExecutor().executeCommand(f.sender(), "fta graph continue").join();

    verify(session).releaseChunkTickets();
    verify(f.locale()).component(eq("command.graph.build.failed"), anyMap());
    verify(f.provider(), never()).transactionManager();
  }

  @Test
  void unchangedContinuationReturnsTheOriginalCredential() {
    Fixture f = fixture(new RailGraphService());
    var source = f.graphs().captureTrackSource(f.worldId());
    var continuation =
        new RailGraphBuildContinuation(
                Instant.EPOCH, mock(ConnectedRailNodeDiscoverySession.class), f.result().nodes())
            .withSourceStamp(source);

    assertSame(source, f.command().validateContinuation(f.world(), continuation));
  }

  @Test
  void editingAnAlreadyExploredCellRejectsBuildBeforeAnyPublication() throws Exception {
    Fixture f = fixture(new RailGraphService());
    var source = f.graphs().captureTrackSource(f.worldId());
    var old = f.graphs().getSnapshot(f.world()).orElseThrow();
    f.graphs().markPendingRebuild(f.worldId(), Set.of(PendingRebuildCell.trackEdit(f.cell())));
    var pending = f.graphs().pendingRebuildCells(f.worldId());
    f.graphs().recordTrackSourceChange(f.worldId());
    f.graphs().setSnapshotActivationGuard(scope -> java.util.Optional.of("t1"));

    FtaGraphCommandApplyBuildSuccessTest.finishBuild(
        f.command(), f.sender(), f.world(), f.result(), f.locale(), source);
    verify(f.locale())
        .component(
            org.mockito.ArgumentMatchers.eq("command.graph.build.failed"),
            org.mockito.ArgumentMatchers.anyMap());

    assertSame(old.graph(), f.graphs().getSnapshot(f.world()).orElseThrow().graph());
    assertEquals(pending, f.graphs().pendingRebuildCells(f.worldId()));
    verify(f.provider(), never()).transactionManager();
    verify(f.sync(), never()).retainPendingBlocks(any());
    assertTrue(f.store().load(f.worldId()).isEmpty());
  }

  @Test
  void firstBuildAlsoRejectsEditsWithoutAnExistingGraph() throws Exception {
    Fixture f = fixture(new RailGraphService());
    f.graphs().clearSnapshot(f.world());
    var source = f.graphs().captureTrackSource(f.worldId());
    f.graphs().recordTrackSourceChange(f.worldId());

    FtaGraphCommandApplyBuildSuccessTest.finishBuild(
        f.command(), f.sender(), f.world(), f.result(), f.locale(), source);
    verify(f.locale())
        .component(
            org.mockito.ArgumentMatchers.eq("command.graph.build.failed"),
            org.mockito.ArgumentMatchers.anyMap());

    verify(f.provider(), never()).transactionManager();
    assertTrue(f.graphs().getSnapshot(f.world()).isEmpty());
  }

  @Test
  void refreshRejectsChangedTracksEvenWhenStoredNodePositionsAreUnchanged() throws Exception {
    Fixture f = fixture(new RailGraphService());
    var source = f.graphs().captureTrackSource(f.worldId());
    f.graphs().recordTrackSourceChange(f.worldId());

    f.command()
        .startRefreshSwitch(
            f.sender(),
            f.world(),
            f.result().nodes(),
            List.of(),
            mock(NodeToNodeEdgeExplorer.class),
            0,
            System.nanoTime(),
            f.locale(),
            FtaGraphCommandApplyBuildSuccessTest.registerTask(f.command(), f.world()),
            source);

    verify(f.nodes(), never()).replaceWorld(any(), any());
    verify(f.provider(), never()).transactionManager();
    verify(f.sync(), never()).retainPendingBlocks(any());
  }

  @Test
  void candidateRetainsTheBuildEpochRatherThanTheEpochAtRetry() throws Exception {
    Fixture f = fixture(new RailGraphService());
    var source = f.graphs().captureTrackSource(f.worldId());
    f.store()
        .save(
            f.worldId(),
            new PendingRailGraphStore.Candidate(
                f.result(),
                Optional.of(Instant.EPOCH),
                RailGraphSignature.signatureForNodes(f.result().nodes()),
                Optional.of(source)));
    f.graphs().recordTrackSourceChange(f.worldId());

    var scheduled = FtaGraphCommandApplyBuildSuccessTest.scheduled(f.plugin());
    f.command().activatePendingGraph(f.sender(), f.world(), f.locale());
    scheduled.runAll();

    verify(f.locale()).component("command.graph.pending.outdated");
    verify(f.provider(), never()).transactionManager();
    verify(f.sync(), never()).retainPendingBlocks(any());
  }

  @Test
  void candidateFromAnotherSessionIsRejectedEvenWhenBothEpochsAreZero() throws Exception {
    Fixture f = fixture(new RailGraphService());
    var previousSource = new RailGraphService().captureTrackSource(f.worldId());
    f.store()
        .save(
            f.worldId(),
            new PendingRailGraphStore.Candidate(
                f.result(),
                Optional.of(Instant.EPOCH),
                RailGraphSignature.signatureForNodes(f.result().nodes()),
                Optional.of(previousSource)));

    var scheduled = FtaGraphCommandApplyBuildSuccessTest.scheduled(f.plugin());
    f.command().activatePendingGraph(f.sender(), f.world(), f.locale());
    scheduled.runAll();

    verify(f.locale()).component("command.graph.pending.outdated");
    verify(f.provider(), never()).transactionManager();
  }

  @Test
  void candidateWithoutSourceCredentialsRequiresRebuilding() throws Exception {
    Fixture f = fixture(new RailGraphService());
    f.store()
        .save(
            f.worldId(),
            new PendingRailGraphStore.Candidate(
                f.result(),
                Optional.of(Instant.EPOCH),
                RailGraphSignature.signatureForNodes(f.result().nodes())));

    var scheduled = FtaGraphCommandApplyBuildSuccessTest.scheduled(f.plugin());
    f.command().activatePendingGraph(f.sender(), f.world(), f.locale());
    scheduled.runAll();

    verify(f.locale()).component("command.graph.pending.outdated");
    verify(f.provider(), never()).transactionManager();
  }

  private Fixture fixture(RailGraphService graphs) {
    UUID worldId = UUID.randomUUID();
    World world = mock(World.class);
    when(world.getUID()).thenReturn(worldId);
    when(world.getName()).thenReturn("world");
    NodeId a = NodeId.of("A"), b = NodeId.of("B");
    var nodes =
        List.of(
            new RailNodeRecord(
                worldId, a, NodeType.WAYPOINT, 0, 64, 0, Optional.empty(), Optional.empty()),
            new RailNodeRecord(
                worldId, b, NodeType.WAYPOINT, 10, 64, 0, Optional.empty(), Optional.empty()));
    var cell = new RailFootprintCell(5, 64, 0);
    var graph =
        RailGraphService.buildGraphFromRecords(
            nodes,
            List.of(
                new RailEdgeRecord(worldId, EdgeId.undirected(a, b), 10, 8.0, true, Set.of(cell))));
    var result =
        new RailGraphBuildResult(
            graph,
            Instant.EPOCH.plusSeconds(60),
            RailGraphSignature.signatureForNodes(nodes),
            nodes,
            List.of(),
            List.of());
    graphs.putSnapshot(world, graph, Instant.EPOCH);
    var provider = mock(StorageProvider.class);
    var nodeRepo = mock(RailNodeRepository.class);
    when(provider.railNodes()).thenReturn(nodeRepo);
    when(nodeRepo.listByWorld(worldId)).thenReturn(nodes);
    var storage = mock(StorageManager.class);
    when(storage.isReady()).thenReturn(true);
    when(storage.provider()).thenReturn(Optional.of(provider));
    var sync = mock(RailNodeIncrementalSync.class);
    var plugin = mock(FetaruteTCAddon.class);
    when(plugin.getDataFolder()).thenReturn(directory.toFile());
    when(plugin.getStorageManager()).thenReturn(storage);
    when(plugin.getRailGraphService()).thenReturn(graphs);
    when(plugin.getRailNodeSync()).thenReturn(Optional.of(sync));
    when(plugin.getLogger()).thenReturn(Logger.getLogger("test"));
    var locale = mock(LocaleManager.class);
    when(plugin.getLocaleManager()).thenReturn(locale);
    var server = mock(Server.class);
    when(plugin.getServer()).thenReturn(server);
    when(server.getWorlds()).thenReturn(List.of(world));
    return new Fixture(
        worldId,
        world,
        graphs,
        result,
        cell,
        provider,
        nodeRepo,
        sync,
        plugin,
        new FtaGraphCommand(plugin),
        mock(CommandSender.class),
        locale,
        new PendingRailGraphStore(directory.resolve("pending-graphs")));
  }

  private static CommandManager<CommandSender> manager(Fixture f) {
    CommandManager<CommandSender> manager = new TestCommandManager();
    f.command().register(manager);
    return manager;
  }

  /** 仅为生产 continue 入口装入一个暂停会话，断言仍经过正式命令处理链。 */
  private static void cacheContinuation(Fixture f, RailGraphBuildContinuation continuation)
      throws Exception {
    Method keyMethod =
        FtaGraphCommand.class.getDeclaredMethod("cacheKey", UUID.class, CommandSender.class);
    assertTrue(keyMethod.trySetAccessible());
    Object key = keyMethod.invoke(f.command(), f.worldId(), f.sender());
    Field field = FtaGraphCommand.class.getDeclaredField("continuations");
    assertTrue(field.trySetAccessible());
    @SuppressWarnings("unchecked")
    Map<Object, RailGraphBuildContinuation> cached =
        (Map<Object, RailGraphBuildContinuation>) field.get(f.command());
    cached.put(key, continuation);
  }

  private static final class TestCommandManager extends CommandManager<CommandSender> {
    private TestCommandManager() {
      super(
          ExecutionCoordinator.simpleCoordinator(),
          CommandRegistrationHandler.nullCommandRegistrationHandler());
    }

    @Override
    public boolean hasPermission(CommandSender sender, String permission) {
      return true;
    }
  }

  private record Fixture(
      UUID worldId,
      World world,
      RailGraphService graphs,
      RailGraphBuildResult result,
      RailFootprintCell cell,
      StorageProvider provider,
      RailNodeRepository nodes,
      RailNodeIncrementalSync sync,
      FetaruteTCAddon plugin,
      FtaGraphCommand command,
      CommandSender sender,
      LocaleManager locale,
      PendingRailGraphStore store) {}
}
