package org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * 每辆车都有有限的交路，并且一定回库——而且是沿着一条<b>具体的</b>回库线路回库。
 *
 * <p>这一组用例的对手是这样一种实现：只要下一班恰好接得上就继续复用。它在任何有限长度的测试里都"看起来没问题"，
 * 因为总能跑完；真正的问题是它<b>证明不了</b>终止性。因此这里刻意构造最有利于无限接班的场景—— 环线（终点即起点，任意两班都接得上）、班次密集、窗口很长——再断言边界仍然成立。
 *
 * <p>第二组用例守的是出库/回库途径：没有 CREATE 线路的起点开不了 duty，没有 RETURN 线路的终点收不了 duty， 排不进去的班次必须被如实上报而不是硬塞。
 */
class VehicleDutyPlannerTest {

  private static final UUID TIMETABLE = UUID.randomUUID();
  private static final String HUB = "OP:S:HUB:1";
  private static final String FAR = "OP:S:FAR:1";
  private static final String DEPOT = "OP:D:DEP:1";
  private static final UUID CREATE_ROUTE = id("CREATE");
  private static final UUID RETURN_ROUTE = id("RETURN");
  private static final int CREATE_RUN = 240;
  private static final int RETURN_RUN = 300;

  /** 环线 + 密集班次：每个 duty 仍必须被硬上限夹住，并以回库收尾。 */
  @Test
  void loopRouteCannotChainForever() {
    VehicleDutyPlanner.Limits limits = new VehicleDutyPlanner.Limits(4, 7200, 180);
    // 2000 趟环线车，每趟 600 秒，间隔 300 秒——每一趟的终点都正好是下一趟的起点。
    List<VehicleDutyPlanner.PlannedTrip> trips = loopTrips(2000, 300, 600);

    VehicleDutyPlanner.Result result = VehicleDutyPlanner.plan(TIMETABLE, trips, hubLegs(), limits);

    assertFalse(result.duties().isEmpty());
    for (VehicleDuty duty : result.duties()) {
      assertTrue(
          duty.tripCount() <= limits.maxTripsPerDuty(),
          () -> duty.dutyCode() + " 班次数 " + duty.tripCount() + " 越过上限");
      assertTrue(
          duty.plannedDurationSeconds() <= limits.maxDutyDurationSeconds(),
          () -> duty.dutyCode() + " 在线时长 " + duty.plannedDurationSeconds() + " 越过上限");
      assertFalse(duty.endDepotNodeId().isBlank(), () -> duty.dutyCode() + " 没有回库端点");
    }
    assertTrue(result.allDutiesReturnToStorage());
    assertTrue(result.unassigned().isEmpty(), "环线两端都有走行线路，不该有排不进去的班次");
    assertEquals(4, result.maxTripsInAnyDuty(), "上限就是 4，应当真的用满");
  }

  /** 车池：同池才能接班——多线联编时每条线一个车池，一辆车不跨线。位置、时间都接得上的两班，池不同就是两条交路。 */
  @Test
  void differentPoolsNeverShareADuty() {
    VehicleDutyPlanner.Limits limits = VehicleDutyPlanner.Limits.defaults();
    List<VehicleDutyPlanner.PlannedTrip> samePool =
        List.of(
            new VehicleDutyPlanner.PlannedTrip(
                id("T1"), null, "T1", HUB, HUB, 0, 600, false, false, "WS"),
            new VehicleDutyPlanner.PlannedTrip(
                id("T2"), null, "T2", HUB, HUB, 900, 600, false, false, "WS"));
    List<VehicleDutyPlanner.PlannedTrip> twoPools =
        List.of(
            new VehicleDutyPlanner.PlannedTrip(
                id("T1"), null, "T1", HUB, HUB, 0, 600, false, false, "WS"),
            new VehicleDutyPlanner.PlannedTrip(
                id("T2"), null, "T2", HUB, HUB, 900, 600, false, false, "MT"));

    assertEquals(
        1, VehicleDutyPlanner.plan(TIMETABLE, samePool, hubLegs(), limits).duties().size());
    VehicleDutyPlanner.Result split =
        VehicleDutyPlanner.plan(TIMETABLE, twoPools, hubLegs(), limits);
    assertEquals(2, split.duties().size());
    assertTrue(split.unassigned().isEmpty());
  }

  /**
   * 按车接续：被接那一班先在喂车 route 的车里挑。
   *
   * <p>HUB 上停着两辆车：B（980 秒就绪）与 F（1180 秒就绪），都赶得上 1200 秒的 X。按"最早就绪优先"X 会被 B 抢走，F 只能等下一班——
   * 开班时抢一次，之后每一辆都晚一个周期接上。 相位层声明 X 是给 F 的 route 排的，就该由 F 来接；B 照常回库。不声明时仍是最早就绪优先。
   */
  @Test
  void connectionFeederIsPreferredOverAnEarlierReadyVehicle() {
    VehicleDutyPlanner.Limits limits = new VehicleDutyPlanner.Limits(4, 7200, 180);
    UUID back = id("RB");
    UUID feeder = id("RF");
    UUID fed = id("RX");
    List<VehicleDutyPlanner.PlannedTrip> trips =
        List.of(
            new VehicleDutyPlanner.PlannedTrip(
                id("B1"), back, "B1", HUB, HUB, 200, 600, false, false, ""),
            new VehicleDutyPlanner.PlannedTrip(
                id("F1"), feeder, "F1", HUB, HUB, 400, 600, false, false, ""),
            new VehicleDutyPlanner.PlannedTrip(
                id("X1"), fed, "X1", HUB, HUB, 1200, 600, false, false, ""));

    VehicleDutyPlanner.Result fifo =
        VehicleDutyPlanner.plan(TIMETABLE, trips, hubLegs(), limits, Map.of(), Map.of());
    VehicleDutyPlanner.Result preferred =
        VehicleDutyPlanner.plan(
            TIMETABLE, trips, hubLegs(), limits, Map.of(), Map.of(fed, Set.of(feeder)));

    assertTrue(dutyHolding(fifo, "B1").tripIds().contains(id("X1")), "不声明接续：最早就绪的 B 接");
    VehicleDutyPlanner.Result both =
        VehicleDutyPlanner.plan(
            TIMETABLE, trips, hubLegs(), limits, Map.of(), Map.of(fed, Set.of(feeder, back)));
    assertTrue(dutyHolding(both, "X1").tripIds().contains(id("F1")), "都能回库且同为指定喂车时缩短占台");
    assertEquals(1, dutyHolding(both, "B1").tripCount());
    VehicleDuty withX = dutyHolding(preferred, "X1");
    assertTrue(withX.tripIds().contains(id("F1")), "声明接续：喂车 route 的 F 接");
    assertEquals(1, dutyHolding(preferred, "B1").tripCount(), "B 不再接班，照常回库");
  }

  private static VehicleDuty dutyHolding(VehicleDutyPlanner.Result result, String tripCode) {
    return result.duties().stream()
        .filter(duty -> duty.tripIds().contains(id(tripCode)))
        .findFirst()
        .orElseThrow();
  }

  /** 合格出库候选可按资源压力选择，不能仍然无条件使用走行最短的库。 */
  @Test
  void openingUsesTheSelectedFeasibleDepot() {
    UUID quiet = id("QUIET-CREATE");
    VehicleDutyPlanner.Leg shortLeg = new VehicleDutyPlanner.Leg(CREATE_ROUTE, "SHORT", DEPOT, 240);
    VehicleDutyPlanner.Leg quietLeg =
        new VehicleDutyPlanner.Leg(quiet, "QUIET", "OP:D:QUIET:1", 300);
    VehicleDutyPlanner.Legs legs =
        VehicleDutyPlanner.Legs.of(
            List.of(shortLeg, quietLeg),
            hubLegs().returnCandidates().get(HUB),
            Map.of(CREATE_ROUTE, HUB, quiet, HUB, RETURN_ROUTE, HUB));

    VehicleDutyPlanner.Result result =
        VehicleDutyPlanner.plan(
            TIMETABLE,
            loopTrips(1, 300, 600),
            legs,
            VehicleDutyPlanner.Limits.defaults(),
            Map.of(),
            Map.of(),
            (trip, candidates, limits) ->
                candidates.stream()
                    .filter(leg -> leg.routeId().equals(quiet))
                    .findFirst()
                    .orElseThrow());

    assertEquals(Optional.of(quiet), result.duties().get(0).createRouteId());
    assertEquals("OP:D:QUIET:1", result.duties().get(0).startDepotNodeId());
  }

  /** 出库候选的硬时长必须包含回原库的实际尾段，不能拿另一车库较短的 RETURN 来替代。 */
  @Test
  void depotPreferenceDoesNotUnderestimateItsReturnTail() {
    UUID quietCreate = id("QUIET-CREATE");
    UUID quietReturn = id("QUIET-RETURN");
    var shortLeg = new VehicleDutyPlanner.Leg(CREATE_ROUTE, "SHORT", DEPOT, 10);
    var quietLeg = new VehicleDutyPlanner.Leg(quietCreate, "QUIET", "OP:D:QUIET:1", 20);
    var legs =
        VehicleDutyPlanner.Legs.of(
            List.of(shortLeg, quietLeg),
            List.of(
                new VehicleDutyPlanner.Leg(RETURN_ROUTE, "SHORT-RETURN", DEPOT, 10),
                new VehicleDutyPlanner.Leg(quietReturn, "QUIET-RETURN", "OP:D:QUIET:1", 300)),
            Map.of(CREATE_ROUTE, HUB, quietCreate, HUB, RETURN_ROUTE, HUB, quietReturn, HUB));
    var result =
        VehicleDutyPlanner.plan(
            TIMETABLE,
            loopTrips(1, 300, 100),
            legs,
            new VehicleDutyPlanner.Limits(1, 200, TurnaroundTable.none()),
            Map.of(),
            Map.of(),
            (trip, candidates, limits) ->
                candidates.stream()
                    .filter(leg -> leg.equals(quietLeg))
                    .findFirst()
                    .orElse(candidates.get(0)));

    assertTrue(result.duties().get(0).plannedDurationSeconds() <= 200);
    assertEquals(Optional.of(CREATE_ROUTE), result.duties().get(0).createRouteId());
  }

  /** 每一趟车都恰好属于且只属于一个 duty：没有孤儿班次，也没有被两辆车同时承担的班次。 */
  @Test
  void everyTripBelongsToExactlyOneDuty() {
    List<VehicleDutyPlanner.PlannedTrip> trips = loopTrips(500, 300, 600);

    VehicleDutyPlanner.Result result =
        VehicleDutyPlanner.plan(TIMETABLE, trips, hubLegs(), VehicleDutyPlanner.Limits.defaults());

    Set<UUID> seen = new HashSet<>();
    int total = 0;
    for (VehicleDuty duty : result.duties()) {
      for (UUID tripId : duty.tripIds()) {
        assertTrue(seen.add(tripId), () -> "班次 " + tripId + " 被两个 duty 同时承担");
        total++;
      }
    }
    assertEquals(trips.size(), total, "有班次没有被任何 duty 承担");
  }

  /** duty 的两端是车库，而不是首末站；两端各挂一条具体的走行线路。 */
  @Test
  void dutyStartsAndEndsAtStorageViaConcreteRoutes() {
    List<VehicleDutyPlanner.PlannedTrip> trips = loopTrips(20, 300, 600);

    VehicleDutyPlanner.Result result =
        VehicleDutyPlanner.plan(TIMETABLE, trips, hubLegs(), VehicleDutyPlanner.Limits.defaults());

    for (VehicleDuty duty : result.duties()) {
      assertEquals(DEPOT, duty.startDepotNodeId());
      assertEquals(DEPOT, duty.endDepotNodeId());
      assertEquals(Optional.of(CREATE_ROUTE), duty.createRouteId());
      assertEquals(Optional.of(RETURN_ROUTE), duty.returnRouteId());
    }
  }

  /**
   * 出库要提前、回库要滞后，两段时分都来自走行线路而不是常数。
   *
   * <p>出库票 = 首班发车 − 车库到首站走行 − 就绪时间；回库票 = 末班到达 + 折返；到库 = 回库票 + 回库走行。
   */
  @Test
  void legTimesComeFromTheRoutesNotFromConstants() {
    VehicleDutyPlanner.Limits limits = new VehicleDutyPlanner.Limits(1, 7200, 180);
    List<VehicleDutyPlanner.PlannedTrip> trips = loopTrips(1, 300, 600);

    VehicleDuty duty = VehicleDutyPlanner.plan(TIMETABLE, trips, hubLegs(), limits).duties().get(0);

    assertEquals(0 - CREATE_RUN - 180, duty.plannedStartSecondOfDay(), "出库票提前走行 + 就绪");
    assertEquals(600 + 180, duty.returnSecondOfDay(), "回库票在末班到达 + 折返发出");
    assertEquals(600 + 180 + RETURN_RUN, duty.plannedEndSecondOfDay(), "到库 = 回库票 + 回库走行");
    assertEquals(VehicleDuty.CloseReason.MAX_TRIPS, duty.closeReason());
  }

  /** 班次少于上限时，duty 由计划窗口结束封口——同样必须回库。 */
  @Test
  void horizonEndClosesRemainingDuties() {
    List<VehicleDutyPlanner.PlannedTrip> trips = loopTrips(2, 300, 600);

    VehicleDutyPlanner.Result result =
        VehicleDutyPlanner.plan(TIMETABLE, trips, hubLegs(), VehicleDutyPlanner.Limits.defaults());

    assertTrue(
        result.duties().stream()
            .anyMatch(duty -> duty.closeReason() == VehicleDuty.CloseReason.HORIZON_END));
    assertTrue(result.allDutiesReturnToStorage());
  }

  /**
   * 在线时长上限单独也能封口：把班次上限放得很大，靠时长把 duty 夹住。
   *
   * <p>这里用"全程时分 = 发车间隔"的班次序列，使同一辆车能连续接班，从而让时长上限成为唯一的约束。 上限覆盖整个 duty，包含出库与回库走行。
   */
  @Test
  void durationLimitAloneBoundsTheDuty() {
    VehicleDutyPlanner.Limits limits = new VehicleDutyPlanner.Limits(1000, 2400, 60);
    List<VehicleDutyPlanner.PlannedTrip> trips = loopTrips(200, 300, 300);

    VehicleDutyPlanner.Result result = VehicleDutyPlanner.plan(TIMETABLE, trips, hubLegs(), limits);

    assertTrue(
        result.duties().stream()
            .anyMatch(duty -> duty.closeReason() == VehicleDuty.CloseReason.MAX_DURATION),
        "应当存在被时长上限封口的 duty");
    for (VehicleDuty duty : result.duties()) {
      assertTrue(duty.plannedDurationSeconds() <= limits.maxDutyDurationSeconds());
    }
    assertTrue(result.unassigned().isEmpty());
  }

  /**
   * "不限制"这个取值不存在。
   *
   * <p>把上限写成 0 或负数时会被夹回默认值，而不是被理解成无限——允许无限就等于允许一辆车永远不回库。
   */
  @Test
  void nonPositiveLimitsFallBackToDefaultsInsteadOfMeaningUnlimited() {
    VehicleDutyPlanner.Limits limits = new VehicleDutyPlanner.Limits(0, -1, -5);

    assertEquals(VehicleDutyPlanner.Limits.DEFAULT_MAX_TRIPS, limits.maxTripsPerDuty());
    assertEquals(
        VehicleDutyPlanner.Limits.DEFAULT_MAX_DURATION_SECONDS, limits.maxDutyDurationSeconds());
    assertEquals(0, limits.turnaround().secondsFor(null), "负折返夹到 0");
  }

  /** 折返时间不够时不会把班次塞进同一个 duty，而是另开一辆车。 */
  @Test
  void turnaroundIsRespectedWhenChaining() {
    // 每趟 600 秒、间隔 601 秒：上一班刚结束下一班就要发车，折返 180 秒装不下；隔一班才接得上。
    // 隔班意味着在端点等 422 秒，超过默认闲置上限；这条用例考的是折返不是闲置，所以把闲置上限放开。
    List<VehicleDutyPlanner.PlannedTrip> trips = loopTrips(6, 601, 600);

    VehicleDutyPlanner.Result result =
        VehicleDutyPlanner.plan(
            TIMETABLE, trips, hubLegs(), new VehicleDutyPlanner.Limits(4, 7200, 180, 3600));

    assertEquals(2, result.duties().size(), "两辆车隔班轮换，而不是一辆车瞬间掉头");
    Map<UUID, VehicleDutyPlanner.PlannedTrip> byId = new java.util.HashMap<>();
    trips.forEach(trip -> byId.put(trip.tripId(), trip));
    for (VehicleDuty duty : result.duties()) {
      for (int i = 1; i < duty.tripIds().size(); i++) {
        VehicleDutyPlanner.PlannedTrip previous = byId.get(duty.tripIds().get(i - 1));
        VehicleDutyPlanner.PlannedTrip next = byId.get(duty.tripIds().get(i));
        assertTrue(
            next.departureSeconds()
                >= previous.departureSeconds() + previous.durationSeconds() + 180,
            () -> duty.dutyCode() + " 两班之间折返不足");
      }
    }
    assertTrue(result.allDutiesReturnToStorage());
  }

  /** 同样输入两次规划结果一致，包括 duty 主键。 */
  @Test
  void planningIsDeterministic() {
    List<VehicleDutyPlanner.PlannedTrip> trips = loopTrips(50, 300, 600);

    VehicleDutyPlanner.Result first =
        VehicleDutyPlanner.plan(TIMETABLE, trips, hubLegs(), VehicleDutyPlanner.Limits.defaults());
    VehicleDutyPlanner.Result second =
        VehicleDutyPlanner.plan(TIMETABLE, trips, hubLegs(), VehicleDutyPlanner.Limits.defaults());

    assertEquals(first.duties(), second.duties());
  }

  /** 空输入不产生 duty，也不抛异常。 */
  @Test
  void emptyInputProducesNoDuties() {
    VehicleDutyPlanner.Result result =
        VehicleDutyPlanner.plan(
            TIMETABLE, List.of(), hubLegs(), VehicleDutyPlanner.Limits.defaults());

    assertTrue(result.duties().isEmpty());
    assertEquals(0, result.spawnedVehicles());
    assertTrue(result.allDutiesReturnToStorage(), "空集合上这条性质平凡成立");
  }

  // ------------------------------------------------------------ 出库/回库途径

  /**
   * 起点没有 CREATE 线路、又没有接得上的待命车时，班次不能凭空开出来。
   *
   * <p>HUB↔FAR 往返，只有 HUB 有出库线路：一开始从 FAR 发的班次没有车可用，必须被上报； 等第一辆车跑到 FAR 之后，FAR 发的班次才有车接。
   */
  @Test
  void tripsWithoutCreateAccessAreReportedNotInvented() {
    List<VehicleDutyPlanner.PlannedTrip> trips = new ArrayList<>();
    // 每 300 秒一班：偶数班 HUB→FAR，奇数班 FAR→HUB；全程 600 秒。
    for (int i = 0; i < 12; i++) {
      boolean outbound = i % 2 == 0;
      trips.add(trip("T" + i, outbound ? HUB : FAR, outbound ? FAR : HUB, i * 300, 600));
    }

    VehicleDutyPlanner.Result result =
        VehicleDutyPlanner.plan(
            TIMETABLE, trips, hubLegs(), new VehicleDutyPlanner.Limits(10, 7200, 60));

    List<VehicleDutyPlanner.UnassignedTrip> noCreate =
        result.unassigned().stream()
            .filter(u -> u.reason() == VehicleDutyPlanner.UnassignedReason.NO_CREATE_ACCESS)
            .toList();
    assertFalse(noCreate.isEmpty(), "最早从 FAR 发的班次没有车，必须被上报");
    assertTrue(
        noCreate.stream().allMatch(u -> u.tripCode().matches("T(1|3)")),
        () -> "只有第一辆车到达 FAR 之前的班次才该被取消: " + noCreate);
    Set<UUID> assigned = new HashSet<>();
    result.duties().forEach(duty -> assigned.addAll(duty.tripIds()));
    assertTrue(assigned.contains(id("T5")), "第一辆车 T0 600s 到 FAR、660s 就绪，T5（1500s）接得上");
  }

  /**
   * 终点没有 RETURN 线路的地方不能封口。
   *
   * <p>只有 HUB 能回库：窗口结束时停在 FAR 的车，尾段班次退掉直到它停在 HUB，退掉的班次上报为 NO_RETURN_ACCESS。
   */
  @Test
  void dutiesOnlyCloseWhereAReturnRouteExists() {
    List<VehicleDutyPlanner.PlannedTrip> trips = new ArrayList<>();
    for (int i = 0; i < 7; i++) {
      boolean outbound = i % 2 == 0;
      trips.add(trip("T" + i, outbound ? HUB : FAR, outbound ? FAR : HUB, i * 900, 600));
    }

    VehicleDutyPlanner.Result result =
        VehicleDutyPlanner.plan(
            TIMETABLE, trips, hubLegs(), new VehicleDutyPlanner.Limits(10, 36000, 60));

    for (VehicleDuty duty : result.duties()) {
      assertEquals(DEPOT, duty.endDepotNodeId(), duty.dutyCode() + " 必须从 HUB 回库");
      assertEquals(Optional.of(RETURN_ROUTE), duty.returnRouteId());
    }
    assertTrue(
        result.unassigned().stream()
            .anyMatch(u -> u.reason() == VehicleDutyPlanner.UnassignedReason.NO_RETURN_ACCESS),
        () -> "最后一班 HUB→FAR 停在 FAR，回不了库，必须被退掉: " + result.unassigned());
    assertTrue(result.allDutiesReturnToStorage());
  }

  /** 班次上限恰好在回不了库的终点用完时，不接这一班，而是留给别的车或另开。 */
  @Test
  void tripLimitNeverLandsOnATerminalWithoutReturn() {
    List<VehicleDutyPlanner.PlannedTrip> trips = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      boolean outbound = i % 2 == 0;
      trips.add(trip("T" + i, outbound ? HUB : FAR, outbound ? FAR : HUB, i * 900, 600));
    }

    // 上限 3 班：HUB→FAR→HUB→FAR 会停在 FAR。规划器必须在第 2 班就封口。
    VehicleDutyPlanner.Result result =
        VehicleDutyPlanner.plan(
            TIMETABLE, trips, hubLegs(), new VehicleDutyPlanner.Limits(3, 36000, 60));

    for (VehicleDuty duty : result.duties()) {
      assertEquals(0, duty.tripCount() % 2, duty.dutyCode() + " 从 HUB 出发就必须回到 HUB 才能封口");
      assertEquals(DEPOT, duty.endDepotNodeId());
    }
  }

  /** 首站从车库始发（CRET）的 route 自己就是出库票：不需要 CREATE 线路，也不能接在别的 duty 后面。 */
  @Test
  void selfCreatingRouteOpensItsOwnDuty() {
    List<VehicleDutyPlanner.PlannedTrip> trips =
        List.of(
            new VehicleDutyPlanner.PlannedTrip(id("A"), null, "A", DEPOT, HUB, 0, 300, true, false),
            new VehicleDutyPlanner.PlannedTrip(
                id("B"), null, "B", DEPOT, HUB, 900, 300, true, false));
    VehicleDutyPlanner.Legs legs =
        VehicleDutyPlanner.Legs.simple(
            Map.of(),
            Map.of(HUB, new VehicleDutyPlanner.Leg(RETURN_ROUTE, "RET", DEPOT, RETURN_RUN)));

    VehicleDutyPlanner.Result result =
        VehicleDutyPlanner.plan(TIMETABLE, trips, legs, VehicleDutyPlanner.Limits.defaults());

    assertEquals(2, result.duties().size(), "两班都从车库始发，各自一辆车");
    for (VehicleDuty duty : result.duties()) {
      assertTrue(duty.createRouteId().isEmpty());
      assertEquals(DEPOT, duty.startDepotNodeId());
      assertEquals(Optional.of(RETURN_ROUTE), duty.returnRouteId());
    }
    assertTrue(result.unassigned().isEmpty());
  }

  /** 以销毁收尾（DSTY）的 route 跑完即回库：duty 必然在此结束，不需要 RETURN 线路。 */
  @Test
  void selfReturningRouteClosesTheDuty() {
    List<VehicleDutyPlanner.PlannedTrip> trips =
        List.of(
            trip("T0", HUB, HUB, 0, 300),
            new VehicleDutyPlanner.PlannedTrip(
                id("T1"), null, "T1", HUB, DEPOT, 600, 300, false, true),
            trip("T2", HUB, HUB, 1200, 300));
    VehicleDutyPlanner.Legs legs =
        new VehicleDutyPlanner.Legs(
            Map.of(HUB, new VehicleDutyPlanner.Leg(CREATE_ROUTE, "CRT", DEPOT, CREATE_RUN)),
            Map.of());

    VehicleDutyPlanner.Result result =
        VehicleDutyPlanner.plan(
            TIMETABLE, trips, legs, new VehicleDutyPlanner.Limits(10, 36000, 60));

    VehicleDuty first = result.duties().get(0);
    assertEquals(List.of(id("T0"), id("T1")), first.tripIds(), "T1 销毁后不能再接 T2");
    assertEquals(VehicleDuty.CloseReason.ROUTE_ENDS_AT_DEPOT, first.closeReason());
    assertTrue(first.returnRouteId().isEmpty());
    assertEquals(DEPOT, first.endDepotNodeId());
    assertEquals(900, first.plannedEndSecondOfDay(), "到库时刻就是末班到达，没有另外的回库走行");
    // T2 停在 HUB，HUB 没有 RETURN 线路：退掉并上报。
    assertTrue(
        result.unassigned().stream()
            .anyMatch(
                u ->
                    u.tripCode().equals("T2")
                        && u.reason() == VehicleDutyPlanner.UnassignedReason.NO_RETURN_ACCESS));
  }

  /** 单独一班连同出库、回库走行就超过时长上限时，这一班排不进任何 duty，而不是产出一个越界的 duty。 */
  @Test
  void aTripThatCannotFitAnyDutyIsReported() {
    List<VehicleDutyPlanner.PlannedTrip> trips = loopTrips(1, 300, 3000);

    VehicleDutyPlanner.Result result =
        VehicleDutyPlanner.plan(
            TIMETABLE, trips, hubLegs(), new VehicleDutyPlanner.Limits(4, 1800, 60));

    assertTrue(result.duties().isEmpty());
    assertEquals(1, result.unassigned().size());
    assertEquals(
        VehicleDutyPlanner.UnassignedReason.EXCEEDS_DUTY_LIMITS,
        result.unassigned().get(0).reason());
  }

  /** 峰值并发用车数的是同一时刻在线的车，不是 duty 总数。 */
  @Test
  void peakConcurrentVehiclesCountsOverlapNotTotal() {
    // 每班 600 秒、间隔 300 秒、每辆车只跑一班：任一时刻最多两辆车重叠（不含出库/回库走行的话）。
    List<VehicleDutyPlanner.PlannedTrip> trips = loopTrips(10, 300, 600);

    VehicleDutyPlanner.Result result =
        VehicleDutyPlanner.plan(
            TIMETABLE, trips, hubLegs(), new VehicleDutyPlanner.Limits(1, 7200, 0));

    assertEquals(10, result.spawnedVehicles());
    int dutySpan = CREATE_RUN + 600 + RETURN_RUN;
    int expectedPeak = (int) Math.ceil(dutySpan / 300.0D);
    assertTrue(
        result.peakConcurrentVehicles() <= expectedPeak && result.peakConcurrentVehicles() >= 2,
        () -> "峰值应当是重叠数而不是总数: " + result.peakConcurrentVehicles());
  }

  // ------------------------------------------------------------------ 夹具

  /**
   * 在端点等过头的车不许接下一班：它早该回库了。
   *
   * <p>运行时 {@code ReclaimManager} 待命超过 {@code reclaim.max-idle-seconds} 就派回库票。编表不跟这条规则的话，
   * 表上会出现一辆在终点干等十几分钟的车，而那段待命占用是假的——实测 MT 有车在 PPK 等了 19 分钟，把站台判成了冲突。
   */
  @Test
  void hostIdleBeyondLimitIsNotReused() {
    // 每趟 300 秒、间隔 1200 秒：跑完要在端点等 900 秒才有下一班，超过 300 秒的闲置上限。
    List<VehicleDutyPlanner.PlannedTrip> trips = loopTrips(4, 1200, 300);

    VehicleDutyPlanner.Result tight =
        VehicleDutyPlanner.plan(
            TIMETABLE, trips, hubLegs(), new VehicleDutyPlanner.Limits(4, 7200, 0, 300));
    VehicleDutyPlanner.Result loose =
        VehicleDutyPlanner.plan(
            TIMETABLE, trips, hubLegs(), new VehicleDutyPlanner.Limits(4, 7200, 0, 3600));

    assertEquals(4, tight.duties().size(), "等不起就各自回库，一班一辆车");
    assertEquals(1, loose.duties().size(), "闲置上限放开时仍是一辆车串到底");
    assertTrue(tight.allDutiesReturnToStorage());
  }

  /**
   * 窗口结束时仍开着的 duty，只有"就绪之后再没有任何发车"的才标 HORIZON_END。
   *
   * <p>每趟 300 秒、间隔 1200 秒、闲置上限 300 秒、不传时隙表：四班各一辆车，前三辆都开到窗口末尾才封口。 此前四辆一律标 HORIZON_END——实服 DS 凌晨
   * 05:18 就回库的车也是这个标签。
   */
  @Test
  void onlyDutiesReadyAfterTheLastDepartureEndAtHorizon() {
    List<VehicleDutyPlanner.PlannedTrip> trips = loopTrips(4, 1200, 300);

    VehicleDutyPlanner.Result result =
        VehicleDutyPlanner.plan(
            TIMETABLE, trips, hubLegs(), new VehicleDutyPlanner.Limits(4, 7200, 0, 300));

    assertEquals(4, result.duties().size());
    assertEquals(VehicleDuty.CloseReason.HORIZON_END, dutyHolding(result, "T00003").closeReason());
    for (String code : List.of("T00000", "T00001", "T00002")) {
      assertEquals(
          VehicleDuty.CloseReason.NO_COMPATIBLE_NEXT,
          dutyHolding(result, code).closeReason(),
          code);
    }
  }

  /** 闲置收口要写明原因：接完这一班之后下一个时隙太远，按计划回库而不是挂到窗口末尾。 */
  @Test
  void dutyClosesWithIdleLimitWhenNextSlotIsTooFar() {
    List<VehicleDutyPlanner.PlannedTrip> trips = loopTrips(3, 1200, 300);
    // 各起点的名义时隙：派车器靠它回答"下一班最早什么时候"。
    Map<String, java.util.NavigableSet<Integer>> slots =
        Map.of(HUB, new java.util.TreeSet<>(List.of(0, 1200, 2400)));

    VehicleDutyPlanner.Result result =
        VehicleDutyPlanner.plan(
            TIMETABLE, trips, hubLegs(), new VehicleDutyPlanner.Limits(4, 7200, 0, 300), slots);

    assertTrue(
        result.duties().stream()
            .anyMatch(duty -> duty.closeReason() == VehicleDuty.CloseReason.IDLE_LIMIT),
        "应当有交路以 IDLE_LIMIT 收口");
    assertTrue(VehicleDuty.CloseReason.IDLE_LIMIT.bounded(), "闲置上限是硬上限，不是'恰好没有下一班'");
  }

  /**
   * 没给 {@code --max-idle} 时闲置上限按发车间隔放宽：车接本方向下一班要等 900 秒、闲置上限只有 300 秒，也留在交路里等， 不拆成回库再出库。
   *
   * <p>运行时回收不收交路还有班次的车，{@code reclaim.max-idle-seconds} 管不到它。显式给的上限照旧按给的值。
   */
  @Test
  void idleLimitCoversTheIntervalUnlessGivenExplicitly() {
    List<VehicleDutyPlanner.PlannedTrip> trips = loopTrips(3, 1200, 300);
    Map<String, java.util.NavigableSet<Integer>> slots =
        Map.of(HUB, new java.util.TreeSet<>(List.of(0, 1200, 2400)));
    VehicleDutyPlanner.Limits explicit =
        new VehicleDutyPlanner.Limits(4, 7200, 0, 300).withIntervalIdle(1800);

    VehicleDutyPlanner.Result covered =
        VehicleDutyPlanner.plan(TIMETABLE, trips, hubLegs(), explicit.coveringInterval(), slots);
    assertEquals(1, covered.duties().size(), () -> "三班应由同一辆车跑: " + covered.duties());
    assertEquals(3, covered.duties().get(0).tripIds().size());

    VehicleDutyPlanner.Result capped =
        VehicleDutyPlanner.plan(TIMETABLE, trips, hubLegs(), explicit, slots);
    assertTrue(
        capped.duties().stream()
            .anyMatch(duty -> duty.closeReason() == VehicleDuty.CloseReason.IDLE_LIMIT),
        "显式上限不放宽");
  }

  /**
   * 只放宽到站后的第一班：第一班被先到的车接走，后到的车不再干等下一班，照闲置上限回库，不在站台上囤车。
   *
   * <p>A（100 秒就绪）、B（150 秒就绪）都停在 HUB；700 秒那班是两车到站后的第一班，A 接；1000 秒那班对 B 来说已经错过了一班，等 850 秒超过闲置上限，B 回库。
   */
  @Test
  void onlyTheFirstSlotAfterArrivalWaitsBeyondTheIdleLimit() {
    UUID route = id("R-FIRST");
    List<VehicleDutyPlanner.PlannedTrip> trips =
        List.of(
            new VehicleDutyPlanner.PlannedTrip(
                id("A0"), route, "A0", HUB, HUB, 0, 100, false, false),
            new VehicleDutyPlanner.PlannedTrip(
                id("B0"), route, "B0", HUB, HUB, 50, 100, false, false),
            new VehicleDutyPlanner.PlannedTrip(
                id("S1"), route, "S1", HUB, HUB, 700, 100, false, false),
            new VehicleDutyPlanner.PlannedTrip(
                id("S2"), route, "S2", HUB, HUB, 1000, 100, false, false));
    VehicleDutyPlanner.Limits limits =
        new VehicleDutyPlanner.Limits(4, 7200, 0, 300).withIntervalIdle(1000).coveringInterval();

    VehicleDutyPlanner.Result result =
        VehicleDutyPlanner.plan(
            TIMETABLE,
            trips,
            hubLegs(),
            limits,
            Map.of(HUB, new java.util.TreeSet<>(List.of(0, 50, 700, 1000))),
            Map.of());

    VehicleDuty first = dutyHolding(result, "A0");
    assertTrue(first.tripIds().contains(id("S1")), () -> "A 接到站后的第一班: " + result.duties());
    VehicleDuty second = dutyHolding(result, "B0");
    assertFalse(second.tripIds().contains(id("S2")), () -> "B 错过了第一班，不该再等: " + result.duties());
    assertEquals(VehicleDuty.CloseReason.IDLE_LIMIT, second.closeReason(), "第一班开走时就该封口回库，不拖到窗口末尾");
  }

  /**
   * 车型专属班次开走不算错过第一班：A 跑不了只许 m8 的 300 秒那班，700 秒那班仍是它到站后的第一班，按放宽的上限等着接。
   *
   * <p>与 closePassedBy 同口径：列了车型的班次开走不封口，也不让车错过第一班。
   */
  @Test
  void aConsistOnlyDepartureIsNotAMissedFirstSlot() {
    UUID route = id("R-FIRST-CONSIST");
    List<VehicleDutyPlanner.PlannedTrip> trips =
        List.of(
            new VehicleDutyPlanner.PlannedTrip(
                id("A0"), route, "A0", HUB, HUB, 0, 100, false, false),
            new VehicleDutyPlanner.PlannedTrip(
                id("M8"),
                route,
                "M8",
                HUB,
                "OP:S:FAR:1",
                300,
                100,
                false,
                false,
                "",
                List.of(new VehicleDutyPlanner.ConsistOption("m8", 1, 100))),
            new VehicleDutyPlanner.PlannedTrip(
                id("S1"), route, "S1", HUB, HUB, 700, 100, false, false));
    VehicleDutyPlanner.Limits limits =
        new VehicleDutyPlanner.Limits(4, 7200, 0, 300).withIntervalIdle(1000).coveringInterval();

    VehicleDutyPlanner.Result result =
        VehicleDutyPlanner.plan(
            TIMETABLE,
            trips,
            hubLegs(),
            limits,
            Map.of(HUB, new java.util.TreeSet<>(List.of(0, 700))),
            Map.of());

    assertTrue(
        dutyHolding(result, "A0").tripIds().contains(id("S1")),
        () -> "m8 专属班次开走不算 A 错过第一班: " + result.duties());
  }

  /** 同一站有多条回库线路时，车回自己出库的那个库——不按走行最短抢别人的库。 */
  @Test
  void returnLegPrefersTheOriginDepot() {
    String otherDepot = "OP:D:OTHER:1";
    UUID nearRoute = id("RET-NEAR");
    UUID homeRoute = id("RET-HOME");
    // 近的那条回 OTHER 库（走行 10），远的那条回本车库 DEPOT（走行 90）。
    VehicleDutyPlanner.Legs legs =
        new VehicleDutyPlanner.Legs(
            Map.of(HUB, new VehicleDutyPlanner.Leg(CREATE_ROUTE, "CRT", DEPOT, CREATE_RUN)),
            Map.of(
                HUB,
                List.of(
                    new VehicleDutyPlanner.Leg(nearRoute, "RET-NEAR", otherDepot, 10),
                    new VehicleDutyPlanner.Leg(homeRoute, "RET-HOME", DEPOT, 90))));

    assertEquals(nearRoute, legs.returnLegAt(HUB).orElseThrow().routeId(), "无偏好时仍是走行最短");
    assertEquals(homeRoute, legs.returnLegAt(HUB, DEPOT).orElseThrow().routeId(), "带偏好时回自己出库的那个库");
    assertEquals(
        nearRoute, legs.returnLegAt(HUB, "OP:D:OTHER:2").orElseThrow().routeId(), "偏好按车库组算，不看股道号");
  }

  /** 两条回库线路通向同一个车库组时，偏好不起作用，仍按"显式指定 > 走行最短"。 */
  @Test
  void declaredStillBeatsShorterWhenDepotsTie() {
    UUID shortRoute = id("RET-SHORT");
    UUID declaredRoute = id("RET-DECLARED");
    VehicleDutyPlanner.Legs legs =
        VehicleDutyPlanner.Legs.of(
            List.of(),
            List.of(
                new VehicleDutyPlanner.Leg(shortRoute, "RET-SHORT", DEPOT, 10, false),
                new VehicleDutyPlanner.Leg(declaredRoute, "RET-DECLARED", DEPOT, 90, true)),
            Map.of(shortRoute, HUB, declaredRoute, HUB));

    assertEquals(declaredRoute, legs.returnLegAt(HUB, DEPOT).orElseThrow().routeId());
  }

  /**
   * 班次上限按组生效：一条 route 所在组配了上限，就按它卡；没配的 route 用全线的值，不借别的组的上限。
   *
   * <p>短交路线一个来回十几分钟，借了长交路线的 8 班，跑一个多小时就回库换车，换车走行满线跑，排表排不开；反过来长交路线也不能被小组卡短。
   */
  @Test
  void tripLimitFollowsTheRouteGroup() {
    UUID shortRoute = id("route-short");
    UUID longRoute = id("route-long");
    VehicleDutyPlanner.Limits limits =
        new VehicleDutyPlanner.Limits(
            6, 86_400, TurnaroundTable.fixed(60), 86_400, Map.of(shortRoute, 2));
    List<VehicleDutyPlanner.PlannedTrip> trips = new ArrayList<>();
    for (int i = 0; i < 6; i++) {
      trips.add(
          new VehicleDutyPlanner.PlannedTrip(
              id("S" + i), shortRoute, "S" + i, HUB, HUB, i * 700, 600, false, false));
    }
    for (int i = 0; i < 6; i++) {
      trips.add(
          new VehicleDutyPlanner.PlannedTrip(
              id("L" + i), longRoute, "L" + i, HUB, HUB, 20_000 + i * 700, 600, false, false));
    }

    VehicleDutyPlanner.Result result = VehicleDutyPlanner.plan(TIMETABLE, trips, hubLegs(), limits);

    for (VehicleDuty duty : result.duties()) {
      boolean onShort = duty.tripIds().contains(id("S0")) || duty.tripIds().contains(id("S2"));
      if (duty.tripIds().stream().anyMatch(trip -> trip.equals(id("L0")))) {
        assertEquals(6, duty.tripIds().size(), "没按组配置的 route 用全线上限，不被别组的 2 班卡住");
      } else if (onShort) {
        assertTrue(duty.tripIds().size() <= 2, "配了 2 班的组，交路不超过 2 班");
        assertEquals(VehicleDuty.CloseReason.MAX_TRIPS, duty.closeReason());
      }
    }
    assertEquals(2, limits.maxTripsFor(shortRoute));
    assertEquals(6, limits.maxTripsFor(longRoute));
    assertEquals(6, limits.maxTripsCeiling());
  }

  /** HUB 既能出库也能回库。 */
  private static VehicleDutyPlanner.Legs hubLegs() {
    return VehicleDutyPlanner.Legs.simple(
        Map.of(HUB, new VehicleDutyPlanner.Leg(CREATE_ROUTE, "CRT", DEPOT, CREATE_RUN)),
        Map.of(HUB, new VehicleDutyPlanner.Leg(RETURN_ROUTE, "RET", DEPOT, RETURN_RUN)));
  }

  private static UUID id(String code) {
    return UUID.nameUUIDFromBytes(code.getBytes(java.nio.charset.StandardCharsets.UTF_8));
  }

  private static VehicleDutyPlanner.PlannedTrip trip(
      String code, String origin, String terminal, int departure, int duration) {
    return new VehicleDutyPlanner.PlannedTrip(
        id(code), code, origin, terminal, departure, duration);
  }

  /**
   * 造一批环线班次：终点即起点，因此任意一班都能接在任意一班后面。
   *
   * @param count 班次数
   * @param headwaySeconds 发车间隔
   * @param durationSeconds 全程时分
   */
  private static List<VehicleDutyPlanner.PlannedTrip> loopTrips(
      int count, int headwaySeconds, int durationSeconds) {
    List<VehicleDutyPlanner.PlannedTrip> out = new ArrayList<>(count);
    for (int i = 0; i < count; i++) {
      String code = String.format(Locale.ROOT, "T%05d", i);
      out.add(trip(code, HUB, HUB, i * headwaySeconds, durationSeconds));
    }
    return out;
  }

  /** 同一站有多条走行线路时，运营 route 显式指定的那条优先于走行更短的；没有指定时仍取最短。 */
  @Test
  void declaredLegWinsOverShorterUndeclaredOne() {
    UUID shortRoute =
        UUID.nameUUIDFromBytes("short".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    UUID declaredRoute =
        UUID.nameUUIDFromBytes("declared".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    VehicleDutyPlanner.Leg shorter = new VehicleDutyPlanner.Leg(shortRoute, "RET-A", DEPOT, 10);
    VehicleDutyPlanner.Leg declared =
        new VehicleDutyPlanner.Leg(declaredRoute, "RET-B", "CHT:D:DEP2:1", 30, true);
    java.util.Map<UUID, String> station = java.util.Map.of(shortRoute, HUB, declaredRoute, HUB);

    VehicleDutyPlanner.Legs withDeclared =
        VehicleDutyPlanner.Legs.of(List.of(), List.of(shorter, declared), station);
    VehicleDutyPlanner.Legs undeclared =
        VehicleDutyPlanner.Legs.of(
            List.of(),
            List.of(
                shorter, new VehicleDutyPlanner.Leg(declaredRoute, "RET-B", "CHT:D:DEP2:1", 30)),
            station);

    assertEquals(Optional.of(declared), withDeclared.returnLegAt(HUB));
    assertEquals(Optional.of(shorter), undeclared.returnLegAt(HUB));
  }
}
