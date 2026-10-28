package org.fetarute.fetaruteTCAddon.dispatcher.graph;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.junit.jupiter.api.Test;

class PendingRebuildCellMetadataTest {
  @Test
  void repeatedEditKeepsTheFirstRecordedTimeInsteadOfCreatingMorePendingCells() {
    var cell = new RailFootprintCell(1, 64, 0);
    Instant first = Instant.parse("2026-10-26T10:00:00Z");
    var earlier = new PendingRebuildCell(cell, Optional.empty(), Optional.of(first));
    var later = new PendingRebuildCell(cell, Optional.empty(), Optional.of(first.plusSeconds(30)));
    UUID world = UUID.randomUUID();
    RailGraphService service = new RailGraphService();
    assertTrue(service.markPendingRebuild(world, Set.of(earlier)));
    assertFalse(service.markPendingRebuild(world, Set.of(later)));
    assertEquals(
        Optional.of(first), service.pendingRebuildCells(world).iterator().next().firstSeen());
  }
}
