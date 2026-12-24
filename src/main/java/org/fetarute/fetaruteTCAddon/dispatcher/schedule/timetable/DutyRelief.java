package org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;

/** 同一版表的补车索引。联编评估和运行时共用出库候选与就绪时分，避免每个空缺、每次轮询重扫全日交路。 只证明表内走行可达；现场车库、占用、限车、车型与票据归属仍由派车器检查。 */
final class DutyRelief {
  private record RouteKey(UUID route, Optional<String> consist) {}

  private record Origin(String pool, String group, Optional<String> consist) {}

  private final Function<UUID, String> pool;

  private final Map<RouteKey, Long> ready = new HashMap<>();
  private final Map<Origin, TimetableRoutePlan> fastest = new HashMap<>();

  /** 独立出库取表内最大就绪时间；首班兼出库时取同车型最短有效折返，不将额外待命当成必需停站。 */
  DutyRelief(Timetable table) {
    this(table, id -> "");
  }

  /** 联编尚未拆表时，按所属线路隔离可临时调用的 CREATE，原定走行仍按交路查。 */
  DutyRelief(Timetable table, Function<UUID, String> pool) {
    this.pool = pool;
    for (TimetableRoutePlan plan : table.routePlans()) {
      if (plan.kind() == RouteOperationType.CREATE && !plan.external()) {
        Origin key =
            new Origin(
                pool.apply(plan.baseRouteId()),
                TimetableConflictChecker.groupOf(plan.terminalNodeId()),
                consist(plan));
        fastest.merge(key, plan, (a, b) -> a.totalRunSeconds() <= b.totalRunSeconds() ? a : b);
      }
    }
    Map<RouteKey, Long> legs = new HashMap<>();
    for (VehicleDuty duty : table.duties()) {
      if (duty.tripIds().isEmpty()) {
        continue;
      }
      Optional<TimetableTrip> first = table.trip(duty.tripIds().get(0));
      if (first.isEmpty()) {
        continue;
      }
      if (duty.createRouteId().isPresent()) {
        UUID id = duty.createRouteId().get();
        table
            .routePlan(id, duty.consist())
            .ifPresent(
                plan -> {
                  long gap =
                      Math.floorMod(
                              first.get().departureSecondOfDay() - duty.plannedStartSecondOfDay(),
                              TimetableTrip.SECONDS_PER_DAY)
                          - plan.totalRunSeconds();
                  if (gap >= 0) {
                    legs.merge(new RouteKey(id, duty.consist()), gap, Math::max);
                  }
                });
      } else if (!duty.coupling().startsBySplit()) {
        table
            .tripPlan(first.get())
            .ifPresent(
                plan -> {
                  long gap =
                      firstTurnaroundSeconds(table, duty, first.get(), plan.totalRunSeconds());
                  if (gap >= 0) {
                    ready.merge(new RouteKey(plan.routeId(), duty.consist()), gap, Math::min);
                  }
                });
      }
    }
    ready.putAll(legs);
  }

  /** 原定 CREATE 优先，其次本表非外线最短 CREATE。运营首班只能替本交路接回同一股道，不能推断邻线或其他站台可达。 */
  List<TimetableRoutePlan> routes(
      Timetable table,
      VehicleDuty duty,
      int index,
      TimetableRoutePlan target,
      Predicate<TimetableRoutePlan> confirmedCret) {
    String group = TimetableConflictChecker.groupOf(target.originNodeId());
    if (group.isBlank()) {
      return List.of();
    }
    List<TimetableRoutePlan> result = new ArrayList<>(3);
    duty.createRouteId()
        .flatMap(id -> table.routePlan(id, duty.consist()))
        .filter(
            plan ->
                plan.kind() == RouteOperationType.CREATE && consist(plan).equals(duty.consist()))
        .filter(plan -> group.equals(TimetableConflictChecker.groupOf(plan.terminalNodeId())))
        .ifPresent(result::add);
    TimetableRoutePlan best =
        fastest.get(new Origin(pool.apply(target.baseRouteId()), group, duty.consist()));
    if (best != null && (result.isEmpty() || result.get(0) != best)) {
      result.add(best);
    }
    passengerFeeder(table, duty, index, target).filter(confirmedCret).ifPresent(result::add);
    return result;
  }

  /** 只判表内条件，供运行时区分尚待确认和确实没有出库线路。 */
  Optional<TimetableRoutePlan> passengerFeeder(
      Timetable table, VehicleDuty duty, int index, TimetableRoutePlan target) {
    if (index <= 0
        || duty.createRouteId().isPresent()
        || !duty.coupling().equals(DutyCoupling.NONE)
        || target.originNodeId().isBlank()
        || duty.tripIds().isEmpty()) {
      return Optional.empty();
    }
    return table
        .trip(duty.tripIds().get(0))
        .flatMap(table::tripPlan)
        .filter(plan -> plan.kind() == RouteOperationType.OPERATION && !plan.external())
        .filter(plan -> plan.totalRunSeconds() > 0 && consist(plan).equals(duty.consist()))
        .filter(plan -> plan.terminalNodeId().equalsIgnoreCase(target.originNodeId()))
        .filter(plan -> ready.containsKey(new RouteKey(plan.routeId(), duty.consist())));
  }

  /** 从出库到最早能接续班的秒数。 */
  long leadSeconds(TimetableRoutePlan plan) {
    return plan.totalRunSeconds()
        + ready.getOrDefault(new RouteKey(plan.routeId(), consist(plan)), 0L);
  }

  private static Optional<String> consist(TimetableRoutePlan plan) {
    return plan.consist().map(TimetableRoutePlan.ConsistVariant::key);
  }

  /** 运营首班后的接续可能跨午夜。回库票单独记在交路上，无接续或回库票时没有可用样本。 */
  private static long firstTurnaroundSeconds(
      Timetable table, VehicleDuty duty, TimetableTrip first, int runSeconds) {
    if (duty.tripIds().size() == 1) {
      return duty.returnRouteId().isPresent()
          ? (long) duty.returnSecondOfDay() - duty.plannedStartSecondOfDay() - runSeconds
          : -1L;
    }
    return table
        .trip(duty.tripIds().get(1))
        .map(
            next ->
                Math.floorMod(
                        next.departureSecondOfDay() - first.departureSecondOfDay(),
                        TimetableTrip.SECONDS_PER_DAY)
                    - runSeconds)
        .orElse(-1);
  }
}
