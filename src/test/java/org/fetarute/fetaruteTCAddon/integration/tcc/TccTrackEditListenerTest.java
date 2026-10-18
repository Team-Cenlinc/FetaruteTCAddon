package org.fetarute.fetaruteTCAddon.integration.tcc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.coasters.events.CoasterAfterChangeNodeEvent;
import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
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
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraphService;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SimpleRailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.sync.RailNodeIncrementalSync.TrackEditOutcome;
import org.fetarute.fetaruteTCAddon.utils.LocaleManager;
import org.junit.jupiter.api.Test;

/** TCC 改轨：牵涉的位置、交给 sink 的时机，以及提示限频（每名玩家在提示间隔内只提示一次）。定位规则见 RailGraphService 的测试。 */
class TccTrackEditListenerTest {

  private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

  private final AtomicReference<Instant> now = new AtomicReference<>(START);
  private final TccTrackEditListener listener =
      new TccTrackEditListener(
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
        TccTrackEditListener.cellsOf(TccTrackEditListener.trackPositions(moved, true)));
    assertEquals(
        Set.of(new RailFootprintCell(5, 64, 0), new RailFootprintCell(5, 63, 0)),
        TccTrackEditListener.cellsOf(TccTrackEditListener.trackPositions(moved, false)));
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
        new TccTrackEditListener(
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
        new TccTrackEditListener(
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
        new TccTrackEditListener(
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

  private static CoasterAfterChangeNodeEvent nodeChanged(World world, Player player) {
    TrackNode node = trackNode(new Vector(5.5, 64, 0.5), new IntVector3(5, 64, 0));
    CoasterAfterChangeNodeEvent event = mock(CoasterAfterChangeNodeEvent.class);
    when(event.getWorld()).thenReturn(world);
    when(event.getPlayer()).thenReturn(player);
    when(event.getNode()).thenReturn(node);
    when(event.getPreviousPosition()).thenReturn(new Vector(1.5, 64, 0.5));
    return event;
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
