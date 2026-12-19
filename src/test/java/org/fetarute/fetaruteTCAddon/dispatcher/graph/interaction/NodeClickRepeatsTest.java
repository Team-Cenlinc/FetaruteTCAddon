package org.fetarute.fetaruteTCAddon.dispatcher.graph.interaction;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.junit.jupiter.api.Test;

class NodeClickRepeatsTest {

  private static final NodeId A = NodeId.of("OP:S:ALFA:1");
  private static final NodeId B = NodeId.of("OP:S:BRAVO:1");

  private final AtomicLong now = new AtomicLong(1_000L);
  private final NodeClickRepeats repeats = new NodeClickRepeats(now::get);
  private final UUID player = UUID.randomUUID();

  @Test
  void theSameNodeRightAfterIsARepeat() {
    assertFalse(repeats.repeated(player, A));
    assertTrue(repeats.repeated(player, A));
  }

  @Test
  void holdingTheButtonKeepsCountingAsRepeats() {
    repeats.repeated(player, A);
    for (int i = 0; i < 5; i++) {
      now.addAndGet(NodeClickRepeats.WINDOW_MILLIS - 1);
      assertTrue(repeats.repeated(player, A));
    }
  }

  @Test
  void aPauseOrAnotherNodeOrAnotherPlayerIsNot() {
    repeats.repeated(player, A);
    assertFalse(repeats.repeated(player, B));
    assertFalse(repeats.repeated(UUID.randomUUID(), B));

    now.addAndGet(NodeClickRepeats.WINDOW_MILLIS);
    assertFalse(repeats.repeated(player, B));
  }
}
