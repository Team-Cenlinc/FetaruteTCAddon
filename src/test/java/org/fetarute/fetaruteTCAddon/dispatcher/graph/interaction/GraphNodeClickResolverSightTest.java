package org.fetarute.fetaruteTCAddon.dispatcher.graph.interaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.sign.SignNodeDefinition;
import org.junit.jupiter.api.Test;

/** 沿视线找节点：悬空的 TCC 轨道没有实体方块，点击事件拿不到。 */
class GraphNodeClickResolverSightTest {

  private static final Vector EYE = new Vector(0.5, 64.5, 0.5);
  private static final Vector EAST = new Vector(1.0, 0.0, 0.0);
  private static final double REACH = 6.0;

  private static SignNodeDefinition node(String id) {
    return new SignNodeDefinition(
        NodeId.of(id), NodeType.STATION, Optional.empty(), Optional.empty());
  }

  /** x 坐标到节点、x 坐标到实体方块。 */
  private static GraphNodeClickResolver.SightProbe line(
      Map<Integer, SignNodeDefinition> nodes, Set<Integer> solids) {
    return new GraphNodeClickResolver.SightProbe() {
      @Override
      public Optional<SignNodeDefinition> nodeAt(int x, int y, int z) {
        return y == 64 && z == 0 ? Optional.ofNullable(nodes.get(x)) : Optional.empty();
      }

      @Override
      public boolean blocksSight(int x, int y, int z) {
        return solids.contains(x);
      }
    };
  }

  @Test
  void theNearestNodeOnTheSightLineWins() {
    SignNodeDefinition near = node("OP:S:ALFA:1");

    assertEquals(
        Optional.of(near),
        GraphNodeClickResolver.march(
            EYE, EAST, REACH, line(Map.of(3, near, 5, node("OP:S:BRAVO:1")), Set.of())));
  }

  @Test
  void aSolidBlockStopsTheSightLine() {
    assertTrue(
        GraphNodeClickResolver.march(
                EYE, EAST, REACH, line(Map.of(4, node("OP:S:ALFA:1")), Set.of(2)))
            .isEmpty());
  }

  /** 牌子方块本身是实体：先查节点再看挡不挡，才选得中。 */
  @Test
  void aNodeOnASolidBlockIsStillFound() {
    SignNodeDefinition sign = node("OP:S:ALFA:1");

    assertEquals(
        Optional.of(sign),
        GraphNodeClickResolver.march(EYE, EAST, REACH, line(Map.of(2, sign), Set.of(2))));
  }

  /** 轨道、牌子这类方块不挡视线，但点中了就到此为止：不能穿过去选到后面的节点。 */
  @Test
  void theSightLineEndsAtTheClickedBlock() {
    SignNodeDefinition behind = node("OP:S:BRAVO:1");
    org.bukkit.block.Block clicked = org.mockito.Mockito.mock(org.bukkit.block.Block.class);
    org.mockito.Mockito.when(clicked.getX()).thenReturn(2);
    org.mockito.Mockito.when(clicked.getY()).thenReturn(64);
    org.mockito.Mockito.when(clicked.getZ()).thenReturn(0);
    GraphNodeClickResolver.SightProbe nothingSolid = line(Map.of(4, behind), Set.of());

    assertTrue(
        GraphNodeClickResolver.march(
                EYE, EAST, REACH, GraphNodeClickResolver.stoppingAt(clicked, nothingSolid))
            .isEmpty());
    assertEquals(
        Optional.of(behind),
        GraphNodeClickResolver.march(
            EYE, EAST, REACH, GraphNodeClickResolver.stoppingAt(null, nothingSolid)),
        "点空气时照旧往前找");

    SignNodeDefinition onClicked = node("OP:S:ALFA:1");
    assertEquals(
        Optional.of(onClicked),
        GraphNodeClickResolver.march(
            EYE,
            EAST,
            REACH,
            GraphNodeClickResolver.stoppingAt(clicked, line(Map.of(2, onClicked), Set.of()))),
        "点中的方块上的节点本身能选中");
  }

  @Test
  void aNodeBeyondReachOrOffTheLineIsNotFound() {
    assertTrue(
        GraphNodeClickResolver.march(
                EYE, EAST, REACH, line(Map.of(9, node("OP:S:ALFA:1")), Set.of()))
            .isEmpty());
    assertTrue(
        GraphNodeClickResolver.march(
                EYE,
                new Vector(0.0, 1.0, 0.0),
                REACH,
                line(Map.of(3, node("OP:S:ALFA:1")), Set.of()))
            .isEmpty());
    assertTrue(
        GraphNodeClickResolver.march(EYE, new Vector(), REACH, line(Map.of(), Set.of())).isEmpty());
  }
}
