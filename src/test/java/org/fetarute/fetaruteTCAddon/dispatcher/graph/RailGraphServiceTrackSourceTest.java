package org.fetarute.fetaruteTCAddon.dispatcher.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 轨道来源凭据与图快照版本分离：改轨、未结束的编辑和新服务会话都会使旧构建不能提交。 */
final class RailGraphServiceTrackSourceTest {

  @Test
  void editsAreCountedWithoutASnapshotAndAreIsolatedByWorld() {
    RailGraphService graphs = new RailGraphService();
    UUID world = UUID.randomUUID();
    UUID other = UUID.randomUUID();
    var before = graphs.captureTrackSource(world);
    long snapshotVersion = graphs.snapshotVersion();

    graphs.recordTrackSourceChange(world);
    graphs.recordTrackSourceChange(world);

    assertEquals(2L, graphs.trackSourceEpoch(world));
    assertEquals(0L, graphs.trackSourceEpoch(other));
    assertEquals(snapshotVersion, graphs.snapshotVersion(), "来源编辑不能冒充图快照切换");
    assertThrows(
        RailGraphService.TrackSourceChangedException.class,
        () -> graphs.validateTrackSource(world, before));
  }

  @Test
  void anOpenEditRejectsCaptureAndThePreviouslyCapturedBuild() {
    RailGraphService graphs = new RailGraphService();
    UUID world = UUID.randomUUID();
    Object node = new Object();
    var before = graphs.captureTrackSource(world);

    graphs.beginTrackSourceEdit(world, node);

    assertThrows(
        RailGraphService.TrackSourceChangedException.class, () -> graphs.captureTrackSource(world));
    assertThrows(
        RailGraphService.TrackSourceChangedException.class,
        () -> graphs.validateTrackSource(world, before));

    graphs.endTrackSourceEdit(world, node);
    graphs.validateTrackSource(world, graphs.captureTrackSource(world));
    assertThrows(
        RailGraphService.TrackSourceChangedException.class,
        () -> graphs.validateTrackSource(world, before));
  }

  @Test
  void editTokensUseIdentityAndOnlyTheirOwnAfterCanCloseThem() {
    RailGraphService graphs = new RailGraphService();
    UUID world = UUID.randomUUID();
    Token first = new Token();
    Token second = new Token();
    graphs.beginTrackSourceEdit(world, first);
    graphs.beginTrackSourceEdit(world, first);
    graphs.beginTrackSourceEdit(world, second);

    graphs.endTrackSourceEdit(world, new Token());
    graphs.endTrackSourceEdit(world, first);

    assertThrows(
        RailGraphService.TrackSourceChangedException.class,
        () -> graphs.captureTrackSource(world),
        "重复 Before 不积累引用计数，等值的其他 token 不能提前结束 second");
    graphs.endTrackSourceEdit(world, second);
    graphs.validateTrackSource(world, graphs.captureTrackSource(world));
  }

  @Test
  void anotherSessionCannotReuseAnEqualNumericEpoch() {
    UUID world = UUID.randomUUID();
    RailGraphService previous = new RailGraphService();
    var source = previous.captureTrackSource(world);
    RailGraphService restarted = new RailGraphService();

    assertEquals(previous.trackSourceEpoch(world), restarted.trackSourceEpoch(world));
    assertThrows(
        RailGraphService.TrackSourceChangedException.class,
        () -> restarted.validateTrackSource(world, source));
  }

  @Test
  void snapshotReplacementDoesNotInvalidateAnUnchangedTrackSource() {
    RailGraphService graphs = new RailGraphService();
    UUID world = UUID.randomUUID();
    org.bukkit.World bukkitWorld = org.mockito.Mockito.mock(org.bukkit.World.class);
    org.mockito.Mockito.when(bukkitWorld.getUID()).thenReturn(world);
    var source = graphs.captureTrackSource(world);

    graphs.putSnapshot(bukkitWorld, SimpleRailGraph.empty(), Instant.EPOCH);

    graphs.validateTrackSource(world, source);
    assertEquals(0L, graphs.trackSourceEpoch(world));
  }

  private record Token() {}
}
