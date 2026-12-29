package org.fetarute.fetaruteTCAddon.dispatcher.graph.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.common.utils.ChunkUtil;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockAccess;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;
import org.junit.jupiter.api.Test;

final class ConnectedRailNodeDiscoverySessionTest {

  @Test
  void boundedDiscoveryStopsAtBothSignsAndRefusesAnInteriorJunctionOrAmbiguousRail() {
    var a = new RailBlockPos(0, 70, 0);
    var b = a.offset(2, 0, 0);
    var mid = a.offset(1, 0, 0);
    var side = mid.offset(0, 0, 1);
    var access = new FakeRailBlockAccess(Set.of(a, mid, b, side), Map.of(mid, Set.of(a, b, side)));
    var session =
        new ConnectedRailNodeDiscoverySession(
            world(), Set.of(), access, message -> {}, ChunkLoadOptions.disabled(), null);
    session.limitToSection(Set.of("31:S:WJR:1", "31:S:HML:1"));
    session.recordSectionAnchor(a, "31:S:WJR:1");
    session.recordSectionAnchor(b, "31:S:HML:1");
    assertTrue(session.stopAt(a));
    assertTrue(session.stopAt(b));
    assertFalse(session.stopAt(side));
    assertThrows(IllegalStateException.class, () -> session.stopAt(mid));
    assertThrows(IllegalStateException.class, () -> session.recordSectionAnchor(b, "ZZ:S:OTHER:1"));
  }

  @Test
  void doesNotCreateAutoSwitcherWhenNeighborCountAtLeast3() {
    World world = mock(World.class);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    when(world.getName()).thenReturn("world");

    RailBlockPos center = new RailBlockPos(0, 64, 0);
    RailBlockPos a = new RailBlockPos(1, 64, 0);
    RailBlockPos b = new RailBlockPos(-1, 64, 0);
    RailBlockPos c = new RailBlockPos(0, 64, 1);

    RailBlockAccess access =
        new FakeRailBlockAccess(
            Set.of(center, a, b, c),
            Map.of(
                center, Set.of(a, b, c), a, Set.of(center), b, Set.of(center), c, Set.of(center)));

    ConnectedRailNodeDiscoverySession session =
        new ConnectedRailNodeDiscoverySession(
            world, Set.of(center), access, message -> {}, ChunkLoadOptions.disabled(), null);

    Map<String, RailNodeRecord> nodes = new HashMap<>();
    session.step(System.nanoTime() + 1_000_000_000L, nodes);

    assertTrue(nodes.isEmpty());
  }

  @Test
  void doesNotCreateAutoSwitcherWhenNeighborCountLessThan3() {
    World world = mock(World.class);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    when(world.getName()).thenReturn("world");

    RailBlockPos center = new RailBlockPos(0, 64, 0);
    RailBlockPos a = new RailBlockPos(1, 64, 0);
    RailBlockPos b = new RailBlockPos(-1, 64, 0);

    RailBlockAccess access =
        new FakeRailBlockAccess(
            Set.of(center, a, b),
            Map.of(center, Set.of(a, b), a, Set.of(center), b, Set.of(center)));

    ConnectedRailNodeDiscoverySession session =
        new ConnectedRailNodeDiscoverySession(
            world, Set.of(center), access, message -> {}, ChunkLoadOptions.disabled(), null);

    Map<String, RailNodeRecord> nodes = new HashMap<>();
    session.step(System.nanoTime() + 1_000_000_000L, nodes);

    assertTrue(nodes.isEmpty());
  }

  private static final long FAR_DEADLINE = 1_000_000_000L;

  private static World world() {
    World world = mock(World.class);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    when(world.getName()).thenReturn("world");
    when(world.addPluginChunkTicket(anyInt(), anyInt(), any(Plugin.class))).thenReturn(true);
    return world;
  }

  private static void step(ConnectedRailNodeDiscoverySession session) {
    session.step(System.nanoTime() + FAR_DEADLINE, new HashMap<>());
  }

  /** 途经区块：已加载的直接挂票，没加载的异步加载后挂票；都不扫牌子，建图结束一并释放。 */
  @Test
  void passThroughChunksAreTicketedWithoutScanning() {
    World world = world();
    Plugin plugin = mock(Plugin.class);
    when(world.isChunkLoaded(2, 0)).thenReturn(true);
    RailBlockPos rail = new RailBlockPos(0, 64, 0);
    PathAccess access =
        new PathAccess(
            rail,
            Set.of(),
            ordered(
                new RailBlockPos(5, 64, 0),
                new RailBlockPos(40, 64, 0),
                new RailBlockPos(56, 64, 0)));
    ConnectedRailNodeDiscoverySession session =
        new ConnectedRailNodeDiscoverySession(
            world, Set.of(rail), access, message -> {}, new ChunkLoadOptions(true, 8, 2), plugin);
    session.loadPassThroughChunks(true);

    try (var chunks = mockStatic(ChunkUtil.class)) {
      CompletableFuture<Chunk> load = new CompletableFuture<>();
      chunks.when(() -> ChunkUtil.getChunkAsync(world, 3, 0)).thenReturn(load);

      step(session);
      verify(world).addPluginChunkTicket(2, 0, plugin);
      step(session);
      assertFalse(session.isDone(), "途经区块还在加载，不能进入区间探索");
      load.complete(mock(Chunk.class));
      step(session);

      chunks.verify(() -> ChunkUtil.getChunkAsync(world, 2, 0), never());
    }
    verify(world).addPluginChunkTicket(3, 0, plugin);
    verify(world, never()).getChunkAt(anyInt(), anyInt());
    assertTrue(session.isDone());
    assertFalse(session.isPaused());
    assertEquals(0, session.failedChunks());
    assertEquals(0, session.scannedChunks());
    assertEquals(2, session.ticketedChunks());

    session.releaseChunkTickets();
    verify(world).removePluginChunkTicket(2, 0, plugin);
    verify(world).removePluginChunkTicket(3, 0, plugin);
  }

  /** 配额用完时途经区块不加载、不让建图暂停。会话还在时（实际流程里只有沿轨道扩张也因配额暂停才会续跑）给了新配额再加载。 */
  @Test
  void passThroughChunksBeyondBudgetWaitForContinueWithoutPausing() {
    World world = world();
    RailBlockPos rail = new RailBlockPos(0, 64, 0);
    PathAccess access =
        new PathAccess(
            rail, Set.of(), ordered(new RailBlockPos(80, 64, 0), new RailBlockPos(96, 64, 0)));
    ConnectedRailNodeDiscoverySession session =
        new ConnectedRailNodeDiscoverySession(
            world,
            Set.of(rail),
            access,
            message -> {},
            new ChunkLoadOptions(true, 1, 1),
            mock(Plugin.class));
    session.loadPassThroughChunks(true);

    try (var chunks = mockStatic(ChunkUtil.class)) {
      CompletableFuture<Chunk> first = new CompletableFuture<>();
      chunks.when(() -> ChunkUtil.getChunkAsync(world, 5, 0)).thenReturn(first);
      chunks.when(() -> ChunkUtil.getChunkAsync(world, 6, 0)).thenReturn(new CompletableFuture<>());

      step(session);
      assertFalse(session.isPaused());
      assertEquals(0, session.pendingChunksToLoad());
      step(session);
      first.complete(mock(Chunk.class));
      step(session);

      assertTrue(session.isDone(), "配额外的途经区块不挡住建图完成");
      assertFalse(session.isPaused());
      assertEquals(1, session.ticketedChunks());
      chunks.verify(() -> ChunkUtil.getChunkAsync(world, 6, 0), never());

      session.beginChunkLoading(new ChunkLoadOptions(true, 4, 1));
      step(session);
      step(session);
      chunks.verify(() -> ChunkUtil.getChunkAsync(world, 6, 0));
    }
  }

  /** 途经区块加载失败不算沿轨道的失败，建图完整度不变。 */
  @Test
  void failedPassThroughLoadIsNotAFailedChunk() {
    World world = world();
    RailBlockPos rail = new RailBlockPos(0, 64, 0);
    PathAccess access = new PathAccess(rail, Set.of(), ordered(new RailBlockPos(40, 64, 0)));
    ConnectedRailNodeDiscoverySession session =
        new ConnectedRailNodeDiscoverySession(
            world,
            Set.of(rail),
            access,
            message -> {},
            new ChunkLoadOptions(true, 8, 2),
            mock(Plugin.class));
    session.loadPassThroughChunks(true);

    try (var chunks = mockStatic(ChunkUtil.class)) {
      CompletableFuture<Chunk> load = new CompletableFuture<>();
      chunks.when(() -> ChunkUtil.getChunkAsync(world, 2, 0)).thenReturn(load);
      step(session);
      step(session);
      load.completeExceptionally(new IllegalStateException("io"));
      step(session);
    }

    assertTrue(session.isDone());
    assertEquals(0, session.failedChunks());
    assertEquals(0, session.ticketedChunks());
  }

  /** 沿轨道要加载的区块还没处理完时，途经区块不排：不和沿轨道扩张抢配额与并发。 */
  @Test
  void passThroughChunksWaitForRailChunkLoads() {
    World world = world();
    RailBlockPos rail = new RailBlockPos(0, 64, 0);
    PathAccess access =
        new PathAccess(
            rail, Set.of(new RailBlockPos(20, 64, 0)), ordered(new RailBlockPos(40, 64, 0)));
    ConnectedRailNodeDiscoverySession session =
        new ConnectedRailNodeDiscoverySession(
            world,
            Set.of(rail),
            access,
            message -> {},
            new ChunkLoadOptions(true, 8, 4),
            mock(Plugin.class));
    session.loadPassThroughChunks(true);

    try (var chunks = mockStatic(ChunkUtil.class)) {
      CompletableFuture<Chunk> railLoad = new CompletableFuture<>();
      chunks.when(() -> ChunkUtil.getChunkAsync(world, 1, 0)).thenReturn(railLoad);
      chunks.when(() -> ChunkUtil.getChunkAsync(world, 2, 0)).thenReturn(new CompletableFuture<>());

      step(session);
      step(session);
      chunks.verify(() -> ChunkUtil.getChunkAsync(world, 1, 0));
      chunks.verify(() -> ChunkUtil.getChunkAsync(world, 2, 0), never());

      railLoad.completeExceptionally(new IllegalStateException("io"));
      step(session);
      step(session);
      chunks.verify(() -> ChunkUtil.getChunkAsync(world, 2, 0));
    }
    assertEquals(1, session.failedChunks(), "沿轨道的区块失败照旧计入");
  }

  /** 没开（自动闭塞点关闭）时途经区块既不加载也不挂票。 */
  @Test
  void passThroughChunksAreIgnoredUnlessEnabled() {
    World world = world();
    when(world.isChunkLoaded(2, 0)).thenReturn(true);
    RailBlockPos rail = new RailBlockPos(0, 64, 0);
    PathAccess access = new PathAccess(rail, Set.of(), ordered(new RailBlockPos(40, 64, 0)));
    ConnectedRailNodeDiscoverySession session =
        new ConnectedRailNodeDiscoverySession(
            world,
            Set.of(rail),
            access,
            message -> {},
            new ChunkLoadOptions(true, 8, 2),
            mock(Plugin.class));

    step(session);

    assertTrue(session.isDone());
    assertEquals(0, session.ticketedChunks());
    verify(world, never()).addPluginChunkTicket(anyInt(), anyInt(), any(Plugin.class));
  }

  private static Set<RailBlockPos> ordered(RailBlockPos... blocks) {
    return new LinkedHashSet<>(List.of(blocks));
  }

  /** 只有一段轨道的访问器：给定沿轨道候选与路径途经的方块。 */
  private static final class PathAccess implements RailBlockAccess {
    private final RailBlockPos rail;
    private final Set<RailBlockPos> candidates;
    private final Set<RailBlockPos> path;

    private PathAccess(RailBlockPos rail, Set<RailBlockPos> candidates, Set<RailBlockPos> path) {
      this.rail = rail;
      this.candidates = candidates;
      this.path = path;
    }

    @Override
    public boolean isRail(RailBlockPos pos) {
      return rail.equals(pos);
    }

    @Override
    public Set<RailBlockPos> neighbors(RailBlockPos pos) {
      return Set.of();
    }

    @Override
    public Set<RailBlockPos> neighborCandidates(RailBlockPos pos) {
      return rail.equals(pos) ? candidates : Set.of();
    }

    @Override
    public Set<RailBlockPos> pathBlocksInOtherChunks(RailBlockPos pos) {
      return rail.equals(pos) ? path : Set.of();
    }
  }

  private static final class FakeRailBlockAccess implements RailBlockAccess {
    private final Set<RailBlockPos> rails;
    private final Map<RailBlockPos, Set<RailBlockPos>> neighborsByPos;

    private FakeRailBlockAccess(
        Set<RailBlockPos> rails, Map<RailBlockPos, Set<RailBlockPos>> neighborsByPos) {
      this.rails = Set.copyOf(rails);
      this.neighborsByPos = Map.copyOf(neighborsByPos);
    }

    @Override
    public boolean isRail(RailBlockPos pos) {
      return rails.contains(pos);
    }

    @Override
    public Set<RailBlockPos> neighbors(RailBlockPos pos) {
      return neighborsByPos.getOrDefault(pos, Set.of());
    }
  }

  /** 处在区块角上的轨道要能核对四个区块内的牌柱。配额不足不能把读不到的牌子当作已拆。 */
  @Test
  void localSignReadWaitsForNeighbouringChunksWithoutScanningTheirTiles() {
    var world = world();
    var rail = new RailBlockPos(15, 70, 15);
    var access = new FakeRailBlockAccess(Set.of(rail), Map.of());
    when(world.isChunkLoaded(0, 0)).thenReturn(true);
    var session =
        new ConnectedRailNodeDiscoverySession(
            world, Set.of(), access, ignored -> {}, new ChunkLoadOptions(true, 3, 1), null);
    session.limitToSection(Set.of("A", "B"));
    assertFalse(session.prepareSignColumns(rail));
    var limited =
        new ConnectedRailNodeDiscoverySession(
            world, Set.of(), access, ignored -> {}, new ChunkLoadOptions(true, 1, 1), null);
    limited.limitToSection(Set.of("A", "B"));
    assertThrows(IllegalStateException.class, () -> limited.prepareSignColumns(rail));
    when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
    assertTrue(session.prepareSignColumns(rail));
    verify(world, never()).getChunkAt(anyInt(), anyInt());
  }
}
