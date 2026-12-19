package org.fetarute.fetaruteTCAddon.dispatcher.graph.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.SignActionHeader;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.rails.RailLookup;
import com.bergerkiller.bukkit.tc.rails.RailLookup.TrackedSign;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.persist.RailNodeRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/** --all 和控制台建图：TCC 牌子没有牌子方块，扫方块实体找不到，不能因此把 TCC 节点从图里删掉。 */
class LoadedChunkNodeScanSessionTest {

  private static final String NODE = "SURN:S:AAA:1";

  private final World world = mock(World.class);

  @BeforeEach
  void setUp() {
    when(world.getUID()).thenReturn(UUID.randomUUID());
    when(world.getName()).thenReturn("world");
    when(world.getLoadedChunks()).thenReturn(new Chunk[0]);
  }

  private LoadedChunkNodeScanSession session(List<RailBlockPos> rails) {
    return new LoadedChunkNodeScanSession(world, rails, message -> {});
  }

  private Map<String, RailNodeRecord> scan(LoadedChunkNodeScanSession session) {
    Map<String, RailNodeRecord> nodes = new HashMap<>();
    while (!session.isDone()) {
      session.step(System.nanoTime() + 1_000_000_000L, nodes);
    }
    return nodes;
  }

  private static TrackedSign stationSign(RailPiece piece) {
    TrackedSign tracked = mock(TrackedSign.class);
    SignActionHeader header = mock(SignActionHeader.class);
    when(header.isTrain()).thenReturn(true);
    when(tracked.getHeader()).thenReturn(header);
    when(tracked.getLine(1)).thenReturn("autostation");
    when(tracked.getLine(2)).thenReturn(NODE);
    when(tracked.getLine(3)).thenReturn("");
    when(tracked.getUniqueKey()).thenReturn(new Object());
    when(tracked.getRail()).thenReturn(piece);
    return tracked;
  }

  @Test
  void aVirtualSignOnALoadedRailBecomesANode() {
    RailBlockPos pos = new RailBlockPos(5, 66, 2);
    when(world.isChunkLoaded(0, 0)).thenReturn(true);
    Block rail = mock(Block.class);
    when(rail.getX()).thenReturn(5);
    when(rail.getY()).thenReturn(66);
    when(rail.getZ()).thenReturn(2);
    when(world.getBlockAt(5, 66, 2)).thenReturn(rail);
    RailPiece piece = mock(RailPiece.class);
    when(piece.block()).thenReturn(rail);
    TrackedSign tracked = stationSign(piece);

    try (MockedStatic<RailPiece> pieces = mockStatic(RailPiece.class);
        MockedStatic<RailLookup> lookup = mockStatic(RailLookup.class)) {
      pieces.when(() -> RailPiece.create(rail)).thenReturn(piece);
      lookup
          .when(() -> RailLookup.discoverSignsAtRailPiece(piece))
          .thenReturn(new TrackedSign[] {tracked});

      Map<String, RailNodeRecord> nodes = scan(session(List.of(pos)));

      assertEquals(1, nodes.size());
      RailNodeRecord record = nodes.get(NODE);
      assertEquals(5, record.x());
      assertEquals(66, record.y());
      assertEquals(2, record.z());
    }
  }

  /** 这次扫描只看已加载区块，TCC 节点也不例外。 */
  @Test
  void aRailInAnUnloadedChunkIsSkipped() {
    when(world.isChunkLoaded(0, 0)).thenReturn(false);

    assertTrue(scan(session(List.of(new RailBlockPos(5, 66, 2)))).isEmpty());
  }

  @Test
  void notDoneUntilTheVirtualRailsAreScanned() {
    when(world.isChunkLoaded(0, 0)).thenReturn(false);
    LoadedChunkNodeScanSession session = session(List.of(new RailBlockPos(5, 66, 2)));

    assertFalse(session.isDone());
    scan(session);
    assertTrue(session.isDone());
  }
}
