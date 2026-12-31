package org.fetarute.fetaruteTCAddon.company.api;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.fetarute.fetaruteTCAddon.call.CallTag;
import org.fetarute.fetaruteTCAddon.call.PendingCallRecord;
import org.fetarute.fetaruteTCAddon.dispatcher.node.NodeId;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.OnDemandTrip;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnService;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn.SpawnTicket;

/** 提交后就地迁移待派票与发车快照。折返票的编号不同，按票上原始叫车编号关联，保留原时间、顺序和重试状态。 */
public final class OperatorDispatchRename {
  private final java.util.Set<UUID> affected;
  private final java.util.function.UnaryOperator<SpawnService> rename;
  private final Map<UUID, PendingCallRecord> calls;
  private final boolean renameNodes;
  private final java.util.function.UnaryOperator<String> nodes;

  public OperatorDispatchRename(OperatorRenameService.Plan plan) {
    renameNodes = true;
    affected = plan.routes();
    calls =
        plan.calls().values().stream()
            .collect(Collectors.toUnmodifiableMap(PendingCallRecord::id, c -> c));
    nodes = new OperatorCodeReferences(plan.operator(), plan.code())::node;
    rename =
        s ->
            replace(
                s,
                s.operatorId().equals(plan.operator().id()) ? plan.code() : s.operatorCode(),
                s.lineCode(),
                s.routeCode(),
                node(s.depotNodeId()));
  }

  /** 线路与交路只按 UUID 替换发车快照中的显示码。待派票的节点、身份和原到期时刻不动。 */
  public OperatorDispatchRename(ServiceRecode.Plan plan) {
    var target = plan.target();
    renameNodes = false;
    affected = plan.affected();
    nodes = java.util.function.UnaryOperator.identity();
    calls = Map.of();
    rename =
        s ->
            replace(
                s,
                s.operatorCode(),
                target.isLine() && s.lineId().equals(target.line().id())
                    ? target.code()
                    : s.lineCode(),
                target.route().filter(r -> r.id().equals(s.routeId())).isPresent()
                    ? target.code()
                    : s.routeCode(),
                s.depotNodeId());
  }

  /** 待派票中的节点与数据库中的节点使用相同的改码规则。 */
  public String node(String id) {
    return nodes.apply(id);
  }

  public SpawnService service(SpawnService s) {
    return rename.apply(s);
  }

  private static SpawnService replace(
      SpawnService s, String code, String line, String route, String depot) {
    if (code.equals(s.operatorCode())
        && line.equals(s.lineCode())
        && route.equals(s.routeCode())
        && depot.equals(s.depotNodeId())) {
      return s;
    }
    return new SpawnService(
        s.key(),
        s.companyId(),
        s.companyCode(),
        s.operatorId(),
        code,
        s.lineId(),
        line,
        s.routeId(),
        route,
        s.baseHeadway(),
        depot);
  }

  /** 待派叫车可随改码迁移，已开始派发的票及带运行中时刻表意图的重试票须先结束。 */
  public boolean affected(SpawnTicket ticket) {
    return affected.contains(ticket.service().routeId()) || !ticket.equals(ticket(ticket));
  }

  public SpawnTicket ticket(SpawnTicket t) {
    Optional<String> trip = t.serviceTripId();
    Optional<CallTag> tag =
        renameNodes ? OnDemandTrip.callTagOf(trip).flatMap(CallTag::parse) : Optional.empty();
    if (tag.isPresent()) {
      var before = tag.get();
      var call = calls.get(before.callId());
      String text =
          call == null ? before.format() : new CallTag(call.id(), call.station()).format();
      if (OnDemandTrip.isExtra(trip)) {
        if (call != null && !before.station().equals(call.station())) {
          trip =
              trip.map(value -> OnDemandTrip.PREFIX + text + value.substring(value.indexOf('~')));
        }
      } else {
        var entry =
            OnDemandTrip.entryOf(trip)
                .map(
                    e ->
                        new OnDemandTrip.Entry(
                            e.index(), e.node().map(id -> NodeId.of(node(id.value())))));
        trip = Optional.of(OnDemandTrip.format(text, entry, OnDemandTrip.isTurnback(trip)));
      }
    }
    return new SpawnTicket(
        t.id(),
        service(t.service()),
        t.dueAt(),
        t.notBefore(),
        t.firstDueAt(),
        t.attempts(),
        t.sequenceNumber(),
        t.selectedDepotNodeId().map(this::node),
        t.lastError(),
        trip,
        t.source(),
        t.priority(),
        t.consist());
  }
}
