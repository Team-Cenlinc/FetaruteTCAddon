package org.fetarute.fetaruteTCAddon.dispatcher.health;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.Optional;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.HardStopReason;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.RuntimeStopState;
import org.junit.jupiter.api.Test;

/** 停在"路不通"上的车，告警点明是哪两站之间不通。 */
class TrainHealthMonitorUnresolvablePathTest {
  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

  @Test
  void anUnresolvablePathNamesTheTwoStops() {
    String hint =
        TrainHealthMonitor.unresolvablePathHint(
            Optional.of(
                RuntimeStopState.hardStop(
                    "OP-L1-R1-0001",
                    HardStopReason.SINGLE_CORRIDOR_FAIL_CLOSED,
                    "movement-plan-unresolvable:path_unresolvable:OP:D:DEP:1->OP:S:STA:1",
                    NOW)));

    assertTrue(hint.startsWith(" 不通区间=OP:D:DEP:1→OP:S:STA:1"), hint);
    assertTrue(hint.contains("封锁"), hint);
  }

  @Test
  void otherStopsAddNothing() {
    assertEquals("", TrainHealthMonitor.unresolvablePathHint(Optional.empty()));
    assertEquals(
        "",
        TrainHealthMonitor.unresolvablePathHint(
            Optional.of(
                RuntimeStopState.hardStop(
                    "T",
                    HardStopReason.SINGLE_CORRIDOR_FAIL_CLOSED,
                    "movement-plan-unresolvable:edges_empty",
                    NOW))));
    assertEquals(
        "",
        TrainHealthMonitor.unresolvablePathHint(
            Optional.of(
                RuntimeStopState.hardStop(
                    "T",
                    HardStopReason.SINGLE_CORRIDOR_FAIL_CLOSED,
                    "path_unresolvable:broken",
                    NOW))));
  }
}
