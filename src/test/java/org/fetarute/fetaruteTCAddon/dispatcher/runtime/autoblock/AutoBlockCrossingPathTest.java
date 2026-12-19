package org.fetarute.fetaruteTCAddon.dispatcher.runtime.autoblock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.common.collections.ImplicitlySharedSet;
import com.bergerkiller.bukkit.common.wrappers.LongHashSet;
import com.bergerkiller.bukkit.tc.controller.MinecartGroup;
import com.bergerkiller.bukkit.tc.controller.MinecartGroupStore;
import com.bergerkiller.bukkit.tc.controller.MinecartMember;
import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.controller.components.RailState;
import com.bergerkiller.bukkit.tc.signactions.SignActionType;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailEdge;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.TrainCartsRailBlockAccess;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.fetarute.fetaruteTCAddon.drive.session.ManagedTrains;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

/** 用真实 RailPath 和 detector tick 验证曲线越点；世界与 TrainCarts 事件出口使用替身。 */
class AutoBlockCrossingPathTest {

  @Test
  void unverifiedGeometryCannotEmitAnAutomaticPointEvent() {
    RailPath path = RailPath.create(new Vector(-4, 0.5, 0.5), new Vector(4, 0.5, 0.5));
    try (Scene scene = new Scene(path)) {
      var id = EdgeId.undirected(NodeId.of("A"), NodeId.of("auto:test"));
      var edge = new RailEdge(id, id.a(), id.b(), 100, 0, true, Optional.empty());
      when(scene.graph.edgesFrom(NodeId.of("auto:test"))).thenReturn(Set.of(edge));
      when(scene.service.trackGeometryBlockedEdges(scene.world.getUID())).thenReturn(Set.of(id));
      scene.tick(0.1, 0.5);
      scene.tick(1.6, 0.5);
      assertEquals(0, scene.signs.constructed().size());
      assertEquals(0, scene.detector.diagnostics().crossings());
      assertEquals(List.of(), scene.warnings);
    }
  }

  @Test
  void activatingNewGraphDoesNotCompareWithThePreviousGraphSample() {
    RailPath path = RailPath.create(new Vector(-4.0, 0.5, 0.5), new Vector(4.0, 0.5, 0.5));

    try (Scene scene = new Scene(path)) {
      scene.tick(0.1, 0.5);
      RailGraph replacement = mock(RailGraph.class);
      var nodes = scene.graph.nodes();
      when(replacement.nodes()).thenReturn(nodes);
      when(scene.service.getSnapshot(scene.world))
          .thenReturn(
              Optional.of(new RailGraphService.RailGraphSnapshot(replacement, Instant.EPOCH)));

      scene.tick(1.6, 0.5);

      assertEquals(List.of(), scene.warnings);
      assertEquals(0, scene.signs.constructed().size(), "新图首个样本不能与旧图位置拼接成越点证据");
    }
  }

  @Test
  void hairpinApproachDoesNotFireBeforeReachingTheAnchorAlongThePath() {
    RailPath path =
        RailPath.create(
            new Vector(0.1, 0.5, 1.4),
            new Vector(4.0, 0.5, 1.4),
            new Vector(4.0, 0.5, 0.5),
            new Vector(0.5, 0.5, 0.5),
            new Vector(-3.0, 0.5, 0.5));

    try (Scene scene = new Scene(path)) {
      scene.tick(0.1, 1.4);
      scene.tick(1.6, 1.4);

      assertEquals(List.of(), scene.warnings);
      assertEquals(0, scene.signs.constructed().size(), "车头仍在回头前的来路，不能提前推进闭塞点");
    }
  }

  @Test
  void hairpinFiresOnceAfterTheActualAnchorAndSupportsReverseTravel() {
    RailPath path =
        RailPath.create(
            new Vector(0.1, 0.5, 1.4), new Vector(4.0, 0.5, 1.4),
            new Vector(4.0, 0.5, 0.5), new Vector(-3.0, 0.5, 0.5));
    try (Scene scene = new Scene(path)) {
      scene.tick(0.1, 1.4);
      scene.tick(1.6, 1.4);
      scene.tick(4.0, 1.4);
      scene.tick(4.0, 0.5);
      scene.tick(0.2, 0.5);
      assertEquals(0, scene.signs.constructed().size());

      scene.tick(-0.2, 0.5);
      scene.tick(-0.8, 0.5);
      assertEquals(1, scene.signs.constructed().size());
      AutoBlockSign sign = scene.signs.constructed().get(0);
      verify(sign).executeEventForMember(SignActionType.MEMBER_ENTER, scene.head);
      verify(sign).executeEventForGroup(SignActionType.GROUP_ENTER, scene.group);

      scene.tick(0.2, 0.5);
      scene.tick(1.2, 0.5);
      assertEquals(2, scene.signs.constructed().size(), "倒车通过另一个保守边界也要正常触发");
      assertEquals(List.of(), scene.warnings);
    }
  }

  @Test
  void changingOnlyTheGraphBuildTimeAlsoStartsANewSampleGeneration() {
    RailPath path = RailPath.create(new Vector(-4, 0.5, 0.5), new Vector(4, 0.5, 0.5));
    try (Scene scene = new Scene(path)) {
      scene.tick(0.1, 0.5);
      when(scene.service.getSnapshot(scene.world))
          .thenReturn(
              Optional.of(
                  new RailGraphService.RailGraphSnapshot(
                      scene.graph, Instant.EPOCH.plusSeconds(1))));
      scene.tick(1.6, 0.5);
      assertEquals(0, scene.signs.constructed().size());
      assertEquals(List.of(), scene.warnings);
    }
  }

  @Test
  void withdrawingAndReactivatingTheSameGraphCannotReuseTheOldSample() {
    RailPath path = RailPath.create(new Vector(-4, 0.5, 0.5), new Vector(4, 0.5, 0.5));
    try (Scene scene = new Scene(path)) {
      scene.tick(0.1, 0.5);
      when(scene.service.getSnapshot(scene.world)).thenReturn(Optional.empty());
      scene.tick(0.5, 0.5);
      when(scene.service.getSnapshot(scene.world))
          .thenReturn(
              Optional.of(new RailGraphService.RailGraphSnapshot(scene.graph, Instant.EPOCH)));
      scene.tick(1.6, 0.5);
      assertEquals(0, scene.signs.constructed().size());
      assertEquals(List.of(), scene.warnings);
    }
  }

  /** 同一个真实 RailPath 上受管车头的逐 tick 样例。 */
  private static final class Scene implements AutoCloseable {
    // MinecartGroup 静态缓冲区依赖服务端内部集合；本测试不启动 Minecraft，先替换该集合的构造。
    final MockedConstruction<LongHashSet> chunkBuffers = mockConstruction(LongHashSet.class);
    final World world = mock(World.class);
    final RailGraph graph = mock(RailGraph.class);
    final RailGraphService service = mock(RailGraphService.class);
    final MinecartGroup group = mock(MinecartGroup.class);
    final MinecartMember<?> head = mock(MinecartMember.class, RETURNS_DEEP_STUBS);
    final RailState state = mock(RailState.class, RETURNS_DEEP_STUBS);
    final List<String> warnings = new ArrayList<>();
    final MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
    final MockedStatic<MinecartGroupStore> groups = mockStatic(MinecartGroupStore.class);
    final MockedStatic<ManagedTrains> managed = mockStatic(ManagedTrains.class);
    final MockedStatic<RailPiece> pieces = mockStatic(RailPiece.class);
    MockedConstruction<TrainCartsRailBlockAccess> access;
    final MockedConstruction<AutoBlockSign> signs = mockConstruction(AutoBlockSign.class);
    final AutoBlockCrossingDetector detector;

    Scene(RailPath path) {
      try {
        Block block = mock(Block.class);
        when(block.getY()).thenReturn(64);
        when(world.getUID()).thenReturn(new UUID(0, 1));
        when(world.getBlockAt(0, 64, 0)).thenReturn(block);
        RailNode node = mock(RailNode.class);
        when(node.id()).thenReturn(NodeId.of("auto:test"));
        when(node.type()).thenReturn(NodeType.AUTO_BLOCK);
        when(node.worldPosition()).thenReturn(new Vector(0, 64, 0));
        when(graph.nodes()).thenReturn(List.of(node));
        when(service.getSnapshot(world))
            .thenReturn(Optional.of(new RailGraphService.RailGraphSnapshot(graph, Instant.EPOCH)));
        when(group.getWorld()).thenReturn(world);
        when(group.head()).thenAnswer(invocation -> head);
        when(head.getRailTracker().getState()).thenReturn(state);
        when(state.railBlock()).thenReturn(block);
        when(state.loadRailLogic().getPath()).thenReturn(path);
        bukkit.when(Bukkit::getWorlds).thenReturn(List.of(world));
        groups
            .when(MinecartGroupStore::getGroups)
            .thenReturn(new ImplicitlySharedSet<>(new HashSet<>(Set.of(group))));
        managed.when(() -> ManagedTrains.isFtaManaged(group.getProperties())).thenReturn(true);
        RailPiece piece = mock(RailPiece.class);
        pieces.when(() -> RailPiece.create(block)).thenReturn(piece);
        access =
            mockConstruction(
                TrainCartsRailBlockAccess.class,
                (lookup, context) ->
                    when(lookup.uniqueRailAtPosition(new RailBlockPos(0, 64, 0)))
                        .thenReturn(Optional.of(new RailBlockPos(0, 64, 0))));
        detector = new AutoBlockCrossingDetector(service, warnings::add);
      } catch (RuntimeException | Error failure) {
        close();
        throw failure;
      }
    }

    void tick(double x, double z) {
      when(state.positionLocation()).thenReturn(new Location(world, x, 64.5, z));
      detector.run();
    }

    @Override
    public void close() {
      if (access != null) {
        access.close();
      }
      signs.close();
      pieces.close();
      managed.close();
      groups.close();
      bukkit.close();
      chunkBuffers.close();
    }
  }
}
