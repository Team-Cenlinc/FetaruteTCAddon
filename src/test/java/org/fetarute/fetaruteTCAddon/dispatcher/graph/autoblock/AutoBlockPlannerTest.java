package org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Random;
import java.util.Set;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockPlanner.AnchorCheck;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockPlanner.Cut;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockPlanner.Piece;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.autoblock.AutoBlockPlanner.Plan;
import org.junit.jupiter.api.Test;

/** 自动闭塞点选位：等分目标、就近挪进合格段、现场不行就逐格换位置、两端与相邻点留最小间距、子区间长度总和守恒、少切说得出原因。 */
class AutoBlockPlannerTest {

  private static final AutoBlockSettings SPACING_128 = new AutoBlockSettings(true, 128);
  private static final double EPSILON = 1.0e-9;

  @Test
  void noCutWhenLengthDoesNotExceedSpacing() {
    List<Piece> pieces = uniformPieces(128, 10);

    assertTrue(AutoBlockPlanner.plan(pieces, 128, SPACING_128).isEmpty());
    assertTrue(AutoBlockPlanner.plan(uniformPieces(100, 10), 100, SPACING_128).isEmpty());
  }

  @Test
  void noCutWhenDisabled() {
    AutoBlockSettings disabled = new AutoBlockSettings(false, 128);

    assertTrue(AutoBlockPlanner.plan(uniformPieces(300, 10), 300, disabled).isEmpty());
  }

  @Test
  void noCutWithFewerThanThreePieces() {
    List<Piece> pieces = List.of(new Piece(0, 150, true), new Piece(150, 300, true));

    assertTrue(AutoBlockPlanner.plan(pieces, 300, SPACING_128).isEmpty());
  }

  @Test
  void evenThreeWaySplitPlacesTwoCutsAtTheTargets() {
    List<Piece> pieces =
        List.of(
            new Piece(0, 5, false),
            new Piece(5, 95, true),
            new Piece(95, 105, true),
            new Piece(105, 195, true),
            new Piece(195, 205, true),
            new Piece(205, 295, true),
            new Piece(295, 300, false));

    List<Cut> cuts = AutoBlockPlanner.plan(pieces, 300, SPACING_128);

    assertEquals(List.of(new Cut(2, 100.0), new Cut(4, 200.0)), cuts);
  }

  @Test
  void evenSplitOverUniformPiecesStaysWithinHalfABlockOfTheTargets() {
    List<Cut> cuts = AutoBlockPlanner.plan(uniformPieces(300, 10), 300, SPACING_128);

    assertEquals(2, cuts.size());
    assertEquals(100.0, cuts.get(0).distance(), 0.5);
    assertEquals(200.0, cuts.get(1).distance(), 0.5);
  }

  @Test
  void cutShiftsToTheNearestEligiblePieceWithinHalfSpacing() {
    // 目标 100 附近只有 [60,70] 与 [120,140] 可放点，后者更近
    List<Piece> pieces =
        List.of(
            new Piece(0, 5, false),
            new Piece(5, 60, false),
            new Piece(60, 70, true),
            new Piece(70, 120, false),
            new Piece(120, 140, true),
            new Piece(140, 295, false),
            new Piece(295, 300, false));

    List<Cut> cuts = AutoBlockPlanner.plan(pieces, 300, SPACING_128);

    assertEquals(List.of(new Cut(4, 120.5)), cuts);
  }

  @Test
  void targetWithoutEligiblePieceInItsWindowIsSkipped() {
    // 目标 100 的窗口 [36,164] 内没有合格段；目标 200 落在 [170,230] 里
    List<Piece> pieces =
        List.of(
            new Piece(0, 5, false),
            new Piece(5, 170, false),
            new Piece(170, 230, true),
            new Piece(230, 295, false),
            new Piece(295, 300, false));

    List<Cut> cuts = AutoBlockPlanner.plan(pieces, 300, SPACING_128);

    assertEquals(List.of(new Cut(2, 200.0)), cuts);
  }

  @Test
  void firstAndLastPiecesAreNeverUsed() {
    List<Piece> pieces =
        List.of(new Piece(0, 140, true), new Piece(140, 160, false), new Piece(160, 300, true));

    assertTrue(AutoBlockPlanner.plan(pieces, 300, SPACING_128).isEmpty());
  }

  @Test
  void cutKeepsMinimumGapFromTheStart() {
    // 长度 129：目标 64.5，半窗口能伸到 0.5，但离起点不足 32 格的段不能用
    List<Piece> pieces =
        List.of(new Piece(0, 10, false), new Piece(10, 30, true), new Piece(30, 129, false));

    assertTrue(AutoBlockPlanner.plan(pieces, 129, SPACING_128).isEmpty());
  }

  @Test
  void cutKeepsMinimumGapFromTheEnd() {
    List<Piece> pieces =
        List.of(new Piece(0, 100, false), new Piece(100, 120, true), new Piece(120, 129, false));

    assertTrue(AutoBlockPlanner.plan(pieces, 129, SPACING_128).isEmpty());
  }

  @Test
  void cutKeepsMinimumGapFromThePreviousCut() {
    // 长度 260 切三段（目标约 86.7 / 173.3）：第一个点只能落在 135.5，第二个目标唯一的候选段 [150,160] 离它不足 32 格
    List<Piece> pieces =
        List.of(
            new Piece(0, 5, false),
            new Piece(5, 135, false),
            new Piece(135, 145, true),
            new Piece(145, 150, false),
            new Piece(150, 160, true),
            new Piece(160, 255, false),
            new Piece(255, 260, false));

    List<Cut> cuts = AutoBlockPlanner.plan(pieces, 260, SPACING_128);

    assertEquals(List.of(new Cut(2, 135.5)), cuts);
  }

  @Test
  void cutStaysAtLeastHalfABlockInsideItsPiece() {
    // 目标 100 正好落在两段交界：不能放在边界上
    List<Cut> boundary = AutoBlockPlanner.plan(uniformPieces(300, 10), 300, SPACING_128);
    Cut first = boundary.get(0);
    Piece piece = uniformPieces(300, 10).get(first.pieceIndex());
    assertTrue(first.distance() - piece.entryDistance() >= AutoBlockPlanner.PIECE_MARGIN_BLOCKS);
    assertTrue(piece.exitDistance() - first.distance() >= AutoBlockPlanner.PIECE_MARGIN_BLOCKS);

    // 不足一格的段放不下点
    List<Piece> tiny =
        List.of(
            new Piece(0, 99.8, false), new Piece(99.8, 100.6, true), new Piece(100.6, 300, false));
    assertTrue(AutoBlockPlanner.plan(tiny, 300, SPACING_128).isEmpty());

    // 恰好一格的段只能放在正中
    List<Piece> single =
        List.of(new Piece(0, 100, false), new Piece(100, 101, true), new Piece(101, 300, false));
    assertEquals(List.of(new Cut(1, 100.5)), AutoBlockPlanner.plan(single, 300, SPACING_128));
  }

  @Test
  void randomWalksAlwaysRespectEveryPlacementRule() {
    Random random = new Random(20261017L);
    int[] spacings = {32, 64, 128, 200};
    for (int trial = 0; trial < 500; trial++) {
      AutoBlockSettings settings = new AutoBlockSettings(true, spacings[trial % spacings.length]);
      int spacing = settings.spacingBlocks();
      double length = spacing + 1 + random.nextDouble() * spacing * 6;
      List<Piece> pieces = randomPieces(random, length);

      List<Cut> cuts = AutoBlockPlanner.plan(pieces, length, settings);

      assertTrue(cuts.size() <= (int) Math.ceil(length / spacing) - 1, "点数不超过等分数");
      double previous = 0.0;
      for (Cut cut : cuts) {
        assertTrue(cut.pieceIndex() >= 1 && cut.pieceIndex() <= pieces.size() - 2, "不用首尾段");
        Piece piece = pieces.get(cut.pieceIndex());
        assertTrue(piece.eligible(), "只用合格段");
        assertTrue(
            cut.distance() - piece.entryDistance()
                >= AutoBlockPlanner.PIECE_MARGIN_BLOCKS - EPSILON);
        assertTrue(
            piece.exitDistance() - cut.distance()
                >= AutoBlockPlanner.PIECE_MARGIN_BLOCKS - EPSILON);
        assertTrue(cut.distance() - previous >= settings.minGapBlocks() - EPSILON, "与前一点/起点留间距");
        previous = cut.distance();
      }
      assertTrue(
          length - previous >= settings.minGapBlocks() - EPSILON || cuts.isEmpty(), "离终点留间距");

      int lengthBlocks = (int) Math.round(length);
      List<Integer> segments =
          AutoBlockPlanner.segmentLengths(cuts.stream().map(Cut::distance).toList(), lengthBlocks);
      assertEquals(cuts.size() + 1, segments.size());
      assertEquals(lengthBlocks, segments.stream().mapToInt(Integer::intValue).sum());
      assertTrue(segments.stream().allMatch(segment -> segment >= 1));
    }
  }

  @Test
  void segmentLengthsRoundCumulativePositionsSoTheTotalIsExact() {
    assertEquals(
        List.of(100, 100, 100), AutoBlockPlanner.segmentLengths(List.of(99.5, 200.0), 300));
    assertEquals(List.of(33, 34, 33), AutoBlockPlanner.segmentLengths(List.of(33.4, 66.6), 100));
    assertEquals(List.of(42), AutoBlockPlanner.segmentLengths(List.of(), 42));
  }

  @Test
  void segmentLengthsKeepShortSegmentsAtLeastOneBlock() {
    assertEquals(List.of(1, 99), AutoBlockPlanner.segmentLengths(List.of(1.4), 100));
    assertEquals(List.of(99, 1), AutoBlockPlanner.segmentLengths(List.of(98.6), 100));
  }

  @Test
  void onePieceHoldsAtMostOneCut() {
    // 中间一整段 390 格的长轨道段：三个目标都落在它里面，只能放一个点。
    List<Piece> pieces =
        List.of(new Piece(0, 5, false), new Piece(5, 395, true), new Piece(395, 400, false));

    List<Cut> cuts = AutoBlockPlanner.plan(pieces, 400, SPACING_128);

    assertEquals(1, cuts.size());
    assertEquals(1, cuts.get(0).pieceIndex());
  }

  @Test
  void aRejectedPositionMovesBlockByBlockWithinThePiece() {
    // 目标 101 附近 3 格内的方块都有别的轨道穿过：往两侧逐格换，同样近时取前面的
    Plan plan =
        AutoBlockPlanner.plan(
            longCurveWithBareNode(),
            202,
            SPACING_128,
            rejectWithin(101, 3, AutoBlockShortfall.Reason.ANCHOR_AMBIGUOUS));

    assertEquals(List.of(new Cut(1, 97.5)), plan.cuts());
    assertFalse(plan.shortfall());
    assertTrue(plan.reasons().isEmpty());
  }

  @Test
  void aPieceRejectedEverywhereHandsTheTargetToTheNextPiece() {
    Plan plan =
        AutoBlockPlanner.plan(
            longCurveWithBareNode(),
            202,
            SPACING_128,
            (pieceIndex, distance) ->
                pieceIndex == 1
                    ? Optional.of(AutoBlockShortfall.Reason.ANCHOR_AMBIGUOUS)
                    : Optional.empty());

    assertEquals(List.of(new Cut(2, 120.5)), plan.cuts());
    assertFalse(plan.shortfall());
  }

  @Test
  void anUnplaceableTargetReportsEveryReasonInItsWindow() {
    List<Piece> pieces =
        List.of(
            blocked(0, 51, AutoBlockShortfall.Reason.SIGNED),
            blocked(51, 120, AutoBlockShortfall.Reason.SIGNED),
            blocked(120, 160, AutoBlockShortfall.Reason.JUNCTION),
            blocked(160, 202, AutoBlockShortfall.Reason.SIGNED));

    Plan plan = AutoBlockPlanner.plan(pieces, 202, SPACING_128, AnchorCheck.ACCEPT_ALL);

    assertTrue(plan.cuts().isEmpty());
    assertEquals(1, plan.wanted());
    assertTrue(plan.shortfall());
    assertEquals(
        Set.of(AutoBlockShortfall.Reason.SIGNED, AutoBlockShortfall.Reason.JUNCTION),
        plan.reasons());
    assertEquals(OptionalInt.of(1), plan.firstMissedPiece());
  }

  @Test
  void rejectedPositionsAreReportedWhenNoPositionWorks() {
    Plan plan =
        AutoBlockPlanner.plan(
            longCurveWithBareNode(),
            202,
            SPACING_128,
            (pieceIndex, distance) -> Optional.of(AutoBlockShortfall.Reason.ANCHOR_AMBIGUOUS));

    assertTrue(plan.cuts().isEmpty());
    assertEquals(Set.of(AutoBlockShortfall.Reason.ANCHOR_AMBIGUOUS), plan.reasons());
  }

  @Test
  void twoNodesJoinedByOneConnectionHaveNoInteriorTrack() {
    List<Piece> pieces =
        List.of(
            blocked(0, 101, AutoBlockShortfall.Reason.SIGNED),
            blocked(101, 202, AutoBlockShortfall.Reason.SIGNED));

    Plan plan = AutoBlockPlanner.plan(pieces, 202, SPACING_128, AnchorCheck.ACCEPT_ALL);

    assertEquals(1, plan.wanted());
    assertEquals(Set.of(AutoBlockShortfall.Reason.NO_INTERIOR_TRACK), plan.reasons());
    assertEquals(OptionalInt.of(1), plan.firstMissedPiece());
  }

  /** TCC 换段时 TC 会向前挪一个浮点刻度，连续一格的轨段仍能在中点设点。 */
  @Test
  void oneBlockTccPiecesKeepTheirMidpointsAfterSmallAdvance() {
    double step = 1.0 - Math.ulp(2048.0);
    var pieces = new ArrayList<Piece>();
    for (int i = 0; i < 512; i++) {
      pieces.add(new Piece(i * step, (i + 1) * step, true));
    }
    var plan = AutoBlockPlanner.plan(pieces, 512 * step, SPACING_128, AnchorCheck.ACCEPT_ALL);
    assertEquals(3, plan.cuts().size());
    for (Cut cut : plan.cuts()) {
      assertEquals((cut.pieceIndex() + 0.5) * step, cut.distance(), EPSILON);
    }
    var ambiguous =
        AutoBlockPlanner.plan(
            pieces,
            512 * step,
            SPACING_128,
            (index, position) -> Optional.of(AutoBlockShortfall.Reason.ANCHOR_AMBIGUOUS));
    assertTrue(ambiguous.cuts().isEmpty());
    assertTrue(ambiguous.reasons().contains(AutoBlockShortfall.Reason.ANCHOR_AMBIGUOUS));
  }

  /** 确实短于一格的轨段不能靠浮点容差放点。 */
  @Test
  void shortTccPieceStillRequiresBothMargins() {
    var pieces =
        List.of(
            new Piece(0, 99.5, false),
            new Piece(99.5, 100.499, true),
            new Piece(100.499, 200, false));
    var plan = AutoBlockPlanner.plan(pieces, 200, SPACING_128, AnchorCheck.ACCEPT_ALL);
    assertTrue(plan.cuts().isEmpty());
    assertEquals(Set.of(AutoBlockShortfall.Reason.NO_ROOM), plan.reasons());
  }

  /** 一格一段的平直轨只能在本格中心设点。现场碰到支线时在同一窗口另选。 */
  @Test
  void ordinaryRailsKeepLengthAndRetryOnlyNearbyAnchors() {
    var pieces = new ArrayList<Piece>();
    for (int i = 0; i < 3548; i++) {
      pieces.add(Piece.regular(i, i + 1.0 - 1.0e-6));
    }
    assertFalse(Piece.regular(0, Math.sqrt(0.5)).eligible());
    assertFalse(Piece.regular(0, Math.sqrt(2)).eligible());
    Plan plan =
        AutoBlockPlanner.plan(
            pieces,
            3548,
            SPACING_128,
            (index, pos) ->
                index == 126 ? Optional.of(AutoBlockShortfall.Reason.JUNCTION) : Optional.empty());
    assertEquals(27, plan.cuts().size());
    assertTrue(
        plan.cuts().stream()
            .allMatch(
                c ->
                    Math.abs(c.distance() - c.pieceIndex() - 0.5) < EPSILON
                        && c.pieceIndex() != 126));
    assertEquals(
        3548,
        AutoBlockPlanner.segmentLengths(plan.cuts().stream().map(Cut::distance).toList(), 3548)
            .stream()
            .mapToInt(Integer::intValue)
            .sum());
  }

  @Test
  void noUsableRailReportsShortfall() {
    var plan =
        AutoBlockPlanner.plan(
            uniformPieces(300, 1),
            300,
            SPACING_128,
            (index, pos) -> Optional.of(AutoBlockShortfall.Reason.UNSUPPORTED));
    assertEquals(2, plan.wanted());
    assertTrue(plan.shortfall());
    assertTrue(plan.reasons().contains(AutoBlockShortfall.Reason.UNSUPPORTED));
  }

  @Test
  void randomRejectionsNeverBreakThePlacementRules() {
    Random random = new Random(7331L);
    int[] spacings = {32, 64, 128, 200};
    for (int trial = 0; trial < 500; trial++) {
      AutoBlockSettings settings = new AutoBlockSettings(true, spacings[trial % spacings.length]);
      int spacing = settings.spacingBlocks();
      double length = spacing + 1 + random.nextDouble() * spacing * 6;
      List<Piece> pieces = randomPieces(random, length);
      int modulus = 2 + trial % 5;
      AnchorCheck check =
          (pieceIndex, distance) ->
              ((long) Math.floor(distance)) % modulus == 0
                  ? Optional.of(AutoBlockShortfall.Reason.ANCHOR_AMBIGUOUS)
                  : Optional.empty();

      Plan plan = AutoBlockPlanner.plan(pieces, length, settings, check);

      assertEquals((int) Math.ceil(length / spacing) - 1, plan.wanted());
      assertEquals(plan.cuts().size() < plan.wanted(), !plan.reasons().isEmpty(), "少切才有原因");
      Set<Integer> used = new java.util.HashSet<>();
      double previous = 0.0;
      for (Cut cut : plan.cuts()) {
        assertTrue(check.reject(cut.pieceIndex(), cut.distance()).isEmpty(), "只用核对通过的位置");
        assertTrue(used.add(cut.pieceIndex()), "一段一个点");
        assertTrue(pieces.get(cut.pieceIndex()).eligible(), "只用合格段");
        assertTrue(cut.distance() - previous >= settings.minGapBlocks() - EPSILON, "与前一点/起点留间距");
        previous = cut.distance();
      }
      assertTrue(
          length - previous >= settings.minGapBlocks() - EPSILON || plan.cuts().isEmpty(),
          "离终点留间距");
    }
  }

  /** 车站自己的段、一段长弯带一个光节点、一段长坡、车站自己的段。 */
  private static List<Piece> longCurveWithBareNode() {
    return List.of(
        blocked(0, 51, AutoBlockShortfall.Reason.SIGNED),
        new Piece(51, 120, true),
        new Piece(120, 160, true),
        blocked(160, 202, AutoBlockShortfall.Reason.SIGNED));
  }

  private static Piece blocked(double entry, double exit, AutoBlockShortfall.Reason reason) {
    return new Piece(entry, exit, Optional.of(reason));
  }

  private static AnchorCheck rejectWithin(
      double target, double radius, AutoBlockShortfall.Reason reason) {
    return (pieceIndex, distance) ->
        Math.abs(distance - target) < radius ? Optional.of(reason) : Optional.empty();
  }

  private static List<Piece> uniformPieces(double length, double pieceLength) {
    List<Piece> pieces = new ArrayList<>();
    for (double entry = 0.0; entry < length - EPSILON; entry += pieceLength) {
      pieces.add(new Piece(entry, Math.min(length, entry + pieceLength), true));
    }
    return pieces;
  }

  private static List<Piece> randomPieces(Random random, double length) {
    List<Piece> pieces = new ArrayList<>();
    double entry = 0.0;
    while (entry < length) {
      double exit = Math.min(length, entry + 0.3 + random.nextDouble() * 20.0);
      if (length - exit < 0.3) {
        exit = length;
      }
      pieces.add(new Piece(entry, exit, random.nextDouble() < 0.7));
      entry = exit;
    }
    while (pieces.size() < 3) {
      Piece last = pieces.remove(pieces.size() - 1);
      double middle = (last.entryDistance() + last.exitDistance()) / 2.0;
      pieces.add(new Piece(last.entryDistance(), middle, true));
      pieces.add(new Piece(middle, last.exitDistance(), true));
    }
    return pieces;
  }
}
