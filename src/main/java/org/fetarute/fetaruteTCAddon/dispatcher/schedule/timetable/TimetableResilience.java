package org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/** 成品表的单点扰动评估。只比较同一份输入编出的候选，秒数是各处单独受扰的合计，不是全网同时晚点的预测。 不给发车、折返、出库增加硬等待，更不会把仿真的晚点交给站牌。 */
record TimetableResilience(
    int connections,
    int reachable,
    int replaceable,
    int tight,
    long propagated,
    int rapidTrips,
    long rapidSeconds) {
  /** 独立测试前车晚到一分钟和上一班发车一分钟后失车。 */
  static final int DELAY = 60;

  /** 按交路顺序一次遍历。补车窗口不借用运行时轮询宽限，跨午夜用相邻班次的服务日间隔。 */
  static TimetableResilience measure(
      Timetable table,
      TurnaroundTable turns,
      Set<UUID> depotRoutes,
      Function<UUID, String> pool,
      RapidCatchUp.Measure delayed) {
    DutyRelief relief = new DutyRelief(table, pool);
    int connections = 0;
    int reachable = 0;
    int replaceable = 0;
    int tight = 0;
    long propagated = 0;
    for (VehicleDuty duty : table.duties()) {
      for (int i = 1; i < duty.tripIds().size(); i++) {
        TimetableTrip previous = table.trip(duty.tripIds().get(i - 1)).orElseThrow();
        TimetableTrip next = table.trip(duty.tripIds().get(i)).orElseThrow();
        TimetableRoutePlan incoming = table.tripPlan(previous).orElseThrow();
        TimetableRoutePlan target = table.tripPlan(next).orElseThrow();
        int interval =
            Math.floorMod(
                next.departureSecondOfDay() - previous.departureSecondOfDay(),
                TimetableTrip.SECONDS_PER_DAY);
        int slack =
            interval - incoming.totalRunSeconds() - turns.secondsFor(incoming.baseRouteId());
        connections++;
        if (slack < DELAY) {
          tight++;
          propagated += DELAY - Math.max(0, slack);
        }
        long lead = Long.MAX_VALUE;
        if (depotRoutes.contains(target.baseRouteId()) || target.startsAtDepot()) {
          lead = 0;
        } else {
          for (TimetableRoutePlan route :
              relief.routes(
                  table, duty, i, target, plan -> depotRoutes.contains(plan.baseRouteId()))) {
            lead = Math.min(lead, relief.leadSeconds(route));
          }
        }
        if (lead != Long.MAX_VALUE) {
          reachable++;
          if (lead <= interval - DELAY) {
            replaceable++;
          }
        }
      }
    }
    return new TimetableResilience(
        connections, reachable, replaceable, tight, propagated, delayed.trips(), delayed.seconds());
  }

  /** 已通过原有班次、车队和冲突筛选的候选，仍不能靠牺牲某一种恢复能力换另一种。 */
  Optional<String> worseThan(TimetableResilience base) {
    if (connections - reachable > base.connections - base.reachable
        || connections - replaceable > base.connections - base.replaceable) {
      return Optional.of("失车后无法准点接续的班次增加");
    }
    if (tight > base.tight || propagated > base.propagated) {
      return Optional.of("折返晚点传播增加");
    }
    if (rapidTrips > base.rapidTrips || rapidSeconds > base.rapidSeconds) {
      return Optional.of("慢车晚点波及快车增加");
    }
    return Optional.empty();
  }

  /** 说明模拟触发时刻，避免将候选可达误读为现场一定能出车。 */
  String description() {
    return "单点扰动 "
        + DELAY
        + "s，接续 "
        + connections
        + " 处，补车线路可达 "
        + reachable
        + " 处，前班发车后 "
        + DELAY
        + "s 失车仍赶得上 "
        + replaceable
        + " 处，折返传递晚点 "
        + tight
        + " 班共 "
        + propagated
        + "s，慢车进段后晚点波及快车 "
        + rapidTrips
        + " 班共 "
        + rapidSeconds
        + "s";
  }
}
