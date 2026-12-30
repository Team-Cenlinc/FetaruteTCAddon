package org.fetarute.fetaruteTCAddon.dispatcher.cbtc;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.bergerkiller.bukkit.coasters.CoasterRailType;
import com.bergerkiller.bukkit.coasters.tracks.TrackNode;
import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.controller.components.RailState;
import com.bergerkiller.bukkit.tc.rails.RailLookup.TrackedSign;
import com.bergerkiller.bukkit.tc.utils.TrackWalkingPoint;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Rail;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.EdgeId;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.RailGraph;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.SignRailNode;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.TrainCartsRailBlockAccess;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.geometry.RailTrackGeometry;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.interlocking.RailFootprintCell;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeType;
import org.fetarute.fetaruteTCAddon.dispatcher.node.RailNode;
import org.junit.jupiter.api.Test;

/** 真实 TC 状态和轨迹，模拟区块、牌子反查及相邻轨道切换。 */
class SectionSurveyTest {
  private final TrainObservations.Budget budget = new TrainObservations.Budget(0, () -> 0);
  private final World world = mock(World.class);
  private final RailGraph graph = mock(RailGraph.class);
  private final RailNode a = node(0);
  private final RailNode b = node(2);
  private final EdgeId edge = EdgeId.undirected(a.id(), b.id());
  private final SectionPlan plan =
      new SectionPlan(List.of(a, b), List.of(edge), Map.of(), Set.of(), 2);

  private static RailNode node(int x) {
    return new SignRailNode(
        NodeId.of("S" + x),
        NodeType.STATION,
        new Vector(x, 64, 0),
        Optional.empty(),
        Optional.empty());
  }

  @Test
  void sharedBendRejectsOtherOwners() {
    var next = EdgeId.undirected(b.id(), node(4).id());
    var branch = EdgeId.undirected(b.id(), node(6).id());
    assertTrue(SectionSurvey.sharedBy(Set.of(edge, next), edge, next));
    assertFalse(SectionSurvey.sharedBy(Set.of(edge, next, branch), edge, next));
    assertFalse(SectionSurvey.sharedBy(Set.of(edge, branch), edge, next));
    assertFalse(SectionSurvey.sharedBy(Set.of(edge), edge, next));
  }

  @Test
  void sharedBendRequiresThePhysicalExitToTheMarker() {
    var rail = new RailBlockPos(-407, 76, 1128);
    var shape = Rail.Shape.SOUTH_EAST;
    assertTrue(SectionSurvey.connectedBend(rail, shape, rail.offset(0, 0, 1)));
    assertTrue(SectionSurvey.connectedBend(rail, shape, rail.offset(1, 0, 0)));
    assertFalse(SectionSurvey.connectedBend(rail, shape, rail.offset(0, 0, -1)));
    assertFalse(SectionSurvey.connectedBend(rail, shape, rail.offset(1, 0, 1)));
    assertFalse(SectionSurvey.connectedBend(rail, shape, rail.offset(1, 1, 0)));
    assertFalse(SectionSurvey.connectedBend(rail, Rail.Shape.EAST_WEST, rail.offset(1, 0, 0)));
  }

  @Test
  void unloadedAnchorDoesNotCauseWorldRead() {
    var survey = new SectionSurvey(world, graph, plan);
    assertTrue(
        assertThrows(IllegalArgumentException.class, () -> survey.tick(budget))
            .getMessage()
            .startsWith("unloaded"));
    verify(world, never()).getBlockAt(anyInt(), anyInt(), anyInt());
    assertThrows(IllegalStateException.class, survey::result);
  }

  @Test
  void loadedSignAtChunkEdgeCannotStartUncheckedTrainCartsLookup() {
    when(world.isChunkLoaded(0, 0)).thenReturn(true);
    var survey = new SectionSurvey(world, graph, plan);
    assertThrows(IllegalArgumentException.class, () -> survey.tick(budget));
    verify(world, never()).getBlockAt(anyInt(), anyInt(), anyInt());
  }

  @Test
  void continuousSignColumnsCannotReachAnUnloadedChunk() {
    when(world.isChunkLoaded(anyInt(), anyInt()))
        .thenAnswer(call -> call.<Integer>getArgument(0) < 1);
    var post = mock(org.bukkit.block.data.type.Sign.class);
    var block = mock(Block.class);
    when(block.getBlockData()).thenReturn(post);
    var air = mock(Block.class);
    when(world.getBlockAt(anyInt(), anyInt(), anyInt()))
        .thenAnswer(
            call ->
                call.<Integer>getArgument(0) >= 0 && call.<Integer>getArgument(2) == 0
                    ? block
                    : air);
    var survey = new SectionSurvey(world, graph, plan);
    assertTrue(
        assertThrows(
                IllegalArgumentException.class,
                () -> survey.guardColumns(new RailBlockPos(0, 63, 0), (candidate, face) -> false))
            .getMessage()
            .startsWith("unloaded"));
    verify(world, never()).getBlockAt(eq(16), anyInt(), anyInt());
  }

  @Test
  void followsBothDirectionsAndRejectsAChangedTrack() {
    survey(Set.of());
  }

  @Test
  void tccUsesTheSameSurveyAndReverseCheck() {
    survey(Set.of(0, 1, 2));
  }

  @Test
  void mixedRailCannotContinueEvenWhenItsCoordinatesMatch() {
    assertTrue(
        assertThrows(IllegalArgumentException.class, () -> survey(Set.of(1)))
            .getMessage()
            .startsWith("mixed"));
  }

  @Test
  void bothRailTypesRetainMeasuredIntermediateEnds() {
    survey(Set.of(), true);
    survey(Set.of(0, 1, 2), true);
  }

  private void survey(Set<Integer> tcc) {
    survey(tcc, false);
  }

  private void survey(Set<Integer> tcc, boolean split) {
    var data = mock(Rail.class);
    when(data.getShape()).thenReturn(Rail.Shape.EAST_WEST);
    when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
    when(world.getMaxHeight()).thenReturn(320);
    Block air = mock(Block.class);
    when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenReturn(air);
    Map<RailFootprintCell, String> cells = new HashMap<>();
    RailPiece[] pieces = new RailPiece[3];
    for (int x = 0; x < 3; x++) {
      Block block = mock(Block.class);
      when(block.getWorld()).thenReturn(world);
      when(block.getX()).thenReturn(x);
      when(block.getY()).thenReturn(64);
      when(block.getBlockData()).thenReturn(data);
      when(world.getBlockAt(x, 64, 0)).thenReturn(block);
      pieces[x] = mock(RailPiece.class);
      when(pieces[x].block()).thenReturn(block);
      when(pieces[x].world()).thenReturn(world);

      if (tcc.contains(x)) {
        var type = mock(CoasterRailType.class);
        var node = mock(TrackNode.class);
        when(node.getPosition())
            .thenReturn(new Vector(x + (split && x == 1 ? 0.25 : 0.5), 64.5, 0.5));
        when(type.getNodes(block)).thenReturn(List.of(node));
        when(pieces[x].type()).thenReturn(type);
      }
      cells.put(new RailFootprintCell(x, 64, 0), tcc.contains(x) ? "tcc" : "no-tcc-v1");
    }
    var middle =
        new SignRailNode(
            NodeId.of("M"),
            NodeType.AUTO_BLOCK,
            new Vector(1, 64, 0),
            Optional.empty(),
            Optional.empty());
    var first = EdgeId.undirected(a.id(), middle.id());
    var second = EdgeId.undirected(middle.id(), b.id());
    var selection =
        split
            ? new SectionPlan(List.of(a, middle, b), List.of(first, second), Map.of(), Set.of(), 2)
            : plan;
    var geometry = new RailTrackGeometry(cells);
    when(graph.trackGeometry())
        .thenReturn(split ? Map.of(first, geometry, second, geometry) : Map.of(edge, geometry));
    var path = RailPath.create(new Vector(0, 0.5, 0.5), new Vector(1, 0.5, 0.5));
    var state = new RailState();
    state.setRailPiece(pieces[0]);
    state.position().setLocation(new Location(world, 0.5, 64.5, 0.5));
    state.position().setMotion(new Vector(-1, 0, 0));
    try (var access =
            mockConstruction(
                TrainCartsRailBlockAccess.class,
                (lookup, context) -> {
                  when(lookup.findNodeRailAnchors(any(), any(), anyInt()))
                      .thenAnswer(i -> Set.of(i.<RailBlockPos>getArgument(0)));
                  when(lookup.uniqueRailAtPosition(any()))
                      .thenAnswer(i -> Optional.of(i.<RailBlockPos>getArgument(0)));
                });
        var signs = mockStatic(com.bergerkiller.bukkit.tc.rails.RailLookup.class);
        var rails = mockStatic(RailPiece.class);
        var states = mockStatic(RailState.class);
        var walkers =
            mockConstruction(
                TrackWalkingPoint.class,
                (walker, context) -> {
                  var field = TrackWalkingPoint.class.getField("state");
                  assertTrue(field.trySetAccessible());
                  RailState current = (RailState) context.arguments().getFirst();
                  assertEquals(
                      current.position().motX > 0
                          ? org.bukkit.block.BlockFace.EAST
                          : org.bukkit.block.BlockFace.WEST,
                      current.enterFace());
                  field.set(walker, current);
                  walker.currentRailPath = path;
                  when(walker.moveFull())
                      .thenAnswer(
                          i -> {
                            int dir = current.position().motX > 0 ? 1 : -1;
                            int next = current.railBlock().getX() + dir;
                            if (next < 0 || next >= 3) {
                              return false;
                            }
                            path.move(current, 2);
                            current.setRailPiece(pieces[next]);
                            return true;
                          });
                })) {
      signs
          .when(() -> com.bergerkiller.bukkit.tc.rails.RailLookup.discoverSignsAtRailPiece(any()))
          .thenReturn(new TrackedSign[0]);
      for (var piece : pieces) {
        Block at = piece.block();
        rails.when(() -> RailPiece.create(at)).thenReturn(piece);
      }
      states.when(() -> RailState.getSpawnState(pieces[0])).thenReturn(state);
      var survey = new SectionSurvey(world, graph, selection);
      for (int i = 0; i < 20 && !survey.tick(budget); i++) {
        assertThrows(IllegalStateException.class, survey::result);
      }
      assertEquals(2, survey.result().length(), 1e-8);
      if (split) {
        assertEquals(tcc.isEmpty() ? 1.0 : 0.75, survey.measuredEnds().get(first), 1e-8);
        assertEquals(2, survey.measuredEnds().get(second), 1e-8);
      } else {
        assertEquals(2, survey.measuredEnds().get(edge), 1e-8);
      }
      assertEquals(3, walkers.constructed().size());
      assertEquals(1, access.constructed().size());
      assertEquals(-1, state.position().motX, 1e-8);
      assertEquals(tcc.contains(0), survey.result().tcc());
      if (survey.result().tcc()) {
        return;
      }
      assertThrows(
          TrainObservations.BudgetExceeded.class,
          () -> survey.recheck(new TrainObservations.Budget(0, () -> 2_000_000)));
      survey.recheck(budget);
      var portal = mock(TrackedSign.class);
      var header = mock(com.bergerkiller.bukkit.tc.SignActionHeader.class);
      when(header.getModeText()).thenReturn("portal");
      when(portal.getHeader()).thenReturn(header);
      signs
          .when(
              () -> com.bergerkiller.bukkit.tc.rails.RailLookup.discoverSignsAtRailPiece(pieces[1]))
          .thenReturn(new TrackedSign[] {portal});
      assertTrue(
          assertThrows(IllegalArgumentException.class, () -> survey.recheck(budget))
              .getMessage()
              .startsWith("portal"));
      signs
          .when(
              () -> com.bergerkiller.bukkit.tc.rails.RailLookup.discoverSignsAtRailPiece(pieces[1]))
          .thenReturn(new TrackedSign[] {null});
      assertTrue(
          assertThrows(IllegalArgumentException.class, () -> survey.recheck(budget))
              .getMessage()
              .startsWith("signs"));
      when(data.getShape()).thenReturn(Rail.Shape.NORTH_SOUTH);
      assertTrue(
          assertThrows(IllegalArgumentException.class, () -> survey.recheck(budget))
              .getMessage()
              .startsWith("changed"));
    }
  }
}
