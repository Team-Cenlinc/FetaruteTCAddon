package org.fetarute.fetaruteTCAddon.display.pids.yard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.coasters.CoasterRailType;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.controller.components.RailState;
import com.bergerkiller.bukkit.tc.rails.type.RailType;
import java.util.Optional;
import org.bukkit.Location;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.junit.jupiter.api.Test;

/** 站场图上车厢的定位方块：TCC 按实际位置，普通轨道按轨道方块。 */
class TrainCartsYardTrainsTest {

  @Test
  void tccCarsAreLocatedByTheBlockTheyAreActuallyIn() {
    RailState state = state(mock(CoasterRailType.class), new Location(null, 10.7, 64.2, -3.4));

    assertEquals(
        Optional.of(new RailFootprintCell(10, 64, -4)), TrainCartsYardTrains.positionOnTcc(state));
  }

  @Test
  void ordinaryRailKeepsTheRailBlock() {
    RailState state = state(mock(RailType.class), new Location(null, 10.7, 64.2, -3.4));

    assertTrue(TrainCartsYardTrains.positionOnTcc(state).isEmpty());
  }

  @Test
  void anUnreadablePositionFallsBackToTheRailBlock() {
    RailState broken = state(mock(CoasterRailType.class), null);
    when(broken.positionLocation()).thenThrow(new IllegalStateException("no rail block"));
    RailState nan = state(mock(CoasterRailType.class), new Location(null, Double.NaN, 64, 0));

    assertTrue(TrainCartsYardTrains.positionOnTcc(broken).isEmpty());
    assertTrue(TrainCartsYardTrains.positionOnTcc(nan).isEmpty());
  }

  private static RailState state(RailType type, Location position) {
    RailPiece piece = mock(RailPiece.class);
    when(piece.type()).thenReturn(type);
    RailState state = mock(RailState.class);
    when(state.railPiece()).thenReturn(piece);
    when(state.positionLocation()).thenReturn(position);
    return state;
  }
}
