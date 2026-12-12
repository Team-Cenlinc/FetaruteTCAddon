package org.fetarute.fetaruteTCAddon.dispatcher.runtime.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.when;

import com.bergerkiller.bukkit.tc.controller.components.RailPath;
import com.bergerkiller.bukkit.tc.controller.components.RailPiece;
import com.bergerkiller.bukkit.tc.controller.components.RailState;
import com.bergerkiller.bukkit.tc.rails.logic.RailLogic;
import com.bergerkiller.bukkit.tc.rails.type.RailType;
import com.bergerkiller.bukkit.tc.utils.TrackWalkingPoint;
import java.util.OptionalDouble;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.util.Vector;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.explore.RailBlockPos;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;

/**
 * 用真实的 RailState/RailPath 走：只替换 TrainCarts 换段的那一步。
 *
 * <p>两段直线轨道：A 的轨道方块在 x=0，路径从 x=0 到 x=10；B 的轨道方块在 x=10，路径从 x=10 到 x=30。锚点方块在 x=20：入口 x=20
 * 是停车目标，越点判定线在出口 x=21，目标在判定线之前。
 */
class AlongTrackDistanceTrackPiecesTest {

  private static final RailPath PATH_A =
      RailPath.create(new Vector(0, 0.5, 0.5), new Vector(10, 0.5, 0.5));
  private static final RailPath PATH_B =
      RailPath.create(new Vector(0, 0.5, 0.5), new Vector(20, 0.5, 0.5));
  private static final RailBlockPos RAIL_B = new RailBlockPos(10, 64, 0);
  private static final AlongTrackDistance.Target ANCHOR =
      new AlongTrackDistance.Target(new UUID(0L, 2L), true, new RailBlockPos(20, 64, 0));

  private final World world = mock(World.class);
  private final AlongTrackDistance.TimedCache<AlongTrackDistance.TailKey, Double> tails =
      new AlongTrackDistance.TimedCache<>(new AtomicLong()::get);

  private OptionalDouble measureFrom(RailState head, RailState entryOfB) throws Exception {
    return measureFrom(head, entryOfB, ANCHOR);
  }

  private OptionalDouble measureFrom(
      RailState head, RailState entryOfB, AlongTrackDistance.Target target) throws Exception {
    try (MockedConstruction<TrackWalkingPoint> walkers =
        mockConstruction(
            TrackWalkingPoint.class,
            (walker, context) -> {
              RailState state = (RailState) context.arguments().get(0);
              var field = TrackWalkingPoint.class.getField("state");
              assertTrue(field.trySetAccessible());
              field.set(walker, state);
              walker.currentRailPath = state.railBlock().getX() == 0 ? PATH_A : PATH_B;
              when(walker.moveFull())
                  .thenAnswer(
                      ignored -> {
                        if (state.railBlock().getX() != 0) {
                          return false;
                        }
                        walker.movedTotal += walker.currentRailPath.move(state, Double.MAX_VALUE);
                        state.setTo(entryOfB);
                        walker.currentRailPath = PATH_B;
                        return true;
                      });
            })) {
      return AlongTrackDistance.measure(
          new AlongTrackDistance.TrackPieces(head, target), target, RAIL_B, 1000.0, tails);
    }
  }

  @Test
  void namedNodeAddsOnlyTheFinalPieceEvenWithAnAccumulatingWalker() throws Exception {
    when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
    var target = new AlongTrackDistance.Target(ANCHOR.world(), false, RAIL_B);
    try (var alignment = org.mockito.Mockito.mockStatic(StopAlignment.class)) {
      alignment
          .when(() -> StopAlignment.walkToNodeOnRail(any(), any()))
          .thenAnswer(
              call -> {
                TrackWalkingPoint walker = call.getArgument(0);
                walker.movedTotal += 4;
                return true;
              });
      assertEquals(
          11, measureFrom(state(PATH_A, 0, 3), state(PATH_B, 10, 10), target).orElseThrow(), 1e-6);
    }
  }

  @Test
  void itWalksIntoTheAnchorPieceAndMeasuresToTheAnchorEntry() throws Exception {
    when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
    OptionalDouble distance = measureFrom(state(PATH_A, 0, 3.0), state(PATH_B, 10, 10.0));
    assertEquals(7.0 + 10.0, distance.getAsDouble(), 1.0e-6);
  }

  @Test
  void onTheAnchorPieceItMeasuresOnThePiece() throws Exception {
    when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
    OptionalDouble distance = measureFrom(state(PATH_B, 10, 12.0), state(PATH_B, 10, 10.0));
    assertEquals(8.0, distance.getAsDouble(), 1.0e-6);
  }

  /** 车头已进锚点方块、检测器还没判越过：已到停车点，按 0 算（挪的那一小步不计）。 */
  @Test
  void insideTheAnchorCellItIsAlreadyThere() throws Exception {
    when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
    OptionalDouble distance = measureFrom(state(PATH_B, 10, 20.5), state(PATH_B, 10, 10.0));
    assertEquals(0.0, distance.getAsDouble(), AlongTrackDistance.LOCATE_NUDGE_BLOCKS + 1.0e-9);
  }

  @Test
  void aGapBetweenPiecesIsNotMeasuredAcross() throws Exception {
    when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
    assertTrue(measureFrom(state(PATH_A, 0, 3.0), state(PATH_B, 10, 10.5)).isEmpty());
  }

  @Test
  void itDoesNotWalkIntoAnUnloadedChunk() throws Exception {
    when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(false);
    assertTrue(measureFrom(state(PATH_A, 0, 3.0), state(PATH_B, 10, 10.0)).isEmpty());
  }

  /** 服务端无关的真实 TC 状态；路径移动与克隆都走 TC 的生产代码。 */
  private RailState state(RailPath path, int railX, double x) {
    Block block = mock(Block.class);
    when(block.getX()).thenReturn(railX);
    when(block.getY()).thenReturn(64);
    when(block.getWorld()).thenReturn(world);
    RailLogic logic = mock(RailLogic.class);
    when(logic.getPath()).thenReturn(path);
    RailType type = mock(RailType.class);
    when(type.getLogic(any(RailState.class))).thenReturn(logic);
    RailPiece piece = mock(RailPiece.class);
    when(piece.block()).thenReturn(block);
    when(piece.world()).thenReturn(world);
    when(piece.type()).thenReturn(type);
    RailState state = new RailState();
    state.setRailPiece(piece);
    state.position().setLocation(new Location(world, x, 64.5, 0.5));
    state.position().setMotion(new Vector(1, 0, 0));
    return state;
  }
}
