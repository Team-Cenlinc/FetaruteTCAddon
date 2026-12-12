package org.fetarute.fetaruteTCAddon.drive.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.drive.seat.CabSeats;
import org.junit.jupiter.api.Test;

/** 终点站待命车由哪一端驾驶：按车头、车尾压在哪条区间的足迹上，沿轨道判朝出口的一端。 */
class TerminalCabEndTest {

  private static final NodeId NODE = NodeId.of("SURC:S:SSS:1");
  private static final NodeId EXIT = NodeId.of("SURC:SSS:BBB:1:001");
  private static final NodeId BACK = NodeId.of("SURC:AAA:SSS:1:001");
  private static final EdgeId EXIT_EDGE = EdgeId.undirected(NODE, EXIT);
  private static final EdgeId BACK_EDGE = EdgeId.undirected(NODE, BACK);

  private final Map<RailFootprintCell, Set<EdgeId>> cells = new HashMap<>();

  private void put(EdgeId edge, int x, int y, int z) {
    cells.computeIfAbsent(new RailFootprintCell(x, y, z), key -> new HashSet<>()).add(edge);
  }

  private Function<RailFootprintCell, Set<EdgeId>> lookup() {
    return cell -> cells.getOrDefault(cell, Set.of());
  }

  @Test
  void theEndOnTheExitLinkDrives() {
    put(EXIT_EDGE, 20, 64, 0);
    put(BACK_EDGE, -20, 64, 0);

    TerminalCabEnd.Side head =
        TerminalCabEnd.side(lookup(), new Vector(20.5, 64.06, 0.5), EXIT_EDGE, Set.of(BACK_EDGE));
    TerminalCabEnd.Side tail =
        TerminalCabEnd.side(lookup(), new Vector(-19.5, 64.06, 0.5), EXIT_EDGE, Set.of(BACK_EDGE));

    assertEquals(TerminalCabEnd.Side.EXIT, head);
    assertEquals(TerminalCabEnd.Side.OTHER, tail);
    assertEquals(Optional.of(CabSeats.Departure.HEAD), TerminalCabEnd.decide(head, tail));
  }

  /** 灯泡线：车头离出口节点直线更近，沿轨道却是车尾那头接着去出口的区间。 */
  @Test
  void onALoopTheTailCanFaceTheExit() {
    put(EXIT_EDGE, 3, 64, -8);
    TerminalCabEnd.Side head =
        TerminalCabEnd.side(lookup(), new Vector(30.5, 64.0, 0.5), EXIT_EDGE, Set.of());
    TerminalCabEnd.Side tail =
        TerminalCabEnd.side(lookup(), new Vector(3.5, 64.5, -7.5), EXIT_EDGE, Set.of());

    assertEquals(TerminalCabEnd.Side.UNKNOWN, head, "车头在尽头线上，不属于任何区间");
    assertEquals(Optional.of(CabSeats.Departure.TAIL), TerminalCabEnd.decide(head, tail));
  }

  @Test
  void theCellBelowCountsWhenTheCartSitsHigh() {
    put(EXIT_EDGE, 5, 63, 5);

    assertEquals(
        TerminalCabEnd.Side.EXIT,
        TerminalCabEnd.side(lookup(), new Vector(5.5, 64.1, 5.5), EXIT_EDGE, Set.of(BACK_EDGE)));
  }

  @Test
  void aCellSharedAtTheNodeIsNotDecisive() {
    put(EXIT_EDGE, 0, 64, 0);
    put(BACK_EDGE, 0, 64, 0);

    assertEquals(
        TerminalCabEnd.Side.UNKNOWN,
        TerminalCabEnd.side(lookup(), new Vector(0.5, 64.0, 0.5), EXIT_EDGE, Set.of(BACK_EDGE)));
  }

  @Test
  void undecidedCombinationsFallBackToStraightLines() {
    assertTrue(
        TerminalCabEnd.decide(TerminalCabEnd.Side.EXIT, TerminalCabEnd.Side.EXIT).isEmpty(),
        "整列都在出口区间上");
    assertTrue(
        TerminalCabEnd.decide(TerminalCabEnd.Side.UNKNOWN, TerminalCabEnd.Side.UNKNOWN).isEmpty());
    assertTrue(
        TerminalCabEnd.decide(TerminalCabEnd.Side.OTHER, TerminalCabEnd.Side.OTHER).isEmpty());
    assertEquals(
        Optional.of(CabSeats.Departure.HEAD),
        TerminalCabEnd.decide(TerminalCabEnd.Side.UNKNOWN, TerminalCabEnd.Side.OTHER),
        "车尾在来的区间上（车头越过了出口节点）：车头朝出口");
  }
}
