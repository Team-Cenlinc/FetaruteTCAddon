package org.fetarute.fetaruteTCAddon.inspector;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;
import org.junit.jupiter.api.Test;

class InspectorDepotRepositoryTest {
  private static final String YARD = "SURC:D:LWN";
  private static final String OTHER = "SURC:D:LWNX:2";
  private static final Set<String> GRAPH =
      Set.of(YARD, YARD + ":1", YARD + ":2", YARD + ":10", OTHER);

  @Test
  void expandThenSubtractWithoutChangingAdjacentDepots() {
    var tracks = new InspectorDepotRepository.Snapshot(1, Set.of(YARD + ":2", OTHER));
    var all = new InspectorDepotRepository.Snapshot(2, tracks.add(YARD));
    assertEquals(Set.of(YARD, OTHER), all.selectors());
    assertEquals(all.selectors(), all.remove("SURC", GRAPH));
    assertEquals(all.selectors(), all.remove("SURC:D", GRAPH));
    assertEquals(all.selectors(), all.add(YARD + ":1"));
    assertEquals(all.selectors(), all.remove(YARD + ":9", GRAPH));
    assertEquals(Set.of(YARD + ":1", YARD + ":10", OTHER), all.remove(YARD + ":2", GRAPH));
    assertEquals(Set.of(OTHER), tracks.remove(YARD, GRAPH));
    assertEquals(
        Set.of(YARD, YARD + ":1", YARD + ":2", YARD + ":10", OTHER, "SURC:D:LWNX"),
        all.removable(GRAPH));
    assertEquals(Set.of(OTHER), tracks.remove(YARD + ":2", Set.of()));
  }
}
