package org.fetarute.fetaruteTCAddon.inspector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

/** 作业单：抽点两侧都有、毛病只在单上、声音对应处置、结算口径。 */
class WorkOrderTest {

  private static InspectorWorld.Spot spot(double x, double z) {
    return new InspectorWorld.Spot("w", x, 64.0, z);
  }

  /** 3 节车，每节 10 格，朝 +X。 */
  private static InspectorWorld.Train train() {
    List<InspectorWorld.Car> cars = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      double x = -10.0 * i;
      cars.add(new InspectorWorld.Car(spot(x, 0.0), spot(x + 3.85, 0.0), spot(x - 3.85, 0.0)));
    }
    return new InspectorWorld.Train("T", spot(5.0, 0.0), 1.0, 0.0, cars);
  }

  private static InspectionPoint point(InspectionPoint.Kind kind) {
    return new InspectionPoint(kind, 0, true, spot(0.0, 0.0), 0, -1.7);
  }

  @Test
  void threeCarTrainHasTwentyTwoPointsOnBothSides() {
    List<InspectionPoint> pool = InspectionPoint.layout(train(), InspectorConfig.defaults());

    assertEquals(22, pool.size());
    assertEquals(11, pool.stream().filter(InspectionPoint::left).count());
    assertEquals(
        12, pool.stream().filter(point -> point.kind() == InspectionPoint.Kind.BOGIE).count());
    assertEquals(
        6, pool.stream().filter(point -> point.kind() == InspectionPoint.Kind.UNDERFRAME).count());
    assertEquals(
        4, pool.stream().filter(point -> point.kind() == InspectionPoint.Kind.COUPLER).count());
    pool.forEach(point -> assertEquals(1.7, Math.abs(point.spot().z()), 1e-9));
  }

  @Test
  void displacedBogieAndCouplerCannotShareAHitbox() {
    var cars =
        List.of(
            new InspectorWorld.Car(spot(0, 0), spot(1.95, 0), spot(-5.75, 0)),
            new InspectorWorld.Car(spot(-10, 0), spot(-6.15, 0), spot(-13.85, 0)));
    var train = new InspectorWorld.Train("T", spot(5, 0), 1, 0, cars);
    var pool = InspectionPoint.layout(train, InspectorConfig.defaults());
    for (int i = 0; i < pool.size(); i++) {
      var a = pool.get(i).spot();
      for (int k = 0; k < i; k++) {
        var b = pool.get(k).spot();
        assertTrue(Math.abs(a.x() - b.x()) > 1 || Math.abs(a.z() - b.z()) > 1);
      }
    }
    assertEquals(10, pool.size());
    assertEquals(
        List.of(KnockSound.NORMAL, KnockSound.LOOSE, KnockSound.DAMAGED),
        WorkOrder.lesson(pool, 8, 3).entries().stream().map(WorkOrder.Entry::sound).toList());
  }

  @Test
  void missingWheelPositionsLeaveOneTargetPerSide() {
    var center = spot(0, 0);
    var train =
        new InspectorWorld.Train(
            "T", center, 1, 0, List.of(new InspectorWorld.Car(center, center, center)));
    assertEquals(2, InspectionPoint.layout(train, InspectorConfig.defaults()).size());
  }

  @Test
  void leftIsLeftOfTravel() {
    // 朝 +X 走，左手边是 -Z（Minecraft 的 z 轴向南）
    assertTrue(
        InspectionPoint.layout(train(), InspectorConfig.defaults()).stream()
            .filter(InspectionPoint::left)
            .allMatch(point -> point.spot().z() < 0.0));
  }

  @Test
  void drawnOrderHasBothSidesAndTheWantedCount() {
    List<InspectionPoint> pool = InspectionPoint.layout(train(), InspectorConfig.defaults());
    for (long seed = 0; seed < 200; seed++) {
      WorkOrder order = WorkOrder.draw(pool, 8, 0.0, 0.0, new SplittableRandom(seed));
      assertEquals(8, order.size());
      assertTrue(order.entries().stream().anyMatch(entry -> entry.point().left()));
      assertTrue(order.entries().stream().anyMatch(entry -> !entry.point().left()));
      assertEquals(
          8, order.entries().stream().map(WorkOrder.Entry::point).distinct().count(), "不重复");
    }
  }

  @Test
  void faultsAreOnTheOrderAndFitThePoint() {
    List<InspectionPoint> pool = InspectionPoint.layout(train(), InspectorConfig.defaults());
    int faulty = 0;
    for (long seed = 0; seed < 500; seed++) {
      WorkOrder order = WorkOrder.draw(pool, 8, 1.0, 0.5, new SplittableRandom(seed));
      long faults = order.entries().stream().filter(entry -> entry.fault().isPresent()).count();
      assertEquals(1, faults);
      faulty += (int) faults;
      order.entries().stream()
          .filter(entry -> entry.fault().isPresent())
          .forEach(entry -> assertEquals(entry.fault().get().kind(), entry.point().kind()));
    }
    assertEquals(500, faulty);
  }

  @Test
  void noFaultsAtZeroRate() {
    WorkOrder order =
        WorkOrder.draw(
            InspectionPoint.layout(train(), InspectorConfig.defaults()),
            8,
            0.0,
            1.0,
            new SplittableRandom(1L));
    assertTrue(order.entries().stream().allMatch(entry -> entry.fault().isEmpty()));
  }

  @Test
  void soundTellsTheTreatment() {
    assertEquals(KnockSound.LOOSE, Fault.LOOSE_BOLT.sound());
    assertEquals(KnockSound.LOOSE, Fault.AIR_LEAK.sound());
    assertEquals(KnockSound.LOOSE, Fault.LOOSE_EQUIPMENT.sound());
    assertEquals(KnockSound.DAMAGED, Fault.WHEEL_FLAT.sound());
    assertEquals(KnockSound.DAMAGED, Fault.COUPLER_DEFECT.sound());
  }

  private static WorkOrder order(Optional<Fault> fault) {
    return WorkOrder.of(List.of(point(InspectionPoint.Kind.BOGIE)), List.of(fault));
  }

  @Test
  void rightTreatmentCountsAsHandled() {
    WorkOrder minor = order(Optional.of(Fault.LOOSE_BOLT));
    minor.knock(0);
    assertTrue(minor.treat(0, WorkOrder.Treatment.LOCAL));
    assertEquals(new WorkOrder.Tally(1, 1, 0, 0, 0, 0), minor.tally(false));

    WorkOrder general = order(Optional.of(Fault.WHEEL_FLAT));
    general.knock(0);
    assertTrue(general.treat(0, WorkOrder.Treatment.REPAIR));
    assertEquals(new WorkOrder.Tally(1, 0, 1, 0, 0, 0), general.tally(false));
  }

  @Test
  void passingAFaultOrUnderTreatingIsMissed() {
    WorkOrder passed = order(Optional.of(Fault.LOOSE_BOLT));
    passed.knock(0);
    assertEquals(new WorkOrder.Tally(1, 0, 0, 0, 1, 0), passed.tally(false));

    WorkOrder under = order(Optional.of(Fault.WHEEL_FLAT));
    under.knock(0);
    under.treat(0, WorkOrder.Treatment.LOCAL);
    assertEquals(new WorkOrder.Tally(1, 0, 0, 0, 1, 0), under.tally(false));
  }

  @Test
  void treatingAGoodPointOrOverTreatingIsFalseCall() {
    WorkOrder good = order(Optional.empty());
    good.knock(0);
    good.treat(0, WorkOrder.Treatment.LOCAL);
    assertEquals(new WorkOrder.Tally(1, 0, 0, 0, 0, 1), good.tally(false));

    WorkOrder over = order(Optional.of(Fault.LOOSE_BOLT));
    over.knock(0);
    over.treat(0, WorkOrder.Treatment.REPAIR);
    assertEquals(new WorkOrder.Tally(1, 0, 0, 0, 0, 1), over.tally(false));
  }

  @Test
  void skippedPointIsMissedUnlessTimedOut() {
    WorkOrder clean = order(Optional.empty());
    assertEquals(new WorkOrder.Tally(0, 0, 0, 1, 0, 0), clean.tally(false));
    assertEquals(new WorkOrder.Tally(0, 0, 0, 0, 0, 0), clean.tally(true));

    WorkOrder faulty = order(Optional.of(Fault.WHEEL_FLAT));
    assertEquals(new WorkOrder.Tally(0, 0, 0, 1, 1, 0), faulty.tally(false));
    assertEquals(new WorkOrder.Tally(0, 0, 0, 0, 0, 0), faulty.tally(true));
  }

  @Test
  void verdictsAgreeWithTheTally() {
    List<Optional<Fault>> faults =
        List.of(
            Optional.empty(),
            Optional.of(Fault.LOOSE_BOLT),
            Optional.of(Fault.WHEEL_FLAT),
            Optional.of(Fault.LOOSE_BOLT),
            Optional.empty(),
            Optional.of(Fault.WHEEL_FLAT),
            Optional.empty());
    List<InspectionPoint> points = new ArrayList<>();
    faults.forEach(fault -> points.add(point(InspectionPoint.Kind.BOGIE)));
    WorkOrder order = WorkOrder.of(points, faults);
    // 0 好点没处置、1 轻微就地处理、2 一般只就地处理、3 轻微送扣修、4 好点就地处理、5 一般没敲、6 好点没敲
    for (int i = 0; i <= 4; i++) {
      order.knock(i);
    }
    order.treat(1, WorkOrder.Treatment.LOCAL);
    order.treat(2, WorkOrder.Treatment.LOCAL);
    order.treat(3, WorkOrder.Treatment.REPAIR);
    order.treat(4, WorkOrder.Treatment.LOCAL);

    assertEquals(
        List.of(
            WorkOrder.Verdict.RIGHT,
            WorkOrder.Verdict.RIGHT,
            WorkOrder.Verdict.MISSED_FAULT,
            WorkOrder.Verdict.FALSE_CALL,
            WorkOrder.Verdict.FALSE_CALL,
            WorkOrder.Verdict.MISSED_FAULT,
            WorkOrder.Verdict.SKIPPED),
        order.verdicts(false));
    WorkOrder.Tally tally = order.tally(false);
    List<WorkOrder.Verdict> verdicts = order.verdicts(false);
    assertEquals(
        tally.missedFaults(),
        verdicts.stream().filter(v -> v == WorkOrder.Verdict.MISSED_FAULT).count());
    assertEquals(
        tally.falseCalls(),
        verdicts.stream().filter(v -> v == WorkOrder.Verdict.FALSE_CALL).count());
    assertEquals(
        List.of(
            WorkOrder.Verdict.RIGHT,
            WorkOrder.Verdict.RIGHT,
            WorkOrder.Verdict.MISSED_FAULT,
            WorkOrder.Verdict.FALSE_CALL,
            WorkOrder.Verdict.FALSE_CALL,
            WorkOrder.Verdict.SKIPPED,
            WorkOrder.Verdict.SKIPPED),
        order.verdicts(true),
        "代撤时没敲的点一律算没敲，不计漏判");
  }

  @Test
  void cannotTreatBeforeKnockingOrTwice() {
    WorkOrder order = order(Optional.of(Fault.LOOSE_BOLT));
    assertFalse(order.treat(0, WorkOrder.Treatment.LOCAL));
    order.knock(0);
    assertTrue(order.treat(0, WorkOrder.Treatment.LOCAL));
    assertFalse(order.treat(0, WorkOrder.Treatment.REPAIR));
    assertEquals(WorkOrder.Treatment.LOCAL, order.entries().get(0).treatment());
  }

  private static OptionalInt sight(
      List<InspectorWorld.Spot> spots, InspectorWorld.PlayerSpot player, InspectorConfig settings) {
    var points =
        spots.stream()
            .map(spot -> new InspectionPoint(InspectionPoint.Kind.BOGIE, 0, true, spot, 0, -1.7))
            .toList();
    return WorkOrder.inSight(points, player, settings, OptionalInt.empty());
  }

  @Test
  void sightPrefersTheCrosshairThenTheNearestAlignedPoint() {
    var eye = spot(0.0, 0.0);
    var player = new InspectorWorld.PlayerSpot("P", eye, eye, 1.0, 0.0, 0.0, true);
    var settings = InspectorConfig.defaults();
    var near = spot(1.5, 0.7);
    var aligned = spot(3.0, 0.0);
    assertEquals(OptionalInt.of(1), sight(List.of(near, aligned), player, settings));
    assertEquals(
        OptionalInt.of(1),
        sight(List.of(aligned, spot(1.5, 1e-6)), player, settings),
        "同向时不因舍入跳到远点");
    assertEquals(OptionalInt.of(1), sight(List.of(aligned, spot(1.5, 0.0)), player, settings));
    assertEquals(
        OptionalInt.empty(),
        sight(List.of(spot(-1.0, 0.0), spot(0.0, 2.0), spot(4.1, 0.5)), player, settings));
  }

  @Test
  void eachSideCanBeInspectedFromItsWalkwayAtDifferentAngles() {
    var settings = InspectorConfig.defaults();
    var points = InspectionPoint.layout(train(), settings);
    for (int i = 0; i < points.size(); i++) {
      var target = points.get(i);
      var spot = target.spot();
      // 用全部 22 个候选点同时在场的密度，覆盖左右走道、斜视和直视。
      for (int x = -4; x <= 4; x++) {
        for (int z = 2; z <= 8; z++) {
          double dx = x * 0.5;
          double dz = (target.left() ? 0.5 : -0.5) * z;
          double dy = spot.y() - 66.56;
          var eye = new InspectorWorld.Spot("w", spot.x() - dx, 66.56, spot.z() - dz);
          double distance = eye.distance(spot);
          var player =
              new InspectorWorld.PlayerSpot(
                  "P", eye, eye, dx / distance, dy / distance, dz / distance, true);
          assertTrue(target.reachableFrom(eye, settings));
          assertEquals(
              OptionalInt.of(i), WorkOrder.inSight(points, player, settings, OptionalInt.empty()));
        }
      }
    }
  }

  @Test
  void nearGlowWinsWhenAnotherIsBehindIt() {
    var eye = spot(0, 0);
    var player = new InspectorWorld.PlayerSpot("P", eye, eye, 1, 0, 0, true);
    assertEquals(
        OptionalInt.of(1),
        sight(List.of(spot(6, 0), spot(2, 0.1)), player, InspectorConfig.defaults()));
  }

  @Test
  void reachUsesTheConfiguredInteractionBoxIncludingLowPoints() {
    var eye = spot(0.0, 0.0);
    var settings = InspectorConfig.defaults();
    var low = new InspectorWorld.Spot("w", 3.05, 62.04, 0.0);
    assertTrue(eye.distance(low) > 3.5);
    assertTrue(InspectionPoint.withinReach(eye, low, settings));
    assertTrue(InspectionPoint.withinReach(eye, spot(4.0, 0.0), settings));
    assertFalse(InspectionPoint.withinReach(eye, spot(4.01, 0.0), settings));
    assertFalse(
        InspectionPoint.withinReach(eye, new InspectorWorld.Spot("other", 0, 64, 0), settings));
  }
}
