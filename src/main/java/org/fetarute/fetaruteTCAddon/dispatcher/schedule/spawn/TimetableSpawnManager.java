package org.fetarute.fetaruteTCAddon.dispatcher.schedule.spawn;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import org.fetarute.fetaruteTCAddon.company.api.OperatorDispatchRename;
import org.fetarute.fetaruteTCAddon.company.model.RouteOperationType;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.LayoverRegistry;
import org.fetarute.fetaruteTCAddon.dispatcher.runtime.TerminalKeyResolver;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.model.TripSource;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.Timetable;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableService;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableService.TicketIntent;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TimetableTrip;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.TripCancellations;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;

/**
 * 让已发布时刻表接管发车出票的装饰器。
 *
 * <p>它包住现有的 {@link StorageSpawnManager}，对受时刻表管辖的 route 做两件事：把 headway 出的票拦下来，按时刻表的发车时刻另出一张。 其余
 * route 完全原样透传。没有任何一份时刻表处于 PUBLISHED 时，本类对发车链路是不可见的。
 *
 * <p>为什么是装饰器而不是改 {@link StorageSpawnManager}：发车是这套系统里最难回滚的一段：
 * 一旦多发或漏发，纠正手段只有人工销毁列车。装饰器让“关掉按表运行”退化成不装配这一层， 而不是依赖一个布尔分支在几百行状态机里到处判断。
 *
 * <p>本层出的每张票都带着交路意图（哪个 duty、第几班），并通过三个钩子交给票据分配器：候选过滤（续班只能接本交路的车）、 到期作废（计划时刻 + assign-tolerance
 * 还没车就放弃）、派发回调（把实体车绑到交路上）。出库类票每次放出前还要确认交路没有车在跑：同一交路同一时刻只能有一辆车。
 *
 * <p>交路换车：严重晚点的车被换下后，交路空缺，本层按 {@link TimetableService#replacementsDue} 发替补出库票，派发即绑上交路。
 *
 * <p><b>前提</b>：时刻表只提供“几点发车”，不提供“从哪发、算谁的”。出库点、线路/运营商 code 仍然取自 {@link StorageSpawnManager}
 * 的计划快照。因此一条 route 必须本来就是可发车服务（配了 depot 与 spawn 开关）， 时刻表才能驱动它——否则本层会跳过并留下审计记录，而不是猜一个 depot。
 */
public final class TimetableSpawnManager
    implements SpawnManager, SpawnForecastSupport, SpawnResetSupport, DutyContinuitySupport {

  /** 自有票据追踪上限，防止 assigner 长期不回收时无界增长。 */
  private static final int MAX_TRACKED_TICKETS = 512;

  /** 提前出车查车库使用时，每条按间隔发车的线路最多预测几班。 */
  private static final int MAX_FORECAST_PER_SERVICE = 20;

  private final SpawnManager delegate;
  private final TimetableService timetableService;
  private final Consumer<String> debugLogger;

  // 诊断只取常数时间的 size；仍使用无界 FIFO 和非阻塞的 add/poll，不排空或复制队列。
  private final LinkedBlockingQueue<SpawnTicket> retryQueue = new LinkedBlockingQueue<>();

  /** 本层出的票：归属、交路意图与到期时刻放在一起，派发成功或作废时整条移除。 */
  private final java.util.concurrent.ConcurrentMap<UUID, OwnedTicket> ownedTickets =
      new java.util.concurrent.ConcurrentHashMap<>();

  private volatile ServiceIndex serviceIndex = ServiceIndex.EMPTY;
  private final AtomicLong sequence = new AtomicLong();
  private final Set<UUID> missingServiceWarned = java.util.concurrent.ConcurrentHashMap.newKeySet();

  private volatile Instant lastPoll;

  /**
   * 预测出的票据各属于哪个交路的哪一班：预测票不入队，站牌要靠它找到来车。
   *
   * <p>按车次标识（{@link SpawnTicket#serviceTripId()}）记，不按票据 ID：预测票每次重新生成、ID 随之变，同一车次的标识则不变。
   * 每次预测并进来而不是整张替换：站台屏（主线程）与只读 HTTP 接口（后台线程）用不同的时间窗交错预测时，替换会冲掉对方刚记下、正要用的意图；
   * 同一套已发布时刻表里同一车次算出的意图总是同一个，合并不冲突。服务日早于前一天的随预测清掉；已发布时刻表一变（重新发布、撤下）整本作废， 读的时候也先核对，旧表的意图不会被当成新表的。
   */
  private volatile IntentBook forecastIntents = IntentBook.fresh();

  /**
   * 发车计划里没有的交路的发车服务（按交路现拼）：解编 GOTO 指向的支线交路不进发车计划（不能按间隔单独出车），但按表时解下的车接的那几班要出票，
   * 站牌也要提前列出它的班次。只用在预测与解编生出的交路上，其余交路照旧只认发车计划。
   */
  private volatile java.util.function.Function<UUID, Optional<SpawnService>> unplannedServices =
      routeId -> Optional.empty();

  /** 写了联挂的主干交路联挂之后的整列编组（交路 → 出车编组写法）：回程支线没车时主干出整列用。未接入时没有。 */
  private volatile java.util.function.Function<UUID, Optional<String>> fullConsists =
      routeId -> Optional.empty();

  public TimetableSpawnManager(
      SpawnManager delegate, TimetableService timetableService, Consumer<String> debugLogger) {
    this.delegate = delegate;
    this.timetableService = timetableService;
    this.debugLogger = debugLogger == null ? message -> {} : debugLogger;
  }

  /**
   * 主线程首次尝试恢复现场时记住表定出票窗口的左开端点。冻结期间不轮询、不出票， 恢复完成后仍由正常轮询应用追补上限、交路归属和重复票检查。
   *
   * <p>只对已加载且开启出票的时刻表生效。重试、晚加载列车触发的重建和手工重置均不能覆盖已有游标。
   */
  public void markRecoveryStart(Instant now) {
    if (lastPoll == null && now != null && timetableService != null && !managedRoutes().isEmpty()) {
      lastPoll = now;
    }
  }

  @Override
  public List<SpawnTicket> pollDueTickets(StorageProvider provider, Instant now) {
    if (delegate == null) {
      return List.of();
    }
    // 先让 delegate 跑：它顺带刷新了计划快照，而本层要靠那份快照拿到 depot 与各级 code。
    List<SpawnTicket> delegated = delegate.pollDueTickets(provider, now);
    if (timetableService == null || now == null) {
      return delegated;
    }
    Set<UUID> managed = managedRoutes();
    if (managed.isEmpty()) {
      lastPoll = now;
      return delegated;
    }
    timetableService.restoreDutyBindings(now);

    List<SpawnTicket> out = new ArrayList<>(delegated.size());
    for (SpawnTicket ticket : delegated) {
      if (supersededByTimetable(ticket, managed)) {
        // 叫车的按需票照常放行：叫来的车不进时刻表，也不占表里的车次。
        // 拦下 headway 票，同时向 delegate 报完成：否则它的 backlog 会一直涨到上限然后停止生成，
        // 等到时刻表被下架时，这条 route 会静悄悄地一辆车都发不出来。
        delegate.complete(ticket);
        continue;
      }
      out.add(ticket);
    }

    if (timetableService.dutyRecoveryPending()) {
      // 读不到随车记录时，原车可能仍持有交路。保留时刻表的待发游标，非表定票仍走原有流程。
      return List.copyOf(out);
    }
    Instant from = lastPoll;
    lastPoll = now;
    out.addAll(withoutRunningDuties(drainRetries(now)));
    out.addAll(withoutRunningDuties(buildTimetableTickets(from, now)));
    if (timetableService.needsUnboundRecovery()) {
      ServiceIndex services = currentServices();
      timetableService.recoverUnboundDuties(
          services.demandCreates(), services.byRoute().keySet(), now);
    }
    out.addAll(withoutRunningDuties(buildReplacementTickets(now, reserveReplacementSlot(out))));
    // 必须等首班票入队再恢复归属，且本轮评估替补时可能刚取消一张续班票。
    out.removeIf(this::withdrawUnavailable);
    return List.copyOf(out);
  }

  /** 撤下同轮刚失效的续班和冷启动时无车可接的回库票。已有取消记录，无需再按弃票通知一次。 */
  private boolean withdrawUnavailable(SpawnTicket ticket) {
    OwnedTicket owned = ownedTickets.get(ticket.id());
    if (owned == null || owned.replacement()) {
      return false;
    }
    if (owned.intent().filter(timetableService::missingColdStartStock).isPresent()
        || (owned.trip().filter(this::cancelledFromOrigin).isPresent()
            && owned.intent().filter(timetableService::awaitsOwnVehicle).isEmpty())) {
      ownedTickets.remove(ticket.id());
      return true;
    }
    return false;
  }

  /** 用票号识别替补，换股道或退避产生的新票据对象仍指向同一份交路意图。 */
  boolean isReplacementTicket(SpawnTicket ticket) {
    OwnedTicket owned = ownedTickets.get(ticket.id());
    return owned != null && owned.replacement();
  }

  /** 每批最多一张替补，只有它被排到正常票之前时才复制列表，不打乱其他票的次序。 */
  List<SpawnTicket> replacementLast(List<SpawnTicket> tickets) {
    for (int i = 0; i + 1 < tickets.size(); i++) {
      if (isReplacementTicket(tickets.get(i))) {
        var ordered = new ArrayList<>(tickets);
        ordered.add(ordered.remove(i));
        return ordered;
      }
    }
    return tickets;
  }

  /** 本轮已选定同一股道的正常票先过车库仲裁，避免替补参与轮转后抢走刚解除封锁的正常班次。 */
  boolean yieldsToDepotTicket(SpawnTicket ticket, List<SpawnTicket> prepared) {
    if (prepared.isEmpty() || !isReplacementTicket(ticket)) {
      return false;
    }
    String key = DepotSpawnScheduler.depotKey(ticket);
    return prepared.stream().anyMatch(other -> key.equals(DepotSpawnScheduler.depotKey(other)));
  }

  /** 在车库仲裁和股道选择之前让正常出库先行，避免替补占用它们的租约和实体化名额。 只查本轮票据。替补重试与新票共用一个名额，推迟时保留原票和原截止时间。 */
  private boolean reserveReplacementSlot(List<SpawnTicket> due) {
    if (due.isEmpty()) {
      return true;
    }
    boolean available = true;
    boolean hasRetry = false;
    for (SpawnTicket ticket : due) {
      OwnedTicket owned = ownedTickets.get(ticket.id());
      if (owned != null && owned.replacement()) {
        hasRetry = true;
      } else if (ticket.lastError().filter(SpawnTicket::isDepotGateFailure).isEmpty()
          && (owned == null
              || owned.intent().map(timetableService::materializesVehicle).orElse(true))) {
        available = false;
      }
    }
    if (hasRetry) {
      // 不同轮退避的替补可能同时到期；按原队列次序放行，其他票原样回队。
      for (var iterator = due.iterator(); iterator.hasNext(); ) {
        SpawnTicket ticket = iterator.next();
        OwnedTicket owned = ownedTickets.get(ticket.id());
        if (owned != null && owned.replacement()) {
          if (!available) {
            iterator.remove();
            retryQueue.add(ticket);
          }
          available = false;
        }
      }
    }
    return available;
  }

  /**
   * 交路换车：为空缺的交路发替补出库票。
   *
   * <p>替补票就是一张出库票：走 CREATE 线路从车库实体化一辆车送到它要接的那一班的起点，派发时绑到交路上（{@link #onDispatched}），
   * 之后那一班及后续班次的续班票只接它。发不出（这条出库线路不是可发车服务）就把空缺退回待派；作废时同样退回（{@link #complete}）。
   */
  private List<SpawnTicket> buildReplacementTickets(Instant now, boolean allowIssue) {
    List<TimetableService.Replacement> due =
        timetableService.replacementsDue(
            now, route -> allowIssue && currentServices().byRoute().containsKey(route));
    if (due.isEmpty()) {
      return List.of();
    }
    List<SpawnTicket> out = new ArrayList<>(due.size());
    for (TimetableService.Replacement replacement : due) {
      TicketIntent intent =
          new TicketIntent(
              replacement.timetable().id(),
              replacement.duty().id(),
              replacement.key().serviceDate(),
              RouteOperationType.CREATE,
              replacement.tripIndex());
      Optional<SpawnTicket> built = buildLegTicket(replacement.leg(now), replacement.tripIndex());
      if (built.isEmpty()) {
        timetableService.replacementAbandoned(intent);
        continue;
      }
      // 到期取"最晚还来得及的出库时刻"，不按票面 + 容差：替补常常晚了才派，票面 + 容差会比那一班的截止还晚或早得离谱。
      ownedTickets.put(
          built.get().id(),
          new OwnedTicket(
              Optional.of(intent), Optional.of(replacement.latestIssue()), Optional.empty(), true));
      out.add(built.get());
      debugLogger.accept(
          "TIMETABLE_SPAWN_TICKET kind=CREATE replacement=true duty="
              + replacement.duty().dutyCode()
              + " trip="
              + replacement.trip().tripCode()
              + " route="
              + replacement.createRouteId()
              + " plannedDeparture="
              + replacement.departure()
              + " serviceDate="
              + replacement.key().serviceDate());
    }
    return out;
  }

  /**
   * 交路已经有车在跑时，它的出库票作废：同一交路只能有一辆车。
   *
   * <p>每次放票前都要问，不只在出票那一刻：出库票常常要在车库口重试一两分钟，重启后留在线上的车可能正是在这段时间里 在门控上接下了这个交路。判定本身在 {@link
   * TimetableService#runningVehicleFor}。
   */
  private List<SpawnTicket> withoutRunningDuties(List<SpawnTicket> tickets) {
    if (tickets.isEmpty()) {
      return tickets;
    }
    List<SpawnTicket> kept = new ArrayList<>(tickets.size());
    for (SpawnTicket ticket : tickets) {
      Optional<TicketIntent> intent =
          Optional.ofNullable(ownedTickets.get(ticket.id())).flatMap(OwnedTicket::intent);
      Optional<String> running = intent.flatMap(timetableService::runningVehicleFor);
      if (running.isEmpty()) {
        kept.add(ticket);
        continue;
      }
      ownedTickets.remove(ticket.id());
      debugLogger.accept(
          "TIMETABLE_SPAWN_SKIP reason=duty-already-running kind="
              + intent.get().kind().name()
              + " duty="
              + intent.get().key().describe()
              + " tripIndex="
              + intent.get().tripIndex()
              + " train="
              + running.get()
              + " ticket="
              + ticket.id());
    }
    return kept;
  }

  @Override
  public void requeue(SpawnTicket ticket) {
    if (ticket == null) {
      return;
    }
    if (ownedTickets.containsKey(ticket.id())) {
      retryQueue.add(ticket);
      return;
    }
    delegate.requeue(ticket);
  }

  /** 只撤本层没有接管的票（叫车的按需票在 delegate 队列里）；按表票带着交路意图，不从这里撤。 */
  @Override
  public boolean withdraw(UUID ticketId) {
    if (ticketId == null || ownedTickets.containsKey(ticketId)) {
      return false;
    }
    return delegate.withdraw(ticketId);
  }

  @Override
  public void complete(SpawnTicket ticket) {
    if (ticket == null) {
      return;
    }
    OwnedTicket owned = ownedTickets.remove(ticket.id());
    if (owned != null) {
      // 派发成功会先经过 onDispatched 把意图摘掉；仍有意图的弃票同步取消自身车次，包含带客出入库展示行。
      owned
          .intent()
          .ifPresent(
              intent -> {
                logAbandoned(ticket, intent);
                owned
                    .trip()
                    .or(() -> timetableService.legTripOfIntent(intent))
                    .ifPresent(due -> timetableService.cancelUndispatched(due, "ticket-abandoned"));
                // 替补出库票作废：空缺退回待派（普通出库票没有空缺，这一步是空操作）。
                timetableService.replacementAbandoned(intent);
              });
      return;
    }
    delegate.complete(ticket);
  }

  private void logAbandoned(SpawnTicket ticket, TicketIntent intent) {
    debugLogger.accept(
        "TIMETABLE_SPAWN_SKIP reason=abandoned kind="
            + intent.kind().name()
            + " duty="
            + intent.key().describe()
            + " tripIndex="
            + intent.tripIndex()
            + " ticket="
            + ticket.id());
  }

  /**
   * 发车侧问：这辆待命车能不能接这张票。不是本层的票一律放行。
   *
   * <p>这是"接班只能接本交路的车、没车就等"在发车侧的落点；判定本身在 {@link TimetableService#acceptsVehicle}。
   */
  public boolean acceptsCandidate(SpawnTicket ticket, String trainName) {
    if (ticket == null || ticket.id() == null || timetableService == null) {
      return true;
    }
    OwnedTicket owned = ownedTickets.get(ticket.id());
    return owned == null
        || owned
            .intent()
            .map(intent -> timetableService.acceptsVehicle(intent, trainName))
            .orElse(true);
  }

  /**
   * 这张票要开的运营车次：运营票是它自己那一班，出库走行票是它要去接的那一班；回库票、别层的票为空。
   *
   * <p>驾驶员接车据此判断这张票是不是自己领的那一班：终点站待命车派车前、车库出车时。
   */
  public Optional<TimetableService.DueTrip> pickupTripOf(SpawnTicket ticket) {
    if (ticket == null || ticket.id() == null || timetableService == null) {
      return Optional.empty();
    }
    OwnedTicket owned = ownedTickets.get(ticket.id());
    if (owned == null) {
      return Optional.empty();
    }
    if (owned.trip().isPresent()) {
      return owned.trip();
    }
    return owned
        .intent()
        .filter(intent -> intent.kind() == RouteOperationType.CREATE)
        .flatMap(timetableService::tripOfIntent);
  }

  /**
   * 发车侧问：这张票等到什么时候就该放弃。不是本层的票没有到期时刻。
   *
   * <p>到期 = 计划时刻 + assign-tolerance：超过容差还没车，这一班就开天窗，再等下去只会让后面的班次跟着乱。
   *
   * <p>例外是续班票与回库票还在等本交路的车（{@link TimetableService#awaitsOwnVehicle}）：车在路上就不到期，晚点就晚发。
   * 那一班别的车本来就接不了，作废它只会让车到了终点无班可接、占着站台。
   */
  public Optional<Instant> expiryOf(SpawnTicket ticket) {
    if (ticket == null || ticket.id() == null) {
      return Optional.empty();
    }
    OwnedTicket owned = ownedTickets.get(ticket.id());
    if (owned == null || owned.intent().filter(timetableService::awaitsOwnVehicle).isPresent()) {
      return Optional.empty();
    }
    return owned.expiry();
  }

  /**
   * 本层还有没有这个交路意图的票在等车：出了票、还没派出，也没作废。
   *
   * <p>装进 {@link TimetableService#setPendingTicketProbe}：续班票不按时刻到期以后，"过了容差"不再等于"接不上"，回库闸要据此判断。
   *
   * @param intent 交路意图
   * @return 有这样一张票时为 true
   */
  public boolean hasPendingTicket(TicketIntent intent) {
    if (intent == null) {
      return false;
    }
    for (OwnedTicket owned : ownedTickets.values()) {
      if (owned.intent().filter(intent::equals).isPresent()) {
        return true;
      }
    }
    return false;
  }

  /** 发车侧回调：本层的票派给了某辆车。把车绑到交路上，意图随之摘掉。 */
  public void onDispatched(SpawnTicket ticket, String trainName) {
    if (ticket == null || ticket.id() == null) {
      return;
    }
    OwnedTicket owned = ownedTickets.get(ticket.id());
    TicketIntent intent = owned == null ? null : owned.intent().orElse(null);
    if (intent == null || timetableService == null) {
      return;
    }
    // 意图摘掉、到期作废：票已经派出去了，之后 complete 不再记 abandoned，也不会再被到期清理。
    ownedTickets.put(ticket.id(), OwnedTicket.dispatched());
    Optional<String> running = timetableService.runningVehicleFor(intent);
    if (running.isPresent()
        && timetableService.dutyBindingOf(trainName).filter(intent.key()::equals).isEmpty()) {
      // 出票到派出之间，交路已被别的车接下（重启后留在线上的车在门控上按时间绑回）：同一交路只能有一辆车，
      // 这辆不绑，按没有交路的车由回收处理。
      debugLogger.accept(
          "TIMETABLE_SPAWN_DUPLICATE kind="
              + intent.kind().name()
              + " duty="
              + intent.key().describe()
              + " train="
              + trainName
              + " running="
              + running.get());
      return;
    }
    timetableService.bindDuty(
        trainName,
        intent.key(),
        "ticket-" + intent.kind().name().toLowerCase(java.util.Locale.ROOT));
    timetableService.bindDispatchedTrip(trainName, intent, owned.trip());
    debugLogger.accept(
        "TIMETABLE_SPAWN_DISPATCHED kind="
            + intent.kind().name()
            + " duty="
            + intent.key().describe()
            + " tripIndex="
            + intent.tripIndex()
            + " train="
            + trainName);
  }

  /** 手动提前出车的结果类别。 */
  public enum EarlySpawnOutcome {
    /** 已出票：车照常经发车侧出库，在车库等到计划时刻再走。 */
    ISSUED,
    /** 这条线路不归时刻表发车。 */
    NOT_TIMETABLED,
    /** 这条线路没有设成可发车服务，出不了票。 */
    NO_SERVICE,
    /** 时限内没有从这个车库按这条线路开出的班次。 */
    NONE_UPCOMING,
    /** 下一班已经出票或已有车在跑：只提前出下一班，不往后找。 */
    ALREADY_OUT,
    /** 离下一班的计划发车还早于最早提前量。 */
    TOO_EARLY,
    /** 车库没有可用股道，或占用后会挡住别的车出库、回库。 */
    BLOCKED
  }

  /**
   * 手动提前出车的结果。
   *
   * @param outcome 结果类别
   * @param tripCode 下一班的车次（出库走行为它要去接的那一班，查不到时为交路号）；没找到下一班时为空串
   * @param plannedDeparture 下一班计划从车库发车的时刻；没找到下一班时为空
   * @param depotNode 出库的股道（仅 {@link EarlySpawnOutcome#ISSUED}）
   * @param blocker 选不出股道的原因（仅 {@link EarlySpawnOutcome#BLOCKED}）
   * @param ticket 出的票（仅 {@link EarlySpawnOutcome#ISSUED}）
   */
  public record EarlySpawn(
      EarlySpawnOutcome outcome,
      String tripCode,
      Optional<Instant> plannedDeparture,
      Optional<String> depotNode,
      Optional<EarlySpawnYard.Blocker> blocker,
      Optional<UUID> ticket) {
    private static EarlySpawn of(EarlySpawnOutcome outcome) {
      return new EarlySpawn(
          outcome, "", Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());
    }

    private static EarlySpawn about(EarlySpawnOutcome outcome, EarlyTarget target) {
      return new EarlySpawn(
          outcome,
          target.tripCode(),
          Optional.of(target.departure()),
          Optional.empty(),
          Optional.empty(),
          Optional.empty());
    }
  }

  /**
   * 手动提前出车：这条线路从这个车库开出的下一班（交路的出库走行，或首站就是车库的车次）现在就出票，计划时刻不变。
   *
   * <p>只提前下一班：下一班已经出票或已有车在跑时不往后找；离计划发车超过 {@code maxLead} 时不出。车在车库股道上一直等到计划时刻， 出库点由 {@code chooser}
   * 挑选：出库点写成 DYNAMIC 时在车库里挑一条，固定写法时用指定的股道；占掉后会挡住别的车出库、回库就不出。
   *
   * <p>票照常经发车侧实体化（闭塞、车队上限、启动恢复照查），出车后在车库扣到计划时刻再走（见 {@link SimpleTicketAssigner}）。 这一班到点时不再出第二张票。
   *
   * @param routeId 线路：出库走行线路、首班的载客线路，或首站就是车库的线路
   * @param depotNodeId 命令里指定的车库节点
   * @param now 当前时刻
   * @param horizon 往后找下一班找多远
   * @param maxLead 最多提前多久
   * @param chooser 挑股道
   */
  public EarlySpawn issueEarly(
      UUID routeId,
      String depotNodeId,
      Instant now,
      Duration horizon,
      Duration maxLead,
      EarlySpawnPlan.TrackChooser chooser) {
    if (timetableService == null
        || routeId == null
        || depotNodeId == null
        || now == null
        || horizon == null
        || maxLead == null
        || chooser == null
        || !managedRoutes().contains(routeId)) {
      return EarlySpawn.of(EarlySpawnOutcome.NOT_TIMETABLED);
    }
    Optional<EarlyTarget> next =
        nextDepotDeparture(
            routeId,
            planned -> planned.isEmpty() || sameDepot(planned, depotNodeId),
            now,
            now.plus(horizon));
    if (next.isEmpty()) {
      return EarlySpawn.of(EarlySpawnOutcome.NONE_UPCOMING);
    }
    return issueEarly(next.get(), depotNodeId, now, maxLead, chooser);
  }

  /**
   * 从这些股道开出的下一班（不分线路）现在就出票：列检员值守时用，车在股道上等到计划时刻，中间就是检查时间。其余与 {@link #issueEarly(UUID, String,
   * Instant, Duration, Duration, EarlySpawnPlan.TrackChooser)} 相同。
   *
   * @param acceptsTrack 计划出库的股道（节点写法）算不算在这里；只认计划写明股道的班次
   * @param now 当前时刻
   * @param horizon 往后找下一班找多远
   * @param maxLead 最多提前多久
   * @param chooser 挑股道
   */
  public EarlySpawn issueEarlyFromTracks(
      Predicate<String> acceptsTrack,
      Instant now,
      Duration horizon,
      Duration maxLead,
      EarlySpawnPlan.TrackChooser chooser) {
    if (timetableService == null
        || acceptsTrack == null
        || now == null
        || horizon == null
        || maxLead == null
        || chooser == null) {
      return EarlySpawn.of(EarlySpawnOutcome.NOT_TIMETABLED);
    }
    Optional<EarlyTarget> next =
        nextDepotDeparture(
            null,
            planned -> !planned.isEmpty() && acceptsTrack.test(planned),
            now,
            now.plus(horizon));
    if (next.isEmpty()) {
      return EarlySpawn.of(EarlySpawnOutcome.NONE_UPCOMING);
    }
    return issueEarly(next.get(), plannedTrackOf(next.get()), now, maxLead, chooser);
  }

  /** 任务板按股道汇总一小时内计划出库的车次，不出票、不挑股道。 */
  public record DepotForecast(Instant next, int count) {
    /** 合并同一股道或车库的时刻与工作量。 */
    public DepotForecast merge(DepotForecast other) {
      return new DepotForecast(next.isBefore(other.next) ? next : other.next, count + other.count);
    }
  }

  /** 所有车库共用一次时刻表遍历；只在主线程打开任务板时调用。 */
  public Map<String, DepotForecast> depotForecast(Instant now) {
    if (timetableService == null) {
      return Map.of();
    }
    Instant end = now.plus(Duration.ofHours(1));
    Map<String, DepotForecast> forecasts = new HashMap<>();
    for (TimetableService.DueLeg leg : timetableService.legsBetween(now, end)) {
      String track = leg.duty().startDepotNodeId();
      if (leg.kind() == RouteOperationType.CREATE && !track.isBlank()) {
        forecasts.merge(
            track.toUpperCase(java.util.Locale.ROOT),
            new DepotForecast(leg.departure(), 1),
            DepotForecast::merge);
      }
    }
    for (TimetableService.DueTrip trip : timetableService.tripsBetween(now, end)) {
      if (!cancelledFromOrigin(trip) && intentOf(trip).isPresent()) {
        depotStartOf(trip)
            .ifPresent(
                track ->
                    forecasts.merge(
                        track.toUpperCase(java.util.Locale.ROOT),
                        new DepotForecast(trip.departure(), 1),
                        DepotForecast::merge));
      }
    }
    return Map.copyOf(forecasts);
  }

  /** 计划从哪条股道出库。 */
  private String plannedTrackOf(EarlyTarget target) {
    return target
        .leg()
        .map(leg -> leg.duty().startDepotNodeId())
        .or(() -> target.trip().flatMap(this::depotStartOf))
        .orElse("");
  }

  private EarlySpawn issueEarly(
      EarlyTarget target,
      String depotNodeId,
      Instant now,
      Duration maxLead,
      EarlySpawnPlan.TrackChooser chooser) {
    if (alreadyIssued(target.intent())) {
      return EarlySpawn.about(EarlySpawnOutcome.ALREADY_OUT, target);
    }
    if (target.departure().isAfter(now.plus(maxLead))) {
      return EarlySpawn.about(EarlySpawnOutcome.TOO_EARLY, target);
    }
    Optional<SpawnTicket> built =
        target.leg().isPresent()
            ? buildLegTicket(target.leg().get())
            : target.trip().flatMap(this::buildTicket);
    if (built.isEmpty()) {
      return EarlySpawn.of(EarlySpawnOutcome.NO_SERVICE);
    }
    SpawnTicket planned = built.get();
    SpawnTicket draft =
        new SpawnTicket(
                planned.id(),
                planned.service(),
                planned.dueAt(),
                now,
                0,
                planned.sequenceNumber(),
                planned.selectedDepotNodeId(),
                Optional.empty(),
                planned.serviceTripId(),
                TripSource.MANUAL,
                planned.priority())
            .withConsist(planned.consist());
    EarlySpawnPlan plan =
        new EarlySpawnPlan(
            draft,
            depotNodeId,
            target.tripCode(),
            target.departure(),
            departuresBefore(now, target),
            arrivalsBefore(now, target));
    EarlySpawnYard.Decision decision = chooser.choose(plan);
    if (decision.blocker().isPresent()) {
      debugLogger.accept(
          "TIMETABLE_SPAWN_EARLY_BLOCKED trip="
              + target.tripCode()
              + " route="
              + planned.service().routeId()
              + " depot="
              + depotNodeId
              + " reason="
              + decision.blocker().get());
      return new EarlySpawn(
          EarlySpawnOutcome.BLOCKED,
          target.tripCode(),
          Optional.of(target.departure()),
          Optional.empty(),
          decision.blocker(),
          Optional.empty());
    }
    String track = decision.track().orElseThrow();
    // DYNAMIC 出库点保留写法：发车侧每次出车前按它重新挑股道（见 SimpleTicketAssigner#prepareDepotSpawn）。
    SpawnService pinnedService =
        SpawnDirectiveParser.isDynamicTarget(draft.service().depotNodeId())
            ? draft.service()
            : withDepot(draft.service(), track);
    SpawnTicket early =
        new SpawnTicket(
                draft.id(),
                pinnedService,
                draft.dueAt(),
                now,
                0,
                draft.sequenceNumber(),
                Optional.of(track),
                Optional.empty(),
                draft.serviceTripId(),
                TripSource.MANUAL,
                draft.priority())
            .withConsist(draft.consist());
    track(early, Optional.of(target.intent()), target.trip());
    retryQueue.add(early);
    debugLogger.accept(
        "TIMETABLE_SPAWN_EARLY trip="
            + target.tripCode()
            + " route="
            + planned.service().routeId()
            + " depot="
            + track
            + " plannedDeparture="
            + planned.dueAt()
            + " ticket="
            + early.id());
    return new EarlySpawn(
        EarlySpawnOutcome.ISSUED,
        target.tripCode(),
        Optional.of(target.departure()),
        Optional.of(track),
        Optional.empty(),
        Optional.of(early.id()));
  }

  /**
   * 提前出车要开的那一班。
   *
   * @param intent 交路意图
   * @param leg 出库走行；首站就是车库的车次为空
   * @param trip 首站就是车库的车次；出库走行为空
   * @param departure 计划从车库发车的时刻
   * @param tripCode 车次（出库走行为它要去接的那一班，查不到时为交路号）
   */
  private record EarlyTarget(
      TicketIntent intent,
      Optional<TimetableService.DueLeg> leg,
      Optional<TimetableService.DueTrip> trip,
      Instant departure,
      String tripCode) {}

  /**
   * 这条线路（{@code routeId} 为空时不分线路）从这些股道开出的下一班：已出票、已有车在跑的也算（交给调用方判断），整趟取消的不算。计划时刻已过、票还在等出库的那一班
   * 仍是下一班（往回看 assign-tolerance，过了它票就作废了）。
   *
   * @param acceptsPlanned 计划出库的股道算不算；交路没写明股道时传入空串
   */
  private Optional<EarlyTarget> nextDepotDeparture(
      UUID routeId, Predicate<String> acceptsPlanned, Instant now, Instant to) {
    Instant from = now.minus(timetableService.settings().assignTolerance());
    TimetableService.DueLeg nextLeg = null;
    for (TimetableService.DueLeg leg : timetableService.legsBetween(from, to)) {
      String plannedDepot = leg.duty().startDepotNodeId();
      if (leg.kind() == RouteOperationType.CREATE
          && (leg.departure().isAfter(now) || hasPendingTicket(legIntent(leg)))
          && (routeId == null
              || routeId.equals(leg.routeId())
              || routeId.equals(firstTripRouteOf(leg)))
          && acceptsPlanned.test(plannedDepot)
          && (nextLeg == null || leg.departure().isBefore(nextLeg.departure()))) {
        nextLeg = leg;
      }
    }
    TimetableService.DueTrip nextTrip = null;
    for (TimetableService.DueTrip trip : timetableService.tripsBetween(from, to)) {
      boolean fromThisDepot = depotStartOf(trip).filter(acceptsPlanned).isPresent();
      if (fromThisDepot
          && (routeId == null || routeId.equals(trip.trip().routeId()))
          && !cancelledFromOrigin(trip)
          && intentOf(trip).isPresent()
          && (trip.departure().isAfter(now)
              || intentOf(trip).filter(this::hasPendingTicket).isPresent())
          && (nextTrip == null || trip.departure().isBefore(nextTrip.departure()))) {
        nextTrip = trip;
      }
    }
    if (nextLeg != null
        && (nextTrip == null || !nextTrip.departure().isBefore(nextLeg.departure()))) {
      TicketIntent intent = legIntent(nextLeg);
      String tripCode =
          timetableService
              .tripOfIntent(intent)
              .map(due -> due.trip().tripCode())
              .orElse(nextLeg.duty().dutyCode());
      return Optional.of(
          new EarlyTarget(
              intent, Optional.of(nextLeg), Optional.empty(), nextLeg.departure(), tripCode));
    }
    if (nextTrip != null) {
      return Optional.of(
          new EarlyTarget(
              intentOf(nextTrip).orElseThrow(),
              Optional.empty(),
              Optional.of(nextTrip),
              nextTrip.departure(),
              nextTrip.trip().tripCode()));
    }
    return Optional.empty();
  }

  /**
   * 提前出的车等在车库期间（到它的计划时刻为止）要出库的别的票：已在队列里等出库的、时刻表的出库走行与车次、按间隔发车线路的预测。
   *
   * <p>不从车库出车的票（折返复用）也列进来，由挑股道一侧按线路首站判断。已出票、已有车在跑的班次不再列：前者已在队列里，后者已经占着股道或已经开走。
   */
  private List<SpawnTicket> departuresBefore(Instant now, EarlyTarget target) {
    return departuresBefore(now, target.departure(), Optional.of(target.intent()));
  }

  private List<SpawnTicket> departuresBefore(
      Instant now, Instant until, Optional<TicketIntent> excluded) {
    Set<UUID> managed = managedRoutes();
    List<SpawnTicket> out = new ArrayList<>();
    for (SpawnTicket queued : snapshotQueue()) {
      if (queued == null || queued.service() == null) {
        continue;
      }
      OwnedTicket owned = ownedTickets.get(queued.id());
      if (owned == null && managed.contains(queued.service().routeId())) {
        // 受管辖线路的间隔票会在出票时被拦下，不会出车。
        continue;
      }
      if (owned != null && excluded.isPresent() && owned.intent().equals(excluded)) {
        continue;
      }
      out.add(queued);
    }
    out.addAll(plannedDepartures(now, until, excluded));
    return out;
  }

  /** 与提前出车共用未出票的短期预测，不复制待发队列，不分配正式票号或登记 ETA 意图。 */
  List<SpawnTicket> plannedDepartures(Instant now, Instant until, Optional<TicketIntent> excluded) {
    Set<UUID> managed = timetableService == null ? Set.of() : managedRoutes();
    if (managed.isEmpty()) {
      return delegate instanceof SpawnForecastSupport forecast
          ? forecast.snapshotForecast(now, Duration.between(now, until), MAX_FORECAST_PER_SERVICE)
          : List.of();
    }
    List<SpawnTicket> out = new ArrayList<>();
    for (TimetableService.DueLeg leg : timetableService.legsBetween(now, until)) {
      TicketIntent intent = legIntent(leg);
      if (leg.kind() == RouteOperationType.CREATE
          && excluded.filter(intent::equals).isEmpty()
          && !alreadyIssued(intent)) {
        yardDeparture(leg.routeId(), leg.departure(), Optional.empty()).ifPresent(out::add);
      }
    }
    for (TimetableService.DueTrip trip : timetableService.tripsBetween(now, until)) {
      Optional<TicketIntent> intent = intentOf(trip);
      if (!cancelledFromOrigin(trip)
          && intent.filter(timetableService::missingColdStartStock).isEmpty()
          && (excluded.isEmpty() || !intent.equals(excluded))
          && intent.filter(this::alreadyIssued).isEmpty()) {
        yardDeparture(
                trip.trip().routeId(),
                trip.departure(),
                trip.timetable().tripPlan(trip.trip()).flatMap(plan -> plan.depotNodeId()))
            .ifPresent(out::add);
      }
    }
    if (delegate instanceof SpawnForecastSupport forecast && until.isAfter(now)) {
      for (SpawnTicket predicted :
          forecast.snapshotForecast(now, Duration.between(now, until), MAX_FORECAST_PER_SERVICE)) {
        if (predicted != null
            && predicted.service() != null
            && !managed.contains(predicted.service().routeId())) {
          out.add(predicted);
        }
      }
    }
    return out;
  }

  /** 股道预测只需要出库地点与时间，不分配正式发车序号，也不触发交路编组决策。 */
  private Optional<SpawnTicket> yardDeparture(
      UUID route, Instant departure, Optional<String> depot) {
    return findService(route)
        .map(
            service ->
                new SpawnTicket(
                    UUID.randomUUID(),
                    depot.map(node -> withDepot(service, node)).orElse(service),
                    departure,
                    departure,
                    0,
                    0L,
                    depot,
                    Optional.empty()));
  }

  /** 提前出的车等在车库期间按时刻表回库的交路（不含它自己的交路）。 */
  private List<EarlySpawnPlan.DepotArrival> arrivalsBefore(Instant now, EarlyTarget target) {
    return arrivalsBefore(now, target.departure(), Optional.of(target.intent().key()));
  }

  private List<EarlySpawnPlan.DepotArrival> arrivalsBefore(
      Instant now, Instant until, Optional<TimetableService.DutyKey> excluded) {
    List<EarlySpawnPlan.DepotArrival> out = new ArrayList<>();
    for (TimetableService.DueArrival arrival : timetableService.depotArrivalsBetween(now, until)) {
      boolean own =
          excluded
              .filter(
                  intent ->
                      arrival.timetable().id().equals(intent.timetableId())
                          && arrival.duty().id().equals(intent.dutyId())
                          && arrival.serviceDate().equals(intent.serviceDate()))
              .isPresent();
      if (!own) {
        out.add(
            new EarlySpawnPlan.DepotArrival(
                arrival.duty().dutyCode(),
                arrival.routeId(),
                arrival.duty().endDepotNodeId(),
                arrival.at()));
      }
    }
    return out;
  }

  /** 回库车只读复用提前出车的预测窗口。不构造提前出车请求，不出票，不改队列。 */
  public Instant returnInspectionUntil(
      SimpleTicketAssigner assigner, String train, String track, Instant now, Instant limit) {
    if (managedRoutes().isEmpty()) {
      return now;
    }
    Instant horizon = limit.plus(SimpleTicketAssigner.RETURN_CLEARANCE);
    return assigner.returnInspectionUntil(
        train,
        track,
        now,
        limit,
        departuresBefore(now, horizon, Optional.empty()),
        arrivalsBefore(now, horizon, timetableService.dutyBindingOf(train)));
  }

  /** 新入队的出库票和已进回库进路的列车均先于列检，不重复生成发车预测。 */
  public boolean returnClear(
      SimpleTicketAssigner assigner, String train, String track, Instant now) {
    return !managedRoutes().isEmpty() && assigner.returnClear(train, track, now, snapshotQueue());
  }

  /** 出库走行要去接的那一班的线路：命令里写的是首班的载客线路时，同样认成这条出库走行。 */
  private UUID firstTripRouteOf(TimetableService.DueLeg leg) {
    return timetableService
        .tripOfIntent(legIntent(leg))
        .map(due -> due.trip().routeId())
        .orElse(null);
  }

  /**
   * 车次从车库始发（线路首站 CRET）时的车库节点；由终点站待命车接班、或经出库走行接车的车次为空。起点在车库股道上的折返点不算，判法同 {@link
   * TimetableService#startsAtDepot}。
   */
  private Optional<String> depotStartOf(TimetableService.DueTrip trip) {
    return trip.timetable()
        .tripPlan(trip.trip())
        .filter(timetableService::startsAtDepot)
        .map(plan -> plan.depotNodeId().orElse(plan.originNodeId()));
  }

  /** 同一个车库：节点相同，或只是股道不同。 */
  private static boolean sameDepot(String a, String b) {
    if (a.equalsIgnoreCase(b)) {
      return true;
    }
    int ai = a.lastIndexOf(':');
    int bi = b.lastIndexOf(':');
    return ai > 0 && bi > 0 && a.substring(0, ai).equalsIgnoreCase(b.substring(0, bi));
  }

  /** 已出过票（还在等车），或交路已经有车在跑。 */
  private boolean alreadyIssued(TicketIntent intent) {
    return hasPendingTicket(intent) || timetableService.runningVehicleFor(intent).isPresent();
  }

  /**
   * 提前出的车在车库等候时写进列车标签的交路意图，重启后据此把车重新绑回交路（见 {@link #restoreEarlyHold}）。
   *
   * @param ticket 提前出车的票
   * @return 本层的票、且还带着交路意图时为它的写法
   */
  public Optional<String> earlyHoldToken(SpawnTicket ticket) {
    if (ticket == null || ticket.id() == null) {
      return Optional.empty();
    }
    return Optional.ofNullable(ownedTickets.get(ticket.id()))
        .flatMap(OwnedTicket::intent)
        .map(TimetableSpawnManager::formatIntent);
  }

  /**
   * 重启后把在车库等候的提前出车重新绑回交路：交路记录只在内存里，不绑回去的话，这一班到点时会再出一辆车。
   *
   * <p>交路已经有别的车在跑时不绑（同一交路只能有一辆车）。
   *
   * @param trainName 列车名
   * @param token {@link #earlyHoldToken} 写下的交路意图
   * @return 绑上时为 true
   */
  public boolean restoreEarlyHold(String trainName, String token) {
    if (timetableService == null || trainName == null) {
      return false;
    }
    Optional<TicketIntent> parsed = parseIntent(token);
    if (parsed.isEmpty()) {
      debugLogger.accept("TIMETABLE_SPAWN_EARLY_RESTORE_SKIP reason=bad-token train=" + trainName);
      return false;
    }
    TicketIntent intent = parsed.get();
    if (timetableService.dutyBindingOf(trainName).filter(intent.key()::equals).isPresent()) {
      return true;
    }
    if (timetableService.tripOfIntent(intent).isEmpty()) {
      // 时刻表重新发布过：旧交路已不存在，绑上去车就只能等一个永远不会出票的交路。
      debugLogger.accept(
          "TIMETABLE_SPAWN_EARLY_RESTORE_SKIP reason=duty-gone train="
              + trainName
              + " duty="
              + intent.key().describe());
      return false;
    }
    Optional<String> running = timetableService.runningVehicleFor(intent);
    if (running.isPresent()) {
      debugLogger.accept(
          "TIMETABLE_SPAWN_EARLY_RESTORE_SKIP reason=duty-running train="
              + trainName
              + " running="
              + running.get()
              + " duty="
              + intent.key().describe());
      return false;
    }
    timetableService.bindDuty(trainName, intent.key(), "early-spawn-restore");
    Optional<TimetableService.DueTrip> trip =
        intent.kind() == RouteOperationType.OPERATION
            ? timetableService.tripOfIntent(intent)
            : Optional.empty();
    timetableService.bindDispatchedTrip(trainName, intent, trip);
    debugLogger.accept(
        "TIMETABLE_SPAWN_EARLY_RESTORED train="
            + trainName
            + " duty="
            + intent.key().describe()
            + " kind="
            + intent.kind().name());
    return true;
  }

  /**
   * 出车前复查提前出车的股道：按票的计划时刻重新收集车库窗口内别的车的使用。命令出票到实际出车之间可能隔了一阵（车队上限、闭塞、每拍名额）， 车库情况会变。
   *
   * @param ticket 提前出车的票
   * @param now 当前时刻
   * @return 本层的提前出车票、且还带着交路意图时为复查用的计划
   */
  public Optional<EarlySpawnPlan> earlyRecheckPlan(SpawnTicket ticket, Instant now) {
    if (timetableService == null || ticket == null || ticket.id() == null || now == null) {
      return Optional.empty();
    }
    OwnedTicket owned = ownedTickets.get(ticket.id());
    if (owned == null || owned.intent().isEmpty()) {
      return Optional.empty();
    }
    EarlyTarget target =
        new EarlyTarget(owned.intent().get(), Optional.empty(), owned.trip(), ticket.dueAt(), "");
    String spec = ticket.service().depotNodeId();
    String requested =
        SpawnDirectiveParser.isDynamicTarget(spec)
            ? ticket.selectedDepotNodeId().orElse(spec)
            : spec;
    return Optional.of(
        new EarlySpawnPlan(
            ticket,
            requested,
            "",
            ticket.dueAt(),
            departuresBefore(now, target),
            arrivalsBefore(now, target)));
  }

  static String formatIntent(TicketIntent intent) {
    return intent.timetableId()
        + ","
        + intent.dutyId()
        + ","
        + intent.serviceDate()
        + ","
        + intent.kind().name()
        + ","
        + intent.tripIndex();
  }

  static Optional<TicketIntent> parseIntent(String token) {
    if (token == null) {
      return Optional.empty();
    }
    String[] parts = token.trim().split(",");
    if (parts.length != 5) {
      return Optional.empty();
    }
    try {
      return Optional.of(
          new TicketIntent(
              UUID.fromString(parts[0]),
              UUID.fromString(parts[1]),
              LocalDate.parse(parts[2]),
              RouteOperationType.valueOf(parts[3]),
              Integer.parseInt(parts[4])));
    } catch (RuntimeException ex) {
      return Optional.empty();
    }
  }

  /** 按需票在底层队列。涉及本层的时刻表重试票已在提交前拦截。 */
  @Override
  public void afterOperatorRename(OperatorDispatchRename rename) {
    delegate.afterOperatorRename(rename);
  }

  @Override
  public SpawnPlan snapshotPlan() {
    return delegate.snapshotPlan();
  }

  @Override
  public int queuedTicketCount() {
    return delegate.queuedTicketCount() + retryQueue.size();
  }

  @Override
  public List<SpawnTicket> snapshotQueue() {
    List<SpawnTicket> out = new ArrayList<>(delegate.snapshotQueue());
    out.addAll(retryQueue);
    return List.copyOf(out);
  }

  @Override
  public ReplacementSnapshot snapshotForReplacement() {
    return delegate.snapshotForReplacement();
  }

  @Override
  public void restoreForReplacement(
      ReplacementSnapshot snapshot, List<SpawnTicket> additionalTickets, Instant restoredAt) {
    delegate.restoreForReplacement(snapshot, additionalTickets, restoredAt);
  }

  @Override
  public SpawnResetResult reset(Instant now) {
    int cleared = retryQueue.size();
    retryQueue.clear();
    ownedTickets.clear();
    missingServiceWarned.clear();
    serviceIndex = ServiceIndex.EMPTY;
    forecastIntents = IntentBook.fresh();
    lastPoll = now;
    if (delegate instanceof SpawnResetSupport resetSupport) {
      SpawnResetResult inner = resetSupport.reset(now);
      return new SpawnResetResult(
          inner.clearedQueue() + cleared, inner.clearedStates(), inner.planReset());
    }
    return new SpawnResetResult(cleared, 0, false);
  }

  /**
   * 接入发车计划里没有的交路的发车服务（解编 GOTO 指向的支线按交路现拼）：解下的车接的班次照样出票，站牌照样列出表定班次。
   *
   * @param services 交路 → 发车服务；传 null 表示断开
   */
  public void setUnplannedServices(
      java.util.function.Function<UUID, Optional<SpawnService>> services) {
    this.unplannedServices = services == null ? routeId -> Optional.empty() : services;
  }

  /**
   * 接入写了联挂的主干交路联挂之后的整列编组：主干首班要挂的回程支线没有车（{@link TimetableService#feederMissing}）时，出车就出整列，拆挂链下一圈自己接上。
   *
   * @param consists 交路 → 整列的出车编组写法；传 null 表示断开
   */
  public void setFullConsists(java.util.function.Function<UUID, Optional<String>> consists) {
    this.fullConsists = consists == null ? routeId -> Optional.empty() : consists;
  }

  /** 主干交路首班要挂的回程支线没车：出车出联挂之后的整列（首班交路的出车编组）。不是这种情况时为空。 */
  private Optional<String> joinlessConsist(
      org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.Timetable timetable,
      org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.VehicleDuty duty,
      java.time.LocalDate serviceDate) {
    if (duty.tripIds().isEmpty()
        || !timetableService.feederMissing(
            new TimetableService.DutyKey(timetable.id(), duty.id(), serviceDate))) {
      return Optional.empty();
    }
    return timetable
        .trip(duty.tripIds().get(0))
        .flatMap(first -> fullConsists.apply(first.routeId()));
  }

  /** 出票时发车计划里没有这条交路怎么办：解编生出的交路（解下的车接的班次）用现拼的服务，其余不出。 */
  private java.util.function.Function<UUID, Optional<SpawnService>> issuingFallback(
      TimetableService.DueTrip due) {
    boolean bySplit =
        due.trip()
            .dutyId()
            .flatMap(due.timetable()::duty)
            .map(duty -> duty.coupling().startsBySplit())
            .orElse(false);
    return bySplit ? unplannedServices : routeId -> Optional.empty();
  }

  @Override
  public List<SpawnTicket> snapshotForecast(Instant now, Duration horizon, int maxPerService) {
    List<SpawnTicket> delegated =
        delegate instanceof SpawnForecastSupport forecast
            ? forecast.snapshotForecast(now, horizon, maxPerService)
            : List.of();
    if (timetableService == null || now == null || horizon == null || horizon.isNegative()) {
      return delegated;
    }
    Set<UUID> managed = managedRoutes();
    if (managed.isEmpty()) {
      return delegated;
    }
    List<String> source = publishedFingerprint();
    // 受管辖 route 的 headway 预测是错的——那条线已经不按 headway 发车了。换成表定时刻。
    List<SpawnTicket> out = new ArrayList<>();
    for (SpawnTicket ticket : delegated) {
      if (ticket == null
          || ticket.service() == null
          || !managed.contains(ticket.service().routeId())) {
        out.add(ticket);
      }
    }
    Map<String, TicketIntent> intents = new HashMap<>();
    for (TimetableService.DueTrip due : timetableService.tripsBetween(now, now.plus(horizon))) {
      var dueIntent = intentOf(due);
      if (!cancelledFromOrigin(due)
          && dueIntent.filter(timetableService::missingColdStartStock).isEmpty()) {
        buildTicket(due, unplannedServices)
            .ifPresent(
                built -> {
                  out.add(built);
                  dueIntent.ifPresent(
                      intent -> built.serviceTripId().ifPresent(trip -> intents.put(trip, intent)));
                });
      }
    }
    for (TimetableService.DueLeg due : timetableService.legsBetween(now, now.plus(horizon))) {
      buildLegTicket(due)
          .ifPresent(
              built -> {
                out.add(built);
                built.serviceTripId().ifPresent(trip -> intents.put(trip, legIntent(due)));
              });
    }
    IntentBook book = currentIntents();
    if (book.source().equals(source)) {
      LocalDate stale = LocalDate.ofInstant(now, ZoneId.systemDefault()).minusDays(1);
      book.intents().values().removeIf(intent -> intent.serviceDate().isBefore(stale));
      book.intents().putAll(intents);
    }
    // 预测期间时刻表换了：这一轮算的是旧表，不记
    return List.copyOf(out);
  }

  @Override
  public Optional<NextDeparture> nextDepartureOf(String trainName) {
    if (timetableService == null) {
      return Optional.empty();
    }
    return timetableService
        .nextDepartureOf(trainName)
        .map(due -> new NextDeparture(due.trip().routeId(), due.departure(), serviceTripIdOf(due)));
  }

  /** 给同批已就绪折返票一次相邻交换机会。沿用原票槽，跨股道比较，不移动其他站的票。 不扣车、不动已认领事务；快车尝试失败，慢车仍在本轮检查。每站每轮最多提升一位。 */
  <T> List<T> orderReadyDepartures(
      List<T> entries, Function<T, SpawnTicket> extract, LayoverRegistry registry, Instant now) {
    if (entries.size() < 2 || registry == null || ownedTickets.size() < 2) {
      return entries;
    }
    record Slot(int position, String node, TimetableService.DueTrip departure) {}
    Map<String, Slot> previous = new HashMap<>();
    Set<String> promoted = new HashSet<>();
    List<T> ordered = entries;
    for (int i = 0; i < entries.size(); i++) {
      SpawnTicket ticket = extract.apply(entries.get(i));
      if (ticket == null
          || ticket.priority() != 0
          || !ticket.timetableDriven()
          || ticket.source() != TripSource.SCHEDULED
          || ticket.notBefore().isAfter(now)) {
        continue;
      }
      OwnedTicket owned = ownedTickets.get(ticket.id());
      if (owned == null || owned.intent().isEmpty()) {
        continue;
      }
      var intent = owned.intent().get();
      if (intent.kind() == RouteOperationType.CREATE) {
        continue;
      }
      var train = timetableService.awaitedVehicle(intent).flatMap(registry::get);
      if (train.isEmpty()
          || train.get().dispatchAttempt().isPresent()
          || train.get().readyAt().isAfter(now)
          || train.get().training()
          || train.get().tags().containsKey("FTA_PRIORITY")
          || train.get().tags().containsKey(SimpleTicketAssigner.TAG_CALLED_TRAIN)) {
        continue;
      }
      String node = train.get().locationNodeId().value();
      var group =
          TerminalKeyResolver.extractStationKey(node)
              .filter(key -> key.contains(":s:") && node.lastIndexOf(':') == key.length());
      if (group.isEmpty() || promoted.contains(group.get())) {
        continue;
      }
      var due = timetableService.readyDepartureFor(intent, train.get().trainName());
      if (due.isEmpty()
          || !due.get().trip().routeId().equals(ticket.service().routeId())
          || !due.get().departure().equals(ticket.firstDueAt())
          || due.get().trip().dutyId().filter(intent.dutyId()::equals).isEmpty()) {
        continue;
      }
      Slot before = previous.put(group.get(), new Slot(i, node, due.get()));
      if (before != null
          && !before.node().equalsIgnoreCase(node)
          && timetableService.preferFollowingDeparture(
              before.departure(), due.get(), group.get(), now)) {
        if (ordered == entries) {
          ordered = new ArrayList<>(entries);
        }
        java.util.Collections.swap(ordered, before.position(), i);
        promoted.add(group.get());
      }
    }
    return ordered;
  }

  @Override
  public Optional<String> awaitedVehicleOf(SpawnTicket ticket) {
    return ticketIntentOf(ticket).flatMap(timetableService::awaitedVehicle);
  }

  @Override
  public Optional<String> plannedPlatformOf(SpawnTicket ticket, int stopIndex) {
    return ticketIntentOf(ticket)
        .flatMap(intent -> timetableService.plannedPlatform(intent, stopIndex));
  }

  /**
   * 站牌行的车次标识（{@link SpawnTicket#serviceTripId()}）对应的交路意图：预测时记下的优先（保留到服务日过去），其次是已出、还没派出的票。
   *
   * @param serviceTripId 车次标识
   */
  public Optional<TicketIntent> intentOfServiceTrip(String serviceTripId) {
    if (serviceTripId == null || serviceTripId.isBlank() || timetableService == null) {
      return Optional.empty();
    }
    TicketIntent forecast = currentIntents().intents().get(serviceTripId);
    if (forecast != null) {
      return Optional.of(forecast);
    }
    for (OwnedTicket owned : ownedTickets.values()) {
      if (owned.intent().isPresent()
          && owned
              .trip()
              .map(TimetableSpawnManager::serviceTripIdOf)
              .filter(serviceTripId::equals)
              .isPresent()) {
        return owned.intent();
      }
    }
    return Optional.empty();
  }

  /**
   * 交路首班的车次标识（与站牌票据、预测行同一口径）：解编时解下那一段接着跑子交路，站牌据此认出那一班就是分行出去的那几节车。
   *
   * @param duty 交路
   * @return 查不到表、交路，交路没有班次或首班已取消时为空
   */
  public Optional<String> firstServiceTripOf(TimetableService.DutyKey duty) {
    return timetableService == null
        ? Optional.empty()
        : timetableService.firstTripOf(duty).map(TimetableSpawnManager::serviceTripIdOf);
  }

  /** 这张票的交路意图：已出的票按登记的意图，其余按预测时记下的意图（按车次标识）；别层的票为空。 */
  public Optional<TicketIntent> ticketIntentOf(SpawnTicket ticket) {
    if (ticket == null || ticket.id() == null || timetableService == null) {
      return Optional.empty();
    }
    OwnedTicket owned = ownedTickets.get(ticket.id());
    if (owned != null) {
      return owned.intent();
    }
    Map<String, TicketIntent> forecast = currentIntents().intents();
    return ticket.serviceTripId().map(forecast::get);
  }

  /**
   * 预测意图本：记下时的已发布时刻表指纹与意图。
   *
   * @param source 已发布时刻表的指纹（{@link #publishedFingerprint()}）
   * @param intents 车次标识 → 交路意图
   */
  private record IntentBook(
      List<String> source, java.util.concurrent.ConcurrentMap<String, TicketIntent> intents) {

    /** 空的一本；指纹对不上任何真实指纹，第一次用时换成当前的。 */
    static IntentBook fresh() {
      return new IntentBook(List.of("-"), new java.util.concurrent.ConcurrentHashMap<>());
    }
  }

  /** 此刻有效的意图本：已发布时刻表与记下时不同就换一本空的。 */
  private IntentBook currentIntents() {
    List<String> source = publishedFingerprint();
    IntentBook book = forecastIntents;
    if (!book.source().equals(source)) {
      book = new IntentBook(source, new java.util.concurrent.ConcurrentHashMap<>());
      forecastIntents = book;
    }
    return book;
  }

  /** 已发布时刻表的指纹：各表的 ID 与更新时刻（重新发布沿用 ID、更新时刻会变）。 */
  private List<String> publishedFingerprint() {
    if (timetableService == null) {
      return List.of();
    }
    return timetableService.publishedTimetables().stream()
        .map(timetable -> timetable.id() + "@" + timetable.updatedAt())
        .toList();
  }

  /** 一趟车对应票据的车次标识：带客出入库由交路的走行票开出，标识跟走行票走（交路号 + 服务日）； 其余按车次号 + 起点发车日历日。 */
  private static String serviceTripIdOf(TimetableService.DueTrip due) {
    LocalDate date =
        due.timetable().isLegTrip(due.trip())
            ? due.timetable().serviceDayOf(due.trip(), due.serviceDate())
            : due.serviceDate();
    return boardTripKey(due.timetable(), due.trip()) + "-" + date;
  }

  /** 同一张表每日重复的票据键。带客出入库票用车辆交路及走行方向，普通班次用车次号。 */
  public static String boardTripKey(Timetable table, TimetableTrip trip) {
    String code = trip.tripCode();
    if (table.isLegTrip(trip)) {
      code =
          trip.dutyId()
              .flatMap(table::duty)
              .map(
                  duty ->
                      duty.dutyCode()
                          + "-"
                          + table.routePlan(trip.routeId()).orElseThrow().kind().name())
              .orElse(code);
    }
    return ticketKey(table.code(), code);
  }

  /** 去掉票据最后的 ISO 日期。保留表名和车次号中的连字符，不能按横线拆字段。 */
  public static Optional<String> boardTripKey(String id) {
    int end = id.length() - 11;
    if (!id.startsWith(SpawnTicket.TIMETABLE_TRIP_PREFIX)
        || end <= SpawnTicket.TIMETABLE_TRIP_PREFIX.length()
        || id.charAt(end) != '-') {
      return Optional.empty();
    }
    try {
      LocalDate.parse(id.substring(end + 1));
      return Optional.of(id.substring(0, end));
    } catch (java.time.format.DateTimeParseException invalid) {
      return Optional.empty();
    }
  }

  private static String ticketKey(String timetableCode, String code) {
    return SpawnTicket.TIMETABLE_TRIP_PREFIX + timetableCode + "-" + code;
  }

  private static String tripTicketId(String timetableCode, String tripCode, LocalDate date) {
    return ticketKey(timetableCode, tripCode) + "-" + date;
  }

  private static TicketIntent legIntent(TimetableService.DueLeg leg) {
    return new TicketIntent(
        leg.timetable().id(), leg.duty().id(), leg.serviceDate(), leg.kind(), 0);
  }

  /** 整趟取消的车次不再出票或预测，站牌读取已有的取消记录；首站序号不一定是零。 */
  private boolean cancelledFromOrigin(TimetableService.DueTrip due) {
    return timetableService
        .cancellationOf(due.timetable().id(), due.trip().id(), due.serviceDate())
        .filter(
            cancellation ->
                cancellation.scope() == TripCancellations.Scope.FULL || cancellation.covers(0))
        .isPresent();
  }

  /** 底层间隔票会分多轮出队。站牌不应提前展示将被拦下的票，表定重试票和按需加开仍保留。 */
  @Override
  public boolean supersededForBoard(SpawnTicket ticket) {
    return timetableService != null
        && supersededByTimetable(ticket, managedRoutes())
        && !ownedTickets.containsKey(ticket.id());
  }

  /** 只对底层计划生成的票应用按表接管规则，派车与待发预测共用。 */
  private static boolean supersededByTimetable(SpawnTicket ticket, Set<UUID> managed) {
    return ticket != null
        && ticket.service() != null
        && ticket.source() != TripSource.ON_DEMAND
        && managed.contains(ticket.service().routeId());
  }

  private Set<UUID> managedRoutes() {
    TimetableService.Settings settings = timetableService.settings();
    if (!settings.enabled() || !settings.spawnEnabled()) {
      return Set.of();
    }
    // 直接读取已发布的不可变快照，避免每张待发票都复制一次线路集合。
    return timetableService.managedRoutes();
  }

  private List<SpawnTicket> drainRetries(Instant now) {
    if (retryQueue.isEmpty()) {
      return List.of();
    }
    List<SpawnTicket> ready = new ArrayList<>();
    List<SpawnTicket> deferred = new ArrayList<>();
    SpawnTicket ticket;
    while ((ticket = retryQueue.poll()) != null) {
      OwnedTicket owned = ownedTickets.get(ticket.id());
      Optional<Instant> expiry = expiryOf(ticket);
      // 替补的最晚出库时刻仍可派原票，与首次选班一致。此刻若还在退避，不能弃票重开来绕过退避。
      if (expiry.isPresent()
          && (owned != null && owned.replacement()
              ? now.isAfter(expiry.get())
              : !now.isBefore(expiry.get()))) {
        complete(ticket);
        continue;
      }
      if (ticket.notBefore().isAfter(now)) {
        deferred.add(ticket);
        continue;
      }
      if (owned != null && owned.replacement()) {
        var intent = owned.intent().orElseThrow();
        UUID route = ticket.service().routeId();
        if (!ticket.service().equals(currentServices().byRoute().get(route))
            || !timetableService.canRetryReplacement(intent, route)) {
          // 撤掉旧出库申请，不经 complete 连带取消已由原车接回的展示班次。
          ownedTickets.remove(ticket.id());
          timetableService.replacementAbandoned(intent);
          continue;
        }
      }
      ready.add(ticket);
    }
    retryQueue.addAll(deferred);
    return ready;
  }

  private List<SpawnTicket> buildTimetableTickets(Instant from, Instant to) {
    List<TimetableService.DueTrip> due =
        from == null ? List.of() : timetableService.dueTrips(from, to);
    List<TimetableService.DueLeg> legs =
        from == null ? List.of() : timetableService.dueLegs(from, to);
    var continuations =
        timetableService.drainRecoveredContinuations(
            to, routeId -> findService(routeId).isPresent());
    if (!continuations.isEmpty()) {
      due = new ArrayList<>(due);
      due.addAll(continuations);
    }
    List<TimetableService.DueLeg> missed =
        timetableService.drainRecoveredReturns(to, routeId -> findService(routeId).isPresent());
    if (!missed.isEmpty()) {
      legs = new ArrayList<>(legs);
      legs.addAll(missed);
    }
    if (due.isEmpty() && legs.isEmpty()) {
      return List.of();
    }
    List<SpawnTicket> out = new ArrayList<>(due.size() + legs.size());
    // 走行票先入队：同一秒里出库票排在运营票前面，首班才接得上刚到站的车。
    for (TimetableService.DueLeg leg : legs) {
      if (hasPendingTicket(legIntent(leg))) {
        // 已经手动提前出过票（见 issueEarly）：同一班不出第二张。
        continue;
      }
      buildLegTicket(leg)
          .ifPresent(
              built -> {
                track(built, Optional.of(legIntent(leg)), Optional.empty());
                out.add(built);
                debugLogger.accept(
                    "TIMETABLE_SPAWN_TICKET kind="
                        + leg.kind().name()
                        + " duty="
                        + leg.duty().dutyCode()
                        + " route="
                        + leg.routeId()
                        + " plannedDeparture="
                        + leg.departure()
                        + " serviceDate="
                        + leg.serviceDate()
                        + " consist="
                        + built.consist().orElse("-"));
              });
    }
    for (TimetableService.DueTrip trip : due) {
      var intent = intentOf(trip);
      if ((cancelledFromOrigin(trip) && intent.filter(timetableService::awaitsOwnVehicle).isEmpty())
          || intent.filter(timetableService::missingColdStartStock).isPresent()
          || intent.filter(this::hasPendingTicket).isPresent()) {
        continue;
      }
      buildTicket(trip, issuingFallback(trip))
          .ifPresent(
              built -> {
                track(built, intent, Optional.of(trip));
                out.add(built);
                debugLogger.accept(
                    "TIMETABLE_SPAWN_TICKET kind=OPERATION trip="
                        + trip.trip().tripCode()
                        + " duty="
                        + trip.trip()
                            .dutyId()
                            .flatMap(trip.timetable()::duty)
                            .map(d -> d.dutyCode())
                            .orElse("-")
                        + " route="
                        + trip.trip().routeId()
                        + " plannedDeparture="
                        + trip.departure()
                        + " serviceDate="
                        + trip.serviceDate()
                        + " consist="
                        + built.consist().orElse("-"));
              });
    }
    return List.copyOf(out);
  }

  /**
   * 把一个 duty 的出库/回库走行变成可入队的票据。
   *
   * <p>出库票走 CREATE 线路从车库实体化一辆车送到首站；回库票走 RETURN 线路把跑完交路的车送回车库。 两者都必须本来就是可发车服务，否则跳过并只警告一次——理由同运营票。
   */
  private Optional<SpawnTicket> buildLegTicket(TimetableService.DueLeg due) {
    if (due.kind() == RouteOperationType.RETURN
        && timetableService.missingColdStartStock(legIntent(due))) {
      return Optional.empty();
    }
    return buildLegTicket(due, 0);
  }

  /** 站牌和 ETA 用车次标识关联预测与待发票。中途替补走行没有表定展示行， 不能复用原带客出库的标识。按接班序号区分，重试保持稳定，补首班仍沿用原票。 */
  private Optional<SpawnTicket> buildLegTicket(TimetableService.DueLeg due, int tripIndex) {
    Optional<SpawnService> service = findService(due.routeId());
    if (service.isEmpty()) {
      if (missingServiceWarned.add(due.routeId())) {
        debugLogger.accept(
            "TIMETABLE_SPAWN_SKIP reason=no-spawn-service kind="
                + due.kind().name()
                + " route="
                + due.routeId()
                + " duty="
                + due.duty().dutyCode()
                + " timetable="
                + due.timetable().code());
      }
      return Optional.empty();
    }
    String code = tripIndex > 0 ? due.code() + "-RELIEF-" + tripIndex : due.code();
    String tripId = tripTicketId(due.timetable().code(), code, due.serviceDate());
    // 出库票出的是交路的车型（替补车同样）；回库票不出车。主干要挂的回程支线没车时出整列。
    Optional<String> consist =
        due.kind() == RouteOperationType.CREATE
            ? joinlessConsist(due.timetable(), due.duty(), due.serviceDate())
                .or(() -> due.duty().consist())
            : Optional.empty();
    return Optional.of(
        new SpawnTicket(
                UUID.randomUUID(),
                service.get(),
                due.departure(),
                due.departure(),
                0,
                sequence.incrementAndGet(),
                Optional.empty(),
                Optional.empty(),
                Optional.of(tripId),
                TripSource.SCHEDULED,
                0)
            .withConsist(consist));
  }

  /**
   * 把一趟表定车次变成可入队的票据。
   *
   * <p>找不到对应的 {@link SpawnService} 时返回空并只警告一次：这条 route 没被配置成可发车服务， 重复刷屏没有意义，而静默跳过又会让人以为时刻表在工作。
   */
  private Optional<SpawnTicket> buildTicket(TimetableService.DueTrip due) {
    return buildTicket(due, routeId -> Optional.empty());
  }

  /**
   * @param fallback 发车计划里没有这条交路时的发车服务（只给预测）
   */
  private Optional<SpawnTicket> buildTicket(
      TimetableService.DueTrip due,
      java.util.function.Function<UUID, Optional<SpawnService>> fallback) {
    UUID routeId = due.trip().routeId();
    Optional<SpawnService> service = findService(routeId).or(() -> fallback.apply(routeId));
    if (service.isEmpty()) {
      if (missingServiceWarned.add(routeId)) {
        debugLogger.accept(
            "TIMETABLE_SPAWN_SKIP reason=no-spawn-service route="
                + routeId
                + " timetable="
                + due.timetable().code());
      }
      return Optional.empty();
    }
    Optional<String> depotOverride =
        due.timetable().tripPlan(due.trip()).flatMap(plan -> plan.depotNodeId());
    String tripId = tripTicketId(due.timetable().code(), due.trip().tripCode(), due.serviceDate());
    // 车次的车型即交路的车型：从车库始发的车次（首站 CRET）按它出车。主干首班要挂的回程支线没车时出整列。
    Optional<String> consist =
        due.trip()
            .dutyId()
            .flatMap(due.timetable()::duty)
            .filter(duty -> duty.tripIds().indexOf(due.trip().id()) == 0)
            .flatMap(
                duty ->
                    joinlessConsist(
                        due.timetable(),
                        duty,
                        due.timetable().serviceDayOf(due.trip(), due.serviceDate())))
            .or(() -> due.timetable().consistOf(due.trip()));
    return Optional.of(
        new SpawnTicket(
                UUID.randomUUID(),
                depotOverride.map(node -> withDepot(service.get(), node)).orElse(service.get()),
                due.departure(),
                due.departure(),
                0,
                sequence.incrementAndGet(),
                depotOverride,
                Optional.empty(),
                Optional.of(tripId),
                TripSource.SCHEDULED,
                0)
            .withConsist(consist));
  }

  /** 车次指定了出库点时覆盖服务默认 depot；其余字段保持不变。 */
  private static SpawnService withDepot(SpawnService service, String depotNodeId) {
    if (depotNodeId == null || depotNodeId.isBlank()) {
      return service;
    }
    return new SpawnService(
        service.key(),
        service.companyId(),
        service.companyCode(),
        service.operatorId(),
        service.operatorCode(),
        service.lineId(),
        service.lineCode(),
        service.routeId(),
        service.routeCode(),
        service.baseHeadway(),
        depotNodeId);
  }

  /** 计划是不可变快照。只随快照更换索引，保留原先按顺序首个服务命中的语义。 */
  private record ServiceIndex(
      SpawnPlan plan, Map<UUID, SpawnService> byRoute, Set<UUID> demandCreates) {
    private static final ServiceIndex EMPTY =
        new ServiceIndex(SpawnPlan.empty(), Map.of(), Set.of());

    static ServiceIndex of(SpawnPlan plan) {
      Map<UUID, SpawnService> byRoute = new HashMap<>();
      Set<UUID> demandCreates = new HashSet<>();
      for (SpawnService service : plan.services()) {
        byRoute.putIfAbsent(service.routeId(), service);
        if (service.baseHeadway().isEmpty()) {
          demandCreates.add(service.routeId());
        }
      }
      return new ServiceIndex(plan, Map.copyOf(byRoute), Set.copyOf(demandCreates));
    }
  }

  /** 恢复、仲裁和重试共用同一份索引。即使刷新时间戳相同，换过的计划也必须重新取服务。 */
  private ServiceIndex currentServices() {
    SpawnPlan plan = delegate.snapshotPlan();
    if (plan == null) {
      return ServiceIndex.EMPTY;
    }
    ServiceIndex current = serviceIndex;
    if (current.plan() != plan) {
      current = ServiceIndex.of(plan);
      serviceIndex = current;
    }
    return current;
  }

  private Optional<SpawnService> findService(UUID routeId) {
    return routeId == null
        ? Optional.empty()
        : Optional.ofNullable(currentServices().byRoute().get(routeId));
  }

  /** 运营票的交路意图：它属于哪个 duty、是第几班。没有 duty 的票（不应出现）没有意图，按普通票处理。 */
  public static Optional<TicketIntent> intentOf(TimetableService.DueTrip due) {
    return due.trip()
        .dutyId()
        .flatMap(
            dutyId ->
                due.timetable()
                    .duty(dutyId)
                    .map(
                        duty ->
                            new TicketIntent(
                                due.timetable().id(),
                                dutyId,
                                // 跨零点的班次落在下一个日历日，但它属于前一个服务日的交路：与出库/回库票同一口径。
                                due.timetable().serviceDayOf(due.trip(), due.serviceDate()),
                                RouteOperationType.OPERATION,
                                Math.max(0, duty.tripIds().indexOf(due.trip().id())))));
  }

  /** 登记一张本层的票：有交路意图的票同时带上到期时刻（计划时刻 + assign-tolerance）；运营票带上车次，作废时登记取消。 */
  private void track(
      SpawnTicket ticket, Optional<TicketIntent> intent, Optional<TimetableService.DueTrip> trip) {
    if (ownedTickets.size() >= MAX_TRACKED_TICKETS) {
      // 上限被打到说明 assigner 长期既不 complete 也不 requeue；此时清空只会丢掉“这张是我的”这条信息，
      // 代价是后续 requeue 会误派给 delegate。相比无界增长，这是更可控的退化。
      debugLogger.accept("TIMETABLE_SPAWN_TRACK_RESET size=" + ownedTickets.size());
      ownedTickets.clear();
    }
    Optional<Instant> expiry =
        intent.map(ignored -> ticket.dueAt().plus(timetableService.settings().assignTolerance()));
    ownedTickets.put(ticket.id(), new OwnedTicket(intent, expiry, trip, false));
  }

  /**
   * 本层一张票的状态。
   *
   * @param intent 交路意图；派发后或没有 duty 的票为空
   * @param expiry 到期时刻；派发后为空
   * @param trip 运营票对应的车次；走行票与派发后为空
   * @param replacement 是否为空缺补派的出库票，包括补首班的票
   */
  private record OwnedTicket(
      Optional<TicketIntent> intent,
      Optional<Instant> expiry,
      Optional<TimetableService.DueTrip> trip,
      boolean replacement) {
    private OwnedTicket {
      intent = intent == null ? Optional.empty() : intent;
      expiry = expiry == null ? Optional.empty() : expiry;
      trip = trip == null ? Optional.empty() : trip;
    }

    private static OwnedTicket dispatched() {
      return new OwnedTicket(Optional.empty(), Optional.empty(), Optional.empty(), false);
    }
  }
}
