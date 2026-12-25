package org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/** 一份时刻表中实际持久化节点名的部分。运营商改码只读写这些列，避免整表重存清掉邻表基线、计划股道或重排车次。 交路码和站码是局部码，不能因为碰巧与运营商同名也跟着改。 */
public record TimetableNodes(
    UUID id,
    UUID operatorId,
    TimetableStatus status,
    List<TimetableRoutePlan> routes,
    Map<UUID, Depots> duties,
    Set<PlatformPlan> platforms,
    Map<UUID, String> neighbors) {
  /** 车辆交路两端的车库节点，以交路 UUID 定位，保留所有加解编信息。 */
  public record Depots(String start, String end) {}

  public TimetableNodes {
    routes = List.copyOf(routes);
    duties = Map.copyOf(duties);
    platforms = Set.copyOf(platforms);
    neighbors = Map.copyOf(neighbors);
  }

  /** 按节点语法迁移所有快照，包括借用外线的出入库和车型变体。 */
  public TimetableNodes mapNodes(
      UnaryOperator<String> rename, java.util.function.BiFunction<UUID, String, String> neighbor) {
    return new TimetableNodes(
        id,
        operatorId,
        status,
        routes.stream()
            .map(
                r ->
                    new TimetableRoutePlan(
                        r.routeId(),
                        r.routeCode(),
                        r.kind(),
                        r.weight(),
                        r.stops().stream()
                            .map(
                                s ->
                                    new TimetableStop(
                                        s.stopSequence(),
                                        s.stationCode(),
                                        s.nodeId().map(rename),
                                        s.arrivalOffsetSeconds(),
                                        s.departureOffsetSeconds(),
                                        s.passType()))
                            .toList(),
                        rename.apply(r.originNodeId()),
                        rename.apply(r.terminalNodeId()),
                        r.depotNodeId().map(rename),
                        r.notes(),
                        r.external(),
                        r.consist()))
            .toList(),
        duties.entrySet().stream()
            .collect(
                Collectors.toMap(
                    Map.Entry::getKey,
                    e ->
                        new Depots(
                            rename.apply(e.getValue().start()), rename.apply(e.getValue().end())))),
        platforms.stream()
            .map(p -> new PlatformPlan(p.tripId(), p.stopSequence(), rename.apply(p.nodeId())))
            .collect(Collectors.toSet()),
        neighbors.entrySet().stream()
            .collect(
                Collectors.toMap(
                    Map.Entry::getKey, e -> neighbor.apply(e.getKey(), e.getValue()))));
  }
}
