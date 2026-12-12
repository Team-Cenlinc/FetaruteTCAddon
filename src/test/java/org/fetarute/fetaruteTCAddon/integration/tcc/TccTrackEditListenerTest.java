package org.fetarute.fetaruteTCAddon.integration.tcc;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.coasters.events.CoasterAfterChangeNodeEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterBeforeChangeNodeEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterDeleteConnectionEvent;
import com.bergerkiller.bukkit.coasters.events.CoasterEvent;
import com.bergerkiller.bukkit.coasters.tracks.TrackConnection;
import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import com.bergerkiller.bukkit.coasters.tracks.TrackNodeState;
import com.bergerkiller.bukkit.common.bases.IntVector3;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.sync.RailNodeIncrementalSync.TrackEditOutcome;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** TCC 改轨：牵涉的位置、交给 sink 的时机，以及提示限频（每名玩家在提示间隔内只提示一次）。定位规则见 RailGraphService 的测试。 */
class TccTrackEditListenerTest {

  private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

  private final AtomicReference<Instant> now = new AtomicReference<>(START);
  private final TccTrackEditListener listener =
      listener(
          new RailGraphService(),
          (world, cells) -> TrackEditOutcome.IGNORED,
          mock(LocaleManager.class),
          message -> {},
          now::get);

  @Test
  void firstEditNotifiesAndRepeatsWithinTheIntervalAreSuppressed() {
    UUID player = UUID.randomUUID();

    assertTrue(listener.shouldNotify(player));
    advance(Duration.ofSeconds(1));
    assertFalse(listener.shouldNotify(player));
    advance(Duration.ofSeconds(28));
    assertFalse(listener.shouldNotify(player), "29 秒仍在间隔内");
  }

  @Test
  void notifiesAgainOnceTheIntervalHasPassed() {
    UUID player = UUID.randomUUID();
    assertTrue(listener.shouldNotify(player));

    advance(TccTrackEditListener.NOTICE_INTERVAL);

    assertTrue(listener.shouldNotify(player), "恰好满间隔即可再提示");
  }

  @Test
  void suppressedEditsDoNotPushTheNextNoticeBack() {
    UUID player = UUID.randomUUID();
    assertTrue(listener.shouldNotify(player));
    advance(Duration.ofSeconds(20));
    assertFalse(listener.shouldNotify(player));

    advance(Duration.ofSeconds(10));
    assertTrue(listener.shouldNotify(player), "间隔从上一次真正提示起算");

    advance(Duration.ofSeconds(29));
    assertFalse(listener.shouldNotify(player));
    advance(Duration.ofSeconds(1));
    assertTrue(listener.shouldNotify(player));
  }

  @Test
  void playersAreRateLimitedIndependently() {
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();

    assertTrue(listener.shouldNotify(first));
    assertTrue(listener.shouldNotify(second));
    advance(Duration.ofSeconds(5));
    assertFalse(listener.shouldNotify(first));
    assertFalse(listener.shouldNotify(second));
  }

  @Test
  void cellsAreTheBlocksOfThePositions() {
    assertEquals(
        Set.of(new RailFootprintCell(1, 64, -1), new RailFootprintCell(-2, 63, 0)),
        TccTrackEditListener.cellsOf(
            java.util.Arrays.asList(
                new Vector(1.5, 64.2, -0.5), null, new Vector(-1.5, 63.9, 0.1))));
  }

  @Test
  void movedNodeAlsoCoversItsNeighboursAndTheirRailBlocks() {
    TrackNode neighbour = trackNode(new Vector(10.5, 64, 0.5), new IntVector3(10, 64, 0));
    // 自定义了轨道方块：足迹按轨道方块记，与节点位置不在同一格。
    TrackNode moved = trackNode(new Vector(5.5, 64, 0.5), new IntVector3(5, 63, 0), neighbour);

    assertEquals(
        Set.of(
            new RailFootprintCell(5, 64, 0),
            new RailFootprintCell(5, 63, 0),
            new RailFootprintCell(10, 64, 0)),
        TccTrackEditListener.cellsOf(TccTrackEditListener.trackPositions(moved)));
  }

  @Test
  void beginningToDragBlocksTheOldCurveBeforeTheNodeMoves() throws ReflectiveOperationException {
    World world = world();
    TrackNode node = trackNode(new Vector(5.5, 64, 0.5), new IntVector3(5, 63, 0));
    CoasterBeforeChangeNodeEvent event = mock(CoasterBeforeChangeNodeEvent.class);
    when(event.getWorld()).thenReturn(world);
    when(event.getNode()).thenReturn(node);
    when(event.getPlayer()).thenReturn(mock(Player.class));
    AtomicReference<Set<RailFootprintCell>> received = new AtomicReference<>();
    TccTrackEditListener listener =
        listener(
            serving(world),
            (w, cells) -> {
              received.set(cells);
              return TrackEditOutcome.IGNORED;
            },
            mock(LocaleManager.class),
            message -> {});

    dispatch(listener, event);

    assertTrue(
        received.get() != null && received.get().contains(new RailFootprintCell(5, 63, 0)),
        "拖动开始之前必须记录并封锁旧曲线，不能等拖动结束");
  }

  @Test
  void changingCurveBlocksTheRailTwoConnectionsAway() {
    World world = world();
    TrackNode outer = trackNode(new Vector(30.5, 64, 0.5), new IntVector3(30, 63, 0));
    TrackNode neighbour = trackNode(new Vector(20.5, 64, 0.5), new IntVector3(20, 63, 0), outer);
    TrackNode changed = trackNode(new Vector(10.5, 64, 0.5), new IntVector3(10, 63, 0), neighbour);
    CoasterAfterChangeNodeEvent event = mock(CoasterAfterChangeNodeEvent.class);
    when(event.getWorld()).thenReturn(world);
    when(event.getNode()).thenReturn(changed);
    AtomicReference<Set<RailFootprintCell>> received = new AtomicReference<>();
    TccTrackEditListener listener =
        listener(
            serving(world),
            (w, cells) -> {
              received.set(cells);
              return TrackEditOutcome.IGNORED;
            },
            mock(LocaleManager.class),
            message -> {});

    listener.onNodeChanged(event);

    assertTrue(
        received.get().contains(new RailFootprintCell(30, 63, 0)), "移动控制点会改变邻居切线，必须包含两条连接之外的轨道段");
  }

  @Test
  void disconnectingAlsoBlocksTheCurveBeyondTheConnectionEndpoints() {
    World world = world();
    TrackNode outer = trackNode(new Vector(30.5, 64, 0.5), new IntVector3(30, 63, 0));
    TrackNode neighbour = trackNode(new Vector(20.5, 64, 0.5), new IntVector3(20, 63, 0), outer);
    TrackNode a = trackNode(new Vector(10.5, 64, 0.5), new IntVector3(10, 63, 0), neighbour);
    TrackNode b = trackNode(new Vector(0.5, 64, 0.5), new IntVector3(0, 63, 0));
    TrackConnection connection = mock(TrackConnection.class);
    when(connection.getNodeA()).thenReturn(a);
    when(connection.getNodeB()).thenReturn(b);
    CoasterDeleteConnectionEvent event = mock(CoasterDeleteConnectionEvent.class);
    when(event.getWorld()).thenReturn(world);
    when(event.getConnection()).thenReturn(connection);
    AtomicReference<Set<RailFootprintCell>> received = new AtomicReference<>();
    TccTrackEditListener listener =
        listener(
            serving(world),
            (w, cells) -> {
              received.set(cells);
              return TrackEditOutcome.IGNORED;
            },
            mock(LocaleManager.class),
            message -> {});

    listener.onConnectionDeleted(event);

    assertTrue(received.get().contains(new RailFootprintCell(30, 63, 0)), "断开连接同样会改变端点切线和两层邻居的轨道段");
  }

  @Test
  void changingCustomRailBlockKeepsItsPreviousBlockInTheInvalidation() {
    World world = world();
    CoasterAfterChangeNodeEvent event = nodeChanged(world, mock(Player.class));
    when(event.getPreviousRailBlock()).thenReturn(new IntVector3(80, 40, 10));
    AtomicReference<Set<RailFootprintCell>> received = new AtomicReference<>();
    TccTrackEditListener listener =
        listener(
            serving(world),
            (w, cells) -> {
              received.set(cells);
              return TrackEditOutcome.IGNORED;
            },
            mock(LocaleManager.class),
            message -> {});

    listener.onNodeChanged(event);

    assertTrue(
        received.get().contains(new RailFootprintCell(80, 40, 10)), "旧自定义轨道方块不一定与旧控制点在同一位置，不能遗漏");
  }

  @Test
  void occupiedEditIsCancelledBeforeAnythingIsInvalidated() throws ReflectiveOperationException {
    World world = world();
    CoasterBeforeChangeNodeEvent event =
        new CoasterBeforeChangeNodeEvent(
            mock(Player.class), trackNode(new Vector(5.5, 64, 0.5), new IntVector3(5, 63, 0)));
    // CoasterEvent 从节点取得世界，外部 TCC 节点由测试提供。
    when(event.getNode().getBukkitWorld()).thenReturn(world);
    AtomicReference<Boolean> invalidated = new AtomicReference<>(false);
    LocaleManager locale = mock(LocaleManager.class);
    when(locale.component("graph.tcc-edit-denied-occupied")).thenReturn(Component.text("occupied"));
    Player player = event.getPlayer();
    when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    TccTrackEditListener guarded =
        new TccTrackEditListener(
            serving(world),
            (w, cells) -> {
              invalidated.set(true);
              return TrackEditOutcome.IGNORED;
            },
            (w, cells) -> false,
            locale,
            message -> {});

    dispatch(guarded, event);

    assertTrue(event.isCancelled(), "占用策略拒绝时，必须在 TCC 实际修改前取消编辑");
    assertFalse(invalidated.get(), "拒绝的编辑没有改变几何，不应写入待重建位置");
  }

  @Test
  void blockedEditNotifiesTheEditingPlayer() {
    World world = world();
    RailGraphService service = serving(world);
    Player player = mock(Player.class);
    when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    LocaleManager locale = mock(LocaleManager.class);
    when(locale.component("graph.tcc-edit-notice")).thenReturn(Component.text("notice"));
    AtomicReference<Set<RailFootprintCell>> received = new AtomicReference<>();
    TccTrackEditListener blocking =
        listener(
            service,
            (w, cells) -> {
              received.set(cells);
              return TrackEditOutcome.BLOCKED;
            },
            locale,
            message -> {},
            now::get);

    blocking.onNodeChanged(nodeChanged(world, player));

    assertTrue(received.get().contains(new RailFootprintCell(5, 64, 0)));
    assertTrue(received.get().contains(new RailFootprintCell(1, 64, 0)), "旧位置也算");
    verify(player).sendMessage(Component.text("notice"));
  }

  @Test
  void editOffTheGraphStaysQuiet() {
    World world = world();
    Player player = mock(Player.class);
    TccTrackEditListener ignoring =
        listener(
            serving(world),
            (w, cells) -> TrackEditOutcome.IGNORED,
            mock(LocaleManager.class),
            message -> {},
            now::get);

    ignoring.onNodeChanged(nodeChanged(world, player));

    verify(player, never()).sendMessage(any(Component.class));
  }

  @Test
  void worldWithoutAnyGraphIsNotHandedToTheSink() {
    World world = world();
    AtomicReference<Boolean> called = new AtomicReference<>(false);
    TccTrackEditListener withoutGraph =
        listener(
            new RailGraphService(),
            (w, cells) -> {
              called.set(true);
              return TrackEditOutcome.IGNORED;
            },
            mock(LocaleManager.class),
            message -> {},
            now::get);

    withoutGraph.onNodeChanged(nodeChanged(world, mock(Player.class)));

    assertFalse(called.get());
  }

  @Test
  void editingWithoutAnExistingGraphStillInvalidatesAnInFlightBuild() {
    World world = world();
    RailGraphService graphs = new RailGraphService();
    var source = graphs.captureTrackSource(world.getUID());
    TccTrackEditListener listener =
        listener(
            graphs,
            (w, cells) -> TrackEditOutcome.IGNORED,
            mock(LocaleManager.class),
            message -> {});

    listener.onNodeChanged(nodeChanged(world, mock(Player.class)));

    assertThrows(
        RailGraphService.TrackSourceChangedException.class,
        () -> graphs.validateTrackSource(world.getUID(), source));
  }

  @Test
  void draggingKeepsBuildsClosedUntilAfterEvenWhenAfterIsCancelled()
      throws ReflectiveOperationException {
    World world = world();
    RailGraphService graphs = new RailGraphService();
    TrackNode node = trackNode(new Vector(5.5, 64, 0.5), new IntVector3(5, 64, 0));
    when(node.getBukkitWorld()).thenReturn(world);
    Player player = mock(Player.class);
    when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    CoasterBeforeChangeNodeEvent before = new CoasterBeforeChangeNodeEvent(player, node);
    TccTrackEditListener listener =
        listener(
            graphs,
            (w, cells) -> TrackEditOutcome.IGNORED,
            mock(LocaleManager.class),
            message -> {});

    dispatch(listener, before);

    assertThrows(
        RailGraphService.TrackSourceChangedException.class,
        () -> graphs.captureTrackSource(world.getUID()),
        "拖动中不能取得可发布的建图凭据");
    CoasterAfterChangeNodeEvent after = mock(CoasterAfterChangeNodeEvent.class);
    when(after.getWorld()).thenReturn(world);
    when(after.getNode()).thenReturn(node);
    when(after.getPlayer()).thenReturn(player);
    when(after.isCancelled()).thenReturn(true);
    dispatch(listener, after);
    assertDoesNotThrow(
        () -> graphs.captureTrackSource(world.getUID()), "取消 After 会回滚拖动，仍必须结束活动编辑保护");
  }

  @Test
  void deselectingWithoutAfterDoesNotLeaveTheBuildGuardPermanentlyClosed()
      throws ReflectiveOperationException {
    World world = world();
    RailGraphService graphs = new RailGraphService();
    TrackNode node = trackNode(new Vector(5.5, 64, 0.5), new IntVector3(5, 64, 0));
    when(node.getBukkitWorld()).thenReturn(world);
    Player player = mock(Player.class);
    when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    TccTrackEditListener listener =
        listener(
            graphs,
            (w, cells) -> TrackEditOutcome.IGNORED,
            mock(LocaleManager.class),
            message -> {});
    dispatch(listener, new CoasterBeforeChangeNodeEvent(player, node));

    listener.reconcileEdits((id, selected) -> true);
    assertThrows(
        RailGraphService.TrackSourceChangedException.class,
        () -> graphs.captureTrackSource(world.getUID()));
    listener.reconcileEdits((id, selected) -> false);

    assertDoesNotThrow(
        () -> graphs.captureTrackSource(world.getUID()), "TCC 清空选择可能不发 After，必须按编辑器现状结束 token");
  }

  /** 同一控制点可以由两名玩家同时拖动；一个人的结束、退出或取消选择不得解除另一个人的发布保护。 */
  @ParameterizedTest
  @ValueSource(strings = {"after", "quit", "deselect"})
  void onePlayersCleanupCannotFinishAnotherPlayersDragOfTheSameNode(String cleanup)
      throws ReflectiveOperationException {
    World world = world();
    RailGraphService graphs = new RailGraphService();
    TrackNode node = trackNode(new Vector(5.5, 64, 0.5), new IntVector3(5, 64, 0));
    when(node.getBukkitWorld()).thenReturn(world);
    Player first = mock(Player.class);
    Player second = mock(Player.class);
    when(first.getUniqueId()).thenReturn(UUID.randomUUID());
    when(second.getUniqueId()).thenReturn(UUID.randomUUID());
    TccTrackEditListener listener =
        listener(
            graphs,
            (w, cells) -> TrackEditOutcome.IGNORED,
            mock(LocaleManager.class),
            message -> {});
    dispatch(listener, new CoasterBeforeChangeNodeEvent(first, node));
    dispatch(listener, new CoasterBeforeChangeNodeEvent(second, node));
    CoasterAfterChangeNodeEvent after = mock(CoasterAfterChangeNodeEvent.class);
    when(after.getWorld()).thenReturn(world);
    when(after.getNode()).thenReturn(node);
    when(after.getPlayer()).thenReturn(first);
    when(after.isCancelled()).thenReturn(true);

    switch (cleanup) {
      case "after" -> dispatch(listener, after);
      case "quit" -> listener.onPlayerQuit(new PlayerQuitEvent(first, Component.empty(), null));
      case "deselect" -> listener.reconcileEdits(
          (playerId, selected) -> playerId.equals(second.getUniqueId()));
      default -> throw new AssertionError(cleanup);
    }

    assertThrows(
        RailGraphService.TrackSourceChangedException.class,
        () -> graphs.captureTrackSource(world.getUID()),
        "第一名玩家结束后，第二名玩家仍在拖动");
    when(after.getPlayer()).thenReturn(second);
    dispatch(listener, after);
    assertDoesNotThrow(() -> graphs.captureTrackSource(world.getUID()));
  }

  /** TCC 改牌子也发 Before：有车占用也照改，不封锁，也不让进行中的构建作废。 */
  @Test
  void signEditOnOccupiedTrackIsNeitherDeniedNorBlocked() throws ReflectiveOperationException {
    World world = world();
    RailGraphService graphs = serving(world);
    var source = graphs.captureTrackSource(world.getUID());
    TrackNode node = trackNode(new Vector(5.5, 64, 0.5), new IntVector3(5, 63, 0));
    when(node.getBukkitWorld()).thenReturn(world);
    Player player = mock(Player.class);
    when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    CoasterBeforeChangeNodeEvent before = new CoasterBeforeChangeNodeEvent(player, node);
    AtomicReference<Boolean> invalidated = new AtomicReference<>(false);
    TccTrackEditListener listener =
        new TccTrackEditListener(
            graphs,
            (w, cells) -> {
              invalidated.set(true);
              return TrackEditOutcome.BLOCKED;
            },
            (w, cells) -> false,
            mock(LocaleManager.class),
            message -> {},
            Instant::now,
            () -> true);

    dispatch(listener, before);

    assertFalse(before.isCancelled(), "只改牌子不看占用");
    assertFalse(invalidated.get(), "只改牌子不封锁");
    assertDoesNotThrow(() -> graphs.validateTrackSource(world.getUID(), source), "只改牌子不让进行中的构建作废");
    assertDoesNotThrow(() -> graphs.captureTrackSource(world.getUID()), "只改牌子不登记编辑中");
  }

  /** 连同 MONITOR 级的收尾一起分发：只改牌子的 After 既不封锁，也不让进行中的构建作废。 */
  @Test
  void afterThatOnlyChangedSignsIsNotATrackEdit() throws ReflectiveOperationException {
    World world = world();
    RailGraphService graphs = serving(world);
    var source = graphs.captureTrackSource(world.getUID());
    AtomicReference<Boolean> invalidated = new AtomicReference<>(false);
    TccTrackEditListener listener =
        listener(
            graphs,
            (w, cells) -> {
              invalidated.set(true);
              return TrackEditOutcome.BLOCKED;
            },
            mock(LocaleManager.class),
            message -> {});

    dispatch(listener, changedFrom(world, "none"));

    assertFalse(invalidated.get());
    assertDoesNotThrow(() -> graphs.validateTrackSource(world.getUID(), source));
  }

  /** 位置、朝向、轨道方块任一变了都是改轨。 */
  @ParameterizedTest
  @ValueSource(strings = {"position", "orientation", "rail"})
  void afterThatChangedGeometryIsATrackEdit(String changed) {
    World world = world();
    AtomicReference<Boolean> invalidated = new AtomicReference<>(false);
    TccTrackEditListener listener =
        listener(
            serving(world),
            (w, cells) -> {
              invalidated.set(true);
              return TrackEditOutcome.IGNORED;
            },
            mock(LocaleManager.class),
            message -> {});

    listener.onNodeChanged(changedFrom(world, changed));

    assertTrue(invalidated.get(), changed);
  }

  @Test
  void stackCheckFindsAMethodOnlyWhileItRuns() {
    assertFalse(TccTrackEditListener.calledFrom(getClass().getName(), "stackMarker"));
    assertTrue(stackMarker());
  }

  /** 升级 TCC 后改牌入口若改了名，只改牌子又会被当成改轨（失效时保守），这里先报出来。 */
  @Test
  void theSignEditEntryStillExistsInTcc() throws ClassNotFoundException {
    Class<?> type =
        Class.forName(TccTrackEditListener.SIGN_EDIT_CLASS, false, getClass().getClassLoader());

    assertTrue(
        java.util.Arrays.stream(type.getDeclaredMethods())
            .anyMatch(method -> method.getName().equals(TccTrackEditListener.SIGN_EDIT_METHOD)));
  }

  private boolean stackMarker() {
    return TccTrackEditListener.calledFrom(getClass().getName(), "stackMarker");
  }

  /** After 事件：节点现状固定，旧状态按 {@code changed} 改一项（none 为都不变）。 */
  private static CoasterAfterChangeNodeEvent changedFrom(World world, String changed) {
    Vector position = new Vector(5.5, 64, 0.5);
    Vector orientation = new Vector(0, 1, 0);
    IntVector3 rail = new IntVector3(5, 63, 0);
    TrackNode node = trackNode(position, rail);
    when(node.getState())
        .thenReturn(TrackNodeState.create(position.clone(), orientation.clone(), rail));
    CoasterAfterChangeNodeEvent event = mock(CoasterAfterChangeNodeEvent.class);
    when(event.getWorld()).thenReturn(world);
    when(event.getNode()).thenReturn(node);
    when(event.getPlayer()).thenReturn(mock(Player.class));
    when(event.getPreviousPosition())
        .thenReturn(changed.equals("position") ? new Vector(6.5, 64, 0.5) : position.clone());
    when(event.getPreviousOrientation())
        .thenReturn(changed.equals("orientation") ? new Vector(1, 0, 0) : orientation.clone());
    when(event.getPreviousRailBlock())
        .thenReturn(changed.equals("rail") ? new IntVector3(5, 62, 0) : new IntVector3(5, 63, 0));
    return event;
  }

  private static TccTrackEditListener listener(
      RailGraphService graphs,
      TccTrackEditListener.TrackEditSink sink,
      LocaleManager locale,
      java.util.function.Consumer<String> logger) {
    return listener(graphs, sink, locale, logger, Instant::now);
  }

  private static TccTrackEditListener listener(
      RailGraphService graphs,
      TccTrackEditListener.TrackEditSink sink,
      LocaleManager locale,
      java.util.function.Consumer<String> logger,
      java.util.function.Supplier<Instant> clock) {
    return new TccTrackEditListener(graphs, sink, (world, cells) -> true, locale, logger, clock);
  }

  private static CoasterAfterChangeNodeEvent nodeChanged(World world, Player player) {
    TrackNode node = trackNode(new Vector(5.5, 64, 0.5), new IntVector3(5, 64, 0));
    CoasterAfterChangeNodeEvent event = mock(CoasterAfterChangeNodeEvent.class);
    when(event.getWorld()).thenReturn(world);
    when(event.getPlayer()).thenReturn(player);
    when(event.getNode()).thenReturn(node);
    when(event.getPreviousPosition()).thenReturn(new Vector(1.5, 64, 0.5));
    return event;
  }

  /** 按 Bukkit 的事件签名与取消规则分发，不依赖监听方法的名称。 */
  private static void dispatch(TccTrackEditListener listener, CoasterEvent event)
      throws ReflectiveOperationException {
    for (java.lang.reflect.Method method :
        java.util.Arrays.stream(listener.getClass().getMethods())
            .filter(method -> method.isAnnotationPresent(EventHandler.class))
            .sorted(
                java.util.Comparator.comparingInt(
                    method -> method.getAnnotation(EventHandler.class).priority().ordinal()))
            .toList()) {
      EventHandler handler = method.getAnnotation(EventHandler.class);
      if (handler != null
          && method.getParameterCount() == 1
          && method.getParameterTypes()[0].isInstance(event)
          && !(handler.ignoreCancelled() && event.isCancelled())) {
        method.invoke(listener, event);
      }
    }
  }

  private static RailGraphService serving(World world) {
    RailGraphService service = new RailGraphService();
    service.putSnapshot(world, new SimpleRailGraph(Map.of(), Map.of(), Set.of()), START);
    return service;
  }

  private static World world() {
    World world = mock(World.class);
    when(world.getUID()).thenReturn(UUID.randomUUID());
    when(world.getName()).thenReturn("world");
    return world;
  }

  private static TrackNode trackNode(
      Vector position, IntVector3 railBlock, TrackNode... neighbours) {
    TrackNode node = mock(TrackNode.class);
    when(node.getPosition()).thenReturn(position);
    when(node.getRailBlock(true)).thenReturn(railBlock);
    when(node.getNeighbours()).thenReturn(List.of(neighbours));
    return node;
  }

  private void advance(Duration duration) {
    now.updateAndGet(instant -> instant.plus(duration));
  }
}
